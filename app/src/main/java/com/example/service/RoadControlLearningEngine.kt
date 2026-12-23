package com.example.service

import android.content.Context
import android.location.Location
import com.example.db.AlertDatabaseRepository
import com.example.db.LearnedRoadControlEntity
import com.example.sabre.AheadFilter
import com.example.state.CachedOsmRoadControl
import com.example.state.FavoriteDestination
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import com.example.state.LearnedRoadControl
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import kotlinx.coroutines.CancellationException
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Compatibility facade delegating legacy [OverpassRoadControlClient] calls to
 * [OverpassRoadControlProvider] until downstream callers and tests migrate in later turns.
 */
object OverpassRoadControlClient {
    private val defaultProvider = OverpassRoadControlProvider()

    data class OsmRoadControlNode(
        val id: String,
        val controlType: RoadControlType,
        val latitude: Double,
        val longitude: Double,
        val roadName: String = ""
    )

    fun buildOverpassQuery(lat: Double, lng: Double, radiusKm: Double = 6.0): String {
        val radiusMiles = sanitizeRoadControlRadiusMi((radiusKm / 1.609344).roundToInt())
        return OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = lat,
            centerLon = lng,
            radiusMiles = radiusMiles
        )
    }

    suspend fun fetchNearbyRoadControls(
        lat: Double,
        lng: Double,
        radiusKm: Double = 6.0
    ): Result<List<OsmRoadControlNode>> {
        val radiusMiles = sanitizeRoadControlRadiusMi((radiusKm / 1.609344).roundToInt())
        val result = defaultProvider.fetchRoadControls(
            RoadControlFetchRequest(
                centerLat = lat,
                centerLon = lng,
                radiusMiles = radiusMiles
            )
        )
        return if (result.success) {
            Result.success(
                result.nodes.map { node ->
                    OsmRoadControlNode(
                        id = node.id,
                        controlType = node.controlType,
                        latitude = node.latitude,
                        longitude = node.longitude,
                        roadName = node.roadName
                    )
                }
            )
        } else {
            Result.failure(IllegalStateException(result.errorMessage ?: "Overpass road-control fetch failed"))
        }
    }

    internal fun parseOverpassJson(rawJson: String): List<OsmRoadControlNode> {
        return OverpassRoadControlProvider.parseOverpassRoadControlsJson(rawJson).map { node ->
            OsmRoadControlNode(
                id = node.id,
                controlType = node.controlType,
                latitude = node.latitude,
                longitude = node.longitude,
                roadName = node.roadName
            )
        }
    }
}

/**
 * Immutable anchor snapshot stamped strictly after a successful, non-empty external road-control
 * sync so 1 Hz GPS ticks can evaluate displacement, TTL, and radius-upgrade rules without holding
 * mutable [Location] instances (`AUD-04`).
 */
data class OsmRefreshThrottleSnapshot(
    val anchor: LatLngPoint,
    val refreshedAtMs: Long,
    val radiusMi: Int
)

/**
 * Pure-JVM partition of local Room road-control entities into active overrides vs. tombstones,
 * excluding legacy passive `CANDIDATE` rows (`AUD-13`).
 */
data class ManualRoadControlOverridePartition(
    val activeOverrides: List<LearnedRoadControlEntity>,
    val tombstones: List<LearnedRoadControlEntity>
)

/**
 * Pure-JVM resolved road-control node produced by merging read-only external provider nodes
 * with local Room overrides, 25 m tombstones, and 75 m RLC corroboration.
 */
data class ResolvedRoadControl(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Double? = null,
    val roadName: String = "",
    val source: RoadControlSource,
    val status: RoadControlStatus = RoadControlStatus.CONFIRMED,
    val userLocked: Boolean = false,
    val corroboratingRlcCameraId: String? = null,
    val corroboratingRlcCameraType: TrafficCameraType? = null
) {
    val isRlcCorroborated: Boolean
        get() = corroboratingRlcCameraId != null &&
            (corroboratingRlcCameraType == TrafficCameraType.RED_LIGHT_CAMERA ||
                corroboratingRlcCameraType == TrafficCameraType.COMBINED)
}

/**
 * Pure-JVM directional pass / auto-ignore record for an external OSM [RoadControlType.STOP_SIGN]
 * persisted atomically in `filesDir/ignored_stop_signs.json` (zero Room migration; excluded from
 * Share Intel exports).
 */
data class IgnoredStopSignEntry(
    val nodeId: String,
    val latitude: Double,
    val longitude: Double,
    val headingDeg: Double,
    val passCount: Int = 1,
    val firstPassAtMs: Long = 0L,
    val lastPassAtMs: Long = 0L,
    val ignored: Boolean = passCount >= RoadControlLearningEngine.AUTO_IGNORE_MIN_PASSES
) {
    val isConfirmedIgnored: Boolean
        get() = ignored || passCount >= RoadControlLearningEngine.AUTO_IGNORE_MIN_PASSES
}

/**
 * Pure-JVM result emitted by [RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore].
 */
data class StopSignPassEvaluationResult(
    val updatedEntries: List<IgnoredStopSignEntry>,
    val changed: Boolean,
    val newlyIgnoredNodeIds: List<String> = emptyList()
)

/**
 * Read-only Stop-Sign & Traffic-Light overlay, provider cache, 75 m RLC corroboration,
 * and 0.5-mile corridor lookahead engine.
 *
 * Phase 11.20A-1 clean cut:
 * - Passive GPS stop/signal learning, pending single-trip stop collection, pass-2 `CANDIDATE`
 *   creation, pass-3 `CONFIRMED` passive promotion, and red-light queue-snap spawning are removed.
 * - Driving telemetry never writes new `CANDIDATE` rows to `learned_road_controls`.
 * - Read-only external road controls are synced through a pluggable [RoadControlSourceProvider]
 *   (defaulting to zero-key [OverpassRoadControlProvider]) and merged with local Room overrides:
 *   - Active local overrides (`userLocked == true` or `status == CONFIRMED` with `!userDeleted`)
 *     override/replace nearby external API/OSM nodes within `25.0 m` ([MANUAL_OVERRIDE_MATCH_RADIUS_METERS]).
 *   - Local tombstones (`userDeleted == true` or `status == DISMISSED`) strictly suppress any
 *     external API/OSM node within `25.0 m` ([TOMBSTONE_SUPPRESSION_RADIUS_METERS]).
 *   - Stale legacy `CANDIDATE` rows are excluded from display and lookahead resolution.
 * - 75 m RLC-to-Traffic-Light corroboration (`RED_LIGHT_CAMERA` / `COMBINED`) remains active
 *   against displayed controls while respecting `userLocked` and `userDeleted` pins.
 */
