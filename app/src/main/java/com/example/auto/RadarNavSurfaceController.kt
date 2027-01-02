package com.example.auto

import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.car.app.SurfaceContainer
import com.example.db.AutoMuteZoneEntity
import com.example.lockout.LockoutEngine
import com.example.overlays.BanditAvatarRenderState
import com.example.overlays.MachEHeadlightController
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.PoiMarkerDrawable
import com.example.overlays.ProximityRingStyle
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.WzSabreMarkerDrawables
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.phone.RouteDeltaPillModel
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewMarkerDrawables
import com.example.sabre.AheadFilter
import com.example.sabre.RouteProjectionCache
import com.example.service.AddressDisplayFormatter
import com.example.service.MapsConfig
import com.example.service.SpeedAutoZoomController
import com.example.service.WzSabreBannerManager
import com.example.state.AaVehicleDisplayConfig
import com.example.state.CarVerticalAnchorPreviewState
import com.example.state.DriverModeSilo
import com.example.state.EvRangeEstimator
import com.example.state.GpsLossMuteState
import com.example.state.HighwayFollowZoomMode
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.MysteryAnimationFrame
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import com.example.state.TelemetryRenderDataHub
import com.example.state.VehicleAvatarAppearance
import com.example.state.ViewportBoundsPx
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Shortest-arc bearing smoother for Heading-Up map rotation and vehicle icon orientation with:
 * - Hysteresis stop-light jitter lock (locks below ~2.2 mph, stays locked until > ~3.5 mph)
 * - Speed-adaptive damping (steadier on straight highways, crisp through city intersections)
 * - 1.5° micro-jitter deadband so GPS bearing noise never causes constant map redraws
 */
object HeadingSmoother {
    private const val MIN_HEADING_SPEED_MPS = 1.34112f // 3.0 mph stationary lock threshold
    internal const val STOP_LOCK_MPS = 1.34112f        // 3.0 mph -> engage stationary heading lock
    internal const val STOP_UNLOCK_MPS = 1.56f         // ~3.5 mph -> release stationary lock
    private const val JITTER_DEADBAND_DEG = 1.5f

    /**
     * Stateful heading tracker with hysteresis stop-light lock and speed-adaptive smoothing.
     */
    class Session {
        var currentHeadingDeg: Float? = null
            private set
        var isStopLocked: Boolean = false
            private set

        fun update(targetDeg: Float, speedMps: Float): Float {
            val normalizedTarget = normalizeDegrees(targetDeg)
            val prev = currentHeadingDeg
            if (prev == null) {
                currentHeadingDeg = normalizedTarget
                isStopLocked = speedMps < STOP_LOCK_MPS
                return normalizedTarget
            }

            // Hysteresis around stop-light speeds prevents oscillation at 2–3 mph GPS drift
            if (isStopLocked) {
                if (speedMps >= STOP_UNLOCK_MPS) {
                    isStopLocked = false
                } else {
                    return prev
                }
            } else if (speedMps < STOP_LOCK_MPS) {
                isStopLocked = true
                return prev
            }

            val delta = shortestArcDelta(prev, normalizedTarget)
            val absDelta = kotlin.math.abs(delta)
            if (absDelta < JITTER_DEADBAND_DEG) return prev

            val adaptiveAlpha = when {
                absDelta >= 28f -> 0.52f        // Crisp response during sharp turns/ramps
                speedMps >= 20.0f -> 0.20f      // Smooth, rock-steady highway cruising (>45 mph)
                speedMps >= 9.0f -> 0.30f       // Arterial / suburban speeds (20–45 mph)
                else -> 0.38f                   // Low-speed city turns (<20 mph)
            }
            val next = normalizeDegrees(prev + delta * adaptiveAlpha)
            currentHeadingDeg = next
            return next
        }

        fun reset() {
            currentHeadingDeg = null
            isStopLocked = false
        }
    }

    internal fun normalizeDegrees(deg: Float): Float = ((deg % 360f) + 360f) % 360f

    internal fun shortestArcDelta(fromDeg: Float, toDeg: Float): Float =
        ((toDeg - fromDeg + 540f) % 360f) - 180f
}

/**
 * Immutable geographic pose (WGS84 latitude/longitude + compass heading in degrees `[0, 360)`)
 * driven in lockstep across map center, map orientation, and vehicle avatar rendering.
 */
data class VehiclePose(
    val lat: Double,
    val lon: Double,
    val headingDeg: Float
)

/**
 * Pure JVM-testable continuous pose interpolator for Android Auto map rendering.
 *
 * - Retargets smoothly from the current rendered visual pose whenever a new location fix arrives.
 * - Adapts duration to `(intervalMs * 1.15f).toLong().coerceIn(250L, 1_100L)` so 1 Hz–5 Hz fixes
 *   glide continuously without stalling or stepping.
 * - Interpolates heading along the shortest arc (`-180°..+180°`), ignoring micro-jitter `<= 0.15°`
 *   and preserving the `< 3.0 mph` stationary stop-lock.
 * - Snaps immediately only on initial fix, explicit `forceSnap`, or teleports `> 250 m`.
 */
class PoseInterpolator {
    companion object {
        const val MIN_DURATION_MS: Long = 250L
        const val MAX_DURATION_MS: Long = 1_100L
        const val DURATION_INTERVAL_MULTIPLIER: Float = 1.15f
        const val TELEPORT_SNAP_METERS: Double = 250.0
        const val HEADING_JITTER_DEADBAND_DEG: Float = 0.15f
        const val STOP_LOCK_SPEED_MPH: Double = 3.0
        const val FRAME_INTERVAL_MS: Long = 33L
        private const val MIN_SIGNIFICANT_POSITION_DELTA_METERS: Double = 0.05

        fun computeAdaptiveDurationMs(intervalMs: Long): Long {
            if (intervalMs <= 0L) return MIN_DURATION_MS
            return (intervalMs * DURATION_INTERVAL_MULTIPLIER)
                .toLong()
                .coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        }

        fun normalizeHeadingDeg(deg: Float): Float {
            if (!deg.isFinite()) return 0f
            return ((deg % 360f) + 360f) % 360f
        }

        fun shortestArcDeltaDeg(fromDeg: Float, toDeg: Float): Float {
            val from = normalizeHeadingDeg(fromDeg)
            val to = normalizeHeadingDeg(toDeg)
            return ((to - from + 540f) % 360f) - 180f
        }
    }

    private var startPose: VehiclePose? = null
    private var endPose: VehiclePose? = null
    private var headingDeltaDeg: Float = 0f
    private var startTimeMs: Long = 0L
    private var lastTargetTimeMs: Long = 0L
    private var durationMs: Long = 0L
    private var positionDeltaMeters: Double = 0.0

    var currentPose: VehiclePose? = null
        private set

    val targetPose: VehiclePose?
        get() = endPose

    val lastDurationMs: Long
        get() = durationMs

    var isSnappedLastUpdate: Boolean = false
        private set

    fun updateTarget(
        target: VehiclePose,
        nowMs: Long,
        speedMph: Double = STOP_LOCK_SPEED_MPH,
        headingLocked: Boolean = false,
        forceSnap: Boolean = false
    ): VehiclePose {
        val safeLat = if (target.lat.isFinite()) target.lat else (currentPose?.lat ?: 0.0)
        val safeLon = if (target.lon.isFinite()) target.lon else (currentPose?.lon ?: 0.0)
        val existingVisual = sample(nowMs)

        if (existingVisual == null) {
            val initialHeading = if (target.headingDeg.isFinite()) {
                normalizeHeadingDeg(target.headingDeg)
            } else {
                0f
            }
            val initial = VehiclePose(lat = safeLat, lon = safeLon, headingDeg = initialHeading)
            startPose = initial
            endPose = initial
            currentPose = initial
            headingDeltaDeg = 0f
            startTimeMs = nowMs
            lastTargetTimeMs = nowMs
            durationMs = 0L
            positionDeltaMeters = 0.0
            isSnappedLastUpdate = true
            return initial
        }

        val isStopLocked = headingLocked || !speedMph.isFinite() || speedMph < STOP_LOCK_SPEED_MPH
        val rawHeadingDelta = if (isStopLocked || !target.headingDeg.isFinite()) {
            0f
        } else {
            val delta = shortestArcDeltaDeg(existingVisual.headingDeg, target.headingDeg)
            if (abs(delta) <= HEADING_JITTER_DEADBAND_DEG) 0f else delta
        }
        val resolvedTargetHeading = if (rawHeadingDelta == 0f) {
            existingVisual.headingDeg
        } else {
            normalizeHeadingDeg(target.headingDeg)
        }

        val distMeters = AheadFilter.haversineMeters(
            LatLngPoint(existingVisual.lat, existingVisual.lon),
            LatLngPoint(safeLat, safeLon)
        )
        val isTeleport = !distMeters.isFinite() || distMeters > TELEPORT_SNAP_METERS
        if (forceSnap || isTeleport) {
            val snapped = VehiclePose(
                lat = safeLat,
                lon = safeLon,
                headingDeg = if (forceSnap && !isStopLocked && target.headingDeg.isFinite()) {
                    normalizeHeadingDeg(target.headingDeg)
                } else {
                    resolvedTargetHeading
                }
            )
            startPose = snapped
            endPose = snapped
            currentPose = snapped
            headingDeltaDeg = 0f
            startTimeMs = nowMs
            lastTargetTimeMs = nowMs
            durationMs = 0L
            positionDeltaMeters = 0.0
            isSnappedLastUpdate = true
            return snapped
        }

        val intervalMs = (nowMs - lastTargetTimeMs).coerceAtLeast(0L)
        val nextDurationMs = if (distMeters < MIN_SIGNIFICANT_POSITION_DELTA_METERS && rawHeadingDelta == 0f) {
            0L
        } else {
            computeAdaptiveDurationMs(intervalMs)
        }

        val nextTarget = VehiclePose(
            lat = safeLat,
            lon = safeLon,
            headingDeg = resolvedTargetHeading
        )
        startPose = existingVisual
        endPose = nextTarget
        headingDeltaDeg = rawHeadingDelta
        startTimeMs = nowMs
        lastTargetTimeMs = nowMs
        durationMs = nextDurationMs
        positionDeltaMeters = distMeters
        isSnappedLastUpdate = false

        if (nextDurationMs <= 0L) {
            currentPose = nextTarget
            return nextTarget
        }
        currentPose = existingVisual
        return existingVisual
    }

    fun sample(nowMs: Long): VehiclePose? {
        val from = startPose ?: return null
        val to = endPose ?: return from
        val t = progressAt(nowMs)
        val sampled = when {
            t >= 1f -> to
            t <= 0f -> from
            else -> VehiclePose(
                lat = from.lat + (to.lat - from.lat) * t.toDouble(),
                lon = from.lon + (to.lon - from.lon) * t.toDouble(),
                headingDeg = if (headingDeltaDeg == 0f) {
                    from.headingDeg
                } else {
                    normalizeHeadingDeg(from.headingDeg + headingDeltaDeg * t)
                }
            )
        }
        currentPose = sampled
        return sampled
    }

