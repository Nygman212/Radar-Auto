package com.example.db

import android.content.Context
import androidx.room.withTransaction
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapBackupCodec
import com.example.heatmap.ImportedIntelPackRecord
import com.example.heatmap.ImportedIntelSuggestionRecord
import com.example.heatmap.IntelConflictRule
import com.example.heatmap.IntelImportMode
import com.example.heatmap.IntelLockoutTrust
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackDocument
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelPackImportOptions
import com.example.heatmap.IntelPackImportResult
import com.example.heatmap.IntelSharePrefs
import com.example.heatmap.IntelTileCountSummary
import com.example.heatmap.IntelTileKey
import com.example.heatmap.MergeBackupPlan
import com.example.heatmap.SabreAlertHistoryStore
import com.example.lockout.LockoutEngine
import com.example.lockout.LockoutStore
import com.example.sabre.AheadFilter
import com.example.service.RoadControlLearningEngine
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.CachedOsmRoadControl
import com.example.state.GeoLockoutRule
import com.example.state.HeatmapRoadControlPin
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.RoadControlType
import com.example.state.SabreHistoricalAlert
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.sanitizeFrequencyMhzForBand
import com.example.uniden.RadarSignalIntelligence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Outcome category for a 25 m manual road-control placement / override request.
 */
enum class ManualRoadControlAction {
    MATCHED_EXISTING_ACTIVE,
    RESURRECTED_TOMBSTONE,
    CREATED_NEW
}

/**
 * Result of resolving a manual road-control placement against local Room rows within
 * [RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS] (`25.0 m`).
 */
data class ManualRoadControlResolution(
    val entity: LearnedRoadControlEntity,
    val action: ManualRoadControlAction,
    val matchedDistanceMeters: Double? = null
)

/**
 * Point-in-time snapshot of persistent Room v7 tables eligible for JSON backup/restore.
 * Strictly excludes API keys / secrets (`ApiKeyVault`).
 */
data class RoomBackupSnapshot(
    val alerts: List<AlertHistoryEntity>,
    val autoMuteZones: List<AutoMuteZoneEntity>,
    val rejectedSuggestions: List<RejectedSuggestionEntity>,
    val gpsLossMuteZones: List<GpsLossMuteZoneEntity>,
    val learnedRoadControls: List<LearnedRoadControlEntity>,
    val trafficCameras: List<TrafficCameraEntity>,
    val importedTrafficCameras: List<ImportedTrafficCameraEntity>,
    val includeAutoLearnedAndCachedOsm: Boolean
)

/**
 * Pure-JVM deterministic execution plan for importing a Share Intel Mode pack into local
 * Room v7 tables and the `filesDir` sidecar suggestion/manifest files.
 */
data class IntelPackImportPlan(
    val packId: String,
    val contributorHandle: String,
    val createdMonth: String,
    val regionTags: List<String>,
    val tileIds: List<String>,
    val importMode: IntelImportMode,
    val lockoutTrust: IntelLockoutTrust,
    val conflictRule: IntelConflictRule,
    val alertsToUpsert: List<AlertHistoryEntity> = emptyList(),
    val zonesToUpsert: List<AutoMuteZoneEntity> = emptyList(),
    val suggestionsToPersist: List<ImportedIntelSuggestionRecord> = emptyList(),
    val roadControlsToUpsert: List<LearnedRoadControlEntity> = emptyList(),
    val importedCamerasToUpsert: List<ImportedTrafficCameraEntity> = emptyList(),
    val alertIdsToDelete: List<String> = emptyList(),
    val zoneIdsToDelete: List<String> = emptyList(),
    val roadControlIdsToDelete: List<String> = emptyList(),
    val importedCameraIdsToDelete: List<String> = emptyList(),
    val overwriteSuggestionTileIds: Set<String> = emptySet(),
    val skippedConflicts: Int = 0,
    val overwrittenCount: Int = 0,
    val blockedProtectedLockouts: Int = 0,
    val manifestRecord: ImportedIntelPackRecord
) {
    fun toImportResult(): IntelPackImportResult = IntelPackImportResult(
        packId = packId,
        contributorHandle = contributorHandle,
        createdMonth = createdMonth,
        tileIds = tileIds,
        importMode = importMode,
        lockoutTrust = lockoutTrust,
        conflictRule = conflictRule,
        hotspotsImported = alertsToUpsert.size,
        lockoutsActivated = zonesToUpsert.size,
        lockoutsSuggested = suggestionsToPersist.size,
        roadControlsImported = roadControlsToUpsert.size,
        camerasImported = importedCamerasToUpsert.size,
        skippedConflicts = skippedConflicts,
        overwrittenCount = overwrittenCount,
        blockedProtectedLockouts = blockedProtectedLockouts,
        manifestRecord = manifestRecord
    )
}

