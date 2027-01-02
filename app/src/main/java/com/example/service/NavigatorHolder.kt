package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.auto.QuickRerouteDeltaBadge
import com.example.auto.QuickRerouteDeltaFormatter
import com.example.sabre.AheadFilter
import com.example.state.ActiveNavigationState
import com.example.state.FasterRouteOffer
import com.example.state.LaneGuidanceOption
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavSdkStatus
import com.example.state.NavStepPreview
import com.example.state.NextNavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import com.example.state.RoutingFallbackNotice
import com.example.state.TwistyDetourCap
import com.example.state.legDistanceMeters
import com.google.android.gms.location.LocationServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure TomTom Turn-by-Turn Routing & Guidance engine providing:
 * - Live + historical traffic routing (`traffic=true`, `departAt=now`, `computeTravelTimeFor=all`)
 * - Separated free-flow vs traffic-adjusted duration & NY-calibrated traffic delay tracking
 * - 5-minute silent faster-route polling with tap-to-switch offer (>= 3 min saved, 30s auto-dismiss)
 * - Road-class lane guidance thresholds (1.5 mi on highways / 750 ft on surface streets) & exit badges
 * - Silent off-route recalculation keeping live vehicle arrow tracking uninterrupted
 * - Intermediate Pit-Stop waypoint support with 80m arrival auto-clear and 1-tap Skip Stop
 */
/**
 * Pure-JVM continuous hold gate for Build 108 Bug E (Outdoor Multi-Route Upgrade).
 * Requires live, non-dead-reckoned GNSS (`accuracyMeters <= 35.0f`, `!isGpsLost`,
 * `!rawMultipathJump`, `!isDeadReckoning`) AND validated internet connectivity
 * (`isValidatedInternetConnected == true`) to be held continuously for [requiredHoldMs]
 * (`4_000L ms`) before returning `true`. Any transient drop resets the hold timer.
 */
class OutdoorMultiRouteUpgradeGate(
    private val requiredHoldMs: Long = NavigatorHolder.OUTDOOR_UPGRADE_HOLD_MS,
    private val maxAccuracyMeters: Float = NavigatorHolder.OUTDOOR_UPGRADE_MAX_ACCURACY_METERS
) {
    private var holdStartedAtMs: Long? = null

    @Synchronized
    fun reset() {
        holdStartedAtMs = null
    }

    @Synchronized
    fun holdStartTimestampMs(): Long? = holdStartedAtMs

    @Synchronized
    fun isSampleEligible(
        accuracyMeters: Float?,
        isGpsLost: Boolean,
        isDeadReckoning: Boolean,
        rawMultipathJump: Boolean,
        isValidatedInternetConnected: Boolean
    ): Boolean {
        if (isGpsLost || isDeadReckoning || rawMultipathJump || !isValidatedInternetConnected) {
            return false
        }
        val acc = accuracyMeters ?: return false
        if (!acc.isFinite() || acc <= 0f || acc > maxAccuracyMeters) {
            return false
        }
        return true
    }

    /**
     * Evaluates a live telemetry sample at [nowMs]. Returns `true` once all eligibility
     * criteria have been held continuously for at least [requiredHoldMs]. Resets the hold
     * timer immediately on any ineligible sample or backward clock jump.
     */
    @Synchronized
    fun evaluate(
        nowMs: Long,
        accuracyMeters: Float?,
        isGpsLost: Boolean,
        isDeadReckoning: Boolean,
        rawMultipathJump: Boolean,
        isValidatedInternetConnected: Boolean
    ): Boolean {
        if (!isSampleEligible(
                accuracyMeters = accuracyMeters,
                isGpsLost = isGpsLost,
                isDeadReckoning = isDeadReckoning,
                rawMultipathJump = rawMultipathJump,
                isValidatedInternetConnected = isValidatedInternetConnected
            )
        ) {
            holdStartedAtMs = null
            return false
        }
        val started = holdStartedAtMs
        if (started == null || nowMs < started) {
            holdStartedAtMs = nowMs
            return requiredHoldMs <= 0L
        }
        return (nowMs - started) >= requiredHoldMs
    }
}

object NavigatorHolder {

    private const val STEP_ADVANCE_RADIUS_METERS = 25.0 // ~82 ft deterministic step advance radius
    internal const val DIRECTIONAL_TURN_BLIND_FALLBACK_RADIUS_METERS = 9.0
    internal const val SPLIT_JUNCTION_PAST_ANCHOR_METERS = 8.0
    internal const val SPLIT_JUNCTION_POST_TURN_HEADING_MAX_DELTA_DEG = 35.0
    internal const val SPLIT_JUNCTION_MIN_TURN_ANGLE_DEG = 20.0
    const val DIRECTIONAL_TURN_HEADING_GATE_MIN_ANGLE_DEG: Double = 35.0
    const val DIRECTIONAL_TURN_UNALIGNED_PAST_ANCHOR_METERS: Double = 30.0
    const val PRE_VERTEX_APPROACH_LOOKBACK_METERS: Double = 25.0
    const val PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS: Double = 3.0
    const val PARALLEL_CORRIDOR_MIN_SEPARATION_METERS: Double = 30.0
    const val PARALLEL_CORRIDOR_MIN_DIVERGENCE_RATIO: Double = 0.08
    internal const val ARRIVAL_RADIUS_MAX_FEET = 150.0
    internal const val ARRIVAL_RADIUS_METERS = 45.72 // 150.0 ft strict maximum arrival radius
    internal const val ARRIVAL_PASS_BY_MIN_RADIUS_METERS = 22.86 // 75.0 ft tight pass-by radius at higher speeds
    internal const val ARRIVAL_ALONG_ROUTE_FINAL_LEG_TOLERANCE_METERS = 60.0
    internal const val FINAL_APPROACH_HOUSE_NUMBER_MAX_ALONG_ROUTE_METERS = 483.0 // 0.3 mi (matches AddressDisplayFormatter.FINAL_APPROACH_MAX_DISTANCE_METERS)
    private const val TRAVERSED_TAIL_MIN_POINT_SPACING_METERS = 1.5
    private const val TRAVERSED_TAIL_OVERLAP_MATCH_METERS = 18.0
    private const val TRAVERSED_TAIL_MAX_PROJECTION_METERS = 160.0
    private const val TRAVERSED_TAIL_BRIDGE_MAX_METERS = 250.0
    private const val TRAVERSED_TAIL_MAX_POINTS = 4_000
    internal const val ARRIVAL_MAX_VALID_ACCURACY_METERS = 25.0f // < 25m valid GNSS accuracy required
    internal const val ZERO_MIN_ETA_MAX_REMAINING_SECONDS = 30
    internal const val ZERO_MIN_ETA_MAX_REMAINING_METERS = 152.4 // 500.0 ft
    private const val DEFAULT_SIM_SPEED_MPS = 24.5 // ~55 mph

    internal const val OFF_ROUTE_THRESHOLD_METERS = 65.0
    internal const val OFF_ROUTE_IMMEDIATE_METERS = 95.0
    private const val OFF_ROUTE_RECOVER_METERS = 45.0
    private const val REROUTE_COOLDOWN_MS = 8_000L
    internal const val DIVERGING_REROUTE_COOLDOWN_MS = 5_000L
    internal const val FAST_OFF_ROUTE_REQUIRED_CONSECUTIVE_TICKS = 2
    internal const val FAST_OFF_ROUTE_CROSS_TRACK_METERS = 45.0
    internal const val FAST_OFF_ROUTE_CROSS_TRACK_MIN_SPEED_MPH = 5.0
    internal const val FAST_OFF_ROUTE_HEADING_DIVERGENCE_DEG = 50.0
    internal const val FAST_OFF_ROUTE_HEADING_MIN_SPEED_MPH = 10.0
    internal const val FAST_OFF_ROUTE_HEADING_CROSS_TRACK_METERS = 25.0
    internal const val DESTINATION_ENTRANCE_GUARD_RADIUS_METERS = 60.0
    internal const val DESTINATION_ENTRANCE_EXIT_RADIUS_METERS = 120.0
    internal const val DESTINATION_ENTRANCE_EXIT_HOLD_MS = 15_000L
    internal const val ROUTE_REQUEST_TIMEOUT_MS = TomTomRoutingClient.ROUTE_REQUEST_TIMEOUT_MS
    internal const val DEAD_ZONE_MAX_ACCURACY_METERS = TunnelDeadReckoningEngine.MAX_VALID_ACCURACY_METERS
    internal const val DEAD_ZONE_STALE_FIX_MS = 5_000L
    internal const val STRICT_LIVE_ORIGIN_MAX_ACCURACY_METERS = 100.0f
    internal const val STRICT_SNAPPED_FALLBACK_MAX_RAW_DRIFT_METERS = 150.0
    internal const val DETACHED_POLYLINE_MAX_DISTANCE_METERS = 100.0
    internal const val HEADING_MIN_SPEED_MPH = 10.0
    internal const val LOCAL_STREET_HEADING_MIN_SPEED_MPH = 10.0
    internal const val HEADING_MAX_ACCURACY_METERS = 40.0f
    internal const val HEADING_CONSECUTIVE_AGREEMENT_MAX_DEG = 25.0
    internal const val HEADING_VARIANCE_OMIT_THRESHOLD_DEG = 25.0
    private const val HEADING_VARIANCE_WINDOW_MS = 10_000L
    private const val HEADING_VARIANCE_MAX_SAMPLES = 6
    private const val DEAD_RECKONING_ORIGIN_MAX_AGE_MS = 15_000L
    internal const val STATIONARY_REROUTE_MIN_SPEED_MPH = 3.0
    internal const val POCKET_WALK_REROUTE_FREEZE_MAX_SPEED_MPH: Double = 3.5
    internal const val POST_DISCONNECT_AUTO_END_TIMEOUT_MS: Long = 180_000L
    internal const val POST_DISCONNECT_CAMPUS_RADIUS_METERS: Double = 1_609.34
    private const val OFF_ROUTE_LIVE_MAX_ACCURACY_METERS = 100.0f
    internal const val MULTIPATH_JUMP_METERS = 25.0
    internal const val MULTIPATH_JUMP_COOLDOWN_MS = 5_000L

    internal const val TRAFFIC_REEVAL_INTERVAL_MS = 300_000L // 5 minutes
    internal const val TRAFFIC_MIN_SAVINGS_SECONDS = 180     // 3+ minutes saved triggers silent switch offer
    internal const val FASTER_ROUTE_OFFER_TTL_MS = FasterRouteOffer.AUTO_DISMISS_MS // 30 seconds
    private const val MIN_REMAINING_METERS_FOR_REEVAL = 1_600.0
    internal const val PIT_STOP_ARRIVAL_RADIUS_METERS = 80.0

    internal const val QUICK_CYCLE_MAX_AGE_MS = 90_000L
    internal const val QUICK_CYCLE_MAX_ORIGIN_DRIFT_METERS = 150.0
    internal const val QUICK_CYCLE_NOTICE_DURATION_MS = 2_000L
    internal const val REJECTED_CORRIDOR_TTL_MS = 60_000L
    internal const val REJECTED_CORRIDOR_EXPIRE_DISTANCE_METERS = 300.0
    internal const val STRAIGHT_AHEAD_PROJECTION_METERS = 200.0
    internal const val STRAIGHT_AHEAD_ETA_EXTRA_SECONDS = 300
    internal const val STRAIGHT_AHEAD_ETA_MAX_MULTIPLIER = 1.25
    internal const val FORWARD_HEADING_MIN_SPEED_MPH = 3.0
    private const val CAR_LOC_HEADING_MAX_AGE_MS = 5_000L
    private const val CAR_LOC_HEADING_MAX_ACCURACY_METERS = 25.0f

    internal const val HIGHWAY_LANE_GUIDANCE_MAX_METERS = 2_414 // 1.5 miles (7,920 ft)
    internal const val SURFACE_LANE_GUIDANCE_MAX_METERS = 229   // 750 feet

    internal const val CACHED_OFFLINE_LABEL = OfflineReturnRouteCache.CACHED_OFFLINE_PROVIDER_LABEL
    internal const val PREFETCH_NETWORK_DEBOUNCE_MS = 2_000L
    internal val PREFETCH_BACKOFF_SCHEDULE_MS = longArrayOf(30_000L, 60_000L, 120_000L)
    internal const val CACHED_OFFLINE_LIVE_UPGRADE_INTERVAL_MS = 10_000L
    internal const val CACHED_OFFLINE_MIN_UPGRADE_GAP_MS = 5_000L
    internal const val OUTDOOR_UPGRADE_MAX_ACCURACY_METERS = 35.0f
    internal const val OUTDOOR_UPGRADE_HOLD_MS = 4_000L
    internal const val OUTDOOR_UPGRADE_SWAP_MIN_SAVINGS_SECONDS = TRAFFIC_MIN_SAVINGS_SECONDS
    internal const val OUTDOOR_UPGRADE_BACKOFF_RETRY_DELAY_MS = 10_000L
    internal const val OUTDOOR_UPGRADE_MAX_BACKOFF_RETRIES = 1
    internal const val HIGHWAY_POSTED_SPEED_LIMIT_MIN_MPH = 45
    private const val MAX_PENDING_PREFETCH_BATCHES = 3
    private const val CACHED_LOOKUP_ENTRANCE_ORIGIN_MATCH_RADIUS_METERS = 350.0
    const val FAVORITE_ENTRANCE_ORIGIN_MATCH_RADIUS_METERS: Double = 120.0
    const val ENTRANCE_PIN_ORIGIN_SNAP_MAX_SPEED_MPH: Double = 12.0
    internal const val DRIVERS_ROUTE_MIN_DISTANCE_METERS: Double = 8_046.72   // 5.0 miles
    internal const val DRIVERS_ROUTE_MAX_DISTANCE_METERS: Double = 804_672.0  // 500.0 miles
    internal const val DRIVERS_ROUTE_MIN_PATH_DIVERGENCE_RATIO: Double = 0.03 // 3%
    private const val DRIVERS_ROUTE_DIVERGENCE_CORRIDOR_METERS: Double = 100.0

    private val HIGHWAY_ROAD_TAGS = setOf(
        "limitedaccess",
        "motorway",
        "highway",
        "freeway",
        "expressway",
        "ramp"
    )

    private val HIGHWAY_SHIELD_REGEX = Regex(
        pattern = """(^|\b)(I-\d+|US-\d+|SR-\d+|INTERSTATE|FREEWAY|FWY|(?<!COUNTY\s)(?:HIGHWAY|HWY)|EXPRESSWAY|EXPY|TURNPIKE|TPKE|BELTWAY|PARKWAY|PKWY|MOTORWAY|TOLLWAY)(\b|$)""",
        option = RegexOption.IGNORE_CASE
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val routeRequestSeq = AtomicLong(0L)
    private val trafficReevalSeq = AtomicLong(0L)
    private val cachedOfflineUpgradeSeq = AtomicLong(0L)
    private val outdoorUpgradeSeq = AtomicLong(0L)

    @Volatile
    private var activePlan: OpenRoutePlan? = null

    @Volatile
    private var alternativePlans: List<OpenRoutePlan> = emptyList()

    @Volatile
    private var activeAlternativeIndex: Int = 0

    @Volatile
    private var activeRouteFallbackReason: String? = null

    @Volatile
    private var detourSideSign: Int = 1

    @Volatile
    private var activeStepIndex: Int = 0

    @Volatile
    private var trackedStepIndex: Int = -1

    @Volatile
    private var promotedLegStepIndex: Int = -1

    @Volatile
    private var preVertexStaleRoadName: String? = null

    @Volatile
    private var lastNavRegimeLimitMph: Int? = null

    @Volatile
    private var lastNavCommittedRoadName: String? = null

    @Volatile
    private var lastNavCommittedHeadingDeg: Double? = null

    @Volatile
    private var isMidDriveReroutePlan: Boolean = false

    fun isMidDriveRerouteActive(): Boolean = isMidDriveReroutePlan

    @Volatile
    private var currentStepInitialDistanceMeters: Int = 0

    @Volatile
    private var lastMonotonicRemainingMeters: Int? = null

    private val etaStabilizer = EtaStabilizer()
    private val stepWatchdog = TbtStepWatchdog()

    @Volatile
    private var lastMatchedRoutePointIndex: Int = 0

    @Volatile
    private var passedPolylineIndex: Int = 0

    private val traversedRouteTailLock = Any()
    private val preservedTraversedRouteTail = ArrayList<LatLngPoint>()

    private data class HeadingSample(
        val timestampMs: Long,
        val bearingDeg: Double,
        val locationTimeMs: Long = 0L
    )

    private val recentHeadingSamples = ArrayDeque<HeadingSample>()

    @Volatile
    private var offRouteStrikeCount: Int = 0

    @Volatile
    private var fastOffCourseConsecutiveTicks: Int = 0

    @Volatile
    private var previousAutoRerouteCrossTrackMeters: Double? = null

    @Volatile
    private var destinationEntranceGuardLatched: Boolean = false

    @Volatile
    private var destinationEntranceExitStartedMs: Long? = null

    @Volatile
    private var lastRerouteAtMs: Long = 0L

    @Volatile
    private var rerouteInFlight: Boolean = false

    @Volatile
    private var isPostVehicleDisconnectPocketWalk: Boolean = false

    @Volatile
    private var lastLoggedClearedFinalStepKey: String? = null

    internal fun updatePostVehicleDisconnectState(disconnected: Boolean) {
        isPostVehicleDisconnectPocketWalk = disconnected
    }

    @Volatile
    private var lastTrafficReevalAtMs: Long = 0L

    @Volatile
    private var isTrafficReevaluating: Boolean = false

    @Volatile
    private var routeCalculationJob: Job? = null

    @Volatile
    private var trafficReevalJob: Job? = null

    @Volatile
    private var fasterRouteDismissJob: Job? = null

    @Volatile
    private var simulationJob: Job? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var appContext: Application? = null

    @Volatile
    private var lastKnownLocation: Location? = null

    @Volatile
    private var lastValidLiveLocation: Location? = null

    @Volatile
    private var lastValidRoadSnappedPoint: LatLngPoint? = null

    @Volatile
    private var lastObservedRawFixPoint: LatLngPoint? = null

    @Volatile
    private var lastObservedRawFixTimeMs: Long = 0L

    @Volatile
    private var lastDeadReckonedPoint: LatLngPoint? = null

    @Volatile
    private var lastDeadReckonedTimeMs: Long = 0L

    @Volatile
    private var lastObservedLateralMeters: Double? = null

    @Volatile
    private var lastMultipathJumpAtMs: Long = 0L

    @Volatile
    private var pendingFirstFixReroute: Boolean = false

    @Volatile
    private var pendingTimeoutRetryReroute: Boolean = false

    internal data class RejectedCorridorEntry(
        val rejectedAtMs: Long,
        val originCoord: LatLngPoint
    )

    private val rejectedCorridorFingerprints = mutableMapOf<String, RejectedCorridorEntry>()

    @Volatile
    private var alternativesFetchedAtMs: Long = 0L

    @Volatile
    private var alternativesOriginCoord: LatLngPoint? = null

    private val visitedAlternativeIndices = mutableSetOf<Int>()

    @Volatile
    private var lastValidForwardHeadingDeg: Double? = null

    @Volatile
    private var lastValidForwardHeadingAtMs: Long = 0L

    @Volatile
    private var quickCycleNoticeDismissJob: Job? = null

    private val _isUsingCachedOfflineRoute = MutableStateFlow(false)
    val isUsingCachedOfflineRoute: StateFlow<Boolean> = _isUsingCachedOfflineRoute.asStateFlow()

    @Volatile
    private var cachedOfflineNoticeActive: Boolean = false

    @Volatile
    private var offlineReturnRouteCache: OfflineReturnRouteCache? = null

    internal data class PendingReturnPrefetchBatch(
        val origin: LatLngPoint,
        val pendingTargets: MutableList<OfflineReturnRouteCache.ReturnRouteTarget>,
        val avoidTolls: Boolean,
        val avoidHighways: Boolean,
        val enqueuedAtMs: Long,
        val sourceTag: String
    )

    private val prefetchLock = Any()
    private val pendingPrefetchBatches = ArrayDeque<PendingReturnPrefetchBatch>()
    private val prefetchDrainInFlight = AtomicBoolean(false)
    private val cachedOfflineUpgradeInFlight = AtomicBoolean(false)
    private val outdoorUpgradeInFlight = AtomicBoolean(false)
    private val outdoorUpgradeGate = OutdoorMultiRouteUpgradeGate()

    @Volatile
    private var pendingOutdoorMultiRouteUpgrade: Boolean = false

    @Volatile
    private var outdoorUpgradeJob: Job? = null

    @Volatile
    private var outdoorUpgradeBackoffJob: Job? = null

    @Volatile
    private var outdoorUpgradeBackoffAttempt: Int = 0

    @Volatile
    private var prefetchBackoffAttempt: Int = 0

    @Volatile
    private var prefetchBackoffJob: Job? = null

    @Volatile
    private var networkDebounceJob: Job? = null

    @Volatile
    private var cachedOfflineUpgradeJob: Job? = null

    @Volatile
    private var cachedOfflineUpgradeRequestJob: Job? = null

    @Volatile
    private var lastCachedOfflineUpgradeAttemptMs: Long = 0L

    internal fun currentRouteGenerationToken(): Long = routeRequestSeq.get()

    fun isRouteGenerationCurrent(
        expectedRouteToken: Long,
        currentRouteToken: Long = routeRequestSeq.get()
    ): Boolean = expectedRouteToken == currentRouteToken

    private fun cancelCachedOfflineUpgradeJobs() {
        cachedOfflineUpgradeSeq.incrementAndGet()
        cachedOfflineUpgradeJob?.cancel()
        cachedOfflineUpgradeJob = null
        cachedOfflineUpgradeRequestJob?.cancel()
        cachedOfflineUpgradeRequestJob = null
        cachedOfflineUpgradeInFlight.set(false)
    }

    internal fun cancelOutdoorMultiRouteUpgrade(clearPending: Boolean = true) {
        if (clearPending) {
            pendingOutdoorMultiRouteUpgrade = false
        }
        outdoorUpgradeSeq.incrementAndGet()
        outdoorUpgradeGate.reset()
        outdoorUpgradeBackoffAttempt = 0
        outdoorUpgradeJob?.cancel()
        outdoorUpgradeJob = null
        outdoorUpgradeBackoffJob?.cancel()
        outdoorUpgradeBackoffJob = null
        outdoorUpgradeInFlight.set(false)
    }

    private val networkCallbackLock = Any()
    private val validatedNetworks = mutableMapOf<Network, Boolean>()

    @Volatile
    private var registeredNetworkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var registeredConnectivityManager: ConnectivityManager? = null

    @Volatile
    var onSimulatedLocationListener: ((Location) -> Unit)? = null

    internal fun isPendingFirstFixReroute(): Boolean = pendingFirstFixReroute

    internal fun isPendingTimeoutRetryReroute(): Boolean = pendingTimeoutRetryReroute

    internal fun isPendingOutdoorMultiRouteUpgrade(): Boolean = pendingOutdoorMultiRouteUpgrade

    internal fun armPendingOutdoorMultiRouteUpgradeForTest(armed: Boolean = true) {
        pendingOutdoorMultiRouteUpgrade = armed
        outdoorUpgradeGate.reset()
        outdoorUpgradeBackoffAttempt = 0
    }

    internal fun isRerouteInFlight(): Boolean = rerouteInFlight

    internal fun isDestinationEntranceGuardActive(): Boolean = destinationEntranceGuardLatched

    internal fun getOfflineReturnRouteCache(): OfflineReturnRouteCache? {
        offlineReturnRouteCache?.let { return it }
        val ctx = appContext ?: return null
        return synchronized(prefetchLock) {
            offlineReturnRouteCache ?: OfflineReturnRouteCache.forContext(ctx).also {
                offlineReturnRouteCache = it
            }
        }
    }

    internal fun setOfflineReturnRouteCacheForTest(cache: OfflineReturnRouteCache?) {
        synchronized(prefetchLock) {
            offlineReturnRouteCache = cache
        }
    }

    internal fun hasPendingReturnRoutePrefetch(): Boolean = synchronized(prefetchLock) {
        pendingPrefetchBatches.any { it.pendingTargets.isNotEmpty() }
    }

    internal fun pendingReturnRoutePrefetchTargetCount(): Int = synchronized(prefetchLock) {
        pendingPrefetchBatches.sumOf { it.pendingTargets.size }
    }

    internal fun isNetworkCallbackRegistered(): Boolean = synchronized(networkCallbackLock) {
        registeredNetworkCallback != null
    }

    fun getPreservedTraversedRouteTail(): List<LatLngPoint> = synchronized(traversedRouteTailLock) {
        if (preservedTraversedRouteTail.isEmpty()) emptyList() else preservedTraversedRouteTail.toList()
    }

    internal fun clearPreservedTraversedRouteTail() {
        synchronized(traversedRouteTailLock) {
            preservedTraversedRouteTail.clear()
        }
    }

    /**
     * Extracts the already-driven prefix of [routePoints] up to the vehicle's live projection
     * ([carPoint]) or, when off-corridor beyond [TRAVERSED_TAIL_MAX_PROJECTION_METERS], up to
     * [fallbackPassedIndex] bridged toward [carPoint].
     */
    internal fun extractTraversedPrefix(
        routePoints: List<LatLngPoint>,
        carPoint: LatLngPoint?,
        fallbackPassedIndex: Int
    ): List<LatLngPoint> {
        if (routePoints.size < 2) return emptyList()
        if (carPoint != null && isValidCoordinate(carPoint.lat, carPoint.lng)) {
            val cosLat = cos(Math.toRadians(carPoint.lat)).coerceAtLeast(0.1)
            val mPerDegLat = 111_132.0
            val mPerDegLng = 111_320.0 * cosLat

            fun findBestProjection(startSegIdx: Int): Triple<Int, Double, Triple<Double, Double, Double>> {
                var bestSegIdx = -1
                var bestT = 0.0
                var bestDistMeters = Double.MAX_VALUE
                var bestProjLat = routePoints[0].lat
                var bestProjLng = routePoints[0].lng

                for (i in startSegIdx until routePoints.lastIndex) {
                    val a = routePoints[i]
                    val b = routePoints[i + 1]
                    val ax = (a.lng - carPoint.lng) * mPerDegLng
                    val ay = (a.lat - carPoint.lat) * mPerDegLat
                    val bx = (b.lng - carPoint.lng) * mPerDegLng
                    val by = (b.lat - carPoint.lat) * mPerDegLat
                    val dx = bx - ax
                    val dy = by - ay
                    val lenSq = dx * dx + dy * dy
                    val t = if (lenSq <= 1e-6) {
                        0.0
                    } else {
                        ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
                    }
                    val px = ax + dx * t
                    val py = ay + dy * t
                    val distMeters = kotlin.math.sqrt(px * px + py * py)
                    if (distMeters < bestDistMeters) {
                        bestDistMeters = distMeters
                        bestSegIdx = i
                        bestT = t
                        bestProjLat = a.lat + (b.lat - a.lat) * t
                        bestProjLng = a.lng + (b.lng - a.lng) * t
                    }
                }
                return Triple(bestSegIdx, bestT, Triple(bestDistMeters, bestProjLat, bestProjLng))
            }

            // On return loops, prefer projecting near/ahead of fallbackPassedIndex first so an
            // overlapping outbound stem earlier in the polyline does not steal the projection.
            val clampedFallback = fallbackPassedIndex.coerceIn(0, routePoints.lastIndex - 1)
            val forwardWindowStart = if (clampedFallback > 0) (clampedFallback - 12).coerceAtLeast(0) else 0
            val windowResult = findBestProjection(forwardWindowStart)
            val chosen = if (windowResult.first >= 0 && windowResult.third.first <= TRAVERSED_TAIL_MAX_PROJECTION_METERS) {
                windowResult
            } else if (forwardWindowStart > 0) {
                findBestProjection(0)
            } else {
                windowResult
            }

            val bestSegIdx = chosen.first
            val bestT = chosen.second
            val (bestDistMeters, bestProjLat, bestProjLng) = chosen.third
            if (bestSegIdx >= 0 && bestDistMeters <= TRAVERSED_TAIL_MAX_PROJECTION_METERS) {
                if (bestSegIdx == 0 && bestT <= 0.02) {
                    return emptyList()
                }
                val splitPt = LatLngPoint(bestProjLat, bestProjLng)
                val prefix = ArrayList<LatLngPoint>(bestSegIdx + 2)
                for (i in 0..bestSegIdx) {
                    prefix.add(routePoints[i])
                }
                if (AheadFilter.haversineMeters(prefix.last(), splitPt) > TRAVERSED_TAIL_MIN_POINT_SPACING_METERS) {
                    prefix.add(splitPt)
                }
                return if (prefix.size >= 2) prefix else emptyList()
            }
        }

        val clampedIdx = fallbackPassedIndex.coerceIn(0, routePoints.lastIndex)
        if (clampedIdx < 1) return emptyList()
        val prefix = ArrayList<LatLngPoint>(clampedIdx + 2)
        for (i in 0..clampedIdx) {
            prefix.add(routePoints[i])
        }
        if (carPoint != null && isValidCoordinate(carPoint.lat, carPoint.lng)) {
            val bridgeMeters = AheadFilter.haversineMeters(prefix.last(), carPoint)
            if (bridgeMeters > TRAVERSED_TAIL_MIN_POINT_SPACING_METERS &&
                bridgeMeters <= TRAVERSED_TAIL_BRIDGE_MAX_METERS
            ) {
                prefix.add(carPoint)
            }
        }
        return if (prefix.size >= 2) prefix else emptyList()
    }

    /**
     * Pure-JVM traversed-tail seam & return-loop stem overlap resolver (`AUD-01`):
     * Computes the safe start index in [incomingSegment] when appending onto [existingTail] so:
     * - Sequential segments starting at `existingTail.last()` skip only seam duplicates without
     *   scanning forward into a later return-loop pass.
     * - Shared-origin or mid-stem overlapping segments walk monotonically forward along
     *   [existingTail] to stop at the first contiguous match to `existingTail.last()`, preserving
     *   any subsequent return loop and refusing to bridge backward across already-traversed geometry
     *   when [incomingSegment] never reaches `existingTail.last()`.
     */
    fun computeTraversedTailAppendStartIndex(
        existingTail: List<LatLngPoint>,
        incomingSegment: List<LatLngPoint>,
        overlapMatchMeters: Double = TRAVERSED_TAIL_OVERLAP_MATCH_METERS
    ): Int {
        if (existingTail.isEmpty() || incomingSegment.isEmpty()) return 0
        val safeMatchMeters = if (overlapMatchMeters.isFinite()) {
            overlapMatchMeters.coerceAtLeast(1.0)
        } else {
            TRAVERSED_TAIL_OVERLAP_MATCH_METERS
        }
        val existingStart = existingTail.first()
        val existingEnd = existingTail.last()
        val incomingFirst = incomingSegment.first()

        // Case 1: Normal sequential reroute starting cleanly at existingEnd.
        if (AheadFilter.haversineMeters(incomingFirst, existingEnd) <= safeMatchMeters) {
            var seamIdx = 0
            while (seamIdx < incomingSegment.size &&
                AheadFilter.haversineMeters(incomingSegment[seamIdx], existingEnd) <= TRAVERSED_TAIL_MIN_POINT_SPACING_METERS
            ) {
                seamIdx++
            }
            return seamIdx
        }

        // Case 2: Shared origin stem (replacement route re-emits from trip start).
        val sharesOriginStem = AheadFilter.haversineMeters(incomingFirst, existingStart) <= safeMatchMeters
        if (sharesOriginStem) {
            var existingCursor = 0
            for (i in incomingSegment.indices) {
                val pt = incomingSegment[i]
                if (!isValidCoordinate(pt.lat, pt.lng)) continue
                var foundAdvanceIdx = -1
                var bestDist = Double.MAX_VALUE
                for (j in existingCursor until existingTail.size) {
                    val d = AheadFilter.haversineMeters(pt, existingTail[j])
                    if (d <= safeMatchMeters && d < bestDist) {
                        bestDist = d
                        foundAdvanceIdx = j
                    } else if (foundAdvanceIdx >= 0 && d > safeMatchMeters * 2.0) {
                        break
                    }
                }
                if (foundAdvanceIdx >= 0) {
                    existingCursor = foundAdvanceIdx
                    if (AheadFilter.haversineMeters(pt, existingEnd) <= safeMatchMeters) {
                        var endMatchIdx = i
                        var k = i + 1
                        while (k < incomingSegment.size &&
                            AheadFilter.haversineMeters(incomingSegment[k], existingEnd) <= safeMatchMeters
                        ) {
                            endMatchIdx = k
                            k++
                        }
                        return endMatchIdx + 1
                    }
                } else {
                    break
                }
            }
            // Shared origin stem did not monotonically reach existingEnd: suppress backward bridge.
            return incomingSegment.size
        }

        // Case 3: Incoming begins partway back along already-traversed geometry of existingTail.
        var startOnExistingIdx = -1
        var bestStartDist = Double.MAX_VALUE
        for (j in 0 until existingTail.lastIndex) {
            val d = AheadFilter.haversineMeters(incomingFirst, existingTail[j])
            if (d <= safeMatchMeters && d < bestStartDist) {
                bestStartDist = d
                startOnExistingIdx = j
            }
        }
        if (startOnExistingIdx >= 0) {
            var existingCursor = startOnExistingIdx
            for (i in incomingSegment.indices) {
                val pt = incomingSegment[i]
                if (!isValidCoordinate(pt.lat, pt.lng)) continue
                var foundAdvanceIdx = -1
                var bestDist = Double.MAX_VALUE
                for (j in existingCursor until existingTail.size) {
                    val d = AheadFilter.haversineMeters(pt, existingTail[j])
                    if (d <= safeMatchMeters && d < bestDist) {
                        bestDist = d
                        foundAdvanceIdx = j
                    } else if (foundAdvanceIdx >= 0 && d > safeMatchMeters * 2.0) {
                        break
                    }
                }
                if (foundAdvanceIdx >= 0) {
                    existingCursor = foundAdvanceIdx
                    if (AheadFilter.haversineMeters(pt, existingEnd) <= safeMatchMeters) {
                        var endMatchIdx = i
                        var k = i + 1
                        while (k < incomingSegment.size &&
                            AheadFilter.haversineMeters(incomingSegment[k], existingEnd) <= safeMatchMeters
                        ) {
                            endMatchIdx = k
                            k++
                        }
                        return endMatchIdx + 1
                    }
                } else {
                    break
                }
            }
            return incomingSegment.size
        }

        return 0
    }

    /**
     * Appends a traversed route segment onto [preservedTraversedRouteTail] in strict chronological
     * order while deduplicating seam vertices and shared-origin/return-loop overlapping stems
     * across multiple reroutes in the same trip.
     */
    internal fun appendTraversedRouteSegment(segment: List<LatLngPoint>): List<LatLngPoint> {
        if (segment.size < 2) return getPreservedTraversedRouteTail()
        return synchronized(traversedRouteTailLock) {
            val startIdx = computeTraversedTailAppendStartIndex(
                existingTail = preservedTraversedRouteTail,
                incomingSegment = segment
            )
            for (i in startIdx until segment.size) {
                val pt = segment[i]
                if (!isValidCoordinate(pt.lat, pt.lng)) continue
                val prev = preservedTraversedRouteTail.lastOrNull()
                if (prev == null ||
                    AheadFilter.haversineMeters(prev, pt) > TRAVERSED_TAIL_MIN_POINT_SPACING_METERS
                ) {
                    preservedTraversedRouteTail.add(pt)
                }
            }
            if (preservedTraversedRouteTail.size > TRAVERSED_TAIL_MAX_POINTS) {
                val compacted = downsamplePoints(preservedTraversedRouteTail, maxPoints = TRAVERSED_TAIL_MAX_POINTS)
                preservedTraversedRouteTail.clear()
                preservedTraversedRouteTail.addAll(compacted)
            }
            preservedTraversedRouteTail.toList()
        }
    }

    internal fun applyPlanForTest(
        plan: OpenRoutePlan,
        isCachedOfflinePlan: Boolean = false,
        previousOriginOverride: LatLngPoint? = null,
        previousPassedIndexOverride: Int? = null
    ) {
        applyPlan(
            plan = plan,
            alternatives = listOf(plan),
            selectedIndex = 0,
            updateFallbackNotice = !isCachedOfflinePlan,
            isCachedOfflinePlan = isCachedOfflinePlan,
            previousOriginOverride = previousOriginOverride,
            previousPassedIndexOverride = previousPassedIndexOverride
        )
        if (isCachedOfflinePlan) {
            cachedOfflineNoticeActive = true
            RadarAppState.updateTrafficSavingsNotice(CACHED_OFFLINE_LABEL)
            RadarAppState.updateNavSdkStatus(
                NavSdkStatus.NAVIGATING,
                "$CACHED_OFFLINE_LABEL • Guiding to ${plan.destination.name}"
            )
        }
    }

    internal fun lastNavCommittedRoadNameForTest(): String? = lastNavCommittedRoadName

    internal fun lastNavCommittedHeadingDegForTest(): Double? = lastNavCommittedHeadingDeg

    internal fun enqueuePendingPrefetchForTest(
        origin: LatLngPoint,
        target: OfflineReturnRouteCache.ReturnRouteTarget
    ) {
        synchronized(prefetchLock) {
            pendingPrefetchBatches.addLast(
                PendingReturnPrefetchBatch(
                    origin = origin,
                    pendingTargets = mutableListOf(target),
                    avoidTolls = false,
                    avoidHighways = false,
                    enqueuedAtMs = System.currentTimeMillis(),
                    sourceTag = "test"
                )
            )
        }
    }

    internal fun clearPendingPrefetchForTest() {
        synchronized(prefetchLock) {
            pendingPrefetchBatches.clear()
        }
        unregisterNetworkCallbackIfIdle()
    }

    internal fun resetDestinationEntranceGuard() {
        destinationEntranceGuardLatched = false
        destinationEntranceExitStartedMs = null
    }

    /**
     * Resets corridor-tracking, road-snap, off-route strike, diverging cooldown, and TBT watchdog
     * latch state cleanly when rerouting onto a parallel/distinct corridor or new destination.
     */
    internal fun resetCorridorAndRerouteLatchState(
        clearRejectedCorridorHistory: Boolean = false,
        clearAlternativeCycleState: Boolean = false,
        clearPendingFirstFixReroute: Boolean = true
    ) {
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        lastRerouteAtMs = 0L
        pendingTimeoutRetryReroute = false
        if (clearPendingFirstFixReroute) {
            pendingFirstFixReroute = false
        }
        resetDestinationEntranceGuard()
        lastMatchedRoutePointIndex = 0
        passedPolylineIndex = 0
        lastValidRoadSnappedPoint = null
        lastObservedLateralMeters = null
        lastMultipathJumpAtMs = 0L
        lastMonotonicRemainingMeters = null
        trackedStepIndex = -1
        stepWatchdog.reset()
        etaStabilizer.reset()
        if (clearRejectedCorridorHistory) {
            clearRejectedCorridors()
        }
        if (clearAlternativeCycleState) {
            clearAlternativeCycleTracking()
        }
    }

    private fun normalizeCorridorName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val withoutTraffic = raw.substringBefore(" • +").substringBefore("+")
        return withoutTraffic
            .lowercase(java.util.Locale.US)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private fun extractCleanCorridorLabel(plan: OpenRoutePlan): String {
        val summaryClean = plan.routeSummary
            .substringBefore(" • +")
            .trim()
            .takeIf { it.isNotBlank() && !it.equals("OSRM route", ignoreCase = true) }
        if (summaryClean != null) return summaryClean
        return plan.steps
            .firstOrNull {
                it.maneuverDirection != ManeuverDirection.DEPART &&
                    it.maneuverDirection != ManeuverDirection.ARRIVE &&
                    it.roadName.isNotBlank()
            }
            ?.roadName
            ?.trim()
            .orEmpty()
    }

    private fun isNonTrivialTurnDirection(direction: ManeuverDirection): Boolean =
        direction != ManeuverDirection.DEPART &&
            direction != ManeuverDirection.ARRIVE &&
            direction != ManeuverDirection.STRAIGHT

    /**
     * Lightweight corridor/first-turn fingerprint for an [OpenRoutePlan]:
     * captures the first non-trivial turn maneuver direction + normalized street name +
     * initial leg bearing bucket in 30° steps (0..11), plus primary corridor name.
     */
    internal fun computeRouteCorridorFingerprint(plan: OpenRoutePlan): String {
        val candidateSteps = plan.steps.filter {
            it.maneuverDirection != ManeuverDirection.DEPART &&
                it.maneuverDirection != ManeuverDirection.ARRIVE
        }
        val firstStep = candidateSteps.firstOrNull()
        val firstNonTrivialStep = when {
            firstStep == null -> null
            isNonTrivialTurnDirection(firstStep.maneuverDirection) -> firstStep
            firstStep.legDistanceMeters < 250 -> {
                candidateSteps.drop(1).firstOrNull { isNonTrivialTurnDirection(it.maneuverDirection) } ?: firstStep
            }
            else -> firstStep
        }
        val turnDir = (firstNonTrivialStep?.maneuverDirection ?: ManeuverDirection.STRAIGHT).name
        val normTurnStreet = normalizeCorridorName(firstNonTrivialStep?.roadName)
        val initialBearingBucket = computeInitialLegBearingBucket30(plan.points)
        val normPrimaryCorridor = normalizeCorridorName(extractCleanCorridorLabel(plan))
        return "$turnDir|$normTurnStreet|$initialBearingBucket|$normPrimaryCorridor"
    }

    private fun computeInitialLegBearingBucket30(points: List<LatLngPoint>): Int {
        if (points.size < 2) return -1
        val start = points.first()
        var target = points[1]
        for (i in 1 until points.size) {
            val pt = points[i]
            val dist = AheadFilter.haversineMeters(start, pt)
            target = pt
            if (dist >= 30.0) break
        }
        val rawBearing = AheadFilter.bearingDegrees(start, target)
        if (!rawBearing.isFinite()) return -1
        val normalized = ((rawBearing % 360.0) + 360.0) % 360.0
        return (((normalized + 15.0) % 360.0) / 30.0).toInt() % 12
    }

    internal fun arePolylinesEquivalent(a: OpenRoutePlan, b: OpenRoutePlan): Boolean {
        if (a === b) return true
        val ptsA = a.points
        val ptsB = b.points
        if (ptsA.isEmpty() || ptsB.isEmpty()) return ptsA.isEmpty() && ptsB.isEmpty()
        if (abs(a.totalDistanceMeters - b.totalDistanceMeters) > 40) return false
        val fractions = doubleArrayOf(0.0, 0.25, 0.5, 0.75, 1.0)
        for (frac in fractions) {
            val idxA = ((ptsA.lastIndex) * frac).roundToInt().coerceIn(0, ptsA.lastIndex)
            val idxB = ((ptsB.lastIndex) * frac).roundToInt().coerceIn(0, ptsB.lastIndex)
            val dist = AheadFilter.haversineMeters(ptsA[idxA], ptsB[idxB])
            if (!dist.isFinite() || dist > 25.0) return false
        }
        return true
    }

    internal fun deduplicateRoutesByPolyline(routes: List<OpenRoutePlan>): List<OpenRoutePlan> {
        if (routes.size <= 1) return routes
        val unique = mutableListOf<OpenRoutePlan>()
        for (candidate in routes) {
            if (unique.none { existing -> arePolylinesEquivalent(existing, candidate) }) {
                unique.add(candidate)
            }
        }
        return unique
    }

    /**
     * Pure-JVM eligibility gate for parallel Enthusiast Driver's Route (`routeType=thrilling`) fetch:
     * requires `twistyEnabled && isInitialPlan && isTomTomActive` and route distance in
     * `5.0..500.0` miles (`8_046.72..804_672.0` m).
     */
    internal fun isEligibleForDriversRoute(
        twistyEnabled: Boolean,
        primaryDistanceMeters: Double,
        isInitialPlan: Boolean,
        isTomTomActive: Boolean
    ): Boolean {
        if (!twistyEnabled || !isInitialPlan || !isTomTomActive) return false
        if (!primaryDistanceMeters.isFinite()) return false
        return primaryDistanceMeters in DRIVERS_ROUTE_MIN_DISTANCE_METERS..DRIVERS_ROUTE_MAX_DISTANCE_METERS
    }

    private fun subsampleRoutePoints(
        points: List<LatLngPoint>,
        maxPoints: Int = 128
    ): List<LatLngPoint> {
        if (points.size <= maxPoints || maxPoints < 2) return points
        val lastIdx = points.lastIndex
        return List(maxPoints) { i ->
            val idx = ((i.toDouble() * lastIdx) / (maxPoints - 1)).roundToInt().coerceIn(0, lastIdx)
            points[idx]
        }
    }

    private fun pointToSegmentMeters(
        point: LatLngPoint,
        segStart: LatLngPoint,
        segEnd: LatLngPoint
    ): Double {
        val refLatRad = Math.toRadians((segStart.lat + segEnd.lat) * 0.5)
        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(refLatRad)).coerceAtLeast(1.0)
        val px = (point.lng - segStart.lng) * metersPerDegLng
        val py = (point.lat - segStart.lat) * metersPerDegLat
        val sx = (segEnd.lng - segStart.lng) * metersPerDegLng
        val sy = (segEnd.lat - segStart.lat) * metersPerDegLat
        val segLenSq = sx * sx + sy * sy
        val t = if (segLenSq <= 1e-6) {
            0.0
        } else {
            ((px * sx + py * sy) / segLenSq).coerceIn(0.0, 1.0)
        }
        val dx = px - t * sx
        val dy = py - t * sy
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * Pure-JVM length-weighted fraction (`0.0..1.0`) of [candidate]'s path whose segment midpoints
     * lie more than [corridorMeters] away from [fastest].
     */
    internal fun computeRoutePathDivergenceRatio(
        fastest: OpenRoutePlan,
        candidate: OpenRoutePlan,
        corridorMeters: Double = DRIVERS_ROUTE_DIVERGENCE_CORRIDOR_METERS
    ): Double {
        val safeCorridorMeters = if (corridorMeters.isFinite() && corridorMeters > 0.0) {
            corridorMeters
        } else {
            DRIVERS_ROUTE_DIVERGENCE_CORRIDOR_METERS
        }
        val fastPts = subsampleRoutePoints(fastest.points, maxPoints = 128)
        val candPts = subsampleRoutePoints(candidate.points, maxPoints = 128)
        if (fastPts.size < 2 || candPts.size < 2) {
            val baseDist = fastest.totalDistanceMeters.coerceAtLeast(1).toDouble()
            return abs(candidate.totalDistanceMeters - fastest.totalDistanceMeters) / baseDist
        }
        var totalCandLen = 0.0
        var divergedLen = 0.0
        for (i in 0 until candPts.lastIndex) {
            val a = candPts[i]
            val b = candPts[i + 1]
            val segLen = AheadFilter.haversineMeters(a, b)
            if (!segLen.isFinite() || segLen <= 0.0) continue
            totalCandLen += segLen
            val mid = LatLngPoint((a.lat + b.lat) * 0.5, (a.lng + b.lng) * 0.5)
            var minDist = Double.POSITIVE_INFINITY
            for (j in 0 until fastPts.lastIndex) {
                val d = pointToSegmentMeters(mid, fastPts[j], fastPts[j + 1])
                if (d < minDist) {
                    minDist = d
                    if (minDist <= safeCorridorMeters) break
                }
            }
            if (minDist > safeCorridorMeters) {
                divergedLen += segLen
            }
        }
        if (totalCandLen <= 0.0) return 0.0
        return (divergedLen / totalCandLen).coerceIn(0.0, 1.0)
    }

    /**
     * Pure-JVM detector returning `true` when [candidatePlan] switches onto a parallel or distinct
     * corridor relative to [previousPlan] (including parallel avenues / frontage roads separated
     * laterally by `>= [minLateralSeparationMeters]`, default `30.0 m`).
     */
    fun isParallelCorridorReroute(
        previousPlan: OpenRoutePlan?,
        candidatePlan: OpenRoutePlan,
        minLateralSeparationMeters: Double = PARALLEL_CORRIDOR_MIN_SEPARATION_METERS,
        minDivergenceRatio: Double = PARALLEL_CORRIDOR_MIN_DIVERGENCE_RATIO
    ): Boolean {
        if (previousPlan == null || previousPlan === candidatePlan) return false
        if (isDirectCorridorPreviewPlan(previousPlan) || isDirectCorridorPreviewPlan(candidatePlan)) {
            return false
        }
        val prevFp = computeRouteCorridorFingerprint(previousPlan)
        val candFp = computeRouteCorridorFingerprint(candidatePlan)
        if (arePolylinesEquivalent(previousPlan, candidatePlan) && prevFp == candFp) {
            return false
        }
        if (prevFp != candFp) return true
        val prevSummary = normalizeCorridorName(extractCleanCorridorLabel(previousPlan))
        val candSummary = normalizeCorridorName(extractCleanCorridorLabel(candidatePlan))
        if (prevSummary.isNotBlank() && candSummary.isNotBlank() && prevSummary != candSummary) {
            return true
        }
        if (previousPlan.points.size >= 2 && candidatePlan.points.size >= 2) {
            val safeSeparation = if (minLateralSeparationMeters.isFinite()) {
                minLateralSeparationMeters.coerceAtLeast(5.0)
            } else {
                PARALLEL_CORRIDOR_MIN_SEPARATION_METERS
            }
            val safeRatio = if (minDivergenceRatio.isFinite()) {
                minDivergenceRatio.coerceIn(0.01, 1.0)
            } else {
                PARALLEL_CORRIDOR_MIN_DIVERGENCE_RATIO
            }
            return computeRoutePathDivergenceRatio(
                fastest = previousPlan,
                candidate = candidatePlan,
                corridorMeters = safeSeparation
            ) >= safeRatio
        }
        return !arePolylinesEquivalent(previousPlan, candidatePlan)
    }

    /**
     * Pure-JVM filter deciding whether a TomTom thrilling alternative should be offered alongside
     * [fastest]:
     * - Rejects duplicates (equivalent polyline geometry, same normalized road summary, or `< 3%`
     *   path divergence from [fastest]).
     * - Enforces [cap]: `extraDurationSec <= fastest.totalDurationSeconds * cap.maxPercentOver`
     *   AND `extraDurationSec <= cap.maxExtraMinutes * 60`.
     */
    internal fun shouldIncludeDriversRouteAlternative(
        fastest: OpenRoutePlan,
        thrilling: OpenRoutePlan,
        cap: TwistyDetourCap
    ): Boolean {
        if (fastest.totalDurationSeconds <= 0 || thrilling.totalDurationSeconds <= 0) return false
        val extraDurationSec = (thrilling.totalDurationSeconds - fastest.totalDurationSeconds).coerceAtLeast(0)
        val maxPercentExtraSec = fastest.totalDurationSeconds * cap.maxPercentOver
        val maxAbsoluteExtraSec = cap.maxExtraMinutes * 60
        if (extraDurationSec.toDouble() > maxPercentExtraSec || extraDurationSec > maxAbsoluteExtraSec) {
            return false
        }
        if (arePolylinesEquivalent(fastest, thrilling)) return false
        val fastestSummary = normalizeCorridorName(extractCleanCorridorLabel(fastest))
        val thrillingSummary = normalizeCorridorName(extractCleanCorridorLabel(thrilling))
        if (fastestSummary.isNotBlank() && fastestSummary == thrillingSummary) {
            return false
        }
        val divergenceRatio = computeRoutePathDivergenceRatio(fastest, thrilling)
        if (divergenceRatio < DRIVERS_ROUTE_MIN_PATH_DIVERGENCE_RATIO) {
            return false
        }
        return true
    }

    private suspend fun awaitAndAttachDriversRouteIfFenced(
        thrillingDeferred: Deferred<OpenRoutePlan?>?,
        requestToken: Long,
        expectedDestinationPlaceId: String,
        primaryPlan: OpenRoutePlan,
        initialRankedPlans: List<OpenRoutePlan>,
        usedOsrmFallback: Boolean,
        twistyEnabled: Boolean,
        detourCap: TwistyDetourCap
    ) {
        if (thrillingDeferred == null) return
        val isTomTomActive = !usedOsrmFallback && !isOsrmFallbackPlan(primaryPlan)
        if (!isEligibleForDriversRoute(
                twistyEnabled = twistyEnabled,
                primaryDistanceMeters = primaryPlan.totalDistanceMeters.toDouble(),
                isInitialPlan = true,
                isTomTomActive = isTomTomActive
            )
        ) {
            thrillingDeferred.cancel()
            return
        }
        val thrillingRaw = runCatching { thrillingDeferred.await() }.getOrNull() ?: return
        if (routeRequestSeq.get() != requestToken ||
            RadarAppState.activeDestination.value?.placeId != expectedDestinationPlaceId
        ) {
            return
        }
        val thrillingTagged = thrillingRaw.copy(isDriversRoute = true)
        if (!shouldIncludeDriversRouteAlternative(
                fastest = primaryPlan,
                thrilling = thrillingTagged,
                cap = detourCap
            )
        ) {
            return
        }
        val currentAlternatives = alternativePlans.ifEmpty { initialRankedPlans }
        if (currentAlternatives.any { existing ->
                existing.isDriversRoute || arePolylinesEquivalent(existing, thrillingTagged)
            }
        ) {
            return
        }
        if (routeRequestSeq.get() != requestToken ||
            RadarAppState.activeDestination.value?.placeId != expectedDestinationPlaceId
        ) {
            return
        }
        val updatedAlternatives = currentAlternatives + thrillingTagged
        alternativePlans = updatedAlternatives
        val clampedSelectedIndex = activeAlternativeIndex.coerceIn(0, updatedAlternatives.lastIndex)
        RadarAppState.updateRouteAlternatives(updatedAlternatives, clampedSelectedIndex)
        val extraMin = ((thrillingTagged.totalDurationSeconds - primaryPlan.totalDurationSeconds + 30) / 60)
            .coerceAtLeast(0)
        val summaryText = thrillingTagged.routeSummary.takeIf { it.isNotBlank() }?.let { " via $it" }.orEmpty()
        RadarAppState.appendLog(
            "NAV",
            "Driver's Route alternative added$summaryText (+${extraMin}m, ${updatedAlternatives.size} routes)"
        )
    }

    internal fun pruneRejectedCorridors(
        nowMs: Long = System.currentTimeMillis(),
        currentOrigin: LatLngPoint? = null
    ) {
        synchronized(rejectedCorridorFingerprints) {
            val iter = rejectedCorridorFingerprints.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                val expiredByAge = (nowMs - entry.rejectedAtMs) > REJECTED_CORRIDOR_TTL_MS ||
                    (nowMs - entry.rejectedAtMs) < 0L
                val expiredByMove = currentOrigin != null &&
                    AheadFilter.haversineMeters(currentOrigin, entry.originCoord) > REJECTED_CORRIDOR_EXPIRE_DISTANCE_METERS
                if (expiredByAge || expiredByMove) {
                    iter.remove()
                }
            }
        }
    }

    internal fun recordRejectedCorridor(
        plan: OpenRoutePlan?,
        origin: LatLngPoint,
        nowMs: Long = System.currentTimeMillis()
    ) {
        pruneRejectedCorridors(nowMs = nowMs, currentOrigin = origin)
        if (plan == null) return
        val fp = computeRouteCorridorFingerprint(plan)
        synchronized(rejectedCorridorFingerprints) {
            rejectedCorridorFingerprints[fp] = RejectedCorridorEntry(
                rejectedAtMs = nowMs,
                originCoord = origin
            )
        }
        if (RadarAppState.routeAlternatives.value.size > 1) {
            RadarAppState.refreshQuickRerouteCandidateDeltaFromCurrentState()
        }
    }

    internal fun isCorridorFingerprintRejected(
        fingerprint: String,
        nowMs: Long = System.currentTimeMillis(),
        currentOrigin: LatLngPoint? = null
    ): Boolean {
        pruneRejectedCorridors(nowMs = nowMs, currentOrigin = currentOrigin)
        return synchronized(rejectedCorridorFingerprints) {
            rejectedCorridorFingerprints.containsKey(fingerprint)
        }
    }

    internal fun clearRejectedCorridors() {
        val hadEntries = synchronized(rejectedCorridorFingerprints) {
            val nonEmpty = rejectedCorridorFingerprints.isNotEmpty()
            rejectedCorridorFingerprints.clear()
            nonEmpty
        }
        if (hadEntries && RadarAppState.routeAlternatives.value.size > 1) {
            RadarAppState.refreshQuickRerouteCandidateDeltaFromCurrentState()
        }
    }

    private fun resolveOriginForRejectedCorridorPruning(nowMs: Long): LatLngPoint? {
        return resolveStrictLiveOrigin(nowMs = nowMs)
            ?: RadarAppState.currentLocation.value
                ?.takeIf { isValidCoordinate(it.latitude, it.longitude) }
                ?.let { LatLngPoint(it.latitude, it.longitude) }
    }

    internal fun resolveNextAlternativeRouteIndex(
        alternatives: List<OpenRoutePlan> = alternativePlans,
        activeIndex: Int = activeAlternativeIndex,
        nowMs: Long = System.currentTimeMillis(),
        currentOrigin: LatLngPoint? = resolveOriginForRejectedCorridorPruning(nowMs)
    ): Int? {
        return QuickRerouteDeltaFormatter.resolveNextCandidateIndex(
            alternatives = alternatives,
            activeIndex = activeIndex,
            isCandidateEligible = { _, candidate ->
                !isCorridorFingerprintRejected(
                    fingerprint = computeRouteCorridorFingerprint(candidate),
                    nowMs = nowMs,
                    currentOrigin = currentOrigin
                )
            }
        )
    }

    internal fun evaluateCandidateDeltaForAlternatives(
        alternatives: List<OpenRoutePlan> = alternativePlans,
        activeIndex: Int = activeAlternativeIndex,
        fallbackBaselineSeconds: Int = 0,
        deadbandMinutes: Int = RadarAppState.settings.value.clampedThinNavEtaDeadbandMinutes,
        nowMs: Long = System.currentTimeMillis(),
        currentOrigin: LatLngPoint? = resolveOriginForRejectedCorridorPruning(nowMs)
    ): QuickRerouteDeltaBadge? {
        return QuickRerouteDeltaFormatter.evaluateNextCandidateDelta(
            alternatives = alternatives,
            activeIndex = activeIndex,
            fallbackBaselineSeconds = fallbackBaselineSeconds,
            deadbandMinutes = deadbandMinutes,
            isCandidateEligible = { _, candidate ->
                !isCorridorFingerprintRejected(
                    fingerprint = computeRouteCorridorFingerprint(candidate),
                    nowMs = nowMs,
                    currentOrigin = currentOrigin
                )
            }
        )
    }

    private fun resetAlternativeCycleTracking(
        fetchedAtMs: Long,
        originCoord: LatLngPoint?,
        selectedIndex: Int
    ) {
        alternativesFetchedAtMs = fetchedAtMs
        alternativesOriginCoord = originCoord
        synchronized(visitedAlternativeIndices) {
            visitedAlternativeIndices.clear()
            if (selectedIndex >= 0) {
                visitedAlternativeIndices.add(selectedIndex)
            }
        }
    }

    private fun clearAlternativeCycleTracking() {
        alternativesFetchedAtMs = 0L
        alternativesOriginCoord = null
        synchronized(visitedAlternativeIndices) {
            visitedAlternativeIndices.clear()
        }
    }

    private fun resolveHealthyCarLocBearingDeg(nowMs: Long = System.currentTimeMillis()): Double? {
        val sample = RadarAppState.carHardwareLocationSample.value ?: return null
        val ageMs = nowMs - sample.updatedAtMs
        if (ageMs < 0L || ageMs > CAR_LOC_HEADING_MAX_AGE_MS) return null
        val loc = sample.location
        if (!loc.hasBearing() || !loc.bearing.isFinite()) return null
        if (loc.hasAccuracy() && (!loc.accuracy.isFinite() || loc.accuracy <= 0f || loc.accuracy > CAR_LOC_HEADING_MAX_ACCURACY_METERS)) {
            return null
        }
        return ((loc.bearing.toDouble() % 360.0) + 360.0) % 360.0
    }

    private fun resolveForwardTravelHeadingDeg(nowMs: Long = System.currentTimeMillis()): Double? {
        val liveLoc = RadarAppState.currentLocation.value
        val liveSpeedMph = when {
            liveLoc != null && liveLoc.hasSpeed() && liveLoc.speed.isFinite() && liveLoc.speed >= 0f ->
                liveLoc.speed.toDouble() * TbtStepWatchdog.MPS_TO_MPH
            else -> RadarAppState.currentSpeedMph.value
        }
        if (liveSpeedMph.isFinite() && liveSpeedMph >= FORWARD_HEADING_MIN_SPEED_MPH) {
            resolveHealthyCarLocBearingDeg(nowMs)?.let { return it }
            if (liveLoc != null &&
                liveLoc.hasBearing() &&
                liveLoc.bearing.isFinite() &&
                liveLoc.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING &&
                (!liveLoc.hasAccuracy() || (liveLoc.accuracy.isFinite() && liveLoc.accuracy <= HEADING_MAX_ACCURACY_METERS))
            ) {
                return ((liveLoc.bearing.toDouble() % 360.0) + 360.0) % 360.0
            }
        }
        lastValidForwardHeadingDeg?.takeIf { it.isFinite() }?.let { return it }
        return resolveHealthyCarLocBearingDeg(nowMs)
    }

    internal fun projectPointAhead(
        origin: LatLngPoint,
        headingDeg: Double,
        distanceMeters: Double = STRAIGHT_AHEAD_PROJECTION_METERS
    ): LatLngPoint {
        val rad = Math.toRadians(headingDeg)
        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(Math.toRadians(origin.lat))).coerceAtLeast(1.0)
        val deltaLat = (cos(rad) * distanceMeters) / metersPerDegLat
        val deltaLng = (sin(rad) * distanceMeters) / metersPerDegLng
        return LatLngPoint(origin.lat + deltaLat, origin.lng + deltaLng)
    }

    internal fun isStraightAheadEtaAcceptable(
        candidateDurationSec: Int,
        baselineRemainingSec: Int
    ): Boolean {
        if (candidateDurationSec <= 0) return false
        if (baselineRemainingSec <= 0) return true
        val maxAllowedSec = max(
            baselineRemainingSec + STRAIGHT_AHEAD_ETA_EXTRA_SECONDS,
            (baselineRemainingSec * STRAIGHT_AHEAD_ETA_MAX_MULTIPLIER).roundToInt()
        )
        return candidateDurationSec <= maxAllowedSec
    }

    internal fun formatQuickCycleStatusMessage(
        plan: OpenRoutePlan,
        index: Int,
        alternatives: List<OpenRoutePlan>,
        cycleDelta: QuickRerouteDeltaBadge? = null
    ): String {
        val total = alternatives.size.coerceAtLeast(1)
        val clampedIdx = index.coerceIn(0, total - 1)
        val corridor = extractCleanCorridorLabel(plan)
        val routePrefix = "Route ${clampedIdx + 1}/$total"
        if (cycleDelta != null) {
            return if (corridor.isNotBlank()) {
                "$routePrefix • via $corridor (${cycleDelta.label})"
            } else {
                "$routePrefix • ${cycleDelta.label}"
            }
        }
        val fastestSec = alternatives.minOfOrNull { it.totalDurationSeconds } ?: plan.totalDurationSeconds
        val deltaMin = ((plan.totalDurationSeconds - fastestSec + 30) / 60).coerceAtLeast(0)
        return when {
            deltaMin == 0 && (clampedIdx == 0 || corridor.isBlank()) -> "$routePrefix • Fastest"
            deltaMin == 0 -> "$routePrefix • via $corridor (Fastest)"
            corridor.isNotBlank() -> "$routePrefix • via $corridor (+$deltaMin min)"
            else -> "$routePrefix • +$deltaMin min"
        }
    }

    private fun publishTransientQuickCycleNotice(
        message: String,
        cycleDelta: QuickRerouteDeltaBadge? = null
    ) {
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, message)
        RadarAppState.updateTrafficSavingsNotice(message)
        RadarAppState.updateQuickRerouteCycleDeltaNotice(cycleDelta)
        quickCycleNoticeDismissJob?.cancel()
        quickCycleNoticeDismissJob = scope.launch {
            delay(QUICK_CYCLE_NOTICE_DURATION_MS)
            if (RadarAppState.trafficSavingsNotice.value == message) {
                RadarAppState.updateTrafficSavingsNotice(null)
            }
            if (cycleDelta != null && RadarAppState.quickRerouteCycleDeltaNotice.value == cycleDelta) {
                RadarAppState.updateQuickRerouteCycleDeltaNotice(null)
            }
        }
    }

    /**
     * Evaluates whether a single location fix qualifies for 2-tick fast off-course detection:
     * - (a) Cross-track distance to the active route polyline `> 45.0` m at speed `>= 5.0` mph, OR
     * - (b) Vehicle heading diverges `>= 50.0°` from the active route segment bearing at speed
     *   `>= 10.0` mph with cross-track distance `> 25.0` m.
     */
    internal fun isFastOffCourseFix(
        crossTrackMeters: Double,
        speedMph: Double,
        vehicleBearingDeg: Double?,
        activeSegmentBearingDeg: Double?
    ): Boolean {
        if (!crossTrackMeters.isFinite() || !speedMph.isFinite()) return false
        if (crossTrackMeters > FAST_OFF_ROUTE_CROSS_TRACK_METERS &&
            speedMph >= FAST_OFF_ROUTE_CROSS_TRACK_MIN_SPEED_MPH
        ) {
            return true
        }
        if (crossTrackMeters > FAST_OFF_ROUTE_HEADING_CROSS_TRACK_METERS &&
            speedMph >= FAST_OFF_ROUTE_HEADING_MIN_SPEED_MPH &&
            vehicleBearingDeg != null && vehicleBearingDeg.isFinite() &&
            activeSegmentBearingDeg != null && activeSegmentBearingDeg.isFinite()
        ) {
            val headingDiff = AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, activeSegmentBearingDeg)
            if (headingDiff >= FAST_OFF_ROUTE_HEADING_DIVERGENCE_DEG) {
                return true
            }
        }
        return false
    }

    /**
     * Returns the minimum auto-reroute cooldown: `5_000L` ms whenever cross-track distance is
     * increasing (actively diverging from the route), otherwise [REROUTE_COOLDOWN_MS] (`8_000L` ms).
     */
    internal fun resolveAutoRerouteCooldownMs(
        currentCrossTrackMeters: Double,
        previousCrossTrackMeters: Double?
    ): Long {
        val isIncreasing = previousCrossTrackMeters != null &&
            previousCrossTrackMeters.isFinite() &&
            currentCrossTrackMeters.isFinite() &&
            currentCrossTrackMeters > previousCrossTrackMeters
        return if (isIncreasing) DIVERGING_REROUTE_COOLDOWN_MS else REROUTE_COOLDOWN_MS
    }

    /**
     * Destination-Entrance Guard: returns `true` (suppress automatic off-route reroutes) once the
     * vehicle enters within `60.0` m (`~200 ft`) of the active destination coordinate along the
     * final approach leg (never latching while passing behind/parallel to the destination with
     * remaining turn maneuvers and along-route distance `> 60.0` m), remaining suppressed until
     * the vehicle moves `> 120.0` m away continuously for `> 15` seconds.
     */
    internal fun evaluateDestinationEntranceGuard(
        distToDestMeters: Double,
        nowMs: Long = System.currentTimeMillis(),
        alongRouteRemainingMeters: Double? = null,
        remainingTurnManeuvers: Int = 0
    ): Boolean {
        if (!distToDestMeters.isFinite()) return destinationEntranceGuardLatched
        val blockedByRemainingTurnsAlongRoute = remainingTurnManeuvers > 0 &&
            alongRouteRemainingMeters != null &&
            alongRouteRemainingMeters.isFinite() &&
            alongRouteRemainingMeters > DESTINATION_ENTRANCE_GUARD_RADIUS_METERS
        if (distToDestMeters <= DESTINATION_ENTRANCE_GUARD_RADIUS_METERS && !blockedByRemainingTurnsAlongRoute) {
            destinationEntranceGuardLatched = true
            destinationEntranceExitStartedMs = null
            return true
        }
        if (!destinationEntranceGuardLatched) {
            return false
        }
        if (distToDestMeters > DESTINATION_ENTRANCE_EXIT_RADIUS_METERS) {
            val exitStart = destinationEntranceExitStartedMs
            if (exitStart == null) {
                destinationEntranceExitStartedMs = nowMs
                return true
            }
            if ((nowMs - exitStart) > DESTINATION_ENTRANCE_EXIT_HOLD_MS) {
                destinationEntranceGuardLatched = false
                destinationEntranceExitStartedMs = null
                return false
            }
            return true
        }
        // Still maneuvering between 60m and 120m of the destination entrance; reset exit timer
        destinationEntranceExitStartedMs = null
        return true
    }

    internal data class ResolvedRoutingOrigin(
        val point: LatLngPoint,
        val usedDeadZoneFallback: Boolean,
        val fallbackReason: String? = null
    )

    fun initializeWithActivity(activity: Activity, onReady: (() -> Unit)? = null) {
        initializeInBackground(activity.application)
        onReady?.invoke()
    }

    fun initializeInBackground(application: Application) {
        appContext = application
        val hasKey = MapsConfig.hasConfiguredTomTomKey()
        val statusLabel = if (hasKey) {
            "TomTom Navigation Ready"
        } else {
            "OpenMaps Ready (OSRM)"
        }
        val hasActiveDestination = RadarAppState.activeDestination.value != null
        if (!initialized) {
            initialized = true
            if (!hasActiveDestination) {
                RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, statusLabel)
            }
            RadarAppState.appendLog("NAV", statusLabel, isWarning = false)
        } else if (!hasActiveDestination &&
            RadarAppState.navSdkStatus.value != NavSdkStatus.READY
        ) {
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, statusLabel)
        }
    }

    private fun isSimulationActive(): Boolean =
        RadarAppState.isSimulationLoopActive.value ||
            SelfModeDriveReplayEngine.isRunning.value ||
            SelfModeDriveReplayEngine.isSyntheticReplayActive()

    private fun isValidCoordinate(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)

    internal fun isLiveLocationFreshAndAccurate(
        location: Location?,
        nowMs: Long = System.currentTimeMillis(),
        isDeadReckoningActive: Boolean = RadarAppState.deadReckoningState.value.isActive,
        isGpsLost: Boolean = RadarAppState.gpsLossMuteState.value.isGpsLost
    ): Boolean {
        if (location == null) return false
        if (isDeadReckoningActive || isGpsLost) return false
        if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) return false
        if (!isValidCoordinate(location.latitude, location.longitude)) return false
        if (location.hasAccuracy()) {
            val acc = location.accuracy
            if (!acc.isFinite() || acc <= 0f || acc > DEAD_ZONE_MAX_ACCURACY_METERS) {
                return false
            }
        }
        val fixTimeMs = location.time
        if (fixTimeMs > 0L && (nowMs - fixTimeMs) > DEAD_ZONE_STALE_FIX_MS) {
            return false
        }
        return true
    }

    private fun isValidLiveGnssFixForReroute(location: Location): Boolean {
        return isLiveLocationFreshAndAccurate(location)
    }

    internal fun isSingleTickMultipathOrLateralJump(
        previousPoint: LatLngPoint?,
        currentPoint: LatLngPoint,
        elapsedMs: Long,
        speedMph: Double,
        previousLateralMeters: Double? = null,
        currentLateralMeters: Double? = null
    ): Boolean {
        if (previousLateralMeters != null && currentLateralMeters != null &&
            previousLateralMeters.isFinite() && currentLateralMeters.isFinite() &&
            abs(currentLateralMeters - previousLateralMeters) > MULTIPATH_JUMP_METERS
        ) {
            return true
        }
        if (previousPoint != null && elapsedMs in 1L..2_500L) {
            val rawJumpMeters = AheadFilter.haversineMeters(previousPoint, currentPoint)
            val safeSpeedMps = if (speedMph.isFinite() && speedMph > 0.0) {
                speedMph / TbtStepWatchdog.MPS_TO_MPH
            } else {
                0.0
            }
            val plausibleTravelMeters = safeSpeedMps * (elapsedMs / 1000.0)
            if (rawJumpMeters > MULTIPATH_JUMP_METERS &&
                (rawJumpMeters - plausibleTravelMeters) > MULTIPATH_JUMP_METERS
            ) {
                return true
            }
        }
        return false
    }

    private fun recordHeadingSample(
        bearingDeg: Double,
        nowMs: Long,
        locationTimeMs: Long = 0L
    ) {
        if (!bearingDeg.isFinite()) return
        val normalized = ((bearingDeg % 360.0) + 360.0) % 360.0
        synchronized(recentHeadingSamples) {
            while (recentHeadingSamples.isNotEmpty() &&
                (nowMs - recentHeadingSamples.first().timestampMs) > HEADING_VARIANCE_WINDOW_MS
            ) {
                recentHeadingSamples.removeFirst()
            }
            recentHeadingSamples.addLast(
                HeadingSample(
                    timestampMs = nowMs,
                    bearingDeg = normalized,
                    locationTimeMs = locationTimeMs
                )
            )
            while (recentHeadingSamples.size > HEADING_VARIANCE_MAX_SAMPLES) {
                recentHeadingSamples.removeFirst()
            }
        }
    }

    private fun clearHeadingSamples() {
        synchronized(recentHeadingSamples) {
            recentHeadingSamples.clear()
        }
    }

    private fun circularHeadingDeltaDeg(a: Double, b: Double): Double {
        val diff = abs(a - b) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /**
     * Returns the maximum pairwise circular bearing spread across recent live GPS samples
     * within [HEADING_VARIANCE_WINDOW_MS] (0.0 when fewer than 2 samples exist).
     */
    internal fun computeRecentHeadingVarianceDeg(nowMs: Long = System.currentTimeMillis()): Double {
        val snapshot = synchronized(recentHeadingSamples) {
            while (recentHeadingSamples.isNotEmpty() &&
                (nowMs - recentHeadingSamples.first().timestampMs) > HEADING_VARIANCE_WINDOW_MS
            ) {
                recentHeadingSamples.removeFirst()
            }
            recentHeadingSamples.toList()
        }
        if (snapshot.size < 2) return 0.0
        var maxSpread = 0.0
        for (i in 0 until snapshot.lastIndex) {
            for (j in i + 1 until snapshot.size) {
                val delta = circularHeadingDeltaDeg(snapshot[i].bearingDeg, snapshot[j].bearingDeg)
                if (delta > maxSpread) maxSpread = delta
            }
        }
        return maxSpread
    }

    /**
     * Returns true ONLY when at least two consecutive recent GPS bearings exist and agree within
     * [HEADING_CONSECUTIVE_AGREEMENT_MAX_DEG] (`<= 25°`).
     */
    internal fun hasStableConsecutiveBearings(
        currentBearingDeg: Double,
        currentLocationTimeMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!currentBearingDeg.isFinite()) return false
        val normalizedCurrent = ((currentBearingDeg % 360.0) + 360.0) % 360.0
        val snapshot = synchronized(recentHeadingSamples) {
            while (recentHeadingSamples.isNotEmpty() &&
                (nowMs - recentHeadingSamples.first().timestampMs) > HEADING_VARIANCE_WINDOW_MS
            ) {
                recentHeadingSamples.removeFirst()
            }
            recentHeadingSamples.toList()
        }
        if (snapshot.isEmpty()) return false
        if (snapshot.size == 1) {
            val only = snapshot.first()
            // If the single recorded sample is this exact same fix, we do not yet have two consecutive bearings.
            if (currentLocationTimeMs > 0L && only.locationTimeMs > 0L && only.locationTimeMs == currentLocationTimeMs) {
                return false
            }
            return circularHeadingDeltaDeg(only.bearingDeg, normalizedCurrent) <= HEADING_CONSECUTIVE_AGREEMENT_MAX_DEG
        }
        val latest = snapshot.last()
        val previous = snapshot[snapshot.lastIndex - 1]
        val isSameAsLatest = currentLocationTimeMs > 0L &&
            latest.locationTimeMs > 0L &&
            latest.locationTimeMs == currentLocationTimeMs
        return if (isSameAsLatest) {
            circularHeadingDeltaDeg(previous.bearingDeg, latest.bearingDeg) <= HEADING_CONSECUTIVE_AGREEMENT_MAX_DEG
        } else {
            circularHeadingDeltaDeg(latest.bearingDeg, normalizedCurrent) <= HEADING_CONSECUTIVE_AGREEMENT_MAX_DEG
        }
    }

    /**
     * Returns a sanitized integer heading (`0..359`) for TomTom `vehicleHeading`, or `null` (omit)
     * whenever speed `< 10.0 mph`, GNSS `accuracy > 40m`, the last two consecutive GPS bearings
     * diverge by `> 25°`, GPS is stale (`> 5s`) / dead-reckoning / lost, or a recent multipath
     * jump occurred.
     */
    internal fun resolveSanitizedVehicleHeadingDeg(
        location: Location? = RadarAppState.currentLocation.value,
        speedMph: Double? = null,
        isDeadReckoningActive: Boolean = RadarAppState.deadReckoningState.value.isActive,
        isGpsLost: Boolean = RadarAppState.gpsLossMuteState.value.isGpsLost,
        recentMultipathJump: Boolean = (System.currentTimeMillis() - lastMultipathJumpAtMs) in 0L..MULTIPATH_JUMP_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int? {
        if (location == null) return null
        if (isDeadReckoningActive || isGpsLost || recentMultipathJump) return null
        if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) return null
        if (!isValidCoordinate(location.latitude, location.longitude)) return null
        if (location.hasAccuracy()) {
            val acc = location.accuracy
            if (!acc.isFinite() || acc <= 0f || acc > HEADING_MAX_ACCURACY_METERS) {
                return null
            }
        }
        val fixTimeMs = location.time
        if (fixTimeMs > 0L && (nowMs - fixTimeMs) > DEAD_ZONE_STALE_FIX_MS) {
            return null
        }
        if (!location.hasBearing()) return null
        val rawBearing = location.bearing.toDouble()
        if (!rawBearing.isFinite()) return null
        val resolvedSpeedMph = speedMph ?: if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f) {
            location.speed.toDouble() * TbtStepWatchdog.MPS_TO_MPH
        } else {
            RadarAppState.currentSpeedMph.value
        }
        if (!resolvedSpeedMph.isFinite() || resolvedSpeedMph < HEADING_MIN_SPEED_MPH) return null
        if (!hasStableConsecutiveBearings(rawBearing, fixTimeMs, nowMs)) return null
        return ((rawBearing.roundToInt() % 360) + 360) % 360
    }

    /**
     * Single Strict Live-Origin Resolver used by BOTH manual reroutes (`reroute()` /
     * `recalculateRoute()` / `requestDetourRoute()`) and automatic off-route recalculations
     * (`triggerOffRouteRecalculation(...)`) whenever an active destination is set:
     *
     * - Priority 1: `RadarAppState.currentLocation.value` if finite and non-zero (accepting up to
     *   `100m` accuracy so a live intersection fix is never replaced by a stale start/home point).
     * - Priority 2: Active dead-reckoned / interpolated vehicle coordinate if GNSS briefly drops.
     * - Priority 3: `lastValidRoadSnappedPoint` ONLY if within `150m` of the latest raw GNSS coordinate.
     *
     * NEVER falls back to `tripStartOrigin`, saved Home, or `settings.lastValidGpsLat/Lng`.
     */
    internal fun resolveStrictLiveOrigin(
        preferredOrigin: LatLngPoint? = null,
        nowMs: Long = System.currentTimeMillis()
    ): LatLngPoint? {
        val liveLoc = RadarAppState.currentLocation.value
        val isDrActive = RadarAppState.deadReckoningState.value.isActive
        val isGpsLost = RadarAppState.gpsLossMuteState.value.isGpsLost

        // Priority 1: Live GNSS fix from RadarAppState.currentLocation.value (up to 100m accuracy)
        if (liveLoc != null &&
            !isDrActive &&
            !isGpsLost &&
            liveLoc.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING &&
            isValidCoordinate(liveLoc.latitude, liveLoc.longitude)
        ) {
            val accOk = !liveLoc.hasAccuracy() ||
                (liveLoc.accuracy.isFinite() && liveLoc.accuracy > 0f && liveLoc.accuracy <= STRICT_LIVE_ORIGIN_MAX_ACCURACY_METERS)
            if (accOk) {
                return LatLngPoint(liveLoc.latitude, liveLoc.longitude)
            }
        }

        // Priority 2: Active dead-reckoned / interpolated vehicle coordinate if GNSS briefly drops
        if (isDrActive || liveLoc?.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) {
            if (liveLoc != null && isValidCoordinate(liveLoc.latitude, liveLoc.longitude)) {
                return LatLngPoint(liveLoc.latitude, liveLoc.longitude)
            }
            lastDeadReckonedPoint?.takeIf { pt ->
                isValidCoordinate(pt.lat, pt.lng) && (nowMs - lastDeadReckonedTimeMs) in 0L..DEAD_RECKONING_ORIGIN_MAX_AGE_MS
            }?.let { return it }
            RadarAppState.deadReckoningPreviewPath.value.firstOrNull()?.takeIf {
                isValidCoordinate(it.lat, it.lng)
            }?.let { return it }
        } else if (isGpsLost) {
            lastDeadReckonedPoint?.takeIf { pt ->
                isValidCoordinate(pt.lat, pt.lng) && (nowMs - lastDeadReckonedTimeMs) in 0L..DEAD_RECKONING_ORIGIN_MAX_AGE_MS
            }?.let { return it }
            RadarAppState.deadReckoningPreviewPath.value.firstOrNull()?.takeIf {
                isValidCoordinate(it.lat, it.lng)
            }?.let { return it }
        }

        val latestRawGnss = lastObservedRawFixPoint?.takeIf { isValidCoordinate(it.lat, it.lng) }
            ?: liveLoc?.takeIf {
                it.provider != TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING &&
                    isValidCoordinate(it.latitude, it.longitude)
            }?.let { LatLngPoint(it.latitude, it.longitude) }

        // Priority 3: lastValidRoadSnappedPoint ONLY if within 150m of the latest raw GNSS coordinate
        val snapped = lastValidRoadSnappedPoint?.takeIf { isValidCoordinate(it.lat, it.lng) }
        if (snapped != null &&
            latestRawGnss != null &&
            AheadFilter.haversineMeters(snapped, latestRawGnss) <= STRICT_SNAPPED_FALLBACK_MAX_RAW_DRIFT_METERS
        ) {
            return snapped
        }

        // Allow caller-supplied live tick origin ONLY if verified against the fresh raw GNSS tick
        if (preferredOrigin != null &&
            isValidCoordinate(preferredOrigin.lat, preferredOrigin.lng) &&
            latestRawGnss != null &&
            (nowMs - lastObservedRawFixTimeMs) in 0L..DEAD_ZONE_STALE_FIX_MS &&
            AheadFilter.haversineMeters(preferredOrigin, latestRawGnss) <= 5.0
        ) {
            return preferredOrigin
        }

        return null
    }

    /**
     * Delegates to [resolveStrictLiveOrigin] so automatic off-route recalculations never fall back
     * to `tripStartOrigin`, saved Home, or `settings.lastValidGpsLat/Lng`.
     */
    internal fun resolveLiveOriginForOffRouteRecalculation(
        preferredOrigin: LatLngPoint? = null,
        nowMs: Long = System.currentTimeMillis()
    ): LatLngPoint? = resolveStrictLiveOrigin(preferredOrigin = preferredOrigin, nowMs = nowMs)

    private fun isNetworkConnected(): Boolean {
        val ctx = appContext ?: return true
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching true
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    /**
     * Checks whether an active or callback-tracked network currently holds both
     * [NetworkCapabilities.NET_CAPABILITY_INTERNET] and
     * [NetworkCapabilities.NET_CAPABILITY_VALIDATED], preventing dead retries on unvalidated
     * underground garage LTE or wireless Android Auto local Wi-Fi.
     */
    internal fun isValidatedInternetConnected(): Boolean {
        val trackedValidated = synchronized(networkCallbackLock) {
            validatedNetworks.values.any { it }
        }
        if (trackedValidated) return true
        val ctx = appContext ?: return false
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching false
            val active = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.getOrDefault(false)
    }

    private fun createValidatedNetworkCallback(): ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                val isValidated =
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val transitionedToValidated = synchronized(networkCallbackLock) {
                    val previous = validatedNetworks[network]
                    validatedNetworks[network] = isValidated
                    previous != true && isValidated
                }
                if (transitionedToValidated) {
                    onValidatedNetworkBecameAvailable()
                }
            }

            override fun onLost(network: Network) {
                synchronized(networkCallbackLock) {
                    validatedNetworks.remove(network)
                }
            }
        }

    private fun ensureNetworkCallbackRegisteredIfNeeded() {
        val needsCallback = hasPendingReturnRoutePrefetch() ||
            _isUsingCachedOfflineRoute.value ||
            pendingOutdoorMultiRouteUpgrade
        if (!needsCallback) {
            unregisterNetworkCallbackIfIdle()
            return
        }
        val ctx = appContext ?: return
        synchronized(networkCallbackLock) {
            if (registeredNetworkCallback != null) return
            val cm = runCatching {
                ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            }.getOrNull() ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val callback = createValidatedNetworkCallback()
            runCatching {
                cm.registerNetworkCallback(request, callback)
                registeredConnectivityManager = cm
                registeredNetworkCallback = callback
            }.onFailure {
                validatedNetworks.clear()
                registeredConnectivityManager = null
                registeredNetworkCallback = null
            }
        }
    }

    private fun unregisterNetworkCallbackIfIdle() {
        if (hasPendingReturnRoutePrefetch() ||
            _isUsingCachedOfflineRoute.value ||
            pendingOutdoorMultiRouteUpgrade
        ) {
            return
        }
        prefetchBackoffJob?.cancel()
        prefetchBackoffJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        cancelCachedOfflineUpgradeJobs()
        unregisterNetworkCallbackInternal()
    }

    private fun unregisterNetworkCallbackInternal() {
        val (cm, callback) = synchronized(networkCallbackLock) {
            val existingCm = registeredConnectivityManager
            val existingCb = registeredNetworkCallback
            registeredConnectivityManager = null
            registeredNetworkCallback = null
            validatedNetworks.clear()
            existingCm to existingCb
        }
        if (cm != null && callback != null) {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    /**
     * Cancels all pending return-route pre-fetch retry jobs, live-upgrade loops, debounce timers,
     * and unregisters [ConnectivityManager.NetworkCallback] cleanly (called on service `onDestroy()`
     * and [cleanup]).
     */
    fun shutdownOfflineReturnRoutePrefetch() {
        synchronized(prefetchLock) {
            pendingPrefetchBatches.clear()
        }
        prefetchBackoffAttempt = 0
        prefetchBackoffJob?.cancel()
        prefetchBackoffJob = null
        networkDebounceJob?.cancel()
        networkDebounceJob = null
        cancelCachedOfflineUpgradeJobs()
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        prefetchDrainInFlight.set(false)
        lastCachedOfflineUpgradeAttemptMs = 0L
        clearCachedOfflineRouteState(unregisterIfIdle = false)
        unregisterNetworkCallbackInternal()
    }

    private fun onValidatedNetworkBecameAvailable() {
        if (!hasPendingReturnRoutePrefetch() &&
            !_isUsingCachedOfflineRoute.value &&
            !pendingOutdoorMultiRouteUpgrade
        ) {
            unregisterNetworkCallbackIfIdle()
            return
        }
        networkDebounceJob?.cancel()
        networkDebounceJob = scope.launch {
            delay(PREFETCH_NETWORK_DEBOUNCE_MS)
            if (!isActive) return@launch
            if (!isValidatedInternetConnected()) return@launch
            // Cached-offline / outdoor multi-route upgrades are gated by OutdoorMultiRouteUpgradeGate
            // (4s continuous live non-DR GNSS <= 35m + validated internet) inside onLocationUpdated.
            if (hasPendingReturnRoutePrefetch()) {
                prefetchBackoffAttempt = 0
                prefetchBackoffJob?.cancel()
                prefetchBackoffJob = null
                drainPendingPrefetchQueueAsync(trigger = "validated_network")
            }
        }
    }

    /**
     * Enqueues deduplicated road-snapped return-route pre-fetches from [origin] to up to 5 targets
     * (`lastTripOrigin`, `Home`, `Work`, top Favorites), skipping targets `< 400 m` from [origin],
     * within `250 m` of a higher-priority target, or already backed by a `< 6 h` fresh cache entry
     * within `150 m`. Failed targets remain queued with validated-network + capped backoff retry
     * until they succeed or the service shuts down.
     */
    fun enqueueReturnRoutePrefetch(
        origin: LatLngPoint,
        lastTripOrigin: LatLngPoint? = null,
        favorites: List<com.example.state.FavoriteDestination> = RadarAppState.favoriteDestinations.value,
        sourceTag: String = "prefetch"
    ) {
        if (isSimulationActive()) return
        if (!isValidCoordinate(origin.lat, origin.lng)) return
        val cache = getOfflineReturnRouteCache() ?: return

        val nowMs = System.currentTimeMillis()
        val candidateTargets = OfflineReturnRouteCache.buildReturnTargets(
            origin = origin,
            lastTripOrigin = lastTripOrigin,
            favorites = favorites
        )
        if (candidateTargets.isEmpty()) {
            unregisterNetworkCallbackIfIdle()
            return
        }

        val uncachedTargets = candidateTargets.filterNot { target ->
            cache.hasFreshCachedRoute(
                origin = origin,
                target = target.toLatLngPoint(),
                nowMs = nowMs
            )
        }
        if (uncachedTargets.isEmpty()) {
            RadarAppState.appendLog(
                "RETURN-CACHE",
                "Skipped pre-fetch ($sourceTag) — all ${candidateTargets.size} return target(s) fresh (<6h)"
            )
            unregisterNetworkCallbackIfIdle()
            return
        }

        val settings = RadarAppState.settings.value
        synchronized(prefetchLock) {
            pendingPrefetchBatches.removeAll { existing ->
                AheadFilter.haversineMeters(existing.origin, origin) <=
                    OfflineReturnRouteCache.FRESH_PREFETCH_ORIGIN_RADIUS_METERS
            }
            pendingPrefetchBatches.addLast(
                PendingReturnPrefetchBatch(
                    origin = origin,
                    pendingTargets = uncachedTargets.toMutableList(),
                    avoidTolls = settings.avoidTolls,
                    avoidHighways = settings.avoidHighways,
                    enqueuedAtMs = nowMs,
                    sourceTag = sourceTag
                )
            )
            while (pendingPrefetchBatches.size > MAX_PENDING_PREFETCH_BATCHES) {
                pendingPrefetchBatches.removeFirst()
            }
        }

        prefetchBackoffAttempt = 0
        prefetchBackoffJob?.cancel()
        prefetchBackoffJob = null
        ensureNetworkCallbackRegisteredIfNeeded()
        RadarAppState.appendLog(
            "RETURN-CACHE",
            "Queued ${uncachedTargets.size} return route(s) ($sourceTag)"
        )
        drainPendingPrefetchQueueAsync(trigger = sourceTag)
    }

    private fun drainPendingPrefetchQueueAsync(trigger: String) {
        if (!hasPendingReturnRoutePrefetch()) {
            unregisterNetworkCallbackIfIdle()
            return
        }
        if (!prefetchDrainInFlight.compareAndSet(false, true)) {
            return
        }
        scope.launch {
            var anySucceeded = false
            var anyFailed = false
            var deferredForForeground = false
            try {
                if (isSimulationActive()) return@launch
                val cache = getOfflineReturnRouteCache() ?: return@launch

                if (rerouteInFlight) {
                    deferredForForeground = true
                    return@launch
                }
                if (!isValidatedInternetConnected()) {
                    anyFailed = true
                    return@launch
                }

                while (isActive && !isSimulationActive()) {
                    if (rerouteInFlight) {
                        deferredForForeground = true
                        break
                    }
                    if (!isValidatedInternetConnected()) {
                        anyFailed = true
                        break
                    }

                    val nextItem: Pair<PendingReturnPrefetchBatch, OfflineReturnRouteCache.ReturnRouteTarget>? =
                        synchronized(prefetchLock) {
                            while (pendingPrefetchBatches.isNotEmpty() &&
                                pendingPrefetchBatches.first().pendingTargets.isEmpty()
                            ) {
                                pendingPrefetchBatches.removeFirst()
                            }
                            val batch = pendingPrefetchBatches.firstOrNull()
                            val target = batch?.pendingTargets?.firstOrNull()
                            if (batch != null && target != null) batch to target else null
                        }
                    if (nextItem == null) break

                    val (batch, target) = nextItem
                    val checkNowMs = System.currentTimeMillis()
                    if (cache.hasFreshCachedRoute(
                            origin = batch.origin,
                            target = target.toLatLngPoint(),
                            nowMs = checkNowMs
                        )
                    ) {
                        synchronized(prefetchLock) {
                            batch.pendingTargets.remove(target)
                            if (batch.pendingTargets.isEmpty()) {
                                pendingPrefetchBatches.remove(batch)
                            }
                        }
                        continue
                    }

                    val outcome = withTimeoutOrNull(ROUTE_REQUEST_TIMEOUT_MS) {
                        MapProviderRegistry.routingProvider.fetchRoutesSuspend(
                            origin = batch.origin,
                            destination = target.toRouteDestination(),
                            waypoint = null,
                            avoidTolls = batch.avoidTolls,
                            avoidHighways = batch.avoidHighways,
                            vehicleHeadingDeg = null,
                            maxAlternatives = 0,
                            timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                        )
                    }

                    val validPlan = outcome?.routes
                        ?.let { routes ->
                            val attached = filterAttachedRoutes(routes, batch.origin)
                            TomTomRoutingClient.rankRoutesAntiDetour(attached)
                        }
                        ?.firstOrNull { it.points.size >= 2 }

                    if (validPlan != null) {
                        cache.putFromPlan(
                            origin = batch.origin,
                            target = target,
                            plan = validPlan,
                            cachedAtMs = System.currentTimeMillis()
                        )
                        synchronized(prefetchLock) {
                            batch.pendingTargets.remove(target)
                            if (batch.pendingTargets.isEmpty()) {
                                pendingPrefetchBatches.remove(batch)
                            }
                        }
                        anySucceeded = true
                    } else {
                        anyFailed = true
                        // Move failed target to back of its batch so other targets aren't starved on next pass
                        synchronized(prefetchLock) {
                            if (batch.pendingTargets.remove(target)) {
                                batch.pendingTargets.add(target)
                            }
                        }
                        // Stop current pass on offline/timeout so we respect gentle capped backoff
                        if (outcome == null || outcome.networkError || outcome.timedOut || !isValidatedInternetConnected()) {
                            break
                        }
                    }
                }
            } finally {
                prefetchDrainInFlight.set(false)
                val remainingCount = pendingReturnRoutePrefetchTargetCount()
                if (remainingCount > 0) {
                    ensureNetworkCallbackRegisteredIfNeeded()
                    if (deferredForForeground) {
                        schedulePrefetchBackoffRetry(delayOverrideMs = CACHED_OFFLINE_LIVE_UPGRADE_INTERVAL_MS)
                    } else if (anyFailed || !anySucceeded) {
                        schedulePrefetchBackoffRetry()
                    } else {
                        prefetchBackoffAttempt = 0
                        schedulePrefetchBackoffRetry()
                    }
                } else {
                    prefetchBackoffAttempt = 0
                    prefetchBackoffJob?.cancel()
                    prefetchBackoffJob = null
                    if (anySucceeded) {
                        RadarAppState.appendLog(
                            "RETURN-CACHE",
                            "Return-route pre-fetch queue complete ($trigger)"
                        )
                    }
                    unregisterNetworkCallbackIfIdle()
                }
            }
        }
    }

    private fun schedulePrefetchBackoffRetry(delayOverrideMs: Long? = null) {
        if (!hasPendingReturnRoutePrefetch()) {
            unregisterNetworkCallbackIfIdle()
            return
        }
        val backoffDelayMs = delayOverrideMs ?: run {
            val idx = prefetchBackoffAttempt.coerceIn(0, PREFETCH_BACKOFF_SCHEDULE_MS.lastIndex)
            prefetchBackoffAttempt = (prefetchBackoffAttempt + 1).coerceAtMost(PREFETCH_BACKOFF_SCHEDULE_MS.lastIndex)
            PREFETCH_BACKOFF_SCHEDULE_MS[idx]
        }
        prefetchBackoffJob?.cancel()
        prefetchBackoffJob = scope.launch {
            delay(backoffDelayMs)
            if (!isActive || !hasPendingReturnRoutePrefetch()) return@launch
            drainPendingPrefetchQueueAsync(trigger = "backoff_${backoffDelayMs / 1000L}s")
        }
    }

    internal fun resolveReturnOriginForDestination(
        destination: RouteDestination,
        favorites: List<com.example.state.FavoriteDestination> = RadarAppState.favoriteDestinations.value
    ): LatLngPoint {
        val resolved = resolveDestinationWithFavoriteEntrancePin(destination, favorites)
        return LatLngPoint(resolved.lat, resolved.lng)
    }

    private fun resolveCandidateOriginsForCachedLookup(primaryOrigin: LatLngPoint): List<LatLngPoint> {
        val anchors = mutableListOf<LatLngPoint>()
        fun addUnique(pt: LatLngPoint?) {
            if (pt == null || !isValidCoordinate(pt.lat, pt.lng)) return
            if (anchors.none { AheadFilter.haversineMeters(it, pt) < 1.0 }) {
                anchors.add(pt)
            }
        }
        addUnique(primaryOrigin)
        val activeProfile = RadarAppState.activeVehicleProfile.value
        val parkedPin = RadarAppState.getParkedVehiclePin(activeProfile.id)
        if (parkedPin != null && parkedPin.isValid()) {
            addUnique(LatLngPoint(parkedPin.lat, parkedPin.lon))
        }
        addUnique(lastValidRoadSnappedPoint)
        val refAnchors = anchors.toList()
        val favorites = RadarAppState.favoriteDestinations.value
        for (fav in favorites) {
            if (!fav.hasEntrancePin) continue
            val entrancePt = LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)
            val favDestPt = LatLngPoint(fav.destination.lat, fav.destination.lng)
            val isNearAnchor = refAnchors.any { anchor ->
                AheadFilter.haversineMeters(anchor, entrancePt) <= CACHED_LOOKUP_ENTRANCE_ORIGIN_MATCH_RADIUS_METERS ||
                    AheadFilter.haversineMeters(anchor, favDestPt) <= CACHED_LOOKUP_ENTRANCE_ORIGIN_MATCH_RADIUS_METERS
            }
            if (isNearAnchor) {
                addUnique(entrancePt)
            }
        }
        return anchors
    }

    private fun isDirectCorridorPreviewPlan(plan: OpenRoutePlan?): Boolean {
        if (plan == null) return false
        return plan.steps.size <= 1 &&
            plan.steps.firstOrNull()?.instruction?.startsWith("Proceed toward ") == true &&
            !plan.routingProvider.equals(CACHED_OFFLINE_LABEL, ignoreCase = true)
    }

    private fun tryActivateCachedOfflineRoute(
        origin: LatLngPoint,
        destination: RouteDestination,
        requestToken: Long
    ): Boolean {
        if (routeRequestSeq.get() != requestToken ||
            RadarAppState.activeDestination.value?.placeId != destination.placeId
        ) {
            return false
        }
        val cache = getOfflineReturnRouteCache() ?: return false
        val candidateOrigins = resolveCandidateOriginsForCachedLookup(origin)
        val destPt = LatLngPoint(destination.lat, destination.lng)
        val matched = cache.findMatchingCachedRoute(
            candidateOrigins = candidateOrigins,
            destination = destPt,
            nowMs = System.currentTimeMillis()
        ) ?: return false

        val cachedPlan = matched.toOfflineOpenRoutePlan(requestedDestination = destination)
        applyPlan(
            plan = cachedPlan,
            alternatives = listOf(cachedPlan),
            selectedIndex = 0,
            usedOsrmFallback = false,
            fallbackReason = null,
            updateFallbackNotice = true,
            preserveCycleState = false,
            isCachedOfflinePlan = true
        )
        pendingTimeoutRetryReroute = true
        pendingOutdoorMultiRouteUpgrade = true
        outdoorUpgradeGate.reset()
        outdoorUpgradeBackoffAttempt = 0
        cachedOfflineNoticeActive = true
        RadarAppState.updateTrafficSavingsNotice(CACHED_OFFLINE_LABEL)
        RadarAppState.updateNavSdkStatus(
            NavSdkStatus.NAVIGATING,
            "$CACHED_OFFLINE_LABEL • Guiding to ${destination.name}"
        )
        RadarAppState.appendLog(
            "RETURN-CACHE",
            "Loaded $CACHED_OFFLINE_LABEL return route -> ${destination.name} (${cachedPlan.points.size} pts, ${cachedPlan.steps.size} steps); armed 4s outdoor multi-route upgrade"
        )
        ensureNetworkCallbackRegisteredIfNeeded()
        return true
    }

    private fun clearCachedOfflineRouteState(
        restoreNavStatusMessage: String? = null,
        unregisterIfIdle: Boolean = true
    ) {
        val wasCached = _isUsingCachedOfflineRoute.value
        _isUsingCachedOfflineRoute.value = false
        cancelCachedOfflineUpgradeJobs()
        if (wasCached ||
            cachedOfflineNoticeActive ||
            RadarAppState.trafficSavingsNotice.value == CACHED_OFFLINE_LABEL
        ) {
            cachedOfflineNoticeActive = false
            if (RadarAppState.trafficSavingsNotice.value == CACHED_OFFLINE_LABEL) {
                RadarAppState.updateTrafficSavingsNotice(null)
            }
        }
        if (restoreNavStatusMessage != null) {
            RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, restoreNavStatusMessage)
        } else if (RadarAppState.navSdkMessage.value.contains(CACHED_OFFLINE_LABEL)) {
            val dest = RadarAppState.activeDestination.value
            if (dest != null) {
                RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Guiding to ${dest.name}")
            } else {
                RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Cruise Mode (No active route)")
            }
        }
        if (unregisterIfIdle) {
            unregisterNetworkCallbackIfIdle()
        }
    }

    internal data class OutdoorMultiRouteUpgradeResolution(
        val shouldSwapPrimary: Boolean,
        val primaryPlan: OpenRoutePlan,
        val alternativePlans: List<OpenRoutePlan>,
        val activeAlternativeIndex: Int,
        val savedSeconds: Int,
        val matchedActiveCorridorLivePlan: OpenRoutePlan?
    )

    internal fun shouldArmOutdoorMultiRouteUpgrade(
        isGpsLost: Boolean,
        usedFallbackOrigin: Boolean,
        isValidatedInternetConnected: Boolean,
        isUsingCachedOfflineRoute: Boolean,
        usedOsrmFallback: Boolean,
        rankedPlanCount: Int,
        maxAlternatives: Int = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES
    ): Boolean {
        return isGpsLost ||
            usedFallbackOrigin ||
            !isValidatedInternetConnected ||
            isUsingCachedOfflineRoute ||
            usedOsrmFallback ||
            (maxAlternatives > 1 && rankedPlanCount <= 1)
    }

    internal fun isSameCorridorAsActive(
        activePlan: OpenRoutePlan,
        candidate: OpenRoutePlan
    ): Boolean {
        if (arePolylinesEquivalent(activePlan, candidate)) return true
        if (activePlan.points.size >= 2 && candidate.points.size >= 2) {
            val parallelDivergence = computeRoutePathDivergenceRatio(
                fastest = activePlan,
                candidate = candidate,
                corridorMeters = PARALLEL_CORRIDOR_MIN_SEPARATION_METERS
            )
            if (parallelDivergence >= PARALLEL_CORRIDOR_MIN_DIVERGENCE_RATIO) {
                return false
            }
        }
        val activeSummary = normalizeCorridorName(extractCleanCorridorLabel(activePlan))
        val candidateSummary = normalizeCorridorName(extractCleanCorridorLabel(candidate))
        if (activeSummary.isNotBlank() && candidateSummary.isNotBlank()) {
            return activeSummary == candidateSummary &&
                computeRouteCorridorFingerprint(activePlan) == computeRouteCorridorFingerprint(candidate)
        }
        if (activePlan.points.size >= 2 && candidate.points.size >= 2) {
            return computeRoutePathDivergenceRatio(activePlan, candidate) < DRIVERS_ROUTE_MIN_PATH_DIVERGENCE_RATIO
        }
        return false
    }

    private fun normalizeSplitPointPlanTraffic(plan: OpenRoutePlan): OpenRoutePlan {
        val effDuration = plan.totalDurationSeconds.coerceAtLeast(0)
        val effNoTraffic = when {
            plan.noTrafficDurationSeconds > 0 -> plan.noTrafficDurationSeconds
            effDuration > plan.trafficDelaySeconds -> effDuration - plan.trafficDelaySeconds
            else -> effDuration
        }.coerceAtLeast(0)
        val effDelay = computeSeparatedTrafficDelaySeconds(
            trafficAdjustedSeconds = effDuration,
            freeFlowSeconds = effNoTraffic,
            reportedDelaySeconds = plan.trafficDelaySeconds
        )
        return plan.copy(
            totalDurationSeconds = effDuration,
            noTrafficDurationSeconds = effNoTraffic,
            trafficDelaySeconds = effDelay
        )
    }

    /**
     * Pure-JVM Build 108 Bug E upgrade resolution:
     * - Normalizes split-point `totalDurationSeconds`, `noTrafficDurationSeconds`, and
     *   `trafficDelaySeconds` across all fetched plans so Build 109 alternative comparison
     *   retains full per-plan traffic fidelity alongside `activeAlternativeIndex`.
     * - Swaps direct-corridor placeholder previews immediately.
     * - Otherwise preserves the current active corridor as primary (`selectedIndex = 0`)
     *   without modifying its geometry or active turn sequence (refreshing live traffic/ETA
     *   in place and attaching distinct fetched corridors to `alternativePlans`) UNLESS a
     *   distinct non-thrilling faster corridor saves at least [minSwapSavingsSeconds]
     *   (`180 s` / 3 min) remaining ETA.
     */
    internal fun resolveOutdoorMultiRouteUpgradeOutcome(
        currentPlan: OpenRoutePlan,
        currentRemainingSeconds: Int,
        currentRemainingDistanceMeters: Int = currentPlan.totalDistanceMeters,
        fetchedPlans: List<OpenRoutePlan>,
        minSwapSavingsSeconds: Int = OUTDOOR_UPGRADE_SWAP_MIN_SAVINGS_SECONDS
    ): OutdoorMultiRouteUpgradeResolution? {
        val normalizedFetched = deduplicateRoutesByPolyline(
            fetchedPlans.map { normalizeSplitPointPlanTraffic(it) }
        )
        if (normalizedFetched.isEmpty()) return null

        if (isDirectCorridorPreviewPlan(currentPlan)) {
            val primary = normalizedFetched.first()
            return OutdoorMultiRouteUpgradeResolution(
                shouldSwapPrimary = true,
                primaryPlan = primary,
                alternativePlans = normalizedFetched,
                activeAlternativeIndex = 0,
                savedSeconds = 0,
                matchedActiveCorridorLivePlan = primary
            )
        }

        val matchedActiveCorridor = normalizedFetched.firstOrNull { isSameCorridorAsActive(currentPlan, it) }
        val distinctCandidates = normalizedFetched.filterNot { isSameCorridorAsActive(currentPlan, it) }
        val fastestDistinct = distinctCandidates
            .filter { !it.isDriversRoute && it.totalDurationSeconds > 0 }
            .minByOrNull { it.totalDurationSeconds }

        val baselineRemainingSec = currentRemainingSeconds.takeIf { it > 0 }
            ?: matchedActiveCorridor?.totalDurationSeconds?.takeIf { it > 0 }
            ?: currentPlan.totalDurationSeconds.coerceAtLeast(0)

        val savedSeconds = if (fastestDistinct != null && baselineRemainingSec > 0) {
            (baselineRemainingSec - fastestDistinct.totalDurationSeconds).coerceAtLeast(0)
        } else {
            0
        }

        if (fastestDistinct != null && savedSeconds >= minSwapSavingsSeconds) {
            val orderedAlternatives = buildList(normalizedFetched.size) {
                add(fastestDistinct)
                normalizedFetched.forEach { plan ->
                    if (plan !== fastestDistinct && !arePolylinesEquivalent(plan, fastestDistinct)) {
                        add(plan)
                    }
                }
            }
            return OutdoorMultiRouteUpgradeResolution(
                shouldSwapPrimary = true,
                primaryPlan = fastestDistinct,
                alternativePlans = orderedAlternatives,
                activeAlternativeIndex = 0,
                savedSeconds = savedSeconds,
                matchedActiveCorridorLivePlan = matchedActiveCorridor
            )
        }

        val liveProvider = matchedActiveCorridor?.routingProvider?.takeIf { it.isNotBlank() }
            ?: normalizedFetched.first().routingProvider.takeIf { it.isNotBlank() }
            ?: currentPlan.routingProvider

        val effectiveRemainingDist = currentRemainingDistanceMeters
            .takeIf { it > 0 }
            ?: matchedActiveCorridor?.totalDistanceMeters?.takeIf { it > 0 }
            ?: currentPlan.totalDistanceMeters.coerceAtLeast(0)
        val remainingRatio = if (currentPlan.totalDistanceMeters > 0 && effectiveRemainingDist > 0) {
            (effectiveRemainingDist.toDouble() / currentPlan.totalDistanceMeters.toDouble()).coerceIn(0.05, 1.0)
        } else {
            1.0
        }

        val splitPrimaryDurationSec = matchedActiveCorridor?.totalDurationSeconds?.takeIf { it > 0 }
            ?: baselineRemainingSec
        val splitPrimaryNoTrafficSec = matchedActiveCorridor?.noTrafficDurationSeconds?.takeIf { it > 0 }
            ?: computeRemainingFreeFlowSeconds(currentPlan, remainingRatio)
        val splitPrimaryDelaySec = matchedActiveCorridor?.trafficDelaySeconds
            ?: computeSeparatedTrafficDelaySeconds(
                trafficAdjustedSeconds = splitPrimaryDurationSec,
                freeFlowSeconds = splitPrimaryNoTrafficSec,
                reportedDelaySeconds = (currentPlan.trafficDelaySeconds * remainingRatio).roundToInt().coerceAtLeast(0)
            )
        val splitPrimaryHistoricSec = matchedActiveCorridor?.historicDurationSeconds?.takeIf { it > 0 }
            ?: (currentPlan.historicDurationSeconds * remainingRatio).roundToInt().coerceAtLeast(0)

        val splitPrimarySummaryPlan = if (matchedActiveCorridor != null) {
            matchedActiveCorridor.copy(
                routeSummary = currentPlan.routeSummary.ifBlank { matchedActiveCorridor.routeSummary },
                routingProvider = liveProvider
            )
        } else {
            currentPlan.copy(
                totalDistanceMeters = effectiveRemainingDist,
                totalDurationSeconds = splitPrimaryDurationSec,
                noTrafficDurationSeconds = splitPrimaryNoTrafficSec,
                trafficDelaySeconds = splitPrimaryDelaySec,
                historicDurationSeconds = splitPrimaryHistoricSec,
                routingProvider = liveProvider
            )
        }

        val lastStepCumSec = currentPlan.steps.lastOrNull()?.cumulativeTravelTimeSeconds ?: 0
        val updatedFullDurationSec = if (remainingRatio >= 0.98) {
            splitPrimaryDurationSec.coerceAtLeast(lastStepCumSec)
        } else {
            val deltaSec = splitPrimaryDurationSec - baselineRemainingSec
            (currentPlan.totalDurationSeconds + deltaSec)
                .coerceAtLeast(maxOf(splitPrimaryDurationSec, lastStepCumSec))
        }
        val updatedFullNoTrafficSec = if (remainingRatio >= 0.98) {
            splitPrimaryNoTrafficSec
        } else {
            (splitPrimaryNoTrafficSec / remainingRatio).roundToInt().coerceAtLeast(0)
        }
        val updatedFullDelaySec = if (remainingRatio >= 0.98) {
            splitPrimaryDelaySec
        } else {
            (splitPrimaryDelaySec / remainingRatio).roundToInt().coerceAtLeast(0)
        }
        val refreshedPrimaryPlan = currentPlan.copy(
            totalDurationSeconds = updatedFullDurationSec,
            noTrafficDurationSeconds = updatedFullNoTrafficSec,
            trafficDelaySeconds = updatedFullDelaySec,
            historicDurationSeconds = if (remainingRatio >= 0.98) {
                splitPrimaryHistoricSec
            } else {
                (splitPrimaryHistoricSec / remainingRatio).roundToInt().coerceAtLeast(0)
            },
            liveTrafficIncidentsDurationSeconds = matchedActiveCorridor?.liveTrafficIncidentsDurationSeconds
                ?: currentPlan.liveTrafficIncidentsDurationSeconds,
            routingProvider = liveProvider,
            routeSummary = currentPlan.routeSummary.ifBlank { matchedActiveCorridor?.routeSummary.orEmpty() }
        )

        val upgradedAlternatives = buildList(1 + distinctCandidates.size) {
            add(splitPrimarySummaryPlan)
            distinctCandidates.forEach { candidate ->
                if (!arePolylinesEquivalent(candidate, splitPrimarySummaryPlan)) {
                    add(candidate)
                }
            }
        }

        return OutdoorMultiRouteUpgradeResolution(
            shouldSwapPrimary = false,
            primaryPlan = refreshedPrimaryPlan,
            alternativePlans = upgradedAlternatives,
            activeAlternativeIndex = 0,
            savedSeconds = savedSeconds,
            matchedActiveCorridorLivePlan = matchedActiveCorridor
        )
    }

    private fun commitPreservedPrimaryOutdoorUpgrade(
        previousPlan: OpenRoutePlan,
        resolution: OutdoorMultiRouteUpgradeResolution,
        origin: LatLngPoint,
        preUpgradePassedIndex: Int,
        usedOsrmFallback: Boolean,
        fallbackReason: String?,
        liveStatusMessage: String
    ) {
        val nowMs = System.currentTimeMillis()
        if (!isDirectCorridorPreviewPlan(previousPlan) && previousPlan.points.size >= 2) {
            val traversedPrefix = extractTraversedPrefix(
                routePoints = previousPlan.points,
                carPoint = origin,
                fallbackPassedIndex = preUpgradePassedIndex
            )
            if (traversedPrefix.size >= 2) {
                appendTraversedRouteSegment(traversedPrefix)
            }
        }
        val refreshedPrimary = resolution.primaryPlan
        val splitSummary = resolution.alternativePlans.firstOrNull() ?: refreshedPrimary
        activePlan = refreshedPrimary
        alternativePlans = resolution.alternativePlans
        activeAlternativeIndex = resolution.activeAlternativeIndex.coerceIn(
            0,
            (resolution.alternativePlans.size - 1).coerceAtLeast(0)
        )
        passedPolylineIndex = preUpgradePassedIndex.coerceIn(0, (refreshedPrimary.points.size - 1).coerceAtLeast(0))
        lastMatchedRoutePointIndex = passedPolylineIndex
        resetAlternativeCycleTracking(
            fetchedAtMs = nowMs,
            originCoord = origin,
            selectedIndex = activeAlternativeIndex
        )

        val steps = refreshedPrimary.steps
        val safeStepIdx = if (steps.isEmpty()) 0 else activeStepIndex.coerceIn(0, steps.lastIndex)
        val prevNav = RadarAppState.activeNavigationState.value
        val prevPreview = RadarAppState.navStepPreview.value
        val activeStep = steps.getOrNull(safeStepIdx)
        val remainingMeters = splitSummary.totalDistanceMeters.takeIf { it > 0 }
            ?: prevNav.destinationRemainingMeters.takeIf { it > 0 }
            ?: refreshedPrimary.totalDistanceMeters
        val remainingSec = clampDisplayedRemainingSeconds(
            remainingSeconds = splitSummary.totalDurationSeconds.takeIf { it > 0 }
                ?: prevNav.destinationRemainingSeconds.takeIf { it > 0 }
                ?: refreshedPrimary.totalDurationSeconds,
            remainingMeters = remainingMeters.toDouble()
        )
        val freeFlowSec = splitSummary.noTrafficDurationSeconds.coerceAtLeast(0)
        val delaySec = computeSeparatedTrafficDelaySeconds(
            trafficAdjustedSeconds = remainingSec,
            freeFlowSeconds = freeFlowSec,
            reportedDelaySeconds = splitSummary.trafficDelaySeconds
        )
        val historicSec = splitSummary.historicDurationSeconds.coerceAtLeast(0)
        val stepDist = prevPreview?.distanceMeters?.coerceAtLeast(0)
            ?: prevNav.remainingManeuverDistanceMeters.coerceAtLeast(0)
        val updatedPreview = if (prevPreview != null) {
            prevPreview.copy(
                remainingMeters = remainingMeters,
                remainingSeconds = remainingSec,
                isRecalculating = false,
                trafficDelaySeconds = delaySec,
                historicDurationSeconds = historicSec,
                noTrafficDurationSeconds = freeFlowSec,
                routingProvider = refreshedPrimary.routingProvider
            )
        } else {
            NavStepPreview(
                instruction = activeStep?.instruction ?: "Proceed toward ${refreshedPrimary.destination.name}",
                roadName = activeStep?.roadName.orEmpty(),
                distanceMeters = stepDist,
                remainingMeters = remainingMeters,
                remainingSeconds = remainingSec,
                maneuverDirection = activeStep?.maneuverDirection ?: ManeuverDirection.STRAIGHT,
                isRecalculating = false,
                trafficDelaySeconds = delaySec,
                historicDurationSeconds = historicSec,
                noTrafficDurationSeconds = freeFlowSec,
                routingProvider = refreshedPrimary.routingProvider,
                stepInitialDistanceMeters = currentStepInitialDistanceMeters.coerceAtLeast(150),
                exitNumber = activeStep?.exitNumber
            )
        }
        val resolvedNavStepIdx = if (prevNav.isActive &&
            prevNav.destination?.placeId == refreshedPrimary.destination.placeId &&
            prevNav.activeStepIndex in steps.indices
        ) {
            prevNav.activeStepIndex
        } else if (steps.isEmpty()) {
            -1
        } else {
            safeStepIdx
        }
        val resolvedLaneGuidance = if (prevNav.isActive &&
            prevNav.destination?.placeId == refreshedPrimary.destination.placeId &&
            prevNav.laneGuidance.isNotEmpty()
        ) {
            prevNav.laneGuidance
        } else {
            updatedPreview.laneGuidance
        }
        val resolvedCurrentRoad = if (prevNav.isActive &&
            prevNav.destination?.placeId == refreshedPrimary.destination.placeId &&
            prevNav.currentRoad.isNotBlank()
        ) {
            prevNav.currentRoad
        } else {
            val enteredLegForUpgrade = resolveEnteredRouteLegRoadName(
                steps = steps,
                activeStepIndex = resolvedNavStepIdx
            )
            resolveCurrentRoadForNavState(
                currentRoadName = RadarAppState.currentRoadName.value,
                activeStepRoadName = activeStep?.roadName,
                isHighway = updatedPreview.isHighwayRoad,
                passedManeuverVertex = false,
                enteredLegRoadName = enteredLegForUpgrade
            )
        }
        val atomicNavState = ActiveNavigationState.fromRoute(
            destination = refreshedPrimary.destination,
            steps = steps,
            requestedStepIndex = resolvedNavStepIdx,
            remainingManeuverDistanceMeters = stepDist,
            laneGuidance = resolvedLaneGuidance,
            destinationRemainingMeters = remainingMeters,
            destinationRemainingSeconds = remainingSec,
            trafficDelaySeconds = delaySec,
            historicDurationSeconds = historicSec,
            noTrafficDurationSeconds = freeFlowSec,
            currentRoad = resolvedCurrentRoad,
            isRerouting = false,
            activeStepPreview = updatedPreview,
            nowEpochMs = nowMs
        )
        RadarAppState.markSilentAtomicMultiRouteSwap()
        RadarAppState.updatePassedPolylineIndex(passedPolylineIndex)
        RadarAppState.updateActiveRouteStepState(refreshedPrimary, safeStepIdx)
        RadarAppState.updateNavStepPreview(updatedPreview)
        RadarAppState.updateActiveNavigationState(atomicNavState)
        RadarAppState.updateRouteAlternatives(resolution.alternativePlans, activeAlternativeIndex)
        publishRoutingFallbackNoticeForPlan(
            plan = refreshedPrimary,
            usedOsrmFallback = usedOsrmFallback,
            fallbackReason = fallbackReason,
            emitNewEventId = false
        )
        clearCachedOfflineRouteState(
            restoreNavStatusMessage = liveStatusMessage,
            unregisterIfIdle = false
        )
    }

    private fun scheduleOutdoorUpgradeBackoffRetry(
        expectedRouteToken: Long,
        destination: RouteDestination,
        reason: String
    ) {
        if (outdoorUpgradeBackoffAttempt >= OUTDOOR_UPGRADE_MAX_BACKOFF_RETRIES) {
            pendingOutdoorMultiRouteUpgrade = false
            outdoorUpgradeGate.reset()
            unregisterNetworkCallbackIfIdle()
            RadarAppState.appendLog(
                "OUTDOOR-UPGRADE",
                "Outdoor multi-route upgrade retry budget exhausted ($reason); keeping current corridor",
                isWarning = true
            )
            return
        }
        outdoorUpgradeBackoffAttempt++
        outdoorUpgradeGate.reset()
        outdoorUpgradeBackoffJob?.cancel()
        outdoorUpgradeBackoffJob = scope.launch {
            delay(OUTDOOR_UPGRADE_BACKOFF_RETRY_DELAY_MS)
            outdoorUpgradeBackoffJob = null
            if (!isActive ||
                !isRouteGenerationCurrent(expectedRouteToken) ||
                !pendingOutdoorMultiRouteUpgrade ||
                rerouteInFlight ||
                RadarAppState.activeDestination.value?.placeId != destination.placeId
            ) {
                return@launch
            }
            if (!isValidatedInternetConnected()) return@launch
            val liveLoc = lastValidLiveLocation ?: return@launch
            val nowMs = System.currentTimeMillis()
            val isDr = liveLoc.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING ||
                RadarAppState.deadReckoningState.value.isActive
            val acc = if (liveLoc.hasAccuracy()) liveLoc.accuracy else null
            if (outdoorUpgradeGate.isSampleEligible(
                    accuracyMeters = acc,
                    isGpsLost = RadarAppState.gpsLossMuteState.value.isGpsLost,
                    isDeadReckoning = isDr,
                    rawMultipathJump = (nowMs - lastMultipathJumpAtMs) in 0L until MULTIPATH_JUMP_COOLDOWN_MS,
                    isValidatedInternetConnected = true
                )
            ) {
                attemptSilentOutdoorMultiRouteUpgrade(
                    origin = LatLngPoint(liveLoc.latitude, liveLoc.longitude),
                    destination = destination,
                    reason = "backoff_retry_1"
                )
            }
        }
    }

    private fun attemptSilentOutdoorMultiRouteUpgrade(
        origin: LatLngPoint,
        destination: RouteDestination,
        reason: String
    ) {
        if (isSimulationActive() || rerouteInFlight) return
        if (!pendingOutdoorMultiRouteUpgrade && !_isUsingCachedOfflineRoute.value) return
        if (RadarAppState.activeDestination.value?.placeId != destination.placeId) return
        if (!isValidatedInternetConnected()) return
        if (!outdoorUpgradeInFlight.compareAndSet(false, true)) return

        val nowMs = System.currentTimeMillis()
        lastCachedOfflineUpgradeAttemptMs = nowMs
        val expectedRouteToken = routeRequestSeq.get()
        val upgradeToken = outdoorUpgradeSeq.incrementAndGet()
        val activeStop = RadarAppState.activePitStop.value
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)
        val settings = RadarAppState.settings.value

        outdoorUpgradeBackoffJob?.cancel()
        outdoorUpgradeBackoffJob = null
        outdoorUpgradeJob?.cancel()
        outdoorUpgradeJob = scope.launch {
            var thrillingDeferred: Deferred<OpenRoutePlan?>? = null
            try {
                val waypoint = activeStop?.let { LatLngPoint(it.lat, it.lng) }
                val preflightStraightDistMeters = AheadFilter.haversineMeters(
                    origin,
                    LatLngPoint(destination.lat, destination.lng)
                )
                val shouldLaunchThrilling = waypoint == null &&
                    settings.twistyRouteEnabled &&
                    TomTomRoutingClient.resolvePreFlightFallbackReason() == null &&
                    preflightStraightDistMeters.isFinite() &&
                    preflightStraightDistMeters >= DRIVERS_ROUTE_MIN_DISTANCE_METERS * 0.5 &&
                    preflightStraightDistMeters <= DRIVERS_ROUTE_MAX_DISTANCE_METERS
                if (shouldLaunchThrilling) {
                    thrillingDeferred = async {
                        TomTomRoutingClient.fetchThrillingRouteSuspend(
                            origin = origin,
                            destination = destination,
                            avoidTolls = settings.avoidTolls,
                            avoidHighways = settings.avoidHighways,
                            vehicleHeadingDeg = sanitizedHeading,
                            windingness = settings.twistyWindingness,
                            hilliness = settings.twistyHilliness,
                            timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                        )
                    }
                }
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = origin,
                    destination = destination,
                    waypoint = waypoint,
                    avoidTolls = settings.avoidTolls,
                    avoidHighways = settings.avoidHighways,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (!isRouteGenerationCurrent(expectedRouteToken) ||
                    outdoorUpgradeSeq.get() != upgradeToken ||
                    RadarAppState.activeDestination.value?.placeId != destination.placeId ||
                    (!pendingOutdoorMultiRouteUpgrade && !_isUsingCachedOfflineRoute.value)
                ) {
                    thrillingDeferred?.cancel()
                    return@launch
                }

                val currentActive = activePlan
                val rankedPlans = result.routes
                val firstFetched = rankedPlans.firstOrNull()
                val fetchedIsOsrm = firstFetched != null &&
                    (result.usedOsrmFallback || isOsrmFallbackPlan(firstFetched))
                val upgradeUnresolved = firstFetched == null ||
                    (fetchedIsOsrm && !_isUsingCachedOfflineRoute.value && !isDirectCorridorPreviewPlan(currentActive))

                if (upgradeUnresolved) {
                    thrillingDeferred?.cancel()
                    scheduleOutdoorUpgradeBackoffRetry(
                        expectedRouteToken = expectedRouteToken,
                        destination = destination,
                        reason = if (firstFetched == null) "empty_fetch" else "osrm_only"
                    )
                    return@launch
                }

                val combinedFetched = buildList(rankedPlans.size + 1) {
                    addAll(rankedPlans)
                    if (thrillingDeferred != null &&
                        !fetchedIsOsrm &&
                        isEligibleForDriversRoute(
                            twistyEnabled = settings.twistyRouteEnabled,
                            primaryDistanceMeters = firstFetched.totalDistanceMeters.toDouble(),
                            isInitialPlan = true,
                            isTomTomActive = true
                        )
                    ) {
                        val thrillingRaw = runCatching {
                            withTimeoutOrNull(2_000L) { thrillingDeferred.await() }
                        }.getOrNull()
                        if (thrillingRaw != null) {
                            val thrillingTagged = thrillingRaw.copy(isDriversRoute = true)
                            if (shouldIncludeDriversRouteAlternative(
                                    fastest = firstFetched,
                                    thrilling = thrillingTagged,
                                    cap = settings.twistyMaxDetourCap
                                )
                            ) {
                                add(thrillingTagged)
                            }
                        }
                    }
                }
                if (!isRouteGenerationCurrent(expectedRouteToken) ||
                    outdoorUpgradeSeq.get() != upgradeToken ||
                    RadarAppState.activeDestination.value?.placeId != destination.placeId ||
                    (!pendingOutdoorMultiRouteUpgrade && !_isUsingCachedOfflineRoute.value)
                ) {
                    return@launch
                }

                val preUpgradePassedIndex = maxOf(passedPolylineIndex, lastMatchedRoutePointIndex)
                val navStateNow = RadarAppState.activeNavigationState.value
                val previewNow = RadarAppState.navStepPreview.value
                val liveRemainingSec = navStateNow.destinationRemainingSeconds.takeIf { navStateNow.isActive && it > 0 }
                    ?: previewNow?.remainingSeconds?.takeIf { it > 0 }
                    ?: currentActive?.totalDurationSeconds
                    ?: 0
                val liveRemainingDist = navStateNow.destinationRemainingMeters.takeIf { navStateNow.isActive && it > 0 }
                    ?: previewNow?.remainingMeters?.takeIf { it > 0 }
                    ?: currentActive?.totalDistanceMeters
                    ?: 0

                val resolution = if (currentActive != null) {
                    resolveOutdoorMultiRouteUpgradeOutcome(
                        currentPlan = currentActive,
                        currentRemainingSeconds = liveRemainingSec,
                        currentRemainingDistanceMeters = liveRemainingDist,
                        fetchedPlans = combinedFetched,
                        minSwapSavingsSeconds = OUTDOOR_UPGRADE_SWAP_MIN_SAVINGS_SECONDS
                    )
                } else {
                    val primary = combinedFetched.first()
                    OutdoorMultiRouteUpgradeResolution(
                        shouldSwapPrimary = true,
                        primaryPlan = primary,
                        alternativePlans = combinedFetched,
                        activeAlternativeIndex = 0,
                        savedSeconds = 0,
                        matchedActiveCorridorLivePlan = primary
                    )
                } ?: return@launch

                val altSuffix = if (resolution.alternativePlans.size > 1) {
                    " (${resolution.alternativePlans.size} routes)"
                } else {
                    ""
                }
                val primaryDelaySec = resolution.alternativePlans.firstOrNull()?.trafficDelaySeconds
                    ?: resolution.primaryPlan.trafficDelaySeconds
                val trafficSuffix = if (primaryDelaySec >= 60) {
                    " • +${(primaryDelaySec / 60.0).roundToInt()}m traffic"
                } else {
                    ""
                }
                val liveStatusMessage = "Guiding to ${destination.name}$trafficSuffix$altSuffix"

                if (resolution.shouldSwapPrimary || currentActive == null) {
                    applyPlan(
                        plan = resolution.primaryPlan,
                        alternatives = resolution.alternativePlans,
                        selectedIndex = resolution.activeAlternativeIndex,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        isCachedOfflinePlan = false,
                        previousOriginOverride = origin,
                        previousPassedIndexOverride = preUpgradePassedIndex
                    )
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, liveStatusMessage)
                    val savedTag = if (resolution.savedSeconds >= OUTDOOR_UPGRADE_SWAP_MIN_SAVINGS_SECONDS) {
                        " (-${(resolution.savedSeconds + 30) / 60}m faster)"
                    } else {
                        ""
                    }
                    RadarAppState.appendLog(
                        "OUTDOOR-UPGRADE",
                        "Swapped to ${resolution.primaryPlan.routingProvider} multi-route$savedTag (${resolution.alternativePlans.size} routes, trigger=$reason)"
                    )
                } else {
                    commitPreservedPrimaryOutdoorUpgrade(
                        previousPlan = currentActive,
                        resolution = resolution,
                        origin = origin,
                        preUpgradePassedIndex = preUpgradePassedIndex,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        liveStatusMessage = liveStatusMessage
                    )
                    RadarAppState.appendLog(
                        "OUTDOOR-UPGRADE",
                        "Preserved active corridor & attached ${resolution.alternativePlans.size} live routes (best delta=${resolution.savedSeconds}s < ${OUTDOOR_UPGRADE_SWAP_MIN_SAVINGS_SECONDS}s, trigger=$reason)"
                    )
                }

                pendingOutdoorMultiRouteUpgrade = false
                pendingFirstFixReroute = false
                pendingTimeoutRetryReroute = false
                outdoorUpgradeGate.reset()
                outdoorUpgradeBackoffAttempt = 0
                lastTrafficReevalAtMs = System.currentTimeMillis()
                unregisterNetworkCallbackIfIdle()

                enqueueReturnRoutePrefetch(
                    origin = resolveReturnOriginForDestination(destination),
                    lastTripOrigin = origin,
                    sourceTag = "outdoor_upgrade_success"
                )
            } finally {
                thrillingDeferred?.cancel()
                if (outdoorUpgradeSeq.get() == upgradeToken) {
                    outdoorUpgradeInFlight.set(false)
                }
            }
        }
    }

    private fun isValidLiveLocationForRetry(
        location: Location?,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (location == null) return false
        if (RadarAppState.deadReckoningState.value.isActive || RadarAppState.gpsLossMuteState.value.isGpsLost) {
            return false
        }
        if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) return false
        if (!isValidCoordinate(location.latitude, location.longitude)) return false
        if (location.hasAccuracy()) {
            val acc = location.accuracy
            if (!acc.isFinite() || acc <= 0f || acc > STRICT_LIVE_ORIGIN_MAX_ACCURACY_METERS) {
                return false
            }
        }
        val fixTimeMs = location.time
        if (fixTimeMs > 0L && (nowMs - fixTimeMs) > DEAD_ZONE_STALE_FIX_MS) {
            return false
        }
        return true
    }

    /**
     * Detached-polyline guard: returns `true` when [plan] has an empty polyline or its start point
     * / closest polyline segment is `> 100m` from the live [origin] coordinate.
     */
    internal fun isRouteDetachedFromOrigin(
        plan: OpenRoutePlan,
        origin: LatLngPoint,
        maxDistanceMeters: Double = DETACHED_POLYLINE_MAX_DISTANCE_METERS
    ): Boolean {
        if (plan.points.isEmpty()) return true
        val startPoint = plan.points.firstOrNull() ?: return true
        val startDistMeters = AheadFilter.haversineMeters(origin, startPoint)
        if (!startDistMeters.isFinite() || startDistMeters > maxDistanceMeters) {
            return true
        }
        val polylineDistMeters = computeDistanceToPolylineMeters(origin, plan.points)
        return !polylineDistMeters.isFinite() || polylineDistMeters > maxDistanceMeters
    }

    internal fun filterAttachedRoutes(
        routes: List<OpenRoutePlan>,
        origin: LatLngPoint,
        maxDistanceMeters: Double = DETACHED_POLYLINE_MAX_DISTANCE_METERS
    ): List<OpenRoutePlan> = routes.filterNot { isRouteDetachedFromOrigin(it, origin, maxDistanceMeters) }

    private data class ValidatedRouteFetchResult(
        val routes: List<OpenRoutePlan>,
        val timedOut: Boolean,
        val networkError: Boolean,
        val rejectedDetached: Boolean = false,
        val usedOsrmFallback: Boolean = false,
        val fallbackReason: String? = null
    )

    private suspend fun fetchRoutesWithHardTimeout(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
        timeoutMs: Long = ROUTE_REQUEST_TIMEOUT_MS
    ): TomTomRoutingClient.RouteFetchOutcome {
        if (!isNetworkConnected()) {
            return TomTomRoutingClient.RouteFetchOutcome(
                routes = emptyList(),
                timedOut = false,
                networkError = true
            )
        }
        val boundedTimeoutMs = timeoutMs.coerceIn(1_000L, ROUTE_REQUEST_TIMEOUT_MS)
        val outcome = withTimeoutOrNull(boundedTimeoutMs) {
            MapProviderRegistry.routingProvider.fetchRoutesSuspend(
                origin = origin,
                destination = destination,
                waypoint = waypoint,
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                vehicleHeadingDeg = vehicleHeadingDeg,
                maxAlternatives = maxAlternatives,
                timeoutMs = boundedTimeoutMs
            )
        }
        if (outcome != null) return outcome
        TomTomRoutingClient.cancelInFlightCalls()
        return TomTomRoutingClient.RouteFetchOutcome(
            routes = emptyList(),
            timedOut = true,
            networkError = true
        )
    }

    /**
     * Fetches routes under a hard `10_000L` ms timeout, rejects any returned route whose start or
     * polyline is `> 100m` from [origin], and retries once cleanly with `vehicleHeadingDeg = null`
     * when all initial routes are detached.
     */
    private suspend fun fetchValidatedRoutesWithDetachedRetry(
        origin: LatLngPoint,
        destination: RouteDestination,
        waypoint: LatLngPoint? = null,
        avoidTolls: Boolean = RadarAppState.settings.value.avoidTolls,
        avoidHighways: Boolean = RadarAppState.settings.value.avoidHighways,
        vehicleHeadingDeg: Int? = null,
        maxAlternatives: Int = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
        timeoutMs: Long = ROUTE_REQUEST_TIMEOUT_MS
    ): ValidatedRouteFetchResult {
        val hardBudgetMs = timeoutMs.coerceIn(1_000L, ROUTE_REQUEST_TIMEOUT_MS)
        val startElapsedMs = SystemClock.elapsedRealtime()

        val initialOutcome = fetchRoutesWithHardTimeout(
            origin = origin,
            destination = destination,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = vehicleHeadingDeg,
            maxAlternatives = maxAlternatives,
            timeoutMs = hardBudgetMs
        )
        if (initialOutcome.routes.isEmpty()) {
            return ValidatedRouteFetchResult(
                routes = emptyList(),
                timedOut = initialOutcome.timedOut,
                networkError = initialOutcome.networkError,
                usedOsrmFallback = initialOutcome.usedOsrmFallback,
                fallbackReason = initialOutcome.fallbackReason
            )
        }

        val attachedInitial = TomTomRoutingClient.rankRoutesAntiDetour(
            filterAttachedRoutes(initialOutcome.routes, origin)
        )
        if (attachedInitial.isNotEmpty()) {
            return ValidatedRouteFetchResult(
                routes = attachedInitial,
                timedOut = false,
                networkError = false,
                usedOsrmFallback = initialOutcome.usedOsrmFallback,
                fallbackReason = initialOutcome.fallbackReason
            )
        }

        val startDistMeters = initialOutcome.routes.firstOrNull()?.points?.firstOrNull()?.let {
            AheadFilter.haversineMeters(origin, it).roundToInt()
        } ?: -1
        RadarAppState.appendLog(
            "REROUTE",
            "Rejected detached polyline (${startDistMeters}m > ${DETACHED_POLYLINE_MAX_DISTANCE_METERS.roundToInt()}m from live origin) — retrying once with vehicleHeading=null",
            isWarning = true
        )

        val remainingBudgetMs = hardBudgetMs - (SystemClock.elapsedRealtime() - startElapsedMs)
        if (remainingBudgetMs < 500L) {
            return ValidatedRouteFetchResult(
                routes = emptyList(),
                timedOut = true,
                networkError = false,
                rejectedDetached = true,
                usedOsrmFallback = initialOutcome.usedOsrmFallback,
                fallbackReason = initialOutcome.fallbackReason
            )
        }

        val retryOutcome = fetchRoutesWithHardTimeout(
            origin = origin,
            destination = destination,
            waypoint = waypoint,
            avoidTolls = avoidTolls,
            avoidHighways = avoidHighways,
            vehicleHeadingDeg = null,
            maxAlternatives = maxAlternatives,
            timeoutMs = remainingBudgetMs.coerceAtMost(hardBudgetMs)
        )
        if (retryOutcome.routes.isEmpty()) {
            return ValidatedRouteFetchResult(
                routes = emptyList(),
                timedOut = retryOutcome.timedOut,
                networkError = retryOutcome.networkError,
                rejectedDetached = true,
                usedOsrmFallback = retryOutcome.usedOsrmFallback,
                fallbackReason = retryOutcome.fallbackReason
            )
        }

        val attachedRetry = TomTomRoutingClient.rankRoutesAntiDetour(
            filterAttachedRoutes(retryOutcome.routes, origin)
        )
        return ValidatedRouteFetchResult(
            routes = attachedRetry,
            timedOut = false,
            networkError = false,
            rejectedDetached = attachedRetry.isEmpty(),
            usedOsrmFallback = retryOutcome.usedOsrmFallback,
            fallbackReason = retryOutcome.fallbackReason
        )
    }

    @SuppressLint("MissingPermission")
    private fun resolveSystemCachedLastLocation(): Location? {
        val ctx = appContext ?: return null
        val hasPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        return providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.filter { isValidCoordinate(it.latitude, it.longitude) }
            .maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolveFusedLastLocation(): Location? {
        val ctx = appContext ?: return null
        val hasPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return null
        return runCatching {
            withTimeoutOrNull(350L) {
                LocationServices.getFusedLocationProviderClient(ctx).lastLocation.await()
            }
        }.getOrNull()?.takeIf { isValidCoordinate(it.latitude, it.longitude) }
    }

    private fun resolveCachedOriginPoint(): LatLngPoint? {
        lastValidRoadSnappedPoint?.takeIf { isValidCoordinate(it.lat, it.lng) }?.let { return it }
        lastValidLiveLocation?.takeIf { isValidCoordinate(it.latitude, it.longitude) }?.let {
            return LatLngPoint(it.latitude, it.longitude)
        }
        lastKnownLocation?.takeIf { isValidCoordinate(it.latitude, it.longitude) }?.let {
            return LatLngPoint(it.latitude, it.longitude)
        }
        resolveSystemCachedLastLocation()?.let { sysLoc ->
            lastKnownLocation = Location(sysLoc)
            return LatLngPoint(sysLoc.latitude, sysLoc.longitude)
        }
        val settings = RadarAppState.settings.value
        val persistedLat = settings.lastValidGpsLat
        val persistedLng = settings.lastValidGpsLng
        if (persistedLat != null && persistedLng != null && isValidCoordinate(persistedLat, persistedLng)) {
            return LatLngPoint(persistedLat, persistedLng)
        }
        return null
    }

    /**
     * Resolves an immediate routing/reroute origin without ever blocking on a `< 35m` GNSS fix.
     * When live GPS is missing, stale (`> 5s`), dead-reckoning, or `accuracy > 35m`, immediately
     * falls back to the last valid road-snapped coordinate or cached `lastLocation`.
     */
    internal fun resolveOriginForRouting(
        preferredOrigin: LatLngPoint? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ResolvedRoutingOrigin? {
        val liveLoc = RadarAppState.currentLocation.value
        val liveIsHealthy = isLiveLocationFreshAndAccurate(liveLoc, nowMs)
        if (liveIsHealthy && liveLoc != null) {
            val pt = preferredOrigin?.takeIf { isValidCoordinate(it.lat, it.lng) }
                ?: LatLngPoint(liveLoc.latitude, liveLoc.longitude)
            return ResolvedRoutingOrigin(point = pt, usedDeadZoneFallback = false)
        }

        val reason = when {
            liveLoc == null -> "missing GPS fix"
            RadarAppState.deadReckoningState.value.isActive ||
                liveLoc.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING -> "dead-reckoning active"
            RadarAppState.gpsLossMuteState.value.isGpsLost -> "GPS signal lost"
            liveLoc.hasAccuracy() && liveLoc.accuracy > DEAD_ZONE_MAX_ACCURACY_METERS ->
                "degraded GPS (${liveLoc.accuracy.roundToInt()}m > 35m)"
            liveLoc.time > 0L && (nowMs - liveLoc.time) > DEAD_ZONE_STALE_FIX_MS ->
                "stale GPS (${(nowMs - liveLoc.time) / 1000L}s > 5s)"
            else -> "unusable live GPS"
        }

        val snappedFallback = lastValidRoadSnappedPoint?.takeIf { isValidCoordinate(it.lat, it.lng) }
        if (snappedFallback != null) {
            return ResolvedRoutingOrigin(
                point = snappedFallback,
                usedDeadZoneFallback = true,
                fallbackReason = "$reason -> road-snapped anchor"
            )
        }
        val cachedFallback = resolveCachedOriginPoint()
        if (cachedFallback != null) {
            return ResolvedRoutingOrigin(
                point = cachedFallback,
                usedDeadZoneFallback = true,
                fallbackReason = "$reason -> lastLocation"
            )
        }
        val validPreferred = preferredOrigin?.takeIf { isValidCoordinate(it.lat, it.lng) }
        if (validPreferred != null) {
            return ResolvedRoutingOrigin(
                point = validPreferred,
                usedDeadZoneFallback = true,
                fallbackReason = "$reason -> caller origin"
            )
        }
        val liveCoord = liveLoc?.takeIf { isValidCoordinate(it.latitude, it.longitude) }
            ?.let { LatLngPoint(it.latitude, it.longitude) }
        if (liveCoord != null) {
            return ResolvedRoutingOrigin(
                point = liveCoord,
                usedDeadZoneFallback = true,
                fallbackReason = "$reason -> last raw fix"
            )
        }
        val plan = activePlan
        val planPoint = plan?.points?.let { pts ->
            if (pts.isEmpty()) null
            else pts.getOrNull(lastMatchedRoutePointIndex.coerceIn(0, pts.lastIndex)) ?: pts.firstOrNull()
        }
        if (planPoint != null && isValidCoordinate(planPoint.lat, planPoint.lng)) {
            return ResolvedRoutingOrigin(
                point = planPoint,
                usedDeadZoneFallback = true,
                fallbackReason = "$reason -> active route point"
            )
        }
        return null
    }

    /**
     * If [destination] matches a saved Favorite with an active Entrance Pin (`entranceLat != null &&
     * entranceLon != null`), routes TomTom directly to `(entranceLat, entranceLon)` without
     * re-geocoding the street address string while keeping the Favorite's clean display name.
     */
    internal fun resolveDestinationWithFavoriteEntrancePin(
        destination: RouteDestination,
        favorites: List<com.example.state.FavoriteDestination> = RadarAppState.favoriteDestinations.value
    ): RouteDestination {
        val matched = favorites.firstOrNull { fav ->
            fav.hasEntrancePin && (
                (fav.destination.placeId.isNotBlank() && fav.destination.placeId == destination.placeId) ||
                    (fav.destination.name.equals(destination.name, ignoreCase = true) &&
                        abs(fav.destination.lat - destination.lat) < 0.0005 &&
                        abs(fav.destination.lng - destination.lng) < 0.0005)
                )
        } ?: return destination
        val pinLat = matched.entranceLat ?: return destination
        val pinLon = matched.entranceLon ?: return destination
        if (abs(destination.lat - pinLat) < 1e-6 && abs(destination.lng - pinLon) < 1e-6) {
            return destination
        }
        return destination.copy(lat = pinLat, lng = pinLon)
    }

    /**
     * Pure-JVM speed ceiling guard (`AUD-02`) decoupled from `GpsSignalLossMonitor`'s `15.0 mph`
     * garage threshold. Enforces a dedicated `<= 12.0 mph` ([ENTRANCE_PIN_ORIGIN_SNAP_MAX_SPEED_MPH])
     * ceiling whenever a finite speed is available so active driving `> 12.0 mph` past a favorite
     * entrance never snaps the route origin backward to the driveway pin, even if garage mute is
     * still active.
     */
    fun isEligibleForEntrancePinOriginSnap(
        speedMph: Double,
        isGarageMuteActive: Boolean,
        maxSpeedMph: Double = ENTRANCE_PIN_ORIGIN_SNAP_MAX_SPEED_MPH
    ): Boolean {
        val safeMaxSpeed = if (maxSpeedMph.isFinite()) {
            maxSpeedMph.coerceAtLeast(0.0)
        } else {
            ENTRANCE_PIN_ORIGIN_SNAP_MAX_SPEED_MPH
        }
        if (speedMph.isFinite()) {
            return speedMph <= safeMaxSpeed
        }
        return isGarageMuteActive
    }

    /**
     * Pure, JVM-testable trip-start origin snap for saved Favorites with an active Entrance Pin.
     *
     * ONLY when parked/creeping (`speedMph <= ENTRANCE_PIN_ORIGIN_SNAP_MAX_SPEED_MPH`, `<= 12.0 mph`)
     * OR while Garage Mute is active with unavailable speed, finds the nearest saved Favorite with
     * `fav.hasEntrancePin` whose `entrancePt` OR `fav.destination` is within [matchRadiusMeters]
     * (`120.0 m`) of [rawOrigin] and returns `LatLngPoint(fav.entranceLat!!, fav.entranceLon!!)` so
     * TomTom/OSRM snaps the trip origin cleanly to the driveway entrance street. Outside low-speed
     * conditions (`> 12.0 mph` active driving & normal off-route recalculations), returns
     * [rawOrigin] unchanged.
     */
    fun resolveOriginWithFavoriteEntrancePin(
        rawOrigin: LatLngPoint,
        speedMph: Double,
        isGarageMuteActive: Boolean,
        favorites: List<com.example.state.FavoriteDestination> = RadarAppState.favoriteDestinations.value,
        matchRadiusMeters: Double = FAVORITE_ENTRANCE_ORIGIN_MATCH_RADIUS_METERS
    ): LatLngPoint {
        if (!isValidCoordinate(rawOrigin.lat, rawOrigin.lng)) return rawOrigin
        if (!isEligibleForEntrancePinOriginSnap(speedMph = speedMph, isGarageMuteActive = isGarageMuteActive)) {
            return rawOrigin
        }
        if (favorites.isEmpty() || !matchRadiusMeters.isFinite() || matchRadiusMeters <= 0.0) {
            return rawOrigin
        }

        var nearestPin: LatLngPoint? = null
        var nearestDistMeters = Double.POSITIVE_INFINITY
        for (fav in favorites) {
            if (!fav.hasEntrancePin) continue
            val pinLat = fav.entranceLat ?: continue
            val pinLon = fav.entranceLon ?: continue
            if (!isValidCoordinate(pinLat, pinLon)) continue
            val entrancePt = LatLngPoint(pinLat, pinLon)
            var bestFavDist = AheadFilter.haversineMeters(rawOrigin, entrancePt)
            if (isValidCoordinate(fav.destination.lat, fav.destination.lng)) {
                val destDist = AheadFilter.haversineMeters(
                    rawOrigin,
                    LatLngPoint(fav.destination.lat, fav.destination.lng)
                )
                if (destDist < bestFavDist) {
                    bestFavDist = destDist
                }
            }
            if (bestFavDist <= matchRadiusMeters && bestFavDist < nearestDistMeters) {
                nearestDistMeters = bestFavDist
                nearestPin = entrancePt
            }
        }
        return nearestPin ?: rawOrigin
    }

    fun startRoute(destination: RouteDestination, autoSimulate: Boolean = false) {
        if (isSimulationActive()) return
        val effectiveDestination = resolveDestinationWithFavoriteEntrancePin(destination)
        val usedEntrancePinOverride = effectiveDestination !== destination
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        fasterRouteDismissJob?.cancel()
        quickCycleNoticeDismissJob?.cancel()
        quickCycleNoticeDismissJob = null
        simulationJob?.cancel()
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        resetDestinationEntranceGuard()
        clearRejectedCorridors()
        clearAlternativeCycleTracking()
        clearPreservedTraversedRouteTail()
        rerouteInFlight = false
        isTrafficReevaluating = false
        pendingTimeoutRetryReroute = false
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        lastTrafficReevalAtMs = System.currentTimeMillis()
        alternativePlans = emptyList()
        activeAlternativeIndex = 0
        activeRouteFallbackReason = null
        detourSideSign = 1
        clearCachedOfflineRouteState()
        RadarAppState.updateActivePitStop(null)
        RadarAppState.updateTrafficSavingsNotice(null)
        RadarAppState.clearQuickRerouteCandidateDelta()
        RadarAppState.clearQuickRerouteCycleDeltaNotice()
        RadarAppState.updateFasterRouteOffer(null)
        RadarAppState.clearRoutingFallbackNotice()

        val nowMs = System.currentTimeMillis()
        val startedWithGpsLost = RadarAppState.gpsLossMuteState.value.isGpsLost
        val startedWithValidatedInternet = isValidatedInternetConnected()
        val strictOrigin = resolveStrictLiveOrigin(nowMs = nowMs)
        val resolvedOriginInfo = if (strictOrigin != null) {
            ResolvedRoutingOrigin(point = strictOrigin, usedDeadZoneFallback = false)
        } else {
            resolveOriginForRouting(nowMs = nowMs)
        }
        val currentSpeedMph = RadarAppState.currentSpeedMph.value
        val garageMuteActive = RadarAppState.isGpsLossRadarMuteActive()
        val snappedOriginPoint = resolvedOriginInfo?.point?.let { rawOrigin ->
            resolveOriginWithFavoriteEntrancePin(
                rawOrigin = rawOrigin,
                speedMph = currentSpeedMph,
                isGarageMuteActive = garageMuteActive
            )
        }
        val usedEntrancePinOriginSnap = resolvedOriginInfo != null &&
            snappedOriginPoint != null &&
            snappedOriginPoint !== resolvedOriginInfo.point
        val liveLoc = RadarAppState.currentLocation.value
        val usedFallbackOrigin = resolvedOriginInfo == null || resolvedOriginInfo.usedDeadZoneFallback
        pendingFirstFixReroute = usedFallbackOrigin
        pendingOutdoorMultiRouteUpgrade = shouldArmOutdoorMultiRouteUpgrade(
            isGpsLost = startedWithGpsLost,
            usedFallbackOrigin = usedFallbackOrigin,
            isValidatedInternetConnected = startedWithValidatedInternet,
            isUsingCachedOfflineRoute = _isUsingCachedOfflineRoute.value,
            usedOsrmFallback = false,
            rankedPlanCount = 0,
            maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES
        )
        if (pendingOutdoorMultiRouteUpgrade) {
            ensureNetworkCallbackRegisteredIfNeeded()
        }
        if (liveLoc != null && isLiveLocationFreshAndAccurate(liveLoc, nowMs)) {
            lastKnownLocation = Location(liveLoc)
            lastValidLiveLocation = Location(liveLoc)
        }

        val initialOrigin = snappedOriginPoint
            ?: LatLngPoint(effectiveDestination.lat - 0.04, effectiveDestination.lng - 0.04)
        val sanitizedHeading = if (usedFallbackOrigin || usedEntrancePinOriginSnap) {
            null
        } else {
            resolveSanitizedVehicleHeadingDeg(liveLoc, nowMs = nowMs)
        }

        val directPreview = buildDirectCorridorPreview(initialOrigin, effectiveDestination)
        applyPlan(
            plan = directPreview,
            alternatives = listOf(directPreview),
            selectedIndex = 0,
            updateFallbackNotice = false
        )

        val providerLabel = MapProviderRegistry.activeRoutingProviderLabel()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Routing to ${effectiveDestination.name}...")
        if (usedEntrancePinOriginSnap) {
            RadarAppState.appendLog(
                "NAV",
                "Favorite Entrance Pin origin snap active — starting route from (${String.format(java.util.Locale.US, "%.5f, %.5f", initialOrigin.lat, initialOrigin.lng)}) with heading omitted"
            )
        }
        if (usedEntrancePinOverride) {
            RadarAppState.appendLog(
                "NAV",
                "Favorite Entrance Pin active for ${effectiveDestination.name} — routing directly to (${String.format(java.util.Locale.US, "%.5f, %.5f", effectiveDestination.lat, effectiveDestination.lng)})"
            )
        }
        if (usedFallbackOrigin) {
            val detail = resolvedOriginInfo?.fallbackReason ?: "temporary origin"
            RadarAppState.appendLog(
                "NAV",
                "Dead-zone origin fallback ($detail) — dispatching $providerLabel route immediately & armed first-fix refresh -> ${effectiveDestination.name}"
            )
        } else {
            RadarAppState.appendLog("NAV", "Computing fastest $providerLabel route -> ${effectiveDestination.name}")
        }

        rerouteInFlight = true
        routeCalculationJob = scope.launch {
            var thrillingDeferred: Deferred<OpenRoutePlan?>? = null
            try {
                val resolvedOrigin = if (resolvedOriginInfo == null) {
                    val fusedLast = resolveFusedLastLocation()
                    if (fusedLast != null) {
                        lastKnownLocation = Location(fusedLast)
                        LatLngPoint(fusedLast.latitude, fusedLast.longitude)
                    } else {
                        initialOrigin
                    }
                } else {
                    initialOrigin
                }
                val settingsSnapshot = RadarAppState.settings.value
                val preflightStraightDistMeters = AheadFilter.haversineMeters(
                    resolvedOrigin,
                    LatLngPoint(effectiveDestination.lat, effectiveDestination.lng)
                )
                val shouldLaunchThrilling = settingsSnapshot.twistyRouteEnabled &&
                    TomTomRoutingClient.resolvePreFlightFallbackReason() == null &&
                    preflightStraightDistMeters.isFinite() &&
                    preflightStraightDistMeters >= DRIVERS_ROUTE_MIN_DISTANCE_METERS * 0.5 &&
                    preflightStraightDistMeters <= DRIVERS_ROUTE_MAX_DISTANCE_METERS
                if (shouldLaunchThrilling) {
                    thrillingDeferred = async {
                        TomTomRoutingClient.fetchThrillingRouteSuspend(
                            origin = resolvedOrigin,
                            destination = effectiveDestination,
                            avoidTolls = settingsSnapshot.avoidTolls,
                            avoidHighways = settingsSnapshot.avoidHighways,
                            vehicleHeadingDeg = sanitizedHeading,
                            windingness = settingsSnapshot.twistyWindingness,
                            hilliness = settingsSnapshot.twistyHilliness,
                            timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                        )
                    }
                }
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = resolvedOrigin,
                    destination = effectiveDestination,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (routeRequestSeq.get() != requestToken ||
                    RadarAppState.activeDestination.value?.placeId != effectiveDestination.placeId
                ) {
                    thrillingDeferred?.cancel()
                    return@launch
                }
                val rankedPlans = result.routes
                if (rankedPlans.isNotEmpty()) {
                    pendingTimeoutRetryReroute = false
                    val primary = rankedPlans.first()
                    applyPlan(
                        plan = primary,
                        alternatives = rankedPlans,
                        selectedIndex = 0,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason
                    )
                    val shouldArmPostFetchUpgrade = shouldArmOutdoorMultiRouteUpgrade(
                        isGpsLost = startedWithGpsLost || RadarAppState.gpsLossMuteState.value.isGpsLost,
                        usedFallbackOrigin = usedFallbackOrigin,
                        isValidatedInternetConnected = startedWithValidatedInternet && isValidatedInternetConnected(),
                        isUsingCachedOfflineRoute = _isUsingCachedOfflineRoute.value,
                        usedOsrmFallback = result.usedOsrmFallback || isOsrmFallbackPlan(primary),
                        rankedPlanCount = rankedPlans.size,
                        maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES
                    )
                    pendingOutdoorMultiRouteUpgrade = shouldArmPostFetchUpgrade
                    if (shouldArmPostFetchUpgrade) {
                        outdoorUpgradeGate.reset()
                        outdoorUpgradeBackoffAttempt = 0
                        ensureNetworkCallbackRegisteredIfNeeded()
                    } else {
                        unregisterNetworkCallbackIfIdle()
                    }
                    if (routeRequestSeq.get() == requestToken) {
                        rerouteInFlight = false
                        clearRecalculatingUiFlags(effectiveDestination.placeId)
                    }
                    val altSuffix = if (rankedPlans.size > 1) " (${rankedPlans.size} routes)" else ""
                    val trafficSuffix = if (primary.trafficDelaySeconds >= 60) {
                        " • +${(primary.trafficDelaySeconds / 60.0).roundToInt()}m traffic"
                    } else {
                        ""
                    }
                    RadarAppState.updateNavSdkStatus(
                        NavSdkStatus.NAVIGATING,
                        "Guiding to ${effectiveDestination.name}$trafficSuffix$altSuffix"
                    )
                    enqueueReturnRoutePrefetch(
                        origin = resolveReturnOriginForDestination(effectiveDestination),
                        lastTripOrigin = resolvedOrigin,
                        sourceTag = "outbound_route_success"
                    )
                    if (autoSimulate) {
                        enableAutoDriveSimulation()
                    }
                    awaitAndAttachDriversRouteIfFenced(
                        thrillingDeferred = thrillingDeferred,
                        requestToken = requestToken,
                        expectedDestinationPlaceId = effectiveDestination.placeId,
                        primaryPlan = primary,
                        initialRankedPlans = rankedPlans,
                        usedOsrmFallback = result.usedOsrmFallback,
                        twistyEnabled = settingsSnapshot.twistyRouteEnabled,
                        detourCap = settingsSnapshot.twistyMaxDetourCap
                    )
                } else {
                    thrillingDeferred?.cancel()
                    val activatedCached = tryActivateCachedOfflineRoute(
                        origin = resolvedOrigin,
                        destination = effectiveDestination,
                        requestToken = requestToken
                    )
                    if (!activatedCached) {
                        pendingTimeoutRetryReroute = true
                        pendingOutdoorMultiRouteUpgrade = true
                        outdoorUpgradeGate.reset()
                        outdoorUpgradeBackoffAttempt = 0
                        ensureNetworkCallbackRegisteredIfNeeded()
                        val statusMsg = when {
                            result.timedOut -> "Route timed out (10s) — retrying on next fix"
                            result.rejectedDetached -> "Route detached from GPS — retrying on next fix"
                            else -> "Routing offline — retrying on next fix"
                        }
                        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, statusMsg)
                        RadarAppState.appendLog("NAV", "$statusMsg -> ${effectiveDestination.name}", isWarning = true)
                    }
                }
            } finally {
                thrillingDeferred?.cancel()
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    clearRecalculatingUiFlags(effectiveDestination.placeId)
                }
            }
        }
    }

    /**
     * Recalculates the active route silently when the driver toggles Avoid Tolls or Avoid Highways.
     */
    fun recalculateForRoutePreferences() {
        if (isSimulationActive()) return
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        val currentDest = RadarAppState.activeDestination.value ?: return
        val nowMs = System.currentTimeMillis()
        val origin = resolveStrictLiveOrigin(nowMs = nowMs) ?: run {
            pendingTimeoutRetryReroute = true
            activePlan?.let { currentPlan ->
                if (isOsrmFallbackPlan(currentPlan)) {
                    publishRoutingFallbackNoticeForPlan(
                        plan = currentPlan,
                        usedOsrmFallback = true,
                        fallbackReason = activeRouteFallbackReason,
                        emitNewEventId = true
                    )
                }
            }
            RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Waiting for live GPS fix — retrying automatically")
            RadarAppState.appendLog(
                "NAV",
                "Route preference update deferred — no live GPS/DR origin (never falling back to Home/trip-start)",
                isWarning = true
            )
            return
        }
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)
        val activeStop = RadarAppState.activePitStop.value

        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        isTrafficReevaluating = false
        RadarAppState.updateFasterRouteOffer(null)
        val previousStep = RadarAppState.navStepPreview.value
        rerouteInFlight = true
        lastRerouteAtMs = nowMs
        val settings = RadarAppState.settings.value
        val prefTags = buildList {
            if (settings.avoidTolls) add("No Tolls")
            if (settings.avoidHighways) add("No Hwys")
        }.joinToString(" • ").ifBlank { "Fastest" }
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Updating route ($prefTags)...")

        routeCalculationJob = scope.launch {
            var applied = false
            var thrillingDeferred: Deferred<OpenRoutePlan?>? = null
            try {
                val waypoint = activeStop?.let { LatLngPoint(it.lat, it.lng) }
                val preflightStraightDistMeters = AheadFilter.haversineMeters(
                    origin,
                    LatLngPoint(currentDest.lat, currentDest.lng)
                )
                val shouldLaunchThrilling = waypoint == null &&
                    settings.twistyRouteEnabled &&
                    TomTomRoutingClient.resolvePreFlightFallbackReason() == null &&
                    preflightStraightDistMeters.isFinite() &&
                    preflightStraightDistMeters >= DRIVERS_ROUTE_MIN_DISTANCE_METERS * 0.5 &&
                    preflightStraightDistMeters <= DRIVERS_ROUTE_MAX_DISTANCE_METERS
                if (shouldLaunchThrilling) {
                    thrillingDeferred = async {
                        TomTomRoutingClient.fetchThrillingRouteSuspend(
                            origin = origin,
                            destination = currentDest,
                            avoidTolls = settings.avoidTolls,
                            avoidHighways = settings.avoidHighways,
                            vehicleHeadingDeg = sanitizedHeading,
                            windingness = settings.twistyWindingness,
                            hilliness = settings.twistyHilliness,
                            timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                        )
                    }
                }
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = origin,
                    destination = currentDest,
                    waypoint = waypoint,
                    avoidTolls = settings.avoidTolls,
                    avoidHighways = settings.avoidHighways,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (!isRouteGenerationCurrent(requestToken) ||
                    RadarAppState.activeDestination.value?.placeId != currentDest.placeId
                ) {
                    thrillingDeferred?.cancel()
                    return@launch
                }
                val plans = result.routes
                val chosen = plans.firstOrNull()
                if (chosen != null) {
                    pendingTimeoutRetryReroute = false
                    applied = true
                    applyPlan(
                        plan = chosen,
                        alternatives = plans,
                        selectedIndex = 0,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        previousOriginOverride = origin
                    )
                    if (routeRequestSeq.get() == requestToken) {
                        rerouteInFlight = false
                        clearRecalculatingUiFlags(currentDest.placeId)
                    }
                    lastTrafficReevalAtMs = System.currentTimeMillis()
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Route updated ($prefTags)")
                    RadarAppState.appendLog("NAV", "Recalculated ${chosen.routingProvider} route with preferences: $prefTags")
                    if (waypoint == null) {
                        awaitAndAttachDriversRouteIfFenced(
                            thrillingDeferred = thrillingDeferred,
                            requestToken = requestToken,
                            expectedDestinationPlaceId = currentDest.placeId,
                            primaryPlan = chosen,
                            initialRankedPlans = plans,
                            usedOsrmFallback = result.usedOsrmFallback,
                            twistyEnabled = settings.twistyRouteEnabled,
                            detourCap = settings.twistyMaxDetourCap
                        )
                    }
                } else {
                    thrillingDeferred?.cancel()
                    pendingTimeoutRetryReroute = true
                    val msg = when {
                        result.timedOut -> "Route update timed out (10s) — retrying on next fix"
                        result.rejectedDetached -> "Route update detached — retrying on next fix"
                        else -> "Route update offline — retrying on next fix"
                    }
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, msg)
                    RadarAppState.appendLog("NAV", msg, isWarning = true)
                }
            } finally {
                thrillingDeferred?.cancel()
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    if (!applied) {
                        restorePreviewAfterRecalcFailure(previousStep, currentDest.placeId)
                    } else {
                        clearRecalculatingUiFlags(currentDest.placeId)
                    }
                }
            }
        }
    }

    /**
     * Adds [poi] as an intermediate pit-stop waypoint along the active route (`origin -> poi -> destination`),
     * or starts direct navigation to [poi] if currently in Cruise Mode.
     */
    fun setPitStopWaypoint(poi: RoutePoi) {
        if (isSimulationActive()) return
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        val currentDest = RadarAppState.activeDestination.value
        if (currentDest == null) {
            RadarAppState.startNavigation(poi.toRouteDestination())
            return
        }
        val nowMs = System.currentTimeMillis()
        RadarAppState.updateActivePitStop(poi)
        RadarAppState.updateTrafficSavingsNotice(null)
        val origin = resolveStrictLiveOrigin(nowMs = nowMs) ?: run {
            pendingTimeoutRetryReroute = true
            RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Pit-stop saved — waiting for live GPS fix")
            RadarAppState.appendLog(
                "PIT-STOP",
                "Pit-stop route deferred — no live GPS/DR origin (never falling back to Home/trip-start)",
                isWarning = true
            )
            return
        }
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)

        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        isTrafficReevaluating = false
        RadarAppState.updateFasterRouteOffer(null)
        val previousStep = RadarAppState.navStepPreview.value
        rerouteInFlight = true
        lastRerouteAtMs = nowMs
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Adding pit-stop: ${poi.name}...")
        RadarAppState.appendLog("PIT-STOP", "Routing via ${poi.name} (${poi.category.shortLabel}) -> ${currentDest.name}")

        routeCalculationJob = scope.launch {
            var applied = false
            try {
                val waypointPt = LatLngPoint(poi.lat, poi.lng)
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = origin,
                    destination = currentDest,
                    waypoint = waypointPt,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (!isRouteGenerationCurrent(requestToken) ||
                    RadarAppState.activeDestination.value?.placeId != currentDest.placeId
                ) {
                    return@launch
                }
                val plans = result.routes
                val chosen = plans.firstOrNull()
                if (chosen != null) {
                    pendingTimeoutRetryReroute = false
                    applied = true
                    applyPlan(
                        plan = chosen,
                        alternatives = plans,
                        selectedIndex = 0,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        previousOriginOverride = origin
                    )
                    lastTrafficReevalAtMs = System.currentTimeMillis()
                    RadarAppState.updateNavSdkStatus(
                        NavSdkStatus.NAVIGATING,
                        "Stop: ${poi.name} -> ${currentDest.name}"
                    )
                    RadarAppState.appendLog("PIT-STOP", "Pit-stop active: ${poi.name}")
                } else {
                    pendingTimeoutRetryReroute = true
                    val statusMsg = when {
                        result.timedOut -> "Pit-stop timed out (10s) — retrying on next fix"
                        result.rejectedDetached -> "Pit-stop route detached — retrying on next fix"
                        else -> "Pit-stop saved (routing offline — retrying on next fix)"
                    }
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, statusMsg)
                    RadarAppState.appendLog("PIT-STOP", "Could not fetch waypoint route; keeping current path", isWarning = true)
                }
            } finally {
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    if (!applied) {
                        restorePreviewAfterRecalcFailure(previousStep, currentDest.placeId)
                    } else {
                        clearRecalculatingUiFlags(currentDest.placeId)
                    }
                }
            }
        }
    }

    /**
     * Removes the active intermediate pit-stop and silently recalculates the direct fastest route.
     */
    fun clearPitStopWaypoint(reason: String = "Skipped pit-stop") {
        if (isSimulationActive()) return
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        val previousStop = RadarAppState.activePitStop.value ?: return
        RadarAppState.updateActivePitStop(null)
        RadarAppState.appendLog("PIT-STOP", "$reason: ${previousStop.name}")

        // AUD-13 hygiene: cancel all in-flight route, traffic re-eval, faster-route, and cached
        // upgrade work BEFORE any early return so the skipped pit stop can never resurface.
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        isTrafficReevaluating = false
        rerouteInFlight = false
        RadarAppState.updateFasterRouteOffer(null)

        val currentDest = RadarAppState.activeDestination.value ?: return
        val nowMs = System.currentTimeMillis()
        val origin = resolveStrictLiveOrigin(nowMs = nowMs) ?: run {
            pendingTimeoutRetryReroute = true
            clearRecalculatingUiFlags(currentDest.placeId)
            RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Waiting for live GPS fix — retrying automatically")
            return
        }
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)

        val previousStep = RadarAppState.navStepPreview.value
        rerouteInFlight = true
        lastRerouteAtMs = nowMs
        routeCalculationJob = scope.launch {
            var applied = false
            try {
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = origin,
                    destination = currentDest,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (!isRouteGenerationCurrent(requestToken) ||
                    RadarAppState.activeDestination.value?.placeId != currentDest.placeId
                ) {
                    return@launch
                }
                val plans = result.routes
                val chosen = plans.firstOrNull()
                if (chosen != null) {
                    pendingTimeoutRetryReroute = false
                    applied = true
                    applyPlan(
                        plan = chosen,
                        alternatives = plans,
                        selectedIndex = 0,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        previousOriginOverride = origin
                    )
                    lastTrafficReevalAtMs = System.currentTimeMillis()
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Direct route -> ${currentDest.name}")
                } else {
                    pendingTimeoutRetryReroute = true
                    val msg = when {
                        result.timedOut -> "Direct route timed out (10s) — retrying on next fix"
                        result.rejectedDetached -> "Direct route detached — retrying on next fix"
                        else -> "Direct route offline — retrying on next fix"
                    }
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, msg)
                    RadarAppState.appendLog("PIT-STOP", msg, isWarning = true)
                }
            } finally {
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    if (!applied) {
                        restorePreviewAfterRecalcFailure(previousStep, currentDest.placeId)
                    } else {
                        clearRecalculatingUiFlags(currentDest.placeId)
                    }
                }
            }
        }
    }

    /**
     * Manual 1-tap quick reroute / detour:
     * 1. **Fast Local Cycle**: If multiple cached alternatives are fresh (`<= 90s`, start within
     *    `150m` of live origin) and unvisited indices remain, immediately advances to the next
     *    distinct alternative without zooming out to Route Overview and emits a 2s notice.
     * 2. **Fresh Fetch With Rejected-Turn Filtering**: Otherwise cancels any in-flight route job,
     *    records the current route's corridor/first-turn fingerprint in [rejectedCorridorFingerprints],
     *    queries TomTom (`maxAlternatives = 2`) from [resolveStrictLiveOrigin] under the hard 10s
     *    timeout + detached-polyline retry (`> 100m`), deduplicates identical polylines, and picks
     *    the first non-rejected route.
     * 3. **2-Step Escape Chain**: If all returned routes still match a rejected immediate turn,
     *    tries ONE straight-ahead `~200m` continuation `viaPoint` request along the last valid
     *    forward travel heading (accepted only if attached `<= 100m` and ETA `<= max(+5 min, 1.25x)`),
     *    falling back to the least-bad non-identical alternative from the fresh response.
     * Always clears [rerouteInFlight] and UI loading flags inside a `try/finally` block.
     */
    fun reroute(bypassDetour: Boolean = false) {
        if (isSimulationActive()) return
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        val logTag = if (bypassDetour) "DETOUR" else "REROUTE"
        val currentDest = RadarAppState.activeDestination.value ?: run {
            RadarAppState.appendLog(logTag, "No active destination for manual reroute", isWarning = true)
            return
        }

        val nowMs = System.currentTimeMillis()
        val origin = resolveStrictLiveOrigin(nowMs = nowMs)
        val activeStop = RadarAppState.activePitStop.value

        // Fast Local Cycle: switch immediately among fresh cached alternatives before hitting network
        if (origin != null && activeStop == null && !rerouteInFlight) {
            val cached = alternativePlans
            val cachedStart = alternativesOriginCoord ?: cached.firstOrNull()?.points?.firstOrNull()
            val cacheAgeMs = nowMs - alternativesFetchedAtMs
            val cacheFresh = alternativesFetchedAtMs > 0L &&
                cacheAgeMs in 0L..QUICK_CYCLE_MAX_AGE_MS &&
                cachedStart != null &&
                AheadFilter.haversineMeters(origin, cachedStart) <= QUICK_CYCLE_MAX_ORIGIN_DRIFT_METERS

            if (cached.size > 1 && cacheFresh) {
                val nextIndex = synchronized(visitedAlternativeIndices) {
                    if (visitedAlternativeIndices.isEmpty() && activeAlternativeIndex in cached.indices) {
                        visitedAlternativeIndices.add(activeAlternativeIndex)
                    }
                    if (visitedAlternativeIndices.size >= cached.size) {
                        null
                    } else {
                        val currentActive = activePlan
                        var candidateIdx: Int? = null
                        for (offset in 1 until cached.size) {
                            val probeIdx = (activeAlternativeIndex + offset) % cached.size
                            if (probeIdx in visitedAlternativeIndices) continue
                            val probePlan = cached[probeIdx]
                            if (currentActive != null && arePolylinesEquivalent(currentActive, probePlan)) {
                                visitedAlternativeIndices.add(probeIdx)
                                continue
                            }
                            candidateIdx = probeIdx
                            break
                        }
                        candidateIdx?.also { visitedAlternativeIndices.add(it) }
                    }
                }
                if (nextIndex != null) {
                    val previousIdx = activeAlternativeIndex
                    val prevBaselineSec = RadarAppState.navStepPreview.value?.remainingSeconds?.takeIf { it > 0 }
                        ?: activePlan?.totalDurationSeconds
                        ?: 0
                    val cycleDelta = QuickRerouteDeltaFormatter.evaluateCycleDelta(
                        alternatives = cached,
                        previousActiveIndex = previousIdx,
                        selectedIndex = nextIndex,
                        fallbackBaselineSeconds = prevBaselineSec,
                        deadbandMinutes = RadarAppState.settings.value.clampedThinNavEtaDeadbandMinutes
                    )
                    val selectedPlan = cached[nextIndex]
                    selectRouteAlternative(index = nextIndex, preserveCycleState = true, publishCycleNotice = false)
                    val msg = formatQuickCycleStatusMessage(
                        plan = selectedPlan,
                        index = nextIndex,
                        alternatives = cached,
                        cycleDelta = cycleDelta
                    )
                    publishTransientQuickCycleNotice(message = msg, cycleDelta = cycleDelta)
                    RadarAppState.appendLog(logTag, "Fast 1-tap cycle -> $msg")
                    return
                }
            }
        }

        // Immediately cancel any in-flight route/traffic/upgrade job & OkHttp socket.
        // AUD-01: Do NOT wipe passedPolylineIndex before the replacement route actually commits;
        // preserve preReroutePassedIndex cleanly if the reroute fails, times out, or cancels.
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        isTrafficReevaluating = false
        RadarAppState.updateFasterRouteOffer(null)
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        resetDestinationEntranceGuard()
        val preReroutePassedIndex = maxOf(passedPolylineIndex, lastMatchedRoutePointIndex)

        if (origin == null) {
            rerouteInFlight = false
            pendingTimeoutRetryReroute = true
            clearRecalculatingUiFlags(currentDest.placeId)
            val msg = "Waiting for live GPS fix — retrying automatically"
            RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, msg)
            RadarAppState.appendLog(
                logTag,
                "Manual reroute deferred — no live GPS/DR origin (never using Home/trip-start or cached alternatives)",
                isWarning = true
            )
            return
        }

        val previousPlan = activePlan
        val previousFingerprint = previousPlan?.let { computeRouteCorridorFingerprint(it) }
        val baselineRemainingSec = RadarAppState.navStepPreview.value?.remainingSeconds?.takeIf { it > 0 }
            ?: previousPlan?.totalDurationSeconds
            ?: 0
        recordRejectedCorridor(previousPlan, origin, nowMs)

        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)
        val forwardTravelHeadingDeg = resolveForwardTravelHeadingDeg(nowMs = nowMs)
        val waypoint = activeStop?.let { LatLngPoint(it.lat, it.lng) }

        val previousStep = RadarAppState.navStepPreview.value
        rerouteInFlight = true
        lastRerouteAtMs = nowMs
        publishRecalculatingPreview(currentDest)
        RadarAppState.updateNavSdkStatus(
            NavSdkStatus.NAVIGATING,
            if (bypassDetour) "Finding alternate route..." else "Recalculating route..."
        )
        RadarAppState.appendLog(
            logTag,
            "Fresh ${if (bypassDetour) "detour" else "reroute"} from live origin (" +
                "${String.format(java.util.Locale.US, "%.5f,%.5f", origin.lat, origin.lng)}" +
                (sanitizedHeading?.let { ", hdg=$it°" } ?: ", hdg=omitted") +
                ") -> ${currentDest.name}"
        )

        val settingsSnapshot = RadarAppState.settings.value
        val requestStartElapsedMs = SystemClock.elapsedRealtime()

        routeCalculationJob = scope.launch {
            var applied = false
            try {
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = origin,
                    destination = currentDest,
                    waypoint = waypoint,
                    avoidTolls = settingsSnapshot.avoidTolls,
                    avoidHighways = settingsSnapshot.avoidHighways,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (routeRequestSeq.get() != requestToken ||
                    RadarAppState.activeDestination.value?.placeId != currentDest.placeId
                ) {
                    return@launch
                }
                val dedupedPlans = deduplicateRoutesByPolyline(result.routes)
                val checkNowMs = System.currentTimeMillis()
                val firstUnrejected = dedupedPlans.firstOrNull { candidate ->
                    !isCorridorFingerprintRejected(
                        fingerprint = computeRouteCorridorFingerprint(candidate),
                        nowMs = checkNowMs,
                        currentOrigin = origin
                    )
                }

                var finalChosen: OpenRoutePlan? = firstUnrejected
                var finalAlternatives: List<OpenRoutePlan> = dedupedPlans
                var usedOsrm = result.usedOsrmFallback
                var fallbackReason = result.fallbackReason
                var usedStraightAheadContinuation = false

                if (finalChosen == null && dedupedPlans.isNotEmpty()) {
                    // Escape Step 1: Try ONE straight-ahead ~200m continuation viaPoint request
                    val remainingBudgetMs = ROUTE_REQUEST_TIMEOUT_MS -
                        (SystemClock.elapsedRealtime() - requestStartElapsedMs)
                    if (forwardTravelHeadingDeg != null &&
                        remainingBudgetMs >= 1_200L &&
                        isNetworkConnected()
                    ) {
                        val forwardViaPoint = projectPointAhead(
                            origin = origin,
                            headingDeg = forwardTravelHeadingDeg,
                            distanceMeters = STRAIGHT_AHEAD_PROJECTION_METERS
                        )
                        RadarAppState.appendLog(
                            logTag,
                            "All ${dedupedPlans.size} fresh routes matched rejected turn — trying 200m straight-ahead continuation (hdg=${forwardTravelHeadingDeg.roundToInt()}°)"
                        )
                        val viaOutcome = withTimeoutOrNull(remainingBudgetMs) {
                            TomTomRoutingClient.fetchRoutesSuspend(
                                origin = origin,
                                destination = currentDest,
                                waypoint = waypoint,
                                avoidTolls = settingsSnapshot.avoidTolls,
                                avoidHighways = settingsSnapshot.avoidHighways,
                                vehicleHeadingDeg = null,
                                maxAlternatives = 0,
                                timeoutMs = remainingBudgetMs,
                                viaPoint = forwardViaPoint
                            )
                        }
                        if (viaOutcome == null) {
                            TomTomRoutingClient.cancelInFlightCalls()
                        }
                        if (routeRequestSeq.get() != requestToken ||
                            RadarAppState.activeDestination.value?.placeId != currentDest.placeId
                        ) {
                            return@launch
                        }
                        val continuationCandidate = viaOutcome?.routes
                            ?.firstOrNull { candidate ->
                                !isRouteDetachedFromOrigin(
                                    plan = candidate,
                                    origin = origin,
                                    maxDistanceMeters = DETACHED_POLYLINE_MAX_DISTANCE_METERS
                                )
                            }
                        val effectiveBaselineSec = if (baselineRemainingSec > 0) {
                            baselineRemainingSec
                        } else {
                            dedupedPlans.first().totalDurationSeconds
                        }
                        if (continuationCandidate != null &&
                            isStraightAheadEtaAcceptable(
                                candidateDurationSec = continuationCandidate.totalDurationSeconds,
                                baselineRemainingSec = effectiveBaselineSec
                            )
                        ) {
                            finalChosen = continuationCandidate
                            finalAlternatives = deduplicateRoutesByPolyline(listOf(continuationCandidate) + dedupedPlans)
                            usedOsrm = viaOutcome.usedOsrmFallback
                            fallbackReason = viaOutcome.fallbackReason
                            usedStraightAheadContinuation = true
                            RadarAppState.appendLog(
                                logTag,
                                "Accepted straight-ahead continuation (${continuationCandidate.totalDurationSeconds}s vs baseline ${effectiveBaselineSec}s)"
                            )
                        } else if (continuationCandidate != null) {
                            RadarAppState.appendLog(
                                logTag,
                                "Rejected straight-ahead continuation ETA (${continuationCandidate.totalDurationSeconds}s exceeds cap for ${effectiveBaselineSec}s baseline)",
                                isWarning = true
                            )
                        }
                    }

                    // Escape Step 2: Pick the least-bad non-identical fresh alternative rather than stalling
                    if (finalChosen == null) {
                        finalChosen = dedupedPlans.firstOrNull { candidate ->
                            previousFingerprint != null &&
                                computeRouteCorridorFingerprint(candidate) != previousFingerprint
                        } ?: dedupedPlans.firstOrNull { candidate ->
                            previousPlan != null && !arePolylinesEquivalent(previousPlan, candidate)
                        } ?: dedupedPlans.first()
                    }
                }

                if (finalChosen != null) {
                    val orderedAlternatives = buildList(finalAlternatives.size) {
                        add(finalChosen)
                        finalAlternatives.forEach { plan ->
                            if (plan !== finalChosen && !arePolylinesEquivalent(plan, finalChosen)) {
                                add(plan)
                            }
                        }
                    }
                    pendingTimeoutRetryReroute = false
                    applied = true
                    applyPlan(
                        plan = finalChosen,
                        alternatives = orderedAlternatives,
                        selectedIndex = 0,
                        usedOsrmFallback = usedOsrm,
                        fallbackReason = fallbackReason,
                        preserveCycleState = false,
                        preserveRejectedCorridors = true,
                        previousOriginOverride = origin,
                        previousPassedIndexOverride = preReroutePassedIndex
                    )
                    resetAlternativeCycleTracking(
                        fetchedAtMs = System.currentTimeMillis(),
                        originCoord = origin,
                        selectedIndex = 0
                    )
                    lastTrafficReevalAtMs = System.currentTimeMillis()
                    val cycleDelta = if (baselineRemainingSec > 0) {
                        QuickRerouteDeltaFormatter.evaluateCycleDelta(
                            alternatives = orderedAlternatives,
                            previousActiveIndex = -1,
                            selectedIndex = 0,
                            fallbackBaselineSeconds = baselineRemainingSec,
                            deadbandMinutes = settingsSnapshot.clampedThinNavEtaDeadbandMinutes
                        )
                    } else {
                        null
                    }
                    val msg = if (usedStraightAheadContinuation) {
                        val corridor = extractCleanCorridorLabel(finalChosen)
                        val deltaSuffix = cycleDelta?.let { " (${it.label})" }.orEmpty()
                        if (corridor.isNotBlank()) {
                            "Straight ahead • via $corridor$deltaSuffix"
                        } else {
                            "Straight ahead route$deltaSuffix"
                        }
                    } else {
                        formatQuickCycleStatusMessage(
                            plan = finalChosen,
                            index = 0,
                            alternatives = orderedAlternatives,
                            cycleDelta = cycleDelta
                        )
                    }
                    publishTransientQuickCycleNotice(message = msg, cycleDelta = cycleDelta)
                    RadarAppState.appendLog(logTag, msg)
                } else {
                    pendingTimeoutRetryReroute = true
                    val statusMsg = when {
                        result.timedOut -> "Reroute timed out (10s) — retrying on next fix"
                        result.rejectedDetached -> "Route detached from GPS — retrying on next fix"
                        else -> "Routing offline — retrying on next fix"
                    }
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, statusMsg)
                    RadarAppState.appendLog(logTag, statusMsg, isWarning = true)
                }
            } finally {
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    if (!applied) {
                        restorePreviewAfterRecalcFailure(previousStep, currentDest.placeId)
                    } else {
                        clearRecalculatingUiFlags(currentDest.placeId)
                    }
                }
            }
        }
    }

    /**
     * Manual route recalculation entry point delegating to [reroute].
     */
    fun recalculateRoute() = reroute(bypassDetour = false)

    /**
     * Requests a 1-tap quick route cycle / alternate corridor from the strict live vehicle origin
     * without forcing Route Overview zoom-out.
     */
    fun requestDetourRoute() = reroute(bypassDetour = true)

    /**
     * Pure-local 1-tap cycle across cached [alternativePlans] without network I/O.
     * Skips corridors present in active (`60 s / 300 m`) [rejectedCorridorFingerprints] when
     * picking the next eligible alternative, falling back to
     * `(activeAlternativeIndex + 1) % alternativePlans.size`.
     */
    fun cycleAlternativeRoute(): Boolean {
        if (isSimulationActive()) return false
        val currentAlternatives = alternativePlans
        if (currentAlternatives.size <= 1) return false
        val nextIndex = resolveNextAlternativeRouteIndex(
            alternatives = currentAlternatives,
            activeIndex = activeAlternativeIndex
        ) ?: return false
        return selectRouteAlternative(
            index = nextIndex,
            preserveCycleState = true,
            publishCycleNotice = true
        )
    }

    /**
     * Immediately promotes the alternative route at [index] to the active primary route,
     * refreshing shared route geometry and turn-by-turn state (automatically synced to Android Auto).
     */
    fun selectRouteAlternative(index: Int): Boolean =
        selectRouteAlternative(index = index, preserveCycleState = true, publishCycleNotice = true)

    private fun selectRouteAlternative(
        index: Int,
        preserveCycleState: Boolean,
        publishCycleNotice: Boolean
    ): Boolean {
        if (isSimulationActive()) return false
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        val currentAlternatives = alternativePlans
        val selectedPlan = currentAlternatives.getOrNull(index) ?: return false
        val previousActiveIndex = activeAlternativeIndex
        if (index == previousActiveIndex &&
            activePlan != null &&
            (activePlan === selectedPlan || isSameCorridorAsActive(activePlan!!, selectedPlan))
        ) {
            return true
        }
        val previousRemainingSeconds = RadarAppState.navStepPreview.value?.remainingSeconds?.takeIf { it > 0 }
            ?: activePlan?.totalDurationSeconds
            ?: 0
        val cycleDelta = if (publishCycleNotice) {
            QuickRerouteDeltaFormatter.evaluateCycleDelta(
                alternatives = currentAlternatives,
                previousActiveIndex = previousActiveIndex,
                selectedIndex = index,
                fallbackBaselineSeconds = previousRemainingSeconds,
                deadbandMinutes = RadarAppState.settings.value.clampedThinNavEtaDeadbandMinutes
            )
        } else {
            null
        }
        // AUD-06/AUD-13: Fence against stale in-flight reroutes, traffic re-evals, and cached upgrades.
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        rerouteInFlight = false
        isTrafficReevaluating = false
        RadarAppState.updateFasterRouteOffer(null)
        applyPlan(
            plan = selectedPlan,
            alternatives = currentAlternatives,
            selectedIndex = index,
            usedOsrmFallback = isOsrmFallbackPlan(selectedPlan),
            fallbackReason = activeRouteFallbackReason,
            emitNewFallbackEventId = false,
            preserveCycleState = preserveCycleState,
            preserveRejectedCorridors = true,
            previousOriginOverride = resolveStrictLiveOrigin()
        )
        lastTrafficReevalAtMs = System.currentTimeMillis()
        if (publishCycleNotice) {
            val msg = formatQuickCycleStatusMessage(
                plan = selectedPlan,
                index = index,
                alternatives = currentAlternatives,
                cycleDelta = cycleDelta
            )
            publishTransientQuickCycleNotice(message = msg, cycleDelta = cycleDelta)
            RadarAppState.appendLog("NAV", msg)
        }
        return true
    }

    internal fun seedAlternativePlansForTest(plans: List<OpenRoutePlan>, selectedIndex: Int = 0) {
        if (plans.isEmpty()) {
            clearActivePlanState()
            return
        }
        val clamped = selectedIndex.coerceIn(0, plans.lastIndex)
        val selected = plans.getOrNull(clamped) ?: return
        applyPlan(selected, alternatives = plans, selectedIndex = clamped)
    }

    internal fun isOsrmFallbackPlan(
        plan: OpenRoutePlan,
        usedOsrmFallback: Boolean = false
    ): Boolean = usedOsrmFallback ||
        plan.routingProvider.equals(TomTomRoutingClient.OSRM_FALLBACK_PROVIDER_LABEL, ignoreCase = true)

    private fun publishRoutingFallbackNoticeForPlan(
        plan: OpenRoutePlan,
        usedOsrmFallback: Boolean,
        fallbackReason: String?,
        emitNewEventId: Boolean = true
    ) {
        if (!isOsrmFallbackPlan(plan, usedOsrmFallback)) {
            activeRouteFallbackReason = null
            RadarAppState.clearRoutingFallbackNotice()
            return
        }
        val resolvedReason = fallbackReason
            ?: activeRouteFallbackReason
            ?: TomTomRoutingClient.resolvePreFlightFallbackReason()
            ?: RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE
        activeRouteFallbackReason = resolvedReason
        val settings = RadarAppState.settings.value
        val currentNotice = RadarAppState.routingFallbackNotice.value
        val eventId = if (emitNewEventId || !currentNotice.isZeroKeyOsrmFallback || currentNotice.routeEventId <= 0L) {
            RadarAppState.nextRoutingFallbackEventId()
        } else {
            currentNotice.routeEventId
        }
        RadarAppState.updateRoutingFallbackNotice(
            RoutingFallbackNotice.activeOsrmFallback(
                avoidTolls = settings.avoidTolls,
                avoidHighways = settings.avoidHighways,
                fallbackReason = resolvedReason,
                routeEventId = eventId
            )
        )
    }

    private fun applyPlan(
        plan: OpenRoutePlan,
        alternatives: List<OpenRoutePlan> = listOf(plan),
        selectedIndex: Int = 0,
        usedOsrmFallback: Boolean = false,
        fallbackReason: String? = null,
        updateFallbackNotice: Boolean = true,
        emitNewFallbackEventId: Boolean = true,
        preserveCycleState: Boolean = false,
        preserveRejectedCorridors: Boolean = false,
        isCachedOfflinePlan: Boolean = false,
        previousOriginOverride: LatLngPoint? = null,
        previousPassedIndexOverride: Int? = null
    ) {
        if (isCachedOfflinePlan) {
            _isUsingCachedOfflineRoute.value = true
        } else {
            clearCachedOfflineRouteState()
        }
        val normalizedSteps = ActiveNavigationState.normalizeStepLegDistances(plan.steps)
        val cleanedPlan = if (plan.points.size >= 4) {
            plan.copy(
                points = TomTomRoadSnapper.cleanPlannedRouteGeometry(plan.points),
                steps = normalizedSteps
            )
        } else {
            plan.copy(steps = normalizedSteps)
        }
        val previousPlan = activePlan
        val previousPassedIdx = previousPassedIndexOverride
            ?: maxOf(passedPolylineIndex, lastMatchedRoutePointIndex)
        val destinationChanged = previousPlan?.destination?.placeId != plan.destination.placeId
        val switchedToParallelCorridor = !destinationChanged &&
            isParallelCorridorReroute(previousPlan = previousPlan, candidatePlan = cleanedPlan)
        if (destinationChanged) {
            clearPreservedTraversedRouteTail()
        } else if (previousPlan != null &&
            !isDirectCorridorPreviewPlan(previousPlan) &&
            previousPlan.points.size >= 2
        ) {
            val captureAnchor = previousOriginOverride
                ?: resolveStrictLiveOrigin()
                ?: lastValidRoadSnappedPoint
                ?: RadarAppState.currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
            val traversedPrefix = extractTraversedPrefix(
                routePoints = previousPlan.points,
                carPoint = captureAnchor,
                fallbackPassedIndex = previousPassedIdx
            )
            if (traversedPrefix.size >= 2) {
                appendTraversedRouteSegment(traversedPrefix)
            }
        }
        activePlan = cleanedPlan
        alternativePlans = alternatives
        activeAlternativeIndex = selectedIndex.coerceIn(0, (alternatives.size - 1).coerceAtLeast(0))
        if (destinationChanged || switchedToParallelCorridor) {
            resetCorridorAndRerouteLatchState(
                clearRejectedCorridorHistory = destinationChanged || (!preserveRejectedCorridors && !preserveCycleState),
                clearAlternativeCycleState = destinationChanged,
                clearPendingFirstFixReroute = !isDirectCorridorPreviewPlan(cleanedPlan)
            )
        } else {
            offRouteStrikeCount = 0
            fastOffCourseConsecutiveTicks = 0
            previousAutoRerouteCrossTrackMeters = null
            lastMatchedRoutePointIndex = 0
            passedPolylineIndex = 0
            lastValidRoadSnappedPoint = null
            lastObservedLateralMeters = null
            stepWatchdog.reset()
        }
        if (!preserveCycleState || destinationChanged || alternativesFetchedAtMs == 0L) {
            resetAlternativeCycleTracking(
                fetchedAtMs = System.currentTimeMillis(),
                originCoord = resolveStrictLiveOrigin() ?: cleanedPlan.points.firstOrNull(),
                selectedIndex = activeAlternativeIndex
            )
        } else {
            synchronized(visitedAlternativeIndices) {
                visitedAlternativeIndices.add(activeAlternativeIndex)
            }
        }

        val initialIdx = if (cleanedPlan.steps.size > 1 &&
            cleanedPlan.steps.firstOrNull()?.maneuverDirection == ManeuverDirection.DEPART
        ) {
            1
        } else {
            0
        }
        val isMidDriveSameDestReroute = previousPlan != null &&
            !destinationChanged &&
            !isDirectCorridorPreviewPlan(previousPlan)
        isMidDriveReroutePlan = isMidDriveSameDestReroute
        activeStepIndex = initialIdx
        trackedStepIndex = initialIdx
        promotedLegStepIndex = -1
        preVertexStaleRoadName = null
        lastNavRegimeLimitMph = RadarAppState.speedLimitMph.value
        if (!isMidDriveSameDestReroute) {
            lastNavCommittedRoadName = null
            lastNavCommittedHeadingDeg = null
        }
        lastMonotonicRemainingMeters = null
        lastLoggedClearedFinalStepKey = null
        stepWatchdog.resetStepProgress(initialIdx)
        etaStabilizer.reset()
        RadarAppState.recordGenuineCorridorPlanCommit()
        RadarAppState.updatePassedPolylineIndex(0)
        RadarAppState.updateRoutePoints(cleanedPlan.points)
        RadarAppState.updateRouteTunnelPointRanges(cleanedPlan.tunnelPointRanges)
        RadarAppState.updateRouteAlternatives(alternatives, activeAlternativeIndex)
        RadarAppState.updateActiveRouteStepState(cleanedPlan, initialIdx)

        val upcoming = cleanedPlan.steps.getOrNull(initialIdx) ?: cleanedPlan.steps.firstOrNull()
        val initialStepDistance = when {
            upcoming != null && upcoming.routeOffsetMeters > 0 -> upcoming.legDistanceMeters
            initialIdx == 1 -> cleanedPlan.steps.firstOrNull()?.legDistanceMeters
                ?: upcoming?.legDistanceMeters
                ?: plan.totalDistanceMeters
            else -> upcoming?.legDistanceMeters ?: plan.totalDistanceMeters
        }
        val initialTailMeters = if (cleanedPlan.steps.isNotEmpty()) {
            cleanedPlan.steps.drop(initialIdx + 1).sumOf { it.legDistanceMeters }
        } else {
            0
        }
        val initialRemainingMeters = if (cleanedPlan.steps.isNotEmpty()) {
            val stepSum = (initialStepDistance + initialTailMeters).coerceAtLeast(0)
            if (stepSum > 0) stepSum else plan.totalDistanceMeters
        } else {
            plan.totalDistanceMeters
        }
        lastMonotonicRemainingMeters = initialRemainingMeters
        currentStepInitialDistanceMeters = initialStepDistance.coerceAtLeast(150)
        val clampedDurationSec = clampDisplayedRemainingSeconds(
            remainingSeconds = plan.totalDurationSeconds,
            remainingMeters = plan.totalDistanceMeters.toDouble()
        )
        val initialIsHighway = upcoming?.let {
            isHighwayRoadForStep(plan = cleanedPlan, step = it, carPointIndex = 0)
        } ?: false
        val initialLanes = upcoming?.let {
            resolveLaneGuidanceForStep(
                plan = cleanedPlan,
                step = it,
                distanceToStepMeters = initialStepDistance,
                isHighway = initialIsHighway
            )
        }.orEmpty()
        val separatedDelaySec = computeSeparatedTrafficDelaySeconds(
            trafficAdjustedSeconds = clampedDurationSec,
            freeFlowSeconds = plan.noTrafficDurationSeconds,
            reportedDelaySeconds = plan.trafficDelaySeconds
        )
        val initialNextStep = cleanedPlan.steps.getOrNull(initialIdx + 1)
            ?.takeIf { it != upcoming && !ActiveNavigationState.isDuplicateManeuverSlot(it, upcoming) }
            ?.let { second ->
                val fixedNextLegMeters = ActiveNavigationState.resolveFixedLegDistanceMeters(
                    steps = cleanedPlan.steps,
                    stepIndex = initialIdx + 1
                )
                NextNavStepPreview(
                    instruction = second.instruction,
                    roadName = second.roadName,
                    distanceMeters = fixedNextLegMeters,
                    maneuverDirection = second.maneuverDirection,
                    exitNumber = second.exitNumber,
                    isHighwayRoad = isHighwayRoadForStep(plan = cleanedPlan, step = second, carPointIndex = 0)
                )
            }
        val initialPreview = NavStepPreview(
            instruction = upcoming?.instruction ?: "Proceed toward ${plan.destination.name}",
            roadName = upcoming?.roadName.orEmpty(),
            distanceMeters = initialStepDistance,
            remainingMeters = initialRemainingMeters,
            remainingSeconds = clampedDurationSec,
            maneuverDirection = upcoming?.maneuverDirection ?: ManeuverDirection.STRAIGHT,
            isRecalculating = false,
            trafficDelaySeconds = separatedDelaySec,
            historicDurationSeconds = plan.historicDurationSeconds,
            noTrafficDurationSeconds = plan.noTrafficDurationSeconds,
            routingProvider = plan.routingProvider,
            stepInitialDistanceMeters = currentStepInitialDistanceMeters,
            laneGuidance = initialLanes,
            exitNumber = upcoming?.exitNumber,
            isHighwayRoad = initialIsHighway,
            nextStep = initialNextStep
        )
        val initialEnteredLegRoad = resolveEnteredRouteLegRoadName(
            steps = cleanedPlan.steps,
            activeStepIndex = initialIdx
        )
        RadarAppState.updateActiveNavigationState(
            ActiveNavigationState.fromRoute(
                destination = cleanedPlan.destination,
                steps = cleanedPlan.steps,
                requestedStepIndex = if (cleanedPlan.steps.isEmpty()) -1 else initialIdx,
                remainingManeuverDistanceMeters = initialStepDistance,
                laneGuidance = initialLanes,
                destinationRemainingMeters = initialRemainingMeters,
                destinationRemainingSeconds = clampedDurationSec,
                trafficDelaySeconds = separatedDelaySec,
                historicDurationSeconds = plan.historicDurationSeconds,
                noTrafficDurationSeconds = plan.noTrafficDurationSeconds,
                currentRoad = resolveCurrentRoadForNavState(
                    currentRoadName = RadarAppState.currentRoadName.value,
                    activeStepRoadName = upcoming?.roadName,
                    isHighway = initialIsHighway,
                    passedManeuverVertex = false,
                    enteredLegRoadName = initialEnteredLegRoad
                ),
                isRerouting = false,
                activeStepPreview = initialPreview
            )
        )
        RadarAppState.updateNavStepPreview(initialPreview)
        RadarAppState.refreshQuickRerouteCandidateDeltaFromCurrentState()
        if (updateFallbackNotice) {
            publishRoutingFallbackNoticeForPlan(
                plan = cleanedPlan,
                usedOsrmFallback = usedOsrmFallback,
                fallbackReason = fallbackReason,
                emitNewEventId = emitNewFallbackEventId
            )
        }
    }

    private fun publishRecalculatingPreview(destination: RouteDestination) {
        val prev = RadarAppState.navStepPreview.value
        val recalcPreview = NavStepPreview(
            instruction = "Updating TomTom route...",
            roadName = prev?.roadName.orEmpty().ifBlank { destination.name },
            distanceMeters = prev?.distanceMeters ?: 0,
            remainingMeters = prev?.remainingMeters ?: 0,
            remainingSeconds = prev?.remainingSeconds ?: 0,
            maneuverDirection = ManeuverDirection.STRAIGHT,
            isRecalculating = true,
            trafficDelaySeconds = prev?.trafficDelaySeconds ?: 0,
            historicDurationSeconds = prev?.historicDurationSeconds ?: 0,
            noTrafficDurationSeconds = prev?.noTrafficDurationSeconds ?: 0,
            laneGuidance = prev?.laneGuidance.orEmpty(),
            exitNumber = prev?.exitNumber,
            isHighwayRoad = prev?.isHighwayRoad ?: false,
            nextStep = prev?.nextStep
        )
        val plan = activePlan
        RadarAppState.updateActiveNavigationState(
            ActiveNavigationState.fromRoute(
                destination = destination,
                steps = plan?.steps.orEmpty(),
                requestedStepIndex = if (plan == null || plan.steps.isEmpty()) -1 else activeStepIndex.coerceIn(0, plan.steps.lastIndex),
                remainingManeuverDistanceMeters = recalcPreview.distanceMeters,
                laneGuidance = recalcPreview.laneGuidance,
                destinationRemainingMeters = recalcPreview.remainingMeters,
                destinationRemainingSeconds = recalcPreview.remainingSeconds,
                trafficDelaySeconds = recalcPreview.trafficDelaySeconds,
                historicDurationSeconds = recalcPreview.historicDurationSeconds,
                noTrafficDurationSeconds = recalcPreview.noTrafficDurationSeconds,
                currentRoad = RadarAppState.currentRoadName.value ?: recalcPreview.roadName,
                isRerouting = true,
                activeStepPreview = recalcPreview
            )
        )
        RadarAppState.updateNavStepPreview(recalcPreview)
    }

    internal fun restorePreviewAfterRecalcFailure(
        previousStep: NavStepPreview?,
        expectedDestinationPlaceId: String
    ) {
        val dest = RadarAppState.activeDestination.value
        if (dest?.placeId != expectedDestinationPlaceId) return
        val restored = previousStep?.copy(isRecalculating = false)
            ?: RadarAppState.navStepPreview.value?.copy(isRecalculating = false)
        if (restored != null) {
            val plan = activePlan
            RadarAppState.updateActiveNavigationState(
                ActiveNavigationState.fromRoute(
                    destination = dest,
                    steps = plan?.steps.orEmpty(),
                    requestedStepIndex = if (plan == null || plan.steps.isEmpty()) -1 else activeStepIndex.coerceIn(0, plan.steps.lastIndex),
                    remainingManeuverDistanceMeters = restored.distanceMeters,
                    laneGuidance = restored.laneGuidance,
                    destinationRemainingMeters = restored.remainingMeters,
                    destinationRemainingSeconds = restored.remainingSeconds,
                    trafficDelaySeconds = restored.trafficDelaySeconds,
                    historicDurationSeconds = restored.historicDurationSeconds,
                    noTrafficDurationSeconds = restored.noTrafficDurationSeconds,
                    currentRoad = RadarAppState.currentRoadName.value ?: restored.roadName,
                    isRerouting = false,
                    activeStepPreview = restored
                )
            )
            RadarAppState.updateNavStepPreview(restored)
        }
    }

    private fun clearRecalculatingUiFlags(expectedDestinationPlaceId: String) {
        val dest = RadarAppState.activeDestination.value
        if (dest?.placeId != expectedDestinationPlaceId) return
        val latestNav = RadarAppState.activeNavigationState.value
        if (latestNav.isActive && latestNav.isRerouting) {
            RadarAppState.updateActiveNavigationState(latestNav.copy(isRerouting = false))
        }
        val currentPreview = RadarAppState.navStepPreview.value
        if (currentPreview != null && currentPreview.isRecalculating) {
            RadarAppState.updateNavStepPreview(currentPreview.copy(isRecalculating = false))
        }
    }

    private fun triggerOffRouteRecalculation(
        origin: LatLngPoint,
        destination: RouteDestination,
        forceImmediate: Boolean = false
    ) {
        if (rerouteInFlight && !forceImmediate) return
        val nowMs = System.currentTimeMillis()
        val effectiveOrigin = resolveStrictLiveOrigin(
            preferredOrigin = origin,
            nowMs = nowMs
        )
        if (effectiveOrigin == null) {
            pendingTimeoutRetryReroute = true
            RadarAppState.appendLog(
                "REROUTE",
                "Off-route reroute deferred — waiting for fresh live GPS/DR origin (never reusing cached trip-start/Home origin)",
                isWarning = true
            )
            return
        }
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)

        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        cancelOutdoorMultiRouteUpgrade(clearPending = false)
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        isTrafficReevaluating = false
        RadarAppState.updateFasterRouteOffer(null)
        rerouteInFlight = true
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        lastRerouteAtMs = nowMs
        val activeStop = RadarAppState.activePitStop.value

        val currentNav = RadarAppState.activeNavigationState.value
        if (currentNav.isActive) {
            RadarAppState.updateActiveNavigationState(
                currentNav.copy(isRerouting = true, updatedAtEpochMs = lastRerouteAtMs)
            )
        }

        // Silent recalculation: never speak "Recalculating route" and never interrupt live GPS arrow tracking.
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Updating route silently...")
        RadarAppState.appendLog(
            "REROUTE",
            "Off-route detected from live origin (${String.format(java.util.Locale.US, "%.5f,%.5f", effectiveOrigin.lat, effectiveOrigin.lng)}" +
                (sanitizedHeading?.let { ", hdg=$it°" } ?: ", hdg=omitted") +
                ") — silently updating route toward ${destination.name}"
        )

        routeCalculationJob = scope.launch {
            try {
                val waypoint = activeStop?.let { LatLngPoint(it.lat, it.lng) }
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = effectiveOrigin,
                    destination = destination,
                    waypoint = waypoint,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (routeRequestSeq.get() != requestToken ||
                    RadarAppState.activeDestination.value?.placeId != destination.placeId
                ) {
                    return@launch
                }
                val resolved = result.routes
                val primary = resolved.firstOrNull()
                if (primary != null) {
                    pendingTimeoutRetryReroute = false
                    if (resolved.size > 1 && !result.usedOsrmFallback && !isOsrmFallbackPlan(primary)) {
                        cancelOutdoorMultiRouteUpgrade(clearPending = true)
                    }
                    applyPlan(
                        plan = primary,
                        alternatives = resolved,
                        selectedIndex = 0,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        previousOriginOverride = effectiveOrigin
                    )
                    lastTrafficReevalAtMs = System.currentTimeMillis()
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Route updated -> ${destination.name}")
                    RadarAppState.appendLog("REROUTE", "New ${primary.routingProvider} route active toward ${destination.name}")
                } else {
                    pendingTimeoutRetryReroute = true
                    val reason = when {
                        result.timedOut -> "timed out (10s)"
                        result.rejectedDetached -> "detached from live origin"
                        else -> "offline"
                    }
                    val statusMsg = if (_isUsingCachedOfflineRoute.value) {
                        "$CACHED_OFFLINE_LABEL • Guiding to ${destination.name}"
                    } else {
                        "Reroute $reason — retrying on next fix"
                    }
                    RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, statusMsg)
                    RadarAppState.appendLog(
                        "REROUTE",
                        "Silent reroute $reason; keeping live guidance & retrying on next valid fix",
                        isWarning = true
                    )
                }
            } finally {
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    clearRecalculatingUiFlags(destination.placeId)
                }
            }
        }
    }

    private fun triggerFirstFixRecalculation(origin: LatLngPoint, destination: RouteDestination) {
        val nowMs = System.currentTimeMillis()
        val effectiveOrigin = resolveStrictLiveOrigin(preferredOrigin = origin, nowMs = nowMs) ?: origin
        pendingFirstFixReroute = false
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        lastRerouteAtMs = nowMs
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        val requestToken = routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        isTrafficReevaluating = false
        RadarAppState.updateFasterRouteOffer(null)
        rerouteInFlight = true
        val activeStop = RadarAppState.activePitStop.value
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)

        val providerLabel = MapProviderRegistry.activeRoutingProviderLabel()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Locking route to live GPS...")
        RadarAppState.appendLog(
            "NAV",
            "First live GNSS fix acquired — recalculating $providerLabel route from true position -> ${destination.name}"
        )

        routeCalculationJob = scope.launch {
            try {
                val waypoint = activeStop?.let { LatLngPoint(it.lat, it.lng) }
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = effectiveOrigin,
                    destination = destination,
                    waypoint = waypoint,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (!isRouteGenerationCurrent(requestToken) ||
                    RadarAppState.activeDestination.value?.placeId != destination.placeId
                ) {
                    return@launch
                }
                val resolved = result.routes
                val primary = resolved.firstOrNull()
                if (primary != null) {
                    pendingTimeoutRetryReroute = false
                    applyPlan(
                        plan = primary,
                        alternatives = resolved,
                        selectedIndex = 0,
                        usedOsrmFallback = result.usedOsrmFallback,
                        fallbackReason = result.fallbackReason,
                        previousOriginOverride = effectiveOrigin
                    )
                    lastTrafficReevalAtMs = System.currentTimeMillis()
                    val altSuffix = if (resolved.size > 1) " (${resolved.size} routes)" else ""
                    RadarAppState.updateNavSdkStatus(
                        NavSdkStatus.NAVIGATING,
                        "Guiding to ${destination.name}$altSuffix"
                    )
                    RadarAppState.appendLog("NAV", "First-fix route active -> ${destination.name}")
                } else {
                    val activatedCached = if (!_isUsingCachedOfflineRoute.value && isDirectCorridorPreviewPlan(activePlan)) {
                        tryActivateCachedOfflineRoute(
                            origin = effectiveOrigin,
                            destination = destination,
                            requestToken = requestToken
                        )
                    } else {
                        false
                    }
                    if (!activatedCached) {
                        pendingTimeoutRetryReroute = true
                        val reason = when {
                            result.timedOut -> "timed out (10s)"
                            result.rejectedDetached -> "detached from live origin"
                            else -> "offline"
                        }
                        if (!_isUsingCachedOfflineRoute.value) {
                            RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, "Route $reason — retrying on next fix")
                        }
                        RadarAppState.appendLog(
                            "NAV",
                            "First-fix route $reason; keeping guidance & retrying on next valid fix",
                            isWarning = true
                        )
                    }
                }
            } finally {
                if (routeRequestSeq.get() == requestToken) {
                    rerouteInFlight = false
                    clearRecalculatingUiFlags(destination.placeId)
                }
            }
        }
    }

    internal fun shouldAutoSwitchTrafficRoute(
        currentRemainingSeconds: Int,
        candidateDurationSeconds: Int,
        minSavingsSeconds: Int = TRAFFIC_MIN_SAVINGS_SECONDS
    ): Boolean {
        if (currentRemainingSeconds <= 0 || candidateDurationSeconds <= 0) return false
        return (currentRemainingSeconds - candidateDurationSeconds) >= minSavingsSeconds
    }

    /**
     * Immediately switches the active route to the driver-accepted faster route offer
     * (silent — zero TTS or audio chime) and clears the prompt.
     */
    fun acceptFasterRouteOffer(offer: FasterRouteOffer) {
        if (isSimulationActive()) return
        // AUD-06/AUD-13: Fence against stale in-flight reroutes, traffic re-evals, and cached upgrades.
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        trafficReevalJob = null
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        cancelCachedOfflineUpgradeJobs()
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        rerouteInFlight = false
        isTrafficReevaluating = false
        pendingTimeoutRetryReroute = false
        RadarAppState.updateFasterRouteOffer(null)
        applyPlan(
            plan = offer.candidatePlan,
            alternatives = offer.alternatives,
            selectedIndex = 0,
            previousOriginOverride = resolveStrictLiveOrigin()
        )
        lastTrafficReevalAtMs = System.currentTimeMillis()
        val label = "Switched to faster route (-${offer.savedMinutes} min)"
        RadarAppState.updateNavSdkStatus(NavSdkStatus.NAVIGATING, label)
        RadarAppState.appendLog("TRAFFIC", label)
    }

    internal fun publishFasterRouteOffer(offer: FasterRouteOffer) {
        fasterRouteDismissJob?.cancel()
        RadarAppState.updateFasterRouteOffer(offer)
        val ttlMs = (offer.expiresAtMs - System.currentTimeMillis()).coerceIn(1_000L, FASTER_ROUTE_OFFER_TTL_MS)
        fasterRouteDismissJob = scope.launch {
            delay(ttlMs)
            if (RadarAppState.fasterRouteOffer.value?.id == offer.id) {
                RadarAppState.updateFasterRouteOffer(null)
            }
        }
    }

    private fun maybeEvaluateFasterTrafficRoute(
        carPt: LatLngPoint,
        destination: RouteDestination,
        currentRemainingSeconds: Int,
        remainingMeters: Double
    ) {
        if (!MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.ROUTING)) return
        if (rerouteInFlight || isTrafficReevaluating) return
        if (remainingMeters < MIN_REMAINING_METERS_FOR_REEVAL) return

        val nowMs = System.currentTimeMillis()
        if (nowMs - lastTrafficReevalAtMs < TRAFFIC_REEVAL_INTERVAL_MS) return

        val liveOrigin = resolveStrictLiveOrigin(preferredOrigin = carPt, nowMs = nowMs) ?: return
        val sanitizedHeading = resolveSanitizedVehicleHeadingDeg(nowMs = nowMs)

        trafficReevalJob?.cancel()
        val reevalToken = trafficReevalSeq.incrementAndGet()
        lastTrafficReevalAtMs = nowMs
        isTrafficReevaluating = true
        val expectedToken = routeRequestSeq.get()
        val activeStop = RadarAppState.activePitStop.value

        trafficReevalJob = scope.launch {
            try {
                val waypoint = activeStop?.let { LatLngPoint(it.lat, it.lng) }
                val result = fetchValidatedRoutesWithDetachedRetry(
                    origin = liveOrigin,
                    destination = destination,
                    waypoint = waypoint,
                    vehicleHeadingDeg = sanitizedHeading,
                    maxAlternatives = TomTomRoutingClient.DEFAULT_MAX_ALTERNATIVES,
                    timeoutMs = ROUTE_REQUEST_TIMEOUT_MS
                )
                if (!isRouteGenerationCurrent(expectedToken) ||
                    trafficReevalSeq.get() != reevalToken ||
                    RadarAppState.activeDestination.value?.placeId != destination.placeId
                ) {
                    return@launch
                }
                val candidates = result.routes
                val fastest = candidates.firstOrNull() ?: return@launch
                val latestRemaining = RadarAppState.navStepPreview.value?.remainingSeconds ?: currentRemainingSeconds
                val savedSeconds = latestRemaining - fastest.totalDurationSeconds
                if (shouldAutoSwitchTrafficRoute(latestRemaining, fastest.totalDurationSeconds)) {
                    // Present a silent tap-to-switch notification (no audio chime or TTS, auto-dismisses after 30s)
                    val offer = FasterRouteOffer(
                        candidatePlan = fastest,
                        alternatives = candidates,
                        savedSeconds = savedSeconds,
                        routeSummary = fastest.routeSummary,
                        createdAtMs = System.currentTimeMillis()
                    )
                    publishFasterRouteOffer(offer)
                    RadarAppState.appendLog(
                        "TRAFFIC",
                        "Faster route available (-${offer.savedMinutes} min) — awaiting driver tap"
                    )
                }
            } finally {
                if (trafficReevalSeq.get() == reevalToken) {
                    isTrafficReevaluating = false
                }
            }
        }
    }

    /**
     * Clamps displayed remaining duration to at least `1 min` (`>= 60s`) until remaining time is
     * `< 30 seconds` **and** the vehicle is within `<= 500 ft` (`152.4 m`) of the destination
     * with zero remaining turn maneuvers, and never allows `0s` (`0m` / `Arrived`) while
     * [remainingMeters] exceeds [arrivalRadiusMeters] (`150 ft` / `45.72 m`) or turns remain.
     */
    internal fun clampDisplayedRemainingSeconds(
        remainingSeconds: Int,
        remainingMeters: Double,
        remainingTurnManeuvers: Int = 0,
        arrivalRadiusMeters: Double = ARRIVAL_RADIUS_METERS
    ): Int {
        val rawClamped = EtaStabilizer.clampRemainingSeconds(remainingSeconds, remainingMeters)
        val safeMeters = if (remainingMeters.isFinite() && remainingMeters >= 0.0) remainingMeters else Double.MAX_VALUE
        val safeArrivalRadius = if (arrivalRadiusMeters.isFinite() && arrivalRadiusMeters >= 0.0) {
            arrivalRadiusMeters
        } else {
            ARRIVAL_RADIUS_METERS
        }
        val minAllowedSeconds = if (safeMeters > safeArrivalRadius || remainingTurnManeuvers > 0) 1 else 0
        return if (remainingTurnManeuvers <= 0 &&
            remainingSeconds in 0 until ZERO_MIN_ETA_MAX_REMAINING_SECONDS &&
            rawClamped < ZERO_MIN_ETA_MAX_REMAINING_SECONDS &&
            safeMeters <= ZERO_MIN_ETA_MAX_REMAINING_METERS
        ) {
            rawClamped.coerceAtLeast(minAllowedSeconds)
        } else {
            maxOf(60, rawClamped)
        }
    }

    /**
     * Computes a tight, speed-aware destination arrival radius (`<= 150 ft` / `45.72 m` at low
     * approach speeds `<= 15 mph`, tightening linearly to `75 ft` / `22.86 m` at `>= 35 mph`
     * to prevent premature arrival when passing near a destination block).
     */
    internal fun computeSpeedAwareArrivalRadiusMeters(speedMph: Double): Double {
        val safeSpeed = if (speedMph.isFinite() && speedMph >= 0.0) speedMph else 0.0
        if (safeSpeed <= 15.0) return ARRIVAL_RADIUS_METERS
        val fraction = ((safeSpeed - 15.0) / 20.0).coerceIn(0.0, 1.0)
        return ARRIVAL_RADIUS_METERS - (ARRIVAL_RADIUS_METERS - ARRIVAL_PASS_BY_MIN_RADIUS_METERS) * fraction
    }

    /**
     * Pure-JVM helper counting actionable upcoming turn maneuvers in [steps] starting at
     * [activeStepIndex] before the final destination leg (excludes `DEPART`, `ARRIVE`, `STRAIGHT`).
     */
    fun countRemainingTurnManeuvers(
        steps: List<OpenRouteStep>,
        activeStepIndex: Int
    ): Int {
        if (steps.isEmpty()) return 0
        val startIdx = activeStepIndex.coerceIn(0, steps.lastIndex)
        var count = 0
        for (i in startIdx until steps.size) {
            if (isNonTrivialTurnDirection(steps[i].maneuverDirection)) {
                count++
            }
        }
        return count
    }

    /**
     * Pure-JVM helper computing remaining along-route polyline distance (in meters) from
     * [projectedProgressMeters] to the end of [routePoints], or `null` if projection is unavailable.
     */
    fun computeAlongRouteRemainingMeters(
        routePoints: List<LatLngPoint>,
        projectedProgressMeters: Double?,
        planTotalDistanceMeters: Int = 0
    ): Double? {
        if (projectedProgressMeters == null || !projectedProgressMeters.isFinite()) return null
        var totalPolylineMeters = 0.0
        if (routePoints.size >= 2) {
            for (i in 0 until routePoints.lastIndex) {
                val d = AheadFilter.haversineMeters(routePoints[i], routePoints[i + 1])
                if (d.isFinite() && d > 0.0) {
                    totalPolylineMeters += d
                }
            }
        }
        val referenceTotal = when {
            totalPolylineMeters > 1.0 -> totalPolylineMeters
            planTotalDistanceMeters > 0 -> planTotalDistanceMeters.toDouble()
            else -> return null
        }
        return (referenceTotal - projectedProgressMeters).coerceAtLeast(0.0)
    }

    /**
     * Pure-JVM along-route arrival guard (Morning Drive #3 / Phase 11.20.4f-1 fail-closed):
     * - Enforces live GNSS accuracy (`< 25 m`), non-dead-reckoning / non-GPS-loss state, and
     *   speed-aware straight-line proximity (`<= 45.72 m` at `<= 15 mph`, tightening to `22.86 m`
     *   at `>= 35 mph`).
     * - Whenever one or more upcoming turn maneuvers remain ([remainingTurnManeuvers] > 0), fails
     *   closed (`false`) if [alongRouteRemainingMeters] is `null`, non-finite, or exceeds
     *   `effectiveRadiusMeters`, so driving parallel/behind a destination block or dropping route
     *   projection can never trigger premature `Arrived`.
     * - On the final destination leg (`remainingTurnManeuvers <= 0`), allows the `null`-projection
     *   straight-line fallback, while any finite [alongRouteRemainingMeters] must still be within
     *   `maxOf(effectiveRadiusMeters, ARRIVAL_ALONG_ROUTE_FINAL_LEG_TOLERANCE_METERS)`.
     */
    fun shouldDeclareRouteArrival(
        straightLineDistToDestMeters: Double,
        alongRouteRemainingMeters: Double?,
        remainingTurnManeuvers: Int,
        speedMph: Double,
        horizontalAccuracyMeters: Float? = null,
        isDeadReckoningActive: Boolean = false,
        isGpsLost: Boolean = false,
        isDeadReckoningProvider: Boolean = false
    ): Boolean {
        if (!straightLineDistToDestMeters.isFinite() || straightLineDistToDestMeters > ARRIVAL_RADIUS_METERS) {
            return false
        }
        if (isDeadReckoningActive || isGpsLost || isDeadReckoningProvider) return false
        if (horizontalAccuracyMeters != null) {
            if (!horizontalAccuracyMeters.isFinite() ||
                horizontalAccuracyMeters <= 0f ||
                horizontalAccuracyMeters >= ARRIVAL_MAX_VALID_ACCURACY_METERS
            ) {
                return false
            }
        }
        val effectiveRadiusMeters = computeSpeedAwareArrivalRadiusMeters(speedMph)
        if (straightLineDistToDestMeters > effectiveRadiusMeters) return false

        if (remainingTurnManeuvers > 0) {
            if (alongRouteRemainingMeters == null || !alongRouteRemainingMeters.isFinite()) {
                return false
            }
            val safeRemaining = alongRouteRemainingMeters.coerceAtLeast(0.0)
            if (safeRemaining > effectiveRadiusMeters) {
                return false
            }
        } else if (alongRouteRemainingMeters != null && alongRouteRemainingMeters.isFinite()) {
            val safeRemaining = alongRouteRemainingMeters.coerceAtLeast(0.0)
            val finalLegTolerance = maxOf(effectiveRadiusMeters, ARRIVAL_ALONG_ROUTE_FINAL_LEG_TOLERANCE_METERS)
            if (safeRemaining > finalLegTolerance) {
                return false
            }
        }
        return true
    }

    /**
     * Pure-JVM arrival-projection selector (Phase 11.20.4f-1):
     * When [remainingTurnManeuvers] > 0, refuses unguarded fallback projections so a passing leg
     * near the destination block cannot snap onto the final polyline segment early.
     */
    fun resolveArrivalProjectedProgressMeters(
        guardedProgressMeters: Double?,
        fallbackProgressMeters: Double?,
        remainingTurnManeuvers: Int
    ): Double? {
        val safeGuarded = guardedProgressMeters?.takeIf { it.isFinite() }
        if (remainingTurnManeuvers > 0) return safeGuarded
        return safeGuarded ?: fallbackProgressMeters?.takeIf { it.isFinite() }
    }

    /**
     * Pure-JVM fail-closed gate for `TbtWatchdogAction.ClearPassedManeuver` (Phase 11.20.4f-1):
     * Requires zero remaining turn maneuvers AND a finite [alongRouteRemainingMeters] within
     * [arrivalRadiusMeters] so a dropped projection can never prematurely flip the HUD maneuver
     * card to [ManeuverDirection.ARRIVE].
     */
    fun shouldClearPassedFinalStep(
        remainingTurnManeuvers: Int,
        alongRouteRemainingMeters: Double?,
        arrivalRadiusMeters: Double = ARRIVAL_RADIUS_METERS
    ): Boolean {
        if (remainingTurnManeuvers != 0) return false
        if (alongRouteRemainingMeters == null || !alongRouteRemainingMeters.isFinite()) return false
        val safeRadius = if (arrivalRadiusMeters.isFinite()) {
            arrivalRadiusMeters.coerceAtLeast(0.0)
        } else {
            ARRIVAL_RADIUS_METERS
        }
        return alongRouteRemainingMeters.coerceAtLeast(0.0) <= safeRadius
    }

    /**
     * Pure-JVM auto-reroute minimum speed threshold resolver:
     * Freezes automatic off-route TomTom recalculations below [POCKET_WALK_REROUTE_FREEZE_MAX_SPEED_MPH]
     * (`3.5 mph`) during a post-vehicle-disconnect pocket walk while preserving
     * [STATIONARY_REROUTE_MIN_SPEED_MPH] (`3.0 mph`) during connected or standalone drives.
     */
    internal fun resolveEffectiveAutoRerouteMinSpeedMph(
        isDisconnectedAfterVehicleSession: Boolean
    ): Double = if (isDisconnectedAfterVehicleSession) {
        POCKET_WALK_REROUTE_FREEZE_MAX_SPEED_MPH
    } else {
        STATIONARY_REROUTE_MIN_SPEED_MPH
    }

    /**
     * Pure-JVM deduplication gate for `[TBT-WATCHDOG] Cleared passed final step` diagnostic log
     * emissions per `(destinationPlaceId, stepIndex)` pair.
     */
    internal fun shouldEmitClearedFinalStepWatchdogLog(
        destinationPlaceId: String,
        stepIndex: Int,
        lastLoggedKey: String?
    ): Pair<Boolean, String> {
        val key = "$destinationPlaceId:$stepIndex"
        return (key != lastLoggedKey) to key
    }

    /**
     * Pure-JVM final-approach house-number display guard (Morning Drive #3):
     * Allows final-approach house-number override ONLY when no upcoming turn maneuvers remain
     * before the destination leg (`remainingTurnManeuvers <= 0`) AND remaining along-route
     * polyline distance (when known) is within [maxAlongRouteMeters] (`483.0 m` / `0.3 mi`).
     */
    fun shouldActivateFinalApproachHouseNumber(
        alongRouteRemainingMeters: Double?,
        remainingTurnManeuvers: Int,
        maxAlongRouteMeters: Double = FINAL_APPROACH_HOUSE_NUMBER_MAX_ALONG_ROUTE_METERS
    ): Boolean {
        if (remainingTurnManeuvers > 0) return false
        if (alongRouteRemainingMeters == null || !alongRouteRemainingMeters.isFinite()) {
            return true
        }
        val safeMax = if (maxAlongRouteMeters.isFinite()) {
            maxAlongRouteMeters.coerceAtLeast(0.0)
        } else {
            FINAL_APPROACH_HOUSE_NUMBER_MAX_ALONG_ROUTE_METERS
        }
        return alongRouteRemainingMeters.coerceAtLeast(0.0) <= safeMax
    }

    /**
     * Pure-JVM helper computing the true incoming approach-leg tangent (degrees `0..360`) strictly
     * *before* the maneuver corner vertex along [routePoints].
     *
     * - Locates the maneuver corner vertex along [routePoints] using a distance-based pre-hint
     *   search window (`<= 80 m` back from [matchedHintIndex]) so dense 1–2 m polylines never
     *   overshoot onto the outgoing leg when the vehicle snaps slightly past the vertex.
     * - Walks backward `>= [lookbackMeters]` (default [PRE_VERTEX_APPROACH_LOOKBACK_METERS],
     *   `25.0 m`) strictly prior to the maneuver vertex, clamped at any [previousManeuverPoint]
     *   floor so rapid multi-step turns never wrap across an earlier turn corner.
     * - Falls back safely on short incoming legs (`< 25.0 m`) to the leg-start-to-vertex chord
     *   (requiring `>= [PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS]`, `3.0 m`).
     */
    @JvmOverloads
    fun computePreVertexIncomingApproachBearingDeg(
        routePoints: List<LatLngPoint>,
        maneuverPoint: LatLngPoint,
        matchedHintIndex: Int? = null,
        lookbackMeters: Double = PRE_VERTEX_APPROACH_LOOKBACK_METERS,
        previousManeuverPoint: LatLngPoint? = null
    ): Double? {
        if (routePoints.size < 2) return null
        if (!maneuverPoint.lat.isFinite() || !maneuverPoint.lng.isFinite()) return null
        val safeLookback = if (lookbackMeters.isFinite()) {
            lookbackMeters.coerceAtLeast(PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS)
        } else {
            PRE_VERTEX_APPROACH_LOOKBACK_METERS
        }

        var vertexIdx = -1
        var bestVertexDist = Double.MAX_VALUE
        if (matchedHintIndex != null && matchedHintIndex in routePoints.indices) {
            var scanStart = matchedHintIndex
            var backWalkMeters = 0.0
            while (scanStart > 0 && backWalkMeters < 80.0) {
                val seg = AheadFilter.haversineMeters(routePoints[scanStart - 1], routePoints[scanStart])
                if (seg.isFinite() && seg > 0.0) {
                    backWalkMeters += seg
                }
                scanStart--
            }
            var localBestIdx = -1
            var localBestDist = Double.MAX_VALUE
            for (i in scanStart..routePoints.lastIndex) {
                val pt = routePoints.getOrNull(i) ?: continue
                val d = AheadFilter.haversineMeters(pt, maneuverPoint)
                if (d <= 15.0) {
                    if (d < localBestDist) {
                        localBestDist = d
                        localBestIdx = i
                    }
                } else if (localBestIdx >= 0 && d > 35.0) {
                    break
                }
            }
            vertexIdx = localBestIdx
            bestVertexDist = localBestDist
        }
        if (vertexIdx < 0) {
            vertexIdx = findNearestPointIndex(maneuverPoint, routePoints)
            if (vertexIdx in routePoints.indices) {
                bestVertexDist = AheadFilter.haversineMeters(routePoints[vertexIdx], maneuverPoint)
            }
        }
        while (vertexIdx > 0) {
            val prevCandidate = routePoints[vertexIdx - 1]
            val currCandidate = routePoints[vertexIdx]
            val microStepMeters = AheadFilter.haversineMeters(prevCandidate, currCandidate)
            val prevDistToManeuver = AheadFilter.haversineMeters(prevCandidate, maneuverPoint)
            if (microStepMeters <= 0.75 && prevDistToManeuver <= bestVertexDist + 0.5) {
                vertexIdx--
            } else {
                break
            }
        }
        if (vertexIdx <= 0) {
            val startPt = routePoints.firstOrNull() ?: return null
            val directChord = AheadFilter.haversineMeters(startPt, maneuverPoint)
            return if (directChord.isFinite() && directChord >= PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS) {
                AheadFilter.bearingDegrees(startPt, maneuverPoint)
            } else {
                null
            }
        }

        var floorIdx = 0
        if (previousManeuverPoint != null &&
            previousManeuverPoint.lat.isFinite() &&
            previousManeuverPoint.lng.isFinite()
        ) {
            var bestPrevIdx = -1
            var bestPrevDist = Double.MAX_VALUE
            for (i in (vertexIdx - 1) downTo 0) {
                val pt = routePoints.getOrNull(i) ?: continue
                val d = AheadFilter.haversineMeters(pt, previousManeuverPoint)
                if (d <= 15.0 && d < bestPrevDist) {
                    bestPrevDist = d
                    bestPrevIdx = i
                } else if (bestPrevIdx >= 0 && d > 35.0) {
                    break
                }
            }
            if (bestPrevIdx in 0 until vertexIdx) {
                floorIdx = bestPrevIdx
            }
        }

        val anchorPt = routePoints.getOrNull(vertexIdx) ?: return null
        var currPt = anchorPt
        var walkedMeters = 0.0
        for (j in (vertexIdx - 1) downTo floorIdx) {
            val prevPt = routePoints.getOrNull(j) ?: continue
            val segLen = AheadFilter.haversineMeters(prevPt, currPt)
            if (!segLen.isFinite() || segLen <= 0.05) {
                currPt = prevPt
                continue
            }
            if (walkedMeters + segLen >= safeLookback) {
                val needed = (safeLookback - walkedMeters).coerceIn(0.0, segLen)
                val t = (needed / segLen).coerceIn(0.0, 1.0)
                val lookbackPt = LatLngPoint(
                    lat = currPt.lat + (prevPt.lat - currPt.lat) * t,
                    lng = currPt.lng + (prevPt.lng - currPt.lng) * t
                )
                if (AheadFilter.haversineMeters(lookbackPt, anchorPt) >= 2.0) {
                    return AheadFilter.bearingDegrees(lookbackPt, anchorPt)
                }
            }
            walkedMeters += segLen
            currPt = prevPt
        }

        val legStartPt = routePoints.getOrNull(floorIdx) ?: routePoints.firstOrNull() ?: return null
        val fallbackChordMeters = AheadFilter.haversineMeters(legStartPt, anchorPt)
        if (fallbackChordMeters.isFinite() && fallbackChordMeters >= PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS) {
            return AheadFilter.bearingDegrees(legStartPt, anchorPt)
        }
        if (previousManeuverPoint != null &&
            previousManeuverPoint.lat.isFinite() &&
            previousManeuverPoint.lng.isFinite()
        ) {
            val prevToManeuverMeters = AheadFilter.haversineMeters(previousManeuverPoint, maneuverPoint)
            if (prevToManeuverMeters.isFinite() && prevToManeuverMeters >= PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS) {
                return AheadFilter.bearingDegrees(previousManeuverPoint, maneuverPoint)
            }
        }
        val legStartToManeuverMeters = AheadFilter.haversineMeters(legStartPt, maneuverPoint)
        return if (legStartToManeuverMeters.isFinite() && legStartToManeuverMeters >= PRE_VERTEX_SHORT_LEG_MIN_CHORD_METERS) {
            AheadFilter.bearingDegrees(legStartPt, maneuverPoint)
        } else {
            null
        }
    }

    @JvmOverloads
    fun resolveIncomingApproachLegBearingDeg(
        routePoints: List<LatLngPoint>,
        maneuverPoint: LatLngPoint,
        matchedHintIndex: Int? = null,
        lookbackMeters: Double = PRE_VERTEX_APPROACH_LOOKBACK_METERS,
        previousManeuverPoint: LatLngPoint? = null
    ): Double? = computePreVertexIncomingApproachBearingDeg(
        routePoints = routePoints,
        maneuverPoint = maneuverPoint,
        matchedHintIndex = matchedHintIndex,
        lookbackMeters = lookbackMeters,
        previousManeuverPoint = previousManeuverPoint
    )

    /**
     * Pure-JVM predicate identifying directional intersection turns (`LEFT`, `RIGHT`, `SHARP_*`,
     * `U_TURN`, `ROUNDABOUT`, and `SLIGHT_*` with turn angle `>= [minTurnAngleDeg]`, default `35°`)
     * that MUST NOT advance solely on a short `+8m` / `~55 ft` creep/receding threshold before
     * vehicle heading rotates toward [nextLegBearingDeg]. Keeps straight/continue, ramp merges,
     * forks, and shallow `< 35°` slight bears responsive.
     */
    fun requiresDirectionalTurnHeadingGate(
        maneuverDirection: ManeuverDirection,
        approachLegBearingDeg: Double?,
        nextLegBearingDeg: Double?,
        minTurnAngleDeg: Double = DIRECTIONAL_TURN_HEADING_GATE_MIN_ANGLE_DEG
    ): Boolean {
        val safeMinAngle = if (minTurnAngleDeg.isFinite()) {
            minTurnAngleDeg.coerceIn(15.0, 90.0)
        } else {
            DIRECTIONAL_TURN_HEADING_GATE_MIN_ANGLE_DEG
        }
        val turnAngleDeg = if (
            approachLegBearingDeg != null && approachLegBearingDeg.isFinite() &&
            nextLegBearingDeg != null && nextLegBearingDeg.isFinite()
        ) {
            AheadFilter.shortestCircularAngleDiffDeg(approachLegBearingDeg, nextLegBearingDeg)
        } else {
            null
        }
        return when (maneuverDirection) {
            ManeuverDirection.LEFT,
            ManeuverDirection.RIGHT,
            ManeuverDirection.SHARP_LEFT,
            ManeuverDirection.SHARP_RIGHT,
            ManeuverDirection.U_TURN,
            ManeuverDirection.ROUNDABOUT -> turnAngleDeg == null || turnAngleDeg >= safeMinAngle
            ManeuverDirection.SLIGHT_LEFT,
            ManeuverDirection.SLIGHT_RIGHT -> turnAngleDeg != null && turnAngleDeg >= safeMinAngle
            else -> false
        }
    }

    /**
     * Pure-JVM post-turn heading alignment check verifying that [vehicleBearingDeg] lies within
     * `±[maxDeltaDeg]` of [nextLegBearingDeg] AND, when [approachLegBearingDeg] is known on a
     * `>= 20°` turn, has rotated meaningfully closer to [nextLegBearingDeg] than [approachLegBearingDeg].
     */
    fun isPostTurnHeadingAlignedWithNextLeg(
        vehicleBearingDeg: Double?,
        approachLegBearingDeg: Double?,
        nextLegBearingDeg: Double?,
        maxDeltaDeg: Double = SPLIT_JUNCTION_POST_TURN_HEADING_MAX_DELTA_DEG
    ): Boolean {
        if (vehicleBearingDeg == null || !vehicleBearingDeg.isFinite() ||
            nextLegBearingDeg == null || !nextLegBearingDeg.isFinite()
        ) {
            return false
        }
        val safeHeadingTolerance = if (maxDeltaDeg.isFinite()) {
            maxDeltaDeg.coerceIn(10.0, 75.0)
        } else {
            SPLIT_JUNCTION_POST_TURN_HEADING_MAX_DELTA_DEG
        }
        val diffToNext = AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, nextLegBearingDeg)
        if (diffToNext > safeHeadingTolerance) {
            return false
        }
        if (approachLegBearingDeg != null && approachLegBearingDeg.isFinite()) {
            val turnAngleDeg = AheadFilter.shortestCircularAngleDiffDeg(approachLegBearingDeg, nextLegBearingDeg)
            val diffToApproach = AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, approachLegBearingDeg)
            if (turnAngleDeg >= SPLIT_JUNCTION_MIN_TURN_ANGLE_DEG) {
                return diffToNext + 8.0 < diffToApproach
            }
        }
        return true
    }

    internal const val EFFECTIVE_VEHICLE_BEARING_FALLBACK_MAX_AGE_MS: Long = 3_000L
    internal const val EFFECTIVE_VEHICLE_BEARING_FALLBACK_MIN_SPEED_MPH: Double = 4.0

    /**
     * Pure-JVM vehicle heading resolver (`[BUG-03]`):
     * Prefers accurate live `location.bearing`, falling back to healthy `CAR_LOC` heading, and
     * finally to `lastValidForwardHeadingDeg` while fresh (`<= 3_000L` ms) and moving (`>= 4.0 mph`).
     */
    internal fun resolveEffectiveVehicleBearingDeg(
        liveBearingDeg: Double?,
        liveBearingAccurate: Boolean,
        healthyCarLocBearingDeg: Double?,
        lastValidForwardHeadingDeg: Double?,
        lastValidForwardHeadingAtMs: Long,
        speedMph: Double,
        nowMs: Long,
        maxFallbackAgeMs: Long = EFFECTIVE_VEHICLE_BEARING_FALLBACK_MAX_AGE_MS,
        minFallbackSpeedMph: Double = EFFECTIVE_VEHICLE_BEARING_FALLBACK_MIN_SPEED_MPH
    ): Double? {
        if (liveBearingAccurate && liveBearingDeg != null && liveBearingDeg.isFinite()) {
            return ((liveBearingDeg % 360.0) + 360.0) % 360.0
        }
        if (healthyCarLocBearingDeg != null && healthyCarLocBearingDeg.isFinite()) {
            return ((healthyCarLocBearingDeg % 360.0) + 360.0) % 360.0
        }
        val freshFallback = lastValidForwardHeadingDeg != null &&
            lastValidForwardHeadingDeg.isFinite() &&
            lastValidForwardHeadingAtMs > 0L &&
            nowMs >= lastValidForwardHeadingAtMs &&
            (nowMs - lastValidForwardHeadingAtMs) <= maxFallbackAgeMs.coerceAtLeast(0L) &&
            speedMph.isFinite() &&
            speedMph >= minFallbackSpeedMph
        if (freshFallback) {
            return ((lastValidForwardHeadingDeg!! % 360.0) + 360.0) % 360.0
        }
        return null
    }

    /**
     * Pure-JVM perpendicular distance (meters) from [carPoint] to the outgoing maneuver segment
     * `([stepTarget] -> [nextTarget])`, returning `null` for non-finite coordinates or degenerate
     * `< 1.0 m` segments.
     */
    internal fun computeLateralDistanceToOutgoingLegMeters(
        carPoint: LatLngPoint,
        stepTarget: LatLngPoint,
        nextTarget: LatLngPoint
    ): Double? {
        if (!carPoint.lat.isFinite() || !carPoint.lng.isFinite() ||
            !stepTarget.lat.isFinite() || !stepTarget.lng.isFinite() ||
            !nextTarget.lat.isFinite() || !nextTarget.lng.isFinite()
        ) {
            return null
        }
        val segLenMeters = AheadFilter.haversineMeters(stepTarget, nextTarget)
        if (!segLenMeters.isFinite() || segLenMeters < 1.0) {
            return null
        }
        val (perpMeters, _) = AheadFilter.pointToSegmentMeters(carPoint, stepTarget, nextTarget)
        return perpMeters.takeIf { it.isFinite() }
    }

    /**
     * Pure-JVM directional-turn & split-junction maneuver progression guard (Morning Drive #3 + Build 111.11.21.2a-1):
     * Prevents approaching or waiting inside a surface intersection / turn pocket from popping or
     * clearing an actionable directional turn prematurely before completing the turn:
     * 1. Monotonic along-route progression past the maneuver anchor (`+8.0 m` for ramps/merges/shallow
     *    maneuvers or heading-aligned turns; `>= +30.0 m` / `~98 ft` for `>= 35°` directional turns
     *    whose heading has NOT yet rotated toward [nextLegBearingDeg]);
     * 2. Proximity within `STEP_ADVANCE_RADIUS_METERS` combined with confirmed post-turn heading
     *    alignment onto [nextLegBearingDeg] (widening corner projection grace from `9.0 m` to `18.0 m`
     *    only when `>= 15.0°` closer to [nextLegBearingDeg] and [lateralToNextLegMeters] `<= 8.0 m`); or
     * 3. Tight intersection-center fallback (`<= [blindFallbackRadiusMeters]`, `9.0 m`) ONLY when
     *    BOTH route projection AND heading telemetry are unavailable.
     */
    fun shouldAdvanceActiveManeuverStep(
        maneuverDirection: ManeuverDirection,
        distanceToManeuverMeters: Double,
        projectedProgressMeters: Double?,
        stepTargetOffsetMeters: Double?,
        vehicleBearingDeg: Double?,
        approachLegBearingDeg: Double?,
        nextLegBearingDeg: Double?,
        stepAdvanceRadiusMeters: Double = STEP_ADVANCE_RADIUS_METERS,
        pastAnchorBufferMeters: Double = SPLIT_JUNCTION_PAST_ANCHOR_METERS,
        postTurnHeadingMaxDeltaDeg: Double = SPLIT_JUNCTION_POST_TURN_HEADING_MAX_DELTA_DEG,
        blindFallbackRadiusMeters: Double = DIRECTIONAL_TURN_BLIND_FALLBACK_RADIUS_METERS,
        unalignedDirectionalPastBufferMeters: Double = DIRECTIONAL_TURN_UNALIGNED_PAST_ANCHOR_METERS,
        alignedCornerProjectionGraceMeters: Double = 18.0,
        lateralToNextLegMeters: Double? = null,
        maxLateralForWidenedGraceMeters: Double = 8.0
    ): Boolean {
        val safeRadius = if (stepAdvanceRadiusMeters.isFinite()) {
            stepAdvanceRadiusMeters.coerceAtLeast(1.0)
        } else {
            STEP_ADVANCE_RADIUS_METERS
        }
        val safePastBuffer = if (pastAnchorBufferMeters.isFinite()) {
            pastAnchorBufferMeters.coerceAtLeast(0.0)
        } else {
            SPLIT_JUNCTION_PAST_ANCHOR_METERS
        }
        val safeBlindRadius = if (blindFallbackRadiusMeters.isFinite()) {
            blindFallbackRadiusMeters.coerceIn(1.0, safeRadius)
        } else {
            DIRECTIONAL_TURN_BLIND_FALLBACK_RADIUS_METERS.coerceAtMost(safeRadius)
        }
        val safeAlignedCornerGrace = if (alignedCornerProjectionGraceMeters.isFinite()) {
            maxOf(safeBlindRadius, alignedCornerProjectionGraceMeters)
        } else {
            maxOf(safeBlindRadius, 18.0)
        }
        val safeMaxLateralForWidenedGrace = if (maxLateralForWidenedGraceMeters.isFinite()) {
            maxLateralForWidenedGraceMeters.coerceAtLeast(0.0)
        } else {
            8.0
        }
        val hasProjection = projectedProgressMeters != null &&
            projectedProgressMeters.isFinite() &&
            stepTargetOffsetMeters != null &&
            stepTargetOffsetMeters.isFinite()

        if (!isNonTrivialTurnDirection(maneuverDirection)) {
            val passedCumulative = hasProjection &&
                projectedProgressMeters!! >= (stepTargetOffsetMeters!! - safeRadius)
            return (distanceToManeuverMeters.isFinite() && distanceToManeuverMeters < safeRadius) ||
                passedCumulative
        }

        val requiresDirectionalHeadingGate = requiresDirectionalTurnHeadingGate(
            maneuverDirection = maneuverDirection,
            approachLegBearingDeg = approachLegBearingDeg,
            nextLegBearingDeg = nextLegBearingDeg
        )
        val headingAlignedWithNextLeg = isPostTurnHeadingAlignedWithNextLeg(
            vehicleBearingDeg = vehicleBearingDeg,
            approachLegBearingDeg = approachLegBearingDeg,
            nextLegBearingDeg = nextLegBearingDeg,
            maxDeltaDeg = postTurnHeadingMaxDeltaDeg
        )
        val safeUnalignedDirectionalBuffer = if (unalignedDirectionalPastBufferMeters.isFinite()) {
            unalignedDirectionalPastBufferMeters.coerceAtLeast(safePastBuffer)
        } else {
            DIRECTIONAL_TURN_UNALIGNED_PAST_ANCHOR_METERS.coerceAtLeast(safePastBuffer)
        }
        val requiredPastAnchorBuffer = if (requiresDirectionalHeadingGate && !headingAlignedWithNextLeg) {
            safeUnalignedDirectionalBuffer
        } else {
            safePastBuffer
        }

        // 1. Monotonic along-route progression clearly past the maneuver anchor (+8.0 m when aligned
        //    or non-directional/ramp; >= +30.0 m on >= 35° directional turns without heading rotation)
        if (hasProjection && projectedProgressMeters!! >= (stepTargetOffsetMeters!! + requiredPastAnchorBuffer)) {
            return true
        }

        val nearManeuverByDist = distanceToManeuverMeters.isFinite() && distanceToManeuverMeters <= safeRadius
        val nearManeuverByOffset = hasProjection &&
            projectedProgressMeters!! >= (stepTargetOffsetMeters!! - safeRadius)

        // 2. Post-turn heading alignment onto nextLegBearingDeg near the maneuver anchor
        val hasVehicleBearing = vehicleBearingDeg != null && vehicleBearingDeg.isFinite()
        val hasNextLegBearing = nextLegBearingDeg != null && nextLegBearingDeg.isFinite()
        if (hasVehicleBearing && hasNextLegBearing) {
            if (!nearManeuverByDist && !nearManeuverByOffset) {
                return false
            }
            if (!headingAlignedWithNextLeg) {
                return false
            }
            val hasApproachBearing = approachLegBearingDeg != null && approachLegBearingDeg.isFinite()
            val strictlyCloserToNextBy15Deg = !hasApproachBearing || run {
                val diffToNext = AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg!!, nextLegBearingDeg!!)
                val diffToApproach = AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, approachLegBearingDeg!!)
                (diffToApproach - diffToNext) >= 15.0
            }
            val lateralWithinOutgoingLeg = lateralToNextLegMeters != null &&
                lateralToNextLegMeters.isFinite() &&
                lateralToNextLegMeters >= 0.0 &&
                lateralToNextLegMeters <= safeMaxLateralForWidenedGrace
            val canUseWidenedCornerGrace = strictlyCloserToNextBy15Deg &&
                lateralWithinOutgoingLeg &&
                nearManeuverByDist
            if (hasApproachBearing) {
                val turnAngleDeg = AheadFilter.shortestCircularAngleDiffDeg(approachLegBearingDeg!!, nextLegBearingDeg!!)
                if (turnAngleDeg >= SPLIT_JUNCTION_MIN_TURN_ANGLE_DEG) {
                    val cornerGraceMeters = if (canUseWidenedCornerGrace) {
                        maxOf(safeBlindRadius, safeAlignedCornerGrace)
                    } else {
                        safeBlindRadius
                    }
                    val withinCornerTurnWindow = !hasProjection ||
                        projectedProgressMeters!! >= (stepTargetOffsetMeters!! - cornerGraceMeters)
                    return withinCornerTurnWindow
                }
                if (hasProjection) {
                    return projectedProgressMeters!! >= stepTargetOffsetMeters!!
                }
                return distanceToManeuverMeters.isFinite() && distanceToManeuverMeters <= safeBlindRadius
            }
            if (canUseWidenedCornerGrace) {
                val cornerGraceMeters = maxOf(safeBlindRadius, safeAlignedCornerGrace)
                return !hasProjection ||
                    projectedProgressMeters!! >= (stepTargetOffsetMeters!! - cornerGraceMeters)
            }
            if (hasProjection) {
                return projectedProgressMeters!! >= stepTargetOffsetMeters!!
            }
            return distanceToManeuverMeters.isFinite() && distanceToManeuverMeters <= safeBlindRadius
        }

        // 3. No heading telemetry available (e.g. slowing < 10 mph approaching a stop/turn):
        //    When route projection exists, never advance before crossing requiredPastAnchorBuffer
        //    (handled in Step 1 above). Only when BOTH projection AND bearings are unavailable,
        //    fall back to a tight 9.0 m (~30 ft) intersection-center radius instead of 25.0 m.
        if (hasProjection) {
            return false
        }
        return distanceToManeuverMeters.isFinite() && distanceToManeuverMeters <= safeBlindRadius
    }

    /**
     * Strict arrival geofence guard: never auto-triggers `ARRIVED` / ends guidance unless the
     * vehicle is within a tight, speed-aware destination radius (`<= 150 ft` / `45.72 m`) with
     * valid live GNSS accuracy `< 25 m` (never during dead-reckoning or GPS signal loss) AND
     * satisfies the along-route remaining-distance guard ([shouldDeclareRouteArrival]).
     */
    internal fun shouldTriggerDestinationArrival(
        distToDestMeters: Double,
        location: Location,
        speedMph: Double,
        isDeadReckoningActive: Boolean = RadarAppState.deadReckoningState.value.isActive,
        isGpsLost: Boolean = RadarAppState.gpsLossMuteState.value.isGpsLost,
        alongRouteRemainingMeters: Double? = null,
        remainingTurnManeuvers: Int = 0
    ): Boolean {
        return shouldDeclareRouteArrival(
            straightLineDistToDestMeters = distToDestMeters,
            alongRouteRemainingMeters = alongRouteRemainingMeters,
            remainingTurnManeuvers = remainingTurnManeuvers,
            speedMph = speedMph,
            horizontalAccuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            isDeadReckoningActive = isDeadReckoningActive,
            isGpsLost = isGpsLost,
            isDeadReckoningProvider = location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING
        )
    }

    fun onLocationUpdated(location: Location) {
        if (isSimulationActive()) return
        val nowMs = System.currentTimeMillis()
        val validCoord = isValidCoordinate(location.latitude, location.longitude)
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val instSpeedMps = if (location.hasSpeed()) location.speed.toDouble() else null
        val speedMph = instSpeedMps?.let { it * TbtStepWatchdog.MPS_TO_MPH } ?: RadarAppState.currentSpeedMph.value
        val liveFixFreshAndAccurate = isLiveLocationFreshAndAccurate(location, nowMs)
        val rawMultipathJump = if (validCoord) {
            isSingleTickMultipathOrLateralJump(
                previousPoint = lastObservedRawFixPoint,
                currentPoint = carPt,
                elapsedMs = if (lastObservedRawFixTimeMs > 0L) nowMs - lastObservedRawFixTimeMs else 0L,
                speedMph = speedMph
            )
        } else {
            false
        }
        if (rawMultipathJump) {
            lastMultipathJumpAtMs = nowMs
        }
        if (validCoord) {
            if (location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING) {
                lastDeadReckonedPoint = carPt
                lastDeadReckonedTimeMs = nowMs
            } else {
                lastObservedRawFixPoint = carPt
                lastObservedRawFixTimeMs = nowMs
                lastKnownLocation = Location(location)
                if (liveFixFreshAndAccurate && !rawMultipathJump) {
                    lastValidLiveLocation = Location(location)
                }
                val headingAccOk = !location.hasAccuracy() ||
                    (location.accuracy.isFinite() && location.accuracy > 0f && location.accuracy <= HEADING_MAX_ACCURACY_METERS)
                if (!rawMultipathJump && headingAccOk && location.hasBearing() && location.bearing.isFinite()) {
                    recordHeadingSample(location.bearing.toDouble(), nowMs, location.time)
                }
                if (!rawMultipathJump && speedMph.isFinite() && speedMph >= FORWARD_HEADING_MIN_SPEED_MPH) {
                    val forwardHeading = resolveHealthyCarLocBearingDeg(nowMs)
                        ?: if (headingAccOk && location.hasBearing() && location.bearing.isFinite()) {
                            ((location.bearing.toDouble() % 360.0) + 360.0) % 360.0
                        } else {
                            null
                        }
                    if (forwardHeading != null) {
                        lastValidForwardHeadingDeg = forwardHeading
                        lastValidForwardHeadingAtMs = nowMs
                    }
                }
                pruneRejectedCorridors(nowMs = nowMs, currentOrigin = carPt)
            }
        }
        val activeDest = RadarAppState.activeDestination.value ?: return

        // Unified Build 108 Bug E Outdoor Multi-Route Upgrade gate:
        // Requires continuous live non-DR GNSS (acc <= 35m, !isGpsLost, !rawMultipathJump)
        // AND validated internet connectivity held continuously for 4_000L ms before firing
        // a single-flight TomTom multi-route upgrade (superseding unguarded first-fix and
        // cached-offline upgrade triggers).
        if (pendingOutdoorMultiRouteUpgrade || _isUsingCachedOfflineRoute.value || pendingFirstFixReroute) {
            val isDrTick = location.provider == TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING ||
                RadarAppState.deadReckoningState.value.isActive
            val isGpsLostNow = RadarAppState.gpsLossMuteState.value.isGpsLost
            val locationAccuracyMeters: Float? = if (location.hasAccuracy()) location.accuracy else null
            val validatedInternetNow = isValidatedInternetConnected()
            val gateReady = outdoorUpgradeGate.evaluate(
                nowMs = nowMs,
                accuracyMeters = locationAccuracyMeters,
                isGpsLost = isGpsLostNow,
                isDeadReckoning = isDrTick,
                rawMultipathJump = rawMultipathJump,
                isValidatedInternetConnected = validatedInternetNow
            )
            if (gateReady &&
                !rerouteInFlight &&
                !outdoorUpgradeInFlight.get() &&
                outdoorUpgradeBackoffJob?.isActive != true
            ) {
                if (!pendingOutdoorMultiRouteUpgrade && !_isUsingCachedOfflineRoute.value && pendingFirstFixReroute) {
                    triggerFirstFixRecalculation(carPt, activeDest)
                    return
                } else {
                    attemptSilentOutdoorMultiRouteUpgrade(
                        origin = carPt,
                        destination = activeDest,
                        reason = if (_isUsingCachedOfflineRoute.value) "outdoor_4s_cached" else "outdoor_4s_hold"
                    )
                }
            }
        }

        // If a previous manual routing/reroute call timed out or failed offline, auto-retry cleanly
        // on the next valid location update once connectivity returns.
        if (pendingTimeoutRetryReroute &&
            !pendingOutdoorMultiRouteUpgrade &&
            !_isUsingCachedOfflineRoute.value &&
            !rerouteInFlight &&
            isValidLiveLocationForRetry(location, nowMs) &&
            !rawMultipathJump &&
            isNetworkConnected() &&
            (nowMs - lastRerouteAtMs) >= REROUTE_COOLDOWN_MS
        ) {
            pendingTimeoutRetryReroute = false
            RadarAppState.appendLog(
                "REROUTE",
                "Connectivity & valid GPS fix available — auto-retrying TomTom route -> ${activeDest.name}"
            )
            triggerOffRouteRecalculation(carPt, activeDest, forceImmediate = true)
            return
        }

        val plan = activePlan ?: return
        if (RadarAppState.routeOverviewPendingDestination.value != null) return

        val destPt = LatLngPoint(plan.destination.lat, plan.destination.lng)
        val distToDestMeters = AheadFilter.haversineMeters(carPt, destPt)
        val liveBearingAccOk = !rawMultipathJump && (
            !location.hasAccuracy() ||
                (location.accuracy.isFinite() && location.accuracy > 0f && location.accuracy <= HEADING_MAX_ACCURACY_METERS)
            )
        val effectiveVehicleBearingDeg = resolveEffectiveVehicleBearingDeg(
            liveBearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
            liveBearingAccurate = liveBearingAccOk,
            healthyCarLocBearingDeg = resolveHealthyCarLocBearingDeg(nowMs),
            lastValidForwardHeadingDeg = lastValidForwardHeadingDeg,
            lastValidForwardHeadingAtMs = lastValidForwardHeadingAtMs,
            speedMph = speedMph,
            nowMs = nowMs
        )
        val vehicleBearingDeg = effectiveVehicleBearingDeg
        val altitudeMeters = if (location.hasAltitude()) location.altitude else null
        val horizontalAccuracy = if (location.hasAccuracy()) location.accuracy else null

        // Heading-, road-class-, and grade-separation-weighted snap projection (Overpass Snap Guard)
        // Computed before arrival & entrance-guard evaluation so along-route remaining distance
        // prevents premature Arrived / house-number flashes while driving behind a destination.
        val guardedProjection = if (plan.points.size >= 2) {
            TomTomRoadSnapper.projectWithOverpassGuard(
                point = carPt,
                route = plan.points,
                headingDeg = vehicleBearingDeg,
                motorwayPointRanges = plan.motorwayPointRanges,
                currentRoadTier = stepWatchdog.currentRoadTier(),
                traversedRampLink = stepWatchdog.hasTraversedRampLink(),
                elevationDeltaMeters = stepWatchdog.elevationDeltaFromBaselineMeters(),
                minSegmentIndex = (lastMatchedRoutePointIndex - 6).coerceAtLeast(0)
            )
        } else {
            null
        }
        val currentRemainingTurnManeuvers = countRemainingTurnManeuvers(
            steps = plan.steps,
            activeStepIndex = activeStepIndex
        )
        val fallbackProjectedProgressMeters = if (guardedProjection == null) {
            AheadFilter.projectOntoRoute(carPt, plan.points)?.first
        } else {
            null
        }
        val projectedProgressMeters = guardedProjection?.progressMeters ?: fallbackProjectedProgressMeters
        val alongRouteRemainingMeters = computeAlongRouteRemainingMeters(
            routePoints = plan.points,
            projectedProgressMeters = projectedProgressMeters,
            planTotalDistanceMeters = plan.totalDistanceMeters
        )
        val arrivalProjectedProgressMeters = resolveArrivalProjectedProgressMeters(
            guardedProgressMeters = guardedProjection?.progressMeters,
            fallbackProgressMeters = fallbackProjectedProgressMeters,
            remainingTurnManeuvers = currentRemainingTurnManeuvers
        )
        val arrivalAlongRouteRemainingMeters = computeAlongRouteRemainingMeters(
            routePoints = plan.points,
            projectedProgressMeters = arrivalProjectedProgressMeters,
            planTotalDistanceMeters = plan.totalDistanceMeters
        )

        if (shouldTriggerDestinationArrival(
                distToDestMeters = distToDestMeters,
                location = location,
                speedMph = speedMph,
                alongRouteRemainingMeters = arrivalAlongRouteRemainingMeters,
                remainingTurnManeuvers = currentRemainingTurnManeuvers
            )
        ) {
            clearActivePlanState()
            RadarAppState.markTripCompleted(
                reason = "Arrived at ${plan.destination.name}",
                destinationName = plan.destination.name,
                arrivedAtDestination = true
            )
            RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Arrived at destination")
            return
        }

        // Auto-clear intermediate pit-stop once driver reaches within 80 m of the stop
        val currentPitStop = RadarAppState.activePitStop.value
        if (currentPitStop != null) {
            val distToStop = AheadFilter.haversineMeters(
                carPt,
                LatLngPoint(currentPitStop.lat, currentPitStop.lng)
            )
            if (distToStop <= PIT_STOP_ARRIVAL_RADIUS_METERS) {
                RadarAppState.updateActivePitStop(null)
                RadarAppState.appendLog(
                    "PIT-STOP",
                    "Arrived at pit-stop ${currentPitStop.name} — continuing to ${plan.destination.name}"
                )
            }
        }

        val lateralJumpDetected = isSingleTickMultipathOrLateralJump(
            previousPoint = null,
            currentPoint = carPt,
            elapsedMs = 0L,
            speedMph = speedMph,
            previousLateralMeters = lastObservedLateralMeters,
            currentLateralMeters = guardedProjection?.lateralMeters
        )
        if (lateralJumpDetected) {
            lastMultipathJumpAtMs = nowMs
        }
        lastObservedLateralMeters = guardedProjection?.lateralMeters
        if (liveFixFreshAndAccurate && !rawMultipathJump && !lateralJumpDetected) {
            lastValidRoadSnappedPoint = if (guardedProjection != null &&
                guardedProjection.lateralMeters <= DEAD_ZONE_MAX_ACCURACY_METERS &&
                isValidCoordinate(guardedProjection.snappedPoint.lat, guardedProjection.snappedPoint.lng)
            ) {
                guardedProjection.snappedPoint
            } else {
                carPt
            }
        }
        val carPointIdx = guardedProjection?.segmentIndex ?: findNearestPointIndex(carPt, plan.points)
        if (carPointIdx >= 0) {
            lastMatchedRoutePointIndex = carPointIdx
            passedPolylineIndex = carPointIdx
            RadarAppState.updatePassedPolylineIndex(carPointIdx)
        }

        // Stationary / post-disconnect pocket-walk reroute lockout (< 3.0 mph connected/standalone;
        // < 3.5 mph after AA + trusted vehicle Bluetooth disconnect): never fire automatic off-route
        // recalculations while stopped at a red light or walking on foot after leaving the vehicle.
        val effectiveAutoRerouteMinSpeedMph = resolveEffectiveAutoRerouteMinSpeedMph(
            isDisconnectedAfterVehicleSession = isPostVehicleDisconnectPocketWalk
        )
        val isMovingForAutoReroute = speedMph.isFinite() && speedMph >= effectiveAutoRerouteMinSpeedMph

        // Destination-Entrance Guard: suppress automatic off-route triggers within 60m (~200 ft)
        // of the destination on final approach unless the vehicle leaves > 120m away for > 15s.
        val suppressAutoRerouteNearDestination = evaluateDestinationEntranceGuard(
            distToDestMeters = distToDestMeters,
            nowMs = nowMs,
            alongRouteRemainingMeters = alongRouteRemainingMeters,
            remainingTurnManeuvers = currentRemainingTurnManeuvers
        )
        val crossTrackMeters = guardedProjection?.lateralMeters ?: computeDistanceToPolylineMeters(carPt, plan.points)
        val effectiveAutoRerouteCooldownMs = resolveAutoRerouteCooldownMs(
            currentCrossTrackMeters = crossTrackMeters,
            previousCrossTrackMeters = previousAutoRerouteCrossTrackMeters
        )
        previousAutoRerouteCrossTrackMeters = crossTrackMeters.takeIf { it.isFinite() }

        if (plan.points.size >= 4 && !rerouteInFlight) {
            if (suppressAutoRerouteNearDestination || !isMovingForAutoReroute) {
                offRouteStrikeCount = 0
                fastOffCourseConsecutiveTicks = 0
            } else {
                val cooldownElapsed = (nowMs - lastRerouteAtMs) >= effectiveAutoRerouteCooldownMs
                val safeStepIdxForHysteresis = if (plan.steps.isNotEmpty()) {
                    activeStepIndex.coerceIn(0, plan.steps.lastIndex)
                } else {
                    0
                }
                val currentTurnStep = plan.steps.getOrNull(safeStepIdxForHysteresis)
                val nextTurnStep = plan.steps.getOrNull(safeStepIdxForHysteresis + 1)
                val distToActiveTurnVertex = currentTurnStep?.let {
                    AheadFilter.haversineMeters(carPt, LatLngPoint(it.maneuverLat, it.maneuverLng))
                }
                val distToNextTurnVertex = nextTurnStep?.let {
                    AheadFilter.haversineMeters(carPt, LatLngPoint(it.maneuverLat, it.maneuverLng))
                }
                val currentLegBearing = guardedProjection?.segmentBearingDeg
                val nextLegBearingForHysteresis = if (plan.steps.isNotEmpty()) {
                    TbtStepWatchdog.computeNextLegBearingDeg(plan, safeStepIdxForHysteresis)
                } else {
                    null
                }
                val isFastOffCourseNow = isFastOffCourseFix(
                    crossTrackMeters = crossTrackMeters,
                    speedMph = speedMph,
                    vehicleBearingDeg = vehicleBearingDeg,
                    activeSegmentBearingDeg = currentLegBearing
                )
                fastOffCourseConsecutiveTicks = if (isFastOffCourseNow) {
                    fastOffCourseConsecutiveTicks + 1
                } else {
                    0
                }
                val fastOffCourseTriggered =
                    fastOffCourseConsecutiveTicks >= FAST_OFF_ROUTE_REQUIRED_CONSECUTIVE_TICKS
                val watchdogOffRoute = stepWatchdog.evaluateOffRouteHysteresis(
                    crossTrackMeters = crossTrackMeters,
                    vehicleBearingDeg = vehicleBearingDeg,
                    currentLegBearingDeg = currentLegBearing,
                    nextLegBearingDeg = nextLegBearingForHysteresis,
                    distanceToCurrentStepVertexMeters = distToActiveTurnVertex ?: Double.MAX_VALUE,
                    distanceToNextStepVertexMeters = distToNextTurnVertex
                )
                offRouteStrikeCount = maxOf(
                    fastOffCourseConsecutiveTicks,
                    stepWatchdog.consecutiveOffRouteTickCount()
                )
                if ((fastOffCourseTriggered || watchdogOffRoute) && cooldownElapsed) {
                    triggerOffRouteRecalculation(carPt, plan.destination)
                }
            }
        }

        val steps = plan.steps
        if (steps.isEmpty()) {
            val remainingRatio = if (plan.totalDistanceMeters > 0) {
                (distToDestMeters / plan.totalDistanceMeters.toDouble()).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
            val rawTrafficDuration = (plan.totalDurationSeconds * remainingRatio).roundToInt()
            val stabilizedEmptyStepsSec = etaStabilizer.stabilizeTrafficAwareSeconds(
                routedRemainingSeconds = rawTrafficDuration,
                remainingMeters = distToDestMeters
            )
            val candidateEmptyEtaSec = if (rawTrafficDuration >= ZERO_MIN_ETA_MAX_REMAINING_SECONDS) {
                maxOf(stabilizedEmptyStepsSec, rawTrafficDuration)
            } else {
                stabilizedEmptyStepsSec
            }
            val etaSec = clampDisplayedRemainingSeconds(
                remainingSeconds = candidateEmptyEtaSec,
                remainingMeters = maxOf(distToDestMeters, alongRouteRemainingMeters ?: 0.0),
                remainingTurnManeuvers = 0
            )
            val freeFlowSec = computeRemainingFreeFlowSeconds(plan, remainingRatio)
            val delaySec = computeRemainingTrafficDelaySeconds(
                plan = plan,
                carPointIndex = carPointIdx,
                remainingRatio = remainingRatio,
                trafficAdjustedRemainingSec = etaSec,
                freeFlowRemainingSec = freeFlowSec
            )
            val scaledHistoricSec = (plan.historicDurationSeconds * remainingRatio).roundToInt().coerceAtLeast(0)
            val emptyStepsPreview = NavStepPreview(
                instruction = "Continue toward ${plan.destination.name}",
                roadName = "",
                distanceMeters = distToDestMeters.roundToInt(),
                remainingMeters = distToDestMeters.roundToInt(),
                remainingSeconds = etaSec,
                maneuverDirection = ManeuverDirection.STRAIGHT,
                isRecalculating = rerouteInFlight,
                trafficDelaySeconds = delaySec,
                historicDurationSeconds = scaledHistoricSec,
                noTrafficDurationSeconds = freeFlowSec,
                routingProvider = plan.routingProvider,
                stepInitialDistanceMeters = plan.totalDistanceMeters.coerceAtLeast(distToDestMeters.roundToInt()),
                exitNumber = null,
                isHighwayRoad = RadarAppState.drivingEnvironmentMode.value == DrivingEnvironmentMode.HIGHWAY
            )
            val allowEmptyStepsFinalApproachHouse = shouldActivateFinalApproachHouseNumber(
                alongRouteRemainingMeters = alongRouteRemainingMeters ?: distToDestMeters,
                remainingTurnManeuvers = 0
            )
            val emptyStepsCurrentRoad = RadarAppState.currentRoadName.value?.let { raw ->
                if (allowEmptyStepsFinalApproachHouse) raw else AddressDisplayFormatter.stripHouseNumber(raw)
            }
            RadarAppState.clearSilentAtomicMultiRouteSwap()
            RadarAppState.updateActiveNavigationState(
                ActiveNavigationState.fromRoute(
                    destination = plan.destination,
                    steps = emptyList(),
                    requestedStepIndex = -1,
                    remainingManeuverDistanceMeters = distToDestMeters.roundToInt(),
                    laneGuidance = emptyList(),
                    destinationRemainingMeters = (alongRouteRemainingMeters ?: distToDestMeters).roundToInt(),
                    destinationRemainingSeconds = etaSec,
                    trafficDelaySeconds = delaySec,
                    historicDurationSeconds = scaledHistoricSec,
                    noTrafficDurationSeconds = freeFlowSec,
                    currentRoad = emptyStepsCurrentRoad,
                    isRerouting = rerouteInFlight,
                    activeStepPreview = emptyStepsPreview,
                    nowEpochMs = nowMs
                )
            )
            RadarAppState.updateNavStepPreview(emptyStepsPreview)
            return
        }

        try {
            val rawStepIndex = activeStepIndex
            if (rawStepIndex !in steps.indices) {
                CrashRingBuffer.recordBoundaryException(
                    source = "NAVIGATOR_STEP_BOUNDS",
                    throwable = IndexOutOfBoundsException("activeStepIndex=$rawStepIndex outside 0..${steps.lastIndex}"),
                    extraContext = "dest=${plan.destination.name} steps=${steps.size}"
                )
            }
            var idx = rawStepIndex.coerceIn(0, steps.lastIndex)
            if (idx == 0 && steps.size > 1 && steps.firstOrNull()?.maneuverDirection == ManeuverDirection.DEPART) {
                idx = 1
            }
            val preAdvanceStepIndex = idx
            val initialActiveStep = steps.getOrNull(idx) ?: return
            val activeIsRamp = TbtStepWatchdog.isRampManeuver(initialActiveStep.maneuverDirection)
            stepWatchdog.updateGradeAndRoadClass(
                isOnMotorwaySegment = guardedProjection?.isMotorwaySegment
                    ?: (carPointIdx >= 0 && plan.motorwayPointRanges.any { carPointIdx in it }),
                isOnRampStep = activeIsRamp,
                speedMph = speedMph,
                altitudeMeters = altitudeMeters,
                horizontalAccuracyMeters = horizontalAccuracy
            )

            while (idx < steps.lastIndex) {
                val iterStep = steps.getOrNull(idx) ?: break
                val stepTarget = LatLngPoint(iterStep.maneuverLat, iterStep.maneuverLng)
                val dStep = AheadFilter.haversineMeters(carPt, stepTarget)
                val nextStep = steps.getOrNull(idx + 1)
                val stepTargetOffsetMeters: Double? = when {
                    iterStep.routeOffsetMeters > 0 ->
                        iterStep.routeOffsetMeters.toDouble()
                    else ->
                        AheadFilter.projectOntoRoute(stepTarget, plan.points)?.first
                }
                val prevStepPoint = steps.getOrNull(idx - 1)?.let {
                    LatLngPoint(it.maneuverLat, it.maneuverLng)
                }
                val stepApproachLegBearing = resolveIncomingApproachLegBearingDeg(
                    routePoints = plan.points,
                    maneuverPoint = stepTarget,
                    matchedHintIndex = carPointIdx.takeIf { it >= 0 },
                    previousManeuverPoint = prevStepPoint
                )
                val stepNextLegBearing = TbtStepWatchdog.computeNextLegBearingDeg(plan, idx)
                val lateralToNextLegMeters = nextStep?.let { next ->
                    computeLateralDistanceToOutgoingLegMeters(
                        carPoint = carPt,
                        stepTarget = stepTarget,
                        nextTarget = LatLngPoint(next.maneuverLat, next.maneuverLng)
                    )
                }
                if (shouldAdvanceActiveManeuverStep(
                        maneuverDirection = iterStep.maneuverDirection,
                        distanceToManeuverMeters = dStep,
                        projectedProgressMeters = projectedProgressMeters,
                        stepTargetOffsetMeters = stepTargetOffsetMeters,
                        vehicleBearingDeg = vehicleBearingDeg,
                        approachLegBearingDeg = stepApproachLegBearing,
                        nextLegBearingDeg = stepNextLegBearing,
                        lateralToNextLegMeters = lateralToNextLegMeters
                    )
                ) {
                    idx++
                } else {
                    if (nextStep == null) break
                    val nextIsHighway = isHighwayRoadForStep(plan = plan, step = nextStep, carPointIndex = carPointIdx)
                    // Overpass Snap Guard: do not skip into a highway "CONTINUE" step while on a surface street without traversing a ramp link
                    if (TbtStepWatchdog.isPrematureHighwayContinueStep(
                            step = nextStep,
                            stepIsHighway = nextIsHighway,
                            currentRoadTier = stepWatchdog.currentRoadTier(),
                            traversedRampLink = stepWatchdog.hasTraversedRampLink()
                        )
                    ) {
                        break
                    }
                    val nextTarget = LatLngPoint(nextStep.maneuverLat, nextStep.maneuverLng)
                    val dNext = AheadFilter.haversineMeters(carPt, nextTarget)
                    val stepToNext = AheadFilter.haversineMeters(stepTarget, nextTarget)
                    if (shouldSkipIntermediateStep(
                            dStep = dStep,
                            dNext = dNext,
                            stepToNext = stepToNext,
                            projectedProgressMeters = projectedProgressMeters,
                            stepTargetOffsetMeters = stepTargetOffsetMeters
                        )
                    ) {
                        idx++
                    } else {
                        break
                    }
                }
            }

            // Step-Completion & Stale TBT Watchdog evaluation
            val preWatchdogStep = steps.getOrNull(idx) ?: return
            val preWatchdogTarget = LatLngPoint(preWatchdogStep.maneuverLat, preWatchdogStep.maneuverLng)
            val preWatchdogDist = AheadFilter.haversineMeters(
                carPt,
                preWatchdogTarget
            )
            val distToNextStep = steps.getOrNull(idx + 1)?.let { next ->
                AheadFilter.haversineMeters(carPt, LatLngPoint(next.maneuverLat, next.maneuverLng))
            }
            val nextLegBearing = TbtStepWatchdog.computeNextLegBearingDeg(plan, idx)
            val preWatchdogPrevPoint = steps.getOrNull(idx - 1)?.let {
                LatLngPoint(it.maneuverLat, it.maneuverLng)
            }
            val currentLegBearing = resolveIncomingApproachLegBearingDeg(
                routePoints = plan.points,
                maneuverPoint = preWatchdogTarget,
                matchedHintIndex = carPointIdx.takeIf { it >= 0 },
                previousManeuverPoint = preWatchdogPrevPoint
            )

            val preWatchdogStepOffsetMeters: Double? = preWatchdogStep.routeOffsetMeters
                .takeIf { it > 0 }
                ?.toDouble()
                ?: AheadFilter.projectOntoRoute(
                    preWatchdogTarget,
                    plan.points
                )?.first
            var clearedPassedFinalStep = false
            when (val action = stepWatchdog.evaluateStep(
                stepIndex = idx,
                totalSteps = steps.size,
                distanceToManeuverMeters = preWatchdogDist,
                distanceToNextManeuverMeters = distToNextStep,
                speedMph = speedMph,
                vehicleBearingDeg = vehicleBearingDeg,
                nextLegBearingDeg = nextLegBearing,
                currentLegBearingDeg = currentLegBearing,
                nowMs = nowMs,
                projectedProgressMeters = projectedProgressMeters,
                stepCumulativeOffsetMeters = preWatchdogStepOffsetMeters,
                maneuverDirection = preWatchdogStep.maneuverDirection
            )) {
                is TbtWatchdogAction.ForceAdvanceNextStep -> {
                    idx = action.targetStepIndex.coerceIn(0, steps.lastIndex)
                    RadarAppState.appendLog("TBT-WATCHDOG", "Force-advanced step -> #${idx + 1}: ${action.reason}")
                }
                is TbtWatchdogAction.ClearPassedManeuver -> {
                    val remainingTurnsAfterIdx = countRemainingTurnManeuvers(steps, idx)
                    if (shouldClearPassedFinalStep(
                            remainingTurnManeuvers = remainingTurnsAfterIdx,
                            alongRouteRemainingMeters = alongRouteRemainingMeters
                        )
                    ) {
                        clearedPassedFinalStep = true
                        val (shouldEmitLog, loggedKey) = shouldEmitClearedFinalStepWatchdogLog(
                            destinationPlaceId = plan.destination.placeId,
                            stepIndex = idx,
                            lastLoggedKey = lastLoggedClearedFinalStepKey
                        )
                        if (shouldEmitLog) {
                            lastLoggedClearedFinalStepKey = loggedKey
                            RadarAppState.appendLog("TBT-WATCHDOG", "Cleared passed final step #${idx + 1}: ${action.reason}")
                        }
                    }
                }
                is TbtWatchdogAction.TriggerRouteResnap -> {
                    // Local route re-snap first (confirmed strategy), then silent TomTom reroute only if
                    // 3-tick off-route hysteresis (>35m cross-track AND >45° heading divergence) is satisfied
                    val resnappedIdx = attemptLocalRouteResnap(
                        plan = plan,
                        carPt = carPt,
                        vehicleBearingDeg = vehicleBearingDeg,
                        currentStepIndex = idx
                    )
                    if (resnappedIdx != null) {
                        idx = resnappedIdx.coerceIn(0, steps.lastIndex)
                        stepWatchdog.resetStepProgress(idx)
                        RadarAppState.appendLog("TBT-WATCHDOG", "Local route re-snap -> step #${idx + 1}: ${action.reason}")
                    } else if (
                        !suppressAutoRerouteNearDestination &&
                        isMovingForAutoReroute &&
                        !rerouteInFlight &&
                        (nowMs - lastRerouteAtMs) >= effectiveAutoRerouteCooldownMs &&
                        stepWatchdog.consecutiveOffRouteTickCount() >= TbtStepWatchdog.OFF_ROUTE_HYSTERESIS_REQUIRED_TICKS
                    ) {
                        RadarAppState.appendLog("TBT-WATCHDOG", "Re-snap off-corridor; triggering silent reroute: ${action.reason}")
                        triggerOffRouteRecalculation(carPt, plan.destination)
                    }
                }
                TbtWatchdogAction.None -> Unit
            }
            activeStepIndex = idx
            val justPassedManeuverVertex = idx > preAdvanceStepIndex || clearedPassedFinalStep
            if (justPassedManeuverVertex) {
                promotedLegStepIndex = idx
                preVertexStaleRoadName = RadarAppState.currentRoadName.value
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            }
            val currentStep = steps.getOrNull(idx) ?: return
            RadarAppState.clearSilentAtomicMultiRouteSwap()
            if (RadarAppState.activeRoutePlan.value !== plan || RadarAppState.activeRouteStepIndex.value != idx) {
                RadarAppState.updateActiveRouteStepState(plan, idx)
            }
            val onRoutePolyline = guardedProjection != null &&
                guardedProjection.lateralMeters <= OFF_ROUTE_THRESHOLD_METERS
            val currentStepOffsetMeters: Double? = currentStep.routeOffsetMeters
                .takeIf { it > 0 }
                ?.toDouble()
                ?: AheadFilter.projectOntoRoute(
                    LatLngPoint(currentStep.maneuverLat, currentStep.maneuverLng),
                    plan.points
                )?.first
            val haversineStepDist = AheadFilter.haversineMeters(
                carPt,
                LatLngPoint(currentStep.maneuverLat, currentStep.maneuverLng)
            ).roundToInt().coerceAtLeast(0)
            val rawStepDist = when {
                clearedPassedFinalStep -> distToDestMeters.roundToInt()
                onRoutePolyline && projectedProgressMeters != null && currentStepOffsetMeters != null ->
                    (currentStepOffsetMeters - projectedProgressMeters).roundToInt().coerceAtLeast(0)
                else -> haversineStepDist
            }
            val stepDist = rawStepDist.coerceAtLeast(0)
            val stepAdvanced = idx != trackedStepIndex
            if (stepAdvanced || currentStepInitialDistanceMeters < stepDist) {
                trackedStepIndex = idx
                currentStepInitialDistanceMeters = maxOf(stepDist, currentStep.legDistanceMeters, 150)
            }
            // Exclude currentStep (idx) because stepDist already represents remaining distance to maneuver idx;
            // subsequent steps hold exact leg distances from step k-1 to step k.
            val remainingTailMeters = if (clearedPassedFinalStep) {
                0
            } else {
                steps.drop(idx + 1).sumOf { it.legDistanceMeters }
            }
            val rawTotalRemainingMeters = if (clearedPassedFinalStep) {
                distToDestMeters.roundToInt().coerceAtLeast(0)
            } else {
                (stepDist + remainingTailMeters).coerceAtLeast(0)
            }
            val totalRemainingMeters = if (onRoutePolyline) {
                val monotonic = lastMonotonicRemainingMeters?.let { prev ->
                    minOf(prev, rawTotalRemainingMeters)
                } ?: rawTotalRemainingMeters
                lastMonotonicRemainingMeters = monotonic
                monotonic
            } else {
                rawTotalRemainingMeters
            }
            val remainingRatio = if (plan.totalDistanceMeters > 0) {
                (totalRemainingMeters.toDouble() / plan.totalDistanceMeters.toDouble()).coerceIn(0.0, 1.0)
            } else {
                1.0
            }

            // Traffic-aware ETA using TomTom's per-step live + historical travel times (separated from free-flow)
            val rawRoutedRemainingSec = computeTrafficAwareRemainingSeconds(
                plan = plan,
                currentStepIndex = idx,
                distanceToCurrentStepMeters = stepDist,
                totalRemainingMeters = totalRemainingMeters
            )
            val stabilizedEtaSec = etaStabilizer.stabilizeTrafficAwareSeconds(
                routedRemainingSeconds = rawRoutedRemainingSec,
                remainingMeters = totalRemainingMeters.toDouble()
            )
            val candidateEtaSec = if (rawRoutedRemainingSec >= ZERO_MIN_ETA_MAX_REMAINING_SECONDS) {
                maxOf(stabilizedEtaSec, rawRoutedRemainingSec)
            } else {
                stabilizedEtaSec
            }
            val etaSec = clampDisplayedRemainingSeconds(
                remainingSeconds = candidateEtaSec,
                remainingMeters = maxOf(distToDestMeters, totalRemainingMeters.toDouble()),
                remainingTurnManeuvers = countRemainingTurnManeuvers(steps, idx)
            )
            val freeFlowRemainingSec = computeRemainingFreeFlowSeconds(plan, remainingRatio)
            val remainingDelaySec = computeRemainingTrafficDelaySeconds(
                plan = plan,
                carPointIndex = carPointIdx,
                remainingRatio = remainingRatio,
                trafficAdjustedRemainingSec = etaSec,
                freeFlowRemainingSec = freeFlowRemainingSec
            )
            val scaledHistoricSec = (plan.historicDurationSeconds * remainingRatio).roundToInt().coerceAtLeast(0)

            val rawIsHighway = isHighwayRoadForStep(plan = plan, step = currentStep, carPointIndex = carPointIdx)
            val isInsideMotorwayRanges = isCarInsideMotorwayPointRanges(plan = plan, carPointIndex = carPointIdx)
            val isHighway = resolveEffectiveHighwaySegmentState(
                rawIsHighway = rawIsHighway,
                isInsideMotorwayPointRanges = isInsideMotorwayRanges,
                currentRoadTier = stepWatchdog.currentRoadTier(),
                hasTraversedRampLink = stepWatchdog.hasTraversedRampLink(),
                isRampManeuver = TbtStepWatchdog.isRampManeuver(currentStep.maneuverDirection)
            )
            // Lock speed-limit matching to the active route segment (±30° bearing tolerance, <= 25m lateral distance,
            // and road-class continuity) so parallel limited-access highways cannot hijack a surface street limit,
            // while protecting posted highway speed limits (>= 45 mph) from 25 mph surface fallback overwrites.
            val currentPostedLimit = RadarAppState.speedLimitMph.value
            val lockedSpeedLimit = resolveActiveRouteSegmentLockedSpeedLimitMph(
                candidateSpeedLimitMph = currentPostedLimit,
                candidateRoadName = RadarAppState.currentRoadName.value,
                activeStepRoadName = currentStep.roadName,
                activeSegmentIsHighway = isHighway,
                lateralDistanceMeters = guardedProjection?.lateralMeters ?: 0.0,
                activeSegmentBearingDeg = guardedProjection?.segmentBearingDeg,
                candidateBearingDeg = vehicleBearingDeg,
                existingPostedSpeedLimitMph = currentPostedLimit
            )
            if (lockedSpeedLimit != null && lockedSpeedLimit != currentPostedLimit) {
                val wouldDowngradePostedHighwayLimit = isHighway &&
                    currentPostedLimit != null &&
                    currentPostedLimit >= HIGHWAY_POSTED_SPEED_LIMIT_MIN_MPH &&
                    lockedSpeedLimit < HIGHWAY_POSTED_SPEED_LIMIT_MIN_MPH
                if (!wouldDowngradePostedHighwayLimit) {
                    RadarAppState.updateSpeedLimitMph(lockedSpeedLimit)
                }
            }

            val activeLanes = if (clearedPassedFinalStep) {
                emptyList()
            } else {
                resolveLaneGuidanceForStep(
                    plan = plan,
                    step = currentStep,
                    distanceToStepMeters = stepDist,
                    isHighway = isHighway
                )
            }
            val previewNextStep = steps.getOrNull(idx + 1)
                ?.takeIf { it != currentStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, currentStep) }
                ?.let { following ->
                    val fixedFollowingLegMeters = ActiveNavigationState.resolveFixedLegDistanceMeters(
                        steps = steps,
                        stepIndex = idx + 1
                    )
                    val followingOutgoingBearing = TbtStepWatchdog.computeNextLegBearingDeg(plan, idx + 1)
                    val reconciledFollowingRoadName = AddressDisplayFormatter.reconcileContinuationStepRoadCardinal(
                        stepRoadRaw = following.roadName,
                        maneuverDirection = following.maneuverDirection,
                        outgoingBearingDeg = followingOutgoingBearing
                    )
                    NextNavStepPreview(
                        instruction = following.instruction,
                        roadName = reconciledFollowingRoadName,
                        distanceMeters = fixedFollowingLegMeters,
                        maneuverDirection = following.maneuverDirection,
                        exitNumber = following.exitNumber,
                        isHighwayRoad = isHighwayRoadForStep(plan = plan, step = following, carPointIndex = carPointIdx)
                    )
                }
            val resolvedInstruction = if (clearedPassedFinalStep) {
                "Proceed to ${plan.destination.name}"
            } else {
                currentStep.instruction
            }
            val resolvedDirection = if (clearedPassedFinalStep) {
                ManeuverDirection.ARRIVE
            } else {
                currentStep.maneuverDirection
            }
            val currentOutgoingBearing = TbtStepWatchdog.computeNextLegBearingDeg(plan, idx)
                ?: vehicleBearingDeg
            val reconciledCurrentStepRoadName = AddressDisplayFormatter.reconcileContinuationStepRoadCardinal(
                stepRoadRaw = currentStep.roadName,
                maneuverDirection = resolvedDirection,
                outgoingBearingDeg = currentOutgoingBearing
            )
            val stepPreview = NavStepPreview(
                instruction = resolvedInstruction,
                roadName = reconciledCurrentStepRoadName,
                distanceMeters = stepDist,
                remainingMeters = totalRemainingMeters,
                remainingSeconds = etaSec,
                maneuverDirection = resolvedDirection,
                isRecalculating = rerouteInFlight,
                trafficDelaySeconds = remainingDelaySec,
                historicDurationSeconds = scaledHistoricSec,
                noTrafficDurationSeconds = freeFlowRemainingSec,
                routingProvider = plan.routingProvider,
                stepInitialDistanceMeters = currentStepInitialDistanceMeters,
                laneGuidance = activeLanes,
                exitNumber = if (clearedPassedFinalStep) null else currentStep.exitNumber,
                isHighwayRoad = isHighway,
                nextStep = previewNextStep
            )
            val postStepRemainingTurns = countRemainingTurnManeuvers(steps, idx)
            val allowFinalApproachHouseNumber = shouldActivateFinalApproachHouseNumber(
                alongRouteRemainingMeters = alongRouteRemainingMeters ?: totalRemainingMeters.toDouble(),
                remainingTurnManeuvers = postStepRemainingTurns
            )
            val isCurrentSegmentOnHighway = isInsideMotorwayRanges ||
                (isHighway &&
                    !TbtStepWatchdog.isRampManeuver(currentStep.maneuverDirection) &&
                    RadarAppState.drivingEnvironmentMode.value == DrivingEnvironmentMode.HIGHWAY)
            val enteredLegOutgoingBearing = if (idx > 0) {
                TbtStepWatchdog.computeNextLegBearingDeg(plan, idx - 1)
                    ?: guardedProjection?.segmentBearingDeg
                    ?: vehicleBearingDeg
            } else {
                guardedProjection?.segmentBearingDeg ?: currentOutgoingBearing
            }
            val enteredLegRoadName = resolveEnteredRouteLegRoadName(
                steps = steps,
                activeStepIndex = idx,
                outgoingBearingDeg = enteredLegOutgoingBearing,
                clearedPassedFinalStep = clearedPassedFinalStep
            )
            val livePublishedCurrentRoad = RadarAppState.currentRoadName.value
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it) }
            val isHoldingPreVertexStaleRoad = promotedLegStepIndex == idx &&
                enteredLegRoadName != null &&
                (livePublishedCurrentRoad == null ||
                    (!AddressDisplayFormatter.doStreetNamesMatch(livePublishedCurrentRoad, enteredLegRoadName) &&
                        (preVertexStaleRoadName == null ||
                            AddressDisplayFormatter.doStreetNamesMatch(livePublishedCurrentRoad, preVertexStaleRoadName))))
            if (promotedLegStepIndex == idx &&
                livePublishedCurrentRoad != null &&
                preVertexStaleRoadName != null &&
                !AddressDisplayFormatter.doStreetNamesMatch(livePublishedCurrentRoad, preVertexStaleRoadName)
            ) {
                preVertexStaleRoadName = null
            }
            val passedManeuverVertexActive = justPassedManeuverVertex || isHoldingPreVertexStaleRoad
            val candidateLegRoadForRegime = enteredLegRoadName?.takeIf {
                it.isNotBlank() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
            }
            val isGarageLossLockedAtLowSpeed = RadarAppState.gpsLossMuteState.value.isMutedForGpsLoss &&
                speedMph.isFinite() &&
                speedMph <= GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH
            val activeNavRegimeUnstick = shouldTriggerActiveNavRegimeUnstick(
                previousLimitMph = lastNavRegimeLimitMph,
                candidateLimitMph = lockedSpeedLimit ?: currentPostedLimit,
                vehicleHeadingDeg = vehicleBearingDeg,
                committedRoadHeadingDeg = lastNavCommittedHeadingDeg,
                previousRoadName = lastNavCommittedRoadName ?: livePublishedCurrentRoad,
                candidateRoadName = candidateLegRoadForRegime ?: livePublishedCurrentRoad,
                currentSpeedMph = speedMph,
                hasLockedStreet = isGarageLossLockedAtLowSpeed
            )
            val activeLegBearingForCorridor = guardedProjection?.segmentBearingDeg?.takeIf { it.isFinite() }
                ?: currentLegBearing?.takeIf { it.isFinite() }
            val onActiveCorridor = crossTrackMeters.isFinite() &&
                crossTrackMeters <= TbtStepWatchdog.OFF_ROUTE_HYSTERESIS_CROSS_TRACK_METERS &&
                (vehicleBearingDeg == null ||
                    !vehicleBearingDeg.isFinite() ||
                    activeLegBearingForCorridor == null ||
                    AheadFilter.shortestCircularAngleDiffDeg(
                        vehicleBearingDeg,
                        activeLegBearingForCorridor
                    ) < TbtStepWatchdog.OFF_ROUTE_HYSTERESIS_HEADING_DIVERGENCE_DEG)
            val clearedStaleMidDriveRerouteRoad = isMidDriveReroutePlan &&
                enteredLegRoadName == null &&
                activeNavRegimeUnstick &&
                !isGarageLossLockedAtLowSpeed
            if (clearedStaleMidDriveRerouteRoad) {
                RadarAppState.updateCurrentRoadName(null)
                lastNavCommittedHeadingDeg = vehicleBearingDeg?.takeIf { it.isFinite() }
                lastNavCommittedRoadName = null
            }
            val currentRoadInputForNavState = if (clearedStaleMidDriveRerouteRoad) {
                null
            } else {
                RadarAppState.currentRoadName.value
            }
            val arrivalDestMatchesCurrentRoad = totalRemainingMeters in 1..75 && (
                AddressDisplayFormatter.doStreetNamesMatch(currentRoadInputForNavState, plan.destination.address) ||
                    AddressDisplayFormatter.doStreetNamesMatch(currentRoadInputForNavState, plan.destination.name) ||
                    AddressDisplayFormatter.doStreetNamesMatch(enteredLegRoadName, plan.destination.address) ||
                    AddressDisplayFormatter.doStreetNamesMatch(enteredLegRoadName, plan.destination.name)
                )
            val hasLockedOrArrivalHold = isGarageLossLockedAtLowSpeed ||
                allowFinalApproachHouseNumber ||
                arrivalDestMatchesCurrentRoad
            val rawCurrentRoadForNavState = resolveCurrentRoadForNavState(
                currentRoadName = currentRoadInputForNavState,
                activeStepRoadName = if (isMidDriveReroutePlan &&
                    enteredLegRoadName == null &&
                    !isCurrentSegmentOnHighway
                ) {
                    null
                } else {
                    reconciledCurrentStepRoadName
                },
                isHighway = isCurrentSegmentOnHighway,
                passedManeuverVertex = passedManeuverVertexActive,
                enteredLegRoadName = enteredLegRoadName,
                regimeUnstickTriggered = activeNavRegimeUnstick,
                onActiveRouteCorridor = onActiveCorridor,
                hasLockedOrArrivalHold = hasLockedOrArrivalHold
            )
            val guardedCurrentRoadForNavState = if (allowFinalApproachHouseNumber || arrivalDestMatchesCurrentRoad) {
                rawCurrentRoadForNavState
            } else {
                AddressDisplayFormatter.stripHouseNumber(rawCurrentRoadForNavState)
            }
            var streetCommitBlockedByRouteStart = false
            if (!clearedStaleMidDriveRerouteRoad &&
                ((onActiveCorridor && !hasLockedOrArrivalHold && enteredLegRoadName != null) ||
                    justPassedManeuverVertex ||
                    activeNavRegimeUnstick) &&
                !isGarageLossLockedAtLowSpeed &&
                !guardedCurrentRoadForNavState.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(guardedCurrentRoadForNavState)
            ) {
                val outsideRouteStartPreference = plan.points.firstOrNull()?.let { startPt ->
                    AheadFilter.haversineMeters(carPt, startPt) > AddressDisplayFormatter.ROUTE_START_PREFERENCE_RADIUS_METERS
                } ?: true
                val allowRouteStartCommit = outsideRouteStartPreference || isMidDriveReroutePlan
                if (livePublishedCurrentRoad != null &&
                    !AddressDisplayFormatter.doStreetNamesMatch(livePublishedCurrentRoad, guardedCurrentRoadForNavState)
                ) {
                    if (allowRouteStartCommit) {
                        RadarAppState.updateCurrentRoadName(guardedCurrentRoadForNavState)
                    } else {
                        streetCommitBlockedByRouteStart = true
                    }
                }
            }
            val effectiveLimitNow = (lockedSpeedLimit ?: currentPostedLimit)?.takeIf { it > 0 }
            if (effectiveLimitNow != null) {
                lastNavRegimeLimitMph = effectiveLimitNow
            }
            if (!clearedStaleMidDriveRerouteRoad &&
                !streetCommitBlockedByRouteStart &&
                !guardedCurrentRoadForNavState.isNullOrBlank() &&
                !AddressDisplayFormatter.isUncommittedPlaceholderStreet(guardedCurrentRoadForNavState)
            ) {
                val navRoadChanged = lastNavCommittedRoadName == null ||
                    !AddressDisplayFormatter.doStreetNamesMatch(lastNavCommittedRoadName, guardedCurrentRoadForNavState)
                lastNavCommittedRoadName = guardedCurrentRoadForNavState
                if (vehicleBearingDeg != null &&
                    vehicleBearingDeg.isFinite() &&
                    (justPassedManeuverVertex || navRoadChanged || activeNavRegimeUnstick || lastNavCommittedHeadingDeg == null)
                ) {
                    lastNavCommittedHeadingDeg = vehicleBearingDeg
                }
            }
            RadarAppState.clearSilentAtomicMultiRouteSwap()
            RadarAppState.updateActiveNavigationState(
                ActiveNavigationState.fromRoute(
                    destination = plan.destination,
                    steps = steps,
                    requestedStepIndex = idx,
                    remainingManeuverDistanceMeters = stepDist,
                    laneGuidance = activeLanes,
                    destinationRemainingMeters = totalRemainingMeters,
                    destinationRemainingSeconds = etaSec,
                    trafficDelaySeconds = remainingDelaySec,
                    historicDurationSeconds = scaledHistoricSec,
                    noTrafficDurationSeconds = freeFlowRemainingSec,
                    currentRoad = guardedCurrentRoadForNavState,
                    isRerouting = rerouteInFlight,
                    activeStepPreview = stepPreview,
                    nowEpochMs = nowMs
                )
            )
            RadarAppState.updateNavStepPreview(stepPreview)

            maybeEvaluateFasterTrafficRoute(
                carPt = carPt,
                destination = plan.destination,
                currentRemainingSeconds = etaSec,
                remainingMeters = totalRemainingMeters.toDouble()
            )
        } catch (err: Throwable) {
            CrashRingBuffer.recordBoundaryException(
                source = "NAVIGATOR_LOCATION_TICK",
                throwable = err,
                extraContext = "dest=${plan.destination.name} activeStepIndex=$activeStepIndex steps=${steps.size}"
            )
        }
    }

    fun stopRoute() = stopGuidance()

    fun stopGuidance() {
        if (isSimulationActive()) return
        routeRequestSeq.incrementAndGet()
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        simulationJob?.cancel()
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        clearActivePlanState()
        RadarAppState.updateNavSdkStatus(NavSdkStatus.READY, "Cruise Mode (No active route)")
        RadarAppState.appendLog("NAV", "Guidance stopped; returned to Cruise Mode")
    }

    fun enableAutoDriveSimulation(onSimulatedLocation: ((Location) -> Unit)? = null) {
        val plan = activePlan ?: return
        if (plan.points.size < 2) return
        simulationJob?.cancel()

        val sampledPoints = downsamplePoints(plan.points, maxPoints = 60)
        RadarAppState.appendLog("NAV", "Auto-drive simulation active along TomTom route")

        simulationJob = scope.launch {
            for (i in sampledPoints.indices) {
                if (!isActive || activePlan == null) break
                val pt = sampledPoints.getOrNull(i) ?: continue
                val next = sampledPoints.getOrNull(i + 1) ?: pt
                val bearing = if (i < sampledPoints.lastIndex) {
                    AheadFilter.bearingDegrees(pt, next).toFloat()
                } else {
                    0f
                }
                val simLoc = Location("tomtom_sim").apply {
                    latitude = pt.lat
                    longitude = pt.lng
                    speed = DEFAULT_SIM_SPEED_MPS.toFloat()
                    this.bearing = bearing
                    accuracy = 5f
                    time = System.currentTimeMillis()
                }
                RadarAppState.updateLocation(simLoc)
                onLocationUpdated(simLoc)
                onSimulatedLocationListener?.invoke(simLoc)
                onSimulatedLocation?.invoke(simLoc)
                delay(750L)
            }
        }
    }

    fun cleanup() {
        routeRequestSeq.incrementAndGet()
        trafficReevalSeq.incrementAndGet()
        routeCalculationJob?.cancel()
        TomTomRoutingClient.cancelInFlightCalls()
        trafficReevalJob?.cancel()
        fasterRouteDismissJob?.cancel()
        quickCycleNoticeDismissJob?.cancel()
        quickCycleNoticeDismissJob = null
        simulationJob?.cancel()
        activePlan = null
        alternativePlans = emptyList()
        activeAlternativeIndex = 0
        activeRouteFallbackReason = null
        clearRejectedCorridors()
        clearAlternativeCycleTracking()
        clearPreservedTraversedRouteTail()
        lastValidForwardHeadingDeg = null
        lastValidForwardHeadingAtMs = 0L
        rerouteInFlight = false
        isPostVehicleDisconnectPocketWalk = false
        lastLoggedClearedFinalStepKey = null
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        resetDestinationEntranceGuard()
        isTrafficReevaluating = false
        pendingFirstFixReroute = false
        pendingTimeoutRetryReroute = false
        lastMonotonicRemainingMeters = null
        promotedLegStepIndex = -1
        preVertexStaleRoadName = null
        lastNavRegimeLimitMph = null
        lastNavCommittedRoadName = null
        lastNavCommittedHeadingDeg = null
        isMidDriveReroutePlan = false
        lastValidRoadSnappedPoint = null
        lastDeadReckonedPoint = null
        lastDeadReckonedTimeMs = 0L
        lastObservedLateralMeters = null
        lastMultipathJumpAtMs = 0L
        clearHeadingSamples()
        shutdownOfflineReturnRoutePrefetch()
        RadarAppState.clearQuickRerouteCandidateDelta()
        RadarAppState.clearQuickRerouteCycleDeltaNotice()
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.clearActiveNavigationState()
        RadarAppState.clearRoutingFallbackNotice()
    }

    private fun clearActivePlanState() {
        trafficReevalSeq.incrementAndGet()
        trafficReevalJob?.cancel()
        fasterRouteDismissJob?.cancel()
        fasterRouteDismissJob = null
        quickCycleNoticeDismissJob?.cancel()
        quickCycleNoticeDismissJob = null
        activePlan = null
        alternativePlans = emptyList()
        activeAlternativeIndex = 0
        activeRouteFallbackReason = null
        clearRejectedCorridors()
        clearAlternativeCycleTracking()
        lastValidForwardHeadingDeg = null
        lastValidForwardHeadingAtMs = 0L
        activeStepIndex = 0
        trackedStepIndex = -1
        promotedLegStepIndex = -1
        preVertexStaleRoadName = null
        lastNavRegimeLimitMph = null
        lastNavCommittedRoadName = null
        lastNavCommittedHeadingDeg = null
        isMidDriveReroutePlan = false
        currentStepInitialDistanceMeters = 0
        lastMonotonicRemainingMeters = null
        lastMatchedRoutePointIndex = 0
        passedPolylineIndex = 0
        clearPreservedTraversedRouteTail()
        clearHeadingSamples()
        etaStabilizer.reset()
        stepWatchdog.reset()
        isPostVehicleDisconnectPocketWalk = false
        lastLoggedClearedFinalStepKey = null
        offRouteStrikeCount = 0
        fastOffCourseConsecutiveTicks = 0
        previousAutoRerouteCrossTrackMeters = null
        resetDestinationEntranceGuard()
        rerouteInFlight = false
        isTrafficReevaluating = false
        pendingFirstFixReroute = false
        pendingTimeoutRetryReroute = false
        cancelOutdoorMultiRouteUpgrade(clearPending = true)
        lastValidRoadSnappedPoint = null
        lastDeadReckonedPoint = null
        lastDeadReckonedTimeMs = 0L
        lastObservedLateralMeters = null
        lastMultipathJumpAtMs = 0L
        clearCachedOfflineRouteState()
        RadarAppState.updatePassedPolylineIndex(0)
        RadarAppState.updateRoutePoints(emptyList())
        RadarAppState.updateRouteTunnelPointRanges(emptyList())
        RadarAppState.updateRouteAlternatives(emptyList(), 0)
        RadarAppState.updateActiveRouteStepState(null, 0)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.clearActiveNavigationState()
        RadarAppState.updateActivePitStop(null)
        RadarAppState.updateTrafficSavingsNotice(null)
        RadarAppState.clearQuickRerouteCandidateDelta()
        RadarAppState.clearQuickRerouteCycleDeltaNotice()
        RadarAppState.updateFasterRouteOffer(null)
        RadarAppState.clearRoutingFallbackNotice()
    }

    /**
     * Attempts a fast local route re-snap along the active polyline before falling back to a
     * TomTom network reroute. Returns the matched forward step index when the vehicle lies within
     * corridor bounds and aligns with a forward leg, or `null` when genuinely off-route.
     */
    internal fun attemptLocalRouteResnap(
        plan: OpenRoutePlan,
        carPt: LatLngPoint,
        vehicleBearingDeg: Double?,
        currentStepIndex: Int
    ): Int? {
        if (plan.points.size < 2 || plan.steps.isEmpty()) return null
        val projection = TomTomRoadSnapper.projectWithOverpassGuard(
            point = carPt,
            route = plan.points,
            headingDeg = vehicleBearingDeg,
            motorwayPointRanges = plan.motorwayPointRanges,
            currentRoadTier = stepWatchdog.currentRoadTier(),
            traversedRampLink = stepWatchdog.hasTraversedRampLink(),
            elevationDeltaMeters = stepWatchdog.elevationDeltaFromBaselineMeters(),
            minSegmentIndex = 0
        ) ?: return null

        if (projection.lateralMeters > OFF_ROUTE_THRESHOLD_METERS) {
            return null
        }
        if (vehicleBearingDeg != null &&
            AheadFilter.shortestCircularAngleDiffDeg(vehicleBearingDeg, projection.segmentBearingDeg) > 55.0
        ) {
            return null
        }

        lastMatchedRoutePointIndex = projection.segmentIndex

        // Find the first upcoming step whose route projection lies ahead of the car's snapped progress
        val startSearchIdx = (currentStepIndex + 1).coerceIn(0, plan.steps.lastIndex)
        for (i in startSearchIdx..plan.steps.lastIndex) {
            val candidateStep = plan.steps.getOrNull(i) ?: continue
            val stepPt = LatLngPoint(candidateStep.maneuverLat, candidateStep.maneuverLng)
            val stepProj = AheadFilter.projectOntoRoute(stepPt, plan.points) ?: continue
            if (stepProj.first >= projection.progressMeters - 25.0) {
                return i
            }
        }
        return plan.steps.lastIndex.takeIf { it > currentStepIndex }
    }

    internal fun computeTrafficAwareRemainingSeconds(
        plan: OpenRoutePlan,
        currentStepIndex: Int,
        distanceToCurrentStepMeters: Int,
        totalRemainingMeters: Int
    ): Int {
        val currentStep = plan.steps.getOrNull(currentStepIndex)
        val stepCumSec = currentStep?.cumulativeTravelTimeSeconds
        if (stepCumSec != null && plan.totalDurationSeconds > 0) {
            val prevStep = plan.steps.getOrNull(currentStepIndex - 1)
            val prevCumSec = prevStep?.cumulativeTravelTimeSeconds ?: 0
            val approachTotalSec = (stepCumSec - prevCumSec).coerceAtLeast(0)
            val approachTotalMeters = (if (currentStep.routeOffsetMeters > 0) {
                currentStep.legDistanceMeters
            } else {
                prevStep?.legDistanceMeters ?: currentStep.legDistanceMeters
            }).coerceAtLeast(1)
            val approachFrac = (distanceToCurrentStepMeters.toDouble() / approachTotalMeters.toDouble()).coerceIn(0.0, 1.0)
            val remainingAfterStepSec = (plan.totalDurationSeconds - stepCumSec).coerceAtLeast(0)
            return (approachTotalSec * approachFrac + remainingAfterStepSec).roundToInt().coerceAtLeast(0)
        }
        val ratio = if (plan.totalDistanceMeters > 0) {
            (totalRemainingMeters.toDouble() / plan.totalDistanceMeters.toDouble()).coerceIn(0.0, 1.0)
        } else {
            1.0
        }
        return (plan.totalDurationSeconds * ratio).roundToInt().coerceAtLeast(0)
    }

    internal fun computeRemainingFreeFlowSeconds(
        plan: OpenRoutePlan,
        remainingRatio: Double
    ): Int {
        val baseFreeFlow = when {
            plan.noTrafficDurationSeconds > 0 -> plan.noTrafficDurationSeconds
            plan.totalDurationSeconds > plan.trafficDelaySeconds -> plan.totalDurationSeconds - plan.trafficDelaySeconds
            else -> plan.totalDurationSeconds
        }
        return (baseFreeFlow * remainingRatio.coerceIn(0.0, 1.0)).roundToInt().coerceAtLeast(0)
    }

    internal fun computeSeparatedTrafficDelaySeconds(
        trafficAdjustedSeconds: Int,
        freeFlowSeconds: Int,
        reportedDelaySeconds: Int
    ): Int {
        val directDiff = if (freeFlowSeconds > 0 && trafficAdjustedSeconds > freeFlowSeconds) {
            trafficAdjustedSeconds - freeFlowSeconds
        } else {
            0
        }
        return maxOf(reportedDelaySeconds.coerceAtLeast(0), directDiff)
    }

    internal fun computeRemainingTrafficDelaySeconds(
        plan: OpenRoutePlan,
        carPointIndex: Int,
        remainingRatio: Double,
        trafficAdjustedRemainingSec: Int,
        freeFlowRemainingSec: Int
    ): Int {
        val sectionDelay = if (plan.trafficSections.isNotEmpty() && carPointIndex >= 0) {
            var sum = 0.0
            for (sec in plan.trafficSections) {
                if (sec.endPointIndex < carPointIndex) continue
                val span = (sec.endPointIndex - sec.startPointIndex).coerceAtLeast(1)
                val remainingSpan = if (carPointIndex <= sec.startPointIndex) {
                    span
                } else {
                    (sec.endPointIndex - carPointIndex).coerceAtLeast(0)
                }
                sum += sec.delaySeconds * (remainingSpan.toDouble() / span.toDouble())
            }
            sum.roundToInt().coerceAtLeast(0)
        } else {
            (plan.trafficDelaySeconds * remainingRatio.coerceIn(0.0, 1.0)).roundToInt().coerceAtLeast(0)
        }

        return computeSeparatedTrafficDelaySeconds(
            trafficAdjustedSeconds = trafficAdjustedRemainingSec,
            freeFlowSeconds = freeFlowRemainingSec,
            reportedDelaySeconds = sectionDelay
        )
    }

    internal fun isHighwayRoadForStep(
        plan: OpenRoutePlan,
        step: OpenRouteStep,
        carPointIndex: Int,
        roadUseTags: List<String> = RadarAppState.currentRoadUseTags.value,
        currentRoadName: String? = RadarAppState.currentRoadName.value,
        drivingMode: DrivingEnvironmentMode = RadarAppState.drivingEnvironmentMode.value
    ): Boolean {
        if (carPointIndex >= 0 && plan.motorwayPointRanges.any { carPointIndex in it }) {
            return true
        }
        val stepPointIdx = findNearestPointIndex(LatLngPoint(step.maneuverLat, step.maneuverLng), plan.points)
        if (stepPointIdx >= 0 && plan.motorwayPointRanges.any { stepPointIdx in it || (stepPointIdx - 1) in it }) {
            return true
        }
        if (step.isHighwayApproach || !step.exitNumber.isNullOrBlank()) {
            return true
        }
        val normalizedTags = roadUseTags.map { it.trim().lowercase() }
        if (normalizedTags.any { tag -> HIGHWAY_ROAD_TAGS.any { tag.contains(it) } }) {
            return true
        }
        val combinedRoad = listOfNotNull(currentRoadName, step.roadName).joinToString(" ")
        if (combinedRoad.isNotBlank() && HIGHWAY_SHIELD_REGEX.containsMatchIn(combinedRoad)) {
            return true
        }
        return drivingMode == DrivingEnvironmentMode.HIGHWAY
    }

    internal fun isCarInsideMotorwayPointRanges(
        plan: OpenRoutePlan,
        carPointIndex: Int
    ): Boolean = carPointIndex >= 0 && plan.motorwayPointRanges.any { carPointIndex in it }

    internal fun resolveEffectiveHighwaySegmentState(
        rawIsHighway: Boolean,
        isInsideMotorwayPointRanges: Boolean,
        currentRoadTier: OverpassRoadTier,
        hasTraversedRampLink: Boolean,
        isRampManeuver: Boolean
    ): Boolean {
        if (isInsideMotorwayPointRanges) return true
        return if (currentRoadTier == OverpassRoadTier.SURFACE &&
            !hasTraversedRampLink &&
            !isRampManeuver
        ) {
            false
        } else {
            rawIsHighway
        }
    }

    internal fun looksLikeHighwayRoadName(roadName: String?): Boolean =
        !roadName.isNullOrBlank() && HIGHWAY_SHIELD_REGEX.containsMatchIn(roadName)

    /**
     * Pure-JVM Active-Navigation regime-unstick predicate delegating to
     * [SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick] with `isActiveNavigation = true`
     * (no `!activeNavSnapshot.isActive` gate) so `>= 15 mph` posted speed-limit jumps, `>= 45.0°`
     * vehicle heading turns, and `<= 45.0 mph` highway-to-surface exits immediately clear stale
     * road holds during Active Navigation.
     */
    internal fun shouldTriggerActiveNavRegimeUnstick(
        previousLimitMph: Int?,
        candidateLimitMph: Int?,
        vehicleHeadingDeg: Double? = null,
        committedRoadHeadingDeg: Double? = null,
        previousRoadName: String? = null,
        candidateRoadName: String? = null,
        currentSpeedMph: Double = 0.0,
        hasLockedStreet: Boolean = false
    ): Boolean = SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
        isActiveNavigation = true,
        hasLockedStreet = hasLockedStreet,
        previousLimitMph = previousLimitMph,
        candidateLimitMph = candidateLimitMph,
        vehicleHeadingDeg = vehicleHeadingDeg,
        committedRoadHeadingDeg = committedRoadHeadingDeg,
        previousRoadName = previousRoadName,
        candidateRoadName = candidateRoadName,
        currentSpeedMph = currentSpeedMph
    )

    /**
     * Checks whether [location] currently projects within the active route corridor width
     * (`<= 35.0 m`) with finite vehicle heading aligned within `< 45.0°` of the active route leg.
     */
    internal fun isLocationOnActiveRouteCorridor(location: Location?): Boolean {
        val plan = activePlan ?: RadarAppState.activeRoutePlan.value
            ?: return RadarAppState.activeNavigationState.value.isActive
        if (plan.points.size < 2) {
            return RadarAppState.activeNavigationState.value.isActive
        }
        if (location == null || !location.latitude.isFinite() || !location.longitude.isFinite()) {
            return false
        }
        val carPt = LatLngPoint(location.latitude, location.longitude)
        val bearingDeg = location.takeIf { it.hasBearing() && it.bearing.isFinite() }?.bearing?.toDouble()
        val projection = TomTomRoadSnapper.projectWithOverpassGuard(
            point = carPt,
            route = plan.points,
            headingDeg = bearingDeg,
            motorwayPointRanges = plan.motorwayPointRanges,
            currentRoadTier = stepWatchdog.currentRoadTier(),
            traversedRampLink = stepWatchdog.hasTraversedRampLink(),
            elevationDeltaMeters = stepWatchdog.elevationDeltaFromBaselineMeters(),
            minSegmentIndex = (lastMatchedRoutePointIndex - 6).coerceAtLeast(0)
        )
        val crossTrack = projection?.lateralMeters ?: computeDistanceToPolylineMeters(carPt, plan.points)
        if (!crossTrack.isFinite() || crossTrack > TbtStepWatchdog.OFF_ROUTE_HYSTERESIS_CROSS_TRACK_METERS) {
            return false
        }
        val segBearing = projection?.segmentBearingDeg?.takeIf { it.isFinite() }
        if (bearingDeg != null && segBearing != null) {
            if (AheadFilter.shortestCircularAngleDiffDeg(bearingDeg, segBearing) >=
                TbtStepWatchdog.OFF_ROUTE_HYSTERESIS_HEADING_DIVERGENCE_DEG
            ) {
                return false
            }
        }
        return true
    }

    /**
     * Resolves the road name of the newly entered route leg after passing maneuver vertex
     * `[activeStepIndex] - 1` (or an entered initial `DEPART` / `<= 0 m` `STRAIGHT` leg when
     * `activeStepIndex == 0` and `!clearedPassedFinalStep`), returning `null` when an entered
     * leg's step `roadName` is blank or when `steps[0]` is an upcoming un-entered maneuver ahead
     * (`routeOffsetMeters > 0` or non-`DEPART` turn/ramp/fork/merge/arrive), and reconciling
     * continuation-maneuver trailing cardinals against [outgoingBearingDeg].
     */
    internal fun resolveEnteredRouteLegRoadName(
        steps: List<OpenRouteStep>,
        activeStepIndex: Int,
        outgoingBearingDeg: Double? = null,
        clearedPassedFinalStep: Boolean = false
    ): String? {
        if (steps.isEmpty() || activeStepIndex < 0) return null
        fun sanitizeStepRoad(step: OpenRouteStep?): String? {
            if (step == null) return null
            val raw = step.roadName.trim()
            if (raw.isEmpty() ||
                AddressDisplayFormatter.isUncommittedPlaceholderStreet(raw) ||
                raw.equals("Destination", ignoreCase = true)
            ) {
                return null
            }
            return AddressDisplayFormatter.reconcileContinuationStepRoadCardinal(
                stepRoadRaw = raw,
                maneuverDirection = step.maneuverDirection,
                outgoingBearingDeg = outgoingBearingDeg
            ).trim().takeIf { it.isNotEmpty() }
        }

        if (clearedPassedFinalStep) {
            val currentNonArrive = steps.getOrNull(activeStepIndex)
                ?.takeIf { it.maneuverDirection != ManeuverDirection.ARRIVE }
                ?.let(::sanitizeStepRoad)
            if (currentNonArrive != null) return currentNonArrive
            if (activeStepIndex > 0) {
                val passedVertexRoad = sanitizeStepRoad(steps.getOrNull(activeStepIndex - 1))
                if (passedVertexRoad != null) return passedVertexRoad
            }
            return sanitizeStepRoad(steps.getOrNull(activeStepIndex))
        }
        if (activeStepIndex > 0) {
            return sanitizeStepRoad(steps.getOrNull(activeStepIndex - 1))
        }
        val firstStep = steps.getOrNull(0) ?: return null
        val isEnteredInitialLeg = firstStep.maneuverDirection == ManeuverDirection.DEPART ||
            (firstStep.routeOffsetMeters <= 0 && firstStep.maneuverDirection == ManeuverDirection.STRAIGHT)
        return if (isEnteredInitialLeg) sanitizeStepRoad(firstStep) else null
    }

    /**
     * Pure-JVM road-name precedence resolver for `ActiveNavigationState.currentRoad`:
     * - When `([onActiveRouteCorridor] && ![hasLockedOrArrivalHold])`, [passedManeuverVertex], or
     *   [regimeUnstickTriggered] is `true`, promotes the entered route leg road name
     *   ([enteredLegRoadName] alone, never falling back to the upcoming turn road
     *   [activeStepRoadName] to overwrite a non-null [currentRoadName]) whenever [currentRoadName]
     *   is null/placeholder or still holds a distinct pre-maneuver street, while preserving
     *   same-road house-number / cardinal enrichment.
     * - When [isHighway] is `true` (including whenever `carPointIndex in plan.motorwayPointRanges`),
     *   never allows a non-highway [currentRoadName] (such as an underpass or frontage road) to
     *   overwrite a non-blank motorway step/leg road name.
     * - Otherwise preserves `currentRoadName ?: enteredLegRoadName ?: activeStepRoadName`
     *   (including `<= 20 m` `routeStartLegStreet` priority and last-resort fallback when
     *   [currentRoadName] is null).
     */
    internal fun resolveCurrentRoadForNavState(
        currentRoadName: String?,
        activeStepRoadName: String?,
        isHighway: Boolean,
        passedManeuverVertex: Boolean = false,
        enteredLegRoadName: String? = null,
        regimeUnstickTriggered: Boolean = false,
        onActiveRouteCorridor: Boolean = false,
        hasLockedOrArrivalHold: Boolean = false
    ): String? {
        val cleanCurrent = currentRoadName?.trim()?.takeIf {
            it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
        }
        val cleanStep = activeStepRoadName?.trim()?.takeIf {
            it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
        }
        val cleanEnteredLeg = enteredLegRoadName?.trim()?.takeIf {
            it.isNotEmpty() && !AddressDisplayFormatter.isUncommittedPlaceholderStreet(it)
        }

        if ((onActiveRouteCorridor && !hasLockedOrArrivalHold) ||
            passedManeuverVertex ||
            regimeUnstickTriggered
        ) {
            if (cleanEnteredLeg != null) {
                val currentMatchesPromoted = cleanCurrent != null &&
                    AddressDisplayFormatter.doStreetNamesMatch(cleanCurrent, cleanEnteredLeg) &&
                    (!isHighway || looksLikeHighwayRoadName(cleanCurrent) || !looksLikeHighwayRoadName(cleanEnteredLeg))
                return if (currentMatchesPromoted) cleanCurrent else cleanEnteredLeg
            }
        }

        if (isHighway) {
            val highwayFallback = cleanEnteredLeg?.takeIf { looksLikeHighwayRoadName(it) }
                ?: cleanStep
                ?: cleanEnteredLeg
            if (highwayFallback != null && (cleanCurrent == null || !looksLikeHighwayRoadName(cleanCurrent))) {
                return highwayFallback
            }
        }
        return cleanCurrent ?: cleanEnteredLeg ?: cleanStep
    }

    /**
     * Restricts speed-limit lookups to the currently snapped active route segment using road-class
     * continuity, a `±30°` bearing tolerance, and lateral corridor distance (`<= 25m`), preventing
     * parallel limited-access highways (e.g., Henry Hudson Pkwy / NY-9A while driving north on
     * Columbus Ave) from hijacking `LIMIT` (`50`) on a `25 mph` urban surface street, while never
     * overwriting an existing posted highway speed limit (`>= 45 mph`) with [fallbackSurfaceLimitMph]
     * when the active segment or step is a highway.
     */
    internal fun resolveActiveRouteSegmentLockedSpeedLimitMph(
        candidateSpeedLimitMph: Int?,
        candidateRoadName: String?,
        activeStepRoadName: String?,
        activeSegmentIsHighway: Boolean,
        lateralDistanceMeters: Double,
        activeSegmentBearingDeg: Double?,
        candidateBearingDeg: Double?,
        fallbackSurfaceLimitMph: Int = 25,
        existingPostedSpeedLimitMph: Int? = null
    ): Int? {
        val activeStepLooksHighway = looksLikeHighwayRoadName(activeStepRoadName)
        val effectiveActiveIsHighway = activeSegmentIsHighway || activeStepLooksHighway
        val preservedHighwayLimit = existingPostedSpeedLimitMph
            ?.takeIf { it >= HIGHWAY_POSTED_SPEED_LIMIT_MIN_MPH }

        if (candidateSpeedLimitMph == null || candidateSpeedLimitMph <= 0) {
            if (effectiveActiveIsHighway) {
                return preservedHighwayLimit ?: candidateSpeedLimitMph
            }
            return if (!activeStepRoadName.isNullOrBlank()) {
                fallbackSurfaceLimitMph
            } else {
                candidateSpeedLimitMph
            }
        }
        val candidateLooksHighway = looksLikeHighwayRoadName(candidateRoadName) ||
            candidateSpeedLimitMph >= HIGHWAY_POSTED_SPEED_LIMIT_MIN_MPH

        val isLockedToActiveSegment = TbtStepWatchdog.isCandidateLockedToActiveRouteSegment(
            lateralDistanceMeters = lateralDistanceMeters,
            vehicleOrCandidateBearingDeg = candidateBearingDeg,
            activeSegmentBearingDeg = activeSegmentBearingDeg,
            activeSegmentIsHighway = effectiveActiveIsHighway,
            candidateIsHighway = candidateLooksHighway
        )
        return if (isLockedToActiveSegment) {
            if (effectiveActiveIsHighway &&
                preservedHighwayLimit != null &&
                candidateSpeedLimitMph < HIGHWAY_POSTED_SPEED_LIMIT_MIN_MPH
            ) {
                preservedHighwayLimit
            } else {
                candidateSpeedLimitMph
            }
        } else if (!effectiveActiveIsHighway) {
            fallbackSurfaceLimitMph
        } else {
            preservedHighwayLimit ?: candidateSpeedLimitMph
        }
    }

    private fun findNearestPointIndex(targetPt: LatLngPoint, points: List<LatLngPoint>): Int {
        if (points.isEmpty()) return -1
        var nearestIdx = -1
        var bestDist = Double.MAX_VALUE
        for (i in points.indices) {
            val pt = points.getOrNull(i) ?: continue
            val d = AheadFilter.haversineMeters(pt, targetPt)
            if (d < bestDist) {
                bestDist = d
                nearestIdx = i
            }
        }
        return nearestIdx
    }

    internal fun laneGuidanceThresholdMeters(isHighway: Boolean): Int {
        return if (isHighway) HIGHWAY_LANE_GUIDANCE_MAX_METERS else SURFACE_LANE_GUIDANCE_MAX_METERS
    }

    internal fun resolveLaneGuidanceForStep(
        plan: OpenRoutePlan,
        step: OpenRouteStep,
        distanceToStepMeters: Int,
        isHighway: Boolean = step.isHighwayApproach || !step.exitNumber.isNullOrBlank()
    ): List<LaneGuidanceOption> {
        if (plan.laneSections.isEmpty() || plan.points.isEmpty()) return emptyList()
        val maxThresholdMeters = laneGuidanceThresholdMeters(isHighway)
        if (distanceToStepMeters !in 0..maxThresholdMeters) return emptyList()

        val targetPt = LatLngPoint(step.maneuverLat, step.maneuverLng)
        val nearestPointIdx = findNearestPointIndex(targetPt, plan.points)
        if (nearestPointIdx < 0) return emptyList()
        val matched = plan.laneSections.firstOrNull { sec ->
            nearestPointIdx in (sec.startPointIndex - 4)..(sec.endPointIndex + 4)
        } ?: plan.laneSections.minByOrNull { sec ->
            val endPt = plan.points.getOrNull(sec.endPointIndex.coerceIn(0, plan.points.lastIndex))
                ?: return@minByOrNull Double.MAX_VALUE
            AheadFilter.haversineMeters(endPt, targetPt)
        }?.takeIf { sec ->
            val endPt = plan.points.getOrNull(sec.endPointIndex.coerceIn(0, plan.points.lastIndex))
                ?: return@takeIf false
            AheadFilter.haversineMeters(endPt, targetPt) <= 250.0
        }
        return matched?.lanes.orEmpty()
    }

    internal fun shouldSkipIntermediateStep(
        dStep: Double,
        dNext: Double,
        stepToNext: Double,
        projectedProgressMeters: Double? = null,
        stepTargetOffsetMeters: Double? = null
    ): Boolean {
        // Morning Drive #3: never skip an upcoming maneuver while still clearly approaching its
        // polyline anchor along the active route (prevents premature drops at split junctions).
        if (projectedProgressMeters != null &&
            stepTargetOffsetMeters != null &&
            projectedProgressMeters.isFinite() &&
            stepTargetOffsetMeters.isFinite() &&
            projectedProgressMeters < stepTargetOffsetMeters - 5.0
        ) {
            return false
        }
        if (stepToNext <= 50.0) return false
        if (dNext + 35.0 >= stepToNext) return false
        return dNext <= 90.0 || dNext < dStep * 0.65
    }

    internal fun computeDistanceToPolylineMeters(
        point: LatLngPoint,
        polyline: List<LatLngPoint>
    ): Double {
        if (polyline.isEmpty()) return Double.MAX_VALUE
        if (polyline.size == 1) {
            val onlyPt = polyline.firstOrNull() ?: return Double.MAX_VALUE
            return AheadFilter.haversineMeters(point, onlyPt)
        }

        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(Math.toRadians(point.lat))).coerceAtLeast(1.0)
        var minDistSq = Double.MAX_VALUE
        var minDist = Double.MAX_VALUE
        var latMarginDeg = Double.MAX_VALUE
        var lngMarginDeg = Double.MAX_VALUE

        for (i in 0 until polyline.lastIndex) {
            val a = polyline.getOrNull(i) ?: continue
            val b = polyline.getOrNull(i + 1) ?: continue

            if (minDist < Double.MAX_VALUE) {
                val segMinLat = min(a.lat, b.lat)
                val segMaxLat = max(a.lat, b.lat)
                if (point.lat < segMinLat - latMarginDeg || point.lat > segMaxLat + latMarginDeg) continue
                val segMinLng = min(a.lng, b.lng)
                val segMaxLng = max(a.lng, b.lng)
                if (point.lng < segMinLng - lngMarginDeg || point.lng > segMaxLng + lngMarginDeg) continue
            }

            val ax = (a.lng - point.lng) * metersPerDegLng
            val ay = (a.lat - point.lat) * metersPerDegLat
            val bx = (b.lng - point.lng) * metersPerDegLng
            val by = (b.lat - point.lat) * metersPerDegLat

            val abx = bx - ax
            val aby = by - ay
            val abLenSq = abx * abx + aby * aby
            val distSq = if (abLenSq <= 1e-6) {
                ax * ax + ay * ay
            } else {
                val t = (-(ax * abx + ay * aby) / abLenSq).coerceIn(0.0, 1.0)
                val projX = ax + t * abx
                val projY = ay + t * aby
                projX * projX + projY * projY
            }
            if (distSq < minDistSq) {
                minDistSq = distSq
                minDist = kotlin.math.sqrt(distSq)
                latMarginDeg = (minDist / metersPerDegLat) + 1e-5
                lngMarginDeg = (minDist / metersPerDegLng) + 1e-5
                if (minDist < 0.5) return minDist
            }
        }
        return minDist
    }

    internal fun computeDetourBypassWaypoint(
        origin: LatLngPoint,
        destination: LatLngPoint,
        sideSign: Int = 1
    ): LatLngPoint {
        val totalMeters = AheadFilter.haversineMeters(origin, destination)
        val anchorLat = origin.lat + (destination.lat - origin.lat) * 0.35
        val anchorLng = origin.lng + (destination.lng - origin.lng) * 0.35

        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(Math.toRadians(anchorLat))).coerceAtLeast(1.0)
        val dx = (destination.lng - origin.lng) * metersPerDegLng
        val dy = (destination.lat - origin.lat) * metersPerDegLat
        val bearingRad = atan2(dx, dy)
        val perpBearing = bearingRad + (if (sideSign >= 0) Math.PI / 2.0 else -Math.PI / 2.0)

        val offsetMeters = (totalMeters * 0.14).coerceIn(600.0, 1_800.0)
        val offsetLat = (cos(perpBearing) * offsetMeters) / metersPerDegLat
        val offsetLng = (sin(perpBearing) * offsetMeters) / metersPerDegLng

        return LatLngPoint(anchorLat + offsetLat, anchorLng + offsetLng)
    }

    private fun buildDirectCorridorPreview(
        origin: LatLngPoint,
        destination: RouteDestination
    ): OpenRoutePlan {
        val destPt = LatLngPoint(destination.lat, destination.lng)
        val distMeters = AheadFilter.haversineMeters(origin, destPt).roundToInt().coerceAtLeast(100)
        val durationSec = (distMeters / DEFAULT_SIM_SPEED_MPS).roundToInt().coerceAtLeast(15)
        val points = List(12) { i ->
            val t = i / 11.0
            LatLngPoint(
                origin.lat + (destPt.lat - origin.lat) * t,
                origin.lng + (destPt.lng - origin.lng) * t
            )
        }
        return OpenRoutePlan(
            destination = destination,
            points = points,
            steps = listOf(
                OpenRouteStep(
                    instruction = "Proceed toward ${destination.name}",
                    roadName = destination.address,
                    maneuverLat = destination.lat,
                    maneuverLng = destination.lng,
                    distanceMeters = distMeters,
                    durationSeconds = durationSec,
                    maneuverDirection = ManeuverDirection.STRAIGHT
                )
            ),
            totalDistanceMeters = distMeters,
            totalDurationSeconds = durationSec,
            routeSummary = MapProviderRegistry.activeRoutingProviderLabel(),
            routingProvider = MapProviderRegistry.activeRoutingProviderLabel()
        )
    }

    private fun downsamplePoints(points: List<LatLngPoint>, maxPoints: Int): List<LatLngPoint> {
        if (points.size <= maxPoints || points.isEmpty()) return points
        val fallbackPt = points.lastOrNull() ?: return emptyList()
        val step = (points.size - 1).toDouble() / (maxPoints - 1).toDouble()
        return List(maxPoints) { idx ->
            val targetIdx = (idx * step).roundToInt().coerceIn(0, points.lastIndex)
            points.getOrNull(targetIdx) ?: fallbackPt
        }
    }
}
