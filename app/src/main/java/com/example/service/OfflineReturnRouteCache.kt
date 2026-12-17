package com.example.service

import android.content.Context
import com.example.sabre.AheadFilter
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RouteDestination
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Bounded on-device FIFO cache and target deduplicator for road-snapped offline return routes.
 *
 * Persists up to [MAX_CACHED_ROUTES] entries (`25`) and [MAX_CACHE_BYTES] (`2 MB`) atomically in
 * `context.filesDir` so departing underground garages or cellular dead zones can immediately load
 * a road-snapped turn-by-turn route instead of a straight-line fallback, then silently upgrade to
 * live TomTom traffic once validated connectivity returns.
 */
class OfflineReturnRouteCache(
    private val storageFile: File?
) {

    data class ReturnRouteTarget(
        val destId: String,
        val destName: String,
        val destAddress: String = "",
        val destLat: Double,
        val destLon: Double,
        val priorityRank: Int
    ) {
        fun toLatLngPoint(): LatLngPoint = LatLngPoint(destLat, destLon)

        fun toRouteDestination(): RouteDestination = RouteDestination(
            placeId = destId,
            name = destName,
            address = destAddress,
            lat = destLat,
            lng = destLon
        )
    }

    data class CachedReturnRouteEntry(
        val originLat: Double,
        val originLon: Double,
        val destId: String,
        val destName: String,
        val destAddress: String = "",
        val destLat: Double,
        val destLon: Double,
        val cachedAtMs: Long,
        val totalDistanceMeters: Int,
        val totalDurationSeconds: Int,
        val routeSummary: String = "",
        val points: List<LatLngPoint>,
        val steps: List<OpenRouteStep>
    ) {
        fun originPoint(): LatLngPoint = LatLngPoint(originLat, originLon)

        fun destinationPoint(): LatLngPoint = LatLngPoint(destLat, destLon)

        fun toOfflineOpenRoutePlan(
            requestedDestination: RouteDestination? = null
        ): OpenRoutePlan {
            val effectiveDest = requestedDestination ?: RouteDestination(
                placeId = destId.ifBlank { "cached_return_${destLat}_${destLon}" },
                name = destName.ifBlank { "Destination" },
                address = destAddress,
                lat = destLat,
                lng = destLon
            )
            val safeDist = totalDistanceMeters.coerceAtLeast(1)
            val safeDur = totalDurationSeconds.coerceAtLeast(1)
            return OpenRoutePlan(
                destination = effectiveDest,
                points = points.toList(),
                steps = steps.toList(),
                totalDistanceMeters = safeDist,
                totalDurationSeconds = safeDur,
                routeSummary = routeSummary,
                trafficDelaySeconds = 0,
                historicDurationSeconds = safeDur,
                noTrafficDurationSeconds = safeDur,
                liveTrafficIncidentsDurationSeconds = 0,
                routingProvider = CACHED_OFFLINE_PROVIDER_LABEL,
                laneSections = emptyList(),
                motorwayPointRanges = emptyList(),
                trafficSections = emptyList(),
                tunnelPointRanges = emptyList()
            )
        }
    }

    private val lock = Any()
    private val entries = mutableListOf<CachedReturnRouteEntry>()
    private var loadedFromDisk: Boolean = false
    private var lastSerializedByteCount: Int = 0

    /**
     * Returns `true` if a road-snapped route from within [originRadiusMeters] (`150 m`) of [origin]
     * to within [destRadiusMeters] (`250 m`) of [target] was already cached within [maxAgeMs] (`6 h`).
     * Used before pre-fetching to conserve TomTom routing quota.
     */
    fun hasFreshCachedRoute(
        origin: LatLngPoint,
        target: LatLngPoint,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = FRESH_PREFETCH_SKIP_WINDOW_MS,
        originRadiusMeters: Double = FRESH_PREFETCH_ORIGIN_RADIUS_METERS,
        destRadiusMeters: Double = PLAYBACK_MATCH_DEST_RADIUS_METERS
    ): Boolean {
        if (!isValidCoordinate(origin.lat, origin.lng) || !isValidCoordinate(target.lat, target.lng)) {
            return false
        }
        synchronized(lock) {
            ensureLoadedLocked()
            return entries.any { entry ->
                if (entry.points.size < 2) return@any false
                val ageMs = nowMs - entry.cachedAtMs
                if (ageMs < 0L || ageMs >= maxAgeMs) return@any false
                val originDist = AheadFilter.haversineMeters(origin, entry.originPoint())
                if (!originDist.isFinite() || originDist > originRadiusMeters) return@any false
                val destDist = AheadFilter.haversineMeters(target, entry.destinationPoint())
                destDist.isFinite() && destDist <= destRadiusMeters
            }
        }
    }

    /**
     * Finds the best matching cached return route for offline playback:
     * - Origin within [originRadiusMeters] (`350 m`) of any anchor in [candidateOrigins]
     * - Destination within [destRadiusMeters] (`250 m`) of [destination]
     * - Age within [maxAgeMs] (`14 days`)
     *
     * Tie-breaker: prefers closest origin distance first, then newest [CachedReturnRouteEntry.cachedAtMs].
     */
    fun findMatchingCachedRoute(
        candidateOrigins: List<LatLngPoint>,
        destination: LatLngPoint,
        nowMs: Long = System.currentTimeMillis(),
        originRadiusMeters: Double = PLAYBACK_MATCH_ORIGIN_RADIUS_METERS,
        destRadiusMeters: Double = PLAYBACK_MATCH_DEST_RADIUS_METERS,
        maxAgeMs: Long = PLAYBACK_MAX_AGE_MS
    ): CachedReturnRouteEntry? {
        val validOrigins = candidateOrigins.filter { isValidCoordinate(it.lat, it.lng) }
        if (validOrigins.isEmpty() || !isValidCoordinate(destination.lat, destination.lng)) {
            return null
        }

        var bestEntry: CachedReturnRouteEntry? = null
        var bestOriginDist = Double.MAX_VALUE

        synchronized(lock) {
            ensureLoadedLocked()
            for (entry in entries) {
                if (entry.points.size < 2) continue
                val ageMs = nowMs - entry.cachedAtMs
                if (ageMs < 0L || ageMs > maxAgeMs) continue

                val destDist = AheadFilter.haversineMeters(destination, entry.destinationPoint())
                if (!destDist.isFinite() || destDist > destRadiusMeters) continue

                var minOriginDist = Double.MAX_VALUE
                val entryOrigin = entry.originPoint()
                for (anchor in validOrigins) {
                    val d = AheadFilter.haversineMeters(anchor, entryOrigin)
                    if (d.isFinite() && d < minOriginDist) {
                        minOriginDist = d
                    }
                }
                if (!minOriginDist.isFinite() || minOriginDist > originRadiusMeters) continue

                val isBetter = when {
                    bestEntry == null -> true
                    abs(minOriginDist - bestOriginDist) <= ORIGIN_TIE_EPSILON_METERS ->
                        entry.cachedAtMs > bestEntry.cachedAtMs
                    else -> minOriginDist < bestOriginDist
                }
                if (isBetter) {
                    bestEntry = entry
                    bestOriginDist = minOriginDist
                }
            }
        }
        return bestEntry
    }

    /**
     * Converts a live road-snapped [OpenRoutePlan] into a [CachedReturnRouteEntry] and persists it
     * inside the bounded FIFO cache.
     */
    fun putFromPlan(
        origin: LatLngPoint,
        target: ReturnRouteTarget,
        plan: OpenRoutePlan,
        cachedAtMs: Long = System.currentTimeMillis()
    ): CachedReturnRouteEntry? {
        if (!isValidCoordinate(origin.lat, origin.lng) ||
            !isValidCoordinate(target.destLat, target.destLon) ||
            plan.points.size < 2
        ) {
            return null
        }
        val entry = CachedReturnRouteEntry(
            originLat = origin.lat,
            originLon = origin.lng,
            destId = target.destId.ifBlank { plan.destination.placeId },
            destName = target.destName.ifBlank { plan.destination.name },
            destAddress = target.destAddress.ifBlank { plan.destination.address },
            destLat = target.destLat,
            destLon = target.destLon,
            cachedAtMs = cachedAtMs,
            totalDistanceMeters = plan.totalDistanceMeters.coerceAtLeast(1),
            totalDurationSeconds = plan.totalDurationSeconds.coerceAtLeast(1),
            routeSummary = plan.routeSummary,
            points = plan.points.toList(),
            steps = plan.steps.toList()
        )
        put(entry)
        return entry
    }

    /**
     * Inserts or replaces a cached return route entry, enforcing strict FIFO bounds
     * ([MAX_CACHED_ROUTES] entries and [MAX_CACHE_BYTES] serialized UTF-8 bytes) and persisting
     * atomically to disk when backed by a [storageFile].
     */
    fun put(entry: CachedReturnRouteEntry) {
        if (!isValidCoordinate(entry.originLat, entry.originLon) ||
            !isValidCoordinate(entry.destLat, entry.destLon) ||
            entry.points.size < 2
        ) {
            return
        }
        synchronized(lock) {
            ensureLoadedLocked()
            val entryOrigin = entry.originPoint()
            val entryDest = entry.destinationPoint()
            entries.removeAll { existing ->
                val sameOrigin = AheadFilter.haversineMeters(entryOrigin, existing.originPoint()) <=
                    FRESH_PREFETCH_ORIGIN_RADIUS_METERS
                val sameDest = AheadFilter.haversineMeters(entryDest, existing.destinationPoint()) <=
                    PLAYBACK_MATCH_DEST_RADIUS_METERS
                sameOrigin && sameDest
            }
            entries.add(entry)
            entries.sortBy { it.cachedAtMs }
            while (entries.size > MAX_CACHED_ROUTES) {
                entries.removeAt(0)
            }

            var serializedBytes = serializeEntriesToBytesLocked()
            while (entries.isNotEmpty() && serializedBytes.size > MAX_CACHE_BYTES) {
                entries.removeAt(0)
                serializedBytes = serializeEntriesToBytesLocked()
            }
            lastSerializedByteCount = serializedBytes.size
            persistBytesAtomicallyLocked(serializedBytes)
        }
    }

    internal fun snapshotEntries(): List<CachedReturnRouteEntry> = synchronized(lock) {
        ensureLoadedLocked()
        entries.toList()
    }

    internal fun entryCount(): Int = synchronized(lock) {
        ensureLoadedLocked()
        entries.size
    }

    internal fun estimatedDiskBytes(): Int = synchronized(lock) {
        ensureLoadedLocked()
        if (lastSerializedByteCount > 0 || entries.isEmpty()) {
            lastSerializedByteCount
        } else {
            serializeEntriesToBytesLocked().size.also { lastSerializedByteCount = it }
        }
    }

    internal fun clear() {
        synchronized(lock) {
            entries.clear()
            loadedFromDisk = true
            lastSerializedByteCount = 0
            storageFile?.let { file ->
                runCatching { if (file.exists()) file.delete() }
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val file = storageFile ?: return
        if (!file.exists() || !file.isFile) return
        runCatching {
            val rawBytes = file.readBytes()
            if (rawBytes.isEmpty() || rawBytes.size > MAX_CACHE_BYTES * 2) return@runCatching
            val parsed = parseEntriesJson(String(rawBytes, Charsets.UTF_8))
            entries.clear()
            entries.addAll(parsed.sortedBy { it.cachedAtMs }.takeLast(MAX_CACHED_ROUTES))
            lastSerializedByteCount = rawBytes.size
        }.onFailure {
            entries.clear()
            lastSerializedByteCount = 0
        }
    }

    private fun serializeEntriesToBytesLocked(): ByteArray {
        return try {
            val root = JSONObject()
            root.put("version", CACHE_SCHEMA_VERSION)
            val arr = JSONArray()
            for (entry in entries) {
                arr.put(encodeEntry(entry))
            }
            root.put("entries", arr)
            root.toString().toByteArray(Charsets.UTF_8)
        } catch (err: RuntimeException) {
            if (storageFile != null) throw err
            // Pure-JVM unit tests without disk persistence use in-memory cache; approximate JSON footprint cleanly.
            val approxBytes = 32 + entries.sumOf { e ->
                128 + e.destId.length + e.destName.length + e.routeSummary.length +
                    (e.points.size * 22) + (e.steps.size * 96)
            }
            ByteArray(approxBytes)
        }
    }

    private fun persistBytesAtomicallyLocked(bytes: ByteArray) {
        val file = storageFile ?: return
        runCatching {
            file.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            val tmpFile = File(file.parentFile, "${file.name}.tmp")
            tmpFile.writeBytes(bytes)
            if (!tmpFile.renameTo(file)) {
                file.writeBytes(bytes)
                runCatching { tmpFile.delete() }
            }
        }
    }

    private fun encodeEntry(entry: CachedReturnRouteEntry): JSONObject {
        val obj = JSONObject()
        obj.put("oLat", entry.originLat)
        obj.put("oLon", entry.originLon)
        obj.put("dId", entry.destId)
        obj.put("dName", entry.destName)
        if (entry.destAddress.isNotEmpty()) obj.put("dAddr", entry.destAddress)
        obj.put("dLat", entry.destLat)
        obj.put("dLon", entry.destLon)
        obj.put("ts", entry.cachedAtMs)
        obj.put("dist", entry.totalDistanceMeters)
        obj.put("dur", entry.totalDurationSeconds)
        if (entry.routeSummary.isNotEmpty()) obj.put("sum", entry.routeSummary)

        // Compact flat [lat0, lon0, lat1, lon1, ...] array to minimize disk footprint
        val ptsArr = JSONArray()
        for (pt in entry.points) {
            ptsArr.put(pt.lat)
            ptsArr.put(pt.lng)
        }
        obj.put("pts", ptsArr)

        val stepsArr = JSONArray()
        for (step in entry.steps) {
            val sObj = JSONObject()
            sObj.put("ins", step.instruction)
            if (step.roadName.isNotEmpty()) sObj.put("rd", step.roadName)
            sObj.put("lat", step.maneuverLat)
            sObj.put("lon", step.maneuverLng)
            sObj.put("dist", step.distanceMeters)
            sObj.put("dur", step.durationSeconds)
            sObj.put("dir", step.maneuverDirection.name)
            step.exitNumber?.takeIf { it.isNotBlank() }?.let { sObj.put("ex", it) }
            if (step.routeOffsetMeters > 0) sObj.put("off", step.routeOffsetMeters)
            step.cumulativeTravelTimeSeconds?.let { sObj.put("ctt", it) }
            if (step.isHighwayApproach) sObj.put("hwy", true)
            stepsArr.put(sObj)
        }
        obj.put("steps", stepsArr)
        return obj
    }

    private fun parseEntriesJson(rawJson: String): List<CachedReturnRouteEntry> {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("entries") ?: return emptyList()
        val result = ArrayList<CachedReturnRouteEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val originLat = obj.optDouble("oLat", Double.NaN)
            val originLon = obj.optDouble("oLon", Double.NaN)
            val destLat = obj.optDouble("dLat", Double.NaN)
            val destLon = obj.optDouble("dLon", Double.NaN)
            if (!isValidCoordinate(originLat, originLon) || !isValidCoordinate(destLat, destLon)) {
                continue
            }
            val ptsArr = obj.optJSONArray("pts") ?: continue
            if (ptsArr.length() < 4 || ptsArr.length() % 2 != 0) continue
            val points = ArrayList<LatLngPoint>(ptsArr.length() / 2)
            var ptIdx = 0
            while (ptIdx + 1 < ptsArr.length()) {
                val lat = ptsArr.optDouble(ptIdx, Double.NaN)
                val lng = ptsArr.optDouble(ptIdx + 1, Double.NaN)
                if (isValidCoordinate(lat, lng)) {
                    points.add(LatLngPoint(lat, lng))
                }
                ptIdx += 2
            }
            if (points.size < 2) continue

            val stepsArr = obj.optJSONArray("steps")
            val steps = ArrayList<OpenRouteStep>(stepsArr?.length() ?: 0)
            if (stepsArr != null) {
                for (s in 0 until stepsArr.length()) {
                    val sObj = stepsArr.optJSONObject(s) ?: continue
                    val mLat = sObj.optDouble("lat", Double.NaN)
                    val mLon = sObj.optDouble("lon", Double.NaN)
                    if (!isValidCoordinate(mLat, mLon)) continue
                    val dirName = sObj.optString("dir", ManeuverDirection.STRAIGHT.name)
                    val dir = runCatching { ManeuverDirection.valueOf(dirName) }
                        .getOrDefault(ManeuverDirection.STRAIGHT)
                    val ctt = if (sObj.has("ctt") && !sObj.isNull("ctt")) sObj.optInt("ctt") else null
                    val exitNum = sObj.optString("ex", "").takeIf { it.isNotBlank() }
                    steps.add(
                        OpenRouteStep(
                            instruction = sObj.optString("ins", ""),
                            roadName = sObj.optString("rd", ""),
                            maneuverLat = mLat,
                            maneuverLng = mLon,
                            distanceMeters = sObj.optInt("dist", 0).coerceAtLeast(0),
                            durationSeconds = sObj.optInt("dur", 0).coerceAtLeast(0),
                            maneuverDirection = dir,
                            exitNumber = exitNum,
                            routeOffsetMeters = sObj.optInt("off", 0).coerceAtLeast(0),
                            cumulativeTravelTimeSeconds = ctt,
                            isHighwayApproach = sObj.optBoolean("hwy", false)
                        )
                    )
                }
            }

            result.add(
                CachedReturnRouteEntry(
                    originLat = originLat,
                    originLon = originLon,
                    destId = obj.optString("dId", ""),
                    destName = obj.optString("dName", ""),
                    destAddress = obj.optString("dAddr", ""),
                    destLat = destLat,
                    destLon = destLon,
                    cachedAtMs = obj.optLong("ts", 0L),
                    totalDistanceMeters = obj.optInt("dist", 0).coerceAtLeast(1),
                    totalDurationSeconds = obj.optInt("dur", 0).coerceAtLeast(1),
                    routeSummary = obj.optString("sum", ""),
                    points = points,
                    steps = steps
                )
            )
        }
        return result
    }

    companion object {
        private const val CACHE_SCHEMA_VERSION = 1
        private const val ORIGIN_TIE_EPSILON_METERS = 0.5

        const val CACHE_FILE_NAME = "offline_return_route_cache_v1.json"
        const val CACHED_OFFLINE_PROVIDER_LABEL = "CACHED • OFFLINE"

        const val MAX_CACHED_ROUTES = 25
        const val MAX_CACHE_BYTES = 2 * 1024 * 1024 // 2 MB FIFO cap

        const val MAX_TARGETS_PER_ORIGIN = 5
        const val MIN_TARGET_DISTANCE_FROM_ORIGIN_METERS = 400.0
        const val TARGET_DEDUP_RADIUS_METERS = 250.0

        const val FRESH_PREFETCH_SKIP_WINDOW_MS = 6L * 60L * 60L * 1000L // 6 hours
        const val FRESH_PREFETCH_ORIGIN_RADIUS_METERS = 150.0

        const val PLAYBACK_MATCH_ORIGIN_RADIUS_METERS = 350.0
        const val PLAYBACK_MATCH_DEST_RADIUS_METERS = 250.0
        const val PLAYBACK_MAX_AGE_MS = 14L * 86_400_000L // 14 days

        const val LAST_TRIP_ORIGIN_DEST_ID = "return_last_trip_origin"
        const val LAST_TRIP_ORIGIN_DEST_NAME = "Last Trip Start"

        fun forContext(context: Context): OfflineReturnRouteCache {
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            return OfflineReturnRouteCache(file)
        }

        internal fun isValidCoordinate(lat: Double, lng: Double): Boolean =
            lat.isFinite() &&
                lng.isFinite() &&
                lat in -90.0..90.0 &&
                lng in -180.0..180.0 &&
                (lat != 0.0 || lng != 0.0)

        /**
         * Builds deduplicated return-route pre-fetch targets in strict priority order:
         * 1. [lastTripOrigin]
         * 2. `Home` favorite (honoring Entrance Pin when set)
         * 3. `Work` favorite (honoring Entrance Pin when set)
         * 4. Top 2–3 custom Favorites (honoring Entrance Pin when set)
         *
         * Skips any candidate `< 400 m` from [origin] or within `250 m` of an already-accepted
         * higher-priority target, capped at [maxTargets] (`5`).
         */
        fun buildReturnTargets(
            origin: LatLngPoint,
            lastTripOrigin: LatLngPoint?,
            favorites: List<FavoriteDestination>,
            maxTargets: Int = MAX_TARGETS_PER_ORIGIN,
            minOriginDistanceMeters: Double = MIN_TARGET_DISTANCE_FROM_ORIGIN_METERS,
            dedupRadiusMeters: Double = TARGET_DEDUP_RADIUS_METERS
        ): List<ReturnRouteTarget> {
            if (!isValidCoordinate(origin.lat, origin.lng) || maxTargets <= 0) {
                return emptyList()
            }
            val rawCandidates = mutableListOf<ReturnRouteTarget>()

            if (lastTripOrigin != null && isValidCoordinate(lastTripOrigin.lat, lastTripOrigin.lng)) {
                rawCandidates.add(
                    ReturnRouteTarget(
                        destId = LAST_TRIP_ORIGIN_DEST_ID,
                        destName = LAST_TRIP_ORIGIN_DEST_NAME,
                        destAddress = "",
                        destLat = lastTripOrigin.lat,
                        destLon = lastTripOrigin.lng,
                        priorityRank = 0
                    )
                )
            }

            fun FavoriteDestination.toTarget(rank: Int, fallbackName: String): ReturnRouteTarget {
                val routingDest = toRoutingDestination()
                val resolvedId = routingDest.placeId.ifBlank { id }
                val resolvedName = label.ifBlank { routingDest.name }.ifBlank { fallbackName }
                return ReturnRouteTarget(
                    destId = resolvedId,
                    destName = resolvedName,
                    destAddress = routingDest.address,
                    destLat = routingDest.lat,
                    destLon = routingDest.lng,
                    priorityRank = rank
                )
            }

            favorites.firstOrNull { it.slotType == FavoriteSlotType.HOME }?.let { homeFav ->
                rawCandidates.add(homeFav.toTarget(rank = 1, fallbackName = "Home"))
            }
            favorites.firstOrNull { it.slotType == FavoriteSlotType.WORK }?.let { workFav ->
                rawCandidates.add(workFav.toTarget(rank = 2, fallbackName = "Work"))
            }

            var customRank = 3
            for (fav in favorites) {
                if (fav.slotType != FavoriteSlotType.CUSTOM) continue
                rawCandidates.add(fav.toTarget(rank = customRank++, fallbackName = "Favorite"))
            }

            val accepted = mutableListOf<ReturnRouteTarget>()
            for (candidate in rawCandidates) {
                if (accepted.size >= maxTargets) break
                if (!isValidCoordinate(candidate.destLat, candidate.destLon)) continue
                val candPt = candidate.toLatLngPoint()
                val distFromOrigin = AheadFilter.haversineMeters(origin, candPt)
                if (!distFromOrigin.isFinite() || distFromOrigin < minOriginDistanceMeters) {
                    continue
                }
                val isDuplicateTarget = accepted.any { existing ->
                    val d = AheadFilter.haversineMeters(existing.toLatLngPoint(), candPt)
                    d.isFinite() && d <= dedupRadiusMeters
                }
                if (isDuplicateTarget) continue
                accepted.add(candidate)
            }
            return accepted
        }
    }
}