/**
 * Offline-first SQLite (Room) repository for RadarHUD's persistent alert history
 * (Uniden R8 + SABRE), permanent remembered Geofenced Auto-Mute Zones, rejected suggestions,
 * GPS-loss mute zones, learned road controls, and persisted traffic cameras.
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
    private val gpsLossMuteZoneDao: GpsLossMuteZoneDao = database.gpsLossMuteZoneDao()
    private val learnedRoadControlDao: LearnedRoadControlDao = database.learnedRoadControlDao()
    private val trafficCameraDao: TrafficCameraDao = database.trafficCameraDao()
    private val importedTrafficCameraDao: ImportedTrafficCameraDao = database.importedTrafficCameraDao()
    private val migrationMutex = Mutex()
    @Volatile private var migrationChecked = false
    @Volatile private var lastPruneAtMs = 0L
    @Volatile var cachedAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
        private set

    companion object {
        const val RETENTION_DAYS: Long = 30L
        val RETENTION_MS: Long = TimeUnit.DAYS.toMillis(RETENTION_DAYS)
        const val TOMBSTONE_RESURRECT_RADIUS_METERS: Double = 8.0
        const val INTEL_HOTSPOT_COLLISION_RADIUS_METERS: Double = 100.0
        const val INTEL_LOCKOUT_COLLISION_RADIUS_METERS: Double = 120.0
        const val INTEL_CAMERA_COLLISION_RADIUS_METERS: Double = 50.0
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

        /**
         * Pure-JVM per-tile ground-truth count aggregator aligned 1:1 with
         * [IntelPackCodec.buildPackDocument] eligibility rules:
         * - Verified radar hotspots (grouped per quantized spot/band/freq/month)
         * - Enabled non-protected radar lockouts (Ka/Laser/POP hard-excluded)
         * - Manually locked road controls (`userLocked && !userDeleted && status != DISMISSED`)
         * - `mrcdConfirmed == true` validated cameras only
         */
        fun computeIntelTileCountSummaries(
            alertHistory: List<AlertHistoryEntity>,
            autoMuteZones: List<AutoMuteZoneEntity>,
            roadControls: List<LearnedRoadControlEntity>,
            trafficCameras: List<TrafficCameraEntity>,
            importedCameras: List<ImportedTrafficCameraEntity> = emptyList(),
            extraMrcdConfirmedCameraIds: Set<String> = emptySet()
        ): List<IntelTileCountSummary> {
            val hotspotBucketsByTile = HashMap<String, HashSet<String>>()
            val lockoutCountByTile = HashMap<String, Int>()
            val roadControlCountByTile = HashMap<String, Int>()
            val cameraCountByTile = HashMap<String, Int>()
            val seenTiles = LinkedHashSet<String>()

            for (i in alertHistory.indices) {
                val entity = alertHistory[i]
                if (!IntelPackCodec.isEligibleHotspotForExport(entity)) continue
                val tileId = IntelPackCodec.tileKeyFor(entity.lat, entity.lng).tileId
                seenTiles.add(tileId)
                val bandName = entity.radarBand?.trim()?.uppercase(Locale.US).orEmpty()
                val freqMhz = Bogey.normalizeGhzToMhz(entity.frequencyGhz)
                val ts = entity.occurredAtMs.takeIf { it > 0L }
                    ?: entity.endedAtMs.takeIf { it > 0L }
                    ?: entity.startedAtMs
                val month = IntelPackCodec.coarsenTimestampToYearMonth(ts)
                val latBucket = (entity.lat * 10_000.0).roundToLong()
                val lonBucket = (entity.lng * 10_000.0).roundToLong()
                val bucketKey = "$bandName:${freqMhz ?: "any"}:$latBucket:$lonBucket:$month"
                hotspotBucketsByTile.getOrPut(tileId) { HashSet() }.add(bucketKey)
            }

            for (i in autoMuteZones.indices) {
                val zone = autoMuteZones[i]
                if (!IntelPackCodec.isEligibleLockoutForExport(zone)) continue
                val tileId = IntelPackCodec.tileKeyFor(zone.lat, zone.lng).tileId
                seenTiles.add(tileId)
                lockoutCountByTile[tileId] = (lockoutCountByTile[tileId] ?: 0) + 1
            }

            for (i in roadControls.indices) {
                val ctrl = roadControls[i]
                if (!IntelPackCodec.isEligibleRoadControlForExport(ctrl)) continue
                val tileId = IntelPackCodec.tileKeyFor(ctrl.latitude, ctrl.longitude).tileId
                seenTiles.add(tileId)
                roadControlCountByTile[tileId] = (roadControlCountByTile[tileId] ?: 0) + 1
            }

            val confirmedIds = LinkedHashSet<String>()
            confirmedIds.addAll(IntelPackCodec.extractMrcdConfirmedCameraIds(alertHistory, autoMuteZones))
            for (id in extraMrcdConfirmedCameraIds) {
                val clean = id.trim()
                if (clean.isNotEmpty()) confirmedIds.add(clean)
            }
            if (confirmedIds.isNotEmpty()) {
                val countedCamIds = HashSet<String>()
                for (i in trafficCameras.indices) {
                    val cam = trafficCameras[i]
                    val camId = cam.id.trim()
                    if (camId !in confirmedIds || !countedCamIds.add(camId)) continue
                    if (!isValidCoordinate(cam.lat, cam.lng)) continue
                    val tileId = IntelPackCodec.tileKeyFor(cam.lat, cam.lng).tileId
                    seenTiles.add(tileId)
                    cameraCountByTile[tileId] = (cameraCountByTile[tileId] ?: 0) + 1
                }
                for (i in importedCameras.indices) {
                    val cam = importedCameras[i]
                    val camId = cam.id.trim()
                    if (camId !in confirmedIds || !countedCamIds.add(camId)) continue
                    if (!isValidCoordinate(cam.latitude, cam.longitude)) continue
                    val tileId = IntelPackCodec.tileKeyFor(cam.latitude, cam.longitude).tileId
                    seenTiles.add(tileId)
                    cameraCountByTile[tileId] = (cameraCountByTile[tileId] ?: 0) + 1
                }
            }

            val summaries = ArrayList<IntelTileCountSummary>(seenTiles.size)
            for (tileId in seenTiles) {
                val key = IntelPackCodec.parseTileId(tileId) ?: continue
                val summary = IntelTileCountSummary(
                    tileId = key.tileId,
                    bounds = IntelPackCodec.tileBounds(key),
                    hotspotCount = hotspotBucketsByTile[tileId]?.size ?: 0,
                    lockoutCount = lockoutCountByTile[tileId] ?: 0,
                    roadControlCount = roadControlCountByTile[tileId] ?: 0,
                    cameraCount = cameraCountByTile[tileId] ?: 0
                )
                if (summary.totalCount > 0) {
                    summaries.add(summary)
                }
            }
            return summaries.sortedWith(
                compareByDescending<IntelTileCountSummary> { it.totalCount }
                    .thenBy { it.tileId }
            )
        }

        /**
         * Pure-JVM deterministic planner for Share Intel Mode pack imports.
         * Supports [IntelImportMode.MERGE] vs [IntelImportMode.OVERWRITE_TILES],
         * [IntelLockoutTrust.SEND_TO_SUGGESTIONS] vs [IntelLockoutTrust.ADD_AS_ACTIVE], and
         * [IntelConflictRule.KEEP_MINE] vs [IntelConflictRule.PREFER_IMPORTED], while
         * hard-blocking any `Ka`, `Laser`, or `POP` lockouts across both trust modes.
         */
        fun planIntelPackImport(
            document: IntelPackDocument,
            options: IntelPackImportOptions = IntelPackImportOptions(),
            existingAlerts: List<AlertHistoryEntity> = emptyList(),
            existingZones: List<AutoMuteZoneEntity> = emptyList(),
            existingRoadControls: List<LearnedRoadControlEntity> = emptyList(),
            existingImportedCameras: List<ImportedTrafficCameraEntity> = emptyList(),
            existingTrafficCameras: List<TrafficCameraEntity> = emptyList(),
            nowMs: Long = System.currentTimeMillis()
        ): IntelPackImportPlan {
            val selectedFilter = options.selectedTileIds
                ?.mapNotNull { IntelPackCodec.parseTileId(it)?.tileId }
                ?.toSet()

            val targetTiles = document.tiles.entries
                .mapNotNull { (tileId, payload) ->
                    val parsed = IntelPackCodec.parseTileId(tileId) ?: return@mapNotNull null
                    if (selectedFilter != null && parsed.tileId !in selectedFilter) {
                        return@mapNotNull null
                    }
                    parsed to payload
                }
                .sortedBy { it.first }

            val targetTileIds = targetTiles.map { it.first.tileId }
            val targetTileSet = targetTileIds.toSet()

            val alertIdsToDelete = LinkedHashSet<String>()
            val zoneIdsToDelete = LinkedHashSet<String>()
            val roadControlIdsToDelete = LinkedHashSet<String>()
            val importedCameraIdsToDelete = LinkedHashSet<String>()
            var overwrittenCount = 0
            var skippedConflicts = 0
            var blockedProtectedLockouts = document.strippedProtectedLockoutCount.coerceAtLeast(0)

            val baselineAlerts = ArrayList<AlertHistoryEntity>(existingAlerts.size)
            for (alert in existingAlerts) {
                val inTargetTile = options.importMode == IntelImportMode.OVERWRITE_TILES &&
                    options.includeHotspots &&
                    alert.alertSource() == AlertSource.RADAR &&
                    isValidCoordinate(alert.lat, alert.lng) &&
                    IntelPackCodec.tileKeyFor(alert.lat, alert.lng).tileId in targetTileSet
                if (inTargetTile) {
                    if (alertIdsToDelete.add(alert.id)) overwrittenCount++
                } else {
                    baselineAlerts.add(alert)
                }
            }

            val baselineZones = ArrayList<AutoMuteZoneEntity>(existingZones.size)
            for (zone in existingZones) {
                val band = zone.resolvedRadarBand()
                val inTargetTile = options.importMode == IntelImportMode.OVERWRITE_TILES &&
                    options.includeLockouts &&
                    options.lockoutTrust == IntelLockoutTrust.ADD_AS_ACTIVE &&
                    zone.alertSource() == AlertSource.RADAR &&
                    band != null &&
                    LockoutEngine.isIntelPackLockoutBandAllowed(band) &&
                    isValidCoordinate(zone.lat, zone.lng) &&
                    IntelPackCodec.tileKeyFor(zone.lat, zone.lng).tileId in targetTileSet
                if (inTargetTile) {
                    if (zoneIdsToDelete.add(zone.id)) overwrittenCount++
                } else {
                    baselineZones.add(zone)
                }
            }

            val baselineRoadControls = ArrayList<LearnedRoadControlEntity>(existingRoadControls.size)
            for (ctrl in existingRoadControls) {
                val inTargetTile = options.importMode == IntelImportMode.OVERWRITE_TILES &&
                    options.includeRoadControls &&
                    RoadControlLearningEngine.isActiveLocalOverride(ctrl) &&
                    isValidCoordinate(ctrl.latitude, ctrl.longitude) &&
                    IntelPackCodec.tileKeyFor(ctrl.latitude, ctrl.longitude).tileId in targetTileSet
                if (inTargetTile) {
                    if (roadControlIdsToDelete.add(ctrl.id)) overwrittenCount++
                } else {
                    baselineRoadControls.add(ctrl)
                }
            }

            val baselineImportedCameras = ArrayList<ImportedTrafficCameraEntity>(existingImportedCameras.size)
            for (cam in existingImportedCameras) {
                val inTargetTile = options.importMode == IntelImportMode.OVERWRITE_TILES &&
                    options.includeCameras &&
                    isValidCoordinate(cam.latitude, cam.longitude) &&
                    IntelPackCodec.tileKeyFor(cam.latitude, cam.longitude).tileId in targetTileSet
                if (inTargetTile) {
                    if (importedCameraIdsToDelete.add(cam.id)) overwrittenCount++
                } else {
                    baselineImportedCameras.add(cam)
                }
            }

            val overwriteSuggestionTiles = if (
                options.importMode == IntelImportMode.OVERWRITE_TILES &&
                options.includeLockouts &&
                options.lockoutTrust == IntelLockoutTrust.SEND_TO_SUGGESTIONS
            ) {
                targetTileSet
            } else {
                emptySet()
            }

            val packSlug = sanitizePackIdSlug(document.packId)
            val cleanHandle = IntelPackCodec.sanitizeContributorHandle(
                document.contributorHandle,
                IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE
            )
            val alertsToUpsert = ArrayList<AlertHistoryEntity>()
            val zonesToUpsert = ArrayList<AutoMuteZoneEntity>()
            val suggestionsToPersist = ArrayList<ImportedIntelSuggestionRecord>()
            val roadControlsToUpsert = ArrayList<LearnedRoadControlEntity>()
            val importedCamerasToUpsert = ArrayList<ImportedTrafficCameraEntity>()

            var hotspotSeq = 0
            var lockoutSeq = 0
            var suggestionSeq = 0
            var roadControlSeq = 0
            var cameraSeq = 0

            for ((_, payload) in targetTiles) {
                // 1. Radar Hotspots
                if (options.includeHotspots) {
                    for (dto in payload.hotspots) {
                        if (dto.band == RadarBand.UNKNOWN || !isValidCoordinate(dto.lat, dto.lon)) continue
                        val dtoPt = LatLngPoint(dto.lat, dto.lon)
                        val collidingIdx = baselineAlerts.indexOfFirst { existing ->
                            if (existing.alertSource() != AlertSource.RADAR) return@indexOfFirst false
                            val exBand = existing.radarBand?.let { b ->
                                RadarBand.entries.firstOrNull { it.name.equals(b, ignoreCase = true) }
                            }
                            if (exBand != dto.band) return@indexOfFirst false
                            if (!isValidCoordinate(existing.lat, existing.lng)) return@indexOfFirst false
                            val dist = AheadFilter.haversineMeters(dtoPt, LatLngPoint(existing.lat, existing.lng))
                            if (!dist.isFinite() || dist > INTEL_HOTSPOT_COLLISION_RADIUS_METERS) {
                                return@indexOfFirst false
                            }
                            val exFreqMhz = Bogey.normalizeGhzToMhz(existing.frequencyGhz)
                            exFreqMhz == null || dto.frequencyMhz == null ||
                                RadarSignalIntelligence.frequenciesMatchMhz(
                                    exFreqMhz,
                                    dto.frequencyMhz,
                                    LockoutEngine.DEFAULT_FREQ_TOLERANCE_MHZ
                                )
                        }
                        if (collidingIdx >= 0) {
                            if (options.conflictRule == IntelConflictRule.KEEP_MINE) {
                                skippedConflicts++
                                continue
                            } else {
                                val removed = baselineAlerts.removeAt(collidingIdx)
                                if (alertIdsToDelete.add(removed.id)) overwrittenCount++
                            }
                        }
                        val ts = IntelPackCodec.yearMonthToEpochMs(dto.month).takeIf { it > 0L } ?: nowMs
                        val entity = AlertHistoryEntity(
                            id = "intel_hs_${packSlug}_${++hotspotSeq}",
                            source = AlertSource.RADAR.name,
                            lat = dto.lat,
                            lng = dto.lon,
                            roadName = "Shared Intel • $cleanHandle",
                            occurredAtMs = ts,
                            startedAtMs = ts,
                            endedAtMs = ts,
                            radarBand = dto.band.name,
                            frequencyGhz = Bogey.mhzToGhz(dto.frequencyMhz),
                            initialBars = 4,
                            peakBars = 4,
                            maxBars = 8,
                            peakStrengthTen = 5,
                            excludedWeakSignal = false,
                            isBsmFlagged = false,
                            tripSessionId = "intel:${document.packId}",
                            telemetryTickCount = dto.hitCount.coerceAtLeast(1),
                            tagsCsv = "INTEL_PACK",
                            mrcdConfirmed = dto.mrcdConfirmed
                        )
                        alertsToUpsert.add(entity)
                        baselineAlerts.add(entity)
                    }
                }

                // 2. Auto-Mute Lockouts (strict Ka / Laser / POP hard block across ALL trust modes)
                if (options.includeLockouts) {
                    val (allowedLockouts, blockedCount) = LockoutEngine.filterAllowedIntelPackLockouts(
                        payload.lockouts
                    ) { it.band }
                    blockedProtectedLockouts += blockedCount

                    for (dto in allowedLockouts) {
                        if (dto.band == RadarBand.UNKNOWN || !isValidCoordinate(dto.lat, dto.lon)) continue
                        if (!LockoutEngine.isIntelPackLockoutBandAllowed(dto.band)) {
                            blockedProtectedLockouts++
                            continue
                        }
                        val dtoPt = LatLngPoint(dto.lat, dto.lon)
                        val isMrcdOrGatso = LockoutEngine.isMrcdOrGatsoBand(dto.band)
                        val freqTolGhz = if (isMrcdOrGatso) {
                            AutoMuteIntelligenceEngine.MRCD_FREQ_TOLERANCE_GHZ
                        } else {
                            0.010
                        }
                        val freqTolMhz = (freqTolGhz * 1_000.0).roundToInt().coerceAtLeast(5)

                        val collidingZoneIdx = baselineZones.indexOfFirst { existing ->
                            if (!existing.enabled || existing.alertSource() != AlertSource.RADAR) {
                                return@indexOfFirst false
                            }
                            if (existing.resolvedRadarBand() != dto.band) return@indexOfFirst false
                            if (!isValidCoordinate(existing.lat, existing.lng)) return@indexOfFirst false
                            val dist = AheadFilter.haversineMeters(dtoPt, LatLngPoint(existing.lat, existing.lng))
                            if (!dist.isFinite() || dist > INTEL_LOCKOUT_COLLISION_RADIUS_METERS) {
                                return@indexOfFirst false
                            }
                            val exFreqMhz = Bogey.normalizeGhzToMhz(existing.frequencyGhz)
                            val freqMatch = exFreqMhz == null || dto.frequencyMhz == null ||
                                RadarSignalIntelligence.frequenciesMatchMhz(exFreqMhz, dto.frequencyMhz, freqTolMhz)
                            if (!freqMatch) return@indexOfFirst false

                            val exHeading = if (existing.matchHeading) existing.bearingDeg?.takeIf { it.isFinite() } else null
                            val dtoHeading = if (dto.matchHeading) dto.bearingDeg?.takeIf { it.isFinite() } else null
                            if (exHeading != null && dtoHeading != null) {
                                AutoMuteIntelligenceEngine.circularHeadingDeltaDeg(exHeading, dtoHeading) <=
                                    AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
                            } else {
                                true
                            }
                        }

                        if (options.lockoutTrust == IntelLockoutTrust.SEND_TO_SUGGESTIONS) {
                            if (collidingZoneIdx >= 0 && options.conflictRule == IntelConflictRule.KEEP_MINE) {
                                skippedConflicts++
                                continue
                            }
                            val cleanBearing = dto.bearingDeg?.takeIf { it.isFinite() }
                            val suggestion = ImportedIntelSuggestionRecord(
                                suggestionId = "intel_sug_${packSlug}_${++suggestionSeq}",
                                packId = document.packId,
                                contributorHandle = cleanHandle,
                                band = dto.band,
                                frequencyMhz = dto.frequencyMhz,
                                lat = dto.lat,
                                lon = dto.lon,
                                radiusMeters = dto.radiusMeters.takeIf { it.isFinite() && it > 0.0 }
                                    ?.coerceIn(40.0, 600.0) ?: 180.0,
                                bearingDeg = cleanBearing,
                                matchHeading = dto.matchHeading && cleanBearing != null,
                                roadName = dto.roadName,
                                month = IntelPackCodec.sanitizeYearMonth(dto.month, fallbackEpochMs = nowMs),
                                importedAtMs = nowMs
                            )
                            suggestionsToPersist.add(suggestion)
                        } else {
                            if (collidingZoneIdx >= 0) {
                                if (options.conflictRule == IntelConflictRule.KEEP_MINE) {
                                    skippedConflicts++
                                    continue
                                } else {
                                    val removed = baselineZones.removeAt(collidingZoneIdx)
                                    if (zoneIdsToDelete.add(removed.id)) overwrittenCount++
                                }
                            }
                            val cleanBearing = dto.bearingDeg?.takeIf { it.isFinite() }
                            val ts = IntelPackCodec.yearMonthToEpochMs(dto.month).takeIf { it > 0L } ?: nowMs
                            val zone = AutoMuteZoneEntity(
                                id = "intel_zone_${packSlug}_${++lockoutSeq}",
                                source = AlertSource.RADAR.name,
                                lat = dto.lat,
                                lng = dto.lon,
                                radiusMeters = dto.radiusMeters.takeIf { it.isFinite() && it > 0.0 }
                                    ?.coerceIn(40.0, 600.0) ?: 180.0,
                                radarBand = dto.band.name,
                                frequencyGhz = Bogey.mhzToGhz(dto.frequencyMhz),
                                frequencyToleranceGhz = freqTolGhz,
                                bearingDeg = cleanBearing,
                                headingToleranceDeg = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG,
                                matchHeading = dto.matchHeading && cleanBearing != null,
                                roadName = dto.roadName.ifBlank { "Shared ${dto.band.displayName} Lockout" },
                                origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
                                hitCount = 1,
                                enabled = true,
                                createdAtMs = ts,
                                suppressCameraCallout = false
                            )
                            zonesToUpsert.add(zone)
                            baselineZones.add(zone)
                        }
                    }
                }

                // 3. Manual Road-Control Overrides
                if (options.includeRoadControls) {
                    val matchRadius = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
                    for (dto in payload.roadControls) {
                        if (!isValidCoordinate(dto.lat, dto.lon)) continue
                        val dtoPt = LatLngPoint(dto.lat, dto.lon)
                        val collidingIdx = baselineRoadControls.indexOfFirst { existing ->
                            if (!RoadControlLearningEngine.isActiveLocalOverride(existing) &&
                                !RoadControlLearningEngine.isTombstoneEntity(existing)
                            ) {
                                return@indexOfFirst false
                            }
                            if (!isValidCoordinate(existing.latitude, existing.longitude)) {
                                return@indexOfFirst false
                            }
                            val dist = AheadFilter.haversineMeters(
                                dtoPt,
                                LatLngPoint(existing.latitude, existing.longitude)
                            )
                            dist.isFinite() && dist <= matchRadius
                        }
                        if (collidingIdx >= 0) {
                            if (options.conflictRule == IntelConflictRule.KEEP_MINE) {
                                skippedConflicts++
                                continue
                            } else {
                                val removed = baselineRoadControls.removeAt(collidingIdx)
                                if (roadControlIdsToDelete.add(removed.id)) overwrittenCount++
                            }
                        }
                        val ts = IntelPackCodec.yearMonthToEpochMs(dto.month).takeIf { it > 0L } ?: nowMs
                        val entity = LearnedRoadControlEntity(
                            id = "intel_rc_${packSlug}_${++roadControlSeq}",
                            controlType = dto.controlType.name,
                            latitude = dto.lat,
                            longitude = dto.lon,
                            roadName = dto.roadName.trim().takeIf { it.isNotEmpty() },
                            stopCount = 0,
                            passThroughCount = 0,
                            avgStopDurationMs = 0L,
                            distinctTripIdsCsv = "intel_pack",
                            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                            createdAtMs = ts,
                            lastSeenAtMs = ts,
                            userLocked = true,
                            userDeleted = false
                        )
                        roadControlsToUpsert.add(entity)
                        baselineRoadControls.add(entity)
                    }
                }

                // 4. Validated Traffic Cameras
                if (options.includeCameras) {
                    for (dto in payload.cameras) {
                        if (!isValidCoordinate(dto.lat, dto.lon)) continue
                        val dtoPt = LatLngPoint(dto.lat, dto.lon)
                        val collidingImportedIdx = baselineImportedCameras.indexOfFirst { existing ->
                            if (!isValidCoordinate(existing.latitude, existing.longitude)) {
                                return@indexOfFirst false
                            }
                            val exType = existing.toTrafficCamera().type
                            if (exType != dto.cameraType) return@indexOfFirst false
                            val dist = AheadFilter.haversineMeters(
                                dtoPt,
                                LatLngPoint(existing.latitude, existing.longitude)
                            )
                            dist.isFinite() && dist <= INTEL_CAMERA_COLLISION_RADIUS_METERS
                        }
                        val collidingCached = existingTrafficCameras.any { existing ->
                            if (!isValidCoordinate(existing.lat, existing.lng)) return@any false
                            val exType = existing.toModel().type
                            if (exType != dto.cameraType) return@any false
                            val dist = AheadFilter.haversineMeters(dtoPt, LatLngPoint(existing.lat, existing.lng))
                            dist.isFinite() && dist <= INTEL_CAMERA_COLLISION_RADIUS_METERS
                        }
                        if (collidingImportedIdx >= 0 || collidingCached) {
                            if (options.conflictRule == IntelConflictRule.KEEP_MINE) {
                                skippedConflicts++
                                continue
                            } else if (collidingImportedIdx >= 0) {
                                val removed = baselineImportedCameras.removeAt(collidingImportedIdx)
                                if (importedCameraIdsToDelete.add(removed.id)) overwrittenCount++
                            }
                        }
                        val camTypeToken = when (dto.cameraType) {
                            TrafficCameraType.SPEED_CAMERA -> ImportedTrafficCameraEntity.TYPE_SPEED
                            TrafficCameraType.RED_LIGHT_CAMERA -> ImportedTrafficCameraEntity.TYPE_RED_LIGHT
                            TrafficCameraType.COMBINED -> ImportedTrafficCameraEntity.TYPE_COMBINED
                        }
                        val entity = ImportedTrafficCameraEntity(
                            id = "intel_cam_${packSlug}_${++cameraSeq}",
                            cameraType = camTypeToken,
                            latitude = dto.lat,
                            longitude = dto.lon,
                            roadName = dto.roadName.trim().takeIf { it.isNotEmpty() },
                            sourceLabel = "Intel • $cleanHandle",
                            importedAtMs = nowMs
                        )
                        importedCamerasToUpsert.add(entity)
                        baselineImportedCameras.add(entity)
                    }
                }
            }

            val manifestRecord = ImportedIntelPackRecord(
                packId = document.packId,
                contributorHandle = cleanHandle,
                createdMonth = IntelPackCodec.sanitizeYearMonth(document.createdMonth, fallbackEpochMs = nowMs),
                regionTags = document.regionTags,
                importedAtMs = nowMs,
                tileIds = targetTileIds,
                importMode = options.importMode,
                lockoutTrust = options.lockoutTrust,
                conflictRule = options.conflictRule,
                importedHotspotIds = alertsToUpsert.map { it.id },
                importedLockoutIds = zonesToUpsert.map { it.id },
                importedSuggestedLockoutIds = suggestionsToPersist.map { it.suggestionId },
                importedRoadControlIds = roadControlsToUpsert.map { it.id },
                importedCameraIds = importedCamerasToUpsert.map { it.id },
                blockedProtectedLockoutCount = blockedProtectedLockouts
            )

            return IntelPackImportPlan(
                packId = document.packId,
                contributorHandle = cleanHandle,
                createdMonth = manifestRecord.createdMonth,
                regionTags = document.regionTags,
                tileIds = targetTileIds,
                importMode = options.importMode,
                lockoutTrust = options.lockoutTrust,
                conflictRule = options.conflictRule,
                alertsToUpsert = alertsToUpsert,
                zonesToUpsert = zonesToUpsert,
                suggestionsToPersist = suggestionsToPersist,
                roadControlsToUpsert = roadControlsToUpsert,
                importedCamerasToUpsert = importedCamerasToUpsert,
                alertIdsToDelete = alertIdsToDelete.toList(),
                zoneIdsToDelete = zoneIdsToDelete.toList(),
                roadControlIdsToDelete = roadControlIdsToDelete.toList(),
                importedCameraIdsToDelete = importedCameraIdsToDelete.toList(),
                overwriteSuggestionTileIds = overwriteSuggestionTiles,
                skippedConflicts = skippedConflicts,
                overwrittenCount = overwrittenCount,
                blockedProtectedLockouts = blockedProtectedLockouts,
                manifestRecord = manifestRecord
            )
        }

        private fun sanitizePackIdSlug(packId: String): String {
            val cleaned = buildString(16) {
                for (ch in packId.trim()) {
                    if (ch.isLetterOrDigit()) {
                        append(ch.lowercaseChar())
                        if (length >= 12) break
                    }
                }
            }
            return cleaned.ifEmpty { "pack" }
        }

        internal fun isValidCoordinate(lat: Double, lng: Double): Boolean {
            return lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
        }

        /**
         * Pure-JVM predicate matching ONLY legacy passive `CANDIDATE` rows
         * (`status == STATUS_CANDIDATE && !userLocked && !userDeleted`).
         */
        fun isLegacyPassiveCandidate(entity: LearnedRoadControlEntity): Boolean {
            return entity.status.equals(LearnedRoadControlEntity.STATUS_CANDIDATE, ignoreCase = true) &&
                !entity.userLocked &&
                !entity.userDeleted
        }

        /**
         * Pure-JVM offline-safe road label sanitizer for manual road-control overrides and
         * tombstone resurrections.
         */
        fun sanitizeManualRoadLabel(rawRoadName: String?, controlType: RoadControlType): String {
            val trimmed = rawRoadName?.trim().orEmpty()
            return if (trimmed.isNotEmpty()) trimmed else "Manual ${controlType.label}"
        }

        /**
         * Pure-JVM manual road-control resolver aligned to [RoadControlLearningEngine]
         * (`MANUAL_OVERRIDE_MATCH_RADIUS_METERS = 25.0`, `isActiveLocalOverride`, `isTombstoneEntity`)
         * and [TOMBSTONE_RESURRECT_RADIUS_METERS] (`8.0 m`):
         * - Active match within `<= matchRadiusMeters` (`25.0 m`): returns existing active pin
         *   ([ManualRoadControlAction.MATCHED_EXISTING_ACTIVE]) so Heatmap opens its edit sheet
         *   rather than creating a duplicate.
         * - Tombstone match within `<= tombstoneResurrectRadiusMeters` (`8.0 m`, when no active
         *   pin matches within `25.0 m`): resurrects in place
         *   ([ManualRoadControlAction.RESURRECTED_TOMBSTONE]) while preserving the tombstone's
         *   original `latitude` and `longitude`, updating `controlType`, `status = STATUS_CONFIRMED`,
         *   `userLocked = true`, `userDeleted = false`, non-blank road label (or offline-safe
         *   fallback), and `lastSeenAtMs = nowMs`.
         * - Tombstone between `> 8.0 m` and `<= 25.0 m` (or no match at all, ignoring legacy stale
         *   `CANDIDATE` rows): creates a new 0-pass manual override
         *   ([ManualRoadControlAction.CREATED_NEW]) at the tapped `(latitude, longitude)`, leaving
         *   any existing tombstone row intact in Room.
         */
        fun resolveManualRoadControlInsert(
            existing: List<LearnedRoadControlEntity>,
            controlType: RoadControlType,
            latitude: Double,
            longitude: Double,
            roadName: String? = null,
            headingDeg: Double? = null,
            nowMs: Long = System.currentTimeMillis(),
            matchRadiusMeters: Double = RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS,
            newIdProvider: () -> String = { "lrc_manual_${UUID.randomUUID().toString().take(12)}" },
            tombstoneResurrectRadiusMeters: Double = TOMBSTONE_RESURRECT_RADIUS_METERS
        ): ManualRoadControlResolution {
            val safeRadius = if (matchRadiusMeters.isFinite()) {
                matchRadiusMeters.coerceAtLeast(0.0)
            } else {
                RoadControlLearningEngine.MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            }
            val safeTombstoneRadius = if (tombstoneResurrectRadiusMeters.isFinite()) {
                tombstoneResurrectRadiusMeters.coerceAtLeast(0.0)
            } else {
                TOMBSTONE_RESURRECT_RADIUS_METERS
            }
            val maxSearchRadius = maxOf(safeRadius, safeTombstoneRadius)
            val targetPt = LatLngPoint(latitude, longitude)

            var nearestActive: LearnedRoadControlEntity? = null
            var nearestActiveDist = Double.POSITIVE_INFINITY
            var nearestTombstone: LearnedRoadControlEntity? = null
            var nearestTombstoneDist = Double.POSITIVE_INFINITY

            for (entity in existing) {
                if (!isValidCoordinate(entity.latitude, entity.longitude)) continue
                val dist = AheadFilter.haversineMeters(
                    targetPt,
                    LatLngPoint(entity.latitude, entity.longitude)
                )
                if (!dist.isFinite() || dist > maxSearchRadius) continue

                when {
                    RoadControlLearningEngine.isActiveLocalOverride(entity) -> {
                        if (dist <= safeRadius && dist < nearestActiveDist) {
                            nearestActiveDist = dist
                            nearestActive = entity
                        }
                    }
                    RoadControlLearningEngine.isTombstoneEntity(entity) -> {
                        if (dist <= safeTombstoneRadius && dist < nearestTombstoneDist) {
                            nearestTombstoneDist = dist
                            nearestTombstone = entity
                        }
                    }
                    // Ignore legacy stale CANDIDATE rows so passive clutter never blocks a manual override.
                }
            }

            if (nearestActive != null) {
                return ManualRoadControlResolution(
                    entity = nearestActive,
                    action = ManualRoadControlAction.MATCHED_EXISTING_ACTIVE,
                    matchedDistanceMeters = nearestActiveDist
                )
            }

            val cleanHeading = headingDeg?.takeIf { it.isFinite() }
            val cleanInputRoadName = roadName?.trim()?.takeIf { it.isNotEmpty() }

            if (nearestTombstone != null) {
                val resolvedLabel = cleanInputRoadName
                    ?: nearestTombstone.roadName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: sanitizeManualRoadLabel(null, controlType)
                val resurrected = nearestTombstone.copy(
                    controlType = controlType.name,
                    headingDeg = cleanHeading ?: nearestTombstone.headingDeg,
                    roadName = resolvedLabel,
                    status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                    lastSeenAtMs = nowMs,
                    userLocked = true,
                    userDeleted = false
                )
                return ManualRoadControlResolution(
                    entity = resurrected,
                    action = ManualRoadControlAction.RESURRECTED_TOMBSTONE,
                    matchedDistanceMeters = nearestTombstoneDist
                )
            }

            val created = LearnedRoadControlEntity(
                id = newIdProvider(),
                controlType = controlType.name,
                latitude = latitude,
                longitude = longitude,
                headingDeg = cleanHeading,
                roadName = sanitizeManualRoadLabel(cleanInputRoadName, controlType),
                stopCount = 0,
                passThroughCount = 0,
                avgStopDurationMs = 0L,
                distinctTripIdsCsv = "",
                status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                createdAtMs = nowMs,
                lastSeenAtMs = nowMs,
                userLocked = true,
                userDeleted = false
            )
            return ManualRoadControlResolution(
                entity = created,
                action = ManualRoadControlAction.CREATED_NEW,
                matchedDistanceMeters = null
            )
        }

        /**
         * Pure-JVM orphan RLC/MRCD cleanup selector for full local road-control override resets
         * (`AUD-06`): inspects active local `TRAFFIC_LIGHT` overrides being cleared and returns
         * coordinates whose linked `suppressCameraCallout` RLC/MRCD lockouts have no remaining
         * external OSM traffic light within [linkRadiusMeters] (`75.0 m`).
         *
         * Never reads `RadarAppState`; keeps Ka/Laser/POP protection strictly untouched downstream.
         */
        fun selectOrphanedRlcCleanupTargetsForReset(
            localControlsBeingCleared: List<LearnedRoadControlEntity>,
            remainingOsmTrafficLights: List<CachedOsmRoadControl>,
            mergedCameras: List<TrafficCamera>,
            linkRadiusMeters: Double = LockoutEngine.TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
        ): List<LatLngPoint> {
            if (localControlsBeingCleared.isEmpty()) return emptyList()
            val safeLinkRadius = (if (linkRadiusMeters.isFinite()) {
                linkRadiusMeters
            } else {
                LockoutEngine.TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
            }).coerceIn(10.0, 250.0)

            val remainingOsmLightPoints = ArrayList<LatLngPoint>()
            for (osm in remainingOsmTrafficLights) {
                if (!isValidCoordinate(osm.latitude, osm.longitude)) continue
                val effectiveType = if (
                    osm.controlType != RoadControlType.TRAFFIC_LIGHT &&
                    RoadControlLearningEngine.findCorroboratingRlcCamera(
                        lat = osm.latitude,
                        lng = osm.longitude,
                        cameras = mergedCameras
                    ) != null
                ) {
                    RoadControlType.TRAFFIC_LIGHT
                } else {
                    osm.controlType
                }
                if (effectiveType == RoadControlType.TRAFFIC_LIGHT) {
                    remainingOsmLightPoints.add(LatLngPoint(osm.latitude, osm.longitude))
                }
            }

            val rlcCameras = mergedCameras.filter { cam ->
                LockoutEngine.isRedLightOrCombinedCamera(cam) &&
                    isValidCoordinate(cam.lat, cam.lng)
            }

            val targets = ArrayList<LatLngPoint>()
            for (entity in localControlsBeingCleared) {
                if (!isValidCoordinate(entity.latitude, entity.longitude)) continue
                if (!RoadControlLearningEngine.isActiveLocalOverride(entity)) continue
                val rawType = RoadControlType.fromStorageName(entity.controlType)
                val effectiveType = if (
                    rawType != RoadControlType.TRAFFIC_LIGHT &&
                    !entity.userLocked &&
                    RoadControlLearningEngine.findCorroboratingRlcCamera(
                        lat = entity.latitude,
                        lng = entity.longitude,
                        cameras = mergedCameras
                    ) != null
                ) {
                    RoadControlType.TRAFFIC_LIGHT
                } else {
                    rawType
                }
                if (effectiveType != RoadControlType.TRAFFIC_LIGHT) continue

                val candidatePt = LatLngPoint(entity.latitude, entity.longitude)
                val coLocatedCams = rlcCameras.filter { cam ->
                    AheadFilter.haversineMeters(candidatePt, LatLngPoint(cam.lat, cam.lng)) <= safeLinkRadius
                }
                val backedByRemainingOsmLight = remainingOsmLightPoints.any { osmLightPt ->
                    AheadFilter.haversineMeters(candidatePt, osmLightPt) <= safeLinkRadius ||
                        coLocatedCams.any { cam ->
                            AheadFilter.haversineMeters(LatLngPoint(cam.lat, cam.lng), osmLightPt) <= safeLinkRadius
                        }
                }
                if (!backedByRemainingOsmLight) {
                    val alreadyQueued = targets.any { existing ->
                        AheadFilter.haversineMeters(existing, candidatePt) <= 5.0
                    }
                    if (!alreadyQueued) {
                        targets.add(candidatePt)
                    }
                }
            }
            return targets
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

    /**
     * Enables or disables/removes the linked RLC + MRCD [GeoLockoutRule] for a [RoadControlType.TRAFFIC_LIGHT]
     * pin co-located with a `RED_LIGHT_CAMERA` or `COMBINED` [camera] within 75 m.
     *
     * Strictly enforces Ka/Laser/POP protection and preserves visual map/HUD markers.
     */
    suspend fun setTrafficLightRlcMrcdLockout(
        pin: HeatmapRoadControlPin,
        camera: TrafficCamera,
        enabled: Boolean,
        approachHeadingDeg: Double? = pin.headingDeg,
        nowMs: Long = clock()
    ): GeoLockoutRule? {
        if (!LockoutEngine.isRedLightOrCombinedCamera(camera)) return null
        if (!isValidCoordinate(camera.lat, camera.lng)) return null
        return withContext(Dispatchers.IO) {
            val allZones = zoneDao.getAllZones()
            val linkedZones = allZones.filter { zone ->
                val band = zone.resolvedRadarBand()
                zone.linkedCameraId == camera.id &&
                    (band == null || !AutoMuteIntelligenceEngine.isRadarBandProtected(band))
            }
            if (enabled) {
                if (pin.controlType != RoadControlType.TRAFFIC_LIGHT) return@withContext null
                val existingRule = (linkedZones.firstOrNull { it.resolvedRadarBand() == RadarBand.MRCD }
                    ?: linkedZones.firstOrNull())?.toGeoLockoutRule()
                val rule = LockoutEngine.buildTrafficLightRlcMrcdLockoutRule(
                    pin = pin,
                    camera = camera,
                    approachHeadingDeg = approachHeadingDeg,
                    existingRule = existingRule,
                    nowMs = nowMs
                ) ?: return@withContext null
                zoneDao.upsertZone(
                    AutoMuteZoneEntity.fromGeoLockoutRule(
                        rule = rule,
                        origin = AutoMuteOrigin.MANUAL_HEATMAP
                    )
                )
                cachedAutoMuteZones = zoneDao.getAllZones()
                rule
            } else {
                var removedAny = false
                for (zone in linkedZones) {
                    if (zone.suppressCameraCallout) {
                        zoneDao.deleteZone(zone.id)
                        removedAny = true
                    }
                }
                if (removedAny) {
                    cachedAutoMuteZones = zoneDao.getAllZones()
                }
                null
            }
        }
    }

    /**
     * Orphan-lockout cleanup invoked whenever a Traffic Light road control is switched to a
     * Stop Sign or deleted/tombstoned so no linked RLC + MRCD [GeoLockoutRule] remains active.
     */
    suspend fun cleanupOrphanedRlcLockoutsForRoadControl(
        lat: Double,
        lng: Double,
        cameras: List<TrafficCamera>,
        maxRadiusMeters: Double = LockoutEngine.TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS
    ): Int {
        if (!isValidCoordinate(lat, lng)) return 0
        val pinPt = LatLngPoint(lat, lng)
        val safeRadius = (if (maxRadiusMeters.isFinite()) maxRadiusMeters else LockoutEngine.TRAFFIC_LIGHT_RLC_LINK_RADIUS_METERS)
            .coerceIn(10.0, 250.0)
        val nearbyRlcCameraIds = cameras
            .asSequence()
            .filter { cam ->
                LockoutEngine.isRedLightOrCombinedCamera(cam) &&
                    isValidCoordinate(cam.lat, cam.lng) &&
                    AheadFilter.haversineMeters(pinPt, LatLngPoint(cam.lat, cam.lng)) <= safeRadius
            }
            .map { it.id }
            .toSet()

        return withContext(Dispatchers.IO) {
            val allZones = zoneDao.getAllZones()
            var removedCount = 0
            for (zone in allZones) {
                val band = zone.resolvedRadarBand()
                if (band != null && AutoMuteIntelligenceEngine.isRadarBandProtected(band)) continue
                if (!zone.suppressCameraCallout || zone.linkedCameraId.isNullOrBlank()) continue
                val matchesByCameraId = zone.linkedCameraId in nearbyRlcCameraIds
                val matchesBySpatialMrcdLink = band == RadarBand.MRCD &&
                    zone.mrcdConfirmed &&
                    isValidCoordinate(zone.lat, zone.lng) &&
                    AheadFilter.haversineMeters(pinPt, LatLngPoint(zone.lat, zone.lng)) <= safeRadius
                if (matchesByCameraId || matchesBySpatialMrcdLink) {
                    zoneDao.deleteZone(zone.id)
                    removedCount += 1
                }
            }
            if (removedCount > 0) {
                cachedAutoMuteZones = zoneDao.getAllZones()
            }
            removedCount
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

    suspend fun getAllGpsLossMuteZonesSnapshot(): List<GpsLossMuteZoneEntity> {
        return withContext(Dispatchers.IO) {
            gpsLossMuteZoneDao.getAllZones()
        }
    }

    fun observeGpsLossMuteZones(): Flow<List<GpsLossMuteZoneEntity>> =
        gpsLossMuteZoneDao.observeAllZones().distinctUntilChanged()

    suspend fun upsertGpsLossMuteZones(zones: List<GpsLossMuteZoneEntity>) {
        val valid = zones.filter { isValidCoordinate(it.entryLat, it.entryLng) }
        if (valid.isEmpty()) return
        withContext(Dispatchers.IO) {
            valid.chunked(500).forEach { chunk ->
                gpsLossMuteZoneDao.upsertZones(chunk)
            }
        }
    }

    fun observeTrafficCameras(): Flow<List<TrafficCameraEntity>> =
        trafficCameraDao.observeAllCameras().distinctUntilChanged()

    suspend fun getAllTrafficCamerasSnapshot(): List<TrafficCameraEntity> {
        return withContext(Dispatchers.IO) {
            trafficCameraDao.getAllCameras()
        }
    }

    suspend fun upsertTrafficCameras(cameras: List<TrafficCameraEntity>) {
        val valid = cameras.filter { isValidCoordinate(it.lat, it.lng) }
        if (valid.isEmpty()) return
        withContext(Dispatchers.IO) {
            valid.chunked(500).forEach { chunk ->
                trafficCameraDao.upsertCameras(chunk)
            }
        }
    }

    /**
     * Fetches Room v7 backup inputs according to [includeAutoLearnedAndCachedOsm]:
     * - Curated default (`false`): all GPS-loss mute zones, driver-curated road controls
     *   (`userLocked || userDeleted`), and non-OSM traffic cameras across both camera tables.
     * - Full backup (`true`): all rows across all backed-up Room v7 tables including passive
     *   auto-learned road controls and cached regional OSM Overpass cameras.
     */
    suspend fun fetchBackupSnapshot(
        includeAutoLearnedAndCachedOsm: Boolean = false
    ): RoomBackupSnapshot {
        return withContext(Dispatchers.IO) {
            val alerts = alertDao.getAllAlerts()
            val zones = zoneDao.getAllZones().also { cachedAutoMuteZones = it }
            val rejected = rejectedDao.getAllRejected()
            val gpsLossZones = gpsLossMuteZoneDao.getAllZones()
            val roadControls = if (includeAutoLearnedAndCachedOsm) {
                learnedRoadControlDao.getAll().filterNot { isLegacyPassiveCandidate(it) }
            } else {
                learnedRoadControlDao.getCuratedControls().filterNot { isLegacyPassiveCandidate(it) }
            }
            val trafficCameras = trafficCameraDao.getAllCameras().let { all ->
                if (includeAutoLearnedAndCachedOsm) {
                    all
                } else {
                    all.filterNot { HeatmapBackupCodec.isOsmOverpassSource(it.source) }
                }
            }
            val importedCameras = importedTrafficCameraDao.getAll().let { all ->
                if (includeAutoLearnedAndCachedOsm) {
                    all
                } else {
                    all.filterNot { HeatmapBackupCodec.isOsmOverpassSource(it.sourceLabel) }
                }
            }
            RoomBackupSnapshot(
                alerts = alerts,
                autoMuteZones = zones,
                rejectedSuggestions = rejected,
                gpsLossMuteZones = gpsLossZones,
                learnedRoadControls = roadControls,
                trafficCameras = trafficCameras,
                importedTrafficCameras = importedCameras,
                includeAutoLearnedAndCachedOsm = includeAutoLearnedAndCachedOsm
            )
        }
    }

    /**
     * Fetches the complete local Room v7 baseline across all backed-up tables so
     * [HeatmapBackupCodec.planMergeAndDeduplicate] deduplicates against every persisted local row.
     */
    suspend fun fetchFullRestoreBaseline(): RoomBackupSnapshot =
        fetchBackupSnapshot(includeAutoLearnedAndCachedOsm = true)

    /**
     * Applies all merged records in [plan] atomically inside a single Room transaction
     * without wiping any existing local records.
     */
    suspend fun applyMergedBackupPlan(plan: MergeBackupPlan) {
        upsertImportedRecords(
            alerts = plan.newAlerts,
            zones = plan.newZones,
            rejected = plan.newRejected,
            gpsLossZones = plan.newGpsLossZones,
            roadControls = plan.roadControlsToUpsert,
            trafficCameras = plan.newTrafficCameras,
            importedTrafficCameras = plan.newImportedTrafficCameras
        )
    }

    suspend fun upsertImportedRecords(
        alerts: List<AlertHistoryEntity>,
        zones: List<AutoMuteZoneEntity>,
        rejected: List<RejectedSuggestionEntity>,
        gpsLossZones: List<GpsLossMuteZoneEntity> = emptyList(),
        roadControls: List<LearnedRoadControlEntity> = emptyList(),
        trafficCameras: List<TrafficCameraEntity> = emptyList(),
        importedTrafficCameras: List<ImportedTrafficCameraEntity> = emptyList()
    ) {
        val validAlerts = alerts.filter { isValidCoordinate(it.lat, it.lng) }
        val validZones = zones.filter { isValidCoordinate(it.lat, it.lng) }
        val validGpsLossZones = gpsLossZones.filter { isValidCoordinate(it.entryLat, it.entryLng) }
        val validRoadControls = roadControls.filter { isValidCoordinate(it.latitude, it.longitude) }
        val validTrafficCameras = trafficCameras.filter { isValidCoordinate(it.lat, it.lng) }
        val validImportedCameras = importedTrafficCameras.filter { isValidCoordinate(it.latitude, it.longitude) }

        if (validAlerts.isEmpty() &&
            validZones.isEmpty() &&
            rejected.isEmpty() &&
            validGpsLossZones.isEmpty() &&
            validRoadControls.isEmpty() &&
            validTrafficCameras.isEmpty() &&
            validImportedCameras.isEmpty()
        ) {
            return
        }

        withContext(Dispatchers.IO) {
            database.withTransaction {
                if (validAlerts.isNotEmpty()) {
                    validAlerts.chunked(500).forEach { chunk ->
                        alertDao.upsertAlerts(chunk)
                    }
                }
                if (validZones.isNotEmpty()) {
                    validZones.chunked(500).forEach { chunk ->
                        zoneDao.upsertZones(chunk)
                    }
                }
                if (rejected.isNotEmpty()) {
                    rejected.chunked(500).forEach { chunk ->
                        rejectedDao.upsertRejectedBatch(chunk)
                    }
                }
                if (validGpsLossZones.isNotEmpty()) {
                    validGpsLossZones.chunked(500).forEach { chunk ->
                        gpsLossMuteZoneDao.upsertZones(chunk)
                    }
                }
                if (validRoadControls.isNotEmpty()) {
                    validRoadControls.chunked(500).forEach { chunk ->
                        learnedRoadControlDao.upsertAll(chunk)
                    }
                }
                if (validTrafficCameras.isNotEmpty()) {
                    validTrafficCameras.chunked(500).forEach { chunk ->
                        trafficCameraDao.upsertCameras(chunk)
                    }
                }
                if (validImportedCameras.isNotEmpty()) {
                    importedTrafficCameraDao.upsertAll(validImportedCameras)
                }
            }
            if (validZones.isNotEmpty()) {
                cachedAutoMuteZones = zoneDao.getAllZones()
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

    suspend fun getCuratedLearnedRoadControlsSnapshot(): List<LearnedRoadControlEntity> =
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.getCuratedControls()
                .filterNot { isLegacyPassiveCandidate(it) }
        }

    /**
     * Resolves a manual road-control placement within `25.0 m` against existing Room rows:
     * returns an existing active override without duplicating, resurrects a matching tombstone
     * in place, or inserts a new 0-pass manual override (`userLocked = true`, `userDeleted = false`,
     * `status = STATUS_CONFIRMED`, `stopCount = 0`, `passThroughCount = 0`).
     */
    suspend fun insertOrResolveManualRoadControl(
        controlType: RoadControlType,
        latitude: Double,
        longitude: Double,
        roadName: String? = null,
        headingDeg: Double? = null,
        nowMs: Long = clock()
    ): ManualRoadControlResolution? {
        if (!isValidCoordinate(latitude, longitude)) return null
        return withContext(Dispatchers.IO) {
            val existing = learnedRoadControlDao.getAll()
            val resolution = resolveManualRoadControlInsert(
                existing = existing,
                controlType = controlType,
                latitude = latitude,
                longitude = longitude,
                roadName = roadName,
                headingDeg = headingDeg,
                nowMs = nowMs
            )
            if (resolution.action != ManualRoadControlAction.MATCHED_EXISTING_ACTIVE) {
                learnedRoadControlDao.upsert(resolution.entity)
            }
            resolution
        }
    }

    /**
     * Purges ONLY legacy passive `CANDIDATE` rows (`status == STATUS_CANDIDATE && !userLocked && !userDeleted`)
     * using existing Room v7 DAO methods (`getAll()` + `deleteById(id)`), strictly preserving all
     * `CONFIRMED`, `USER_LOCKED`, `userDeleted` tombstones, and linked RLC/MRCD lockouts.
     */
    suspend fun purgeStaleCandidateRoadControls(): Int {
        return withContext(Dispatchers.IO) {
            val staleCandidates = learnedRoadControlDao.getAll()
                .filter { isLegacyPassiveCandidate(it) }
            if (staleCandidates.isEmpty()) return@withContext 0
            for (entity in staleCandidates) {
                learnedRoadControlDao.deleteById(entity.id)
            }
            staleCandidates.size
        }
    }

    suspend fun upsertLearnedRoadControl(entity: LearnedRoadControlEntity) {
        if (!isValidCoordinate(entity.latitude, entity.longitude)) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.upsert(entity)
        }
    }

    suspend fun upsertLearnedRoadControls(entities: List<LearnedRoadControlEntity>) {
        val valid = entities.filter { isValidCoordinate(it.latitude, it.longitude) }
        if (valid.isEmpty()) return
        withContext(Dispatchers.IO) {
            valid.chunked(500).forEach { chunk ->
                learnedRoadControlDao.upsertAll(chunk)
            }
        }
    }

    suspend fun updateRoadControlStatus(
        id: String,
        status: String,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            when {
                status.equals(LearnedRoadControlEntity.STATUS_CONFIRMED, ignoreCase = true) ->
                    learnedRoadControlDao.confirmAndLock(id, updatedAtMs)
                status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true) ->
                    learnedRoadControlDao.markUserDeleted(id, updatedAtMs)
                else ->
                    learnedRoadControlDao.updateStatus(id, status, updatedAtMs)
            }
        }
    }

    suspend fun updateRoadControlType(
        id: String,
        controlType: String,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.switchTypeAndLock(id, controlType, updatedAtMs)
        }
    }

    suspend fun confirmAndLockRoadControl(
        id: String,
        fallbackControlType: String? = null,
        fallbackLatitude: Double? = null,
        fallbackLongitude: Double? = null,
        fallbackRoadName: String? = null,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            val updated = learnedRoadControlDao.confirmAndLock(id, updatedAtMs)
            if (updated == 0 &&
                fallbackLatitude != null &&
                fallbackLongitude != null &&
                isValidCoordinate(fallbackLatitude, fallbackLongitude)
            ) {
                learnedRoadControlDao.upsert(
                    LearnedRoadControlEntity(
                        id = id,
                        controlType = fallbackControlType ?: LearnedRoadControlEntity.TYPE_STOP_SIGN,
                        latitude = fallbackLatitude,
                        longitude = fallbackLongitude,
                        roadName = fallbackRoadName?.takeIf { it.isNotBlank() },
                        stopCount = 1,
                        passThroughCount = 0,
                        avgStopDurationMs = 0L,
                        distinctTripIdsCsv = "user_locked",
                        status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                        createdAtMs = updatedAtMs,
                        lastSeenAtMs = updatedAtMs,
                        userLocked = true,
                        userDeleted = false
                    )
                )
            }
        }
    }

    suspend fun switchRoadControlTypeAndLock(
        id: String,
        targetControlType: String,
        fallbackLatitude: Double? = null,
        fallbackLongitude: Double? = null,
        fallbackRoadName: String? = null,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            val updated = learnedRoadControlDao.switchTypeAndLock(id, targetControlType, updatedAtMs)
            if (updated == 0 &&
                fallbackLatitude != null &&
                fallbackLongitude != null &&
                isValidCoordinate(fallbackLatitude, fallbackLongitude)
            ) {
                learnedRoadControlDao.upsert(
                    LearnedRoadControlEntity(
                        id = id,
                        controlType = targetControlType,
                        latitude = fallbackLatitude,
                        longitude = fallbackLongitude,
                        roadName = fallbackRoadName?.takeIf { it.isNotBlank() },
                        stopCount = 1,
                        passThroughCount = 0,
                        avgStopDurationMs = 0L,
                        distinctTripIdsCsv = "user_locked",
                        status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                        createdAtMs = updatedAtMs,
                        lastSeenAtMs = updatedAtMs,
                        userLocked = true,
                        userDeleted = false
                    )
                )
            }
        }
    }

    suspend fun tombstoneRoadControl(
        id: String,
        fallbackControlType: String? = null,
        fallbackLatitude: Double? = null,
        fallbackLongitude: Double? = null,
        fallbackRoadName: String? = null,
        updatedAtMs: Long = clock()
    ) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            val updated = learnedRoadControlDao.markUserDeleted(id, updatedAtMs)
            if (updated == 0 &&
                fallbackLatitude != null &&
                fallbackLongitude != null &&
                isValidCoordinate(fallbackLatitude, fallbackLongitude)
            ) {
                learnedRoadControlDao.upsert(
                    LearnedRoadControlEntity(
                        id = id,
                        controlType = fallbackControlType ?: LearnedRoadControlEntity.TYPE_STOP_SIGN,
                        latitude = fallbackLatitude,
                        longitude = fallbackLongitude,
                        roadName = fallbackRoadName?.takeIf { it.isNotBlank() },
                        stopCount = 0,
                        passThroughCount = 0,
                        avgStopDurationMs = 0L,
                        distinctTripIdsCsv = "",
                        status = LearnedRoadControlEntity.STATUS_DISMISSED,
                        createdAtMs = updatedAtMs,
                        lastSeenAtMs = updatedAtMs,
                        userLocked = true,
                        userDeleted = true
                    )
                )
            }
        }
    }

    suspend fun deleteRoadControl(id: String) {
        if (id.isBlank()) return
        withContext(Dispatchers.IO) {
            learnedRoadControlDao.deleteById(id)
        }
    }

    suspend fun clearAllLearnedRoadControls(
        remainingOsmTrafficLights: List<CachedOsmRoadControl> = emptyList(),
        mergedCameras: List<TrafficCamera> = emptyList()
    ): Int {
        val orphanTargets = withContext(Dispatchers.IO) {
            val existingLocal = learnedRoadControlDao.getAll()
            learnedRoadControlDao.deleteAll()
            selectOrphanedRlcCleanupTargetsForReset(
                localControlsBeingCleared = existingLocal,
                remainingOsmTrafficLights = remainingOsmTrafficLights,
                mergedCameras = mergedCameras
            )
        }
        var removedCount = 0
        for (target in orphanTargets) {
            removedCount += cleanupOrphanedRlcLockoutsForRoadControl(
                lat = target.lat,
                lng = target.lng,
                cameras = mergedCameras
            )
        }
        return removedCount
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

    suspend fun upsertImportedCameras(cameras: List<ImportedTrafficCameraEntity>) {
        val valid = cameras.filter { isValidCoordinate(it.latitude, it.longitude) }
        if (valid.isEmpty()) return
        withContext(Dispatchers.IO) {
            importedTrafficCameraDao.upsertAll(valid)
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

    // -------------------------------------------------------------------------
    // Share Intel Mode (Tile Summaries, Export, Import, 1-Tap Remove, Sidecars)
    // -------------------------------------------------------------------------

    fun resolveIntelFilesDir(overrideFilesDir: File? = null): File? =
        overrideFilesDir ?: appContext?.filesDir

    fun loadIntelSharePrefs(filesDir: File? = null): IntelSharePrefs {
        val dir = resolveIntelFilesDir(filesDir)
            ?: return IntelSharePrefs(
                contributorHandle = IntelPackCodec.generateScoutHandle(),
                exportAnonymously = false
            )
        return IntelPackCodec.loadIntelSharePrefs(IntelPackCodec.intelSharePrefsFile(dir))
    }

    fun saveIntelSharePrefs(prefs: IntelSharePrefs, filesDir: File? = null): Boolean {
        val dir = resolveIntelFilesDir(filesDir) ?: return false
        return IntelPackCodec.saveIntelSharePrefs(IntelPackCodec.intelSharePrefsFile(dir), prefs)
    }

    fun loadImportedIntelPacks(filesDir: File? = null): List<ImportedIntelPackRecord> {
        val dir = resolveIntelFilesDir(filesDir) ?: return emptyList()
        return IntelPackCodec.loadImportedPackManifest(IntelPackCodec.importedPacksFile(dir))
    }

    fun loadImportedIntelSuggestions(filesDir: File? = null): List<ImportedIntelSuggestionRecord> {
        val dir = resolveIntelFilesDir(filesDir) ?: return emptyList()
        return IntelPackCodec.loadImportedIntelSuggestions(IntelPackCodec.importedSuggestionsFile(dir))
    }

    fun dismissImportedIntelSuggestion(
        suggestionIdOrFingerprint: String,
        filesDir: File? = null
    ): List<ImportedIntelSuggestionRecord> {
        val dir = resolveIntelFilesDir(filesDir) ?: return emptyList()
        return IntelPackCodec.removeImportedIntelSuggestionById(
            file = IntelPackCodec.importedSuggestionsFile(dir),
            suggestionIdOrFingerprint = suggestionIdOrFingerprint
        )
    }

    suspend fun computeExportableIntelTileSummaries(): List<IntelTileCountSummary> {
        return withContext(Dispatchers.IO) {
            val alerts = alertDao.getAllAlerts()
            val zones = zoneDao.getAllZones().also { cachedAutoMuteZones = it }
            val roadControls = learnedRoadControlDao.getCuratedControls()
            val trafficCameras = trafficCameraDao.getAllCameras()
            val importedCameras = importedTrafficCameraDao.getAll()
            computeIntelTileCountSummaries(
                alertHistory = alerts,
                autoMuteZones = zones,
                roadControls = roadControls,
                trafficCameras = trafficCameras,
                importedCameras = importedCameras
            )
        }
    }

    suspend fun exportIntelPackJson(
        options: IntelPackExportOptions
    ): Pair<IntelPackDocument, String> {
        return withContext(Dispatchers.IO) {
            val alerts = if (options.includeHotspots || options.includeCameras) {
                alertDao.getAllAlerts()
            } else {
                emptyList()
            }
            val zones = if (options.includeLockouts || options.includeCameras) {
                zoneDao.getAllZones().also { cachedAutoMuteZones = it }
            } else {
                emptyList()
            }
            val roadControls = if (options.includeRoadControls) {
                learnedRoadControlDao.getCuratedControls()
            } else {
                emptyList()
            }
            val trafficCameras = if (options.includeCameras) {
                trafficCameraDao.getAllCameras()
            } else {
                emptyList()
            }
            val importedCameras = if (options.includeCameras) {
                importedTrafficCameraDao.getAll()
            } else {
                emptyList()
            }
            val document = IntelPackCodec.buildPackDocument(
                options = options,
                alertHistory = alerts,
                autoMuteZones = zones,
                roadControls = roadControls,
                trafficCameras = trafficCameras,
                importedCameras = importedCameras
            )
            val json = IntelPackCodec.encodePackJson(document)
            document to json
        }
    }

    suspend fun importIntelPack(
        document: IntelPackDocument,
        options: IntelPackImportOptions = IntelPackImportOptions(),
        filesDir: File? = null
    ): IntelPackImportResult {
        return withContext(Dispatchers.IO) {
            val existingAlerts = alertDao.getAllAlerts()
            val existingZones = zoneDao.getAllZones()
            val existingRoadControls = learnedRoadControlDao.getAll()
            val existingImportedCameras = importedTrafficCameraDao.getAll()
            val existingTrafficCameras = trafficCameraDao.getAllCameras()

            val plan = planIntelPackImport(
                document = document,
                options = options,
                existingAlerts = existingAlerts,
                existingZones = existingZones,
                existingRoadControls = existingRoadControls,
                existingImportedCameras = existingImportedCameras,
                existingTrafficCameras = existingTrafficCameras,
                nowMs = clock()
            )

            database.withTransaction {
                if (plan.alertIdsToDelete.isNotEmpty()) {
                    plan.alertIdsToDelete.chunked(500).forEach { chunk ->
                        alertDao.deleteAlertsByIds(chunk)
                    }
                }
                for (zoneId in plan.zoneIdsToDelete) {
                    zoneDao.deleteZone(zoneId)
                }
                for (rcId in plan.roadControlIdsToDelete) {
                    learnedRoadControlDao.deleteById(rcId)
                }
                if (plan.importedCameraIdsToDelete.isNotEmpty()) {
                    val deleteSet = plan.importedCameraIdsToDelete.toSet()
                    val surviving = importedTrafficCameraDao.getAll()
                        .filterNot { it.id in deleteSet }
                    importedTrafficCameraDao.replaceAll(surviving)
                }

                if (plan.alertsToUpsert.isNotEmpty()) {
                    plan.alertsToUpsert.chunked(500).forEach { chunk ->
                        alertDao.upsertAlerts(chunk)
                    }
                }
                if (plan.zonesToUpsert.isNotEmpty()) {
                    val safeZones = plan.zonesToUpsert.filter { zone ->
                        val band = zone.resolvedRadarBand()
                        band != null && LockoutEngine.isIntelPackLockoutBandAllowed(band)
                    }
                    safeZones.chunked(500).forEach { chunk ->
                        zoneDao.upsertZones(chunk)
                    }
                }
                if (plan.roadControlsToUpsert.isNotEmpty()) {
                    plan.roadControlsToUpsert.chunked(500).forEach { chunk ->
                        learnedRoadControlDao.upsertAll(chunk)
                    }
                }
                if (plan.importedCamerasToUpsert.isNotEmpty()) {
                    importedTrafficCameraDao.upsertAll(plan.importedCamerasToUpsert)
                }
            }

            if (plan.zonesToUpsert.isNotEmpty() || plan.zoneIdsToDelete.isNotEmpty()) {
                cachedAutoMuteZones = zoneDao.getAllZones()
            }

            val resolvedDir = resolveIntelFilesDir(filesDir)
            if (resolvedDir != null) {
                val suggestionsFile = IntelPackCodec.importedSuggestionsFile(resolvedDir)
                if (plan.suggestionsToPersist.isNotEmpty() || plan.overwriteSuggestionTileIds.isNotEmpty()) {
                    IntelPackCodec.upsertImportedIntelSuggestions(
                        file = suggestionsFile,
                        newRecords = plan.suggestionsToPersist,
                        replacePackId = plan.packId,
                        overwriteTileIds = plan.overwriteSuggestionTileIds
                    )
                } else {
                    IntelPackCodec.removeImportedIntelSuggestionsByPack(
                        file = suggestionsFile,
                        packId = plan.packId
                    )
                }
                IntelPackCodec.upsertImportedPackRecord(
                    file = IntelPackCodec.importedPacksFile(resolvedDir),
                    record = plan.manifestRecord
                )
            }

            plan.toImportResult()
        }
    }

    /**
     * 1-tap **Remove Imported Pack**: deletes only the entities tracked in
     * `imported_intel_packs.json` for [packId] across Room v7 tables and the sidecar
     * suggestion queue, leaving all personal local records intact.
     */
    suspend fun removeImportedIntelPack(
        packId: String,
        filesDir: File? = null
    ): ImportedIntelPackRecord? {
        val cleanPackId = packId.trim()
        if (cleanPackId.isEmpty()) return null
        val resolvedDir = resolveIntelFilesDir(filesDir) ?: return null
        return withContext(Dispatchers.IO) {
            val manifestFile = IntelPackCodec.importedPacksFile(resolvedDir)
            val record = IntelPackCodec.loadImportedPackManifest(manifestFile)
                .firstOrNull { it.packId == cleanPackId }
                ?: return@withContext null

            database.withTransaction {
                if (record.importedHotspotIds.isNotEmpty()) {
                    record.importedHotspotIds.chunked(500).forEach { chunk ->
                        alertDao.deleteAlertsByIds(chunk)
                    }
                }
                for (zoneId in record.importedLockoutIds) {
                    zoneDao.deleteZone(zoneId)
                }
                for (rcId in record.importedRoadControlIds) {
                    learnedRoadControlDao.deleteById(rcId)
                }
                if (record.importedCameraIds.isNotEmpty()) {
                    val camIdSet = record.importedCameraIds.toSet()
                    val remaining = importedTrafficCameraDao.getAll()
                        .filterNot { it.id in camIdSet }
                    importedTrafficCameraDao.replaceAll(remaining)
                }
            }

            if (record.importedLockoutIds.isNotEmpty()) {
                cachedAutoMuteZones = zoneDao.getAllZones()
            }

            IntelPackCodec.removeImportedIntelSuggestionsByPack(
                file = IntelPackCodec.importedSuggestionsFile(resolvedDir),
                packId = cleanPackId
            )
            IntelPackCodec.removeImportedPackRecord(manifestFile, cleanPackId).first
        }
    }
}

