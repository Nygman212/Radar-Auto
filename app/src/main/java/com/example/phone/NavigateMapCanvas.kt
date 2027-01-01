package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.AutoViewportMetrics
import com.example.auto.CameraFocalOffsetInterpolator
import com.example.auto.CameraFocalOffsetPx
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.HeadingSmoother
import com.example.auto.MapThemeResolver
import com.example.overlays.BanditAvatarRenderState
import com.example.overlays.ProximityRingStyle
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.MachEHeadlightController
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.WzSabreMarkerDrawables
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.sabre.AheadFilter
import com.example.sabre.RouteProjectionCache
import com.example.service.MapsConfig
import com.example.service.RoadControlLearningEngine
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TomTomRoadSnapper
import com.example.service.TrafficCameraRepository
import com.example.service.VoiceAlertPolicy
import com.example.service.WzSabreBannerManager
import java.util.WeakHashMap
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AmbientWeatherSnapshot
import com.example.state.CarVerticalAnchorPreviewState
import com.example.state.DeadReckoningState
import com.example.state.DetectorGpsPoi
import com.example.state.LatLngPoint
import com.example.state.MapStyleMode
import com.example.state.MapViewTheme
import com.example.state.MysteryAnimationFrame
import com.example.state.OpenRoutePlan
import com.example.state.ParkedVehiclePin
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RoadAlert
import com.example.state.RoadControlSource
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.TelemetryRenderDataHub
import com.example.state.ThreatRouteSegment
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.TextSecondary
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Returns true when the phone MapView should pause tile downloads and invalidations
 * because an Android Auto head-unit session is actively driving the map while the phone
 * Map screen is backgrounded or not the active tab.
 */
internal fun shouldPausePhoneMap(
    carSessionActive: Boolean,
    isMapScreenActive: Boolean
): Boolean = carSessionActive && !isMapScreenActive

internal const val PHONE_MAP_AA_INTERACTION_GRACE_MS: Long = 60_000L
internal const val PHONE_MAP_AA_WAKE_PILL_TEST_TAG: String = "phone_map_aa_paused_wake_pill"
internal const val PHONE_MAP_AA_WAKE_PILL_LABEL: String = "Android Auto Active • Tap to wake map (60s)"

/**
 * Unified active gate for phone OSMDroid MapViews (Navigate & Heatmap).
 * Auto-pauses the phone MapView during active Android Auto projection unless explicitly allowed
 * or within [interactionGraceMs] (`60s`) of a user wake/interaction tap.
 */
internal fun shouldKeepPhoneMapActive(
    isLifecycleResumed: Boolean,
    isMapTabActive: Boolean,
    carSessionActive: Boolean = false,
    allowPhoneMapDuringCarSession: Boolean = false,
    lastPhoneMapInteractionAtMs: Long = 0L,
    nowMs: Long = 0L,
    interactionGraceMs: Long = 60_000L
): Boolean =
    isLifecycleResumed &&
        isMapTabActive &&
        (!carSessionActive ||
            allowPhoneMapDuringCarSession ||
            (lastPhoneMapInteractionAtMs > 0L &&
                nowMs >= lastPhoneMapInteractionAtMs &&
                (nowMs - lastPhoneMapInteractionAtMs) <= interactionGraceMs))

/**
 * View-local phone NavigateMapCanvas filter that keeps the idle/arrived map clean and strips
 * expired, historical/heatmap, under-car, and passed-behind markers locally without altering
 * shared SABRE or Android Auto pipelines.
 */
internal object PhoneNavigateMapAlertFilter {
    const val MAX_ALERT_AGE_SECONDS: Long = 30L * 60L // 30 minutes
    const val UNDER_CAR_CLEARANCE_METERS: Double = 35.0
    const val FRESHNESS_TICK_INTERVAL_MS: Long = 30_000L
    private const val EPOCH_MILLIS_THRESHOLD: Long = 10_000_000_000L

    private val HISTORICAL_OR_HEATMAP_SOURCE_TOKENS = listOf(
        "HEATMAP",
        "HISTORICAL",
        "HISTORY",
        "ARCHIVE",
        "HEAT_ZONE",
        "HEATZONE",
        "CLUSTER",
        "TRAP_ZONE"
    )

    private val HISTORICAL_OR_HEATMAP_ID_PREFIXES = listOf(
        "HEATMAP_",
        "HIST_",
        "HISTORICAL_",
        "ZONE_"
    )

    private const val FEET_TO_METERS: Double = 0.3048
    private const val PASSED_BEARING_DELTA_DEG: Double = 100.0
    private const val ROUTE_CORRIDOR_LATERAL_MAX_METERS: Double = 90.0

    fun isHistoricalOrHeatmapAlert(alert: RoadAlert): Boolean {
        val source = alert.source
        for (i in 0 until HISTORICAL_OR_HEATMAP_SOURCE_TOKENS.size) {
            if (source.contains(HISTORICAL_OR_HEATMAP_SOURCE_TOKENS[i], ignoreCase = true)) {
                return true
            }
        }
        val id = alert.id
        var idStartIdx = 0
        while (idStartIdx < id.length && id[idStartIdx].isWhitespace()) {
            idStartIdx++
        }
        for (i in 0 until HISTORICAL_OR_HEATMAP_ID_PREFIXES.size) {
            if (id.startsWith(
                    prefix = HISTORICAL_OR_HEATMAP_ID_PREFIXES[i],
                    startIndex = idStartIdx,
                    ignoreCase = true
                )
            ) {
                return true
            }
        }
        val subtype = alert.rawSubtype
        return subtype.contains("HEATMAP", ignoreCase = true) ||
            subtype.contains("HISTORICAL", ignoreCase = true)
    }

    fun isExpiredOrStale(alert: RoadAlert, nowEpochMs: Long): Boolean {
        val rawTs = alert.timestampSec
        if (rawTs <= 0L) return true
        val normalizedTsSec = if (rawTs > EPOCH_MILLIS_THRESHOLD) rawTs / 1_000L else rawTs
        val nowSec = nowEpochMs / 1_000L
        val ageSec = nowSec - normalizedTsSec
        return ageSec > MAX_ALERT_AGE_SECONDS
    }

    fun isUnderCar(lat: Double, lng: Double, carPoint: LatLngPoint?): Boolean {
        if (carPoint == null || !lat.isFinite() || !lng.isFinite()) return false
        return AheadFilter.haversineMeters(carPoint, LatLngPoint(lat, lng)) <= UNDER_CAR_CLEARANCE_METERS
    }

    fun filterActiveRouteAlerts(
        isRouteInProgress: Boolean,
        alerts: List<RoadAlert>,
        carPoint: LatLngPoint?,
        carHeadingDeg: Double?,
        routePoints: List<LatLngPoint>,
        nowEpochMs: Long,
        routeProjection: RouteProjectionCache? = null
    ): List<RoadAlert> {
        if (!isRouteInProgress || alerts.isEmpty()) return emptyList()
        val effectiveProjection = routeProjection
            ?: if (routePoints.size >= 2) RouteProjectionCache(routePoints) else null
        val hasValidCarPoint = carPoint != null && carPoint.lat.isFinite() && carPoint.lng.isFinite()
        val validHeadingDeg = carHeadingDeg?.takeIf { it.isFinite() }
        val cullFeet = WzSabreMarkerDrawables.PASSED_CULL_FEET.coerceAtLeast(0.0)
        val thresholdMeters = cullFeet * FEET_TO_METERS
        val hasRouteCorridor = routePoints.size >= 2 ||
            (effectiveProjection != null && effectiveProjection.route.size >= 2)
        val carRouteProgressMeters: Double? = if (hasValidCarPoint &&
            effectiveProjection != null &&
            effectiveProjection.route.size >= 2
        ) {
            effectiveProjection.projectCarWindowed(carPoint!!)?.first
        } else {
            null
        }

        val result = ArrayList<RoadAlert>(alerts.size)
        for (i in 0 until alerts.size) {
            val alert = alerts[i]
            if (!alert.lat.isFinite() || !alert.lng.isFinite()) continue
            if (alert.lat == 0.0 && alert.lng == 0.0) continue
            if (isExpiredOrStale(alert, nowEpochMs)) continue
            if (isHistoricalOrHeatmapAlert(alert)) continue

            if (hasValidCarPoint) {
                val carPt = carPoint!!
                val alertPt = LatLngPoint(alert.lat, alert.lng)
                val distMeters = AheadFilter.haversineMeters(carPt, alertPt)
                if (distMeters <= UNDER_CAR_CLEARANCE_METERS) continue

                var computedBearingDeltaDeg = Double.NaN
                // C4-OPT-07: Check O(1) heading-cone passed-beyond-150ft BEFORE signedRouteAheadMeters.
                if (validHeadingDeg != null && distMeters > thresholdMeters) {
                    val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
                        carPt.lat,
                        carPt.lng,
                        alert.lat,
                        alert.lng
                    )
                    computedBearingDeltaDeg = VoiceAlertPolicy.angularDeltaDegrees(
                        validHeadingDeg,
                        bearingToEvent
                    )
                    if (computedBearingDeltaDeg > PASSED_BEARING_DELTA_DEG) {
                        continue
                    }
                }

                var onRouteCorridor = false
                if (hasRouteCorridor) {
                    val signed: Pair<Double, Double>? = if (
                        effectiveProjection != null &&
                        effectiveProjection.route.size >= 2
                    ) {
                        if (carRouteProgressMeters == null) {
                            null
                        } else {
                            val targetProj = if (alert.id.isNotBlank()) {
                                effectiveProjection.projectEventCached(alert.id, alertPt)
                            } else {
                                effectiveProjection.projectUncached(alertPt)
                            }
                            targetProj?.let { (targetProgress, targetLateral) ->
                                (targetProgress - carRouteProgressMeters) to targetLateral
                            }
                        }
                    } else {
                        AheadFilter.signedRouteAheadMeters(
                            carPt = carPt,
                            targetPt = alertPt,
                            route = routePoints,
                            routeProjection = null,
                            targetKey = alert.id
                        )
                    }
                    if (signed != null) {
                        val (aheadMeters, eventLateralMeters) = signed
                        if (eventLateralMeters <= ROUTE_CORRIDOR_LATERAL_MAX_METERS) {
                            onRouteCorridor = true
                            if (aheadMeters < -thresholdMeters ||
                                (aheadMeters < 0.0 && (-aheadMeters / FEET_TO_METERS) > cullFeet)
                            ) {
                                continue
                            }
                        }
                    }
                }

                if (!onRouteCorridor &&
                    validHeadingDeg != null &&
                    (distMeters / FEET_TO_METERS) > cullFeet
                ) {
                    val deltaDeg = if (computedBearingDeltaDeg.isFinite()) {
                        computedBearingDeltaDeg
                    } else {
                        val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
                            carPt.lat,
                            carPt.lng,
                            alert.lat,
                            alert.lng
                        )
                        VoiceAlertPolicy.angularDeltaDegrees(validHeadingDeg, bearingToEvent)
                    }
                    if (deltaDeg > PASSED_BEARING_DELTA_DEG) {
                        continue
                    }
                }
            }
            result.add(alert)
        }
        return result
    }
}

/**
 * Single-pass pure-JVM Phone Map visibility & fade-alpha resolver achieving exact parity with
 * [WzSabreMarkerDrawables.isEventCulledAfterPassing] + [WzSabreMarkerDrawables.computePassedEventOpacity]:
 * - Honors `mrcdVerified == true` immunity (returns [baseAlpha] coerced to `0f..1f`, i.e. `1f`).
 * - Performs at most ONE [RouteProjectionCache.projectEventCached] lookup per event.
 * - Culls (`null`) on-corridor events `> 150 ft` behind along the route (including hairpins).
 * - Applies smooth `50 ft -> 150 ft` route-behind / heading-behind fade alpha and `> 150 ft` +
 *   `deltaDeg > 100` straight-line bearing cull, returning `null` once opacity drops `<= minVisibleAlpha`.
 */
internal fun resolvePhoneEventAlphaIfVisible(
    eventLat: Double,
    eventLng: Double,
    carPoint: LatLngPoint?,
    carHeadingDeg: Double?,
    routePoints: List<LatLngPoint> = emptyList(),
    routeProjection: RouteProjectionCache? = null,
    eventKey: String? = null,
    mrcdVerified: Boolean = false,
    baseAlpha: Float = 1.0f,
    minVisibleAlpha: Float = 0.01f,
    precomputedCarRouteProgressMeters: Double? = null,
    precomputedDistanceToCarMeters: Double? = null
): Float? {
    if (!eventLat.isFinite() || !eventLng.isFinite()) return null
    val clampedBase = baseAlpha.coerceIn(0f, 1f)
    if (mrcdVerified) {
        return if (clampedBase > minVisibleAlpha) clampedBase else null
    }
    if (clampedBase <= minVisibleAlpha) return null
    if (carPoint == null || !carPoint.lat.isFinite() || !carPoint.lng.isFinite()) {
        return clampedBase
    }

    val fadeStartFeet = WzSabreMarkerDrawables.PASSED_FADE_START_FEET
    val cullFeet = WzSabreMarkerDrawables.PASSED_CULL_FEET.coerceAtLeast(0.0)
    val feetToMeters = 0.3048
    val thresholdMeters = cullFeet * feetToMeters
    val passedBearingDeltaDeg = 100.0
    val corridorLateralMaxMeters = 90.0
    val eventPt = LatLngPoint(eventLat, eventLng)

    val signed: Pair<Double, Double>? = when {
        routeProjection != null && routeProjection.route.size >= 2 -> {
            val carProgress = precomputedCarRouteProgressMeters
                ?: routeProjection.projectCarWindowed(carPoint)?.first
            if (carProgress == null) {
                null
            } else {
                val targetProj = if (!eventKey.isNullOrBlank()) {
                    routeProjection.projectEventCached(eventKey, eventPt)
                } else {
                    routeProjection.projectUncached(eventPt)
                }
                targetProj?.let { (targetProgress, targetLateral) ->
                    (targetProgress - carProgress) to targetLateral
                }
            }
        }
        routePoints.size >= 2 -> AheadFilter.signedRouteAheadMeters(
            carPt = carPoint,
            targetPt = eventPt,
            route = routePoints,
            routeProjection = null,
            targetKey = eventKey
        )
        else -> null
    }

    var onRouteCorridor = false
    var behindFeet = 0.0
    if (signed != null) {
        val (aheadMeters, eventLateralMeters) = signed
        if (eventLateralMeters <= corridorLateralMaxMeters) {
            onRouteCorridor = true
            if (aheadMeters < -thresholdMeters ||
                (aheadMeters < 0.0 && (-aheadMeters / feetToMeters) > cullFeet)
            ) {
                return null
            }
            if (aheadMeters < 0.0) {
                behindFeet = -aheadMeters / feetToMeters
            }
        }
    }

    if (carHeadingDeg != null && carHeadingDeg.isFinite()) {
        val distMeters = precomputedDistanceToCarMeters
            ?: AheadFilter.haversineMeters(carPoint, eventPt)
        if (onRouteCorridor) {
            if (distMeters > thresholdMeters) {
                val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
                    carPoint.lat,
                    carPoint.lng,
                    eventLat,
                    eventLng
                )
                val deltaDeg = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToEvent)
                if (deltaDeg > passedBearingDeltaDeg) {
                    return null
                }
            }
        } else if (distMeters > 0.0) {
            val distFeet = distMeters / feetToMeters
            if (distFeet > fadeStartFeet || distMeters > thresholdMeters) {
                val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
                    carPoint.lat,
                    carPoint.lng,
                    eventLat,
                    eventLng
                )
                val deltaDeg = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToEvent)
                if (deltaDeg > passedBearingDeltaDeg) {
                    if (distMeters > thresholdMeters || distFeet > cullFeet) {
                        return null
                    }
                    behindFeet = distFeet
                }
            }
        }
    }

    if (behindFeet > cullFeet) return null
    val alpha = if (behindFeet <= fadeStartFeet) {
        clampedBase
    } else {
        val progress = ((behindFeet - fadeStartFeet) / (cullFeet - fadeStartFeet))
            .toFloat()
            .coerceIn(0f, 1f)
        (clampedBase * (1f - progress)).coerceIn(0f, 1f)
    }
    return if (alpha > minVisibleAlpha) alpha else null
}

internal fun resolveEffectivePhonePromotedRlcCameras(
    trafficCameras: List<TrafficCamera>,
    promotedRlcCameras: List<TrafficCamera>
): List<TrafficCamera> {
    var inlinePromoted: ArrayList<TrafficCamera>? = null
    for (i in 0 until trafficCameras.size) {
        val cam = trafficCameras[i]
        if (cam.id.startsWith("idea01_rlc_") &&
            promotedRlcCameras.none { p -> p.id == cam.id }
        ) {
            if (inlinePromoted == null) {
                inlinePromoted = ArrayList(2)
            }
            inlinePromoted.add(cam)
        }
    }
    val extra = inlinePromoted ?: return promotedRlcCameras
    return if (promotedRlcCameras.isEmpty()) extra else promotedRlcCameras + extra
}

/**
 * Order-exact, 1-second TTL-bucketed (`nowMs / 1_000L`) camera merge memoizer for Phone Map:
 * - [resolveMergedBase] memoizes `mergedCachedAndLiveCameras(..., liveSabreAlerts = emptyList())`
 *   keyed on `(trafficCamerasRef, detectorGpsPoisRef, effectivePromotedRef, nowMs / 1_000L)`.
 * - [resolveMergedWithLive] memoizes the full `mergedCachedAndLiveCameras` pipeline (`35m -> 40m -> 45m`
 *   merge order, never merging live SABRE cameras onto a pre-merged base) keyed on
 *   `(trafficCamerasRef, detectorGpsPoisRef, effectivePromotedRef, liveClassifiedCameras, nowMs / 1_000L)`.
 */
internal class PhoneCameraMergeMemo {
    private var baseTrafficCamerasRef: List<TrafficCamera>? = null
    private var baseDetectorPoisRef: List<DetectorGpsPoi>? = null
    private var baseEffectivePromotedRef: List<TrafficCamera>? = null
    private var baseNowSecBucket: Long = Long.MIN_VALUE
    private var cachedBaseResult: List<TrafficCamera> = emptyList()

    private var liveTrafficCamerasRef: List<TrafficCamera>? = null
    private var liveDetectorPoisRef: List<DetectorGpsPoi>? = null
    private var liveEffectivePromotedRef: List<TrafficCamera>? = null
    private var liveClassifiedCamerasKey: List<TrafficCamera> = emptyList()
    private var liveNowSecBucket: Long = Long.MIN_VALUE
    private var cachedLiveResult: List<TrafficCamera>? = null

    var baseMergeComputeCount: Int = 0
        private set
    var liveMergeComputeCount: Int = 0
        private set

    fun resolveMergedBase(
        trafficCameras: List<TrafficCamera>,
        detectorGpsPois: List<DetectorGpsPoi>,
        effectivePromoted: List<TrafficCamera>,
        nowMs: Long
    ): List<TrafficCamera> {
        val nowSecBucket = nowMs / 1_000L
        if (baseTrafficCamerasRef === trafficCameras &&
            baseDetectorPoisRef === detectorGpsPois &&
            baseEffectivePromotedRef === effectivePromoted &&
            baseNowSecBucket == nowSecBucket
        ) {
            return cachedBaseResult
        }
        val merged = if (trafficCameras.isEmpty() &&
            detectorGpsPois.isEmpty() &&
            effectivePromoted.isEmpty()
        ) {
            emptyList()
        } else {
            baseMergeComputeCount++
            TrafficCameraRepository.mergedCachedAndLiveCameras(
                cachedCameras = trafficCameras,
                liveSabreAlerts = emptyList(),
                nowMs = nowMs,
                detectorGpsPois = detectorGpsPois,
                promotedRlcCameras = effectivePromoted
            )
        }
        baseTrafficCamerasRef = trafficCameras
        baseDetectorPoisRef = detectorGpsPois
        baseEffectivePromotedRef = effectivePromoted
        baseNowSecBucket = nowSecBucket
        cachedBaseResult = merged
        return merged
    }

    fun resolveMergedWithLive(
        trafficCameras: List<TrafficCamera>,
        detectorGpsPois: List<DetectorGpsPoi>,
        effectivePromoted: List<TrafficCamera>,
        liveSabreAlerts: List<RoadAlert>,
        nowMs: Long
    ): List<TrafficCamera> {
        val nowSecBucket = nowMs / 1_000L
        val bucketEpochMs = nowSecBucket * 1_000L
        var classifiedCameras: ArrayList<TrafficCamera>? = null
        var liveCameraAlerts: ArrayList<RoadAlert>? = null
        for (i in 0 until liveSabreAlerts.size) {
            val alert = liveSabreAlerts[i]
            val cam = TrafficCameraRepository.classifySabreCamera(alert, bucketEpochMs) ?: continue
            if (classifiedCameras == null) {
                classifiedCameras = ArrayList(2)
                liveCameraAlerts = ArrayList(2)
            }
            classifiedCameras.add(cam)
            liveCameraAlerts!!.add(alert)
        }
        val liveKey: List<TrafficCamera> = classifiedCameras ?: emptyList()
        if (liveKey.isEmpty()) {
            return resolveMergedBase(
                trafficCameras = trafficCameras,
                detectorGpsPois = detectorGpsPois,
                effectivePromoted = effectivePromoted,
                nowMs = nowMs
            )
        }
        val existingLive = cachedLiveResult
        if (existingLive != null &&
            liveTrafficCamerasRef === trafficCameras &&
            liveDetectorPoisRef === detectorGpsPois &&
            liveEffectivePromotedRef === effectivePromoted &&
            liveNowSecBucket == nowSecBucket &&
            liveClassifiedCamerasKey == liveKey
        ) {
            return existingLive
        }
        liveMergeComputeCount++
        val merged = TrafficCameraRepository.mergedCachedAndLiveCameras(
            cachedCameras = trafficCameras,
            liveSabreAlerts = liveCameraAlerts!!,
            nowMs = nowMs,
            detectorGpsPois = detectorGpsPois,
            promotedRlcCameras = effectivePromoted
        )
        liveTrafficCamerasRef = trafficCameras
        liveDetectorPoisRef = detectorGpsPois
        liveEffectivePromotedRef = effectivePromoted
        liveClassifiedCamerasKey = liveKey
        liveNowSecBucket = nowSecBucket
        cachedLiveResult = merged
        return merged
    }

    fun clear() {
        baseTrafficCamerasRef = null
        baseDetectorPoisRef = null
        baseEffectivePromotedRef = null
        baseNowSecBucket = Long.MIN_VALUE
        cachedBaseResult = emptyList()
        liveTrafficCamerasRef = null
        liveDetectorPoisRef = null
        liveEffectivePromotedRef = null
        liveClassifiedCamerasKey = emptyList()
        liveNowSecBucket = Long.MIN_VALUE
        cachedLiveResult = null
    }
}

/**
 * Pure-JVM Phone Map parity helper (Phase 11.20.4f-2 + Build 113 `IDEA-01` MRCD RLC parity):
 * Resolves the active visible [TrafficCameraType.RED_LIGHT_CAMERA] / [TrafficCameraType.COMBINED]
 * cameras on the Phone Map (merging cached OSM/DB cameras, live filtered WzSabre camera alerts,
 * active detector GPS camera POIs, and MRCD-promoted RLC cameras, then culling already-passed
 * cameras) when [redLightCamEnabled] is `true`. Returns `emptyList()` when [redLightCamEnabled]
 * is `false`.
 */
internal fun resolvePhoneActiveRlcCamerasForRoadControlFilter(
    trafficCameras: List<TrafficCamera>,
    detectorGpsPois: List<DetectorGpsPoi> = emptyList(),
    filteredSabreAlerts: List<RoadAlert> = emptyList(),
    redLightCamEnabled: Boolean,
    carPoint: LatLngPoint? = null,
    carHeadingDeg: Double? = null,
    routePoints: List<LatLngPoint> = emptyList(),
    promotedRlcCameras: List<TrafficCamera> = emptyList(),
    routeProjection: RouteProjectionCache? = null,
    preMergedCameras: List<TrafficCamera>? = null
): List<TrafficCamera> {
    if (!redLightCamEnabled) return emptyList()
    val merged = preMergedCameras ?: run {
        val effectivePromoted = resolveEffectivePhonePromotedRlcCameras(
            trafficCameras = trafficCameras,
            promotedRlcCameras = promotedRlcCameras
        )
        if (trafficCameras.isEmpty() &&
            detectorGpsPois.isEmpty() &&
            filteredSabreAlerts.isEmpty() &&
            effectivePromoted.isEmpty()
        ) {
            return emptyList()
        }
        TrafficCameraRepository.mergedCachedAndLiveCameras(
            cachedCameras = trafficCameras,
            liveSabreAlerts = filteredSabreAlerts,
            detectorGpsPois = detectorGpsPois,
            promotedRlcCameras = effectivePromoted
        )
    }
    if (merged.isEmpty()) return emptyList()
    val effectiveProjection = routeProjection
        ?: if (routePoints.size >= 2) RouteProjectionCache(routePoints) else null
    val carRouteProgressMeters = if (carPoint != null &&
        effectiveProjection != null &&
        effectiveProjection.route.size >= 2
    ) {
        effectiveProjection.projectCarWindowed(carPoint)?.first
    } else {
        null
    }
    val activeRlc = ArrayList<TrafficCamera>(merged.size)
    for (i in 0 until merged.size) {
        val cam = merged[i]
        if (cam.type != TrafficCameraType.RED_LIGHT_CAMERA &&
            cam.type != TrafficCameraType.COMBINED
        ) {
            continue
        }
        val alpha = resolvePhoneEventAlphaIfVisible(
            eventLat = cam.lat,
            eventLng = cam.lng,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            routePoints = routePoints,
            routeProjection = effectiveProjection,
            eventKey = cam.id,
            mrcdVerified = false,
            baseAlpha = 1.0f,
            minVisibleAlpha = 0.01f,
            precomputedCarRouteProgressMeters = carRouteProgressMeters
        )
        if (alpha == null) continue
        activeRlc.add(cam)
    }
    return activeRlc
}

internal const val MAX_ROAD_CONTROL_MARKER_POOL_SIZE = 32
internal const val MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE = 32
internal const val MAX_PHONE_CAMERA_MARKER_POOL_SIZE = 32
internal const val MAX_PHONE_CAMERA_DRAWABLE_CACHE_SIZE = 32
internal const val PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS: Double =
    TrafficCameraRepository.PROMOTED_RLC_MERGE_RADIUS_METERS // 45.0 m
internal const val MAX_SABRE_MARKER_POOL_SIZE = 64
internal const val MAX_SABRE_DRAWABLE_CACHE_SIZE = 64
internal const val PHONE_ROAD_CONTROL_BASE_DP = 28f

