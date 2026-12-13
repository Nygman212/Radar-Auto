package com.example.service

import android.location.Location
import com.example.sabre.AheadFilter
import com.example.state.DeadReckoningState
import com.example.state.LatLngPoint
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Sensor-Gated Tunnel & Garage Dead Reckoning engine preventing overpass ghosting and red-light
 * drift while preserving smooth tunnel/garage extrapolation (capped at 120s / 1.5 miles) and
 * ~400ms GNSS recovery reconciliation:
 *
 * 1. **4-Second Hold Grace Period**: On initial GPS signal loss (`accuracy > 35m` or stale fix
 *    `> 1500ms`), freezes the vehicle marker at its last valid road-snapped coordinate for 4.0s
 *    before allowing any position extrapolation.
 * 2. **IMU Stop & Turn Gating**: Uses linear accelerometer stop/braking variance detection
 *    (velocity -> 0 immediately if `< 2 mph`) and gyroscope `z`-axis yaw-rate integration to
 *    update predicted heading during turns made under overpasses.
 * 3. **Tunnel / Garage Eligibility**: Only activates sustained extrapolation after the 4-second
 *    hold when IMU sensors confirm active vehicle movement, or when the current TomTom road
 *    segment is flagged as a tunnel or within 150m of a destination parking garage.
 * 4. **Ephemeral Projected Preview Path**: Maintains an in-memory projected path strictly for
 *    dashed HUD preview rendering during active dead-reckoning, clearing it immediately on GNSS
 *    recovery without ever persisting unverified dead-reckoning coordinates to the 7-day store.
 */
