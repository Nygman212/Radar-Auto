package com.example.service

import android.util.Log
import com.example.BuildConfig
import com.example.sabre.AheadFilter
import com.example.state.CachedOsmRoadControl
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RoadControlType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor

/**
 * Dedicated road-control sync radius options (miles), intentionally independent of the
 * camera download radius tiers (`25 / 50 / 100 mi`) to keep dense-metro Overpass node queries fast.
 */
val ROAD_CONTROL_RADIUS_OPTIONS_MI: List<Int> = listOf(10, 15, 25)

/** Default regional road-control sync radius in miles. */
const val DEFAULT_ROAD_CONTROL_RADIUS_MI: Int = 15

/** Fast local-core road-control sync radius in miles (`14x14 mi` bounding box). */
const val LOCAL_CORE_ROAD_CONTROL_RADIUS_MI: Int = 7

/**
 * Pure-JVM sanitizer snapping/clamping any requested road-control fetch radius to
 * `{10, 15, 25}` miles (defaulting non-positive values to [DEFAULT_ROAD_CONTROL_RADIUS_MI]).
 */
fun sanitizeRoadControlRadiusMi(radiusMi: Int): Int = when (radiusMi) {
    10, 15, 25 -> radiusMi
    else -> when {
        radiusMi <= 0 -> DEFAULT_ROAD_CONTROL_RADIUS_MI
        radiusMi <= 12 -> 10
        radiusMi <= 19 -> 15
        else -> 25
    }
}

/**
 * Provider-agnostic request parameters for fetching read-only regional road-control nodes
 * (traffic signals and stop signs).
 */
data class RoadControlFetchRequest(
    val centerLat: Double,
    val centerLon: Double,
    val radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
    val customEndpointUrl: String? = null,
    val apiKey: String? = null,
    val queryTimeoutSec: Int = OverpassRoadControlProvider.DEFAULT_QUERY_TIMEOUT_SEC,
    val isManualRetry: Boolean = false,
    val allowLocalCoreRadius: Boolean = false
)

/**
 * Normalized external road-control node returned by any [RoadControlSourceProvider].
 */
data class ExternalRoadControlNode(
    val id: String,
    val controlType: RoadControlType,
    val latitude: Double,
    val longitude: Double,
    val roadName: String = "",
    val providerId: String = OverpassRoadControlProvider.PROVIDER_ID,
    val sourceTag: String = "",
    val highwayClass: String = "",
    val isWayEnriched: Boolean = false
) {
    fun toCachedOsmRoadControl(): CachedOsmRoadControl = CachedOsmRoadControl(
        id = id,
        controlType = controlType,
        latitude = latitude,
        longitude = longitude,
        roadName = roadName
    )
}

/**
 * Non-fatal result wrapper returned by [RoadControlSourceProvider.fetchRoadControls].
 * Callers can safely keep existing cached nodes intact whenever [success] is `false`.
 */
data class RoadControlFetchResult(
    val success: Boolean,
    val nodes: List<ExternalRoadControlNode> = emptyList(),
    val providerId: String,
    val endpointUsed: String? = null,
    val endpointLabel: String? = null,
    val usedFallback: Boolean = false,
    val attempts: List<OverpassMirrorAttempt> = emptyList(),
    val errorMessage: String? = null,
    val fetchedAtMs: Long = System.currentTimeMillis()
)

/**
 * Pluggable read-only road-control source provider interface designed for zero-key sources
 * first (e.g., [OverpassRoadControlProvider]) and optional BYOK custom-key adapters later.
 */
interface RoadControlSourceProvider {
    val providerId: String
    val displayName: String
    val requiresApiKey: Boolean

    suspend fun fetchRoadControls(request: RoadControlFetchRequest): RoadControlFetchResult
}

/**
 * Zero-key OpenStreetMap Overpass implementation of [RoadControlSourceProvider].
 *
 * - Prioritizes the regional North America Overpass mirror (`https://ovp.dresel.systems/api-na/interpreter`)
 *   first when query coordinates lie inside the NA bounding box, failing over across
 *   `overpass.private.coffee`, `overpass-api.de`, and `maps.mail.ru/osm/tools/overpass` (excluding
 *   the NA-only extract outside North America), plus optional custom endpoint override normalized
 *   via [OverpassCameraClient.normalizeCustomEndpointUrl] and optional API key header.
 * - Executes a compact **node-only** Overpass QL query using exact `=` indexed tag selectors
 *   (`highway=traffic_signals`, `highway=stop`, `traffic_sign=stop`) to avoid public mirror
 *   timeouts in dense metros.
 * - Performs bounded 5-attempt round-robin mirror retries with pure-JVM backoff (including
 *   `HTTP 406` backoff), pre-detection of leading `<?xml` / `<html` error bodies prior to JSON
 *   parsing for structured status logs, single-pass fail-closed JSON validation/parsing,
 *   batch-constant `cos(lat)`-scaled `O(N)` spatial-grid deduplication, and non-fatal offline
 *   error handling.
 */