/**
 * Pure-JVM helper returning `true` when an unverified [TrafficCamera] (`mrcdVerified == false`)
 * is already represented by a co-located active live WzSabre camera marker within
 * [dedupRadiusMeters] (`45.0 m`). Never suppresses `mrcdVerified == true` cameras so a verified
 * RLC + MRCD-ring badge is always displayed at its intersection.
 */
internal fun isPhoneCameraDuplicatedByLiveSabreMarker(
    cam: TrafficCamera,
    filteredSabreAlerts: List<RoadAlert>,
    carPoint: LatLngPoint? = null,
    carHeadingDeg: Double? = null,
    routePoints: List<LatLngPoint> = emptyList(),
    dedupRadiusMeters: Double = PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS,
    routeProjection: RouteProjectionCache? = null,
    precomputedCarRouteProgressMeters: Double? = null
): Boolean {
    if (cam.mrcdVerified) return false
    if (filteredSabreAlerts.isEmpty()) return false
    if (!cam.lat.isFinite() || !cam.lng.isFinite()) return false
    val safeRadius = if (dedupRadiusMeters.isFinite() && dedupRadiusMeters > 0.0) {
        dedupRadiusMeters
    } else {
        PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS
    }
    // C4-OPT-07: Fast latitude pre-reject (~0.0004 deg at 45 m, guaranteed >= safeRadius / 111_000 m)
    // before Haversine, string classification, or route projection.
    val latPreRejectDeg = if (safeRadius <= PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS) {
        0.00041
    } else {
        safeRadius / 111_000.0
    }
    var effectiveProjection: RouteProjectionCache? = routeProjection
    var projectionInitialized = routeProjection != null
    var carRouteProgress: Double? = precomputedCarRouteProgressMeters
    var carProgressComputed = precomputedCarRouteProgressMeters != null
    val camPt = LatLngPoint(cam.lat, cam.lng)

    for (i in 0 until filteredSabreAlerts.size) {
        val alert = filteredSabreAlerts[i]
        if (!alert.lat.isFinite() || !alert.lng.isFinite()) continue
        if (abs(cam.lat - alert.lat) > latPreRejectDeg) continue
        val isSabreCam = alert.type == SabreAlertType.CAMERA ||
            TrafficCameraRepository.classifySabreCamera(alert) != null ||
            alert.rawSubtype.contains("CAMERA", ignoreCase = true) ||
            alert.label.contains("Camera", ignoreCase = true)
        if (!isSabreCam) continue
        val dist = AheadFilter.haversineMeters(camPt, LatLngPoint(alert.lat, alert.lng))
        if (!dist.isFinite() || dist > safeRadius) continue

        if (!projectionInitialized) {
            effectiveProjection = if (routePoints.size >= 2) RouteProjectionCache(routePoints) else null
            projectionInitialized = true
        }
        if (!carProgressComputed) {
            carRouteProgress = if (carPoint != null &&
                effectiveProjection != null &&
                effectiveProjection.route.size >= 2
            ) {
                effectiveProjection.projectCarWindowed(carPoint)?.first
            } else {
                null
            }
            carProgressComputed = true
        }
        val visibleAlpha = resolvePhoneEventAlphaIfVisible(
            eventLat = alert.lat,
            eventLng = alert.lng,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            routePoints = routePoints,
            routeProjection = effectiveProjection,
            eventKey = alert.id,
            minVisibleAlpha = 0.01f,
            precomputedCarRouteProgressMeters = carRouteProgress
        )
        if (visibleAlpha != null) {
            return true
        }
    }
    return false
}

/**
 * Pure-JVM resolver returning the bounded (`<= 32`) list of [TrafficCamera] markers to render
 * on `NavigateMapCanvas` via [PooledPhoneCameraLayerState], combining [activePhoneRlcCameras]
 * with enabled cached/detector/promoted [TrafficCamera] entries not already duplicated by a
 * co-located live WzSabre camera marker within `45.0 m`.
 */
internal fun resolvePhoneRenderableTrafficCameras(
    isRouteInProgress: Boolean,
    trafficCameras: List<TrafficCamera>,
    promotedRlcCameras: List<TrafficCamera> = emptyList(),
    detectorGpsPois: List<DetectorGpsPoi> = emptyList(),
    activePhoneRlcCameras: List<TrafficCamera> = emptyList(),
    filteredSabreAlerts: List<RoadAlert> = emptyList(),
    speedCamEnabled: Boolean,
    redLightCamEnabled: Boolean,
    carPoint: LatLngPoint? = null,
    carHeadingDeg: Double? = null,
    routePoints: List<LatLngPoint> = emptyList(),
    dedupRadiusMeters: Double = PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS,
    maxCount: Int = MAX_PHONE_CAMERA_MARKER_POOL_SIZE,
    routeProjection: RouteProjectionCache? = null,
    preMergedBase: List<TrafficCamera>? = null
): List<TrafficCamera> {
    if (!isRouteInProgress || (!speedCamEnabled && !redLightCamEnabled) || maxCount <= 0) {
        return emptyList()
    }
    val outCameras = ArrayList<TrafficCamera>(minOf(maxCount, 32))
    resolvePhoneRenderableTrafficCamerasInto(
        isRouteInProgress = isRouteInProgress,
        trafficCameras = trafficCameras,
        promotedRlcCameras = promotedRlcCameras,
        detectorGpsPois = detectorGpsPois,
        activePhoneRlcCameras = activePhoneRlcCameras,
        filteredSabreAlerts = filteredSabreAlerts,
        speedCamEnabled = speedCamEnabled,
        redLightCamEnabled = redLightCamEnabled,
        carPoint = carPoint,
        carHeadingDeg = carHeadingDeg,
        routePoints = routePoints,
        dedupRadiusMeters = dedupRadiusMeters,
        maxCount = maxCount,
        routeProjection = routeProjection,
        preMergedBase = preMergedBase,
        outCameras = outCameras,
        outAlphas = null
    )
    return outCameras
}

internal fun resolvePhoneRenderableTrafficCamerasInto(
    isRouteInProgress: Boolean,
    trafficCameras: List<TrafficCamera>,
    promotedRlcCameras: List<TrafficCamera> = emptyList(),
    detectorGpsPois: List<DetectorGpsPoi> = emptyList(),
    activePhoneRlcCameras: List<TrafficCamera> = emptyList(),
    filteredSabreAlerts: List<RoadAlert> = emptyList(),
    speedCamEnabled: Boolean,
    redLightCamEnabled: Boolean,
    carPoint: LatLngPoint? = null,
    carHeadingDeg: Double? = null,
    routePoints: List<LatLngPoint> = emptyList(),
    dedupRadiusMeters: Double = PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS,
    maxCount: Int = MAX_PHONE_CAMERA_MARKER_POOL_SIZE,
    routeProjection: RouteProjectionCache? = null,
    preMergedBase: List<TrafficCamera>? = null,
    outCameras: MutableList<TrafficCamera>,
    outAlphas: FloatArray? = null
) {
    outCameras.clear()
    if (!isRouteInProgress || (!speedCamEnabled && !redLightCamEnabled) || maxCount <= 0) {
        return
    }
    val mergedBase = preMergedBase ?: run {
        val effectivePromoted = resolveEffectivePhonePromotedRlcCameras(
            trafficCameras = trafficCameras,
            promotedRlcCameras = promotedRlcCameras
        )
        if (trafficCameras.isEmpty() &&
            detectorGpsPois.isEmpty() &&
            effectivePromoted.isEmpty()
        ) {
            emptyList()
        } else {
            TrafficCameraRepository.mergedCachedAndLiveCameras(
                cachedCameras = trafficCameras,
                liveSabreAlerts = emptyList(),
                detectorGpsPois = detectorGpsPois,
                promotedRlcCameras = effectivePromoted
            )
        }
    }
    if (mergedBase.isEmpty() && activePhoneRlcCameras.isEmpty()) return

    val safeRadius = if (dedupRadiusMeters.isFinite() && dedupRadiusMeters > 0.0) {
        dedupRadiusMeters
    } else {
        PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS
    }
    val totalCapacity = mergedBase.size + activePhoneRlcCameras.size
    val combinedCandidates = ArrayList<TrafficCamera>(totalCapacity)

    // Determine cos(lat)-scaled spatial cell size across finite coordinates (falling back to
    // linear scan only for extreme polar > 85 deg or antimeridian > 179.5 deg coordinates).
    var maxAbsLat = 0.0
    var useLinearSpatialFallback = safeRadius > 50_000.0
    fun inspectLatLngForGrid(lat: Double, lng: Double) {
        if (!lat.isFinite() || !lng.isFinite()) return
        val absLat = abs(lat)
        if (absLat > 85.0 || abs(lng) > 179.5) {
            useLinearSpatialFallback = true
        } else if (absLat > maxAbsLat) {
            maxAbsLat = absLat
        }
    }
    for (i in 0 until activePhoneRlcCameras.size) {
        val c = activePhoneRlcCameras[i]
        inspectLatLngForGrid(c.lat, c.lng)
    }
    for (i in 0 until mergedBase.size) {
        val c = mergedBase[i]
        inspectLatLngForGrid(c.lat, c.lng)
    }

    val latCellDeg = maxOf(1e-5, safeRadius / 111_000.0)
    val minCosLat = cos(Math.toRadians(maxAbsLat.coerceIn(0.0, 85.0))).coerceAtLeast(0.08)
    val lngCellDeg = maxOf(1e-5, safeRadius / (111_000.0 * minCosLat))
    val firstIndexById = HashMap<String, Int>(totalCapacity)
    val spatialGrid = if (useLinearSpatialFallback) {
        null
    } else {
        HashMap<Long, ArrayList<Int>>(totalCapacity)
    }

    fun gridCellKey(cx: Int, cy: Int): Long =
        (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFF_FFFFL)

    fun registerCandidateInIndex(cam: TrafficCamera, index: Int) {
        if (cam.id.isNotBlank() && !firstIndexById.containsKey(cam.id)) {
            firstIndexById[cam.id] = index
        }
        if (spatialGrid != null && cam.lat.isFinite() && cam.lng.isFinite()) {
            val cx = floor(cam.lat / latCellDeg).toInt()
            val cy = floor(cam.lng / lngCellDeg).toInt()
            spatialGrid.getOrPut(gridCellKey(cx, cy)) { ArrayList(2) }.add(index)
        }
    }

    for (i in 0 until activePhoneRlcCameras.size) {
        val rlc = activePhoneRlcCameras[i]
        val idx = combinedCandidates.size
        combinedCandidates.add(rlc)
        registerCandidateInIndex(rlc, idx)
    }

    for (i in 0 until mergedBase.size) {
        val candidate = mergedBase[i]
        var minMatchIdx = Int.MAX_VALUE
        if (candidate.id.isNotBlank()) {
            firstIndexById[candidate.id]?.let { idIdx ->
                minMatchIdx = idIdx
            }
        }
        if (minMatchIdx > 0 && candidate.lat.isFinite() && candidate.lng.isFinite()) {
            val candidatePt = LatLngPoint(candidate.lat, candidate.lng)
            if (spatialGrid != null) {
                val cx = floor(candidate.lat / latCellDeg).toInt()
                val cy = floor(candidate.lng / lngCellDeg).toInt()
                for (dx in -1..1) {
                    for (dy in -1..1) {
                        val bucket = spatialGrid[gridCellKey(cx + dx, cy + dy)] ?: continue
                        for (b in 0 until bucket.size) {
                            val idx = bucket[b]
                            // Bucket indices are strictly ascending; once idx >= minMatchIdx no later entry can beat it.
                            if (idx >= minMatchIdx) break
                            val existing = combinedCandidates[idx]
                            if (existing.type == candidate.type &&
                                AheadFilter.haversineMeters(
                                    LatLngPoint(existing.lat, existing.lng),
                                    candidatePt
                                ) <= safeRadius
                            ) {
                                minMatchIdx = idx
                                break
                            }
                        }
                    }
                }
            } else {
                val scanLimit = minOf(combinedCandidates.size, minMatchIdx)
                for (idx in 0 until scanLimit) {
                    val existing = combinedCandidates[idx]
                    if (existing.type == candidate.type &&
                        existing.lat.isFinite() &&
                        existing.lng.isFinite() &&
                        AheadFilter.haversineMeters(
                            LatLngPoint(existing.lat, existing.lng),
                            candidatePt
                        ) <= safeRadius
                    ) {
                        minMatchIdx = idx
                        break
                    }
                }
            }
        }

        if (minMatchIdx != Int.MAX_VALUE) {
            val prior = combinedCandidates[minMatchIdx]
            if (!prior.mrcdVerified && candidate.mrcdVerified) {
                combinedCandidates[minMatchIdx] = prior.copy(
                    mrcdVerified = true,
                    promotedFromRoadControlId = prior.promotedFromRoadControlId
                        ?: candidate.promotedFromRoadControlId
                )
            }
        } else {
            val newIdx = combinedCandidates.size
            combinedCandidates.add(candidate)
            registerCandidateInIndex(candidate, newIdx)
        }
    }
    if (combinedCandidates.isEmpty()) return

    val effectiveProjection = routeProjection
        ?: if (routePoints.size >= 2) RouteProjectionCache(routePoints) else null
    val hasValidCarPoint = carPoint != null && carPoint.lat.isFinite() && carPoint.lng.isFinite()
    val carRouteProgressMeters = if (hasValidCarPoint &&
        effectiveProjection != null &&
        effectiveProjection.route.size >= 2
    ) {
        effectiveProjection.projectCarWindowed(carPoint!!)?.first
    } else {
        null
    }

    val eligibleCameras = ArrayList<TrafficCamera>(combinedCandidates.size)
    val eligibleAlphas = FloatArray(combinedCandidates.size)
    val eligibleDistances = if (hasValidCarPoint) DoubleArray(combinedCandidates.size) else null

    for (i in 0 until combinedCandidates.size) {
        val cam = combinedCandidates[i]
        if (cam.id.isBlank()) continue
        if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
        if (cam.lat == 0.0 && cam.lng == 0.0) continue
        val enabledForType = when (cam.type) {
            TrafficCameraType.SPEED_CAMERA -> speedCamEnabled
            TrafficCameraType.RED_LIGHT_CAMERA -> redLightCamEnabled
            TrafficCameraType.COMBINED -> speedCamEnabled || redLightCamEnabled
        }
        if (!enabledForType) continue
        if (isPhoneCameraDuplicatedByLiveSabreMarker(
                cam = cam,
                filteredSabreAlerts = filteredSabreAlerts,
                carPoint = carPoint,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints,
                dedupRadiusMeters = safeRadius,
                routeProjection = effectiveProjection,
                precomputedCarRouteProgressMeters = carRouteProgressMeters
            )
        ) {
            continue
        }
        val precomputedDist = if (hasValidCarPoint) {
            AheadFilter.haversineMeters(carPoint!!, LatLngPoint(cam.lat, cam.lng))
        } else {
            null
        }
        val fadeAlpha = resolvePhoneEventAlphaIfVisible(
            eventLat = cam.lat,
            eventLng = cam.lng,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            routePoints = routePoints,
            routeProjection = effectiveProjection,
            eventKey = cam.id,
            mrcdVerified = false,
            baseAlpha = 1.0f,
            minVisibleAlpha = 0.01f,
            precomputedCarRouteProgressMeters = carRouteProgressMeters,
            precomputedDistanceToCarMeters = precomputedDist
        ) ?: continue

        val slot = eligibleCameras.size
        eligibleCameras.add(cam)
        eligibleAlphas[slot] = fadeAlpha
        if (eligibleDistances != null && precomputedDist != null) {
            eligibleDistances[slot] = precomputedDist
        }
    }

    val eligibleCount = eligibleCameras.size
    if (eligibleCount <= maxCount) {
        for (i in 0 until eligibleCount) {
            outCameras.add(eligibleCameras[i])
            if (outAlphas != null && i < outAlphas.size) {
                outAlphas[i] = eligibleAlphas[i]
            }
        }
        return
    }

    val orderIndices = Array(eligibleCount) { it }
    orderIndices.sortWith { idxA, idxB ->
        val a = eligibleCameras[idxA]
        val b = eligibleCameras[idxB]
        if (a.mrcdVerified != b.mrcdVerified) {
            if (a.mrcdVerified) -1 else 1
        } else if (eligibleDistances != null) {
            eligibleDistances[idxA].compareTo(eligibleDistances[idxB])
        } else {
            val aRlc = a.type == TrafficCameraType.RED_LIGHT_CAMERA || a.type == TrafficCameraType.COMBINED
            val bRlc = b.type == TrafficCameraType.RED_LIGHT_CAMERA || b.type == TrafficCameraType.COMBINED
            if (aRlc != bRlc) {
                if (aRlc) -1 else 1
            } else {
                0
            }
        }
    }
    for (i in 0 until maxCount) {
        val srcIdx = orderIndices[i]
        outCameras.add(eligibleCameras[srcIdx])
        if (outAlphas != null && i < outAlphas.size) {
            outAlphas[i] = eligibleAlphas[srcIdx]
        }
    }
}
internal const val PHONE_COMPACT_CAR_MIN_DP = 24f
internal const val PHONE_COMPACT_CAR_MAX_DP = 28f
internal const val PHONE_LIVE_CAR_INTERVAL_MS = 1_000L
internal const val PHONE_DARK_HALO_ARGB = 0xCC0F172A.toInt()
internal const val PARKED_PIN_FOCUS_MIN_ZOOM = 17.5
internal const val HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS: Double = 36.6
internal const val PHONE_BREADCRUMB_PRIMARY_COLOR_ARGB: Int = 0xD122D3EE.toInt()
internal const val PHONE_OVERVIEW_CAR_ZOOM_THRESHOLD: Double = 13.0
internal const val PHONE_OVERVIEW_CAR_SCALE_FACTOR: Float = 0.75f
internal const val PHONE_FIT_ROUTE_TOP_FRACTION: Double = 0.28
internal const val PHONE_FIT_ROUTE_BOTTOM_FRACTION: Double = 0.30
internal const val PHONE_FIT_ROUTE_LEFT_FRACTION: Double = 0.16
internal const val PHONE_FIT_ROUTE_RIGHT_FRACTION: Double = 0.26
internal const val PHONE_FIT_ROUTE_PADDING_DP: Float = 36f
internal const val PHONE_TELEMETRY_G_QUANTIZATION_STEP: Float = 0.05f
internal const val PHONE_SAFE_CORRIDOR_TOP_WITH_SELECTOR_DP: Float = 112f
internal const val PHONE_SAFE_CORRIDOR_TOP_NO_SELECTOR_DP: Float = 72f
internal const val PHONE_SAFE_CORRIDOR_BOTTOM_CONTROLS_DP: Float = 56f

/**
 * Pure-JVM safe vertical corridor calculator for `NavigateMapCanvas`, bounding top search/theme-pill
 * and bottom control clearances within [AutoViewportMetrics.MAX_SAFE_CORRIDOR_INSET_FRACTION] (`42%`)
 * of [canvasHeightPx] so compact/split-screen viewports always preserve an unobstructed corridor.
 */
internal fun computePhoneSafeVerticalCorridorInsetsPx(
    canvasHeightPx: Int,
    density: Float,
    hasThemeSelector: Boolean,
    recenterBottomPaddingDp: Float
): Pair<Int, Int> {
    if (canvasHeightPx <= 0) return 0 to 0
    val safeDensity = if (density.isFinite() && density > 0f) density else 1f
    val maxInsetPx = (canvasHeightPx * AutoViewportMetrics.MAX_SAFE_CORRIDOR_INSET_FRACTION).roundToInt()
    val topDp = if (hasThemeSelector) {
        PHONE_SAFE_CORRIDOR_TOP_WITH_SELECTOR_DP
    } else {
        PHONE_SAFE_CORRIDOR_TOP_NO_SELECTOR_DP
    }
    val bottomDp = recenterBottomPaddingDp.coerceAtLeast(0f) + PHONE_SAFE_CORRIDOR_BOTTOM_CONTROLS_DP
    val topPx = (topDp * safeDensity).roundToInt().coerceIn(0, maxInsetPx)
    val bottomPx = (bottomDp * safeDensity).roundToInt().coerceIn(0, maxInsetPx)
    return topPx to bottomPx
}

/**
 * Pure-JVM vertical map-center offset resolver for `NavigateMapCanvas` (`mapView.setMapCenterOffset(0, offsetYPx)`).
 *
 * - Immediately returns `0` whenever panned, in North-Up mode, in route overview mode, or when
 *   [canvasHeightPx] `<= 0`.
 * - When [previewAnchorPct] is finite, maps the fractional preview percentage smoothly inside the
 *   phone map's safe vertical corridor.
 * - When [liveSpeedMph] is non-finite and [previewAnchorPct] is `null`, preserves backward-compatible
 *   moving [aaCarVerticalAnchorPct] (`50..80`) resolution.
 * - When finite [liveSpeedMph] is supplied without [previewAnchorPct], applies hysteresis between
 *   `50%` stationary centering and [aaCarVerticalAnchorPct] moving look-ahead.
 */
internal fun resolvePhoneMapVerticalOffsetYPx(
    mapHeadingUp: Boolean,
    isFollowLocked: Boolean,
    isOverviewMode: Boolean = false,
    canvasHeightPx: Int,
    aaCarVerticalAnchorPct: Int = AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT,
    safeTopInsetPx: Int = 0,
    safeBottomInsetPx: Int = 0,
    liveSpeedMph: Double = Double.NaN,
    previousIsStationary: Boolean? = null,
    previewAnchorPct: Float? = null
): Int {
    if (!mapHeadingUp || !isFollowLocked || isOverviewMode || canvasHeightPx <= 0) {
        return 0
    }
    if (previewAnchorPct != null && previewAnchorPct.isFinite()) {
        return AutoViewportMetrics.computeCarVerticalAnchorOffsetYPxFractional(
            canvasHeightPx = canvasHeightPx,
            aaCarVerticalAnchorPct = previewAnchorPct,
            safeTopInsetPx = safeTopInsetPx,
            safeBottomInsetPx = safeBottomInsetPx
        )
    }
    if (!liveSpeedMph.isFinite()) {
        return AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = canvasHeightPx,
            aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
            safeTopInsetPx = safeTopInsetPx,
            safeBottomInsetPx = safeBottomInsetPx
        )
    }
    val isStationary = AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
        speedMph = liveSpeedMph,
        previousIsStationary = previousIsStationary,
        isCompactLowDpi = false
    )
    val effectiveAnchorPct = if (isStationary) {
        AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT
    } else {
        aaCarVerticalAnchorPct
    }
    return AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
        canvasHeightPx = canvasHeightPx,
        aaCarVerticalAnchorPct = effectiveAnchorPct,
        safeTopInsetPx = safeTopInsetPx,
        safeBottomInsetPx = safeBottomInsetPx
    )
}

/**
 * Pure-JVM signed-ahead distance resolver for Phone Map road-control markers (`[AUD-121-07]`),
 * evaluating route-corridor progress when on-route (with off-route vehicle-cone fallback) and
 * falling back to heading forward dot-product meters.
 */
internal fun resolvePhoneRoadControlSignedAheadMeters(
    controlId: String,
    controlLat: Double,
    controlLng: Double,
    carPoint: LatLngPoint?,
    carHeadingDeg: Double?,
    routePoints: List<LatLngPoint> = emptyList(),
    routeProjection: RouteProjectionCache? = null,
    precomputedCarRouteProgressMeters: Double? = null
): Double? {
    if (carPoint == null ||
        !carPoint.lat.isFinite() ||
        !carPoint.lng.isFinite() ||
        !controlLat.isFinite() ||
        !controlLng.isFinite()
    ) {
        return null
    }
    val targetPt = LatLngPoint(controlLat, controlLng)
    val useConeFallback = RoadControlLearningEngine.shouldFallbackToVehicleConeDuringOffRouteActiveNav(
        carPt = carPoint,
        carHeadingDeg = carHeadingDeg,
        routePoints = routePoints
    )
    if (!useConeFallback) {
        val signed = when {
            routeProjection != null && routeProjection.route.size >= 2 -> {
                val carProgress = precomputedCarRouteProgressMeters
                    ?: routeProjection.projectCarWindowed(carPoint)?.first
                if (carProgress == null) {
                    null
                } else {
                    val targetProj = if (controlId.isNotBlank()) {
                        routeProjection.projectEventCached(controlId, targetPt)
                    } else {
                        routeProjection.projectUncached(targetPt)
                    }
                    targetProj?.let { (targetProgress, targetLateral) ->
                        (targetProgress - carProgress) to targetLateral
                    }
                }
            }
            routePoints.size >= 2 -> AheadFilter.signedRouteAheadMeters(
                carPt = carPoint,
                targetPt = targetPt,
                route = routePoints,
                routeProjection = null,
                targetKey = controlId
            )
            else -> null
        }
        if (signed != null && signed.first.isFinite() && signed.second <= 90.0) {
            return signed.first
        }
    }
    if (carHeadingDeg != null && carHeadingDeg.isFinite()) {
        val forward = AheadFilter.forwardDotProductMeters(carPoint, carHeadingDeg, targetPt)
        if (forward.isFinite()) return forward
    }
    return null
}

/**
 * Pure-JVM under-car pre-cull predicate for Phone Map road-control markers (`[AUD-121-07]`):
 * does NOT pre-cull [RoadControlType.STOP_SIGN] inside [underCarClearanceMeters] (`35.0 m`, e.g.
 * `6.0 m` at the stop bar) while at or ahead of
 * [RoadControlLearningEngine.resolveStopSignMinAheadMeters] for [liveSpeedMph].
 */
internal fun shouldPreCullPhoneRoadControlUnderCar(
    controlType: RoadControlType,
    distToCarMeters: Double?,
    signedAheadMeters: Double?,
    liveSpeedMph: Double? = null,
    underCarClearanceMeters: Double = PhoneNavigateMapAlertFilter.UNDER_CAR_CLEARANCE_METERS
): Boolean {
    if (distToCarMeters == null || !distToCarMeters.isFinite()) return false
    if (distToCarMeters > underCarClearanceMeters) return false
    if (controlType != RoadControlType.STOP_SIGN) return true
    if (signedAheadMeters == null || !signedAheadMeters.isFinite()) return false
    val minAheadMeters = RoadControlLearningEngine.resolveStopSignMinAheadMeters(liveSpeedMph)
    return signedAheadMeters < minAheadMeters
}

/**
 * Pure-JVM helper scaling the phone car avatar down (`0.75x`) at overview zoom levels
 * below `13.0` so multi-mile route overviews remain clean and uncluttered, while preserving
 * `1.0x` at street zoom `>= 13.0`.
 */
