package com.example.heatmap

import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.TrafficCameraEntity
import com.example.lockout.LockoutEngine
import com.example.service.MiniJsonParser
import com.example.state.Bogey
import com.example.state.RadarBand
import com.example.state.RoadControlType
import com.example.state.TrafficCameraType
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Canonical key for a fixed `0.25° × 0.25°` global Share Intel Mode grid tile.
 * Format: `T_<latIndex>_<lonIndex>` where `latIndex = floor(lat / 0.25)` and
 * `lonIndex = floor(lon / 0.25)`.
 */
data class IntelTileKey(
    val latIndex: Int,
    val lonIndex: Int
) : Comparable<IntelTileKey> {
    val tileId: String
        get() = "T_${latIndex}_${lonIndex}"

    fun bounds(): IntelTileBounds = IntelPackCodec.tileBounds(this)

    override fun compareTo(other: IntelTileKey): Int {
        val latCmp = latIndex.compareTo(other.latIndex)
        return if (latCmp != 0) latCmp else lonIndex.compareTo(other.lonIndex)
    }
}

/**
 * Geographic bounding box for a `0.25° × 0.25°` [IntelTileKey].
 */
data class IntelTileBounds(
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double
) {
    val centerLat: Double
        get() = (minLat + maxLat) * 0.5

    val centerLon: Double
        get() = (minLon + maxLon) * 0.5

    fun contains(lat: Double, lon: Double): Boolean {
        if (!lat.isFinite() || !lon.isFinite()) return false
        val latOk = if (maxLat >= 90.0) lat in minLat..maxLat else (lat >= minLat && lat < maxLat)
        val lonOk = if (maxLon >= 180.0) lon in minLon..maxLon else (lon >= minLon && lon < maxLon)
        return latOk && lonOk
    }
}

enum class IntelImportMode {
    MERGE,
    OVERWRITE_TILES
}

enum class IntelLockoutTrust {
    SEND_TO_SUGGESTIONS,
    ADD_AS_ACTIVE
}

enum class IntelConflictRule {
    KEEP_MINE,
    PREFER_IMPORTED
}

data class IntelRadarHotspotDto(
    val band: RadarBand,
    val frequencyMhz: Int? = null,
    val lat: Double,
    val lon: Double,
    val hitCount: Int = 1,
    val month: String,
    val mrcdConfirmed: Boolean = false
)

data class IntelLockoutDto(
    val band: RadarBand,
    val frequencyMhz: Int? = null,
    val lat: Double,
    val lon: Double,
    val radiusMeters: Double = 180.0,
    val bearingDeg: Double? = null,
    val matchHeading: Boolean = false,
    val roadName: String = "",
    val month: String
)

data class IntelRoadControlDto(
    val controlType: RoadControlType,
    val lat: Double,
    val lon: Double,
    val roadName: String = "",
    val month: String
)

data class IntelTrafficCameraDto(
    val cameraType: TrafficCameraType,
    val lat: Double,
    val lon: Double,
    val roadName: String = "",
    val month: String
)

data class IntelTilePayload(
    val hotspots: List<IntelRadarHotspotDto> = emptyList(),
    val lockouts: List<IntelLockoutDto> = emptyList(),
    val roadControls: List<IntelRoadControlDto> = emptyList(),
    val cameras: List<IntelTrafficCameraDto> = emptyList()
) {
    val totalItemCount: Int
        get() = hotspots.size + lockouts.size + roadControls.size + cameras.size

    fun isEmpty(): Boolean = totalItemCount == 0
}

data class IntelPackDocument(
    val schemaVersion: Int = IntelPackCodec.CURRENT_SCHEMA_VERSION,
    val packId: String,
    val createdMonth: String,
    val contributorHandle: String,
    val regionTags: List<String> = emptyList(),
    val tiles: Map<String, IntelTilePayload> = emptyMap(),
    val strippedProtectedLockoutCount: Int = 0
)

data class IntelPackExportOptions(
    val selectedTileIds: Set<String>,
    val includeHotspots: Boolean = true,
    val includeLockouts: Boolean = true,
    val includeRoadControls: Boolean = true,
    val includeCameras: Boolean = true,
    val contributorHandle: String = IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE,
    val exportAnonymously: Boolean = false,
    val regionTags: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val packId: String? = null
)

data class IntelPackImportOptions(
    val importMode: IntelImportMode = IntelImportMode.MERGE,
    val lockoutTrust: IntelLockoutTrust = IntelLockoutTrust.SEND_TO_SUGGESTIONS,
    val conflictRule: IntelConflictRule = IntelConflictRule.KEEP_MINE,
    val includeHotspots: Boolean = true,
    val includeLockouts: Boolean = true,
    val includeRoadControls: Boolean = true,
    val includeCameras: Boolean = true,
    val selectedTileIds: Set<String>? = null
)

data class IntelPackPreviewSummary(
    val packId: String,
    val schemaVersion: Int,
    val contributorHandle: String,
    val createdMonth: String,
    val regionTags: List<String>,
    val tileIds: List<String>,
    val tileCount: Int,
    val hotspotCount: Int,
    val lockoutCount: Int,
    val roadControlCount: Int,
    val cameraCount: Int,
    val blockedProtectedLockoutCount: Int
) {
    val totalItemCount: Int
        get() = hotspotCount + lockoutCount + roadControlCount + cameraCount
}

/**
 * Sidecar manifest record persisted in `filesDir/imported_intel_packs.json` for 1-tap
 * **Remove Imported Pack** without altering the Room v7 schema.
 */
data class ImportedIntelPackRecord(
    val packId: String,
    val contributorHandle: String,
    val createdMonth: String,
    val regionTags: List<String> = emptyList(),
    val importedAtMs: Long,
    val tileIds: List<String> = emptyList(),
    val importMode: IntelImportMode = IntelImportMode.MERGE,
    val lockoutTrust: IntelLockoutTrust = IntelLockoutTrust.SEND_TO_SUGGESTIONS,
    val conflictRule: IntelConflictRule = IntelConflictRule.KEEP_MINE,
    val importedHotspotIds: List<String> = emptyList(),
    val importedLockoutIds: List<String> = emptyList(),
    val importedSuggestedLockoutIds: List<String> = emptyList(),
    val importedRoadControlIds: List<String> = emptyList(),
    val importedCameraIds: List<String> = emptyList(),
    val blockedProtectedLockoutCount: Int = 0
)

/**
 * Local contributor identity preferences stored in `filesDir/intel_share_prefs.json`.
 */
data class IntelSharePrefs(
    val contributorHandle: String,
    val exportAnonymously: Boolean = false
)

/**
 * Per-tile exportable ground-truth item count summary for the fixed `0.25° × 0.25°` tile grid.
 */
data class IntelTileCountSummary(
    val tileId: String,
    val bounds: IntelTileBounds,
    val hotspotCount: Int = 0,
    val lockoutCount: Int = 0,
    val roadControlCount: Int = 0,
    val cameraCount: Int = 0
) {
    val totalCount: Int
        get() = hotspotCount + lockoutCount + roadControlCount + cameraCount
}

/**
 * Structured outcome returned by importing a Share Intel Mode pack.
 */
data class IntelPackImportResult(
    val packId: String,
    val contributorHandle: String,
    val createdMonth: String,
    val tileIds: List<String>,
    val importMode: IntelImportMode,
    val lockoutTrust: IntelLockoutTrust,
    val conflictRule: IntelConflictRule,
    val hotspotsImported: Int = 0,
    val lockoutsActivated: Int = 0,
    val lockoutsSuggested: Int = 0,
    val roadControlsImported: Int = 0,
    val camerasImported: Int = 0,
    val skippedConflicts: Int = 0,
    val overwrittenCount: Int = 0,
    val blockedProtectedLockouts: Int = 0,
    val manifestRecord: ImportedIntelPackRecord
) {
    val totalImportedCount: Int
        get() = hotspotsImported + lockoutsActivated + lockoutsSuggested + roadControlsImported + camerasImported

    fun summaryMessage(): String {
        val parts = ArrayList<String>(5)
        if (hotspotsImported > 0) parts.add("$hotspotsImported hotspot(s)")
        if (lockoutsActivated > 0) parts.add("$lockoutsActivated active lockout(s)")
        if (lockoutsSuggested > 0) parts.add("$lockoutsSuggested suggested lockout(s)")
        if (roadControlsImported > 0) parts.add("$roadControlsImported road control(s)")
        if (camerasImported > 0) parts.add("$camerasImported camera(s)")
        val importedText = if (parts.isEmpty()) "0 new items" else parts.joinToString(", ")
        val suffix = buildString {
            if (overwrittenCount > 0) append(" • $overwrittenCount overwritten")
            if (skippedConflicts > 0) append(" • $skippedConflicts kept local")
            if (blockedProtectedLockouts > 0) append(" • $blockedProtectedLockouts Ka/Laser/POP blocked")
        }
        return "Imported $importedText from $contributorHandle (${tileIds.size} tile(s))$suffix"
    }
}