class RoadControlLearningEngine(
    @Suppress("UNUSED_PARAMETER") private val context: Context,
    @Suppress("UNUSED_PARAMETER") private val repository: AlertDatabaseRepository,
    private val sourceProvider: RoadControlSourceProvider = OverpassRoadControlProvider()
) {
    companion object {
        const val RESUME_SPEED_THRESHOLD_MPH: Double = 5.0

        const val LOOKAHEAD_METERS: Double = 804.672 // 0.5 miles
        const val RLC_CORROBORATION_RADIUS_METERS: Double = 75.0
        const val MANUAL_OVERRIDE_MATCH_RADIUS_METERS: Double = 25.0
        const val DISMISSED_OSM_SUPPRESSION_METERS: Double = 25.0
        const val TOMBSTONE_SUPPRESSION_RADIUS_METERS: Double = 25.0
        const val EFFECTIVE_DEDUPE_RADIUS_METERS: Double = 18.0
        const val STOP_SIGN_ROUTE_CORRIDOR_MAX_LATERAL_METERS: Double = 10.0
        const val EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS: Double = 7.5
        const val TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS: Double = 18.0
        const val USER_LOCKED_ROUTE_CORRIDOR_MAX_LATERAL_METERS: Double = TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
        const val STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG: Double = 35.0
        const val ACTIVE_ROUTE_TRAFFIC_LIGHT_CLUSTER_METERS: Double = 50.0
        const val ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS: Double = 22.0
        const val CRUISE_CONE_HALF_ANGLE_DEG: Double = 40.0
        const val MAX_UPCOMING_CONTROLS: Int = 12

        const val OSM_ROAD_CONTROLS_CACHE_FILENAME: String = "osm_road_controls_cache.json"
        const val IGNORED_STOP_SIGNS_FILENAME: String = "ignored_stop_signs.json"
        const val OSM_REFRESH_MIN_DISPLACEMENT_METERS: Double = 4_000.0
        const val OSM_REFRESH_TTL_MS: Long = 30L * 60L * 1_000L
        const val OSM_REFRESH_FAILURE_BACKOFF_MS: Long = 30_000L

        const val AUTO_IGNORE_MATCH_RADIUS_METERS: Double = 15.0
        const val AUTO_IGNORE_MIN_SPEED_MPH: Double = 20.0
        const val AUTO_IGNORE_MIN_APPROACH_SPEED_MPH: Double = 15.0
        const val AUTO_IGNORE_APPROACH_WINDOW_METERS: Double = 60.0
        const val AUTO_IGNORE_APPROACH_TTL_MS: Long = 20_000L
        const val AUTO_IGNORE_HEADING_TOLERANCE_DEG: Double = 35.0
        const val AUTO_IGNORE_MIN_PASSES: Int = 2
        const val AUTO_IGNORE_MIN_PASS_INTERVAL_MS: Long = 5L * 60L * 1_000L
        const val STOP_SIGN_MIN_AHEAD_METERS: Double = 8.0
        const val TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS: Double = -15.0

        private const val DISK_CACHE_SCHEMA_VERSION: Int = 1
        private const val IGNORED_STOP_SIGNS_SCHEMA_VERSION: Int = 1

        fun toDomainModel(entity: LearnedRoadControlEntity): LearnedRoadControl = LearnedRoadControl(
            id = entity.id,
            controlType = RoadControlType.fromStorageName(entity.controlType),
            latitude = entity.latitude,
            longitude = entity.longitude,
            headingDeg = entity.headingDeg,
            roadName = entity.roadName,
            stopCount = entity.stopCount,
            passThroughCount = entity.passThroughCount,
            avgStopDurationMs = entity.avgStopDurationMs,
            distinctTripCount = entity.distinctTripCount().coerceAtLeast(1),
            status = RoadControlStatus.fromStorageName(entity.status),
            createdAtMs = entity.createdAtMs,
            lastSeenAtMs = entity.lastSeenAtMs,
            userLocked = entity.userLocked,
            userDeleted = entity.userDeleted
        )

        fun currentMergedTrafficCameras(
            nowMs: Long = System.currentTimeMillis()
        ): List<TrafficCamera> {
            return TrafficCameraRepository.mergedCachedAndLiveCameras(
                cachedCameras = RadarAppState.trafficCameras.value,
                liveSabreAlerts = RadarAppState.rawSabreAlerts.value,
                nowMs = nowMs
            )
        }

        /**
         * Pure-JVM atomic disk cache writer (`AUD-02`) using zero `org.json` Android stubs.
         * Writes a versioned JSON envelope to a sibling `.tmp` file, flushes/syncs/closes, and
         * atomically replaces [cacheFile] while cleaning up `.tmp` on any error. Never throws.
         */
        fun savePersistedExternalNodes(
            cacheFile: File,
            nodes: List<ExternalRoadControlNode>
        ): Boolean {
            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            return try {
                val parent = cacheFile.parentFile
                if (parent != null && !parent.exists()) {
                    parent.mkdirs()
                }
                FileOutputStream(tmpFile).use { fos ->
                    BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8)).use { writer ->
                        writer.write("{\"version\":")
                        writer.write(DISK_CACHE_SCHEMA_VERSION.toString())
                        writer.write(",\"nodes\":[")
                        var wroteFirst = false
                        for (i in nodes.indices) {
                            val node = nodes[i]
                            if (node.id.isBlank()) continue
                            if (!node.latitude.isFinite() || !node.longitude.isFinite() ||
                                node.latitude !in -90.0..90.0 || node.longitude !in -180.0..180.0
                            ) {
                                continue
                            }
                            if (wroteFirst) {
                                writer.append(',')
                            } else {
                                wroteFirst = true
                            }
                            writer.write("{\"id\":")
                            writeJsonString(writer, node.id)
                            writer.write(",\"controlType\":")
                            writeJsonString(writer, node.controlType.name)
                            writer.write(",\"lat\":")
                            writer.write(node.latitude.toString())
                            writer.write(",\"lon\":")
                            writer.write(node.longitude.toString())
                            writer.write(",\"roadName\":")
                            writeJsonString(writer, node.roadName)
                            writer.write(",\"providerId\":")
                            writeJsonString(writer, node.providerId)
                            writer.write(",\"sourceTag\":")
                            writeJsonString(writer, node.sourceTag)
                            writer.append('}')
                        }
                        writer.write("]}")
                        writer.flush()
                    }
                    runCatching { fos.fd.sync() }
                }

                try {
                    Files.move(
                        tmpFile.toPath(),
                        cacheFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Throwable) {
                    try {
                        Files.move(
                            tmpFile.toPath(),
                            cacheFile.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                    } catch (_: Throwable) {
                        if (cacheFile.exists()) {
                            cacheFile.delete()
                        }
                        if (!tmpFile.renameTo(cacheFile)) {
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

        /**
         * Pure-JVM disk cache loader (`AUD-02`) backed by [MiniJsonParser] (zero `org.json`).
         * Safely returns `emptyList()` on missing, empty, or corrupt files without throwing.
         */
        fun loadPersistedExternalNodes(cacheFile: File): List<ExternalRoadControlNode> {
            return try {
                if (!cacheFile.exists() || !cacheFile.isFile || cacheFile.length() <= 0L) {
                    return emptyList()
                }
                val raw = cacheFile.readText(StandardCharsets.UTF_8)
                if (raw.isBlank()) return emptyList()
                val root = MiniJsonParser.parseObject(raw) ?: return emptyList()
                val rawNodes = root["nodes"] as? List<*> ?: return emptyList()
                if (rawNodes.isEmpty()) return emptyList()

                val loaded = ArrayList<ExternalRoadControlNode>(rawNodes.size)
                for (rawItem in rawNodes) {
                    val map = rawItem as? Map<*, *> ?: continue
                    val id = asTrimmedString(map["id"])
                    if (id.isEmpty()) continue
                    val rawType = asTrimmedString(map["controlType"])
                    val controlType = when {
                        rawType.equals(RoadControlType.TRAFFIC_LIGHT.name, ignoreCase = true) ->
                            RoadControlType.TRAFFIC_LIGHT
                        rawType.equals(RoadControlType.STOP_SIGN.name, ignoreCase = true) ->
                            RoadControlType.STOP_SIGN
                        else -> continue
                    }
                    val lat = asDouble(map["lat"] ?: map["latitude"]) ?: continue
                    val lon = asDouble(map["lon"] ?: map["longitude"]) ?: continue
                    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                        continue
                    }
                    val roadName = asTrimmedString(map["roadName"])
                    val providerId = asTrimmedString(map["providerId"])
                        .ifBlank { OverpassRoadControlProvider.PROVIDER_ID }
                    val sourceTag = asTrimmedString(map["sourceTag"])
                    loaded.add(
                        ExternalRoadControlNode(
                            id = id,
                            controlType = controlType,
                            latitude = lat,
                            longitude = lon,
                            roadName = roadName,
                            providerId = providerId,
                            sourceTag = sourceTag
                        )
                    )
                }
                loaded
            } catch (_: Throwable) {
                emptyList()
            }
        }

        /**
         * Explicitly removes the persisted disk cache file and any stray `.tmp` sibling file.
         * Intended for user-initiated Clear Cache actions. Never throws.
         */
        fun clearPersistedExternalNodes(cacheFile: File): Boolean {
            return try {
                val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
                if (cacheFile.exists()) {
                    cacheFile.delete()
                }
                !cacheFile.exists() && !tmpFile.exists()
            } catch (_: Throwable) {
                false
            }
        }

        /**
         * Pure-JVM atomic writer for `filesDir/ignored_stop_signs.json` (zero `org.json`,
         * zero Room schema migration, strictly excluded from Share Intel).
         */
        fun saveIgnoredStopSigns(
            file: File,
            entries: List<IgnoredStopSignEntry>
        ): Boolean {
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            return try {
                val parent = file.parentFile
                if (parent != null && !parent.exists()) {
                    parent.mkdirs()
                }
                FileOutputStream(tmpFile).use { fos ->
                    BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8)).use { writer ->
                        writer.write("{\"version\":")
                        writer.write(IGNORED_STOP_SIGNS_SCHEMA_VERSION.toString())
                        writer.write(",\"entries\":[")
                        var wroteFirst = false
                        for (i in entries.indices) {
                            val entry = entries[i]
                            if (entry.nodeId.isBlank()) continue
                            if (!entry.latitude.isFinite() || !entry.longitude.isFinite() ||
                                entry.latitude !in -90.0..90.0 || entry.longitude !in -180.0..180.0 ||
                                !entry.headingDeg.isFinite()
                            ) {
                                continue
                            }
                            val normalizedHeading = normalizeHeadingDeg(entry.headingDeg)
                            val safePassCount = entry.passCount.coerceAtLeast(1)
                            val confirmed = entry.ignored || safePassCount >= AUTO_IGNORE_MIN_PASSES
                            if (wroteFirst) {
                                writer.append(',')
                            } else {
                                wroteFirst = true
                            }
                            writer.write("{\"nodeId\":")
                            writeJsonString(writer, entry.nodeId)
                            writer.write(",\"lat\":")
                            writer.write(entry.latitude.toString())
                            writer.write(",\"lon\":")
                            writer.write(entry.longitude.toString())
                            writer.write(",\"headingDeg\":")
                            writer.write(normalizedHeading.toString())
                            writer.write(",\"passCount\":")
                            writer.write(safePassCount.toString())
                            writer.write(",\"firstPassAtMs\":")
                            writer.write(entry.firstPassAtMs.toString())
                            writer.write(",\"lastPassAtMs\":")
                            writer.write(entry.lastPassAtMs.toString())
                            writer.write(",\"ignored\":")
                            writer.write(if (confirmed) "true" else "false")
                            writer.append('}')
                        }
                        writer.write("]}")
                        writer.flush()
                    }
                    runCatching { fos.fd.sync() }
                }

                try {
                    Files.move(
                        tmpFile.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    )
                } catch (_: Throwable) {
                    try {
                        Files.move(
                            tmpFile.toPath(),
                            file.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                    } catch (_: Throwable) {
                        if (file.exists()) {
                            file.delete()
                        }
                        if (!tmpFile.renameTo(file)) {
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

        /**
         * Pure-JVM loader for `filesDir/ignored_stop_signs.json` backed by [MiniJsonParser]
         * (zero `org.json`). Safely returns `emptyList()` on missing, empty, or corrupt files.
         */
        fun loadIgnoredStopSigns(file: File): List<IgnoredStopSignEntry> {
            return try {
                if (!file.exists() || !file.isFile || file.length() <= 0L) {
                    return emptyList()
                }
                val raw = file.readText(StandardCharsets.UTF_8)
                if (raw.isBlank()) return emptyList()
                val root = MiniJsonParser.parseObject(raw) ?: return emptyList()
                val rawEntries = root["entries"] as? List<*> ?: return emptyList()
                if (rawEntries.isEmpty()) return emptyList()

                val loaded = ArrayList<IgnoredStopSignEntry>(rawEntries.size)
                for (rawItem in rawEntries) {
                    val map = rawItem as? Map<*, *> ?: continue
                    val nodeId = asTrimmedString(map["nodeId"] ?: map["id"])
                    if (nodeId.isEmpty()) continue
                    val lat = asDouble(map["lat"] ?: map["latitude"]) ?: continue
                    val lon = asDouble(map["lon"] ?: map["longitude"]) ?: continue
                    val headingDeg = asDouble(map["headingDeg"]) ?: continue
                    if (!lat.isFinite() || !lon.isFinite() ||
                        lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
                        !headingDeg.isFinite()
                    ) {
                        continue
                    }
                    val passCount = (asLong(map["passCount"]) ?: 1L).toInt().coerceAtLeast(1)
                    val firstPassAtMs = asLong(map["firstPassAtMs"]) ?: 0L
                    val lastPassAtMs = asLong(map["lastPassAtMs"]) ?: firstPassAtMs
                    val ignoredFlag = asBoolean(map["ignored"]) ?: (passCount >= AUTO_IGNORE_MIN_PASSES)
                    loaded.add(
                        IgnoredStopSignEntry(
                            nodeId = nodeId,
                            latitude = lat,
                            longitude = lon,
                            headingDeg = normalizeHeadingDeg(headingDeg),
                            passCount = passCount,
                            firstPassAtMs = firstPassAtMs,
                            lastPassAtMs = lastPassAtMs,
                            ignored = ignoredFlag || passCount >= AUTO_IGNORE_MIN_PASSES
                        )
                    )
                }
                loaded
            } catch (_: Throwable) {
                emptyList()
            }
        }

        /**
         * Removes `ignored_stop_signs.json` and any stray sibling `.tmp` file, clearing both
         * confirmed auto-ignores and pending single-pass records. Never throws.
         */
        fun clearIgnoredStopSigns(file: File): Boolean {
            return try {
                val tmpFile = File(file.parentFile, "${file.name}.tmp")
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
                if (file.exists()) {
                    file.delete()
                }
                !file.exists() && !tmpFile.exists()
            } catch (_: Throwable) {
                false
            }
        }

        /**
         * Pure-JVM directional predicate returning `true` when an external OSM `STOP_SIGN` is
         * confirmed auto-ignored for [headingDeg] within `±headingToleranceDeg` (`35°`) and
         * `±matchRadiusMeters` (`15 m`) or matching [nodeId].
         */
        fun isStopSignIgnoredForHeading(
            nodeId: String,
            latitude: Double,
            longitude: Double,
            headingDeg: Double?,
            ignoredEntries: List<IgnoredStopSignEntry>,
            matchRadiusMeters: Double = AUTO_IGNORE_MATCH_RADIUS_METERS,
            headingToleranceDeg: Double = AUTO_IGNORE_HEADING_TOLERANCE_DEG
        ): Boolean {
            if (ignoredEntries.isEmpty() || headingDeg == null || !headingDeg.isFinite()) {
                return false
            }
            if (!latitude.isFinite() || !longitude.isFinite()) return false
            val safeRadius = if (matchRadiusMeters.isFinite()) {
                matchRadiusMeters.coerceAtLeast(0.0)
            } else {
                AUTO_IGNORE_MATCH_RADIUS_METERS
            }
            val safeHeadingTol = if (headingToleranceDeg.isFinite()) {
                headingToleranceDeg.coerceIn(1.0, 90.0)
            } else {
                AUTO_IGNORE_HEADING_TOLERANCE_DEG
            }
            val targetPt = LatLngPoint(latitude, longitude)
            val normalizedHeading = normalizeHeadingDeg(headingDeg)
            for (i in ignoredEntries.indices) {
                val entry = ignoredEntries[i]
                if (!entry.isConfirmedIgnored) continue
                if (!entry.headingDeg.isFinite()) continue
                if (angularDifferenceDeg(normalizedHeading, entry.headingDeg) > safeHeadingTol) {
                    continue
                }
                if (nodeId.isNotBlank() && entry.nodeId == nodeId) {
                    return true
                }
                if (entry.latitude.isFinite() && entry.longitude.isFinite()) {
                    val dist = AheadFilter.haversineMeters(
                        targetPt,
                        LatLngPoint(entry.latitude, entry.longitude)
                    )
                    if (dist.isFinite() && dist <= safeRadius) {
                        return true
                    }
                }
            }
            return false
        }

        /**
         * Pure-JVM filter suppressing confirmed directionally auto-ignored external OSM
         * [RoadControlType.STOP_SIGN] nodes for [headingDeg] while never filtering
         * [RoadControlType.TRAFFIC_LIGHT] nodes.
         */
        fun filterExternalNodesForHeading(
            externalNodes: List<ExternalRoadControlNode>,
            headingDeg: Double?,
            ignoredEntries: List<IgnoredStopSignEntry>
        ): List<ExternalRoadControlNode> {
            if (externalNodes.isEmpty() || ignoredEntries.isEmpty() || headingDeg == null || !headingDeg.isFinite()) {
                return externalNodes
            }
            val hasConfirmed = ignoredEntries.any { it.isConfirmedIgnored }
            if (!hasConfirmed) return externalNodes
            return externalNodes.filter { node ->
                node.controlType != RoadControlType.STOP_SIGN || !isStopSignIgnoredForHeading(
                    nodeId = node.id,
                    latitude = node.latitude,
                    longitude = node.longitude,
                    headingDeg = headingDeg,
                    ignoredEntries = ignoredEntries
                )
            }
        }

        /**
         * Pure-JVM directional rolling-pass evaluator for on-route external OSM `STOP_SIGN` nodes:
         * - Requires an active route (`routePoints.size >= 2`), valid vehicle heading, and speed
         *   `>= minSpeedMph` (`20.0 mph`), with no approach braking below `minApproachSpeedMph`
         *   (`15.0 mph`) inside the `60 m` approach window when tracked.
         * - Evaluates strictly [RoadControlType.STOP_SIGN] external nodes within `±15 m` of the
         *   vehicle and `±15 m` of the active route whose travel heading aligns within `±35°`.
         * - Never touches [RoadControlType.TRAFFIC_LIGHT] nodes or any location covered by a
         *   [LearnedRoadControlEntity] `userLocked` / active local override (`25.0 m`).
         * - Promotes a directional entry to confirmed auto-ignored after `>= 2` separate passes
         *   spaced at least `5 minutes` (`300_000 ms`) apart.
         */
        fun recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries: List<IgnoredStopSignEntry>,
            externalNodes: List<ExternalRoadControlNode>,
            localOverrides: List<LearnedRoadControlEntity>,
            carPt: LatLngPoint,
            carHeadingDeg: Double?,
            speedMph: Double,
            routePoints: List<LatLngPoint>,
            nowMs: Long,
            matchRadiusMeters: Double = AUTO_IGNORE_MATCH_RADIUS_METERS,
            minSpeedMph: Double = AUTO_IGNORE_MIN_SPEED_MPH,
            headingToleranceDeg: Double = AUTO_IGNORE_HEADING_TOLERANCE_DEG,
            minPasses: Int = AUTO_IGNORE_MIN_PASSES,
            minPassIntervalMs: Long = AUTO_IGNORE_MIN_PASS_INTERVAL_MS,
            overrideProtectionRadiusMeters: Double = MANUAL_OVERRIDE_MATCH_RADIUS_METERS,
            approachMinSpeedByNodeId: Map<String, Double> = emptyMap(),
            minApproachSpeedMph: Double = AUTO_IGNORE_MIN_APPROACH_SPEED_MPH
        ): StopSignPassEvaluationResult {
            if (routePoints.size < 2 || externalNodes.isEmpty()) {
                return StopSignPassEvaluationResult(existingEntries, changed = false)
            }
            if (!carPt.lat.isFinite() || !carPt.lng.isFinite() ||
                carHeadingDeg == null || !carHeadingDeg.isFinite()
            ) {
                return StopSignPassEvaluationResult(existingEntries, changed = false)
            }
            val safeMinSpeed = if (minSpeedMph.isFinite()) minSpeedMph else AUTO_IGNORE_MIN_SPEED_MPH
            if (!speedMph.isFinite() || speedMph < safeMinSpeed) {
                return StopSignPassEvaluationResult(existingEntries, changed = false)
            }
            val safeMinApproachSpeed = if (minApproachSpeedMph.isFinite()) {
                minApproachSpeedMph.coerceAtLeast(0.0)
            } else {
                AUTO_IGNORE_MIN_APPROACH_SPEED_MPH
            }
            val safeRadius = if (matchRadiusMeters.isFinite()) {
                matchRadiusMeters.coerceAtLeast(1.0)
            } else {
                AUTO_IGNORE_MATCH_RADIUS_METERS
            }
            val safeHeadingTol = if (headingToleranceDeg.isFinite()) {
                headingToleranceDeg.coerceIn(1.0, 90.0)
            } else {
                AUTO_IGNORE_HEADING_TOLERANCE_DEG
            }
            val safeMinPasses = minPasses.coerceAtLeast(2)
            val safeMinInterval = minPassIntervalMs.coerceAtLeast(0L)
            val safeOverrideProtection = if (overrideProtectionRadiusMeters.isFinite()) {
                overrideProtectionRadiusMeters.coerceAtLeast(0.0)
            } else {
                MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            }

            val normalizedHeading = normalizeHeadingDeg(carHeadingDeg)
            val partition = partitionManualRoadControlOverrides(localOverrides)
            val protectedOverrides = partition.activeOverrides

            val mutableEntries = ArrayList<IgnoredStopSignEntry>(existingEntries)
            var changed = false
            val newlyIgnored = mutableListOf<String>()

            for (i in externalNodes.indices) {
                val node = externalNodes[i]
                if (node.controlType != RoadControlType.STOP_SIGN) continue
                if (node.id.isBlank() || !node.latitude.isFinite() || !node.longitude.isFinite()) continue

                val observedMinApproachMph = approachMinSpeedByNodeId[node.id]
                if (observedMinApproachMph != null &&
                    observedMinApproachMph.isFinite() &&
                    observedMinApproachMph < safeMinApproachSpeed
                ) {
                    continue
                }

                val nodePt = LatLngPoint(node.latitude, node.longitude)
                val distFromCar = AheadFilter.haversineMeters(carPt, nodePt)
                if (!distFromCar.isFinite() || distFromCar > safeRadius) continue

                val distToRoute = distanceToRoutePolylineMeters(nodePt, routePoints)
                if (!distToRoute.isFinite() || distToRoute > safeRadius) continue

                val routeTangent = resolveNearestRouteTangentBearingDeg(nodePt, routePoints)
                if (routeTangent != null && routeTangent.isFinite() &&
                    angularDifferenceDeg(normalizedHeading, routeTangent) > safeHeadingTol
                ) {
                    continue
                }

                // Never touch USER_LOCKED or active local override pins
                val protectedByLocalOverride = protectedOverrides.any { override ->
                    AheadFilter.haversineMeters(
                        nodePt,
                        LatLngPoint(override.latitude, override.longitude)
                    ) <= safeOverrideProtection
                }
                if (protectedByLocalOverride) continue

                val existingIdx = mutableEntries.indexOfFirst { entry ->
                    entry.headingDeg.isFinite() &&
                        angularDifferenceDeg(normalizedHeading, entry.headingDeg) <= safeHeadingTol &&
                        (entry.nodeId == node.id ||
                            (entry.latitude.isFinite() && entry.longitude.isFinite() &&
                                AheadFilter.haversineMeters(
                                    nodePt,
                                    LatLngPoint(entry.latitude, entry.longitude)
                                ) <= safeRadius))
                }

                if (existingIdx < 0) {
                    val created = IgnoredStopSignEntry(
                        nodeId = node.id,
                        latitude = node.latitude,
                        longitude = node.longitude,
                        headingDeg = normalizedHeading,
                        passCount = 1,
                        firstPassAtMs = nowMs,
                        lastPassAtMs = nowMs,
                        ignored = 1 >= safeMinPasses
                    )
                    mutableEntries.add(created)
                    changed = true
                } else {
                    val prior = mutableEntries[existingIdx]
                    if (prior.isConfirmedIgnored) continue
                    val elapsedMs = nowMs - prior.lastPassAtMs
                    if (elapsedMs >= safeMinInterval) {
                        val nextCount = prior.passCount + 1
                        val nowIgnored = nextCount >= safeMinPasses
                        mutableEntries[existingIdx] = prior.copy(
                            passCount = nextCount,
                            lastPassAtMs = nowMs,
                            ignored = nowIgnored
                        )
                        changed = true
                        if (nowIgnored) {
                            newlyIgnored.add(prior.nodeId)
                        }
                    }
                }
            }

            return if (changed) {
                StopSignPassEvaluationResult(
                    updatedEntries = mutableEntries,
                    changed = true,
                    newlyIgnoredNodeIds = newlyIgnored
                )
            } else {
                StopSignPassEvaluationResult(
                    updatedEntries = existingEntries,
                    changed = false
                )
            }
        }

        /**
         * Pure-JVM `O(N)` Add-Only / Replace merger for external road-control nodes (`AUD-10`):
         * - **Fail-closed:** Returns [existing] untouched whenever [incoming] is empty in both modes.
         * - **Replace (`replaceExisting = true`):** Returns [incoming] deduplicated via
         *   [OverpassRoadControlProvider.dedupeExternalRoadControlNodes].
         * - **Add-Only (`replaceExisting = false`):** Combines [existing] + [incoming], collapsing
         *   exact `(id, controlType)` pairs first (preserving existing coordinates/order while
         *   upgrading blank `roadName` when [incoming] supplies a non-blank name), then delegates
         *   spatial deduplication to [OverpassRoadControlProvider.dedupeExternalRoadControlNodes].
         */
        fun mergeExternalRoadControlNodes(
            existing: List<ExternalRoadControlNode>,
            incoming: List<ExternalRoadControlNode>,
            replaceExisting: Boolean = false,
            toleranceMeters: Double = EFFECTIVE_DEDUPE_RADIUS_METERS
        ): List<ExternalRoadControlNode> {
            if (incoming.isEmpty()) return existing
            if (replaceExisting) {
                return OverpassRoadControlProvider.dedupeExternalRoadControlNodes(
                    nodes = incoming,
                    toleranceMeters = toleranceMeters
                )
            }
            val combined = ArrayList<ExternalRoadControlNode>(existing.size + incoming.size)
            val indexByKey = HashMap<Pair<String, RoadControlType>, Int>(existing.size + incoming.size)

            fun appendNode(node: ExternalRoadControlNode) {
                val key = node.id to node.controlType
                val priorIdx = indexByKey[key]
                if (priorIdx != null) {
                    val prior = combined[priorIdx]
                    if (prior.roadName.isBlank() && node.roadName.isNotBlank()) {
                        combined[priorIdx] = prior.copy(roadName = node.roadName)
                    }
                } else {
                    indexByKey[key] = combined.size
                    combined.add(node)
                }
            }

            for (i in existing.indices) {
                appendNode(existing[i])
            }
            for (i in incoming.indices) {
                appendNode(incoming[i])
            }

            return OverpassRoadControlProvider.dedupeExternalRoadControlNodes(
                nodes = combined,
                toleranceMeters = toleranceMeters
            )
        }

        /**
         * Pure-JVM cheap lat/lon bounding-window pre-filter (`OPUS-02`) applied to cached external
         * nodes BEFORE [resolveEffectiveRoadControls] on 1 Hz lookahead ticks.
         */
        fun filterExternalNodesWithinBoundingWindow(
            externalNodes: List<ExternalRoadControlNode>,
            centerLat: Double,
            centerLon: Double,
            windowMeters: Double = LOOKAHEAD_METERS + 100.0
        ): List<ExternalRoadControlNode> {
            if (externalNodes.isEmpty() || !centerLat.isFinite() || !centerLon.isFinite()) {
                return emptyList()
            }
            val safeWindowMeters = if (windowMeters.isFinite()) {
                windowMeters.coerceAtLeast(0.0)
            } else {
                LOOKAHEAD_METERS + 100.0
            }
            val latDelta = safeWindowMeters / 111_320.0
            val cosLat = cos(Math.toRadians(abs(centerLat).coerceAtMost(85.0))).coerceAtLeast(0.05)
            val lonDelta = safeWindowMeters / (111_320.0 * cosLat)
            val minLat = centerLat - latDelta
            val maxLat = centerLat + latDelta
            val minLon = centerLon - lonDelta
            val maxLon = centerLon + lonDelta

            val filtered = ArrayList<ExternalRoadControlNode>()
            for (i in externalNodes.indices) {
                val node = externalNodes[i]
                if (!node.latitude.isFinite() || !node.longitude.isFinite()) continue
                if (node.latitude in minLat..maxLat && node.longitude in minLon..maxLon) {
                    filtered.add(node)
                }
            }
            return filtered
        }

        /**
         * Pure-JVM post-success throttle decision helper (`AUD-04`):
         * - When [forceRefresh] is `true` and [currentPoint] has finite coordinates, returns `true`
         *   immediately, bypassing both [lastSuccess] (location/radius/TTL) and [lastFailureAtMs]
         *   (30 s failure backoff) so repeat manual **Sync Now** taps always execute a fresh pull.
         * - Otherwise suppresses retries during the [failureBackoffMs] window after a failed attempt,
         *   and triggers a refresh when no prior success exists, when [sanitizedRadiusMi] upgrades
         *   above [OsmRefreshThrottleSnapshot.radiusMi], when [ttlMs] has elapsed, or when
         *   Haversine displacement from [OsmRefreshThrottleSnapshot.anchor] reaches
         *   [minDisplacementMeters].
         */
        fun shouldRefreshOsmRoadControls(
            currentPoint: LatLngPoint,
            sanitizedRadiusMi: Int,
            nowMs: Long,
            lastSuccess: OsmRefreshThrottleSnapshot?,
            lastFailureAtMs: Long,
            ttlMs: Long = OSM_REFRESH_TTL_MS,
            minDisplacementMeters: Double = OSM_REFRESH_MIN_DISPLACEMENT_METERS,
            failureBackoffMs: Long = OSM_REFRESH_FAILURE_BACKOFF_MS,
            forceRefresh: Boolean = false
        ): Boolean {
            if (!currentPoint.lat.isFinite() || !currentPoint.lng.isFinite()) return false
            if (forceRefresh) return true
            val safeBackoffMs = failureBackoffMs.coerceAtLeast(0L)
            if (lastFailureAtMs > 0L && nowMs >= lastFailureAtMs && (nowMs - lastFailureAtMs) < safeBackoffMs) {
                return false
            }
            if (lastSuccess == null) return true
            val normalizedRadius = sanitizeRoadControlRadiusMi(sanitizedRadiusMi)
            if (normalizedRadius > lastSuccess.radiusMi) return true
            val safeTtlMs = ttlMs.coerceAtLeast(1L)
            if (nowMs >= lastSuccess.refreshedAtMs && (nowMs - lastSuccess.refreshedAtMs) >= safeTtlMs) {
                return true
            }
            val safeMinDisplacement = if (minDisplacementMeters.isFinite()) {
                minDisplacementMeters.coerceAtLeast(0.0)
            } else {
                OSM_REFRESH_MIN_DISPLACEMENT_METERS
            }
            val displacement = AheadFilter.haversineMeters(lastSuccess.anchor, currentPoint)
            return displacement.isFinite() && displacement >= safeMinDisplacement
        }

        /**
         * Pure-JVM predicate identifying local Room tombstones (`userDeleted == true` or
         * legacy `DISMISSED` rows) that permanently suppress nearby external road-control nodes.
         */
        fun isTombstoneEntity(entity: LearnedRoadControlEntity): Boolean {
            return entity.userDeleted ||
                entity.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)
        }

        /**
         * Pure-JVM predicate identifying active local Room overrides (`userLocked == true` or
         * `CONFIRMED` with `!userDeleted`). Legacy `CANDIDATE` rows are strictly excluded.
         */
        fun isActiveLocalOverride(entity: LearnedRoadControlEntity): Boolean {
            if (isTombstoneEntity(entity)) return false
            return entity.userLocked ||
                entity.status.equals(LearnedRoadControlEntity.STATUS_CONFIRMED, ignoreCase = true)
        }

        /**
         * Pure-JVM helper (`AUD-13`) filtering out legacy passive `CANDIDATE` rows and
         * non-finite coordinates, partitioning valid Room entities into active overrides vs.
         * tombstones via [isTombstoneEntity] and [isActiveLocalOverride].
         */
        fun partitionManualRoadControlOverrides(
            entities: List<LearnedRoadControlEntity>
        ): ManualRoadControlOverridePartition {
            if (entities.isEmpty()) {
                return ManualRoadControlOverridePartition(
                    activeOverrides = emptyList(),
                    tombstones = emptyList()
                )
            }
            val activeOverrides = ArrayList<LearnedRoadControlEntity>()
            val tombstones = ArrayList<LearnedRoadControlEntity>()
            for (entity in entities) {
                if (!entity.latitude.isFinite() || !entity.longitude.isFinite()) continue
                when {
                    isTombstoneEntity(entity) -> tombstones.add(entity)
                    isActiveLocalOverride(entity) -> activeOverrides.add(entity)
                    // Stale legacy passive CANDIDATE rows are intentionally excluded (clean cut).
                }
            }
            return ManualRoadControlOverridePartition(
                activeOverrides = activeOverrides,
                tombstones = tombstones
            )
        }

        /**
         * Pure-JVM check returning `true` when `(latitude, longitude)` falls within
         * [suppressionRadiusMeters] (default `25.0 m`) of any local tombstone (`userDeleted` or
         * `DISMISSED`).
         */
        fun isSuppressedByTombstone(
            latitude: Double,
            longitude: Double,
            localOverrides: List<LearnedRoadControlEntity>,
            suppressionRadiusMeters: Double = TOMBSTONE_SUPPRESSION_RADIUS_METERS
        ): Boolean {
            if (localOverrides.isEmpty() || !latitude.isFinite() || !longitude.isFinite()) {
                return false
            }
            val safeRadius = if (suppressionRadiusMeters.isFinite()) {
                suppressionRadiusMeters.coerceAtLeast(0.0)
            } else {
                TOMBSTONE_SUPPRESSION_RADIUS_METERS
            }
            val targetPt = LatLngPoint(latitude, longitude)
            for (i in localOverrides.indices) {
                val entity = localOverrides[i]
                if (!isTombstoneEntity(entity)) continue
                if (!entity.latitude.isFinite() || !entity.longitude.isFinite()) continue
                val dist = AheadFilter.haversineMeters(targetPt, LatLngPoint(entity.latitude, entity.longitude))
                if (dist.isFinite() && dist <= safeRadius) {
                    return true
                }
            }
            return false
        }

        /**
         * Finds the nearest `RED_LIGHT_CAMERA` or `COMBINED` camera within [maxRadiusMeters]
         * (default `75.0 m` to account for upstream red-light queues) to corroborate a road control
         * as a [RoadControlType.TRAFFIC_LIGHT].
         */
        fun findCorroboratingRlcCamera(
            lat: Double,
            lng: Double,
            cameras: List<TrafficCamera> = currentMergedTrafficCameras(),
            maxRadiusMeters: Double = RLC_CORROBORATION_RADIUS_METERS
        ): TrafficCamera? {
            if (cameras.isEmpty() || !lat.isFinite() || !lng.isFinite()) return null
            val targetPt = LatLngPoint(lat, lng)
            val safeRadius = (if (maxRadiusMeters.isFinite()) maxRadiusMeters else RLC_CORROBORATION_RADIUS_METERS)
                .coerceIn(10.0, 250.0)
            var bestCamera: TrafficCamera? = null
            var bestDist = Double.POSITIVE_INFINITY
            for (i in cameras.indices) {
                val cam = cameras[i]
                if (cam.type != TrafficCameraType.RED_LIGHT_CAMERA && cam.type != TrafficCameraType.COMBINED) {
                    continue
                }
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                val dist = AheadFilter.haversineMeters(targetPt, LatLngPoint(cam.lat, cam.lng))
                if (dist.isFinite() && dist <= safeRadius && dist < bestDist) {
                    bestDist = dist
                    bestCamera = cam
                }
            }
            return bestCamera
        }

        /**
         * Pure-JVM 75 m RLC corroboration helper for a single [ResolvedRoadControl]:
         * - Strictly respects `userLocked == true`: never overwrites a user-locked control type.
         *   (If a user-locked pin is already a `TRAFFIC_LIGHT`, co-located RLC metadata is still
         *   attached for linked RLC/MRCD awareness.)
         * - For unlocked pins within [maxRadiusMeters] (`75.0 m`) of a `RED_LIGHT_CAMERA` or
         *   `COMBINED` camera, promotes [ResolvedRoadControl.controlType] to
         *   [RoadControlType.TRAFFIC_LIGHT] and attaches corroborating camera metadata.
         */
        fun corroborateWithRlcCameras(
            control: ResolvedRoadControl,
            cameras: List<TrafficCamera>,
            maxRadiusMeters: Double = RLC_CORROBORATION_RADIUS_METERS
        ): ResolvedRoadControl {
            if (cameras.isEmpty()) return control
            val rlc = findCorroboratingRlcCamera(
                lat = control.latitude,
                lng = control.longitude,
                cameras = cameras,
                maxRadiusMeters = maxRadiusMeters
            ) ?: return control

            if (control.userLocked) {
                return if (control.controlType == RoadControlType.TRAFFIC_LIGHT) {
                    control.copy(
                        corroboratingRlcCameraId = rlc.id,
                        corroboratingRlcCameraType = rlc.type
                    )
                } else {
                    control
                }
            }

            return control.copy(
                controlType = RoadControlType.TRAFFIC_LIGHT,
                roadName = control.roadName.ifBlank { rlc.roadName },
                corroboratingRlcCameraId = rlc.id,
                corroboratingRlcCameraType = rlc.type
            )
        }

        /**
         * Pure-JVM batch 75 m RLC corroboration helper over a list of [ResolvedRoadControl] items.
         */
        fun corroborateWithRlcCameras(
            controls: List<ResolvedRoadControl>,
            cameras: List<TrafficCamera>,
            maxRadiusMeters: Double = RLC_CORROBORATION_RADIUS_METERS
        ): List<ResolvedRoadControl> {
            if (controls.isEmpty() || cameras.isEmpty()) return controls
            return controls.map { control ->
                corroborateWithRlcCameras(control, cameras, maxRadiusMeters)
            }
        }

        /**
         * Pure-JVM effective road-control resolver merging read-only external provider nodes
         * with local Room overrides, 25 m tombstones, stale `CANDIDATE` exclusion, and 75 m
         * RLC corroboration.
         *
         * Precedence rules:
         * 1. Local tombstones (`userDeleted == true` or `DISMISSED`) suppress any external node
         *    within [tombstoneRadiusMeters] (default `25.0 m`) and are never emitted.
         * 2. Legacy `CANDIDATE` rows (`!userLocked && !userDeleted && status == CANDIDATE`) are
         *    ignored completely.
         * 3. Active local overrides (`userLocked == true` or `CONFIRMED` with `!userDeleted`)
         *    are emitted first and replace any external node within [overrideMatchRadiusMeters]
         *    (default `25.0 m`).
         * 4. Non-suppressed, non-overridden external nodes are emitted as [RoadControlSource.OSM].
         * 5. 75 m RLC corroboration (`RED_LIGHT_CAMERA` / `COMBINED`) upgrades unlocked pins to
         *    [RoadControlType.TRAFFIC_LIGHT] while preserving `userLocked` type overrides.
         * 6. Closely spaced same-type nodes within [dedupeRadiusMeters] (default `18.0 m`) are
         *    deduplicated, preserving higher-precedence local overrides first.
         */
        fun resolveEffectiveRoadControls(
            externalNodes: List<ExternalRoadControlNode>,
            localOverrides: List<LearnedRoadControlEntity>,
            trafficCameras: List<TrafficCamera> = emptyList(),
            overrideMatchRadiusMeters: Double = MANUAL_OVERRIDE_MATCH_RADIUS_METERS,
            tombstoneRadiusMeters: Double = TOMBSTONE_SUPPRESSION_RADIUS_METERS,
            rlcCorroborationRadiusMeters: Double = RLC_CORROBORATION_RADIUS_METERS,
            dedupeRadiusMeters: Double = EFFECTIVE_DEDUPE_RADIUS_METERS
        ): List<ResolvedRoadControl> {
            val safeOverrideRadius = if (overrideMatchRadiusMeters.isFinite()) {
                overrideMatchRadiusMeters.coerceAtLeast(0.0)
            } else {
                MANUAL_OVERRIDE_MATCH_RADIUS_METERS
            }
            val safeTombstoneRadius = if (tombstoneRadiusMeters.isFinite()) {
                tombstoneRadiusMeters.coerceAtLeast(0.0)
            } else {
                TOMBSTONE_SUPPRESSION_RADIUS_METERS
            }
            val safeDedupeRadius = if (dedupeRadiusMeters.isFinite()) {
                dedupeRadiusMeters.coerceAtLeast(0.0)
            } else {
                EFFECTIVE_DEDUPE_RADIUS_METERS
            }

            val partition = partitionManualRoadControlOverrides(localOverrides)
            val tombstones = partition.tombstones
            // Always emit explicit USER_LOCKED manual pins ahead of non-locked LEARNED rows so a
            // manual pin can never be deduped away by a nearby learned or overlapping OSM entry.
            val activeOverrides = partition.activeOverrides.sortedByDescending { it.userLocked }

            val merged = ArrayList<ResolvedRoadControl>(activeOverrides.size + externalNodes.size)

            // 1. Emit active local overrides first (highest precedence)
            for (entity in activeOverrides) {
                val base = ResolvedRoadControl(
                    id = entity.id,
                    controlType = RoadControlType.fromStorageName(entity.controlType),
                    latitude = entity.latitude,
                    longitude = entity.longitude,
                    headingDeg = entity.headingDeg,
                    roadName = entity.roadName.orEmpty(),
                    source = if (entity.userLocked) RoadControlSource.USER_LOCKED else RoadControlSource.LEARNED,
                    status = RoadControlStatus.CONFIRMED,
                    userLocked = entity.userLocked
                )
                merged.add(corroborateWithRlcCameras(base, trafficCameras, rlcCorroborationRadiusMeters))
            }

            // 2. Merge read-only external provider nodes after 25 m tombstone and override filtering
            for (ext in externalNodes) {
                if (!ext.latitude.isFinite() || !ext.longitude.isFinite()) continue
                if (isSuppressedByTombstone(ext.latitude, ext.longitude, tombstones, safeTombstoneRadius)) {
                    continue
                }
                val extPt = LatLngPoint(ext.latitude, ext.longitude)
                val replacedByOverride = activeOverrides.any { override ->
                    AheadFilter.haversineMeters(
                        extPt,
                        LatLngPoint(override.latitude, override.longitude)
                    ) <= safeOverrideRadius
                }
                if (replacedByOverride) continue

                val base = ResolvedRoadControl(
                    id = ext.id,
                    controlType = ext.controlType,
                    latitude = ext.latitude,
                    longitude = ext.longitude,
                    headingDeg = null,
                    roadName = ext.roadName,
                    source = RoadControlSource.OSM,
                    status = RoadControlStatus.CONFIRMED,
                    userLocked = false
                )
                merged.add(corroborateWithRlcCameras(base, trafficCameras, rlcCorroborationRadiusMeters))
            }

            if (safeDedupeRadius <= 0.0 || merged.size <= 1) {
                return merged
            }

            // 3. Deduplicate closely spaced dual-carriageway nodes of the same type, preserving local overrides first
            val deduped = ArrayList<ResolvedRoadControl>(merged.size)
            for (item in merged) {
                val itemPt = LatLngPoint(item.latitude, item.longitude)
                val isDuplicate = deduped.any { existing ->
                    existing.controlType == item.controlType &&
                        AheadFilter.haversineMeters(
                            itemPt,
                            LatLngPoint(existing.latitude, existing.longitude)
                        ) <= safeDedupeRadius
                }
                if (!isDuplicate) {
                    deduped.add(item)
                }
            }
            return deduped
        }

        private fun writeJsonString(writer: BufferedWriter, value: String) {
            writer.append('"')
            for (i in value.indices) {
                when (val ch = value[i]) {
                    '"' -> writer.write("\\\"")
                    '\\' -> writer.write("\\\\")
                    '\b' -> writer.write("\\b")
                    '\u000C' -> writer.write("\\f")
                    '\n' -> writer.write("\\n")
                    '\r' -> writer.write("\\r")
                    '\t' -> writer.write("\\t")
                    else -> {
                        if (ch.code < 0x20) {
                            writer.write("\\u")
                            val hex = ch.code.toString(16).padStart(4, '0')
                            writer.write(hex)
                        } else {
                            writer.write(ch.code)
                        }
                    }
                }
            }
            writer.append('"')
        }

        private fun asTrimmedString(value: Any?): String = when (value) {
            is String -> value.trim()
            else -> ""
        }

        private fun asDouble(value: Any?): Double? = when (value) {
            is Double -> value.takeIf { it.isFinite() }
            is Long -> value.toDouble()
            is Int -> value.toDouble()
            is Number -> value.toDouble().takeIf { it.isFinite() }
            is String -> value.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }

        private fun asLong(value: Any?): Long? = when (value) {
            is Long -> value
            is Int -> value.toLong()
            is Double -> value.takeIf { it.isFinite() }?.toLong()
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }

        private fun asBoolean(value: Any?): Boolean? = when (value) {
            is Boolean -> value
            is String -> when {
                value.equals("true", ignoreCase = true) -> true
                value.equals("false", ignoreCase = true) -> false
                else -> null
            }
            else -> null
        }

        private fun normalizeHeadingDeg(deg: Double): Double {
            val mod = deg % 360.0
            return if (mod < 0.0) mod + 360.0 else mod
        }

        private fun distanceToRoutePolylineMeters(
            targetPt: LatLngPoint,
            routePoints: List<LatLngPoint>
        ): Double {
            if (routePoints.size < 2 || !targetPt.lat.isFinite() || !targetPt.lng.isFinite()) {
                return Double.POSITIVE_INFINITY
            }
            val metersPerDegLat = 111_132.0
            val metersPerDegLng = (111_320.0 * cos(Math.toRadians(targetPt.lat))).coerceAtLeast(1.0)
            var bestDistSq = Double.POSITIVE_INFINITY
            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                if (!a.lat.isFinite() || !a.lng.isFinite() || !b.lat.isFinite() || !b.lng.isFinite()) {
                    continue
                }
                val ax = (a.lng - targetPt.lng) * metersPerDegLng
                val ay = (a.lat - targetPt.lat) * metersPerDegLat
                val bx = (b.lng - targetPt.lng) * metersPerDegLng
                val by = (b.lat - targetPt.lat) * metersPerDegLat
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                val distSq = if (lenSq <= 1e-6) {
                    ax * ax + ay * ay
                } else {
                    val t = ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
                    val px = ax + dx * t
                    val py = ay + dy * t
                    px * px + py * py
                }
                if (distSq < bestDistSq) {
                    bestDistSq = distSq
                }
            }
            return if (bestDistSq.isFinite()) sqrt(bestDistSq) else Double.POSITIVE_INFINITY
        }

        private val ROAD_NAME_NOISE_TOKENS: Set<String> = setOf(
            "n", "s", "e", "w", "ne", "nw", "se", "sw",
            "north", "south", "east", "west",
            "st", "street", "ave", "avenue", "rd", "road",
            "blvd", "boulevard", "dr", "drive", "ln", "lane",
            "way", "ct", "court", "pl", "place", "pkwy", "parkway",
            "hwy", "highway", "cir", "circle", "trl", "trail",
            "ter", "terrace", "and"
        )

        private fun normalizeRoadNameTokens(raw: String?): Set<String> {
            if (raw.isNullOrBlank()) return emptySet()
            val tokens = LinkedHashSet<String>()
            val sb = StringBuilder()
            val lower = raw.lowercase(Locale.US)
            for (i in 0 until lower.length) {
                val ch = lower[i]
                if (ch.isLetterOrDigit()) {
                    sb.append(ch)
                } else if (sb.isNotEmpty()) {
                    val token = sb.toString()
                    if (token !in ROAD_NAME_NOISE_TOKENS) {
                        tokens.add(token)
                    }
                    sb.setLength(0)
                }
            }
            if (sb.isNotEmpty()) {
                val token = sb.toString()
                if (token !in ROAD_NAME_NOISE_TOKENS) {
                    tokens.add(token)
                }
            }
            return tokens
        }

        /**
         * Pure-JVM street-name mismatch guard for external OSM [RoadControlType.STOP_SIGN] nodes
         * (Phase 11.20.4f-2): returns `true` ONLY when both [controlRoadName] and
         * [activeRouteRoadName] normalize to non-empty meaningful street tokens with zero overlap,
         * rejecting perpendicular side-street OSM stop signs while keeping untagged nodes and
         * intersection names containing the active street.
         */
        fun isRoadNameMismatchForExternalStopSign(
            controlRoadName: String?,
            activeRouteRoadName: String?
        ): Boolean {
            val controlTokens = normalizeRoadNameTokens(controlRoadName)
            val activeTokens = normalizeRoadNameTokens(activeRouteRoadName)
            if (controlTokens.isEmpty() || activeTokens.isEmpty()) return false
            return controlTokens.none { it in activeTokens }
        }

        /**
         * Pure-JVM type- and source-aware active-route perpendicular corridor cap:
         * - Manual `USER_LOCKED` pins: generous `>= 18.0 m` ([USER_LOCKED_ROUTE_CORRIDOR_MAX_LATERAL_METERS])
         *   so corner intersection placements reliably display on the active route.
         * - External OSM [RoadControlType.STOP_SIGN]: tightened to `<= 7.5 m`
         *   ([EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS]) so perpendicular side-street stop bars
         *   cannot bleed onto the active route centerline.
         * - Default [RoadControlType.STOP_SIGN] (non-OSM / learned): `<= 10.0 m`.
         * - [RoadControlType.TRAFFIC_LIGHT]: `<= 18.0 m` since signal poles often sit on corners.
         */
        fun resolveRouteCorridorMaxLateralMeters(
            controlType: RoadControlType,
            requestedCorridorMeters: Double,
            userLocked: Boolean = false,
            isExternalOsm: Boolean = false
        ): Double {
            val typeCapMeters = when {
                userLocked -> USER_LOCKED_ROUTE_CORRIDOR_MAX_LATERAL_METERS
                controlType == RoadControlType.STOP_SIGN && isExternalOsm ->
                    EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS
                controlType == RoadControlType.STOP_SIGN ->
                    STOP_SIGN_ROUTE_CORRIDOR_MAX_LATERAL_METERS
                else -> TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
            }
            if (!requestedCorridorMeters.isFinite() || requestedCorridorMeters <= 0.0) {
                return typeCapMeters
            }
            return if (userLocked) {
                maxOf(
                    requestedCorridorMeters.coerceAtMost(typeCapMeters),
                    USER_LOCKED_ROUTE_CORRIDOR_MAX_LATERAL_METERS
                )
            } else {
                requestedCorridorMeters.coerceAtMost(typeCapMeters)
            }
        }

        /**
         * Pure-JVM helper returning the forward tangent bearing (`0..360°`) of the active route
         * segment nearest to [targetPt], or `null` when [routePoints] has fewer than 2 valid points.
         */
        fun resolveNearestRouteTangentBearingDeg(
            targetPt: LatLngPoint,
            routePoints: List<LatLngPoint>
        ): Double? {
            if (routePoints.size < 2 || !targetPt.lat.isFinite() || !targetPt.lng.isFinite()) {
                return null
            }
            val metersPerDegLat = 111_132.0
            val metersPerDegLng = (111_320.0 * cos(Math.toRadians(targetPt.lat))).coerceAtLeast(1.0)
            var bestSegIdx = -1
            var bestDistSq = Double.POSITIVE_INFINITY
            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                if (!a.lat.isFinite() || !a.lng.isFinite() || !b.lat.isFinite() || !b.lng.isFinite()) {
                    continue
                }
                val ax = (a.lng - targetPt.lng) * metersPerDegLng
                val ay = (a.lat - targetPt.lat) * metersPerDegLat
                val bx = (b.lng - targetPt.lng) * metersPerDegLng
                val by = (b.lat - targetPt.lat) * metersPerDegLat
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                if (lenSq <= 1e-6) continue
                val t = ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
                val px = ax + dx * t
                val py = ay + dy * t
                val distSq = px * px + py * py
                if (distSq < bestDistSq) {
                    bestDistSq = distSq
                    bestSegIdx = i
                }
            }
            if (bestSegIdx < 0) return null
            return AheadFilter.bearingDegrees(routePoints[bestSegIdx], routePoints[bestSegIdx + 1])
                .takeIf { it.isFinite() }
        }

        /**
         * Pure-JVM active-route road-control matcher enforcing:
         * - Manual `USER_LOCKED` pins: omnidirectional (never dropped for placement [controlHeadingDeg]
         *   mismatch) with generous `>= 18.0 m` intersection-corner lateral tolerance.
         * - External OSM [RoadControlType.STOP_SIGN]: tightened `<= 7.5 m` lateral corridor and
         *   street-name mismatch rejection when both control and active route street names are known.
         * - Non-locked learned [RoadControlType.STOP_SIGN]: `<= 10.0 m` lateral cap and `<= 35.0°`
         *   directional bearing alignment against the nearest route leg tangent when heading metadata
         *   is present.
         * - [RoadControlType.TRAFFIC_LIGHT]: `<= 18.0 m` lateral cap.
         */
        fun isRoadControlAlignedWithRoute(
            controlType: RoadControlType,
            controlHeadingDeg: Double?,
            carPt: LatLngPoint,
            targetPt: LatLngPoint,
            routePoints: List<LatLngPoint>,
            requestedCorridorMeters: Double,
            maxLookaheadMeters: Double = LOOKAHEAD_METERS,
            maxStopSignHeadingDeltaDeg: Double = STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG,
            userLocked: Boolean = false,
            isExternalOsm: Boolean = false,
            controlRoadName: String? = null,
            activeRouteRoadName: String? = null
        ): Boolean {
            if (routePoints.size < 2) return false
            if (!carPt.lat.isFinite() || !carPt.lng.isFinite() ||
                !targetPt.lat.isFinite() || !targetPt.lng.isFinite()
            ) {
                return false
            }
            val signed = AheadFilter.signedRouteAheadMeters(carPt, targetPt, routePoints) ?: return false
            val (aheadMeters, crossTrackMeters) = signed
            if (!aheadMeters.isFinite() || !crossTrackMeters.isFinite()) return false
            val safeLookahead = if (maxLookaheadMeters.isFinite()) {
                maxLookaheadMeters.coerceAtLeast(STOP_SIGN_MIN_AHEAD_METERS)
            } else {
                LOOKAHEAD_METERS
            }
            val minAheadMeters = when (controlType) {
                RoadControlType.TRAFFIC_LIGHT -> TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS
                RoadControlType.STOP_SIGN -> STOP_SIGN_MIN_AHEAD_METERS
            }
            if (aheadMeters !in minAheadMeters..safeLookahead) return false

            val maxLateralMeters = resolveRouteCorridorMaxLateralMeters(
                controlType = controlType,
                requestedCorridorMeters = requestedCorridorMeters,
                userLocked = userLocked,
                isExternalOsm = isExternalOsm
            )
            if (crossTrackMeters > maxLateralMeters) return false

            if (!userLocked &&
                controlType == RoadControlType.STOP_SIGN &&
                isExternalOsm &&
                isRoadNameMismatchForExternalStopSign(controlRoadName, activeRouteRoadName)
            ) {
                return false
            }

            if (!userLocked &&
                controlType == RoadControlType.STOP_SIGN &&
                controlHeadingDeg != null &&
                controlHeadingDeg.isFinite()
            ) {
                val routeTangentDeg = resolveNearestRouteTangentBearingDeg(targetPt, routePoints)
                if (routeTangentDeg != null && routeTangentDeg.isFinite()) {
                    val safeTolerance = if (maxStopSignHeadingDeltaDeg.isFinite()) {
                        maxStopSignHeadingDeltaDeg.coerceIn(5.0, 90.0)
                    } else {
                        STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG
                    }
                    if (angularDifferenceDeg(controlHeadingDeg, routeTangentDeg) > safeTolerance) {
                        return false
                    }
                }
            }
            return true
        }

        /**
         * Pure-JVM active-route display predicate for a [ResolvedRoadControl] (Phase 11.20.4f-2):
         * - Rejects external OSM side-street `STOP_SIGN` nodes outside `<= 7.5 m` lateral offset
         *   (or on a clearly different street name when known).
         * - Keeps on-route external OSM `STOP_SIGN` nodes within `<= 7.5 m`.
         * - Always displays manual `USER_LOCKED` pins omnidirectionally (ignoring placement heading
         *   deltas of 90°–180°) with generous `18.0 m` corner lateral tolerance.
         */
        fun shouldDisplayRoadControlOnActiveRoute(
            control: ResolvedRoadControl,
            carPt: LatLngPoint,
            routePoints: List<LatLngPoint>,
            requestedCorridorMeters: Double = 25.0,
            activeRouteRoadName: String? = null,
            maxLookaheadMeters: Double = LOOKAHEAD_METERS
        ): Boolean {
            val isUserLocked = control.userLocked || control.source == RoadControlSource.USER_LOCKED
            val isExternalOsm = control.source == RoadControlSource.OSM && !isUserLocked
            return isRoadControlAlignedWithRoute(
                controlType = control.controlType,
                controlHeadingDeg = control.headingDeg,
                carPt = carPt,
                targetPt = LatLngPoint(control.latitude, control.longitude),
                routePoints = routePoints,
                requestedCorridorMeters = requestedCorridorMeters,
                maxLookaheadMeters = maxLookaheadMeters,
                userLocked = isUserLocked,
                isExternalOsm = isExternalOsm,
                controlRoadName = control.roadName,
                activeRouteRoadName = activeRouteRoadName
            )
        }

        /**
         * Pure-JVM display-only clustering helper for active-route upcoming road controls
         * (Morning Drive #2 Part 1):
         * Collapses multi-node OSM intersections (e.g., 4-corner stacks or 2-corner opposite
         * doubles) into one clean representative `TRAFFIC_LIGHT` icon per intersection within
         * [trafficLightClusterMeters] (`50.0 m`) while keeping `STOP_SIGN` dedupe tight at
         * [stopSignClusterMeters] (`22.0 m`).
         *
         * Representative precedence per cluster:
         * 1. Source priority: [RoadControlSource.USER_LOCKED] > [RoadControlSource.LEARNED] > [RoadControlSource.OSM]
         * 2. Nearest along-route distance (`distanceMeters` ascending)
         * 3. Non-blank `roadName`, then deterministic `id` tie-breaker
         *
         * Display-only: never mutates Room overrides, tombstones, RLC corroboration, or the OSM disk cache.
         */
        fun clusterActiveRouteUpcomingRoadControls(
            controls: List<UpcomingRoadControl>,
            trafficLightClusterMeters: Double = ACTIVE_ROUTE_TRAFFIC_LIGHT_CLUSTER_METERS,
            stopSignClusterMeters: Double = ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS
        ): List<UpcomingRoadControl> {
            if (controls.size <= 1) return controls.sortedBy { it.distanceMeters }
            val safeTrafficLightRadius = if (trafficLightClusterMeters.isFinite()) {
                trafficLightClusterMeters.coerceAtLeast(0.0)
            } else {
                ACTIVE_ROUTE_TRAFFIC_LIGHT_CLUSTER_METERS
            }
            val safeStopSignRadius = if (stopSignClusterMeters.isFinite()) {
                stopSignClusterMeters.coerceAtLeast(0.0)
            } else {
                ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS
            }

            val prioritized = controls.sortedWith(
                compareBy<UpcomingRoadControl>(
                    { roadControlSourcePriority(it.source) },
                    { it.distanceMeters },
                    { it.roadName.isBlank() },
                    { it.id }
                )
            )

            val representatives = ArrayList<UpcomingRoadControl>(prioritized.size)
            for (i in prioritized.indices) {
                val candidate = prioritized[i]
                val radiusMeters = when (candidate.controlType) {
                    RoadControlType.TRAFFIC_LIGHT -> safeTrafficLightRadius
                    RoadControlType.STOP_SIGN -> safeStopSignRadius
                }
                if (radiusMeters <= 0.0 || !candidate.latitude.isFinite() || !candidate.longitude.isFinite()) {
                    representatives.add(candidate)
                    continue
                }
                val candidatePt = LatLngPoint(candidate.latitude, candidate.longitude)
                var mergedIntoExisting = false
                for (j in representatives.indices) {
                    val existing = representatives[j]
                    if (existing.controlType != candidate.controlType) continue
                    if (!existing.latitude.isFinite() || !existing.longitude.isFinite()) continue
                    val dist = AheadFilter.haversineMeters(
                        candidatePt,
                        LatLngPoint(existing.latitude, existing.longitude)
                    )
                    if (dist.isFinite() && dist <= radiusMeters) {
                        mergedIntoExisting = true
                        break
                    }
                }
                if (!mergedIntoExisting) {
                    representatives.add(candidate)
                }
            }

            return representatives.sortedBy { it.distanceMeters }
        }

        private fun roadControlSourcePriority(source: RoadControlSource): Int = when (source) {
            RoadControlSource.USER_LOCKED -> 0
            RoadControlSource.LEARNED -> 1
            RoadControlSource.OSM -> 2
        }

        private fun angularDifferenceDeg(a: Double, b: Double): Double {
            val diff = abs((a - b + 540.0) % 360.0 - 180.0)
            return diff.coerceIn(0.0, 180.0)
        }
    }

    private val externalCacheLock = Any()

    @Volatile private var lastCruiseHeadingDeg: Double? = null
    @Volatile private var cachedLearnedEntities: List<LearnedRoadControlEntity> = emptyList()
    @Volatile private var cachedExternalNodes: List<ExternalRoadControlNode> = emptyList()
    @Volatile private var ignoredStopSigns: List<IgnoredStopSignEntry> = emptyList()
    @Volatile private var lastPublishedFilterHeadingDeg: Double? = null
    @Volatile private var lastOsmRefreshSuccess: OsmRefreshThrottleSnapshot? = null
    @Volatile private var lastOsmRefreshFailureAtMs: Long = 0L
    @Volatile private var lastFetchResult: RoadControlFetchResult? = null

    fun currentProvider(): RoadControlSourceProvider = sourceProvider

    fun lastSyncResult(): RoadControlFetchResult? = lastFetchResult

    fun currentCachedExternalNodes(): List<ExternalRoadControlNode> = cachedExternalNodes

    fun currentIgnoredStopSigns(): List<IgnoredStopSignEntry> = ignoredStopSigns

    fun setIgnoredStopSigns(entries: List<IgnoredStopSignEntry>) {
        synchronized(externalCacheLock) {
            ignoredStopSigns = entries
        }
        publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
    }

    fun hydrateIgnoredStopSignsIfEmpty(entries: List<IgnoredStopSignEntry>): Boolean {
        if (entries.isEmpty()) return false
        val hydrated = synchronized(externalCacheLock) {
            if (ignoredStopSigns.isNotEmpty()) {
                false
            } else {
                ignoredStopSigns = entries
                true
            }
        }
        if (hydrated) {
            publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
        }
        return hydrated
    }

    private data class StopSignApproachSpeedObservation(
        val minSpeedMph: Double,
        val lastUpdatedAtMs: Long
    )

    private val stopSignApproachSpeedByNodeId = HashMap<String, StopSignApproachSpeedObservation>()

    fun clearIgnoredStopSignsInMemory() {
        synchronized(externalCacheLock) {
            ignoredStopSigns = emptyList()
            lastPublishedFilterHeadingDeg = null
            stopSignApproachSpeedByNodeId.clear()
        }
        publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
    }

    /**
     * Evaluates a live vehicle tick against cached external OSM `STOP_SIGN` nodes along the active
     * route and updates in-memory directional auto-ignore entries when a sustained high-speed pass
     * (`>= 20.0 mph`, no braking `< 15.0 mph` inside `60 m`, `±15 m`, `±35°`) is recorded or promoted.
     * Returns the evaluation result so the caller can persist [StopSignPassEvaluationResult.updatedEntries]
     * atomically on `Dispatchers.IO`.
     */
    fun evaluateLiveStopSignPass(
        location: Location,
        speedMph: Double,
        routePoints: List<LatLngPoint>,
        nowMs: Long = System.currentTimeMillis()
    ): StopSignPassEvaluationResult {
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) {
            return StopSignPassEvaluationResult(ignoredStopSigns, changed = false)
        }
        val headingDeg = if (location.hasBearing() && location.bearing.isFinite()) {
            location.bearing.toDouble()
        } else {
            lastCruiseHeadingDeg
        }
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val result = synchronized(externalCacheLock) {
            if (stopSignApproachSpeedByNodeId.isNotEmpty()) {
                val iter = stopSignApproachSpeedByNodeId.entries.iterator()
                while (iter.hasNext()) {
                    val entry = iter.next()
                    if (nowMs - entry.value.lastUpdatedAtMs > AUTO_IGNORE_APPROACH_TTL_MS) {
                        iter.remove()
                    }
                }
            }
            if (speedMph.isFinite() && routePoints.size >= 2) {
                for (i in cachedExternalNodes.indices) {
                    val node = cachedExternalNodes[i]
                    if (node.controlType != RoadControlType.STOP_SIGN || node.id.isBlank()) continue
                    if (!node.latitude.isFinite() || !node.longitude.isFinite()) continue
                    val dist = AheadFilter.haversineMeters(carPt, LatLngPoint(node.latitude, node.longitude))
                    if (dist.isFinite() && dist <= AUTO_IGNORE_APPROACH_WINDOW_METERS) {
                        val prior = stopSignApproachSpeedByNodeId[node.id]
                        val nextMin = if (prior != null && prior.minSpeedMph.isFinite()) {
                            minOf(prior.minSpeedMph, speedMph)
                        } else {
                            speedMph
                        }
                        stopSignApproachSpeedByNodeId[node.id] = StopSignApproachSpeedObservation(
                            minSpeedMph = nextMin,
                            lastUpdatedAtMs = nowMs
                        )
                    }
                }
            }
            val approachSnapshot = if (stopSignApproachSpeedByNodeId.isEmpty()) {
                emptyMap()
            } else {
                stopSignApproachSpeedByNodeId.mapValues { it.value.minSpeedMph }
            }
            val evaluated = recordStopSignPassAndEvaluateAutoIgnore(
                existingEntries = ignoredStopSigns,
                externalNodes = cachedExternalNodes,
                localOverrides = cachedLearnedEntities,
                carPt = carPt,
                carHeadingDeg = headingDeg,
                speedMph = speedMph,
                routePoints = routePoints,
                nowMs = nowMs,
                approachMinSpeedByNodeId = approachSnapshot
            )
            if (evaluated.changed) {
                ignoredStopSigns = evaluated.updatedEntries
            }
            evaluated
        }
        if (result.newlyIgnoredNodeIds.isNotEmpty()) {
            publishVisibleOsmRoadControls(headingDeg ?: lastCruiseHeadingDeg)
        }
        return result
    }

    private fun publishVisibleOsmRoadControls(headingDeg: Double?) {
        val visible = synchronized(externalCacheLock) {
            lastPublishedFilterHeadingDeg = headingDeg
            filterExternalNodesForHeading(
                externalNodes = cachedExternalNodes,
                headingDeg = headingDeg,
                ignoredEntries = ignoredStopSigns
            )
        }
        RadarAppState.updateCachedOsmRoadControls(visible.map { it.toCachedOsmRoadControl() })
    }

    fun resetOsmRefreshThrottle() {
        lastOsmRefreshSuccess = null
        lastOsmRefreshFailureAtMs = 0L
    }

    fun updateCachedLearnedControls(entities: List<LearnedRoadControlEntity>) {
        cachedLearnedEntities = entities
        RadarAppState.updateLearnedRoadControls(entities.map { toDomainModel(it) })
    }

    fun updateCachedExternalNodes(nodes: List<ExternalRoadControlNode>) {
        synchronized(externalCacheLock) {
            cachedExternalNodes = nodes
        }
        publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
    }

    /**
     * Atomically seeds the in-memory external road-control cache ONLY when it is currently empty
     * and [nodes] is non-empty, guaranteeing startup disk hydration never overwrites fresher live
     * sync data.
     */
    fun hydrateCachedExternalNodesIfEmpty(nodes: List<ExternalRoadControlNode>): Boolean {
        if (nodes.isEmpty()) return false
        val hydrated = synchronized(externalCacheLock) {
            if (cachedExternalNodes.isNotEmpty()) {
                false
            } else {
                cachedExternalNodes = nodes
                true
            }
        }
        if (hydrated) {
            publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
        }
        return hydrated
    }

    /**
     * Explicit no-op retained for source compatibility until Turn 3 unwires passive-learning
     * service hooks. Passive GPS pending-stop collection has been permanently removed.
     */
    fun clearPendingStops() {
        // Clean cut: passive GPS stop collection and pending single-trip storage removed in 11.20A-1.
    }

    /**
     * Computes upcoming road controls within `0.5 miles` when [RadarHudSettings.showRoadControlsEnabled]
     * is true. Passive GPS stop/light learning writes are permanently removed (no-op) so driving
     * telemetry never creates or promotes `CANDIDATE` rows in `learned_road_controls`.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun processLocationTick(
        location: Location,
        speedMph: Double,
        tripSessionId: String,
        settings: RadarHudSettings,
        roadName: String?,
        roadUseTags: List<String>,
        speedLimitMph: Int?,
        favorites: List<FavoriteDestination>,
        gpsLossZones: List<GpsLossZone>,
        routePoints: List<LatLngPoint>,
        corridorWidthMeters: Double,
        nowMs: Long = System.currentTimeMillis(),
        trafficCameras: List<TrafficCamera> = currentMergedTrafficCameras(nowMs)
    ): List<UpcomingRoadControl> {
        if (speedMph >= RESUME_SPEED_THRESHOLD_MPH && location.hasBearing()) {
            val bearing = location.bearing.toDouble()
            if (bearing.isFinite()) {
                lastCruiseHeadingDeg = bearing
                val prevPublishedHeading = lastPublishedFilterHeadingDeg
                if (ignoredStopSigns.any { it.isConfirmedIgnored } &&
                    (prevPublishedHeading == null || angularDifferenceDeg(bearing, prevPublishedHeading) >= 10.0)
                ) {
                    publishVisibleOsmRoadControls(bearing)
                }
            }
        }

        if (!settings.showRoadControlsEnabled) {
            return emptyList()
        }

        return evaluateUpcomingRoadControls(
            location = location,
            routePoints = routePoints,
            corridorWidthMeters = corridorWidthMeters,
            trafficCameras = trafficCameras,
            activeRouteRoadName = roadName?.takeIf { it.isNotBlank() }
        )
    }

    /**
     * Directly syncs read-only external road controls via the configured [RoadControlSourceProvider],
     * merges into the in-memory + [RadarAppState] cache on non-empty success via
     * [mergeExternalRoadControlNodes] (Add-Only by default, or Replace when [replaceExisting] is
     * `true`), and stamps the immutable post-success throttle snapshot.
     *
     * On offline/network failure or empty results, preserves existing cached nodes untouched and
     * records a 30-second failure backoff timestamp. Always rethrows [CancellationException].
     */
    suspend fun refreshRoadControls(
        centerLat: Double,
        centerLon: Double,
        radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
        customEndpointUrl: String? = null,
        apiKey: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        replaceExisting: Boolean = false,
        isManualRetry: Boolean = false
    ): RoadControlFetchResult {
        val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
        val result = try {
            sourceProvider.fetchRoadControls(
                RoadControlFetchRequest(
                    centerLat = centerLat,
                    centerLon = centerLon,
                    radiusMiles = safeRadiusMi,
                    customEndpointUrl = customEndpointUrl,
                    apiKey = apiKey,
                    isManualRetry = isManualRetry
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            lastOsmRefreshFailureAtMs = nowMs
            val failed = RoadControlFetchResult(
                success = false,
                nodes = emptyList(),
                providerId = sourceProvider.providerId,
                errorMessage = ApiKeyVault.redactSecrets(t.localizedMessage ?: "Overpass road-control sync failed"),
                fetchedAtMs = nowMs
            )
            lastFetchResult = failed
            return failed
        }

        lastFetchResult = result
        if (result.success && result.nodes.isNotEmpty()) {
            val mergedNodes = synchronized(externalCacheLock) {
                val merged = mergeExternalRoadControlNodes(
                    existing = cachedExternalNodes,
                    incoming = result.nodes,
                    replaceExisting = replaceExisting
                )
                cachedExternalNodes = merged
                merged
            }
            publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
            if (centerLat.isFinite() && centerLon.isFinite()) {
                lastOsmRefreshSuccess = OsmRefreshThrottleSnapshot(
                    anchor = LatLngPoint(centerLat, centerLon),
                    refreshedAtMs = nowMs,
                    radiusMi = safeRadiusMi
                )
            }
            lastOsmRefreshFailureAtMs = 0L
        } else {
            lastOsmRefreshFailureAtMs = nowMs
        }
        return result
    }

    fun shouldRefreshOsmRoadControlsNow(
        currentPoint: LatLngPoint,
        radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
        nowMs: Long = System.currentTimeMillis(),
        forceRefresh: Boolean = false
    ): Boolean = shouldRefreshOsmRoadControls(
        currentPoint = currentPoint,
        sanitizedRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles),
        nowMs = nowMs,
        lastSuccess = lastOsmRefreshSuccess,
        lastFailureAtMs = lastOsmRefreshFailureAtMs,
        forceRefresh = forceRefresh
    )

    /**
     * Lazily/opportunistically fetches nearby road controls via [sourceProvider] when
     * `showRoadControlsEnabled == true`, gated by [shouldRefreshOsmRoadControls] (distance `4 km`,
     * TTL `30 min`, radius upgrades, and `30 s` failure backoff) unless [force] is `true`, without
     * retaining mutable [Location] state.
     */
    suspend fun maybeRefreshOsmRoadControls(
        location: Location,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis(),
        radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
        apiKey: String? = null,
        force: Boolean = false
    ) {
        if (!settings.showRoadControlsEnabled && !force) return
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return

        val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
        val currentPoint = LatLngPoint(location.latitude, location.longitude)
        if (!shouldRefreshOsmRoadControls(
                currentPoint = currentPoint,
                sanitizedRadiusMi = safeRadiusMi,
                nowMs = nowMs,
                lastSuccess = lastOsmRefreshSuccess,
                lastFailureAtMs = lastOsmRefreshFailureAtMs,
                forceRefresh = force
            )
        ) {
            return
        }

        val resolvedApiKey = apiKey ?: runCatching { ApiKeyVault.effectiveOverpassApiKey() }.getOrNull()
        refreshRoadControls(
            centerLat = currentPoint.lat,
            centerLon = currentPoint.lng,
            radiusMiles = safeRadiusMi,
            customEndpointUrl = settings.overpassEndpointUrl.takeIf { it.isNotBlank() },
            apiKey = resolvedApiKey,
            nowMs = nowMs,
            replaceExisting = false,
            isManualRetry = force
        )
    }

    /**
     * Recomputes the 0.5-mile lookahead list immediately from the bounding-window pre-filtered
     * read-only external cache (`OPUS-02`) merged with ALL local Room overrides, 25 m tombstones,
     * stale `CANDIDATE` exclusion, and 75 m RLC corroboration.
     */
    fun evaluateUpcomingRoadControls(
        location: Location?,
        routePoints: List<LatLngPoint>,
        corridorWidthMeters: Double,
        trafficCameras: List<TrafficCamera> = currentMergedTrafficCameras(),
        activeRouteRoadName: String? = null
    ): List<UpcomingRoadControl> {
        if (location == null || !location.latitude.isFinite() || !location.longitude.isFinite()) {
            return emptyList()
        }
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val hasHeading = location.hasBearing() && (!location.hasSpeed() || location.speed >= 1.5f)
        val carHeading = if (hasHeading) location.bearing.toDouble() else lastCruiseHeadingDeg

        val nearbyExternalNodes = filterExternalNodesWithinBoundingWindow(
            externalNodes = cachedExternalNodes,
            centerLat = location.latitude,
            centerLon = location.longitude
        )
        val directionallyVisibleExternalNodes = filterExternalNodesForHeading(
            externalNodes = nearbyExternalNodes,
            headingDeg = carHeading,
            ignoredEntries = ignoredStopSigns
        )

        val resolved = resolveEffectiveRoadControls(
            externalNodes = directionallyVisibleExternalNodes,
            localOverrides = cachedLearnedEntities,
            trafficCameras = trafficCameras
        )

        val upcoming = ArrayList<UpcomingRoadControl>(resolved.size)
        for (item in resolved) {
            val nodePt = LatLngPoint(item.latitude, item.longitude)
            val dist = AheadFilter.haversineMeters(carPt, nodePt)
            val minDistanceMeters = when (item.controlType) {
                RoadControlType.TRAFFIC_LIGHT -> 0.0
                RoadControlType.STOP_SIGN -> STOP_SIGN_MIN_AHEAD_METERS
            }
            if (!dist.isFinite() || dist > LOOKAHEAD_METERS || dist < minDistanceMeters) continue
            val isUserLocked = item.userLocked || item.source == RoadControlSource.USER_LOCKED
            val isExternalOsm = item.source == RoadControlSource.OSM && !isUserLocked
            if (!isAheadInCorridorOrCone(
                    carPt = carPt,
                    carHeadingDeg = carHeading,
                    targetPt = nodePt,
                    controlType = item.controlType,
                    controlHeadingDeg = item.headingDeg,
                    routePoints = routePoints,
                    corridorWidthMeters = corridorWidthMeters,
                    userLocked = isUserLocked,
                    isExternalOsm = isExternalOsm,
                    controlRoadName = item.roadName,
                    activeRouteRoadName = activeRouteRoadName
                )
            ) {
                continue
            }
            upcoming.add(
                UpcomingRoadControl(
                    id = item.id,
                    controlType = item.controlType,
                    latitude = item.latitude,
                    longitude = item.longitude,
                    distanceMeters = dist.roundToInt(),
                    headingDeg = item.headingDeg,
                    roadName = item.roadName,
                    source = item.source,
                    status = item.status
                )
            )
        }

        val displayControls = if (routePoints.size >= 2) {
            clusterActiveRouteUpcomingRoadControls(upcoming)
        } else {
            upcoming.sortedBy { it.distanceMeters }
        }

        return displayControls.take(MAX_UPCOMING_CONTROLS)
    }

    private fun isAheadInCorridorOrCone(
        carPt: LatLngPoint,
        carHeadingDeg: Double?,
        targetPt: LatLngPoint,
        controlType: RoadControlType,
        controlHeadingDeg: Double?,
        routePoints: List<LatLngPoint>,
        corridorWidthMeters: Double,
        userLocked: Boolean = false,
        isExternalOsm: Boolean = false,
        controlRoadName: String? = null,
        activeRouteRoadName: String? = null
    ): Boolean {
        if (routePoints.size >= 2) {
            return isRoadControlAlignedWithRoute(
                controlType = controlType,
                controlHeadingDeg = controlHeadingDeg,
                carPt = carPt,
                targetPt = targetPt,
                routePoints = routePoints,
                requestedCorridorMeters = corridorWidthMeters,
                userLocked = userLocked,
                isExternalOsm = isExternalOsm,
                controlRoadName = controlRoadName,
                activeRouteRoadName = activeRouteRoadName
            )
        }
        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return true
        val forwardMeters = AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, targetPt)
        val minForwardMeters = when (controlType) {
            RoadControlType.TRAFFIC_LIGHT -> TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS
            RoadControlType.STOP_SIGN -> STOP_SIGN_MIN_AHEAD_METERS
        }
        if (forwardMeters < minForwardMeters) return false
        val distMeters = AheadFilter.haversineMeters(carPt, targetPt)
        val isAtTrafficLightStopLine = controlType == RoadControlType.TRAFFIC_LIGHT &&
            distMeters.isFinite() &&
            distMeters <= TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
        if (!isAtTrafficLightStopLine) {
            val bearingToTarget = AheadFilter.bearingDegrees(carPt, targetPt)
            if (angularDifferenceDeg(carHeadingDeg, bearingToTarget) > CRUISE_CONE_HALF_ANGLE_DEG) {
                return false
            }
        }
        if (!userLocked &&
            controlType == RoadControlType.STOP_SIGN &&
            controlHeadingDeg != null &&
            controlHeadingDeg.isFinite()
        ) {
            if (angularDifferenceDeg(controlHeadingDeg, carHeadingDeg) > STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG) {
                return false
            }
        }
        return true
    }
}