internal fun resolvePhoneCarOverviewScale(zoomLevel: Double): Float {
    if (!zoomLevel.isFinite()) return 1.0f
    return if (zoomLevel < PHONE_OVERVIEW_CAR_ZOOM_THRESHOLD) {
        PHONE_OVERVIEW_CAR_SCALE_FACTOR
    } else {
        1.0f
    }
}

/**
 * Pure-JVM helper computing asymmetric Fit Route bounding-box padding with expanded right
 * and bottom clearance so alternative route delta pills clear floating Fit Route / Recenter
 * buttons and the right screen edge.
 */
internal fun resolvePhoneFitRouteBounds(
    bounds: OverviewGeoBounds,
    topFraction: Double = PHONE_FIT_ROUTE_TOP_FRACTION,
    bottomFraction: Double = PHONE_FIT_ROUTE_BOTTOM_FRACTION,
    leftFraction: Double = PHONE_FIT_ROUTE_LEFT_FRACTION,
    rightFraction: Double = PHONE_FIT_ROUTE_RIGHT_FRACTION
): OverviewGeoBounds {
    val latSpan = (bounds.north - bounds.south).coerceAtLeast(OverviewGeoBounds.MIN_SPAN_DEG)
    val lngSpan = (bounds.east - bounds.west).coerceAtLeast(OverviewGeoBounds.MIN_SPAN_DEG)
    val padNorth = latSpan * topFraction.coerceAtLeast(0.0)
    val padSouth = latSpan * bottomFraction.coerceAtLeast(0.0)
    val padWest = lngSpan * leftFraction.coerceAtLeast(0.0)
    val padEast = lngSpan * rightFraction.coerceAtLeast(0.0)
    return OverviewGeoBounds(
        north = (bounds.north + padNorth).coerceAtMost(85.0),
        south = (bounds.south - padSouth).coerceAtLeast(-85.0),
        east = (bounds.east + padEast).coerceAtMost(180.0),
        west = (bounds.west - padWest).coerceAtLeast(-180.0)
    )
}

/**
 * Pure-JVM quantizer for longitudinal-G telemetry used by the Phone Map avatar brake-light
 * reaction, preventing sub-step micro-jitter from triggering redundant recompositions.
 */
internal fun quantizePhoneLongitudinalG(
    rawG: Float,
    stepG: Float = PHONE_TELEMETRY_G_QUANTIZATION_STEP
): Float {
    if (!rawG.isFinite()) return 0f
    val safeStep = if (stepG.isFinite() && stepG > 0f) stepG else PHONE_TELEMETRY_G_QUANTIZATION_STEP
    return (rawG / safeStep).roundToInt() * safeStep
}

/**
 * Pure-JVM helper for Phone Map UI-only Home pin suppression.
 * Returns true when [distanceToHomeMeters] is finite, non-negative, and within
 * [suppressRadiusMeters] (`36.6 m` / ~120 ft by default).
 *
 * Strictly controls Phone Map marker/pill visibility and NEVER deletes or skips
 * silent background [ParkedVehiclePin] persistence or cold-start dead reckoning.
 */
internal fun shouldSuppressPhoneHomeParkedPinUi(
    distanceToHomeMeters: Double?,
    suppressRadiusMeters: Double = HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS
): Boolean {
    val distance = distanceToHomeMeters ?: return false
    if (!distance.isFinite() || distance < 0.0) return false
    val radius = suppressRadiusMeters.takeIf { it.isFinite() && it >= 0.0 }
        ?: HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS
    return distance <= radius
}

/**
 * Pure-JVM helper for Phone Map UI-only Home pin suppression using raw coordinates.
 * Returns true when `(pinLat, pinLon)` lies within [suppressRadiusMeters] (`36.6 m` / ~120 ft)
 * of `(homeLat, homeLon)`. Returns false if Home is unset or any coordinate is invalid.
 */
internal fun shouldSuppressPhoneHomeParkedPinUi(
    pinLat: Double,
    pinLon: Double,
    homeLat: Double?,
    homeLon: Double?,
    suppressRadiusMeters: Double = HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS
): Boolean {
    if (homeLat == null || homeLon == null) return false
    if (!pinLat.isFinite() || !pinLon.isFinite() || !homeLat.isFinite() || !homeLon.isFinite()) {
        return false
    }
    if ((pinLat == 0.0 && pinLon == 0.0) || (homeLat == 0.0 && homeLon == 0.0)) {
        return false
    }
    val distanceMeters = AheadFilter.haversineMeters(
        LatLngPoint(pinLat, pinLon),
        LatLngPoint(homeLat, homeLon)
    )
    return shouldSuppressPhoneHomeParkedPinUi(
        distanceToHomeMeters = distanceMeters,
        suppressRadiusMeters = suppressRadiusMeters
    )
}

internal fun isPointWithinPhoneHomeSuppressRadius(
    lat: Double,
    lon: Double,
    homeCoordinate: LatLngPoint?,
    homeEntranceCoordinate: LatLngPoint? = null,
    suppressRadiusMeters: Double = HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS
): Boolean =
    shouldSuppressPhoneHomeParkedPinUi(
        pinLat = lat,
        pinLon = lon,
        homeLat = homeCoordinate?.lat,
        homeLon = homeCoordinate?.lng,
        suppressRadiusMeters = suppressRadiusMeters
    ) || shouldSuppressPhoneHomeParkedPinUi(
        pinLat = lat,
        pinLon = lon,
        homeLat = homeEntranceCoordinate?.lat,
        homeLon = homeEntranceCoordinate?.lng,
        suppressRadiusMeters = suppressRadiusMeters
    )

internal data class RoadControlDrawableCacheKey(
    val controlType: RoadControlType,
    val useDarkMap: Boolean,
    val isUserLocked: Boolean,
    val isLearned: Boolean,
    val sizePx: Int
)

internal typealias PhoneRoadControlDrawableKey = RoadControlDrawableCacheKey

/**
 * Canonicalizes [RoadControlDrawableCacheKey] across parameters that do not alter
 * [createPhoneRoadControlDrawable] bitmap rendering (`useDarkMap = false`, `isUserLocked = false`).
 */
internal fun canonicalPhoneRoadControlDrawableKey(
    type: RoadControlType,
    sizePx: Int,
    isLearned: Boolean
): PhoneRoadControlDrawableKey = RoadControlDrawableCacheKey(
    controlType = type,
    useDarkMap = false,
    isUserLocked = false,
    isLearned = isLearned,
    sizePx = sizePx
)

internal data class SabreDrawableCacheKey(
    val alertType: SabreAlertType,
    val subtypeBucket: String,
    val useDarkMap: Boolean,
    val dismissed: Boolean,
    val sizePx: Int
)

/**
 * Canonicalizes [SabreDrawableCacheKey] by [WzSabreMarkerDrawables.visualKindFor] (`POLICE_SIREN`
 * vs `WARNING_TRIANGLE`) with `subtypeBucket = ""` and `useDarkMap = false` so identical marker
 * bitmaps are shared across subtypes and day/night map toggles without String allocations.
 */
internal fun canonicalPhoneSabreDrawableKey(
    alertType: SabreAlertType,
    isDismissed: Boolean,
    markerSizePx: Int
): SabreDrawableCacheKey {
    val canonicalType = when (WzSabreMarkerDrawables.visualKindFor(alertType)) {
        WzSabreMarkerDrawables.MarkerVisualKind.POLICE_SIREN -> SabreAlertType.POLICE
        WzSabreMarkerDrawables.MarkerVisualKind.WARNING_TRIANGLE -> SabreAlertType.HAZARD
    }
    return SabreDrawableCacheKey(
        alertType = canonicalType,
        subtypeBucket = "",
        useDarkMap = false,
        dismissed = isDismissed,
        sizePx = markerSizePx
    )
}

internal data class PhoneCameraDrawableCacheKey(
    val cameraType: TrafficCameraType,
    val mrcdVerified: Boolean,
    val sizePx: Int
)

internal const val PHONE_CAR_POSE_LAT_LNG_EPSILON_DEG: Double = 1e-6
internal const val PHONE_CAR_POSE_HEADING_EPSILON_DEG: Float = 0.25f

/**
 * Pure-JVM z-order check returning `true` only when `carMarker` is not already seated at its
 * target overlay slot (`firstRoutePillIdx - 1` when route callout pills exist, else `overlayCount - 1`).
 */
internal fun shouldReorderCarMarkerToTargetSlot(
    overlayCount: Int,
    currentCarIdx: Int,
    firstRoutePillIdx: Int
): Boolean {
    if (overlayCount <= 0 || currentCarIdx !in 0 until overlayCount) return true
    val targetIdx = if (firstRoutePillIdx in 0 until overlayCount) {
        firstRoutePillIdx - 1
    } else {
        overlayCount - 1
    }
    return currentCarIdx != targetIdx
}

internal fun isPhoneCarPoseUnchanged(
    prevLat: Double,
    prevLng: Double,
    prevRotationDeg: Float,
    nextLat: Double,
    nextLng: Double,
    nextRotationDeg: Float,
    latLngEpsilonDeg: Double = PHONE_CAR_POSE_LAT_LNG_EPSILON_DEG,
    headingEpsilonDeg: Float = PHONE_CAR_POSE_HEADING_EPSILON_DEG
): Boolean {
    if (!prevLat.isFinite() || !prevLng.isFinite() || !prevRotationDeg.isFinite()) return false
    if (!nextLat.isFinite() || !nextLng.isFinite() || !nextRotationDeg.isFinite()) return false
    if (abs(nextLat - prevLat) >= latLngEpsilonDeg) return false
    if (abs(nextLng - prevLng) >= latLngEpsilonDeg) return false
    var rotDiff = abs((nextRotationDeg - prevRotationDeg) % 360f)
    if (rotDiff > 180f) rotDiff = 360f - rotDiff
    return rotDiff < headingEpsilonDeg
}

internal data class PhoneCarAvatarDrawableCacheKey(
    val markerIdentity: Int,
    val scaledAvatarPx: Int,
    val densityDpi: Int,
    val avatarAppearance: VehicleAvatarAppearance,
    val convertibleTopDown: Boolean,
    val vehicleHeadlightsOn: Boolean,
    val isDeadReckoning: Boolean,
    val runtimeThemeSignature: String,
    val ambientWeather: AmbientWeatherSnapshot?,
    val hasLiveBogeyOrPoliceAlert: Boolean,
    val alertFlashesAllowed: Boolean,
    val themeAlertFlashOn: Boolean,
    val mysteryFrame: MysteryAnimationFrame,
    val banditRenderState: BanditAvatarRenderState,
    val reactiveEffects: ReactiveAvatarEffectsState,
    val isPitWallActive: Boolean = false
)

internal class PhoneCarAvatarRenderCacheState {
    var lastStyledMarker: Marker? = null
    var lastExclusionOverlay: Overlay? = null
    var lastDrawableKey: PhoneCarAvatarDrawableCacheKey? = null
    var lastDrawable: Drawable? = null
    var hasAppliedPose: Boolean = false
    var lastAppliedLat: Double = Double.NaN
    var lastAppliedLng: Double = Double.NaN
    var lastAppliedRotationDeg: Float = Float.NaN

    fun resetPose() {
        hasAppliedPose = false
        lastExclusionOverlay = null
        lastAppliedLat = Double.NaN
        lastAppliedLng = Double.NaN
        lastAppliedRotationDeg = Float.NaN
    }

    fun clear() {
        lastStyledMarker = null
        lastDrawableKey = null
        lastDrawable = null
        resetPose()
    }
}

internal data class PhoneAlternativePlanSignature(
    val pointsSignature: Long,
    val pointsSize: Int,
    val totalDistanceMeters: Int,
    val totalDurationSeconds: Int,
    val trafficSectionsHash: Int
)

internal data class PhoneRouteOverlaySignature(
    val resolvedActivePointsSignature: Long,
    val resolvedActivePointsSize: Int,
    val alternativePlanSignatures: List<PhoneAlternativePlanSignature>,
    val selectedRouteIndex: Int,
    val threatRouteSegmentsHash: Int,
    val isRouteOverviewMode: Boolean,
    val isDarkMap: Boolean,
    val mapStyleMode: MapStyleMode,
    val destinationPlaceId: String?,
    val destinationLatBits: Long,
    val destinationLngBits: Long,
    val densityBucket: Int,
    val activeRouteColorArgb: Int,
    val hasActiveRoute: Boolean,
    val fallbackStartLatBits: Long = 0L,
    val fallbackStartLngBits: Long = 0L
)

internal fun resolvePhoneActiveRoutePoints(
    routeAlternatives: List<OpenRoutePlan>,
    selectedRouteIndex: Int,
    fallbackRoutePoints: List<LatLngPoint>
): List<LatLngPoint> {
    val clampedSelectedIdx = if (routeAlternatives.isNotEmpty()) {
        selectedRouteIndex.coerceIn(0, routeAlternatives.lastIndex)
    } else {
        0
    }
    val activePlan = routeAlternatives.getOrNull(clampedSelectedIdx)
    return activePlan?.points?.takeIf { it.size >= 2 } ?: fallbackRoutePoints
}

internal const val PHONE_ACTIVE_ROUTE_DEFAULT_CYAN_ARGB: Int = 0xFF00E5FF.toInt()

internal fun computePhoneRouteOverlaySignature(
    rawActivePts: List<LatLngPoint>,
    routeAlternatives: List<OpenRoutePlan>,
    selectedRouteIndex: Int,
    threatRouteSegments: List<ThreatRouteSegment> = emptyList(),
    isRouteOverviewMode: Boolean = true,
    isDarkMap: Boolean,
    mapStyleMode: MapStyleMode,
    activeDestination: RouteDestination?,
    density: Float,
    activeRouteColorArgb: Int = PHONE_ACTIVE_ROUTE_DEFAULT_CYAN_ARGB,
    hasActiveRoute: Boolean = routeAlternatives.isNotEmpty() || rawActivePts.size >= 2 || activeDestination != null,
    fallbackStartPoint: LatLngPoint? = null
): PhoneRouteOverlaySignature {
    val altSignatures = if (routeAlternatives.isEmpty()) {
        emptyList()
    } else {
        ArrayList<PhoneAlternativePlanSignature>(routeAlternatives.size).apply {
            for (i in 0 until routeAlternatives.size) {
                val plan = routeAlternatives[i]
                var trafficHash = plan.trafficSections.size
                for (t in 0 until plan.trafficSections.size) {
                    val sec = plan.trafficSections[t]
                    trafficHash = 31 * trafficHash + sec.startPointIndex
                    trafficHash = 31 * trafficHash + sec.endPointIndex
                    trafficHash = 31 * trafficHash + sec.delaySeconds
                }
                add(
                    PhoneAlternativePlanSignature(
                        pointsSignature = RouteProjectionCache.computeRouteSignature(plan.points),
                        pointsSize = plan.points.size,
                        totalDistanceMeters = plan.totalDistanceMeters,
                        totalDurationSeconds = plan.totalDurationSeconds,
                        trafficSectionsHash = trafficHash
                    )
                )
            }
        }
    }
    var threatHash = threatRouteSegments.size
    for (i in 0 until threatRouteSegments.size) {
        val seg = threatRouteSegments[i]
        threatHash = 31 * threatHash + RouteProjectionCache.computeRouteSignature(seg.points).hashCode()
        threatHash = 31 * threatHash + seg.points.size
        threatHash = 31 * threatHash + seg.riskTier.ordinal
        threatHash = 31 * threatHash + (seg.reason?.hashCode() ?: 0)
    }
    val clampedSelectedIdx = if (routeAlternatives.isNotEmpty()) {
        selectedRouteIndex.coerceIn(0, routeAlternatives.lastIndex)
    } else {
        0
    }
    val densityBucket = (density.coerceAtLeast(1f) * 100f).roundToInt()
    val effectiveFallbackStart = if (rawActivePts.isEmpty() && hasActiveRoute) fallbackStartPoint else null
    return PhoneRouteOverlaySignature(
        resolvedActivePointsSignature = RouteProjectionCache.computeRouteSignature(rawActivePts),
        resolvedActivePointsSize = rawActivePts.size,
        alternativePlanSignatures = altSignatures,
        selectedRouteIndex = clampedSelectedIdx,
        threatRouteSegmentsHash = threatHash,
        isRouteOverviewMode = isRouteOverviewMode,
        isDarkMap = isDarkMap,
        mapStyleMode = mapStyleMode,
        destinationPlaceId = activeDestination?.placeId,
        destinationLatBits = activeDestination?.lat?.toRawBits() ?: 0L,
        destinationLngBits = activeDestination?.lng?.toRawBits() ?: 0L,
        densityBucket = densityBucket,
        activeRouteColorArgb = activeRouteColorArgb,
        hasActiveRoute = hasActiveRoute,
        fallbackStartLatBits = effectiveFallbackStart?.lat?.toRawBits() ?: 0L,
        fallbackStartLngBits = effectiveFallbackStart?.lng?.toRawBits() ?: 0L
    )
}

internal class PooledRoadControlLayerState {
    val pool = ArrayList<Marker>(MAX_ROAD_CONTROL_MARKER_POOL_SIZE)
    val drawableCache = LinkedHashMap<RoadControlDrawableCacheKey, Drawable>(
        MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE,
        0.75f,
        true
    )
    val visibleControlsScratch = ArrayList<UpcomingRoadControl>(MAX_ROAD_CONTROL_MARKER_POOL_SIZE)
    val visibleAlphasScratch = FloatArray(MAX_ROAD_CONTROL_MARKER_POOL_SIZE)
    var activeCount: Int = 0
    var lastSignature: Int? = null

    fun acquireMarker(index: Int, mapView: MapView): Marker {
        if (index < pool.size) return pool[index]
        val created = Marker(mapView).apply {
            setInfoWindow(null)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            isFlat = false
            rotation = ProximityRingStyle.ICON_ROTATE_DEG
        }
        pool.add(created)
        return created
    }

    fun getOrCreateDrawable(
        key: RoadControlDrawableCacheKey,
        factory: () -> Drawable
    ): Drawable {
        drawableCache[key]?.let { return it }
        val created = factory()
        drawableCache[key] = created
        while (drawableCache.size > MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE) {
            val eldest = drawableCache.keys.firstOrNull() ?: break
            drawableCache.remove(eldest)
        }
        return created
    }

    fun lastAttachedIndex(overlays: List<Overlay>): Int {
        var latest = -1
        for (i in 0 until activeCount) {
            if (i >= pool.size) break
            val idx = overlays.indexOf(pool[i])
            if (idx > latest) {
                latest = idx
            }
        }
        return latest
    }

    fun areAllActiveAttached(overlays: List<Overlay>): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size || !overlays.contains(pool[i])) return false
        }
        return true
    }

    fun areAllActiveWithinRange(overlays: List<Overlay>, minFloor: Int, maxCeiling: Int): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size) return false
            val idx = overlays.indexOf(pool[i])
            if (idx < minFloor || idx >= maxCeiling) return false
        }
        return true
    }

    fun dispose(mapView: MapView) {
        val overlays = mapView.overlays
        for (i in 0 until pool.size) {
            val marker = pool[i]
            runCatching { marker.closeInfoWindow() }
            marker.setOnMarkerClickListener(null)
            marker.setInfoWindow(null)
            marker.relatedObject = null
            overlays.remove(marker)
        }
        pool.clear()
        drawableCache.clear()
        visibleControlsScratch.clear()
        activeCount = 0
        lastSignature = null
    }
}

internal class PooledSabreLayerState {
    val pool = ArrayList<Marker>(MAX_SABRE_MARKER_POOL_SIZE)
    val drawableCache = LinkedHashMap<SabreDrawableCacheKey, Drawable>(
        MAX_SABRE_DRAWABLE_CACHE_SIZE,
        0.75f,
        true
    )
    val visibleAlertsScratch = ArrayList<RoadAlert>(MAX_SABRE_MARKER_POOL_SIZE)
    val visibleAlphasScratch = FloatArray(MAX_SABRE_MARKER_POOL_SIZE)
    val visibleDismissedScratch = BooleanArray(MAX_SABRE_MARKER_POOL_SIZE)
    var activeCount: Int = 0
    var lastSignature: Int? = null

    fun acquireMarker(index: Int, mapView: MapView): Marker {
        if (index < pool.size) return pool[index]
        val created = Marker(mapView).apply {
            setInfoWindow(null)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            isFlat = false
            rotation = ProximityRingStyle.ICON_ROTATE_DEG
        }
        pool.add(created)
        return created
    }

    fun getOrCreateDrawable(
        key: SabreDrawableCacheKey,
        factory: () -> Drawable
    ): Drawable {
        drawableCache[key]?.let { return it }
        val created = factory()
        drawableCache[key] = created
        while (drawableCache.size > MAX_SABRE_DRAWABLE_CACHE_SIZE) {
            val eldest = drawableCache.keys.firstOrNull() ?: break
            drawableCache.remove(eldest)
        }
        return created
    }

    fun firstAttachedIndex(overlays: List<Overlay>): Int {
        var earliest = -1
        for (i in 0 until activeCount) {
            if (i >= pool.size) break
            val idx = overlays.indexOf(pool[i])
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx
            }
        }
        return earliest
    }

    fun lastAttachedIndex(overlays: List<Overlay>): Int {
        var latest = -1
        for (i in 0 until activeCount) {
            if (i >= pool.size) break
            val idx = overlays.indexOf(pool[i])
            if (idx > latest) {
                latest = idx
            }
        }
        return latest
    }

    fun areAllActiveAttached(overlays: List<Overlay>): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size || !overlays.contains(pool[i])) return false
        }
        return true
    }

    fun areAllActiveWithinRange(overlays: List<Overlay>, minFloor: Int, maxCeiling: Int): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size) return false
            val idx = overlays.indexOf(pool[i])
            if (idx < minFloor || idx >= maxCeiling) return false
        }
        return true
    }

    fun dispose(mapView: MapView) {
        val overlays = mapView.overlays
        for (i in 0 until pool.size) {
            val marker = pool[i]
            runCatching { marker.closeInfoWindow() }
            marker.setOnMarkerClickListener(null)
            marker.setInfoWindow(null)
            marker.relatedObject = null
            overlays.remove(marker)
        }
        pool.clear()
        drawableCache.clear()
        visibleAlertsScratch.clear()
        activeCount = 0
        lastSignature = null
    }
}

internal class PooledPhoneCameraLayerState {
    val pool = ArrayList<Marker>(MAX_PHONE_CAMERA_MARKER_POOL_SIZE)
    val drawableCache = LinkedHashMap<PhoneCameraDrawableCacheKey, Drawable>(
        MAX_PHONE_CAMERA_DRAWABLE_CACHE_SIZE,
        0.75f,
        true
    )
    val visibleCamerasScratch = ArrayList<TrafficCamera>(MAX_PHONE_CAMERA_MARKER_POOL_SIZE)
    val visibleAlphasScratch = FloatArray(MAX_PHONE_CAMERA_MARKER_POOL_SIZE)
    var activeCount: Int = 0
    var lastSignature: Int? = null

    fun acquireMarker(index: Int, mapView: MapView): Marker {
        if (index < pool.size) return pool[index]
        val created = Marker(mapView).apply {
            setInfoWindow(null)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            isFlat = false
            rotation = ProximityRingStyle.ICON_ROTATE_DEG
        }
        pool.add(created)
        return created
    }

    fun getOrCreateDrawable(
        key: PhoneCameraDrawableCacheKey,
        factory: () -> Drawable
    ): Drawable {
        drawableCache[key]?.let { return it }
        val created = factory()
        drawableCache[key] = created
        while (drawableCache.size > MAX_PHONE_CAMERA_DRAWABLE_CACHE_SIZE) {
            val eldest = drawableCache.keys.firstOrNull() ?: break
            drawableCache.remove(eldest)
        }
        return created
    }

    fun firstAttachedIndex(overlays: List<Overlay>): Int {
        var earliest = -1
        for (i in 0 until activeCount) {
            if (i >= pool.size) break
            val idx = overlays.indexOf(pool[i])
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx
            }
        }
        return earliest
    }

    fun lastAttachedIndex(overlays: List<Overlay>): Int {
        var latest = -1
        for (i in 0 until activeCount) {
            if (i >= pool.size) break
            val idx = overlays.indexOf(pool[i])
            if (idx > latest) {
                latest = idx
            }
        }
        return latest
    }

    fun areAllActiveAttached(overlays: List<Overlay>): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size || !overlays.contains(pool[i])) return false
        }
        return true
    }

    fun areAllActiveWithinRange(overlays: List<Overlay>, minFloor: Int, maxCeiling: Int): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size) return false
            val idx = overlays.indexOf(pool[i])
            if (idx < minFloor || idx >= maxCeiling) return false
        }
        return true
    }

    fun dispose(mapView: MapView) {
        val overlays = mapView.overlays
        for (i in 0 until pool.size) {
            val marker = pool[i]
            runCatching { marker.closeInfoWindow() }
            marker.setOnMarkerClickListener(null)
            marker.setInfoWindow(null)
            marker.relatedObject = null
            overlays.remove(marker)
        }
        pool.clear()
        drawableCache.clear()
        visibleCamerasScratch.clear()
        activeCount = 0
        lastSignature = null
    }
}

private fun isRouteCalloutPill(overlay: Overlay): Boolean =
    overlay is Marker && !overlay.title.isNullOrBlank()

private fun findAfterRoutePolylinesFloor(
    overlays: List<Overlay>,
    routeOverlays: List<Overlay>,
    baseFloor: Int
): Int {
    var floor = baseFloor
    for (i in 0 until routeOverlays.size) {
        val ov = routeOverlays[i]
        if (ov is Polyline) {
            val idx = overlays.indexOf(ov)
            if (idx >= 0 && idx + 1 > floor) {
                floor = idx + 1
            }
        }
    }
    return floor
}

private fun findRoadControlInsertCeiling(
    overlays: List<Overlay>,
    sabreLayerState: PooledSabreLayerState,
    cameraLayerState: PooledPhoneCameraLayerState,
    routeOverlays: List<Overlay>,
    parkedPinMarker: Marker?,
    carMarker: Marker?
): Int {
    var ceiling = overlays.size
    val sabreIdx = sabreLayerState.firstAttachedIndex(overlays)
    if (sabreIdx in 0 until ceiling) ceiling = sabreIdx
    val camIdx = cameraLayerState.firstAttachedIndex(overlays)
    if (camIdx in 0 until ceiling) ceiling = camIdx
    for (i in 0 until routeOverlays.size) {
        val ov = routeOverlays[i]
        if (isRouteCalloutPill(ov)) {
            val idx = overlays.indexOf(ov)
            if (idx in 0 until ceiling) ceiling = idx
        }
    }
    if (parkedPinMarker != null) {
        val parkedIdx = overlays.indexOf(parkedPinMarker)
        if (parkedIdx in 0 until ceiling) ceiling = parkedIdx
    }
    if (carMarker != null) {
        val carIdx = overlays.indexOf(carMarker)
        if (carIdx in 0 until ceiling) ceiling = carIdx
    }
    return ceiling
}

