package com.example.service

import android.content.Context
import android.location.Location
import android.util.Log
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Opportunistic, non-blocking OpenStreetMap Overpass client for locally caching
 * `highway=traffic_signals` and `highway=stop` intersection nodes within a regional bounding box.
 */
object OverpassRoadControlClient {
    private const val TAG = "OverpassRoadControl"
    private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"

    private val httpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 6L,
        readTimeoutSec = 10L
    )

    data class OsmRoadControlNode(
        val id: String,
        val controlType: RoadControlType,
        val latitude: Double,
        val longitude: Double,
        val roadName: String = ""
    )

    fun buildOverpassQuery(lat: Double, lng: Double, radiusKm: Double = 6.0): String {
        val latDelta = radiusKm / 111.132
        val lngDelta = radiusKm / (111.412 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        val south = lat - latDelta
        val west = lng - lngDelta
        val north = lat + latDelta
        val east = lng + lngDelta
        val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", south, west, north, east)
        return "[out:json][timeout:10];(" +
            "node[\"highway\"=\"traffic_signals\"]($bbox);" +
            "node[\"highway\"=\"stop\"]($bbox);" +
            ");out body;"
    }

    suspend fun fetchNearbyRoadControls(
        lat: Double,
        lng: Double,
        radiusKm: Double = 6.0
    ): Result<List<OsmRoadControlNode>> = withContext(Dispatchers.IO) {
        runCatching {
            val query = buildOverpassQuery(lat, lng, radiusKm)
            val encoded = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("$OVERPASS_URL?data=$encoded")
                .header("User-Agent", MapsConfig.USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Overpass road controls HTTP ${resp.code}")
                parseOverpassJson(resp.body?.string().orEmpty())
            }
        }.onFailure { err ->
            Log.d(TAG, "Opportunistic Overpass road-control fetch skipped: ${err.localizedMessage}")
        }
    }

    internal fun parseOverpassJson(rawJson: String): List<OsmRoadControlNode> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val elements = root.optJSONArray("elements") ?: return emptyList()
        return buildList {
            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val idNum = el.optLong("id", 0L)
                val lat = el.optDouble("lat", Double.NaN)
                val lng = el.optDouble("lon", Double.NaN)
                if (idNum == 0L || !lat.isFinite() || !lng.isFinite()) continue
                val tags = el.optJSONObject("tags")
                val highway = tags?.optString("highway", "")?.lowercase(Locale.US).orEmpty()
                val type = when (highway) {
                    "traffic_signals" -> RoadControlType.TRAFFIC_LIGHT
                    "stop" -> RoadControlType.STOP_SIGN
                    else -> continue
                }
                val roadName = tags?.optString("name", "").orEmpty()
                    .ifBlank { tags?.optString("ref", "").orEmpty() }
                    .ifBlank { tags?.optString("addr:street", "").orEmpty() }
                add(
                    OsmRoadControlNode(
                        id = "osm_rc_$idNum",
                        controlType = type,
                        latitude = lat,
                        longitude = lng,
                        roadName = roadName
                    )
                )
            }
        }
    }
}

/**
 * Local-only personal Stop-Sign & Traffic-Light learning engine and 0.5-mile corridor lookahead.
 *
 * Key rules:
 * - Quality & Exclusion Guards: ignores degraded GPS (`accuracy > 20m`), dead reckoning,
 *   simulation replay, and stops within `60m` of saved Home/Work/Favorites/parking/garage zones.
 * - Stop-Sign Learning: brief stops (`<= 2.0 mph` for `1_000..7_000 ms`) on surface/non-highway
 *   roads cluster within `~18 m` across `>= 2` distinct trips (`CANDIDATE`) and promote to
 *   `CONFIRMED` at `>= 3` distinct trips.
 * - Traffic-Light Learning: variable/longer intersection stops (`8_000..90_000 ms`) on arterial
 *   roads and signalized parkways (explicitly supporting Bronx River Parkway / BRP) while
 *   filtering out limited-access interstates/expressways, ramp slowdowns, and upstream crawl
 *   queues (`> 25 m` drift behind an intersection). Tracks green-light pass-throughs (`> 12 mph`)
 *   on subsequent trips to reinforce `TRAFFIC_LIGHT` classification.
 * - 0.5-Mile Lookahead (`~805 m`): merges `CONFIRMED` locally learned controls with lazily
 *   cached OSM nodes, suppressing any OSM node within `25 m` of a `DISMISSED` (or `CONFIRMED`)
 *   learned control.
 */