class TunnelDeadReckoningEngine(
    private val imuTracker: ImuMotionTracker = ImuMotionTracker()
) {

    data class TickResult(
        val location: Location,
        val state: DeadReckoningState
    )

    data class DeadReckoningContext(
        val isInTomTomTunnel: Boolean = false,
        val isNearDestinationParkingGarage: Boolean = false,
        val isGarageMuteActive: Boolean = false
    )

    private data class RouteCursor(
        val segmentIndex: Int,
        val offsetInSegmentMeters: Double
    )

    private var lastLiveLocation: Location? = null
    private var lastLiveGnssMs: Long = 0L
    private var lastSteadySpeedMps: Double = 0.0
    private var lastKnownBearingDeg: Double = 0.0
    private var lastDegradedFixAccuracyMeters: Float? = null

    private var degradedLossStartedMs: Long? = null
    private var holdAnchorLat: Double? = null
    private var holdAnchorLng: Double? = null
    private var holdAnchorRouteSnapped: Boolean = false

    private var carHardwareSpeedMps: Double? = null
    private var carHardwareSpeedUpdatedMs: Long = 0L

    private var drActive: Boolean = false
    private var drStartedMs: Long = 0L
    private var drLastTickMs: Long = 0L
    private var drImputedMeters: Double = 0.0
    private var drCurrentLat: Double = 0.0
    private var drCurrentLng: Double = 0.0
    private var drCurrentBearingDeg: Double = 0.0
    private var drAccumulatedYawDeltaDeg: Double = 0.0
    private var drRouteCursor: RouteCursor? = null
    private var drCapped: Boolean = false
    private var lastIsImuStopped: Boolean = false
    private var lastSpeedSource: String = "GNSS"
    private val ephemeralPreviewPath = mutableListOf<LatLngPoint>()

    // Smooth ~400ms GNSS recovery reconciliation state
    private var reconcileStartMs: Long = 0L
    private var reconcileFromLat: Double = 0.0
    private var reconcileFromLng: Double = 0.0
    private var reconcileFromBearingDeg: Double = 0.0
    private var reconcileToLocation: Location? = null

    /**
     * Returns a snapshot of the ephemeral in-memory projected dead-reckoning path.
     * Empty when live GNSS is active.
     */
    @Synchronized
    fun currentPreviewPath(): List<LatLngPoint> = ephemeralPreviewPath.toList()

    @Synchronized
    fun onCarHardwareSpeed(speedMps: Double?, nowMs: Long = System.currentTimeMillis()) {
        if (speedMps != null && speedMps.isFinite() && speedMps >= 0.0) {
            carHardwareSpeedMps = speedMps
            carHardwareSpeedUpdatedMs = nowMs
        }
    }

    @Synchronized
    fun onLinearAccelerationSample(
        ax: Double,
        ay: Double,
        az: Double,
        nowMs: Long = System.currentTimeMillis()
    ) {
        imuTracker.onLinearAccelerationSample(ax, ay, az, nowMs)
    }

    @Synchronized
    fun onGyroscopeSample(
        wxRadPerSec: Double,
        wyRadPerSec: Double,
        wzRadPerSec: Double,
        nowMs: Long = System.currentTimeMillis()
    ) {
        imuTracker.onGyroscopeSample(wxRadPerSec, wyRadPerSec, wzRadPerSec, nowMs)
    }

    /**
     * Returns true when an incoming GNSS fix has degraded accuracy (`> 35m`) and a valid, fresh
     * `<= 35m` prior anchor already exists, signaling the caller to hold briefly instead of jumping.
     *
     * Pocket GNSS continuity (`36m..85m`, [POCKET_GNSS_MAX_ACCURACY_METERS]):
     * - When no fresher `<= 35m` fix is available (anchor older than [STALE_FIX_TRIGGER_MS]),
     *   or when the vehicle has fresh movement, or when recovering from a previous degraded/cold-start
     *   fix, allows `36m..85m` fixes through so live HUD and navigation continuity are never starved
     *   (while persistent breadcrumbs remain strictly gated to `<= 35m`).
     * - Severe fixes (`> 85m`) remain blocked when a valid prior anchor exists.
     */
    @Synchronized
    fun isDegradedAccuracyFix(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val prev = lastLiveLocation ?: return false
        if (!location.hasAccuracy() || location.accuracy <= MAX_VALID_ACCURACY_METERS) {
            return false
        }

        val isPocketGnssBand = location.accuracy.isFinite() &&
            location.accuracy > MAX_VALID_ACCURACY_METERS &&
            location.accuracy <= POCKET_GNSS_MAX_ACCURACY_METERS

        // If the previous accepted anchor was itself > 35m, never lock out pocket/fresher/moving fixes
        val prevWasDegraded = prev.hasAccuracy() && prev.accuracy > MAX_VALID_ACCURACY_METERS
        val anchorAgeMs = (nowMs - lastLiveGnssMs).coerceAtLeast(0L)
        val incomingSpeedMps = if (location.hasSpeed() && location.speed.isFinite()) {
            location.speed.toDouble()
        } else {
            0.0
        }
        val freshCarHardwareMovement = carHardwareSpeedMps != null &&
            (nowMs - carHardwareSpeedUpdatedMs) <= CAR_SPEED_STALE_MS &&
            carHardwareSpeedMps!! >= STOP_SPEED_MPS
        val movedMeters = AheadFilter.haversineMeters(
            LatLngPoint(prev.latitude, prev.longitude),
            LatLngPoint(location.latitude, location.longitude)
        )
        val hasFreshMovement = incomingSpeedMps >= STOP_SPEED_MPS ||
            freshCarHardwareMovement ||
            movedMeters >= GARAGE_ESCAPE_DISPLACEMENT_METERS
        val prevAccuracyRef = lastDegradedFixAccuracyMeters
            ?: prev.takeIf { it.hasAccuracy() }?.accuracy
        val strictlyBetterAccuracy = prevAccuracyRef != null &&
            prevAccuracyRef > MAX_VALID_ACCURACY_METERS &&
            location.accuracy < (prevAccuracyRef - 1.0f)

        // Allow 36m..85m pocket GNSS continuity whenever no fresher <= 35m fix is available
        // or the vehicle is actively moving, preventing HUD/nav starvation.
        if (isPocketGnssBand && (prevWasDegraded || anchorAgeMs > STALE_FIX_TRIGGER_MS || hasFreshMovement || strictlyBetterAccuracy)) {
            return false
        }

        if (prevWasDegraded) {
            return !(strictlyBetterAccuracy || anchorAgeMs > STALE_FIX_TRIGGER_MS || hasFreshMovement)
        }

        // Escape stale parked/garage hold when exiting a garage with movement or strictly improving accuracy
        val wasParkedOrLowSpeed = !drActive && lastSteadySpeedMps < STOP_SPEED_MPS
        val isStaleStationaryAnchor = wasParkedOrLowSpeed && anchorAgeMs >= GARAGE_ANCHOR_STALE_MS
        if (isStaleStationaryAnchor && (hasFreshMovement || strictlyBetterAccuracy)) {
            return false
        }

        return true
    }

    @Synchronized
    fun onLiveGnssFix(location: Location, nowMs: Long = System.currentTimeMillis()): DeadReckoningState {
        val isIncomingAboveAccuracyThreshold = location.hasAccuracy() &&
            location.accuracy > MAX_VALID_ACCURACY_METERS
        val isPocketGnssContinuityFix = isIncomingAboveAccuracyThreshold &&
            location.accuracy.isFinite() &&
            location.accuracy <= POCKET_GNSS_MAX_ACCURACY_METERS

        // Degraded fix (accuracy > 35m) triggers hold only when a fresher <= 35m anchor is active
        // or accuracy exceeds the 85m pocket GNSS continuity ceiling.
        if (isDegradedAccuracyFix(location, nowMs)) {
            lastDegradedFixAccuracyMeters = location.accuracy
            if (degradedLossStartedMs == null) {
                degradedLossStartedMs = nowMs
                val seedSpeed = resolveBaseSpeed(nowMs).first
                imuTracker.onDropoutStateChanged(inDropout = true, seedSpeedMps = seedSpeed, nowMs = nowMs)
            }
            return currentStateSnapshot(nowMs)
        }

        val copy = Location(location)
        val wasDrActive = drActive
        val hadExtrapolatedDisplacement = wasDrActive && drImputedMeters > 0.5
        val prevLive = lastLiveLocation

        // Pocket GNSS continuity (36m..85m) or cold-start/garage-exit noisy fix: let it pass through
        // to keep live HUD/nav moving without stalling in dead-reckoning hold.
        if (isIncomingAboveAccuracyThreshold) {
            lastDegradedFixAccuracyMeters = copy.accuracy
            if (copy.hasBearing()) {
                lastKnownBearingDeg = normalizeBearing(copy.bearing.toDouble())
            } else if (prevLive != null) {
                val moved = AheadFilter.haversineMeters(
                    LatLngPoint(prevLive.latitude, prevLive.longitude),
                    LatLngPoint(copy.latitude, copy.longitude)
                )
                if (moved >= 3.0) {
                    lastKnownBearingDeg = AheadFilter.bearingDegrees(
                        LatLngPoint(prevLive.latitude, prevLive.longitude),
                        LatLngPoint(copy.latitude, copy.longitude)
                    )
                }
            }
            if (copy.hasSpeed() && copy.speed.isFinite() && copy.speed >= 0f) {
                if (copy.speed >= MIN_STEADY_SPEED_MPS) {
                    lastSteadySpeedMps = copy.speed.toDouble()
                } else if (copy.speed < 0.2f) {
                    lastSteadySpeedMps = 0.0
                }
            }
            if (isPocketGnssContinuityFix) {
                // Keep pocket GNSS continuity alive so tick() does not re-enter stale DR while moving
                lastLiveLocation = copy
                lastLiveGnssMs = nowMs
                degradedLossStartedMs = null
                drActive = false
                drStartedMs = 0L
                drLastTickMs = 0L
                drImputedMeters = 0.0
                drCapped = false
                drRouteCursor = null
                holdAnchorLat = null
                holdAnchorLng = null
                holdAnchorRouteSnapped = false
                reconcileToLocation = null
                ephemeralPreviewPath.clear()
                lastIsImuStopped = false
                lastSpeedSource = "GNSS"
                imuTracker.onDropoutStateChanged(inDropout = false, seedSpeedMps = lastSteadySpeedMps, nowMs = nowMs)
            } else if (prevLive != null && !drActive) {
                // Release any stale stationary garage hold so the dead-reckoning loop doesn't
                // snap the marker back to the old parked garage coordinate while exiting.
                lastLiveLocation = null
                lastLiveGnssMs = 0L
                degradedLossStartedMs = null
                holdAnchorLat = null
                holdAnchorLng = null
                holdAnchorRouteSnapped = false
                lastIsImuStopped = false
                lastSpeedSource = "GNSS"
            }
            return currentStateSnapshot(nowMs)
        }

        if (copy.hasBearing()) {
            lastKnownBearingDeg = normalizeBearing(copy.bearing.toDouble())
        } else if (prevLive != null) {
            val moved = AheadFilter.haversineMeters(
                LatLngPoint(prevLive.latitude, prevLive.longitude),
                LatLngPoint(copy.latitude, copy.longitude)
            )
            if (moved >= 3.0) {
                lastKnownBearingDeg = AheadFilter.bearingDegrees(
                    LatLngPoint(prevLive.latitude, prevLive.longitude),
                    LatLngPoint(copy.latitude, copy.longitude)
                )
            }
        }

        if (copy.hasSpeed() && copy.speed.isFinite() && copy.speed >= 0f) {
            if (copy.speed >= MIN_STEADY_SPEED_MPS) {
                lastSteadySpeedMps = copy.speed.toDouble()
            } else if (copy.speed < 0.2f) {
                lastSteadySpeedMps = 0.0
            }
        }

        lastLiveLocation = copy
        lastLiveGnssMs = nowMs
        lastDegradedFixAccuracyMeters = null
        degradedLossStartedMs = null
        holdAnchorLat = null
        holdAnchorLng = null
        holdAnchorRouteSnapped = false
        drAccumulatedYawDeltaDeg = 0.0
        lastIsImuStopped = false
        lastSpeedSource = "GNSS"
        if (ephemeralPreviewPath.isNotEmpty()) {
            ephemeralPreviewPath.clear()
            RadarAppState.updateDeadReckoningPreviewPath(emptyList())
        }
        imuTracker.onDropoutStateChanged(inDropout = false, seedSpeedMps = lastSteadySpeedMps, nowMs = nowMs)

        if (wasDrActive) {
            drActive = false
            drCapped = false
            drRouteCursor = null
            if (hadExtrapolatedDisplacement) {
                reconcileStartMs = nowMs
                reconcileFromLat = drCurrentLat
                reconcileFromLng = drCurrentLng
                reconcileFromBearingDeg = drCurrentBearingDeg
                reconcileToLocation = Location(copy)
                return DeadReckoningState(
                    isActive = false,
                    isReconciling = true,
                    isRouteSnapped = false,
                    elapsedMs = 0L,
                    imputedDistanceMeters = 0.0,
                    speedMps = if (copy.hasSpeed()) copy.speed.toDouble() else lastSteadySpeedMps,
                    speedSource = "GNSS Recovery",
                    isCapped = false
                )
            }
            return currentStateSnapshot(nowMs)
        }

        // If already reconciling, update the live target so the blend ends at the freshest fix
        if (reconcileToLocation != null) {
            reconcileToLocation = Location(copy)
        }
        return currentStateSnapshot(nowMs)
    }

    /**
     * Returns an interpolated location during the ~400ms GNSS recovery blend, or null when not reconciling.
     */
    @Synchronized
    fun sampleReconciliation(nowMs: Long = System.currentTimeMillis()): TickResult? {
        val target = reconcileToLocation ?: return null
        val elapsed = (nowMs - reconcileStartMs).coerceAtLeast(0L)
        val rawT = (elapsed.toDouble() / RECONCILIATION_DURATION_MS.toDouble()).coerceIn(0.0, 1.0)
        // Smoothstep ease-out curve for glitch-free puck gliding
        val easedT = rawT * (2.0 - rawT)

        val lat = reconcileFromLat + (target.latitude - reconcileFromLat) * easedT
        val lng = reconcileFromLng + (target.longitude - reconcileFromLng) * easedT
        val targetBearing = if (target.hasBearing()) target.bearing.toDouble() else lastKnownBearingDeg
        val blendedBearing = interpolateBearing(reconcileFromBearingDeg, targetBearing, easedT)

        val blended = Location(target).apply {
            latitude = lat
            longitude = lng
            bearing = blendedBearing.toFloat()
            time = nowMs
        }

        val finished = rawT >= 1.0
        if (finished) {
            reconcileToLocation = null
        }
        return TickResult(
            location = blended,
            state = DeadReckoningState(
                isActive = false,
                isReconciling = !finished,
                isRouteSnapped = false,
                elapsedMs = 0L,
                imputedDistanceMeters = 0.0,
                speedMps = if (target.hasSpeed()) target.speed.toDouble() else lastSteadySpeedMps,
                speedSource = if (finished) "GNSS" else "GNSS Recovery",
                isCapped = false
            )
        )
    }

    @Synchronized
    fun isReconciling(): Boolean = reconcileToLocation != null

    /**
     * Returns true when GNSS is currently degraded, stale, dead-reckoning, or reconciling so
     * [RadarForegroundService] can register hardware IMU listeners only when needed.
     */
    @Synchronized
    fun isPotentiallyInDropout(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (degradedLossStartedMs != null || drActive || reconcileToLocation != null) return true
        val lastLive = lastLiveLocation ?: return false
        val gnssGapMs = (nowMs - lastLiveGnssMs).coerceAtLeast(0L)
        return gnssGapMs > STALE_FIX_TRIGGER_MS ||
            (lastLive.hasAccuracy() && lastLive.accuracy > MAX_VALID_ACCURACY_METERS)
    }

    /**
     * Evaluates GPS dropout status at ~1 Hz, enforcing:
     * - 4.0-second freeze at the last valid road-snapped coordinate on initial signal loss
     * - IMU linear-acceleration stop gating (velocity -> 0 if speed < 2 mph)
     * - Gyroscope `z`-axis yaw integration for turns under overpasses
     * - Tunnel / 150m destination parking-garage / active-IMU-motion eligibility before extrapolating
     */
    @Synchronized
    fun tick(
        nowMs: Long = System.currentTimeMillis(),
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        context: DeadReckoningContext = DeadReckoningContext()
    ): TickResult? {
        val lastLive = lastLiveLocation ?: return null
        val gnssGapMs = (nowMs - lastLiveGnssMs).coerceAtLeast(0L)
        val hasDegradedLoss = degradedLossStartedMs != null
        val isStaleLoss = gnssGapMs > STALE_FIX_TRIGGER_MS

        if (!hasDegradedLoss && !isStaleLoss) {
            return null
        }

        val lossStartedMs = degradedLossStartedMs ?: (lastLiveGnssMs + STALE_FIX_TRIGGER_MS)
        val lossElapsedMs = (nowMs - lossStartedMs).coerceAtLeast(0L)

        // Ensure IMU dropout tracking is seeded at loss onset
        val (baseSpeedMps, baseSpeedSource) = resolveBaseSpeed(nowMs)
        imuTracker.onDropoutStateChanged(inDropout = true, seedSpeedMps = baseSpeedMps, nowMs = nowMs)
        val imuSnapshot = imuTracker.sampleAndConsumeYaw(nowMs)

        // Compute / latch the last valid road-snapped anchor once per dropout (only snap if within 65m of route)
        if (holdAnchorLat == null || holdAnchorLng == null) {
            val lastLivePt = LatLngPoint(lastLive.latitude, lastLive.longitude)
            val snappedCandidate = if (activeRoutePoints.size >= 2) {
                val snapped = snapPointToRoute(lastLivePt, activeRoutePoints)
                val anchorPt = resolvePointAtCursor(activeRoutePoints, snapped)
                val lateralMeters = AheadFilter.haversineMeters(lastLivePt, anchorPt)
                if (lateralMeters <= MAX_ROUTE_SNAP_ANCHOR_METERS) snapped to anchorPt else null
            } else {
                null
            }
            if (snappedCandidate != null) {
                holdAnchorLat = snappedCandidate.second.lat
                holdAnchorLng = snappedCandidate.second.lng
                holdAnchorRouteSnapped = true
                drRouteCursor = snappedCandidate.first
            } else {
                holdAnchorLat = lastLive.latitude
                holdAnchorLng = lastLive.longitude
                holdAnchorRouteSnapped = false
                drRouteCursor = null
            }
            drCurrentLat = holdAnchorLat!!
            drCurrentLng = holdAnchorLng!!
            drCurrentBearingDeg = lastKnownBearingDeg
            drAccumulatedYawDeltaDeg = 0.0
            ephemeralPreviewPath.clear()
            ephemeralPreviewPath.add(LatLngPoint(drCurrentLat, drCurrentLng))
        }

        // Apply gyroscope z-axis yaw-rate integration during turns under overpasses
        val stepYawAbsDeg = abs(imuSnapshot.pendingYawDeltaDeg)
        if (stepYawAbsDeg > 0.01) {
            drCurrentBearingDeg = normalizeBearing(drCurrentBearingDeg + imuSnapshot.pendingYawDeltaDeg)
            drAccumulatedYawDeltaDeg += stepYawAbsDeg
        }

        val imuAdjustedSpeed = when {
            imuSnapshot.isBrakingOrStopped -> 0.0
            imuSnapshot.estimatedSpeedMps != null && baseSpeedSource != "CarHardware" ->
                minOf(baseSpeedMps, imuSnapshot.estimatedSpeedMps)
            else -> baseSpeedMps
        }
        val effectiveSpeedMps = if (imuAdjustedSpeed < STOP_SPEED_MPS) 0.0 else imuAdjustedSpeed

        // 0. Immediate Freeze (0s dead reckoning) when GARAGE MUTE ON (saved garage / dead zone)
        //    is active, near a destination parking garage, OR speed drops below 15 mph during a GPS dropout.
        val gpsLossMute = RadarAppState.gpsLossMuteState.value
        val garageMuteActive = context.isGarageMuteActive ||
            gpsLossMute.isMutedForGpsLoss ||
            gpsLossMute.matchedZoneId != null ||
            context.isNearDestinationParkingGarage
        val isBelowMinDrSpeed = effectiveSpeedMps < MIN_DEAD_RECKONING_SPEED_MPS

        if (garageMuteActive || isBelowMinDrSpeed) {
            drActive = false
            drCapped = false
            drLastTickMs = nowMs
            val freezeSource = when {
                garageMuteActive -> "Garage Hold"
                imuSnapshot.isBrakingOrStopped -> "IMU Stopped"
                else -> "Low-Speed Hold (<15 mph)"
            }
            lastIsImuStopped = true
            lastSpeedSource = freezeSource
            val frozenLoc = buildImputedLocation(
                lat = drCurrentLat,
                lng = drCurrentLng,
                bearingDeg = drCurrentBearingDeg,
                speedMps = 0.0,
                nowMs = nowMs
            )
            return TickResult(
                location = frozenLoc,
                state = DeadReckoningState(
                    isActive = false,
                    isReconciling = false,
                    isRouteSnapped = drRouteCursor != null || holdAnchorRouteSnapped,
                    elapsedMs = lossElapsedMs,
                    imputedDistanceMeters = drImputedMeters,
                    speedMps = 0.0,
                    speedSource = freezeSource,
                    isCapped = false,
                    isHoldingGracePeriod = lossElapsedMs < HOLD_GRACE_PERIOD_MS,
                    isImuStopped = true
                )
            )
        }

        // 1. Mandatory 4-Second Hold Grace Period: freeze vehicle marker at last valid road-snapped coordinate
        if (lossElapsedMs < HOLD_GRACE_PERIOD_MS) {
            lastIsImuStopped = imuSnapshot.isBrakingOrStopped
            lastSpeedSource = "GPS Hold"
            val frozenLoc = buildImputedLocation(
                lat = drCurrentLat,
                lng = drCurrentLng,
                bearingDeg = drCurrentBearingDeg,
                speedMps = 0.0,
                nowMs = nowMs
            )
            return TickResult(
                location = frozenLoc,
                state = DeadReckoningState(
                    isActive = false,
                    isReconciling = false,
                    isRouteSnapped = holdAnchorRouteSnapped,
                    elapsedMs = lossElapsedMs,
                    imputedDistanceMeters = 0.0,
                    speedMps = 0.0,
                    speedSource = "GPS Hold",
                    isCapped = false,
                    isHoldingGracePeriod = true,
                    isImuStopped = imuSnapshot.isBrakingOrStopped
                )
            )
        }

        // 2. IMU & Speed Stop Gating: immediately zero velocity if braking/stopped
        if (imuSnapshot.isBrakingOrStopped) {
            drLastTickMs = nowMs
            val stoppedSource = "IMU Stopped"
            lastIsImuStopped = true
            lastSpeedSource = stoppedSource
            val stoppedLoc = buildImputedLocation(
                lat = drCurrentLat,
                lng = drCurrentLng,
                bearingDeg = drCurrentBearingDeg,
                speedMps = 0.0,
                nowMs = nowMs
            )
            return TickResult(
                location = stoppedLoc,
                state = DeadReckoningState(
                    isActive = drActive,
                    isReconciling = false,
                    isRouteSnapped = drRouteCursor != null || holdAnchorRouteSnapped,
                    elapsedMs = if (drActive) (nowMs - drStartedMs).coerceAtLeast(0L) else lossElapsedMs,
                    imputedDistanceMeters = drImputedMeters,
                    speedMps = 0.0,
                    speedSource = stoppedSource,
                    isCapped = drCapped,
                    isHoldingGracePeriod = false,
                    isImuStopped = true
                )
            )
        }

        // 3. Tunnel / Active-IMU-Motion Eligibility Gate after 4-second grace window
        //    (destination parking garages are intentionally excluded so spiral ramps never extrapolate)
        val isEligibleToExtrapolate = imuSnapshot.isMotionConfirmed || context.isInTomTomTunnel

        if (!drActive && !isEligibleToExtrapolate) {
            val heldLoc = buildImputedLocation(
                lat = drCurrentLat,
                lng = drCurrentLng,
                bearingDeg = drCurrentBearingDeg,
                speedMps = 0.0,
                nowMs = nowMs
            )
            return TickResult(
                location = heldLoc,
                state = DeadReckoningState(
                    isActive = false,
                    isReconciling = false,
                    isRouteSnapped = holdAnchorRouteSnapped,
                    elapsedMs = lossElapsedMs,
                    imputedDistanceMeters = 0.0,
                    speedMps = 0.0,
                    speedSource = "Awaiting Motion",
                    isCapped = false,
                    isHoldingGracePeriod = true,
                    isImuStopped = false
                )
            )
        }

        if (!drActive) {
            drActive = true
            drStartedMs = nowMs
            // Start smooth forward extrapolation from the post-hold tick without teleporting 4s ahead
            drLastTickMs = (nowMs - TICK_INTERVAL_MS).coerceAtLeast(lossStartedMs + HOLD_GRACE_PERIOD_MS - TICK_INTERVAL_MS)
            drImputedMeters = 0.0
            drCapped = false
            if (ephemeralPreviewPath.isEmpty()) {
                ephemeralPreviewPath.add(LatLngPoint(drCurrentLat, drCurrentLng))
            }
            if (activeRoutePoints.size >= 2 && drRouteCursor == null) {
                val currentPt = LatLngPoint(drCurrentLat, drCurrentLng)
                val snapped = snapPointToRoute(currentPt, activeRoutePoints)
                val anchorPt = resolvePointAtCursor(activeRoutePoints, snapped)
                if (AheadFilter.haversineMeters(currentPt, anchorPt) <= MAX_ROUTE_SNAP_ANCHOR_METERS) {
                    drRouteCursor = snapped
                }
            }
        }
        lastIsImuStopped = false
        lastSpeedSource = baseSpeedSource

        val elapsedDrMs = (nowMs - drStartedMs).coerceAtLeast(0L)
        val deltaSec = ((nowMs - drLastTickMs).coerceIn(0L, 5_000L)) / 1000.0
        drLastTickMs = nowMs

        // Tiered Dead-Reckoning Duration Limits (after the 4-second hold-position grace window):
        // - TomTom-flagged tunnel segments: 120 seconds (or 1.5 miles)
        // - Highway-speed (> 35 mph, non-tunnel): 90 seconds
        // - Non-tunnel / urban / under-bridge (15–35 mph): 6 seconds (and halt immediately on gyro/yaw turning or hard braking)
        val maxAllowedDurationMs = when {
            context.isInTomTomTunnel -> MAX_DURATION_MS
            effectiveSpeedMps > HIGHWAY_DEAD_RECKONING_SPEED_MPS -> HIGHWAY_NON_TUNNEL_MAX_DURATION_MS
            else -> URBAN_UNDER_BRIDGE_MAX_DURATION_MS
        }
        val isUrbanNonTunnel = !context.isInTomTomTunnel && effectiveSpeedMps <= HIGHWAY_DEAD_RECKONING_SPEED_MPS
        val urbanTurnDetected = isUrbanNonTunnel && (
            stepYawAbsDeg >= URBAN_TURN_HALT_STEP_YAW_DEG ||
                drAccumulatedYawDeltaDeg >= URBAN_TURN_HALT_TOTAL_YAW_DEG
            )

        if (drCapped || urbanTurnDetected || elapsedDrMs > maxAllowedDurationMs || drImputedMeters >= MAX_DISTANCE_METERS) {
            drCapped = true
            val heldLocation = buildImputedLocation(
                lat = drCurrentLat,
                lng = drCurrentLng,
                bearingDeg = drCurrentBearingDeg,
                speedMps = 0.0,
                nowMs = nowMs
            )
            return TickResult(
                location = heldLocation,
                state = DeadReckoningState(
                    isActive = true,
                    isReconciling = false,
                    isRouteSnapped = drRouteCursor != null,
                    elapsedMs = elapsedDrMs.coerceAtMost(maxAllowedDurationMs),
                    imputedDistanceMeters = drImputedMeters.coerceAtMost(MAX_DISTANCE_METERS),
                    speedMps = 0.0,
                    speedSource = if (urbanTurnDetected) "Turn Halt" else baseSpeedSource,
                    isCapped = true,
                    isHoldingGracePeriod = false,
                    isImuStopped = urbanTurnDetected
                )
            )
        }

        val remainingMeters = (MAX_DISTANCE_METERS - drImputedMeters).coerceAtLeast(0.0)
        val requestedStepMeters = (effectiveSpeedMps * deltaSec).coerceAtLeast(0.0)
        val stepMeters = minOf(requestedStepMeters, remainingMeters)

        val isRouteSnapped = activeRoutePoints.size >= 2 && drRouteCursor != null
        if (isRouteSnapped) {
            val cursor = drRouteCursor!!
            val advanced = advanceAlongRoute(
                routePoints = activeRoutePoints,
                startCursor = cursor,
                distanceMeters = stepMeters,
                fallbackBearingDeg = drCurrentBearingDeg
            )
            drRouteCursor = advanced.cursor
            drCurrentLat = advanced.point.lat
            drCurrentLng = advanced.point.lng
            // Preserve live gyroscope yaw turn if the user is actively turning under an overpass
            if (abs(imuSnapshot.pendingYawDeltaDeg) < 2.0) {
                drCurrentBearingDeg = advanced.bearingDeg
            }
            drImputedMeters += advanced.distanceTraveledMeters
        } else {
            drRouteCursor = null
            if (stepMeters > 0.0) {
                val nextPt = projectForward(
                    lat = drCurrentLat,
                    lng = drCurrentLng,
                    bearingDeg = drCurrentBearingDeg,
                    distanceMeters = stepMeters
                )
                drCurrentLat = nextPt.lat
                drCurrentLng = nextPt.lng
                drImputedMeters += stepMeters
            }
        }

        val projectedPt = LatLngPoint(drCurrentLat, drCurrentLng)
        val lastPreviewPt = ephemeralPreviewPath.lastOrNull()
        if (lastPreviewPt == null || AheadFilter.haversineMeters(lastPreviewPt, projectedPt) >= 1.5) {
            ephemeralPreviewPath.add(projectedPt)
            RadarAppState.updateDeadReckoningPreviewPath(ephemeralPreviewPath.toList())
        }

        if (drImputedMeters >= MAX_DISTANCE_METERS || elapsedDrMs >= maxAllowedDurationMs) {
            drCapped = true
        }

        val imputed = buildImputedLocation(
            lat = drCurrentLat,
            lng = drCurrentLng,
            bearingDeg = drCurrentBearingDeg,
            speedMps = effectiveSpeedMps,
            nowMs = nowMs
        )
        return TickResult(
            location = imputed,
            state = DeadReckoningState(
                isActive = true,
                isReconciling = false,
                isRouteSnapped = isRouteSnapped,
                elapsedMs = elapsedDrMs,
                imputedDistanceMeters = drImputedMeters,
                speedMps = effectiveSpeedMps,
                speedSource = baseSpeedSource,
                isCapped = drCapped,
                isHoldingGracePeriod = false,
                isImuStopped = false
            )
        )
    }

    @Synchronized
    fun currentStateSnapshot(nowMs: Long = System.currentTimeMillis()): DeadReckoningState {
        val (speed, source) = resolveBaseSpeed(nowMs)
        val lossStarted = degradedLossStartedMs
        val lossElapsedMs = if (lossStarted != null) (nowMs - lossStarted).coerceAtLeast(0L) else 0L
        val preserveImuStopped = lastIsImuStopped && lossStarted != null
        val isHolding = !drActive && lossStarted != null && !preserveImuStopped && lossElapsedMs < HOLD_GRACE_PERIOD_MS
        return DeadReckoningState(
            isActive = drActive,
            isReconciling = reconcileToLocation != null,
            isRouteSnapped = drRouteCursor != null || holdAnchorRouteSnapped,
            elapsedMs = if (drActive) (nowMs - drStartedMs).coerceAtLeast(0L) else lossElapsedMs,
            imputedDistanceMeters = if (drActive) drImputedMeters else 0.0,
            speedMps = if (isHolding || preserveImuStopped) 0.0 else speed,
            speedSource = when {
                preserveImuStopped -> lastSpeedSource
                isHolding -> "GPS Hold"
                else -> source
            },
            isCapped = drCapped,
            isHoldingGracePeriod = isHolding,
            isImuStopped = preserveImuStopped
        )
    }

    @Synchronized
    fun reset() {
        lastLiveLocation = null
        lastLiveGnssMs = 0L
        lastSteadySpeedMps = 0.0
        lastKnownBearingDeg = 0.0
        lastDegradedFixAccuracyMeters = null
        degradedLossStartedMs = null
        holdAnchorLat = null
        holdAnchorLng = null
        holdAnchorRouteSnapped = false
        carHardwareSpeedMps = null
        carHardwareSpeedUpdatedMs = 0L
        drActive = false
        drStartedMs = 0L
        drLastTickMs = 0L
        drImputedMeters = 0.0
        drAccumulatedYawDeltaDeg = 0.0
        drRouteCursor = null
        drCapped = false
        lastIsImuStopped = false
        lastSpeedSource = "GNSS"
        reconcileToLocation = null
        if (ephemeralPreviewPath.isNotEmpty()) {
            ephemeralPreviewPath.clear()
            RadarAppState.updateDeadReckoningPreviewPath(emptyList())
        }
        imuTracker.reset()
    }

    private fun resolveBaseSpeed(nowMs: Long): Pair<Double, String> {
        val hw = carHardwareSpeedMps
        if (hw != null && (nowMs - carHardwareSpeedUpdatedMs) <= CAR_SPEED_STALE_MS) {
            return hw.coerceAtLeast(0.0) to "CarHardware"
        }
        return lastSteadySpeedMps.coerceAtLeast(0.0) to "Last Steady Speed"
    }

    private fun buildImputedLocation(
        lat: Double,
        lng: Double,
        bearingDeg: Double,
        speedMps: Double,
        nowMs: Long
    ): Location = Location(PROVIDER_DEAD_RECKONING).apply {
        latitude = lat
        longitude = lng
        bearing = normalizeBearing(bearingDeg).toFloat()
        speed = speedMps.coerceAtLeast(0.0).toFloat()
        accuracy = 15f
        time = nowMs
    }

    private data class RouteAdvanceResult(
        val point: LatLngPoint,
        val bearingDeg: Double,
        val cursor: RouteCursor,
        val distanceTraveledMeters: Double
    )

    private fun resolvePointAtCursor(
        routePoints: List<LatLngPoint>,
        cursor: RouteCursor
    ): LatLngPoint {
        if (routePoints.size < 2) return routePoints.first()
        val segIdx = cursor.segmentIndex.coerceIn(0, routePoints.lastIndex - 1)
        val a = routePoints[segIdx]
        val b = routePoints[segIdx + 1]
        val segLen = AheadFilter.haversineMeters(a, b)
        if (segLen < 0.25) return a
        val frac = (cursor.offsetInSegmentMeters / segLen).coerceIn(0.0, 1.0)
        return LatLngPoint(
            lat = a.lat + (b.lat - a.lat) * frac,
            lng = a.lng + (b.lng - a.lng) * frac
        )
    }

    private fun snapPointToRoute(
        point: LatLngPoint,
        routePoints: List<LatLngPoint>
    ): RouteCursor {
        var bestSegIdx = 0
        var bestOffsetMeters = 0.0
        var bestDistMeters = Double.MAX_VALUE

        for (i in 0 until routePoints.lastIndex) {
            val a = routePoints[i]
            val b = routePoints[i + 1]
            val segLen = AheadFilter.haversineMeters(a, b)
            if (segLen < 0.5) continue
            val projFraction = projectFractionOnSegment(point, a, b)
            val projPt = LatLngPoint(
                lat = a.lat + (b.lat - a.lat) * projFraction,
                lng = a.lng + (b.lng - a.lng) * projFraction
            )
            val dist = AheadFilter.haversineMeters(point, projPt)
            if (dist < bestDistMeters) {
                bestDistMeters = dist
                bestSegIdx = i
                bestOffsetMeters = projFraction * segLen
            }
        }
        return RouteCursor(bestSegIdx, bestOffsetMeters)
    }

    private fun advanceAlongRoute(
        routePoints: List<LatLngPoint>,
        startCursor: RouteCursor,
        distanceMeters: Double,
        fallbackBearingDeg: Double
    ): RouteAdvanceResult {
        var segIdx = startCursor.segmentIndex.coerceIn(0, routePoints.lastIndex - 1)
        var offsetInSeg = startCursor.offsetInSegmentMeters.coerceAtLeast(0.0)
        var remaining = distanceMeters.coerceAtLeast(0.0)
        var traveled = 0.0

        while (segIdx < routePoints.lastIndex) {
            val a = routePoints[segIdx]
            val b = routePoints[segIdx + 1]
            val segLen = AheadFilter.haversineMeters(a, b)
            if (segLen < 0.25) {
                segIdx++
                offsetInSeg = 0.0
                continue
            }
            val clampedOffset = offsetInSeg.coerceIn(0.0, segLen)
            val distToSegEnd = (segLen - clampedOffset).coerceAtLeast(0.0)
            if (remaining <= distToSegEnd || segIdx == routePoints.lastIndex - 1) {
                val advance = minOf(remaining, distToSegEnd)
                val newOffset = clampedOffset + advance
                traveled += advance
                val fraction = (newOffset / segLen).coerceIn(0.0, 1.0)
                val pt = LatLngPoint(
                    lat = a.lat + (b.lat - a.lat) * fraction,
                    lng = a.lng + (b.lng - a.lng) * fraction
                )
                val segBearing = AheadFilter.bearingDegrees(a, b)
                return RouteAdvanceResult(
                    point = pt,
                    bearingDeg = segBearing,
                    cursor = RouteCursor(segIdx, newOffset),
                    distanceTraveledMeters = traveled
                )
            } else {
                remaining -= distToSegEnd
                traveled += distToSegEnd
                segIdx++
                offsetInSeg = 0.0
            }
        }

        val lastPt = routePoints.last()
        return RouteAdvanceResult(
            point = lastPt,
            bearingDeg = fallbackBearingDeg,
            cursor = RouteCursor((routePoints.lastIndex - 1).coerceAtLeast(0), 0.0),
            distanceTraveledMeters = traveled
        )
    }

    companion object {
        const val PROVIDER_DEAD_RECKONING: String = "dead_reckoning"
        const val MAX_VALID_ACCURACY_METERS: Float = 35f
        const val POCKET_GNSS_MAX_ACCURACY_METERS: Float = 85f
        const val STALE_FIX_TRIGGER_MS: Long = 1_500L
        const val HOLD_GRACE_PERIOD_MS: Long = 4_000L
        const val STOP_SPEED_MPS: Double = ImuMotionTracker.STOP_SPEED_MPS // 2.0 mph (0.89408 m/s)
        const val MIN_DEAD_RECKONING_SPEED_MPH: Double = 15.0
        const val MIN_DEAD_RECKONING_SPEED_MPS: Double = 15.0 * 0.44704 // 6.7056 m/s
        const val HIGHWAY_DEAD_RECKONING_SPEED_MPH: Double = 35.0
        const val HIGHWAY_DEAD_RECKONING_SPEED_MPS: Double = 35.0 * 0.44704 // 15.6464 m/s
        const val URBAN_UNDER_BRIDGE_MAX_DURATION_MS: Long = 6_000L
        const val HIGHWAY_NON_TUNNEL_MAX_DURATION_MS: Long = 90_000L
        const val URBAN_TURN_HALT_STEP_YAW_DEG: Double = 4.5
        const val URBAN_TURN_HALT_TOTAL_YAW_DEG: Double = 10.0
        const val PARKING_GARAGE_PROXIMITY_METERS: Double = 150.0
        const val MAX_ROUTE_SNAP_ANCHOR_METERS: Double = 65.0
        const val DROPOUT_TRIGGER_MS: Long = STALE_FIX_TRIGGER_MS + HOLD_GRACE_PERIOD_MS
        const val MAX_DURATION_MS: Long = 120_000L
        const val MAX_DISTANCE_METERS: Double = 2_414.016 // 1.5 miles
        const val RECONCILIATION_DURATION_MS: Long = 400L
        const val TICK_INTERVAL_MS: Long = 1_000L
        const val CAR_SPEED_STALE_MS: Long = 5_000L
        private const val GARAGE_ANCHOR_STALE_MS: Long = 15_000L
        private const val GARAGE_ESCAPE_DISPLACEMENT_METERS: Double = 8.0
        private const val MIN_STEADY_SPEED_MPS: Float = 0.5f
        private const val TUNNEL_MATCH_RADIUS_METERS: Double = 65.0
        private const val EARTH_RADIUS_METERS: Double = 6_371_000.0

        private val PARKING_GARAGE_KEYWORDS = listOf(
            "garage",
            "parking",
            "parkade",
            "deck",
            "ramp",
            "valet",
            "structure"
        )

        /**
         * Returns true if [point] lies on or immediately entering a TomTom-flagged TUNNEL section.
         */
        fun isPointInTomTomTunnel(
            point: LatLngPoint?,
            routePoints: List<LatLngPoint>,
            tunnelPointRanges: List<IntRange>
        ): Boolean {
            if (point == null || routePoints.isEmpty() || tunnelPointRanges.isEmpty()) return false
            var nearestIdx = -1
            var bestDist = Double.MAX_VALUE
            for (i in routePoints.indices) {
                val d = AheadFilter.haversineMeters(point, routePoints[i])
                if (d < bestDist) {
                    bestDist = d
                    nearestIdx = i
                }
            }
            if (nearestIdx < 0 || bestDist > TUNNEL_MATCH_RADIUS_METERS) return false
            return tunnelPointRanges.any { range ->
                nearestIdx in (range.first - 1).coerceAtLeast(0)..(range.last + 1)
            }
        }

        /**
         * Returns true if [point] is within 150m of a destination parking garage (either the
         * active destination itself looks like a parking garage/structure or a parking POI is
         * within 150m of the vehicle/destination).
         */
        fun isWithinParkingGarageProximity(
            point: LatLngPoint?,
            activeDestination: RouteDestination?,
            routePois: List<RoutePoi> = emptyList(),
            maxDistanceMeters: Double = PARKING_GARAGE_PROXIMITY_METERS
        ): Boolean {
            if (point == null) return false
            if (activeDestination != null) {
                val destPt = LatLngPoint(activeDestination.lat, activeDestination.lng)
                val distToDest = AheadFilter.haversineMeters(point, destPt)
                if (distToDest <= maxDistanceMeters) {
                    val text = "${activeDestination.name} ${activeDestination.address}".lowercase(Locale.US)
                    if (PARKING_GARAGE_KEYWORDS.any { text.contains(it) }) {
                        return true
                    }
                    // Also allow when a known parking POI sits right at the active destination
                    val parkingAtDest = routePois.any { poi ->
                        poi.category == PoiCategory.REST_PARKING &&
                            AheadFilter.haversineMeters(destPt, LatLngPoint(poi.lat, poi.lng)) <= maxDistanceMeters
                    }
                    if (parkingAtDest) return true
                }
            }
            return routePois.any { poi ->
                poi.category == PoiCategory.REST_PARKING &&
                    AheadFilter.haversineMeters(point, LatLngPoint(poi.lat, poi.lng)) <= maxDistanceMeters &&
                    PARKING_GARAGE_KEYWORDS.any { kw ->
                        "${poi.name} ${poi.address}".lowercase(Locale.US).contains(kw)
                    }
            }
        }

        fun projectForward(
            lat: Double,
            lng: Double,
            bearingDeg: Double,
            distanceMeters: Double
        ): LatLngPoint {
            if (distanceMeters <= 0.0) return LatLngPoint(lat, lng)
            val angDist = distanceMeters / EARTH_RADIUS_METERS
            val bearingRad = Math.toRadians(normalizeBearing(bearingDeg))
            val lat1 = Math.toRadians(lat)
            val lng1 = Math.toRadians(lng)

            val sinLat1 = sin(lat1)
            val cosLat1 = cos(lat1)
            val sinAng = sin(angDist)
            val cosAng = cos(angDist)

            val sinLat2 = (sinLat1 * cosAng + cosLat1 * sinAng * cos(bearingRad)).coerceIn(-1.0, 1.0)
            val lat2 = asin(sinLat2)
            val y = sin(bearingRad) * sinAng * cosLat1
            val x = cosAng - sinLat1 * sinLat2
            val lng2 = lng1 + atan2(y, x)

            return LatLngPoint(
                lat = Math.toDegrees(lat2),
                lng = ((Math.toDegrees(lng2) + 540.0) % 360.0) - 180.0
            )
        }

        private fun projectFractionOnSegment(
            p: LatLngPoint,
            a: LatLngPoint,
            b: LatLngPoint
        ): Double {
            val cosLat = cos(Math.toRadians((a.lat + b.lat) * 0.5)).coerceAtLeast(0.01)
            val ax = a.lng * cosLat
            val ay = a.lat
            val bx = b.lng * cosLat
            val by = b.lat
            val px = p.lng * cosLat
            val py = p.lat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            if (lenSq <= 1e-18) return 0.0
            return (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        }

        private fun normalizeBearing(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

        private fun interpolateBearing(fromDeg: Double, toDeg: Double, t: Double): Double {
            val a = normalizeBearing(fromDeg)
            val b = normalizeBearing(toDeg)
            var delta = (b - a + 540.0) % 360.0 - 180.0
            if (delta < -180.0) delta += 360.0
            return normalizeBearing(a + delta * t)
        }
    }
}