private fun findSabreInsertCeiling(
    overlays: List<Overlay>,
    cameraLayerState: PooledPhoneCameraLayerState,
    routeOverlays: List<Overlay>,
    parkedPinMarker: Marker?,
    carMarker: Marker?
): Int {
    var ceiling = overlays.size
    val camIdx = cameraLayerState.firstAttachedIndex(overlays)
    if (camIdx in 0 until ceiling) ceiling = camIdx
    for (i in 0 until routeOverlays.size) {
        val ov = routeOverlays[i]
        if (isRouteCalloutPill(ov)) {
            val idx = overlays.indexOf(ov)
            if (idx in 0 until ceiling) ceiling = idx
        }
    }
    if (parkedPinMarker != null) {
        val parkedIdx = overlays.indexOf(parkedPinMarker)
        if (parkedIdx in 0 until ceiling) ceiling = parkedIdx
    }
    if (carMarker != null) {
        val carIdx = overlays.indexOf(carMarker)
        if (carIdx in 0 until ceiling) ceiling = carIdx
    }
    return ceiling
}

private fun findPhoneCameraInsertCeiling(
    overlays: List<Overlay>,
    routeOverlays: List<Overlay>,
    parkedPinMarker: Marker?,
    carMarker: Marker?
): Int {
    var ceiling = overlays.size
    for (i in 0 until routeOverlays.size) {
        val ov = routeOverlays[i]
        if (isRouteCalloutPill(ov)) {
            val idx = overlays.indexOf(ov)
            if (idx in 0 until ceiling) ceiling = idx
        }
    }
    if (parkedPinMarker != null) {
        val parkedIdx = overlays.indexOf(parkedPinMarker)
        if (parkedIdx in 0 until ceiling) ceiling = parkedIdx
    }
    if (carMarker != null) {
        val carIdx = overlays.indexOf(carMarker)
        if (carIdx in 0 until ceiling) ceiling = carIdx
    }
    return ceiling
}

/**
 * Clean, full-bleed phone route overview map canvas.
 *
 * Strictly stripped of all live driving HUD overlays (speedometers, radar alerts, risk circles,
 * traffic cards, and bottom control bars). Displays only:
 * - Full-bleed TomTom base map tiles
 * - Muted translucent alternative route polylines beneath a bold cyan + traffic-tinted active route
 * - Distinct Start (origin) and Destination pins
 * - Subtle live vehicle location marker
 * - Tappable time-delta callout pills on alternative routes
 * - Automatic viewport bounds fitting + a minimalist floating "Fit Route / Recenter" button when panned
 */