class RoadControlLearningEngine(
    private val context: Context,
    private val repository: AlertDatabaseRepository
) {
    companion object {
        const val MAX_GPS_ACCURACY_METERS: Float = 20.0f
        const val EXCLUSION_RADIUS_METERS: Double = 60.0
        const val STOP_SPEED_THRESHOLD_MPH: Double = 2.0
        const val RESUME_SPEED_THRESHOLD_MPH: Double = 5.0
        const val GREEN_PASSTHROUGH_MIN_MPH: Double = 12.0

        const val STOP_SIGN_MIN_MS: Long = 1_000L
        const val STOP_SIGN_MAX_MS: Long = 7_000L
        const val TRAFFIC_LIGHT_MIN_MS: Long = 8_000L
        const val TRAFFIC_LIGHT_MAX_MS: Long = 90_000L

        const val STOP_SIGN_CLUSTER_RADIUS_METERS: Double = 18.0
        const val TRAFFIC_LIGHT_CLUSTER_RADIUS_METERS: Double = 25.0
        const val PASSTHROUGH_RADIUS_METERS: Double = 22.0
        const val QUEUE_DRIFT_MIN_METERS: Double = 25.0
        const val QUEUE_DRIFT_MAX_METERS: Double = 160.0

        const val LOOKAHEAD_METERS: Double = 804.672 // 0.5 miles
        const val RLC_CORROBORATION_RADIUS_METERS: Double = 75.0
        const val DISMISSED_OSM_SUPPRESSION_METERS: Double = 25.0
        const val TOMBSTONE_SUPPRESSION_RADIUS_METERS: Double = 25.0
        const val CRUISE_CONE_HALF_ANGLE_DEG: Double = 40.0
        const val MAX_UPCOMING_CONTROLS: Int = 12

        private const val OSM_REFRESH_DISTANCE_METERS: Float = 4_000f
        private const val OSM_REFRESH_TTL_MS: Long = 30L * 60L * 1_000L
        private const val PENDING_STOPS_PREFS = "radarhud_road_control_pending_v1"
        private const val KEY_PENDING_STOPS_JSON = "pending_stops_json"
        private const val MAX_PENDING_SINGLE_TRIP_STOPS = 250
        private const val PENDING_STOP_MAX_AGE_MS = 60L * 24L * 60L * 60L * 1_000L

        private val SIGNALIZED_PARKWAY_PATTERNS = listOf(
            Regex("""\bbronx\s+river\b""", RegexOption.IGNORE_CASE),
            Regex("""\bbrp\b""", RegexOption.IGNORE_CASE),
            Regex("""\bsaw\s+mill(\s+river)?\b""", RegexOption.IGNORE_CASE),
            Regex("""\btaconic\b""", RegexOption.IGNORE_CASE),
            Regex("""\bsprain\s+brook\b""", RegexOption.IGNORE_CASE)
        )

        private val INTERSTATE_OR_EXPRESSWAY_PATTERNS = listOf(
            Regex("""\bi[\s-]*\d+\b""", RegexOption.IGNORE_CASE),
            Regex("""\binterstate\b""", RegexOption.IGNORE_CASE),
            Regex("""\bexpressway\b""", RegexOption.IGNORE_CASE),
            Regex("""\bexpwy\b""", RegexOption.IGNORE_CASE),
            Regex("""\bthruway\b""", RegexOption.IGNORE_CASE),
            Regex("""\bfreeway\b""", RegexOption.IGNORE_CASE),
            Regex("""\bturnpike\b""", RegexOption.IGNORE_CASE),
            Regex("""\btpk\b""", RegexOption.IGNORE_CASE),
            Regex("""\btollway\b""", RegexOption.IGNORE_CASE),
            Regex("""\bmotorway\b""", RegexOption.IGNORE_CASE)
        )

        private val RAMP_PATTERNS = listOf(
            Regex("""\bramp\b""", RegexOption.IGNORE_CASE),
            Regex("""\boff[\s-]*ramp\b""", RegexOption.IGNORE_CASE),
            Regex("""\bon[\s-]*ramp\b""", RegexOption.IGNORE_CASE),
            Regex("""\bexit\s+\d+""", RegexOption.IGNORE_CASE),
            Regex("""\bmerge\b""", RegexOption.IGNORE_CASE)
        )

        private val PARKING_OR_GARAGE_PATTERNS = listOf(
            Regex("""\bparking\b""", RegexOption.IGNORE_CASE),
            Regex("""\bgarage\b""", RegexOption.IGNORE_CASE),
            Regex("""\bdriveway\b""", RegexOption.IGNORE_CASE),
            Regex("""\bparking\s+lot\b""", RegexOption.IGNORE_CASE)
        )

        fun isSignalizedParkway(roadName: String?): Boolean {
            if (roadName.isNullOrBlank()) return false
            return SIGNALIZED_PARKWAY_PATTERNS.any { it.containsMatchIn(roadName) }
        }

        fun isRampRoad(roadName: String?, roadUseTags: List<String>): Boolean {
            val tagMatch = roadUseTags.any { tag ->
                val lower = tag.lowercase(Locale.US)
                lower.contains("ramp") || lower.contains("slip") || lower.contains("link")
            }
            if (tagMatch) return true
            if (roadName.isNullOrBlank()) return false
            return RAMP_PATTERNS.any { it.containsMatchIn(roadName) }
        }

        fun isLimitedAccessHighway(
            roadName: String?,
            roadUseTags: List<String>,
            speedLimitMph: Int? = null
        ): Boolean {
            if (isSignalizedParkway(roadName)) return false
            if (isRampRoad(roadName, roadUseTags)) return true
            val tagMatch = roadUseTags.any { tag ->
                val lower = tag.lowercase(Locale.US)
                lower.contains("limitedaccess") ||
                    lower.contains("limited_access") ||
                    lower.contains("motorway") ||
                    lower.contains("freeway") ||
                    lower.contains("controlledaccess")
            }
            if (tagMatch) return true
            if (!roadName.isNullOrBlank() && INTERSTATE_OR_EXPRESSWAY_PATTERNS.any { it.containsMatchIn(roadName) }) {
                return true
            }
            if (speedLimitMph != null && speedLimitMph >= 60 && !isSignalizedParkway(roadName)) {
                return true
            }
            return false
        }

        fun isParkingOrGarageRoad(roadName: String?): Boolean {
            if (roadName.isNullOrBlank()) return false
            return PARKING_OR_GARAGE_PATTERNS.any { it.containsMatchIn(roadName) }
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

        /**
         * Finds the nearest `RED_LIGHT_CAMERA` or `COMBINED` camera within [maxRadiusMeters]
         * (default `75 m` to account for upstream red-light queues) to corroborate a road control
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

        private fun angularDifferenceDeg(a: Double, b: Double): Double {
            val diff = abs((a - b + 540.0) % 360.0 - 180.0)
            return diff.coerceIn(0.0, 180.0)
        }
    }

    private data class ActiveStopSession(
        val startedAtMs: Long,
        var sumLat: Double,
        var sumLng: Double,
        var sampleCount: Int,
        val entryHeadingDeg: Double?,
        val roadName: String?,
        val roadUseTags: List<String>,
        val speedLimitMph: Int?,
        val tripId: String
    ) {
        val avgLat: Double get() = sumLat / sampleCount.coerceAtLeast(1)
        val avgLng: Double get() = sumLng / sampleCount.coerceAtLeast(1)
    }

    private data class PendingSingleTripStop(
        val id: String,
        val controlType: RoadControlType,
        val latitude: Double,
        val longitude: Double,
        val headingDeg: Double?,
        val roadName: String?,
        val stopDurationMs: Long,
        val tripId: String,
        val observedAtMs: Long
    )

    private data class RecentCrawlAnchor(
        val latitude: Double,
        val longitude: Double,
        val headingDeg: Double?,
        val recordedAtMs: Long,
        var reachedCruiseSince: Boolean = false
    )

    private val lock = Any()
    private var activeStop: ActiveStopSession? = null
    private var lastCruiseHeadingDeg: Double? = null
    private val recentCrawlAnchors = ArrayList<RecentCrawlAnchor>()
    private val passThroughCountedForTrip = ConcurrentHashMap<String, String>() // controlId -> tripId

    @Volatile private var cachedLearnedEntities: List<LearnedRoadControlEntity> = emptyList()
    @Volatile private var cachedOsmNodes: List<OverpassRoadControlClient.OsmRoadControlNode> = emptyList()
    @Volatile private var lastOsmRefreshLoc: Location? = null
    @Volatile private var lastOsmRefreshAtMs: Long = 0L

    private val pendingSingleTripStops = ArrayList<PendingSingleTripStop>()
    private var pendingStopsLoaded = false

    fun updateCachedLearnedControls(entities: List<LearnedRoadControlEntity>) {
        cachedLearnedEntities = entities
        RadarAppState.updateLearnedRoadControls(entities.map { toDomainModel(it) })
    }

    fun clearPendingStops() {
        synchronized(lock) {
            pendingSingleTripStops.clear()
            activeStop = null
            recentCrawlAnchors.clear()
            passThroughCountedForTrip.clear()
            persistPendingStopsLocked()
        }
    }

    /**
     * Feeds a live GPS sample into the personal learning state machine (when
     * [RadarHudSettings.roadControlLearningEnabled] is true) and computes upcoming road controls
     * within `0.5 miles` when [RadarHudSettings.showRoadControlsEnabled] is true.
     */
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
        val isSim = RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isRunning.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()

        if (settings.roadControlLearningEnabled && !isSim) {
            evaluateLearningSample(
                location = location,
                speedMph = speedMph,
                tripSessionId = tripSessionId,
                roadName = roadName,
                roadUseTags = roadUseTags,
                speedLimitMph = speedLimitMph,
                favorites = favorites,
                gpsLossZones = gpsLossZones,
                nowMs = nowMs,
                trafficCameras = trafficCameras
            )
        } else {
            synchronized(lock) { activeStop = null }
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
     * Lazily/opportunistically fetches nearby OSM `traffic_signals` and `stop` nodes when
     * `showRoadControlsEnabled == true`, throttled by distance (`4 km`) and TTL (`30 min`).
     */
    suspend fun maybeRefreshOsmRoadControls(
        location: Location,
        settings: RadarHudSettings,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!settings.showRoadControlsEnabled) return
        val prev = lastOsmRefreshLoc
        val movedEnough = prev == null || prev.distanceTo(location) >= OSM_REFRESH_DISTANCE_METERS
        val ttlExpired = (nowMs - lastOsmRefreshAtMs) >= OSM_REFRESH_TTL_MS
        if (!movedEnough && !ttlExpired) return

        lastOsmRefreshLoc = Location(location)
        lastOsmRefreshAtMs = nowMs
        val fetched = OverpassRoadControlClient
            .fetchNearbyRoadControls(location.latitude, location.longitude)
            .getOrNull()
        if (fetched != null) {
            cachedOsmNodes = fetched
            RadarAppState.updateCachedOsmRoadControls(
                fetched.map { node ->
                    CachedOsmRoadControl(
                        id = node.id,
                        controlType = node.controlType,
                        latitude = node.latitude,
                        longitude = node.longitude,
                        roadName = node.roadName
                    )
                }
            )
        }
    }

    /**
     * Recomputes the 0.5-mile lookahead list immediately (e.g., after confirming, dismissing,
     * toggling, or deleting a learned road control).
     *
     * Honors confirmed user behavior:
     * - Displays **CONFIRMED** locally learned controls and cached OSM nodes only (candidates stay
     *   hidden from live driving visuals until confirmed or promoted at 3 distinct trips).
     * - Dismissed learned controls suppress matching OSM nodes within `25 m`.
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

        val learnedEntities = cachedLearnedEntities
        val dismissedNodes = learnedEntities.filter {
            it.userDeleted || it.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)
        }
        val confirmedNodes = learnedEntities.filter { entity ->
            if (entity.userDeleted || entity.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)) {
                false
            } else {
                entity.status.equals(LearnedRoadControlEntity.STATUS_CONFIRMED, ignoreCase = true) ||
                    (!entity.userLocked && findCorroboratingRlcCamera(entity.latitude, entity.longitude, trafficCameras) != null)
            }
        }

        val candidates = ArrayList<UpcomingRoadControl>()

        // 1. Add CONFIRMED locally learned (or user-locked / RLC-corroborated) controls first (highest precedence)
        for (entity in confirmedNodes) {
            val nodePt = LatLngPoint(entity.latitude, entity.longitude)
            val dist = AheadFilter.haversineMeters(carPt, nodePt)
            if (dist > LOOKAHEAD_METERS || dist < 8.0) continue
            if (!isAheadInCorridorOrCone(carPt, carHeading, nodePt, routePoints, corridorWidthMeters)) {
                continue
            }
            val rlcCorroborated = !entity.userLocked &&
                findCorroboratingRlcCamera(entity.latitude, entity.longitude, trafficCameras) != null
            val effectiveType = if (rlcCorroborated) {
                RoadControlType.TRAFFIC_LIGHT
            } else {
                RoadControlType.fromStorageName(entity.controlType)
            }
            candidates.add(
                UpcomingRoadControl(
                    id = entity.id,
                    controlType = effectiveType,
                    latitude = entity.latitude,
                    longitude = entity.longitude,
                    distanceMeters = dist.roundToInt(),
                    headingDeg = entity.headingDeg,
                    roadName = entity.roadName.orEmpty(),
                    source = if (entity.userLocked) RoadControlSource.USER_LOCKED else RoadControlSource.LEARNED,
                    status = RoadControlStatus.CONFIRMED
                )
            )
        }

        // 2. Merge cached OSM nodes, suppressing any within 25m of a tombstoned/DISMISSED or CONFIRMED node
        val osmSnapshot = cachedOsmNodes
        for (osm in osmSnapshot) {
            val osmPt = LatLngPoint(osm.latitude, osm.longitude)
            val dist = AheadFilter.haversineMeters(carPt, osmPt)
            if (dist > LOOKAHEAD_METERS || dist < 8.0) continue

            val suppressedByDismissed = dismissedNodes.any { dismissed ->
                AheadFilter.haversineMeters(osmPt, LatLngPoint(dismissed.latitude, dismissed.longitude)) <= TOMBSTONE_SUPPRESSION_RADIUS_METERS
            }
            if (suppressedByDismissed) continue

            val coveredByLearned = confirmedNodes.any { confirmed ->
                AheadFilter.haversineMeters(osmPt, LatLngPoint(confirmed.latitude, confirmed.longitude)) <= TOMBSTONE_SUPPRESSION_RADIUS_METERS
            }
            if (coveredByLearned) continue

            if (!isAheadInCorridorOrCone(carPt, carHeading, osmPt, routePoints, corridorWidthMeters)) {
                continue
            }
            val effectiveOsmType = if (
                osm.controlType != RoadControlType.TRAFFIC_LIGHT &&
                findCorroboratingRlcCamera(osm.latitude, osm.longitude, trafficCameras) != null
            ) {
                RoadControlType.TRAFFIC_LIGHT
            } else {
                osm.controlType
            }
            candidates.add(
                UpcomingRoadControl(
                    id = osm.id,
                    controlType = effectiveOsmType,
                    latitude = osm.latitude,
                    longitude = osm.longitude,
                    distanceMeters = dist.roundToInt(),
                    headingDeg = null,
                    roadName = osm.roadName,
                    source = RoadControlSource.OSM,
                    status = RoadControlStatus.CONFIRMED
                )
            )
        }

        // Deduplicate closely spaced OSM dual-carriageway nodes within 18m of same type
        val deduped = ArrayList<UpcomingRoadControl>(candidates.size)
        for (item in candidates.sortedBy { it.distanceMeters }) {
            val itemPt = LatLngPoint(item.latitude, item.longitude)
            val duplicate = deduped.any { existing ->
                existing.controlType == item.controlType &&
                    AheadFilter.haversineMeters(itemPt, LatLngPoint(existing.latitude, existing.longitude)) <= 18.0
            }
            if (!duplicate) {
                deduped.add(item)
                if (deduped.size >= MAX_UPCOMING_CONTROLS) break
            }
        }
        return deduped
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

    private suspend fun evaluateLearningSample(
        location: Location,
        speedMph: Double,
        tripSessionId: String,
        roadName: String?,
        roadUseTags: List<String>,
        speedLimitMph: Int?,
        favorites: List<FavoriteDestination>,
        gpsLossZones: List<GpsLossZone>,
        nowMs: Long,
        trafficCameras: List<TrafficCamera>
    ) {
        // Quality guard: reject dead reckoning and degraded GPS fixes (accuracy > 20m)
        if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING ||
            RadarAppState.deadReckoningState.value.isActive
        ) {
            synchronized(lock) { activeStop = null }
            return
        }
        if (!location.hasAccuracy() || !location.accuracy.isFinite() ||
            location.accuracy <= 0f || location.accuracy > MAX_GPS_ACCURACY_METERS
        ) {
            return
        }
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return

        if (speedMph >= RESUME_SPEED_THRESHOLD_MPH && location.hasBearing()) {
            lastCruiseHeadingDeg = location.bearing.toDouble()
        }

        // Track green-light pass-throughs (> 12 mph) to reinforce TRAFFIC_LIGHT classification
        if (speedMph > GREEN_PASSTHROUGH_MIN_MPH) {
            synchronized(lock) {
                recentCrawlAnchors.forEach { it.reachedCruiseSince = true }
                recentCrawlAnchors.removeAll { (nowMs - it.recordedAtMs) > 120_000L }
            }
            checkGreenLightPassThrough(location, tripSessionId, nowMs, trafficCameras)
        }

        var completedStop: Pair<ActiveStopSession, Long>? = null
        synchronized(lock) {
            val current = activeStop
            if (speedMph <= STOP_SPEED_THRESHOLD_MPH) {
                if (current == null) {
                    activeStop = ActiveStopSession(
                        startedAtMs = nowMs,
                        sumLat = location.latitude,
                        sumLng = location.longitude,
                        sampleCount = 1,
                        entryHeadingDeg = if (location.hasBearing()) location.bearing.toDouble() else lastCruiseHeadingDeg,
                        roadName = roadName?.takeIf { it.isNotBlank() },
                        roadUseTags = roadUseTags,
                        speedLimitMph = speedLimitMph,
                        tripId = tripSessionId
                    )
                } else {
                    current.sumLat += location.latitude
                    current.sumLng += location.longitude
                    current.sampleCount += 1
                }
            } else if (current != null && speedMph >= RESUME_SPEED_THRESHOLD_MPH) {
                val durationMs = (nowMs - current.startedAtMs).coerceAtLeast(0L)
                activeStop = null
                completedStop = current to durationMs
            }
        }

        val finished = completedStop ?: return
        handleCompletedStop(
            session = finished.first,
            durationMs = finished.second,
            favorites = favorites,
            gpsLossZones = gpsLossZones,
            nowMs = nowMs,
            trafficCameras = trafficCameras
        )
    }

    private suspend fun checkGreenLightPassThrough(
        location: Location,
        tripSessionId: String,
        nowMs: Long,
        trafficCameras: List<TrafficCamera> = currentMergedTrafficCameras(nowMs)
    ) {
        if (tripSessionId.isBlank()) return
        val entities = cachedLearnedEntities
        if (entities.isEmpty()) return
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val carHeading = if (location.hasBearing()) location.bearing.toDouble() else lastCruiseHeadingDeg

        for (entity in entities) {
            if (entity.userDeleted || entity.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)) continue
            if (passThroughCountedForTrip[entity.id] == tripSessionId) continue

            val dist = AheadFilter.haversineMeters(carPt, LatLngPoint(entity.latitude, entity.longitude))
            if (dist > PASSTHROUGH_RADIUS_METERS) continue

            val entityHeading = entity.headingDeg
            if (carHeading != null && entityHeading != null && angularDifferenceDeg(carHeading, entityHeading) > 55.0) {
                continue
            }

            passThroughCountedForTrip[entity.id] = tripSessionId
            val trips = LinkedHashSet(entity.distinctTripIds()).apply { add(tripSessionId) }
            val nextPassCount = entity.passThroughCount + 1
            val rlcCorroborated = !entity.userLocked &&
                findCorroboratingRlcCamera(entity.latitude, entity.longitude, trafficCameras) != null
            // Never revert a user-locked control type; otherwise passing smoothly at > 12 mph
            // or matching an RLC within 75m reinforces a Traffic Light over a Stop Sign.
            val nextType = when {
                entity.userLocked -> entity.controlType
                rlcCorroborated || entity.stopCount >= 1 -> LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT
                else -> entity.controlType
            }
            val nextStatus = when {
                entity.userLocked || rlcCorroborated || entity.status.equals(LearnedRoadControlEntity.STATUS_CONFIRMED, ignoreCase = true) ->
                    LearnedRoadControlEntity.STATUS_CONFIRMED
                trips.size >= 3 -> LearnedRoadControlEntity.STATUS_CONFIRMED
                else -> LearnedRoadControlEntity.STATUS_CANDIDATE
            }
            val updated = entity.copy(
                controlType = nextType,
                passThroughCount = nextPassCount,
                distinctTripIdsCsv = LearnedRoadControlEntity.encodeTripIds(trips),
                status = nextStatus,
                lastSeenAtMs = nowMs
            )
            repository.upsertLearnedRoadControl(updated)
        }
    }

    private suspend fun handleCompletedStop(
        session: ActiveStopSession,
        durationMs: Long,
        favorites: List<FavoriteDestination>,
        gpsLossZones: List<GpsLossZone>,
        nowMs: Long,
        trafficCameras: List<TrafficCamera> = currentMergedTrafficCameras(nowMs)
    ) {
        if (durationMs < STOP_SIGN_MIN_MS || durationMs > TRAFFIC_LIGHT_MAX_MS) return
        val stopPt = LatLngPoint(session.avgLat, session.avgLng)

        // Exclusion guards: Home / Work / Favorites / parking garages (~60m)
        if (isParkingOrGarageRoad(session.roadName)) return
        if (favorites.any { fav ->
                val nearDest = AheadFilter.haversineMeters(
                    stopPt,
                    LatLngPoint(fav.destination.lat, fav.destination.lng)
                ) <= EXCLUSION_RADIUS_METERS
                val nearEntrance = fav.hasEntrancePin && AheadFilter.haversineMeters(
                    stopPt,
                    LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)
                ) <= EXCLUSION_RADIUS_METERS
                nearDest || nearEntrance
            }
        ) {
            return
        }
        if (gpsLossZones.any { AheadFilter.haversineMeters(stopPt, LatLngPoint(it.entryLat, it.entryLng)) <= EXCLUSION_RADIUS_METERS }) {
            return
        }

        // Reject limited-access highways & ramps (while explicitly supporting signalized parkways like BRP)
        val signalizedParkway = isSignalizedParkway(session.roadName)
        if (!signalizedParkway && isLimitedAccessHighway(session.roadName, session.roadUseTags, session.speedLimitMph)) {
            return
        }
        if (isRampRoad(session.roadName, session.roadUseTags)) {
            return
        }

        // 75 m RLC-to-Traffic-Light Corroboration (accounts for upstream red-light queues):
        // Check cached OSM + live WzSabre cameras for RED_LIGHT_CAMERA or COMBINED within 75 m.
        val corroboratedRlc = findCorroboratingRlcCamera(stopPt.lat, stopPt.lng, trafficCameras)

        // Classify stop duration window (RLC corroboration immediately classifies as TRAFFIC_LIGHT)
        val classifiedType: RoadControlType = when {
            corroboratedRlc != null -> RoadControlType.TRAFFIC_LIGHT
            durationMs in STOP_SIGN_MIN_MS..STOP_SIGN_MAX_MS && !signalizedParkway -> RoadControlType.STOP_SIGN
            durationMs in TRAFFIC_LIGHT_MIN_MS..TRAFFIC_LIGHT_MAX_MS -> RoadControlType.TRAFFIC_LIGHT
            else -> return // Gap between 7s..8s or brief stop on a signalized parkway
        }

        // Queue-drift & stop-and-go bottleneck guard:
        // Filter out upstream crawl queues where stop coordinates drift > 25m behind an intersection
        if (isLikelyUpstreamCrawlQueue(stopPt, session.entryHeadingDeg, classifiedType, nowMs)) {
            return
        }

        // Record anchor for subsequent stop-and-go crawl detection
        synchronized(lock) {
            recentCrawlAnchors.removeAll { (nowMs - it.recordedAtMs) > 120_000L }
            recentCrawlAnchors.add(
                RecentCrawlAnchor(
                    latitude = stopPt.lat,
                    longitude = stopPt.lng,
                    headingDeg = session.entryHeadingDeg,
                    recordedAtMs = nowMs
                )
            )
            if (recentCrawlAnchors.size > 12) {
                recentCrawlAnchors.removeAt(0)
            }
        }

        val clusterRadius = if (classifiedType == RoadControlType.STOP_SIGN) {
            STOP_SIGN_CLUSTER_RADIUS_METERS
        } else {
            TRAFFIC_LIGHT_CLUSTER_RADIUS_METERS
        }

        // 0. Permanent Tombstone Guard (~25m): never recreate or update a spot the user deleted/dismissed
        val nearTombstone = cachedLearnedEntities.any { entity ->
            (entity.userDeleted || entity.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)) &&
                AheadFilter.haversineMeters(stopPt, LatLngPoint(entity.latitude, entity.longitude)) <= TOMBSTONE_SUPPRESSION_RADIUS_METERS
        }
        if (nearTombstone) {
            return
        }

        // 1. Check existing Room-persisted learned road controls first
        val existingMatch = cachedLearnedEntities.minByOrNull { entity ->
            AheadFilter.haversineMeters(stopPt, LatLngPoint(entity.latitude, entity.longitude))
        }?.takeIf { entity ->
            AheadFilter.haversineMeters(stopPt, LatLngPoint(entity.latitude, entity.longitude)) <= clusterRadius
        }

        if (existingMatch != null) {
            // Respect user deletion / dismissal permanently
            if (existingMatch.userDeleted || existingMatch.status.equals(LearnedRoadControlEntity.STATUS_DISMISSED, ignoreCase = true)) {
                return
            }
            val nextStopCount = existingMatch.stopCount + 1
            val nextAvgDuration = ((existingMatch.avgStopDurationMs * existingMatch.stopCount) + durationMs) / nextStopCount
            val trips = LinkedHashSet(existingMatch.distinctTripIds()).apply {
                if (session.tripId.isNotBlank()) add(session.tripId)
            }
            val rlcPromotesExisting = corroboratedRlc != null && !existingMatch.userLocked
            // Promote CANDIDATE -> CONFIRMED once >= 3 distinct trips or immediately on 75m RLC corroboration; never demote userLocked
            val nextStatus = when {
                existingMatch.userLocked || rlcPromotesExisting || existingMatch.status.equals(LearnedRoadControlEntity.STATUS_CONFIRMED, ignoreCase = true) ->
                    LearnedRoadControlEntity.STATUS_CONFIRMED
                trips.size >= 3 -> LearnedRoadControlEntity.STATUS_CONFIRMED
                else -> LearnedRoadControlEntity.STATUS_CANDIDATE
            }
            // Never revert a userLocked type; otherwise RLC corroboration / pass-throughs / duration promote to TRAFFIC_LIGHT
            val nextType = when {
                existingMatch.userLocked -> existingMatch.controlType
                rlcPromotesExisting || existingMatch.passThroughCount > 0 || signalizedParkway || nextAvgDuration >= TRAFFIC_LIGHT_MIN_MS ->
                    LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT
                else -> existingMatch.controlType
            }
            // Preserve user-locked anchor coordinates; gently refine centroid for auto-learned pins
            val blendedLat = if (existingMatch.userLocked) {
                existingMatch.latitude
            } else {
                ((existingMatch.latitude * existingMatch.stopCount) + stopPt.lat) / nextStopCount
            }
            val blendedLng = if (existingMatch.userLocked) {
                existingMatch.longitude
            } else {
                ((existingMatch.longitude * existingMatch.stopCount) + stopPt.lng) / nextStopCount
            }

            val updated = existingMatch.copy(
                controlType = nextType,
                latitude = blendedLat,
                longitude = blendedLng,
                headingDeg = existingMatch.headingDeg ?: session.entryHeadingDeg,
                roadName = existingMatch.roadName?.takeIf { it.isNotBlank() } ?: session.roadName ?: corroboratedRlc?.roadName?.takeIf { it.isNotBlank() },
                stopCount = nextStopCount,
                avgStopDurationMs = nextAvgDuration,
                distinctTripIdsCsv = LearnedRoadControlEntity.encodeTripIds(trips),
                status = nextStatus,
                lastSeenAtMs = nowMs
            )
            repository.upsertLearnedRoadControl(updated)
            return
        }

        // 1b. Pass-1 RLC Corroboration: immediately corroborate and promote to a CONFIRMED TRAFFIC_LIGHT
        //     even on the very first pass so an intersection with a red-light camera is never misclassified as a STOP_SIGN.
        if (corroboratedRlc != null) {
            val promotedFromRlc: LearnedRoadControlEntity
            synchronized(lock) {
                ensurePendingStopsLoadedLocked(nowMs)
                val pendingIdx = pendingSingleTripStops.indexOfFirst { pending ->
                    AheadFilter.haversineMeters(stopPt, LatLngPoint(pending.latitude, pending.longitude)) <= clusterRadius
                }
                val prev = if (pendingIdx >= 0) pendingSingleTripStops.removeAt(pendingIdx) else null
                if (prev != null) {
                    persistPendingStopsLocked()
                }
                val trips = LinkedHashSet<String>().apply {
                    prev?.tripId?.takeIf { it.isNotBlank() }?.let { add(it) }
                    if (session.tripId.isNotBlank()) add(session.tripId)
                }
                val mergedLat = if (prev != null) (prev.latitude + stopPt.lat) / 2.0 else stopPt.lat
                val mergedLng = if (prev != null) (prev.longitude + stopPt.lng) / 2.0 else stopPt.lng
                val mergedDuration = if (prev != null) (prev.stopDurationMs + durationMs) / 2L else durationMs
                promotedFromRlc = LearnedRoadControlEntity(
                    id = "lrc_${UUID.randomUUID().toString().take(12)}",
                    controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
                    latitude = mergedLat,
                    longitude = mergedLng,
                    headingDeg = session.entryHeadingDeg ?: prev?.headingDeg ?: corroboratedRlc.bearingDeg,
                    roadName = session.roadName
                        ?: prev?.roadName
                        ?: corroboratedRlc.roadName.takeIf { it.isNotBlank() },
                    stopCount = if (prev != null) 2 else 1,
                    passThroughCount = 0,
                    avgStopDurationMs = mergedDuration,
                    distinctTripIdsCsv = LearnedRoadControlEntity.encodeTripIds(trips),
                    status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                    createdAtMs = prev?.observedAtMs ?: nowMs,
                    lastSeenAtMs = nowMs,
                    userLocked = false,
                    userDeleted = false
                )
            }
            repository.upsertLearnedRoadControl(promotedFromRlc)
            return
        }

        // 2. Match against persisted 1-trip pending stops; promote to Room CANDIDATE on >= 2 distinct trips
        var promotedEntity: LearnedRoadControlEntity? = null
        synchronized(lock) {
            ensurePendingStopsLoadedLocked(nowMs)
            val pendingIdx = pendingSingleTripStops.indexOfFirst { pending ->
                AheadFilter.haversineMeters(stopPt, LatLngPoint(pending.latitude, pending.longitude)) <= clusterRadius
            }
            if (pendingIdx >= 0) {
                val prev = pendingSingleTripStops[pendingIdx]
                if (prev.tripId != session.tripId && session.tripId.isNotBlank()) {
                    // Second distinct trip at this intersection -> create Room CANDIDATE!
                    pendingSingleTripStops.removeAt(pendingIdx)
                    val avgDuration = (prev.stopDurationMs + durationMs) / 2L
                    val resolvedType = if (
                        prev.controlType == RoadControlType.TRAFFIC_LIGHT ||
                        classifiedType == RoadControlType.TRAFFIC_LIGHT ||
                        signalizedParkway ||
                        avgDuration >= TRAFFIC_LIGHT_MIN_MS
                    ) {
                        LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT
                    } else {
                        LearnedRoadControlEntity.TYPE_STOP_SIGN
                    }
                    promotedEntity = LearnedRoadControlEntity(
                        id = "lrc_${UUID.randomUUID().toString().take(12)}",
                        controlType = resolvedType,
                        latitude = (prev.latitude + stopPt.lat) / 2.0,
                        longitude = (prev.longitude + stopPt.lng) / 2.0,
                        headingDeg = session.entryHeadingDeg ?: prev.headingDeg,
                        roadName = session.roadName ?: prev.roadName,
                        stopCount = 2,
                        passThroughCount = 0,
                        avgStopDurationMs = avgDuration,
                        distinctTripIdsCsv = LearnedRoadControlEntity.encodeTripIds(listOf(prev.tripId, session.tripId)),
                        status = LearnedRoadControlEntity.STATUS_CANDIDATE,
                        createdAtMs = prev.observedAtMs,
                        lastSeenAtMs = nowMs
                    )
                    persistPendingStopsLocked()
                } else {
                    // Same trip repeat stop at same spot -> update pending duration/timestamp without adding a fake trip
                    pendingSingleTripStops[pendingIdx] = prev.copy(
                        stopDurationMs = (prev.stopDurationMs + durationMs) / 2L,
                        observedAtMs = nowMs
                    )
                    persistPendingStopsLocked()
                }
            } else {
                pendingSingleTripStops.add(
                    PendingSingleTripStop(
                        id = "p_${UUID.randomUUID().toString().take(10)}",
                        controlType = classifiedType,
                        latitude = stopPt.lat,
                        longitude = stopPt.lng,
                        headingDeg = session.entryHeadingDeg,
                        roadName = session.roadName,
                        stopDurationMs = durationMs,
                        tripId = session.tripId,
                        observedAtMs = nowMs
                    )
                )
                while (pendingSingleTripStops.size > MAX_PENDING_SINGLE_TRIP_STOPS) {
                    pendingSingleTripStops.removeAt(0)
                }
                persistPendingStopsLocked()
            }
        }

        promotedEntity?.let { entity ->
            repository.upsertLearnedRoadControl(entity)
        }
    }

    private fun isLikelyUpstreamCrawlQueue(
        stopPt: LatLngPoint,
        headingDeg: Double?,
        classifiedType: RoadControlType,
        nowMs: Long
    ): Boolean {
        // 1. Check if this stop sits > 25m upstream behind a known Traffic Light along the same heading
        if (headingDeg != null && headingDeg.isFinite()) {
            val existingLights = cachedLearnedEntities.filter {
                it.controlType.equals(LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT, ignoreCase = true)
            }
            for (light in existingLights) {
                val lightPt = LatLngPoint(light.latitude, light.longitude)
                val dist = AheadFilter.haversineMeters(stopPt, lightPt)
                if (dist in QUEUE_DRIFT_MIN_METERS..QUEUE_DRIFT_MAX_METERS) {
                    val forward = AheadFilter.forwardDotProductMeters(stopPt, headingDeg, lightPt)
                    val bearingToLight = AheadFilter.bearingDegrees(stopPt, lightPt)
                    if (forward >= QUEUE_DRIFT_MIN_METERS && angularDifferenceDeg(headingDeg, bearingToLight) <= 30.0) {
                        return true
                    }
                }
            }
        }

        // 2. Reject mid-queue stop-and-go crawl chains (vehicle stopped again 25..160m after a stop
        //    without ever accelerating above cruise threshold > 12 mph)
        synchronized(lock) {
            val recentCrawl = recentCrawlAnchors.any { anchor ->
                if (anchor.reachedCruiseSince || (nowMs - anchor.recordedAtMs) > 90_000L) return@any false
                val dist = AheadFilter.haversineMeters(stopPt, LatLngPoint(anchor.latitude, anchor.longitude))
                val sameDirection = headingDeg == null || anchor.headingDeg == null ||
                    angularDifferenceDeg(headingDeg, anchor.headingDeg) <= 35.0
                sameDirection && dist in QUEUE_DRIFT_MIN_METERS..QUEUE_DRIFT_MAX_METERS
            }
            if (recentCrawl && classifiedType == RoadControlType.TRAFFIC_LIGHT) {
                return true
            }
        }
        return false
    }

    private fun ensurePendingStopsLoadedLocked(nowMs: Long) {
        if (pendingStopsLoaded) return
        pendingStopsLoaded = true
        val prefs = context.getSharedPreferences(PENDING_STOPS_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PENDING_STOPS_JSON, null).orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val observedAt = obj.optLong("observedAtMs", 0L)
                if (observedAt <= 0L || (nowMs - observedAt) > PENDING_STOP_MAX_AGE_MS) continue
                val lat = obj.optDouble("lat", Double.NaN)
                val lng = obj.optDouble("lng", Double.NaN)
                if (!lat.isFinite() || !lng.isFinite()) continue
                pendingSingleTripStops.add(
                    PendingSingleTripStop(
                        id = obj.optString("id", "p_$i"),
                        controlType = RoadControlType.fromStorageName(obj.optString("type")),
                        latitude = lat,
                        longitude = lng,
                        headingDeg = obj.optDouble("hdg", Double.NaN).takeIf { it.isFinite() },
                        roadName = obj.optString("road", "").takeIf { it.isNotBlank() },
                        stopDurationMs = obj.optLong("durMs", 0L),
                        tripId = obj.optString("tripId", ""),
                        observedAtMs = observedAt
                    )
                )
            }
        }
    }

    private fun persistPendingStopsLocked() {
        runCatching {
            val arr = JSONArray()
            pendingSingleTripStops.takeLast(MAX_PENDING_SINGLE_TRIP_STOPS).forEach { stop ->
                arr.put(
                    JSONObject().apply {
                        put("id", stop.id)
                        put("type", stop.controlType.name)
                        put("lat", stop.latitude)
                        put("lng", stop.longitude)
                        stop.headingDeg?.let { put("hdg", it) }
                        stop.roadName?.let { put("road", it) }
                        put("durMs", stop.stopDurationMs)
                        put("tripId", stop.tripId)
                        put("observedAtMs", stop.observedAtMs)
                    }
                )
            }
            context.getSharedPreferences(PENDING_STOPS_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PENDING_STOPS_JSON, arr.toString())
                .apply()
        }
    }
}
