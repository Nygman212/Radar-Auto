package com.example.service

import android.content.Context
import android.location.Location
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteZoneEntity
import com.example.db.LearnedRoadControlEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.sabre.AheadFilter
import com.example.state.AlertEncounter
import com.example.state.CachedOsmRoadControl
import com.example.state.DemotedRlcPromotionEntry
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
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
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
 * Zero-I/O diagnostics snapshot summarizing in-memory external road-control cache counts and
 * directional 2-strike stop-sign quarantine/pending counts (`[AUD-120-04]`).
 */
data class RoadControlCacheDiagnosticsSnapshot(
    val trafficLightCount: Int = 0,
    val stopSignCount: Int = 0,
    val ignoredConfirmedCount: Int = 0,
    val ignoredPendingCount: Int = 0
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
    val corroboratingRlcCameraType: TrafficCameraType? = null,
    val highwayClass: String = "",
    val isWayEnriched: Boolean = false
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
 * Pure-JVM result emitted by [RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore]
 * and [RoadControlLearningEngine.evaluateTwoStopSignRuleTick].
 */
data class StopSignPassEvaluationResult(
    val updatedEntries: List<IgnoredStopSignEntry>,
    val changed: Boolean,
    val newlyIgnoredNodeIds: List<String> = emptyList()
)

/**
 * Pure-JVM in-flight directional stop-sign approach observation tracked by
 * [RoadControlLearningEngine.evaluateTwoStopSignRuleTick] (`[BUG-06]` Two Stop Sign Rule).
 */
data class StopSignApproachObservation(
    val nodeId: String,
    val latitude: Double,
    val longitude: Double,
    val approachHeadingDeg: Double,
    val armedBySurfacedAlert: Boolean = true,
    val minSpeedMph: Double = Double.POSITIVE_INFINITY,
    val minDistanceMeters: Double = Double.POSITIVE_INFINITY,
    val stoppedValid: Boolean = false,
    val armedAtMs: Long = 0L,
    val lastUpdatedAtMs: Long = 0L
)

/**
 * Pure-JVM deterministic MRCD/GATSO hotspot cluster anchor computed for `IDEA-01`
 * Traffic-Light -> Red-Light Camera promotion.
 */
data class ConfirmedMrcdHotspotAnchor(
    val id: String,
    val anchorLat: Double,
    val anchorLon: Double,
    val centroidLat: Double,
    val centroidLon: Double,
    val usedPeakRssiAnchor: Boolean,
    val bearingDeg: Double?,
    val distinctPassCount: Int,
    val totalHitCount: Int,
    val peakStrengthTen: Int,
    val roadName: String = "",
    val latestSeenAtMs: Long = 0L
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
        const val EXTERNAL_OSM_TURN_OR_RAMP_RAY_MAX_LATERAL_METERS: Double = 12.5
        const val TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS: Double = 18.0
        const val USER_LOCKED_ROUTE_CORRIDOR_MAX_LATERAL_METERS: Double = TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
        const val ACTIVE_NAV_ROUTE_CORRIDOR_BEARING_FALLBACK_METERS: Double = 30.0
        const val STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG: Double = 35.0
        const val ACTIVE_ROUTE_TRAFFIC_LIGHT_CLUSTER_METERS: Double = 50.0
        const val ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS: Double = 32.0
        const val FREE_DRIVE_TRAFFIC_LIGHT_CLUSTER_METERS: Double = 55.0
        const val FREE_DRIVE_STOP_SIGN_CLUSTER_METERS: Double = 32.0
        const val FREE_DRIVE_SIGNAL_STOP_SUPPRESSION_METERS: Double = 40.0
        const val CRUISE_CONE_HALF_ANGLE_DEG: Double = 40.0
        const val MAX_UPCOMING_CONTROLS: Int = 12
        const val MAX_DISPLAY_FORWARD_STOP_SIGNS: Int = 3
        const val MAX_DISPLAY_FORWARD_TOTAL_CONTROLS: Int = 6
        const val SPHERICAL_METERS_PER_DEGREE_LAT: Double = 111_195.0
        const val LOCAL_CAMERA_PREFILTER_WINDOW_METERS: Double = 980.0

        const val OSM_ROAD_CONTROLS_CACHE_FILENAME: String = "osm_road_controls_cache.json"
        const val IGNORED_STOP_SIGNS_FILENAME: String = "ignored_stop_signs.json"
        const val DEMOTED_RLC_PROMOTIONS_FILENAME: String = "demoted_rlc_promotions.json"
        const val OSM_REFRESH_MIN_DISPLACEMENT_METERS: Double = 4_000.0
        const val OSM_REFRESH_TTL_MS: Long = 30L * 60L * 1_000L
        const val OSM_REFRESH_FAILURE_BACKOFF_MS: Long = 30_000L
        const val OSM_REFRESH_MAX_FAILURE_BACKOFF_MS: Long = 30L * 60L * 1_000L
        const val LOCAL_CORE_REFRESH_UPGRADE_RETRY_COOLDOWN_MS: Long = 15 * 60_000L

        const val TWO_STOP_SIGN_ARM_RADIUS_METERS: Double = 80.0
        const val TWO_STOP_SIGN_VALID_STOP_RADIUS_METERS: Double = 32.0
        const val TWO_STOP_SIGN_VALID_STOP_MAX_SPEED_MPH: Double = 7.5
        const val TWO_STOP_SIGN_FULL_STOP_REDEEM_MAX_SPEED_MPH: Double = 2.5
        const val TWO_STOP_SIGN_FULL_STOP_REDEEM_RADIUS_METERS: Double = 25.0
        const val TWO_STOP_SIGN_PASS_GATE_RADIUS_METERS: Double = 18.0
        const val TWO_STOP_SIGN_RECEDE_PAST_METERS: Double = 10.0
        const val TWO_STOP_SIGN_TURN_AWAY_CANCEL_DEG: Double = 45.0
        const val TWO_STOP_SIGN_OBSERVATION_TTL_MS: Long = 45_000L
        const val TWO_STOP_SIGN_MIN_PASS_INTERVAL_MS: Long = 30_000L

        const val AUTO_IGNORE_MATCH_RADIUS_METERS: Double = 15.0
        const val AUTO_IGNORE_MIN_SPEED_MPH: Double = 20.0
        const val AUTO_IGNORE_MIN_APPROACH_SPEED_MPH: Double = 15.0
        const val AUTO_IGNORE_APPROACH_WINDOW_METERS: Double = 60.0
        const val AUTO_IGNORE_APPROACH_TTL_MS: Long = 20_000L
        const val AUTO_IGNORE_HEADING_TOLERANCE_DEG: Double = 35.0
        const val AUTO_IGNORE_MIN_PASSES: Int = 2
        const val AUTO_IGNORE_MIN_PASS_INTERVAL_MS: Long = 5L * 60L * 1_000L
        const val STOP_SIGN_MIN_AHEAD_METERS: Double = 8.0
        const val STOP_SIGN_HOLD_LOW_SPEED_MAX_MPH: Double = 15.0
        const val STOP_SIGN_LOW_SPEED_MIN_AHEAD_METERS: Double = -12.0
        const val STOP_SIGN_CRUISE_SPEED_MIN_AHEAD_METERS: Double = -4.0
        const val TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS: Double = -15.0

        const val OFF_ROUTE_ACTIVE_NAV_MAX_CROSS_TRACK_METERS: Double = 22.0
        const val OFF_ROUTE_ACTIVE_NAV_MAX_HEADING_DEVIATION_DEG: Double = 50.0
        const val T_JUNCTION_BEVEL_STOP_VERTEX_TOLERANCE_METERS: Double = 14.0
        const val UNENRICHED_ARTERIAL_STOP_MAX_CROSS_TRACK_METERS: Double = 3.5
        const val UNENRICHED_ARTERIAL_STOP_MIN_SPEED_MPH: Double = 30.0

        const val SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS: Double = 28.0
        const val NEXT_LEG_STOP_SIGN_TURN_REVEAL_METERS: Double = 35.0
        const val NEXT_LEG_TURN_ANGLE_MIN_DEG: Double = 45.0

        const val IDEA01_SIGNAL_MATCH_RADIUS_METERS: Double = 40.0
        const val IDEA01_SIGNAL_HEADINGLESS_FALLBACK_METERS: Double = 25.0
        const val IDEA01_SIGNAL_HEADING_TOLERANCE_DEG: Double = 40.0
        const val IDEA01_DEMOTE_SUPPRESSION_RADIUS_METERS: Double = 25.0
        const val IDEA01_MIN_CONFIRMED_PASSES: Int = 2

        private const val RLC_DOMINANT_ANCHOR_MAX_ROUTE_LATERAL_METERS: Double = 22.0
        private const val PARALLEL_ROAD_ANCHOR_MIN_CROSS_TRACK_METERS: Double = 12.0
        private const val PARALLEL_ROAD_STOP_MAX_CROSS_TRACK_METERS: Double = 5.0
        private const val BEVELED_CORNER_MAX_CHORD_METERS: Double = 25.0
        private const val IDEA01_BLANK_SESSION_DISTINCT_PASS_GAP_MS: Long = 15L * 60L * 1_000L

        private const val DISK_CACHE_SCHEMA_VERSION: Int = 1
        const val IGNORED_STOP_SIGNS_SCHEMA_VERSION: Int = 2
        private const val DEMOTED_RLC_PROMOTIONS_SCHEMA_VERSION: Int = 1

        @Volatile
        var latestCacheDiagnosticsSnapshot: RoadControlCacheDiagnosticsSnapshot =
            RoadControlCacheDiagnosticsSnapshot()

        private fun buildCacheDiagnosticsSnapshot(
            externalNodes: List<ExternalRoadControlNode>,
            ignoredEntries: List<IgnoredStopSignEntry>
        ): RoadControlCacheDiagnosticsSnapshot {
            var lights = 0
            var stops = 0
            for (i in externalNodes.indices) {
                when (externalNodes[i].controlType) {
                    RoadControlType.TRAFFIC_LIGHT -> lights++
                    RoadControlType.STOP_SIGN -> stops++
                }
            }
            var confirmed = 0
            var pending = 0
            for (i in ignoredEntries.indices) {
                val entry = ignoredEntries[i]
                if (entry.isConfirmedIgnored) {
                    confirmed++
                } else if (entry.passCount > 0) {
                    pending++
                }
            }
            return RoadControlCacheDiagnosticsSnapshot(
                trafficLightCount = lights,
                stopSignCount = stops,
                ignoredConfirmedCount = confirmed,
                ignoredPendingCount = pending
            )
        }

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

        private val sidecarWriteLocks = ConcurrentHashMap<String, Any>()

        private val CONTROL_CHAR_ESCAPES: Array<String> = Array(0x20) { code ->
            "\\u" + code.toString(16).padStart(4, '0')
        }

        private fun lockForSidecarFile(file: File): Any {
            val canonicalKey = try {
                file.canonicalPath
            } catch (_: Throwable) {
                file.absolutePath
            }
            return sidecarWriteLocks[canonicalKey] ?: Any().let { created ->
                sidecarWriteLocks.putIfAbsent(canonicalKey, created) ?: created
            }
        }

        private inline fun writeSidecarAtomically(
            targetFile: File,
            writePayload: (BufferedWriter) -> Unit
        ): Boolean {
            return try {
                synchronized(lockForSidecarFile(targetFile)) {
                    val parent = targetFile.parentFile
                    if (parent != null && !parent.exists()) {
                        parent.mkdirs()
                    }
                    val tmpFile = File(parent, "${targetFile.name}.${UUID.randomUUID()}.tmp")
                    try {
                        FileOutputStream(tmpFile).use { fos ->
                            BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8), 8192).use { writer ->
                                writePayload(writer)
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
                            true
                        } catch (_: Throwable) {
                            try {
                                Files.move(
                                    tmpFile.toPath(),
                                    targetFile.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING
                                )
                                true
                            } catch (_: Throwable) {
                                if (targetFile.exists()) {
                                    targetFile.delete()
                                }
                                tmpFile.renameTo(targetFile)
                            }
                        }
                    } finally {
                        if (tmpFile.exists()) {
                            runCatching { tmpFile.delete() }
                        }
                    }
                }
            } catch (_: Throwable) {
                false
            }
        }

        private fun clearSidecarFileAndTemps(file: File): Boolean {
            return try {
                synchronized(lockForSidecarFile(file)) {
                    val prefix = "${file.name}."
                    val parentDir = file.parentFile ?: file.absoluteFile.parentFile
                    var allTempsCleared = true
                    val legacyTmp = File(file.parentFile, "${file.name}.tmp")
                    if (legacyTmp.exists() && !legacyTmp.delete() && legacyTmp.exists()) {
                        allTempsCleared = false
                    }
                    if (parentDir != null && parentDir.isDirectory) {
                        val siblings = parentDir.listFiles()
                        if (siblings != null) {
                            for (i in siblings.indices) {
                                val sibling = siblings[i]
                                val name = sibling.name
                                if (name.startsWith(prefix) && name.endsWith(".tmp")) {
                                    if (!sibling.delete() && sibling.exists()) {
                                        allTempsCleared = false
                                    }
                                }
                            }
                        }
                    }
                    if (file.exists()) {
                        file.delete()
                    }
                    !file.exists() && allTempsCleared
                }
            } catch (_: Throwable) {
                false
            }
        }

        internal fun shouldPersistMergedExternalNodes(
            diskLoad: List<ExternalRoadControlNode>?,
            replaceExisting: Boolean = false
        ): Boolean = diskLoad != null || replaceExisting

        /**
         * Pure-JVM atomic disk cache writer (`AUD-02` / `C1-AUD-03`) using zero `org.json` Android stubs.
         * Synchronizes per canonical path, writes a versioned JSON envelope to a unique UUID sibling
         * `.tmp` file, flushes/syncs/closes, atomically replaces [cacheFile], and cleans up the `.tmp`
         * sibling in `finally`. Never throws.
         */
        fun savePersistedExternalNodes(
            cacheFile: File,
            nodes: List<ExternalRoadControlNode>
        ): Boolean {
            return writeSidecarAtomically(cacheFile) { writer ->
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
                    writer.write(",\"highwayClass\":")
                    writeJsonString(writer, node.highwayClass)
                    writer.write(",\"isWayEnriched\":")
                    writer.write(if (node.isWayEnriched) "true" else "false")
                    writer.append('}')
                }
                writer.write("]}")
            }
        }

        /**
         * Pure-JVM zero-DOM streaming disk cache loader (`C1-OPT-06` / `C1-OPUS-01`).
         * Returns `emptyList()` (non-null) when [cacheFile] is missing, not a regular file, zero-length,
         * or contains a valid empty `"nodes":[]` envelope. Returns `null` when a non-empty file is
         * corrupt or truncated, fails token parsing, contains non-empty raw `"nodes"` items that all
         * fail validation, or throws any [Throwable] (including [OutOfMemoryError]).
         */
        fun loadPersistedExternalNodesOrNull(cacheFile: File): List<ExternalRoadControlNode>? {
            return try {
                if (!cacheFile.exists() || !cacheFile.isFile || cacheFile.length() == 0L) {
                    return emptyList()
                }
                val loaded = ArrayList<ExternalRoadControlNode>()
                val validCount = parsePersistedExternalNodesStreaming(cacheFile, loaded) ?: return null
                if (validCount == 0) emptyList() else loaded
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * Pure-JVM disk cache loader (`AUD-02`) delegating to [loadPersistedExternalNodesOrNull].
         * Safely returns `emptyList()` on missing, empty, or corrupt files without throwing.
         */
        fun loadPersistedExternalNodes(cacheFile: File): List<ExternalRoadControlNode> =
            loadPersistedExternalNodesOrNull(cacheFile) ?: emptyList()

        /**
         * Pure-JVM zero-DOM streaming node counter (`C1-OPT-06` / `C1-OPUS-01`) applying the exact
         * same envelope and per-node validation as [loadPersistedExternalNodesOrNull] in `O(1)` heap.
         * Safely returns `0` on missing, empty, or corrupt files.
         */
        fun countPersistedExternalNodes(cacheFile: File): Int {
            return try {
                if (!cacheFile.exists() || !cacheFile.isFile || cacheFile.length() == 0L) {
                    return 0
                }
                parsePersistedExternalNodesStreaming(cacheFile, collector = null) ?: 0
            } catch (_: Throwable) {
                0
            }
        }

        /**
         * Explicitly removes the persisted disk cache file and sweeps any stray sibling `.tmp` files
         * matching the target filename prefix. Intended for user-initiated Clear Cache actions. Never throws.
         */
        fun clearPersistedExternalNodes(cacheFile: File): Boolean =
            clearSidecarFileAndTemps(cacheFile)

        /**
         * Pure-JVM atomic writer for `filesDir/ignored_stop_signs.json` (zero `org.json`,
         * zero Room schema migration, strictly excluded from Share Intel).
         */
        fun saveIgnoredStopSigns(
            file: File,
            entries: List<IgnoredStopSignEntry>
        ): Boolean {
            return writeSidecarAtomically(file) { writer ->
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
            }
        }

        /**
         * Pure-JVM zero-DOM streaming loader for `filesDir/ignored_stop_signs.json` (`C1-OPT-06` /
         * `[AUD-120-03]`, schema `v2`, zero `org.json`). Safely returns `emptyList()` on missing,
         * empty, corrupt, or pre-120 `v1` files.
         */
        fun loadIgnoredStopSigns(file: File): List<IgnoredStopSignEntry> {
            return try {
                if (!file.exists() || !file.isFile || file.length() == 0L) {
                    return emptyList()
                }
                BufferedReader(
                    InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8),
                    STREAMING_READER_BUFFER_CHARS
                ).use { reader ->
                    val cursor = StreamingJsonTokenCursor(reader)
                    if (cursor.skipWs() != '{'.code) return emptyList()
                    cursor.nextChar()
                    var sawVersion = false
                    var parsedVersion = -1L
                    var sawEntriesArray = false
                    val loaded = ArrayList<IgnoredStopSignEntry>()
                    if (cursor.skipWs() == '}'.code) {
                        cursor.nextChar()
                        return emptyList()
                    }
                    while (true) {
                        val key = cursor.readString() ?: return emptyList()
                        if (cursor.skipWs() != ':'.code) return emptyList()
                        cursor.nextChar()
                        if (key == "version") {
                            when (cursor.readLongField(depth = 1)) {
                                FieldReadStatus.SYNTAX_ERROR -> return emptyList()
                                FieldReadStatus.PRESENT_VALID -> {
                                    sawVersion = true
                                    parsedVersion = cursor.parsedLong
                                }
                                FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                                    return emptyList()
                                }
                            }
                            if (parsedVersion != IGNORED_STOP_SIGNS_SCHEMA_VERSION.toLong()) {
                                return emptyList()
                            }
                        } else if (key == "entries") {
                            if (cursor.skipWs() != '['.code) return emptyList()
                            cursor.nextChar()
                            sawEntriesArray = true
                            loaded.clear()
                            if (cursor.skipWs() == ']'.code) {
                                cursor.nextChar()
                            } else {
                                while (true) {
                                    if (cursor.skipWs() == '{'.code) {
                                        if (!parseIgnoredStopSignItem(cursor, loaded)) {
                                            return emptyList()
                                        }
                                    } else {
                                        if (!cursor.skipValue(depth = 2)) return emptyList()
                                    }
                                    when (cursor.skipWs()) {
                                        ','.code -> cursor.nextChar()
                                        ']'.code -> {
                                            cursor.nextChar()
                                            break
                                        }
                                        else -> return emptyList()
                                    }
                                }
                            }
                        } else {
                            if (!cursor.skipValue(depth = 1)) return emptyList()
                        }
                        when (cursor.skipWs()) {
                            ','.code -> cursor.nextChar()
                            '}'.code -> {
                                cursor.nextChar()
                                break
                            }
                            else -> return emptyList()
                        }
                    }
                    if (cursor.skipWs() != -1 ||
                        !sawEntriesArray ||
                        !sawVersion ||
                        parsedVersion != IGNORED_STOP_SIGNS_SCHEMA_VERSION.toLong()
                    ) {
                        return emptyList()
                    }
                    loaded
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }

        /**
         * Removes `ignored_stop_signs.json` and sweeps any stray sibling `.tmp` files matching the
         * target filename prefix, clearing both confirmed auto-ignores and pending single-pass records.
         * Never throws.
         */
        fun clearIgnoredStopSigns(file: File): Boolean =
            clearSidecarFileAndTemps(file)

        /**
         * Pure-JVM atomic writer for `filesDir/demoted_rlc_promotions.json` (zero `org.json`,
         * zero Room schema migration). Persists explicit user demotions of `IDEA-01` promoted
         * Red-Light Cameras via per-canonical-path lock and unique UUID sibling `.tmp` + `Files.move`.
         * Never throws.
         */
        fun saveDemotedRlcPromotions(
            file: File,
            entries: List<DemotedRlcPromotionEntry>
        ): Boolean {
            return writeSidecarAtomically(file) { writer ->
                writer.write("{\"version\":")
                writer.write(DEMOTED_RLC_PROMOTIONS_SCHEMA_VERSION.toString())
                writer.write(",\"entries\":[")
                var wroteFirst = false
                for (i in entries.indices) {
                    val entry = entries[i]
                    val cleanId = entry.nodeId.trim()
                    if (cleanId.isEmpty()) continue
                    if (!entry.latitude.isFinite() || !entry.longitude.isFinite() ||
                        entry.latitude !in -90.0..90.0 || entry.longitude !in -180.0..180.0
                    ) {
                        continue
                    }
                    if (wroteFirst) {
                        writer.append(',')
                    } else {
                        wroteFirst = true
                    }
                    writer.write("{\"nodeId\":")
                    writeJsonString(writer, cleanId)
                    writer.write(",\"lat\":")
                    writer.write(entry.latitude.toString())
                    writer.write(",\"lon\":")
                    writer.write(entry.longitude.toString())
                    writer.write(",\"demotedAtMs\":")
                    writer.write(entry.demotedAtMs.toString())
                    writer.append('}')
                }
                writer.write("]}")
            }
        }

        /**
         * Pure-JVM zero-DOM streaming loader for `filesDir/demoted_rlc_promotions.json` (`C1-OPT-06`,
         * zero `org.json`). Safely returns `emptyList()` on missing, empty, or corrupt files.
         */
        fun loadDemotedRlcPromotions(file: File): List<DemotedRlcPromotionEntry> {
            return try {
                if (!file.exists() || !file.isFile || file.length() == 0L) {
                    return emptyList()
                }
                BufferedReader(
                    InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8),
                    STREAMING_READER_BUFFER_CHARS
                ).use { reader ->
                    val cursor = StreamingJsonTokenCursor(reader)
                    if (cursor.skipWs() != '{'.code) return emptyList()
                    cursor.nextChar()
                    var sawEntriesArray = false
                    val loaded = ArrayList<DemotedRlcPromotionEntry>()
                    if (cursor.skipWs() == '}'.code) {
                        cursor.nextChar()
                        return emptyList()
                    }
                    while (true) {
                        val key = cursor.readString() ?: return emptyList()
                        if (cursor.skipWs() != ':'.code) return emptyList()
                        cursor.nextChar()
                        if (key == "entries") {
                            if (cursor.skipWs() != '['.code) return emptyList()
                            cursor.nextChar()
                            sawEntriesArray = true
                            loaded.clear()
                            if (cursor.skipWs() == ']'.code) {
                                cursor.nextChar()
                            } else {
                                while (true) {
                                    if (cursor.skipWs() == '{'.code) {
                                        if (!parseDemotedRlcPromotionItem(cursor, loaded)) {
                                            return emptyList()
                                        }
                                    } else {
                                        if (!cursor.skipValue(depth = 2)) return emptyList()
                                    }
                                    when (cursor.skipWs()) {
                                        ','.code -> cursor.nextChar()
                                        ']'.code -> {
                                            cursor.nextChar()
                                            break
                                        }
                                        else -> return emptyList()
                                    }
                                }
                            }
                        } else {
                            if (!cursor.skipValue(depth = 1)) return emptyList()
                        }
                        when (cursor.skipWs()) {
                            ','.code -> cursor.nextChar()
                            '}'.code -> {
                                cursor.nextChar()
                                break
                            }
                            else -> return emptyList()
                        }
                    }
                    if (cursor.skipWs() != -1 || !sawEntriesArray) return emptyList()
                    loaded
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }

        /**
         * Removes `demoted_rlc_promotions.json` and sweeps any stray sibling `.tmp` files matching
         * the target filename prefix. Never throws.
         */
        fun clearDemotedRlcPromotions(file: File): Boolean =
            clearSidecarFileAndTemps(file)

        private const val STREAMING_READER_BUFFER_CHARS: Int = 8192

        private enum class ItemParseOutcome {
            SYNTAX_ERROR,
            INVALID,
            VALID
        }

        private enum class FieldReadStatus {
            SYNTAX_ERROR,
            NULL_VALUE,
            PRESENT_VALID,
            PRESENT_INVALID
        }

        private fun parsePersistedExternalNodesStreaming(
            cacheFile: File,
            collector: MutableList<ExternalRoadControlNode>?
        ): Int? {
            BufferedReader(
                InputStreamReader(FileInputStream(cacheFile), StandardCharsets.UTF_8),
                STREAMING_READER_BUFFER_CHARS
            ).use { reader ->
                val cursor = StreamingJsonTokenCursor(reader)
                if (cursor.skipWs() != '{'.code) return null
                cursor.nextChar()
                if (cursor.skipWs() == '}'.code) {
                    cursor.nextChar()
                    return null
                }
                var sawNodesArray = false
                var rawItemCount = 0
                var validCount = 0
                while (true) {
                    val key = cursor.readString() ?: return null
                    if (cursor.skipWs() != ':'.code) return null
                    cursor.nextChar()
                    if (key == "nodes") {
                        if (cursor.skipWs() != '['.code) return null
                        cursor.nextChar()
                        sawNodesArray = true
                        rawItemCount = 0
                        validCount = 0
                        collector?.clear()
                        if (cursor.skipWs() == ']'.code) {
                            cursor.nextChar()
                        } else {
                            while (true) {
                                rawItemCount++
                                if (cursor.skipWs() == '{'.code) {
                                    when (parseExternalNodeItem(cursor, collector)) {
                                        ItemParseOutcome.SYNTAX_ERROR -> return null
                                        ItemParseOutcome.VALID -> validCount++
                                        ItemParseOutcome.INVALID -> Unit
                                    }
                                } else {
                                    if (!cursor.skipValue(depth = 2)) return null
                                }
                                when (cursor.skipWs()) {
                                    ','.code -> cursor.nextChar()
                                    ']'.code -> {
                                        cursor.nextChar()
                                        break
                                    }
                                    else -> return null
                                }
                            }
                        }
                    } else {
                        if (!cursor.skipValue(depth = 1)) return null
                    }
                    when (cursor.skipWs()) {
                        ','.code -> cursor.nextChar()
                        '}'.code -> {
                            cursor.nextChar()
                            break
                        }
                        else -> return null
                    }
                }
                if (cursor.skipWs() != -1 || !sawNodesArray) return null
                if (rawItemCount > 0 && validCount == 0) return null
                return validCount
            }
        }

        private fun parseExternalNodeItem(
            cursor: StreamingJsonTokenCursor,
            collector: MutableList<ExternalRoadControlNode>?
        ): ItemParseOutcome {
            if (cursor.skipWs() != '{'.code) return ItemParseOutcome.SYNTAX_ERROR
            cursor.nextChar()
            if (cursor.skipWs() == '}'.code) {
                cursor.nextChar()
                return ItemParseOutcome.INVALID
            }
            val captureOptionalStrings = collector != null
            var hasPrimaryId = false
            var primaryId = ""
            var hasAliasNodeId = false
            var aliasNodeId = ""
            var controlTypeRaw = ""

            var hasPrimaryLat = false
            var primaryLatValid = false
            var primaryLat = 0.0
            var hasAliasLatitude = false
            var aliasLatitudeValid = false
            var aliasLatitude = 0.0

            var hasPrimaryLon = false
            var primaryLonValid = false
            var primaryLon = 0.0
            var hasAliasLongitude = false
            var aliasLongitudeValid = false
            var aliasLongitude = 0.0

            var roadName = ""
            var providerId = ""
            var sourceTag = ""
            var highwayClass = ""
            var isWayEnriched = false

            while (true) {
                val key = cursor.readString() ?: return ItemParseOutcome.SYNTAX_ERROR
                if (cursor.skipWs() != ':'.code) return ItemParseOutcome.SYNTAX_ERROR
                cursor.nextChar()
                when (key) {
                    "id" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryId = false
                            primaryId = ""
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryId = true
                            primaryId = cursor.parsedString
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryId = true
                            primaryId = ""
                        }
                    }
                    "nodeId" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasNodeId = false
                            aliasNodeId = ""
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasNodeId = true
                            aliasNodeId = cursor.parsedString
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasNodeId = true
                            aliasNodeId = ""
                        }
                    }
                    "controlType" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.PRESENT_VALID -> controlTypeRaw = cursor.parsedString
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> controlTypeRaw = ""
                    }
                    "lat" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryLat = false
                            primaryLatValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryLat = true
                            primaryLatValid = true
                            primaryLat = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryLat = true
                            primaryLatValid = false
                        }
                    }
                    "latitude" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasLatitude = false
                            aliasLatitudeValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasLatitude = true
                            aliasLatitudeValid = true
                            aliasLatitude = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasLatitude = true
                            aliasLatitudeValid = false
                        }
                    }
                    "lon" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryLon = false
                            primaryLonValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryLon = true
                            primaryLonValid = true
                            primaryLon = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryLon = true
                            primaryLonValid = false
                        }
                    }
                    "longitude" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasLongitude = false
                            aliasLongitudeValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasLongitude = true
                            aliasLongitudeValid = true
                            aliasLongitude = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasLongitude = true
                            aliasLongitudeValid = false
                        }
                    }
                    "roadName" -> when (cursor.readTrimmedStringField(depth = 2, capture = captureOptionalStrings)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.PRESENT_VALID -> roadName = cursor.parsedString
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> roadName = ""
                    }
                    "providerId" -> when (cursor.readTrimmedStringField(depth = 2, capture = captureOptionalStrings)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.PRESENT_VALID -> providerId = cursor.parsedString
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> providerId = ""
                    }
                    "sourceTag" -> when (cursor.readTrimmedStringField(depth = 2, capture = captureOptionalStrings)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.PRESENT_VALID -> sourceTag = cursor.parsedString
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> sourceTag = ""
                    }
                    "highwayClass" -> when (cursor.readTrimmedStringField(depth = 2, capture = captureOptionalStrings)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.PRESENT_VALID -> highwayClass = cursor.parsedString
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> highwayClass = ""
                    }
                    "isWayEnriched" -> when (cursor.readBooleanField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return ItemParseOutcome.SYNTAX_ERROR
                        FieldReadStatus.PRESENT_VALID -> isWayEnriched = cursor.parsedBoolean
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> isWayEnriched = false
                    }
                    else -> {
                        if (!cursor.skipValue(depth = 3)) return ItemParseOutcome.SYNTAX_ERROR
                    }
                }
                when (cursor.skipWs()) {
                    ','.code -> cursor.nextChar()
                    '}'.code -> {
                        cursor.nextChar()
                        break
                    }
                    else -> return ItemParseOutcome.SYNTAX_ERROR
                }
            }

            val id = primaryId.ifEmpty { aliasNodeId }
            if (id.isEmpty()) return ItemParseOutcome.INVALID
            val controlType = when {
                controlTypeRaw.equals(RoadControlType.TRAFFIC_LIGHT.name, ignoreCase = true) ->
                    RoadControlType.TRAFFIC_LIGHT
                controlTypeRaw.equals(RoadControlType.STOP_SIGN.name, ignoreCase = true) ->
                    RoadControlType.STOP_SIGN
                else -> return ItemParseOutcome.INVALID
            }
            val latValid = if (hasPrimaryLat) primaryLatValid else (hasAliasLatitude && aliasLatitudeValid)
            val lonValid = if (hasPrimaryLon) primaryLonValid else (hasAliasLongitude && aliasLongitudeValid)
            if (!latValid || !lonValid) return ItemParseOutcome.INVALID
            val lat = if (hasPrimaryLat) primaryLat else aliasLatitude
            val lon = if (hasPrimaryLon) primaryLon else aliasLongitude
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                return ItemParseOutcome.INVALID
            }
            if (collector != null) {
                collector.add(
                    ExternalRoadControlNode(
                        id = id,
                        controlType = controlType,
                        latitude = lat,
                        longitude = lon,
                        roadName = roadName,
                        providerId = providerId.ifBlank { OverpassRoadControlProvider.PROVIDER_ID },
                        sourceTag = sourceTag,
                        highwayClass = highwayClass,
                        isWayEnriched = isWayEnriched
                    )
                )
            }
            return ItemParseOutcome.VALID
        }

        private fun parseIgnoredStopSignItem(
            cursor: StreamingJsonTokenCursor,
            collector: MutableList<IgnoredStopSignEntry>
        ): Boolean {
            if (cursor.skipWs() != '{'.code) return false
            cursor.nextChar()
            if (cursor.skipWs() == '}'.code) {
                cursor.nextChar()
                return true
            }
            var hasPrimaryNodeId = false
            var primaryNodeId = ""
            var hasAliasId = false
            var aliasId = ""

            var hasPrimaryLat = false
            var primaryLatValid = false
            var primaryLat = 0.0
            var hasAliasLatitude = false
            var aliasLatitudeValid = false
            var aliasLatitude = 0.0

            var hasPrimaryLon = false
            var primaryLonValid = false
            var primaryLon = 0.0
            var hasAliasLongitude = false
            var aliasLongitudeValid = false
            var aliasLongitude = 0.0

            var headingValid = false
            var headingDeg = 0.0

            var hasPassCount = false
            var passCountRaw = 1L
            var hasFirstPassAtMs = false
            var firstPassAtMs = 0L
            var hasLastPassAtMs = false
            var lastPassAtMs = 0L
            var hasIgnoredFlag = false
            var ignoredFlag = false

            while (true) {
                val key = cursor.readString() ?: return false
                if (cursor.skipWs() != ':'.code) return false
                cursor.nextChar()
                when (key) {
                    "nodeId" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryNodeId = false
                            primaryNodeId = ""
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryNodeId = true
                            primaryNodeId = cursor.parsedString
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryNodeId = true
                            primaryNodeId = ""
                        }
                    }
                    "id" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasId = false
                            aliasId = ""
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasId = true
                            aliasId = cursor.parsedString
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasId = true
                            aliasId = ""
                        }
                    }
                    "lat" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryLat = false
                            primaryLatValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryLat = true
                            primaryLatValid = true
                            primaryLat = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryLat = true
                            primaryLatValid = false
                        }
                    }
                    "latitude" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasLatitude = false
                            aliasLatitudeValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasLatitude = true
                            aliasLatitudeValid = true
                            aliasLatitude = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasLatitude = true
                            aliasLatitudeValid = false
                        }
                    }
                    "lon" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryLon = false
                            primaryLonValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryLon = true
                            primaryLonValid = true
                            primaryLon = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryLon = true
                            primaryLonValid = false
                        }
                    }
                    "longitude" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasLongitude = false
                            aliasLongitudeValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasLongitude = true
                            aliasLongitudeValid = true
                            aliasLongitude = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasLongitude = true
                            aliasLongitudeValid = false
                        }
                    }
                    "headingDeg" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.PRESENT_VALID -> {
                            headingValid = true
                            headingDeg = cursor.parsedDouble
                        }
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                            headingValid = false
                        }
                    }
                    "passCount" -> when (cursor.readLongField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPassCount = true
                            passCountRaw = cursor.parsedLong
                        }
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                            hasPassCount = false
                        }
                    }
                    "firstPassAtMs" -> when (cursor.readLongField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.PRESENT_VALID -> {
                            hasFirstPassAtMs = true
                            firstPassAtMs = cursor.parsedLong
                        }
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                            hasFirstPassAtMs = false
                        }
                    }
                    "lastPassAtMs" -> when (cursor.readLongField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.PRESENT_VALID -> {
                            hasLastPassAtMs = true
                            lastPassAtMs = cursor.parsedLong
                        }
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                            hasLastPassAtMs = false
                        }
                    }
                    "ignored" -> when (cursor.readBooleanField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.PRESENT_VALID -> {
                            hasIgnoredFlag = true
                            ignoredFlag = cursor.parsedBoolean
                        }
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                            hasIgnoredFlag = false
                        }
                    }
                    else -> {
                        if (!cursor.skipValue(depth = 3)) return false
                    }
                }
                when (cursor.skipWs()) {
                    ','.code -> cursor.nextChar()
                    '}'.code -> {
                        cursor.nextChar()
                        break
                    }
                    else -> return false
                }
            }

            val nodeId = primaryNodeId.ifEmpty { aliasId }
            if (nodeId.isEmpty() || !headingValid) return true
            val latValid = if (hasPrimaryLat) primaryLatValid else (hasAliasLatitude && aliasLatitudeValid)
            val lonValid = if (hasPrimaryLon) primaryLonValid else (hasAliasLongitude && aliasLongitudeValid)
            if (!latValid || !lonValid) return true
            val lat = if (hasPrimaryLat) primaryLat else aliasLatitude
            val lon = if (hasPrimaryLon) primaryLon else aliasLongitude
            if (!lat.isFinite() || !lon.isFinite() ||
                lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
                !headingDeg.isFinite()
            ) {
                return true
            }
            val passCount = (if (hasPassCount) passCountRaw else 1L).toInt().coerceAtLeast(1)
            val resolvedFirstPass = if (hasFirstPassAtMs) firstPassAtMs else 0L
            val resolvedLastPass = if (hasLastPassAtMs) lastPassAtMs else resolvedFirstPass
            val resolvedIgnored = if (hasIgnoredFlag) ignoredFlag else (passCount >= AUTO_IGNORE_MIN_PASSES)
            collector.add(
                IgnoredStopSignEntry(
                    nodeId = nodeId,
                    latitude = lat,
                    longitude = lon,
                    headingDeg = normalizeHeadingDeg(headingDeg),
                    passCount = passCount,
                    firstPassAtMs = resolvedFirstPass,
                    lastPassAtMs = resolvedLastPass,
                    ignored = resolvedIgnored || passCount >= AUTO_IGNORE_MIN_PASSES
                )
            )
            return true
        }

        private fun parseDemotedRlcPromotionItem(
            cursor: StreamingJsonTokenCursor,
            collector: MutableList<DemotedRlcPromotionEntry>
        ): Boolean {
            if (cursor.skipWs() != '{'.code) return false
            cursor.nextChar()
            if (cursor.skipWs() == '}'.code) {
                cursor.nextChar()
                return true
            }
            var hasPrimaryNodeId = false
            var primaryNodeId = ""
            var hasAliasId = false
            var aliasId = ""

            var hasPrimaryLat = false
            var primaryLatValid = false
            var primaryLat = 0.0
            var hasAliasLatitude = false
            var aliasLatitudeValid = false
            var aliasLatitude = 0.0

            var hasPrimaryLon = false
            var primaryLonValid = false
            var primaryLon = 0.0
            var hasAliasLongitude = false
            var aliasLongitudeValid = false
            var aliasLongitude = 0.0

            var hasDemotedAtMs = false
            var demotedAtMs = 0L

            while (true) {
                val key = cursor.readString() ?: return false
                if (cursor.skipWs() != ':'.code) return false
                cursor.nextChar()
                when (key) {
                    "nodeId" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryNodeId = false
                            primaryNodeId = ""
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryNodeId = true
                            primaryNodeId = cursor.parsedString
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryNodeId = true
                            primaryNodeId = ""
                        }
                    }
                    "id" -> when (cursor.readTrimmedStringField(depth = 2, capture = true)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasId = false
                            aliasId = ""
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasId = true
                            aliasId = cursor.parsedString
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasId = true
                            aliasId = ""
                        }
                    }
                    "lat" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryLat = false
                            primaryLatValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryLat = true
                            primaryLatValid = true
                            primaryLat = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryLat = true
                            primaryLatValid = false
                        }
                    }
                    "latitude" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasLatitude = false
                            aliasLatitudeValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasLatitude = true
                            aliasLatitudeValid = true
                            aliasLatitude = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasLatitude = true
                            aliasLatitudeValid = false
                        }
                    }
                    "lon" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasPrimaryLon = false
                            primaryLonValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasPrimaryLon = true
                            primaryLonValid = true
                            primaryLon = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasPrimaryLon = true
                            primaryLonValid = false
                        }
                    }
                    "longitude" -> when (cursor.readDoubleField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.NULL_VALUE -> {
                            hasAliasLongitude = false
                            aliasLongitudeValid = false
                        }
                        FieldReadStatus.PRESENT_VALID -> {
                            hasAliasLongitude = true
                            aliasLongitudeValid = true
                            aliasLongitude = cursor.parsedDouble
                        }
                        FieldReadStatus.PRESENT_INVALID -> {
                            hasAliasLongitude = true
                            aliasLongitudeValid = false
                        }
                    }
                    "demotedAtMs" -> when (cursor.readLongField(depth = 2)) {
                        FieldReadStatus.SYNTAX_ERROR -> return false
                        FieldReadStatus.PRESENT_VALID -> {
                            hasDemotedAtMs = true
                            demotedAtMs = cursor.parsedLong
                        }
                        FieldReadStatus.NULL_VALUE, FieldReadStatus.PRESENT_INVALID -> {
                            hasDemotedAtMs = false
                        }
                    }
                    else -> {
                        if (!cursor.skipValue(depth = 3)) return false
                    }
                }
                when (cursor.skipWs()) {
                    ','.code -> cursor.nextChar()
                    '}'.code -> {
                        cursor.nextChar()
                        break
                    }
                    else -> return false
                }
            }

            val nodeId = primaryNodeId.ifEmpty { aliasId }
            if (nodeId.isEmpty()) return true
            val latValid = if (hasPrimaryLat) primaryLatValid else (hasAliasLatitude && aliasLatitudeValid)
            val lonValid = if (hasPrimaryLon) primaryLonValid else (hasAliasLongitude && aliasLongitudeValid)
            if (!latValid || !lonValid) return true
            val lat = if (hasPrimaryLat) primaryLat else aliasLatitude
            val lon = if (hasPrimaryLon) primaryLon else aliasLongitude
            if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                return true
            }
            collector.add(
                DemotedRlcPromotionEntry(
                    nodeId = nodeId,
                    latitude = lat,
                    longitude = lon,
                    demotedAtMs = if (hasDemotedAtMs) demotedAtMs else 0L
                )
            )
            return true
        }

        private class StreamingJsonTokenCursor(private val reader: BufferedReader) {
            companion object {
                private const val NO_CHAR = -2
                private const val MAX_DEPTH = 64
                private const val INITIAL_BUFFER_CAPACITY = 128
                private const val MAX_REUSED_BUFFER_CAPACITY = 65_536
            }

            private var peeked: Int = NO_CHAR
            private var tokenBuffer = StringBuilder(INITIAL_BUFFER_CAPACITY)

            var lastNumberIsFloating: Boolean = false
                private set
            var parsedString: String = ""
                private set
            var parsedDouble: Double = 0.0
                private set
            var parsedLong: Long = 0L
                private set
            var parsedBoolean: Boolean = false
                private set

            fun peek(): Int {
                if (peeked == NO_CHAR) {
                    peeked = reader.read()
                }
                return peeked
            }

            fun nextChar(): Int {
                val current = peeked
                return if (current != NO_CHAR) {
                    peeked = NO_CHAR
                    current
                } else {
                    reader.read()
                }
            }

            fun skipWs(): Int {
                while (true) {
                    when (val ch = peek()) {
                        ' '.code, '\t'.code, '\n'.code, '\r'.code -> {
                            peeked = NO_CHAR
                        }
                        else -> return ch
                    }
                }
            }

            private fun prepareBuffer(): StringBuilder {
                if (tokenBuffer.capacity() > MAX_REUSED_BUFFER_CAPACITY) {
                    tokenBuffer = StringBuilder(INITIAL_BUFFER_CAPACITY)
                } else {
                    tokenBuffer.setLength(0)
                }
                return tokenBuffer
            }

            private fun finishBufferString(): String {
                val built = tokenBuffer.toString()
                if (tokenBuffer.capacity() > MAX_REUSED_BUFFER_CAPACITY) {
                    tokenBuffer = StringBuilder(INITIAL_BUFFER_CAPACITY)
                } else {
                    tokenBuffer.setLength(0)
                }
                return built
            }

            fun readString(): String? = scanString(capture = true)

            fun skipString(): Boolean = scanString(capture = false) != null

            private fun scanString(capture: Boolean): String? {
                if (skipWs() != '"'.code) return null
                nextChar()
                val buf = if (capture) prepareBuffer() else null
                while (true) {
                    val ch = nextChar()
                    if (ch < 0) return null
                    when {
                        ch == '"'.code -> return if (capture) finishBufferString() else ""
                        ch == '\\'.code -> {
                            when (nextChar()) {
                                '"'.code -> buf?.append('"')
                                '\\'.code -> buf?.append('\\')
                                '/'.code -> buf?.append('/')
                                'b'.code -> buf?.append('\b')
                                'f'.code -> buf?.append('\u000C')
                                'n'.code -> buf?.append('\n')
                                'r'.code -> buf?.append('\r')
                                't'.code -> buf?.append('\t')
                                'u'.code -> {
                                    val d0 = hexVal(nextChar()); if (d0 < 0) return null
                                    val d1 = hexVal(nextChar()); if (d1 < 0) return null
                                    val d2 = hexVal(nextChar()); if (d2 < 0) return null
                                    val d3 = hexVal(nextChar()); if (d3 < 0) return null
                                    val codeUnit = (d0 shl 12) or (d1 shl 8) or (d2 shl 4) or d3
                                    buf?.append(codeUnit.toChar())
                                }
                                else -> return null
                            }
                        }
                        ch < 0x20 -> return null
                        else -> buf?.append(ch.toChar())
                    }
                }
            }

            private fun hexVal(ch: Int): Int = when (ch) {
                in '0'.code..'9'.code -> ch - '0'.code
                in 'a'.code..'f'.code -> ch - 'a'.code + 10
                in 'A'.code..'F'.code -> ch - 'A'.code + 10
                else -> -1
            }

            fun consumeLiteral(literal: String): Boolean {
                skipWs()
                for (i in 0 until literal.length) {
                    if (nextChar() != literal[i].code) return false
                }
                return true
            }

            fun readRawNumberToken(): String? {
                val first = skipWs()
                if (first != '-'.code && first !in '0'.code..'9'.code) return null
                val buf = prepareBuffer()
                if (first == '-'.code) {
                    buf.append('-')
                    nextChar()
                }
                val leadDigit = peek()
                if (leadDigit !in '0'.code..'9'.code) return null
                if (leadDigit == '0'.code) {
                    buf.append('0')
                    nextChar()
                    if (peek() in '0'.code..'9'.code) return null
                } else {
                    while (peek() in '0'.code..'9'.code) {
                        buf.append(nextChar().toChar())
                    }
                }
                var isFloating = false
                if (peek() == '.'.code) {
                    isFloating = true
                    buf.append('.')
                    nextChar()
                    if (peek() !in '0'.code..'9'.code) return null
                    while (peek() in '0'.code..'9'.code) {
                        buf.append(nextChar().toChar())
                    }
                }
                val exp = peek()
                if (exp == 'e'.code || exp == 'E'.code) {
                    isFloating = true
                    buf.append(nextChar().toChar())
                    val sign = peek()
                    if (sign == '+'.code || sign == '-'.code) {
                        buf.append(nextChar().toChar())
                    }
                    if (peek() !in '0'.code..'9'.code) return null
                    while (peek() in '0'.code..'9'.code) {
                        buf.append(nextChar().toChar())
                    }
                }
                lastNumberIsFloating = isFloating
                return finishBufferString()
            }

            fun readTrimmedStringField(depth: Int, capture: Boolean): FieldReadStatus {
                return when (skipWs()) {
                    'n'.code -> if (consumeLiteral("null")) FieldReadStatus.NULL_VALUE else FieldReadStatus.SYNTAX_ERROR
                    '"'.code -> if (capture) {
                        val str = readString() ?: return FieldReadStatus.SYNTAX_ERROR
                        parsedString = str.trim()
                        FieldReadStatus.PRESENT_VALID
                    } else {
                        if (!skipString()) FieldReadStatus.SYNTAX_ERROR else {
                            parsedString = ""
                            FieldReadStatus.PRESENT_VALID
                        }
                    }
                    else -> if (!skipValue(depth + 1)) FieldReadStatus.SYNTAX_ERROR else {
                        parsedString = ""
                        FieldReadStatus.PRESENT_INVALID
                    }
                }
            }

            fun readDoubleField(depth: Int): FieldReadStatus {
                return when (skipWs()) {
                    'n'.code -> if (consumeLiteral("null")) FieldReadStatus.NULL_VALUE else FieldReadStatus.SYNTAX_ERROR
                    '-'.code, in '0'.code..'9'.code -> {
                        val token = readRawNumberToken() ?: return FieldReadStatus.SYNTAX_ERROR
                        val d = token.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return FieldReadStatus.SYNTAX_ERROR
                        parsedDouble = d
                        FieldReadStatus.PRESENT_VALID
                    }
                    '"'.code -> {
                        val str = readString() ?: return FieldReadStatus.SYNTAX_ERROR
                        val d = str.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                        if (d != null) {
                            parsedDouble = d
                            FieldReadStatus.PRESENT_VALID
                        } else {
                            FieldReadStatus.PRESENT_INVALID
                        }
                    }
                    else -> if (!skipValue(depth + 1)) FieldReadStatus.SYNTAX_ERROR else FieldReadStatus.PRESENT_INVALID
                }
            }

            fun readLongField(depth: Int): FieldReadStatus {
                return when (skipWs()) {
                    'n'.code -> if (consumeLiteral("null")) FieldReadStatus.NULL_VALUE else FieldReadStatus.SYNTAX_ERROR
                    '-'.code, in '0'.code..'9'.code -> {
                        val token = readRawNumberToken() ?: return FieldReadStatus.SYNTAX_ERROR
                        val l = if (!lastNumberIsFloating) {
                            token.toLongOrNull() ?: token.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
                        } else {
                            token.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
                        } ?: return FieldReadStatus.SYNTAX_ERROR
                        parsedLong = l
                        FieldReadStatus.PRESENT_VALID
                    }
                    '"'.code -> {
                        val str = readString() ?: return FieldReadStatus.SYNTAX_ERROR
                        val l = str.trim().toLongOrNull()
                        if (l != null) {
                            parsedLong = l
                            FieldReadStatus.PRESENT_VALID
                        } else {
                            FieldReadStatus.PRESENT_INVALID
                        }
                    }
                    else -> if (!skipValue(depth + 1)) FieldReadStatus.SYNTAX_ERROR else FieldReadStatus.PRESENT_INVALID
                }
            }

            fun readBooleanField(depth: Int): FieldReadStatus {
                return when (skipWs()) {
                    'n'.code -> if (consumeLiteral("null")) FieldReadStatus.NULL_VALUE else FieldReadStatus.SYNTAX_ERROR
                    't'.code -> if (consumeLiteral("true")) {
                        parsedBoolean = true
                        FieldReadStatus.PRESENT_VALID
                    } else {
                        FieldReadStatus.SYNTAX_ERROR
                    }
                    'f'.code -> if (consumeLiteral("false")) {
                        parsedBoolean = false
                        FieldReadStatus.PRESENT_VALID
                    } else {
                        FieldReadStatus.SYNTAX_ERROR
                    }
                    '"'.code -> {
                        val str = readString() ?: return FieldReadStatus.SYNTAX_ERROR
                        when {
                            str.equals("true", ignoreCase = true) -> {
                                parsedBoolean = true
                                FieldReadStatus.PRESENT_VALID
                            }
                            str.equals("false", ignoreCase = true) -> {
                                parsedBoolean = false
                                FieldReadStatus.PRESENT_VALID
                            }
                            else -> FieldReadStatus.PRESENT_INVALID
                        }
                    }
                    else -> if (!skipValue(depth + 1)) FieldReadStatus.SYNTAX_ERROR else FieldReadStatus.PRESENT_INVALID
                }
            }

            fun skipValue(depth: Int = 0): Boolean {
                if (depth > MAX_DEPTH) return false
                return when (skipWs()) {
                    '{'.code -> skipObject(depth + 1)
                    '['.code -> skipArray(depth + 1)
                    '"'.code -> skipString()
                    't'.code -> consumeLiteral("true")
                    'f'.code -> consumeLiteral("false")
                    'n'.code -> consumeLiteral("null")
                    '-'.code, in '0'.code..'9'.code -> {
                        val token = readRawNumberToken() ?: return false
                        if (lastNumberIsFloating) {
                            token.toDoubleOrNull()?.isFinite() == true
                        } else {
                            token.toLongOrNull() != null || token.toDoubleOrNull()?.isFinite() == true
                        }
                    }
                    else -> false
                }
            }

            private fun skipObject(depth: Int): Boolean {
                if (depth > MAX_DEPTH) return false
                if (skipWs() != '{'.code) return false
                nextChar()
                if (skipWs() == '}'.code) {
                    nextChar()
                    return true
                }
                while (true) {
                    if (!skipString()) return false
                    if (skipWs() != ':'.code) return false
                    nextChar()
                    if (!skipValue(depth)) return false
                    when (skipWs()) {
                        ','.code -> nextChar()
                        '}'.code -> {
                            nextChar()
                            return true
                        }
                        else -> return false
                    }
                }
            }

            private fun skipArray(depth: Int): Boolean {
                if (depth > MAX_DEPTH) return false
                if (skipWs() != '['.code) return false
                nextChar()
                if (skipWs() == ']'.code) {
                    nextChar()
                    return true
                }
                while (true) {
                    if (!skipValue(depth)) return false
                    when (skipWs()) {
                        ','.code -> nextChar()
                        ']'.code -> {
                            nextChar()
                            return true
                        }
                        else -> return false
                    }
                }
            }
        }

        /**
         * Pure-JVM check returning `true` when [nodeId] or `(lat, lon)` within [radiusMeters]
         * (default `25.0 m`) has been explicitly demoted from `IDEA-01` RLC promotion.
         */
        fun isDemotedRlcPromotion(
            nodeId: String,
            lat: Double,
            lon: Double,
            demotedEntries: List<DemotedRlcPromotionEntry>,
            radiusMeters: Double = IDEA01_DEMOTE_SUPPRESSION_RADIUS_METERS
        ): Boolean {
            if (demotedEntries.isEmpty()) return false
            val cleanId = nodeId.trim()
            val hasValidCoords = lat.isFinite() && lon.isFinite() &&
                lat in -90.0..90.0 && lon in -180.0..180.0
            val safeRadius = if (radiusMeters.isFinite()) {
                radiusMeters.coerceAtLeast(0.0)
            } else {
                IDEA01_DEMOTE_SUPPRESSION_RADIUS_METERS
            }
            val targetPt = if (hasValidCoords) LatLngPoint(lat, lon) else null
            for (i in demotedEntries.indices) {
                val entry = demotedEntries[i]
                if (cleanId.isNotEmpty() && entry.nodeId.trim() == cleanId) {
                    return true
                }
                if (targetPt != null && entry.latitude.isFinite() && entry.longitude.isFinite()) {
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
         * Pure-JVM helper returning the confirmed auto-ignored [IgnoredStopSignEntry] subset
         * whose heading matches [headingDeg] within [headingToleranceDeg] (`35 deg`).
         */
        fun resolveHeadingMatchedIgnoredStopSigns(
            ignoredEntries: List<IgnoredStopSignEntry>,
            headingDeg: Double?,
            headingToleranceDeg: Double = AUTO_IGNORE_HEADING_TOLERANCE_DEG
        ): List<IgnoredStopSignEntry> {
            if (ignoredEntries.isEmpty() || headingDeg == null || !headingDeg.isFinite()) {
                return emptyList()
            }
            val safeHeadingTol = if (headingToleranceDeg.isFinite()) {
                headingToleranceDeg.coerceIn(1.0, 90.0)
            } else {
                AUTO_IGNORE_HEADING_TOLERANCE_DEG
            }
            val normalizedHeading = normalizeHeadingDeg(headingDeg)
            var matched: ArrayList<IgnoredStopSignEntry>? = null
            for (i in ignoredEntries.indices) {
                val entry = ignoredEntries[i]
                if (!entry.isConfirmedIgnored || !entry.headingDeg.isFinite()) continue
                if (angularDifferenceDeg(normalizedHeading, entry.headingDeg) <= safeHeadingTol) {
                    val list = matched ?: ArrayList<IgnoredStopSignEntry>(4).also { matched = it }
                    list.add(entry)
                }
            }
            return matched ?: emptyList()
        }

        internal fun filterExternalNodesWithActiveIgnoredEntries(
            externalNodes: List<ExternalRoadControlNode>,
            activeHeadingMatchedIgnoredEntries: List<IgnoredStopSignEntry>,
            matchRadiusMeters: Double = AUTO_IGNORE_MATCH_RADIUS_METERS
        ): List<ExternalRoadControlNode> {
            if (externalNodes.isEmpty() || activeHeadingMatchedIgnoredEntries.isEmpty()) {
                return externalNodes
            }
            val safeRadius = if (matchRadiusMeters.isFinite()) {
                matchRadiusMeters.coerceAtLeast(0.0)
            } else {
                AUTO_IGNORE_MATCH_RADIUS_METERS
            }
            return externalNodes.filter { node ->
                if (node.controlType != RoadControlType.STOP_SIGN ||
                    !node.latitude.isFinite() ||
                    !node.longitude.isFinite()
                ) {
                    true
                } else {
                    val targetPt = LatLngPoint(node.latitude, node.longitude)
                    var isIgnored = false
                    for (i in activeHeadingMatchedIgnoredEntries.indices) {
                        val entry = activeHeadingMatchedIgnoredEntries[i]
                        if (node.id.isNotBlank() && entry.nodeId == node.id) {
                            isIgnored = true
                            break
                        }
                        if (entry.latitude.isFinite() && entry.longitude.isFinite()) {
                            val dist = AheadFilter.haversineMeters(
                                targetPt,
                                LatLngPoint(entry.latitude, entry.longitude)
                            )
                            if (dist.isFinite() && dist <= safeRadius) {
                                isIgnored = true
                                break
                            }
                        }
                    }
                    !isIgnored
                }
            }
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
            val activeMatched = resolveHeadingMatchedIgnoredStopSigns(
                ignoredEntries = ignoredEntries,
                headingDeg = headingDeg
            )
            return filterExternalNodesWithActiveIgnoredEntries(
                externalNodes = externalNodes,
                activeHeadingMatchedIgnoredEntries = activeMatched
            )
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
         * Pure-JVM 2-strike behavioral stop-sign auto-hide tick evaluator (`[BUG-06]` Two Stop Sign Rule):
         * - Strictly evaluates [RoadControlType.STOP_SIGN] only ([RoadControlType.TRAFFIC_LIGHT] is
         *   never tracked or hidden).
         * - `USER_LOCKED` and active local overrides within `25.0 m` ([MANUAL_OVERRIDE_MATCH_RADIUS_METERS])
         *   are strictly immune.
         * - Arms in both Free Drive (`routePoints.isEmpty()`) and Active Nav (including `< 20 mph`)
         *   whenever a stop sign surfaces in [surfacedUpcomingControls] within `<= 80.0 m` and `±35.0°`
         *   heading, while also preserving `>= highwayShortcutMinSpeedMph` (`20.0 mph`) on-corridor
         *   external OSM stop-sign pass tracking.
         * - Valid stop (`speedMph <= validStopMaxSpeedMph` within `<= 32.0 m`) marks `stoppedValid = true`
         *   and removes/resets any pending unconfirmed directional strike (`passCount > 0 && !isConfirmedIgnored`)
         *   back to `0`.
         * - Discards an active observation with `0` strike change if the vehicle turns
         *   `> turnAwayCancelDeltaDeg` (`45.0°`) away before `minDistanceMeters <= 18.0 m` or if the
         *   observation expires (`> 45_000L`).
         * - Once `minDistanceMeters <= 18.0 m`, vehicle heading stayed within `±35.0°` of
         *   `approachHeadingDeg`, `stoppedValid == false`, and the vehicle recedes `>= 10.0 m` past
         *   the node along `approachHeadingDeg` (honoring [minPassIntervalMs]), increments directional
         *   `passCount` (`1 -> Strike 1`, `>= minStrikesToHide (2) -> ignored = true`).
         */
        fun evaluateTwoStopSignRuleTick(
            existingEntries: List<IgnoredStopSignEntry>,
            activeObservations: Map<String, StopSignApproachObservation>,
            surfacedUpcomingControls: List<UpcomingRoadControl>,
            externalNodes: List<ExternalRoadControlNode>,
            localOverrides: List<LearnedRoadControlEntity>,
            carPt: LatLngPoint,
            carHeadingDeg: Double?,
            speedMph: Double,
            routePoints: List<LatLngPoint> = emptyList(),
            nowMs: Long,
            validStopMaxSpeedMph: Double = TWO_STOP_SIGN_VALID_STOP_MAX_SPEED_MPH,
            highwayShortcutMinSpeedMph: Double = AUTO_IGNORE_MIN_SPEED_MPH,
            turnAwayCancelDeltaDeg: Double = 45.0,
            minStrikesToHide: Int = AUTO_IGNORE_MIN_PASSES,
            minPassIntervalMs: Long = 30_000L,
            activeRouteRoadName: String? = null,
            trafficCameras: List<TrafficCamera> = emptyList(),
            fullStopRedeemMaxSpeedMph: Double = TWO_STOP_SIGN_FULL_STOP_REDEEM_MAX_SPEED_MPH
        ): Pair<StopSignPassEvaluationResult, Map<String, StopSignApproachObservation>> {
            if (!carPt.lat.isFinite() || !carPt.lng.isFinite()) {
                return StopSignPassEvaluationResult(existingEntries, changed = false) to activeObservations
            }

            val safeValidStopMaxSpeed = if (validStopMaxSpeedMph.isFinite()) {
                validStopMaxSpeedMph.coerceAtLeast(0.0)
            } else {
                TWO_STOP_SIGN_VALID_STOP_MAX_SPEED_MPH
            }
            val safeFullStopRedeemMaxSpeed = if (fullStopRedeemMaxSpeedMph.isFinite()) {
                fullStopRedeemMaxSpeedMph.coerceAtLeast(0.0)
            } else {
                TWO_STOP_SIGN_FULL_STOP_REDEEM_MAX_SPEED_MPH
            }
            val safeHighwayMinSpeed = if (highwayShortcutMinSpeedMph.isFinite()) {
                highwayShortcutMinSpeedMph.coerceAtLeast(0.0)
            } else {
                AUTO_IGNORE_MIN_SPEED_MPH
            }
            val safeTurnAwayCancelDeg = if (turnAwayCancelDeltaDeg.isFinite()) {
                turnAwayCancelDeltaDeg.coerceIn(1.0, 180.0)
            } else {
                TWO_STOP_SIGN_TURN_AWAY_CANCEL_DEG
            }
            val safeMinStrikes = minStrikesToHide.coerceAtLeast(1)
            val safeMinPassIntervalMs = minPassIntervalMs.coerceAtLeast(0L)
            val validCarHeading = resolveActiveNavRouteCorridorBearingFallbackDeg(
                point = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints
            )
            val safeSpeedMph = if (speedMph.isFinite()) speedMph.coerceAtLeast(0.0) else Double.NaN

            val protectedOverrides = partitionManualRoadControlOverrides(localOverrides).activeOverrides
            fun isProtectedByLocalOverride(pt: LatLngPoint): Boolean {
                for (idx in protectedOverrides.indices) {
                    val override = protectedOverrides[idx]
                    val dist = AheadFilter.haversineMeters(
                        pt,
                        LatLngPoint(override.latitude, override.longitude)
                    )
                    if (dist.isFinite() && dist <= MANUAL_OVERRIDE_MATCH_RADIUS_METERS) {
                        return true
                    }
                }
                return false
            }

            val nonStopExternalIds: Set<String> by lazy(LazyThreadSafetyMode.NONE) {
                if (externalNodes.isEmpty()) {
                    emptySet()
                } else {
                    val ids = HashSet<String>()
                    for (idx in externalNodes.indices) {
                        val ext = externalNodes[idx]
                        if (ext.controlType != RoadControlType.STOP_SIGN && ext.id.isNotBlank()) {
                            ids.add(ext.id)
                        }
                    }
                    ids
                }
            }

            val mutableEntries = ArrayList<IgnoredStopSignEntry>(existingEntries)
            var entriesChanged = false
            val newlyIgnoredNodeIds = ArrayList<String>()

            // Full-Stop Redemption ([AUD-120-03]): a genuine <= 2.5 mph full stop within <= 25.0 m
            // and +-35.0 deg redeems any confirmed-ignored stop sign in that approach direction.
            if (safeSpeedMph.isFinite() &&
                safeSpeedMph <= safeFullStopRedeemMaxSpeed &&
                validCarHeading != null
            ) {
                var idx = mutableEntries.lastIndex
                while (idx >= 0) {
                    val entry = mutableEntries[idx]
                    if (entry.isConfirmedIgnored &&
                        entry.latitude.isFinite() &&
                        entry.longitude.isFinite() &&
                        entry.headingDeg.isFinite() &&
                        angularDifferenceDeg(validCarHeading, entry.headingDeg) <= AUTO_IGNORE_HEADING_TOLERANCE_DEG
                    ) {
                        val dist = AheadFilter.haversineMeters(
                            carPt,
                            LatLngPoint(entry.latitude, entry.longitude)
                        )
                        if (dist.isFinite() && dist <= TWO_STOP_SIGN_FULL_STOP_REDEEM_RADIUS_METERS) {
                            mutableEntries.removeAt(idx)
                            entriesChanged = true
                        }
                    }
                    idx--
                }
            }

            fun resetPendingUnconfirmedStrike(nodeId: String, nodePt: LatLngPoint, headingDeg: Double) {
                var idx = mutableEntries.lastIndex
                while (idx >= 0) {
                    val entry = mutableEntries[idx]
                    if (!entry.isConfirmedIgnored &&
                        entry.passCount > 0 &&
                        entry.headingDeg.isFinite() &&
                        angularDifferenceDeg(headingDeg, entry.headingDeg) <= AUTO_IGNORE_HEADING_TOLERANCE_DEG
                    ) {
                        val sameNode = entry.nodeId == nodeId ||
                            (entry.latitude.isFinite() && entry.longitude.isFinite() &&
                                AheadFilter.haversineMeters(
                                    nodePt,
                                    LatLngPoint(entry.latitude, entry.longitude)
                                ) <= AUTO_IGNORE_MATCH_RADIUS_METERS)
                        if (sameNode) {
                            mutableEntries.removeAt(idx)
                            entriesChanged = true
                        }
                    }
                    idx--
                }
            }

            fun isAlreadyConfirmedIgnored(nodeId: String, nodePt: LatLngPoint, headingDeg: Double): Boolean {
                for (idx in mutableEntries.indices) {
                    val entry = mutableEntries[idx]
                    if (!entry.isConfirmedIgnored || !entry.headingDeg.isFinite()) continue
                    if (angularDifferenceDeg(headingDeg, entry.headingDeg) > AUTO_IGNORE_HEADING_TOLERANCE_DEG) {
                        continue
                    }
                    if (entry.nodeId == nodeId) return true
                    if (entry.latitude.isFinite() && entry.longitude.isFinite() &&
                        AheadFilter.haversineMeters(
                            nodePt,
                            LatLngPoint(entry.latitude, entry.longitude)
                        ) <= AUTO_IGNORE_MATCH_RADIUS_METERS
                    ) {
                        return true
                    }
                }
                return false
            }

            val nextObservations = LinkedHashMap<String, StopSignApproachObservation>()
            val handledNodeIds = HashSet<String>(activeObservations.size + 4)

            // 1. Advance, validate, cancel, stop-reset, or score active approach observations
            for ((key, obs) in activeObservations) {
                val cleanId = obs.nodeId.ifBlank { key }
                if (cleanId.isBlank()) continue
                handledNodeIds.add(cleanId)

                if (cleanId in nonStopExternalIds) continue
                if (!obs.latitude.isFinite() || !obs.longitude.isFinite() || !obs.approachHeadingDeg.isFinite()) {
                    continue
                }
                val expired = (obs.armedAtMs > 0L && (nowMs - obs.armedAtMs) > TWO_STOP_SIGN_OBSERVATION_TTL_MS) ||
                    (obs.lastUpdatedAtMs > 0L && (nowMs - obs.lastUpdatedAtMs) > TWO_STOP_SIGN_OBSERVATION_TTL_MS)
                if (expired) continue

                val nodePt = LatLngPoint(obs.latitude, obs.longitude)
                if (isProtectedByLocalOverride(nodePt)) continue

                val normalizedApproachHeading = normalizeHeadingDeg(obs.approachHeadingDeg)
                if (isAlreadyConfirmedIgnored(cleanId, nodePt, normalizedApproachHeading)) continue

                val dist = AheadFilter.haversineMeters(carPt, nodePt)
                if (!dist.isFinite() || dist > 160.0) continue

                val updatedMinDist = minOf(obs.minDistanceMeters, dist)
                val updatedMinSpeed = if (safeSpeedMph.isFinite()) {
                    minOf(obs.minSpeedMph, safeSpeedMph)
                } else {
                    obs.minSpeedMph
                }

                val headingDeltaDeg = if (validCarHeading != null) {
                    angularDifferenceDeg(validCarHeading, normalizedApproachHeading)
                } else {
                    null
                }

                // Rule (e): turn-away cancellation before entering <= 18.0 m pass gate (0 strike change)
                if (updatedMinDist > TWO_STOP_SIGN_PASS_GATE_RADIUS_METERS &&
                    headingDeltaDeg != null &&
                    headingDeltaDeg > safeTurnAwayCancelDeg
                ) {
                    continue
                }

                val isValidStopNow = dist <= TWO_STOP_SIGN_VALID_STOP_RADIUS_METERS &&
                    safeSpeedMph.isFinite() &&
                    safeSpeedMph <= safeValidStopMaxSpeed &&
                    (headingDeltaDeg == null || headingDeltaDeg <= safeTurnAwayCancelDeg)
                val updatedStoppedValid = obs.stoppedValid || isValidStopNow
                if (isValidStopNow) {
                    resetPendingUnconfirmedStrike(cleanId, nodePt, normalizedApproachHeading)
                }

                if (updatedMinDist > TWO_STOP_SIGN_PASS_GATE_RADIUS_METERS) {
                    nextObservations[cleanId] = obs.copy(
                        nodeId = cleanId,
                        approachHeadingDeg = normalizedApproachHeading,
                        minSpeedMph = updatedMinSpeed,
                        minDistanceMeters = updatedMinDist,
                        stoppedValid = updatedStoppedValid,
                        lastUpdatedAtMs = nowMs
                    )
                    continue
                }

                // Inside or past the <= 18.0 m pass gate: heading must stay within +-35.0 deg
                if (headingDeltaDeg != null && headingDeltaDeg > AUTO_IGNORE_HEADING_TOLERANCE_DEG) {
                    continue
                }

                val signedPastMeters = if (dist < 0.05) {
                    0.0
                } else {
                    val bearingFromNodeToCar = AheadFilter.bearingDegrees(nodePt, carPt)
                    dist * cos(Math.toRadians(angularDifferenceDeg(bearingFromNodeToCar, normalizedApproachHeading)))
                }

                if (signedPastMeters >= TWO_STOP_SIGN_RECEDE_PAST_METERS) {
                    if (!updatedStoppedValid && headingDeltaDeg != null) {
                        val existingIdx = mutableEntries.indexOfFirst { entry ->
                            entry.headingDeg.isFinite() &&
                                angularDifferenceDeg(
                                    normalizedApproachHeading,
                                    entry.headingDeg
                                ) <= AUTO_IGNORE_HEADING_TOLERANCE_DEG &&
                                (entry.nodeId == cleanId ||
                                    (entry.latitude.isFinite() && entry.longitude.isFinite() &&
                                        AheadFilter.haversineMeters(
                                            nodePt,
                                            LatLngPoint(entry.latitude, entry.longitude)
                                        ) <= AUTO_IGNORE_MATCH_RADIUS_METERS))
                        }

                        if (existingIdx < 0) {
                            val nowIgnored = 1 >= safeMinStrikes
                            mutableEntries.add(
                                IgnoredStopSignEntry(
                                    nodeId = cleanId,
                                    latitude = obs.latitude,
                                    longitude = obs.longitude,
                                    headingDeg = normalizedApproachHeading,
                                    passCount = 1,
                                    firstPassAtMs = nowMs,
                                    lastPassAtMs = nowMs,
                                    ignored = nowIgnored
                                )
                            )
                            entriesChanged = true
                            if (nowIgnored) {
                                newlyIgnoredNodeIds.add(cleanId)
                            }
                        } else {
                            val prior = mutableEntries[existingIdx]
                            if (!prior.isConfirmedIgnored) {
                                val elapsedMs = nowMs - prior.lastPassAtMs
                                if (prior.lastPassAtMs <= 0L || elapsedMs >= safeMinPassIntervalMs) {
                                    val nextCount = prior.passCount + 1
                                    val nowIgnored = nextCount >= safeMinStrikes
                                    mutableEntries[existingIdx] = prior.copy(
                                        passCount = nextCount,
                                        lastPassAtMs = nowMs,
                                        ignored = nowIgnored
                                    )
                                    entriesChanged = true
                                    if (nowIgnored) {
                                        newlyIgnoredNodeIds.add(prior.nodeId)
                                    }
                                }
                            }
                        }
                    }
                    // Completed pass (whether validly stopped or strike recorded) -> remove from active observations
                    continue
                }

                nextObservations[cleanId] = obs.copy(
                    nodeId = cleanId,
                    approachHeadingDeg = normalizedApproachHeading,
                    minSpeedMph = updatedMinSpeed,
                    minDistanceMeters = updatedMinDist,
                    stoppedValid = updatedStoppedValid,
                    lastUpdatedAtMs = nowMs
                )
            }

            // Direct valid-stop reset fallback if vehicle is already stopped within <= 32 m of a
            // pending unconfirmed strike after the control dropped inside < 8 m lookahead
            if (safeSpeedMph.isFinite() && safeSpeedMph <= safeValidStopMaxSpeed && validCarHeading != null) {
                var idx = mutableEntries.lastIndex
                while (idx >= 0) {
                    val entry = mutableEntries[idx]
                    if (!entry.isConfirmedIgnored &&
                        entry.passCount > 0 &&
                        entry.latitude.isFinite() &&
                        entry.longitude.isFinite() &&
                        entry.headingDeg.isFinite() &&
                        angularDifferenceDeg(validCarHeading, entry.headingDeg) <= AUTO_IGNORE_HEADING_TOLERANCE_DEG
                    ) {
                        val entryPt = LatLngPoint(entry.latitude, entry.longitude)
                        val dist = AheadFilter.haversineMeters(carPt, entryPt)
                        if (dist.isFinite() &&
                            dist <= TWO_STOP_SIGN_VALID_STOP_RADIUS_METERS &&
                            !isProtectedByLocalOverride(entryPt)
                        ) {
                            mutableEntries.removeAt(idx)
                            entriesChanged = true
                        }
                    }
                    idx--
                }
            }

            // 2. Arm new observations from surfaced upcoming STOP_SIGN controls (Free Drive & Active Nav, any speed)
            if (validCarHeading != null) {
                for (idx in surfacedUpcomingControls.indices) {
                    val ctrl = surfacedUpcomingControls[idx]
                    if (ctrl.controlType != RoadControlType.STOP_SIGN) continue
                    if (ctrl.source == RoadControlSource.USER_LOCKED) continue
                    if (ctrl.id.isBlank() || ctrl.id in handledNodeIds || ctrl.id in nextObservations) continue
                    if (ctrl.id in nonStopExternalIds) continue
                    if (!ctrl.latitude.isFinite() || !ctrl.longitude.isFinite()) continue

                    val ctrlPt = LatLngPoint(ctrl.latitude, ctrl.longitude)
                    if (isProtectedByLocalOverride(ctrlPt)) continue

                    val dist = AheadFilter.haversineMeters(carPt, ctrlPt)
                    if (!dist.isFinite() || dist > TWO_STOP_SIGN_ARM_RADIUS_METERS) continue

                    val ctrlHeading = ctrl.headingDeg?.takeIf { it.isFinite() }
                    if (ctrlHeading != null &&
                        angularDifferenceDeg(validCarHeading, ctrlHeading) > AUTO_IGNORE_HEADING_TOLERANCE_DEG
                    ) {
                        continue
                    }
                    if (dist >= 0.05) {
                        val bearingToCtrl = AheadFilter.bearingDegrees(carPt, ctrlPt)
                        if (angularDifferenceDeg(validCarHeading, bearingToCtrl) > AUTO_IGNORE_HEADING_TOLERANCE_DEG) {
                            continue
                        }
                    }

                    if (isAlreadyConfirmedIgnored(ctrl.id, ctrlPt, validCarHeading)) continue

                    val isStoppedAtArm = dist <= TWO_STOP_SIGN_VALID_STOP_RADIUS_METERS &&
                        safeSpeedMph.isFinite() &&
                        safeSpeedMph <= safeValidStopMaxSpeed
                    if (isStoppedAtArm) {
                        resetPendingUnconfirmedStrike(ctrl.id, ctrlPt, validCarHeading)
                    }

                    nextObservations[ctrl.id] = StopSignApproachObservation(
                        nodeId = ctrl.id,
                        latitude = ctrl.latitude,
                        longitude = ctrl.longitude,
                        approachHeadingDeg = validCarHeading,
                        armedBySurfacedAlert = true,
                        minSpeedMph = if (safeSpeedMph.isFinite()) safeSpeedMph else Double.POSITIVE_INFINITY,
                        minDistanceMeters = dist,
                        stoppedValid = isStoppedAtArm,
                        armedAtMs = nowMs,
                        lastUpdatedAtMs = nowMs
                    )
                    handledNodeIds.add(ctrl.id)
                }

                // 3. Preserve >= highwayShortcutMinSpeedMph on-corridor external STOP_SIGN pass tracking
                //    strictly gated to true on-route non-signalized stop signs ([AUD-120-03]).
                if (routePoints.size >= 2 &&
                    safeSpeedMph.isFinite() &&
                    safeSpeedMph >= safeHighwayMinSpeed &&
                    externalNodes.isNotEmpty()
                ) {
                    val maxSignalSuppressLatDeltaDeg =
                        (SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS / SPHERICAL_METERS_PER_DEGREE_LAT) + 1e-4

                    fun isSuppressedByNearbySignalOrRlc(stopPt: LatLngPoint): Boolean {
                        for (k in externalNodes.indices) {
                            val ext = externalNodes[k]
                            if (ext.controlType != RoadControlType.TRAFFIC_LIGHT) continue
                            if (!ext.latitude.isFinite() || !ext.longitude.isFinite()) continue
                            if (abs(ext.latitude - stopPt.lat) > maxSignalSuppressLatDeltaDeg) continue
                            val d = AheadFilter.haversineMeters(
                                stopPt,
                                LatLngPoint(ext.latitude, ext.longitude)
                            )
                            if (d.isFinite() && d <= SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS) {
                                return true
                            }
                        }
                        for (k in protectedOverrides.indices) {
                            val ov = protectedOverrides[k]
                            if (RoadControlType.fromStorageName(ov.controlType) != RoadControlType.TRAFFIC_LIGHT) {
                                continue
                            }
                            if (!ov.latitude.isFinite() || !ov.longitude.isFinite()) continue
                            if (abs(ov.latitude - stopPt.lat) > maxSignalSuppressLatDeltaDeg) continue
                            val d = AheadFilter.haversineMeters(
                                stopPt,
                                LatLngPoint(ov.latitude, ov.longitude)
                            )
                            if (d.isFinite() && d <= SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS) {
                                return true
                            }
                        }
                        for (k in trafficCameras.indices) {
                            val cam = trafficCameras[k]
                            if (cam.type != TrafficCameraType.RED_LIGHT_CAMERA &&
                                cam.type != TrafficCameraType.COMBINED
                            ) {
                                continue
                            }
                            if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                            if (abs(cam.lat - stopPt.lat) > maxSignalSuppressLatDeltaDeg) continue
                            val d = AheadFilter.haversineMeters(
                                stopPt,
                                LatLngPoint(cam.lat, cam.lng)
                            )
                            if (d.isFinite() && d <= SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS) {
                                return true
                            }
                        }
                        return false
                    }

                    for (idx in externalNodes.indices) {
                        val node = externalNodes[idx]
                        if (node.controlType != RoadControlType.STOP_SIGN) continue
                        if (node.id.isBlank() || node.id in handledNodeIds || node.id in nextObservations) continue
                        if (!node.latitude.isFinite() || !node.longitude.isFinite()) continue

                        val nodePt = LatLngPoint(node.latitude, node.longitude)
                        val dist = AheadFilter.haversineMeters(carPt, nodePt)
                        if (!dist.isFinite() || dist > TWO_STOP_SIGN_ARM_RADIUS_METERS) continue

                        val distToRoute = distanceToRoutePolylineMeters(nodePt, routePoints)
                        if (!distToRoute.isFinite() || distToRoute > EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS) {
                            continue
                        }
                        if (isRoadNameMismatchForExternalStopSign(node.roadName, activeRouteRoadName)) {
                            continue
                        }
                        val isBlock3TurnOrRamp = (!activeRouteRoadName.isNullOrBlank() &&
                            (isUnnamedOrRampRoadLabel(activeRouteRoadName) ||
                                RAMP_TRANSITION_ROAD_NAME_REGEX.containsMatchIn(activeRouteRoadName))) ||
                            isAtUpcomingRouteTurnApproach(nodePt, routePoints)
                        if (shouldSuppressUnenrichedBlankNameArterialStopSign(
                                controlType = RoadControlType.STOP_SIGN,
                                controlRoadName = node.roadName,
                                isWayEnriched = node.isWayEnriched,
                                crossTrackMeters = distToRoute,
                                userLocked = false,
                                isExternalOsm = true,
                                activeRouteRoadName = activeRouteRoadName,
                                currentSpeedMph = safeSpeedMph,
                                isTurnOrRampApproach = isBlock3TurnOrRamp
                            )
                        ) {
                            continue
                        }
                        if (isSuppressedByNearbySignalOrRlc(nodePt)) {
                            continue
                        }

                        val routeTangent = resolveNearestRouteTangentBearingDeg(nodePt, routePoints)
                        if (routeTangent != null && routeTangent.isFinite() &&
                            angularDifferenceDeg(validCarHeading, routeTangent) > AUTO_IGNORE_HEADING_TOLERANCE_DEG
                        ) {
                            continue
                        }

                        if (dist > TWO_STOP_SIGN_PASS_GATE_RADIUS_METERS) {
                            val bearingToNode = AheadFilter.bearingDegrees(carPt, nodePt)
                            if (angularDifferenceDeg(validCarHeading, bearingToNode) > AUTO_IGNORE_HEADING_TOLERANCE_DEG) {
                                continue
                            }
                        } else if (dist >= 0.05) {
                            val bearingFromNodeToCar = AheadFilter.bearingDegrees(nodePt, carPt)
                            val signedPast = dist * cos(
                                Math.toRadians(angularDifferenceDeg(bearingFromNodeToCar, validCarHeading))
                            )
                            if (signedPast >= TWO_STOP_SIGN_RECEDE_PAST_METERS) {
                                continue
                            }
                        }

                        if (isProtectedByLocalOverride(nodePt)) continue
                        if (isAlreadyConfirmedIgnored(node.id, nodePt, validCarHeading)) continue

                        nextObservations[node.id] = StopSignApproachObservation(
                            nodeId = node.id,
                            latitude = node.latitude,
                            longitude = node.longitude,
                            approachHeadingDeg = validCarHeading,
                            armedBySurfacedAlert = false,
                            minSpeedMph = safeSpeedMph,
                            minDistanceMeters = dist,
                            stoppedValid = false,
                            armedAtMs = nowMs,
                            lastUpdatedAtMs = nowMs
                        )
                        handledNodeIds.add(node.id)
                    }
                }
            }

            val evalResult = if (entriesChanged) {
                StopSignPassEvaluationResult(
                    updatedEntries = mutableEntries,
                    changed = true,
                    newlyIgnoredNodeIds = newlyIgnoredNodeIds
                )
            } else {
                StopSignPassEvaluationResult(
                    updatedEntries = existingEntries,
                    changed = false
                )
            }
            return evalResult to nextObservations
        }

        /**
         * Pure-JVM two-tier Overpass fetch radius planner (`[AUD-120-01]`):
         * - Snaps [requestedRadiusMi] to `{10, 15, 25}` via [sanitizeRoadControlRadiusMi] and clamps
         *   [localCoreRadiusMi] to `3..9` miles (`7 mi` default -> `14x14 mi` local core).
         * - Returns single-tier `listOf(sanitized)` when `sanitized < 15` (`10 mi`).
         * - Returns core-first `listOf(safeCore, sanitized)` during opportunistic syncs
         *   (`!isManualRetry`) when `cachedStopSignCount <= 0` or `consecutiveFailures >= 1`.
         * - Otherwise returns regional-first `listOf(sanitized, safeCore)` so full-radius failures
         *   or timeouts fall back to the `7 mi` local core in the same pass.
         */
        fun resolveTwoTierRoadControlFetchRadiiMi(
            requestedRadiusMi: Int,
            isManualRetry: Boolean,
            cachedStopSignCount: Int,
            consecutiveFailures: Int = 0,
            localCoreRadiusMi: Int = LOCAL_CORE_ROAD_CONTROL_RADIUS_MI
        ): List<Int> {
            val sanitized = sanitizeRoadControlRadiusMi(requestedRadiusMi)
            val safeCore = localCoreRadiusMi.coerceIn(3, 9)
            if (sanitized < 15) {
                return listOf(sanitized)
            }
            return if (!isManualRetry && (cachedStopSignCount <= 0 || consecutiveFailures >= 1)) {
                listOf(safeCore, sanitized)
            } else {
                listOf(sanitized, safeCore)
            }
        }

        /**
         * Pure-JVM `O(N)` Add-Only / Replace merger for external road-control nodes (`AUD-10` /
         * `[AUD-120-01]`):
         * - Fail-closed: Returns [existing] untouched whenever [incoming] is empty in both modes.
         * - Replace (`replaceExisting = true`): Returns [incoming] deduplicated via
         *   [OverpassRoadControlProvider.dedupeExternalRoadControlNodes], or retains cached
         *   [RoadControlType.STOP_SIGN] nodes merged/deduped with [incoming] when
         *   [preserveExistingStopSignsOnZeroIncoming] is `true` and [incoming] contains zero stop
         *   signs so a traffic-light-only response never wipes cached stop signs.
         * - Add-Only (`replaceExisting = false`): Combines [existing] + [incoming], collapsing
         *   exact `(id, controlType)` pairs first (preserving existing coordinates/order while
         *   upgrading blank `roadName` when [incoming] supplies a non-blank name), then delegates
         *   spatial deduplication to [OverpassRoadControlProvider.dedupeExternalRoadControlNodes].
         */
        fun mergeExternalRoadControlNodes(
            existing: List<ExternalRoadControlNode>,
            incoming: List<ExternalRoadControlNode>,
            replaceExisting: Boolean = false,
            toleranceMeters: Double = EFFECTIVE_DEDUPE_RADIUS_METERS,
            preserveExistingStopSignsOnZeroIncoming: Boolean = false
        ): List<ExternalRoadControlNode> {
            if (incoming.isEmpty()) return existing
            if (replaceExisting) {
                if (preserveExistingStopSignsOnZeroIncoming &&
                    incoming.none { it.controlType == RoadControlType.STOP_SIGN }
                ) {
                    val retainedStopSigns = existing.filter { it.controlType == RoadControlType.STOP_SIGN }
                    if (retainedStopSigns.isNotEmpty()) {
                        return mergeExternalRoadControlNodes(
                            existing = retainedStopSigns,
                            incoming = incoming,
                            replaceExisting = false,
                            toleranceMeters = toleranceMeters,
                            preserveExistingStopSignsOnZeroIncoming = false
                        )
                    }
                }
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
                    val upgradeFromWayEnriched = !prior.isWayEnriched && node.isWayEnriched
                    val nextRoadName = when {
                        upgradeFromWayEnriched && node.roadName.isNotBlank() -> node.roadName
                        prior.roadName.isBlank() && node.roadName.isNotBlank() -> node.roadName
                        else -> prior.roadName
                    }
                    val nextHighwayClass = when {
                        upgradeFromWayEnriched && node.highwayClass.isNotBlank() -> node.highwayClass
                        prior.highwayClass.isBlank() && node.highwayClass.isNotBlank() -> node.highwayClass
                        else -> prior.highwayClass
                    }
                    val nextWayEnriched = prior.isWayEnriched || node.isWayEnriched
                    if (nextRoadName != prior.roadName ||
                        nextHighwayClass != prior.highwayClass ||
                        nextWayEnriched != prior.isWayEnriched
                    ) {
                        combined[priorIdx] = prior.copy(
                            roadName = nextRoadName,
                            highwayClass = nextHighwayClass,
                            isWayEnriched = nextWayEnriched
                        )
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
            val latDelta = safeWindowMeters / SPHERICAL_METERS_PER_DEGREE_LAT
            val cosLat = cos(Math.toRadians(abs(centerLat).coerceAtMost(85.0))).coerceAtLeast(0.05)
            val lonDelta = safeWindowMeters / (SPHERICAL_METERS_PER_DEGREE_LAT * cosLat)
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
         * Pure-JVM lat/lon bounding-window pre-filter (`C2-OPT-26`) restricting merged
         * [TrafficCamera] entries once per tick to the local `+-980 m` window before
         * 75 m RLC corroboration and 28 m signal-intersection stop-sign suppression.
         */
        fun filterTrafficCamerasWithinBoundingWindow(
            trafficCameras: List<TrafficCamera>,
            centerLat: Double,
            centerLon: Double,
            windowMeters: Double = LOCAL_CAMERA_PREFILTER_WINDOW_METERS
        ): List<TrafficCamera> {
            if (trafficCameras.isEmpty() || !centerLat.isFinite() || !centerLon.isFinite()) {
                return emptyList()
            }
            val safeWindowMeters = if (windowMeters.isFinite()) {
                windowMeters.coerceAtLeast(0.0)
            } else {
                LOCAL_CAMERA_PREFILTER_WINDOW_METERS
            }
            val latDelta = safeWindowMeters / SPHERICAL_METERS_PER_DEGREE_LAT
            val cosLat = cos(Math.toRadians(abs(centerLat).coerceAtMost(85.0))).coerceAtLeast(0.05)
            val lonDelta = safeWindowMeters / (SPHERICAL_METERS_PER_DEGREE_LAT * cosLat)
            val minLat = centerLat - latDelta
            val maxLat = centerLat + latDelta
            val minLon = centerLon - lonDelta
            val maxLon = centerLon + lonDelta

            val filtered = ArrayList<TrafficCamera>()
            for (i in trafficCameras.indices) {
                val cam = trafficCameras[i]
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                if (cam.lat in minLat..maxLat && cam.lng in minLon..maxLon) {
                    filtered.add(cam)
                }
            }
            return filtered
        }

        /**
         * Pure-JVM fast lat/lon bounding-box pre-filter (`[OPUS-03]`) keeping strictly
         * [RoadControlType.TRAFFIC_LIGHT] external nodes within [maxRadiusMeters] of at least one
         * [ConfirmedMrcdHotspotAnchor] so `IDEA-01` background promotion never resolves 50k+ metro
         * stop signs or distant signals.
         */
        internal fun prefilterTrafficLightNodesNearMrcdHotspots(
            externalNodes: List<ExternalRoadControlNode>,
            hotspots: List<ConfirmedMrcdHotspotAnchor>,
            maxRadiusMeters: Double = IDEA01_SIGNAL_MATCH_RADIUS_METERS + TOMBSTONE_SUPPRESSION_RADIUS_METERS + 35.0
        ): List<ExternalRoadControlNode> {
            if (externalNodes.isEmpty() || hotspots.isEmpty()) return emptyList()
            val safeRadiusMeters = if (maxRadiusMeters.isFinite()) {
                maxRadiusMeters.coerceAtLeast(0.0)
            } else {
                IDEA01_SIGNAL_MATCH_RADIUS_METERS + TOMBSTONE_SUPPRESSION_RADIUS_METERS + 35.0
            }

            val boxMinLats = DoubleArray(hotspots.size)
            val boxMaxLats = DoubleArray(hotspots.size)
            val boxMinLons = DoubleArray(hotspots.size)
            val boxMaxLons = DoubleArray(hotspots.size)
            val boxAnchorLats = DoubleArray(hotspots.size)
            val boxAnchorLons = DoubleArray(hotspots.size)
            var validBoxCount = 0
            var globalMinLat = Double.POSITIVE_INFINITY
            var globalMaxLat = Double.NEGATIVE_INFINITY
            var globalMinLon = Double.POSITIVE_INFINITY
            var globalMaxLon = Double.NEGATIVE_INFINITY
            var maxAbsHotspotLat = 0.0

            val paddedMeters = safeRadiusMeters * 1.01
            val latDelta = paddedMeters / 111_320.0

            for (hIdx in hotspots.indices) {
                val hotspot = hotspots[hIdx]
                val hLat = hotspot.anchorLat
                val hLon = hotspot.anchorLon
                if (!hLat.isFinite() || !hLon.isFinite() ||
                    hLat !in -90.0..90.0 || hLon !in -180.0..180.0
                ) {
                    continue
                }
                val absLat = abs(hLat).coerceAtMost(85.0)
                if (absLat > maxAbsHotspotLat) {
                    maxAbsHotspotLat = absLat
                }
                val cosLat = cos(Math.toRadians(absLat)).coerceAtLeast(0.05)
                val lonDelta = paddedMeters / (111_320.0 * cosLat)
                val minLat = hLat - latDelta
                val maxLat = hLat + latDelta
                val minLon = hLon - lonDelta
                val maxLon = hLon + lonDelta

                boxMinLats[validBoxCount] = minLat
                boxMaxLats[validBoxCount] = maxLat
                boxMinLons[validBoxCount] = minLon
                boxMaxLons[validBoxCount] = maxLon
                boxAnchorLats[validBoxCount] = hLat
                boxAnchorLons[validBoxCount] = hLon
                validBoxCount++

                if (minLat < globalMinLat) globalMinLat = minLat
                if (maxLat > globalMaxLat) globalMaxLat = maxLat
                if (minLon < globalMinLon) globalMinLon = minLon
                if (maxLon > globalMaxLon) globalMaxLon = maxLon
            }

            if (validBoxCount == 0) return emptyList()

            val filtered = ArrayList<ExternalRoadControlNode>()
            if (validBoxCount <= 32) {
                for (i in externalNodes.indices) {
                    val node = externalNodes[i]
                    if (node.controlType != RoadControlType.TRAFFIC_LIGHT) continue
                    val nLat = node.latitude
                    val nLon = node.longitude
                    if (!nLat.isFinite() || !nLon.isFinite()) continue
                    if (nLat !in globalMinLat..globalMaxLat || nLon !in globalMinLon..globalMaxLon) continue
                    var matched = false
                    for (bIdx in 0 until validBoxCount) {
                        if (nLat in boxMinLats[bIdx]..boxMaxLats[bIdx] &&
                            nLon in boxMinLons[bIdx]..boxMaxLons[bIdx]
                        ) {
                            matched = true
                            break
                        }
                    }
                    if (matched) {
                        filtered.add(node)
                    }
                }
                return filtered
            }

            val cosMaxLat = cos(Math.toRadians(maxAbsHotspotLat)).coerceAtLeast(0.05)
            val latStepDeg = latDelta.coerceAtLeast(1e-6)
            val lonStepDeg = (paddedMeters / (111_320.0 * cosMaxLat)).coerceAtLeast(1e-6)
            val hotspotGrid = HashMap<Long, MutableList<Int>>(validBoxCount)
            for (bIdx in 0 until validBoxCount) {
                val cellKey = packEffectiveControlCellKey(
                    floor(boxAnchorLats[bIdx] / latStepDeg).toInt(),
                    floor(boxAnchorLons[bIdx] / lonStepDeg).toInt()
                )
                val bucket = hotspotGrid[cellKey]
                if (bucket != null) {
                    bucket.add(bIdx)
                } else {
                    hotspotGrid[cellKey] = mutableListOf(bIdx)
                }
            }

            for (i in externalNodes.indices) {
                val node = externalNodes[i]
                if (node.controlType != RoadControlType.TRAFFIC_LIGHT) continue
                val nLat = node.latitude
                val nLon = node.longitude
                if (!nLat.isFinite() || !nLon.isFinite() ||
                    nLat !in -90.0..90.0 || nLon !in -180.0..180.0
                ) {
                    continue
                }
                if (nLat !in globalMinLat..globalMaxLat || nLon !in globalMinLon..globalMaxLon) continue
                val latCell = floor(nLat / latStepDeg).toInt()
                val lonCell = floor(nLon / lonStepDeg).toInt()
                var matched = false
                for (dLat in -1..1) {
                    for (dLon in -1..1) {
                        val bucket = hotspotGrid[packEffectiveControlCellKey(latCell + dLat, lonCell + dLon)]
                            ?: continue
                        for (bIdx in bucket) {
                            if (nLat in boxMinLats[bIdx]..boxMaxLats[bIdx] &&
                                nLon in boxMinLons[bIdx]..boxMaxLons[bIdx]
                            ) {
                                matched = true
                                break
                            }
                        }
                        if (matched) break
                    }
                    if (matched) break
                }
                if (matched) {
                    filtered.add(node)
                }
            }
            return filtered
        }

        /**
         * Pure-JVM exponential Overpass failure backoff calculator (`[P0-FREEZE-5]`):
         * Maps `<= 0 -> baseBackoffMs (30 s)`, `1 -> 120_000 ms (2 m)`, `2 -> 300_000 ms (5 m)`,
         * `3 -> 900_000 ms (15 m)`, `>= 4 -> 1_800_000 ms (30 m)`, clamped to [maxBackoffMs].
         */
        fun computeOsmFailureBackoffMs(
            consecutiveFailures: Int,
            baseBackoffMs: Long = OSM_REFRESH_FAILURE_BACKOFF_MS,
            maxBackoffMs: Long = 30L * 60L * 1_000L
        ): Long {
            val safeBaseMs = baseBackoffMs.coerceAtLeast(0L)
            val safeMaxMs = maxBackoffMs.coerceAtLeast(0L)
            val rawMs = when {
                consecutiveFailures <= 0 -> safeBaseMs
                consecutiveFailures == 1 -> maxOf(safeBaseMs, 120_000L)
                consecutiveFailures == 2 -> maxOf(safeBaseMs, 300_000L)
                consecutiveFailures == 3 -> maxOf(safeBaseMs, 900_000L)
                else -> maxOf(safeBaseMs, 1_800_000L)
            }
            return rawMs.coerceAtMost(safeMaxMs)
        }

        /**
         * Pure-JVM post-success throttle decision helper (`AUD-04` / `[P0-FREEZE-5]`):
         * - When [forceRefresh] is `true` and [currentPoint] has finite coordinates, returns `true`
         *   immediately, bypassing both [lastSuccess] (location/radius/TTL) and [lastFailureAtMs]
         *   (exponential failure backoff) so repeat manual Sync Now taps always execute a fresh pull.
         * - Otherwise suppresses retries during the effective backoff window after a failed attempt,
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
            forceRefresh: Boolean = false,
            consecutiveFailures: Int = 1,
            localCoreUpgradeRetryCooldownMs: Long = LOCAL_CORE_REFRESH_UPGRADE_RETRY_COOLDOWN_MS
        ): Boolean {
            if (!currentPoint.lat.isFinite() || !currentPoint.lng.isFinite()) return false
            if (forceRefresh) return true
            val effectiveBackoffMs = if (consecutiveFailures <= 0) {
                failureBackoffMs
            } else {
                maxOf(
                    failureBackoffMs,
                    computeOsmFailureBackoffMs(consecutiveFailures, failureBackoffMs)
                )
            }
            val safeBackoffMs = effectiveBackoffMs.coerceAtLeast(0L)
            if (lastFailureAtMs > 0L && nowMs >= lastFailureAtMs && (nowMs - lastFailureAtMs) < safeBackoffMs) {
                return false
            }
            if (lastSuccess == null) return true
            val normalizedRadius = sanitizeRoadControlRadiusMi(sanitizedRadiusMi)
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
            if (displacement.isFinite() && displacement >= safeMinDisplacement) {
                return true
            }
            if (normalizedRadius > lastSuccess.radiusMi) {
                if (lastSuccess.radiusMi == LOCAL_CORE_ROAD_CONTROL_RADIUS_MI) {
                    val safeUpgradeCooldownMs = localCoreUpgradeRetryCooldownMs.coerceAtLeast(0L)
                    return nowMs >= lastSuccess.refreshedAtMs &&
                        (nowMs - lastSuccess.refreshedAtMs) >= safeUpgradeCooldownMs
                }
                return true
            }
            return false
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
            dedupeRadiusMeters: Double = EFFECTIVE_DEDUPE_RADIUS_METERS,
            isCancelled: () -> Boolean = { false }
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
            for (idx in activeOverrides.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val entity = activeOverrides[idx]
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
            for (idx in externalNodes.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val ext = externalNodes[idx]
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
                    userLocked = false,
                    highwayClass = ext.highwayClass,
                    isWayEnriched = ext.isWayEnriched
                )
                merged.add(corroborateWithRlcCameras(base, trafficCameras, rlcCorroborationRadiusMeters))
            }

            if (safeDedupeRadius <= 0.0 || merged.size <= 1) {
                return merged
            }

            // 3. Order-preserving O(N) cos(maxAbsLat) spatial-grid 3x3 cell dedupe (USER_LOCKED -> LEARNED -> OSM first-wins)
            var maxAbsLat = 0.0
            for (idx in merged.indices) {
                val lat = merged[idx].latitude
                if (lat.isFinite() && lat in -90.0..90.0) {
                    val absLat = abs(lat)
                    if (absLat > maxAbsLat) {
                        maxAbsLat = absLat
                    }
                }
            }
            val clampedMaxAbsLat = maxAbsLat.coerceAtMost(85.0)
            val cosMaxLat = cos(Math.toRadians(clampedMaxAbsLat)).coerceAtLeast(0.05)
            val stepMeters = safeDedupeRadius * 1.01
            val latStepDeg = (stepMeters / 111_320.0).coerceAtLeast(1e-6)
            val lonStepDeg = (stepMeters / (111_320.0 * cosMaxLat)).coerceAtLeast(1e-6)

            val deduped = ArrayList<ResolvedRoadControl>(merged.size)
            val spatialGrid = HashMap<Long, MutableList<Int>>(merged.size)

            for (idx in merged.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val item = merged[idx]
                if (!item.latitude.isFinite() || !item.longitude.isFinite() ||
                    item.latitude !in -90.0..90.0 || item.longitude !in -180.0..180.0
                ) {
                    deduped.add(item)
                    continue
                }

                val latCell = floor(item.latitude / latStepDeg).toInt()
                val lonCell = floor(item.longitude / lonStepDeg).toInt()
                val itemPt = LatLngPoint(item.latitude, item.longitude)

                var isDuplicate = false
                for (dLat in -1..1) {
                    for (dLon in -1..1) {
                        val bucket = spatialGrid[packEffectiveControlCellKey(latCell + dLat, lonCell + dLon)]
                            ?: continue
                        for (existingIdx in bucket) {
                            val existing = deduped[existingIdx]
                            if (existing.controlType == item.controlType &&
                                AheadFilter.haversineMeters(
                                    itemPt,
                                    LatLngPoint(existing.latitude, existing.longitude)
                                ) <= safeDedupeRadius
                            ) {
                                if (existing.source == RoadControlSource.OSM &&
                                    item.source == RoadControlSource.OSM
                                ) {
                                    val upgradeWay = !existing.isWayEnriched && item.isWayEnriched
                                    val nextName = when {
                                        upgradeWay && item.roadName.isNotBlank() -> item.roadName
                                        existing.roadName.isBlank() && item.roadName.isNotBlank() -> item.roadName
                                        else -> existing.roadName
                                    }
                                    val nextClass = when {
                                        upgradeWay && item.highwayClass.isNotBlank() -> item.highwayClass
                                        existing.highwayClass.isBlank() && item.highwayClass.isNotBlank() -> item.highwayClass
                                        else -> existing.highwayClass
                                    }
                                    val nextEnriched = existing.isWayEnriched || item.isWayEnriched
                                    if (nextName != existing.roadName ||
                                        nextClass != existing.highwayClass ||
                                        nextEnriched != existing.isWayEnriched
                                    ) {
                                        deduped[existingIdx] = existing.copy(
                                            roadName = nextName,
                                            highwayClass = nextClass,
                                            isWayEnriched = nextEnriched
                                        )
                                    }
                                }
                                isDuplicate = true
                                break
                            }
                        }
                        if (isDuplicate) break
                    }
                    if (isDuplicate) break
                }

                if (!isDuplicate) {
                    val keptIdx = deduped.size
                    deduped.add(item)
                    val cellKey = packEffectiveControlCellKey(latCell, lonCell)
                    val bucket = spatialGrid[cellKey]
                    if (bucket != null) {
                        bucket.add(keptIdx)
                    } else {
                        spatialGrid[cellKey] = mutableListOf(keptIdx)
                    }
                }
            }
            return deduped
        }

        private fun writeJsonString(writer: BufferedWriter, value: String) {
            writer.append('"')
            var lastFlush = 0
            val len = value.length
            for (i in 0 until len) {
                val ch = value[i]
                val escaped: String? = when (ch) {
                    '"' -> "\\\""
                    '\\' -> "\\\\"
                    '\b' -> "\\b"
                    '\u000C' -> "\\f"
                    '\n' -> "\\n"
                    '\r' -> "\\r"
                    '\t' -> "\\t"
                    else -> if (ch.code < 0x20) {
                        CONTROL_CHAR_ESCAPES[ch.code]
                    } else {
                        null
                    }
                }
                if (escaped != null) {
                    if (i > lastFlush) {
                        writer.write(value, lastFlush, i - lastFlush)
                    }
                    writer.write(escaped)
                    lastFlush = i + 1
                }
            }
            if (len > lastFlush) {
                writer.write(value, lastFlush, len - lastFlush)
            }
            writer.append('"')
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

        private val UNNAMED_OR_RAMP_CORE_TOKENS: Set<String> = setOf(
            "unknown", "unnamed", "unlabelled", "unlabeled",
            "ramp", "ramps", "onramp", "offramp",
            "exit", "exits", "entrance",
            "connector", "link", "slip", "jughandle"
        )

        private val UNNAMED_OR_RAMP_MODIFIER_TOKENS: Set<String> = setOf(
            "on", "off", "to", "toward", "towards", "via",
            "motorway", "trunk", "primary", "secondary", "tertiary",
            "freeway", "expressway", "expy", "fwy",
            "spur", "loop", "merge", "crossover", "turnaround", "service"
        )

        private val EXIT_NUMBER_TOKEN_REGEX = Regex("""^\d{1,4}[a-z]?$""")

        private val ACTIVE_ROUTE_HIGHWAY_TO_RAMP_NAME_REGEX = Regex(
            pattern = """(^|\b)(I-\d+[A-Za-z]?|INTERSTATE|TURNPIKE|TPKE|THRUWAY|THWY|FREEWAY|FWY|EXPRESSWAY|EXPY|PARKWAY|PKWY|TOLLWAY|MOTORWAY)(\b|$)""",
            option = RegexOption.IGNORE_CASE
        )

        private val RAMP_TRANSITION_ROAD_NAME_REGEX = Regex(
            pattern = """\b(TO|TOWARD|TOWARDS|EXIT|EXITS|RAMP|RAMPS|ON-?RAMP|OFF-?RAMP|CONNECTOR|LINK|JUGHANDLE)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private val NUMBERED_ARTERIAL_ROAD_NAME_REGEX = Regex(
            pattern = """(^|[\s•(/])((I|US|SR|CR|RT|RTE|NY|NJ|CT|PA|MA|CA|FL|TX|VA|MD|IL|OH|MI|GA|NC|WA|OR|AZ|CO|NV|UT|MN|WI|IN|MO|TN|SC|AL|KY|LA|OK|KS|IA|AR|MS|NE|NM|ID|HI|NH|ME|RI|MT|DE|SD|ND|AK|VT|WY|WV|DC)[-\s]+\d{1,4}[A-Za-z]?|(U\.S\.|STATE\s+ROUTE|COUNTY\s+ROUTE|COUNTY\s+ROAD|COUNTY\s+RD|ROUTE|HIGHWAY|HWY)[-\s]+\d{1,4}[A-Za-z]?)\b""",
            option = RegexOption.IGNORE_CASE
        )

        private fun isNumberedArterialRoadName(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(trimmed)) return false
            return NUMBERED_ARTERIAL_ROAD_NAME_REGEX.containsMatchIn(trimmed)
        }

        /**
         * Pure-JVM speed-aware stop-sign minimum signed-ahead threshold resolver (`[AUD-121-07]` C2):
         * keeps [STOP_SIGN_MIN_AHEAD_METERS] (`8.0 m`) intact while returning `-12.0 m` at low
         * approach/stop-bar speeds (`<= 15.0 mph` or unknown `null` speed) and `-4.0 m` above
         * `15.0 mph` so `🛑` holds cleanly through the stop bar before clearing.
         */
        fun resolveStopSignMinAheadMeters(
            currentSpeedMph: Double? = null
        ): Double {
            if (currentSpeedMph == null || !currentSpeedMph.isFinite()) {
                return STOP_SIGN_LOW_SPEED_MIN_AHEAD_METERS
            }
            return if (currentSpeedMph <= STOP_SIGN_HOLD_LOW_SPEED_MAX_MPH) {
                STOP_SIGN_LOW_SPEED_MIN_AHEAD_METERS
            } else {
                STOP_SIGN_CRUISE_SPEED_MIN_AHEAD_METERS
            }
        }

        /**
         * Pure-JVM off-route Active-Navigation cone-fallback detector (`[AUD-121-07]` C1):
         * returns `true` during Active Navigation (`routePoints.size >= 2`) with a valid finite
         * [carHeadingDeg] whenever [carPt] diverges beyond [maxCrossTrackMeters] (`22.0 m`) from
         * [routePoints] or deviates by more than [maxHeadingDeviationDeg] (`50.0 deg`) from every
         * nearby route polyline segment within [maxCrossTrackMeters], allowing road-control
         * evaluation to fall back to the live forward vehicle cruise cone before reroute completes.
         */
        fun shouldFallbackToVehicleConeDuringOffRouteActiveNav(
            carPt: LatLngPoint,
            carHeadingDeg: Double?,
            routePoints: List<LatLngPoint>,
            maxCrossTrackMeters: Double = 22.0,
            maxHeadingDeviationDeg: Double = 50.0
        ): Boolean {
            if (routePoints.size < 2) return false
            if (!carPt.lat.isFinite() || !carPt.lng.isFinite()) return false
            if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return false

            val safeMaxCrossTrack = if (maxCrossTrackMeters.isFinite()) {
                maxCrossTrackMeters.coerceAtLeast(0.0)
            } else {
                OFF_ROUTE_ACTIVE_NAV_MAX_CROSS_TRACK_METERS
            }
            val safeMaxHeadingDev = if (maxHeadingDeviationDeg.isFinite()) {
                maxHeadingDeviationDeg.coerceIn(5.0, 180.0)
            } else {
                OFF_ROUTE_ACTIVE_NAV_MAX_HEADING_DEVIATION_DEG
            }

            val crossTrackMeters = distanceToRoutePolylineMeters(carPt, routePoints)
            if (!crossTrackMeters.isFinite()) return false
            if (crossTrackMeters > safeMaxCrossTrack) return true

            val normalizedHeading = normalizeHeadingDeg(carHeadingDeg)
            var minNearbyHeadingDelta = Double.POSITIVE_INFINITY
            var foundNearbySegment = false
            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                if (!a.lat.isFinite() || !a.lng.isFinite() || !b.lat.isFinite() || !b.lng.isFinite()) {
                    continue
                }
                if (AheadFilter.haversineMeters(a, b) < 0.5) continue
                val (perpDist, _) = AheadFilter.pointToSegmentMeters(carPt, a, b)
                if (perpDist.isFinite() && perpDist <= safeMaxCrossTrack) {
                    val segBearing = AheadFilter.bearingDegrees(a, b)
                    if (segBearing.isFinite()) {
                        foundNearbySegment = true
                        val delta = angularDifferenceDeg(normalizedHeading, segBearing)
                        if (delta < minNearbyHeadingDelta) {
                            minNearbyHeadingDelta = delta
                        }
                    }
                }
            }
            if (!foundNearbySegment) {
                val nearestTangent = resolveNearestRouteTangentBearingDeg(carPt, routePoints)
                if (nearestTangent != null && nearestTangent.isFinite()) {
                    foundNearbySegment = true
                    minNearbyHeadingDelta = angularDifferenceDeg(normalizedHeading, nearestTangent)
                }
            }
            return foundNearbySegment && minNearbyHeadingDelta > safeMaxHeadingDev
        }

        /**
         * Pure-JVM arterial un-enriched blank-name stop-sign guard (`[AUD-121-08]` C4):
         * suppresses unlocked external `!isWayEnriched && controlRoadName.isBlank()`
         * [RoadControlType.STOP_SIGN] nodes sitting at `crossTrackMeters > 3.5 m` along
         * `>= 30 mph` or numbered arterials outside turn/ramp approaches.
         */
        internal fun shouldSuppressUnenrichedBlankNameArterialStopSign(
            controlType: RoadControlType,
            controlRoadName: String?,
            isWayEnriched: Boolean,
            crossTrackMeters: Double,
            userLocked: Boolean = false,
            isExternalOsm: Boolean = true,
            activeRouteRoadName: String? = null,
            postedSpeedLimitMph: Int? = null,
            currentSpeedMph: Double? = null,
            isTurnOrRampApproach: Boolean = false,
            maxCrossTrackMeters: Double = UNENRICHED_ARTERIAL_STOP_MAX_CROSS_TRACK_METERS
        ): Boolean {
            if (userLocked || !isExternalOsm) return false
            if (controlType != RoadControlType.STOP_SIGN) return false
            if (isWayEnriched || !controlRoadName.isNullOrBlank()) return false
            if (isTurnOrRampApproach) return false
            val safeMaxCrossTrack = if (maxCrossTrackMeters.isFinite()) {
                maxCrossTrackMeters.coerceAtLeast(0.0)
            } else {
                UNENRICHED_ARTERIAL_STOP_MAX_CROSS_TRACK_METERS
            }
            if (!crossTrackMeters.isFinite() || crossTrackMeters <= safeMaxCrossTrack) {
                return false
            }
            val isArterialByPostedLimit = postedSpeedLimitMph != null && postedSpeedLimitMph >= 30
            val isArterialByLiveSpeed = currentSpeedMph != null &&
                currentSpeedMph.isFinite() &&
                currentSpeedMph >= UNENRICHED_ARTERIAL_STOP_MIN_SPEED_MPH
            val isNumberedArterial = isNumberedArterialRoadName(activeRouteRoadName)
            return isArterialByPostedLimit || isArterialByLiveSpeed || isNumberedArterial
        }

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
         * Pure-JVM detector returning `true` when [raw] is blank, `"Unknown"`, or represents an
         * unnamed OSM road / highway connector / on-ramp / off-ramp / exit link (e.g. `"Ramp"`,
         * `"Off-Ramp"`, `"Exit 26A"`, `"Motorway Link"`, `"Unnamed Road"`) rather than a concrete
         * named surface street. Whole-token matching prevents false hits on street names like
         * `"Rampart Blvd"` or `"102 St"`.
         */
        fun isUnnamedOrRampRoadLabel(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return true
            if (AddressDisplayFormatter.isUncommittedPlaceholderStreet(raw)) return true
            val tokens = normalizeRoadNameTokens(raw)
            if (tokens.isEmpty()) return true
            var hasCoreRampOrUnnamedToken = false
            for (token in tokens) {
                when {
                    token in UNNAMED_OR_RAMP_CORE_TOKENS -> hasCoreRampOrUnnamedToken = true
                    token in UNNAMED_OR_RAMP_MODIFIER_TOKENS -> Unit
                    EXIT_NUMBER_TOKEN_REGEX.matches(token) -> Unit
                    else -> return false
                }
            }
            return hasCoreRampOrUnnamedToken
        }

        /**
         * Pure-JVM street-name mismatch guard for external OSM [RoadControlType.STOP_SIGN] nodes
         * (Phase 11.20.4f-2 + Slice 118.11.21.9e): returns `true` ONLY when both [controlRoadName]
         * and [activeRouteRoadName] normalize to concrete, non-ramp, non-unnamed street tokens with
         * zero overlap—rejecting perpendicular side-street OSM stop signs while never suppressing
         * untagged/unnamed OSM ramps or ramp transitions.
         */
        fun isRoadNameMismatchForExternalStopSign(
            controlRoadName: String?,
            activeRouteRoadName: String?
        ): Boolean {
            if (isUnnamedOrRampRoadLabel(controlRoadName) ||
                isUnnamedOrRampRoadLabel(activeRouteRoadName)
            ) {
                return false
            }
            val controlTokens = normalizeRoadNameTokens(controlRoadName)
            val activeTokens = normalizeRoadNameTokens(activeRouteRoadName)
            if (controlTokens.isEmpty() || activeTokens.isEmpty()) return false
            return controlTokens.none { it in activeTokens }
        }

        /**
         * Pure-JVM Active-Nav route-corridor bearing fallback (`30.0 m` tolerance):
         * Returns [carHeadingDeg] normalized to `0..360°` when finite; otherwise, when an active
         * route polyline (`routePoints.size >= 2`) is present and [point] lies within
         * [toleranceMeters] (`30.0 m`) of [routePoints], resolves the forward tangent bearing
         * (`0..360°`) of the nearest active route polyline segment. Returns `null` when off-corridor
         * (`> 30.0 m`) or when no active route polyline is present.
         */
        fun resolveActiveNavRouteCorridorBearingFallbackDeg(
            point: LatLngPoint,
            carHeadingDeg: Double?,
            routePoints: List<LatLngPoint>,
            toleranceMeters: Double = ACTIVE_NAV_ROUTE_CORRIDOR_BEARING_FALLBACK_METERS
        ): Double? {
            val validHeading = carHeadingDeg?.takeIf { it.isFinite() }
            if (validHeading != null) {
                return normalizeHeadingDeg(validHeading)
            }
            if (routePoints.size < 2 || !point.lat.isFinite() || !point.lng.isFinite()) {
                return null
            }
            val safeTolerance = if (toleranceMeters.isFinite()) {
                toleranceMeters.coerceAtLeast(0.0)
            } else {
                ACTIVE_NAV_ROUTE_CORRIDOR_BEARING_FALLBACK_METERS
            }
            val crossTrackMeters = distanceToRoutePolylineMeters(point, routePoints)
            if (!crossTrackMeters.isFinite() || crossTrackMeters > safeTolerance) {
                return null
            }
            return resolveNearestRouteTangentBearingDeg(point, routePoints)
                ?.takeIf { it.isFinite() }
                ?.let { normalizeHeadingDeg(it) }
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
         * Pure-JVM Active-Nav vehicle-forward-ray lateral cap resolver (`[AUD-120-02]`):
         * keeps straight-corridor external OSM stop signs tight at [baseMaxLateralMeters] (`7.5 m`)
         * while widening to [turnOrRampRayMaxLateralMeters] (`12.5 m`) strictly on upcoming turn
         * approaches or highway-to-ramp corridors so beveled intersection corners are not dropped.
         */
        fun resolveActiveNavStopSignRayMaxLateralMeters(
            baseMaxLateralMeters: Double,
            isExternalOsmStopSign: Boolean,
            isTurnApproachOrRampCorridor: Boolean,
            turnOrRampRayMaxLateralMeters: Double = EXTERNAL_OSM_TURN_OR_RAMP_RAY_MAX_LATERAL_METERS
        ): Double {
            val safeBase = if (baseMaxLateralMeters.isFinite()) {
                baseMaxLateralMeters.coerceAtLeast(0.0)
            } else {
                EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS
            }
            if (!isExternalOsmStopSign || !isTurnApproachOrRampCorridor) {
                return safeBase
            }
            val safeTurnCap = if (turnOrRampRayMaxLateralMeters.isFinite()) {
                turnOrRampRayMaxLateralMeters.coerceAtLeast(safeBase)
            } else {
                maxOf(safeBase, EXTERNAL_OSM_TURN_OR_RAMP_RAY_MAX_LATERAL_METERS)
            }
            return maxOf(safeBase, safeTurnCap)
        }

        /**
         * Pure-JVM active-route road-control matcher enforcing:
         * - Manual `USER_LOCKED` pins: omnidirectional (never dropped for placement [controlHeadingDeg]
         *   mismatch) with generous `>= 18.0 m` intersection-corner lateral tolerance.
         * - External OSM [RoadControlType.STOP_SIGN]: tightened `<= 7.5 m` primary lateral corridor
         *   (`<= 12.5 m` forward-ray cap on turn/ramp approaches), plus a `<= 30.0 m`
         *   ([ACTIVE_NAV_ROUTE_CORRIDOR_BEARING_FALLBACK_METERS]) Active-Nav route-corridor bearing
         *   fallback when directional heading or vehicle forward-ray alignment corroborates the
         *   ramp/approach lane, without suppressing on-corridor or beveled-turn stop signs solely
         *   because [activeRouteRoadName] differs from an unnamed OSM ramp or cross-street turn.
         * - Non-locked learned [RoadControlType.STOP_SIGN]: `<= 10.0 m` primary lateral cap (`<= 30.0 m`
         *   bearing-aligned fallback) and `<= 35.0°` directional bearing alignment against the nearest
         *   route leg tangent when heading metadata is present.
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
            activeRouteRoadName: String? = null,
            carHeadingDeg: Double? = null,
            bearingFallbackCorridorMeters: Double = ACTIVE_NAV_ROUTE_CORRIDOR_BEARING_FALLBACK_METERS,
            currentSpeedMph: Double? = null,
            isWayEnriched: Boolean = false,
            postedSpeedLimitMph: Int? = null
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
                RoadControlType.STOP_SIGN -> resolveStopSignMinAheadMeters(currentSpeedMph)
            }
            if (aheadMeters !in minAheadMeters..safeLookahead) return false

            val safeHeadingTolerance = if (maxStopSignHeadingDeltaDeg.isFinite()) {
                maxStopSignHeadingDeltaDeg.coerceIn(5.0, 90.0)
            } else {
                STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG
            }
            val maxLateralMeters = resolveRouteCorridorMaxLateralMeters(
                controlType = controlType,
                requestedCorridorMeters = requestedCorridorMeters,
                userLocked = userLocked,
                isExternalOsm = isExternalOsm
            )
            val safeBearingFallbackMeters = if (bearingFallbackCorridorMeters.isFinite()) {
                bearingFallbackCorridorMeters.coerceAtLeast(maxLateralMeters)
            } else {
                maxOf(ACTIVE_NAV_ROUTE_CORRIDOR_BEARING_FALLBACK_METERS, maxLateralMeters)
            }
            val isDirectlyOnRouteCorridor = crossTrackMeters <= maxLateralMeters
            val routeTangentDeg = resolveNearestRouteTangentBearingDeg(targetPt, routePoints)
                ?.takeIf { it.isFinite() }
            val hasUpcomingTurnApproach = isAtUpcomingRouteTurnApproach(targetPt, routePoints)
            val isTurnOrRampApproach = (!activeRouteRoadName.isNullOrBlank() &&
                ACTIVE_ROUTE_HIGHWAY_TO_RAMP_NAME_REGEX.containsMatchIn(activeRouteRoadName)) ||
                hasUpcomingTurnApproach
            val isExplicitTurnOrRampTransition = hasUpcomingTurnApproach ||
                (!activeRouteRoadName.isNullOrBlank() &&
                    (isUnnamedOrRampRoadLabel(activeRouteRoadName) ||
                        RAMP_TRANSITION_ROAD_NAME_REGEX.containsMatchIn(activeRouteRoadName)))

            if (shouldSuppressUnenrichedBlankNameArterialStopSign(
                    controlType = controlType,
                    controlRoadName = controlRoadName,
                    isWayEnriched = isWayEnriched,
                    crossTrackMeters = crossTrackMeters,
                    userLocked = userLocked,
                    isExternalOsm = isExternalOsm,
                    activeRouteRoadName = activeRouteRoadName,
                    postedSpeedLimitMph = postedSpeedLimitMph,
                    currentSpeedMph = currentSpeedMph,
                    isTurnOrRampApproach = isExplicitTurnOrRampTransition
                )
            ) {
                return false
            }

            if (!isDirectlyOnRouteCorridor) {
                if (crossTrackMeters > safeBearingFallbackMeters || routeTangentDeg == null) {
                    return false
                }
                val alignedByExplicitControlBearing = controlHeadingDeg != null &&
                    controlHeadingDeg.isFinite() &&
                    angularDifferenceDeg(controlHeadingDeg, routeTangentDeg) <= safeHeadingTolerance
                val maxRayLateralMeters = resolveActiveNavStopSignRayMaxLateralMeters(
                    baseMaxLateralMeters = maxLateralMeters,
                    isExternalOsmStopSign = isExternalOsm && controlType == RoadControlType.STOP_SIGN,
                    isTurnApproachOrRampCorridor = isTurnOrRampApproach
                )
                val alignedByActiveNavVehicleRay = controlHeadingDeg == null &&
                    carHeadingDeg != null &&
                    carHeadingDeg.isFinite() &&
                    distanceToRoutePolylineMeters(carPt, routePoints) <= safeBearingFallbackMeters &&
                    angularDifferenceDeg(carHeadingDeg, routeTangentDeg) <= safeHeadingTolerance &&
                    isTargetWithinVehicleForwardLane(
                        carPt = carPt,
                        carHeadingDeg = carHeadingDeg,
                        targetPt = targetPt,
                        minForwardMeters = minAheadMeters,
                        maxRayLateralMeters = maxRayLateralMeters
                    )
                if (!alignedByExplicitControlBearing && !alignedByActiveNavVehicleRay) {
                    return false
                }
            }

            if (!userLocked &&
                controlType == RoadControlType.STOP_SIGN &&
                isExternalOsm &&
                isRoadNameMismatchForExternalStopSign(controlRoadName, activeRouteRoadName)
            ) {
                val isRampOrTurnApproachOnCorridor =
                    (isDirectlyOnRouteCorridor || crossTrackMeters <= EXTERNAL_OSM_TURN_OR_RAMP_RAY_MAX_LATERAL_METERS) &&
                        isTurnOrRampApproach
                if (!isRampOrTurnApproachOnCorridor) {
                    return false
                }
            }

            if (!userLocked &&
                controlType == RoadControlType.STOP_SIGN &&
                controlHeadingDeg != null &&
                controlHeadingDeg.isFinite() &&
                routeTangentDeg != null
            ) {
                if (angularDifferenceDeg(controlHeadingDeg, routeTangentDeg) > safeHeadingTolerance) {
                    return false
                }
            }
            return true
        }

        private fun isAtUpcomingRouteTurnApproach(
            targetPt: LatLngPoint,
            routePoints: List<LatLngPoint>,
            maxUpstreamOfVertexMeters: Double = 35.0,
            minTurnAngleDeg: Double = 30.0
        ): Boolean {
            if (routePoints.size < 3) return false
            val pts = ArrayList<LatLngPoint>(routePoints.size)
            for (i in routePoints.indices) {
                val p = routePoints[i]
                if (!p.lat.isFinite() || !p.lng.isFinite()) continue
                if (pts.isEmpty() || AheadFilter.haversineMeters(pts.last(), p) >= 0.5) {
                    pts.add(p)
                }
            }
            if (pts.size < 3) return false
            val segCount = pts.size - 1
            val cumDist = DoubleArray(pts.size)
            val segBearings = DoubleArray(segCount)
            for (i in 0 until segCount) {
                cumDist[i + 1] = cumDist[i] + AheadFilter.haversineMeters(pts[i], pts[i + 1])
                segBearings[i] = AheadFilter.bearingDegrees(pts[i], pts[i + 1])
            }
            var bestLateral = Double.MAX_VALUE
            var targetProgress = 0.0
            var targetSegIdx = 0
            for (i in 0 until segCount) {
                val (perp, t) = AheadFilter.pointToSegmentMeters(targetPt, pts[i], pts[i + 1])
                if (perp < bestLateral) {
                    bestLateral = perp
                    targetSegIdx = i
                    targetProgress = cumDist[i] + t * (cumDist[i + 1] - cumDist[i])
                }
            }
            for (v in (targetSegIdx + 1) until pts.size - 1) {
                val vertexProgress = cumDist[v]
                val distToVertex = vertexProgress - targetProgress
                if (distToVertex > maxUpstreamOfVertexMeters) break
                if (distToVertex < -3.0) continue
                val inBearing = segBearings[v - 1]
                var turnDeg = angularDifferenceDeg(inBearing, segBearings[v])
                if (turnDeg < minTurnAngleDeg && v + 1 < segCount &&
                    (cumDist[v + 1] - vertexProgress) <= BEVELED_CORNER_MAX_CHORD_METERS
                ) {
                    turnDeg = maxOf(turnDeg, angularDifferenceDeg(inBearing, segBearings[v + 1]))
                }
                if (turnDeg >= minTurnAngleDeg) {
                    return true
                }
            }
            return false
        }

        private fun isTargetWithinVehicleForwardLane(
            carPt: LatLngPoint,
            carHeadingDeg: Double,
            targetPt: LatLngPoint,
            minForwardMeters: Double,
            maxRayLateralMeters: Double
        ): Boolean {
            val forwardMeters = AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, targetPt)
            if (!forwardMeters.isFinite() || forwardMeters < minForwardMeters) return false
            val distMeters = AheadFilter.haversineMeters(carPt, targetPt)
            if (!distMeters.isFinite()) return false
            if (distMeters < 0.05) return true
            val bearingToTarget = AheadFilter.bearingDegrees(carPt, targetPt)
            val angleDeltaDeg = angularDifferenceDeg(carHeadingDeg, bearingToTarget)
            if (minForwardMeters >= 0.0 && angleDeltaDeg >= 90.0) return false
            val rayLateralMeters = distMeters * sin(Math.toRadians(angleDeltaDeg))
            return rayLateralMeters.isFinite() && rayLateralMeters <= maxRayLateralMeters
        }

        /**
         * Pure-JVM active-route display predicate for a [ResolvedRoadControl] (Phase 11.20.4f-2):
         * - Rejects external OSM side-street `STOP_SIGN` nodes outside `<= 7.5 m` lateral offset
         *   (unless corroborated by the `<= 30.0 m` Active-Nav route-corridor bearing fallback)
         *   or on a clearly different named surface street.
         * - Keeps on-route external OSM `STOP_SIGN` nodes within `<= 7.5 m` (including unnamed OSM
         *   ramps where [activeRouteRoadName] differs).
         * - Always displays manual `USER_LOCKED` pins omnidirectionally (ignoring placement heading
         *   deltas of 90°–180°) with generous `18.0 m` corner lateral tolerance.
         */
        fun shouldDisplayRoadControlOnActiveRoute(
            control: ResolvedRoadControl,
            carPt: LatLngPoint,
            routePoints: List<LatLngPoint>,
            requestedCorridorMeters: Double = 25.0,
            activeRouteRoadName: String? = null,
            maxLookaheadMeters: Double = LOOKAHEAD_METERS,
            carHeadingDeg: Double? = null,
            currentSpeedMph: Double? = null,
            postedSpeedLimitMph: Int? = null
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
                activeRouteRoadName = activeRouteRoadName,
                carHeadingDeg = carHeadingDeg,
                currentSpeedMph = currentSpeedMph,
                isWayEnriched = control.isWayEnriched,
                postedSpeedLimitMph = postedSpeedLimitMph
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
        private val UPCOMING_CONTROL_CLUSTER_PRIORITY_COMPARATOR: Comparator<UpcomingRoadControl> =
            Comparator { a, b ->
                val srcCmp = roadControlSourcePriority(a.source).compareTo(roadControlSourcePriority(b.source))
                if (srcCmp != 0) return@Comparator srcCmp
                val distCmp = a.distanceMeters.compareTo(b.distanceMeters)
                if (distCmp != 0) return@Comparator distCmp
                val blankCmp = a.roadName.isBlank().compareTo(b.roadName.isBlank())
                if (blankCmp != 0) return@Comparator blankCmp
                a.id.compareTo(b.id)
            }

        private val UPCOMING_CONTROL_DISTANCE_ASC_COMPARATOR: Comparator<UpcomingRoadControl> =
            Comparator { a, b -> a.distanceMeters.compareTo(b.distanceMeters) }

        fun clusterActiveRouteUpcomingRoadControls(
            controls: List<UpcomingRoadControl>,
            trafficLightClusterMeters: Double = ACTIVE_ROUTE_TRAFFIC_LIGHT_CLUSTER_METERS,
            stopSignClusterMeters: Double = ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS
        ): List<UpcomingRoadControl> {
            if (controls.isEmpty()) return emptyList()
            if (controls.size == 1) return controls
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

            val prioritized = controls.sortedWith(UPCOMING_CONTROL_CLUSTER_PRIORITY_COMPARATOR)

            val representatives = ArrayList<UpcomingRoadControl>(prioritized.size)
            for (i in prioritized.indices) {
                val candidate = prioritized[i]
                if (candidate.source == RoadControlSource.USER_LOCKED) {
                    if (representatives.none { it.id == candidate.id }) {
                        representatives.add(candidate)
                    }
                    continue
                }
                val radiusMeters = when (candidate.controlType) {
                    RoadControlType.TRAFFIC_LIGHT -> safeTrafficLightRadius
                    RoadControlType.STOP_SIGN -> safeStopSignRadius
                }
                if (radiusMeters <= 0.0 || !candidate.latitude.isFinite() || !candidate.longitude.isFinite()) {
                    representatives.add(candidate)
                    continue
                }
                val maxLatDeltaDeg = (radiusMeters / SPHERICAL_METERS_PER_DEGREE_LAT) + 1e-5
                val candidatePt = LatLngPoint(candidate.latitude, candidate.longitude)
                var mergedIntoExisting = false
                for (j in representatives.indices) {
                    val existing = representatives[j]
                    if (existing.controlType != candidate.controlType) continue
                    if (!existing.latitude.isFinite() || !existing.longitude.isFinite()) continue
                    if (abs(candidate.latitude - existing.latitude) > maxLatDeltaDeg) continue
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

            return representatives.sortedWith(UPCOMING_CONTROL_DISTANCE_ASC_COMPARATOR)
        }

        private val FREE_DRIVE_GRADE_SEPARATED_MOTORWAY_NAME_REGEX = Regex(
            pattern = """(^|\b)(I-\d+[A-Za-z]?|INTERSTATE|TURNPIKE|TPKE|THRUWAY|THWY|FREEWAY|FWY|TOLLWAY|MOTORWAY)(\b|$)""",
            option = RegexOption.IGNORE_CASE
        )

        /**
         * Pure-JVM Free-Drive upcoming road-control clustering and junction-precedence helper:
         * - Prioritizes candidates via [UPCOMING_CONTROL_CLUSTER_PRIORITY_COMPARATOR]
         *   ([RoadControlSource.USER_LOCKED] -> [RoadControlSource.LEARNED] -> [RoadControlSource.OSM],
         *   then ascending distance).
         * - Collapses same-type [RoadControlType.TRAFFIC_LIGHT] markers within
         *   [trafficLightClusterMeters] (`55.0 m`, covering divided dual-carriageway boulevards)
         *   and same-type [RoadControlType.STOP_SIGN] markers within [stopSignClusterMeters]
         *   (`32.0 m`), while keeping explicit [RoadControlSource.USER_LOCKED] pins intact.
         * - Enforces traffic-light over stop-sign junction precedence by suppressing any
         *   non-[RoadControlSource.USER_LOCKED] [RoadControlType.STOP_SIGN] lying within
         *   [signalStopSuppressionMeters] (`40.0 m`) of a surviving [RoadControlType.TRAFFIC_LIGHT]
         *   representative.
         * - Returns surviving representatives sorted by [UPCOMING_CONTROL_DISTANCE_ASC_COMPARATOR].
         */
        fun clusterFreeDriveUpcomingRoadControls(
            controls: List<UpcomingRoadControl>,
            trafficLightClusterMeters: Double = FREE_DRIVE_TRAFFIC_LIGHT_CLUSTER_METERS,
            stopSignClusterMeters: Double = FREE_DRIVE_STOP_SIGN_CLUSTER_METERS,
            signalStopSuppressionMeters: Double = FREE_DRIVE_SIGNAL_STOP_SUPPRESSION_METERS
        ): List<UpcomingRoadControl> {
            if (controls.isEmpty()) return emptyList()
            if (controls.size == 1) return controls
            val safeTrafficLightRadius = if (trafficLightClusterMeters.isFinite()) {
                trafficLightClusterMeters.coerceAtLeast(0.0)
            } else {
                FREE_DRIVE_TRAFFIC_LIGHT_CLUSTER_METERS
            }
            val safeStopSignRadius = if (stopSignClusterMeters.isFinite()) {
                stopSignClusterMeters.coerceAtLeast(0.0)
            } else {
                FREE_DRIVE_STOP_SIGN_CLUSTER_METERS
            }
            val safeSignalStopSuppressionRadius = if (signalStopSuppressionMeters.isFinite()) {
                signalStopSuppressionMeters.coerceAtLeast(0.0)
            } else {
                FREE_DRIVE_SIGNAL_STOP_SUPPRESSION_METERS
            }

            val prioritized = controls.sortedWith(UPCOMING_CONTROL_CLUSTER_PRIORITY_COMPARATOR)
            val sameTypeRepresentatives = ArrayList<UpcomingRoadControl>(prioritized.size)
            for (i in prioritized.indices) {
                val candidate = prioritized[i]
                if (candidate.source == RoadControlSource.USER_LOCKED) {
                    if (sameTypeRepresentatives.none { it.id == candidate.id }) {
                        sameTypeRepresentatives.add(candidate)
                    }
                    continue
                }
                val radiusMeters = when (candidate.controlType) {
                    RoadControlType.TRAFFIC_LIGHT -> safeTrafficLightRadius
                    RoadControlType.STOP_SIGN -> safeStopSignRadius
                }
                if (radiusMeters <= 0.0 || !candidate.latitude.isFinite() || !candidate.longitude.isFinite()) {
                    sameTypeRepresentatives.add(candidate)
                    continue
                }
                val maxLatDeltaDeg = (radiusMeters / SPHERICAL_METERS_PER_DEGREE_LAT) + 1e-5
                val candidatePt = LatLngPoint(candidate.latitude, candidate.longitude)
                var mergedIntoExisting = false
                for (j in sameTypeRepresentatives.indices) {
                    val existing = sameTypeRepresentatives[j]
                    if (existing.controlType != candidate.controlType) continue
                    if (!existing.latitude.isFinite() || !existing.longitude.isFinite()) continue
                    if (abs(candidate.latitude - existing.latitude) > maxLatDeltaDeg) continue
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
                    sameTypeRepresentatives.add(candidate)
                }
            }

            val survivingTrafficLights = sameTypeRepresentatives.filter {
                it.controlType == RoadControlType.TRAFFIC_LIGHT &&
                    it.latitude.isFinite() &&
                    it.longitude.isFinite()
            }
            val junctionFiltered = if (safeSignalStopSuppressionRadius <= 0.0 || survivingTrafficLights.isEmpty()) {
                sameTypeRepresentatives
            } else {
                val maxStopSuppressLatDeltaDeg =
                    (safeSignalStopSuppressionRadius / SPHERICAL_METERS_PER_DEGREE_LAT) + 1e-5
                val survivors = ArrayList<UpcomingRoadControl>(sameTypeRepresentatives.size)
                for (i in sameTypeRepresentatives.indices) {
                    val item = sameTypeRepresentatives[i]
                    if (item.controlType != RoadControlType.STOP_SIGN ||
                        item.source == RoadControlSource.USER_LOCKED ||
                        !item.latitude.isFinite() ||
                        !item.longitude.isFinite()
                    ) {
                        survivors.add(item)
                        continue
                    }
                    val stopPt = LatLngPoint(item.latitude, item.longitude)
                    var suppressedBySignal = false
                    for (k in survivingTrafficLights.indices) {
                        val signal = survivingTrafficLights[k]
                        if (abs(item.latitude - signal.latitude) > maxStopSuppressLatDeltaDeg) continue
                        val dist = AheadFilter.haversineMeters(
                            stopPt,
                            LatLngPoint(signal.latitude, signal.longitude)
                        )
                        if (dist.isFinite() && dist <= safeSignalStopSuppressionRadius) {
                            suppressedBySignal = true
                            break
                        }
                    }
                    if (!suppressedBySignal) {
                        survivors.add(item)
                    }
                }
                survivors
            }

            return junctionFiltered.sortedWith(UPCOMING_CONTROL_DISTANCE_ASC_COMPARATOR)
        }

        /**
         * Pure-JVM forward display cap for clustered upcoming road controls (`[AUD-121-09]` C5):
         * enforces nearest-first caps of [maxStopSigns] (`3`) and [maxTotalControls] (`6`) across
         * non-locked controls while unconditionally exempting [RoadControlSource.USER_LOCKED] pins.
         */
        fun applyForwardRoadControlDisplayCap(
            clustered: List<UpcomingRoadControl>,
            maxStopSigns: Int = 3,
            maxTotalControls: Int = 6
        ): List<UpcomingRoadControl> {
            if (clustered.isEmpty()) return emptyList()
            val safeMaxStops = maxStopSigns.coerceAtLeast(0)
            val safeMaxTotal = maxTotalControls.coerceAtLeast(0)
            val ordered = clustered.sortedWith(UPCOMING_CONTROL_DISTANCE_ASC_COMPARATOR)
            val capped = ArrayList<UpcomingRoadControl>(minOf(ordered.size, safeMaxTotal + 4))
            var nonLockedStopCount = 0
            var nonLockedTotalCount = 0
            for (i in ordered.indices) {
                val item = ordered[i]
                if (item.source == RoadControlSource.USER_LOCKED) {
                    capped.add(item)
                    continue
                }
                if (nonLockedTotalCount >= safeMaxTotal) continue
                if (item.controlType == RoadControlType.STOP_SIGN) {
                    if (nonLockedStopCount >= safeMaxStops) continue
                    nonLockedStopCount++
                }
                nonLockedTotalCount++
                capped.add(item)
            }
            return capped
        }

        /**
         * Pure-JVM Free-Drive grade-separated motorway overpass gate suppressing surface-arterial
         * signals and stop signs on overpasses or underpasses while cruising on a confirmed
         * grade-separated motorway, while keeping signalized parkways (e.g. Bronx River Parkway
         * at 40-45 mph) and surface arterials active.
         */
        fun shouldSuppressFreeDriveControlsOnGradeSeparatedMotorway(
            isFreeDrive: Boolean,
            activeRoadName: String?,
            roadUseTags: List<String> = emptyList(),
            postedSpeedLimitMph: Int? = null,
            currentSpeedMph: Double = 0.0
        ): Boolean {
            if (!isFreeDrive) return false
            if (postedSpeedLimitMph != null && postedSpeedLimitMph in 1..49) return false

            val cleanRoad = activeRoadName?.trim().orEmpty()
            val hasControlledMotorwayDesignation = cleanRoad.isNotEmpty() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(cleanRoad) &&
                FREE_DRIVE_GRADE_SEPARATED_MOTORWAY_NAME_REGEX.containsMatchIn(cleanRoad)
            if (hasControlledMotorwayDesignation &&
                (postedSpeedLimitMph == null || postedSpeedLimitMph >= 50)
            ) {
                return true
            }

            val isHighSpeedMotorwayCruise = currentSpeedMph.isFinite() && currentSpeedMph >= 52.0
            if (!isHighSpeedMotorwayCruise) return false

            if (postedSpeedLimitMph != null && postedSpeedLimitMph >= 55) {
                return true
            }
            return roadUseTags.any { tag ->
                tag.contains("limitedaccess", ignoreCase = true) ||
                    tag.contains("limited_access", ignoreCase = true) ||
                    tag.contains("motorway", ignoreCase = true) ||
                    tag.contains("freeway", ignoreCase = true)
            }
        }

        private data class DominantSignalAnchor(
            val point: LatLngPoint,
            val roadName: String,
            val routeCrossTrackMeters: Double?
        )

        internal fun isAheadInCorridorOrConeStatic(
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
            activeRouteRoadName: String? = null,
            currentSpeedMph: Double? = null,
            isWayEnriched: Boolean = false,
            postedSpeedLimitMph: Int? = null
        ): Boolean {
            if (routePoints.size >= 2) {
                val effectiveRouteCarHeading = resolveActiveNavRouteCorridorBearingFallbackDeg(
                    point = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints
                )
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
                    activeRouteRoadName = activeRouteRoadName,
                    carHeadingDeg = effectiveRouteCarHeading,
                    currentSpeedMph = currentSpeedMph,
                    isWayEnriched = isWayEnriched,
                    postedSpeedLimitMph = postedSpeedLimitMph
                )
            }
            if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return true
            val forwardMeters = AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, targetPt)
            val minForwardMeters = when (controlType) {
                RoadControlType.TRAFFIC_LIGHT -> TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS
                RoadControlType.STOP_SIGN -> resolveStopSignMinAheadMeters(currentSpeedMph)
            }
            if (forwardMeters < minForwardMeters) return false
            val distMeters = AheadFilter.haversineMeters(carPt, targetPt)
            val isAtTrafficLightStopLine = controlType == RoadControlType.TRAFFIC_LIGHT &&
                distMeters.isFinite() &&
                distMeters <= TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
            val isAtStopSignBar = controlType == RoadControlType.STOP_SIGN &&
                distMeters.isFinite() &&
                distMeters <= maxOf(abs(minForwardMeters), STOP_SIGN_ROUTE_CORRIDOR_MAX_LATERAL_METERS) &&
                (distMeters < 0.05 ||
                    distMeters * sin(
                        Math.toRadians(
                            angularDifferenceDeg(carHeadingDeg, AheadFilter.bearingDegrees(carPt, targetPt))
                        )
                    ) <= STOP_SIGN_ROUTE_CORRIDOR_MAX_LATERAL_METERS)
            if (!isAtTrafficLightStopLine && !isAtStopSignBar) {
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

        /**
         * Pure-JVM intersection precedence filter suppressing subordinate cross-street or slip-lane
         * [RoadControlType.STOP_SIGN] candidates within [suppressionRadiusMeters] (`28.0 m`) of a
         * corridor/cone-aligned dominant [RoadControlType.TRAFFIC_LIGHT] or `RED_LIGHT_CAMERA` /
         * `COMBINED` camera ahead.
         *
         * Manual [RoadControlSource.USER_LOCKED] (`ResolvedRoadControl.userLocked == true`) pins are
         * unconditionally immune.
         */
        fun filterSubordinateCrossStreetStopSigns(
            candidates: List<UpcomingRoadControl>,
            resolvedControls: List<ResolvedRoadControl>,
            trafficCameras: List<TrafficCamera>,
            carPt: LatLngPoint,
            carHeadingDeg: Double?,
            routePoints: List<LatLngPoint>,
            corridorWidthMeters: Double,
            activeRouteRoadName: String? = null,
            suppressionRadiusMeters: Double = SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS
        ): List<UpcomingRoadControl> {
            if (candidates.isEmpty() || candidates.none { it.controlType == RoadControlType.STOP_SIGN }) {
                return candidates
            }
            if (!carPt.lat.isFinite() || !carPt.lng.isFinite()) {
                return candidates
            }
            val safeSuppressionRadius = if (suppressionRadiusMeters.isFinite()) {
                suppressionRadiusMeters.coerceAtLeast(0.0)
            } else {
                SIGNAL_INTERSECTION_STOP_SUPPRESSION_METERS
            }
            if (safeSuppressionRadius <= 0.0) return candidates

            val lockedIds = HashSet<String>()
            for (i in resolvedControls.indices) {
                val rc = resolvedControls[i]
                if (rc.userLocked || rc.source == RoadControlSource.USER_LOCKED) {
                    lockedIds.add(rc.id)
                }
            }

            val hasActiveRoute = routePoints.size >= 2
            val effectiveCarHeadingDeg = if (hasActiveRoute) {
                resolveActiveNavRouteCorridorBearingFallbackDeg(
                    point = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints
                )
            } else {
                carHeadingDeg?.takeIf { it.isFinite() }
            }
            val maxAnchorDistanceMeters = LOOKAHEAD_METERS + safeSuppressionRadius
            val dominantAnchors = ArrayList<DominantSignalAnchor>()

            // 1. Corridor/cone-aligned dominant TRAFFIC_LIGHT controls ahead
            for (i in resolvedControls.indices) {
                val rc = resolvedControls[i]
                if (rc.controlType != RoadControlType.TRAFFIC_LIGHT) continue
                if (!rc.latitude.isFinite() || !rc.longitude.isFinite()) continue
                val rcPt = LatLngPoint(rc.latitude, rc.longitude)
                val distFromCar = AheadFilter.haversineMeters(carPt, rcPt)
                if (!distFromCar.isFinite() || distFromCar > maxAnchorDistanceMeters) continue
                val rcLocked = rc.userLocked || rc.source == RoadControlSource.USER_LOCKED
                val rcOsm = rc.source == RoadControlSource.OSM && !rcLocked
                if (!isAheadInCorridorOrConeStatic(
                        carPt = carPt,
                        carHeadingDeg = effectiveCarHeadingDeg,
                        targetPt = rcPt,
                        controlType = RoadControlType.TRAFFIC_LIGHT,
                        controlHeadingDeg = rc.headingDeg,
                        routePoints = routePoints,
                        corridorWidthMeters = corridorWidthMeters,
                        userLocked = rcLocked,
                        isExternalOsm = rcOsm,
                        controlRoadName = rc.roadName,
                        activeRouteRoadName = activeRouteRoadName
                    )
                ) {
                    continue
                }
                val crossTrack = if (hasActiveRoute) {
                    AheadFilter.signedRouteAheadMeters(carPt, rcPt, routePoints)?.second
                } else {
                    null
                }
                dominantAnchors.add(
                    DominantSignalAnchor(
                        point = rcPt,
                        roadName = rc.roadName,
                        routeCrossTrackMeters = crossTrack
                    )
                )
            }

            // 2. Corridor/cone-aligned RED_LIGHT_CAMERA / COMBINED cameras ahead
            for (i in trafficCameras.indices) {
                val cam = trafficCameras[i]
                if (cam.type != TrafficCameraType.RED_LIGHT_CAMERA &&
                    cam.type != TrafficCameraType.COMBINED
                ) {
                    continue
                }
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                val camPt = LatLngPoint(cam.lat, cam.lng)
                val distFromCar = AheadFilter.haversineMeters(carPt, camPt)
                if (!distFromCar.isFinite() || distFromCar > maxAnchorDistanceMeters) continue
                val camDir = cam.bearingDeg?.takeIf { it.isFinite() }

                if (hasActiveRoute) {
                    val signed = AheadFilter.signedRouteAheadMeters(carPt, camPt, routePoints) ?: continue
                    val (aheadMeters, crossTrackMeters) = signed
                    if (!aheadMeters.isFinite() || !crossTrackMeters.isFinite()) continue
                    if (aheadMeters !in TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS..maxAnchorDistanceMeters) {
                        continue
                    }
                    if (crossTrackMeters > RLC_DOMINANT_ANCHOR_MAX_ROUTE_LATERAL_METERS) continue
                    if (camDir != null) {
                        val refTangent = resolveNearestRouteTangentBearingDeg(camPt, routePoints)
                            ?: effectiveCarHeadingDeg
                        if (refTangent != null &&
                            angularDifferenceDeg(refTangent, camDir) > TrafficCameraAlertEngine.CAMERA_HEADING_TOLERANCE_DEG
                        ) {
                            continue
                        }
                    }
                    dominantAnchors.add(
                        DominantSignalAnchor(
                            point = camPt,
                            roadName = cam.roadName,
                            routeCrossTrackMeters = crossTrackMeters
                        )
                    )
                } else {
                    if (carHeadingDeg != null && carHeadingDeg.isFinite()) {
                        val forwardMeters = AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, camPt)
                        if (forwardMeters < TRAFFIC_LIGHT_STOP_LINE_MIN_AHEAD_METERS) continue
                        val isAtStopLine = distFromCar <= TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
                        if (!isAtStopLine) {
                            val bearingToCam = AheadFilter.bearingDegrees(carPt, camPt)
                            if (angularDifferenceDeg(carHeadingDeg, bearingToCam) > CRUISE_CONE_HALF_ANGLE_DEG) {
                                continue
                            }
                        }
                        if (camDir != null &&
                            angularDifferenceDeg(carHeadingDeg, camDir) > TrafficCameraAlertEngine.CAMERA_HEADING_TOLERANCE_DEG
                        ) {
                            continue
                        }
                    }
                    dominantAnchors.add(
                        DominantSignalAnchor(
                            point = camPt,
                            roadName = cam.roadName,
                            routeCrossTrackMeters = null
                        )
                    )
                }
            }

            if (dominantAnchors.isEmpty()) return candidates

            val activeRouteTokens = normalizeRoadNameTokens(activeRouteRoadName)
            val filtered = ArrayList<UpcomingRoadControl>(candidates.size)

            for (i in candidates.indices) {
                val candidate = candidates[i]
                if (candidate.controlType != RoadControlType.STOP_SIGN ||
                    candidate.source == RoadControlSource.USER_LOCKED ||
                    candidate.id in lockedIds ||
                    !candidate.latitude.isFinite() ||
                    !candidate.longitude.isFinite()
                ) {
                    filtered.add(candidate)
                    continue
                }

                val stopPt = LatLngPoint(candidate.latitude, candidate.longitude)
                val stopTokens = normalizeRoadNameTokens(candidate.roadName)
                val stopCrossTrack = if (hasActiveRoute) {
                    distanceToRoutePolylineMeters(stopPt, routePoints)
                } else {
                    Double.POSITIVE_INFINITY
                }
                val refHeading = if (hasActiveRoute) {
                    resolveNearestRouteTangentBearingDeg(stopPt, routePoints)
                        ?: effectiveCarHeadingDeg
                } else {
                    effectiveCarHeadingDeg
                }
                val stopHeading = candidate.headingDeg?.takeIf { it.isFinite() }

                var suppressed = false
                for (j in dominantAnchors.indices) {
                    val anchor = dominantAnchors[j]
                    val distToAnchor = AheadFilter.haversineMeters(stopPt, anchor.point)
                    if (!distToAnchor.isFinite() || distToAnchor > safeSuppressionRadius) continue

                    val anchorCrossTrack = if (hasActiveRoute) {
                        anchor.routeCrossTrackMeters ?: distanceToRoutePolylineMeters(anchor.point, routePoints)
                    } else {
                        Double.POSITIVE_INFINITY
                    }
                    val hasPositiveRouteTokenOverlap = stopTokens.isNotEmpty() &&
                        activeRouteTokens.isNotEmpty() &&
                        stopTokens.any { it in activeRouteTokens }
                    val isUnnamedRampOnActivePolyline = isUnnamedOrRampRoadLabel(candidate.roadName) ||
                        isUnnamedOrRampRoadLabel(activeRouteRoadName) ||
                        (!activeRouteRoadName.isNullOrBlank() &&
                            ACTIVE_ROUTE_HIGHWAY_TO_RAMP_NAME_REGEX.containsMatchIn(activeRouteRoadName))
                    val isSeparateParallelRoad = hasActiveRoute &&
                        anchorCrossTrack > PARALLEL_ROAD_ANCHOR_MIN_CROSS_TRACK_METERS &&
                        stopCrossTrack <= PARALLEL_ROAD_STOP_MAX_CROSS_TRACK_METERS &&
                        (hasPositiveRouteTokenOverlap || isUnnamedRampOnActivePolyline)

                    // (a) Street-name mismatch against active route road name or dominant anchor road name
                    val mismatchActiveRoute = !isSeparateParallelRoad &&
                        isRoadNameMismatchForExternalStopSign(
                            candidate.roadName,
                            activeRouteRoadName
                        ) &&
                        !(stopCrossTrack <= EXTERNAL_OSM_STOP_SIGN_MAX_LATERAL_METERS &&
                            !activeRouteRoadName.isNullOrBlank() &&
                            ACTIVE_ROUTE_HIGHWAY_TO_RAMP_NAME_REGEX.containsMatchIn(activeRouteRoadName))
                    val mismatchAnchorRoad = !isSeparateParallelRoad &&
                        isRoadNameMismatchForExternalStopSign(candidate.roadName, anchor.roadName)
                    if (mismatchActiveRoute || mismatchAnchorRoad) {
                        suppressed = true
                        break
                    }

                    // (b) Explicit stop-sign heading differs from route tangent / car heading by > 35°
                    if (stopHeading != null &&
                        refHeading != null &&
                        angularDifferenceDeg(stopHeading, refHeading) > STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG
                    ) {
                        suppressed = true
                        break
                    }

                    // (c) External OSM stop sign at a signalized intersection (28.0 m 🚦 > 🛑 junction subordination)
                    if (candidate.source == RoadControlSource.OSM && !isSeparateParallelRoad) {
                        val sameCorridorSignal = hasActiveRoute &&
                            anchorCrossTrack <= TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
                        if (stopTokens.isEmpty() || !hasActiveRoute || sameCorridorSignal) {
                            suppressed = true
                            break
                        }
                    }
                }

                if (!suppressed) {
                    filtered.add(candidate)
                }
            }

            return filtered
        }

        internal class PrecomputedRouteTurnGeometry(
            val pts: List<LatLngPoint>,
            val cumDist: DoubleArray,
            val segBearings: DoubleArray,
            val carSegIdx: Int,
            val carProgressMeters: Double
        )

        internal fun precomputeRouteTurnGeometry(
            carPt: LatLngPoint,
            routePoints: List<LatLngPoint>
        ): PrecomputedRouteTurnGeometry? {
            if (routePoints.size < 3 || !carPt.lat.isFinite() || !carPt.lng.isFinite()) {
                return null
            }
            val pts = ArrayList<LatLngPoint>(routePoints.size)
            for (i in routePoints.indices) {
                val p = routePoints[i]
                if (!p.lat.isFinite() || !p.lng.isFinite()) continue
                if (pts.isEmpty() || AheadFilter.haversineMeters(pts.last(), p) >= 0.5) {
                    pts.add(p)
                }
            }
            if (pts.size < 3) return null

            val segCount = pts.size - 1
            val cumDist = DoubleArray(pts.size)
            val segBearings = DoubleArray(segCount)
            for (i in 0 until segCount) {
                cumDist[i + 1] = cumDist[i] + AheadFilter.haversineMeters(pts[i], pts[i + 1])
                segBearings[i] = AheadFilter.bearingDegrees(pts[i], pts[i + 1])
            }

            var carSegIdx = 0
            var bestCarLateral = Double.MAX_VALUE
            var carProgressMeters = 0.0
            for (i in 0 until segCount) {
                val (perp, t) = AheadFilter.pointToSegmentMeters(carPt, pts[i], pts[i + 1])
                if (perp < bestCarLateral) {
                    bestCarLateral = perp
                    carSegIdx = i
                    carProgressMeters = cumDist[i] + t * (cumDist[i + 1] - cumDist[i])
                }
            }

            return PrecomputedRouteTurnGeometry(
                pts = pts,
                cumDist = cumDist,
                segBearings = segBearings,
                carSegIdx = carSegIdx,
                carProgressMeters = carProgressMeters
            )
        }

        internal fun isStopSignOnCurrentApproachBeforeSharpTurn(
            stopPt: LatLngPoint,
            carHeadingDeg: Double?,
            precomputedTurns: PrecomputedRouteTurnGeometry,
            revealDistanceToTurnMeters: Double = NEXT_LEG_STOP_SIGN_TURN_REVEAL_METERS,
            minSharpTurnDeg: Double = NEXT_LEG_TURN_ANGLE_MIN_DEG,
            controlHeadingDeg: Double? = null,
            controlRoadName: String? = null,
            activeRouteRoadName: String? = null
        ): Boolean {
            if (!stopPt.lat.isFinite() || !stopPt.lng.isFinite()) {
                return true
            }
            val safeRevealMeters = if (revealDistanceToTurnMeters.isFinite()) {
                revealDistanceToTurnMeters.coerceAtLeast(0.0)
            } else {
                NEXT_LEG_STOP_SIGN_TURN_REVEAL_METERS
            }
            val safeMinTurnDeg = if (minSharpTurnDeg.isFinite()) {
                minSharpTurnDeg.coerceIn(10.0, 175.0)
            } else {
                NEXT_LEG_TURN_ANGLE_MIN_DEG
            }

            val pts = precomputedTurns.pts
            val cumDist = precomputedTurns.cumDist
            val segBearings = precomputedTurns.segBearings
            val segCount = segBearings.size
            val carSegIdx = precomputedTurns.carSegIdx
            val carProgressMeters = precomputedTurns.carProgressMeters

            var stopSegIdx = 0
            var bestStopLateral = Double.MAX_VALUE
            var stopProgressMeters = 0.0
            for (i in 0 until segCount) {
                val (perp, t) = AheadFilter.pointToSegmentMeters(stopPt, pts[i], pts[i + 1])
                if (perp < bestStopLateral) {
                    bestStopLateral = perp
                    stopSegIdx = i
                    stopProgressMeters = cumDist[i] + t * (cumDist[i + 1] - cumDist[i])
                }
            }

            if (stopSegIdx <= carSegIdx || stopProgressMeters <= carProgressMeters) {
                return true
            }

            val validCarHeading = carHeadingDeg?.takeIf { it.isFinite() }
            val validControlHeading = controlHeadingDeg?.takeIf { it.isFinite() }
            val isDistinctPostTurnByName = isRoadNameMismatchForExternalStopSign(
                controlRoadName = controlRoadName,
                activeRouteRoadName = activeRouteRoadName
            )
            for (v in (carSegIdx + 1)..stopSegIdx) {
                val vertexProgress = cumDist[v]
                if (vertexProgress < carProgressMeters) continue
                if (stopProgressMeters <= vertexProgress + 1.0) continue

                val inBearing = segBearings[v - 1]
                val isDistinctPostTurnByHeading = validControlHeading != null &&
                    angularDifferenceDeg(validControlHeading, inBearing) > STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG &&
                    angularDifferenceDeg(validControlHeading, segBearings[carSegIdx]) > STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG
                if (!isDistinctPostTurnByHeading &&
                    !isDistinctPostTurnByName &&
                    stopProgressMeters <= vertexProgress + T_JUNCTION_BEVEL_STOP_VERTEX_TOLERANCE_METERS &&
                    AheadFilter.haversineMeters(stopPt, pts[v]) <= T_JUNCTION_BEVEL_STOP_VERTEX_TOLERANCE_METERS
                ) {
                    continue
                }

                var outSegIdx = v
                var turnAngleDeg = angularDifferenceDeg(inBearing, segBearings[v])

                if (turnAngleDeg < safeMinTurnDeg) {
                    var k = v + 1
                    while (k <= stopSegIdx &&
                        (cumDist[k] - vertexProgress) <= BEVELED_CORNER_MAX_CHORD_METERS &&
                        stopProgressMeters > cumDist[k] + 1.0
                    ) {
                        val chordAngle = angularDifferenceDeg(inBearing, segBearings[k])
                        if (chordAngle > turnAngleDeg) {
                            turnAngleDeg = chordAngle
                            outSegIdx = k
                        }
                        k++
                    }
                }

                if (turnAngleDeg >= safeMinTurnDeg) {
                    val distToTurnMeters = (vertexProgress - carProgressMeters).coerceAtLeast(0.0)
                    val withinRevealWindow = distToTurnMeters <= safeRevealMeters
                    val postTurnTangentDeg = segBearings[outSegIdx]
                    val alignedWithNewLeg = validCarHeading != null &&
                        angularDifferenceDeg(validCarHeading, postTurnTangentDeg) <= STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG
                    if (!withinRevealWindow && !alignedWithNewLeg) {
                        return false
                    }
                }
            }

            return true
        }

        /**
         * Pure-JVM next-leg sharp-turn stop-sign reveal gate (Prospect St -> Vermont Ave fix +
         * `[AUD-121-07]` C3 `14.0 m` T-junction bevel tolerance):
         * Returns `false` (deferring display) when the active route path between [carPt] and
         * [stopPt] traverses an upcoming turn vertex of `>= minSharpTurnDeg` (`45.0°`) while the
         * vehicle is still `> revealDistanceToTurnMeters` (`35.0 m`) before that corner AND
         * [carHeadingDeg] is not yet aligned within `<= 35.0°` of the post-turn leg tangent.
         *
         * Treats current-approach T-junction stops projecting within
         * [T_JUNCTION_BEVEL_STOP_VERTEX_TOLERANCE_METERS] (`14.0 m`) of the turn vertex (when
         * [controlHeadingDeg] / [controlRoadName] do not indicate a distinct post-turn cross street)
         * as current-leg stops (`true`), while keeping `35.0 m` post-turn stops `false`.
         */
        fun isStopSignOnCurrentApproachBeforeSharpTurn(
            carPt: LatLngPoint,
            stopPt: LatLngPoint,
            carHeadingDeg: Double?,
            routePoints: List<LatLngPoint>,
            revealDistanceToTurnMeters: Double = NEXT_LEG_STOP_SIGN_TURN_REVEAL_METERS,
            minSharpTurnDeg: Double = NEXT_LEG_TURN_ANGLE_MIN_DEG,
            controlHeadingDeg: Double? = null,
            controlRoadName: String? = null,
            activeRouteRoadName: String? = null
        ): Boolean {
            if (routePoints.size < 3 ||
                !carPt.lat.isFinite() || !carPt.lng.isFinite() ||
                !stopPt.lat.isFinite() || !stopPt.lng.isFinite()
            ) {
                return true
            }
            val precomputed = precomputeRouteTurnGeometry(carPt, routePoints) ?: return true
            return isStopSignOnCurrentApproachBeforeSharpTurn(
                stopPt = stopPt,
                carHeadingDeg = carHeadingDeg,
                precomputedTurns = precomputed,
                revealDistanceToTurnMeters = revealDistanceToTurnMeters,
                minSharpTurnDeg = minSharpTurnDeg,
                controlHeadingDeg = controlHeadingDeg,
                controlRoadName = controlRoadName,
                activeRouteRoadName = activeRouteRoadName
            )
        }

        private fun isIntelPackEncounter(encounter: AlertEncounter): Boolean {
            val session = encounter.tripSessionId.trim()
            val id = encounter.id.trim()
            val road = encounter.roadName.trim()
            val explanation = encounter.aiExplanation?.trim().orEmpty()
            return session.equals("INTEL_PACK", ignoreCase = true) ||
                session.startsWith("intel:", ignoreCase = true) ||
                session.contains("INTEL_PACK", ignoreCase = true) ||
                id.startsWith("intel_hs_", ignoreCase = true) ||
                id.contains("INTEL_PACK", ignoreCase = true) ||
                road.contains("INTEL_PACK", ignoreCase = true) ||
                road.startsWith("Shared Intel", ignoreCase = true) ||
                explanation.contains("INTEL_PACK", ignoreCase = true)
        }

        /**
         * Pure-JVM eligibility gate for `IDEA-01` MRCD/GATSO -> Red-Light Camera promotion:
         * - Strictly `MRCD` or `GATSO` ([LockoutEngine.isMrcdOrGatsoBand] — never `KA`, `LASER`,
         *   `POP`, `K`, `X`, or `UNKNOWN`).
         * - Rejects junked, BSM-flagged, weak-excluded, and moving-follow encounters.
         * - Requires valid finite non-zero coordinates.
         * - Rejects encounters carrying any non-threat or `"FALSE"` classification tag.
         * - Rejects encounters matched/muted by any enabled [AutoMuteZoneEntity].
         */
        fun isEligibleMrcdEncounterForRlcPromotion(
            encounter: AlertEncounter,
            enabledAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
        ): Boolean {
            if (AutoMuteIntelligenceEngine.isRadarBandProtected(encounter.band)) return false
            if (!LockoutEngine.isMrcdOrGatsoBand(encounter.band)) return false
            if (encounter.isJunked ||
                encounter.isBsmFlagged ||
                encounter.excludedWeakSignal ||
                encounter.isMovingFollowSource
            ) {
                return false
            }
            if (!CameraLocationResolver.isValidLatLng(encounter.lat, encounter.lng)) {
                return false
            }
            if (encounter.tags.any { tag ->
                    !tag.isThreat ||
                        tag.name.contains("FALSE", ignoreCase = true) ||
                        tag.label.contains("FALSE", ignoreCase = true)
                }
            ) {
                return false
            }
            if (enabledAutoMuteZones.isNotEmpty() &&
                AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(
                    encounter = encounter,
                    zones = enabledAutoMuteZones
                ) != null
            ) {
                return false
            }
            return true
        }

        /**
         * Pure-JVM deterministic clustering of eligible MRCD/GATSO encounters into
         * [ConfirmedMrcdHotspotAnchor] records:
         * - Clusters within `40.0 m` + `±40.0°` finite bearing alignment (`<= 25.0 m` fallback when
         *   either lacks a finite bearing).
         * - Anchors to the peak-RSSI encounter coordinates when one encounter's peak strength/bars
         *   strictly dominates (`usedPeakRssiAnchor = true`), otherwise arithmetic centroid
         *   (`usedPeakRssiAnchor = false`).
         * - Computes circular mean bearing via [AutoMuteIntelligenceEngine.circularMeanBearingDeg]
         *   and distinct pass count across distinct non-blank `tripSessionId`s, `>= 15 min` gaps
         *   for blank session IDs, and `maxOf(1, telemetryTickCount)` for `mrcdConfirmed`
         *   `"INTEL_PACK"` rows.
         */
        fun clusterConfirmedMrcdHotspots(
            encounters: List<AlertEncounter>,
            enabledAutoMuteZones: List<AutoMuteZoneEntity> = emptyList(),
            isCancelled: () -> Boolean = { false }
        ): List<ConfirmedMrcdHotspotAnchor> {
            if (encounters.isEmpty()) return emptyList()
            val eligible = ArrayList<AlertEncounter>()
            for (idx in encounters.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val enc = encounters[idx]
                if (isEligibleMrcdEncounterForRlcPromotion(enc, enabledAutoMuteZones)) {
                    eligible.add(enc)
                }
            }
            if (eligible.isEmpty()) return emptyList()

            val sorted = eligible.sortedWith(
                compareBy<AlertEncounter> { it.startedAtMs }
                    .thenBy { it.endedAtMs }
                    .thenBy { it.id }
                    .thenBy { it.lat }
                    .thenBy { it.lng }
            )

            class MutableMrcdCluster(first: AlertEncounter) {
                val members = ArrayList<AlertEncounter>(4).apply { add(first) }
                var centroidLat: Double = first.lat
                var centroidLon: Double = first.lng
                var meanBearingDeg: Double? = first.bearingDeg?.takeIf { it.isFinite() }?.let { normalizeHeadingDeg(it) }

                fun addMember(enc: AlertEncounter) {
                    members.add(enc)
                    val count = members.size.toDouble()
                    centroidLat = members.sumOf { it.lat } / count
                    centroidLon = members.sumOf { it.lng } / count
                    meanBearingDeg = AutoMuteIntelligenceEngine.circularMeanBearingDeg(
                        members.mapNotNull { m -> m.bearingDeg?.takeIf { it.isFinite() } }
                    )
                }
            }

            val clusters = ArrayList<MutableMrcdCluster>()
            for (idx in sorted.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val enc = sorted[idx]
                val encPt = LatLngPoint(enc.lat, enc.lng)
                val encBearing = enc.bearingDeg?.takeIf { it.isFinite() }
                var bestIdx = -1
                var bestDist = Double.POSITIVE_INFINITY

                for (cIdx in clusters.indices) {
                    val cluster = clusters[cIdx]
                    val dist = AheadFilter.haversineMeters(
                        LatLngPoint(cluster.centroidLat, cluster.centroidLon),
                        encPt
                    )
                    if (!dist.isFinite()) continue
                    val clusterBearing = cluster.meanBearingDeg
                    val matches = if (clusterBearing != null && encBearing != null) {
                        dist <= IDEA01_SIGNAL_MATCH_RADIUS_METERS &&
                            angularDifferenceDeg(clusterBearing, encBearing) <= IDEA01_SIGNAL_HEADING_TOLERANCE_DEG
                    } else {
                        dist <= IDEA01_SIGNAL_HEADINGLESS_FALLBACK_METERS
                    }
                    if (matches && dist < bestDist) {
                        bestDist = dist
                        bestIdx = cIdx
                    }
                }

                if (bestIdx >= 0) {
                    clusters[bestIdx].addMember(enc)
                } else {
                    clusters.add(MutableMrcdCluster(enc))
                }
            }

            val result = ArrayList<ConfirmedMrcdHotspotAnchor>(clusters.size)
            for (idx in clusters.indices) {
                if ((idx and 0x3FF) == 0 && isCancelled()) return emptyList()
                val cluster = clusters[idx]
                val members = cluster.members
                val centroidLat = cluster.centroidLat
                val centroidLon = cluster.centroidLon

                var maxStrengthTen = Int.MIN_VALUE
                var maxPeakBars = Int.MIN_VALUE
                var bestPeakMember: AlertEncounter? = null
                var topTieCount = 0

                for (mIdx in members.indices) {
                    val m = members[mIdx]
                    val strengthTen = m.peakStrengthTen.coerceIn(1, 10)
                    val bars = m.peakBars
                    if (strengthTen > maxStrengthTen ||
                        (strengthTen == maxStrengthTen && bars > maxPeakBars)
                    ) {
                        maxStrengthTen = strengthTen
                        maxPeakBars = bars
                        bestPeakMember = m
                        topTieCount = 1
                    } else if (strengthTen == maxStrengthTen && bars == maxPeakBars) {
                        topTieCount++
                    }
                }

                val strictlyDominated = members.size >= 2 && topTieCount == 1 && bestPeakMember != null
                val anchorLat = if (strictlyDominated) bestPeakMember!!.lat else centroidLat
                val anchorLon = if (strictlyDominated) bestPeakMember!!.lng else centroidLon

                val distinctSessions = HashSet<String>()
                val blankSessionTimestamps = ArrayList<Long>()
                var intelConfirmedPasses = 0
                var rawHitCount = 0

                for (mIdx in members.indices) {
                    val m = members[mIdx]
                    val isIntel = isIntelPackEncounter(m)
                    rawHitCount += if (isIntel) maxOf(1, m.telemetryTickCount) else 1
                    if (isIntel && m.mrcdConfirmed) {
                        intelConfirmedPasses += maxOf(1, m.telemetryTickCount)
                    } else {
                        val cleanSession = m.tripSessionId.trim()
                        if (cleanSession.isNotEmpty()) {
                            distinctSessions.add(cleanSession)
                        } else {
                            val ts = m.startedAtMs.takeIf { it > 0L } ?: m.endedAtMs
                            blankSessionTimestamps.add(ts)
                        }
                    }
                }

                var blankPasses = 0
                if (blankSessionTimestamps.isNotEmpty()) {
                    blankSessionTimestamps.sort()
                    blankPasses = 1
                    var lastCountedTs = blankSessionTimestamps[0]
                    for (tIdx in 1 until blankSessionTimestamps.size) {
                        val ts = blankSessionTimestamps[tIdx]
                        if (ts - lastCountedTs >= IDEA01_BLANK_SESSION_DISTINCT_PASS_GAP_MS) {
                            blankPasses++
                            lastCountedTs = ts
                        }
                    }
                }

                val distinctPassCount = (distinctSessions.size + blankPasses + intelConfirmedPasses)
                    .coerceAtLeast(1)
                val totalHitCount = maxOf(distinctPassCount, rawHitCount)
                val roadName = members.firstOrNull { m ->
                    m.roadName.isNotBlank() && !m.roadName.trim().startsWith("Shared Intel", ignoreCase = true)
                }?.roadName?.trim()
                    ?: members.firstOrNull { it.roadName.isNotBlank() }?.roadName?.trim()
                    ?: ""
                val latestSeenAtMs = members.maxOf { maxOf(it.endedAtMs, it.startedAtMs) }.coerceAtLeast(0L)
                val latE5 = (anchorLat * 100_000.0).roundToInt()
                val lonE5 = (anchorLon * 100_000.0).roundToInt()

                result.add(
                    ConfirmedMrcdHotspotAnchor(
                        id = "mrcd_hotspot_${latE5}_${lonE5}_$idx",
                        anchorLat = anchorLat,
                        anchorLon = anchorLon,
                        centroidLat = centroidLat,
                        centroidLon = centroidLon,
                        usedPeakRssiAnchor = strictlyDominated,
                        bearingDeg = cluster.meanBearingDeg,
                        distinctPassCount = distinctPassCount,
                        totalHitCount = totalHitCount,
                        peakStrengthTen = maxStrengthTen.coerceIn(1, 10),
                        roadName = roadName,
                        latestSeenAtMs = latestSeenAtMs
                    )
                )
            }

            return result
        }

        /**
         * Pure-JVM `IDEA-01` Traffic-Light -> Red-Light Camera promoter:
         * - Skips any signal matching [isDemotedRlcPromotion].
         * - Requires `distinctPassCount >= 1` for `USER_LOCKED` [RoadControlType.TRAFFIC_LIGHT]
         *   and `distinctPassCount >= 2` ([IDEA01_MIN_CONFIRMED_PASSES]) for unlocked `OSM`/`LEARNED`
         *   [RoadControlType.TRAFFIC_LIGHT] controls.
         * - Matches within `<= 40.0 m` AND `<= 40.0°` when both bearings exist (strictly rejecting
         *   `> 40.0°` even if `< 25.0 m`), or `<= 25.0 m` distance-only fallback when either lacks heading.
         * - Emits [TrafficCamera] entries with `id = "idea01_rlc_${signal.id}"`,
         *   `type = TrafficCameraType.RED_LIGHT_CAMERA`, `source = "MRCD Verified"`,
         *   `mrcdVerified = true`, and `promotedFromRoadControlId = signal.id`.
         */
        fun resolveIdea01PromotedRlcCameras(
            resolvedControls: List<ResolvedRoadControl>,
            mrcdHotspots: List<ConfirmedMrcdHotspotAnchor>,
            demotedEntries: List<DemotedRlcPromotionEntry> = emptyList(),
            nowMs: Long = System.currentTimeMillis()
        ): List<TrafficCamera> {
            if (resolvedControls.isEmpty() || mrcdHotspots.isEmpty()) return emptyList()
            val promoted = ArrayList<TrafficCamera>()

            for (i in resolvedControls.indices) {
                val signal = resolvedControls[i]
                if (signal.controlType != RoadControlType.TRAFFIC_LIGHT) continue
                if (!CameraLocationResolver.isValidLatLng(signal.latitude, signal.longitude)) continue
                if (isDemotedRlcPromotion(
                        nodeId = signal.id,
                        lat = signal.latitude,
                        lon = signal.longitude,
                        demotedEntries = demotedEntries
                    )
                ) {
                    continue
                }

                val isUserLocked = signal.userLocked || signal.source == RoadControlSource.USER_LOCKED
                val minPasses = if (isUserLocked) 1 else IDEA01_MIN_CONFIRMED_PASSES
                val signalPt = LatLngPoint(signal.latitude, signal.longitude)
                val signalHeading = signal.headingDeg?.takeIf { it.isFinite() }

                var bestHotspot: ConfirmedMrcdHotspotAnchor? = null
                var bestDist = Double.POSITIVE_INFINITY
                val matchedBearings = ArrayList<Double>(2)

                for (hIdx in mrcdHotspots.indices) {
                    val hotspot = mrcdHotspots[hIdx]
                    if (hotspot.distinctPassCount < minPasses) continue
                    if (!CameraLocationResolver.isValidLatLng(hotspot.anchorLat, hotspot.anchorLon)) continue
                    val dist = AheadFilter.haversineMeters(
                        signalPt,
                        LatLngPoint(hotspot.anchorLat, hotspot.anchorLon)
                    )
                    if (!dist.isFinite()) continue
                    val hotspotHeading = hotspot.bearingDeg?.takeIf { it.isFinite() }
                    val matches = if (signalHeading != null && hotspotHeading != null) {
                        dist <= IDEA01_SIGNAL_MATCH_RADIUS_METERS &&
                            angularDifferenceDeg(signalHeading, hotspotHeading) <= IDEA01_SIGNAL_HEADING_TOLERANCE_DEG
                    } else {
                        dist <= IDEA01_SIGNAL_HEADINGLESS_FALLBACK_METERS
                    }
                    if (!matches) continue

                    if (hotspotHeading != null) {
                        matchedBearings.add(hotspotHeading)
                    }
                    if (bestHotspot == null ||
                        dist < bestDist - 0.5 ||
                        (abs(dist - bestDist) <= 0.5 && hotspot.distinctPassCount > bestHotspot.distinctPassCount)
                    ) {
                        bestHotspot = hotspot
                        bestDist = dist
                    }
                }

                val winningHotspot = bestHotspot ?: continue
                val hasOpposingDirections = signalHeading == null &&
                    matchedBearings.size >= 2 &&
                    matchedBearings.any { b1 ->
                        matchedBearings.any { b2 ->
                            angularDifferenceDeg(b1, b2) > TrafficCameraAlertEngine.CAMERA_HEADING_TOLERANCE_DEG
                        }
                    }
                val resolvedBearing = when {
                    signalHeading != null -> normalizeHeadingDeg(signalHeading)
                    hasOpposingDirections -> null
                    else -> winningHotspot.bearingDeg?.takeIf { it.isFinite() }?.let { normalizeHeadingDeg(it) }
                }

                promoted.add(
                    TrafficCamera(
                        id = "idea01_rlc_${signal.id}",
                        type = TrafficCameraType.RED_LIGHT_CAMERA,
                        lat = signal.latitude,
                        lng = signal.longitude,
                        bearingDeg = resolvedBearing,
                        speedLimitMph = null,
                        roadName = signal.roadName.ifBlank { winningHotspot.roadName },
                        source = "MRCD Verified",
                        updatedAtMs = nowMs,
                        mrcdVerified = true,
                        promotedFromRoadControlId = signal.id
                    )
                )
            }

            return promoted
        }

        private fun roadControlSourcePriority(source: RoadControlSource): Int = when (source) {
            RoadControlSource.USER_LOCKED -> 0
            RoadControlSource.LEARNED -> 1
            RoadControlSource.OSM -> 2
        }

        private fun packEffectiveControlCellKey(latCell: Int, lonCell: Int): Long =
            (latCell.toLong() shl 32) or (lonCell.toLong() and 0xFFFFFFFFL)

        private fun angularDifferenceDeg(a: Double, b: Double): Double {
            val diff = abs((a - b + 540.0) % 360.0 - 180.0)
            return diff.coerceIn(0.0, 180.0)
        }
    }

    internal class PublishGenerationGate {
        var generation: Long = 0L
            private set
        private var hasCommittedPublish: Boolean = false
        private var lastCommittedExternalNodesRef: List<ExternalRoadControlNode>? = null
        private var lastCommittedActiveIgnoredEntries: List<IgnoredStopSignEntry> = emptyList()
        private var lastCommittedVisibleCount: Int = -1

        fun bumpGeneration(): Long {
            generation += 1L
            return generation
        }

        fun shouldShortCircuitRemap(
            cachedExternalNodesRef: List<ExternalRoadControlNode>,
            activeHeadingMatchedIgnoredEntries: List<IgnoredStopSignEntry>,
            currentPublishedCount: Int = lastCommittedVisibleCount
        ): Boolean {
            return hasCommittedPublish &&
                lastCommittedExternalNodesRef === cachedExternalNodesRef &&
                lastCommittedVisibleCount == currentPublishedCount &&
                lastCommittedActiveIgnoredEntries == activeHeadingMatchedIgnoredEntries
        }

        fun tryCommitPublish(
            ticketGeneration: Long,
            cachedExternalNodesRef: List<ExternalRoadControlNode>,
            activeHeadingMatchedIgnoredEntries: List<IgnoredStopSignEntry>,
            publishedVisibleCount: Int
        ): Boolean {
            if (ticketGeneration != generation) {
                return false
            }
            hasCommittedPublish = true
            lastCommittedExternalNodesRef = cachedExternalNodesRef
            lastCommittedActiveIgnoredEntries = activeHeadingMatchedIgnoredEntries
            lastCommittedVisibleCount = publishedVisibleCount
            return true
        }
    }

    private val externalCacheLock = Any()
    private val publishGenerationGate = PublishGenerationGate()
    private var externalPublishGeneration: Long = 0L

    @Volatile private var lastCruiseHeadingDeg: Double? = null
    @Volatile private var cachedLearnedEntities: List<LearnedRoadControlEntity> = emptyList()
    @Volatile private var cachedExternalNodes: List<ExternalRoadControlNode> = emptyList()
    @Volatile private var ignoredStopSigns: List<IgnoredStopSignEntry> = emptyList()
    @Volatile private var lastSurfacedUpcomingControls: List<UpcomingRoadControl> = emptyList()
    @Volatile private var lastPublishedFilterHeadingDeg: Double? = null
    @Volatile private var lastOsmRefreshSuccess: OsmRefreshThrottleSnapshot? = null
    @Volatile private var lastOsmRefreshFailureAtMs: Long = 0L
    @Volatile private var consecutiveOsmRefreshFailures: Int = 0
    @Volatile private var lastFetchResult: RoadControlFetchResult? = null
    @Volatile private var externalDiskCacheHydratedCleanly: Boolean = false

    private fun refreshCacheDiagnosticsSnapshotLocked() {
        latestCacheDiagnosticsSnapshot = buildCacheDiagnosticsSnapshot(
            externalNodes = cachedExternalNodes,
            ignoredEntries = ignoredStopSigns
        )
    }

    internal fun isExternalDiskCacheHydratedCleanly(): Boolean = externalDiskCacheHydratedCleanly

    internal fun markExternalDiskCacheHydrated(clean: Boolean) {
        externalDiskCacheHydratedCleanly = clean
    }

    internal fun reconcileWithDiskBeforePersist(
        cacheFile: File,
        replaceExisting: Boolean = false
    ): List<ExternalRoadControlNode>? {
        if (externalDiskCacheHydratedCleanly || replaceExisting) {
            return currentCachedExternalNodes()
        }
        val diskNodes = loadPersistedExternalNodesOrNull(cacheFile) ?: return null
        var cacheChanged = false
        val merged = synchronized(externalCacheLock) {
            val current = cachedExternalNodes
            val combined = when {
                diskNodes.isEmpty() -> current
                current.isEmpty() -> {
                    cacheChanged = true
                    diskNodes
                }
                else -> {
                    cacheChanged = true
                    mergeExternalRoadControlNodes(
                        existing = diskNodes,
                        incoming = current,
                        replaceExisting = false
                    )
                }
            }
            cachedExternalNodes = combined
            refreshCacheDiagnosticsSnapshotLocked()
            if (cacheChanged) {
                externalPublishGeneration = publishGenerationGate.bumpGeneration()
            }
            externalDiskCacheHydratedCleanly = true
            combined
        }
        if (cacheChanged) {
            publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
        }
        return merged
    }

    fun currentProvider(): RoadControlSourceProvider = sourceProvider

    fun lastSyncResult(): RoadControlFetchResult? = lastFetchResult

    fun currentCachedExternalNodes(): List<ExternalRoadControlNode> = cachedExternalNodes

    fun currentIgnoredStopSigns(): List<IgnoredStopSignEntry> = ignoredStopSigns

    internal fun currentConsecutiveOsmRefreshFailures(): Int = consecutiveOsmRefreshFailures

    fun currentActiveStopSignObservations(): Map<String, StopSignApproachObservation> =
        synchronized(externalCacheLock) { LinkedHashMap(activeStopSignObservations) }

    fun setIgnoredStopSigns(entries: List<IgnoredStopSignEntry>) {
        synchronized(externalCacheLock) {
            ignoredStopSigns = entries
            refreshCacheDiagnosticsSnapshotLocked()
            externalPublishGeneration = publishGenerationGate.bumpGeneration()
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
                refreshCacheDiagnosticsSnapshotLocked()
                externalPublishGeneration = publishGenerationGate.bumpGeneration()
                true
            }
        }
        if (hydrated) {
            publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
        }
        return hydrated
    }

    private val activeStopSignObservations = LinkedHashMap<String, StopSignApproachObservation>()

    fun clearIgnoredStopSignsInMemory() {
        synchronized(externalCacheLock) {
            ignoredStopSigns = emptyList()
            refreshCacheDiagnosticsSnapshotLocked()
            lastPublishedFilterHeadingDeg = null
            activeStopSignObservations.clear()
            externalPublishGeneration = publishGenerationGate.bumpGeneration()
        }
        publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
    }

    /**
     * Pure-JVM coordinate instance wrapper around [evaluateTwoStopSignRuleTick] (`[BUG-06]` /
     * `[AUD-120-03]`) holding [activeStopSignObservations] in memory, updating [ignoredStopSigns]
     * on strike changes, resets, or full-stop redemptions, and republishing visible OSM controls
     * immediately whenever confirmed auto-hide status changes.
     */
    fun evaluateLiveTwoStopSignRuleTick(
        carPt: LatLngPoint,
        carHeadingDeg: Double?,
        speedMph: Double,
        surfacedUpcomingControls: List<UpcomingRoadControl> = lastSurfacedUpcomingControls,
        routePoints: List<LatLngPoint> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        activeRouteRoadName: String? = null,
        trafficCameras: List<TrafficCamera> = emptyList()
    ): StopSignPassEvaluationResult {
        if (!carPt.lat.isFinite() || !carPt.lng.isFinite()) {
            return StopSignPassEvaluationResult(ignoredStopSigns, changed = false)
        }
        val rawHeadingDeg = carHeadingDeg?.takeIf { it.isFinite() } ?: lastCruiseHeadingDeg
        val effectiveHeadingDeg = resolveActiveNavRouteCorridorBearingFallbackDeg(
            point = carPt,
            carHeadingDeg = rawHeadingDeg,
            routePoints = routePoints
        )
        var confirmedCountChanged = false
        val result = synchronized(externalCacheLock) {
            val prevConfirmedCount = ignoredStopSigns.count { it.isConfirmedIgnored }
            val (evalResult, nextObs) = evaluateTwoStopSignRuleTick(
                existingEntries = ignoredStopSigns,
                activeObservations = activeStopSignObservations,
                surfacedUpcomingControls = surfacedUpcomingControls,
                externalNodes = cachedExternalNodes,
                localOverrides = cachedLearnedEntities,
                carPt = carPt,
                carHeadingDeg = effectiveHeadingDeg,
                speedMph = speedMph,
                routePoints = routePoints,
                nowMs = nowMs,
                activeRouteRoadName = activeRouteRoadName,
                trafficCameras = trafficCameras
            )
            activeStopSignObservations.clear()
            activeStopSignObservations.putAll(nextObs)
            if (evalResult.changed) {
                ignoredStopSigns = evalResult.updatedEntries
                refreshCacheDiagnosticsSnapshotLocked()
                externalPublishGeneration = publishGenerationGate.bumpGeneration()
                val nextConfirmedCount = evalResult.updatedEntries.count { it.isConfirmedIgnored }
                confirmedCountChanged = nextConfirmedCount != prevConfirmedCount
            }
            evalResult
        }
        if (result.newlyIgnoredNodeIds.isNotEmpty() || confirmedCountChanged) {
            publishVisibleOsmRoadControls(effectiveHeadingDeg ?: lastCruiseHeadingDeg)
        }
        return result
    }

    /**
     * Android [Location] instance wrapper around [evaluateTwoStopSignRuleTick] (`[BUG-06]` /
     * `[AUD-120-03]`).
     */
    fun evaluateLiveTwoStopSignRuleTick(
        location: Location,
        speedMph: Double,
        surfacedUpcomingControls: List<UpcomingRoadControl> = lastSurfacedUpcomingControls,
        routePoints: List<LatLngPoint> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        activeRouteRoadName: String? = null,
        trafficCameras: List<TrafficCamera> = emptyList()
    ): StopSignPassEvaluationResult {
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) {
            return StopSignPassEvaluationResult(ignoredStopSigns, changed = false)
        }
        val headingDeg = if (location.hasBearing() && location.bearing.isFinite()) {
            location.bearing.toDouble()
        } else {
            lastCruiseHeadingDeg
        }
        return evaluateLiveTwoStopSignRuleTick(
            carPt = LatLngPoint(location.latitude, location.longitude),
            carHeadingDeg = headingDeg,
            speedMph = speedMph,
            surfacedUpcomingControls = surfacedUpcomingControls,
            routePoints = routePoints,
            nowMs = nowMs,
            activeRouteRoadName = activeRouteRoadName,
            trafficCameras = trafficCameras
        )
    }

    /**
     * Evaluates a live vehicle tick against surfaced & cached external OSM `STOP_SIGN` nodes via
     * [evaluateLiveTwoStopSignRuleTick] (`[BUG-06]` / `[AUD-120-03]` Two Stop Sign Rule) and returns
     * the evaluation result so the caller can persist [StopSignPassEvaluationResult.updatedEntries]
     * atomically on `Dispatchers.IO`.
     */
    fun evaluateLiveStopSignPass(
        location: Location,
        speedMph: Double,
        routePoints: List<LatLngPoint>,
        nowMs: Long = System.currentTimeMillis(),
        surfacedUpcomingControls: List<UpcomingRoadControl> = lastSurfacedUpcomingControls,
        activeRouteRoadName: String? = null,
        trafficCameras: List<TrafficCamera> = emptyList()
    ): StopSignPassEvaluationResult = evaluateLiveTwoStopSignRuleTick(
        location = location,
        speedMph = speedMph,
        surfacedUpcomingControls = surfacedUpcomingControls,
        routePoints = routePoints,
        nowMs = nowMs,
        activeRouteRoadName = activeRouteRoadName,
        trafficCameras = trafficCameras
    )

    private fun publishVisibleOsmRoadControls(headingDeg: Double?) {
        val ticketGen: Long
        val cachedExternalNodesRef: List<ExternalRoadControlNode>
        val activeHeadingMatchedIgnoredEntries: List<IgnoredStopSignEntry>
        synchronized(externalCacheLock) {
            ticketGen = publishGenerationGate.bumpGeneration()
            externalPublishGeneration = ticketGen
            cachedExternalNodesRef = cachedExternalNodes
            activeHeadingMatchedIgnoredEntries = resolveHeadingMatchedIgnoredStopSigns(
                ignoredEntries = ignoredStopSigns,
                headingDeg = headingDeg
            )
            if (publishGenerationGate.shouldShortCircuitRemap(
                    cachedExternalNodesRef = cachedExternalNodesRef,
                    activeHeadingMatchedIgnoredEntries = activeHeadingMatchedIgnoredEntries,
                    currentPublishedCount = RadarAppState.cachedOsmRoadControls.value.size
                )
            ) {
                lastPublishedFilterHeadingDeg = headingDeg
                return
            }
        }
        val visible = filterExternalNodesWithActiveIgnoredEntries(
            externalNodes = cachedExternalNodesRef,
            activeHeadingMatchedIgnoredEntries = activeHeadingMatchedIgnoredEntries
        )
        val mapped = visible.map { it.toCachedOsmRoadControl() }
        synchronized(externalCacheLock) {
            if (!publishGenerationGate.tryCommitPublish(
                    ticketGeneration = ticketGen,
                    cachedExternalNodesRef = cachedExternalNodesRef,
                    activeHeadingMatchedIgnoredEntries = activeHeadingMatchedIgnoredEntries,
                    publishedVisibleCount = mapped.size
                )
            ) {
                return
            }
            lastPublishedFilterHeadingDeg = headingDeg
            RadarAppState.updateCachedOsmRoadControls(mapped)
        }
    }

    fun resetOsmRefreshThrottle() {
        lastOsmRefreshSuccess = null
        lastOsmRefreshFailureAtMs = 0L
        consecutiveOsmRefreshFailures = 0
    }

    fun updateCachedLearnedControls(entities: List<LearnedRoadControlEntity>) {
        cachedLearnedEntities = entities
        RadarAppState.updateLearnedRoadControls(entities.map { toDomainModel(it) })
    }

    fun updateCachedExternalNodes(nodes: List<ExternalRoadControlNode>) {
        synchronized(externalCacheLock) {
            cachedExternalNodes = nodes
            refreshCacheDiagnosticsSnapshotLocked()
            externalPublishGeneration = publishGenerationGate.bumpGeneration()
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
                refreshCacheDiagnosticsSnapshotLocked()
                externalPublishGeneration = publishGenerationGate.bumpGeneration()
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
        trafficCameras: List<TrafficCamera> = currentMergedTrafficCameras(nowMs),
        postedSpeedLimitMph: Int? = null,
        currentSpeedMph: Double? = null,
        activeRoadUseTags: List<String> = emptyList()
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
            lastSurfacedUpcomingControls = emptyList()
            return emptyList()
        }

        return evaluateUpcomingRoadControls(
            location = location,
            routePoints = routePoints,
            corridorWidthMeters = corridorWidthMeters,
            trafficCameras = trafficCameras,
            activeRouteRoadName = roadName?.takeIf { it.isNotBlank() },
            postedSpeedLimitMph = postedSpeedLimitMph ?: speedLimitMph,
            currentSpeedMph = currentSpeedMph ?: speedMph,
            activeRoadUseTags = activeRoadUseTags.ifEmpty { roadUseTags }
        )
    }

    /**
     * Directly syncs read-only external road controls via the configured [RoadControlSourceProvider]
     * using two-tier `7 mi` local-core-first / fallback execution (`[AUD-120-01]`), merges into the
     * in-memory + [RadarAppState] cache on non-empty success via [mergeExternalRoadControlNodes]
     * (Add-Only for `7 mi` core pulls so outer `7..25 mi` nodes are never wiped, or [replaceExisting]
     * with `preserveExistingStopSignsOnZeroIncoming = true` for regional pulls), and stamps the
     * immutable post-success throttle snapshot.
     *
     * On offline/network failure or empty results across all tiers, preserves existing cached nodes
     * untouched and records a failure backoff timestamp. Always rethrows [CancellationException].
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
        val priorFailures = if (isManualRetry) {
            consecutiveOsmRefreshFailures = 0
            0
        } else {
            consecutiveOsmRefreshFailures
        }
        val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
        val cachedStopSignCount = synchronized(externalCacheLock) {
            cachedExternalNodes.count { it.controlType == RoadControlType.STOP_SIGN }
        }
        val tierRadii = resolveTwoTierRoadControlFetchRadiiMi(
            requestedRadiusMi = safeRadiusMi,
            isManualRetry = isManualRetry,
            cachedStopSignCount = cachedStopSignCount,
            consecutiveFailures = priorFailures
        )

        suspend fun executeTierFetch(
            tierRadiusMi: Int,
            allowLocalCore: Boolean
        ): RoadControlFetchResult {
            return try {
                sourceProvider.fetchRoadControls(
                    RoadControlFetchRequest(
                        centerLat = centerLat,
                        centerLon = centerLon,
                        radiusMiles = tierRadiusMi,
                        customEndpointUrl = customEndpointUrl,
                        apiKey = apiKey,
                        isManualRetry = isManualRetry,
                        allowLocalCoreRadius = allowLocalCore
                    )
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                RoadControlFetchResult(
                    success = false,
                    nodes = emptyList(),
                    providerId = sourceProvider.providerId,
                    errorMessage = ApiKeyVault.redactSecrets(
                        t.localizedMessage ?: "Overpass road-control sync failed"
                    ),
                    fetchedAtMs = nowMs
                )
            }
        }

        fun mergeAndPublishIncomingNodes(
            incomingNodes: List<ExternalRoadControlNode>,
            replaceExistingForTier: Boolean
        ) {
            synchronized(externalCacheLock) {
                val merged = mergeExternalRoadControlNodes(
                    existing = cachedExternalNodes,
                    incoming = incomingNodes,
                    replaceExisting = replaceExistingForTier,
                    preserveExistingStopSignsOnZeroIncoming = true
                )
                cachedExternalNodes = merged
                refreshCacheDiagnosticsSnapshotLocked()
                externalPublishGeneration = publishGenerationGate.bumpGeneration()
            }
            publishVisibleOsmRoadControls(lastCruiseHeadingDeg)
        }

        fun stampRefreshSuccess(
            effectiveRadiusMi: Int,
            winningResult: RoadControlFetchResult
        ): RoadControlFetchResult {
            if (centerLat.isFinite() && centerLon.isFinite()) {
                lastOsmRefreshSuccess = OsmRefreshThrottleSnapshot(
                    anchor = LatLngPoint(centerLat, centerLon),
                    refreshedAtMs = nowMs,
                    radiusMi = effectiveRadiusMi
                )
            }
            lastOsmRefreshFailureAtMs = 0L
            consecutiveOsmRefreshFailures = 0
            lastFetchResult = winningResult
            return winningResult
        }

        fun recordRefreshFailure(failedResult: RoadControlFetchResult): RoadControlFetchResult {
            lastOsmRefreshFailureAtMs = nowMs
            consecutiveOsmRefreshFailures = (consecutiveOsmRefreshFailures + 1).coerceAtMost(1_000_000)
            lastFetchResult = failedResult
            return failedResult
        }

        if (tierRadii.size <= 1) {
            val singleRadius = tierRadii.firstOrNull() ?: safeRadiusMi
            val singleResult = executeTierFetch(
                tierRadiusMi = singleRadius,
                allowLocalCore = singleRadius in 3..9
            )
            return if (singleResult.success && singleResult.nodes.isNotEmpty()) {
                mergeAndPublishIncomingNodes(
                    incomingNodes = singleResult.nodes,
                    replaceExistingForTier = replaceExisting
                )
                stampRefreshSuccess(singleRadius, singleResult)
            } else {
                recordRefreshFailure(singleResult)
            }
        }

        val firstRadius = tierRadii[0]
        val secondRadius = tierRadii[1]
        return if (firstRadius < secondRadius) {
            val tier1Result = executeTierFetch(
                tierRadiusMi = firstRadius,
                allowLocalCore = true
            )
            val tier1Succeeded = tier1Result.success && tier1Result.nodes.isNotEmpty()
            if (tier1Succeeded) {
                mergeAndPublishIncomingNodes(
                    incomingNodes = tier1Result.nodes,
                    replaceExistingForTier = false
                )
                lastFetchResult = tier1Result
            }
            val tier2Result = executeTierFetch(
                tierRadiusMi = secondRadius,
                allowLocalCore = false
            )
            val tier2Succeeded = tier2Result.success && tier2Result.nodes.isNotEmpty()
            when {
                tier2Succeeded -> {
                    mergeAndPublishIncomingNodes(
                        incomingNodes = tier2Result.nodes,
                        replaceExistingForTier = replaceExisting
                    )
                    stampRefreshSuccess(secondRadius, tier2Result)
                }
                tier1Succeeded -> {
                    stampRefreshSuccess(firstRadius, tier1Result)
                }
                else -> {
                    recordRefreshFailure(tier2Result)
                }
            }
        } else {
            val tier1Result = executeTierFetch(
                tierRadiusMi = firstRadius,
                allowLocalCore = false
            )
            if (tier1Result.success && tier1Result.nodes.isNotEmpty()) {
                mergeAndPublishIncomingNodes(
                    incomingNodes = tier1Result.nodes,
                    replaceExistingForTier = replaceExisting
                )
                stampRefreshSuccess(firstRadius, tier1Result)
            } else {
                val tier2Result = executeTierFetch(
                    tierRadiusMi = secondRadius,
                    allowLocalCore = true
                )
                if (tier2Result.success && tier2Result.nodes.isNotEmpty()) {
                    mergeAndPublishIncomingNodes(
                        incomingNodes = tier2Result.nodes,
                        replaceExistingForTier = false
                    )
                    stampRefreshSuccess(secondRadius, tier2Result)
                } else {
                    recordRefreshFailure(tier2Result)
                }
            }
        }
    }

    fun shouldRefreshOsmRoadControlsNow(
        currentPoint: LatLngPoint,
        radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
        nowMs: Long = System.currentTimeMillis(),
        forceRefresh: Boolean = false
    ): Boolean {
        val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
        val snapshot = lastOsmRefreshSuccess
        if (!forceRefresh &&
            snapshot != null &&
            snapshot.radiusMi == LOCAL_CORE_ROAD_CONTROL_RADIUS_MI &&
            safeRadiusMi > LOCAL_CORE_ROAD_CONTROL_RADIUS_MI
        ) {
            val displacement = AheadFilter.haversineMeters(snapshot.anchor, currentPoint)
            if (displacement.isFinite() && displacement < OSM_REFRESH_MIN_DISPLACEMENT_METERS) {
                if (nowMs < snapshot.refreshedAtMs ||
                    (nowMs - snapshot.refreshedAtMs) < LOCAL_CORE_REFRESH_UPGRADE_RETRY_COOLDOWN_MS
                ) {
                    return false
                }
            }
        }
        return shouldRefreshOsmRoadControls(
            currentPoint = currentPoint,
            sanitizedRadiusMi = safeRadiusMi,
            nowMs = nowMs,
            lastSuccess = snapshot,
            lastFailureAtMs = lastOsmRefreshFailureAtMs,
            forceRefresh = forceRefresh,
            consecutiveFailures = consecutiveOsmRefreshFailures
        )
    }

    /**
     * Lazily/opportunistically fetches nearby road controls via [sourceProvider] when
     * `showRoadControlsEnabled == true`, gated by [shouldRefreshOsmRoadControls] (distance `4 km`,
     * TTL `30 min`, radius upgrades, and exponential failure backoff) unless [force] is `true`, without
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

        if (force) {
            consecutiveOsmRefreshFailures = 0
        }
        val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
        val currentPoint = LatLngPoint(location.latitude, location.longitude)
        if (!shouldRefreshOsmRoadControls(
                currentPoint = currentPoint,
                sanitizedRadiusMi = safeRadiusMi,
                nowMs = nowMs,
                lastSuccess = lastOsmRefreshSuccess,
                lastFailureAtMs = lastOsmRefreshFailureAtMs,
                forceRefresh = force,
                consecutiveFailures = consecutiveOsmRefreshFailures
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
        activeRouteRoadName: String? = null,
        postedSpeedLimitMph: Int? = null,
        currentSpeedMph: Double? = null,
        activeRoadUseTags: List<String> = emptyList()
    ): List<UpcomingRoadControl> {
        if (location == null || !location.latitude.isFinite() || !location.longitude.isFinite()) {
            return emptyList()
        }
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val hasHeading = location.hasBearing() && (!location.hasSpeed() || location.speed >= 1.5f)
        val rawCarHeading = if (hasHeading) location.bearing.toDouble() else lastCruiseHeadingDeg
        val effectiveCurrentSpeedMph = when {
            currentSpeedMph != null && currentSpeedMph.isFinite() -> currentSpeedMph
            location.hasSpeed() && location.speed.isFinite() -> location.speed.toDouble() * 2.23693629
            else -> 0.0
        }
        val useOffRouteVehicleCone = shouldFallbackToVehicleConeDuringOffRouteActiveNav(
            carPt = carPt,
            carHeadingDeg = rawCarHeading,
            routePoints = routePoints
        )
        val effectiveRoutePoints = if (useOffRouteVehicleCone) emptyList() else routePoints
        val effectiveActiveRouteRoadName = if (useOffRouteVehicleCone) null else activeRouteRoadName
        val carHeading = if (useOffRouteVehicleCone) {
            rawCarHeading?.takeIf { it.isFinite() }?.let { normalizeHeadingDeg(it) }
        } else {
            resolveActiveNavRouteCorridorBearingFallbackDeg(
                point = carPt,
                carHeadingDeg = rawCarHeading,
                routePoints = routePoints
            )
        }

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
        val localTrafficCameras = filterTrafficCamerasWithinBoundingWindow(
            trafficCameras = trafficCameras,
            centerLat = location.latitude,
            centerLon = location.longitude,
            windowMeters = LOCAL_CAMERA_PREFILTER_WINDOW_METERS
        )

        val resolved = resolveEffectiveRoadControls(
            externalNodes = directionallyVisibleExternalNodes,
            localOverrides = cachedLearnedEntities,
            trafficCameras = localTrafficCameras
        )

        var hoistedRouteTurnGeometry: PrecomputedRouteTurnGeometry? = null
        var hoistedRouteTurnGeometryComputed = effectiveRoutePoints.size < 3
        val upcoming = ArrayList<UpcomingRoadControl>(resolved.size)
        for (item in resolved) {
            val nodePt = LatLngPoint(item.latitude, item.longitude)
            val dist = AheadFilter.haversineMeters(carPt, nodePt)
            val minDistanceMeters = 0.0
            if (!dist.isFinite() || dist > LOOKAHEAD_METERS || dist < minDistanceMeters) continue
            val isUserLocked = item.userLocked || item.source == RoadControlSource.USER_LOCKED
            val isExternalOsm = item.source == RoadControlSource.OSM && !isUserLocked
            if (!isAheadInCorridorOrCone(
                    carPt = carPt,
                    carHeadingDeg = carHeading,
                    targetPt = nodePt,
                    controlType = item.controlType,
                    controlHeadingDeg = item.headingDeg,
                    routePoints = effectiveRoutePoints,
                    corridorWidthMeters = corridorWidthMeters,
                    userLocked = isUserLocked,
                    isExternalOsm = isExternalOsm,
                    controlRoadName = item.roadName,
                    activeRouteRoadName = effectiveActiveRouteRoadName,
                    currentSpeedMph = effectiveCurrentSpeedMph,
                    isWayEnriched = item.isWayEnriched,
                    postedSpeedLimitMph = postedSpeedLimitMph
                )
            ) {
                continue
            }
            if (!useOffRouteVehicleCone &&
                effectiveRoutePoints.size >= 2 &&
                item.controlType == RoadControlType.STOP_SIGN
            ) {
                if (!hoistedRouteTurnGeometryComputed) {
                    hoistedRouteTurnGeometry = precomputeRouteTurnGeometry(carPt, effectiveRoutePoints)
                    hoistedRouteTurnGeometryComputed = true
                }
                val precomputedTurns = hoistedRouteTurnGeometry
                if (precomputedTurns != null &&
                    !isStopSignOnCurrentApproachBeforeSharpTurn(
                        stopPt = nodePt,
                        carHeadingDeg = carHeading,
                        precomputedTurns = precomputedTurns,
                        controlHeadingDeg = item.headingDeg,
                        controlRoadName = item.roadName,
                        activeRouteRoadName = effectiveActiveRouteRoadName
                    )
                ) {
                    continue
                }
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

        val precedenceFiltered = filterSubordinateCrossStreetStopSigns(
            candidates = upcoming,
            resolvedControls = resolved,
            trafficCameras = localTrafficCameras,
            carPt = carPt,
            carHeadingDeg = carHeading,
            routePoints = effectiveRoutePoints,
            corridorWidthMeters = corridorWidthMeters,
            activeRouteRoadName = effectiveActiveRouteRoadName
        )

        val isFreeDrive = routePoints.size < 2
        val motorwayFiltered = if (shouldSuppressFreeDriveControlsOnGradeSeparatedMotorway(
                isFreeDrive = isFreeDrive,
                activeRoadName = activeRouteRoadName,
                roadUseTags = activeRoadUseTags,
                postedSpeedLimitMph = postedSpeedLimitMph,
                currentSpeedMph = effectiveCurrentSpeedMph
            )
        ) {
            precedenceFiltered.filter { it.source == RoadControlSource.USER_LOCKED }
        } else {
            precedenceFiltered
        }

        val displayControls = if (effectiveRoutePoints.size >= 2) {
            clusterActiveRouteUpcomingRoadControls(motorwayFiltered)
        } else {
            clusterFreeDriveUpcomingRoadControls(motorwayFiltered)
        }

        val surfaced = applyForwardRoadControlDisplayCap(displayControls)
        lastSurfacedUpcomingControls = surfaced
        return surfaced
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
        activeRouteRoadName: String? = null,
        currentSpeedMph: Double? = null,
        isWayEnriched: Boolean = false,
        postedSpeedLimitMph: Int? = null
    ): Boolean = isAheadInCorridorOrConeStatic(
        carPt = carPt,
        carHeadingDeg = carHeadingDeg,
        targetPt = targetPt,
        controlType = controlType,
        controlHeadingDeg = controlHeadingDeg,
        routePoints = routePoints,
        corridorWidthMeters = corridorWidthMeters,
        userLocked = userLocked,
        isExternalOsm = isExternalOsm,
        controlRoadName = controlRoadName,
        activeRouteRoadName = activeRouteRoadName,
        currentSpeedMph = currentSpeedMph,
        isWayEnriched = isWayEnriched,
        postedSpeedLimitMph = postedSpeedLimitMph
    )
}