@Composable
internal fun RouteOverviewMapCanvas(
    currentLocation: Location?,
    activeDestination: RouteDestination?,
    routePoints: List<LatLngPoint>,
    routeAlternatives: List<OpenRoutePlan>,
    selectedRouteIndex: Int,
    useDarkMap: Boolean,
    viewTheme: MapViewTheme,
    onSelectAlternativeRoute: (Int) -> Unit,
    modifier: Modifier = Modifier,
    carSessionActive: Boolean = false,
    isMapTabActive: Boolean = true,
    settings: RadarHudSettings = RadarHudSettings(),
    deadReckoningState: DeadReckoningState = DeadReckoningState(),
    sabreAlerts: List<RoadAlert> = emptyList(),
    tripCompleted: Boolean = false,
    onMapViewThemeChange: ((MapViewTheme) -> Unit)? = null,
    parkedVehiclePin: ParkedVehiclePin? = null,
    focusParkedPinTrigger: Int = 0,
    recenterBottomPadding: Dp = 18.dp,
    breadcrumbs7Day: List<RenderedBreadcrumbSegment> = emptyList(),
    homeCoordinate: LatLngPoint? = null,
    homeEntranceCoordinate: LatLngPoint? = null,
    externalRecenterTrigger: Int = 0,
    onUserPannedChanged: ((Boolean) -> Unit)? = null,
    showBuiltInRecenterButton: Boolean = true
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val tomTomKeyRevision by RadarAppState.tomTomKeyRevision.collectAsStateWithLifecycle()
    val hasTomTomKey = remember(tomTomKeyRevision) { MapsConfig.hasConfiguredTomTomKey() }
    val dismissedSabreAlertIds by RadarAppState.dismissedSabreAlertIds.collectAsStateWithLifecycle()
    val upcomingRoadControls by RadarAppState.upcomingRoadControls.collectAsStateWithLifecycle()
    val trafficCameras by RadarAppState.trafficCameras.collectAsStateWithLifecycle()
    val promotedRlcCameras by RadarAppState.promotedRlcCameras.collectAsStateWithLifecycle()
    val detectorGpsPois by RadarAppState.detectorGpsPois.collectAsStateWithLifecycle()
    val activeVehicleProfile by RadarAppState.activeVehicleProfile.collectAsStateWithLifecycle()
    val routeOverviewPendingDestination by RadarAppState.routeOverviewPendingDestination.collectAsStateWithLifecycle()
    val carVerticalAnchorPreview by RadarAppState.carVerticalAnchorPreview.collectAsStateWithLifecycle()
    val liveSpeedMph by RadarAppState.currentSpeedMph.collectAsStateWithLifecycle()
    val effectiveLiveSpeedMph = remember(liveSpeedMph, currentLocation?.speed) {
        when {
            liveSpeedMph > 0.0 -> liveSpeedMph
            currentLocation != null && currentLocation.hasSpeed() && currentLocation.speed > 0f ->
                currentLocation.speed * 2.23693629
            else -> 0.0
        }
    }
    val activeHazardIconScale = remember(activeVehicleProfile) {
        activeVehicleProfile.effectiveHazardIconScale()
    }
    val aaCarVerticalAnchorPct = activeVehicleProfile.aaCarVerticalAnchorPct
    val latestOnSelectAlternative by rememberUpdatedState(onSelectAlternativeRoute)

    val appCarSessionActive by RadarAppState.carSessionActive.collectAsStateWithLifecycle()
    val isAndroidAutoProjecting = carSessionActive || appCarSessionActive
    val latestIsAndroidAutoProjecting by rememberUpdatedState(isAndroidAutoProjecting)

    var isLifecycleResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var lastPhoneMapInteractionAtMs by remember { mutableLongStateOf(0L) }
    var phoneMapInteractionClockMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(lastPhoneMapInteractionAtMs, isAndroidAutoProjecting) {
        if (!isAndroidAutoProjecting || lastPhoneMapInteractionAtMs <= 0L) return@LaunchedEffect
        val currentClockMs = maxOf(SystemClock.elapsedRealtime(), phoneMapInteractionClockMs)
        val elapsedMs = (currentClockMs - lastPhoneMapInteractionAtMs).coerceAtLeast(0L)
        val remainingMs = (PHONE_MAP_AA_INTERACTION_GRACE_MS - elapsedMs).coerceAtLeast(0L)
        delay(remainingMs + 250L)
        phoneMapInteractionClockMs = maxOf(
            SystemClock.elapsedRealtime(),
            lastPhoneMapInteractionAtMs + PHONE_MAP_AA_INTERACTION_GRACE_MS + 250L
        )
    }
    val effectivePhoneMapNowMs = if (lastPhoneMapInteractionAtMs > 0L) {
        maxOf(phoneMapInteractionClockMs, SystemClock.elapsedRealtime().coerceAtLeast(1L))
    } else {
        0L
    }
    val shouldKeepMapActive = shouldKeepPhoneMapActive(
        isLifecycleResumed = isLifecycleResumed,
        isMapTabActive = isMapTabActive,
        carSessionActive = isAndroidAutoProjecting,
        lastPhoneMapInteractionAtMs = lastPhoneMapInteractionAtMs,
        nowMs = effectivePhoneMapNowMs,
        interactionGraceMs = PHONE_MAP_AA_INTERACTION_GRACE_MS
    )
    val latestShouldKeepMapActive by rememberUpdatedState(shouldKeepMapActive)
    val latestCurrentLocation by rememberUpdatedState(currentLocation)

    val mapView = remember {
        val initialStack = MapThemeResolver.resolveTileStack(
            isDark = useDarkMap,
            viewTheme = viewTheme,
            preferCachedTilesWhenKeyMissing = true
        )
        val cachedProvider = com.example.service.MapTileCacheManager.createTileProvider(
            context,
            initialStack.baseTileSource
        )
        MapView(context, cachedProvider, null, null).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipChildren = true
            clipToPadding = true
            clipToOutline = true
            setUseDataConnection(latestShouldKeepMapActive)
            isHorizontalMapRepetitionEnabled = true
            isVerticalMapRepetitionEnabled = false
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
            controller.setZoom(14.0)
            val initGeo = currentLocation?.let { GeoPoint(it.latitude, it.longitude) }
                ?: GeoPoint(34.0522, -118.2437)
            controller.setCenter(initGeo)
            if (latestShouldKeepMapActive) {
                runCatching { onResume() }
            } else {
                runCatching { onPause() }
            }
        }
    }

    var labelsTileOverlay by remember { mutableStateOf<Overlay?>(null) }
    val breadcrumbOverlays = remember { mutableListOf<Polyline>() }
    var lastBreadcrumbSignature by remember { mutableStateOf<Int?>(null) }
    val routeOverlays = remember { mutableListOf<Overlay>() }
    val lastRouteOverlaySignatureHolder = remember { arrayOfNulls<PhoneRouteOverlaySignature>(1) }
    val routeGeometryCleanCache = remember {
        CarMapOverlayRenderer.PlannedRouteGeometryCleanCache(maxEntries = 12)
    }
    val sabrePoolState = remember { PooledSabreLayerState() }
    val roadControlPoolState = remember { PooledRoadControlLayerState() }
    val cameraPoolState = remember { PooledPhoneCameraLayerState() }
    val cameraMergeMemo = remember { PhoneCameraMergeMemo() }
    val carAvatarCacheState = remember { PhoneCarAvatarRenderCacheState() }
    var carMarker by remember { mutableStateOf<Marker?>(null) }
    var parkedPinMarker by remember { mutableStateOf<Marker?>(null) }
    var parkedPinDrawableCache by remember { mutableStateOf<Triple<Boolean, Int, Drawable>?>(null) }
    var lastHandledParkedFocusTrigger by remember { mutableIntStateOf(0) }
    var liveCarTickSec by remember { mutableIntStateOf(0) }
    var previousLocation by remember { mutableStateOf<Location?>(null) }
    val headingSession = remember { HeadingSmoother.Session() }

    var initialIdleCentered by remember { mutableStateOf(false) }
    var isUserPanned by remember { mutableStateOf(false) }
    var recenterTrigger by remember { mutableIntStateOf(0) }
    var mapCanvasHeightPx by remember { mutableIntStateOf(0) }
    var phoneCarOverviewScale by remember {
        mutableStateOf(resolvePhoneCarOverviewScale(mapView.zoomLevelDouble))
    }
    val latestOnUserPannedChanged by rememberUpdatedState(onUserPannedChanged)
    val programmaticMoveDepth = remember { AtomicInteger(0) }
    val programmaticAnimUntilUptimeMs = remember { AtomicLong(0L) }
    val isTouchGestureActive = remember { AtomicBoolean(false) }
    val lastAppliedPhoneOffsetYHolder = remember { intArrayOf(Int.MIN_VALUE) }
    val lastAppliedPhoneMapOrientHolder = remember { floatArrayOf(0f) }
    var lastAppliedTileTheme by remember { mutableStateOf<Pair<Boolean, MapViewTheme>?>(null) }
    var lastAppliedKeyRevision by remember { mutableStateOf(tomTomKeyRevision) }

    fun isProgrammaticCameraMoveActive(): Boolean =
        programmaticMoveDepth.get() > 0 ||
            SystemClock.uptimeMillis() < programmaticAnimUntilUptimeMs.get()

    fun beginProgrammaticCameraStep(animWindowMs: Long = 0L) {
        programmaticMoveDepth.incrementAndGet()
        if (animWindowMs > 0L) {
            val deadline = SystemClock.uptimeMillis() + animWindowMs
            while (true) {
                val cur = programmaticAnimUntilUptimeMs.get()
                if (deadline <= cur || programmaticAnimUntilUptimeMs.compareAndSet(cur, deadline)) {
                    break
                }
            }
        }
    }

    fun endProgrammaticCameraStepOnNextPost() {
        val posted = mapView.post {
            programmaticMoveDepth.updateAndGet { d -> (d - 1).coerceAtLeast(0) }
        }
        if (!posted) {
            programmaticMoveDepth.updateAndGet { d -> (d - 1).coerceAtLeast(0) }
        }
    }

    LaunchedEffect(isUserPanned) {
        latestOnUserPannedChanged?.invoke(isUserPanned)
    }

    LaunchedEffect(externalRecenterTrigger) {
        if (externalRecenterTrigger > 0) {
            recenterTrigger++
        }
    }

    val hasActiveRoute = routeAlternatives.isNotEmpty() || routePoints.size >= 2 || activeDestination != null
    val isRouteInProgress = hasActiveRoute && !tripCompleted
    val isOverviewMode = hasActiveRoute || routeOverviewPendingDestination != null || tripCompleted
    val isFollowLocked = !isUserPanned && !isOverviewMode
    val latestIsOverviewMode by rememberUpdatedState(isOverviewMode)
    val latestIsFollowLocked by rememberUpdatedState(isFollowLocked)
    val latestMapHeadingUp by rememberUpdatedState(settings.mapHeadingUp)
    val latestAaCarVerticalAnchorPct by rememberUpdatedState(aaCarVerticalAnchorPct)
    val latestEffectiveLiveSpeedMph by rememberUpdatedState(effectiveLiveSpeedMph)
    val latestTripCompleted by rememberUpdatedState(tripCompleted)
    val latestRecenterBottomPaddingDp by rememberUpdatedState(recenterBottomPadding.value)
    val latestHasThemeSelector by rememberUpdatedState(onMapViewThemeChange != null)
    val phoneCameraOffsetInterpolator = remember { CameraFocalOffsetInterpolator() }
    val phoneStationaryLatchedHolder = remember { arrayOfNulls<Boolean>(1) }
    var phoneStationaryState by remember { mutableStateOf<Boolean?>(null) }
    val lastPhoneFollowCenterHolder = remember {
        arrayOf(
            currentLocation?.let { GeoPoint(it.latitude, it.longitude) }
                ?: GeoPoint(34.0522, -118.2437)
        )
    }
    if (currentLocation != null) {
        lastPhoneFollowCenterHolder[0] = GeoPoint(currentLocation.latitude, currentLocation.longitude)
    }

    LaunchedEffect(effectiveLiveSpeedMph) {
        val prev = phoneStationaryLatchedHolder[0]
        val next = AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
            speedMph = effectiveLiveSpeedMph,
            previousIsStationary = prev,
            isCompactLowDpi = false
        )
        phoneStationaryLatchedHolder[0] = next
        if (phoneStationaryState != next) {
            phoneStationaryState = next
        }
    }

    fun resetPhoneMapCenterOffsetImmediate(): Boolean {
        phoneCameraOffsetInterpolator.resetImmediate(CameraFocalOffsetPx(0, 0))
        if (RadarAppState.carVerticalAnchorPreview.value != null) {
            RadarAppState.clearCarVerticalAnchorPreview()
        }
        if (lastAppliedPhoneOffsetYHolder[0] == 0) return false
        lastAppliedPhoneOffsetYHolder[0] = 0
        mapView.setMapCenterOffset(0, 0)
        return true
    }

    fun resolveSampledPhoneVerticalOffsetYPx(
        mapHeadingUpNow: Boolean,
        followLockedNow: Boolean,
        overviewModeNow: Boolean,
        anchorPctNow: Int,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
        forceImmediate: Boolean = false
    ): Int {
        val speedNow = latestEffectiveLiveSpeedMph
        val preview = RadarAppState.carVerticalAnchorPreview.value
        var activePreviewPct: Float? = null
        var effectiveAnchorPct = anchorPctNow
        if (preview != null) {
            val shouldCancel = CarVerticalAnchorPreviewState.shouldCancelImmediate(
                liveSpeedMph = speedNow,
                mapHeadingUp = mapHeadingUpNow,
                isFollowLocked = followLockedNow,
                isOverviewMode = overviewModeNow,
                hasCompletedTripSummary = latestTripCompleted
            )
            val totalDurationMs = preview.totalDurationMs
            val elapsedMs = nowUptimeMs - preview.startedAtUptimeMs
            if (shouldCancel || totalDurationMs <= 0L || elapsedMs >= totalDurationMs) {
                RadarAppState.clearCarVerticalAnchorPreview()
            } else {
                val evaluatedPct = preview.evaluatePreviewAnchorPct(
                    nowUptimeMs = nowUptimeMs,
                    restAnchorPct = 50f
                )
                if (evaluatedPct != null && evaluatedPct.isFinite()) {
                    activePreviewPct = evaluatedPct
                    effectiveAnchorPct = preview.targetAnchorPct
                } else if (nowUptimeMs >= preview.startedAtUptimeMs) {
                    RadarAppState.clearCarVerticalAnchorPreview()
                }
            }
        }
        if (!mapHeadingUpNow || !followLockedNow || overviewModeNow) {
            phoneCameraOffsetInterpolator.resetImmediate(CameraFocalOffsetPx(0, 0))
            return 0
        }
        val canvasH = mapView.height.takeIf { it > 0 } ?: mapCanvasHeightPx
        if (canvasH <= 0) return 0
        val phoneDensity = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val (safeTopPx, safeBottomPx) = computePhoneSafeVerticalCorridorInsetsPx(
            canvasHeightPx = canvasH,
            density = phoneDensity,
            hasThemeSelector = latestHasThemeSelector,
            recenterBottomPaddingDp = latestRecenterBottomPaddingDp
        )
        val prevStat = phoneStationaryLatchedHolder[0]
        val nextStat = AutoViewportMetrics.resolveStationaryCameraStateWithHysteresis(
            speedMph = speedNow,
            previousIsStationary = prevStat,
            isCompactLowDpi = false
        )
        phoneStationaryLatchedHolder[0] = nextStat
        if (phoneStationaryState != nextStat) {
            phoneStationaryState = nextStat
        }
        val targetOffsetYPx = resolvePhoneMapVerticalOffsetYPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            isOverviewMode = false,
            canvasHeightPx = canvasH,
            aaCarVerticalAnchorPct = effectiveAnchorPct,
            safeTopInsetPx = safeTopPx,
            safeBottomInsetPx = safeBottomPx,
            liveSpeedMph = speedNow,
            previousIsStationary = prevStat,
            previewAnchorPct = activePreviewPct
        )
        val immediate = forceImmediate ||
            activePreviewPct != null ||
            lastAppliedPhoneOffsetYHolder[0] == Int.MIN_VALUE
        return phoneCameraOffsetInterpolator.updateTarget(
            target = CameraFocalOffsetPx(offsetX = 0, offsetY = targetOffsetYPx),
            nowUptimeMs = nowUptimeMs,
            immediate = immediate
        ).offsetY
    }

    fun applyPhoneMapRotationAndVerticalOffset(
        headingDeg: Float,
        mapHeadingUpNow: Boolean,
        followLockedNow: Boolean,
        overviewModeNow: Boolean,
        anchorPctNow: Int,
        nowUptimeMs: Long = SystemClock.uptimeMillis(),
        forceImmediate: Boolean = false
    ): Boolean {
        val desiredOrientationDeg = when {
            overviewModeNow || !mapHeadingUpNow -> 0f
            followLockedNow -> -HeadingSmoother.normalizeDegrees(headingDeg)
            else -> lastAppliedPhoneMapOrientHolder[0]
        }
        var mutated = false
        if (abs(lastAppliedPhoneMapOrientHolder[0] - desiredOrientationDeg) > 0.05f ||
            abs(mapView.mapOrientation - desiredOrientationDeg) > 0.05f
        ) {
            lastAppliedPhoneMapOrientHolder[0] = desiredOrientationDeg
            mapView.setMapOrientation(desiredOrientationDeg)
            mutated = true
        }
        // Strictly AFTER map rotation is applied:
        if (!mapHeadingUpNow || !followLockedNow || overviewModeNow) {
            if (resetPhoneMapCenterOffsetImmediate()) {
                mutated = true
            }
            return mutated
        }
        val offsetYPx = resolveSampledPhoneVerticalOffsetYPx(
            mapHeadingUpNow = mapHeadingUpNow,
            followLockedNow = followLockedNow,
            overviewModeNow = overviewModeNow,
            anchorPctNow = anchorPctNow,
            nowUptimeMs = nowUptimeMs,
            forceImmediate = forceImmediate
        )
        if (lastAppliedPhoneOffsetYHolder[0] != offsetYPx) {
            lastAppliedPhoneOffsetYHolder[0] = offsetYPx
            mapView.setMapCenterOffset(0, offsetYPx)
            mutated = true
        }
        return mutated
    }

    val routeSetSignature = remember(activeDestination?.placeId, routeAlternatives, routePoints) {
        buildString {
            append(activeDestination?.placeId.orEmpty())
            append('|')
            append(routeAlternatives.size)
            routeAlternatives.forEach { plan ->
                append(':')
                append(plan.totalDistanceMeters)
                append('_')
                append(plan.totalDurationSeconds)
                append('_')
                append(plan.points.size)
                plan.points.firstOrNull()?.let { pt ->
                    append('_').append((pt.lat * 10_000.0).roundToInt())
                        .append(',').append((pt.lng * 10_000.0).roundToInt())
                }
                plan.points.getOrNull(plan.points.size / 2)?.let { pt ->
                    append('_').append((pt.lat * 10_000.0).roundToInt())
                        .append(',').append((pt.lng * 10_000.0).roundToInt())
                }
                plan.points.lastOrNull()?.let { pt ->
                    append('_').append((pt.lat * 10_000.0).roundToInt())
                        .append(',').append((pt.lng * 10_000.0).roundToInt())
                }
            }
            if (routeAlternatives.isEmpty()) {
                append("|pts=")
                append(routePoints.size)
                routePoints.firstOrNull()?.let { pt ->
                    append('_').append((pt.lat * 10_000.0).roundToInt())
                        .append(',').append((pt.lng * 10_000.0).roundToInt())
                }
                routePoints.getOrNull(routePoints.size / 2)?.let { pt ->
                    append('_').append((pt.lat * 10_000.0).roundToInt())
                        .append(',').append((pt.lng * 10_000.0).roundToInt())
                }
                routePoints.lastOrNull()?.let { pt ->
                    append('_').append((pt.lat * 10_000.0).roundToInt())
                        .append(',').append((pt.lng * 10_000.0).roundToInt())
                }
            }
        }
    }

    // Track user pan/zoom gestures so we only show "Fit Route / Recenter" when the user moves the map
    DisposableEffect(mapView) {
        fun refreshAwakeInteractionWindow() {
            if (latestIsAndroidAutoProjecting && latestShouldKeepMapActive) {
                val now = maxOf(SystemClock.elapsedRealtime(), phoneMapInteractionClockMs).coerceAtLeast(1L)
                if (now - lastPhoneMapInteractionAtMs >= 1_000L) {
                    lastPhoneMapInteractionAtMs = now
                    phoneMapInteractionClockMs = now
                }
            }
        }
        mapView.setOnTouchListener { _, motionEvent ->
            when (motionEvent?.actionMasked) {
                MotionEvent.ACTION_DOWN,
                MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_MOVE -> isTouchGestureActive.set(true)
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> isTouchGestureActive.set(false)
            }
            false
        }
        val listener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                if (isTouchGestureActive.get() || !isProgrammaticCameraMoveActive()) {
                    if (isTouchGestureActive.get()) {
                        programmaticAnimUntilUptimeMs.set(0L)
                        runCatching { mapView.controller.stopAnimation(false) }
                    }
                    isUserPanned = true
                    resetPhoneMapCenterOffsetImmediate()
                    refreshAwakeInteractionWindow()
                }
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean {
                val zoomLevel = event?.zoomLevel ?: mapView.zoomLevelDouble
                val nextScale = resolvePhoneCarOverviewScale(zoomLevel)
                if (phoneCarOverviewScale != nextScale) {
                    phoneCarOverviewScale = nextScale
                }
                if (isTouchGestureActive.get() || !isProgrammaticCameraMoveActive()) {
                    if (isTouchGestureActive.get()) {
                        programmaticAnimUntilUptimeMs.set(0L)
                        runCatching { mapView.controller.stopAnimation(false) }
                    }
                    isUserPanned = true
                    resetPhoneMapCenterOffsetImmediate()
                    refreshAwakeInteractionWindow()
                }
                return false
            }
        }
        mapView.addMapListener(listener)
        onDispose {
            isTouchGestureActive.set(false)
            programmaticMoveDepth.set(0)
            programmaticAnimUntilUptimeMs.set(0L)
            mapView.setOnTouchListener(null)
            mapView.removeMapListener(listener)
        }
    }

    // Sync map rotation first, then vertical map-center offset strictly after rotation across
    // Heading-Up / Follow-Lock / Pan / Overview / Car-Anchor / viewport-height transitions.
    LaunchedEffect(
        mapView,
        shouldKeepMapActive,
        settings.mapHeadingUp,
        aaCarVerticalAnchorPct,
        isFollowLocked,
        isOverviewMode,
        mapCanvasHeightPx,
        recenterBottomPadding,
        phoneStationaryState,
        carVerticalAnchorPreview
    ) {
        if (!shouldKeepMapActive) {
            if (!isFollowLocked || isOverviewMode || !settings.mapHeadingUp) {
                if (isOverviewMode || !settings.mapHeadingUp) {
                    lastAppliedPhoneMapOrientHolder[0] = 0f
                    mapView.setMapOrientation(0f)
                }
                // Strictly AFTER map rotation is applied:
                resetPhoneMapCenterOffsetImmediate()
            }
            phoneCameraOffsetInterpolator.clearForSurfaceRelease()
            return@LaunchedEffect
        }
        val initialUptimeMs = SystemClock.uptimeMillis()
        val currentHeading = headingSession.currentHeadingDeg
            ?: latestCurrentLocation?.takeIf { it.hasBearing() }?.bearing
            ?: 0f
        beginProgrammaticCameraStep()
        val changed = applyPhoneMapRotationAndVerticalOffset(
            headingDeg = currentHeading,
            mapHeadingUpNow = settings.mapHeadingUp,
            followLockedNow = isFollowLocked,
            overviewModeNow = isOverviewMode,
            anchorPctNow = aaCarVerticalAnchorPct,
            nowUptimeMs = initialUptimeMs
        )
        if (changed) {
            if (isFollowLocked &&
                !isTouchGestureActive.get() &&
                initialUptimeMs >= programmaticAnimUntilUptimeMs.get()
            ) {
                val targetGeo = latestCurrentLocation?.let { loc ->
                    GeoPoint(loc.latitude, loc.longitude).also { lastPhoneFollowCenterHolder[0] = it }
                } ?: lastPhoneFollowCenterHolder[0]
                mapView.controller.setCenter(targetGeo)
            }
            mapView.invalidate()
        }
        endProgrammaticCameraStepOnNextPost()

        while (latestShouldKeepMapActive) {
            val checkUptimeMs = SystemClock.uptimeMillis()
            val previewActive = RadarAppState.carVerticalAnchorPreview.value != null
            val glideActive = phoneCameraOffsetInterpolator.isAnimating(checkUptimeMs)
            if (!previewActive && !glideActive) {
                break
            }
            withFrameNanos { }
            if (!latestShouldKeepMapActive) break
            val frameUptimeMs = SystemClock.uptimeMillis()
            val frameHeading = headingSession.currentHeadingDeg
                ?: latestCurrentLocation?.takeIf { it.hasBearing() }?.bearing
                ?: 0f
            val followNow = latestMapHeadingUp && latestIsFollowLocked && !latestIsOverviewMode
            if (!followNow) {
                beginProgrammaticCameraStep()
                val resetChanged = applyPhoneMapRotationAndVerticalOffset(
                    headingDeg = frameHeading,
                    mapHeadingUpNow = latestMapHeadingUp,
                    followLockedNow = latestIsFollowLocked,
                    overviewModeNow = latestIsOverviewMode,
                    anchorPctNow = latestAaCarVerticalAnchorPct,
                    nowUptimeMs = frameUptimeMs
                )
                if (resetChanged) {
                    mapView.invalidate()
                }
                endProgrammaticCameraStepOnNextPost()
                break
            }
            if (!isTouchGestureActive.get()) {
                beginProgrammaticCameraStep()
                val stepChanged = applyPhoneMapRotationAndVerticalOffset(
                    headingDeg = frameHeading,
                    mapHeadingUpNow = true,
                    followLockedNow = true,
                    overviewModeNow = false,
                    anchorPctNow = latestAaCarVerticalAnchorPct,
                    nowUptimeMs = frameUptimeMs
                )
                if (stepChanged) {
                    if (frameUptimeMs >= programmaticAnimUntilUptimeMs.get()) {
                        val targetGeo = latestCurrentLocation?.let { loc ->
                            GeoPoint(loc.latitude, loc.longitude).also { lastPhoneFollowCenterHolder[0] = it }
                        } ?: lastPhoneFollowCenterHolder[0]
                        mapView.controller.setCenter(targetGeo)
                    }
                    mapView.invalidate()
                }
                endProgrammaticCameraStepOnNextPost()
            }
        }
    }

    // Lifecycle binding for osmdroid MapView with unified active gating
    DisposableEffect(lifecycleOwner, mapView) {
        isLifecycleResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isLifecycleResumed = true
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY -> isLifecycleResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            parkedPinMarker?.let { marker ->
                runCatching { marker.closeInfoWindow() }
                marker.setOnMarkerClickListener(null)
                marker.setInfoWindow(null)
                marker.relatedObject = null
                mapView.overlays.remove(marker)
            }
            parkedPinMarker = null
            parkedPinDrawableCache = null
            carMarker?.let { marker ->
                runCatching { marker.closeInfoWindow() }
                marker.setOnMarkerClickListener(null)
                marker.setInfoWindow(null)
                marker.relatedObject = null
                mapView.overlays.remove(marker)
            }
            carMarker = null
            carAvatarCacheState.clear()
            routeOverlays.forEach { mapView.overlays.remove(it) }
            routeOverlays.clear()
            lastRouteOverlaySignatureHolder[0] = null
            routeGeometryCleanCache.clear()
            breadcrumbOverlays.forEach { mapView.overlays.remove(it) }
            breadcrumbOverlays.clear()
            lastBreadcrumbSignature = null
            roadControlPoolState.dispose(mapView)
            sabrePoolState.dispose(mapView)
            cameraPoolState.dispose(mapView)
            cameraMergeMemo.clear()
            labelsTileOverlay?.let { existing ->
                runCatching { existing.onDetach(mapView) }
                mapView.overlays.remove(existing)
            }
            labelsTileOverlay = null
            phoneCameraOffsetInterpolator.clearForSurfaceRelease()
            phoneStationaryLatchedHolder[0] = null
            mapView.overlays.clear()
            runCatching { mapView.setUseDataConnection(false) }
            runCatching { mapView.onPause() }
            runCatching { mapView.onDetach() }
        }
    }

    // Pause/resume osmdroid MapView cleanly via the unified shouldKeepMapActive gate
    LaunchedEffect(mapView, shouldKeepMapActive) {
        if (!shouldKeepMapActive) {
            headingSession.reset()
            previousLocation = null
            carAvatarCacheState.resetPose()
            lastRouteOverlaySignatureHolder[0] = null
            lastBreadcrumbSignature = null
            roadControlPoolState.lastSignature = null
            sabrePoolState.lastSignature = null
            cameraPoolState.lastSignature = null
            cameraMergeMemo.clear()
            phoneCameraOffsetInterpolator.clearForSurfaceRelease()
            runCatching {
                mapView.setUseDataConnection(false)
                mapView.onPause()
            }
        } else {
            val snapLoc = latestCurrentLocation
            if (snapLoc != null) {
                val snapGeo = GeoPoint(snapLoc.latitude, snapLoc.longitude)
                lastPhoneFollowCenterHolder[0] = snapGeo
                val snapHeading = if (snapLoc.hasBearing()) {
                    HeadingSmoother.normalizeDegrees(snapLoc.bearing)
                } else {
                    headingSession.currentHeadingDeg ?: 0f
                }
                carMarker?.let { marker ->
                    marker.position = snapGeo
                    if (snapLoc.hasBearing()) {
                        marker.rotation = -snapHeading
                    }
                }
                if (latestIsFollowLocked && initialIdleCentered) {
                    beginProgrammaticCameraStep()
                    applyPhoneMapRotationAndVerticalOffset(
                        headingDeg = snapHeading,
                        mapHeadingUpNow = latestMapHeadingUp,
                        followLockedNow = true,
                        overviewModeNow = false,
                        anchorPctNow = latestAaCarVerticalAnchorPct,
                        forceImmediate = true
                    )
                    mapView.controller.setCenter(snapGeo)
                    endProgrammaticCameraStepOnNextPost()
                }
            }
            phoneCarOverviewScale = resolvePhoneCarOverviewScale(mapView.zoomLevelDouble)
            runCatching {
                mapView.setUseDataConnection(true)
                mapView.onResume()
                mapView.invalidate()
            }
        }
    }

    // Apply dark/light base tile stack and refresh live on TomTom key updates (never clearing disk cache)
    LaunchedEffect(mapView, useDarkMap, viewTheme, shouldKeepMapActive, tomTomKeyRevision) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val nextTheme = useDarkMap to viewTheme
        val themeChanged = lastAppliedTileTheme != nextTheme
        val keyChanged = lastAppliedKeyRevision != tomTomKeyRevision
        if (themeChanged || keyChanged) {
            applyTileStackToMapView(
                mapView = mapView,
                context = context,
                useDarkMap = useDarkMap,
                viewTheme = viewTheme,
                existingLabelsOverlay = labelsTileOverlay,
                clearCache = themeChanged && lastAppliedTileTheme != null,
                forceTileSourceRefresh = keyChanged,
                onLabelsOverlayUpdated = { labelsTileOverlay = it }
            )
            lastAppliedTileTheme = nextTheme
            lastAppliedKeyRevision = tomTomKeyRevision
        }
    }

    val ambientWeather by RadarAppState.ambientWeather.collectAsStateWithLifecycle()

    // Render shared top-down vehicle avatar puck (matching model, paint, stripes, headlights & DR badge)
    val vehicleHeadlightsOn = remember(
        shouldKeepMapActive,
        settings.machEHeadlightMode,
        settings.headlightSolarOffsetMinutes,
        useDarkMap,
        currentLocation?.latitude,
        currentLocation?.longitude,
        settings.lastValidGpsLat,
        settings.lastValidGpsLng,
        ambientWeather?.isPrecipitating
    ) {
        if (!shouldKeepMapActive) {
            false
        } else {
            MachEHeadlightController.shouldEnableHeadlights(
                mode = settings.machEHeadlightMode,
                offsetMinutes = settings.headlightSolarOffsetMinutes,
                location = currentLocation,
                carIsDarkMode = useDarkMap,
                persistedLatitude = settings.lastValidGpsLat,
                persistedLongitude = settings.lastValidGpsLng,
                isPrecipitating = ambientWeather?.isPrecipitating == true
            )
        }
    }

    val activeRadarAlert by RadarAppState.activeRadarAlert.collectAsStateWithLifecycle()
    val activeThreatUiState by RadarAppState.activeThreatUiState.collectAsStateWithLifecycle()
    val bandDashboard by RadarAppState.bandDashboardState.collectAsStateWithLifecycle()
    val banditModeEnabled by RadarAppState.banditModeEnabled.collectAsStateWithLifecycle()
    val banditCarAvatarEnabled by RadarAppState.banditCarAvatarEnabled.collectAsStateWithLifecycle()
    val banditAlertFlashesEnabled by RadarAppState.banditAlertFlashesEnabled.collectAsStateWithLifecycle()
    val driverMode by RadarAppState.driverMode.collectAsStateWithLifecycle()
    val cockpitThemeState by RadarAppState.cockpitThemeState.collectAsStateWithLifecycle()
    val pitWallPreferences by RadarAppState.pitWallPreferences.collectAsStateWithLifecycle()
    val runtimeTheme = remember(driverMode, banditModeEnabled, cockpitThemeState, pitWallPreferences) {
        com.example.theme.RuntimeThemeResolver.resolve(
            driverMode = driverMode,
            banditModeEnabled = banditModeEnabled,
            themeState = cockpitThemeState,
            pitWallPreferences = pitWallPreferences
        )
    }

    var alertClockEpochMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isRouteInProgress, shouldKeepMapActive) {
        if (!isRouteInProgress || !shouldKeepMapActive) return@LaunchedEffect
        alertClockEpochMs = System.currentTimeMillis()
        while (true) {
            delay(PhoneNavigateMapAlertFilter.FRESHNESS_TICK_INTERVAL_MS)
            alertClockEpochMs = System.currentTimeMillis()
        }
    }
    val currentCarPoint = remember(currentLocation?.latitude, currentLocation?.longitude) {
        currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
    }
    val currentCarHeadingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        ?: headingSession.currentHeadingDeg?.toDouble()
    val cachedRouteProjectionHolder = remember { arrayOfNulls<RouteProjectionCache>(1) }
    val routeProjection = remember(shouldKeepMapActive, routePoints) {
        if (!shouldKeepMapActive) {
            null
        } else if (routePoints.size < 2) {
            cachedRouteProjectionHolder[0] = null
            null
        } else {
            val sig = RouteProjectionCache.computeRouteSignature(routePoints)
            val existing = cachedRouteProjectionHolder[0]
            if (existing != null && existing.routeSignature == sig && existing.route.size == routePoints.size) {
                existing
            } else {
                RouteProjectionCache(route = routePoints, routeSignature = sig).also {
                    cachedRouteProjectionHolder[0] = it
                }
            }
        }
    }
    val filteredPhoneMapAlerts = remember(
        shouldKeepMapActive,
        isRouteInProgress,
        sabreAlerts,
        currentCarPoint,
        currentCarHeadingDeg,
        routePoints,
        routeProjection,
        alertClockEpochMs
    ) {
        if (!shouldKeepMapActive || !isRouteInProgress) {
            emptyList()
        } else {
            PhoneNavigateMapAlertFilter.filterActiveRouteAlerts(
                isRouteInProgress = true,
                alerts = sabreAlerts,
                carPoint = currentCarPoint,
                carHeadingDeg = currentCarHeadingDeg,
                routePoints = routePoints,
                nowEpochMs = alertClockEpochMs,
                routeProjection = routeProjection
            )
        }
    }
    val cameraMergeNowMs = remember(shouldKeepMapActive, liveCarTickSec) {
        if (shouldKeepMapActive) System.currentTimeMillis() else 0L
    }
    val effectivePromotedRlcCameras = remember(
        shouldKeepMapActive,
        trafficCameras,
        promotedRlcCameras
    ) {
        if (!shouldKeepMapActive) {
            emptyList()
        } else {
            resolveEffectivePhonePromotedRlcCameras(
                trafficCameras = trafficCameras,
                promotedRlcCameras = promotedRlcCameras
            )
        }
    }
    val preMergedBaseCameras = remember(
        shouldKeepMapActive,
        isRouteInProgress,
        settings.speedCameraAlertsEnabled,
        settings.redLightCameraAlertsEnabled,
        trafficCameras,
        detectorGpsPois,
        effectivePromotedRlcCameras,
        cameraMergeNowMs
    ) {
        if (!shouldKeepMapActive ||
            !isRouteInProgress ||
            (!settings.speedCameraAlertsEnabled && !settings.redLightCameraAlertsEnabled)
        ) {
            emptyList()
        } else {
            cameraMergeMemo.resolveMergedBase(
                trafficCameras = trafficCameras,
                detectorGpsPois = detectorGpsPois,
                effectivePromoted = effectivePromotedRlcCameras,
                nowMs = cameraMergeNowMs
            )
        }
    }
    val preMergedLiveCamerasForRlc = remember(
        shouldKeepMapActive,
        isRouteInProgress,
        settings.redLightCameraAlertsEnabled,
        trafficCameras,
        detectorGpsPois,
        effectivePromotedRlcCameras,
        filteredPhoneMapAlerts,
        cameraMergeNowMs
    ) {
        if (!shouldKeepMapActive || !isRouteInProgress || !settings.redLightCameraAlertsEnabled) {
            emptyList()
        } else {
            cameraMergeMemo.resolveMergedWithLive(
                trafficCameras = trafficCameras,
                detectorGpsPois = detectorGpsPois,
                effectivePromoted = effectivePromotedRlcCameras,
                liveSabreAlerts = filteredPhoneMapAlerts,
                nowMs = cameraMergeNowMs
            )
        }
    }
    val activePhoneRlcCameras = remember(
        shouldKeepMapActive,
        isRouteInProgress,
        settings.redLightCameraAlertsEnabled,
        preMergedLiveCamerasForRlc,
        currentCarPoint,
        currentCarHeadingDeg,
        routePoints,
        routeProjection
    ) {
        if (!shouldKeepMapActive || !isRouteInProgress || !settings.redLightCameraAlertsEnabled) {
            emptyList()
        } else {
            resolvePhoneActiveRlcCamerasForRoadControlFilter(
                trafficCameras = trafficCameras,
                detectorGpsPois = detectorGpsPois,
                filteredSabreAlerts = filteredPhoneMapAlerts,
                redLightCamEnabled = true,
                carPoint = currentCarPoint,
                carHeadingDeg = currentCarHeadingDeg,
                routePoints = routePoints,
                promotedRlcCameras = promotedRlcCameras,
                routeProjection = routeProjection,
                preMergedCameras = preMergedLiveCamerasForRlc
            )
        }
    }

    val avatarAppearance = remember(settings) { settings.toVehicleAvatarAppearance() }
    val activeMapIconScale = activeVehicleProfile.effectiveMapIconScale()
    val convertibleTopDown = remember(avatarAppearance, ambientWeather) {
        avatarAppearance.isConvertibleTopDown(ambientWeather)
    }
    val hasLiveBogeyOrPoliceAlert = remember(
        shouldKeepMapActive,
        isRouteInProgress,
        activeRadarAlert,
        activeThreatUiState,
        bandDashboard,
        filteredPhoneMapAlerts
    ) {
        if (!shouldKeepMapActive || !isRouteInProgress) {
            false
        } else {
            MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
                activeRadarAlert = activeRadarAlert,
                bandDashboard = bandDashboard,
                sabreAlerts = filteredPhoneMapAlerts,
                activeThreatUiState = activeThreatUiState
            )
        }
    }
    val quantizedTelemetryLongGFlow = remember {
        RadarAppState.telemetryGaugeState
            .map { state ->
                quantizePhoneLongitudinalG(
                    TelemetryRenderDataHub.sanitizeAxisG(state.currentLongitudinalG.toFloat())
                )
            }
            .distinctUntilChanged()
    }
    val quantizedTelemetryLongG by quantizedTelemetryLongGFlow.collectAsStateWithLifecycle(initialValue = 0f)
    val liveLongitudinalG = remember(quantizedTelemetryLongG, liveCarTickSec) {
        if (TelemetryRenderDataHub.lastGUpdateMs > 0L) {
            quantizePhoneLongitudinalG(
                TelemetryRenderDataHub.sanitizeAxisG(TelemetryRenderDataHub.liveLongG)
            )
        } else {
            quantizedTelemetryLongG
        }
    }
    val hasLiveReactiveAlert = remember(
        shouldKeepMapActive,
        isRouteInProgress,
        activeRadarAlert,
        activeThreatUiState,
        bandDashboard,
        filteredPhoneMapAlerts
    ) {
        if (!shouldKeepMapActive || !isRouteInProgress) {
            false
        } else {
            ReactiveAvatarEffectsState.hasActiveBogeyOrSabreAlert(
                activeRadarAlert = activeRadarAlert,
                bandDashboard = bandDashboard,
                sabreAlerts = filteredPhoneMapAlerts,
                activeThreatUiState = activeThreatUiState
            )
        }
    }
    val alertFlashesAllowed = isRouteInProgress && avatarAppearance.isAlertFlashesAllowed
    val hasActiveAlertForHalo = alertFlashesAllowed && hasLiveReactiveAlert
    val banditOverrideActive = banditModeEnabled && banditCarAvatarEnabled
    val needsLiveMysteryTicker = remember(
        avatarAppearance,
        alertFlashesAllowed,
        hasActiveAlertForHalo,
        banditOverrideActive,
        effectiveLiveSpeedMph,
        hasLiveBogeyOrPoliceAlert,
        vehicleHeadlightsOn,
        banditModeEnabled,
        banditCarAvatarEnabled,
        banditAlertFlashesEnabled,
        shouldKeepMapActive
    ) {
        shouldKeepMapActive && (
            BanditAvatarRenderState.needsAlertFlashTicker(
                banditModeEnabled = banditModeEnabled,
                banditCarAvatarEnabled = banditCarAvatarEnabled,
                banditAlertFlashesEnabled = banditAlertFlashesEnabled,
                hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
                alertFlashesAllowed = alertFlashesAllowed
            ) || (
                avatarAppearance.model == VehicleAvatarModel.MYSTERY &&
                    !banditOverrideActive &&
                    MysteryAnimationFrame.needsAnimationTicker(
                        appearance = avatarAppearance,
                        speedMph = effectiveLiveSpeedMph,
                        hasLiveBogeyOrPoliceAlert = alertFlashesAllowed && hasLiveBogeyOrPoliceAlert,
                        headlightsOn = vehicleHeadlightsOn,
                        isPreviewCard = false
                    )
                ) || ReactiveAvatarEffectsState.needsAnimationTicker(
                appearance = avatarAppearance,
                speedMph = effectiveLiveSpeedMph,
                hasLiveBogeyOrPoliceAlert = hasActiveAlertForHalo,
                banditOverrideActive = banditOverrideActive
            )
            )
    }
    var mysteryPhaseTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(needsLiveMysteryTicker) {
        if (!needsLiveMysteryTicker) {
            mysteryPhaseTick = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(MysteryAnimationFrame.TICK_INTERVAL_MS)
            mysteryPhaseTick = (mysteryPhaseTick + 1) % MysteryAnimationFrame.PHASE_STEP_COUNT
        }
    }
    val liveMysteryFrame = remember(
        avatarAppearance,
        effectiveLiveSpeedMph,
        alertFlashesAllowed,
        hasLiveBogeyOrPoliceAlert,
        vehicleHeadlightsOn,
        mysteryPhaseTick
    ) {
        MysteryAnimationFrame.resolve(
            appearance = avatarAppearance,
            speedMph = effectiveLiveSpeedMph,
            hasLiveBogeyOrPoliceAlert = alertFlashesAllowed && hasLiveBogeyOrPoliceAlert,
            headlightsOn = vehicleHeadlightsOn,
            rawPhaseTick = mysteryPhaseTick,
            isPreviewCard = false
        )
    }
    val liveBanditRenderState = remember(
        banditModeEnabled,
        banditCarAvatarEnabled,
        banditAlertFlashesEnabled,
        alertFlashesAllowed,
        ambientWeather,
        hasLiveBogeyOrPoliceAlert,
        mysteryPhaseTick
    ) {
        BanditAvatarRenderState.resolve(
            banditModeEnabled = banditModeEnabled,
            banditCarAvatarEnabled = banditCarAvatarEnabled,
            banditAlertFlashesEnabled = banditAlertFlashesEnabled,
            weather = ambientWeather,
            hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
            rawPhaseTick = mysteryPhaseTick,
            alertFlashesAllowed = alertFlashesAllowed
        )
    }
    val liveReactiveEffects = remember(
        avatarAppearance,
        effectiveLiveSpeedMph,
        liveLongitudinalG,
        hasActiveAlertForHalo,
        vehicleHeadlightsOn,
        mysteryPhaseTick,
        liveBanditRenderState.isOverrideActive
    ) {
        ReactiveAvatarEffectsState.resolve(
            appearance = avatarAppearance,
            speedMph = effectiveLiveSpeedMph,
            longitudinalG = liveLongitudinalG,
            hasLiveBogeyOrPoliceAlert = hasActiveAlertForHalo,
            headlightsOn = vehicleHeadlightsOn,
            rawPhaseTick = mysteryPhaseTick,
            testEffectsOverride = false,
            banditOverrideActive = liveBanditRenderState.isOverrideActive
        )
    }

    val isPitWallWetTrack = remember(ambientWeather) {
        com.example.overlays.PitWallVehicleAvatarRenderer.isWetTrackActive(ambientWeather)
    }
    val hasPitWallBogeyOrGhostTail = remember(
        isRouteInProgress,
        activeRadarAlert,
        bandDashboard,
        activeThreatUiState
    ) {
        if (!isRouteInProgress) {
            false
        } else {
            com.example.overlays.PitWallVehicleAvatarRenderer.hasActiveBogeyOrGhostTail(
                activeRadarAlert = activeRadarAlert,
                bandDashboard = bandDashboard,
                activeThreatUiState = activeThreatUiState
            )
        }
    }
    val needsPitWallRainLightTicker = remember(
        runtimeTheme,
        isPitWallWetTrack,
        hasPitWallBogeyOrGhostTail,
        alertFlashesAllowed,
        shouldKeepMapActive
    ) {
        shouldKeepMapActive && com.example.overlays.PitWallVehicleAvatarRenderer.needsRainLightTicker(
            runtimeTheme = runtimeTheme,
            isWetTrack = isPitWallWetTrack,
            hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
            alertFlashesAllowed = alertFlashesAllowed
        )
    }
    var pitWallRainLightNowMs by remember { mutableStateOf(0L) }
    LaunchedEffect(needsPitWallRainLightTicker, hasPitWallBogeyOrGhostTail, alertFlashesAllowed, runtimeTheme.signature) {
        if (!needsPitWallRainLightTicker) {
            pitWallRainLightNowMs = 0L
            return@LaunchedEffect
        }
        val intervalMs = com.example.overlays.PitWallVehicleAvatarRenderer.rainLightTickerIntervalMs(
            hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
            alertFlashesAllowed = alertFlashesAllowed
        )
        while (true) {
            pitWallRainLightNowMs = System.currentTimeMillis()
            delay(intervalMs)
        }
    }

    val needsThemeAlertFlash = remember(runtimeTheme, hasLiveBogeyOrPoliceAlert, alertFlashesAllowed, shouldKeepMapActive) {
        shouldKeepMapActive && com.example.theme.ThemeVehicleOverlayCompositor.needsAlertFlashTicker(
            runtimeTheme = runtimeTheme,
            hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
            alertFlashesAllowed = alertFlashesAllowed
        )
    }
    var themeAlertFlashOn by remember { mutableStateOf(false) }
    LaunchedEffect(needsThemeAlertFlash, runtimeTheme.signature) {
        if (!needsThemeAlertFlash) {
            themeAlertFlashOn = false
            return@LaunchedEffect
        }
        val toggleMs = com.example.theme.ThemeVehicleOverlayCompositor.alertFlashToggleIntervalMs(runtimeTheme)
        while (true) {
            themeAlertFlashOn = !themeAlertFlashOn
            delay(toggleMs)
        }
    }

    // Foreground-only 1 Hz ticker for compact live car marker updates (stays active during Android Auto drives)
    LaunchedEffect(shouldKeepMapActive) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        liveCarTickSec++
        while (true) {
            delay(PHONE_LIVE_CAR_INTERVAL_MS)
            liveCarTickSec++
        }
    }

    val hasCurrentLocationFix = currentLocation != null
    LaunchedEffect(
        mapView,
        labelsTileOverlay,
        liveCarTickSec,
        hasCurrentLocationFix,
        avatarAppearance,
        activeMapIconScale,
        phoneCarOverviewScale,
        convertibleTopDown,
        vehicleHeadlightsOn,
        deadReckoningState.isActive,
        runtimeTheme,
        themeAlertFlashOn,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val loc = latestCurrentLocation ?: return@LaunchedEffect
        var isNewCarMarker = false
        val marker = carMarker ?: Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            isFlat = true
            setInfoWindow(null)
            mapView.overlays.add(this)
            carMarker = this
            isNewCarMarker = true
        }

        val rawBearing = when {
            loc.hasBearing() -> loc.bearing
            previousLocation != null && previousLocation!!.distanceTo(loc) >= 3f ->
                previousLocation!!.bearingTo(loc)
            else -> headingSession.currentHeadingDeg ?: 0f
        }
        val smoothedHeading = headingSession.update(
            targetDeg = rawBearing,
            speedMps = if (loc.hasSpeed()) loc.speed else 0f
        )
        previousLocation = Location(loc)
        val targetLat = loc.latitude
        val targetLng = loc.longitude
        val targetRotationDeg = -smoothedHeading

        val poseUnchanged = !isNewCarMarker &&
            carAvatarCacheState.lastStyledMarker === marker &&
            carAvatarCacheState.hasAppliedPose &&
            marker.position != null &&
            isPhoneCarPoseUnchanged(
                prevLat = carAvatarCacheState.lastAppliedLat,
                prevLng = carAvatarCacheState.lastAppliedLng,
                prevRotationDeg = carAvatarCacheState.lastAppliedRotationDeg,
                nextLat = targetLat,
                nextLng = targetLng,
                nextRotationDeg = targetRotationDeg
            )
        val poseChanged = !poseUnchanged
        if (poseChanged || carAvatarCacheState.lastExclusionOverlay !== labelsTileOverlay) {
            (labelsTileOverlay as? TomTomVectorLabelOverlay)?.updateVehicleAvatarExclusion(
                location = LatLngPoint(targetLat, targetLng),
                radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
            )
            carAvatarCacheState.lastExclusionOverlay = labelsTileOverlay
        }
        if (poseChanged) {
            val existingPos = marker.position
            if (isNewCarMarker || existingPos == null) {
                marker.position = GeoPoint(targetLat, targetLng)
            } else {
                existingPos.setCoords(targetLat, targetLng)
            }
            marker.rotation = targetRotationDeg
            carAvatarCacheState.hasAppliedPose = true
            carAvatarCacheState.lastAppliedLat = targetLat
            carAvatarCacheState.lastAppliedLng = targetLng
            carAvatarCacheState.lastAppliedRotationDeg = targetRotationDeg
        }

        // Compact ~0.65x (24-28 dp) live car icon, scaled down to 0.75x at overview zoom < 13.0
        val phoneDensity = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val normalizedCarScale = activeMapIconScale.coerceIn(0.8f, 1.3f)
        val compactCarDp = (26f * (0.85f + 0.15f * normalizedCarScale))
            .coerceIn(PHONE_COMPACT_CAR_MIN_DP, PHONE_COMPACT_CAR_MAX_DP)
        val overviewScaledCarDp = compactCarDp * phoneCarOverviewScale
        val scaledPhoneAvatarPx = (overviewScaledCarDp * phoneDensity).roundToInt().coerceAtLeast(18)

        val isPitWallVectorActive = !runtimeTheme.hasCustomVehicleArtwork &&
            runtimeTheme.isPitWallVectorAvatarActive
        val markerIdentity = System.identityHashCode(marker)
        val candidateIconKey = if (!isPitWallVectorActive) {
            PhoneCarAvatarDrawableCacheKey(
                markerIdentity = markerIdentity,
                scaledAvatarPx = scaledPhoneAvatarPx,
                densityDpi = context.resources.displayMetrics.densityDpi,
                avatarAppearance = avatarAppearance,
                convertibleTopDown = convertibleTopDown,
                vehicleHeadlightsOn = vehicleHeadlightsOn,
                isDeadReckoning = deadReckoningState.isActive,
                runtimeThemeSignature = runtimeTheme.signature,
                ambientWeather = ambientWeather,
                hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
                alertFlashesAllowed = alertFlashesAllowed,
                themeAlertFlashOn = themeAlertFlashOn,
                mysteryFrame = liveMysteryFrame,
                banditRenderState = liveBanditRenderState,
                reactiveEffects = liveReactiveEffects,
                isPitWallActive = false
            )
        } else {
            null
        }

        val canSkipIconAssignment = !isNewCarMarker &&
            !isPitWallVectorActive &&
            candidateIconKey != null &&
            carAvatarCacheState.lastStyledMarker === marker &&
            carAvatarCacheState.lastDrawableKey == candidateIconKey &&
            carAvatarCacheState.lastDrawable != null
        val iconChanged: Boolean
        if (canSkipIconAssignment) {
            iconChanged = false
        } else {
            val customThemeDrawable = com.example.theme.ThemeVehicleOverlayCompositor.resolveDrawable(
                context = context,
                runtimeTheme = runtimeTheme,
                pixelSizePx = scaledPhoneAvatarPx,
                headlightsOn = vehicleHeadlightsOn,
                weather = ambientWeather,
                hasLiveBogeyOrPoliceAlert = hasLiveBogeyOrPoliceAlert,
                alertFlashOn = themeAlertFlashOn,
                alertFlashesAllowed = alertFlashesAllowed
            )
            val pitWallDrawable = if (customThemeDrawable == null) {
                com.example.auto.CarMapOverlayRenderer.resolveEphemeralPitWallDrawable(
                    context = context,
                    runtimeTheme = runtimeTheme,
                    pixelSizePx = scaledPhoneAvatarPx,
                    headlightsOn = vehicleHeadlightsOn,
                    headlightTemp = avatarAppearance.headlightTemp,
                    isWetTrack = isPitWallWetTrack,
                    hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
                    alertFlashesAllowed = alertFlashesAllowed,
                    isBraking = liveReactiveEffects.brakeLightsActive,
                    normalizePadding = false,
                    nowMs = if (pitWallRainLightNowMs > 0L) {
                        pitWallRainLightNowMs
                    } else {
                        System.currentTimeMillis()
                    }
                )
            } else {
                null
            }
            val avatarIcon = customThemeDrawable ?: pitWallDrawable ?: MachEVehicleDrawable.createWithPixelSize(
                context = context,
                sizePx = scaledPhoneAvatarPx,
                headlightsOn = vehicleHeadlightsOn,
                model = avatarAppearance.model,
                paintColor = avatarAppearance.effectivePaintColor,
                stripeStyle = avatarAppearance.effectiveStripeStyle,
                isDeadReckoning = deadReckoningState.isActive,
                appearance = avatarAppearance,
                convertibleTopDown = convertibleTopDown,
                mysteryAnimationFrame = liveMysteryFrame,
                normalizePadding = false,
                banditRenderState = liveBanditRenderState,
                reactiveEffects = liveReactiveEffects
            )
            marker.icon = avatarIcon
            carAvatarCacheState.lastStyledMarker = marker
            if (candidateIconKey != null) {
                carAvatarCacheState.lastDrawableKey = candidateIconKey
                carAvatarCacheState.lastDrawable = avatarIcon
            } else {
                carAvatarCacheState.lastDrawableKey = null
                carAvatarCacheState.lastDrawable = null
            }
            iconChanged = true
        }

        // Ensure vehicle marker stays above route polylines and parked pin (beneath alternative callout pills)
        val overlays = mapView.overlays
        val firstPillOverlay = routeOverlays.firstOrNull { it is Marker && !it.title.isNullOrBlank() }
        val firstPillIdx = firstPillOverlay?.let { overlays.indexOf(it) } ?: -1
        val currentCarIdx = overlays.indexOf(marker)
        val zOrderChanged = shouldReorderCarMarkerToTargetSlot(
            overlayCount = overlays.size,
            currentCarIdx = currentCarIdx,
            firstRoutePillIdx = firstPillIdx
        )
        if (zOrderChanged) {
            if (currentCarIdx >= 0) {
                overlays.remove(marker)
            }
            val refreshedPillIdx = firstPillOverlay?.let { overlays.indexOf(it) } ?: -1
            if (refreshedPillIdx >= 0) {
                overlays.add(refreshedPillIdx, marker)
            } else {
                overlays.add(marker)
            }
        }

        var cameraFollowMutated = false
        if (latestIsFollowLocked &&
            !isTouchGestureActive.get() &&
            SystemClock.uptimeMillis() >= programmaticAnimUntilUptimeMs.get()
        ) {
            beginProgrammaticCameraStep()
            if (!initialIdleCentered) {
                initialIdleCentered = true
                mapView.controller.setZoom(14.2)
                phoneCarOverviewScale = resolvePhoneCarOverviewScale(14.2)
                cameraFollowMutated = true
            }
            val orientOrOffsetChanged = applyPhoneMapRotationAndVerticalOffset(
                headingDeg = smoothedHeading,
                mapHeadingUpNow = latestMapHeadingUp,
                followLockedNow = true,
                overviewModeNow = false,
                anchorPctNow = latestAaCarVerticalAnchorPct
            )
            if (cameraFollowMutated || poseChanged || orientOrOffsetChanged) {
                mapView.controller.setCenter(GeoPoint(targetLat, targetLng))
                cameraFollowMutated = true
            }
            endProgrammaticCameraStepOnNextPost()
        }
        if (isNewCarMarker || poseChanged || zOrderChanged || iconChanged || cameraFollowMutated) {
            mapView.invalidate()
        }
    }

    // Render 7-day #22D3EE breadcrumb polylines (matching Free-Drive styling/opacity)
    // whenever settings.showBreadcrumbs7Day is ON, clearing immediately when toggled OFF.
    LaunchedEffect(
        mapView,
        labelsTileOverlay,
        settings.showBreadcrumbs7Day,
        breadcrumbs7Day,
        isRouteInProgress,
        routePoints,
        viewTheme,
        hasTomTomKey,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val showBreadcrumbs = settings.showBreadcrumbs7Day
        val isSatelliteOrHybrid = viewTheme == MapViewTheme.SATELLITE && hasTomTomKey
        val activeMaskPoints = if (isRouteInProgress) routePoints else emptyList()
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val densityBucket = (density * 100f).roundToInt()
        val baseSig = CarMapOverlayRenderer.computeBreadcrumbsSignature(
            showBreadcrumbs = showBreadcrumbs,
            segments = breadcrumbs7Day,
            activeRoutePoints = activeMaskPoints,
            isSatelliteOrHybrid = isSatelliteOrHybrid
        )
        val nextSig = 31 * baseSig + densityBucket
        val backingOverlays = mapView.overlayManager.overlays()
        val allAttached = breadcrumbOverlays.all { it in backingOverlays }
        if (lastBreadcrumbSignature == nextSig && allAttached) {
            return@LaunchedEffect
        }
        lastBreadcrumbSignature = nextSig

        val hadOverlays = breadcrumbOverlays.isNotEmpty()
        if (hadOverlays) {
            backingOverlays.removeAll(breadcrumbOverlays)
            breadcrumbOverlays.clear()
        }

        if (!showBreadcrumbs || breadcrumbs7Day.isEmpty()) {
            if (hadOverlays) {
                mapView.invalidate()
            }
            return@LaunchedEffect
        }

        val visibleSegments = CarMapOverlayRenderer.filterBreadcrumbsOutsideActiveRoute(
            segments = breadcrumbs7Day,
            activeRoutePoints = activeMaskPoints
        )
        if (visibleSegments.isEmpty()) {
            if (hadOverlays) {
                mapView.invalidate()
            }
            return@LaunchedEffect
        }

        val chains = CarMapOverlayRenderer.batchSegmentsIntoChains(segments = visibleSegments)
        if (chains.isEmpty()) {
            if (hadOverlays) {
                mapView.invalidate()
            }
            return@LaunchedEffect
        }

        val minInsertIndex = labelsTileOverlay?.let { backingOverlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
        val casingColorArgb = CarMapOverlayRenderer.breadcrumbCasingColor(isSatelliteOrHybrid)
        val subSegmentTiers = ArrayList<Int>(chains.size)
        val subSegmentGeoLists = ArrayList<ArrayList<GeoPoint>>(chains.size)
        for (chain in chains) {
            // Split strictly into separate contiguous sub-segments whenever a gap exceeds
            // RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS (250 m) and smooth strictly
            // per sub-segment so no diagonal chords ever connect across blocks.
            val smoothedParts = CarMapOverlayRenderer.smoothBreadcrumbSubSegments(
                points = chain.points,
                maxGapMeters = RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS
            )
            for (part in smoothedParts) {
                if (part.size < 2) continue
                val geoPoints = ArrayList<GeoPoint>(part.size)
                for (pt in part) {
                    geoPoints.add(GeoPoint(pt.lat, pt.lng))
                }
                subSegmentTiers.add(chain.tier)
                subSegmentGeoLists.add(geoPoints)
            }
        }

        // Build dark outer contrast casings first, then #22D3EE / repeat-tier cores above them,
        // calling setInfoWindow(null) on every Polyline before a single contiguous COW addAll.
        for (i in subSegmentGeoLists.indices) {
            val geoPts = subSegmentGeoLists[i]
            if (geoPts.size < 2) continue
            val tier = subSegmentTiers[i]
            val casingWidthDp = CarMapOverlayRenderer.breadcrumbCasingWidthDpForTier(
                tripCount = tier,
                isSatelliteOrHybrid = isSatelliteOrHybrid
            )
            val casingPoly = Polyline(mapView).apply {
                setInfoWindow(null)
                setPoints(geoPts)
                outlinePaint.apply {
                    color = casingColorArgb
                    strokeWidth = casingWidthDp * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    isAntiAlias = true
                }
            }
            breadcrumbOverlays.add(casingPoly)
        }
        for (i in subSegmentGeoLists.indices) {
            val geoPts = subSegmentGeoLists[i]
            if (geoPts.size < 2) continue
            val tier = subSegmentTiers[i]
            val colorArgb = if (tier <= 1) {
                PHONE_BREADCRUMB_PRIMARY_COLOR_ARGB
            } else {
                CarMapOverlayRenderer.breadcrumbColorForTier(
                    tripCount = tier,
                    isSatelliteOrHybrid = isSatelliteOrHybrid
                )
            }
            val widthDp = CarMapOverlayRenderer.breadcrumbWidthDpForTier(
                tripCount = tier,
                isSatelliteOrHybrid = isSatelliteOrHybrid
            )
            val corePoly = Polyline(mapView).apply {
                setInfoWindow(null)
                setPoints(geoPts)
                outlinePaint.apply {
                    color = colorArgb
                    strokeWidth = widthDp * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    isAntiAlias = true
                }
            }
            breadcrumbOverlays.add(corePoly)
        }
        if (breadcrumbOverlays.isNotEmpty()) {
            backingOverlays.addAll(
                minInsertIndex.coerceIn(0, backingOverlays.size),
                breadcrumbOverlays
            )
        }
        mapView.invalidate()
    }

    // Render adaptive Canvas-drawn Parked Car Pin marker (suppressed on Phone Map UI within 120 ft / 36.6 m of Home;
    // underlying persisted ParkedVehiclePin and cold-start DR remain untouched).
    LaunchedEffect(mapView, parkedVehiclePin, homeCoordinate, homeEntranceCoordinate, shouldKeepMapActive) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val rawValidPin = parkedVehiclePin?.takeIf { it.isValid() }
        val suppressedAtHome = rawValidPin != null && isPointWithinPhoneHomeSuppressRadius(
            lat = rawValidPin.lat,
            lon = rawValidPin.lon,
            homeCoordinate = homeCoordinate,
            homeEntranceCoordinate = homeEntranceCoordinate
        )
        val validPin = if (suppressedAtHome) null else rawValidPin
        if (validPin == null) {
            parkedPinMarker?.let { existing ->
                runCatching { existing.closeInfoWindow() }
                existing.setOnMarkerClickListener(null)
                existing.setInfoWindow(null)
                existing.relatedObject = null
                mapView.overlays.remove(existing)
                parkedPinMarker = null
                mapView.invalidate()
            }
            return@LaunchedEffect
        }

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val densityBucket = (density * 100f).roundToInt()
        val cached = parkedPinDrawableCache
        val pinDrawable = if (cached != null && cached.first == validPin.isAtHomeGarage && cached.second == densityBucket) {
            cached.third
        } else {
            createParkedCarPinDrawable(
                context = context,
                isAtHomeGarage = validPin.isAtHomeGarage,
                density = density
            ).also { created ->
                parkedPinDrawableCache = Triple(validPin.isAtHomeGarage, densityBucket, created)
            }
        }

        val marker = parkedPinMarker ?: Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            isFlat = false
            rotation = ProximityRingStyle.ICON_ROTATE_DEG
            setInfoWindow(null)
            parkedPinMarker = this
        }
        marker.position = GeoPoint(validPin.lat, validPin.lon)
        marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        marker.isFlat = false
        marker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
        marker.icon = pinDrawable
        marker.title = if (validPin.isAtHomeGarage) "Home Garage Pin" else "Parked Car"

        mapView.overlays.remove(marker)
        val carIdx = carMarker?.let { mapView.overlays.indexOf(it) } ?: -1
        if (carIdx >= 0) {
            mapView.overlays.add(carIdx, marker)
        } else {
            val firstPillOverlay = routeOverlays.firstOrNull { isRouteCalloutPill(it) }
            val pillIdx = firstPillOverlay?.let { mapView.overlays.indexOf(it) } ?: -1
            if (pillIdx >= 0) {
                mapView.overlays.add(pillIdx, marker)
            } else {
                mapView.overlays.add(marker)
            }
        }
        mapView.invalidate()
    }

    // Pan & zoom smoothly onto the saved Parked Car Pin when triggered (zoom >= 17.5)
    LaunchedEffect(mapView, focusParkedPinTrigger, parkedVehiclePin, homeCoordinate, homeEntranceCoordinate, shouldKeepMapActive) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        if (focusParkedPinTrigger <= 0 || focusParkedPinTrigger == lastHandledParkedFocusTrigger) {
            return@LaunchedEffect
        }
        val pin = parkedVehiclePin?.takeIf { it.isValid() } ?: return@LaunchedEffect
        if (isPointWithinPhoneHomeSuppressRadius(
                lat = pin.lat,
                lon = pin.lon,
                homeCoordinate = homeCoordinate,
                homeEntranceCoordinate = homeEntranceCoordinate
            )
        ) {
            lastHandledParkedFocusTrigger = focusParkedPinTrigger
            return@LaunchedEffect
        }
        lastHandledParkedFocusTrigger = focusParkedPinTrigger
        isUserPanned = true
        beginProgrammaticCameraStep(animWindowMs = 520L)
        resetPhoneMapCenterOffsetImmediate()
        val targetZoom = maxOf(mapView.zoomLevelDouble, PARKED_PIN_FOCUS_MIN_ZOOM)
        mapView.controller.animateTo(
            GeoPoint(pin.lat, pin.lon),
            targetZoom,
            420L
        )
        phoneCarOverviewScale = resolvePhoneCarOverviewScale(targetZoom)
        endProgrammaticCameraStepOnNextPost()
    }

    // Render opt-in 0.5-mile upcoming traffic light & stop sign pins ONLY while a route is actively in progress
    // using a bounded reusable Marker pool (<= 32) and keyed Drawable cache (~28 dp with #CC0F172A dark halo).
    // Co-located Traffic Light icons within 50 m of an active rendered RLC/COMBINED camera are suppressed
    // when settings.redLightCameraAlertsEnabled is ON (matching Android Auto parity).
    val isLowSpeedStopSignHold = effectiveLiveSpeedMph <= RoadControlLearningEngine.STOP_SIGN_HOLD_LOW_SPEED_MAX_MPH
    LaunchedEffect(
        mapView,
        isRouteInProgress,
        settings.showRoadControlsEnabled,
        settings.redLightCameraAlertsEnabled,
        upcomingRoadControls,
        activePhoneRlcCameras,
        activeHazardIconScale,
        useDarkMap,
        currentLocation?.latitude,
        currentLocation?.longitude,
        currentLocation?.bearing,
        isLowSpeedStopSignHold,
        routePoints,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val densityBucket = (density * 100f).roundToInt()
        val normalizedScale = WzSabreMarkerDrawables.normalizeHazardIconScale(activeHazardIconScale)
        val roadControlDp = PHONE_ROAD_CONTROL_BASE_DP * (0.92f + 0.08f * normalizedScale).coerceIn(0.95f, 1.12f)
        val sizePx = (roadControlDp * density).roundToInt().coerceIn(28, 168)
        val visibleControls = roadControlPoolState.visibleControlsScratch
        val visibleAlphas = roadControlPoolState.visibleAlphasScratch
        visibleControls.clear()

        if (isRouteInProgress && settings.showRoadControlsEnabled && upcomingRoadControls.isNotEmpty()) {
            val carPoint = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
            val carHeadingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble()
                ?: headingSession.currentHeadingDeg?.toDouble()
            val rlcFilteredControls = CarMapOverlayRenderer.filterRoadControlsSuppressedByRenderedRlc(
                controls = upcomingRoadControls,
                renderedCameras = activePhoneRlcCameras,
                redLightCamEnabled = settings.redLightCameraAlertsEnabled,
                radiusMeters = CarMapOverlayRenderer.RLC_TRAFFIC_LIGHT_REPLACEMENT_RADIUS_METERS
            )
            val carRouteProgressMeters = if (carPoint != null &&
                routeProjection != null &&
                routeProjection.route.size >= 2
            ) {
                routeProjection.projectCarWindowed(carPoint)?.first
            } else {
                null
            }
            val limit = minOf(rlcFilteredControls.size, MAX_ROAD_CONTROL_MARKER_POOL_SIZE)
            for (i in 0 until limit) {
                val rc = rlcFilteredControls[i]
                if (!rc.latitude.isFinite() || !rc.longitude.isFinite()) continue
                val distToCarMeters = if (carPoint != null) {
                    AheadFilter.haversineMeters(carPoint, LatLngPoint(rc.latitude, rc.longitude))
                } else {
                    null
                }
                val signedAheadMeters = if (rc.controlType == RoadControlType.STOP_SIGN &&
                    distToCarMeters != null &&
                    distToCarMeters <= PhoneNavigateMapAlertFilter.UNDER_CAR_CLEARANCE_METERS
                ) {
                    resolvePhoneRoadControlSignedAheadMeters(
                        controlId = rc.id,
                        controlLat = rc.latitude,
                        controlLng = rc.longitude,
                        carPoint = carPoint,
                        carHeadingDeg = carHeadingDeg,
                        routePoints = routePoints,
                        routeProjection = routeProjection,
                        precomputedCarRouteProgressMeters = carRouteProgressMeters
                    )
                } else {
                    null
                }
                if (shouldPreCullPhoneRoadControlUnderCar(
                        controlType = rc.controlType,
                        distToCarMeters = distToCarMeters,
                        signedAheadMeters = signedAheadMeters,
                        liveSpeedMph = latestEffectiveLiveSpeedMph
                    )
                ) {
                    continue
                }
                val fadeAlpha = resolvePhoneEventAlphaIfVisible(
                    eventLat = rc.latitude,
                    eventLng = rc.longitude,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    routeProjection = routeProjection,
                    eventKey = rc.id,
                    baseAlpha = 0.92f,
                    minVisibleAlpha = 0.01f,
                    precomputedCarRouteProgressMeters = carRouteProgressMeters,
                    precomputedDistanceToCarMeters = distToCarMeters
                ) ?: continue
                val slotIdx = visibleControls.size
                visibleControls.add(rc)
                visibleAlphas[slotIdx] = fadeAlpha
            }
        }

        var nextSig = if (isRouteInProgress && settings.showRoadControlsEnabled) 1 else 0
        nextSig = 31 * nextSig + if (settings.redLightCameraAlertsEnabled) 1 else 0
        nextSig = 31 * nextSig + if (useDarkMap) 1 else 0
        nextSig = 31 * nextSig + densityBucket
        nextSig = 31 * nextSig + sizePx
        nextSig = 31 * nextSig + visibleControls.size
        for (i in 0 until visibleControls.size) {
            val rc = visibleControls[i]
            nextSig = 31 * nextSig + rc.id.hashCode()
            nextSig = 31 * nextSig + rc.controlType.ordinal
            nextSig = 31 * nextSig + rc.source.ordinal
            nextSig = 31 * nextSig + rc.roadName.hashCode()
            nextSig = 31 * nextSig + (rc.latitude * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + (rc.longitude * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + (visibleAlphas[i] * 25f).roundToInt()
        }

        val overlays = mapView.overlays
        val afterBreadcrumbsFloor = breadcrumbOverlays.lastOrNull()
            ?.let { overlays.indexOf(it) + 1 }
            ?.coerceAtLeast(0)
            ?: 0
        val baseFloor = maxOf(
            labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
            afterBreadcrumbsFloor
        )
        var minFloor = findAfterRoutePolylinesFloor(
            overlays = overlays,
            routeOverlays = routeOverlays,
            baseFloor = baseFloor
        )
        var insertCeiling = findRoadControlInsertCeiling(
            overlays = overlays,
            sabreLayerState = sabrePoolState,
            cameraLayerState = cameraPoolState,
            routeOverlays = routeOverlays,
            parkedPinMarker = parkedPinMarker,
            carMarker = carMarker
        ).coerceAtLeast(minFloor)

        if (roadControlPoolState.lastSignature == nextSig &&
            roadControlPoolState.activeCount == visibleControls.size &&
            roadControlPoolState.areAllActiveAttached(overlays) &&
            roadControlPoolState.areAllActiveWithinRange(overlays, minFloor, insertCeiling)
        ) {
            return@LaunchedEffect
        }
        val previousActiveCount = roadControlPoolState.activeCount
        roadControlPoolState.lastSignature = nextSig

        var overlaysMutated = false
        for (i in visibleControls.size until roadControlPoolState.pool.size) {
            val unused = roadControlPoolState.pool[i]
            if (overlays.remove(unused)) {
                runCatching { unused.closeInfoWindow() }
                overlaysMutated = true
            }
        }
        minFloor = findAfterRoutePolylinesFloor(
            overlays = overlays,
            routeOverlays = routeOverlays,
            baseFloor = maxOf(
                labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
                breadcrumbOverlays.lastOrNull()?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
            )
        )
        insertCeiling = findRoadControlInsertCeiling(
            overlays = overlays,
            sabreLayerState = sabrePoolState,
            cameraLayerState = cameraPoolState,
            routeOverlays = routeOverlays,
            parkedPinMarker = parkedPinMarker,
            carMarker = carMarker
        ).coerceAtLeast(minFloor)

        for (i in 0 until visibleControls.size) {
            val rc = visibleControls[i]
            val fadeAlpha = visibleAlphas[i]
            val isUserLocked = rc.source == RoadControlSource.USER_LOCKED
            val isLearned = rc.source == RoadControlSource.LEARNED || isUserLocked
            val marker = roadControlPoolState.acquireMarker(i, mapView)
            val existingPos = marker.position
            if (existingPos == null) {
                marker.position = GeoPoint(rc.latitude, rc.longitude)
            } else if (existingPos.latitude != rc.latitude || existingPos.longitude != rc.longitude) {
                existingPos.setCoords(rc.latitude, rc.longitude)
            }
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            marker.isFlat = false
            marker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
            marker.alpha = fadeAlpha
            marker.title = rc.controlType.label
            val roadSuffix = rc.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
            marker.snippet = "${rc.source.label}$roadSuffix"

            val drawableKey = canonicalPhoneRoadControlDrawableKey(
                type = rc.controlType,
                sizePx = sizePx,
                isLearned = isLearned
            )
            if (marker.relatedObject != drawableKey) {
                marker.icon = roadControlPoolState.getOrCreateDrawable(drawableKey) {
                    createPhoneRoadControlDrawable(
                        context = context,
                        controlType = rc.controlType,
                        sizePx = sizePx,
                        isLearned = isLearned
                    )
                }
                marker.relatedObject = drawableKey
            }

            val currentIdx = overlays.indexOf(marker)
            if (currentIdx < 0) {
                overlays.add(insertCeiling.coerceIn(minFloor, overlays.size), marker)
                insertCeiling++
            } else if (currentIdx < minFloor || currentIdx >= insertCeiling) {
                overlays.removeAt(currentIdx)
                if (currentIdx < minFloor) {
                    minFloor = (minFloor - 1).coerceAtLeast(0)
                }
                val adjustedCeiling = if (currentIdx < insertCeiling) {
                    (insertCeiling - 1).coerceAtLeast(minFloor)
                } else {
                    insertCeiling
                }
                overlays.add(adjustedCeiling.coerceIn(minFloor, overlays.size), marker)
                insertCeiling = adjustedCeiling + 1
            }
            overlaysMutated = true
        }

        roadControlPoolState.activeCount = visibleControls.size
        if (overlaysMutated || previousActiveCount != visibleControls.size) {
            mapView.invalidate()
        }
    }

    // Render locally filtered WzSabre alert markers ONLY while a route is actively in progress
    // (excludes stale > 30 min, historical/heatmap, under-car <= 35 m, and passed > 150 ft markers)
    // using a bounded reusable Marker pool and keyed Drawable cache with signature gating.
    LaunchedEffect(
        mapView,
        isRouteInProgress,
        filteredPhoneMapAlerts,
        dismissedSabreAlertIds,
        activeHazardIconScale,
        useDarkMap,
        currentLocation?.latitude,
        currentLocation?.longitude,
        currentLocation?.bearing,
        routePoints,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val densityBucket = (density * 100f).roundToInt()
        val normalizedScale = WzSabreMarkerDrawables.normalizeHazardIconScale(activeHazardIconScale)
        val visibleAlerts = sabrePoolState.visibleAlertsScratch
        val visibleAlphas = sabrePoolState.visibleAlphasScratch
        val visibleDismissed = sabrePoolState.visibleDismissedScratch
        visibleAlerts.clear()

        if (isRouteInProgress && filteredPhoneMapAlerts.isNotEmpty()) {
            val carPoint = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
            val carHeadingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble()
                ?: headingSession.currentHeadingDeg?.toDouble()
            val carRouteProgressMeters = if (carPoint != null &&
                routeProjection != null &&
                routeProjection.route.size >= 2
            ) {
                routeProjection.projectCarWindowed(carPoint)?.first
            } else {
                null
            }
            val limit = minOf(filteredPhoneMapAlerts.size, MAX_SABRE_MARKER_POOL_SIZE)
            for (i in 0 until limit) {
                val alert = filteredPhoneMapAlerts[i]
                val isDismissed = alert.id in dismissedSabreAlertIds
                val baseAlpha = if (isDismissed) WzSabreMarkerDrawables.DISMISSED_MARKER_ALPHA else 1.0f
                val fadeAlpha = resolvePhoneEventAlphaIfVisible(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    routeProjection = routeProjection,
                    eventKey = alert.id,
                    baseAlpha = baseAlpha,
                    minVisibleAlpha = 0f,
                    precomputedCarRouteProgressMeters = carRouteProgressMeters
                ) ?: continue
                val slotIdx = visibleAlerts.size
                visibleAlerts.add(alert)
                visibleAlphas[slotIdx] = fadeAlpha
                visibleDismissed[slotIdx] = isDismissed
            }
        }

        var nextSig = if (isRouteInProgress) 1 else 0
        nextSig = 31 * nextSig + if (useDarkMap) 1 else 0
        nextSig = 31 * nextSig + densityBucket
        nextSig = 31 * nextSig + (normalizedScale * 100f).roundToInt()
        nextSig = 31 * nextSig + visibleAlerts.size
        for (i in 0 until visibleAlerts.size) {
            val alert = visibleAlerts[i]
            val distanceFeetBucket =
                ((alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE * 3.28084).roundToInt()) / 50
            nextSig = 31 * nextSig + alert.id.hashCode()
            nextSig = 31 * nextSig + alert.type.ordinal
            nextSig = 31 * nextSig + alert.rawSubtype.hashCode()
            nextSig = 31 * nextSig + alert.label.hashCode()
            nextSig = 31 * nextSig + if (visibleDismissed[i]) 1 else 0
            nextSig = 31 * nextSig + (alert.lat * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + (alert.lng * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + (visibleAlphas[i] * 25f).roundToInt()
            nextSig = 31 * nextSig + distanceFeetBucket
        }

        val overlays = mapView.overlays
        val afterBreadcrumbsFloor = breadcrumbOverlays.lastOrNull()
            ?.let { overlays.indexOf(it) + 1 }
            ?.coerceAtLeast(0)
            ?: 0
        val afterLabelsFloor = maxOf(
            labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
            afterBreadcrumbsFloor
        )
        val afterRoutePolylinesFloor = findAfterRoutePolylinesFloor(
            overlays = overlays,
            routeOverlays = routeOverlays,
            baseFloor = afterLabelsFloor
        )
        var afterRoadControlsFloor = (roadControlPoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(afterRoutePolylinesFloor)
        var insertCeiling = findSabreInsertCeiling(
            overlays = overlays,
            cameraLayerState = cameraPoolState,
            routeOverlays = routeOverlays,
            parkedPinMarker = parkedPinMarker,
            carMarker = carMarker
        ).coerceAtLeast(afterRoadControlsFloor)

        if (sabrePoolState.lastSignature == nextSig &&
            sabrePoolState.activeCount == visibleAlerts.size &&
            sabrePoolState.areAllActiveAttached(overlays) &&
            sabrePoolState.areAllActiveWithinRange(overlays, afterRoadControlsFloor, insertCeiling)
        ) {
            return@LaunchedEffect
        }
        val previousActiveCount = sabrePoolState.activeCount
        sabrePoolState.lastSignature = nextSig

        var overlaysMutated = false
        for (i in visibleAlerts.size until sabrePoolState.pool.size) {
            val unused = sabrePoolState.pool[i]
            if (overlays.remove(unused)) {
                runCatching { unused.closeInfoWindow() }
                overlaysMutated = true
            }
        }
        val refreshedRouteFloor = findAfterRoutePolylinesFloor(
            overlays = overlays,
            routeOverlays = routeOverlays,
            baseFloor = maxOf(
                labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
                breadcrumbOverlays.lastOrNull()?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
            )
        )
        afterRoadControlsFloor = (roadControlPoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(refreshedRouteFloor)
        insertCeiling = findSabreInsertCeiling(
            overlays = overlays,
            cameraLayerState = cameraPoolState,
            routeOverlays = routeOverlays,
            parkedPinMarker = parkedPinMarker,
            carMarker = carMarker
        ).coerceAtLeast(afterRoadControlsFloor)

        for (i in 0 until visibleAlerts.size) {
            val alert = visibleAlerts[i]
            val isDismissed = visibleDismissed[i]
            val fadeAlpha = visibleAlphas[i]
            val marker = sabrePoolState.acquireMarker(i, mapView)
            val existingPos = marker.position
            if (existingPos == null) {
                marker.position = GeoPoint(alert.lat, alert.lng)
            } else if (existingPos.latitude != alert.lat || existingPos.longitude != alert.lng) {
                existingPos.setCoords(alert.lat, alert.lng)
            }
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            marker.isFlat = false
            marker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
            marker.alpha = fadeAlpha
            marker.title = if (isDismissed) "${alert.label} (Dismissed)" else alert.label
            marker.snippet = WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)

            val sizeDp = WzSabreMarkerDrawables.recommendedSizeDpFor(
                type = alert.type,
                offCorridor = false,
                hazardIconScale = normalizedScale
            )
            val sizePx = (sizeDp * density).roundToInt().coerceIn(18, 360)
            val drawableKey = canonicalPhoneSabreDrawableKey(
                alertType = alert.type,
                isDismissed = isDismissed,
                markerSizePx = sizePx
            )
            if (marker.relatedObject != drawableKey) {
                marker.icon = sabrePoolState.getOrCreateDrawable(drawableKey) {
                    WzSabreMarkerDrawables.createMarkerDrawable(
                        context = context,
                        alertType = alert.type,
                        sizeDp = sizeDp,
                        dimmed = false,
                        hazardIconScale = normalizedScale,
                        dismissed = isDismissed
                    )
                }
                marker.relatedObject = drawableKey
            }

            val currentIdx = overlays.indexOf(marker)
            if (currentIdx < 0) {
                overlays.add(insertCeiling.coerceIn(afterRoadControlsFloor, overlays.size), marker)
                insertCeiling++
            } else if (currentIdx < afterRoadControlsFloor || currentIdx >= insertCeiling) {
                overlays.removeAt(currentIdx)
                if (currentIdx < afterRoadControlsFloor) {
                    afterRoadControlsFloor = (afterRoadControlsFloor - 1).coerceAtLeast(0)
                }
                val adjustedCeiling = if (currentIdx < insertCeiling) {
                    (insertCeiling - 1).coerceAtLeast(afterRoadControlsFloor)
                } else {
                    insertCeiling
                }
                overlays.add(adjustedCeiling.coerceIn(afterRoadControlsFloor, overlays.size), marker)
                insertCeiling = adjustedCeiling + 1
            }
            overlaysMutated = true
        }

        sabrePoolState.activeCount = visibleAlerts.size
        if (overlaysMutated || previousActiveCount != visibleAlerts.size) {
            mapView.invalidate()
        }
    }

    // Render active RLC (including MRCD-verified promoted/upgraded RLCs) and enabled cached/detector
    // TrafficCamera markers not duplicated by a co-located live WzSabre camera marker within 45 m,
    // using a bounded reusable Marker pool (<= 32) Z-ordered above road-control pins and below the
    // vehicle avatar so suppressed co-located TRAFFIC_LIGHT signals always display their RLC icon.
    LaunchedEffect(
        mapView,
        isRouteInProgress,
        settings.speedCameraAlertsEnabled,
        settings.redLightCameraAlertsEnabled,
        trafficCameras,
        promotedRlcCameras,
        detectorGpsPois,
        preMergedBaseCameras,
        activePhoneRlcCameras,
        filteredPhoneMapAlerts,
        activeHazardIconScale,
        currentLocation?.latitude,
        currentLocation?.longitude,
        currentLocation?.bearing,
        routePoints,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val densityBucket = (density * 100f).roundToInt()
        val normalizedScale = WzSabreMarkerDrawables.normalizeHazardIconScale(activeHazardIconScale)
        val sizeDp = WzSabreMarkerDrawables.recommendedCameraSizeDp(
            hazardIconScale = normalizedScale,
            offCorridor = false
        )
        val sizePx = WzSabreMarkerDrawables.recommendedCameraSizePx(
            hazardIconScale = normalizedScale,
            density = density,
            offCorridor = false
        )
        val carPoint = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble()
            ?: headingSession.currentHeadingDeg?.toDouble()

        val visibleCameras = cameraPoolState.visibleCamerasScratch
        val visibleAlphas = cameraPoolState.visibleAlphasScratch
        resolvePhoneRenderableTrafficCamerasInto(
            isRouteInProgress = isRouteInProgress,
            trafficCameras = trafficCameras,
            promotedRlcCameras = promotedRlcCameras,
            detectorGpsPois = detectorGpsPois,
            activePhoneRlcCameras = activePhoneRlcCameras,
            filteredSabreAlerts = filteredPhoneMapAlerts,
            speedCamEnabled = settings.speedCameraAlertsEnabled,
            redLightCamEnabled = settings.redLightCameraAlertsEnabled,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            routePoints = routePoints,
            dedupRadiusMeters = PHONE_CAMERA_SABRE_DEDUP_RADIUS_METERS,
            maxCount = MAX_PHONE_CAMERA_MARKER_POOL_SIZE,
            routeProjection = routeProjection,
            preMergedBase = preMergedBaseCameras,
            outCameras = visibleCameras,
            outAlphas = visibleAlphas
        )

        var nextSig = if (isRouteInProgress) 1 else 0
        nextSig = 31 * nextSig + if (settings.speedCameraAlertsEnabled) 1 else 0
        nextSig = 31 * nextSig + if (settings.redLightCameraAlertsEnabled) 1 else 0
        nextSig = 31 * nextSig + densityBucket
        nextSig = 31 * nextSig + sizePx
        nextSig = 31 * nextSig + visibleCameras.size
        for (i in 0 until visibleCameras.size) {
            val cam = visibleCameras[i]
            nextSig = 31 * nextSig + cam.id.hashCode()
            nextSig = 31 * nextSig + cam.type.ordinal
            nextSig = 31 * nextSig + if (cam.mrcdVerified) 1 else 0
            nextSig = 31 * nextSig + (cam.lat * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + (cam.lng * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + cam.roadName.hashCode()
            nextSig = 31 * nextSig + (cam.speedLimitMph ?: -1)
            nextSig = 31 * nextSig + (visibleAlphas[i] * 25f).roundToInt()
        }

        val overlays = mapView.overlays
        val afterBreadcrumbsFloor = breadcrumbOverlays.lastOrNull()
            ?.let { overlays.indexOf(it) + 1 }
            ?.coerceAtLeast(0)
            ?: 0
        val afterLabelsFloor = maxOf(
            labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
            afterBreadcrumbsFloor
        )
        val afterRoutePolylinesFloor = findAfterRoutePolylinesFloor(
            overlays = overlays,
            routeOverlays = routeOverlays,
            baseFloor = afterLabelsFloor
        )
        val afterRoadControls = (roadControlPoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(afterRoutePolylinesFloor)
        var afterSabreFloor = (sabrePoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(afterRoadControls)
        var insertCeiling = findPhoneCameraInsertCeiling(
            overlays = overlays,
            routeOverlays = routeOverlays,
            parkedPinMarker = parkedPinMarker,
            carMarker = carMarker
        ).coerceAtLeast(afterSabreFloor)

        if (cameraPoolState.lastSignature == nextSig &&
            cameraPoolState.activeCount == visibleCameras.size &&
            cameraPoolState.areAllActiveAttached(overlays) &&
            cameraPoolState.areAllActiveWithinRange(overlays, afterSabreFloor, insertCeiling)
        ) {
            return@LaunchedEffect
        }
        val previousActiveCount = cameraPoolState.activeCount
        cameraPoolState.lastSignature = nextSig

        var overlaysMutated = false
        for (i in visibleCameras.size until cameraPoolState.pool.size) {
            val unused = cameraPoolState.pool[i]
            if (overlays.remove(unused)) {
                runCatching { unused.closeInfoWindow() }
                overlaysMutated = true
            }
        }
        val refreshedRouteFloor = findAfterRoutePolylinesFloor(
            overlays = overlays,
            routeOverlays = routeOverlays,
            baseFloor = maxOf(
                labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0,
                breadcrumbOverlays.lastOrNull()?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
            )
        )
        val refreshedAfterRoadControls = (roadControlPoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(refreshedRouteFloor)
        afterSabreFloor = (sabrePoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(refreshedAfterRoadControls)
        insertCeiling = findPhoneCameraInsertCeiling(
            overlays = overlays,
            routeOverlays = routeOverlays,
            parkedPinMarker = parkedPinMarker,
            carMarker = carMarker
        ).coerceAtLeast(afterSabreFloor)

        for (i in 0 until visibleCameras.size) {
            val cam = visibleCameras[i]
            val fadeAlpha = visibleAlphas[i]
            val marker = cameraPoolState.acquireMarker(i, mapView)
            val existingPos = marker.position
            if (existingPos == null) {
                marker.position = GeoPoint(cam.lat, cam.lng)
            } else if (existingPos.latitude != cam.lat || existingPos.longitude != cam.lng) {
                existingPos.setCoords(cam.lat, cam.lng)
            }
            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            marker.isFlat = false
            marker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
            marker.alpha = fadeAlpha
            marker.title = if (cam.mrcdVerified) {
                "${cam.type.label} (MRCD Verified)"
            } else {
                cam.type.label
            }
            val limitPart = cam.speedLimitMph?.let { " • Limit $it mph" }.orEmpty()
            val roadPart = cam.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
            marker.snippet = "${cam.source}$limitPart$roadPart"

            val drawableKey = PhoneCameraDrawableCacheKey(
                cameraType = cam.type,
                mrcdVerified = cam.mrcdVerified,
                sizePx = sizePx
            )
            if (marker.relatedObject != drawableKey) {
                marker.icon = cameraPoolState.getOrCreateDrawable(drawableKey) {
                    WzSabreMarkerDrawables.createCameraMarkerDrawable(
                        context = context,
                        cameraType = cam.type,
                        sizeDp = sizeDp,
                        dimmed = false,
                        hazardIconScale = normalizedScale,
                        mrcdVerified = cam.mrcdVerified
                    )
                }
                marker.relatedObject = drawableKey
            }

            val currentIdx = overlays.indexOf(marker)
            if (currentIdx < 0) {
                overlays.add(insertCeiling.coerceIn(afterSabreFloor, overlays.size), marker)
                insertCeiling++
            } else if (currentIdx < afterSabreFloor || currentIdx >= insertCeiling) {
                overlays.removeAt(currentIdx)
                if (currentIdx < afterSabreFloor) {
                    afterSabreFloor = (afterSabreFloor - 1).coerceAtLeast(0)
                }
                val adjustedCeiling = if (currentIdx < insertCeiling) {
                    (insertCeiling - 1).coerceAtLeast(afterSabreFloor)
                } else {
                    insertCeiling
                }
                overlays.add(adjustedCeiling.coerceIn(afterSabreFloor, overlays.size), marker)
                insertCeiling = adjustedCeiling + 1
            }
            overlaysMutated = true
        }

        cameraPoolState.activeCount = visibleCameras.size
        if (overlaysMutated || previousActiveCount != visibleCameras.size) {
            mapView.invalidate()
        }
    }

    // Render layered routes (muted alternatives underneath, bold cyan + traffic active route on top),
    // Start/Destination pins, and tappable time-delta callout pills
    val activeRouteColorArgb = if (!runtimeTheme.isBanditOverride && runtimeTheme.isCustomOrNonDefaultActive) {
        runtimeTheme.routeColorArgb
    } else {
        AndroidColor.rgb(0, 229, 255)
    }

    val threatRouteSegments by RadarAppState.threatRouteSegments.collectAsStateWithLifecycle()

    LaunchedEffect(
        mapView,
        routeAlternatives,
        selectedRouteIndex,
        routePoints,
        threatRouteSegments,
        activeDestination,
        useDarkMap,
        settings.mapStyleMode,
        activeRouteColorArgb,
        hasActiveRoute,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val clampedSelectedIdx = if (routeAlternatives.isNotEmpty()) {
            selectedRouteIndex.coerceIn(0, routeAlternatives.lastIndex)
        } else {
            0
        }
        val activePlan = routeAlternatives.getOrNull(clampedSelectedIdx)
        val rawActivePts = resolvePhoneActiveRoutePoints(
            routeAlternatives = routeAlternatives,
            selectedRouteIndex = selectedRouteIndex,
            fallbackRoutePoints = routePoints
        )
        val fallbackStartPt = if (rawActivePts.isEmpty() && hasActiveRoute) {
            currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        } else {
            null
        }
        val nextRouteSig = computePhoneRouteOverlaySignature(
            rawActivePts = rawActivePts,
            routeAlternatives = routeAlternatives,
            selectedRouteIndex = selectedRouteIndex,
            threatRouteSegments = threatRouteSegments,
            isRouteOverviewMode = !tripCompleted,
            isDarkMap = useDarkMap,
            mapStyleMode = settings.mapStyleMode,
            activeDestination = activeDestination,
            density = density,
            activeRouteColorArgb = activeRouteColorArgb,
            hasActiveRoute = hasActiveRoute,
            fallbackStartPoint = fallbackStartPt
        )
        val backingOverlays = mapView.overlayManager.overlays()
        if (lastRouteOverlaySignatureHolder[0] == nextRouteSig &&
            routeOverlays.all { it in backingOverlays }
        ) {
            return@LaunchedEffect
        }
        lastRouteOverlaySignatureHolder[0] = nextRouteSig

        if (routeOverlays.isNotEmpty()) {
            backingOverlays.removeAll(routeOverlays)
            routeOverlays.clear()
        }

        val activePts = routeGeometryCleanCache.getOrClean(
            rawPoints = rawActivePts,
            minSizeToClean = 4
        )

        // 1) Muted translucent alternative routes rendered underneath the active route
        if (routeAlternatives.size > 1) {
            val altOutlineArgb = if (useDarkMap) {
                AndroidColor.argb(120, 10, 16, 28)
            } else {
                AndroidColor.argb(85, 30, 41, 59)
            }
            val altFillArgb = if (useDarkMap) {
                AndroidColor.argb(175, 134, 156, 186)
            } else {
                AndroidColor.argb(165, 100, 116, 139)
            }

            routeAlternatives.forEachIndexed { idx, altPlan ->
                if (idx == clampedSelectedIdx || altPlan.points.size < 2) return@forEachIndexed
                val cleanedAltPts = routeGeometryCleanCache.getOrClean(
                    rawPoints = altPlan.points,
                    minSizeToClean = 4
                )
                val altGeoPts = cleanedAltPts.map { GeoPoint(it.lat, it.lng) }

                val altCasing = Polyline(mapView).apply {
                    setInfoWindow(null)
                    setPoints(altGeoPts)
                    outlinePaint.apply {
                        color = altOutlineArgb
                        strokeWidth = 9.5f * density
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        isAntiAlias = true
                    }
                    setOnClickListener { _, _, _ ->
                        latestOnSelectAlternative(idx)
                        true
                    }
                }
                val altStroke = Polyline(mapView).apply {
                    setInfoWindow(null)
                    setPoints(altGeoPts)
                    outlinePaint.apply {
                        color = altFillArgb
                        strokeWidth = 6.2f * density
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        isAntiAlias = true
                    }
                    setOnClickListener { _, _, _ ->
                        latestOnSelectAlternative(idx)
                        true
                    }
                }
                routeOverlays.add(altCasing)
                routeOverlays.add(altStroke)
            }
        }

        // 2) Active / Selected route on top: dark high-contrast casing + bold electric cyan + traffic tinting
        if (activePts.size >= 2) {
            val activeGeoPts = activePts.map { GeoPoint(it.lat, it.lng) }
            val activeCasing = Polyline(mapView).apply {
                setInfoWindow(null)
                setPoints(activeGeoPts)
                outlinePaint.apply {
                    color = if (useDarkMap) {
                        AndroidColor.argb(235, 6, 14, 26)
                    } else {
                        AndroidColor.argb(220, 11, 24, 44)
                    }
                    strokeWidth = 11.5f * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    isAntiAlias = true
                }
            }
            val activePrimary = Polyline(mapView).apply {
                setInfoWindow(null)
                setPoints(activeGeoPts)
                outlinePaint.apply {
                    color = activeRouteColorArgb
                    strokeWidth = 7.2f * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    isAntiAlias = true
                }
            }
            routeOverlays.add(activeCasing)
            routeOverlays.add(activePrimary)

            // Overlay TomTom traffic congestion tinting along delayed route segments
            activePlan?.trafficSections.orEmpty().forEach { section ->
                if (section.delaySeconds < 30) return@forEach
                val startIdx = section.startPointIndex.coerceIn(0, activeGeoPts.lastIndex)
                val endIdx = section.endPointIndex.coerceIn(startIdx, activeGeoPts.lastIndex)
                if (endIdx <= startIdx) return@forEach

                val segmentGeoPts = activeGeoPts.subList(startIdx, endIdx + 1)
                val trafficTintArgb = when {
                    section.delaySeconds >= 180 -> AndroidColor.rgb(255, 59, 92)  // Heavy delay crimson
                    section.delaySeconds >= 75 -> AndroidColor.rgb(255, 145, 0)   // Moderate-heavy orange
                    else -> AndroidColor.rgb(255, 196, 0)                         // Light-moderate amber
                }
                val trafficSegment = Polyline(mapView).apply {
                    setInfoWindow(null)
                    setPoints(segmentGeoPts)
                    outlinePaint.apply {
                        color = trafficTintArgb
                        strokeWidth = 7.2f * density
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        isAntiAlias = true
                    }
                }
                routeOverlays.add(trafficSegment)
            }
        }

        // 3) Start & Destination pins
        val startPoint = activePts.firstOrNull()
            ?: currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        if (startPoint != null && hasActiveRoute) {
            val startMarker = Marker(mapView).apply {
                position = GeoPoint(startPoint.lat, startPoint.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = RouteOverviewMarkerDrawables.createStartPinDrawable(context)
                setInfoWindow(null)
            }
            routeOverlays.add(startMarker)
        }

        val endPoint = activeDestination?.let { LatLngPoint(it.lat, it.lng) }
            ?: activePts.lastOrNull()
        if (endPoint != null && hasActiveRoute) {
            val destMarker = Marker(mapView).apply {
                position = GeoPoint(endPoint.lat, endPoint.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                icon = RouteOverviewMarkerDrawables.createDestinationPinDrawable(context)
                setInfoWindow(null)
            }
            routeOverlays.add(destMarker)
        }

        // 4) Tappable Time-Delta Callout Pills placed on each alternative route's divergent point
        if (routeAlternatives.size > 1 && activePlan != null) {
            val placedCalloutPts = mutableListOf<LatLngPoint>()
            routeAlternatives.forEachIndexed { idx, altPlan ->
                if (idx == clampedSelectedIdx || altPlan.points.size < 2) return@forEachIndexed
                val anchorPt = RouteOverviewGeometry.findDivergentCalloutPoint(
                    alternativePoints = altPlan.points,
                    activePoints = activePlan.points,
                    existingCalloutPoints = placedCalloutPts
                ) ?: return@forEachIndexed
                placedCalloutPts.add(anchorPt)

                val pillModel = RouteOverviewGeometry.formatAlternativeDeltaPill(
                    altDurationSeconds = altPlan.totalDurationSeconds,
                    activeDurationSeconds = activePlan.totalDurationSeconds
                )
                val pillMarker = Marker(mapView).apply {
                    position = GeoPoint(anchorPt.lat, anchorPt.lng)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = RouteOverviewMarkerDrawables.createDeltaCalloutPillDrawable(
                        context = context,
                        pill = pillModel,
                        isDarkMap = useDarkMap
                    )
                    title = pillModel.text
                    setInfoWindow(null)
                    setOnMarkerClickListener { _, _ ->
                        latestOnSelectAlternative(idx)
                        true
                    }
                }
                routeOverlays.add(pillMarker)
            }
        }

        if (routeOverlays.isNotEmpty()) {
            backingOverlays.addAll(routeOverlays)
        }

        // Enforce strict Z-order above route polylines and beneath callout pills:
        // routePolylines < roadControls < sabreAlerts < phoneCameras < parkedPin < carMarker < calloutPills
        val firstPillOverlay = routeOverlays.firstOrNull { isRouteCalloutPill(it) }
        fun insertAboveRouteBelowPills(marker: Marker) {
            mapView.overlays.remove(marker)
            val pillIdx = firstPillOverlay?.let { mapView.overlays.indexOf(it) } ?: -1
            if (pillIdx in 0..mapView.overlays.size) {
                mapView.overlays.add(pillIdx, marker)
            } else {
                mapView.overlays.add(marker)
            }
        }
        for (i in 0 until roadControlPoolState.activeCount) {
            if (i >= roadControlPoolState.pool.size) break
            val rcMarker = roadControlPoolState.pool[i]
            if (mapView.overlays.contains(rcMarker)) {
                rcMarker.isFlat = false
                rcMarker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
                insertAboveRouteBelowPills(rcMarker)
            }
        }
        for (i in 0 until sabrePoolState.activeCount) {
            if (i >= sabrePoolState.pool.size) break
            val sabreMarker = sabrePoolState.pool[i]
            if (mapView.overlays.contains(sabreMarker)) {
                insertAboveRouteBelowPills(sabreMarker)
            }
        }
        for (i in 0 until cameraPoolState.activeCount) {
            if (i >= cameraPoolState.pool.size) break
            val camMarker = cameraPoolState.pool[i]
            if (mapView.overlays.contains(camMarker)) {
                camMarker.isFlat = false
                camMarker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
                insertAboveRouteBelowPills(camMarker)
            }
        }
        parkedPinMarker?.let { marker ->
            insertAboveRouteBelowPills(marker)
        }
        carMarker?.let { marker ->
            insertAboveRouteBelowPills(marker)
        }

        mapView.invalidate()
    }

    // Auto-fit camera bounds whenever the route set changes or the user taps "Fit Route / Recenter"
    LaunchedEffect(mapView, routeSetSignature, recenterTrigger, shouldKeepMapActive) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val originPt = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
        val combinedBounds = RouteOverviewGeometry.computeCombinedBounds(
            routes = routeAlternatives,
            fallbackRoutePoints = routePoints,
            origin = if (hasActiveRoute) originPt else null,
            destination = activeDestination
        )

        if (combinedBounds != null && hasActiveRoute) {
            isUserPanned = false
            val padded = resolvePhoneFitRouteBounds(combinedBounds)
            val bbox = BoundingBox(padded.north, padded.east, padded.south, padded.west)
            val padPx = (PHONE_FIT_ROUTE_PADDING_DP * context.resources.displayMetrics.density).roundToInt()

            fun performZoom() {
                beginProgrammaticCameraStep(animWindowMs = 500L)
                applyPhoneMapRotationAndVerticalOffset(
                    headingDeg = 0f,
                    mapHeadingUpNow = latestMapHeadingUp,
                    followLockedNow = false,
                    overviewModeNow = true,
                    anchorPctNow = latestAaCarVerticalAnchorPct
                )
                runCatching {
                    mapView.zoomToBoundingBox(bbox, true, padPx)
                }
                mapView.post {
                    phoneCarOverviewScale = resolvePhoneCarOverviewScale(mapView.zoomLevelDouble)
                }
                mapView.postDelayed({
                    phoneCarOverviewScale = resolvePhoneCarOverviewScale(mapView.zoomLevelDouble)
                }, 450L)
                endProgrammaticCameraStepOnNextPost()
            }

            if (mapView.width > 0 && mapView.height > 0) {
                performZoom()
            } else {
                suspendCancellableCoroutine<Unit> { cont ->
                    val layoutListener = object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View?,
                            left: Int,
                            top: Int,
                            right: Int,
                            bottom: Int,
                            oldLeft: Int,
                            oldTop: Int,
                            oldRight: Int,
                            oldBottom: Int
                        ) {
                            if (mapView.width > 0 && mapView.height > 0) {
                                mapView.removeOnLayoutChangeListener(this)
                                if (cont.isActive) {
                                    cont.resume(Unit)
                                }
                            }
                        }
                    }
                    cont.invokeOnCancellation {
                        mapView.removeOnLayoutChangeListener(layoutListener)
                    }
                    mapView.addOnLayoutChangeListener(layoutListener)
                    if (mapView.width > 0 && mapView.height > 0) {
                        mapView.removeOnLayoutChangeListener(layoutListener)
                        if (cont.isActive) {
                            cont.resume(Unit)
                        }
                    }
                }
                performZoom()
            }
        } else if (recenterTrigger > 0 && currentLocation != null) {
            isUserPanned = false
            val overviewNow = latestIsOverviewMode
            val resumeFollowLocked = !overviewNow
            val recenterHeading = headingSession.currentHeadingDeg
                ?: if (currentLocation.hasBearing()) HeadingSmoother.normalizeDegrees(currentLocation.bearing) else 0f
            beginProgrammaticCameraStep(animWindowMs = 460L)
            applyPhoneMapRotationAndVerticalOffset(
                headingDeg = recenterHeading,
                mapHeadingUpNow = latestMapHeadingUp,
                followLockedNow = resumeFollowLocked,
                overviewModeNow = overviewNow,
                anchorPctNow = latestAaCarVerticalAnchorPct
            )
            mapView.controller.animateTo(
                GeoPoint(currentLocation.latitude, currentLocation.longitude),
                14.5,
                380L
            )
            phoneCarOverviewScale = resolvePhoneCarOverviewScale(14.5)
            endProgrammaticCameraStepOnNextPost()
        }
    }

    val tc = RadarTheme.colors
    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("live_navigation_map")
    ) {
        AndroidView(
            factory = { mapView },
            update = { view ->
                view.clipChildren = true
                view.clipToPadding = true
                view.clipToOutline = true
            },
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { size ->
                    if (size.height > 0 && mapCanvasHeightPx != size.height) {
                        mapCanvasHeightPx = size.height
                    }
                    if (size.width > 0 && size.height > 0 && latestShouldKeepMapActive) {
                        mapView.post {
                            if (latestShouldKeepMapActive) {
                                mapView.requestLayout()
                                mapView.invalidate()
                            }
                        }
                    }
                }
        )

        // Compact unobtrusive Map View selector pill (Street / Satellite / Hybrid) below search bar
        if (isLifecycleResumed && isMapTabActive && isAndroidAutoProjecting && !shouldKeepMapActive) {
            PhoneMapAaPausedWakePill(
                onWakeMap = {
                    val wakeNowMs = maxOf(
                        SystemClock.elapsedRealtime(),
                        phoneMapInteractionClockMs + 1L
                    ).coerceAtLeast(1L)
                    lastPhoneMapInteractionAtMs = wakeNowMs
                    phoneMapInteractionClockMs = wakeNowMs
                    runCatching {
                        mapView.setUseDataConnection(true)
                        mapView.onResume()
                        mapView.invalidate()
                    }
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(start = 16.dp, top = 122.dp, end = 16.dp, bottom = 88.dp)
            )
        }

        if (onMapViewThemeChange != null) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = tc.cardElevated.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, tc.outline),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 74.dp, end = 14.dp)
                    .testTag("phone_map_view_selector")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isSatelliteSelected = viewTheme == MapViewTheme.SATELLITE && hasTomTomKey
                    val options: List<Pair<String, MapViewTheme>> = listOf(
                        "Street" to if (viewTheme == MapViewTheme.SATELLITE) MapViewTheme.AUTO_ADAPTIVE else viewTheme,
                        "Satellite / Hybrid" to MapViewTheme.SATELLITE
                    )
                    options.forEach { (shortLabel, themeOpt) ->
                        val requiresKey = themeOpt == MapViewTheme.SATELLITE && !hasTomTomKey
                        val isSelected = if (themeOpt == MapViewTheme.SATELLITE) {
                            isSatelliteSelected
                        } else {
                            !isSatelliteSelected
                        }
                        Surface(
                            onClick = {
                                if (!requiresKey) {
                                    onMapViewThemeChange(themeOpt)
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) tc.accent.copy(alpha = 0.22f) else androidx.compose.ui.graphics.Color.Transparent,
                            border = if (isSelected) BorderStroke(1.dp, tc.accent.copy(alpha = 0.65f)) else null,
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .testTag("phone_map_view_${themeOpt.name.lowercase()}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = if (requiresKey) "$shortLabel (TomTom Key)" else shortLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) tc.accent else tc.textSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        // Subtle warning banner only if TomTom API key is not configured
        if (!hasTomTomKey) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = CockpitObsidian.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.7f)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 16.dp)
                    .fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = RadarAmber,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.tomtom_key_setup_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = RadarAmber
                        )
                        Text(
                            text = stringResource(R.string.tomtom_key_setup_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        // Minimalist floating "Fit Route" / "Recenter" button shown only when the user pans/zooms away
        AnimatedVisibility(
            visible = showBuiltInRecenterButton && isUserPanned && (hasActiveRoute || currentLocation != null),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 16.dp, bottom = recenterBottomPadding)
        ) {
            Button(
                onClick = { recenterTrigger++ },
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
                    contentColor = tc.accent
                ),
                border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.55f)),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("map_recenter_button")
            ) {
                Icon(
                    imageVector = if (hasActiveRoute) Icons.Default.CenterFocusStrong else Icons.Default.MyLocation,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(
                        if (hasActiveRoute) R.string.overview_fit_route else R.string.overview_recenter
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

internal fun applyTileStackToMapView(
    mapView: MapView,
    context: Context,
    useDarkMap: Boolean,
    viewTheme: MapViewTheme,
    existingLabelsOverlay: Overlay?,
    clearCache: Boolean,
    onLabelsOverlayUpdated: (Overlay?) -> Unit,
    tomTomApiKeyOverride: String? = null,
    forceTileSourceRefresh: Boolean = false
) {
    val stack = if (tomTomApiKeyOverride != null) {
        MapThemeResolver.resolveTileStack(useDarkMap, viewTheme, tomTomApiKeyOverride)
    } else {
        MapThemeResolver.resolveTileStack(
            isDark = useDarkMap,
            viewTheme = viewTheme,
            preferCachedTilesWhenKeyMissing = true
        )
    }
    val bgColor = MapThemeResolver.loadingBackgroundArgb(useDarkMap)
    val gridColor = MapThemeResolver.loadingGridLineArgb(useDarkMap)
    val sourceChanged = mapView.tileProvider.tileSource?.name() != stack.baseTileSource.name()
    if (clearCache && sourceChanged) {
        runCatching { mapView.tileProvider.clearTileCache() }
    }
    mapView.setBackgroundColor(bgColor)
    mapView.overlayManager.tilesOverlay.apply {
        loadingBackgroundColor = bgColor
        loadingLineColor = gridColor
        setColorFilter(MapThemeResolver.colorFilterForTileStack(stack, useDarkMap))
    }
    if (sourceChanged || forceTileSourceRefresh) {
        mapView.setTileSource(stack.baseTileSource)
    }
    syncLabelTileOverlay(
        mapView = mapView,
        context = context,
        stack = stack,
        existingOverlay = existingLabelsOverlay,
        forceKeyRefresh = forceTileSourceRefresh,
        onUpdated = onLabelsOverlayUpdated
    )
    mapView.invalidate()
}

private val phoneVectorLabelOverlayMeta =
    WeakHashMap<TomTomVectorLabelOverlay, Pair<String?, Float>>()

/**
 * Pass C `AUD-12`: Determines whether an existing attached [TomTomVectorLabelOverlay] can be
 * reused across Phone map style/recomposition refreshes without detaching and discarding its
 * decoded `.pbf` tile cache and coroutine scope.
 */
internal fun canReusePhoneVectorLabelOverlay(
    hasExistingOverlay: Boolean,
    useUprightVectorLabels: Boolean,
    existingApiKey: String?,
    targetApiKey: String?,
    existingDensity: Float,
    targetDensity: Float,
    forceKeyRefresh: Boolean = false
): Boolean {
    if (!hasExistingOverlay || !useUprightVectorLabels || forceKeyRefresh) return false
    if (existingApiKey != targetApiKey) return false
    if (!existingDensity.isFinite() || !targetDensity.isFinite()) return false
    return kotlin.math.abs(existingDensity - targetDensity) < 0.05f
}

private fun syncLabelTileOverlay(
    mapView: MapView,
    context: Context,
    stack: MapThemeResolver.TileStackSpec,
    existingOverlay: Overlay?,
    forceKeyRefresh: Boolean = false,
    onUpdated: (Overlay?) -> Unit
) {
    if (stack.useUprightVectorLabels) {
        val density = context.resources.displayMetrics.density
        val targetKey = MapsConfig.sanitizeApiKey(stack.vectorLabelApiKey)
        val existingVector = existingOverlay as? TomTomVectorLabelOverlay
        val cachedMeta = existingVector?.let { overlay ->
            synchronized(phoneVectorLabelOverlayMeta) { phoneVectorLabelOverlayMeta[overlay] }
        }
        val reusable = canReusePhoneVectorLabelOverlay(
            hasExistingOverlay = existingVector != null && cachedMeta != null,
            useUprightVectorLabels = true,
            existingApiKey = cachedMeta?.first,
            targetApiKey = targetKey,
            existingDensity = cachedMeta?.second ?: Float.NaN,
            targetDensity = density,
            forceKeyRefresh = forceKeyRefresh
        )
        if (reusable && existingVector != null) {
            if (!mapView.overlays.contains(existingVector)) {
                mapView.overlays.add(0, existingVector)
            }
            onUpdated(existingVector)
            return
        }
        existingOverlay?.let { existing ->
            runCatching { existing.onDetach(mapView) }
            mapView.overlays.remove(existing)
        }
        val vectorOverlay = TomTomVectorLabelOverlay(
            apiKey = stack.vectorLabelApiKey,
            density = density
        )
        synchronized(phoneVectorLabelOverlayMeta) {
            phoneVectorLabelOverlayMeta[vectorOverlay] = targetKey to density
        }
        mapView.overlays.add(0, vectorOverlay)
        onUpdated(vectorOverlay)
        return
    }
    existingOverlay?.let { existing ->
        runCatching { existing.onDetach(mapView) }
        mapView.overlays.remove(existing)
    }
    val labelSource = stack.overlayTileSource
    if (labelSource == null) {
        onUpdated(null)
        return
    }
    val provider = com.example.service.MapTileCacheManager.createTileProvider(
        context.applicationContext,
        labelSource
    ).apply {
        setUseDataConnection(true)
    }
    val overlay = TilesOverlay(provider, context).apply {
        loadingBackgroundColor = AndroidColor.TRANSPARENT
        loadingLineColor = AndroidColor.TRANSPARENT
    }
    mapView.overlays.add(0, overlay)
    onUpdated(overlay)
}

@Composable
internal fun PhoneMapAaPausedWakePill(
    onWakeMap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    Surface(
        onClick = onWakeMap,
        shape = RoundedCornerShape(24.dp),
        color = tc.cardElevated.copy(alpha = 0.90f),
        border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.65f)),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(PHONE_MAP_AA_WAKE_PILL_TEST_TAG)
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = PHONE_MAP_AA_WAKE_PILL_LABEL,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = tc.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun HeatmapDensityLegendPill(
    clusterCount: Int,
    encounterCount: Int,
    modifier: Modifier = Modifier,
    sabreZoneCount: Int = 0,
    sabreReportCount: Int = 0
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CockpitObsidian.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, CockpitOutline),
        modifier = modifier.testTag("heatmap_density_legend")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "TRAP DENSITY",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                val summaryText = when {
                    encounterCount > 0 && sabreReportCount > 0 ->
                        "$clusterCount zones • $encounterCount hits + $sabreReportCount SABRE"
                    sabreReportCount > 0 ->
                        "$sabreZoneCount SABRE zones • $sabreReportCount spots"
                    else ->
                        "$clusterCount zones • $encounterCount hits"
                }
                Text(
                    text = summaryText,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sabreReportCount > 0 && encounterCount == 0) RadarAmber else ElectricCyan
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Low",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                Box(
                    modifier = Modifier
                        .width(72.dp)
                        .height(6.dp)
                        .background(
                            brush = Brush.horizontalGradient(
                                colors = listOf(ElectricCyan, RadarAmber, LaserCrimson)
                            ),
                            shape = RoundedCornerShape(3.dp)
                        )
                )
                Text(
                    text = "Trap",
                    style = MaterialTheme.typography.labelSmall,
                    color = LaserCrimson
                )
            }
        }
    }
}

/**
 * Renders a high-contrast bottom-tip teardrop Parked Car Pin marker framed by a `#CC0F172A`
 * dark halo that adapts to [isAtHomeGarage]:
 * - `true`: Signal Emerald (`#10B981`) with a crisp white house/garage glyph.
 * - `false`: Electric Cyan (`#00E5FF`) with a crisp obsidian car glyph.
 */
private fun createParkedCarPinDrawable(
    context: Context,
    isAtHomeGarage: Boolean,
    density: Float
): Drawable {
    val safeDensity = density.coerceAtLeast(1f)
    val widthPx = (38f * safeDensity).roundToInt().coerceIn(38, 220)
    val heightPx = (48f * safeDensity).roundToInt().coerceIn(48, 280)
    val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = widthPx.toFloat()
    val h = heightPx.toFloat()
    val cx = w * 0.5f
    val headCy = h * 0.37f
    val haloHeadR = w * 0.44f
    val pinHeadR = w * 0.365f
    val tipY = h * 0.96f

    fun buildTeardropPath(radius: Float, bottomTipY: Float): Path {
        val oval = RectF(cx - radius, headCy - radius, cx + radius, headCy + radius)
        return Path().apply {
            arcTo(oval, 148f, 244f, true)
            quadTo(cx + radius * 0.48f, headCy + radius * 1.18f, cx, bottomTipY)
            quadTo(cx - radius * 0.48f, headCy + radius * 1.18f, cx - radius * 0.848f, headCy + radius * 0.53f)
            close()
        }
    }

    // Crisp #CC0F172A outer dark contrast halo
    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = PHONE_DARK_HALO_ARGB
        style = Paint.Style.FILL
    }
    canvas.drawPath(buildTeardropPath(haloHeadR, h * 0.99f), haloPaint)

    // Adaptive pin body (Emerald for Home Garage, Electric Cyan for Parked Away)
    val pinPath = buildTeardropPath(pinHeadR, tipY)
    val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isAtHomeGarage) {
            AndroidColor.rgb(16, 185, 129) // Signal Emerald #10B981
        } else {
            AndroidColor.rgb(0, 229, 255)  // Electric Cyan #00E5FF
        }
        style = Paint.Style.FILL
    }
    canvas.drawPath(pinPath, bodyPaint)

    // Crisp white inner rim stroke for contrast over Street & Satellite tiles
    val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.argb(245, 248, 250, 252)
        style = Paint.Style.STROKE
        strokeWidth = (1.6f * safeDensity).coerceAtLeast(1.6f)
    }
    canvas.drawPath(pinPath, rimPaint)

    if (isAtHomeGarage) {
        // Crisp white house/garage glyph inside Emerald teardrop head
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            style = Paint.Style.FILL
        }
        val roofSpan = pinHeadR * 0.64f
        val roofPeakY = headCy - pinHeadR * 0.52f
        val roofBaseY = headCy - pinHeadR * 0.04f
        val houseBottomY = headCy + pinHeadR * 0.48f
        val wallHalfW = pinHeadR * 0.48f

        val roofPath = Path().apply {
            moveTo(cx, roofPeakY)
            lineTo(cx + roofSpan, roofBaseY)
            lineTo(cx - roofSpan, roofBaseY)
            close()
        }
        canvas.drawPath(roofPath, glyphPaint)

        val wallRect = RectF(cx - wallHalfW, roofBaseY - 1f, cx + wallHalfW, houseBottomY)
        canvas.drawRoundRect(wallRect, 1.5f * safeDensity, 1.5f * safeDensity, glyphPaint)

        // Garage door bay cutout in deep obsidian
        val doorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(15, 23, 42)
            style = Paint.Style.FILL
        }
        val doorRect = RectF(
            cx - wallHalfW * 0.56f,
            headCy + pinHeadR * 0.06f,
            cx + wallHalfW * 0.56f,
            houseBottomY
        )
        canvas.drawRoundRect(doorRect, 1.0f * safeDensity, 1.0f * safeDensity, doorPaint)

        // Subtle horizontal garage door slat line
        val slatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.argb(210, 248, 250, 252)
            style = Paint.Style.STROKE
            strokeWidth = (1.0f * safeDensity).coerceAtLeast(1f)
        }
        val slatY = (doorRect.top + doorRect.bottom) * 0.5f
        canvas.drawLine(doorRect.left + 1.2f * safeDensity, slatY, doorRect.right - 1.2f * safeDensity, slatY, slatPaint)
    } else {
        // Crisp obsidian front-profile car glyph inside Electric Cyan teardrop head
        val carPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(9, 14, 24) // Cockpit Obsidian #090E18
            style = Paint.Style.FILL
        }
        val bodyHalfW = pinHeadR * 0.58f
        val cabinTopHalfW = pinHeadR * 0.36f
        val cabinBottomHalfW = pinHeadR * 0.48f
        val cabinTopY = headCy - pinHeadR * 0.42f
        val beltY = headCy - pinHeadR * 0.04f
        val bumperY = headCy + pinHeadR * 0.30f

        val cabinPath = Path().apply {
            moveTo(cx - cabinTopHalfW, cabinTopY)
            lineTo(cx + cabinTopHalfW, cabinTopY)
            lineTo(cx + cabinBottomHalfW, beltY + 1f)
            lineTo(cx - cabinBottomHalfW, beltY + 1f)
            close()
        }
        canvas.drawPath(cabinPath, carPaint)

        // Windshield cutout
        val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(0, 229, 255)
            style = Paint.Style.FILL
        }
        val glassPath = Path().apply {
            moveTo(cx - cabinTopHalfW * 0.72f, cabinTopY + pinHeadR * 0.10f)
            lineTo(cx + cabinTopHalfW * 0.72f, cabinTopY + pinHeadR * 0.10f)
            lineTo(cx + cabinBottomHalfW * 0.76f, beltY - pinHeadR * 0.03f)
            lineTo(cx - cabinBottomHalfW * 0.76f, beltY - pinHeadR * 0.03f)
            close()
        }
        canvas.drawPath(glassPath, glassPaint)

        // Lower car body
        val bodyRect = RectF(cx - bodyHalfW, beltY, cx + bodyHalfW, bumperY)
        canvas.drawRoundRect(bodyRect, 2.2f * safeDensity, 2.2f * safeDensity, carPaint)

        // Twin tires
        val tireW = pinHeadR * 0.22f
        val tireH = pinHeadR * 0.20f
        val leftTire = RectF(cx - bodyHalfW + pinHeadR * 0.06f, bumperY - 1f, cx - bodyHalfW + pinHeadR * 0.06f + tireW, bumperY + tireH)
        val rightTire = RectF(cx + bodyHalfW - pinHeadR * 0.06f - tireW, bumperY - 1f, cx + bodyHalfW - pinHeadR * 0.06f, bumperY + tireH)
        canvas.drawRoundRect(leftTire, 1.2f * safeDensity, 1.2f * safeDensity, carPaint)
        canvas.drawRoundRect(rightTire, 1.2f * safeDensity, 1.2f * safeDensity, carPaint)

        // Crisp white headlights
        val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            style = Paint.Style.FILL
        }
        val lampR = (pinHeadR * 0.095f).coerceAtLeast(1.4f)
        val lampY = (beltY + bumperY) * 0.52f
        canvas.drawCircle(cx - bodyHalfW * 0.62f, lampY, lampR, lampPaint)
        canvas.drawCircle(cx + bodyHalfW * 0.62f, lampY, lampR, lampPaint)
    }

    return BitmapDrawable(context.resources, bmp)
}