/**
 * Sidecar suggestion queue record persisted in `filesDir/imported_intel_suggestions.json`
 * when a pack is imported with [IntelLockoutTrust.SEND_TO_SUGGESTIONS] (zero Room v7 changes).
 */
data class ImportedIntelSuggestionRecord(
    val suggestionId: String,
    val packId: String,
    val contributorHandle: String,
    val band: RadarBand,
    val frequencyMhz: Int? = null,
    val lat: Double,
    val lon: Double,
    val radiusMeters: Double = 180.0,
    val bearingDeg: Double? = null,
    val matchHeading: Boolean = false,
    val roadName: String = "",
    val month: String,
    val importedAtMs: Long = 0L
) {
    val fingerprintKey: String
        get() {
            val freqToken = frequencyMhz?.toString() ?: "any"
            val latBucket = (lat * 1_000.0).roundToLong()
            val lonBucket = (lon * 1_000.0).roundToLong()
            return "intel_sug_${band.name}_${freqToken}_${latBucket}_${lonBucket}"
        }

    fun toAutoMuteSuggestion(): AutoMuteSuggestion? {
        if (band == RadarBand.UNKNOWN || !LockoutEngine.isIntelPackLockoutBandAllowed(band)) {
            return null
        }
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            return null
        }
        val freqGhz = Bogey.mhzToGhz(frequencyMhz)
        val cleanRadius = radiusMeters.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(40.0, 600.0) ?: 180.0
        val cleanBearing = bearingDeg?.takeIf { it.isFinite() }
        val cleanHandle = IntelPackCodec.sanitizeContributorHandle(
            contributorHandle,
            IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE
        )
        val cleanRoad = roadName.ifBlank { "${band.displayName} Shared Lockout" }
        val lastSeen = importedAtMs.takeIf { it > 0L } ?: IntelPackCodec.yearMonthToEpochMs(month)
        return AutoMuteSuggestion(
            id = suggestionId,
            fingerprintKey = fingerprintKey,
            centerLat = lat,
            centerLng = lon,
            roadName = cleanRoad,
            band = band,
            frequencyGhz = freqGhz,
            hitCount = 1,
            distinctPasses = 1,
            avgPeakBars = 1.0,
            maxPeakBars = 1,
            spanDays = 1,
            recommendedRadiusMeters = cleanRadius,
            confidencePercent = 85,
            reasonSummary = "Shared Intel • $cleanHandle ($month)",
            lastSeenMs = lastSeen,
            bearingDeg = cleanBearing,
            matchHeading = matchHeading && cleanBearing != null,
            suppressCameraCallout = false,
            linkedCameraId = null,
            mrcdConfirmed = false
        )
    }
}

/**
 * Pure-JVM, zero-`org.json` Share Intel Mode codec, `0.25° × 0.25°` global tile grid,
 * ground-truth & privacy scrubber, and atomic `filesDir` sidecar manifest/prefs store.
 *
 * Hard safety invariants:
 * - Zero `org.json` imports; uses [MiniJsonParser] and hand-rolled JSON builders.
 * - Timestamps are coarsened strictly to UTC `"YYYY-MM"` (never day/hour/minute/second).
 * - Imported and exported lockouts strictly drop `Ka`, `Laser`, and `POP` bands via
 *   [LockoutEngine.isIntelPackLockoutBandAllowed].
 * - Road controls export ONLY `userLocked && !userDeleted` overrides (never OSM, CANDIDATE,
 *   tombstones, or DISMISSED rows).
 * - Traffic cameras export ONLY `mrcdConfirmed == true` validated cameras (never raw OSM/API dumps).
 * - Explicitly omits breadcrumbs, `gps_loss_mute_zones` (garages), Home/Work pins, vehicle
 *   profiles, and API keys.
 */
object IntelPackCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 1
    const val TILE_SIZE_DEG: Double = 0.25
    const val MAX_SELECTED_TILES: Int = 20

    const val IMPORTED_INTEL_PACKS_FILENAME: String = "imported_intel_packs.json"
    const val IMPORTED_INTEL_SUGGESTIONS_FILENAME: String = "imported_intel_suggestions.json"
    const val INTEL_SHARE_PREFS_FILENAME: String = "intel_share_prefs.json"
    const val ANONYMOUS_CONTRIBUTOR_HANDLE: String = "Anonymous"

    private const val MIN_LAT_INDEX: Int = -360
    private const val MAX_LAT_INDEX: Int = 359
    private const val MIN_LON_INDEX: Int = -720
    private const val MAX_LON_INDEX: Int = 719
    private const val MAX_HANDLE_LENGTH: Int = 32
    private const val MAX_REGION_TAGS: Int = 12
    private const val MAX_REGION_TAG_LENGTH: Int = 40
    private const val MAX_ROAD_NAME_LENGTH: Int = 96
    private const val MAX_EPOCH_MS: Long = 4_102_444_800_000L // 2100-01-01T00:00:00Z
    private const val SCOUT_ALPHABET: String = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val YEAR_MONTH_REGEX = Regex("""^(\d{4})-(0[1-9]|1[0-2])""")

    // -------------------------------------------------------------------------
    // 0.25° × 0.25° Global Tile Grid
    // -------------------------------------------------------------------------

    fun tileKeyFor(lat: Double, lon: Double): IntelTileKey {
        require(lat.isFinite() && lon.isFinite()) {
            "Coordinates must be finite: lat=$lat, lon=$lon"
        }
        val clampedLat = lat.coerceIn(-90.0, 90.0)
        val clampedLon = lon.coerceIn(-180.0, 180.0)
        val latIdx = floor(clampedLat / TILE_SIZE_DEG).toInt().coerceIn(MIN_LAT_INDEX, MAX_LAT_INDEX)
        val lonIdx = floor(clampedLon / TILE_SIZE_DEG).toInt().coerceIn(MIN_LON_INDEX, MAX_LON_INDEX)
        return IntelTileKey(latIndex = latIdx, lonIndex = lonIdx)
    }

    fun tileBounds(key: IntelTileKey): IntelTileBounds {
        val clampedLatIdx = key.latIndex.coerceIn(MIN_LAT_INDEX, MAX_LAT_INDEX)
        val clampedLonIdx = key.lonIndex.coerceIn(MIN_LON_INDEX, MAX_LON_INDEX)
        return IntelTileBounds(
            minLat = clampedLatIdx * TILE_SIZE_DEG,
            maxLat = (clampedLatIdx + 1) * TILE_SIZE_DEG,
            minLon = clampedLonIdx * TILE_SIZE_DEG,
            maxLon = (clampedLonIdx + 1) * TILE_SIZE_DEG
        )
    }

    fun parseTileId(tileId: String): IntelTileKey? {
        val trimmed = tileId.trim()
        if (!trimmed.startsWith("T_")) return null
        val parts = trimmed.split('_')
        if (parts.size != 3 || parts[0] != "T") return null
        val latIdx = parts[1].toIntOrNull() ?: return null
        val lonIdx = parts[2].toIntOrNull() ?: return null
        if (latIdx !in MIN_LAT_INDEX..MAX_LAT_INDEX) return null
        if (lonIdx !in MIN_LON_INDEX..MAX_LON_INDEX) return null
        return IntelTileKey(latIndex = latIdx, lonIndex = lonIdx)
    }

    fun normalizeSelectedTileIds(tileIds: Collection<String>): List<String> {
        if (tileIds.isEmpty()) return emptyList()
        val parsed = LinkedHashSet<IntelTileKey>()
        for (raw in tileIds) {
            val key = parseTileId(raw) ?: continue
            parsed.add(key)
        }
        return parsed.sorted().take(MAX_SELECTED_TILES).map { it.tileId }
    }

    // -------------------------------------------------------------------------
    // Privacy Timestamp Coarsening & Ground-Truth Scrubbers
    // -------------------------------------------------------------------------

    /**
     * Coarsens an epoch millisecond timestamp strictly to UTC `"YYYY-MM"`.
     * Never emits day, hour, minute, or second precision.
     */
    fun coarsenTimestampToYearMonth(epochMs: Long): String {
        val safeEpochMs = epochMs.coerceIn(0L, MAX_EPOCH_MS)
        val utc = Instant.ofEpochMilli(safeEpochMs).atOffset(ZoneOffset.UTC)
        return String.format(Locale.US, "%04d-%02d", utc.year, utc.monthValue)
    }

    /**
     * Validates or truncates any string timestamp to strict `"YYYY-MM"` format,
     * falling back to [coarsenTimestampToYearMonth] of [fallbackEpochMs].
     */
    fun sanitizeYearMonth(raw: String?, fallbackEpochMs: Long = 0L): String {
        val trimmed = raw?.trim().orEmpty()
        val match = YEAR_MONTH_REGEX.find(trimmed)
        if (match != null) {
            return "${match.groupValues[1]}-${match.groupValues[2]}"
        }
        return coarsenTimestampToYearMonth(fallbackEpochMs)
    }

    /**
     * Converts a coarsened `"YYYY-MM"` string to UTC midnight on the 1st of that month.
     */
    fun yearMonthToEpochMs(yearMonth: String): Long {
        val clean = sanitizeYearMonth(yearMonth, fallbackEpochMs = 0L)
        val year = clean.substring(0, 4).toIntOrNull() ?: 1970
        val month = clean.substring(5, 7).toIntOrNull()?.coerceIn(1, 12) ?: 1
        return runCatching {
            LocalDate.of(year, month, 1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        }.getOrDefault(0L)
    }

    fun isEligibleHotspotForExport(entity: AlertHistoryEntity): Boolean {
        if (entity.alertSource() != AlertSource.RADAR) return false
        if (entity.excludedWeakSignal || entity.isBsmFlagged) return false
        val band = parseRadarBand(entity.radarBand) ?: return false
        if (band == RadarBand.UNKNOWN) return false
        return isValidLatLon(entity.lat, entity.lng)
    }

    fun isEligibleLockoutForExport(entity: AutoMuteZoneEntity): Boolean {
        if (!entity.enabled) return false
        if (entity.alertSource() != AlertSource.RADAR) return false
        val band = entity.resolvedRadarBand() ?: return false
        if (band == RadarBand.UNKNOWN) return false
        if (!LockoutEngine.isIntelPackLockoutBandAllowed(band)) return false
        return isValidLatLon(entity.lat, entity.lng)
    }

    /**
     * Strictly allows ONLY manually confirmed `USER_LOCKED` road-control overrides
     * (`userLocked == true && !userDeleted && status != DISMISSED`).
     * Excludes raw OSM nodes, `CANDIDATE` rows, tombstones, and auto-ignored stop signs.
     */
    fun isEligibleRoadControlForExport(entity: LearnedRoadControlEntity): Boolean {
        if (!entity.userLocked || entity.userDeleted) return false
        if (entity.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)) {
            return false
        }
        return isValidLatLon(entity.latitude, entity.longitude)
    }

    /**
     * Extracts camera IDs that have been ground-truth validated via MRCD confirmation
     * in either radar alert history or active/saved auto-mute zones.
     */
    fun extractMrcdConfirmedCameraIds(
        alertHistory: List<AlertHistoryEntity>,
        autoMuteZones: List<AutoMuteZoneEntity>
    ): Set<String> {
        val ids = LinkedHashSet<String>()
        for (i in alertHistory.indices) {
            val row = alertHistory[i]
            val camId = row.linkedCameraId?.trim()
            if (row.mrcdConfirmed && !camId.isNullOrEmpty()) {
                ids.add(camId)
            }
        }
        for (i in autoMuteZones.indices) {
            val zone = autoMuteZones[i]
            val camId = zone.linkedCameraId?.trim()
            if (zone.mrcdConfirmed && !camId.isNullOrEmpty()) {
                ids.add(camId)
            }
        }
        return ids
    }

    /**
     * Builds a scrubbed, tile-grouped [IntelPackDocument] from local Room entities.
     * Enforces:
     * - Fixed `0.25° × 0.25°` tile membership capped to [MAX_SELECTED_TILES] (`20`).
     * - UTC `"YYYY-MM"` timestamp coarsening.
     * - Hard Ka / Laser / POP lockout stripping (count recorded in `strippedProtectedLockoutCount`).
     * - `USER_LOCKED` (`userLocked && !userDeleted`) road-control filtering.
     * - `mrcdConfirmed == true` validated camera filtering.
     * - Zero breadcrumbs, garages, Home/Work pins, vehicle profiles, or API keys.
     */
    fun buildPackDocument(
        options: IntelPackExportOptions,
        alertHistory: List<AlertHistoryEntity> = emptyList(),
        autoMuteZones: List<AutoMuteZoneEntity> = emptyList(),
        roadControls: List<LearnedRoadControlEntity> = emptyList(),
        trafficCameras: List<TrafficCameraEntity> = emptyList(),
        importedCameras: List<ImportedTrafficCameraEntity> = emptyList(),
        extraMrcdConfirmedCameraIds: Set<String> = emptySet()
    ): IntelPackDocument {
        val normalizedTileIds = normalizeSelectedTileIds(options.selectedTileIds)
        val allowedTiles = normalizedTileIds.toSet()

        val hotspotsByTile = LinkedHashMap<String, MutableList<IntelRadarHotspotDto>>()
        val lockoutsByTile = LinkedHashMap<String, MutableList<IntelLockoutDto>>()
        val roadControlsByTile = LinkedHashMap<String, MutableList<IntelRoadControlDto>>()
        val camerasByTile = LinkedHashMap<String, MutableList<IntelTrafficCameraDto>>()

        // 1. Verified radar hotspots (aggregated per quantized spot + band + freq + month)
        if (options.includeHotspots && allowedTiles.isNotEmpty()) {
            val grouped = LinkedHashMap<HotspotGroupKey, HotspotAccumulator>()
            for (i in alertHistory.indices) {
                val entity = alertHistory[i]
                if (!isEligibleHotspotForExport(entity)) continue
                val tileId = tileKeyFor(entity.lat, entity.lng).tileId
                if (tileId !in allowedTiles) continue
                val band = parseRadarBand(entity.radarBand) ?: continue
                val freqMhz = Bogey.normalizeGhzToMhz(entity.frequencyGhz)
                val ts = entity.occurredAtMs.takeIf { it > 0L }
                    ?: entity.endedAtMs.takeIf { it > 0L }
                    ?: entity.startedAtMs
                val month = coarsenTimestampToYearMonth(ts)
                val key = HotspotGroupKey(
                    tileId = tileId,
                    band = band,
                    frequencyMhz = freqMhz,
                    latBucket = (entity.lat * 10_000.0).roundToLong(),
                    lonBucket = (entity.lng * 10_000.0).roundToLong(),
                    month = month
                )
                val acc = grouped[key]
                if (acc == null) {
                    grouped[key] = HotspotAccumulator(
                        tileId = tileId,
                        band = band,
                        frequencyMhz = freqMhz,
                        latSum = entity.lat,
                        lonSum = entity.lng,
                        hitCount = 1,
                        month = month,
                        mrcdConfirmed = entity.mrcdConfirmed
                    )
                } else {
                    acc.latSum += entity.lat
                    acc.lonSum += entity.lng
                    acc.hitCount += 1
                    if (entity.mrcdConfirmed) acc.mrcdConfirmed = true
                }
            }
            for (acc in grouped.values) {
                hotspotsByTile.getOrPut(acc.tileId) { ArrayList() }.add(
                    IntelRadarHotspotDto(
                        band = acc.band,
                        frequencyMhz = acc.frequencyMhz,
                        lat = acc.latSum / acc.hitCount.toDouble(),
                        lon = acc.lonSum / acc.hitCount.toDouble(),
                        hitCount = acc.hitCount,
                        month = acc.month,
                        mrcdConfirmed = acc.mrcdConfirmed
                    )
                )
            }
        }

        // 2. Directional auto-mutes / lockouts (hard-strip Ka, Laser, POP)
        var strippedProtected = 0
        if (options.includeLockouts && allowedTiles.isNotEmpty()) {
            for (i in autoMuteZones.indices) {
                val zone = autoMuteZones[i]
                if (!zone.enabled || zone.alertSource() != AlertSource.RADAR) continue
                if (!isValidLatLon(zone.lat, zone.lng)) continue
                val tileId = tileKeyFor(zone.lat, zone.lng).tileId
                if (tileId !in allowedTiles) continue
                val band = zone.resolvedRadarBand() ?: continue
                if (band == RadarBand.UNKNOWN) continue
                if (!LockoutEngine.isIntelPackLockoutBandAllowed(band)) {
                    strippedProtected++
                    continue
                }
                val freqMhz = Bogey.normalizeGhzToMhz(zone.frequencyGhz)
                val cleanRadius = zone.radiusMeters
                    .takeIf { it.isFinite() && it > 0.0 }
                    ?.coerceIn(40.0, 600.0)
                    ?: 180.0
                val cleanBearing = zone.bearingDeg?.takeIf { it.isFinite() }?.let { normalizeBearing(it) }
                lockoutsByTile.getOrPut(tileId) { ArrayList() }.add(
                    IntelLockoutDto(
                        band = band,
                        frequencyMhz = freqMhz,
                        lat = zone.lat,
                        lon = zone.lng,
                        radiusMeters = cleanRadius,
                        bearingDeg = cleanBearing,
                        matchHeading = zone.matchHeading && cleanBearing != null,
                        roadName = sanitizeRoadName(zone.roadName),
                        month = coarsenTimestampToYearMonth(zone.createdAtMs)
                    )
                )
            }
        }

        // 3. Manual road-control overrides (strictly USER_LOCKED && !userDeleted)
        if (options.includeRoadControls && allowedTiles.isNotEmpty()) {
            for (i in roadControls.indices) {
                val ctrl = roadControls[i]
                if (!isEligibleRoadControlForExport(ctrl)) continue
                val tileId = tileKeyFor(ctrl.latitude, ctrl.longitude).tileId
                if (tileId !in allowedTiles) continue
                val type = parseRoadControlType(ctrl.controlType) ?: continue
                val ts = ctrl.lastSeenAtMs.takeIf { it > 0L } ?: ctrl.createdAtMs
                roadControlsByTile.getOrPut(tileId) { ArrayList() }.add(
                    IntelRoadControlDto(
                        controlType = type,
                        lat = ctrl.latitude,
                        lon = ctrl.longitude,
                        roadName = sanitizeRoadName(ctrl.roadName.orEmpty()),
                        month = coarsenTimestampToYearMonth(ts)
                    )
                )
            }
        }

        // 4. Validated traffic cameras (strictly mrcdConfirmed == true)
        if (options.includeCameras && allowedTiles.isNotEmpty()) {
            val confirmedIds = LinkedHashSet<String>()
            confirmedIds.addAll(extractMrcdConfirmedCameraIds(alertHistory, autoMuteZones))
            for (id in extraMrcdConfirmedCameraIds) {
                val trimmed = id.trim()
                if (trimmed.isNotEmpty()) confirmedIds.add(trimmed)
            }
            if (confirmedIds.isNotEmpty()) {
                val emittedCamIds = HashSet<String>()
                for (i in trafficCameras.indices) {
                    val cam = trafficCameras[i]
                    val camId = cam.id.trim()
                    if (camId !in confirmedIds || !emittedCamIds.add(camId)) continue
                    if (!isValidLatLon(cam.lat, cam.lng)) continue
                    val tileId = tileKeyFor(cam.lat, cam.lng).tileId
                    if (tileId !in allowedTiles) continue
                    val camType = parseTrafficCameraType(cam.cameraType)
                    camerasByTile.getOrPut(tileId) { ArrayList() }.add(
                        IntelTrafficCameraDto(
                            cameraType = camType,
                            lat = cam.lat,
                            lon = cam.lng,
                            roadName = sanitizeRoadName(cam.roadName),
                            month = coarsenTimestampToYearMonth(cam.updatedAtMs)
                        )
                    )
                }
                for (i in importedCameras.indices) {
                    val cam = importedCameras[i]
                    val camId = cam.id.trim()
                    if (camId !in confirmedIds || !emittedCamIds.add(camId)) continue
                    if (!isValidLatLon(cam.latitude, cam.longitude)) continue
                    val tileId = tileKeyFor(cam.latitude, cam.longitude).tileId
                    if (tileId !in allowedTiles) continue
                    val camType = parseTrafficCameraType(cam.cameraType)
                    camerasByTile.getOrPut(tileId) { ArrayList() }.add(
                        IntelTrafficCameraDto(
                            cameraType = camType,
                            lat = cam.latitude,
                            lon = cam.longitude,
                            roadName = sanitizeRoadName(cam.roadName.orEmpty()),
                            month = coarsenTimestampToYearMonth(cam.importedAtMs)
                        )
                    )
                }
            }
        }

        val tileMap = LinkedHashMap<String, IntelTilePayload>()
        for (tileId in normalizedTileIds) {
            val payload = IntelTilePayload(
                hotspots = hotspotsByTile[tileId].orEmpty(),
                lockouts = lockoutsByTile[tileId].orEmpty(),
                roadControls = roadControlsByTile[tileId].orEmpty(),
                cameras = camerasByTile[tileId].orEmpty()
            )
            if (!payload.isEmpty()) {
                tileMap[tileId] = payload
            }
        }

        val resolvedHandle = if (options.exportAnonymously) {
            ANONYMOUS_CONTRIBUTOR_HANDLE
        } else {
            sanitizeContributorHandle(options.contributorHandle, ANONYMOUS_CONTRIBUTOR_HANDLE)
        }
        val resolvedPackId = options.packId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "intel-${UUID.randomUUID()}"

        return IntelPackDocument(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            packId = resolvedPackId,
            createdMonth = coarsenTimestampToYearMonth(options.createdAtMs),
            contributorHandle = resolvedHandle,
            regionTags = sanitizeRegionTags(options.regionTags),
            tiles = tileMap,
            strippedProtectedLockoutCount = strippedProtected
        )
    }

    // -------------------------------------------------------------------------
    // Pure-JVM Encode / Decode / Summarize (Zero `org.json`)
    // -------------------------------------------------------------------------

    /**
     * Encodes [document] to a single privacy-scrubbed JSON envelope using hand-rolled
     * JSON builders (zero `org.json`). Hard-strips any `Ka`, `Laser`, or `POP` lockout
     * entries and coarsens all timestamps to UTC `"YYYY-MM"`.
     */
    fun encodePackJson(document: IntelPackDocument): String {
        val sb = StringBuilder(4096)
        val cleanPackId = document.packId.trim().ifEmpty { "intel-${UUID.randomUUID()}" }
        val cleanCreatedMonth = sanitizeYearMonth(document.createdMonth, fallbackEpochMs = 0L)
        val cleanHandle = sanitizeContributorHandle(document.contributorHandle, ANONYMOUS_CONTRIBUTOR_HANDLE)
        val cleanTags = sanitizeRegionTags(document.regionTags)

        val sortedValidTiles = document.tiles.entries
            .mapNotNull { (tileId, payload) ->
                val parsed = parseTileId(tileId) ?: return@mapNotNull null
                parsed to payload
            }
            .sortedBy { it.first }

        sb.append('{')
        sb.append("\"schemaVersion\":").append(CURRENT_SCHEMA_VERSION)
        sb.append(",\"packId\":")
        appendJsonString(sb, cleanPackId)
        sb.append(",\"createdMonth\":")
        appendJsonString(sb, cleanCreatedMonth)
        sb.append(",\"contributorHandle\":")
        appendJsonString(sb, cleanHandle)
        sb.append(",\"regionTags\":")
        appendStringArray(sb, cleanTags)
        sb.append(",\"tiles\":{")

        var wroteTile = false
        for ((tileKey, payload) in sortedValidTiles) {
            val validHotspots = payload.hotspots.filter {
                it.band != RadarBand.UNKNOWN && isValidLatLon(it.lat, it.lon)
            }
            val (allowedLockouts, _) = LockoutEngine.filterAllowedIntelPackLockouts(payload.lockouts) {
                it.band
            }
            val validLockouts = allowedLockouts.filter {
                it.band != RadarBand.UNKNOWN && isValidLatLon(it.lat, it.lon)
            }
            val validControls = payload.roadControls.filter {
                isValidLatLon(it.lat, it.lon)
            }
            val validCameras = payload.cameras.filter {
                isValidLatLon(it.lat, it.lon)
            }
            if (validHotspots.isEmpty() && validLockouts.isEmpty() &&
                validControls.isEmpty() && validCameras.isEmpty()
            ) {
                continue
            }
            if (wroteTile) sb.append(',') else wroteTile = true
            appendJsonString(sb, tileKey.tileId)
            sb.append(":{\"hotspots\":[")
            for (i in validHotspots.indices) {
                if (i > 0) sb.append(',')
                val h = validHotspots[i]
                sb.append("{\"band\":")
                appendJsonString(sb, h.band.name)
                if (h.frequencyMhz != null && h.frequencyMhz > 0) {
                    sb.append(",\"frequencyMhz\":").append(h.frequencyMhz)
                }
                sb.append(",\"lat\":").append(h.lat)
                sb.append(",\"lon\":").append(h.lon)
                sb.append(",\"hitCount\":").append(h.hitCount.coerceAtLeast(1))
                sb.append(",\"month\":")
                appendJsonString(sb, sanitizeYearMonth(h.month))
                sb.append(",\"mrcdConfirmed\":").append(h.mrcdConfirmed)
                sb.append('}')
            }
            sb.append("],\"lockouts\":[")
            for (i in validLockouts.indices) {
                if (i > 0) sb.append(',')
                val l = validLockouts[i]
                val safeRadius = l.radiusMeters.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(40.0, 600.0) ?: 180.0
                val safeBearing = l.bearingDeg?.takeIf { it.isFinite() }?.let { normalizeBearing(it) }
                sb.append("{\"band\":")
                appendJsonString(sb, l.band.name)
                if (l.frequencyMhz != null && l.frequencyMhz > 0) {
                    sb.append(",\"frequencyMhz\":").append(l.frequencyMhz)
                }
                sb.append(",\"lat\":").append(l.lat)
                sb.append(",\"lon\":").append(l.lon)
                sb.append(",\"radiusMeters\":").append(safeRadius)
                if (safeBearing != null) {
                    sb.append(",\"bearingDeg\":").append(safeBearing)
                }
                sb.append(",\"matchHeading\":").append(l.matchHeading && safeBearing != null)
                sb.append(",\"roadName\":")
                appendJsonString(sb, sanitizeRoadName(l.roadName))
                sb.append(",\"month\":")
                appendJsonString(sb, sanitizeYearMonth(l.month))
                sb.append('}')
            }
            sb.append("],\"roadControls\":[")
            for (i in validControls.indices) {
                if (i > 0) sb.append(',')
                val rc = validControls[i]
                sb.append("{\"controlType\":")
                appendJsonString(sb, rc.controlType.name)
                sb.append(",\"lat\":").append(rc.lat)
                sb.append(",\"lon\":").append(rc.lon)
                sb.append(",\"roadName\":")
                appendJsonString(sb, sanitizeRoadName(rc.roadName))
                sb.append(",\"month\":")
                appendJsonString(sb, sanitizeYearMonth(rc.month))
                sb.append('}')
            }
            sb.append("],\"cameras\":[")
            for (i in validCameras.indices) {
                if (i > 0) sb.append(',')
                val cam = validCameras[i]
                sb.append("{\"cameraType\":")
                appendJsonString(sb, cam.cameraType.name)
                sb.append(",\"lat\":").append(cam.lat)
                sb.append(",\"lon\":").append(cam.lon)
                sb.append(",\"roadName\":")
                appendJsonString(sb, sanitizeRoadName(cam.roadName))
                sb.append(",\"month\":")
                appendJsonString(sb, sanitizeYearMonth(cam.month))
                sb.append('}')
            }
            sb.append("]}")
        }
        sb.append("}}")
        return sb.toString()
    }

    /**
     * Decodes a Share Intel Mode JSON envelope via [MiniJsonParser] (zero `org.json`).
     * Hard-strips any `Ka`, `Laser`, or `POP` lockout entries on import and records the
     * dropped count in [IntelPackDocument.strippedProtectedLockoutCount].
     */
    fun decodePackJson(rawJson: String): Result<IntelPackDocument> {
        return runCatching {
            val trimmed = rawJson.trim()
            require(trimmed.isNotEmpty()) { "Intel Pack JSON is empty." }
            val root = MiniJsonParser.parseObject(trimmed)
                ?: throw IllegalArgumentException("Malformed Intel Pack JSON.")

            val schemaVersion = asInt(root["schemaVersion"])
                ?: throw IllegalArgumentException("Missing schemaVersion in Intel Pack.")
            if (schemaVersion != CURRENT_SCHEMA_VERSION) {
                throw IllegalArgumentException(
                    "Unsupported Intel Pack schemaVersion=$schemaVersion (expected $CURRENT_SCHEMA_VERSION)."
                )
            }

            val packId = asTrimmedString(root["packId"])
            require(packId.isNotEmpty()) { "Missing packId in Intel Pack." }

            val createdMonth = sanitizeYearMonth(asString(root["createdMonth"]), fallbackEpochMs = 0L)
            val contributorHandle = sanitizeContributorHandle(
                asString(root["contributorHandle"]),
                ANONYMOUS_CONTRIBUTOR_HANDLE
            )
            val regionTags = sanitizeRegionTags(asStringList(root["regionTags"]))

            val rawTiles = root["tiles"] as? Map<*, *>
                ?: throw IllegalArgumentException("Missing tiles object in Intel Pack.")

            val parsedTiles = LinkedHashMap<String, IntelTilePayload>()
            var strippedProtectedCount = 0

            val sortedEntries = rawTiles.entries
                .mapNotNull { (rawKey, rawVal) ->
                    val keyStr = rawKey as? String ?: return@mapNotNull null
                    val tileKey = parseTileId(keyStr) ?: return@mapNotNull null
                    val tileObj = rawVal as? Map<*, *> ?: return@mapNotNull null
                    tileKey to tileObj
                }
                .sortedBy { it.first }

            for ((tileKey, tileObj) in sortedEntries) {
                val hotspots = ArrayList<IntelRadarHotspotDto>()
                val rawHotspots = tileObj["hotspots"] as? List<*>
                if (rawHotspots != null) {
                    for (item in rawHotspots) {
                        val map = item as? Map<*, *> ?: continue
                        val band = parseRadarBand(asString(map["band"])) ?: continue
                        if (band == RadarBand.UNKNOWN) continue
                        val lat = asDouble(map["lat"]) ?: continue
                        val lon = asDouble(map["lon"]) ?: continue
                        if (!isValidLatLon(lat, lon)) continue
                        val freqMhz = asInt(map["frequencyMhz"])?.takeIf { it > 0 }
                        val hitCount = (asInt(map["hitCount"]) ?: 1).coerceAtLeast(1)
                        val month = sanitizeYearMonth(asString(map["month"]), fallbackEpochMs = 0L)
                        val mrcdConfirmed = asBoolean(map["mrcdConfirmed"]) ?: false
                        hotspots.add(
                            IntelRadarHotspotDto(
                                band = band,
                                frequencyMhz = freqMhz,
                                lat = lat,
                                lon = lon,
                                hitCount = hitCount,
                                month = month,
                                mrcdConfirmed = mrcdConfirmed
                            )
                        )
                    }
                }

                val lockouts = ArrayList<IntelLockoutDto>()
                val rawLockouts = tileObj["lockouts"] as? List<*>
                if (rawLockouts != null) {
                    for (item in rawLockouts) {
                        val map = item as? Map<*, *> ?: continue
                        val band = parseRadarBand(asString(map["band"])) ?: continue
                        if (band == RadarBand.UNKNOWN) continue
                        if (!LockoutEngine.isIntelPackLockoutBandAllowed(band)) {
                            strippedProtectedCount++
                            continue
                        }
                        val lat = asDouble(map["lat"]) ?: continue
                        val lon = asDouble(map["lon"]) ?: continue
                        if (!isValidLatLon(lat, lon)) continue
                        val freqMhz = asInt(map["frequencyMhz"])?.takeIf { it > 0 }
                        val radiusMeters = (asDouble(map["radiusMeters"]) ?: 180.0).coerceIn(40.0, 600.0)
                        val bearingDeg = asDouble(map["bearingDeg"])?.let { normalizeBearing(it) }
                        val matchHeading = (asBoolean(map["matchHeading"]) ?: false) && bearingDeg != null
                        val roadName = sanitizeRoadName(asTrimmedString(map["roadName"]))
                        val month = sanitizeYearMonth(asString(map["month"]), fallbackEpochMs = 0L)
                        lockouts.add(
                            IntelLockoutDto(
                                band = band,
                                frequencyMhz = freqMhz,
                                lat = lat,
                                lon = lon,
                                radiusMeters = radiusMeters,
                                bearingDeg = bearingDeg,
                                matchHeading = matchHeading,
                                roadName = roadName,
                                month = month
                            )
                        )
                    }
                }

                val roadControls = ArrayList<IntelRoadControlDto>()
                val rawControls = tileObj["roadControls"] as? List<*>
                if (rawControls != null) {
                    for (item in rawControls) {
                        val map = item as? Map<*, *> ?: continue
                        val type = parseRoadControlType(asString(map["controlType"])) ?: continue
                        val lat = asDouble(map["lat"]) ?: continue
                        val lon = asDouble(map["lon"]) ?: continue
                        if (!isValidLatLon(lat, lon)) continue
                        val roadName = sanitizeRoadName(asTrimmedString(map["roadName"]))
                        val month = sanitizeYearMonth(asString(map["month"]), fallbackEpochMs = 0L)
                        roadControls.add(
                            IntelRoadControlDto(
                                controlType = type,
                                lat = lat,
                                lon = lon,
                                roadName = roadName,
                                month = month
                            )
                        )
                    }
                }

                val cameras = ArrayList<IntelTrafficCameraDto>()
                val rawCameras = tileObj["cameras"] as? List<*>
                if (rawCameras != null) {
                    for (item in rawCameras) {
                        val map = item as? Map<*, *> ?: continue
                        val rawCamType = asTrimmedString(map["cameraType"])
                        if (rawCamType.isEmpty()) continue
                        val camType = parseTrafficCameraTypeOrNull(rawCamType) ?: continue
                        val lat = asDouble(map["lat"]) ?: continue
                        val lon = asDouble(map["lon"]) ?: continue
                        if (!isValidLatLon(lat, lon)) continue
                        val roadName = sanitizeRoadName(asTrimmedString(map["roadName"]))
                        val month = sanitizeYearMonth(asString(map["month"]), fallbackEpochMs = 0L)
                        cameras.add(
                            IntelTrafficCameraDto(
                                cameraType = camType,
                                lat = lat,
                                lon = lon,
                                roadName = roadName,
                                month = month
                            )
                        )
                    }
                }

                val payload = IntelTilePayload(
                    hotspots = hotspots,
                    lockouts = lockouts,
                    roadControls = roadControls,
                    cameras = cameras
                )
                if (!payload.isEmpty()) {
                    parsedTiles[tileKey.tileId] = payload
                }
            }

            IntelPackDocument(
                schemaVersion = schemaVersion,
                packId = packId,
                createdMonth = createdMonth,
                contributorHandle = contributorHandle,
                regionTags = regionTags,
                tiles = parsedTiles,
                strippedProtectedLockoutCount = strippedProtectedCount
            )
        }
    }

    fun summarizePack(doc: IntelPackDocument): IntelPackPreviewSummary {
        var hotspots = 0
        var lockouts = 0
        var roadControls = 0
        var cameras = 0
        var extraBlocked = 0

        val tileIds = doc.tiles.keys.sortedBy { parseTileId(it) ?: IntelTileKey(Int.MAX_VALUE, Int.MAX_VALUE) }
        for (payload in doc.tiles.values) {
            hotspots += payload.hotspots.size
            val (allowedLockouts, blocked) = LockoutEngine.filterAllowedIntelPackLockouts(payload.lockouts) {
                it.band
            }
            lockouts += allowedLockouts.size
            extraBlocked += blocked
            roadControls += payload.roadControls.size
            cameras += payload.cameras.size
        }

        return IntelPackPreviewSummary(
            packId = doc.packId,
            schemaVersion = doc.schemaVersion,
            contributorHandle = sanitizeContributorHandle(doc.contributorHandle, ANONYMOUS_CONTRIBUTOR_HANDLE),
            createdMonth = sanitizeYearMonth(doc.createdMonth, fallbackEpochMs = 0L),
            regionTags = sanitizeRegionTags(doc.regionTags),
            tileIds = tileIds,
            tileCount = tileIds.size,
            hotspotCount = hotspots,
            lockoutCount = lockouts,
            roadControlCount = roadControls,
            cameraCount = cameras,
            blockedProtectedLockoutCount = doc.strippedProtectedLockoutCount + extraBlocked
        )
    }

    // -------------------------------------------------------------------------
    // Atomic `filesDir` Sidecar Manifest (`imported_intel_packs.json`)
    // -------------------------------------------------------------------------

    fun importedPacksFile(filesDir: File): File = File(filesDir, IMPORTED_INTEL_PACKS_FILENAME)

    fun loadImportedPackManifest(file: File): List<ImportedIntelPackRecord> {
        return try {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return emptyList()
            val raw = file.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val root = MiniJsonParser.parseObject(raw) ?: return emptyList()
            val rawRecords = root["packs"] as? List<*> ?: return emptyList()
            val loaded = ArrayList<ImportedIntelPackRecord>(rawRecords.size)
            for (item in rawRecords) {
                val map = item as? Map<*, *> ?: continue
                val packId = asTrimmedString(map["packId"])
                if (packId.isEmpty()) continue
                val contributorHandle = sanitizeContributorHandle(
                    asString(map["contributorHandle"]),
                    ANONYMOUS_CONTRIBUTOR_HANDLE
                )
                val createdMonth = sanitizeYearMonth(asString(map["createdMonth"]), fallbackEpochMs = 0L)
                val regionTags = sanitizeRegionTags(asStringList(map["regionTags"]))
                val importedAtMs = asLong(map["importedAtMs"]) ?: 0L
                val tileIds = asStringList(map["tileIds"]).mapNotNull { parseTileId(it)?.tileId }.distinct()
                val importMode = parseEnumOrDefault(asString(map["importMode"]), IntelImportMode.MERGE)
                val lockoutTrust = parseEnumOrDefault(
                    asString(map["lockoutTrust"]),
                    IntelLockoutTrust.SEND_TO_SUGGESTIONS
                )
                val conflictRule = parseEnumOrDefault(asString(map["conflictRule"]), IntelConflictRule.KEEP_MINE)
                loaded.add(
                    ImportedIntelPackRecord(
                        packId = packId,
                        contributorHandle = contributorHandle,
                        createdMonth = createdMonth,
                        regionTags = regionTags,
                        importedAtMs = importedAtMs,
                        tileIds = tileIds,
                        importMode = importMode,
                        lockoutTrust = lockoutTrust,
                        conflictRule = conflictRule,
                        importedHotspotIds = asStringList(map["importedHotspotIds"]).distinct(),
                        importedLockoutIds = asStringList(map["importedLockoutIds"]).distinct(),
                        importedSuggestedLockoutIds = asStringList(map["importedSuggestedLockoutIds"]).distinct(),
                        importedRoadControlIds = asStringList(map["importedRoadControlIds"]).distinct(),
                        importedCameraIds = asStringList(map["importedCameraIds"]).distinct(),
                        blockedProtectedLockoutCount = (asInt(map["blockedProtectedLockoutCount"]) ?: 0).coerceAtLeast(0)
                    )
                )
            }
            loaded
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveImportedPackManifest(file: File, records: List<ImportedIntelPackRecord>): Boolean {
        val sb = StringBuilder(2048)
        sb.append("{\"schemaVersion\":").append(CURRENT_SCHEMA_VERSION).append(",\"packs\":[")
        var wroteFirst = false
        for (i in records.indices) {
            val rec = records[i]
            val cleanId = rec.packId.trim()
            if (cleanId.isEmpty()) continue
            if (wroteFirst) sb.append(',') else wroteFirst = true
            sb.append("{\"packId\":")
            appendJsonString(sb, cleanId)
            sb.append(",\"contributorHandle\":")
            appendJsonString(sb, sanitizeContributorHandle(rec.contributorHandle, ANONYMOUS_CONTRIBUTOR_HANDLE))
            sb.append(",\"createdMonth\":")
            appendJsonString(sb, sanitizeYearMonth(rec.createdMonth, fallbackEpochMs = 0L))
            sb.append(",\"regionTags\":")
            appendStringArray(sb, sanitizeRegionTags(rec.regionTags))
            sb.append(",\"importedAtMs\":").append(rec.importedAtMs.coerceAtLeast(0L))
            sb.append(",\"tileIds\":")
            appendStringArray(sb, rec.tileIds.mapNotNull { parseTileId(it)?.tileId }.distinct())
            sb.append(",\"importMode\":")
            appendJsonString(sb, rec.importMode.name)
            sb.append(",\"lockoutTrust\":")
            appendJsonString(sb, rec.lockoutTrust.name)
            sb.append(",\"conflictRule\":")
            appendJsonString(sb, rec.conflictRule.name)
            sb.append(",\"importedHotspotIds\":")
            appendStringArray(sb, rec.importedHotspotIds.filter { it.isNotBlank() }.distinct())
            sb.append(",\"importedLockoutIds\":")
            appendStringArray(sb, rec.importedLockoutIds.filter { it.isNotBlank() }.distinct())
            sb.append(",\"importedSuggestedLockoutIds\":")
            appendStringArray(sb, rec.importedSuggestedLockoutIds.filter { it.isNotBlank() }.distinct())
            sb.append(",\"importedRoadControlIds\":")
            appendStringArray(sb, rec.importedRoadControlIds.filter { it.isNotBlank() }.distinct())
            sb.append(",\"importedCameraIds\":")
            appendStringArray(sb, rec.importedCameraIds.filter { it.isNotBlank() }.distinct())
            sb.append(",\"blockedProtectedLockoutCount\":")
            sb.append(rec.blockedProtectedLockoutCount.coerceAtLeast(0))
            sb.append('}')
        }
        sb.append("]}")
        return writeTextAtomically(file, sb.toString())
    }

    fun upsertImportedPackRecord(
        file: File,
        record: ImportedIntelPackRecord
    ): List<ImportedIntelPackRecord> {
        val current = loadImportedPackManifest(file)
        val updated = ArrayList<ImportedIntelPackRecord>(current.size + 1)
        for (existing in current) {
            if (existing.packId != record.packId) {
                updated.add(existing)
            }
        }
        updated.add(0, record)
        saveImportedPackManifest(file, updated)
        return updated
    }

    fun removeImportedPackRecord(
        file: File,
        packId: String
    ): Pair<ImportedIntelPackRecord?, List<ImportedIntelPackRecord>> {
        val current = loadImportedPackManifest(file)
        var removed: ImportedIntelPackRecord? = null
        val remaining = ArrayList<ImportedIntelPackRecord>(current.size)
        for (existing in current) {
            if (existing.packId == packId && removed == null) {
                removed = existing
            } else {
                remaining.add(existing)
            }
        }
        if (removed != null) {
            saveImportedPackManifest(file, remaining)
        }
        return removed to remaining
    }

    // -------------------------------------------------------------------------
    // Atomic `filesDir` Share Prefs (`intel_share_prefs.json`)
    // -------------------------------------------------------------------------

    fun intelSharePrefsFile(filesDir: File): File = File(filesDir, INTEL_SHARE_PREFS_FILENAME)

    fun generateScoutHandle(random: Random = Random.Default): String {
        val sb = StringBuilder(10)
        sb.append("Scout-")
        for (i in 0 until 4) {
            sb.append(SCOUT_ALPHABET[random.nextInt(SCOUT_ALPHABET.length)])
        }
        return sb.toString()
    }

    fun sanitizeContributorHandle(
        raw: String?,
        fallback: String = ANONYMOUS_CONTRIBUTOR_HANDLE
    ): String {
        if (raw == null) return fallback
        val cleaned = buildString(raw.length) {
            var prevSpace = false
            for (ch in raw.trim()) {
                if (ch.code < 0x20 || ch.code == 0x7F) continue
                if (ch.isWhitespace()) {
                    if (!prevSpace) {
                        append(' ')
                        prevSpace = true
                    }
                } else {
                    append(ch)
                    prevSpace = false
                }
            }
        }.trim().take(MAX_HANDLE_LENGTH)
        return cleaned.ifEmpty { fallback }
    }

    fun resolveExportContributorHandle(prefs: IntelSharePrefs): String {
        return if (prefs.exportAnonymously) {
            ANONYMOUS_CONTRIBUTOR_HANDLE
        } else {
            sanitizeContributorHandle(prefs.contributorHandle, ANONYMOUS_CONTRIBUTOR_HANDLE)
        }
    }

    fun loadIntelSharePrefs(
        file: File,
        random: Random = Random.Default
    ): IntelSharePrefs {
        val parsed = try {
            if (!file.exists() || !file.isFile || file.length() <= 0L) {
                null
            } else {
                val raw = file.readText(StandardCharsets.UTF_8)
                val root = if (raw.isBlank()) null else MiniJsonParser.parseObject(raw)
                if (root == null) {
                    null
                } else {
                    val cleanHandle = sanitizeContributorHandle(
                        asString(root["contributorHandle"]),
                        fallback = ""
                    )
                    if (cleanHandle.isEmpty()) {
                        null
                    } else {
                        IntelSharePrefs(
                            contributorHandle = cleanHandle,
                            exportAnonymously = asBoolean(root["exportAnonymously"]) ?: false
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            null
        }
        if (parsed != null) return parsed

        val generated = IntelSharePrefs(
            contributorHandle = generateScoutHandle(random),
            exportAnonymously = false
        )
        saveIntelSharePrefs(file, generated)
        return generated
    }

    fun saveIntelSharePrefs(file: File, prefs: IntelSharePrefs): Boolean {
        val cleanHandle = sanitizeContributorHandle(
            prefs.contributorHandle,
            fallback = generateScoutHandle()
        )
        val sb = StringBuilder(128)
        sb.append("{\"schemaVersion\":").append(CURRENT_SCHEMA_VERSION)
        sb.append(",\"contributorHandle\":")
        appendJsonString(sb, cleanHandle)
        sb.append(",\"exportAnonymously\":").append(prefs.exportAnonymously)
        sb.append('}')
        return writeTextAtomically(file, sb.toString())
    }

    // -------------------------------------------------------------------------
    // Atomic `filesDir` Sidecar Suggestion Queue (`imported_intel_suggestions.json`)
    // -------------------------------------------------------------------------

    fun importedSuggestionsFile(filesDir: File): File =
        File(filesDir, IMPORTED_INTEL_SUGGESTIONS_FILENAME)

    fun loadImportedIntelSuggestions(file: File): List<ImportedIntelSuggestionRecord> {
        return try {
            if (!file.exists() || !file.isFile || file.length() <= 0L) return emptyList()
            val raw = file.readText(StandardCharsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val root = MiniJsonParser.parseObject(raw) ?: return emptyList()
            val rawList = root["suggestions"] as? List<*> ?: return emptyList()
            val loaded = ArrayList<ImportedIntelSuggestionRecord>(rawList.size)
            for (item in rawList) {
                val map = item as? Map<*, *> ?: continue
                val suggestionId = asTrimmedString(map["suggestionId"])
                val packId = asTrimmedString(map["packId"])
                if (suggestionId.isEmpty() || packId.isEmpty()) continue
                val band = parseRadarBand(asString(map["band"])) ?: continue
                if (band == RadarBand.UNKNOWN || !LockoutEngine.isIntelPackLockoutBandAllowed(band)) {
                    continue
                }
                val lat = asDouble(map["lat"]) ?: continue
                val lon = asDouble(map["lon"]) ?: continue
                if (!isValidLatLon(lat, lon)) continue
                val bearing = asDouble(map["bearingDeg"])?.let { normalizeBearing(it) }
                loaded.add(
                    ImportedIntelSuggestionRecord(
                        suggestionId = suggestionId,
                        packId = packId,
                        contributorHandle = sanitizeContributorHandle(
                            asString(map["contributorHandle"]),
                            ANONYMOUS_CONTRIBUTOR_HANDLE
                        ),
                        band = band,
                        frequencyMhz = asInt(map["frequencyMhz"])?.takeIf { it > 0 },
                        lat = lat,
                        lon = lon,
                        radiusMeters = (asDouble(map["radiusMeters"]) ?: 180.0).coerceIn(40.0, 600.0),
                        bearingDeg = bearing,
                        matchHeading = (asBoolean(map["matchHeading"]) ?: false) && bearing != null,
                        roadName = sanitizeRoadName(asTrimmedString(map["roadName"])),
                        month = sanitizeYearMonth(asString(map["month"]), fallbackEpochMs = 0L),
                        importedAtMs = (asLong(map["importedAtMs"]) ?: 0L).coerceAtLeast(0L)
                    )
                )
            }
            loaded
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveImportedIntelSuggestions(
        file: File,
        records: List<ImportedIntelSuggestionRecord>
    ): Boolean {
        val (allowed, _) = LockoutEngine.filterAllowedIntelPackLockouts(records) { it.band }
        val sb = StringBuilder(1024)
        sb.append("{\"schemaVersion\":").append(CURRENT_SCHEMA_VERSION).append(",\"suggestions\":[")
        var wroteFirst = false
        for (i in allowed.indices) {
            val rec = allowed[i]
            val cleanId = rec.suggestionId.trim()
            val cleanPackId = rec.packId.trim()
            if (cleanId.isEmpty() || cleanPackId.isEmpty()) continue
            if (rec.band == RadarBand.UNKNOWN || !isValidLatLon(rec.lat, rec.lon)) continue
            if (wroteFirst) sb.append(',') else wroteFirst = true
            val safeRadius = rec.radiusMeters.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(40.0, 600.0) ?: 180.0
            val safeBearing = rec.bearingDeg?.takeIf { it.isFinite() }?.let { normalizeBearing(it) }
            sb.append("{\"suggestionId\":")
            appendJsonString(sb, cleanId)
            sb.append(",\"packId\":")
            appendJsonString(sb, cleanPackId)
            sb.append(",\"contributorHandle\":")
            appendJsonString(sb, sanitizeContributorHandle(rec.contributorHandle, ANONYMOUS_CONTRIBUTOR_HANDLE))
            sb.append(",\"band\":")
            appendJsonString(sb, rec.band.name)
            if (rec.frequencyMhz != null && rec.frequencyMhz > 0) {
                sb.append(",\"frequencyMhz\":").append(rec.frequencyMhz)
            }
            sb.append(",\"lat\":").append(rec.lat)
            sb.append(",\"lon\":").append(rec.lon)
            sb.append(",\"radiusMeters\":").append(safeRadius)
            if (safeBearing != null) {
                sb.append(",\"bearingDeg\":").append(safeBearing)
            }
            sb.append(",\"matchHeading\":").append(rec.matchHeading && safeBearing != null)
            sb.append(",\"roadName\":")
            appendJsonString(sb, sanitizeRoadName(rec.roadName))
            sb.append(",\"month\":")
            appendJsonString(sb, sanitizeYearMonth(rec.month, fallbackEpochMs = 0L))
            sb.append(",\"importedAtMs\":").append(rec.importedAtMs.coerceAtLeast(0L))
            sb.append('}')
        }
        sb.append("]}")
        return writeTextAtomically(file, sb.toString())
    }

    fun upsertImportedIntelSuggestions(
        file: File,
        newRecords: List<ImportedIntelSuggestionRecord>,
        replacePackId: String? = null,
        overwriteTileIds: Set<String> = emptySet()
    ): List<ImportedIntelSuggestionRecord> {
        val current = loadImportedIntelSuggestions(file)
        val (allowedNew, _) = LockoutEngine.filterAllowedIntelPackLockouts(newRecords) { it.band }
        val newIds = allowedNew.map { it.suggestionId }.toSet()
        val updated = ArrayList<ImportedIntelSuggestionRecord>(current.size + allowedNew.size)
        for (existing in current) {
            if (replacePackId != null && existing.packId == replacePackId) continue
            if (existing.suggestionId in newIds) continue
            if (overwriteTileIds.isNotEmpty() && isValidLatLon(existing.lat, existing.lon)) {
                val tileId = tileKeyFor(existing.lat, existing.lon).tileId
                if (tileId in overwriteTileIds) continue
            }
            updated.add(existing)
        }
        for (rec in allowedNew) {
            if (rec.band != RadarBand.UNKNOWN && isValidLatLon(rec.lat, rec.lon)) {
                updated.add(rec)
            }
        }
        saveImportedIntelSuggestions(file, updated)
        return updated
    }

    fun removeImportedIntelSuggestionsByPack(
        file: File,
        packId: String
    ): List<ImportedIntelSuggestionRecord> {
        val current = loadImportedIntelSuggestions(file)
        val remaining = current.filterNot { it.packId == packId }
        if (remaining.size != current.size) {
            saveImportedIntelSuggestions(file, remaining)
        }
        return remaining
    }

    fun removeImportedIntelSuggestionById(
        file: File,
        suggestionIdOrFingerprint: String
    ): List<ImportedIntelSuggestionRecord> {
        val target = suggestionIdOrFingerprint.trim()
        if (target.isEmpty()) return loadImportedIntelSuggestions(file)
        val current = loadImportedIntelSuggestions(file)
        val remaining = current.filterNot {
            it.suggestionId == target || it.fingerprintKey == target
        }
        if (remaining.size != current.size) {
            saveImportedIntelSuggestions(file, remaining)
        }
        return remaining
    }

    // -------------------------------------------------------------------------
    // Internal Pure-JVM Atomic I/O & JSON Helpers
    // -------------------------------------------------------------------------

    private fun writeTextAtomically(targetFile: File, content: String): Boolean {
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return try {
            val parent = targetFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            FileOutputStream(tmpFile).use { fos ->
                BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8)).use { writer ->
                    writer.write(content)
                    writer.flush()
                }
                runCatching { fos.fd.sync() }
            }

            try {
                Files.move(
                    tmpFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Throwable) {
                try {
                    Files.move(
                        tmpFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: Throwable) {
                    if (targetFile.exists()) {
                        targetFile.delete()
                    }
                    if (!tmpFile.renameTo(targetFile)) {
                        runCatching { tmpFile.delete() }
                        return false
                    }
                }
            }
            true
        } catch (_: Throwable) {
            runCatching { tmpFile.delete() }
            false
        }
    }

    private fun appendStringArray(sb: StringBuilder, values: List<String>) {
        sb.append('[')
        for (i in values.indices) {
            if (i > 0) sb.append(',')
            appendJsonString(sb, values[i])
        }
        sb.append(']')
    }

    private fun appendJsonString(sb: StringBuilder, value: String) {
        sb.append('"')
        for (i in value.indices) {
            when (val ch = value[i]) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private fun isValidLatLon(lat: Double, lon: Double): Boolean {
        return lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    }

    private fun normalizeBearing(deg: Double): Double {
        val mod = deg % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    private fun sanitizeRoadName(raw: String): String {
        return raw.trim().replace(Regex("""[\r\n\t]+"""), " ").take(MAX_ROAD_NAME_LENGTH)
    }

    private fun sanitizeRegionTags(tags: List<String>): List<String> {
        if (tags.isEmpty()) return emptyList()
        val result = ArrayList<String>(tags.size.coerceAtMost(MAX_REGION_TAGS))
        val seen = HashSet<String>()
        for (tag in tags) {
            val clean = tag.trim().replace(Regex("""[\r\n\t]+"""), " ").take(MAX_REGION_TAG_LENGTH)
            if (clean.isEmpty()) continue
            val key = clean.lowercase(Locale.US)
            if (seen.add(key)) {
                result.add(clean)
                if (result.size >= MAX_REGION_TAGS) break
            }
        }
        return result
    }

    private fun parseRadarBand(raw: String?): RadarBand? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return RadarBand.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    private fun parseRoadControlType(raw: String?): RoadControlType? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return RoadControlType.entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }
    }

    private fun parseTrafficCameraType(raw: String?): TrafficCameraType {
        return parseTrafficCameraTypeOrNull(raw) ?: TrafficCameraType.SPEED_CAMERA
    }

    private fun parseTrafficCameraTypeOrNull(raw: String?): TrafficCameraType? {
        val clean = raw?.trim()?.uppercase(Locale.US).orEmpty()
        if (clean.isEmpty()) return null
        return when (clean) {
            TrafficCameraType.SPEED_CAMERA.name, ImportedTrafficCameraEntity.TYPE_SPEED ->
                TrafficCameraType.SPEED_CAMERA
            TrafficCameraType.RED_LIGHT_CAMERA.name, ImportedTrafficCameraEntity.TYPE_RED_LIGHT ->
                TrafficCameraType.RED_LIGHT_CAMERA
            TrafficCameraType.COMBINED.name, ImportedTrafficCameraEntity.TYPE_COMBINED ->
                TrafficCameraType.COMBINED
            else -> null
        }
    }

    private inline fun <reified E : Enum<E>> parseEnumOrDefault(raw: String?, default: E): E {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return default
        return enumValues<E>().firstOrNull { it.name.equals(clean, ignoreCase = true) } ?: default
    }

    private fun asString(value: Any?): String? = value as? String

    private fun asTrimmedString(value: Any?): String = (value as? String)?.trim().orEmpty()

    private fun asStringList(value: Any?): List<String> {
        val list = value as? List<*> ?: return emptyList()
        return list.mapNotNull { (it as? String)?.trim()?.takeIf { s -> s.isNotEmpty() } }
    }

    private fun asDouble(value: Any?): Double? = when (value) {
        is Number -> value.toDouble().takeIf { it.isFinite() }
        is String -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun asInt(value: Any?): Int? = when (value) {
        is Number -> {
            val d = value.toDouble()
            if (d.isFinite()) d.toInt() else null
        }
        is String -> value.trim().toIntOrNull()
        else -> null
    }

    private fun asLong(value: Any?): Long? = when (value) {
        is Long -> value
        is Int -> value.toLong()
        is Number -> {
            val d = value.toDouble()
            if (d.isFinite()) d.toLong() else null
        }
        is String -> value.trim().toLongOrNull()
        else -> null
    }

    private data class HotspotGroupKey(
        val tileId: String,
        val band: RadarBand,
        val frequencyMhz: Int?,
        val latBucket: Long,
        val lonBucket: Long,
        val month: String
    )

    private data class HotspotAccumulator(
        val tileId: String,
        val band: RadarBand,
        val frequencyMhz: Int?,
        var latSum: Double,
        var lonSum: Double,
        var hitCount: Int,
        val month: String,
        var mrcdConfirmed: Boolean
    )

    private fun asBoolean(value: Any?): Boolean? = when (value) {
        is Boolean -> value
        is String -> when {
            value.equals("true", ignoreCase = true) -> true
            value.equals("false", ignoreCase = true) -> false
            else -> null
        }
        else -> null
    }
}
