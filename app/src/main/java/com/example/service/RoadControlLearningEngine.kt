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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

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
        const val TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS: Double = 18.0
        const val STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG: Double = 35.0
        const val ACTIVE_ROUTE_TRAFFIC_LIGHT_CLUSTER_METERS: Double = 50.0
        const val ACTIVE_ROUTE_STOP_SIGN_CLUSTER_METERS: Double = 22.0
        const val CRUISE_CONE_HALF_ANGLE_DEG: Double = 40.0
        const val MAX_UPCOMING_CONTROLS: Int = 12

        const val OSM_ROAD_CONTROLS_CACHE_FILENAME: String = "osm_road_controls_cache.json"
        const val OSM_REFRESH_MIN_DISPLACEMENT_METERS: Double = 4_000.0
        const val OSM_REFRESH_TTL_MS: Long = 30L * 60L * 1_000L
        const val OSM_REFRESH_FAILURE_BACKOFF_MS: Long = 30_000L

        private const val DISK_CACHE_SCHEMA_VERSION: Int = 1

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
         * - Suppresses retries during the [failureBackoffMs] window after a failed attempt.
         * - Triggers a refresh when no prior success exists, when [sanitizedRadiusMi] upgrades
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
            failureBackoffMs: Long = OSM_REFRESH_FAILURE_BACKOFF_MS
        ): Boolean {
            if (!currentPoint.lat.isFinite() || !currentPoint.lng.isFinite()) return false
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
            val activeOverrides = partition.activeOverrides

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

        /**
         * Pure-JVM type-aware active-route perpendicular corridor cap:
         * - [RoadControlType.STOP_SIGN]: capped at `<= 10.0 m` so residential side-street stop bars
         *   12–25 m off the active route centerline never bleed into active-route lookahead.
         * - [RoadControlType.TRAFFIC_LIGHT]: allowed up to `18.0 m` since signal poles/heads often
         *   sit on intersection corners.
         */
        fun resolveRouteCorridorMaxLateralMeters(
            controlType: RoadControlType,
            requestedCorridorMeters: Double
        ): Double {
            val typeCapMeters = when (controlType) {
                RoadControlType.STOP_SIGN -> STOP_SIGN_ROUTE_CORRIDOR_MAX_LATERAL_METERS
                RoadControlType.TRAFFIC_LIGHT -> TRAFFIC_LIGHT_ROUTE_CORRIDOR_MAX_LATERAL_METERS
            }
            if (!requestedCorridorMeters.isFinite() || requestedCorridorMeters <= 0.0) {
                return typeCapMeters
            }
            return requestedCorridorMeters.coerceAtMost(typeCapMeters)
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
         * Pure-JVM active-route road-control matcher enforcing type-aware lateral caps
         * (`<= 10.0 m` for [RoadControlType.STOP_SIGN], `<= 18.0 m` for [RoadControlType.TRAFFIC_LIGHT])
         * and directional bearing alignment (`<= 35.0°` against the nearest route leg tangent) when
         * a stop sign carries directional [controlHeadingDeg] metadata. Untagged (`null` heading)
         * on-route stop signs within `<= 10.0 m` remain eligible.
         */
        fun isRoadControlAlignedWithRoute(
            controlType: RoadControlType,
            controlHeadingDeg: Double?,
            carPt: LatLngPoint,
            targetPt: LatLngPoint,
            routePoints: List<LatLngPoint>,
            requestedCorridorMeters: Double,
            maxLookaheadMeters: Double = LOOKAHEAD_METERS,
            maxStopSignHeadingDeltaDeg: Double = STOP_SIGN_HEADING_ALIGNMENT_MAX_DELTA_DEG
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
                maxLookaheadMeters.coerceAtLeast(8.0)
            } else {
                LOOKAHEAD_METERS
            }
            if (aheadMeters !in 8.0..safeLookahead) return false

            val maxLateralMeters = resolveRouteCorridorMaxLateralMeters(
                controlType = controlType,
                requestedCorridorMeters = requestedCorridorMeters
            )
            if (crossTrackMeters > maxLateralMeters) return false

            if (controlType == RoadControlType.STOP_SIGN &&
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
    @Volatile private var lastOsmRefreshSuccess: OsmRefreshThrottleSnapshot? = null
    @Volatile private var lastOsmRefreshFailureAtMs: Long = 0L
    @Volatile private var lastFetchResult: RoadControlFetchResult? = null

    fun currentProvider(): RoadControlSourceProvider = sourceProvider

    fun lastSyncResult(): RoadControlFetchResult? = lastFetchResult

    fun currentCachedExternalNodes(): List<ExternalRoadControlNode> = cachedExternalNodes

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
        RadarAppState.updateCachedOsmRoadControls(nodes.map { it.toCachedOsmRoadControl() })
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
            RadarAppState.updateCachedOsmRoadControls(nodes.map { it.toCachedOsmRoadControl() })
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
            }
        }

        if (!settings.showRoadControlsEnabled) {
            return emptyList()
        }

        return evaluateUpcomingRoadControls(
            location = location,
            routePoints = routePoints,
            corridorWidthMeters = corridorWidthMeters,
            trafficCameras = trafficCameras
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
        replaceExisting: Boolean = false
    ): RoadControlFetchResult {
        val safeRadiusMi = sanitizeRoadControlRadiusMi(radiusMiles)
        val result = try {
            sourceProvider.fetchRoadControls(
                RoadControlFetchRequest(
                    centerLat = centerLat,
                    centerLon = centerLon,
                    radiusMiles = safeRadiusMi,
                    customEndpointUrl = customEndpointUrl,
                    apiKey = apiKey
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
            RadarAppState.updateCachedOsmRoadControls(mergedNodes.map { it.toCachedOsmRoadControl() })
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

    /**
     * Lazily/opportunistically fetches nearby road controls via [sourceProvider] when
     * `showRoadControlsEnabled == true`, gated by [shouldRefreshOsmRoadControls] (distance `4 km`,
     * TTL `30 min`, radius upgrades, and `30 s` failure backoff) without retaining mutable
     * [Location] state.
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
        if (!force && !shouldRefreshOsmRoadControls(
                currentPoint = currentPoint,
                sanitizedRadiusMi = safeRadiusMi,
                nowMs = nowMs,
                lastSuccess = lastOsmRefreshSuccess,
                lastFailureAtMs = lastOsmRefreshFailureAtMs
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
            nowMs = nowMs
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
        trafficCameras: List<TrafficCamera> = currentMergedTrafficCameras()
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

        val resolved = resolveEffectiveRoadControls(
            externalNodes = nearbyExternalNodes,
            localOverrides = cachedLearnedEntities,
            trafficCameras = trafficCameras
        )

        val upcoming = ArrayList<UpcomingRoadControl>(resolved.size)
        for (item in resolved) {
            val nodePt = LatLngPoint(item.latitude, item.longitude)
            val dist = AheadFilter.haversineMeters(carPt, nodePt)
            if (!dist.isFinite() || dist > LOOKAHEAD_METERS || dist < 8.0) continue
            if (!isAheadInCorridorOrCone(
                    carPt = carPt,
                    carHeadingDeg = carHeading,
                    targetPt = nodePt,
                    controlType = item.controlType,
                    controlHeadingDeg = item.headingDeg,
                    routePoints = routePoints,
                    corridorWidthMeters = corridorWidthMeters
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
        corridorWidthMeters: Double
    ): Boolean {
        if (routePoints.size >= 2) {
            return isRoadControlAlignedWithRoute(
                controlType = controlType,
                controlHeadingDeg = controlHeadingDeg,
                carPt = carPt,
                targetPt = targetPt,
                routePoints = routePoints,
                requestedCorridorMeters = corridorWidthMeters
            )
        }
        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return true
        val forwardMeters = AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, targetPt)
        if (forwardMeters < 8.0) return false
        val bearingToTarget = AheadFilter.bearingDegrees(carPt, targetPt)
        if (angularDifferenceDeg(carHeadingDeg, bearingToTarget) > CRUISE_CONE_HALF_ANGLE_DEG) {
            return false
        }
        if (controlType == RoadControlType.STOP_SIGN &&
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