/**
 * Renders ~28 dp Stop Sign and Traffic Light drawables for the phone map with a crisp
 * `#CC0F172A` dark contrast halo for high legibility on both Street and Satellite tiles.
 */
private fun createPhoneRoadControlDrawable(
    context: Context,
    controlType: RoadControlType,
    sizePx: Int,
    isLearned: Boolean
): Drawable {
    val safeSize = sizePx.coerceIn(28, 168)
    val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val s = safeSize.toFloat()
    val cx = s * 0.5f
    val cy = s * 0.5f

    when (controlType) {
        RoadControlType.STOP_SIGN -> {
            val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = PHONE_DARK_HALO_ARGB
                style = Paint.Style.FILL
            }
            canvas.drawPath(buildPhoneOctagonPath(cx, cy, s * 0.485f), haloPaint)

            val whiteBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.argb(252, 248, 250, 252)
                style = Paint.Style.FILL
            }
            canvas.drawPath(buildPhoneOctagonPath(cx, cy, s * 0.405f), whiteBorderPaint)

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isLearned) AndroidColor.rgb(220, 38, 38) else AndroidColor.rgb(198, 32, 32)
                style = Paint.Style.FILL
            }
            canvas.drawPath(buildPhoneOctagonPath(cx, cy, s * 0.34f), fillPaint)
        }

        RoadControlType.TRAFFIC_LIGHT -> {
            val haloRect = RectF(s * 0.18f, s * 0.04f, s * 0.82f, s * 0.96f)
            val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = PHONE_DARK_HALO_ARGB
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(haloRect, s * 0.21f, s * 0.21f, haloPaint)

            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isLearned) AndroidColor.argb(242, 241, 245, 249) else AndroidColor.argb(225, 203, 213, 225)
                style = Paint.Style.STROKE
                strokeWidth = (s * 0.048f).coerceAtLeast(1.4f)
            }
            val rimRect = RectF(s * 0.24f, s * 0.10f, s * 0.76f, s * 0.90f)
            canvas.drawRoundRect(rimRect, s * 0.15f, s * 0.15f, rimPaint)

            val housingRect = RectF(s * 0.275f, s * 0.135f, s * 0.725f, s * 0.865f)
            val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.rgb(24, 33, 47)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(housingRect, s * 0.12f, s * 0.12f, housingPaint)

            val lensR = (s * 0.095f).coerceAtLeast(2.0f)
            val bezelR = lensR * 1.18f
            val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.rgb(9, 13, 22)
                style = Paint.Style.FILL
            }
            val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AndroidColor.argb(135, 255, 255, 255)
                style = Paint.Style.FILL
            }

            val lampYs = floatArrayOf(s * 0.275f, s * 0.50f, s * 0.725f)
            val lampColors = intArrayOf(
                AndroidColor.rgb(239, 68, 68),   // Red
                AndroidColor.rgb(245, 158, 11),  // Amber
                AndroidColor.rgb(16, 185, 129)   // Green
            )
            for (idx in lampYs.indices) {
                val ly = lampYs[idx]
                canvas.drawCircle(cx, ly, bezelR, bezelPaint)
                lensPaint.color = lampColors[idx]
                canvas.drawCircle(cx, ly, lensR, lensPaint)
                canvas.drawCircle(cx - lensR * 0.28f, ly - lensR * 0.28f, lensR * 0.26f, highlightPaint)
            }
        }
    }

    return BitmapDrawable(context.resources, bmp)
}

private fun buildPhoneOctagonPath(cx: Float, cy: Float, radius: Float): Path {
    val path = Path()
    for (i in 0 until 8) {
        val angleRad = Math.toRadians(22.5 + i * 45.0)
        val x = cx + (radius * cos(angleRad)).toFloat()
        val y = cy + (radius * sin(angleRad)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}