class OverpassRoadControlProvider(
    private val httpClient: OkHttpClient = defaultHttpClient,
    private val defaultMirrors: List<String> = DEFAULT_MIRRORS
) : RoadControlSourceProvider {

    override val providerId: String = PROVIDER_ID
    override val displayName: String = DISPLAY_NAME
    override val requiresApiKey: Boolean = false

    internal data class OverpassRootInspection(
        val errorMessage: String? = null,
        val errorRemark: String? = null
    )

    internal data class OverpassParsedResponse(
        val nodes: List<ExternalRoadControlNode> = emptyList(),
        val errorMessage: String? = null,
        val errorRemark: String? = null
    ) {
        val isValid: Boolean get() = errorMessage == null
    }

    companion object {
        private const val TAG = "OverpassRoadControl"
        const val PROVIDER_ID: String = "osm_overpass"
        const val DISPLAY_NAME: String = "OpenStreetMap Overpass"
        const val DEFAULT_QUERY_TIMEOUT_SEC: Int = 25
        const val OPPORTUNISTIC_QUERY_TIMEOUT_SEC: Int = 15
        const val DUPLICATE_NODE_TOLERANCE_METERS: Double = 8.0
        const val MAX_FETCH_ATTEMPTS: Int = 5

        private const val MAX_RETRY_JITTER_MS: Long = 1_000L
        private val RETRY_BACKOFF_DELAYS_MS: LongArray = longArrayOf(
            0L,
            1_500L,
            2_500L,
            6_000L,
            10_000L
        )

        private const val MILES_TO_KM: Double = 1.609344
        private const val MILES_TO_METERS: Double = 1609.344
        private const val OVERPASS_CONNECT_TIMEOUT_SEC: Long = 10L
        private const val OVERPASS_READ_TIMEOUT_SEC: Long = 35L
        const val OPPORTUNISTIC_READ_TIMEOUT_SEC: Long = 20L

        const val NA_OVERPASS_URL: String = OverpassCameraClient.NA_OVERPASS_URL
        const val PRIMARY_OVERPASS_URL: String = OverpassCameraClient.PRIMARY_OVERPASS_URL
        const val FALLBACK_1_OVERPASS_URL: String = OverpassCameraClient.FALLBACK_1_OVERPASS_URL
        const val FALLBACK_2_OVERPASS_URL: String = OverpassCameraClient.FALLBACK_2_OVERPASS_URL

        val DEFAULT_MIRRORS: List<String> = OverpassCameraClient.OVERPASS_MIRRORS

        val NA_DEFAULT_MIRRORS: List<String> = OverpassCameraClient.NA_OVERPASS_MIRRORS

        internal val APP_USER_AGENT: String
            get() = OverpassEndpointCircuitBreaker.buildUserAgent()

        internal val defaultHttpClient: OkHttpClient = SharedHttpClient.clientWithTimeouts(
            connectTimeoutSec = OVERPASS_CONNECT_TIMEOUT_SEC,
            readTimeoutSec = OVERPASS_READ_TIMEOUT_SEC
        )

        private class OverpassHttpException(
            val statusCode: Int,
            message: String,
            val structuredReason: String = "HTTP $statusCode",
            val extractedRemark: String? = null
        ) : IllegalStateException(message)

        private class OverpassPayloadFormatException(
            val statusCode: Int?,
            val structuredStatus: String,
            val extractedRemark: String? = null,
            diagnosticMessage: String = structuredStatus
        ) : IllegalStateException(diagnosticMessage)

        private class OverpassRemarkException(val remark: String) : IllegalStateException("Overpass remark error: $remark")

        /**
         * Pure-JVM bounded retry delay calculator mapping attempt index
         * `0 -> 0L`, `1 -> 1_500L`, `2 -> 2_500L`, `3 -> 6_000L`, `4+ -> 10_000L`
         * plus sanitized jitter (`jitterMs.coerceIn(0L, 1_000L)`) for retries `attemptIndex >= 1`.
         */
        fun computeRoadControlRetryDelayMs(
            attemptIndex: Int,
            jitterMs: Long = 0L
        ): Long {
            if (attemptIndex <= 0) return 0L
            val clampedIndex = attemptIndex.coerceIn(0, RETRY_BACKOFF_DELAYS_MS.lastIndex)
            val safeJitter = jitterMs.coerceIn(0L, MAX_RETRY_JITTER_MS)
            return RETRY_BACKOFF_DELAYS_MS[clampedIndex] + safeJitter
        }

        internal fun isRetryableHttpStatus(statusCode: Int): Boolean =
            statusCode == 408 || statusCode == 429 || statusCode in 500..599

        /**
         * Pure-JVM pass-level mirror exclusion predicate (`[P0-FREEZE-5]`):
         * - Returns `false` when [isManualRetry] is `true` so explicit manual retries retain full
         *   mirror round-robin retry budget.
         * - Returns `true` during opportunistic background driving syncs (`!isManualRetry`) when
         *   a mirror times out, emits an Overpass runtime remark error, or returns HTTP
         *   `408`, `429`, `406`, or `500..599` so that mirror is never re-hammered in the same pass.
         */
        internal fun shouldExcludeEndpointForPass(
            httpCode: Int?,
            isTimeout: Boolean,
            isOverpassRemark: Boolean,
            isManualRetry: Boolean = false
        ): Boolean {
            if (isManualRetry) return false
            return isTimeout ||
                isOverpassRemark ||
                (httpCode != null && (httpCode == 408 || httpCode == 429 || httpCode == 406 || httpCode in 500..599))
        }

        fun isWithinNorthAmericaBoundingBox(lat: Double, lon: Double): Boolean =
            OverpassEndpointCircuitBreaker.isWithinNorthAmericaBoundingBox(lat, lon)

        /**
         * Pure-JVM helper resolving the ordered endpoint list for a road-control fetch:
         * uses the normalized custom endpoint exclusively when configured, or prioritizes
         * [NA_OVERPASS_URL] (`https://ovp.dresel.systems/api-na/interpreter`) first when
         * `([centerLat], [centerLon])` lies inside the North America bounding box before
         * falling back across `overpass.private.coffee`, `overpass-api.de`, and
         * `maps.mail.ru/osm/tools/overpass` (excluding the NA-only extract outside NA).
         */
        fun resolveEndpoints(
            customEndpointUrl: String? = null,
            mirrors: List<String> = DEFAULT_MIRRORS,
            centerLat: Double = Double.NaN,
            centerLon: Double = Double.NaN
        ): List<String> {
            val trimmed = customEndpointUrl?.trim().orEmpty()
            if (trimmed.isNotEmpty()) {
                val normalized = OverpassCameraClient.normalizeCustomEndpointUrl(trimmed)
                return if (normalized != null) listOf(normalized) else emptyList()
            }
            return OverpassCameraClient.prioritizeMirrorsForCoordinates(centerLat, centerLon, mirrors)
        }

        /**
         * Pure-JVM Overpass road-control POST request builder delegating to
         * [OverpassEndpointCircuitBreaker.buildOverpassPostRequest] so road-control and regional
         * camera requests share identical `Accept`, `Content-Type`, `User-Agent`, optional
         * `Authorization: Bearer`, and UTF-8 URL-encoded `data=<query>` POST form bodies.
         */
        fun buildOverpassPostRequest(
            endpointUrl: String,
            query: String,
            apiKey: String? = null,
            userAgent: String = APP_USER_AGENT
        ): Request = OverpassEndpointCircuitBreaker.buildOverpassPostRequest(
            endpointUrl = endpointUrl,
            query = query,
            apiKey = apiKey,
            userAgent = userAgent
        )

        /**
         * Pure-JVM helper building a compact Overpass QL query for `highway=traffic_signals`,
         * `highway=stop`, and `traffic_sign=stop` control nodes plus their immediate parent
         * `way(bn.ctrl)["highway"]` tags within the sanitized regional bounding box
         * (`10 / 15 / 25 mi`), or a fast local-core radius (`3..9 mi`) when
         * [allowLocalCoreRadius] is `true`.
         */
        fun buildOverpassRoadControlsQuery(
            centerLat: Double,
            centerLon: Double,
            radiusMiles: Int = DEFAULT_ROAD_CONTROL_RADIUS_MI,
            timeoutSec: Int = DEFAULT_QUERY_TIMEOUT_SEC,
            allowLocalCoreRadius: Boolean = false
        ): String {
            val safeLat = (if (centerLat.isFinite()) centerLat else 0.0).coerceIn(-89.99999, 89.99999)
            val safeLon = (if (centerLon.isFinite()) centerLon else 0.0).coerceIn(-179.99999, 179.99999)
            val safeRadiusMi = if (allowLocalCoreRadius && radiusMiles in 3..9) {
                radiusMiles
            } else {
                sanitizeRoadControlRadiusMi(radiusMiles)
            }
            val safeTimeout = timeoutSec.coerceIn(5, 60)

            val radiusKm = safeRadiusMi * MILES_TO_KM
            val latDelta = radiusKm / 111.132
            val lngDelta = radiusKm / (111.412 * cos(Math.toRadians(safeLat)).coerceAtLeast(0.2))
            val south = (safeLat - latDelta).coerceIn(-89.99999, 89.99999)
            val north = (safeLat + latDelta).coerceIn(-89.99999, 89.99999)
            val west = (safeLon - lngDelta).coerceIn(-179.99999, 179.99999)
            val east = (safeLon + lngDelta).coerceIn(-179.99999, 179.99999)
            val bbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", south, west, north, east)

            return "[out:json][timeout:$safeTimeout];(" +
                "node[\"highway\"=\"traffic_signals\"]($bbox);" +
                "node[\"highway\"=\"stop\"]($bbox);" +
                "node[\"traffic_sign\"=\"stop\"]($bbox);" +
                ")->.ctrl;.ctrl out body qt;way(bn.ctrl)[\"highway\"];out body qt;"
        }

        private val EXCLUDED_NON_STREET_STOP_HIGHWAY_CLASSES: Set<String> = setOf(
            "service",
            "track",
            "footway",
            "path",
            "cycleway",
            "steps",
            "pedestrian",
            "corridor",
            "bridleway",
            "construction",
            "proposed"
        )

        private val EXCLUDED_NON_STREET_SERVICE_TAGS: Set<String> = setOf(
            "parking_aisle",
            "driveway",
            "drive-through",
            "drive_through",
            "alley",
            "emergency_access",
            "yard"
        )

        private val MAJOR_ARTERIAL_HIGHWAY_CLASSES: Set<String> = setOf(
            "trunk",
            "primary",
            "secondary"
        )

        private val MINOR_LOCAL_STREET_HIGHWAY_CLASSES: Set<String> = setOf(
            "residential",
            "unclassified",
            "living_street",
            "tertiary"
        )

        private data class IndexedParentWay(
            val wayId: Long,
            val highwayClass: String,
            val roadName: String,
            val serviceTag: String,
            val accessTag: String,
            val isExcludedNonStreetStop: Boolean
        )

        /**
         * Pure-JVM classifier returning `true` for non-street or private-access parent ways whose
         * stop signs must never surface as public vehicular street controls (`[AUD-121-06]` C4).
         */
        internal fun isExcludedNonStreetStopHighwayClass(
            highwayClass: String,
            serviceTag: String = "",
            accessTag: String = ""
        ): Boolean {
            val cleanHighway = highwayClass.trim().lowercase(Locale.US)
            if (cleanHighway in EXCLUDED_NON_STREET_STOP_HIGHWAY_CLASSES) {
                return true
            }
            val cleanService = serviceTag.trim().lowercase(Locale.US)
            if (cleanService.isNotEmpty() && cleanService in EXCLUDED_NON_STREET_SERVICE_TAGS) {
                return true
            }
            val cleanAccess = accessTag.trim().lowercase(Locale.US)
            if (cleanAccess == "private" ||
                (cleanAccess.isNotEmpty() && cleanAccess.split(';', ',').any { it.trim() == "private" })
            ) {
                return true
            }
            return false
        }

        /**
         * Pure-JVM `O(N)` spatial-grid deduplicator for [ExternalRoadControlNode] lists with
         * batch-constant `cos(lat)`-scaled cell steps and minimum-index tie-breaking:
         * - Computes `maxAbsLat` across the batch (capped at 85 deg) so `latStepDeg` and
         *   `lonStepDeg` remain constant across the entire pass with guaranteed 3x3 Haversine
         *   coverage at every latitude (zero cell-index drift, zero high-latitude shrinkage).
         * - Preserves first-seen ordering/coordinates and upgrades blank `roadName` in place
         *   when a matching duplicate supplies a non-blank `roadName`.
         */
        fun dedupeExternalRoadControlNodes(
            nodes: List<ExternalRoadControlNode>,
            toleranceMeters: Double = DUPLICATE_NODE_TOLERANCE_METERS
        ): List<ExternalRoadControlNode> {
            if (nodes.isEmpty()) return emptyList()

            val effectiveToleranceMeters = if (toleranceMeters.isFinite()) {
                toleranceMeters.coerceAtLeast(0.0)
            } else {
                DUPLICATE_NODE_TOLERANCE_METERS
            }
            if (effectiveToleranceMeters <= 0.0 || nodes.size == 1) {
                return nodes.toList()
            }

            val maxAbsLat = nodes
                .maxOf { node -> if (node.latitude.isFinite()) abs(node.latitude) else 0.0 }
                .coerceAtMost(85.0)
            val cosMaxLat = cos(Math.toRadians(maxAbsLat)).coerceAtLeast(0.05)
            // 1.01x margin ensures grid cells strictly exceed spherical-Earth Haversine meters
            // (R = 6,371,000 m -> 111,194.93 m/deg vs 111,320 m/deg) for complete 3x3 coverage.
            val stepMeters = effectiveToleranceMeters * 1.01
            val latStepDeg = (stepMeters / 111_320.0).coerceAtLeast(1e-6)
            val lonStepDeg = (stepMeters / (111_320.0 * cosMaxLat)).coerceAtLeast(1e-6)

            val deduped = ArrayList<ExternalRoadControlNode>(nodes.size)
            val spatialGrid = HashMap<Long, MutableList<Int>>(nodes.size)

            for (candidate in nodes) {
                if (!candidate.latitude.isFinite() || !candidate.longitude.isFinite() ||
                    candidate.latitude !in -90.0..90.0 || candidate.longitude !in -180.0..180.0
                ) {
                    deduped.add(candidate)
                    continue
                }

                val latCell = floor(candidate.latitude / latStepDeg).toInt()
                val lonCell = floor(candidate.longitude / lonStepDeg).toInt()
                val candidatePt = LatLngPoint(candidate.latitude, candidate.longitude)

                var minMatchIndex = Int.MAX_VALUE
                for (dLat in -1..1) {
                    for (dLon in -1..1) {
                        val bucket = spatialGrid[packSpatialCellKey(latCell + dLat, lonCell + dLon)]
                            ?: continue
                        for (existingIdx in bucket) {
                            if (existingIdx >= minMatchIndex) continue
                            val existing = deduped[existingIdx]
                            if (existing.controlType == candidate.controlType &&
                                AheadFilter.haversineMeters(
                                    candidatePt,
                                    LatLngPoint(existing.latitude, existing.longitude)
                                ) <= effectiveToleranceMeters
                            ) {
                                minMatchIndex = existingIdx
                            }
                        }
                    }
                }

                if (minMatchIndex != Int.MAX_VALUE) {
                    val existing = deduped[minMatchIndex]
                    val upgradeFromWayEnriched = !existing.isWayEnriched && candidate.isWayEnriched
                    val nextRoadName = when {
                        upgradeFromWayEnriched && candidate.roadName.isNotBlank() -> candidate.roadName
                        existing.roadName.isBlank() && candidate.roadName.isNotBlank() -> candidate.roadName
                        else -> existing.roadName
                    }
                    val nextHighwayClass = when {
                        upgradeFromWayEnriched && candidate.highwayClass.isNotBlank() -> candidate.highwayClass
                        existing.highwayClass.isBlank() && candidate.highwayClass.isNotBlank() -> candidate.highwayClass
                        else -> existing.highwayClass
                    }
                    val nextWayEnriched = existing.isWayEnriched || candidate.isWayEnriched
                    if (nextRoadName != existing.roadName ||
                        nextHighwayClass != existing.highwayClass ||
                        nextWayEnriched != existing.isWayEnriched
                    ) {
                        deduped[minMatchIndex] = existing.copy(
                            roadName = nextRoadName,
                            highwayClass = nextHighwayClass,
                            isWayEnriched = nextWayEnriched
                        )
                    }
                    continue
                }

                val newIndex = deduped.size
                deduped.add(candidate)
                val cellKey = packSpatialCellKey(latCell, lonCell)
                val bucket = spatialGrid[cellKey]
                if (bucket != null) {
                    bucket.add(newIndex)
                } else {
                    spatialGrid[cellKey] = mutableListOf(newIndex)
                }
            }

            return deduped
        }

        private fun packSpatialCellKey(latCell: Int, lonCell: Int): Long =
            (latCell.toLong() shl 32) or (lonCell.toLong() and 0xFFFFFFFFL)

        /**
         * Pure-JVM JSON parser converting an Overpass API response into deduplicated
         * [ExternalRoadControlNode] items:
         * - Maps `highway=traffic_signals` -> [RoadControlType.TRAFFIC_LIGHT]
         * - Maps `highway=stop` and `traffic_sign=stop` -> [RoadControlType.STOP_SIGN]
         * - Deduplicates exact node IDs and near-duplicate nodes of the same control type
         *   within [dedupeToleranceMeters] (default `8.0 m`) via [dedupeExternalRoadControlNodes]
         * - Safely ignores malformed payloads or incomplete elements without throwing.
         */
        fun parseOverpassRoadControlsJson(
            json: String,
            providerId: String = PROVIDER_ID,
            dedupeToleranceMeters: Double = DUPLICATE_NODE_TOLERANCE_METERS
        ): List<ExternalRoadControlNode> {
            if (json.isBlank()) return emptyList()
            if (OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(json) != null) {
                return emptyList()
            }
            val root = MiniJsonParser.parseObject(json) ?: return emptyList()
            return parseOverpassRoadControlsFromRoot(
                root = root,
                providerId = providerId,
                dedupeToleranceMeters = dedupeToleranceMeters
            )
        }

        internal fun parseOverpassRoadControlsFromRoot(
            root: Map<String, Any?>,
            providerId: String = PROVIDER_ID,
            dedupeToleranceMeters: Double = DUPLICATE_NODE_TOLERANCE_METERS
        ): List<ExternalRoadControlNode> {
            val elements = root["elements"] as? List<*> ?: return emptyList()
            if (elements.isEmpty()) return emptyList()

            // Pass 1: Index parent <way> elements having both "nodes" and "tags" by member node ID.
            val waysByNodeId = HashMap<Long, MutableList<IndexedParentWay>>()
            for (rawEl in elements) {
                val el = rawEl as? Map<*, *> ?: continue
                val elementType = (el["type"] as? String)?.trim()?.lowercase(Locale.US)
                if (elementType != "way") continue
                val rawMemberNodes = el["nodes"] as? List<*> ?: continue
                if (rawMemberNodes.isEmpty()) continue
                val wayTags = el["tags"] as? Map<*, *> ?: continue
                val wayHighway = asTrimmedString(wayTags["highway"]).lowercase(Locale.US)
                if (wayHighway.isEmpty()) continue

                val wayId = asLong(el["id"]) ?: 0L
                val wayService = asTrimmedString(wayTags["service"]).lowercase(Locale.US)
                val wayAccess = asTrimmedString(wayTags["access"]).lowercase(Locale.US)
                val wayRoadName = asTrimmedString(wayTags["name"])
                    .ifBlank { asTrimmedString(wayTags["official_name"]) }
                    .ifBlank { asTrimmedString(wayTags["ref"]) }
                    .ifBlank { asTrimmedString(wayTags["addr:street"]) }
                val parentWay = IndexedParentWay(
                    wayId = wayId,
                    highwayClass = wayHighway,
                    roadName = wayRoadName,
                    serviceTag = wayService,
                    accessTag = wayAccess,
                    isExcludedNonStreetStop = isExcludedNonStreetStopHighwayClass(
                        highwayClass = wayHighway,
                        serviceTag = wayService,
                        accessTag = wayAccess
                    )
                )

                for (rawMember in rawMemberNodes) {
                    val memberNodeId = asLong(rawMember) ?: continue
                    if (memberNodeId == 0L) continue
                    val bucket = waysByNodeId[memberNodeId]
                    if (bucket == null) {
                        waysByNodeId[memberNodeId] = mutableListOf(parentWay)
                    } else if (wayId == 0L || bucket.none { it.wayId == wayId }) {
                        bucket.add(parentWay)
                    }
                }
            }

            // Pass 2: Extract control nodes, filtering excluded non-street stop signs and enriching
            // roadName + highwayClass from indexed parent ways when present.
            val seenIds = HashSet<String>(elements.size)
            val extracted = ArrayList<ExternalRoadControlNode>(elements.size)

            for (rawEl in elements) {
                val el = rawEl as? Map<*, *> ?: continue
                val elementType = (el["type"] as? String)?.trim()?.lowercase(Locale.US)
                if (!elementType.isNullOrEmpty() && elementType != "node") continue

                val idNum = asLong(el["id"]) ?: continue
                if (idNum == 0L) continue
                val lat = asDouble(el["lat"]) ?: continue
                val lon = asDouble(el["lon"]) ?: continue
                if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                    continue
                }

                val tags = el["tags"] as? Map<*, *> ?: continue
                val highway = asTrimmedString(tags["highway"]).lowercase(Locale.US)
                val trafficSign = asTrimmedString(tags["traffic_sign"]).lowercase(Locale.US)

                val classification: Pair<RoadControlType, String> = when {
                    highway == "traffic_signals" -> RoadControlType.TRAFFIC_LIGHT to "highway=traffic_signals"
                    highway == "stop" -> RoadControlType.STOP_SIGN to "highway=stop"
                    hasStopTrafficSignTag(trafficSign) -> RoadControlType.STOP_SIGN to "traffic_sign=stop"
                    else -> continue
                }

                val nodeId = "osm_rc_$idNum"
                if (!seenIds.add(nodeId)) continue

                val nodeRoadName = asTrimmedString(tags["name"])
                    .ifBlank { asTrimmedString(tags["ref"]) }
                    .ifBlank { asTrimmedString(tags["addr:street"]) }

                val parentWays = waysByNodeId[idNum]
                var resolvedRoadName = nodeRoadName
                var resolvedHighwayClass = ""
                var resolvedWayEnriched = false

                if (!parentWays.isNullOrEmpty()) {
                    if (classification.first == RoadControlType.STOP_SIGN) {
                        if (parentWays.all { it.isExcludedNonStreetStop }) {
                            continue
                        }
                        val streetWays = parentWays.filterNot { it.isExcludedNonStreetStop }
                        val hasMajorArterial = streetWays.any { it.highwayClass in MAJOR_ARTERIAL_HIGHWAY_CLASSES }
                        val minorWays = streetWays.filter { it.highwayClass in MINOR_LOCAL_STREET_HIGHWAY_CLASSES }
                        if (hasMajorArterial && minorWays.isNotEmpty() && !hasAllWayStopTag(tags)) {
                            val minorRoadName = joinDistinctParentRoadNames(minorWays)
                            val majorNames = streetWays
                                .filter { it.highwayClass in MAJOR_ARTERIAL_HIGHWAY_CLASSES }
                                .mapNotNull { w -> w.roadName.trim().takeIf { it.isNotEmpty() } }
                            val safeNodeFallback = nodeRoadName.takeIf { candidate ->
                                candidate.isNotBlank() && majorNames.none { it.equals(candidate, ignoreCase = true) }
                            }.orEmpty()
                            resolvedRoadName = minorRoadName.ifBlank { safeNodeFallback }
                            resolvedHighwayClass = minorWays.firstOrNull { it.roadName.isNotBlank() }?.highwayClass
                                ?: minorWays.first().highwayClass
                        } else {
                            resolvedRoadName = joinDistinctParentRoadNames(streetWays).ifBlank { nodeRoadName }
                            resolvedHighwayClass = streetWays.firstOrNull { it.roadName.isNotBlank() }?.highwayClass
                                ?: streetWays.first().highwayClass
                        }
                        resolvedWayEnriched = true
                    } else {
                        val streetWays = parentWays.filterNot { it.isExcludedNonStreetStop }
                            .ifEmpty { parentWays }
                        resolvedRoadName = nodeRoadName.ifBlank { joinDistinctParentRoadNames(streetWays) }
                        resolvedHighwayClass = streetWays.firstOrNull { it.roadName.isNotBlank() }?.highwayClass
                            ?: streetWays.first().highwayClass
                        resolvedWayEnriched = true
                    }
                }

                extracted.add(
                    ExternalRoadControlNode(
                        id = nodeId,
                        controlType = classification.first,
                        latitude = lat,
                        longitude = lon,
                        roadName = resolvedRoadName,
                        providerId = providerId,
                        sourceTag = classification.second,
                        highwayClass = resolvedHighwayClass,
                        isWayEnriched = resolvedWayEnriched
                    )
                )
            }

            return dedupeExternalRoadControlNodes(
                nodes = extracted,
                toleranceMeters = dedupeToleranceMeters
            )
        }

        private fun joinDistinctParentRoadNames(ways: List<IndexedParentWay>): String {
            if (ways.isEmpty()) return ""
            val distinct = ArrayList<String>(ways.size)
            for (i in ways.indices) {
                val candidate = ways[i].roadName.trim()
                if (candidate.isEmpty()) continue
                if (distinct.none { it.equals(candidate, ignoreCase = true) }) {
                    distinct.add(candidate)
                }
            }
            return distinct.joinToString(" / ")
        }

        private fun hasAllWayStopTag(tags: Map<*, *>): Boolean {
            val rawStop = asTrimmedString(tags["stop"]).lowercase(Locale.US)
            if (rawStop.isEmpty()) return false
            if (rawStop == "all") return true
            return rawStop.split(';', ',').any { it.trim() == "all" }
        }

        internal fun inspectOverpassRoot(root: Map<String, Any?>): OverpassRootInspection {
            val elements = root["elements"] as? List<*>
                ?: return OverpassRootInspection(
                    errorMessage = "Invalid Overpass response (missing elements array)"
                )
            val remark = asTrimmedString(root["remark"])
            if (remark.isNotEmpty() && isOverpassErrorRemark(remark)) {
                return OverpassRootInspection(
                    errorMessage = "Overpass remark error: $remark",
                    errorRemark = remark
                )
            }
            if (elements.isEmpty()) {
                return OverpassRootInspection(
                    errorMessage = "Empty Overpass elements array"
                )
            }
            return OverpassRootInspection()
        }

        internal fun inspectOverpassRootForErrors(root: Map<String, Any?>): String? =
            inspectOverpassRoot(root).errorMessage

        /**
         * Pure-JVM fail-closed Overpass payload inspector:
         * - Pre-detects leading `<?xml` / `<html` error bodies prior to JSON parsing.
         * - Rejects blank, malformed, missing-elements, and empty-elements payloads.
         * - Rejects mid-stream Overpass error remarks even when `elements` contains partial rows.
         * - Allows benign informational remarks on valid HTTP 200 payloads.
         */
        internal fun inspectOverpassPayloadForErrors(rawJson: String): String? {
            if (rawJson.isBlank()) return "Empty Overpass response"
            val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(rawJson)
            if (preDetected != null) return preDetected.structuredStatus
            val root = MiniJsonParser.parseObject(rawJson)
                ?: return "Invalid Overpass JSON response"
            return inspectOverpassRootForErrors(root)
        }

        /**
         * Single-pass pure-JVM validator & parser so live Overpass responses pre-detect leading
         * `<?xml` / `<html` error bodies prior to JSON parsing, decode valid JSON once via
         * [MiniJsonParser], validate fail-closed (remarks + empty elements + zero valid
         * road-control nodes), and deduplicate from the same parsed root map.
         */
        internal fun parseAndValidateOverpassResponse(
            rawJson: String,
            providerId: String = PROVIDER_ID,
            dedupeToleranceMeters: Double = DUPLICATE_NODE_TOLERANCE_METERS
        ): OverpassParsedResponse {
            if (rawJson.isBlank()) {
                return OverpassParsedResponse(errorMessage = "Empty Overpass response")
            }
            val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(rawJson)
            if (preDetected != null) {
                return OverpassParsedResponse(
                    errorMessage = preDetected.structuredStatus,
                    errorRemark = preDetected.extractedRemark
                )
            }
            val root = MiniJsonParser.parseObject(rawJson)
                ?: return OverpassParsedResponse(errorMessage = "Invalid Overpass JSON response")
            val inspection = inspectOverpassRoot(root)
            if (inspection.errorMessage != null) {
                return OverpassParsedResponse(
                    errorMessage = inspection.errorMessage,
                    errorRemark = inspection.errorRemark
                )
            }
            val parsedNodes = parseOverpassRoadControlsFromRoot(
                root = root,
                providerId = providerId,
                dedupeToleranceMeters = dedupeToleranceMeters
            )
            if (parsedNodes.isEmpty()) {
                return OverpassParsedResponse(
                    errorMessage = "Empty Overpass road-control result (0 valid nodes)"
                )
            }
            return OverpassParsedResponse(nodes = parsedNodes)
        }

        private fun isOverpassErrorRemark(remark: String): Boolean {
            if (remark.isBlank()) return false
            val lower = remark.lowercase(Locale.US)
            return lower.contains("runtime error") ||
                lower.contains("timed out") ||
                lower.contains("timeout") ||
                lower.contains("too many requests") ||
                lower.contains("out of memory") ||
                lower.contains("rate_limited")
        }

        private fun hasStopTrafficSignTag(rawTrafficSign: String): Boolean {
            if (rawTrafficSign.isEmpty()) return false
            if (rawTrafficSign == "stop") return true
            val tokens = rawTrafficSign.split(';', ',')
            for (token in tokens) {
                val trimmed = token.trim()
                if (trimmed == "stop") return true
            }
            return false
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
            is Double -> if (value.isFinite()) value.toLong() else null
            is Number -> value.toLong()
            is String -> value.trim().toLongOrNull()
            else -> null
        }
    }

    override suspend fun fetchRoadControls(request: RoadControlFetchRequest): RoadControlFetchResult =
        withContext(Dispatchers.IO) {
            if (!request.centerLat.isFinite() || !request.centerLon.isFinite() ||
                request.centerLat !in -90.0..90.0 || request.centerLon !in -180.0..180.0
            ) {
                return@withContext RoadControlFetchResult(
                    success = false,
                    providerId = providerId,
                    errorMessage = "Invalid road-control fetch coordinates"
                )
            }

            val rawCustomUrl = request.customEndpointUrl?.trim().orEmpty()
            val isCustomEndpoint = rawCustomUrl.isNotEmpty()
            val endpoints = resolveEndpoints(
                customEndpointUrl = rawCustomUrl,
                mirrors = defaultMirrors,
                centerLat = request.centerLat,
                centerLon = request.centerLon
            )
            if (endpoints.isEmpty()) {
                return@withContext RoadControlFetchResult(
                    success = false,
                    providerId = providerId,
                    errorMessage = if (isCustomEndpoint) {
                        "Invalid custom Overpass endpoint URL"
                    } else {
                        "No Overpass mirrors configured"
                    }
                )
            }

            if (request.isManualRetry) {
                OverpassEndpointCircuitBreaker.clearClientRejectionCooldownsForManualRetry()
            }

            val effectiveRadiusMi = if (request.allowLocalCoreRadius && request.radiusMiles in 3..9) {
                request.radiusMiles
            } else {
                sanitizeRoadControlRadiusMi(request.radiusMiles)
            }
            val effectiveQueryTimeoutSec = if (request.isManualRetry) {
                request.queryTimeoutSec
            } else {
                minOf(request.queryTimeoutSec, OPPORTUNISTIC_QUERY_TIMEOUT_SEC)
            }
            val effectiveHttpClient = if (request.isManualRetry) {
                httpClient
            } else {
                httpClient.newBuilder()
                    .readTimeout(OPPORTUNISTIC_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
                    .build()
            }
            val query = buildOverpassRoadControlsQuery(
                centerLat = request.centerLat,
                centerLon = request.centerLon,
                radiusMiles = effectiveRadiusMi,
                timeoutSec = effectiveQueryTimeoutSec,
                allowLocalCoreRadius = request.allowLocalCoreRadius
            )
            val maxDistanceMeters = effectiveRadiusMi * MILES_TO_METERS
            val centerPt = LatLngPoint(request.centerLat, request.centerLon)
            val cleanApiKey = ApiKeyVault.sanitizeApiKey(request.apiKey)

            val attempts = ArrayList<OverpassMirrorAttempt>(MAX_FETCH_ATTEMPTS)
            val nonTransientFailedEndpoints = HashSet<Int>()
            var nextMirrorCursor = 0
            var lastErrorMessage = "Overpass road-control request failed"

            // Pre-mark any endpoints currently in active 429/406 circuit-breaker cooldown so
            // background driving syncs never hammer a rate-limited or 406-rejecting mirror.
            val checkNowMs = System.currentTimeMillis()
            for (idx in endpoints.indices) {
                val url = endpoints[idx]
                val cooldownReason = OverpassEndpointCircuitBreaker.activeCooldownReason(url, checkNowMs)
                if (cooldownReason != null) {
                    val cooldownCode = OverpassEndpointCircuitBreaker.activeCooldownStatusCode(url, checkNowMs)
                    val lbl = if (isCustomEndpoint) {
                        OverpassCameraClient.CUSTOM_LABEL
                    } else {
                        OverpassCameraClient.friendlyLabelForMirror(url, idx)
                    }
                    nonTransientFailedEndpoints.add(idx)
                    lastErrorMessage = cooldownReason
                    attempts.add(
                        OverpassMirrorAttempt(
                            label = lbl,
                            url = url,
                            succeeded = false,
                            httpStatusCode = cooldownCode,
                            failureReason = cooldownReason,
                            latencyMs = 0L
                        )
                    )
                }
            }

            var executedHttpRequests = 0
            var lastFailedHttpCode: Int? = null
            for (attemptIndex in 0 until MAX_FETCH_ATTEMPTS) {
                var endpointIndex = -1
                for (offset in endpoints.indices) {
                    val candidateIdx = (nextMirrorCursor + offset) % endpoints.size
                    if (candidateIdx !in nonTransientFailedEndpoints) {
                        val candidateUrl = endpoints[candidateIdx]
                        if (OverpassEndpointCircuitBreaker.activeCooldownReason(candidateUrl) != null) {
                            nonTransientFailedEndpoints.add(candidateIdx)
                            continue
                        }
                        endpointIndex = candidateIdx
                        nextMirrorCursor = (candidateIdx + 1) % endpoints.size
                        break
                    }
                }
                if (endpointIndex < 0) break

                if (executedHttpRequests >= 1) {
                    val jitterMs = ThreadLocalRandom.current().nextLong(0L, MAX_RETRY_JITTER_MS + 1L)
                    val baseDelayMs = computeRoadControlRetryDelayMs(executedHttpRequests, jitterMs)
                    val http406DelayMs = if (lastFailedHttpCode == 406) {
                        OverpassEndpointCircuitBreaker.computeHttp406FailoverBackoffMs(executedHttpRequests)
                    } else {
                        0L
                    }
                    val retryDelayMs = maxOf(baseDelayMs, http406DelayMs)
                    if (retryDelayMs > 0L) {
                        delay(retryDelayMs)
                    }
                }
                executedHttpRequests++

                val endpointUrl = endpoints[endpointIndex]
                val label = if (isCustomEndpoint) {
                    OverpassCameraClient.CUSTOM_LABEL
                } else {
                    OverpassCameraClient.friendlyLabelForMirror(endpointUrl, endpointIndex)
                }
                val startedNanos = System.nanoTime()

                var succeededResult: Pair<Int, List<ExternalRoadControlNode>>? = null
                var attemptError: Throwable? = null
                var observedHttpCode: Int? = null
                try {
                    val httpRequest = buildOverpassPostRequest(
                        endpointUrl = endpointUrl,
                        query = query,
                        apiKey = cleanApiKey,
                        userAgent = APP_USER_AGENT
                    )
                    effectiveHttpClient.newCall(httpRequest).execute().use { resp ->
                        val code = resp.code
                        observedHttpCode = code
                        val contentType = resp.header("Content-Type")
                        val respNowMs = System.currentTimeMillis()
                        if (!resp.isSuccessful) {
                            val errBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                            val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
                                rawBody = errBody,
                                httpStatusCode = code
                            )
                            if (code == 429) {
                                OverpassEndpointCircuitBreaker.recordHttp429(
                                    endpointUrl = endpointUrl,
                                    retryAfterHeader = resp.header("Retry-After"),
                                    nowMs = respNowMs
                                )
                                // Do not re-poll this rate-limited mirror again inside the same fetch pass.
                                nonTransientFailedEndpoints.add(endpointIndex)
                            } else if (code == 406) {
                                OverpassEndpointCircuitBreaker.recordHttp406(
                                    endpointUrl = endpointUrl,
                                    nowMs = respNowMs,
                                    retryAfterHeader = resp.header("Retry-After")
                                )
                                nonTransientFailedEndpoints.add(endpointIndex)
                            }
                            val humanReason = when {
                                code == 408 -> "HTTP 408 (request timeout)"
                                code == 429 -> "HTTP 429 (rate limited)"
                                code == 406 -> "HTTP 406 (client/header rejected)"
                                code in 500..599 -> "HTTP $code (server error)"
                                else -> "HTTP $code"
                            }
                            val structuredReason = if (preDetected != null) {
                                "HTTP $code (${preDetected.format.shortLabel} Error Body)"
                            } else {
                                "HTTP $code"
                            }
                            if (code == 406 || preDetected != null) {
                                RadarAppState.appendLog(
                                    "ROAD CTRL",
                                    "$label: $structuredReason",
                                    isWarning = true
                                )
                            }
                            throw OverpassHttpException(
                                statusCode = code,
                                message = "Overpass $humanReason",
                                structuredReason = structuredReason,
                                extractedRemark = preDetected?.extractedRemark
                            )
                        }
                        val body = resp.body?.string().orEmpty()
                        val preDetected = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
                            rawBody = body,
                            httpStatusCode = code
                        )
                        if (preDetected != null) {
                            val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
                                httpStatusCode = code,
                                contentType = contentType,
                                rawBody = body
                            )
                            runCatching { Log.w(TAG, "$label mirror returned ${preDetected.structuredStatus}: $diag") }
                            RadarAppState.appendLog(
                                "ROAD CTRL",
                                "$label: ${preDetected.structuredStatus}",
                                isWarning = true
                            )
                            throw OverpassPayloadFormatException(
                                statusCode = code,
                                structuredStatus = preDetected.structuredStatus,
                                extractedRemark = preDetected.extractedRemark,
                                diagnosticMessage = "${preDetected.structuredStatus} — $diag"
                            )
                        }
                        val trimmedBody = body.trimStart()
                        if (trimmedBody.isEmpty() || !trimmedBody.startsWith("{")) {
                            val structured = if (trimmedBody.isEmpty()) {
                                "HTTP $code Empty Response Body"
                            } else {
                                "HTTP $code Non-JSON Payload"
                            }
                            val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
                                httpStatusCode = code,
                                contentType = contentType,
                                rawBody = body
                            )
                            runCatching { Log.w(TAG, "$label mirror returned non-JSON ($structured): $diag") }
                            RadarAppState.appendLog("ROAD CTRL", "$label: $structured", isWarning = true)
                            throw OverpassPayloadFormatException(
                                statusCode = code,
                                structuredStatus = structured,
                                diagnosticMessage = diag
                            )
                        }
                        val parsedResponse = parseAndValidateOverpassResponse(
                            rawJson = body,
                            providerId = providerId
                        )
                        if (!parsedResponse.isValid) {
                            val errorRemark = parsedResponse.errorRemark
                            if (errorRemark != null) {
                                throw OverpassRemarkException(errorRemark)
                            }
                            val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
                                httpStatusCode = code,
                                contentType = contentType,
                                rawBody = body
                            )
                            runCatching { Log.w(TAG, "$label mirror invalid JSON structure: $diag") }
                            error(parsedResponse.errorMessage ?: diag)
                        }
                        val inRadiusNodes = parsedResponse.nodes.filter { node ->
                            AheadFilter.haversineMeters(
                                centerPt,
                                LatLngPoint(node.latitude, node.longitude)
                            ) <= maxDistanceMeters
                        }
                        if (inRadiusNodes.isEmpty()) {
                            error("Empty Overpass road-control result (0 nodes within radius)")
                        }
                        OverpassEndpointCircuitBreaker.recordSuccess(endpointUrl)
                        succeededResult = code to inRadiusNodes
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    attemptError = t
                }

                val latencyMs = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0L)
                val successPair = succeededResult
                if (successPair != null) {
                    val (httpCode, nodes) = successPair
                    val hadPriorFailure = attempts.any { !it.succeeded }
                    attempts.add(
                        OverpassMirrorAttempt(
                            label = label,
                            url = endpointUrl,
                            succeeded = true,
                            httpStatusCode = httpCode,
                            latencyMs = latencyMs
                        )
                    )
                    return@withContext RoadControlFetchResult(
                        success = true,
                        nodes = nodes,
                        providerId = providerId,
                        endpointUsed = endpointUrl,
                        endpointLabel = label,
                        usedFallback = !isCustomEndpoint && (hadPriorFailure || endpointIndex > 0),
                        attempts = attempts.toList()
                    )
                }

                val err = attemptError
                val httpErr = err as? OverpassHttpException
                val payloadErr = err as? OverpassPayloadFormatException
                val httpCode = httpErr?.statusCode ?: payloadErr?.statusCode ?: observedHttpCode
                lastFailedHttpCode = httpCode
                val remark = (err as? OverpassRemarkException)?.remark
                    ?: payloadErr?.extractedRemark
                    ?: httpErr?.extractedRemark
                val isTimeout = err is java.net.SocketTimeoutException || err is java.io.InterruptedIOException
                val isOverpassRemark = remark != null || payloadErr != null
                val safeErrMsg = ApiKeyVault.redactSecrets(err?.localizedMessage.orEmpty())
                val reason = when {
                    httpErr != null -> httpErr.structuredReason
                    payloadErr != null -> payloadErr.structuredStatus
                    err is OverpassRemarkException -> "Overpass Remark"
                    isTimeout -> "Timeout"
                    err is java.net.UnknownHostException -> "DNS Error"
                    err is java.net.ConnectException -> "Connect Failed"
                    err is javax.net.ssl.SSLException -> "TLS Error"
                    safeErrMsg.startsWith("Non-JSON Overpass payload", ignoreCase = true) ->
                        safeErrMsg.take(120)
                    safeErrMsg.startsWith("Overpass remark error:", ignoreCase = true) -> "Overpass Overload"
                    else -> safeErrMsg.trim().takeIf { it.isNotBlank() }?.take(80) ?: "Request Failed"
                }
                lastErrorMessage = safeErrMsg.takeIf { it.isNotBlank() } ?: reason
                attempts.add(
                    OverpassMirrorAttempt(
                        label = label,
                        url = endpointUrl,
                        succeeded = false,
                        httpStatusCode = httpCode,
                        failureReason = reason,
                        latencyMs = latencyMs,
                        overpassRemark = remark
                    )
                )
                runCatching {
                    Log.w(
                        TAG,
                        "Overpass road-control $label mirror attempt ${attemptIndex + 1}/$MAX_FETCH_ATTEMPTS failed " +
                            "(${OverpassCameraClient.extractEndpointHost(endpointUrl) ?: "unknown"}, ${latencyMs}ms): $reason"
                    )
                }

                if (shouldExcludeEndpointForPass(
                        httpCode = httpCode,
                        isTimeout = isTimeout,
                        isOverpassRemark = isOverpassRemark,
                        isManualRetry = request.isManualRetry
                    )
                ) {
                    nonTransientFailedEndpoints.add(endpointIndex)
                    if (isCustomEndpoint) {
                        break
                    }
                } else if (httpCode != null && !isRetryableHttpStatus(httpCode)) {
                    nonTransientFailedEndpoints.add(endpointIndex)
                    if (isCustomEndpoint) {
                        break
                    }
                }
            }

            val combinedError = attempts
                .joinToString(", ") { "${it.label}: ${it.failureReason ?: "Failed"}" }
                .ifBlank { lastErrorMessage }

            RoadControlFetchResult(
                success = false,
                nodes = emptyList(),
                providerId = providerId,
                attempts = attempts.toList(),
                errorMessage = ApiKeyVault.redactSecrets(combinedError)
            )
        }
}

