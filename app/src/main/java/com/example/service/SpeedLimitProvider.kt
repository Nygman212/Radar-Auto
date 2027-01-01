package com.example.service

import android.location.Location
import android.os.SystemClock
import com.example.sabre.AheadFilter
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.SpeedLimitJumpDebouncer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt

data class ResolvedRoadLimit(
    val limitMph: Int?,
    val roadName: String? = null,
    val source: String = "NONE",
    val roadUseTags: List<String> = emptyList(),
    val city: String? = null,
    val state: String? = null,
    val streetNumber: String? = null,
    val formattedAddress: String? = null
)

/**
 * Queries real posted road speed limits and active street/highway names exclusively via the
 * TomTom Reverse Geocoding API (`returnSpeedLimit=true`). Throttled cleanly by distance and time
 * to conserve battery and API quota.
 */
class SpeedLimitProvider(
    private val client: OkHttpClient = SharedHttpClient.clientWithTimeouts(
        connectTimeoutSec = 5L,
        readTimeoutSec = 8L
    )
) {
    companion object {
        private const val MIN_DISTANCE_METERS = 120f
        private const val MIN_STATIONARY_MOVE_METERS = 25f
        private const val MIN_REFRESH_INTERVAL_MS = 12_000L
        private const val FAILURE_COOLDOWN_MS = 12_000L
        private const val SEARCH_RADIUS_METERS = 100
        private const val KPH_TO_MPH = 0.62137119
        const val HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH: Double = 45.0
        const val PARALLEL_LOCAL_MAX_REJECT_LIMIT_MPH: Int = 35
        const val SPATIAL_CACHE_MAX_ENTRIES: Int = 256
        const val SAME_ROAD_STALE_HOLD_MAX_AGE_MS: Long = 90_000L
        const val SAME_ROAD_STALE_HOLD_MAX_DISTANCE_METERS: Double = 1_207.0 // 0.75 mi
        private const val SPATIAL_BUCKET_LAT_DEG: Double = 0.0009 // ~100 m
        const val RESIDENTIAL_FALLBACK_MIN_INTERVAL_MS: Long = 6_000L
        const val RESIDENTIAL_FALLBACK_MIN_DISPLACEMENT_METERS: Float = 40.0f
        private const val RESIDENTIAL_FALLBACK_STREET_CHANGE_FLOOR_MS: Long = 1_500L
        /** Minimum moving speed (mph) at which adjacent/parallel reverse-geocode street rejection engages. */
        const val MOVING_PARALLEL_STREET_GUARD_MIN_SPEED_MPH: Double = 5.0
        /** Maximum heading delta (degrees) considered aligned with vehicle heading or straight continuation. */
        const val PARALLEL_STREET_HEADING_ALIGN_MAX_DEG: Double = 35.0
        /** Minimum heading delta (degrees) treated as a sharp turn allowing immediate street refresh. */
        const val PARALLEL_STREET_SHARP_TURN_MIN_DEG: Double = 45.0

        internal fun angularHeadingDeltaDeg(firstDeg: Double, secondDeg: Double): Double {
            val raw = kotlin.math.abs((((firstDeg - secondDeg) % 360.0) + 360.0) % 360.0)
            return if (raw > 180.0) 360.0 - raw else raw
        }

        /**
         * Pure-JVM regime-change unstick predicate shared across Free Drive and Active Navigation
         * transitions: returns `true` on `>= [minLimitJumpMph]` (`15 mph`) posted speed-limit
         * jumps, `>= [minTurnDeltaDeg]` (`45.0°`) vehicle heading turns, or highway-to-surface
         * exits at `<= [HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH]` (`45.0 mph`) onto a `<= 45 mph`
         * non-highway surface road.
         */
        fun isFreeDriveRegimeUnstickTriggered(
            previousLimitMph: Int?,
            candidateLimitMph: Int?,
            vehicleHeadingDeg: Double? = null,
            committedRoadHeadingDeg: Double? = null,
            previousRoadName: String? = null,
            candidateRoadName: String? = null,
            currentSpeedMph: Double = 0.0,
            minLimitJumpMph: Int = 15,
            minTurnDeltaDeg: Double = PARALLEL_STREET_SHARP_TURN_MIN_DEG
        ): Boolean {
            if (previousLimitMph != null &&
                candidateLimitMph != null &&
                previousLimitMph > 0 &&
                candidateLimitMph > 0 &&
                abs(candidateLimitMph - previousLimitMph) >= minLimitJumpMph
            ) {
                return true
            }
            if (vehicleHeadingDeg != null &&
                committedRoadHeadingDeg != null &&
                vehicleHeadingDeg.isFinite() &&
                committedRoadHeadingDeg.isFinite() &&
                angularHeadingDeltaDeg(vehicleHeadingDeg, committedRoadHeadingDeg) >= minTurnDeltaDeg
            ) {
                return true
            }
            if (currentSpeedMph.isFinite() &&
                currentSpeedMph <= HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                LocationDrivingModeClassifier.isExplicitHighwayMetadata(previousRoadName, emptyList()) &&
                !candidateRoadName.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(candidateRoadName) &&
                !LocationDrivingModeClassifier.isExplicitHighwayMetadata(candidateRoadName, emptyList()) &&
                candidateLimitMph != null &&
                candidateLimitMph in 1..45
            ) {
                return true
            }
            return false
        }

        /**
         * Pure-JVM regime-unstick gate shared across Free Drive and Active Navigation (without an
         * `!isActiveNavigation` gate): triggers immediate stale-street and straight-through
         * debounce hold clearing whenever no favorite/garage street lock is active and
         * [isFreeDriveRegimeUnstickTriggered] evaluates to `true`.
         */
        fun shouldClearStaleStreetHoldOnRegimeUnstick(
            isActiveNavigation: Boolean,
            hasLockedStreet: Boolean = false,
            previousLimitMph: Int?,
            candidateLimitMph: Int?,
            vehicleHeadingDeg: Double? = null,
            committedRoadHeadingDeg: Double? = null,
            previousRoadName: String? = null,
            candidateRoadName: String? = null,
            currentSpeedMph: Double = 0.0,
            minLimitJumpMph: Int = 15,
            minTurnDeltaDeg: Double = PARALLEL_STREET_SHARP_TURN_MIN_DEG
        ): Boolean {
            if (hasLockedStreet) return false
            return isFreeDriveRegimeUnstickTriggered(
                previousLimitMph = previousLimitMph,
                candidateLimitMph = candidateLimitMph,
                vehicleHeadingDeg = vehicleHeadingDeg,
                committedRoadHeadingDeg = committedRoadHeadingDeg,
                previousRoadName = previousRoadName,
                candidateRoadName = candidateRoadName,
                currentSpeedMph = currentSpeedMph,
                minLimitJumpMph = minLimitJumpMph,
                minTurnDeltaDeg = minTurnDeltaDeg
            )
        }

        /**
         * Pure-JVM helper for Build 111 (`110.11.21.1d-1`) moving-speed (`> 5.0 mph`) parallel /
         * cross-street candidate filtering (e.g., preventing a `Soundview Ave` -> `Scott Circle` jump).
         *
         * Returns `true` when [candidateRoadName] should be accepted, or `false` when it should be
         * rejected as an adjacent parallel or cross-street jump.
         */
        fun shouldAcceptMovingStreetCandidate(
            candidateRoadName: String?,
            currentCommittedRoadName: String?,
            currentSpeedMph: Double,
            vehicleHeadingDeg: Double? = null,
            committedRoadHeadingDeg: Double? = null,
            candidateRoadHeadingDeg: Double? = null,
            activeNavStepRoadName: String? = null,
            activeStepIndexAdvanced: Boolean = false,
            minGuardSpeedMph: Double = MOVING_PARALLEL_STREET_GUARD_MIN_SPEED_MPH,
            headingAlignMaxDeg: Double = PARALLEL_STREET_HEADING_ALIGN_MAX_DEG,
            sharpTurnMinDeg: Double = PARALLEL_STREET_SHARP_TURN_MIN_DEG,
            isOnActiveRouteCorridor: Boolean = false
        ): Boolean {
            val cleanCandidate = candidateRoadName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val committedIsPlaceholder = AddressDisplayFormatter.isUncommittedPlaceholderStreet(
                currentCommittedRoadName
            )
            val cleanActiveStep = activeNavStepRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            val validVehicleHeading = vehicleHeadingDeg?.takeIf { it.isFinite() }
            val validCommittedHeading = committedRoadHeadingDeg?.takeIf { it.isFinite() }
            if (isOnActiveRouteCorridor && !activeStepIndexAdvanced) {
                val corridorRefRoad = cleanActiveStep
                    ?: currentCommittedRoadName?.trim()?.takeIf {
                        it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
                    }
                if (corridorRefRoad != null &&
                    !AddressDisplayFormatter.doStreetNamesMatch(cleanCandidate, corridorRefRoad)
                ) {
                    val sharpTurnConfirmed = validVehicleHeading != null &&
                        validCommittedHeading != null &&
                        angularHeadingDeltaDeg(validVehicleHeading, validCommittedHeading) >= sharpTurnMinDeg
                    if (!sharpTurnConfirmed) {
                        return false
                    }
                }
            }
            if (!committedIsPlaceholder &&
                AddressDisplayFormatter.doStreetNamesMatch(cleanCandidate, currentCommittedRoadName)
            ) {
                return true
            }
            if (!currentSpeedMph.isFinite() || currentSpeedMph <= minGuardSpeedMph) {
                return true
            }
            if (activeStepIndexAdvanced) {
                return true
            }
            if (cleanActiveStep != null &&
                AddressDisplayFormatter.doStreetNamesMatch(cleanCandidate, cleanActiveStep)
            ) {
                return true
            }

            val validCandidateHeading = candidateRoadHeadingDeg?.takeIf { it.isFinite() }

            val candidateAlignedWithVehicle = if (validVehicleHeading != null && validCandidateHeading != null) {
                angularHeadingDeltaDeg(validVehicleHeading, validCandidateHeading) <= headingAlignMaxDeg
            } else {
                null
            }
            val sharpTurn = !committedIsPlaceholder &&
                validVehicleHeading != null &&
                validCommittedHeading != null &&
                angularHeadingDeltaDeg(validVehicleHeading, validCommittedHeading) >= sharpTurnMinDeg

            if (sharpTurn) {
                return candidateAlignedWithVehicle != false
            }
            if (candidateAlignedWithVehicle != null) {
                return candidateAlignedWithVehicle
            }
            if (cleanActiveStep != null) {
                return false
            }
            if (committedIsPlaceholder) {
                return true
            }
            if (validVehicleHeading != null && validCommittedHeading != null) {
                val straightDelta = angularHeadingDeltaDeg(validVehicleHeading, validCommittedHeading)
                if (straightDelta <= headingAlignMaxDeg) {
                    return false
                }
            }
            return true
        }
    }

    internal data class SpatialSpeedLimitKey(
        val normalizedRoadName: String,
        val latBucket: Int,
        val lonBucket: Int
    )

    internal data class CachedSpeedLimitEntry(
        val limitMph: Int,
        val normalizedRoadName: String,
        val rawRoadName: String?,
        val lat: Double,
        val lng: Double,
        val updatedAtMs: Long
    )

    private val cacheLock = Any()
    private val spatialLimitCache = object : LinkedHashMap<SpatialSpeedLimitKey, CachedSpeedLimitEntry>(
        SPATIAL_CACHE_MAX_ENTRIES + 1,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<SpatialSpeedLimitKey, CachedSpeedLimitEntry>?
        ): Boolean = size > SPATIAL_CACHE_MAX_ENTRIES
    }
    private var lastValidLimitEntry: CachedSpeedLimitEntry? = null
    private val jumpDebouncer = SpeedLimitJumpDebouncer()
    private val freeDriveGeocodeAnchorTracker = AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker()

    private var lastQueryLocation: Location? = null
    private var lastQueryTimeMs: Long = 0L
    private var lastFailureTimeMs: Long = 0L
    private var lastResidentialFallbackLocation: Location? = null
    private var lastResidentialFallbackTimeMs: Long = 0L
    private var lastResolvedLimitMph: Int? = null
    private var lastResolvedRoadName: String? = null
    private var lastResolvedRoadUseTags: List<String> = emptyList()
    private var lastResolvedCity: String? = null
    private var lastResolvedState: String? = null
    private var lastResolvedStreetNumber: String? = null
    private var lastResolvedFormattedAddress: String? = null
    private var lastConfirmedHighwayLimitMph: Int? = null
    private var lastConfirmedHighwayRoadName: String? = null
    private var lastConfirmedHighwayRoadUseTags: List<String> = emptyList()
    private var lastCommittedRoadHeadingDeg: Double? = null
    private var lastObservedActiveStepIndex: Int? = null
    private var consecutiveEmptyCount: Int = 0

    internal fun buildSpatialKeyFromNormalized(
        normalizedRoadKey: String,
        lat: Double,
        lng: Double
    ): SpatialSpeedLimitKey? {
        val cleanKey = normalizedRoadKey.trim().lowercase(Locale.US)
        if (cleanKey.isEmpty() || !lat.isFinite() || !lng.isFinite()) return null
        val latBucket = floor(lat / SPATIAL_BUCKET_LAT_DEG).toInt()
        val lonStep = SPATIAL_BUCKET_LAT_DEG / cos(Math.toRadians(lat)).coerceAtLeast(0.2)
        val lonBucket = floor(lng / lonStep).toInt()
        return SpatialSpeedLimitKey(cleanKey, latBucket, lonBucket)
    }

    internal fun recordCachedLimit(
        limitMph: Int,
        roadName: String?,
        lat: Double,
        lng: Double,
        nowMs: Long
    ) {
        if (!lat.isFinite() || !lng.isFinite()) return
        val normalizedKey = AddressDisplayFormatter.primaryRoadKeyForSpeedLimit(roadName)
        val entry = CachedSpeedLimitEntry(
            limitMph = limitMph,
            normalizedRoadName = normalizedKey,
            rawRoadName = roadName,
            lat = lat,
            lng = lng,
            updatedAtMs = nowMs
        )
        synchronized(cacheLock) {
            lastValidLimitEntry = entry
            val spatialKey = buildSpatialKeyFromNormalized(normalizedKey, lat, lng)
            if (spatialKey != null) {
                spatialLimitCache[spatialKey] = entry
            }
        }
    }

    internal fun lookupRetainedLimitForRoad(
        location: Location,
        candidateRoadName: String?,
        nowMs: Long
    ): Pair<Int, String>? {
        val candidateKey = AddressDisplayFormatter.primaryRoadKeyForSpeedLimit(candidateRoadName)
        synchronized(cacheLock) {
            val effectiveKey = candidateKey.ifEmpty { lastValidLimitEntry?.normalizedRoadName.orEmpty() }
            if (effectiveKey.isNotEmpty()) {
                val spatialKey = buildSpatialKeyFromNormalized(
                    normalizedRoadKey = effectiveKey,
                    lat = location.latitude,
                    lng = location.longitude
                )
                val spatialEntry = spatialKey?.let { spatialLimitCache[it] }
                if (spatialEntry != null) {
                    val ageMs = (nowMs - spatialEntry.updatedAtMs).coerceAtLeast(0L)
                    val distMeters = AheadFilter.haversineMeters(
                        LatLngPoint(spatialEntry.lat, spatialEntry.lng),
                        LatLngPoint(location.latitude, location.longitude)
                    )
                    if (ageMs <= SAME_ROAD_STALE_HOLD_MAX_AGE_MS &&
                        distMeters <= SAME_ROAD_STALE_HOLD_MAX_DISTANCE_METERS
                    ) {
                        return spatialEntry.limitMph to "SPATIAL_CACHE"
                    }
                }
            }

            val lastEntry = lastValidLimitEntry ?: return null
            val sameRoad = candidateKey.isEmpty() ||
                lastEntry.normalizedRoadName.isEmpty() ||
                candidateKey == lastEntry.normalizedRoadName
            if (!sameRoad) return null
            val ageMs = (nowMs - lastEntry.updatedAtMs).coerceAtLeast(0L)
            if (ageMs > SAME_ROAD_STALE_HOLD_MAX_AGE_MS) return null
            val distMeters = AheadFilter.haversineMeters(
                LatLngPoint(lastEntry.lat, lastEntry.lng),
                LatLngPoint(location.latitude, location.longitude)
            )
            if (distMeters > SAME_ROAD_STALE_HOLD_MAX_DISTANCE_METERS) return null
            return lastEntry.limitMph to "HELD_SAME_ROAD"
        }
    }

    internal fun applyLimitDebounceAndCache(
        candidate: ResolvedRoadLimit,
        location: Location,
        nowMs: Long
    ): ResolvedRoadLimit {
        val effectiveRoadName = candidate.roadName ?: lastResolvedRoadName
        val roadKey = AddressDisplayFormatter.primaryRoadKeyForSpeedLimit(effectiveRoadName)
        val isRejectedParallel = candidate.source == "REJECTED_PARALLEL_STREET"
        if (candidate.limitMph != null) {
            val debounced = synchronized(cacheLock) {
                jumpDebouncer.evaluate(
                    candidateLimitMph = candidate.limitMph,
                    normalizedRoadKey = roadKey,
                    nowMs = nowMs
                )
            }
            if (debounced.wasDebounced) {
                val heldLimit = debounced.effectiveLimitMph ?: lastResolvedLimitMph
                if (heldLimit != null) {
                    lastResolvedLimitMph = heldLimit
                }
                return candidate.copy(
                    limitMph = heldLimit,
                    source = if (isRejectedParallel) "REJECTED_PARALLEL_STREET" else "DEBOUNCED_HELD"
                )
            }
            val confirmedLimit = debounced.effectiveLimitMph ?: candidate.limitMph
            consecutiveEmptyCount = 0
            lastResolvedLimitMph = confirmedLimit
            recordCachedLimit(
                limitMph = confirmedLimit,
                roadName = effectiveRoadName,
                lat = location.latitude,
                lng = location.longitude,
                nowMs = nowMs
            )
            return candidate.copy(limitMph = confirmedLimit)
        }

        consecutiveEmptyCount++
        val retained = lookupRetainedLimitForRoad(
            location = location,
            candidateRoadName = candidate.roadName,
            nowMs = nowMs
        )
        if (retained != null) {
            lastResolvedLimitMph = retained.first
            return candidate.copy(
                limitMph = retained.first,
                source = if (isRejectedParallel) "REJECTED_PARALLEL_STREET" else retained.second
            )
        }
        return if (consecutiveEmptyCount < 2 && lastResolvedLimitMph != null) {
            candidate.copy(
                limitMph = lastResolvedLimitMph,
                source = if (isRejectedParallel) "REJECTED_PARALLEL_STREET" else "HELD"
            )
        } else {
            lastResolvedLimitMph = null
            candidate
        }
    }

    internal fun spatialCacheSizeForTest(): Int = synchronized(cacheLock) { spatialLimitCache.size }

    internal fun currentGeocodeOriginAnchor(): AddressDisplayFormatter.AnchoredFreeDriveReverseGeocode? =
        freeDriveGeocodeAnchorTracker.currentAnchor()

    internal fun resetJumpDebouncer() {
        synchronized(cacheLock) {
            jumpDebouncer.reset()
        }
    }

    fun resetQueryThrottleOnStreetUnlock() {
        lastQueryLocation = null
        lastQueryTimeMs = 0L
        lastResidentialFallbackLocation = null
        lastResidentialFallbackTimeMs = 0L
        lastCommittedRoadHeadingDeg = null
        lastObservedActiveStepIndex = null
        lastConfirmedHighwayLimitMph = null
        lastConfirmedHighwayRoadName = null
        lastConfirmedHighwayRoadUseTags = emptyList()
        freeDriveGeocodeAnchorTracker.reset()
    }

    private fun evaluateAndInvalidateFreeDriveGeocodeOriginIfNeeded(
        location: Location,
        effectiveSpeedMph: Double,
        isActiveNavigation: Boolean
    ): AddressDisplayFormatter.FreeDriveGeocodeEvaluation {
        val evaluation = freeDriveGeocodeAnchorTracker.evaluate(
            currentLat = location.latitude,
            currentLon = location.longitude,
            speedMph = effectiveSpeedMph,
            isActiveNavigation = isActiveNavigation
        )
        if (!isActiveNavigation && evaluation.isInvalidated) {
            lastResolvedStreetNumber = null
            lastResolvedRoadName = lastResolvedRoadName?.let { prev ->
                AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = prev,
                    speedMph = AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH + 1.0,
                    isActiveNavigation = false
                ).ifBlank { prev }
            }
            lastResolvedFormattedAddress = evaluation.fallbackStreetWithoutHouseNumber
                ?: lastResolvedRoadName
        }
        return evaluation
    }

    fun shouldQuery(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        minRefreshIntervalMs: Long = MIN_REFRESH_INTERVAL_MS,
        currentSpeedMphOverride: Double? = null
    ): Boolean {
        if (minRefreshIntervalMs <= 0L) return false
        if (lastFailureTimeMs > 0L && (nowMs - lastFailureTimeMs) < FAILURE_COOLDOWN_MS) {
            return false
        }
        val prevLoc = lastQueryLocation ?: return true
        val navActive = RadarAppState.activeNavigationState.value.isActive
        val locSpeedMph = currentSpeedMphOverride ?: if (location.hasSpeed() && location.speed.isFinite()) {
            maxOf(location.speed.toDouble() * 2.23693629, RadarAppState.currentSpeedMph.value)
        } else {
            RadarAppState.currentSpeedMph.value
        }
        val anchorEval = evaluateAndInvalidateFreeDriveGeocodeOriginIfNeeded(
            location = location,
            effectiveSpeedMph = locSpeedMph,
            isActiveNavigation = navActive
        )
        if (!navActive && anchorEval.shouldForceFreshLookupOnStop) {
            return true
        }
        val elapsed = nowMs - lastQueryTimeMs
        val movedMeters = prevLoc.distanceTo(location)
        if (movedMeters >= MIN_DISTANCE_METERS) return true
        if (elapsed < minRefreshIntervalMs) return false
        return movedMeters >= MIN_STATIONARY_MOVE_METERS || lastResolvedLimitMph == null
    }

    private fun resolveActiveNavExpectedRouteRoad(
        navState: com.example.state.ActiveNavigationState,
        explicitExpectedRouteRoadName: String?,
        activeNavStepRoadName: String?,
        headingDeg: Double?
    ): String? {
        explicitExpectedRouteRoadName?.trim()
            ?.takeIf { it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            ?.let { return it }
        activeNavStepRoadName?.trim()
            ?.takeIf { it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            ?.let { return it }
        if (!navState.isActive) return null
        val enteredLegRoad = if (navState.steps.isNotEmpty() && navState.activeStepIndex >= 0) {
            NavigatorHolder.resolveEnteredRouteLegRoadName(
                steps = navState.steps,
                activeStepIndex = navState.activeStepIndex,
                outgoingBearingDeg = headingDeg
            )?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
        } else {
            null
        }
        if (enteredLegRoad != null) return enteredLegRoad
        val rawNavCurrent = navState.currentRoad.trim()
            .takeIf { it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            ?: return null
        val currentPublished = RadarAppState.currentRoadName.value?.trim()
            ?.takeIf { it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
        val isUnenteredUpcomingStepFallback = navState.steps.isNotEmpty() &&
            currentPublished == null &&
            navState.activeStep?.roadName?.let { stepRoad ->
                AddressDisplayFormatter.doStreetNamesMatch(rawNavCurrent, stepRoad)
            } == true
        return if (isUnenteredUpcomingStepFallback) null else rawNavCurrent
    }

    private fun resolveActiveNavDistanceToDestinationMeters(
        location: Location,
        navState: com.example.state.ActiveNavigationState
    ): Double? {
        if (!navState.isActive) return null
        val routeRemaining = navState.destinationRemainingMeters
            .takeIf { it > 0 }
            ?.toDouble()
        if (routeRemaining != null) return routeRemaining
        return navState.destination?.let { dest ->
            if (location.latitude.isFinite() && location.longitude.isFinite() &&
                dest.lat.isFinite() && dest.lng.isFinite()
            ) {
                AheadFilter.haversineMeters(
                    LatLngPoint(location.latitude, location.longitude),
                    LatLngPoint(dest.lat, dest.lng)
                ).takeIf { it.isFinite() }
            } else {
                null
            }
        }
    }

    suspend fun maybeFetchSpeedLimitMph(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        apiKeyOverride: String? = null
    ): Result<Int?> = maybeFetchRoadLimit(location, nowMs, apiKeyOverride).map { it.limitMph }

    suspend fun maybeFetchRoadLimit(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        apiKeyOverride: String? = null,
        minRefreshIntervalMs: Long = MIN_REFRESH_INTERVAL_MS,
        currentSpeedMphOverride: Double? = null,
        committedRoadHeadingDeg: Double? = null,
        activeNavStepRoadName: String? = null,
        activeStepIndexAdvanced: Boolean = false,
        expectedRouteRoadName: String? = null
    ): Result<ResolvedRoadLimit> = withContext(Dispatchers.IO) {
        if (!shouldQuery(location, nowMs, minRefreshIntervalMs, currentSpeedMphOverride)) {
            val cachedLimit = lastResolvedLimitMph
                ?: lookupRetainedLimitForRoad(location, lastResolvedRoadName, nowMs)?.first
            return@withContext Result.success(
                ResolvedRoadLimit(
                    limitMph = cachedLimit,
                    roadName = lastResolvedRoadName,
                    source = "CACHE",
                    roadUseTags = lastResolvedRoadUseTags,
                    city = lastResolvedCity,
                    state = lastResolvedState,
                    streetNumber = lastResolvedStreetNumber,
                    formattedAddress = lastResolvedFormattedAddress
                )
            )
        }

        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey())
        if (apiKey == null) {
            RadarAppState.recordTomTomApiResult(missingKey = true, endpoint = "SpeedLimit")
            return@withContext Result.success(ResolvedRoadLimit(null, null, "NO_TOMTOM_KEY"))
        }
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(nowMs)) {
            return@withContext Result.success(
                ResolvedRoadLimit(
                    limitMph = lastResolvedLimitMph,
                    roadName = lastResolvedRoadName,
                    source = "AUTH_COOLDOWN",
                    roadUseTags = lastResolvedRoadUseTags,
                    city = lastResolvedCity,
                    state = lastResolvedState,
                    streetNumber = lastResolvedStreetNumber,
                    formattedAddress = lastResolvedFormattedAddress
                )
            )
        }

        val effectiveSpeedMph = currentSpeedMphOverride ?: run {
            val locMph = if (location.hasSpeed()) location.speed * 2.23693629 else 0.0
            maxOf(locMph, RadarAppState.currentSpeedMph.value)
        }
        val isHighwayContext = effectiveSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH ||
            RadarAppState.drivingEnvironmentMode.value == DrivingEnvironmentMode.HIGHWAY

        val headingDeg = location.takeIf { it.hasBearing() && it.bearing.isFinite() }?.bearing?.toDouble()
        val url = buildReverseGeocodeUrl(location.latitude, location.longitude, apiKey, headingDeg)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val startMs = SystemClock.elapsedRealtime()
        var recordedHttpStatus = false
        val attempt = runCatching {
            client.newCall(request).execute().use { response ->
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                recordedHttpStatus = true
                if (apiKeyOverride == null && (response.code == 401 || response.code == 403)) {
                    MapsConfig.recordUnauthorizedResponse(nowMs)
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = response.code,
                    latencyMs = elapsedMs,
                    endpoint = "SpeedLimit"
                )
                if (!response.isSuccessful) {
                    error("TomTom Reverse Geocode HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val navState = RadarAppState.activeNavigationState.value
                val enteredLegForActiveNav = if (navState.isActive &&
                    navState.steps.isNotEmpty() &&
                    navState.activeStepIndex >= 0
                ) {
                    NavigatorHolder.resolveEnteredRouteLegRoadName(
                        steps = navState.steps,
                        activeStepIndex = navState.activeStepIndex,
                        outgoingBearingDeg = headingDeg
                    )?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
                } else {
                    null
                }
                val resolvedExpectedRouteRoad = resolveActiveNavExpectedRouteRoad(
                    navState = navState,
                    explicitExpectedRouteRoadName = expectedRouteRoadName,
                    activeNavStepRoadName = activeNavStepRoadName,
                    headingDeg = headingDeg
                )
                val currentStepIdx = if (navState.isActive && navState.activeStepIndex >= 0) {
                    navState.activeStepIndex
                } else {
                    null
                }
                val publishedCommittedRoad = RadarAppState.currentRoadName.value
                    ?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
                val suppressCachedRoadAfterMidDriveClear = navState.isActive &&
                    NavigatorHolder.isMidDriveRerouteActive() &&
                    publishedCommittedRoad == null &&
                    enteredLegForActiveNav == null
                val resolvedCommittedRoad = publishedCommittedRoad
                    ?: (if (suppressCachedRoadAfterMidDriveClear) null else lastResolvedRoadName)
                    ?: RadarAppState.currentRoadName.value?.takeIf { it.isNotBlank() }
                val priorCommittedHeading = committedRoadHeadingDeg ?: lastCommittedRoadHeadingDeg
                val priorLimitMph = lastResolvedLimitMph ?: RadarAppState.speedLimitMph.value
                val onActiveCorridor = navState.isActive &&
                    NavigatorHolder.isLocationOnActiveRouteCorridor(location)
                val navDistToDestMeters = resolveActiveNavDistanceToDestinationMeters(location, navState)
                freeDriveGeocodeAnchorTracker.consumePendingStopLookup()
                val rawResolved = parseTomTomReverseGeocodeJsonInternal(
                    rawJson = body,
                    currentSpeedMph = effectiveSpeedMph,
                    isHighwayContext = isHighwayContext,
                    currentCommittedRoadName = resolvedCommittedRoad,
                    expectedRouteRoadName = resolvedExpectedRouteRoad,
                    vehicleHeadingDeg = headingDeg,
                    committedRoadHeadingDeg = priorCommittedHeading,
                    previousLimitMph = priorLimitMph,
                    isActiveNavigation = navState.isActive,
                    isOnActiveRouteCorridor = onActiveCorridor,
                    distanceToDestinationMeters = navDistToDestMeters
                )
                val unstickFromHighwayHold = shouldClearStaleStreetHoldOnRegimeUnstick(
                    isActiveNavigation = navState.isActive,
                    hasLockedStreet = false,
                    previousLimitMph = priorLimitMph ?: lastConfirmedHighwayLimitMph,
                    candidateLimitMph = rawResolved.limitMph,
                    vehicleHeadingDeg = headingDeg,
                    committedRoadHeadingDeg = priorCommittedHeading,
                    previousRoadName = resolvedCommittedRoad ?: resolvedExpectedRouteRoad ?: lastConfirmedHighwayRoadName,
                    candidateRoadName = rawResolved.roadName,
                    currentSpeedMph = effectiveSpeedMph
                )
                if (unstickFromHighwayHold &&
                    effectiveSpeedMph.isFinite() &&
                    effectiveSpeedMph <= HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                    !LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                        rawResolved.roadName,
                        rawResolved.roadUseTags
                    )
                ) {
                    lastConfirmedHighwayLimitMph = null
                    lastConfirmedHighwayRoadName = null
                    lastConfirmedHighwayRoadUseTags = emptyList()
                }
                val resolved = applyHighwayParallelRoadGuard(
                    candidate = rawResolved,
                    currentSpeedMph = effectiveSpeedMph
                )
                lastQueryLocation = Location(location)
                lastQueryTimeMs = nowMs
                lastFailureTimeMs = 0L

                val isWithinFinalArrival = navState.isActive &&
                    navDistToDestMeters != null &&
                    navDistToDestMeters <= AddressDisplayFormatter.FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS
                if (resolved.source != "REJECTED_PARALLEL_STREET") {
                    if (resolved.roadName != null) {
                        lastResolvedRoadName = resolved.roadName
                        lastResolvedStreetNumber = if (navState.isActive && !isWithinFinalArrival) {
                            null
                        } else {
                            resolved.streetNumber
                        }
                        if (headingDeg != null) {
                            lastCommittedRoadHeadingDeg = headingDeg
                        }
                    } else if (resolved.streetNumber != null && (!navState.isActive || isWithinFinalArrival)) {
                        lastResolvedStreetNumber = resolved.streetNumber
                    }
                    if (resolved.formattedAddress != null) {
                        lastResolvedFormattedAddress = resolved.formattedAddress
                    } else if (resolved.roadName != null) {
                        lastResolvedFormattedAddress = resolved.roadName
                    }
                    val anchorAddress = resolved.formattedAddress ?: resolved.roadName
                    if (!anchorAddress.isNullOrBlank()) {
                        freeDriveGeocodeAnchorTracker.recordAnchor(
                            address = anchorAddress,
                            originLat = location.latitude,
                            originLon = location.longitude,
                            nowMs = nowMs
                        )
                    } else {
                        freeDriveGeocodeAnchorTracker.reset()
                    }
                    if (resolved.city != null) {
                        lastResolvedCity = resolved.city
                    }
                    if (resolved.state != null) {
                        lastResolvedState = resolved.state
                    }
                }
                if (resolved.roadUseTags.isNotEmpty()) {
                    lastResolvedRoadUseTags = resolved.roadUseTags
                }
                lastObservedActiveStepIndex = if (navState.isActive) currentStepIdx else null

                applyLimitDebounceAndCache(
                    candidate = resolved,
                    location = location,
                    nowMs = nowMs
                )
            }
        }
        if (attempt.isFailure) {
            lastFailureTimeMs = nowMs
            if (!recordedHttpStatus) {
                RadarAppState.recordTomTomApiResult(
                    latencyMs = SystemClock.elapsedRealtime() - startMs,
                    networkError = true,
                    endpoint = "SpeedLimit"
                )
            }
            val retained = lookupRetainedLimitForRoad(
                location = location,
                candidateRoadName = lastResolvedRoadName,
                nowMs = nowMs
            )
            if (retained != null) {
                lastResolvedLimitMph = retained.first
                return@withContext Result.success(
                    ResolvedRoadLimit(
                        limitMph = retained.first,
                        roadName = lastResolvedRoadName,
                        source = retained.second,
                        roadUseTags = lastResolvedRoadUseTags,
                        city = lastResolvedCity,
                        state = lastResolvedState,
                        streetNumber = lastResolvedStreetNumber,
                        formattedAddress = lastResolvedFormattedAddress
                    )
                )
            }
        }
        attempt
    }

    /**
     * Throttled residential reverse-geocode fallback reusing this provider's existing OkHttp
     * client and [buildReverseGeocodeUrl] path when Android Geocoder omits `subThoroughfare`
     * on local streets (`speed < 35 mph`).
     */
    suspend fun fetchResidentialAddressFallback(
        location: Location,
        currentSpeedMph: Double,
        nowMs: Long = System.currentTimeMillis(),
        forceOnStreetChange: Boolean = false,
        apiKeyOverride: String? = null,
        committedRoadHeadingDeg: Double? = null,
        activeNavStepRoadName: String? = null,
        activeStepIndexAdvanced: Boolean = false,
        expectedRouteRoadName: String? = null
    ): ResolvedRoadLimit? = withContext(Dispatchers.IO) {
        if (lastFailureTimeMs > 0L && (nowMs - lastFailureTimeMs) < FAILURE_COOLDOWN_MS) {
            return@withContext null
        }
        val navActiveAtStart = RadarAppState.activeNavigationState.value.isActive
        val anchorEvalForFallback = evaluateAndInvalidateFreeDriveGeocodeOriginIfNeeded(
            location = location,
            effectiveSpeedMph = currentSpeedMph,
            isActiveNavigation = navActiveAtStart
        )
        val forceFreshStopLookup = !navActiveAtStart && anchorEvalForFallback.shouldForceFreshLookupOnStop
        val prevLoc = lastResidentialFallbackLocation
        val elapsedMs = if (lastResidentialFallbackTimeMs > 0L) {
            (nowMs - lastResidentialFallbackTimeMs).coerceAtLeast(0L)
        } else {
            Long.MAX_VALUE
        }
        val movedMeters = prevLoc?.distanceTo(location) ?: Float.MAX_VALUE
        if (!forceFreshStopLookup) {
            if (forceOnStreetChange) {
                if (elapsedMs < RESIDENTIAL_FALLBACK_STREET_CHANGE_FLOOR_MS) {
                    return@withContext null
                }
            } else if (prevLoc != null &&
                elapsedMs < RESIDENTIAL_FALLBACK_MIN_INTERVAL_MS &&
                movedMeters < RESIDENTIAL_FALLBACK_MIN_DISPLACEMENT_METERS
            ) {
                return@withContext null
            }
        }

        val apiKey = MapsConfig.sanitizeApiKey(apiKeyOverride ?: MapsConfig.tomTomApiKey())
            ?: return@withContext null
        if (apiKeyOverride == null && MapsConfig.isInUnauthorizedCooldown(nowMs)) {
            return@withContext null
        }

        val headingDeg = location.takeIf { it.hasBearing() && it.bearing.isFinite() }?.bearing?.toDouble()
        val url = buildReverseGeocodeUrl(location.latitude, location.longitude, apiKey, headingDeg)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", MapsConfig.USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val startMs = SystemClock.elapsedRealtime()
        var recordedHttpStatus = false
        val fetched = runCatching {
            client.newCall(request).execute().use { response ->
                val elapsed = SystemClock.elapsedRealtime() - startMs
                recordedHttpStatus = true
                if (apiKeyOverride == null && (response.code == 401 || response.code == 403)) {
                    MapsConfig.recordUnauthorizedResponse(nowMs)
                }
                RadarAppState.recordTomTomApiResult(
                    httpCode = response.code,
                    latencyMs = elapsed,
                    endpoint = "ResidentialGeocode"
                )
                if (!response.isSuccessful) {
                    return@use null
                }
                val body = response.body?.string().orEmpty()
                val navState = RadarAppState.activeNavigationState.value
                val enteredLegForFallback = if (navState.isActive &&
                    navState.steps.isNotEmpty() &&
                    navState.activeStepIndex >= 0
                ) {
                    NavigatorHolder.resolveEnteredRouteLegRoadName(
                        steps = navState.steps,
                        activeStepIndex = navState.activeStepIndex,
                        outgoingBearingDeg = headingDeg
                    )?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
                } else {
                    null
                }
                val resolvedExpectedRouteRoad = resolveActiveNavExpectedRouteRoad(
                    navState = navState,
                    explicitExpectedRouteRoadName = expectedRouteRoadName,
                    activeNavStepRoadName = activeNavStepRoadName,
                    headingDeg = headingDeg
                )
                val resolvedCommittedRoad = if (forceOnStreetChange) {
                    null
                } else {
                    val publishedCommitted = RadarAppState.currentRoadName.value
                        ?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
                    val suppressCachedAfterClear = navState.isActive &&
                        NavigatorHolder.isMidDriveRerouteActive() &&
                        publishedCommitted == null &&
                        enteredLegForFallback == null
                    publishedCommitted
                        ?: (if (suppressCachedAfterClear) null else lastResolvedRoadName)
                        ?: RadarAppState.currentRoadName.value?.takeIf { it.isNotBlank() }
                }
                val onActiveCorridor = navState.isActive &&
                    NavigatorHolder.isLocationOnActiveRouteCorridor(location)
                val navDistToDestMeters = resolveActiveNavDistanceToDestinationMeters(location, navState)
                freeDriveGeocodeAnchorTracker.consumePendingStopLookup()
                val parsed = parseTomTomReverseGeocodeJsonInternal(
                    rawJson = body,
                    currentSpeedMph = currentSpeedMph,
                    isHighwayContext = false,
                    currentCommittedRoadName = resolvedCommittedRoad,
                    expectedRouteRoadName = resolvedExpectedRouteRoad,
                    vehicleHeadingDeg = headingDeg,
                    committedRoadHeadingDeg = committedRoadHeadingDeg ?: lastCommittedRoadHeadingDeg,
                    previousLimitMph = lastResolvedLimitMph ?: RadarAppState.speedLimitMph.value,
                    isActiveNavigation = navState.isActive,
                    isOnActiveRouteCorridor = onActiveCorridor,
                    distanceToDestinationMeters = navDistToDestMeters
                )
                lastResidentialFallbackLocation = Location(location)
                lastResidentialFallbackTimeMs = nowMs
                if (parsed.source != "REJECTED_PARALLEL_STREET") {
                    val anchorAddress = parsed.formattedAddress ?: parsed.roadName
                    if (!anchorAddress.isNullOrBlank()) {
                        freeDriveGeocodeAnchorTracker.recordAnchor(
                            address = anchorAddress,
                            originLat = location.latitude,
                            originLon = location.longitude,
                            nowMs = nowMs
                        )
                    } else {
                        freeDriveGeocodeAnchorTracker.reset()
                    }
                }
                if (parsed.limitMph != null) {
                    recordCachedLimit(
                        limitMph = parsed.limitMph,
                        roadName = parsed.roadName,
                        lat = location.latitude,
                        lng = location.longitude,
                        nowMs = nowMs
                    )
                }
                parsed
            }
        }.onFailure {
            lastFailureTimeMs = nowMs
            if (!recordedHttpStatus) {
                RadarAppState.recordTomTomApiResult(
                    latencyMs = SystemClock.elapsedRealtime() - startMs,
                    networkError = true,
                    endpoint = "ResidentialGeocode"
                )
            }
        }.getOrNull()

        fetched
    }

    /**
     * Prevents highway-speed (`> 45 mph`) reverse-geocoding regressions where TomTom snaps onto
     * a parallel local service road (e.g. Riverside Dr `25 mph` alongside Henry Hudson Pkwy `50 mph`).
     * Requires explicit highway metadata (`limitMph == null || limitMph >= 40`) OR a `>= 55 mph`
     * highway speed limit before latching confirmed highway state so ordinary `45 mph` urban
     * arterials (e.g. `"100 E Linton Blvd"`) cannot latch as a highway corridor.
     */
    internal fun applyHighwayParallelRoadGuard(
        candidate: ResolvedRoadLimit,
        currentSpeedMph: Double
    ): ResolvedRoadLimit {
        val isCandidateHighwayRoad = LocationDrivingModeClassifier.isExplicitHighwayMetadata(
            roadName = candidate.roadName,
            roadUseTags = candidate.roadUseTags
        )
        val isCandidateHighwayLimit = (candidate.limitMph != null && candidate.limitMph >= 55) ||
            (isCandidateHighwayRoad && candidate.limitMph != null && candidate.limitMph >= 40)

        if (isCandidateHighwayLimit) {
            lastConfirmedHighwayLimitMph = candidate.limitMph
            if (!candidate.roadName.isNullOrBlank()) {
                val sanitizedHighwayRoad = AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = candidate.roadName,
                    speedMph = 55.0
                )
                if (sanitizedHighwayRoad.isNotBlank()) {
                    lastConfirmedHighwayRoadName = sanitizedHighwayRoad
                }
            }
            if (candidate.roadUseTags.isNotEmpty()) {
                lastConfirmedHighwayRoadUseTags = candidate.roadUseTags
            }
            return candidate
        }

        if (isCandidateHighwayRoad && (candidate.limitMph == null || candidate.limitMph >= 40)) {
            if (!candidate.roadName.isNullOrBlank()) {
                val sanitizedHighwayRoad = AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = candidate.roadName,
                    speedMph = 55.0
                )
                if (sanitizedHighwayRoad.isNotBlank()) {
                    lastConfirmedHighwayRoadName = sanitizedHighwayRoad
                }
            }
            if (candidate.roadUseTags.isNotEmpty()) {
                lastConfirmedHighwayRoadUseTags = candidate.roadUseTags
            }
            if (candidate.limitMph == null &&
                currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                lastConfirmedHighwayLimitMph != null
            ) {
                return candidate.copy(
                    limitMph = lastConfirmedHighwayLimitMph,
                    source = "HELD_HIGHWAY_GUARD"
                )
            }
            return candidate
        }

        if (isCandidateHighwayRoad) {
            return candidate
        }

        val isTravelingAtHighwaySpeed = currentSpeedMph.isFinite() &&
            currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH
        if (!isTravelingAtHighwaySpeed) {
            return candidate
        }

        val isCandidateLocalLowSpeed = (candidate.limitMph != null && candidate.limitMph <= PARALLEL_LOCAL_MAX_REJECT_LIMIT_MPH) ||
            ((candidate.limitMph == null || candidate.limitMph <= PARALLEL_LOCAL_MAX_REJECT_LIMIT_MPH) &&
                LocationDrivingModeClassifier.isExplicitCityMetadata(candidate.roadName, candidate.roadUseTags))

        if (isCandidateLocalLowSpeed) {
            val heldHighwayLimit = lastConfirmedHighwayLimitMph
                ?: lastResolvedLimitMph?.takeIf { it >= 55 }
            val heldHighwayRoad = lastConfirmedHighwayRoadName ?: candidate.roadName
            val heldHighwayTags = lastConfirmedHighwayRoadUseTags.ifEmpty { emptyList() }
            if (heldHighwayLimit != null) {
                return candidate.copy(
                    limitMph = heldHighwayLimit,
                    roadName = heldHighwayRoad,
                    roadUseTags = heldHighwayTags,
                    source = "HELD_HIGHWAY_GUARD"
                )
            }
        }

        return candidate
    }

    internal fun buildReverseGeocodeUrl(
        lat: Double,
        lng: Double,
        apiKey: String,
        headingDeg: Double? = null
    ): String {
        val baseUrl = String.format(
            Locale.US,
            "%s/reverseGeocode/%.6f,%.6f.json?key=%s&returnSpeedLimit=true&returnRoadUse=true&radius=%d",
            MapsConfig.TOMTOM_SEARCH_BASE_URL,
            lat,
            lng,
            apiKey,
            SEARCH_RADIUS_METERS
        )
        return if (headingDeg != null && headingDeg.isFinite()) {
            val normalizedHeading = (((headingDeg % 360.0) + 360.0) % 360.0).roundToInt() % 360
            "$baseUrl&heading=$normalizedHeading"
        } else {
            baseUrl
        }
    }

    private data class ParsedReverseGeocodeCandidate(
        val resolved: ResolvedRoadLimit,
        val roadHeadingDeg: Double? = null
    )

    private fun extractOptionalCandidateHeadingDeg(item: JSONObject, addr: JSONObject): Double? {
        val keys = arrayOf("heading", "roadHeading", "bearing")
        for (key in keys) {
            if (item.has(key) && !item.isNull(key)) {
                val value = item.optDouble(key, Double.NaN)
                if (value.isFinite()) return value
            }
        }
        for (key in keys) {
            if (addr.has(key) && !addr.isNull(key)) {
                val value = addr.optDouble(key, Double.NaN)
                if (value.isFinite()) return value
            }
        }
        return null
    }

    internal fun parseTomTomReverseGeocodeJson(
        rawJson: String,
        currentSpeedMph: Double = 0.0,
        isHighwayContext: Boolean = false,
        currentCommittedRoadName: String? = null,
        expectedRouteRoadName: String? = null,
        vehicleHeadingDeg: Double? = null,
        committedRoadHeadingDeg: Double? = null,
        previousLimitMph: Int? = null,
        isActiveNavigation: Boolean = !expectedRouteRoadName.isNullOrBlank(),
        isOnActiveRouteCorridor: Boolean = isActiveNavigation,
        distanceToDestinationMeters: Double? = null
    ): ResolvedRoadLimit = parseTomTomReverseGeocodeJsonInternal(
        rawJson = rawJson,
        currentSpeedMph = currentSpeedMph,
        isHighwayContext = isHighwayContext,
        currentCommittedRoadName = currentCommittedRoadName,
        expectedRouteRoadName = expectedRouteRoadName,
        vehicleHeadingDeg = vehicleHeadingDeg,
        committedRoadHeadingDeg = committedRoadHeadingDeg,
        previousLimitMph = previousLimitMph,
        isActiveNavigation = isActiveNavigation,
        isOnActiveRouteCorridor = isOnActiveRouteCorridor,
        distanceToDestinationMeters = distanceToDestinationMeters
    )

    private fun parseTomTomReverseGeocodeJsonInternal(
        rawJson: String,
        currentSpeedMph: Double = 0.0,
        isHighwayContext: Boolean = false,
        currentCommittedRoadName: String? = null,
        expectedRouteRoadName: String? = null,
        vehicleHeadingDeg: Double? = null,
        committedRoadHeadingDeg: Double? = null,
        previousLimitMph: Int? = null,
        isActiveNavigation: Boolean = false,
        isOnActiveRouteCorridor: Boolean = isActiveNavigation,
        distanceToDestinationMeters: Double? = null
    ): ResolvedRoadLimit {
        if (rawJson.isBlank()) return ResolvedRoadLimit(null)
        val root = MiniJsonParser.parseObject(rawJson) ?: return ResolvedRoadLimit(null)
        val addresses = root["addresses"] as? List<*> ?: return ResolvedRoadLimit(null)
        if (addresses.isEmpty()) return ResolvedRoadLimit(null)

        val candidates = mutableListOf<ResolvedRoadLimit>()
        for (rawItem in addresses) {
            val item = rawItem as? Map<*, *> ?: continue
            val addr = item["address"] as? Map<*, *> ?: continue
            candidates.add(
                parseSingleAddressCandidate(
                    addr = addr,
                    currentSpeedMph = currentSpeedMph,
                    isActiveNavigation = isActiveNavigation
                )
            )
        }
        if (candidates.isEmpty()) return ResolvedRoadLimit(null)

        val topCandidate = candidates.first()
        var chosen: ResolvedRoadLimit = topCandidate
        if (candidates.size > 1) {
            val priorRoadForHighwayUnstick = currentCommittedRoadName
                ?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
                ?: expectedRouteRoadName
                    ?.takeIf { it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            val unstickHighwayContextAtSurfaceSpeed = currentSpeedMph.isFinite() &&
                currentSpeedMph <= HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                shouldClearStaleStreetHoldOnRegimeUnstick(
                    isActiveNavigation = isActiveNavigation,
                    hasLockedStreet = false,
                    previousLimitMph = previousLimitMph,
                    candidateLimitMph = topCandidate.limitMph,
                    vehicleHeadingDeg = vehicleHeadingDeg,
                    committedRoadHeadingDeg = committedRoadHeadingDeg,
                    previousRoadName = priorRoadForHighwayUnstick,
                    candidateRoadName = topCandidate.roadName,
                    currentSpeedMph = currentSpeedMph
                )
            var matchedMultiCandidate: ResolvedRoadLimit? = null
            if (currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH ||
                (isHighwayContext && !unstickHighwayContextAtSurfaceSpeed)
            ) {
                matchedMultiCandidate = candidates.firstOrNull { cand ->
                    LocationDrivingModeClassifier.isExplicitHighwayMetadata(cand.roadName, cand.roadUseTags) ||
                        (cand.limitMph != null && cand.limitMph >= 55)
                }
            }
            if (matchedMultiCandidate == null &&
                !expectedRouteRoadName.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(expectedRouteRoadName)
            ) {
                val expectedCandidate = candidates.firstOrNull { cand ->
                    AddressDisplayFormatter.doStreetNamesMatch(cand.roadName, expectedRouteRoadName) ||
                        AddressDisplayFormatter.doStreetNamesMatch(cand.formattedAddress, expectedRouteRoadName)
                }
                if (expectedCandidate != null) {
                    val unstickExpected = expectedCandidate !== topCandidate &&
                        shouldClearStaleStreetHoldOnRegimeUnstick(
                            isActiveNavigation = isActiveNavigation,
                            hasLockedStreet = false,
                            previousLimitMph = previousLimitMph ?: expectedCandidate.limitMph,
                            candidateLimitMph = topCandidate.limitMph,
                            vehicleHeadingDeg = vehicleHeadingDeg,
                            committedRoadHeadingDeg = committedRoadHeadingDeg,
                            previousRoadName = expectedRouteRoadName,
                            candidateRoadName = topCandidate.roadName,
                            currentSpeedMph = currentSpeedMph
                        )
                    val highwayTakeoverOverNonHighwayExpected = expectedCandidate !== topCandidate &&
                        currentSpeedMph.isFinite() &&
                        currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                        LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                            topCandidate.roadName,
                            topCandidate.roadUseTags
                        ) &&
                        !LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                            expectedRouteRoadName,
                            emptyList()
                        )
                    if (!unstickExpected && !highwayTakeoverOverNonHighwayExpected) {
                        matchedMultiCandidate = expectedCandidate
                    }
                }
            }
            if (matchedMultiCandidate == null &&
                !currentCommittedRoadName.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(currentCommittedRoadName)
            ) {
                val committedCandidate = candidates.firstOrNull { cand ->
                    AddressDisplayFormatter.doStreetNamesMatch(cand.roadName, currentCommittedRoadName) ||
                        AddressDisplayFormatter.doStreetNamesMatch(cand.formattedAddress, currentCommittedRoadName)
                }
                if (committedCandidate != null) {
                    val unstickCommitted = shouldClearStaleStreetHoldOnRegimeUnstick(
                        isActiveNavigation = isActiveNavigation,
                        hasLockedStreet = false,
                        previousLimitMph = previousLimitMph ?: committedCandidate.limitMph,
                        candidateLimitMph = topCandidate.limitMph,
                        vehicleHeadingDeg = vehicleHeadingDeg,
                        committedRoadHeadingDeg = committedRoadHeadingDeg,
                        previousRoadName = currentCommittedRoadName,
                        candidateRoadName = topCandidate.roadName,
                        currentSpeedMph = currentSpeedMph
                    )
                    val highwayTakeoverOverNonHighwayCommitted = currentSpeedMph.isFinite() &&
                        currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                        LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                            topCandidate.roadName,
                            topCandidate.roadUseTags
                        ) &&
                        !LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                            currentCommittedRoadName,
                            emptyList()
                        )
                    if (!unstickCommitted && !highwayTakeoverOverNonHighwayCommitted) {
                        matchedMultiCandidate = committedCandidate
                    }
                }
            }
            if (matchedMultiCandidate != null) {
                chosen = matchedMultiCandidate
            }
        }

        val corridorExpectedRoad = expectedRouteRoadName?.trim()?.takeIf {
            it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
        } ?: if (isActiveNavigation && isOnActiveRouteCorridor) {
            currentCommittedRoadName?.trim()?.takeIf {
                it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
        } else {
            null
        }
        if (isActiveNavigation && corridorExpectedRoad != null) {
            val hasCandidateStreet = !chosen.roadName.isNullOrBlank() || !chosen.formattedAddress.isNullOrBlank()
            val matchesCorridorRoad = AddressDisplayFormatter.doStreetNamesMatch(
                chosen.roadName,
                corridorExpectedRoad
            ) || AddressDisplayFormatter.doStreetNamesMatch(
                chosen.formattedAddress,
                corridorExpectedRoad
            )
            if (hasCandidateStreet && !matchesCorridorRoad) {
                val regimeUnstick = shouldClearStaleStreetHoldOnRegimeUnstick(
                    isActiveNavigation = true,
                    hasLockedStreet = false,
                    previousLimitMph = previousLimitMph,
                    candidateLimitMph = chosen.limitMph,
                    vehicleHeadingDeg = vehicleHeadingDeg,
                    committedRoadHeadingDeg = committedRoadHeadingDeg,
                    previousRoadName = corridorExpectedRoad,
                    candidateRoadName = chosen.roadName ?: chosen.formattedAddress,
                    currentSpeedMph = currentSpeedMph
                )
                val highwayTakeoverOverNonHighwayCorridor = currentSpeedMph.isFinite() &&
                    currentSpeedMph > HIGHWAY_PARALLEL_SNAP_GUARD_SPEED_MPH &&
                    LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                        chosen.roadName,
                        chosen.roadUseTags
                    ) &&
                    !LocationDrivingModeClassifier.isExplicitHighwayMetadata(
                        corridorExpectedRoad,
                        emptyList()
                    )
                if (!regimeUnstick && !highwayTakeoverOverNonHighwayCorridor) {
                    return chosen.copy(
                        roadName = null,
                        formattedAddress = null,
                        streetNumber = null,
                        source = "REJECTED_PARALLEL_STREET"
                    )
                }
            }
        }

        if (isActiveNavigation && !chosen.roadName.isNullOrBlank()) {
            val isWithinFinalArrival = if (distanceToDestinationMeters != null) {
                distanceToDestinationMeters.isFinite() &&
                    distanceToDestinationMeters >= 0.0 &&
                    distanceToDestinationMeters <= AddressDisplayFormatter.FREE_DRIVE_GEOCODE_MAX_ORIGIN_DISTANCE_METERS
            } else {
                val liveNav = RadarAppState.activeNavigationState.value
                liveNav.isActive &&
                    liveNav.destination != null &&
                    liveNav.destinationRemainingMeters in 1..75
            }
            if (!isWithinFinalArrival) {
                val strippedRoad = AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                    rawRoad = chosen.roadName,
                    speedMph = AddressDisplayFormatter.CROSS_STREET_FREE_DRIVE_MIN_SPEED_MPH + 1.0,
                    isActiveNavigation = false
                ).ifBlank { chosen.roadName }
                if (strippedRoad != chosen.roadName) {
                    return chosen.copy(roadName = strippedRoad)
                }
            }
        }
        return chosen
    }

    private fun Map<*, *>.optJsonString(key: String): String {
        return when (val v = this[key]) {
            null, is Map<*, *>, is List<*> -> ""
            is String -> v
            else -> v.toString()
        }
    }

    private fun List<*>.optJsonString(index: Int): String {
        if (index !in indices) return ""
        return when (val v = this[index]) {
            null, is Map<*, *>, is List<*> -> ""
            is String -> v
            else -> v.toString()
        }
    }

    private fun parseSingleAddressCandidate(
        addr: Map<*, *>,
        currentSpeedMph: Double = 0.0,
        isActiveNavigation: Boolean = false
    ): ResolvedRoadLimit {
        val speedLimitStr = addr.optJsonString("speedLimit").trim()
        val parsedMph = parseTomTomSpeedLimitToMph(speedLimitStr)

        val routeNumbers = addr["routeNumbers"] as? List<*>
        val routeNum = if (!routeNumbers.isNullOrEmpty()) {
            routeNumbers.optJsonString(0).trim()
        } else {
            ""
        }
        val streetNumber = addr.optJsonString("streetNumber").trim().takeIf { it.isNotEmpty() }
        val street = addr.optJsonString("streetName").trim()
            .ifBlank { addr.optJsonString("street").trim() }
        val streetNameAndNumber = addr.optJsonString("streetNameAndNumber").trim()
        val formattedStreet = AddressDisplayFormatter.formatStreetAddressHouseNumberFirst(
            streetNumber = streetNumber,
            streetName = street,
            streetNameAndNumber = streetNameAndNumber
        )

        val rawRoadName = when {
            routeNum.isNotBlank() && formattedStreet != null && !formattedStreet.contains(routeNum, ignoreCase = true) ->
                "$routeNum • $formattedStreet"
            routeNum.isNotBlank() && street.isNotBlank() && !street.contains(routeNum, ignoreCase = true) ->
                "$routeNum • $street"
            routeNum.isNotBlank() -> routeNum
            formattedStreet != null -> formattedStreet
            street.isNotBlank() -> street
            else -> null
        }
        val roadName = rawRoadName?.let { raw ->
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = raw,
                speedMph = currentSpeedMph,
                isActiveNavigation = isActiveNavigation
            ).ifBlank { raw }
        }

        val roadUseTags = buildList {
            val arr = addr["roadUse"] as? List<*>
            if (arr != null) {
                for (i in arr.indices) {
                    val tag = arr.optJsonString(i).trim()
                    if (tag.isNotEmpty()) add(tag)
                }
            }
        }

        val city = addr.optJsonString("municipality").trim()
            .ifBlank { addr.optJsonString("municipalitySubdivision").trim() }
            .ifBlank { addr.optJsonString("localName").trim() }
            .ifBlank { null }
        val state = addr.optJsonString("countrySubdivisionCode").trim()
            .ifBlank { addr.optJsonString("countrySubdivisionName").trim() }
            .ifBlank { addr.optJsonString("countrySubdivision").trim() }
            .ifBlank { null }

        return ResolvedRoadLimit(
            limitMph = parsedMph,
            roadName = roadName,
            source = if (parsedMph != null) "TOMTOM_SPEED_LIMIT" else "TOMTOM_ROAD_ONLY",
            roadUseTags = roadUseTags,
            city = city,
            state = state,
            streetNumber = streetNumber,
            formattedAddress = formattedStreet ?: rawRoadName
        )
    }

    internal fun parseTomTomSpeedLimitToMph(rawSpeedLimit: String?): Int? {
        if (rawSpeedLimit.isNullOrBlank()) return null
        val cleaned = rawSpeedLimit.trim().uppercase(Locale.US)
        val numericMatch = Regex("""(\d+(?:\.\d+)?)""").find(cleaned) ?: return null
        val value = numericMatch.groupValues[1].toDoubleOrNull() ?: return null
        if (!value.isFinite() || value <= 0.0) return null

        val mph = when {
            cleaned.contains("KPH") || cleaned.contains("KMH") || cleaned.contains("KM/H") ->
                (value * KPH_TO_MPH).roundToInt()
            else -> value.roundToInt()
        }
        return mph.takeIf { it in 5..100 }
    }
}
