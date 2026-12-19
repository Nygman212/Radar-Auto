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
import kotlin.math.abs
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
        const val CRUISE_CONE_HALF_ANGLE_DEG: Double = 40.0
        const val MAX_UPCOMING_CONTROLS: Int = 12

        private const val OSM_REFRESH_DISTANCE_METERS: Float = 4_000f
        private const val OSM_REFRESH_TTL_MS: Long = 30L * 60L * 1_000L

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

            val tombstones = ArrayList<LearnedRoadControlEntity>()
            val activeOverrides = ArrayList<LearnedRoadControlEntity>()
            for (entity in localOverrides) {
                if (!entity.latitude.isFinite() || !entity.longitude.isFinite()) continue
                when {
                    isTombstoneEntity(entity) -> tombstones.add(entity)
                    isActiveLocalOverride(entity) -> activeOverrides.add(entity)
                    // Stale legacy CANDIDATE rows are intentionally ignored (clean cut).
                }
            }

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

        private fun angularDifferenceDeg(a: Double, b: Double): Double {
            val diff = abs((a - b + 540.0) % 360.0 - 180.0)
            return diff.coerceIn(0.0, 180.0)
        }
    }

    @Volatile private var lastCruiseHeadingDeg: Double? = null
    @Volatile private var cachedLearnedEntities: List<LearnedRoadControlEntity> = emptyList()
    @Volatile private var cachedExternalNodes: List<ExternalRoadControlNode> = emptyList()
    @Volatile private var lastOsmRefreshLoc: Location? = null
    @Volatile private var lastOsmRefreshAtMs: Long = 0L
    @Volatile private var lastFetchResult: RoadControlFetchResult? = null

    fun currentProvider(): RoadControlSourceProvider = sourceProvider

    fun lastSyncResult(): RoadControlFetchResult? = lastFetchResult

    fun updateCachedLearnedControls(entities: List<LearnedRoadControlEntity>) {
        cachedLearnedEntities = entities
        RadarAppState.updateLearnedRoadControls(entities.map { toDomainModel(it) })
    }

    fun updateCachedExternalNodes(nodes: List<ExternalRoadControlNode>) {
        cachedExternalNodes = nodes
        RadarAppState.updateCachedOsmRoadControls(nodes.map { it.toCachedOsmRoadControl() })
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
     * Directly syncs read-only external road controls via the configured [RoadControlSourceProvider]
     * and updates the in-memory + [RadarAppState] cache on success (preserving previous cached nodes
     * untouched on offline/network failures).
     */
    suspend fun refreshRoadControls(
        centerLat: Double,
        centerLon: Double,
        radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
        customEndpointUrl: String? = null,
        apiKey: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): RoadControlFetchResult {
        val result = sourceProvider.fetchRoadControls(
            RoadControlFetchRequest(
                centerLat = centerLat,
                centerLon = centerLon,
                radiusMiles = sanitizeRoadControlRadiusMi(radiusMiles),
                customEndpointUrl = customEndpointUrl,
                apiKey = apiKey
            )
        )
        lastFetchResult = result
        if (result.success) {
            lastOsmRefreshAtMs = nowMs
            updateCachedExternalNodes(result.nodes)
        }
        return result
    }

    /**
     * Lazily/opportunistically fetches nearby road controls via [sourceProvider] when
     * `showRoadControlsEnabled == true`, throttled by distance (`4 km`) and TTL (`30 min`).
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
        val prev = lastOsmRefreshLoc
        val movedEnough = prev == null || prev.distanceTo(location) >= OSM_REFRESH_DISTANCE_METERS
        val ttlExpired = (nowMs - lastOsmRefreshAtMs) >= OSM_REFRESH_TTL_MS
        if (!force && !movedEnough && !ttlExpired) return

        lastOsmRefreshLoc = Location(location)
        lastOsmRefreshAtMs = nowMs

        val resolvedApiKey = apiKey ?: runCatching { ApiKeyVault.effectiveOverpassApiKey() }.getOrNull()
        refreshRoadControls(
            centerLat = location.latitude,
            centerLon = location.longitude,
            radiusMiles = radiusMiles,
            customEndpointUrl = settings.overpassEndpointUrl.takeIf { it.isNotBlank() },
            apiKey = resolvedApiKey,
            nowMs = nowMs
        )
    }

    /**
     * Recomputes the 0.5-mile lookahead list immediately from the read-only external cache
     * merged with local Room overrides, 25 m tombstones, stale `CANDIDATE` exclusion, and
     * 75 m RLC corroboration.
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

        val resolved = resolveEffectiveRoadControls(
            externalNodes = cachedExternalNodes,
            localOverrides = cachedLearnedEntities,
            trafficCameras = trafficCameras
        )

        val upcoming = ArrayList<UpcomingRoadControl>(resolved.size)
        for (item in resolved) {
            val nodePt = LatLngPoint(item.latitude, item.longitude)
            val dist = AheadFilter.haversineMeters(carPt, nodePt)
            if (!dist.isFinite() || dist > LOOKAHEAD_METERS || dist < 8.0) continue
            if (!isAheadInCorridorOrCone(carPt, carHeading, nodePt, routePoints, corridorWidthMeters)) {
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

        return upcoming
            .sortedBy { it.distanceMeters }
            .take(MAX_UPCOMING_CONTROLS)
    }

    private fun isAheadInCorridorOrCone(
        carPt: LatLngPoint,
        carHeadingDeg: Double?,
        targetPt: LatLngPoint,
        routePoints: List<LatLngPoint>,
        corridorWidthMeters: Double
    ): Boolean {
        if (routePoints.size >= 2) {
            val signed = AheadFilter.signedRouteAheadMeters(carPt, targetPt, routePoints)
            if (signed != null) {
                val (aheadMeters, crossTrackMeters) = signed
                return aheadMeters in 8.0..LOOKAHEAD_METERS &&
                    crossTrackMeters <= corridorWidthMeters.coerceAtLeast(35.0)
            }
        }
        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return true
        val forwardMeters = AheadFilter.forwardDotProductMeters(carPt, carHeadingDeg, targetPt)
        if (forwardMeters < 8.0) return false
        val bearingToTarget = AheadFilter.bearingDegrees(carPt, targetPt)
        return angularDifferenceDeg(carHeadingDeg, bearingToTarget) <= CRUISE_CONE_HALF_ANGLE_DEG
    }
}