    fun progressAt(nowMs: Long): Float {
        if (startPose == null || endPose == null) return 1f
        if (durationMs <= 0L) return 1f
        val elapsedMs = nowMs - startTimeMs
        if (elapsedMs <= 0L) return 0f
        if (elapsedMs >= durationMs) return 1f
        return (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    fun isComplete(nowMs: Long): Boolean = progressAt(nowMs) >= 1f

    fun hasSignificantPositionDelta(): Boolean =
        positionDeltaMeters >= MIN_SIGNIFICANT_POSITION_DELTA_METERS

    fun snapTo(pose: VehiclePose, nowMs: Long): VehiclePose {
        val normalized = VehiclePose(
            lat = if (pose.lat.isFinite()) pose.lat else (currentPose?.lat ?: 0.0),
            lon = if (pose.lon.isFinite()) pose.lon else (currentPose?.lon ?: 0.0),
            headingDeg = normalizeHeadingDeg(pose.headingDeg)
        )
        startPose = normalized
        endPose = normalized
        currentPose = normalized
        headingDeltaDeg = 0f
        startTimeMs = nowMs
        lastTargetTimeMs = nowMs
        durationMs = 0L
        positionDeltaMeters = 0.0
        isSnappedLastUpdate = true
        return normalized
    }

    fun reset() {
        startPose = null
        endPose = null
        currentPose = null
        headingDeltaDeg = 0f
        startTimeMs = 0L
        lastTargetTimeMs = 0L
        durationMs = 0L
        positionDeltaMeters = 0.0
        isSnappedLastUpdate = false
    }
}

/**
 * Cohesive surface lifecycle, map tile/camera zoom & bearing smoothing, vehicle avatar
 * interpolation, arrival debrief camera framing, and [CarMapOverlayRenderer] delegation helper
 * extracted from [RadarNavScreen].
 */
internal class RadarNavSurfaceController(
    private val screen: RadarNavScreen
) {
    private data class VehicleAvatarRenderKey(
        val headlightsOn: Boolean,
        val appearance: VehicleAvatarAppearance,
        val convertibleTopDown: Boolean,
        val isDeadReckoning: Boolean,
        val mysteryAnimationFrame: MysteryAnimationFrame,
        val avatarSizePx: Int,
        val banditRenderState: BanditAvatarRenderState = BanditAvatarRenderState.INACTIVE,
        val reactiveEffects: ReactiveAvatarEffectsState = ReactiveAvatarEffectsState.INACTIVE,
        val themeSignature: String = "",
        val themeAlertFlashOn: Boolean = false,
        val hasLiveBogeyOrPoliceAlert: Boolean = false,
        val pitWallRainLightState: com.example.overlays.PitWallVehicleAvatarRenderer.RainLightRenderState =
            com.example.overlays.PitWallVehicleAvatarRenderer.RainLightRenderState(
                com.example.overlays.PitWallVehicleAvatarRenderer.RainLightMode.OFF,
                0
            )
    )

    internal companion object {
        private const val HEATMAP_ZOOM_SETTLE_DELAY_MS = 450L
        private const val HEADING_LOCK_MIN_SPEED_MPH = 3.0
        private const val REROUTE_SWAP_HEADING_LOCK_MS = 2_500L
        private const val REROUTE_SWAP_HEADING_LOCK_MAX_SPEED_MPH = 5.0
        private const val CAR_LOC_BEARING_MAX_AGE_MS = 5_000L
        private const val CAR_LOC_BEARING_MAX_ACCURACY_METERS = 25.0f

        internal const val POSE_FRAME_INTERVAL_MS: Long = PoseInterpolator.FRAME_INTERVAL_MS
        internal const val SABRE_SURFACE_UPDATE_MIN_INTERVAL_MS: Long = 250L
        internal const val OVERLAY_REBUILD_MIN_INTERVAL_MS: Long = 1_000L
        internal const val OVERLAY_REBUILD_MIN_DISPLACEMENT_METERS: Double = 20.0
        internal const val GARAGE_EXIT_FOLLOW_RESUME_SPEED_MPH: Double = 8.0
        internal const val STATIONARY_PAN_REARM_TIMEOUT_MS: Long = 150_000L
        internal const val MOVING_PAN_AUTO_RECENTER_TIMEOUT_MS: Long = 20_000L
        internal const val MAX_POOLED_SABRE_MARKERS: Int = 96
        internal const val MAX_POOLED_INCIDENT_MARKERS: Int = 48
        internal const val MAX_PENDING_LIVE_SABRE_ALERTS: Int = 512
        internal const val HAVERSINE_EARTH_RADIUS_METERS: Double = 6_371_000.0

        internal fun computeCoalescedSabreDelayMs(
            nowUptimeMs: Long,
            lastRunUptimeMs: Long,
            minIntervalMs: Long = SABRE_SURFACE_UPDATE_MIN_INTERVAL_MS
        ): Long {
            if (lastRunUptimeMs <= 0L) return 0L
            val elapsed = nowUptimeMs - lastRunUptimeMs
            if (elapsed < 0L || elapsed >= minIntervalMs) return 0L
            return (minIntervalMs - elapsed).coerceAtMost(minIntervalMs)
        }

        internal fun shouldRunPoseFrameLoop(
            hasOsmMapView: Boolean,
            isOsmMapPaused: Boolean,
            isPresentationShowing: Boolean,
            hasVirtualDisplay: Boolean,
            hasCompletedTripSummary: Boolean,
            isRouteOverviewMode: Boolean
        ): Boolean {
            return hasOsmMapView &&
                !isOsmMapPaused &&
                isPresentationShowing &&
                hasVirtualDisplay &&
                !hasCompletedTripSummary &&
                !isRouteOverviewMode
        }

        /**
         * Pure-JVM vertical map-center offset resolver for Android Auto `MapView.setMapCenterOffset(0, offsetYPx)`.
         *
         * Interpolates [aaCarVerticalAnchorPct] (`50..80`) inside the safe vertical corridor ONLY
         * when `mapHeadingUp == true` AND `isFollowLocked == true` (and `!isOverviewMode`);
         * immediately returns `0` whenever panned, in North-Up mode, or in overview/debrief mode.
         */
        internal fun resolveHeadingUpFollowOffsetYPx(
            mapHeadingUp: Boolean,
            isFollowLocked: Boolean,
            isOverviewMode: Boolean = false,
            canvasHeightPx: Int,
            aaCarVerticalAnchorPct: Int = AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT,
            safeTopInsetPx: Int = 0,
            safeBottomInsetPx: Int = 0
        ): Int {
            if (!mapHeadingUp || !isFollowLocked || isOverviewMode || canvasHeightPx <= 0) {
                return 0
            }
            return AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
                canvasHeightPx = canvasHeightPx,
                aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
                safeTopInsetPx = safeTopInsetPx,
                safeBottomInsetPx = safeBottomInsetPx
            )
        }

        /**
         * Pure-JVM authoritative 2D `(offsetX, offsetY)` map-center offset resolver reconciling
         * stationary safe-box centering with moving [aaCarVerticalAnchorPct] (`50..80`, default `68`)
         * Heading-Up follow anchoring and fractional parked preview slides.
         *
         * - Returns `CameraFocalOffsetPx(0, 0)` whenever `!mapHeadingUp || !isFollowLocked ||
         *   isOverviewMode || hasCompletedTripSummary || canvasHeightPx <= 0`.
         * - Resolves `isStationary` via [AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis].
         * - When [previewAnchorPct] is finite, smoothly blends between `stationaryFocal` (at `50f`)
         *   and `movingTargetFocal` so `50f` matches `stationaryFocal` with 0 px hop at start/end
         *   and `targetPct` matches the exact moving anchor.
         */
        internal fun resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp: Boolean,
            isFollowLocked: Boolean,
            isOverviewMode: Boolean = false,
            hasCompletedTripSummary: Boolean = false,
            canvasWidthPx: Int = Int.MIN_VALUE,
            canvasHeightPx: Int,
            liveSpeedMph: Double = 0.0,
            isCompactLowDpi: Boolean = false,
            aaCarVerticalAnchorPct: Int = AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT,
            stableBoundsPx: ViewportBoundsPx = ViewportBoundsPx(
                left = 0,
                top = 0,
                right = (if (canvasWidthPx != Int.MIN_VALUE) canvasWidthPx else canvasHeightPx).coerceAtLeast(0),
                bottom = canvasHeightPx.coerceAtLeast(0)
            ),
            visibleTopInsetPx: Int = 0,
            topContainerTopMarginPx: Int = 0,
            visibleBottomInsetPx: Int = 0,
            safeBottomInsetPx: Int = 0,
            bottomSafeMarginPx: Int = 0,
            measuredTopOccupiedPx: Int = 0,
            measuredBottomOccupiedPx: Int = 0,
            measuredLeftOccupiedPx: Int = 0,
            measuredRightOccupiedPx: Int = 0,
            previousIsStationary: Boolean? = null,
            previewAnchorPct: Float? = null
        ): CameraFocalOffsetPx {
            if (!mapHeadingUp ||
                !isFollowLocked ||
                isOverviewMode ||
                hasCompletedTripSummary ||
                canvasHeightPx <= 0
            ) {
                return CameraFocalOffsetPx(0, 0)
            }
            val effectiveWidthPx = if (canvasWidthPx != Int.MIN_VALUE) canvasWidthPx else canvasHeightPx.coerceAtLeast(0)
            val isStationary = AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
                speedMph = liveSpeedMph,
                previousIsStationary = previousIsStationary,
                isCompactLowDpi = isCompactLowDpi
            )
            val stationaryFocal = if (effectiveWidthPx <= 0) {
                CameraFocalOffsetPx(0, 0)
            } else {
                val effLeft = maxOf(stableBoundsPx.left, measuredLeftOccupiedPx.coerceAtLeast(0))
                    .coerceAtMost((effectiveWidthPx * 0.42f).roundToInt())
                val effRight = maxOf(effectiveWidthPx - stableBoundsPx.right, measuredRightOccupiedPx.coerceAtLeast(0))
                    .coerceAtMost((effectiveWidthPx * 0.42f).roundToInt())
                val stableCenterX = (effLeft + (effectiveWidthPx - effRight)) / 2f
                val maxShiftX = (effectiveWidthPx / 6).coerceAtLeast(0)
                val offsetX = (stableCenterX - effectiveWidthPx / 2f)
                    .roundToInt()
                    .coerceIn(-maxShiftX, maxShiftX)

                val stableTop = maxOf(stableBoundsPx.top, measuredTopOccupiedPx.coerceAtLeast(0))
                    .coerceAtMost((canvasHeightPx * 0.55f).roundToInt())
                val stableBottom = minOf(
                    stableBoundsPx.bottom,
                    canvasHeightPx - measuredBottomOccupiedPx.coerceAtLeast(0)
                ).coerceAtLeast(stableTop)
                val stableCenterY = (stableTop + stableBottom) / 2f
                val maxShiftY = (canvasHeightPx / 4).coerceAtLeast(0)
                val offsetY = (stableCenterY - canvasHeightPx / 2f)
                    .roundToInt()
                    .coerceIn(-maxShiftY, maxShiftY)
                CameraFocalOffsetPx(offsetX = offsetX, offsetY = offsetY)
            }
            val maxCorridorInsetPx =
                (canvasHeightPx * AutoViewportMetrics.MAX_SAFE_CORRIDOR_INSET_FRACTION).roundToInt()
            val safeTopPx = maxOf(
                visibleTopInsetPx,
                topContainerTopMarginPx,
                measuredTopOccupiedPx.coerceAtLeast(0)
            ).coerceIn(0, maxCorridorInsetPx)
            val safeBottomPx = maxOf(
                visibleBottomInsetPx,
                safeBottomInsetPx,
                bottomSafeMarginPx,
                measuredBottomOccupiedPx.coerceAtLeast(0)
            ).coerceIn(0, maxCorridorInsetPx)

            if (previewAnchorPct != null && previewAnchorPct.isFinite()) {
                val minPct = AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT.toFloat()
                val maxPct = AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT.toFloat()
                val clampedPreviewPct = previewAnchorPct.coerceIn(minPct, maxPct)
                val clampedTargetPct = aaCarVerticalAnchorPct.coerceIn(
                    AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
                    AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
                ).toFloat()
                val effectiveTargetPct = maxOf(clampedTargetPct, clampedPreviewPct)
                val spanPct = effectiveTargetPct - minPct
                val blend = if (spanPct > 1e-4f) {
                    ((clampedPreviewPct - minPct) / spanPct).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val movingTargetOffsetY = AutoViewportMetrics.computeCarVerticalAnchorOffsetYPxFractional(
                    canvasHeightPx = canvasHeightPx,
                    aaCarVerticalAnchorPct = effectiveTargetPct,
                    safeTopInsetPx = safeTopPx,
                    safeBottomInsetPx = safeBottomPx
                )
                val blendedX = (stationaryFocal.offsetX + (0 - stationaryFocal.offsetX) * blend).roundToInt()
                val blendedY = (stationaryFocal.offsetY + (movingTargetOffsetY - stationaryFocal.offsetY) * blend)
                    .roundToInt()
                return CameraFocalOffsetPx(offsetX = blendedX, offsetY = blendedY)
            }

            if (isStationary) {
                return stationaryFocal
            }
            return CameraFocalOffsetPx(
                offsetX = 0,
                offsetY = resolveHeadingUpFollowOffsetYPx(
                    mapHeadingUp = true,
                    isFollowLocked = true,
                    isOverviewMode = false,
                    canvasHeightPx = canvasHeightPx,
                    aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
                    safeTopInsetPx = safeTopPx,
                    safeBottomInsetPx = safeBottomPx
                )
            )
        }

        /**
         * Authoritative 2D `(offsetX, offsetY)` map-center offset resolver backed directly by
         * [AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis] and
         * [AutoViewportMetrics.computeCameraFocalOffset].
         */
        internal fun resolveAuthoritativeMapCenterOffsetPx(
            metrics: AutoViewportMetrics,
            mapHeadingUp: Boolean,
            isFollowLocked: Boolean,
            isOverviewMode: Boolean = false,
            hasCompletedTripSummary: Boolean = false,
            canvasHeightPx: Int = metrics.surfaceHeightPx,
            liveSpeedMph: Double = 0.0,
            aaCarVerticalAnchorPct: Int = metrics.appliedDisplayConfig.carVerticalAnchorPct,
            measuredTopOccupiedPx: Int = 0,
            measuredBottomOccupiedPx: Int = 0,
            measuredLeftOccupiedPx: Int = 0,
            measuredRightOccupiedPx: Int = 0,
            previousIsStationary: Boolean? = null,
            previewAnchorPct: Float? = null
        ): CameraFocalOffsetPx {
            if (!mapHeadingUp ||
                !isFollowLocked ||
                isOverviewMode ||
                hasCompletedTripSummary ||
                canvasHeightPx <= 0
            ) {
                return CameraFocalOffsetPx(0, 0)
            }
            val stableRect: Rect? = metrics.stableRect
            val stableBounds = ViewportBoundsPx(
                left = stableRect?.left ?: 0,
                top = stableRect?.top ?: 0,
                right = stableRect?.right ?: metrics.surfaceWidthPx.coerceAtLeast(0),
                bottom = stableRect?.bottom ?: canvasHeightPx.coerceAtLeast(0)
            )
            return resolveAuthoritativeMapCenterOffsetPx(
                mapHeadingUp = mapHeadingUp,
                isFollowLocked = isFollowLocked,
                isOverviewMode = isOverviewMode,
                hasCompletedTripSummary = hasCompletedTripSummary,
                canvasWidthPx = metrics.surfaceWidthPx,
                canvasHeightPx = canvasHeightPx,
                liveSpeedMph = liveSpeedMph,
                isCompactLowDpi = metrics.isCompactLowDpi,
                aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
                stableBoundsPx = stableBounds,
                visibleTopInsetPx = metrics.visibleTopInsetPx,
                topContainerTopMarginPx = metrics.topContainerTopMarginPx,
                visibleBottomInsetPx = metrics.visibleBottomInsetPx,
                safeBottomInsetPx = metrics.safeBottomInsetPx,
                bottomSafeMarginPx = metrics.bottomSafeMarginPx,
                measuredTopOccupiedPx = measuredTopOccupiedPx,
                measuredBottomOccupiedPx = measuredBottomOccupiedPx,
                measuredLeftOccupiedPx = measuredLeftOccupiedPx,
                measuredRightOccupiedPx = measuredRightOccupiedPx,
                previousIsStationary = previousIsStationary,
                previewAnchorPct = previewAnchorPct
            )
        }

        internal enum class LiveTailAnchorDecision {
            RETAIN,
            INITIALIZE_ANCHOR,
            RESET_GAP_SEGMENT
        }

        /**
         * Pass C `AUD-04`: When [RadarForegroundService] is running (`serviceRunning == true`),
         * the AA surface controller must NOT mutate `RadarAppState.gpsLossMuteState` directly so
         * the service remains the sole writer of Garage Mute state.
         */
        internal fun shouldMutateGpsLossMuteStateFromSurface(serviceRunning: Boolean): Boolean =
            !serviceRunning

        /**
         * Pure-JVM predicate confirming that taps hitting `topLeftTurnStackView`, `turnManeuverView`
         * (including `END TRIP` and the Thin Nav status badge in both collapsed pill and expanded
         * card modes), cascading sub-pills/hazard cards, or `trafficStatusBoxView` are never
         * classified as empty map taps.
         */
        internal fun shouldBlockEmptyMapTapForTopLeftOrTraffic(
            playCompliant: Boolean,
            isTopLeftStackVisible: Boolean,
            isTurnManeuverVisible: Boolean,
            hitEndTripButton: Boolean = false,
            hitThinNavStatusBadge: Boolean = false,
            hitStartupChips: Boolean = false,
            hitTurnManeuverBounds: Boolean = false,
            hitSecondaryPreviewBounds: Boolean = false,
            hitThenPreviewBounds: Boolean = false,
            hitTopLeftHazardBounds: Boolean = false,
            hitTopLeftStackBounds: Boolean = false,
            isTrafficStatusBoxVisible: Boolean = false,
            hitTrafficStatusBoxBounds: Boolean = false
        ): Boolean {
            if (!playCompliant) {
                if (isTurnManeuverVisible &&
                    (hitEndTripButton || hitThinNavStatusBadge || hitTurnManeuverBounds)
                ) {
                    return true
                }
                if (isTopLeftStackVisible && (
                        hitStartupChips ||
                            hitSecondaryPreviewBounds ||
                            hitThenPreviewBounds ||
                            hitTopLeftHazardBounds ||
                            hitTopLeftStackBounds
                        )
                ) {
                    return true
                }
            }
            if (isTrafficStatusBoxVisible && hitTrafficStatusBoxBounds) {
                return true
            }
            return false
        }

        /**
         * Issue #8: Emits `[MAP THEME]` diagnostic transitions only when the resolved auto map theme
         * summary actually changes so already-Dark indoor garage polls never re-log every 60 seconds.
         */
        internal fun shouldLogMapThemeTransition(
            previousLoggedMessage: String?,
            nextMessage: String
        ): Boolean = nextMessage.isNotBlank() && previousLoggedMessage != nextMessage

        /**
         * Pass C `AUD-04`: Re-arms parked follow-camera auto-resume only after sustained
         * stationary dwell (`>= STATIONARY_PAN_REARM_TIMEOUT_MS`, 150 s), preventing long red
         * lights from prematurely re-arming follow-resume on a deliberately panned map.
         */
        internal fun shouldRearmParkFollowResume(
            stationarySinceMs: Long,
            nowMs: Long,
            effectiveSpeedMph: Double,
            stationaryThresholdMph: Double = HEADING_LOCK_MIN_SPEED_MPH,
            rearmTimeoutMs: Long = STATIONARY_PAN_REARM_TIMEOUT_MS
        ): Boolean {
            if (stationarySinceMs <= 0L || nowMs < stationarySinceMs) return false
            if (!effectiveSpeedMph.isFinite() || effectiveSpeedMph >= stationaryThresholdMph) return false
            return (nowMs - stationarySinceMs) >= rearmTimeoutMs
        }

        /**
         * Pass C `AUD-04`: Determines whether a panned AA map should auto-recenter. Keeps
         * moving-vehicle auto-recenter responsive (`MOVING_PAN_AUTO_RECENTER_TIMEOUT_MS`) while
         * holding stationary/parked panned maps for `STATIONARY_PAN_REARM_TIMEOUT_MS` (150 s)
         * so long red lights never yank the map back to the car.
         */
        internal fun shouldAutoRecenterPannedMap(
            isMapPanned: Boolean,
            isInPanMode: Boolean,
            lastPanInteractionAtMs: Long,
            nowMs: Long,
            effectiveSpeedMph: Double,
            isRouteOverviewMode: Boolean,
            hasCompletedTripSummary: Boolean,
            movingTimeoutMs: Long = MOVING_PAN_AUTO_RECENTER_TIMEOUT_MS,
            stationaryTimeoutMs: Long = STATIONARY_PAN_REARM_TIMEOUT_MS
        ): Boolean {
            if (!isMapPanned || isInPanMode || isRouteOverviewMode || hasCompletedTripSummary) {
                return false
            }
            if (lastPanInteractionAtMs <= 0L) return false
            val elapsedMs = nowMs - lastPanInteractionAtMs
            if (elapsedMs < 0L) return false
            val isMoving = effectiveSpeedMph.isFinite() && effectiveSpeedMph >= HEADING_LOCK_MIN_SPEED_MPH
            val requiredTimeoutMs = if (isMoving) movingTimeoutMs else stationaryTimeoutMs
            return elapsedMs >= requiredTimeoutMs
        }

        /**
         * Pass C `AUD-12`: Determines whether an existing attached [TomTomVectorLabelOverlay] can
         * be reused in place across map style/theme refreshes without detaching and discarding its
         * decoded `.pbf` tile cache and coroutine scope.
         */
        internal fun canReuseVectorLabelOverlay(
            hasExistingOverlay: Boolean,
            useUprightVectorLabels: Boolean,
            existingApiKey: String?,
            targetApiKey: String?,
            existingDensity: Float,
            targetDensity: Float,
            forceKeyRefresh: Boolean = false
        ): Boolean {
            if (!hasExistingOverlay || !useUprightVectorLabels || forceKeyRefresh) return false
            if (!existingDensity.isFinite() || !targetDensity.isFinite()) return false
            if (abs(existingDensity - targetDensity) > 0.01f) return false
            return existingApiKey == targetApiKey
        }

        /**
         * Morning Drive #4 (Part 2): Guards AA live breadcrumb tail anchor progression so a sudden
         * jump `> RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS` or time gap
         * `>= RouteBreadcrumbRepository.MAX_GAP_DURATION_MS` resets the anchor segment cleanly
         * instead of bridging a straight line across blocks, while brief stops and steady driving
         * retain the live tail uninterrupted.
         */
        internal fun evaluateLiveTailAnchorProgression(
            previousSamplePoint: LatLngPoint?,
            previousSampleAtMs: Long,
            currentPoint: LatLngPoint,
            nowMs: Long,
            maxGapDistanceMeters: Double = com.example.service.RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS,
            maxGapDurationMs: Long = com.example.service.RouteBreadcrumbRepository.MAX_GAP_DURATION_MS
        ): LiveTailAnchorDecision {
            if (!currentPoint.lat.isFinite() || !currentPoint.lng.isFinite()) {
                return LiveTailAnchorDecision.RETAIN
            }
            if (previousSamplePoint == null || previousSampleAtMs <= 0L) {
                return LiveTailAnchorDecision.INITIALIZE_ANCHOR
            }
            val elapsedMs = nowMs - previousSampleAtMs
            if (elapsedMs < 0L || elapsedMs >= maxGapDurationMs) {
                return LiveTailAnchorDecision.RESET_GAP_SEGMENT
            }
            val stepMeters = AheadFilter.haversineMeters(previousSamplePoint, currentPoint)
            if (!stepMeters.isFinite() || stepMeters > maxGapDistanceMeters) {
                return LiveTailAnchorDecision.RESET_GAP_SEGMENT
            }
            return LiveTailAnchorDecision.RETAIN
        }

        /**
         * Morning Drive #4 (Part 2): Clears AA live breadcrumb tail history ONLY on a genuine
         * trip/session reset, completed-trip debrief transition, or explicit breadcrumb toggle-off.
         */
        internal fun shouldClearLiveTailHistoryOnStateChange(
            showBreadcrumbs7Day: Boolean,
            hasCompletedTripSummary: Boolean,
            previousSessionStartedAtMs: Long,
            currentSessionStartedAtMs: Long
        ): Boolean {
            if (!showBreadcrumbs7Day || hasCompletedTripSummary) return true
            return previousSessionStartedAtMs > 0L &&
                currentSessionStartedAtMs > 0L &&
                currentSessionStartedAtMs != previousSessionStartedAtMs
        }

        /**
         * Pure-JVM helper determining whether the Android Auto follow-camera must auto-resume
         * and snap/reset [PoseInterpolator] onto the first live moving pose when exiting
         * Cold-Start `PIN_HOLD` / Garage Mute or departing from parked state, without overriding
         * deliberate user panning during normal mid-drive operation.
         */
        internal fun shouldAutoResumeFollowCameraOnGarageExit(
            wasInPinHoldOrGarageMute: Boolean,
            isNowInPinHoldOrGarageMute: Boolean,
            hasReceivedLiveMovingPose: Boolean,
            isDeadReckonedFix: Boolean,
            effectiveSpeedMph: Double,
            isRouteOverviewMode: Boolean,
            hasCompletedTripSummary: Boolean
        ): Boolean {
            if (isRouteOverviewMode || hasCompletedTripSummary || isDeadReckonedFix) return false
            val exitedPinHoldOrGarageMute = wasInPinHoldOrGarageMute && !isNowInPinHoldOrGarageMute
            val firstLiveMovingPoseAfterPark = !hasReceivedLiveMovingPose &&
                !isNowInPinHoldOrGarageMute &&
                effectiveSpeedMph.isFinite() &&
                effectiveSpeedMph > GARAGE_EXIT_FOLLOW_RESUME_SPEED_MPH
            return exitedPinHoldOrGarageMute || firstLiveMovingPoseAfterPark
        }

        /**
         * Pure-JVM primitive spherical Haversine distance in meters using the exact [AheadFilter]
         * Earth-radius constant (`6_371_000.0` m) with zero [LatLngPoint] allocations.
         */
        internal fun haversineMetersPure(
            lat1Deg: Double,
            lon1Deg: Double,
            lat2Deg: Double,
            lon2Deg: Double
        ): Double {
            val dLat = Math.toRadians(lat2Deg - lat1Deg)
            val dLon = Math.toRadians(lon2Deg - lon1Deg)
            val lat1 = Math.toRadians(lat1Deg)
            val lat2 = Math.toRadians(lat2Deg)
            val sinDLat = sin(dLat / 2.0)
            val sinDLon = sin(dLon / 2.0)
            val h = sinDLat * sinDLat + cos(lat1) * cos(lat2) * sinDLon * sinDLon
            val c = 2.0 * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
            return HAVERSINE_EARTH_RADIUS_METERS * c
        }

        /**
         * Pure JVM-testable overlay rebuild throttle gate decoupling heavy route, marker, camera,
         * and heatmap refreshes from every ~220 ms location fix tick: rebuilds immediately on
         * data/style/route change or initial render, otherwise at most once per `1,000 ms` or
         * `>= 20.0 m` displacement.
         */
        internal fun shouldRebuildLocationOverlays(
            nowMs: Long,
            lastRebuildAtMs: Long,
            currentLat: Double,
            currentLon: Double,
            lastRebuildLat: Double?,
            lastRebuildLon: Double?,
            dataOrStyleChanged: Boolean = false,
            minIntervalMs: Long = OVERLAY_REBUILD_MIN_INTERVAL_MS,
            minDisplacementMeters: Double = OVERLAY_REBUILD_MIN_DISPLACEMENT_METERS
        ): Boolean {
            if (dataOrStyleChanged) return true
            if (lastRebuildAtMs <= 0L || lastRebuildLat == null || lastRebuildLon == null) return true
            val elapsedMs = nowMs - lastRebuildAtMs
            if (elapsedMs < 0L || elapsedMs >= minIntervalMs) return true
            if (!currentLat.isFinite() || !currentLon.isFinite() ||
                !lastRebuildLat.isFinite() || !lastRebuildLon.isFinite()
            ) {
                return true
            }
            if (currentLat == lastRebuildLat && currentLon == lastRebuildLon) return false
            val displacementMeters = haversineMetersPure(
                lat1Deg = lastRebuildLat,
                lon1Deg = lastRebuildLon,
                lat2Deg = currentLat,
                lon2Deg = currentLon
            )
            return !displacementMeters.isFinite() || displacementMeters >= minDisplacementMeters
        }

        internal fun shouldReframeRouteOverview(
            lastFramedSig: Int?,
            frameSig: Int
        ): Boolean = lastFramedSig != frameSig

        internal fun resetOverviewFramingOnSurfaceRelease(
            @Suppress("UNUSED_PARAMETER") lastFramedSig: Int?
        ): Int? = null

        internal fun shouldApplySurfaceInsetUpdate(
            prevLeft: Int,
            prevTop: Int,
            prevRight: Int,
            prevBottom: Int,
            nextLeft: Int,
            nextTop: Int,
            nextRight: Int,
            nextBottom: Int
        ): Boolean {
            val prevNonEmpty = prevLeft < prevRight && prevTop < prevBottom
            if (!prevNonEmpty) return true
            return prevLeft != nextLeft ||
                prevTop != nextTop ||
                prevRight != nextRight ||
                prevBottom != nextBottom
        }

        internal fun computeRouteOverviewFrameSignaturePure(
            alternatives: List<OpenRoutePlan>,
            activePointCount: Int,
            pendingDestinationPlaceId: String?
        ): Int {
            var altHash = System.identityHashCode(alternatives)
            altHash = 31 * altHash + alternatives.size
            for (i in alternatives.indices) {
                altHash = 31 * altHash + alternatives[i].points.size
            }
            return (31 * altHash + activePointCount) * 31 +
                (pendingDestinationPlaceId?.hashCode() ?: 0)
        }

        internal fun computeRouteOverviewHitSampleStep(pointCount: Int): Int =
            (pointCount / 40).coerceAtLeast(1)

        internal fun selectBestRouteOverviewCalloutHitPure(
            screenX: Float,
            screenY: Float,
            density: Float,
            anchorCount: Int,
            routeIndexAt: (index: Int) -> Int,
            projectAnchorAt: (index: Int, outPixelXY: IntArray) -> Unit
        ): Int? {
            if (anchorCount <= 0) return null
            val safeDensity = if (density.isFinite() && density > 0f) density else 1f
            val tagHalfWidthPx = 84f * safeDensity
            val tagHalfHeightPx = 42f * safeDensity
            val outXY = IntArray(2)
            var bestIdx: Int? = null
            var bestNormDistSq = 1.0f
            for (i in 0 until anchorCount) {
                projectAnchorAt(i, outXY)
                val nx = (screenX - outXY[0]) / tagHalfWidthPx
                val ny = (screenY - outXY[1]) / tagHalfHeightPx
                val normDistSq = nx * nx + ny * ny
                if (normDistSq <= bestNormDistSq) {
                    bestNormDistSq = normDistSq
                    bestIdx = routeIndexAt(i)
                }
            }
            return bestIdx
        }

        internal fun selectBestRouteOverviewLineHitPure(
            screenX: Float,
            screenY: Float,
            density: Float,
            selectedRouteIndex: Int,
            alternatives: List<OpenRoutePlan>,
            projectToPixels: (lat: Double, lng: Double, outPixelXY: IntArray) -> Unit
        ): Int? {
            if (alternatives.isEmpty()) return null
            val safeDensity = if (density.isFinite() && density > 0f) density else 1f
            val lineRadiusPx = 30f * safeDensity
            var bestLineDistSq = lineRadiusPx * lineRadiusPx
            var bestIdx: Int? = null
            val clampedSelected = selectedRouteIndex.coerceIn(0, (alternatives.size - 1).coerceAtLeast(0))
            val outXY = IntArray(2)
            alternatives.forEachIndexed { idx, plan ->
                if (idx == clampedSelected || plan.points.size < 2) return@forEachIndexed
                val step = computeRouteOverviewHitSampleStep(plan.points.size)
                var i = 0
                while (i < plan.points.size) {
                    val p = plan.points[i]
                    projectToPixels(p.lat, p.lng, outXY)
                    val dx = screenX - outXY[0]
                    val dy = screenY - outXY[1]
                    val distSq = dx * dx + dy * dy
                    if (distSq <= bestLineDistSq) {
                        bestLineDistSq = distSq
                        bestIdx = idx
                    }
                    i += step
                }
            }
            return bestIdx
        }

        private fun mixSig64(acc: Long, value: Long): Long {
            var z = (acc xor value) * 0x517cc1b727220a95L
            z = (z xor (z ushr 30)) * 0x2545f4914f6cdd1dL
            z = (z xor (z ushr 27)) * 0x4cf5ad432745937fL
            return z xor (z ushr 31)
        }

        internal fun computeLockoutZonesSignaturePure(zones: List<AutoMuteZoneEntity>): Long {
            if (zones.isEmpty()) return 0L
            var sig = mixSig64(0x517cc1b727220a95L, zones.size.toLong())
            for (i in zones.indices) {
                val z = zones[i]
                sig = mixSig64(sig, z.id.hashCode().toLong())
                sig = mixSig64(sig, z.lat.toRawBits())
                sig = mixSig64(sig, z.lng.toRawBits())
                sig = mixSig64(sig, z.radiusMeters.toRawBits())
                sig = mixSig64(sig, (z.radarBand?.hashCode() ?: 0).toLong())
                sig = mixSig64(sig, if (z.enabled) 1L else 0L)
            }
            return if (sig == 0L) 1L else sig
        }

        internal fun computeLocationOverlayDataSignaturePure(
            routeCorridorSignature: Long = 0L,
            selectedRouteIndex: Int = 0,
            isRouteOverviewMode: Boolean = false,
            completedTripSummaryIdHash: Int = 0,
            isDarkTheme: Boolean = true,
            viewThemeOrdinal: Int = -1,
            aheadAlertsCount: Int = 0,
            aheadHeadIdHash: Int = 0,
            aheadTailIdHash: Int = 0,
            rawAlertsCount: Int = 0,
            rawHeadIdHash: Int = 0,
            rawTailIdHash: Int = 0,
            trafficIncidentsCount: Int = 0,
            incidentsHeadIdHash: Int = 0,
            incidentsTailIdHash: Int = 0,
            trafficCamerasCount: Int = 0,
            camerasHeadIdHash: Int = 0,
            camerasTailIdHash: Int = 0,
            threatRouteSegmentsCount: Int = 0,
            detectorGpsPoisCount: Int = 0,
            detectorPoisHeadHash: Int = 0,
            detectorPoisTailHash: Int = 0,
            dismissedSabreAlertIdsCount: Int = 0,
            promotedRlcCamerasCount: Int = 0,
            promotedRlcHeadIdHash: Int = 0,
            promotedRlcTailIdHash: Int = 0,
            upcomingRoadControlsCount: Int = 0,
            roadControlsHeadIdHash: Int = 0,
            roadControlsTailIdHash: Int = 0,
            showHeatmapLayer: Boolean = true,
            showSabreHeatmapLayer: Boolean = true,
            speedCameraAlertsEnabled: Boolean = true,
            redLightCameraAlertsEnabled: Boolean = true,
            showRoadControlsEnabled: Boolean = false,
            hazardScalePct: Int = 100
        ): Long {
            var sig = mixSig64(0x2545f4914f6cdd1dL, routeCorridorSignature)
            sig = mixSig64(sig, selectedRouteIndex.toLong())
            sig = mixSig64(sig, if (isRouteOverviewMode) 1L else 0L)
            sig = mixSig64(sig, completedTripSummaryIdHash.toLong())
            sig = mixSig64(sig, if (isDarkTheme) 1L else 0L)
            sig = mixSig64(sig, viewThemeOrdinal.toLong())
            sig = mixSig64(sig, aheadAlertsCount.toLong())
            sig = mixSig64(sig, aheadHeadIdHash.toLong())
            sig = mixSig64(sig, aheadTailIdHash.toLong())
            sig = mixSig64(sig, rawAlertsCount.toLong())
            sig = mixSig64(sig, rawHeadIdHash.toLong())
            sig = mixSig64(sig, rawTailIdHash.toLong())
            sig = mixSig64(sig, trafficIncidentsCount.toLong())
            sig = mixSig64(sig, incidentsHeadIdHash.toLong())
            sig = mixSig64(sig, incidentsTailIdHash.toLong())
            sig = mixSig64(sig, trafficCamerasCount.toLong())
            sig = mixSig64(sig, camerasHeadIdHash.toLong())
            sig = mixSig64(sig, camerasTailIdHash.toLong())
            sig = mixSig64(sig, threatRouteSegmentsCount.toLong())
            sig = mixSig64(sig, detectorGpsPoisCount.toLong())
            sig = mixSig64(sig, detectorPoisHeadHash.toLong())
            sig = mixSig64(sig, detectorPoisTailHash.toLong())
            sig = mixSig64(sig, dismissedSabreAlertIdsCount.toLong())
            sig = mixSig64(sig, promotedRlcCamerasCount.toLong())
            sig = mixSig64(sig, promotedRlcHeadIdHash.toLong())
            sig = mixSig64(sig, promotedRlcTailIdHash.toLong())
            sig = mixSig64(sig, upcomingRoadControlsCount.toLong())
            sig = mixSig64(sig, roadControlsHeadIdHash.toLong())
            sig = mixSig64(sig, roadControlsTailIdHash.toLong())
            sig = mixSig64(sig, if (showHeatmapLayer) 1L else 0L)
            sig = mixSig64(sig, if (showSabreHeatmapLayer) 1L else 0L)
            sig = mixSig64(sig, if (speedCameraAlertsEnabled) 1L else 0L)
            sig = mixSig64(sig, if (redLightCameraAlertsEnabled) 1L else 0L)
            sig = mixSig64(sig, if (showRoadControlsEnabled) 1L else 0L)
            sig = mixSig64(sig, hazardScalePct.toLong())
            return if (sig == 0L) 1L else sig
        }

        internal data class HeadlightEvalMemoKey(
            val latBucket: Int,
            val lonBucket: Int,
            val hasLiveLocation: Boolean,
            val hasAnyCoordinate: Boolean,
            val epochMinute: Long,
            val modeOrdinal: Int,
            val offsetMinutes: Int,
            val carIsDarkMode: Boolean,
            val isPrecipitating: Boolean
        )

        internal fun buildHeadlightEvalMemoKey(
            liveLat: Double?,
            liveLon: Double?,
            persistedLat: Double?,
            persistedLon: Double?,
            nowEpochMs: Long,
            modeOrdinal: Int,
            offsetMinutes: Int,
            carIsDarkMode: Boolean,
            isPrecipitating: Boolean
        ): HeadlightEvalMemoKey {
            val validLive = MachEHeadlightController.isValidGpsCoordinates(liveLat, liveLon)
            val validPersisted = !validLive &&
                MachEHeadlightController.isValidGpsCoordinates(persistedLat, persistedLon)
            val hasAnyCoord = validLive || validPersisted
            val effLat = when {
                validLive -> liveLat!!
                validPersisted -> persistedLat!!
                else -> 0.0
            }
            val effLon = when {
                validLive -> liveLon!!
                validPersisted -> persistedLon!!
                else -> 0.0
            }
            return HeadlightEvalMemoKey(
                latBucket = if (hasAnyCoord) (effLat / 0.05).roundToInt() else 0,
                lonBucket = if (hasAnyCoord) (effLon / 0.05).roundToInt() else 0,
                hasLiveLocation = validLive,
                hasAnyCoordinate = hasAnyCoord,
                epochMinute = nowEpochMs / 60_000L,
                modeOrdinal = modeOrdinal,
                offsetMinutes = offsetMinutes,
                carIsDarkMode = carIsDarkMode,
                isPrecipitating = isPrecipitating
            )
        }

        internal fun normalizeCircleDrawableSizePx(sizePx: Int): Int =
            sizePx.coerceAtLeast(1)

        internal const val TIGHT_HIGHWAY_ZOOM_RAMP_START_MPH: Double = 45.0
        internal const val TIGHT_HIGHWAY_ZOOM_RAMP_END_MPH: Double = 50.0
        internal const val TIGHT_HIGHWAY_ZOOM_FLOOR: Double = 14.8

        internal const val ENLARGED_ROUTE_PILL_TEXT_SIZE_SP: Float = 25.0f
        internal const val ENLARGED_ROUTE_PILL_H_PAD_DP: Float = 24f
        internal const val ENLARGED_ROUTE_PILL_V_PAD_DP: Float = 13f
        internal const val ENLARGED_ROUTE_PILL_MIN_WIDTH_DP: Float = 122f
        internal const val ENLARGED_ROUTE_PILL_MIN_HEIGHT_DP: Float = 56f
        private const val ENLARGED_ROUTE_PILL_MAX_CACHE: Int = 48

        private val enlargedRoutePillBoldMonospaceTypeface: Typeface by lazy(LazyThreadSafetyMode.PUBLICATION) {
            Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        private val enlargedRoutePillBitmapCache =
            object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
                    size > ENLARGED_ROUTE_PILL_MAX_CACHE
            }

        /**
         * Resolves the effective `zoomOffset` passed to [SpeedAutoZoomController] for the active
         * [HighwayFollowZoomMode].
         *
         * - [HighwayFollowZoomMode.WIDE] (default): returns [baseZoomOffset] verbatim so `v90.11.17`
         *   auto-zoom behavior is 100% unchanged.
         * - [HighwayFollowZoomMode.TIGHT]: smoothly ramps in across `45..50 mph` to hold a
         *   [TIGHT_HIGHWAY_ZOOM_FLOOR] (`14.8`) floor during highway cruising (`>= 50 mph`) while
         *   preserving urban/street zoom (`< 45 mph`), turn anticipation, satellite ceilings, and
         *   compact/low-DPI layout safety.
         */
        internal fun resolveEffectiveZoomOffset(
            speedMph: Double,
            baseZoomOffset: Double,
            highwayFollowZoomMode: HighwayFollowZoomMode,
            isSatelliteMode: Boolean = false,
            isCompactLowDpi: Boolean = false
        ): Double {
            if (highwayFollowZoomMode != HighwayFollowZoomMode.TIGHT) {
                return baseZoomOffset
            }
            val clampedSpeed = speedMph.coerceIn(0.0, 120.0)
            if (clampedSpeed <= TIGHT_HIGHWAY_ZOOM_RAMP_START_MPH) {
                return baseZoomOffset
            }
            val ramp = ((clampedSpeed - TIGHT_HIGHWAY_ZOOM_RAMP_START_MPH) /
                (TIGHT_HIGHWAY_ZOOM_RAMP_END_MPH - TIGHT_HIGHWAY_ZOOM_RAMP_START_MPH))
                .coerceIn(0.0, 1.0)
            val wideBaselineZoom = SpeedAutoZoomController.targetZoomForSpeed(
                speedMph = clampedSpeed,
                distanceToNextTurnMeters = null,
                isSatelliteMode = isSatelliteMode,
                zoomOffset = baseZoomOffset,
                isCompactLowDpi = isCompactLowDpi
            )
            val targetFloor = if (isCompactLowDpi) {
                (TIGHT_HIGHWAY_ZOOM_FLOOR + baseZoomOffset.coerceAtMost(0.0))
                    .coerceAtLeast(SpeedAutoZoomController.MIN_ZOOM)
            } else {
                TIGHT_HIGHWAY_ZOOM_FLOOR
            }
            val requiredBoost = (targetFloor - wideBaselineZoom).coerceAtLeast(0.0)
            return baseZoomOffset + (requiredBoost * ramp)
        }

        /**
         * Combines a route callout pill's time label with an optional EV battery-percent delta
         * (`+3 min • ⚡ +0.5%`, `+2 min • ⚡ -1.5%`). Omits negligible (`0.0%`) deltas to reduce clutter.
         */
        internal fun formatRouteOverviewPillLabel(
            baseLabel: String,
            evBatteryDelta: EvRangeEstimator.RouteEvBatteryDelta?
        ): String {
            if (evBatteryDelta == null || evBatteryDelta.isNegligible) return baseLabel
            return "$baseLabel • ${evBatteryDelta.formatCompactPillLabel()}"
        }

        /**
         * Renders an enlarged, high-contrast Android Auto on-map route callout capsule legible at a
         * glance on SYNC 4A for both the selected primary route (`40 min`) and alternative routes
         * (`+3 min • ⚡ +0.5%`), with two-tone semantic accent coloring for non-negligible EV deltas.
         */
        internal fun createEnlargedRoutePillBitmap(
            pill: RouteDeltaPillModel,
            evBatteryDelta: EvRangeEstimator.RouteEvBatteryDelta? = null,
            isDarkMap: Boolean = true,
            density: Float = 1.5f,
            textScaleMultiplier: Float = 1.0f
        ): Bitmap {
            val d = density.coerceAtLeast(1f)
            val scale = textScaleMultiplier.coerceIn(1.0f, 1.28f)
            val activeDelta = evBatteryDelta?.takeUnless { it.isNegligible }
            val evCompact = activeDelta?.formatCompactPillLabel()
            val cacheKey = "aa_enlarged_v2|${pill.text}|${evCompact.orEmpty()}|" +
                "${activeDelta?.isBatterySaving == true}|${pill.isSelected}|${pill.isFaster}|" +
                "${pill.isSameEta}|$isDarkMap|${(d * 10f).roundToInt()}|${(scale * 100f).roundToInt()}"
            synchronized(enlargedRoutePillBitmapCache) {
                enlargedRoutePillBitmapCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
            }

            val textSizePx = ENLARGED_ROUTE_PILL_TEXT_SIZE_SP * scale * d
            val textTypeface = enlargedRoutePillBoldMonospaceTypeface
            val baseTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = textTypeface
                color = Color.WHITE
                isSubpixelText = true
            }
            val sepTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = textTypeface
                color = Color.rgb(203, 213, 225) // #CBD5E1
                isSubpixelText = true
            }
            val evTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = textTypeface
                color = if (activeDelta?.isBatterySaving == true) {
                    Color.rgb(74, 222, 128) // #4ADE80 vivid emerald
                } else {
                    Color.rgb(251, 191, 36) // #FBBF24 vivid amber
                }
                isSubpixelText = true
            }
            val textHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = textTypeface
                color = Color.argb(245, 2, 6, 23)
                style = Paint.Style.STROKE
                strokeWidth = (2.8f * d).coerceAtLeast(2.4f)
                strokeJoin = Paint.Join.ROUND
                isSubpixelText = true
            }

            val baseText = pill.text
            val sepText = if (evCompact != null) " • " else ""
            val baseW = baseTextPaint.measureText(baseText)
            val sepW = if (sepText.isNotEmpty()) sepTextPaint.measureText(sepText) else 0f
            val evW = if (evCompact != null) evTextPaint.measureText(evCompact) else 0f
            val totalTextWidth = baseW + sepW + evW
            val fm = baseTextPaint.fontMetrics
            val textHeight = fm.descent - fm.ascent

            val hPad = ENLARGED_ROUTE_PILL_H_PAD_DP * d
            val vPad = ENLARGED_ROUTE_PILL_V_PAD_DP * d
            val pillW = (totalTextWidth + hPad * 2f).coerceAtLeast(ENLARGED_ROUTE_PILL_MIN_WIDTH_DP * d)
            val pillH = (textHeight + vPad * 2f).coerceAtLeast(ENLARGED_ROUTE_PILL_MIN_HEIGHT_DP * d)

            val marginX = 10f * d
            val marginY = kotlin.math.max(10f * d, (64f * d - pillH) * 0.5f)
            val totalW = (pillW + marginX * 2f).roundToInt().coerceAtLeast((128f * d).roundToInt())
            val totalH = (pillH + marginY * 2f).roundToInt().coerceAtLeast((64f * d).roundToInt())

            val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            val pillLeft = (totalW - pillW) * 0.5f
            val pillTop = (totalH - pillH) * 0.5f
            val pillRect = RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            val cornerRadius = pillH * 0.5f

            val shadowRect = RectF(pillRect).apply { offset(0f, 4.2f * d) }
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(240, 0, 0, 0)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

            val outerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(245, 2, 6, 23)
                style = Paint.Style.STROKE
                strokeWidth = (6.0f * d).coerceAtLeast(5.0f)
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, outerHaloPaint)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (pill.isSelected) {
                    Color.argb(255, 2, 132, 199) // Vivid Ocean Cyan #0284C7
                } else {
                    Color.argb(255, 6, 11, 22)   // High-Contrast Deep Obsidian #060B16
                }
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = when {
                    pill.isSelected -> Color.rgb(56, 229, 255)   // #38E5FF
                    pill.isFaster -> Color.rgb(34, 197, 94)      // #22C55E
                    pill.isSameEta -> Color.rgb(248, 250, 252)   // #F8FAFC
                    else -> Color.rgb(251, 191, 36)              // #FBBF24
                }
                style = Paint.Style.STROKE
                strokeWidth = (3.8f * d).coerceAtLeast(3.4f)
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, borderPaint)

            var cursorX = pillRect.centerX() - totalTextWidth * 0.5f
            val textBaselineY = pillRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(baseText, cursorX, textBaselineY, textHaloPaint)
            canvas.drawText(baseText, cursorX, textBaselineY, baseTextPaint)
            if (evCompact != null) {
                cursorX += baseW
                canvas.drawText(sepText, cursorX, textBaselineY, textHaloPaint)
                canvas.drawText(sepText, cursorX, textBaselineY, sepTextPaint)
                cursorX += sepW
                canvas.drawText(evCompact, cursorX, textBaselineY, textHaloPaint)
                canvas.drawText(evCompact, cursorX, textBaselineY, evTextPaint)
            }

            synchronized(enlargedRoutePillBitmapCache) {
                enlargedRoutePillBitmapCache[cacheKey] = bmp
            }
            return bmp
        }

        internal fun createEnlargedRoutePillDrawable(
            context: Context,
            pill: RouteDeltaPillModel,
            evBatteryDelta: EvRangeEstimator.RouteEvBatteryDelta? = null,
            isDarkMap: Boolean = true,
            densityOverride: Float? = null,
            textScaleMultiplier: Float = 1.0f
        ): Drawable {
            val d = (densityOverride ?: context.resources.displayMetrics.density).coerceAtLeast(1f)
            return BitmapDrawable(
                context.resources,
                createEnlargedRoutePillBitmap(
                    pill = pill,
                    evBatteryDelta = evBatteryDelta,
                    isDarkMap = isDarkMap,
                    density = d,
                    textScaleMultiplier = textScaleMultiplier
                )
            ).apply {
                isFilterBitmap = true
                paint.isFilterBitmap = true
                paint.isAntiAlias = true
            }
        }
    }

    private val surfaceHandler = Handler(Looper.getMainLooper())
    private var lastVehicleAvatarKey: VehicleAvatarRenderKey? = null
    private var detectorGpsPoisObserverJob: Job? = null
    private val circleDrawableCache = mutableMapOf<String, Drawable>()
    private var panScrollResidualX: Float = 0f
    private var panScrollResidualY: Float = 0f
    private var lastPanOrientationDeg: Float = Float.NaN
    private var lastRouteCorridorWasActive: Boolean = false
    private var lastValidTravelHeadingDeg: Float? = null
    private var lastRouteCorridorSignature: Long = 0L
    private var lastPolylineSwapAtMs: Long = 0L
    private var lastObservedRouteAltIndex: Int = -1
    private var autoZoomMirrorSmoothedSpeedMph: Double? = null
    private var lastAppliedHighwayFollowZoomMode: HighwayFollowZoomMode? = null
    private val poseInterpolator = PoseInterpolator()
    private var isPoseLoopRunning: Boolean = false
    private var isPoseFrameCallbackScheduled: Boolean = false
    private var scheduledPoseDecorViewRef: WeakReference<View>? = null
    private var lastPoseFrameSpeedMph: Double = 0.0
    internal var activeRouteProjectionCache: RouteProjectionCache? = null
        private set
    private var activeRouteProjectionSignature: Long = 0L
    private val pendingLiveSabreAlertsById =
        object : LinkedHashMap<String, RoadAlert>(64, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RoadAlert>?): Boolean =
                size > MAX_PENDING_LIVE_SABRE_ALERTS
        }
    private var isSabreCoalescedUpdateScheduled: Boolean = false
    private var lastSabreCoalescedUpdateUptimeMs: Long = 0L
    private var lastOverlayRebuildAtMs: Long = 0L
    private var lastOverlayRebuildPoint: LatLngPoint? = null
    private var lastLocationOverlayDataSig: Long = 0L
    private var lastRenderedLockoutZoneSigLong: Long? = null
    private var lastHeadlightMemoKey: HeadlightEvalMemoKey? = null
    private var lastHeadlightMemoResult: Boolean = true
    private var wasInPinHoldOrGarageMute: Boolean = false
    private var hasReceivedLiveMovingPose: Boolean = false
    private var lastMapPanAtMs: Long = 0L
    private var stationarySinceAtMs: Long = 0L
    private var lastVectorLabelApiKey: String? = null
    private var lastVectorLabelDensity: Float = Float.NaN
    private var lastSabreMapRef: WeakReference<MapView>? = null
    private val sabreMarkerPool = HashMap<String, Marker>(64)
    private val attachedSabreMarkers: MutableSet<Marker> =
        Collections.newSetFromMap(IdentityHashMap(64))
    private var lastIncidentMapRef: WeakReference<MapView>? = null
    private val incidentMarkerPool = HashMap<String, Marker>(32)
    private val attachedIncidentMarkers: MutableSet<Marker> =
        Collections.newSetFromMap(IdentityHashMap(32))
    private var lastLiveTrailSamplePoint: LatLngPoint? = null
    private var lastLiveTrailSampleAtMs: Long = 0L
    private var lastObservedBreadcrumbSessionStartedAtMs: Long = 0L
    private var lastLoggedAutoMapThemeMessage: String? = null
    private var lastAppliedHorizontalOffsetXPx: Int = Int.MIN_VALUE
    private var lastAppliedVerticalOffsetYPx: Int = Int.MIN_VALUE
    private var isApplyingAuthoritativeMapOffset: Boolean = false
    private var isInitialMapViewAttaching: Boolean = false
    private var stationaryCameraLatched: Boolean? = null
    private val cameraOffsetInterpolator = CameraFocalOffsetInterpolator()
    private var carVerticalAnchorPreviewObserverJob: Job? = null
    private var attachedSurfaceRootRef: WeakReference<View>? = null
    private val mapWindowLocScratch = IntArray(2)
    private val viewWindowLocScratch = IntArray(2)

    private val rootPreDrawOffsetGuard = android.view.ViewTreeObserver.OnPreDrawListener {
        val map = screen.osmMapView
        if (map != null &&
            (lastAppliedHorizontalOffsetXPx != 0 || lastAppliedVerticalOffsetYPx != 0) &&
            (!RadarAppState.settings.value.mapHeadingUp ||
                screen.isMapPanned ||
                screen.isInPanMode ||
                screen.isRouteOverviewMode ||
                screen.completedTripSummary != null)
        ) {
            if (resetVerticalMapCenterOffsetImmediate(map) && !screen.isOsmMapPaused) {
                map.invalidate()
            }
        }
        true
    }

    private fun resolveViewHorizontalSpanInMap(
        map: MapView,
        view: View?,
        returnRight: Boolean
    ): Int {
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return -1
        }
        val mapParent = map.parent as? View
        var accX = 0f
        var cur: View? = view
        var reachedMapAncestor = false
        while (cur != null) {
            if (cur.visibility != View.VISIBLE) return -1
            if (cur === map) {
                reachedMapAncestor = true
                break
            }
            if (mapParent != null && cur === mapParent) {
                accX -= (map.left + map.translationX)
                reachedMapAncestor = true
                break
            }
            val parentView = cur.parent as? View
            accX += cur.left + cur.translationX - (parentView?.scrollX ?: 0)
            cur = parentView
        }
        val leftPx = if (reachedMapAncestor) {
            accX.roundToInt()
        } else {
            var p: android.view.ViewParent? = view.parent
            while (p is View) {
                if (p.visibility != View.VISIBLE) return -1
                p = p.parent
            }
            map.getLocationInWindow(mapWindowLocScratch)
            view.getLocationInWindow(viewWindowLocScratch)
            viewWindowLocScratch[0] - mapWindowLocScratch[0]
        }
        return if (returnRight) leftPx + view.width else leftPx
    }

    private fun resolveViewVerticalSpanInMap(
        map: MapView,
        view: View?,
        returnBottom: Boolean
    ): Int {
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return -1
        }
        val mapParent = map.parent as? View
        var accY = 0f
        var cur: View? = view
        var reachedMapAncestor = false
        while (cur != null) {
            if (cur.visibility != View.VISIBLE) return -1
            if (cur === map) {
                reachedMapAncestor = true
                break
            }
            if (mapParent != null && cur === mapParent) {
                accY -= (map.top + map.translationY)
                reachedMapAncestor = true
                break
            }
            val parentView = cur.parent as? View
            accY += cur.top + cur.translationY - (parentView?.scrollY ?: 0)
            cur = parentView
        }
        val topPx = if (reachedMapAncestor) {
            accY.roundToInt()
        } else {
            var p: android.view.ViewParent? = view.parent
            while (p is View) {
                if (p.visibility != View.VISIBLE) return -1
                p = p.parent
            }
            map.getLocationInWindow(mapWindowLocScratch)
            view.getLocationInWindow(viewWindowLocScratch)
            viewWindowLocScratch[1] - mapWindowLocScratch[1]
        }
        return if (returnBottom) topPx + view.height else topPx
    }

    private fun resolveFollowCameraCenterGeoPoint(): GeoPoint? =
        screen.interpolatedAvatarPoint?.let { GeoPoint(it.lat, it.lng) }
            ?: RadarAppState.currentLocation.value?.let { GeoPoint(it.latitude, it.longitude) }
            ?: screen.lastCameraCenterPoint

    private fun evaluateActivePreviewAnchorAndAutoCancel(
        nowUptimeMs: Long,
        liveSpeedMph: Double,
        mapHeadingUp: Boolean,
        isFollowLocked: Boolean,
        isOverviewMode: Boolean,
        hasCompletedTripSummary: Boolean
    ): Pair<CarVerticalAnchorPreviewState, Float>? {
        val preview = RadarAppState.carVerticalAnchorPreview.value ?: return null
        val totalDurationMs = preview.totalDurationMs
        val elapsedMs = nowUptimeMs - preview.startedAtUptimeMs
        if (CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = liveSpeedMph,
                mapHeadingUp = mapHeadingUp,
                isFollowLocked = isFollowLocked,
                isOverviewMode = isOverviewMode,
                hasCompletedTripSummary = hasCompletedTripSummary
            ) ||
            totalDurationMs <= 0L ||
            elapsedMs >= totalDurationMs
        ) {
            RadarAppState.clearCarVerticalAnchorPreview()
            return null
        }
        val evaluatedPct = preview.evaluatePreviewAnchorPct(
            nowUptimeMs = nowUptimeMs,
            restAnchorPct = 50f
        )
        if (evaluatedPct == null || !evaluatedPct.isFinite()) {
            if (nowUptimeMs >= preview.startedAtUptimeMs) {
                RadarAppState.clearCarVerticalAnchorPreview()
            }
            return null
        }
        return preview to evaluatedPct
    }

    private fun hasActivePreviewEnvelope(nowUptimeMs: Long): Boolean {
        val preview = RadarAppState.carVerticalAnchorPreview.value ?: return false
        val hasCompletedTripSummary = screen.completedTripSummary != null
        val isOverviewMode = screen.isRouteOverviewMode
        val isFollowLocked = !screen.isMapPanned &&
            !screen.isInPanMode &&
            !isOverviewMode &&
            !hasCompletedTripSummary
        val mapHeadingUp = RadarAppState.settings.value.mapHeadingUp
        val liveSpeedMph = resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value)
        return evaluateActivePreviewAnchorAndAutoCancel(
            nowUptimeMs = nowUptimeMs,
            liveSpeedMph = liveSpeedMph,
            mapHeadingUp = mapHeadingUp,
            isFollowLocked = isFollowLocked,
            isOverviewMode = isOverviewMode,
            hasCompletedTripSummary = hasCompletedTripSummary
        ) != null
    }

    private fun isCameraOffsetOrPreviewAnimating(nowUptimeMs: Long): Boolean {
        val previewActive = hasActivePreviewEnvelope(nowUptimeMs)
        val glideActive = cameraOffsetInterpolator.isAnimating(nowUptimeMs)
        return previewActive || glideActive
    }

    private fun wakePoseFrameLoopForCameraGlideOrPreview(
        nowUptimeMs: Long = SystemClock.uptimeMillis()
    ) {
        if (!canRunPoseFrameLoop()) return
        if (!isCameraOffsetOrPreviewAnimating(nowUptimeMs)) return
        isPoseLoopRunning = true
        if (!isPoseFrameCallbackScheduled) {
            scheduleNextPoseFrame()
        }
    }

    private fun handleCarVerticalAnchorPreviewUpdate(preview: CarVerticalAnchorPreviewState?) {
        val nowUptimeMs = SystemClock.uptimeMillis()
        val hasCompletedTripSummary = screen.completedTripSummary != null
        val isOverviewMode = screen.isRouteOverviewMode
        val isFollowLocked = !screen.isMapPanned &&
            !screen.isInPanMode &&
            !isOverviewMode &&
            !hasCompletedTripSummary
        val mapHeadingUp = RadarAppState.settings.value.mapHeadingUp
        val liveSpeedMph = resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value)
        if (preview != null) {
            val totalDurationMs = preview.totalDurationMs
            val elapsedMs = nowUptimeMs - preview.startedAtUptimeMs
            if (CarVerticalAnchorPreviewState.shouldCancelImmediate(
                    liveSpeedMph = liveSpeedMph,
                    mapHeadingUp = mapHeadingUp,
                    isFollowLocked = isFollowLocked,
                    isOverviewMode = isOverviewMode,
                    hasCompletedTripSummary = hasCompletedTripSummary
                ) ||
                totalDurationMs <= 0L ||
                elapsedMs >= totalDurationMs
            ) {
                RadarAppState.clearCarVerticalAnchorPreview()
                return
            }
        }
        val map = screen.osmMapView ?: return
        val offsetChanged = syncVerticalMapCenterOffsetAfterRotation(
            map = map,
            nowUptimeMs = nowUptimeMs,
            recenterOnOffsetChange = true
        )
        if (offsetChanged && !screen.isOsmMapPaused) {
            map.invalidate()
        }
        wakePoseFrameLoopForCameraGlideOrPreview(nowUptimeMs)
    }

    private fun resolveCurrentLiveMapOffsetPx(
        map: MapView,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
        forceImmediate: Boolean = false
    ): CameraFocalOffsetPx {
        val hasCompletedTripSummary = screen.completedTripSummary != null
        val isOverviewMode = screen.isRouteOverviewMode
        val isFollowLocked = !screen.isMapPanned &&
            !screen.isInPanMode &&
            !isOverviewMode &&
            !hasCompletedTripSummary
        val mapHeadingUp = RadarAppState.settings.value.mapHeadingUp
        val liveSpeedMph = resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value)
        val activePreviewPair = evaluateActivePreviewAnchorAndAutoCancel(
            nowUptimeMs = nowUptimeMs,
            liveSpeedMph = liveSpeedMph,
            mapHeadingUp = mapHeadingUp,
            isFollowLocked = isFollowLocked,
            isOverviewMode = isOverviewMode,
            hasCompletedTripSummary = hasCompletedTripSummary
        )
        if (!mapHeadingUp ||
            !isFollowLocked ||
            isOverviewMode ||
            hasCompletedTripSummary
        ) {
            return cameraOffsetInterpolator.resetImmediate(CameraFocalOffsetPx(0, 0))
        }
        val metrics = screen.viewportMetrics
        val canvasW = map.width.takeIf { it > 0 } ?: metrics.surfaceWidthPx
        val canvasH = map.height.takeIf { it > 0 } ?: metrics.surfaceHeightPx
        if (canvasH <= 0) {
            return CameraFocalOffsetPx(0, 0)
        }
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val sessionBottom = resolveViewVerticalSpanInMap(
            map = map,
            view = screen.drivingSessionPanelView,
            returnBottom = true
        )
        val measuredTopOccupied = if (playCompliant) {
            maxOf(metrics.visibleTopInsetPx, sessionBottom.coerceAtLeast(0))
        } else {
            val barBottom = resolveViewVerticalSpanInMap(
                map = map,
                view = screen.topMergedRowView,
                returnBottom = true
            )
            val stackBottom = resolveViewVerticalSpanInMap(
                map = map,
                view = screen.topLeftTurnStackView,
                returnBottom = true
            )
            maxOf(barBottom, stackBottom, sessionBottom, 0)
        }
        val bottomLeftTop = resolveViewVerticalSpanInMap(
            map = map,
            view = screen.bottomLeftContainer,
            returnBottom = false
        )
        val bottomRightTop = resolveViewVerticalSpanInMap(
            map = map,
            view = screen.hudContainer,
            returnBottom = false
        )
        val measuredBottomLeft = if (bottomLeftTop in 0..canvasH) canvasH - bottomLeftTop else 0
        val measuredBottomRight = if (bottomRightTop in 0..canvasH) canvasH - bottomRightTop else 0
        val measuredBottomOccupied = maxOf(measuredBottomLeft, measuredBottomRight)
        val measuredLeftOccupied = if (playCompliant) metrics.visibleLeftInsetPx else 0
        val measuredRightOccupied = if (playCompliant) {
            metrics.visibleRightInsetPx
        } else {
            val railLeft = resolveViewHorizontalSpanInMap(
                map = map,
                view = screen.rightActionRailView,
                returnRight = false
            )
            if (canvasW > 0 && railLeft in 0..canvasW) (canvasW - railLeft).coerceAtLeast(0) else 0
        }
        val prevStationary = stationaryCameraLatched ?: screen.lastCameraStationaryState
        val nextStationary = metrics.isStationarySpeedMph(liveSpeedMph, prevStationary)
        stationaryCameraLatched = nextStationary
        screen.lastCameraStationaryState = nextStationary

        val activePreview = activePreviewPair?.first
        val activePreviewPct = activePreviewPair?.second
        val anchorPct = activePreview?.targetAnchorPct
            ?: RadarAppState.activeVehicleProfile.value.aaCarVerticalAnchorPct
        val target = resolveAuthoritativeMapCenterOffsetPx(
            metrics = metrics,
            mapHeadingUp = true,
            isFollowLocked = true,
            isOverviewMode = false,
            hasCompletedTripSummary = false,
            canvasHeightPx = canvasH,
            liveSpeedMph = liveSpeedMph,
            aaCarVerticalAnchorPct = anchorPct,
            measuredTopOccupiedPx = measuredTopOccupied,
            measuredBottomOccupiedPx = measuredBottomOccupied,
            measuredLeftOccupiedPx = measuredLeftOccupied,
            measuredRightOccupiedPx = measuredRightOccupied,
            previousIsStationary = prevStationary,
            previewAnchorPct = activePreviewPct
        )
        val immediate = forceImmediate ||
            isInitialMapViewAttaching ||
            activePreviewPct != null ||
            lastAppliedHorizontalOffsetXPx == Int.MIN_VALUE ||
            lastAppliedVerticalOffsetYPx == Int.MIN_VALUE
        return cameraOffsetInterpolator.updateTarget(
            target = target,
            nowUptimeMs = nowUptimeMs,
            immediate = immediate
        )
    }

    private fun applyAuthoritativeMapCenterOffset(
        map: MapView,
        offsetXPx: Int,
        offsetYPx: Int
    ): Boolean {
        val changed = lastAppliedHorizontalOffsetXPx != offsetXPx ||
            lastAppliedVerticalOffsetYPx != offsetYPx
        lastAppliedHorizontalOffsetXPx = offsetXPx
        lastAppliedVerticalOffsetYPx = offsetYPx
        screen.lastCameraSafeOffsetX = offsetXPx
        screen.lastCameraSafeOffsetY = offsetYPx
        isApplyingAuthoritativeMapOffset = true
        try {
            map.setMapCenterOffset(offsetXPx, offsetYPx)
        } finally {
            isApplyingAuthoritativeMapOffset = false
        }
        return changed
    }

    private fun syncVerticalMapCenterOffsetAfterRotation(
        map: MapView,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
        forceImmediate: Boolean = false,
        recenterOnOffsetChange: Boolean = false
    ): Boolean {
        val sampled = resolveCurrentLiveMapOffsetPx(
            map = map,
            nowUptimeMs = nowUptimeMs,
            forceImmediate = forceImmediate
        )
        val changed = if (lastAppliedHorizontalOffsetXPx == sampled.offsetX &&
            lastAppliedVerticalOffsetYPx == sampled.offsetY
        ) {
            screen.lastCameraSafeOffsetX = sampled.offsetX
            screen.lastCameraSafeOffsetY = sampled.offsetY
            false
        } else {
            applyAuthoritativeMapCenterOffset(map, sampled.offsetX, sampled.offsetY)
        }
        if (changed &&
            recenterOnOffsetChange &&
            RadarAppState.settings.value.mapHeadingUp &&
            !screen.isMapPanned &&
            !screen.isInPanMode &&
            !screen.isRouteOverviewMode &&
            screen.completedTripSummary == null
        ) {
            val targetGeo = resolveFollowCameraCenterGeoPoint()
            if (targetGeo != null) {
                screen.lastCameraCenterPoint = targetGeo
                map.controller.setCenter(targetGeo)
            }
        }
        wakePoseFrameLoopForCameraGlideOrPreview(nowUptimeMs)
        return changed
    }

    internal fun resetVerticalMapCenterOffsetImmediate(map: MapView): Boolean {
        cameraOffsetInterpolator.resetImmediate(CameraFocalOffsetPx(0, 0))
        if (RadarAppState.carVerticalAnchorPreview.value != null) {
            RadarAppState.clearCarVerticalAnchorPreview()
        }
        screen.lastCameraSafeOffsetX = 0
        screen.lastCameraSafeOffsetY = 0
        if (lastAppliedHorizontalOffsetXPx == 0 && lastAppliedVerticalOffsetYPx == 0) {
            return false
        }
        return applyAuthoritativeMapCenterOffset(map, 0, 0)
    }

    private fun syncMapRotationAndVerticalOffsetForActiveState(invalidateMap: Boolean) {
        val map = screen.osmMapView ?: return
        val isOverviewMode = screen.isRouteOverviewMode || screen.completedTripSummary != null
        if (isOverviewMode) {
            if (screen.completedTripSummary == null && screen.lastAppliedMapOrientationDeg != 0f) {
                screen.lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
            }
            val resetChanged = resetVerticalMapCenterOffsetImmediate(map)
            if (resetChanged && invalidateMap && !screen.isOsmMapPaused) {
                map.invalidate()
            }
            return
        }
        val isFollowLocked = !screen.isMapPanned && !screen.isInPanMode
        val mapHeadingUp = RadarAppState.settings.value.mapHeadingUp
        if (mapHeadingUp && isFollowLocked) {
            val guardedHeading = resolveGuardedAvatarHeadingDeg()
            if (guardedHeading != null) {
                val prevOrient = screen.lastAppliedMapOrientationDeg
                if (prevOrient == null ||
                    abs(PoseInterpolator.shortestArcDeltaDeg(prevOrient, guardedHeading)) >
                    PoseInterpolator.HEADING_JITTER_DEADBAND_DEG
                ) {
                    screen.lastAppliedMapOrientationDeg = guardedHeading
                    map.setMapOrientation(-guardedHeading)
                }
            }
        } else if (!mapHeadingUp && screen.lastAppliedMapOrientationDeg != 0f) {
            screen.lastAppliedMapOrientationDeg = 0f
            map.setMapOrientation(0f)
        }
        // Apply vertical offset strictly AFTER map rotation is applied:
        val offsetChanged = syncVerticalMapCenterOffsetAfterRotation(map)
        if (offsetChanged) {
            if (isFollowLocked) {
                val targetGeo = screen.interpolatedAvatarPoint?.let { GeoPoint(it.lat, it.lng) }
                    ?: RadarAppState.currentLocation.value?.let { GeoPoint(it.latitude, it.longitude) }
                    ?: screen.lastCameraCenterPoint
                if (targetGeo != null) {
                    screen.lastCameraCenterPoint = targetGeo
                    map.controller.setCenter(targetGeo)
                }
            }
            if (invalidateMap && !screen.isOsmMapPaused) {
                map.invalidate()
            }
        }
    }

    private fun canRunPoseFrameLoop(): Boolean = shouldRunPoseFrameLoop(
        hasOsmMapView = screen.osmMapView != null,
        isOsmMapPaused = screen.isOsmMapPaused,
        isPresentationShowing = screen.presentation?.isShowing == true,
        hasVirtualDisplay = screen.virtualDisplay != null,
        hasCompletedTripSummary = screen.completedTripSummary != null,
        isRouteOverviewMode = screen.isRouteOverviewMode
    )

    private fun cancelPendingPoseFrameCallbacks() {
        surfaceHandler.removeCallbacks(poseFrameRunnable)
        scheduledPoseDecorViewRef?.get()?.removeCallbacks(poseFrameRunnable)
        screen.presentation?.window?.decorView?.removeCallbacks(poseFrameRunnable)
        scheduledPoseDecorViewRef = null
    }

    private fun scheduleNextPoseFrame() {
        if (isPoseFrameCallbackScheduled) return
        cancelPendingPoseFrameCallbacks()
        isPoseFrameCallbackScheduled = true
        val decorView = screen.presentation?.window?.decorView
        if (decorView != null && decorView.isAttachedToWindow) {
            scheduledPoseDecorViewRef = WeakReference(decorView)
            decorView.postOnAnimation(poseFrameRunnable)
        } else {
            scheduledPoseDecorViewRef = null
            surfaceHandler.postDelayed(poseFrameRunnable, POSE_FRAME_INTERVAL_MS)
        }
    }

    private val poseFrameRunnable = object : Runnable {
        override fun run() {
            isPoseFrameCallbackScheduled = false
            scheduledPoseDecorViewRef = null
            if (!isPoseLoopRunning || !canRunPoseFrameLoop()) {
                stopPoseFrameLoop()
                return
            }
            val map = screen.osmMapView ?: run {
                stopPoseFrameLoop()
                return
            }
            val nowUptimeMs = SystemClock.uptimeMillis()
            val pose = poseInterpolator.sample(nowUptimeMs)
            if (pose != null) {
                applyRenderedPoseToMap(
                    map = map,
                    pose = pose,
                    invalidateMap = true,
                    nowUptimeMs = nowUptimeMs
                )
            } else {
                val offsetChanged = syncVerticalMapCenterOffsetAfterRotation(
                    map = map,
                    nowUptimeMs = nowUptimeMs,
                    recenterOnOffsetChange = true
                )
                if (offsetChanged && !screen.isOsmMapPaused) {
                    map.invalidate()
                }
            }
            val cameraOrPreviewActive = isCameraOffsetOrPreviewAnimating(nowUptimeMs)
            val isStationary = lastPoseFrameSpeedMph < HEADING_LOCK_MIN_SPEED_MPH
            val poseActive = pose != null &&
                !poseInterpolator.isComplete(nowUptimeMs) &&
                !(isStationary && !poseInterpolator.hasSignificantPositionDelta())
            if ((!poseActive && !cameraOrPreviewActive) || !canRunPoseFrameLoop()) {
                stopPoseFrameLoop()
            } else {
                isPoseLoopRunning = true
                scheduleNextPoseFrame()
            }
        }
    }

    private fun stopPoseFrameLoop() {
        isPoseLoopRunning = false
        isPoseFrameCallbackScheduled = false
        cancelPendingPoseFrameCallbacks()
    }

    private fun startPoseFrameLoopIfNeeded(
        nowUptimeMs: Long,
        isStationaryPoseSpeed: Boolean = lastPoseFrameSpeedMph < HEADING_LOCK_MIN_SPEED_MPH
    ) {
        if (!canRunPoseFrameLoop()) {
            stopPoseFrameLoop()
            return
        }
        val cameraOrPreviewActive = isCameraOffsetOrPreviewAnimating(nowUptimeMs)
        val poseActive = !poseInterpolator.isComplete(nowUptimeMs) &&
            !(isStationaryPoseSpeed && !poseInterpolator.hasSignificantPositionDelta())
        if (!poseActive && !cameraOrPreviewActive) {
            stopPoseFrameLoop()
            return
        }
        isPoseLoopRunning = true
        if (!isPoseFrameCallbackScheduled) {
            scheduleNextPoseFrame()
        }
    }

    internal fun syncActiveRouteProjectionCache(
        routePoints: List<LatLngPoint> = screen.routePoints
    ): RouteProjectionCache? {
        if (routePoints.size < 2) {
            activeRouteProjectionCache = null
            activeRouteProjectionSignature = 0L
            return null
        }
        val current = activeRouteProjectionCache
        if (current != null && current.route === routePoints && current.route.size == routePoints.size) {
            return current
        }
        val sig = RouteProjectionCache.computeRouteSignature(routePoints)
        if (current != null && activeRouteProjectionSignature == sig) {
            return current
        }
        return RouteProjectionCache(route = routePoints, routeSignature = sig).also {
            activeRouteProjectionCache = it
            activeRouteProjectionSignature = sig
        }
    }

    private val coalescedSabreUpdateRunnable = Runnable {
        val batch: List<RoadAlert>
        synchronized(pendingLiveSabreAlertsById) {
            isSabreCoalescedUpdateScheduled = false
            lastSabreCoalescedUpdateUptimeMs = SystemClock.uptimeMillis()
            batch = if (pendingLiveSabreAlertsById.isEmpty()) {
                emptyList()
            } else {
                ArrayList(pendingLiveSabreAlertsById.values).also {
                    pendingLiveSabreAlertsById.clear()
                }
            }
        }
        if (batch.isNotEmpty()) {
            appendLiveSabreAlertsToHeatmap(batch)
        }
        renderSabreMarkers()
    }

    internal fun scheduleCoalescedSabreSurfaceUpdate(alerts: List<RoadAlert>) {
        val delayMs: Long
        synchronized(pendingLiveSabreAlertsById) {
            for (i in alerts.indices) {
                val alert = alerts[i]
                pendingLiveSabreAlertsById[alert.id] = alert
            }
            if (isSabreCoalescedUpdateScheduled) return
            isSabreCoalescedUpdateScheduled = true
            delayMs = computeCoalescedSabreDelayMs(
                nowUptimeMs = SystemClock.uptimeMillis(),
                lastRunUptimeMs = lastSabreCoalescedUpdateUptimeMs
            )
        }
        surfaceHandler.removeCallbacks(coalescedSabreUpdateRunnable)
        if (delayMs <= 0L) {
            surfaceHandler.post(coalescedSabreUpdateRunnable)
        } else {
            surfaceHandler.postDelayed(coalescedSabreUpdateRunnable, delayMs)
        }
    }

    private fun applyRenderedPoseToMap(
        map: MapView,
        pose: VehiclePose,
        invalidateMap: Boolean,
        nowUptimeMs: Long = SystemClock.uptimeMillis()
    ) {
        val geo = GeoPoint(pose.lat, pose.lon)
        screen.interpolatedAvatarPoint = LatLngPoint(pose.lat, pose.lon)
        val marker = screen.vehicleMarker
        marker?.position = geo

        val isOverviewMode = screen.isRouteOverviewMode || screen.completedTripSummary != null
        val isFollowLocked = !screen.isMapPanned && !screen.isInPanMode && !isOverviewMode
        val mapHeadingUp = RadarAppState.settings.value.mapHeadingUp
        val headingUp = mapHeadingUp && !isOverviewMode
        val headingDeg = pose.headingDeg
        if (headingUp) {
            marker?.rotation = 0f
            if (isFollowLocked) {
                val prevOrient = screen.lastAppliedMapOrientationDeg
                if (prevOrient == null ||
                    abs(PoseInterpolator.shortestArcDeltaDeg(prevOrient, headingDeg)) > PoseInterpolator.HEADING_JITTER_DEADBAND_DEG
                ) {
                    screen.lastAppliedMapOrientationDeg = headingDeg
                    map.setMapOrientation(-headingDeg)
                }
            }
        } else {
            if (screen.completedTripSummary == null && screen.lastAppliedMapOrientationDeg != 0f) {
                screen.lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
            }
            marker?.rotation = -headingDeg
        }

        // Strictly AFTER map rotation is applied:
        syncVerticalMapCenterOffsetAfterRotation(map = map, nowUptimeMs = nowUptimeMs)

        if (isFollowLocked) {
            screen.lastCameraCenterPoint = geo
            map.controller.setCenter(geo)
        }

        if (invalidateMap && !screen.isOsmMapPaused) {
            map.invalidate()
        }
    }

    private fun computeLocationOverlayDataSignature(): Long {
        val settings = RadarAppState.settings.value
        val ahead = screen.aheadAlerts
        val raw = screen.rawAlerts
        val incidents = screen.trafficIncidents
        val cameras = screen.trafficCameras
        val detectorPois = RadarAppState.detectorGpsPois.value
        val dismissedIds = RadarAppState.dismissedSabreAlertIds.value
        val promotedRlc = RadarAppState.promotedRlcCameras.value
        val roadControls = RadarAppState.upcomingRoadControls.value
        val hazardScalePct =
            (RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale() * 100f).roundToInt()
        return computeLocationOverlayDataSignaturePure(
            routeCorridorSignature = lastRouteCorridorSignature,
            selectedRouteIndex = screen.selectedRouteIndex,
            isRouteOverviewMode = screen.isRouteOverviewMode,
            completedTripSummaryIdHash = screen.completedTripSummary?.id?.hashCode() ?: 0,
            isDarkTheme = screen.lastAppliedDarkTheme == true,
            viewThemeOrdinal = screen.lastAppliedViewTheme?.ordinal ?: -1,
            aheadAlertsCount = ahead.size,
            aheadHeadIdHash = ahead.firstOrNull()?.id?.hashCode() ?: 0,
            aheadTailIdHash = ahead.lastOrNull()?.id?.hashCode() ?: 0,
            rawAlertsCount = raw.size,
            rawHeadIdHash = raw.firstOrNull()?.id?.hashCode() ?: 0,
            rawTailIdHash = raw.lastOrNull()?.id?.hashCode() ?: 0,
            trafficIncidentsCount = incidents.size,
            incidentsHeadIdHash = incidents.firstOrNull()?.id?.hashCode() ?: 0,
            incidentsTailIdHash = incidents.lastOrNull()?.id?.hashCode() ?: 0,
            trafficCamerasCount = cameras.size,
            camerasHeadIdHash = cameras.firstOrNull()?.id?.hashCode() ?: 0,
            camerasTailIdHash = cameras.lastOrNull()?.id?.hashCode() ?: 0,
            threatRouteSegmentsCount = screen.threatRouteSegments.size,
            detectorGpsPoisCount = detectorPois.size,
            detectorPoisHeadHash = detectorPois.firstOrNull()?.hashCode() ?: 0,
            detectorPoisTailHash = detectorPois.lastOrNull()?.hashCode() ?: 0,
            dismissedSabreAlertIdsCount = dismissedIds.size,
            promotedRlcCamerasCount = promotedRlc.size,
            promotedRlcHeadIdHash = promotedRlc.firstOrNull()?.id?.hashCode() ?: 0,
            promotedRlcTailIdHash = promotedRlc.lastOrNull()?.id?.hashCode() ?: 0,
            upcomingRoadControlsCount = roadControls.size,
            roadControlsHeadIdHash = roadControls.firstOrNull()?.id?.hashCode() ?: 0,
            roadControlsTailIdHash = roadControls.lastOrNull()?.id?.hashCode() ?: 0,
            showHeatmapLayer = settings.showHeatmapLayer,
            showSabreHeatmapLayer = settings.showSabreHeatmapLayer,
            speedCameraAlertsEnabled = settings.speedCameraAlertsEnabled,
            redLightCameraAlertsEnabled = settings.redLightCameraAlertsEnabled,
            showRoadControlsEnabled = settings.showRoadControlsEnabled,
            hazardScalePct = hazardScalePct
        )
    }

    private fun computeRoutePolylineSignature(points: List<LatLngPoint>): Long {
        if (points.isEmpty()) return 0L
        val first = points.first()
        val mid = points[points.size / 2]
        val last = points.last()
        var hash = points.size.toLong()
        hash = 31L * hash + (first.lat * 100_000.0).roundToInt()
        hash = 31L * hash + (first.lng * 100_000.0).roundToInt()
        hash = 31L * hash + (mid.lat * 100_000.0).roundToInt()
        hash = 31L * hash + (mid.lng * 100_000.0).roundToInt()
        hash = 31L * hash + (last.lat * 100_000.0).roundToInt()
        hash = 31L * hash + (last.lng * 100_000.0).roundToInt()
        return hash
    }

    private fun checkAndRecordPolylineSwap(nowMs: Long = System.currentTimeMillis()) {
        val currentSig = computeRoutePolylineSignature(screen.routePoints)
        val currentAltIdx = screen.selectedRouteIndex
        val hadPreviousRoute = lastRouteCorridorSignature != 0L
        val polylineChanged = currentSig != lastRouteCorridorSignature
        val altIndexChanged = lastObservedRouteAltIndex != -1 && currentAltIdx != lastObservedRouteAltIndex
        if ((hadPreviousRoute && polylineChanged && currentSig != 0L) || altIndexChanged) {
            lastPolylineSwapAtMs = nowMs
        }
        lastRouteCorridorSignature = currentSig
        lastObservedRouteAltIndex = currentAltIdx
    }

    private fun resolveHealthyCarLocBearingDeg(nowMs: Long = System.currentTimeMillis()): Float? {
        val sample = RadarAppState.carHardwareLocationSample.value ?: return null
        val ageMs = nowMs - sample.updatedAtMs
        if (ageMs < 0L || ageMs > CAR_LOC_BEARING_MAX_AGE_MS) return null
        val loc = sample.location
        if (!loc.hasBearing() || !loc.bearing.isFinite()) return null
        if (loc.hasAccuracy() && !loc.accuracy.isFinite()) return null
        val normalizedAcc = com.example.service.TunnelDeadReckoningEngine.normalizeCarLocAccuracyMeters(
            hasAccuracy = loc.hasAccuracy(),
            accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else null
        )
        if (normalizedAcc > CAR_LOC_BEARING_MAX_ACCURACY_METERS) {
            return null
        }
        return HeadingSmoother.normalizeDegrees(loc.bearing)
    }

    private fun isHeadingLockedForStopOrReroute(
        speedMph: Double,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val safeSpeedMph = if (speedMph.isFinite() && speedMph >= 0.0) speedMph else 0.0
        if (safeSpeedMph < HEADING_LOCK_MIN_SPEED_MPH) return true
        val rerouteInFlight = com.example.service.NavigatorHolder.isRerouteInFlight() ||
            screen.navStepPreview?.isRecalculating == true ||
            screen.activeNavigationState.isRerouting
        if (rerouteInFlight) return true
        val withinSwapWindow = lastPolylineSwapAtMs > 0L &&
            (nowMs - lastPolylineSwapAtMs) in 0L..REROUTE_SWAP_HEADING_LOCK_MS
        return withinSwapWindow && safeSpeedMph < REROUTE_SWAP_HEADING_LOCK_MAX_SPEED_MPH
    }

    private fun resolveGuardedAvatarHeadingDeg(
        location: Location? = RadarAppState.currentLocation.value,
        fallbackBearingDeg: Float? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Float? {
        checkAndRecordPolylineSwap(nowMs)
        val speedMph = resolveLiveVehicleSpeedMph(location)
        val locked = isHeadingLockedForStopOrReroute(speedMph, nowMs)
        val visualHeading = poseInterpolator.currentPose?.headingDeg
        if (locked) {
            return visualHeading ?: lastValidTravelHeadingDeg ?: screen.smoothedHeadingDeg
        }
        return visualHeading
            ?: lastValidTravelHeadingDeg
            ?: screen.smoothedHeadingDeg
            ?: resolveHealthyCarLocBearingDeg(nowMs)
            ?: fallbackBearingDeg?.takeIf { it.isFinite() }?.let { HeadingSmoother.normalizeDegrees(it) }
            ?: location?.takeIf { it.hasBearing() && it.bearing.isFinite() }?.let {
                HeadingSmoother.normalizeDegrees(it.bearing)
            }
    }

    private val heatmapSettleFlushRunnable = Runnable {
        val map = screen.osmMapView ?: return@Runnable
        if (screen.completedTripSummary != null) return@Runnable
        ensurePersistentHeatmapLayersAttached(mapOverride = map, notifyViewportMoved = true)
        screen.enforceOverlayLayerStack(map, screen.vehicleMarker)
        map.postInvalidate()
    }

    /**
     * Synchronizes and flushes RF + SABRE heatmap overlay tile state across destination-zoom,
     * route-overview framing, and recenter transitions, including a guarded post-animation flush
     * once camera zoom framing settles while preserving persistent overlay z-ordering.
     */
    internal fun scheduleHeatmapTransitionFlush(
        immediateFlush: Boolean = true,
        delayMs: Long = HEATMAP_ZOOM_SETTLE_DELAY_MS
    ) {
        val map = screen.osmMapView ?: return
        if (screen.completedTripSummary != null) return
        surfaceHandler.removeCallbacks(heatmapSettleFlushRunnable)
        if (immediateFlush) {
            flushHeatmapTileCaches(flushRadar = true, flushSabre = true)
            ensurePersistentHeatmapLayersAttached(mapOverride = map, notifyViewportMoved = true)
            screen.enforceOverlayLayerStack(map, screen.vehicleMarker)
        }
        surfaceHandler.postDelayed(heatmapSettleFlushRunnable, delayMs.coerceAtLeast(150L))
    }

    internal fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        if (surfaceContainer.width <= 0 || surfaceContainer.height <= 0) return

        val carContext = screen.carContext
        screen.surfaceWidth = surfaceContainer.width
        screen.surfaceHeight = surfaceContainer.height
        screen.surfaceDpi = surfaceContainer.dpi
        screen.hudBinder.recomputeViewportMetrics()
        releaseSurfaceResources()

        val displayManager = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        screen.virtualDisplay = displayManager.createVirtualDisplay(
            "RadarNavAutoDisplay",
            surfaceContainer.width,
            surfaceContainer.height,
            surfaceContainer.dpi,
            surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        )

        screen.presentation = Presentation(carContext, screen.virtualDisplay!!.display).apply {
            window?.apply {
                requestFeature(Window.FEATURE_NO_TITLE)
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                addFlags(
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                )
                setLayout(surfaceContainer.width, surfaceContainer.height)
            }
            val root = FrameLayout(carContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    surfaceContainer.width,
                    surfaceContainer.height
                )
                setPadding(0, 0, 0, 0)
                clipToPadding = false
                clipChildren = false
            }
            val initialSettings = RadarAppState.settings.value
            val initialIsDark = MapThemeResolver.resolve(
                mode = initialSettings.mapStyleMode,
                carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
                viewTheme = initialSettings.mapViewTheme,
                appThemeMode = initialSettings.appThemeMode
            ).isDark
            val initialStack = MapThemeResolver.resolveTileStack(
                isDark = initialIsDark,
                viewTheme = initialSettings.mapViewTheme,
                preferCachedTilesWhenKeyMissing = true
            )
            val cachedProvider = com.example.service.MapTileCacheManager.createTileProvider(
                carContext,
                initialStack.baseTileSource
            )
            val initialIsSatellite = initialSettings.mapViewTheme == MapViewTheme.SATELLITE
            val initialSpeedMph = resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value)
            autoZoomMirrorSmoothedSpeedMph = null
            lastAppliedHighwayFollowZoomMode = initialSettings.highwayFollowZoomMode
            val initialZoomOffset = resolveEffectiveZoomOffset(
                speedMph = initialSpeedMph,
                baseZoomOffset = screen.viewportMetrics.zoomOffset,
                highwayFollowZoomMode = initialSettings.highwayFollowZoomMode,
                isSatelliteMode = initialIsSatellite,
                isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
            )
            val initialZoom = SpeedAutoZoomController.targetZoomForSpeed(
                speedMph = initialSpeedMph,
                isSatelliteMode = initialIsSatellite,
                zoomOffset = initialZoomOffset,
                isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
            )
            screen.currentZoomLevel = initialZoom
            isInitialMapViewAttaching = true
            try {
                val mapView = object : MapView(carContext, cachedProvider, null, null) {
                    override fun setMapCenterOffset(mapCenterOffsetX: Int, mapCenterOffsetY: Int) {
                        if (isApplyingAuthoritativeMapOffset) {
                            super.setMapCenterOffset(mapCenterOffsetX, mapCenterOffsetY)
                            return
                        }
                        val nowUptimeMs = SystemClock.uptimeMillis()
                        val authoritative = resolveCurrentLiveMapOffsetPx(
                            map = this,
                            nowUptimeMs = nowUptimeMs,
                            forceImmediate = isInitialMapViewAttaching
                        )
                        val prevX = lastAppliedHorizontalOffsetXPx
                        val prevY = lastAppliedVerticalOffsetYPx
                        lastAppliedHorizontalOffsetXPx = authoritative.offsetX
                        lastAppliedVerticalOffsetYPx = authoritative.offsetY
                        screen.lastCameraSafeOffsetX = authoritative.offsetX
                        screen.lastCameraSafeOffsetY = authoritative.offsetY
                        super.setMapCenterOffset(authoritative.offsetX, authoritative.offsetY)
                        if (prevX != Int.MIN_VALUE &&
                            prevY != Int.MIN_VALUE &&
                            (prevX != authoritative.offsetX || prevY != authoritative.offsetY) &&
                            RadarAppState.settings.value.mapHeadingUp &&
                            !screen.isMapPanned &&
                            !screen.isInPanMode &&
                            !screen.isRouteOverviewMode &&
                            screen.completedTripSummary == null
                        ) {
                            val targetGeo = resolveFollowCameraCenterGeoPoint()
                            if (targetGeo != null) {
                                screen.lastCameraCenterPoint = targetGeo
                                controller?.setCenter(targetGeo)
                            }
                        }
                        wakePoseFrameLoopForCameraGlideOrPreview(nowUptimeMs)
                    }

                    override fun dispatchDraw(c: Canvas) {
                        if (!RadarAppState.settings.value.mapHeadingUp ||
                            screen.isMapPanned ||
                            screen.isInPanMode ||
                            screen.isRouteOverviewMode ||
                            screen.completedTripSummary != null
                        ) {
                            cameraOffsetInterpolator.resetImmediate(CameraFocalOffsetPx(0, 0))
                            if (RadarAppState.carVerticalAnchorPreview.value != null) {
                                RadarAppState.clearCarVerticalAnchorPreview()
                            }
                            if (lastAppliedHorizontalOffsetXPx != 0 || lastAppliedVerticalOffsetYPx != 0) {
                                lastAppliedHorizontalOffsetXPx = 0
                                lastAppliedVerticalOffsetYPx = 0
                                screen.lastCameraSafeOffsetX = 0
                                screen.lastCameraSafeOffsetY = 0
                                super.setMapCenterOffset(0, 0)
                            }
                        }
                        super.dispatchDraw(c)
                    }
                }.apply {
                    setUseDataConnection(true)
                    isHorizontalMapRepetitionEnabled = true
                    isVerticalMapRepetitionEnabled = false
                    setMultiTouchControls(false)
                    zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                    isTilesScaledToDpi = true
                    minZoomLevel = 3.0
                    maxZoomLevel = if (initialIsSatellite) SpeedAutoZoomController.SATELLITE_MAX_ZOOM else 19.0
                    controller.setZoom(initialZoom)
                    val initialLoc = RadarAppState.currentLocation.value
                    val initialCenterGeo = if (initialLoc != null) {
                        GeoPoint(initialLoc.latitude, initialLoc.longitude)
                    } else {
                        GeoPoint(34.0522, -118.2437)
                    }
                    val initialOverview = screen.isRouteOverviewMode || screen.completedTripSummary != null
                    val initialFollowLocked = !screen.isMapPanned && !screen.isInPanMode && !initialOverview
                    if (initialSettings.mapHeadingUp && initialFollowLocked) {
                        val initHeading = resolveGuardedAvatarHeadingDeg(location = initialLoc) ?: 0f
                        screen.lastAppliedMapOrientationDeg = initHeading
                        setMapOrientation(-initHeading)
                    } else {
                        screen.lastAppliedMapOrientationDeg = 0f
                        setMapOrientation(0f)
                    }
                    // Strictly AFTER map rotation is applied:
                    syncVerticalMapCenterOffsetAfterRotation(this, forceImmediate = true)
                    screen.lastCameraCenterPoint = initialCenterGeo
                    controller.setCenter(initialCenterGeo)
                }
                screen.osmMapView = mapView
                root.addView(
                    mapView,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )

                screen.hudBinder.attachHudHierarchy(
                    root = root,
                    mapView = mapView,
                    initialIsDark = initialIsDark
                )
                attachedSurfaceRootRef = WeakReference(root)
                runCatching {
                    root.viewTreeObserver.addOnPreDrawListener(rootPreDrawOffsetGuard)
                }

                setContentView(
                    root,
                    ViewGroup.LayoutParams(surfaceContainer.width, surfaceContainer.height)
                )

                mapView.onResume()
                screen.lastAppliedDarkTheme = null
                screen.lastAppliedViewTheme = null
                screen.lastAppliedBaseTileSourceName = null
                screen.lastTrafficOverlayIsDark = null
                screen.lastRenderedEncounters = null
                screen.lastRenderedClusters = null
                screen.lastRenderedHeatmapEnabled = null
                screen.lastRenderedSabreHistory = null
                screen.lastRenderedSabreZones = null
                screen.lastRenderedSabreHeatmapEnabled = null
                screen.lastRenderedAheadAlerts = null
                screen.lastRenderedRawAlerts = null
                screen.lastRenderedIncidents = null
                screen.lastRenderedRoutePois = null
                screen.lastRenderedPitStopId = null
                screen.lastHudSabreKey = null
                screen.overlayRenderer.reset()
                screen.heatmapOverlay.invalidateTiles(mapView)
                screen.sabreHeatmapOverlay.invalidateTiles(mapView)
                applyAutomaticMapStyle()
                renderBreadcrumbs7Day()
                renderRouteCorridor()
                renderTrafficCameras()
                renderRoadControlMarkers()
                renderSabreMarkers()
                renderIncidentMarkers()
                renderPoiMarkers()
                renderAircraftMarkers()
                renderMapOverlays()
                RadarAppState.currentLocation.value?.let { updateVehiclePosition(it) }

                show()
                window?.setLayout(surfaceContainer.width, surfaceContainer.height)
                screen.hudBinder.syncInitialOverlaysAfterShow(root)
            } finally {
                isInitialMapViewAttaching = false
            }
            detectorGpsPoisObserverJob?.cancel()
            detectorGpsPoisObserverJob = screen.screenScope.launch {
                RadarAppState.detectorGpsPois.collect {
                    if (screen.osmMapView != null) {
                        renderTrafficCameras()
                    }
                }
            }
            carVerticalAnchorPreviewObserverJob?.cancel()
            carVerticalAnchorPreviewObserverJob = screen.screenScope.launch(Dispatchers.Main.immediate) {
                RadarAppState.carVerticalAnchorPreview.collect { preview ->
                    handleCarVerticalAnchorPreviewUpdate(preview)
                }
            }
        }
    }

    internal fun onVisibleAreaChanged(visibleArea: Rect) {
        val prev = screen.lastVisibleArea
        if (!shouldApplySurfaceInsetUpdate(
                prevLeft = prev.left,
                prevTop = prev.top,
                prevRight = prev.right,
                prevBottom = prev.bottom,
                nextLeft = visibleArea.left,
                nextTop = visibleArea.top,
                nextRight = visibleArea.right,
                nextBottom = visibleArea.bottom
            )
        ) {
            return
        }
        screen.lastVisibleArea = Rect(visibleArea)
        screen.hudBinder.recomputeViewportMetrics()
        screen.hudBinder.updateTopCornerBadges()
        screen.hudBinder.refreshAllOverlayBounds()
        ensurePersistentHeatmapLayersAttached(notifyViewportMoved = true)
        refreshVehicleMarkerHeadlights(invalidateMap = true)
    }

    internal fun onStableAreaChanged(stableArea: Rect) {
        val prev = screen.lastStableArea
        if (!shouldApplySurfaceInsetUpdate(
                prevLeft = prev.left,
                prevTop = prev.top,
                prevRight = prev.right,
                prevBottom = prev.bottom,
                nextLeft = stableArea.left,
                nextTop = stableArea.top,
                nextRight = stableArea.right,
                nextBottom = stableArea.bottom
            )
        ) {
            return
        }
        screen.lastStableArea = Rect(stableArea)
        screen.hudBinder.recomputeViewportMetrics()
        screen.hudBinder.updateTopCornerBadges()
        screen.hudBinder.refreshAllOverlayBounds()
        ensurePersistentHeatmapLayersAttached(notifyViewportMoved = true)
        refreshVehicleMarkerHeadlights(invalidateMap = true)
    }

    internal fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        releaseSurfaceResources()
    }

    internal fun onScroll(distanceX: Float, distanceY: Float) {
        handlePanScroll(distanceX, distanceY)
    }

    internal fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        handleMapScale(scaleFactor)
    }

    internal fun onFling(velocityX: Float, velocityY: Float) {
        val dx = (-velocityX * 0.08f).coerceIn(-220f, 220f)
        val dy = (-velocityY * 0.08f).coerceIn(-220f, 220f)
        handlePanScroll(dx, dy)
    }

    internal fun isEmptyMapTap(x: Float, y: Float): Boolean {
        if (screen.completedTripSummary != null) return false
        if (screen.incidentReportOverlay?.visibility == View.VISIBLE) return false
        if (screen.isRouteOverviewMode) {
            if (screen.routeOverviewOverlay?.hitTest(x, y) != null) return false
            if (screen.hudBinder.hitTestViewBounds(screen.routeOverviewOverlay, x, y, padDp = 0f)) return false
            if (hitTestRouteOverviewMapTap(x, y) != null) return false
            return true
        }
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        val isTopLeftStackVisible = screen.topLeftTurnStackView?.visibility == View.VISIBLE
        val isTurnManeuverVisible = screen.turnManeuverView?.visibility == View.VISIBLE &&
            (screen.topLeftTurnStackView == null || isTopLeftStackVisible)
        val isTrafficBoxVisible = screen.trafficStatusBoxView?.visibility == View.VISIBLE
        if (shouldBlockEmptyMapTapForTopLeftOrTraffic(
                playCompliant = playCompliant,
                isTopLeftStackVisible = isTopLeftStackVisible,
                isTurnManeuverVisible = isTurnManeuverVisible,
                hitEndTripButton = isTurnManeuverVisible &&
                    screen.turnManeuverView?.hitTestEndTripButton(x, y) == true,
                hitThinNavStatusBadge = isTurnManeuverVisible &&
                    screen.turnManeuverView?.hitTestThinNavStatusBadge(x, y) == true,
                hitStartupChips = isTopLeftStackVisible &&
                    screen.startupDestinationChipsView?.visibility == View.VISIBLE &&
                    (screen.startupDestinationChipsView?.hitTest(x, y) != null ||
                        screen.startupDestinationChipsView?.hitTestBarBounds(x, y) == true),
                hitTurnManeuverBounds = isTurnManeuverVisible &&
                    screen.hudBinder.hitTestViewBounds(screen.turnManeuverView, x, y, padDp = 0f),
                hitSecondaryPreviewBounds = isTopLeftStackVisible &&
                    screen.hudBinder.hitTestViewBounds(screen.secondaryTurnPreviewView, x, y, padDp = 0f),
                hitThenPreviewBounds = isTopLeftStackVisible &&
                    screen.hudBinder.hitTestViewBounds(screen.thenTurnPreviewView, x, y, padDp = 0f),
                hitTopLeftHazardBounds = isTopLeftStackVisible &&
                    screen.hudBinder.hitTestViewBounds(screen.topLeftWazeHazardView, x, y, padDp = 0f),
                hitTopLeftStackBounds = isTopLeftStackVisible &&
                    screen.hudBinder.hitTestViewBounds(screen.topLeftTurnStackView, x, y, padDp = 0f),
                isTrafficStatusBoxVisible = isTrafficBoxVisible,
                hitTrafficStatusBoxBounds = isTrafficBoxVisible &&
                    screen.hudBinder.hitTestViewBounds(screen.trafficStatusBoxView, x, y, padDp = 4f)
            )
        ) {
            return false
        }
        if (screen.fasterRoutePromptView?.visibility == View.VISIBLE &&
            (screen.fasterRoutePromptView?.hitTest(x, y) == true ||
                screen.hudBinder.hitTestViewBounds(screen.fasterRoutePromptView, x, y, padDp = 0f))
        ) return false
        if (screen.quickReportButton?.visibility == View.VISIBLE &&
            (screen.quickReportButton?.hitTest(x, y) == true ||
                screen.hudBinder.hitTestViewBounds(screen.quickReportButton, x, y, padDp = 3f))
        ) return false
        if (screen.detectorStatusPillView?.visibility == View.VISIBLE &&
            screen.detectorStatusPillView?.hitTest(x, y) == true
        ) return false
        if (screen.autoTelemetryGaugeView?.visibility == View.VISIBLE &&
            (screen.autoTelemetryGaugeView?.hitTest(x, y) == true ||
                screen.hudBinder.hitTestViewBounds(screen.autoTelemetryGaugeView, x, y, padDp = 0f))
        ) return false
        if (screen.autoAltimeterGaugeView?.visibility == View.VISIBLE &&
            (screen.autoAltimeterGaugeView?.hitTest(x, y) == true ||
                screen.hudBinder.hitTestViewBounds(screen.autoAltimeterGaugeView, x, y, padDp = 0f))
        ) return false
        if (screen.riskCircleBadgeView?.visibility == View.VISIBLE &&
            (screen.riskCircleBadgeView?.hitTest(x, y) == true ||
                screen.hudBinder.hitTestViewBounds(screen.riskCircleBadgeView, x, y, padDp = 4f))
        ) return false
        if (screen.compactBottomTickerText?.visibility == View.VISIBLE &&
            screen.hudBinder.hitTestViewBounds(screen.compactBottomTickerText, x, y, padDp = 0f)
        ) return false
        if (screen.hudBinder.hitTestViewBounds(screen.hudContainer, x, y, padDp = 0f)) return false
        if (screen.drivingSessionPanelView?.visibility == View.VISIBLE &&
            (screen.drivingSessionPanelView?.hitTestGpsLossSaveBanner(x, y) == true ||
                screen.drivingSessionPanelView?.hitTestSessionBounds(x, y) == true ||
                screen.hudBinder.hitTestViewBounds(screen.drivingSessionPanelView, x, y, padDp = 0f))
        ) return false
        if (!playCompliant &&
            screen.rightActionRailView?.visibility == View.VISIBLE &&
            (screen.rightActionRailView?.hitTest(x, y) != null ||
                screen.hudBinder.hitTestViewBounds(screen.rightActionRailView, x, y, padDp = 4f))
        ) return false
        if (screen.hudBinder.hitTestViewBounds(screen.topRightAlertView, x, y, padDp = 0f)) return false
        if (screen.hudBinder.hitTestViewBounds(screen.playCompliantWazeAlertView, x, y, padDp = 0f)) return false
        if (screen.hudBinder.hitTestViewBounds(screen.hotspotCountdownAlertView, x, y, padDp = 0f)) return false
        return true
    }

    internal fun wakeMapControlsOnEmptyTap() {
        screen.wakeNavigationControls()
    }

    /**
     * Converts Android Auto `SurfaceCallback.onScroll(distanceX, distanceY)` screen-space deltas
     * (`distanceX < 0` when dragging finger right, `distanceY < 0` when dragging finger down) into
     * unrotated OSMDroid `MapView.scrollBy` canvas deltas by inverse-rotating by `-mapOrientationDeg`.
     * Preserves natural grab-and-drag panning in both North-Up (`0f`) and rotated Heading-Up modes.
     */
    internal fun computeRotatedPanScrollDelta(
        distanceX: Float,
        distanceY: Float,
        mapOrientationDeg: Float
    ): Pair<Float, Float> {
        if (!distanceX.isFinite() || !distanceY.isFinite()) return 0f to 0f
        val orientationDeg = if (mapOrientationDeg.isFinite()) mapOrientationDeg else 0f
        if (abs(orientationDeg) <= 0.05f) {
            return distanceX to distanceY
        }
        val rad = Math.toRadians(orientationDeg.toDouble())
        val cosTheta = cos(rad)
        val sinTheta = sin(rad)
        val rotatedDx = (distanceX * cosTheta + distanceY * sinTheta).toFloat()
        val rotatedDy = (-distanceX * sinTheta + distanceY * cosTheta).toFloat()
        return rotatedDx to rotatedDy
    }

    internal fun handlePanScroll(distanceX: Float, distanceY: Float) {
        if (!distanceX.isFinite() || !distanceY.isFinite()) return
        screen.isMapPanned = true
        lastMapPanAtMs = System.currentTimeMillis()
        screen.speedAutoZoomController.pauseForManualZoom()
        screen.osmMapView?.let { map ->
            resetVerticalMapCenterOffsetImmediate(map)
            val orientationDeg = if (map.mapOrientation.isFinite()) map.mapOrientation else 0f
            if (!lastPanOrientationDeg.isFinite() || abs(orientationDeg - lastPanOrientationDeg) > 1f) {
                panScrollResidualX = 0f
                panScrollResidualY = 0f
                lastPanOrientationDeg = orientationDeg
            }
            val (rotDx, rotDy) = computeRotatedPanScrollDelta(distanceX, distanceY, orientationDeg)
            val totalX = panScrollResidualX + rotDx
            val totalY = panScrollResidualY + rotDy
            val stepX = totalX.roundToInt()
            val stepY = totalY.roundToInt()
            panScrollResidualX = totalX - stepX
            panScrollResidualY = totalY - stepY
            if (stepX != 0 || stepY != 0) {
                map.scrollBy(stepX, stepY)
                map.invalidate()
            }
        }
        screen.hudBinder.updateHudOverlay()
    }

    private fun resolveMaxMapZoom(): Double =
        if (RadarAppState.settings.value.mapViewTheme == MapViewTheme.SATELLITE) {
            SpeedAutoZoomController.SATELLITE_MAX_ZOOM
        } else {
            19.0
        }

    internal fun handleMapScale(scaleFactor: Float) {
        if (scaleFactor <= 0f || scaleFactor == 1f) return
        screen.speedAutoZoomController.pauseForManualZoom()
        val delta = kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)
        val baseZoom = screen.osmMapView?.zoomLevelDouble ?: screen.currentZoomLevel
        val targetZoom = (baseZoom + delta).coerceIn(3.0, resolveMaxMapZoom())
        screen.currentZoomLevel = targetZoom
        screen.osmMapView?.let { map ->
            map.controller.setZoom(targetZoom)
            map.invalidate()
        }
        screen.hudBinder.updateHudOverlay()
    }

    internal fun handleZoomIn(): Double {
        screen.speedAutoZoomController.pauseForManualZoom()
        val baseZoom = screen.osmMapView?.zoomLevelDouble ?: screen.currentZoomLevel
        val targetZoom = (baseZoom + 1.0).coerceIn(3.0, resolveMaxMapZoom())
        screen.currentZoomLevel = targetZoom
        screen.osmMapView?.let { map ->
            map.controller.setZoom(targetZoom)
            map.invalidate()
        }
        screen.hudBinder.updateHudOverlay()
        return targetZoom
    }

    internal fun handleZoomOut(): Double {
        screen.speedAutoZoomController.pauseForManualZoom()
        val baseZoom = screen.osmMapView?.zoomLevelDouble ?: screen.currentZoomLevel
        val targetZoom = (baseZoom - 1.0).coerceIn(3.0, resolveMaxMapZoom())
        screen.currentZoomLevel = targetZoom
        screen.osmMapView?.let { map ->
            map.controller.setZoom(targetZoom)
            map.invalidate()
        }
        screen.hudBinder.updateHudOverlay()
        return targetZoom
    }

    internal fun handleRecenter() {
        screen.isMapPanned = false
        lastMapPanAtMs = 0L
        panScrollResidualX = 0f
        panScrollResidualY = 0f
        lastPanOrientationDeg = Float.NaN
        if (screen.completedTripSummary != null) {
            screen.lastFramedArrivalKey = null
            frameArrivalFullRouteCamera(animate = true)
            return
        }
        screen.speedAutoZoomController.resumeAutoZoom()
        val loc = RadarAppState.currentLocation.value
        val map = screen.osmMapView
        val currentSettings = RadarAppState.settings.value
        if (currentSettings.speedAutoZoomEnabled) {
            val recenterSpeedMph = resolveLiveVehicleSpeedMph(loc)
            val isSatellite = currentSettings.mapViewTheme == MapViewTheme.SATELLITE
            autoZoomMirrorSmoothedSpeedMph = recenterSpeedMph.coerceIn(0.0, 140.0)
            lastAppliedHighwayFollowZoomMode = currentSettings.highwayFollowZoomMode
            val effectiveZoomOffset = resolveEffectiveZoomOffset(
                speedMph = autoZoomMirrorSmoothedSpeedMph ?: recenterSpeedMph,
                baseZoomOffset = screen.viewportMetrics.zoomOffset,
                highwayFollowZoomMode = currentSettings.highwayFollowZoomMode,
                isSatelliteMode = isSatellite,
                isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
            )
            val resumedZoom = screen.speedAutoZoomController.computeNextZoom(
                rawSpeedMph = recenterSpeedMph,
                enabled = true,
                distanceToNextTurnMeters = screen.navStepPreview?.distanceMeters,
                force = true,
                isSatelliteMode = isSatellite,
                zoomOffset = effectiveZoomOffset,
                isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
            )
            if (resumedZoom != null) {
                screen.currentZoomLevel = resumedZoom
                map?.controller?.setZoom(resumedZoom)
            }
        }
        if (map != null && loc != null) {
            map.controller.stopAnimation(false)
            val nowUptimeMs = SystemClock.uptimeMillis()
            val existingPose = poseInterpolator.sample(nowUptimeMs)
            val heading = existingPose?.headingDeg
                ?: resolveGuardedAvatarHeadingDeg(location = loc)
                ?: 0f
            val recentered = poseInterpolator.snapTo(
                VehiclePose(lat = loc.latitude, lon = loc.longitude, headingDeg = heading),
                nowMs = nowUptimeMs
            )
            stopPoseFrameLoop()
            applyRenderedPoseToMap(map = map, pose = recentered, invalidateMap = false)
            applyMapOrientationForCurrentMode()
            scheduleHeatmapTransitionFlush(immediateFlush = true)
            map.invalidate()
        } else if (map != null) {
            applyMapOrientationForCurrentMode()
            scheduleHeatmapTransitionFlush(immediateFlush = true)
        }
        screen.hudBinder.updateHudOverlay()
    }

    internal fun applyMapOrientationForCurrentMode() {
        val map = screen.osmMapView ?: return
        val loc = RadarAppState.currentLocation.value
        val guardedHeading = resolveGuardedAvatarHeadingDeg(location = loc)
        if (screen.isRouteOverviewMode || screen.completedTripSummary != null) {
            if (screen.lastAppliedMapOrientationDeg != 0f) {
                screen.lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
            }
            // Strictly AFTER map rotation is applied:
            resetVerticalMapCenterOffsetImmediate(map)
            screen.vehicleMarker?.rotation = -(guardedHeading ?: 0f)
            map.invalidate()
            return
        }
        val headingUp = RadarAppState.settings.value.mapHeadingUp
        val isFollowLocked = !screen.isMapPanned && !screen.isInPanMode
        if (headingUp) {
            if (guardedHeading != null && isFollowLocked) {
                screen.lastAppliedMapOrientationDeg = guardedHeading
                map.setMapOrientation(-guardedHeading)
            }
            screen.vehicleMarker?.rotation = 0f
        } else {
            screen.lastAppliedMapOrientationDeg = 0f
            map.setMapOrientation(0f)
            screen.vehicleMarker?.rotation = -(guardedHeading ?: 0f)
        }
        // Strictly AFTER map rotation is applied:
        val offsetChanged = syncVerticalMapCenterOffsetAfterRotation(map)
        if (offsetChanged && isFollowLocked) {
            val targetGeo = screen.interpolatedAvatarPoint?.let { GeoPoint(it.lat, it.lng) }
                ?: loc?.let { GeoPoint(it.latitude, it.longitude) }
                ?: screen.lastCameraCenterPoint
            if (targetGeo != null) {
                screen.lastCameraCenterPoint = targetGeo
                map.controller.setCenter(targetGeo)
            }
        }
        map.invalidate()
    }

    internal fun resolveVehicleHeadlightsOn(location: Location? = RadarAppState.currentLocation.value): Boolean {
        val currentSettings = RadarAppState.settings.value
        val weather = screen.ambientWeatherSnapshot ?: RadarAppState.ambientWeather.value
        val validLiveLoc = if (MachEHeadlightController.isValidGpsFix(location)) location else null
        val carIsDark = screen.carContext.isDarkMode || RadarAppState.carDarkMode.value
        val isPrecip = weather?.isPrecipitating == true
        val mode = currentSettings.machEHeadlightMode
        val offsetMins = currentSettings.headlightSolarOffsetMinutes
        val persistedLat = currentSettings.lastValidGpsLat
        val persistedLon = currentSettings.lastValidGpsLng
        val memoKey = buildHeadlightEvalMemoKey(
            liveLat = validLiveLoc?.latitude,
            liveLon = validLiveLoc?.longitude,
            persistedLat = persistedLat,
            persistedLon = persistedLon,
            nowEpochMs = System.currentTimeMillis(),
            modeOrdinal = mode.ordinal,
            offsetMinutes = offsetMins,
            carIsDarkMode = carIsDark,
            isPrecipitating = isPrecip
        )
        if (memoKey == lastHeadlightMemoKey) {
            return lastHeadlightMemoResult
        }
        val resolved = MachEHeadlightController.shouldEnableHeadlights(
            mode = mode,
            offsetMinutes = offsetMins,
            latitude = validLiveLoc?.latitude,
            longitude = validLiveLoc?.longitude,
            carIsDarkMode = carIsDark,
            persistedLatitude = persistedLat,
            persistedLongitude = persistedLon,
            isPrecipitating = isPrecip
        )
        lastHeadlightMemoKey = memoKey
        lastHeadlightMemoResult = resolved
        return resolved
    }

    internal fun resolveLiveVehicleSpeedMph(location: Location?): Double = when {
        screen.speedMph > 0.0 -> screen.speedMph
        RadarAppState.currentSpeedMph.value > 0.0 -> RadarAppState.currentSpeedMph.value
        location != null && location.hasSpeed() && location.speed > 0f -> location.speed * 2.23693629
        else -> 0.0
    }

    internal fun resolveLiveMysteryAlertActive(): Boolean =
        MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
            activeRadarAlert = RadarAppState.activeRadarAlert.value,
            bandDashboard = RadarAppState.bandDashboardState.value,
            sabreAlerts = RadarAppState.filteredSabreAlerts.value,
            activeThreatUiState = screen.activeThreatUiState
        )

    private fun resolveLiveReactiveAlertActive(): Boolean =
        ReactiveAvatarEffectsState.hasActiveBogeyOrSabreAlert(
            activeRadarAlert = RadarAppState.activeRadarAlert.value,
            bandDashboard = RadarAppState.bandDashboardState.value,
            sabreAlerts = RadarAppState.filteredSabreAlerts.value,
            activeThreatUiState = screen.activeThreatUiState
        )

    private fun resolveLiveLongitudinalG(): Float {
        return if (TelemetryRenderDataHub.lastGUpdateMs > 0L) {
            TelemetryRenderDataHub.sanitizeAxisG(TelemetryRenderDataHub.liveLongG)
        } else {
            TelemetryRenderDataHub.sanitizeAxisG(
                RadarAppState.telemetryGaugeState.value.currentLongitudinalG.toFloat()
            )
        }
    }

    private fun buildVehicleAvatarRenderKey(location: Location? = RadarAppState.currentLocation.value): VehicleAvatarRenderKey {
        val currentSettings = RadarAppState.settings.value
        val appearance = currentSettings.toVehicleAvatarAppearance()
        val topDown = appearance.isConvertibleTopDown(RadarAppState.ambientWeather.value)
        val headlightsOn = resolveVehicleHeadlightsOn(location)
        val speedMph = resolveLiveVehicleSpeedMph(location)
        val alertFlashesAllowed = appearance.isAlertFlashesAllowed
        val hasLiveBogeyOrPoliceAlert = resolveLiveMysteryAlertActive()
        val hasActiveAlertForHalo = alertFlashesAllowed && resolveLiveReactiveAlertActive()
        val mysteryFrame = MysteryAnimationFrame.resolve(
            appearance = appearance,
            speedMph = speedMph,
            hasLiveBogeyOrPoliceAlert = alertFlashesAllowed && hasLiveBogeyOrPoliceAlert,
            headlightsOn = headlightsOn,
            rawPhaseTick = screen.mysteryAnimationPhaseTick,
            isPreviewCard = false
        )
        val banditRenderState = BanditAvatarRenderState.resolve(
            banditModeEnabled = RadarAppState.banditModeEnabled.value,
            banditCarAvatarEnabled = RadarAppState.banditCarAvatarEnabled.value,
            banditAlertFlashesEnabled = RadarAppState.banditAlertFlashesEnabled.value,
            weather = RadarAppState.ambientWeather.value,
            hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
            rawPhaseTick = screen.mysteryAnimationPhaseTick,
            alertFlashesAllowed = alertFlashesAllowed
        )
        val reactiveEffects = ReactiveAvatarEffectsState.resolve(
            appearance = appearance,
            speedMph = speedMph,
            longitudinalG = resolveLiveLongitudinalG(),
            hasLiveBogeyOrPoliceAlert = hasActiveAlertForHalo,
            headlightsOn = headlightsOn,
            rawPhaseTick = screen.mysteryAnimationPhaseTick,
            testEffectsOverride = false,
            banditOverrideActive = banditRenderState.isOverrideActive
        )
        val activeScale = RadarAppState.activeVehicleProfile.value.effectiveMapIconScale()
        val scaledAvatarSizePx = screen.viewportMetrics.resolveVehicleAvatarSizePx(activeScale)
        val runtimeTheme = com.example.theme.RuntimeThemeResolver.current()
        val themeAlertFlashOn = com.example.theme.ThemeVehicleOverlayCompositor.isAlertFlashOn(
            runtimeTheme = runtimeTheme,
            hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
            alertFlashesAllowed = appearance.isAlertFlashesAllowed
        )
        val pitWallRainLightState = if (runtimeTheme.isPitWallVectorAvatarActive) {
            val isWetTrack = com.example.overlays.PitWallVehicleAvatarRenderer.isWetTrackActive(
                RadarAppState.ambientWeather.value
            )
            val hasPitWallBogeyOrGhostTail = com.example.overlays.PitWallVehicleAvatarRenderer.hasActiveBogeyOrGhostTail(
                activeRadarAlert = RadarAppState.activeRadarAlert.value,
                bandDashboard = RadarAppState.bandDashboardState.value,
                activeThreatUiState = screen.activeThreatUiState
            )
            com.example.overlays.PitWallVehicleAvatarRenderer.resolveRainLightState(
                isWetTrack = isWetTrack,
                hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
                alertFlashesAllowed = appearance.isAlertFlashesAllowed
            )
        } else {
            com.example.overlays.PitWallVehicleAvatarRenderer.RainLightRenderState(
                com.example.overlays.PitWallVehicleAvatarRenderer.RainLightMode.OFF,
                0
            )
        }
        return VehicleAvatarRenderKey(
            headlightsOn = headlightsOn,
            appearance = appearance,
            convertibleTopDown = topDown,
            isDeadReckoning = screen.deadReckoningState.isActive,
            mysteryAnimationFrame = mysteryFrame,
            avatarSizePx = scaledAvatarSizePx,
            banditRenderState = banditRenderState,
            reactiveEffects = reactiveEffects,
            themeSignature = runtimeTheme.signature,
            themeAlertFlashOn = themeAlertFlashOn,
            hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
            pitWallRainLightState = pitWallRainLightState
        )
    }

    private fun createVehicleMarkerDrawable(key: VehicleAvatarRenderKey): Drawable {
        val runtimeTheme = com.example.theme.RuntimeThemeResolver.current()
        val weather = RadarAppState.ambientWeather.value
        val alertFlashesAllowed = key.appearance.isAlertFlashesAllowed
        val customDrawable = com.example.theme.ThemeVehicleOverlayCompositor.resolveDrawable(
            context = screen.carContext,
            runtimeTheme = runtimeTheme,
            pixelSizePx = key.avatarSizePx,
            headlightsOn = key.headlightsOn,
            weather = weather,
            hasLiveBogeyOrPoliceAlert = key.hasLiveBogeyOrPoliceAlert,
            alertFlashOn = key.themeAlertFlashOn,
            alertFlashesAllowed = alertFlashesAllowed
        )
        val pitWallDrawable = if (customDrawable == null && runtimeTheme.isPitWallVectorAvatarActive) {
            CarMapOverlayRenderer.resolveEphemeralPitWallDrawable(
                context = screen.carContext,
                runtimeTheme = runtimeTheme,
                pixelSizePx = key.avatarSizePx,
                headlightsOn = key.headlightsOn,
                headlightTemp = key.appearance.headlightTemp,
                isWetTrack = com.example.overlays.PitWallVehicleAvatarRenderer.isWetTrackActive(weather),
                hasActiveBogeyOrGhostTail = com.example.overlays.PitWallVehicleAvatarRenderer.hasActiveBogeyOrGhostTail(
                    activeRadarAlert = RadarAppState.activeRadarAlert.value,
                    bandDashboard = RadarAppState.bandDashboardState.value,
                    activeThreatUiState = screen.activeThreatUiState
                ),
                alertFlashesAllowed = alertFlashesAllowed,
                isBraking = key.reactiveEffects.brakeLightsActive,
                normalizePadding = true
            )
        } else {
            null
        }
        return customDrawable ?: pitWallDrawable ?: MachEVehicleDrawable.createWithPixelSize(
            context = screen.carContext,
            sizePx = key.avatarSizePx,
            headlightsOn = key.headlightsOn,
            model = key.appearance.model,
            paintColor = key.appearance.effectivePaintColor,
            stripeStyle = key.appearance.effectiveStripeStyle,
            isDeadReckoning = key.isDeadReckoning,
            appearance = key.appearance,
            convertibleTopDown = key.convertibleTopDown,
            mysteryAnimationFrame = key.mysteryAnimationFrame,
            normalizePadding = true,
            banditRenderState = key.banditRenderState,
            reactiveEffects = key.reactiveEffects
        )
    }

    internal fun refreshVehicleMarkerHeadlights(
        location: Location? = RadarAppState.currentLocation.value,
        invalidateMap: Boolean = true
    ) {
        syncMapRotationAndVerticalOffsetForActiveState(invalidateMap = invalidateMap)
        val marker = screen.vehicleMarker ?: return
        val desiredKey = buildVehicleAvatarRenderKey(location)
        if (lastVehicleAvatarKey != desiredKey) {
            lastVehicleAvatarKey = desiredKey
            marker.icon = createVehicleMarkerDrawable(desiredKey)
            if (invalidateMap) {
                screen.osmMapView?.invalidate()
            }
        }
    }

    internal fun updateVehiclePosition(location: Location) {
        val isSimActive = RadarAppState.isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        if (isSimActive && location.provider != com.example.service.SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY) {
            return
        }
        val map = screen.osmMapView ?: return
        val locationSpeedMph = if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f) {
            location.speed * 2.23693629
        } else {
            null
        }
        val arbitratedAppSpeedMph = RadarAppState.currentSpeedMph.value
            .takeIf { it.isFinite() && it >= 0.0 }
            ?: 0.0
        val effectiveMph = when {
            isSimActive -> locationSpeedMph ?: arbitratedAppSpeedMph
            locationSpeedMph != null && locationSpeedMph > 0.0 -> maxOf(locationSpeedMph, arbitratedAppSpeedMph)
            arbitratedAppSpeedMph > 0.0 -> arbitratedAppSpeedMph
            locationSpeedMph != null -> locationSpeedMph
            else -> screen.speedMph
        }
        if (isSimActive || locationSpeedMph != null || arbitratedAppSpeedMph > 0.0) {
            screen.speedMph = effectiveMph
        }
        if (isSimActive && screen.completedTripSummary == null && !screen.isRouteOverviewMode) {
            screen.isMapPanned = false
            screen.isInPanMode = false
        }

        val nowMs = System.currentTimeMillis()
        val nowUptimeMs = SystemClock.uptimeMillis()

        val isDeadReckonedFix = !isSimActive && (screen.deadReckoningState.isActive ||
            location.provider == com.example.service.TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING)

        val currentLossState = screen.gpsLossMuteState
        if (shouldMutateGpsLossMuteStateFromSurface(RadarAppState.serviceRunning.value) &&
            !isDeadReckonedFix &&
            (currentLossState.isGpsLost ||
                currentLossState.shouldPromptSaveZone ||
                currentLossState.isMutedForGpsLoss) &&
            com.example.service.GpsSignalLossMonitor.shouldAutoDismissGpsLoss(location, effectiveMph)
        ) {
            val retainGeofenceGarageMute =
                com.example.service.GpsSignalLossMonitor.shouldRetainGeofenceGarageMute(
                    state = currentLossState,
                    lat = location.latitude,
                    lng = location.longitude,
                    speedMph = effectiveMph,
                    savedZones = RadarAppState.gpsLossZones.value
                )
            if (retainGeofenceGarageMute) {
                if (currentLossState.isGpsLost && !currentLossState.matchedZoneId.isNullOrBlank()) {
                    val retained = currentLossState.copy(isGpsLost = false)
                    screen.gpsLossMuteState = retained
                    RadarAppState.updateGpsLossMuteState(retained)
                    screen.hudBinder.updateDrivingSessionOverlay()
                    screen.hudBinder.updateHudOverlay()
                }
            } else {
                screen.gpsLossMuteState = GpsLossMuteState()
                RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
                screen.hudBinder.updateDrivingSessionOverlay()
                screen.hudBinder.updateHudOverlay()
            }
        }

        val drSpeedSource = screen.deadReckoningState.speedSource
        val isNowInPinHoldOrGarageMute = !isSimActive && (
            isDeadReckonedFix ||
                drSpeedSource == "Parked Pin Hold" ||
                drSpeedSource == "Backed-In Cap Hold" ||
                drSpeedSource == "Garage Hold" ||
                screen.gpsLossMuteState.isMutedForGpsLoss ||
                screen.gpsLossMuteState.matchedZoneId != null
            )
        if (!isSimActive && !isDeadReckonedFix) {
            if (effectiveMph.isFinite() && effectiveMph < HEADING_LOCK_MIN_SPEED_MPH) {
                if (stationarySinceAtMs <= 0L) {
                    stationarySinceAtMs = nowMs
                } else if (hasReceivedLiveMovingPose &&
                    shouldRearmParkFollowResume(
                        stationarySinceMs = stationarySinceAtMs,
                        nowMs = nowMs,
                        effectiveSpeedMph = effectiveMph
                    )
                ) {
                    hasReceivedLiveMovingPose = false
                }
            } else {
                stationarySinceAtMs = 0L
            }
        }
        val shouldAutoResumeGarageExit = !isSimActive && shouldAutoResumeFollowCameraOnGarageExit(
            wasInPinHoldOrGarageMute = wasInPinHoldOrGarageMute,
            isNowInPinHoldOrGarageMute = isNowInPinHoldOrGarageMute,
            hasReceivedLiveMovingPose = hasReceivedLiveMovingPose,
            isDeadReckonedFix = isDeadReckonedFix,
            effectiveSpeedMph = effectiveMph,
            isRouteOverviewMode = screen.isRouteOverviewMode,
            hasCompletedTripSummary = screen.completedTripSummary != null
        )
        val shouldAutoRecenterPan = !isSimActive && shouldAutoRecenterPannedMap(
            isMapPanned = screen.isMapPanned,
            isInPanMode = screen.isInPanMode,
            lastPanInteractionAtMs = lastMapPanAtMs,
            nowMs = nowMs,
            effectiveSpeedMph = effectiveMph,
            isRouteOverviewMode = screen.isRouteOverviewMode,
            hasCompletedTripSummary = screen.completedTripSummary != null
        )
        if (shouldAutoResumeGarageExit || shouldAutoRecenterPan) {
            screen.isMapPanned = false
            screen.isInPanMode = false
            lastMapPanAtMs = 0L
            panScrollResidualX = 0f
            panScrollResidualY = 0f
            lastPanOrientationDeg = Float.NaN
            screen.speedAutoZoomController.resumeAutoZoom()
            map.controller.stopAnimation(false)
        }
        wasInPinHoldOrGarageMute = isNowInPinHoldOrGarageMute
        if (!isSimActive &&
            !isDeadReckonedFix &&
            !isNowInPinHoldOrGarageMute &&
            effectiveMph > GARAGE_EXIT_FOLLOW_RESUME_SPEED_MPH
        ) {
            hasReceivedLiveMovingPose = true
            stationarySinceAtMs = 0L
        }

        val currentStepIdx = RadarAppState.activeNavigationState.value.activeStepIndex
            .takeIf { RadarAppState.activeNavigationState.value.isActive }
            ?: RadarAppState.activeRouteStepIndex.value
        val stepIndexTransitioned = currentStepIdx != screen.lastObservedActiveStepIndex
        screen.lastObservedActiveStepIndex = currentStepIdx

        checkAndRecordPolylineSwap(nowMs)

        val rawPoint = LatLngPoint(location.latitude, location.longitude)
        val speedMps = when {
            location.hasSpeed() && location.speed > 0f -> location.speed
            effectiveMph > 0.0 -> (effectiveMph / 2.23693629).toFloat()
            screen.speedMph > 0.0 -> (screen.speedMph / 2.23693629).toFloat()
            else -> 0f
        }
        val prevGeo = screen.lastFixGeoPoint
        val derivedBearing: Float? = when {
            location.hasBearing() && location.bearing.isFinite() -> HeadingSmoother.normalizeDegrees(location.bearing)
            prevGeo != null -> {
                val movedMeters = AheadFilter.haversineMeters(
                    LatLngPoint(prevGeo.latitude, prevGeo.longitude),
                    rawPoint
                )
                if (movedMeters >= 2.0 || (isSimActive && stepIndexTransitioned)) {
                    HeadingSmoother.normalizeDegrees(
                        AheadFilter.bearingDegrees(
                            LatLngPoint(prevGeo.latitude, prevGeo.longitude),
                            rawPoint
                        ).toFloat()
                    )
                } else {
                    null
                }
            }
            else -> null
        }
        screen.lastFixGeoPoint = GeoPoint(rawPoint.lat, rawPoint.lng)

        val preferredTravelBearing = if (isSimActive) {
            derivedBearing
        } else {
            resolveHealthyCarLocBearingDeg(nowMs) ?: derivedBearing
        }
        val headingLocked = !isSimActive && isHeadingLockedForStopOrReroute(effectiveMph, nowMs)

        if (isSimActive) {
            if (preferredTravelBearing != null) {
                lastValidTravelHeadingDeg = preferredTravelBearing
                screen.headingSession.reset()
                screen.headingSession.update(targetDeg = preferredTravelBearing, speedMps = maxOf(speedMps, 15f))
            }
        } else if (!headingLocked) {
            if (preferredTravelBearing != null && effectiveMph >= HEADING_LOCK_MIN_SPEED_MPH) {
                screen.headingSession.update(targetDeg = preferredTravelBearing, speedMps = speedMps)
                lastValidTravelHeadingDeg = preferredTravelBearing
            }
        } else {
            // Stationary (< 3.0 mph) or mid-reroute / post-polyline-swap (< 5.0 mph within 2.5s):
            // keep vehicle avatar and heading-up camera locked to lastValidTravelHeadingDeg.
            val lockedHeading = poseInterpolator.currentPose?.headingDeg
                ?: lastValidTravelHeadingDeg
                ?: screen.smoothedHeadingDeg
            if (lockedHeading != null) {
                screen.headingSession.update(targetDeg = lockedHeading, speedMps = 0f)
            }
        }

        val currentVisualPose = poseInterpolator.sample(nowUptimeMs)
        val currentVisualPt = currentVisualPose?.let { LatLngPoint(it.lat, it.lon) } ?: screen.interpolatedAvatarPoint
        val jumpFromVisualMeters = if (currentVisualPt != null) {
            AheadFilter.haversineMeters(currentVisualPt, rawPoint)
        } else {
            Double.POSITIVE_INFINITY
        }

        val isStationaryPoseSpeed = !isSimActive && effectiveMph < HEADING_LOCK_MIN_SPEED_MPH
        val clampedTargetPt = if (
            !isSimActive &&
            !shouldAutoResumeGarageExit &&
            !shouldAutoRecenterPan &&
            !stepIndexTransitioned &&
            currentVisualPt != null &&
            isStationaryPoseSpeed &&
            jumpFromVisualMeters.isFinite() &&
            jumpFromVisualMeters < 2.2
        ) {
            currentVisualPt
        } else {
            rawPoint
        }

        val targetHeadingDeg = when {
            isSimActive -> preferredTravelBearing
                ?: currentVisualPose?.headingDeg
                ?: lastValidTravelHeadingDeg
                ?: 0f
            headingLocked -> currentVisualPose?.headingDeg
                ?: lastValidTravelHeadingDeg
                ?: screen.smoothedHeadingDeg
                ?: 0f
            preferredTravelBearing != null && effectiveMph >= HEADING_LOCK_MIN_SPEED_MPH -> preferredTravelBearing
            else -> currentVisualPose?.headingDeg
                ?: lastValidTravelHeadingDeg
                ?: screen.smoothedHeadingDeg
                ?: 0f
        }

        val marker = screen.vehicleMarker ?: PixelSnappedVehicleMarker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            val initialKey = buildVehicleAvatarRenderKey(location)
            lastVehicleAvatarKey = initialKey
            icon = createVehicleMarkerDrawable(initialKey)
            screen.vehicleMarker = this
        }
        refreshVehicleMarkerHeadlights(location = location, invalidateMap = false)

        val renderedPose = poseInterpolator.updateTarget(
            target = VehiclePose(
                lat = clampedTargetPt.lat,
                lon = clampedTargetPt.lng,
                headingDeg = targetHeadingDeg
            ),
            nowMs = nowUptimeMs,
            speedMph = if (isSimActive) maxOf(effectiveMph, PoseInterpolator.STOP_LOCK_SPEED_MPH) else effectiveMph,
            headingLocked = headingLocked,
            forceSnap = (isSimActive && stepIndexTransitioned) || shouldAutoResumeGarageExit || shouldAutoRecenterPan
        )
        lastPoseFrameSpeedMph = effectiveMph

        val smoothPoint = LatLngPoint(renderedPose.lat, renderedPose.lon)
        val effectiveHeadingDeg: Float = renderedPose.headingDeg

        val liveTailHeadingDeg = effectiveHeadingDeg.takeIf { it.isFinite() }
            ?: screen.smoothedHeadingDeg
            ?: derivedBearing
            ?: location.takeIf { it.hasBearing() }?.bearing
        val breadcrumbSettings = RadarAppState.settings.value
        val currentSessionStartedAtMs = screen.activeTripTelemetry.startedAtMs
        if (shouldClearLiveTailHistoryOnStateChange(
                showBreadcrumbs7Day = breadcrumbSettings.showBreadcrumbs7Day,
                hasCompletedTripSummary = screen.completedTripSummary != null,
                previousSessionStartedAtMs = lastObservedBreadcrumbSessionStartedAtMs,
                currentSessionStartedAtMs = currentSessionStartedAtMs
            )
        ) {
            screen.lastLiveTrailAnchorPoint = null
            lastLiveTrailSamplePoint = null
            lastLiveTrailSampleAtMs = 0L
            screen.overlayRenderer.clearLiveTailHistory()
        }
        if (currentSessionStartedAtMs > 0L) {
            lastObservedBreadcrumbSessionStartedAtMs = currentSessionStartedAtMs
        }

        // Morning Drive #4 (Part 2): Retain live tail across transient dead-reckoning pulses and
        // brief sub-MIN_RECORD_SPEED_MPH red-light stops. Only re-anchor on genuine gap jumps
        // (> MAX_GAP_DISTANCE_METERS or >= MAX_GAP_DURATION_MS).
        if (!isDeadReckonedFix &&
            breadcrumbSettings.showBreadcrumbs7Day &&
            screen.completedTripSummary == null
        ) {
            val anchorDecision = evaluateLiveTailAnchorProgression(
                previousSamplePoint = lastLiveTrailSamplePoint,
                previousSampleAtMs = lastLiveTrailSampleAtMs,
                currentPoint = smoothPoint,
                nowMs = nowMs
            )
            when (anchorDecision) {
                LiveTailAnchorDecision.RESET_GAP_SEGMENT -> {
                    screen.overlayRenderer.clearLiveTailHistory()
                    screen.lastLiveTrailAnchorPoint = smoothPoint
                }
                LiveTailAnchorDecision.INITIALIZE_ANCHOR -> {
                    if (screen.lastLiveTrailAnchorPoint == null) {
                        screen.lastLiveTrailAnchorPoint = smoothPoint
                    }
                }
                LiveTailAnchorDecision.RETAIN -> {
                    if (screen.lastLiveTrailAnchorPoint == null) {
                        screen.lastLiveTrailAnchorPoint = smoothPoint
                    }
                }
            }
            lastLiveTrailSamplePoint = smoothPoint
            lastLiveTrailSampleAtMs = nowMs
            if (effectiveMph >= com.example.service.RouteBreadcrumbRepository.MIN_RECORD_SPEED_MPH ||
                anchorDecision != LiveTailAnchorDecision.RETAIN
            ) {
                screen.overlayRenderer.recordLiveTailSample(
                    lat = smoothPoint.lat,
                    lng = smoothPoint.lng,
                    headingDeg = liveTailHeadingDeg,
                    isDeadReckoningActive = false
                )
            }
        }
        val tailChanged = updateLiveBreadcrumbTailForPoint(map, smoothPoint)
        val drPreviewChanged = screen.overlayRenderer.renderDeadReckoningPreview(
            map = map,
            previewPoints = screen.deadReckoningPreviewPath,
            isDeadReckoningActive = screen.completedTripSummary == null && screen.deadReckoningState.isActive,
            density = screen.carContext.resources.displayMetrics.density
        )
        val prevStationary = stationaryCameraLatched ?: screen.lastCameraStationaryState
        val isStationaryNow = screen.viewportMetrics.isStationarySpeedMph(
            speedMph = effectiveMph,
            previousIsStationary = prevStationary
        )
        stationaryCameraLatched = isStationaryNow
        if (prevStationary != isStationaryNow) {
            screen.lastCameraStationaryState = isStationaryNow
            screen.hudBinder.syncHudSafeZones()
        } else {
            screen.lastCameraStationaryState = isStationaryNow
        }
        if (!screen.isMapPanned &&
            !screen.isInPanMode &&
            !screen.isRouteOverviewMode &&
            screen.completedTripSummary == null
        ) {
            val currentSettings = RadarAppState.settings.value
            if (currentSettings.speedAutoZoomEnabled) {
                val followMode = currentSettings.highwayFollowZoomMode
                val followModeChanged = lastAppliedHighwayFollowZoomMode != null &&
                    lastAppliedHighwayFollowZoomMode != followMode
                lastAppliedHighwayFollowZoomMode = followMode
                if (!screen.speedAutoZoomController.isPausedByUser) {
                    val isSatellite = currentSettings.mapViewTheme == MapViewTheme.SATELLITE
                    val clampedRawSpeed = effectiveMph.coerceIn(0.0, 140.0)
                    val prevMirror = autoZoomMirrorSmoothedSpeedMph
                    val nextMirrorSpeed = if (prevMirror == null || followModeChanged) {
                        clampedRawSpeed
                    } else {
                        prevMirror * 0.72 + clampedRawSpeed * 0.28
                    }
                    autoZoomMirrorSmoothedSpeedMph = nextMirrorSpeed
                    val effectiveZoomOffset = resolveEffectiveZoomOffset(
                        speedMph = nextMirrorSpeed,
                        baseZoomOffset = screen.viewportMetrics.zoomOffset,
                        highwayFollowZoomMode = followMode,
                        isSatelliteMode = isSatellite,
                        isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
                    )
                    val nextZoom = screen.speedAutoZoomController.computeNextZoom(
                        rawSpeedMph = effectiveMph,
                        enabled = true,
                        distanceToNextTurnMeters = screen.navStepPreview?.distanceMeters,
                        force = followModeChanged,
                        isSatelliteMode = isSatellite,
                        zoomOffset = effectiveZoomOffset,
                        isCompactLowDpi = screen.viewportMetrics.isCompactLowDpi
                    )
                    if (nextZoom != null) {
                        screen.currentZoomLevel = nextZoom
                        map.controller.setZoom(nextZoom)
                    }
                }
            }
        }

        applyRenderedPoseToMap(
            map = map,
            pose = renderedPose,
            invalidateMap = false,
            nowUptimeMs = nowUptimeMs
        )
        startPoseFrameLoopIfNeeded(
            nowUptimeMs = nowUptimeMs,
            isStationaryPoseSpeed = isStationaryPoseSpeed
        )

        screen.hudBinder.updateTurnManeuverOverlay()
        screen.hudBinder.updateDrivingSessionOverlay()
        val locPt = smoothPoint
        val activeHeadingDeg = effectiveHeadingDeg.toDouble()
        screen.vectorLabelOverlay?.updateVehicleAvatarExclusion(
            location = locPt,
            radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
        )
        screen.zoneBadgeOverlay.updateVehicleContext(
            location = locPt,
            headingDeg = activeHeadingDeg,
            routePoints = screen.routePoints,
            avatarExclusionRadiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
        )

        val overlayDataSig = computeLocationOverlayDataSignature()
        val overlayDataOrStyleChanged = stepIndexTransitioned || overlayDataSig != lastLocationOverlayDataSig
        var didRebuildOverlays = false
        if (shouldRebuildLocationOverlays(
                nowMs = nowMs,
                lastRebuildAtMs = lastOverlayRebuildAtMs,
                currentLat = locPt.lat,
                currentLon = locPt.lng,
                lastRebuildLat = lastOverlayRebuildPoint?.lat,
                lastRebuildLon = lastOverlayRebuildPoint?.lng,
                dataOrStyleChanged = overlayDataOrStyleChanged
            )
        ) {
            didRebuildOverlays = true
            lastOverlayRebuildAtMs = nowMs
            lastOverlayRebuildPoint = locPt
            lastLocationOverlayDataSig = overlayDataSig
            if (screen.routePoints.size >= 2 && !screen.isRouteOverviewMode && screen.completedTripSummary == null) {
                renderRouteCorridor(enforceLayerOrder = false)
            }
            renderSabreMarkers(forceRefresh = overlayDataOrStyleChanged, enforceLayerOrder = false)
            renderIncidentMarkers(forceRefresh = overlayDataOrStyleChanged, enforceLayerOrder = false)
            renderTrafficCameras(enforceLayerOrder = false)
            screen.heatmapOverlay.notifyViewportOrLocationMoved(map)
            screen.sabreHeatmapOverlay.notifyViewportOrLocationMoved(map)
        }
        val heatmapsAttached = ensurePersistentHeatmapLayersAttached(
            mapOverride = map,
            notifyViewportMoved = false,
            enforceLayerOrder = false
        )
        if (didRebuildOverlays || tailChanged || drPreviewChanged || heatmapsAttached || !map.overlays.contains(marker)) {
            screen.enforceOverlayLayerStack(map, marker)
        }

        screen.hudBinder.updateTopCornerBadges()
        screen.hudBinder.updateHudOverlay()
        screen.stateObserver.syncClusterNavigation(speedMpsOverride = speedMps.toDouble())
        if (!screen.isOsmMapPaused) {
            map.invalidate()
        }
    }

    internal fun ensurePersistentHeatmapLayersAttached(
        mapOverride: MapView? = null,
        notifyViewportMoved: Boolean = false,
        enforceLayerOrder: Boolean = true
    ): Boolean {
        val map = mapOverride ?: screen.osmMapView ?: return false
        if (screen.completedTripSummary != null) return false
        val settings = RadarAppState.settings.value
        var reordered = false
        if (settings.showHeatmapLayer && screen.heatmapTileProvider.hasData()) {
            screen.heatmapOverlay.isEnabled = true
            if (!map.overlays.contains(screen.heatmapOverlay)) {
                map.overlays.add(screen.heatmapOverlay)
                reordered = true
            }
            if (notifyViewportMoved) {
                screen.heatmapOverlay.notifyViewportOrLocationMoved(map)
            }
        }
        if (settings.showSabreHeatmapLayer && screen.sabreHeatmapTileProvider.hasData()) {
            screen.sabreHeatmapOverlay.isEnabled = true
            if (!map.overlays.contains(screen.sabreHeatmapOverlay)) {
                map.overlays.add(screen.sabreHeatmapOverlay)
                reordered = true
            }
            if (notifyViewportMoved) {
                screen.sabreHeatmapOverlay.notifyViewportOrLocationMoved(map)
            }
        }
        if (reordered && enforceLayerOrder) {
            screen.enforceOverlayLayerStack(map, screen.vehicleMarker)
            map.postInvalidate()
        }
        return reordered
    }

    /**
     * Explicitly bumps cache generation and flushes all in-memory visible and neighboring tiles
     * for both RF and SABRE heatmap overlays, triggering a clean map redraw.
     */
    internal fun flushHeatmapTileCaches(
        flushRadar: Boolean = true,
        flushSabre: Boolean = false
    ) {
        val map = screen.osmMapView
        if (flushRadar) {
            screen.heatmapOverlay.invalidateForViewportTransition(map)
        }
        if (flushSabre) {
            screen.sabreHeatmapOverlay.invalidateForViewportTransition(map)
        }
    }

    internal fun appendLiveSabreAlertsToHeatmap(alerts: List<RoadAlert>) {
        if (alerts.isEmpty()) return
        val liveHistorical = alerts.mapNotNull { alert ->
            if (!alert.lat.isFinite() || !alert.lng.isFinite()) return@mapNotNull null
            val isTrap = alert.type == SabreAlertType.POLICE ||
                alert.type == SabreAlertType.SPEED_TRAP ||
                alert.type == SabreAlertType.CAMERA
            if (!isTrap) return@mapNotNull null
            val tsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else System.currentTimeMillis()
            SabreHistoricalAlert(
                id = "live_sabre_${alert.id}",
                lat = alert.lat,
                lng = alert.lng,
                type = alert.type,
                roadName = alert.roadName,
                description = alert.description,
                hitCount = 1,
                totalConfidenceThumbs = alert.confidenceThumbs.coerceAtLeast(1),
                firstSeenMs = tsMs,
                lastSeenMs = tsMs
            )
        }
        if (liveHistorical.isEmpty()) return
        if (screen.sabreHeatmapTileProvider.appendLiveSabreAlerts(liveHistorical)) {
            val map = screen.osmMapView
            if (map != null && screen.completedTripSummary == null && RadarAppState.settings.value.showSabreHeatmapLayer) {
                screen.sabreHeatmapOverlay.isEnabled = true
                if (!map.overlays.contains(screen.sabreHeatmapOverlay)) {
                    map.overlays.add(screen.sabreHeatmapOverlay)
                    screen.enforceOverlayLayerStack(map, screen.vehicleMarker)
                }
                screen.sabreHeatmapOverlay.invalidateTiles(map)
            }
        }
    }

    internal fun frameArrivalFullRouteCamera(animate: Boolean) {
        stopPoseFrameLoop()
        val summary = screen.completedTripSummary ?: return
        val map = screen.osmMapView ?: return
        if (map.width <= 0 || map.height <= 0) return

        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val sidePadPx = (ArrivalDebriefMapController.TOP_SIDE_CAMERA_PADDING_DP * density).roundToInt()
        val leftPadPx = maxOf(sidePadPx, metrics.safeLeftInsetPx + sidePadPx)
        val topPadPx = maxOf(sidePadPx, metrics.visibleTopInsetPx + sidePadPx)
        val rightPadPx = maxOf(sidePadPx, metrics.safeRightInsetPx + metrics.topActionStripClearancePx)
        val bottomDockClearancePx = metrics.bottomSafeMarginPx
        val cardHeightPx = screen.tripSummaryOverlay?.height?.takeIf { it > 0 }
            ?: (216f * density).roundToInt()
        val padBottomPx = cardHeightPx +
            (ArrivalDebriefMapController.SUMMARY_CARD_CLEARANCE_DP * density).roundToInt() +
            bottomDockClearancePx

        val framePoints = buildList {
            addAll(summary.completedRoutePoints)
            summary.originPoint?.let { add(it) }
            summary.destinationPoint?.let { add(it) }
            summary.encounterPins.forEach { add(LatLngPoint(it.lat, it.lng)) }
            RadarAppState.currentLocation.value?.let { add(LatLngPoint(it.latitude, it.longitude)) }
            screen.lastFixGeoPoint?.let { add(LatLngPoint(it.latitude, it.longitude)) }
        }
        if (framePoints.isEmpty()) return

        val frameKey = "${summary.id}|${summary.completedRoutePoints.size}|${summary.encounterPins.size}|${map.width}x${map.height}|$leftPadPx|$topPadPx|$rightPadPx|$padBottomPx"
        if (screen.lastFramedArrivalKey == frameKey) return
        screen.lastFramedArrivalKey = frameKey

        val tileScale = map.tilesScaleFactor.toDouble().takeIf { it.isFinite() && it > 0.0 }
            ?: density.toDouble()
        val target = ArrivalDebriefMapController.computeAsymmetricRouteCameraTarget(
            points = framePoints,
            viewportWidthPx = map.width,
            viewportHeightPx = map.height,
            padLeftPx = leftPadPx,
            padTopPx = topPadPx,
            padRightPx = rightPadPx,
            padBottomPx = padBottomPx,
            tileScaleFactor = tileScale
        ) ?: return

        resetVerticalMapCenterOffsetImmediate(map)
        screen.arrivalDebriefController.animateNorthUpFullRouteCamera(
            map = map,
            target = target,
            animate = animate,
            durationMs = ArrivalDebriefMapController.CAMERA_ANIMATION_DURATION_MS,
            onOrientationApplied = { appliedDeg ->
                screen.lastAppliedMapOrientationDeg = appliedDeg
                // Strictly AFTER map rotation is applied:
                resetVerticalMapCenterOffsetImmediate(map)
            }
        )
    }

    internal fun refreshArrivalDebriefMapLayers() {
        renderMapOverlays()
        renderRouteCorridor()
        renderBreadcrumbs7Day()
        renderTrafficCameras()
        renderAircraftMarkers()
        renderSabreMarkers(forceRefresh = true)
        renderIncidentMarkers(forceRefresh = true)
        renderPoiMarkers()
    }

    internal fun hitTestRouteOverviewMapTap(screenX: Float, screenY: Float): Int? {
        val map = screen.osmMapView ?: return null
        val projection = map.projection ?: return null
        val density = screen.carContext.resources.displayMetrics.density
        val pt = android.graphics.Point()

        val anchors = screen.routeOverviewDeltaTagAnchors
        val bestCalloutIdx = selectBestRouteOverviewCalloutHitPure(
            screenX = screenX,
            screenY = screenY,
            density = density,
            anchorCount = anchors.size,
            routeIndexAt = { i -> anchors[i].first },
            projectAnchorAt = { i, outXY ->
                projection.toPixels(anchors[i].second, pt)
                outXY[0] = pt.x
                outXY[1] = pt.y
            }
        )
        if (bestCalloutIdx != null) return bestCalloutIdx

        val scratchGeo = GeoPoint(0.0, 0.0)
        return selectBestRouteOverviewLineHitPure(
            screenX = screenX,
            screenY = screenY,
            density = density,
            selectedRouteIndex = screen.selectedRouteIndex,
            alternatives = screen.routeAlternatives
        ) { lat, lng, outXY ->
            scratchGeo.setCoords(lat, lng)
            projection.toPixels(scratchGeo, pt)
            outXY[0] = pt.x
            outXY[1] = pt.y
        }
    }

    internal fun clearRouteOverviewMapOverlays() {
        val map = screen.osmMapView
        if (map != null && screen.routeOverviewMapOverlays.isNotEmpty()) {
            map.overlays.removeAll(screen.routeOverviewMapOverlays)
        }
        if (map != null && screen.routeOverviewPillMarkers.isNotEmpty()) {
            map.overlays.removeAll(screen.routeOverviewPillMarkers)
        }
        screen.routeOverviewMapOverlays.clear()
        screen.routeOverviewPillMarkers.clear()
        screen.routeOverviewDeltaTagAnchors.clear()
        if (!screen.isRouteOverviewMode) {
            screen.heatmapOverlay.setRouteOverviewDimmed(dimmed = false, mapView = map)
            screen.sabreHeatmapOverlay.setRouteOverviewDimmed(dimmed = false, mapView = map)
        }
    }

    internal fun renderRouteOverviewMapOverlays(map: MapView) {
        stopPoseFrameLoop()
        if (screen.lastAppliedMapOrientationDeg != 0f) {
            screen.lastAppliedMapOrientationDeg = 0f
        }
        map.setMapOrientation(0f)
        // Strictly AFTER map rotation is applied, instantly reset offset to (0, 0) for overview mode:
        resetVerticalMapCenterOffsetImmediate(map)
        clearRouteOverviewMapOverlays()
        screen.heatmapOverlay.setRouteOverviewDimmed(dimmed = true, mapView = map)
        screen.sabreHeatmapOverlay.setRouteOverviewDimmed(dimmed = true, mapView = map)
        val isDark = screen.hudBinder.resolveOverlayIsNight()
        val metrics = screen.viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val snapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(
            alternatives = screen.routeAlternatives,
            selectedIndex = screen.selectedRouteIndex
        )
        val clampedSelected = snapshot.selectedIndex
        val activePlan = screen.routeAlternatives.getOrNull(clampedSelected)
        val activePts = activePlan?.points?.takeIf { it.size >= 2 } ?: screen.routePoints

        if (snapshot.entries.size > 1) {
            val altOutlineArgb = if (isDark) Color.argb(145, 10, 16, 28) else Color.argb(105, 30, 41, 59)
            val altFillArgb = if (isDark) Color.argb(190, 134, 156, 186) else Color.argb(180, 100, 116, 139)
            snapshot.entries.forEach { entry ->
                val plan = screen.routeAlternatives.getOrNull(entry.routeIndex) ?: return@forEach
                if (entry.isSelected || plan.points.size < 2) return@forEach
                val altGeoPts = plan.points.map { GeoPoint(it.lat, it.lng) }
                val casing = Polyline(map).apply {
                    setPoints(altGeoPts)
                    outlinePaint.apply {
                        color = altOutlineArgb
                        strokeWidth = 9.5f * density
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                    }
                }
                val stroke = Polyline(map).apply {
                    setPoints(altGeoPts)
                    outlinePaint.apply {
                        color = altFillArgb
                        strokeWidth = 6.2f * density
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                    }
                }
                screen.routeOverviewMapOverlays.add(casing)
                screen.routeOverviewMapOverlays.add(stroke)
            }
        }

        if (activePts.size >= 2) {
            val activeGeoPts = activePts.map { GeoPoint(it.lat, it.lng) }
            val casing = Polyline(map).apply {
                setPoints(activeGeoPts)
                outlinePaint.apply {
                    color = if (isDark) Color.argb(235, 6, 14, 26) else Color.argb(220, 11, 24, 44)
                    strokeWidth = 11.5f * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
            }
            val primary = Polyline(map).apply {
                setPoints(activeGeoPts)
                outlinePaint.apply {
                    color = Color.rgb(0, 229, 255)
                    strokeWidth = 7.2f * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
            }
            screen.routeOverviewMapOverlays.add(casing)
            screen.routeOverviewMapOverlays.add(primary)

            activePlan?.trafficSections.orEmpty().forEach { section ->
                if (section.delaySeconds < 30) return@forEach
                val startIdx = section.startPointIndex.coerceIn(0, activeGeoPts.lastIndex)
                val endIdx = section.endPointIndex.coerceIn(startIdx, activeGeoPts.lastIndex)
                if (endIdx <= startIdx) return@forEach
                val tint = when {
                    section.delaySeconds >= 180 -> Color.rgb(255, 59, 92)
                    section.delaySeconds >= 75 -> Color.rgb(255, 145, 0)
                    else -> Color.rgb(255, 196, 0)
                }
                val seg = Polyline(map).apply {
                    setPoints(activeGeoPts.subList(startIdx, endIdx + 1))
                    outlinePaint.apply {
                        color = tint
                        strokeWidth = 7.2f * density
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                    }
                }
                screen.routeOverviewMapOverlays.add(seg)
            }
        }

        val originPt = activePts.firstOrNull()
            ?: RadarAppState.currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
        if (originPt != null) {
            val startMarker = Marker(map).apply {
                position = GeoPoint(originPt.lat, originPt.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = RouteOverviewMarkerDrawables.createStartPinDrawable(screen.carContext)
                setInfoWindow(null)
            }
            screen.routeOverviewMapOverlays.add(startMarker)
        }
        val destPt = screen.routeOverviewPendingDestination?.let { LatLngPoint(it.lat, it.lng) }
            ?: activePts.lastOrNull()
        if (destPt != null) {
            val destMarker = Marker(map).apply {
                position = GeoPoint(destPt.lat, destPt.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                icon = RouteOverviewMarkerDrawables.createDestinationPinDrawable(screen.carContext)
                setInfoWindow(null)
            }
            screen.routeOverviewMapOverlays.add(destMarker)
        }

        val placedCallouts = mutableListOf<LatLngPoint>()
        val selectedEntry = snapshot.selectedEntry
        if (selectedEntry != null && activePlan != null && activePlan.points.size >= 2) {
            val primaryAnchor = RouteOverviewGeometry.findSelectedRouteCalloutPoint(
                activePoints = activePlan.points,
                existingCalloutPoints = placedCallouts
            )
            if (primaryAnchor != null) {
                placedCallouts.add(primaryAnchor)
                val geo = GeoPoint(primaryAnchor.lat, primaryAnchor.lng)
                screen.routeOverviewDeltaTagAnchors.add(selectedEntry.routeIndex to geo)
                val primaryPillMarker = Marker(map).apply {
                    position = geo
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = createEnlargedRoutePillDrawable(
                        context = screen.carContext,
                        pill = selectedEntry.mapPill,
                        evBatteryDelta = null,
                        isDarkMap = isDark,
                        densityOverride = density,
                        textScaleMultiplier = metrics.hudTextScaleMultiplier
                    )
                    title = selectedEntry.mapPill.text
                    setInfoWindow(null)
                }
                screen.routeOverviewPillMarkers.add(primaryPillMarker)
            }
        }
        if (snapshot.entries.size > 1 && activePlan != null) {
            snapshot.entries.forEach { entry ->
                val altPlan = screen.routeAlternatives.getOrNull(entry.routeIndex) ?: return@forEach
                if (entry.isSelected || altPlan.points.size < 2) return@forEach
                val anchorPt = RouteOverviewGeometry.findDivergentCalloutPoint(
                    alternativePoints = altPlan.points,
                    activePoints = activePlan.points,
                    existingCalloutPoints = placedCallouts
                ) ?: return@forEach
                placedCallouts.add(anchorPt)
                val geo = GeoPoint(anchorPt.lat, anchorPt.lng)
                screen.routeOverviewDeltaTagAnchors.add(entry.routeIndex to geo)
                val evBatteryDelta = RadarAppState.computeAlternativeRouteEvBatteryDelta(
                    primaryDistanceMeters = activePlan.totalDistanceMeters,
                    alternativeDistanceMeters = altPlan.totalDistanceMeters
                )?.takeUnless { it.isNegligible }
                val tagMarker = Marker(map).apply {
                    position = geo
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = createEnlargedRoutePillDrawable(
                        context = screen.carContext,
                        pill = entry.mapPill,
                        evBatteryDelta = evBatteryDelta,
                        isDarkMap = isDark,
                        densityOverride = density,
                        textScaleMultiplier = metrics.hudTextScaleMultiplier
                    )
                    title = formatRouteOverviewPillLabel(entry.mapPill.text, evBatteryDelta)
                    setInfoWindow(null)
                }
                screen.routeOverviewPillMarkers.add(tagMarker)
            }
        }

        if (screen.routeOverviewMapOverlays.isNotEmpty()) {
            map.overlays.addAll(screen.routeOverviewMapOverlays)
        }

        if (screen.sabreMarkers.isNotEmpty()) {
            map.overlays.removeAll(screen.sabreMarkers)
            map.overlays.addAll(screen.sabreMarkers)
        }
        screen.bringVehicleToFront(map)

        val frameSig = computeRouteOverviewFrameSignaturePure(
            alternatives = screen.routeAlternatives,
            activePointCount = activePts.size,
            pendingDestinationPlaceId = screen.routeOverviewPendingDestination?.placeId
        )
        if (shouldReframeRouteOverview(screen.lastFramedOverviewSignature, frameSig)) {
            val bounds = RouteOverviewGeometry.computeCombinedBounds(
                routes = screen.routeAlternatives,
                fallbackRoutePoints = activePts,
                origin = originPt,
                destination = screen.routeOverviewPendingDestination
            )
            if (bounds != null) {
                screen.lastFramedOverviewSignature = frameSig
                val padded = bounds.paddedForOverview(
                    topFraction = 0.16,
                    bottomFraction = 0.34,
                    horizontalFraction = 0.14
                )
                val bbox = BoundingBox(padded.north, padded.east, padded.south, padded.west)
                val padPx = (24f * density).toInt()
                screen.lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
                resetVerticalMapCenterOffsetImmediate(map)
                runCatching {
                    map.zoomToBoundingBox(bbox, false, padPx)
                }
                scheduleHeatmapTransitionFlush(immediateFlush = true)
            }
        }
        map.invalidate()
    }

    internal fun applyAutomaticMapStyle(forceKeyRefresh: Boolean = false) {
        val map = screen.osmMapView ?: return
        val carContext = screen.carContext
        val currentSettings = RadarAppState.settings.value
        val viewTheme = currentSettings.mapViewTheme
        val decision = MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = viewTheme,
            appThemeMode = currentSettings.appThemeMode
        )
        if (!forceKeyRefresh &&
            screen.lastAppliedDarkTheme == decision.isDark &&
            screen.lastAppliedViewTheme == viewTheme
        ) return
        screen.lastAppliedDarkTheme = decision.isDark
        screen.lastAppliedViewTheme = viewTheme

        runCatching {
            val stack = MapThemeResolver.resolveTileStack(
                isDark = decision.isDark,
                viewTheme = viewTheme,
                preferCachedTilesWhenKeyMissing = true
            )
            val bgColor = MapThemeResolver.loadingBackgroundArgb(decision.isDark)
            val gridColor = MapThemeResolver.loadingGridLineArgb(decision.isDark)
            val baseSourceName = stack.baseTileSource.name()
            val baseSourceChanged = screen.lastAppliedBaseTileSourceName != baseSourceName
            if (!forceKeyRefresh && screen.lastAppliedBaseTileSourceName != null && baseSourceChanged) {
                runCatching { map.tileProvider.clearTileCache() }
            }
            screen.lastAppliedBaseTileSourceName = baseSourceName
            map.setBackgroundColor(bgColor)
            map.overlayManager.tilesOverlay.apply {
                loadingBackgroundColor = bgColor
                loadingLineColor = gridColor
                setColorFilter(MapThemeResolver.colorFilterForTileStack(stack, decision.isDark))
            }
            if (baseSourceChanged || forceKeyRefresh) {
                map.setTileSource(stack.baseTileSource)
            }
            screen.labelTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            screen.labelTileOverlay = null
            if (stack.useUprightVectorLabels) {
                val density = carContext.resources.displayMetrics.density
                val targetKey = MapsConfig.sanitizeApiKey(stack.vectorLabelApiKey)
                val loc = screen.interpolatedAvatarPoint ?: RadarAppState.currentLocation.value?.let {
                    LatLngPoint(it.latitude, it.longitude)
                }
                val existingVector = screen.vectorLabelOverlay
                if (existingVector != null && canReuseVectorLabelOverlay(
                        hasExistingOverlay = true,
                        useUprightVectorLabels = true,
                        existingApiKey = lastVectorLabelApiKey,
                        targetApiKey = targetKey,
                        existingDensity = lastVectorLabelDensity,
                        targetDensity = density,
                        forceKeyRefresh = forceKeyRefresh
                    )
                ) {
                    existingVector.isEnabled = true
                    existingVector.updateVehicleAvatarExclusion(
                        location = loc,
                        radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
                    )
                    if (!map.overlays.contains(existingVector)) {
                        map.overlays.add(0, existingVector)
                    }
                } else {
                    existingVector?.let { incompatible ->
                        runCatching { incompatible.onDetach(map) }
                        map.overlays.remove(incompatible)
                    }
                    screen.vectorLabelOverlay = null
                    val vOverlay = TomTomVectorLabelOverlay(
                        apiKey = stack.vectorLabelApiKey,
                        density = density
                    ).apply {
                        updateVehicleAvatarExclusion(
                            location = loc,
                            radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
                        )
                    }
                    screen.vectorLabelOverlay = vOverlay
                    lastVectorLabelApiKey = targetKey
                    lastVectorLabelDensity = density
                    map.overlays.add(0, vOverlay)
                }
            } else {
                screen.vectorLabelOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.vectorLabelOverlay = null
                lastVectorLabelApiKey = null
                lastVectorLabelDensity = Float.NaN
                stack.overlayTileSource?.let { labelSrc ->
                    val provider = com.example.service.MapTileCacheManager.createTileProvider(
                        carContext.applicationContext,
                        labelSrc
                    ).apply { setUseDataConnection(true) }
                    val overlay = TilesOverlay(provider, carContext).apply {
                        loadingBackgroundColor = Color.TRANSPARENT
                        loadingLineColor = Color.TRANSPARENT
                    }
                    screen.labelTileOverlay = overlay
                    map.overlays.add(0, overlay)
                }
            }
            val isSatellite = viewTheme == MapViewTheme.SATELLITE
            val maxZoom = if (isSatellite) SpeedAutoZoomController.SATELLITE_MAX_ZOOM else 19.0
            map.maxZoomLevel = maxZoom
            if (isSatellite && map.zoomLevelDouble > SpeedAutoZoomController.SATELLITE_MAX_ZOOM) {
                screen.currentZoomLevel = SpeedAutoZoomController.SATELLITE_MAX_ZOOM
                map.controller.setZoom(SpeedAutoZoomController.SATELLITE_MAX_ZOOM)
            }
            if (screen.lastTrafficOverlayIsDark != decision.isDark) {
                renderMapOverlays()
            } else {
                ensurePersistentHeatmapLayersAttached(mapOverride = map, notifyViewportMoved = true)
                screen.bringVehicleToFront(map)
                map.invalidate()
            }
            renderBreadcrumbs7Day()
        }
        val themeLogMessage =
            "Auto ${viewTheme.shortLabel} (TomTom) -> ${if (decision.isDark) "Dark" else "Light"} (${decision.reason})"
        if (shouldLogMapThemeTransition(lastLoggedAutoMapThemeMessage, themeLogMessage)) {
            lastLoggedAutoMapThemeMessage = themeLogMessage
            RadarAppState.appendLog("MAP THEME", themeLogMessage)
        }
    }

    internal fun releaseSurfaceResources() {
        stopPoseFrameLoop()
        poseInterpolator.reset()
        lastPoseFrameSpeedMph = 0.0
        lastOverlayRebuildAtMs = 0L
        lastOverlayRebuildPoint = null
        lastLocationOverlayDataSig = 0L
        lastRenderedLockoutZoneSigLong = null
        lastHeadlightMemoKey = null
        lastLoggedAutoMapThemeMessage = null
        wasInPinHoldOrGarageMute = false
        hasReceivedLiveMovingPose = false
        lastMapPanAtMs = 0L
        stationarySinceAtMs = 0L
        surfaceHandler.removeCallbacks(heatmapSettleFlushRunnable)
        surfaceHandler.removeCallbacks(coalescedSabreUpdateRunnable)
        synchronized(pendingLiveSabreAlertsById) {
            isSabreCoalescedUpdateScheduled = false
            lastSabreCoalescedUpdateUptimeMs = 0L
            pendingLiveSabreAlertsById.clear()
        }
        activeRouteProjectionCache = null
        activeRouteProjectionSignature = 0L
        lastRouteCorridorWasActive = false
        detectorGpsPoisObserverJob?.cancel()
        detectorGpsPoisObserverJob = null
        carVerticalAnchorPreviewObserverJob?.cancel()
        carVerticalAnchorPreviewObserverJob = null
        val map = screen.osmMapView
        if (map != null) {
            // Pass C AUD-07 / [OPUS-01]: Detach tile & vector overlays explicitly and clear
            // map.overlays BEFORE map.onDetach() so osmdroid never invokes Marker.onDetach(map)
            // on shared-bitmap / pooled markers.
            runCatching { screen.weatherTileOverlay?.onDetach(map) }
            runCatching { screen.trafficTileOverlay?.onDetach(map) }
            runCatching { screen.incidentsTileOverlay?.onDetach(map) }
            runCatching { screen.labelTileOverlay?.onDetach(map) }
            runCatching { screen.vectorLabelOverlay?.onDetach(map) }
            runCatching { map.overlays.clear() }
            runCatching {
                map.onPause()
                map.onDetach()
            }
        }
        screen.weatherTileOverlay = null
        screen.trafficTileOverlay = null
        screen.incidentsTileOverlay = null
        screen.lastTrafficOverlayIsDark = null
        screen.labelTileOverlay = null
        screen.vectorLabelOverlay = null
        lastVectorLabelApiKey = null
        lastVectorLabelDensity = Float.NaN
        screen.overlayRenderer.reset()
        screen.vehicleMarker = null
        lastVehicleAvatarKey = null
        screen.lastCameraCenterPoint = null
        screen.lastAppliedMapOrientationDeg = null
        screen.headingSession.reset()
        lastValidTravelHeadingDeg = null
        lastRouteCorridorSignature = 0L
        lastPolylineSwapAtMs = 0L
        lastObservedRouteAltIndex = -1
        autoZoomMirrorSmoothedSpeedMph = null
        lastAppliedHighwayFollowZoomMode = null
        screen.heatmapOverlay.setRouteOverviewDimmed(dimmed = false)
        screen.sabreHeatmapOverlay.setRouteOverviewDimmed(dimmed = false)
        screen.heatmapOverlay.invalidateTiles(null)
        screen.sabreHeatmapOverlay.invalidateTiles(null)
        circleDrawableCache.clear()
        synchronized(enlargedRoutePillBitmapCache) {
            enlargedRoutePillBitmapCache.clear()
        }
        screen.clusterPolygons.clear()
        screen.sabreZonePolygons.clear()
        screen.lockoutZonePolygons.clear()
        screen.lastRenderedLockoutZoneSig = null
        screen.zoneBadgeOverlay.updateBadges(emptyList())
        screen.zoneBadgeOverlay.updateExclusionRects(emptyList())
        sabreMarkerPool.clear()
        attachedSabreMarkers.clear()
        incidentMarkerPool.clear()
        attachedIncidentMarkers.clear()
        lastSabreMapRef = null
        lastIncidentMapRef = null
        screen.sabreMarkers.clear()
        screen.incidentMarkers.clear()
        screen.poiMarkers.clear()
        screen.lastRenderedEncounters = null
        screen.lastRenderedClusters = null
        screen.lastRenderedHeatmapEnabled = null
        screen.lastRenderedSabreHistory = null
        screen.lastRenderedSabreZones = null
        screen.lastRenderedSabreHeatmapEnabled = null
        screen.lastRenderedAheadAlerts = null
        screen.lastRenderedRawAlerts = null
        screen.lastRenderedIncidents = null
        screen.lastRenderedRoutePois = null
        screen.lastRenderedPitStopId = null
        screen.lastHudSabreKey = null
        screen.lastCameraSafeOffsetX = Int.MIN_VALUE
        screen.lastCameraSafeOffsetY = Int.MIN_VALUE
        lastAppliedHorizontalOffsetXPx = Int.MIN_VALUE
        lastAppliedVerticalOffsetYPx = Int.MIN_VALUE
        isApplyingAuthoritativeMapOffset = false
        isInitialMapViewAttaching = false
        stationaryCameraLatched = null
        cameraOffsetInterpolator.clearForSurfaceRelease()
        attachedSurfaceRootRef?.get()?.let { rootView ->
            runCatching {
                if (rootView.viewTreeObserver.isAlive) {
                    rootView.viewTreeObserver.removeOnPreDrawListener(rootPreDrawOffsetGuard)
                }
            }
        }
        attachedSurfaceRootRef = null
        screen.lastCameraStationaryState = null
        screen.osmMapView?.removeOnLayoutChangeListener(screen.hudBinder.hudSafeZoneLayoutListener)
        screen.hudBinder.releaseHudViewReferences()
        screen.osmMapView = null
        screen.arrivalDebriefController.reset(map)
        screen.lastFramedArrivalKey = null
        screen.lastStartedCountdownSummaryId = null
        screen.lastFramedOverviewSignature =
            resetOverviewFramingOnSurfaceRelease(screen.lastFramedOverviewSignature)
        clearRouteOverviewMapOverlays()
        screen.interpolatedAvatarPoint = null
        screen.lastLiveTrailAnchorPoint = null
        lastLiveTrailSamplePoint = null
        lastLiveTrailSampleAtMs = 0L
        lastObservedBreadcrumbSessionStartedAtMs = 0L
        runCatching { screen.presentation?.dismiss() }
        screen.presentation = null
        runCatching { screen.virtualDisplay?.release() }
        screen.virtualDisplay = null
    }

    internal fun updateLiveBreadcrumbTailForPoint(map: MapView, avatarPoint: LatLngPoint?): Boolean {
        val currentSettings = RadarAppState.settings.value
        val hasCompletedTripSummary = screen.completedTripSummary != null
        val currentSessionStartedAtMs = screen.activeTripTelemetry.startedAtMs
        val shouldClearTail = shouldClearLiveTailHistoryOnStateChange(
            showBreadcrumbs7Day = currentSettings.showBreadcrumbs7Day,
            hasCompletedTripSummary = hasCompletedTripSummary,
            previousSessionStartedAtMs = lastObservedBreadcrumbSessionStartedAtMs,
            currentSessionStartedAtMs = currentSessionStartedAtMs
        )
        if (currentSessionStartedAtMs > 0L) {
            lastObservedBreadcrumbSessionStartedAtMs = currentSessionStartedAtMs
        }
        val showBreadcrumbs = !hasCompletedTripSummary && currentSettings.showBreadcrumbs7Day
        val isSatelliteOrHybrid = currentSettings.mapViewTheme == MapViewTheme.SATELLITE
        val density = screen.carContext.resources.displayMetrics.density
        if (shouldClearTail) {
            screen.lastLiveTrailAnchorPoint = null
            lastLiveTrailSamplePoint = null
            lastLiveTrailSampleAtMs = 0L
            screen.overlayRenderer.clearLiveTailHistory()
        }
        if (!showBreadcrumbs) {
            return screen.overlayRenderer.updateLiveBreadcrumbTail(
                map = map,
                showBreadcrumbs = false,
                liveAvatarPoint = null,
                segments = screen.breadcrumbs7Day,
                density = density,
                activeRoutePoints = emptyList(),
                sessionAnchorPoint = null,
                isDeadReckoningActive = false,
                isSatelliteOrHybrid = isSatelliteOrHybrid
            )
        }
        // Retain live tail history intact across transient dead-reckoning pauses or null-fix redraws.
        if (screen.deadReckoningState.isActive || avatarPoint == null) {
            return false
        }
        val activeRouteMask = if (
            RadarAppState.activeDestination.value != null &&
            !screen.isRouteOverviewMode &&
            !hasCompletedTripSummary &&
            screen.routePoints.size >= 2
        ) {
            screen.routePoints
        } else {
            emptyList()
        }
        return screen.overlayRenderer.updateLiveBreadcrumbTail(
            map = map,
            showBreadcrumbs = true,
            liveAvatarPoint = avatarPoint,
            segments = screen.breadcrumbs7Day,
            density = density,
            activeRoutePoints = activeRouteMask,
            sessionAnchorPoint = screen.lastLiveTrailAnchorPoint,
            isDeadReckoningActive = false,
            isSatelliteOrHybrid = isSatelliteOrHybrid
        )
    }

    internal fun renderBreadcrumbs7Day() {
        val map = screen.osmMapView ?: return
        val currentSettings = RadarAppState.settings.value
        val showBreadcrumbs = screen.completedTripSummary == null && currentSettings.showBreadcrumbs7Day
        val isSatelliteOrHybrid = currentSettings.mapViewTheme == MapViewTheme.SATELLITE
        val density = screen.carContext.resources.displayMetrics.density
        val activeRouteMask = if (
            RadarAppState.activeDestination.value != null &&
            !screen.isRouteOverviewMode &&
            screen.completedTripSummary == null &&
            screen.routePoints.size >= 2
        ) {
            screen.routePoints
        } else {
            emptyList()
        }
        val activeSessionStartedAtMs = screen.activeTripTelemetry.startedAtMs.takeIf { it > 0L }
            ?: (System.currentTimeMillis() - com.example.service.RouteBreadcrumbRepository.ARCHIVED_SESSION_CUTOFF_AGE_MS)
        val historyChanged = screen.overlayRenderer.renderBreadcrumbs7Day(
            map = map,
            showBreadcrumbs = showBreadcrumbs,
            segments = screen.breadcrumbs7Day,
            density = density,
            activeRoutePoints = activeRouteMask,
            activeSessionStartedAtMs = activeSessionStartedAtMs,
            isSatelliteOrHybrid = isSatelliteOrHybrid
        )
        val livePoint = screen.interpolatedAvatarPoint ?: RadarAppState.currentLocation.value?.let {
            LatLngPoint(it.latitude, it.longitude)
        }
        val tailChanged = updateLiveBreadcrumbTailForPoint(map, livePoint)
        val previewChanged = screen.overlayRenderer.renderDeadReckoningPreview(
            map = map,
            previewPoints = screen.deadReckoningPreviewPath,
            isDeadReckoningActive = screen.completedTripSummary == null && screen.deadReckoningState.isActive,
            density = density
        )
        if (historyChanged || tailChanged || previewChanged) {
            screen.bringVehicleToFront(map)
            map.invalidate()
        }
    }

    internal fun renderTrafficCameras(enforceLayerOrder: Boolean = true) {
        val map = screen.osmMapView ?: return
        val currentSettings = RadarAppState.settings.value
        val activeCameras = if (screen.completedTripSummary != null) emptyList() else screen.trafficCameras
        val activeDetectorPois = if (screen.completedTripSummary != null) {
            emptyList()
        } else {
            RadarAppState.detectorGpsPois.value
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = screen.smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()
        val density = screen.carContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val prevRenderedRlcSig = screen.overlayRenderer.computeActiveRenderedRlcSignature()
        val camerasChanged = screen.overlayRenderer.renderTrafficCameras(
            map = map,
            cameras = activeCameras,
            speedCamEnabled = currentSettings.speedCameraAlertsEnabled,
            redLightCamEnabled = currentSettings.redLightCameraAlertsEnabled,
            hazardIconScale = hazardScale,
            density = density,
            carPoint = carPt,
            carHeadingDeg = carHeadingDeg,
            activeRoutePoints = screen.routePoints,
            detectorGpsPois = activeDetectorPois,
            sabreAlerts = screen.rawAlerts,
            mapOrientationDeg = map.mapOrientation,
            circleIconFactory = { fillArgb, strokeArgb, sizePx ->
                createCircleDrawable(fillArgb, strokeArgb, sizePx)
            }
        )
        val nextRenderedRlcSig = screen.overlayRenderer.computeActiveRenderedRlcSignature()
        val roadControlsChanged = if (prevRenderedRlcSig != nextRenderedRlcSig) {
            renderRoadControlMarkers(enforceLayerOrder = false)
        } else {
            false
        }
        val userMarksChanged = screen.overlayRenderer.renderDetectorUserMarks(
            map = map,
            detectorGpsPois = activeDetectorPois,
            hazardIconScale = hazardScale,
            density = density,
            carPoint = carPt
        )
        if (enforceLayerOrder && (camerasChanged || userMarksChanged || roadControlsChanged)) {
            screen.bringVehicleToFront(map)
            map.invalidate()
        }
    }

    internal fun renderRouteCorridor(enforceLayerOrder: Boolean = true) {
        val map = screen.osmMapView ?: return
        val arrivalSummary = screen.completedTripSummary
        if (arrivalSummary != null) {
            resetVerticalMapCenterOffsetImmediate(map)
            clearRouteOverviewMapOverlays()
            screen.overlayRenderer.renderRouteCorridor(map, emptyList(), emptyList())
            val density = screen.carContext.resources.displayMetrics.density.coerceAtLeast(1f)
            screen.arrivalDebriefController.renderArrivalOverlays(
                map = map,
                context = screen.carContext,
                summary = arrivalSummary,
                density = density
            )
            if (enforceLayerOrder) {
                screen.bringVehicleToFront(map)
                map.invalidate()
            }
            return
        }
        screen.arrivalDebriefController.clearArrivalOverlays(map)
        if (screen.isRouteOverviewMode) {
            screen.overlayRenderer.renderRouteCorridor(map, emptyList(), emptyList())
            renderRouteOverviewMapOverlays(map)
            return
        }
        clearRouteOverviewMapOverlays()
        checkAndRecordPolylineSwap()
        syncActiveRouteProjectionCache(screen.routePoints)
        val carLoc = RadarAppState.currentLocation.value
        val carPt = screen.interpolatedAvatarPoint
            ?: carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = resolveGuardedAvatarHeadingDeg(location = carLoc)?.toDouble()
        val isActiveRoute = screen.routePoints.size >= 2
        val routeJustStarted = isActiveRoute && !lastRouteCorridorWasActive
        lastRouteCorridorWasActive = isActiveRoute
        if (screen.overlayRenderer.renderRouteCorridor(
                map = map,
                routePoints = screen.routePoints,
                threatSegments = screen.threatRouteSegments,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg
            )
        ) {
            if (enforceLayerOrder) {
                screen.bringVehicleToFront(map)
            }
            if (routeJustStarted) {
                scheduleHeatmapTransitionFlush(immediateFlush = false)
            }
            if (enforceLayerOrder) {
                map.invalidate()
            }
        } else if (routeJustStarted) {
            scheduleHeatmapTransitionFlush(immediateFlush = false)
        }
    }

    internal fun renderAircraftMarkers() {
        val map = screen.osmMapView ?: return
        val showAircraft = screen.completedTripSummary == null && RadarAppState.settings.value.showAircraftLayer
        if (screen.overlayRenderer.renderAircraftMarkers(
                map = map,
                showAircraft = showAircraft,
                targets = screen.aircraftTargets,
                circleIconFactory = { fillArgb, strokeArgb, sizePx ->
                    createCircleDrawable(fillArgb, strokeArgb, sizePx)
                }
            )
        ) {
            screen.bringVehicleToFront(map)
            map.invalidate()
        }
    }

    internal fun renderRoadControlMarkers(enforceLayerOrder: Boolean = true): Boolean {
        val map = screen.osmMapView ?: return false
        val settings = RadarAppState.settings.value
        val showRoadControls = screen.completedTripSummary == null &&
            !screen.isRouteOverviewMode &&
            settings.showRoadControlsEnabled
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = screen.smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()
        val changed = screen.overlayRenderer.renderRoadControlMarkers(
            map = map,
            showRoadControls = showRoadControls,
            controls = RadarAppState.upcomingRoadControls.value,
            hazardIconScale = hazardScale,
            carPoint = carPt,
            carHeadingDeg = carHeadingDeg,
            activeRoutePoints = screen.routePoints
        )
        if (changed && enforceLayerOrder) {
            screen.bringVehicleToFront(map)
            map.invalidate()
        }
        return changed
    }

    internal fun renderMapOverlays(
        allowClearHeatmap: Boolean = false,
        forceHeatmapCacheFlush: Boolean = false
    ) {
        val map = screen.osmMapView ?: return
        val settings = RadarAppState.settings.value

        if (screen.completedTripSummary != null) {
            if (map.overlays.contains(screen.heatmapOverlay) || screen.lastRenderedEncounters != null) {
                screen.heatmapOverlay.isEnabled = false
                screen.heatmapOverlay.invalidateTiles(map)
                map.overlays.remove(screen.heatmapOverlay)
                screen.lastRenderedEncounters = null
            }
            if (screen.clusterPolygons.isNotEmpty() || screen.lastRenderedHeatmapEnabled != null) {
                map.overlays.removeAll(screen.clusterPolygons)
                screen.clusterPolygons.clear()
                screen.lastRenderedHeatmapEnabled = null
                screen.lastRenderedClusters = null
            }
            if (map.overlays.contains(screen.sabreHeatmapOverlay) || screen.lastRenderedSabreHistory != null) {
                screen.sabreHeatmapOverlay.isEnabled = false
                screen.sabreHeatmapOverlay.invalidateTiles(map)
                map.overlays.remove(screen.sabreHeatmapOverlay)
                screen.lastRenderedSabreHistory = null
            }
            if (screen.sabreZonePolygons.isNotEmpty() || screen.lastRenderedSabreHeatmapEnabled != null) {
                map.overlays.removeAll(screen.sabreZonePolygons)
                screen.sabreZonePolygons.clear()
                screen.lastRenderedSabreHeatmapEnabled = null
                screen.lastRenderedSabreZones = null
            }
            if (screen.trafficTileOverlay != null || screen.incidentsTileOverlay != null) {
                screen.trafficTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.incidentsTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.trafficTileOverlay = null
                screen.incidentsTileOverlay = null
                screen.lastTrafficOverlayIsDark = null
            }
            if (screen.weatherTileOverlay != null) {
                screen.weatherTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.weatherTileOverlay = null
            }
            if (screen.lockoutZonePolygons.isNotEmpty() ||
                lastRenderedLockoutZoneSigLong != null ||
                screen.lastRenderedLockoutZoneSig != null
            ) {
                map.overlays.removeAll(screen.lockoutZonePolygons)
                screen.lockoutZonePolygons.clear()
                lastRenderedLockoutZoneSigLong = null
                screen.lastRenderedLockoutZoneSig = null
            }
            screen.zoneBadgeOverlay.updateBadges(emptyList())
            map.overlays.remove(screen.zoneBadgeOverlay)
            screen.bringVehicleToFront(map)
            map.invalidate()
            return
        }

        val shouldEvaluateRadarHeatmap = settings.showHeatmapLayer &&
            (screen.filteredEncounters.isNotEmpty() || (!allowClearHeatmap && screen.heatmapTileProvider.hasData()))
        if (shouldEvaluateRadarHeatmap) {
            val encountersChanged = screen.lastRenderedEncounters !== screen.filteredEncounters &&
                screen.lastRenderedEncounters != screen.filteredEncounters
            if (encountersChanged ||
                forceHeatmapCacheFlush ||
                !map.overlays.contains(screen.heatmapOverlay) ||
                !screen.heatmapOverlay.isEnabled
            ) {
                val datasetChanged = if (screen.filteredEncounters.isNotEmpty() || allowClearHeatmap) {
                    screen.lastRenderedEncounters = screen.filteredEncounters
                    screen.heatmapTileProvider.updateEncounters(
                        updated = screen.filteredEncounters,
                        allowClear = allowClearHeatmap
                    )
                } else {
                    false
                }
                if (screen.heatmapTileProvider.hasData()) {
                    screen.heatmapOverlay.isEnabled = true
                    if (!map.overlays.contains(screen.heatmapOverlay)) {
                        map.overlays.add(screen.heatmapOverlay)
                    }
                    if (datasetChanged || forceHeatmapCacheFlush) {
                        if (!datasetChanged) {
                            screen.heatmapTileProvider.bumpCacheGeneration()
                        }
                        screen.heatmapOverlay.invalidateTiles(map)
                    }
                } else {
                    screen.heatmapOverlay.isEnabled = false
                    screen.heatmapOverlay.invalidateTiles(map)
                    map.overlays.remove(screen.heatmapOverlay)
                }
            }
        } else if (map.overlays.contains(screen.heatmapOverlay) ||
            screen.lastRenderedEncounters != null ||
            allowClearHeatmap
        ) {
            if (allowClearHeatmap) {
                screen.heatmapTileProvider.updateEncounters(emptyList(), allowClear = true)
            }
            screen.heatmapOverlay.isEnabled = false
            screen.heatmapOverlay.invalidateTiles(map)
            map.overlays.remove(screen.heatmapOverlay)
            screen.lastRenderedEncounters = null
        }

        val clustersChanged = screen.lastRenderedHeatmapEnabled != settings.showHeatmapLayer ||
            (screen.lastRenderedClusters !== screen.hotspotClusters && screen.lastRenderedClusters != screen.hotspotClusters)
        val ringDensity = screen.carContext.resources.displayMetrics.density.coerceAtLeast(1f)
        if (clustersChanged) {
            screen.lastRenderedHeatmapEnabled = settings.showHeatmapLayer
            screen.lastRenderedClusters = screen.hotspotClusters
            map.overlays.removeAll(screen.clusterPolygons)
            screen.clusterPolygons.clear()
            if (settings.showHeatmapLayer) {
                screen.hotspotClusters.forEach { cluster ->
                    val circle = Polygon(map).apply {
                        points = Polygon.pointsAsCircle(
                            GeoPoint(cluster.centerLat, cluster.centerLng),
                            260.0
                        )
                        CarMapOverlayRenderer.applyThinDashedGeofenceRingStyle(this, ringDensity)
                    }
                    screen.clusterPolygons.add(circle)
                }
                if (screen.clusterPolygons.isNotEmpty()) {
                    map.overlays.addAll(screen.clusterPolygons)
                }
            }
        }

        if (settings.showSabreHeatmapLayer && (screen.sabreHistoricalAlerts.isNotEmpty() || screen.sabreHeatmapTileProvider.hasData())) {
            val sabreChanged = screen.sabreHistoricalAlerts.isNotEmpty() &&
                screen.lastRenderedSabreHistory !== screen.sabreHistoricalAlerts &&
                screen.lastRenderedSabreHistory != screen.sabreHistoricalAlerts
            if (sabreChanged ||
                forceHeatmapCacheFlush ||
                !map.overlays.contains(screen.sabreHeatmapOverlay) ||
                !screen.sabreHeatmapOverlay.isEnabled
            ) {
                val datasetChanged = if (screen.sabreHistoricalAlerts.isNotEmpty()) {
                    screen.lastRenderedSabreHistory = screen.sabreHistoricalAlerts
                    screen.sabreHeatmapTileProvider.updateSabreAlerts(screen.sabreHistoricalAlerts, allowClear = false)
                } else {
                    false
                }
                screen.sabreHeatmapOverlay.isEnabled = true
                if (!map.overlays.contains(screen.sabreHeatmapOverlay)) {
                    map.overlays.add(screen.sabreHeatmapOverlay)
                }
                if (datasetChanged || forceHeatmapCacheFlush) {
                    if (!datasetChanged) {
                        screen.sabreHeatmapTileProvider.bumpCacheGeneration()
                    }
                    screen.sabreHeatmapOverlay.invalidateTiles(map)
                }
            }
        } else if (map.overlays.contains(screen.sabreHeatmapOverlay) || screen.lastRenderedSabreHistory != null) {
            screen.sabreHeatmapOverlay.isEnabled = false
            screen.sabreHeatmapOverlay.invalidateTiles(map)
            map.overlays.remove(screen.sabreHeatmapOverlay)
            screen.lastRenderedSabreHistory = null
        }

        val carLocForZones = RadarAppState.currentLocation.value
        val carPtForZones = carLocForZones?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingForZones = screen.smoothedHeadingDeg?.toDouble()
            ?: carLocForZones?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val routeProjectionForZones = syncActiveRouteProjectionCache(screen.routePoints)
        val activeSabreHeatZones = screen.sabreHeatZones.filterNot { zone ->
            ZoneLabelBadgeOverlay.isHazardAlertType(zone.dominantType) &&
                WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = zone.centerLat,
                    eventLng = zone.centerLng,
                    carPoint = carPtForZones,
                    carHeadingDeg = carHeadingForZones,
                    routePoints = screen.routePoints,
                    routeProjection = routeProjectionForZones,
                    eventKey = zone.id
                ) <= 0f
        }
        val sabreZonesChanged = screen.lastRenderedSabreHeatmapEnabled != settings.showSabreHeatmapLayer ||
            (screen.lastRenderedSabreZones !== activeSabreHeatZones && screen.lastRenderedSabreZones != activeSabreHeatZones)
        if (sabreZonesChanged) {
            screen.lastRenderedSabreHeatmapEnabled = settings.showSabreHeatmapLayer
            screen.lastRenderedSabreZones = activeSabreHeatZones
            map.overlays.removeAll(screen.sabreZonePolygons)
            screen.sabreZonePolygons.clear()
            if (settings.showSabreHeatmapLayer) {
                activeSabreHeatZones.forEach { zone ->
                    val circle = Polygon(map).apply {
                        points = Polygon.pointsAsCircle(
                            GeoPoint(zone.centerLat, zone.centerLng),
                            290.0
                        )
                        CarMapOverlayRenderer.applyThinDashedGeofenceRingStyle(this, ringDensity)
                    }
                    screen.sabreZonePolygons.add(circle)
                }
                if (screen.sabreZonePolygons.isNotEmpty()) {
                    map.overlays.addAll(screen.sabreZonePolygons)
                }
            }
        }

        val tomTomKey = MapsConfig.tomTomApiKey()
        val isDark = screen.hudBinder.resolveOverlayIsNight()
        val headingUpActive = settings.mapHeadingUp && !screen.isRouteOverviewMode
        if (settings.showTrafficLayer && tomTomKey != null) {
            if (screen.lastTrafficOverlayIsDark != isDark) {
                screen.trafficTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.incidentsTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.trafficTileOverlay = null
                screen.incidentsTileOverlay = null
                screen.lastTrafficOverlayIsDark = isDark
            }
            val traffic = screen.trafficTileOverlay ?: MapOverlaysRepository
                .createTomTomTrafficOsmdroidOverlay(screen.carContext, apiKey = null, isDark = isDark)
                .also { screen.trafficTileOverlay = it }
            if (!map.overlays.contains(traffic)) {
                map.overlays.add(0, traffic)
            }
            if (!headingUpActive) {
                val incidentsLayer = screen.incidentsTileOverlay ?: MapOverlaysRepository
                    .createTomTomIncidentsOsmdroidOverlay(screen.carContext, apiKey = null, isDark = isDark)
                    .also { screen.incidentsTileOverlay = it }
                if (!map.overlays.contains(incidentsLayer)) {
                    map.overlays.add(1.coerceAtMost(map.overlays.size), incidentsLayer)
                }
            } else {
                screen.incidentsTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                screen.incidentsTileOverlay = null
            }
            val isNavigatingNow = screen.completedTripSummary == null && (
                screen.overlayRenderer.routeOverlayList().isNotEmpty() ||
                    (RadarAppState.activeDestination.value != null && screen.routePoints.size >= 2)
            )
            CarMapOverlayRenderer.applyActiveNavigationTrafficContrast(
                trafficTileOverlay = screen.trafficTileOverlay,
                incidentsTileOverlay = screen.incidentsTileOverlay,
                isNavigating = isNavigatingNow,
                density = ringDensity
            )
        } else if (screen.trafficTileOverlay != null || screen.incidentsTileOverlay != null) {
            screen.trafficTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            screen.incidentsTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            screen.trafficTileOverlay = null
            screen.incidentsTileOverlay = null
            screen.lastTrafficOverlayIsDark = null
        }

        if (settings.showWeatherRadarLayer) {
            val wx = screen.weatherTileOverlay ?: MapOverlaysRepository.createNexradOsmdroidOverlay(screen.carContext).also {
                screen.weatherTileOverlay = it
            }
            if (!map.overlays.contains(wx)) {
                map.overlays.add(0, wx)
            }
        } else if (screen.weatherTileOverlay != null) {
            screen.weatherTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            screen.weatherTileOverlay = null
        }

        val visibleLockoutZones = resolveHeadingFilteredMapLockoutZones()
        val lockoutSig = computeLockoutZonesSignaturePure(visibleLockoutZones)
        if (lastRenderedLockoutZoneSigLong != lockoutSig) {
            lastRenderedLockoutZoneSigLong = lockoutSig
            screen.lastRenderedLockoutZoneSig = if (visibleLockoutZones.isEmpty()) "" else "L"
            map.overlays.removeAll(screen.lockoutZonePolygons)
            screen.lockoutZonePolygons.clear()
            val ringLimit = minOf(visibleLockoutZones.size, 24)
            for (i in 0 until ringLimit) {
                val zone = visibleLockoutZones[i]
                val circle = Polygon(map).apply {
                    points = Polygon.pointsAsCircle(
                        GeoPoint(zone.lat, zone.lng),
                        zone.radiusMeters.coerceIn(60.0, 600.0)
                    )
                    CarMapOverlayRenderer.applyThinDashedGeofenceRingStyle(this, ringDensity)
                }
                screen.lockoutZonePolygons.add(circle)
            }
            if (screen.lockoutZonePolygons.isNotEmpty()) {
                map.overlays.addAll(screen.lockoutZonePolygons)
            }
        }

        val badges = buildList {
            if (settings.showHeatmapLayer) {
                screen.hotspotClusters.forEach { add(ZoneLabelBadgeOverlay.fromRadarCluster(it)) }
            }
            if (settings.showSabreHeatmapLayer) {
                activeSabreHeatZones.forEach { add(ZoneLabelBadgeOverlay.fromSabreZone(it)) }
            }
            visibleLockoutZones.take(24).forEach { add(ZoneLabelBadgeOverlay.fromLockoutZone(it)) }
        }
        screen.zoneBadgeOverlay.updateBadges(badges)
        if (badges.isEmpty()) {
            map.overlays.remove(screen.zoneBadgeOverlay)
        } else if (!map.overlays.contains(screen.zoneBadgeOverlay)) {
            map.overlays.add(screen.zoneBadgeOverlay)
        }

        screen.bringVehicleToFront(map)
        map.invalidate()
    }

    private fun resolveHeadingFilteredMapLockoutZones(): List<AutoMuteZoneEntity> {
        val uiPolicy = DriverModeSilo.uiPolicyFor(screen.driverMode)
        val loc = RadarAppState.currentLocation.value
        val activeHeadingDeg = resolveGuardedAvatarHeadingDeg(location = loc)?.toDouble()
        val activeCueId = screen.activeStandaloneLockoutCue?.zoneId
        return CarMapOverlayRenderer.filterVisibleLockoutZoneRings(
            zones = screen.enabledAutoMuteZones,
            carLat = loc?.latitude,
            carLng = loc?.longitude,
            vehicleHeadingDeg = activeHeadingDeg,
            showAmbientRings = uiPolicy.showAmbientMapLockoutRings,
            activeCueZoneId = activeCueId,
            minApproachEnvelopeMeters = 350.0
        )
    }

    internal fun renderSabreMarkers(
        forceRefresh: Boolean = false,
        enforceLayerOrder: Boolean = true
    ) {
        val map = screen.osmMapView ?: return
        if (lastSabreMapRef?.get() !== map) {
            sabreMarkerPool.clear()
            attachedSabreMarkers.clear()
            lastSabreMapRef = WeakReference(map)
        }
        if (screen.completedTripSummary != null) {
            if (screen.sabreMarkers.isNotEmpty() ||
                screen.lastRenderedAheadAlerts != null ||
                screen.lastRenderedRawAlerts != null
            ) {
                // Pass C AUD-07 / [OPUS-01]: Remove cleanly without marker.onDetach(map).
                map.overlays.removeAll(screen.sabreMarkers)
                screen.sabreMarkers.clear()
                attachedSabreMarkers.clear()
                screen.lastRenderedAheadAlerts = null
                screen.lastRenderedRawAlerts = null
                screen.lastRenderedSabreHazardScale = null
                screen.lastRenderedSabreFadeSig = null
                if (enforceLayerOrder) {
                    map.invalidate()
                }
            }
            return
        }
        val aheadInput = screen.aheadAlerts
        val rawInput = screen.rawAlerts
        if (aheadInput.isEmpty() && rawInput.isEmpty() && screen.sabreMarkers.isEmpty()) {
            screen.lastRenderedAheadAlerts = emptyList()
            screen.lastRenderedRawAlerts = emptyList()
            screen.lastRenderedSabreFadeSig = ""
            return
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = screen.smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()
        val routeProjection = syncActiveRouteProjectionCache(screen.routePoints)
        val dismissedIds = RadarAppState.dismissedSabreAlertIds.value

        val activeAhead = ArrayList<RoadAlert>(aheadInput.size)
        val activeAheadIds = HashSet<String>(aheadInput.size * 2 + 1)
        val culledAheadIds = HashSet<String>(4)
        val desiredAlerts = ArrayList<RoadAlert>(aheadInput.size + rawInput.size)
        val desiredOffCorridor = ArrayList<Boolean>(aheadInput.size + rawInput.size)
        val desiredDismissed = ArrayList<Boolean>(aheadInput.size + rawInput.size)
        val desiredAlphas = ArrayList<Float>(aheadInput.size + rawInput.size)
        val fadeSigBuilder = StringBuilder((aheadInput.size + rawInput.size) * 24)

        for (i in aheadInput.indices) {
            val alert = aheadInput[i]
            val isDismissed = alert.id in dismissedIds
            val baseAlpha = if (isDismissed) WzSabreMarkerDrawables.DISMISSED_MARKER_ALPHA else 1.0f
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = alert.lat,
                eventLng = alert.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = screen.routePoints,
                baseAlpha = baseAlpha,
                routeProjection = routeProjection,
                eventKey = alert.id
            )
            if (fadeAlpha <= 0f) {
                culledAheadIds.add(alert.id)
                continue
            }
            activeAhead.add(alert)
            activeAheadIds.add(alert.id)
            fadeSigBuilder.append(alert.id)
                .append(':')
                .append((fadeAlpha * 100f).roundToInt())
                .append(':')
                .append(if (isDismissed) 'D' else 'A')
                .append('|')
            desiredAlerts.add(alert)
            desiredOffCorridor.add(false)
            desiredDismissed.add(isDismissed)
            desiredAlphas.add(fadeAlpha)
        }

        val activeRaw = ArrayList<RoadAlert>(rawInput.size)
        for (i in rawInput.indices) {
            val alert = rawInput[i]
            if (alert.id in activeAheadIds) {
                activeRaw.add(alert)
                continue
            }
            if (alert.id in culledAheadIds) {
                continue
            }
            val isDismissed = alert.id in dismissedIds
            val baseAlpha = if (isDismissed) WzSabreMarkerDrawables.DISMISSED_MARKER_ALPHA else 0.62f
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = alert.lat,
                eventLng = alert.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = screen.routePoints,
                baseAlpha = baseAlpha,
                routeProjection = routeProjection,
                eventKey = alert.id
            )
            if (fadeAlpha <= 0f) continue
            activeRaw.add(alert)
            fadeSigBuilder.append(alert.id)
                .append(':')
                .append((fadeAlpha * 100f).roundToInt())
                .append(':')
                .append(if (isDismissed) 'D' else 'A')
                .append('|')
            desiredAlerts.add(alert)
            desiredOffCorridor.add(true)
            desiredDismissed.add(isDismissed)
            desiredAlphas.add(fadeAlpha)
        }
        val fadeSig = fadeSigBuilder.toString()

        val scaleChanged = screen.lastRenderedSabreHazardScale != hazardScale
        val fadeChanged = screen.lastRenderedSabreFadeSig != fadeSig
        val alertsChanged = forceRefresh ||
            scaleChanged ||
            fadeChanged ||
            (screen.lastRenderedAheadAlerts !== activeAhead && screen.lastRenderedAheadAlerts != activeAhead) ||
            (screen.lastRenderedRawAlerts !== activeRaw && screen.lastRenderedRawAlerts != activeRaw)
        if (!alertsChanged) return
        if (forceRefresh && !scaleChanged && !fadeChanged &&
            screen.lastRenderedAheadAlerts == activeAhead && screen.lastRenderedRawAlerts == activeRaw
        ) return
        screen.lastRenderedAheadAlerts = activeAhead
        screen.lastRenderedRawAlerts = activeRaw
        screen.lastRenderedSabreHazardScale = hazardScale
        screen.lastRenderedSabreFadeSig = fadeSig

        // Pass C AUD-10: Reuse pooled Marker instances in place when the attached set matches.
        var canUpdateInPlace = screen.sabreMarkers.size == desiredAlerts.size
        if (canUpdateInPlace) {
            for (i in 0 until desiredAlerts.size) {
                val pooled = sabreMarkerPool[desiredAlerts[i].id]
                if (pooled == null || screen.sabreMarkers[i] !== pooled || !attachedSabreMarkers.contains(pooled)) {
                    canUpdateInPlace = false
                    break
                }
            }
        }
        if (!canUpdateInPlace && screen.sabreMarkers.isNotEmpty()) {
            map.overlays.removeAll(screen.sabreMarkers)
            screen.sabreMarkers.clear()
            attachedSabreMarkers.clear()
        }

        val scaleKey = (hazardScale * 100f).roundToInt()
        for (i in 0 until desiredAlerts.size) {
            val alert = desiredAlerts[i]
            val offCorridor = desiredOffCorridor[i]
            val isDismissed = desiredDismissed[i]
            val fadeAlpha = desiredAlphas[i]
            val existing = sabreMarkerPool[alert.id]
            val m = existing ?: Marker(map).also { created ->
                created.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                created.isFlat = false
                created.rotation = ProximityRingStyle.ICON_ROTATE_DEG
                sabreMarkerPool[alert.id] = created
            }
            val pos = m.position
            if (pos == null || pos.latitude != alert.lat || pos.longitude != alert.lng) {
                m.position = GeoPoint(alert.lat, alert.lng)
            }
            m.alpha = fadeAlpha
            m.title = if (offCorridor) {
                if (isDismissed) "${alert.label} (Dismissed)" else "${alert.label} (Off Corridor)"
            } else {
                if (isDismissed) "${alert.label} (Dismissed)" else alert.label
            }
            m.snippet = if (offCorridor) {
                WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)
            } else {
                "${WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)} ahead"
            }
            val iconStyleKey = "${alert.type.ordinal}|$offCorridor|$isDismissed|$scaleKey"
            if (existing == null || m.relatedObject != iconStyleKey) {
                m.icon = WzSabreMarkerDrawables.createMarkerDrawable(
                    context = screen.carContext,
                    alertType = alert.type,
                    sizeDp = WzSabreMarkerDrawables.recommendedSizeDpFor(
                        type = alert.type,
                        offCorridor = offCorridor,
                        hazardIconScale = hazardScale
                    ),
                    dimmed = offCorridor,
                    hazardIconScale = hazardScale,
                    dismissed = isDismissed
                )
                m.relatedObject = iconStyleKey
            }
            if (!canUpdateInPlace) {
                screen.sabreMarkers.add(m)
            }
        }
        if (!canUpdateInPlace && screen.sabreMarkers.isNotEmpty()) {
            map.overlays.addAll(screen.sabreMarkers)
            attachedSabreMarkers.addAll(screen.sabreMarkers)
        }
        if (sabreMarkerPool.size > MAX_POOLED_SABRE_MARKERS) {
            val activeKeys = HashSet<String>(desiredAlerts.size * 2)
            for (i in 0 until desiredAlerts.size) {
                activeKeys.add(desiredAlerts[i].id)
            }
            sabreMarkerPool.keys.retainAll(activeKeys)
        }
        if (enforceLayerOrder) {
            screen.bringVehicleToFront(map)
            map.invalidate()
        }
    }

    internal fun renderIncidentMarkers(
        forceRefresh: Boolean = false,
        enforceLayerOrder: Boolean = true
    ) {
        val map = screen.osmMapView ?: return
        if (lastIncidentMapRef?.get() !== map) {
            incidentMarkerPool.clear()
            attachedIncidentMarkers.clear()
            lastIncidentMapRef = WeakReference(map)
        }
        if (screen.completedTripSummary != null) {
            if (screen.incidentMarkers.isNotEmpty() || screen.lastRenderedIncidents != null) {
                // Pass C AUD-07 / [OPUS-01]: Remove cleanly without marker.onDetach(map).
                map.overlays.removeAll(screen.incidentMarkers)
                screen.incidentMarkers.clear()
                attachedIncidentMarkers.clear()
                screen.lastRenderedIncidents = null
                screen.lastRenderedIncidentHazardScale = null
                screen.lastRenderedIncidentFadeSig = null
                if (enforceLayerOrder) {
                    map.invalidate()
                }
            }
            return
        }
        val incidentsInput = screen.trafficIncidents
        if (incidentsInput.isEmpty() && screen.incidentMarkers.isEmpty()) {
            screen.lastRenderedIncidents = emptyList()
            screen.lastRenderedIncidentFadeSig = ""
            return
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = screen.smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()
        val routeProjection = syncActiveRouteProjectionCache(screen.routePoints)
        val dismissedIds = RadarAppState.dismissedSabreAlertIds.value
        val visibleIncidents = ArrayList<com.example.state.TrafficIncident>(incidentsInput.size)
        val desiredIncidents = ArrayList<com.example.state.TrafficIncident>(12)
        val desiredDismissed = ArrayList<Boolean>(12)
        val desiredAlphas = ArrayList<Float>(12)
        val fadeSigBuilder = StringBuilder(12 * 24)
        for (i in incidentsInput.indices) {
            val incident = incidentsInput[i]
            val isDismissed = incident.id in dismissedIds
            val baseAlpha = if (isDismissed) WzSabreMarkerDrawables.DISMISSED_MARKER_ALPHA else 1.0f
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = incident.lat,
                eventLng = incident.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = screen.routePoints,
                baseAlpha = baseAlpha,
                routeProjection = routeProjection,
                eventKey = incident.id
            )
            if (fadeAlpha <= 0f) continue
            visibleIncidents.add(incident)
            if (desiredIncidents.size < 12) {
                fadeSigBuilder.append(incident.id)
                    .append(':')
                    .append((fadeAlpha * 100f).roundToInt())
                    .append(':')
                    .append(if (isDismissed) 'D' else 'A')
                    .append('|')
                desiredIncidents.add(incident)
                desiredDismissed.add(isDismissed)
                desiredAlphas.add(fadeAlpha)
            }
        }
        val fadeSig = fadeSigBuilder.toString()
        val scaleChanged = screen.lastRenderedIncidentHazardScale != hazardScale
        val fadeChanged = screen.lastRenderedIncidentFadeSig != fadeSig
        if (!forceRefresh && !scaleChanged && !fadeChanged &&
            (screen.lastRenderedIncidents === visibleIncidents || screen.lastRenderedIncidents == visibleIncidents)
        ) return
        if (forceRefresh && !scaleChanged && !fadeChanged && screen.lastRenderedIncidents == visibleIncidents) return
        screen.lastRenderedIncidents = visibleIncidents
        screen.lastRenderedIncidentHazardScale = hazardScale
        screen.lastRenderedIncidentFadeSig = fadeSig

        // Pass C AUD-10: Reuse pooled Marker instances in place when the attached set matches.
        var canUpdateInPlace = screen.incidentMarkers.size == desiredIncidents.size
        if (canUpdateInPlace) {
            for (i in 0 until desiredIncidents.size) {
                val pooled = incidentMarkerPool[desiredIncidents[i].id]
                if (pooled == null || screen.incidentMarkers[i] !== pooled || !attachedIncidentMarkers.contains(pooled)) {
                    canUpdateInPlace = false
                    break
                }
            }
        }
        if (!canUpdateInPlace && screen.incidentMarkers.isNotEmpty()) {
            map.overlays.removeAll(screen.incidentMarkers)
            screen.incidentMarkers.clear()
            attachedIncidentMarkers.clear()
        }

        val scaledHazardSizeDp = WzSabreMarkerDrawables.recommendedInlineHazardSizeDp(
            hazardIconScale = hazardScale,
            offCorridor = false
        )
        val scaleKey = (hazardScale * 100f).roundToInt()
        val sizeKey = (scaledHazardSizeDp * 10f).roundToInt()
        for (i in 0 until desiredIncidents.size) {
            val incident = desiredIncidents[i]
            val isDismissed = desiredDismissed[i]
            val fadeAlpha = desiredAlphas[i]
            val existing = incidentMarkerPool[incident.id]
            val m = existing ?: Marker(map).also { created ->
                created.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                created.isFlat = false
                created.rotation = ProximityRingStyle.ICON_ROTATE_DEG
                incidentMarkerPool[incident.id] = created
            }
            val pos = m.position
            if (pos == null || pos.latitude != incident.lat || pos.longitude != incident.lng) {
                m.position = GeoPoint(incident.lat, incident.lng)
            }
            m.alpha = fadeAlpha
            m.title = if (isDismissed) "${incident.category.label} (Dismissed)" else incident.category.label
            m.snippet = incident.formattedSummary()
            val iconStyleKey = "$sizeKey|$isDismissed|$scaleKey"
            if (existing == null || m.relatedObject != iconStyleKey) {
                m.icon = WzSabreMarkerDrawables.createHazardBadgeDrawable(
                    context = screen.carContext,
                    sizeDp = scaledHazardSizeDp,
                    dimmed = false,
                    hazardIconScale = hazardScale,
                    dismissed = isDismissed
                )
                m.relatedObject = iconStyleKey
            }
            if (!canUpdateInPlace) {
                screen.incidentMarkers.add(m)
            }
        }
        if (!canUpdateInPlace && screen.incidentMarkers.isNotEmpty()) {
            map.overlays.addAll(screen.incidentMarkers)
            attachedIncidentMarkers.addAll(screen.incidentMarkers)
        }
        if (incidentMarkerPool.size > MAX_POOLED_INCIDENT_MARKERS) {
            val activeKeys = HashSet<String>(desiredIncidents.size * 2)
            for (i in 0 until desiredIncidents.size) {
                activeKeys.add(desiredIncidents[i].id)
            }
            incidentMarkerPool.keys.retainAll(activeKeys)
        }
        if (enforceLayerOrder) {
            screen.bringVehicleToFront(map)
            map.invalidate()
        }
    }

    internal fun renderPoiMarkers() {
        val map = screen.osmMapView ?: return
        if (screen.completedTripSummary != null) {
            if (screen.poiMarkers.isNotEmpty() ||
                screen.lastRenderedRoutePois != null ||
                screen.lastRenderedPitStopId != null
            ) {
                map.overlays.removeAll(screen.poiMarkers)
                screen.poiMarkers.clear()
                screen.lastRenderedRoutePois = null
                screen.lastRenderedPitStopId = null
                map.invalidate()
            }
            return
        }
        val pitStopId = screen.activePitStop?.id
        val changed = (screen.lastRenderedRoutePois !== screen.routePois && screen.lastRenderedRoutePois != screen.routePois) ||
            screen.lastRenderedPitStopId != pitStopId
        if (!changed) return
        screen.lastRenderedRoutePois = screen.routePois
        screen.lastRenderedPitStopId = pitStopId

        map.overlays.removeAll(screen.poiMarkers)
        screen.poiMarkers.clear()

        val displayList = buildList {
            screen.activePitStop?.let { add(it) }
            screen.routePois.forEach { poi ->
                if (poi.id != pitStopId) add(poi)
            }
        }.take(24)

        displayList.forEach { poi ->
            val isPitStop = poi.id == pitStopId
            val m = Marker(map).apply {
                position = GeoPoint(poi.lat, poi.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = if (isPitStop) "★ Stop: ${poi.name}" else poi.name
                snippet = "${poi.category.shortLabel} • ${poi.formattedDetourLabel()}"
                icon = PoiMarkerDrawable.create(
                    context = screen.carContext,
                    category = poi.category,
                    sizeDp = if (isPitStop) 34f else 26f,
                    isActivePitStop = isPitStop
                )
            }
            screen.poiMarkers.add(m)
        }
        if (screen.poiMarkers.isNotEmpty()) {
            map.overlays.addAll(screen.poiMarkers)
        }
        screen.bringVehicleToFront(map)
        map.invalidate()
    }

    private fun createCircleDrawable(fillArgb: Int, strokeArgb: Int, sizePx: Int): Drawable {
        val safeSizePx = normalizeCircleDrawableSizePx(sizePx)
        val cacheKey = "$fillArgb|$strokeArgb|$safeSizePx"
        return circleDrawableCache.getOrPut(cacheKey) {
            val bmp = Bitmap.createBitmap(safeSizePx, safeSizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val r = safeSizePx * 0.42f
            val c = safeSizePx * 0.5f
            canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fillArgb
                style = Paint.Style.FILL
            })
            canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = strokeArgb
                style = Paint.Style.STROKE
                strokeWidth = safeSizePx * 0.14f
            })
            BitmapDrawable(screen.carContext.resources, bmp)
        }
    }
}