/**
 * Lightweight, zero-Android-dependency pure-Kotlin JSON parser so Overpass road-control
 * payload parsing runs deterministically in pure-JVM unit tests without Robolectric or
 * `org.json` Android stubs. Never throws on malformed input.
 */
internal object MiniJsonParser {
    private const val MAX_DEPTH = 64

    fun parseObject(input: String): Map<String, Any?>? {
        val parser = Cursor(input)
        val parsed = parser.parseRoot()
        return parsed as? Map<String, Any?>
    }

    private class Cursor(private val s: String) {
        private var pos: Int = 0
        private val len: Int = s.length

        fun parseRoot(): Any? {
            skipWs()
            if (pos >= len) return null
            val value = parseValue(0) ?: return null
            skipWs()
            return if (pos == len) value else null
        }

        private fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) return null
            skipWs()
            if (pos >= len) return null
            return when (s[pos]) {
                '{' -> parseObj(depth + 1)
                '[' -> parseArr(depth + 1)
                '"' -> parseStr()
                't' -> if (consumeLiteral("true")) true else null
                'f' -> if (consumeLiteral("false")) false else null
                'n' -> if (consumeLiteral("null")) NULL_SENTINEL else null
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObj(depth: Int): Map<String, Any?>? {
            if (s[pos] != '{') return null
            pos++
            skipWs()
            val map = LinkedHashMap<String, Any?>()
            if (pos < len && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < len) {
                skipWs()
                if (pos >= len || s[pos] != '"') return null
                val key = parseStr() ?: return null
                skipWs()
                if (pos >= len || s[pos] != ':') return null
                pos++
                val rawVal = parseValue(depth) ?: return null
                map[key] = if (rawVal === NULL_SENTINEL) null else rawVal
                skipWs()
                if (pos >= len) return null
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArr(depth: Int): List<Any?>? {
            if (s[pos] != '[') return null
            pos++
            skipWs()
            val list = ArrayList<Any?>()
            if (pos < len && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < len) {
                val rawVal = parseValue(depth) ?: return null
                list.add(if (rawVal === NULL_SENTINEL) null else rawVal)
                skipWs()
                if (pos >= len) return null
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseStr(): String? {
            if (s[pos] != '"') return null
            pos++
            val sb = StringBuilder()
            while (pos < len) {
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (pos >= len) return null
                        when (val esc = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > len) return null
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    c.code < 0x20 -> return null
                    else -> sb.append(c)
                }
            }
            return null
        }

        private fun parseNumber(): Number? {
            val start = pos
            if (pos < len && s[pos] == '-') pos++
            if (pos >= len || s[pos] !in '0'..'9') return null
            if (s[pos] == '0') {
                pos++
            } else {
                while (pos < len && s[pos] in '0'..'9') pos++
            }
            var isFloating = false
            if (pos < len && s[pos] == '.') {
                isFloating = true
                pos++
                if (pos >= len || s[pos] !in '0'..'9') return null
                while (pos < len && s[pos] in '0'..'9') pos++
            }
            if (pos < len && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloating = true
                pos++
                if (pos < len && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= len || s[pos] !in '0'..'9') return null
                while (pos < len && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            return if (isFloating) {
                token.toDoubleOrNull()?.takeIf { it.isFinite() }
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()?.takeIf { it.isFinite() }
            }
        }

        private fun consumeLiteral(literal: String): Boolean {
            if (!s.startsWith(literal, startIndex = pos)) return false
            pos += literal.length
            return true
        }

        private fun skipWs() {
            while (pos < len) {
                when (s[pos]) {
                    ' ', '\t', '\n', '\r' -> pos++
                    else -> return
                }
            }
        }
    }

    private val NULL_SENTINEL = Any()
}
