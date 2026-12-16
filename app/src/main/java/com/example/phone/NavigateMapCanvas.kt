package com.example.phone

import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.location.Location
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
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
import com.example.service.MapsConfig
import com.example.service.TomTomRoadSnapper
import com.example.service.WzSabreBannerManager
import com.example.state.DeadReckoningState
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.MysteryAnimationFrame
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.RoadAlert
import com.example.state.RoadControlSource
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.TelemetryRenderDataHub
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleAvatarModel
import kotlinx.coroutines.delay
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
import kotlin.math.roundToInt

/**
 * Returns true when the phone MapView should pause tile downloads and invalidations
 * because an Android Auto head-unit session is actively driving the map while the phone
 * Map screen is backgrounded or not the active tab.
 */
internal fun shouldPausePhoneMap(
    carSessionActive: Boolean,
    isMapScreenActive: Boolean
): Boolean = carSessionActive && !isMapScreenActive

/**
 * Unified active gate for phone OSMDroid MapViews (Navigate & Heatmap).
 * Returns true ONLY when the phone lifecycle is at least RESUMED, the map canvas/tab is active,
 * AND Android Auto is NOT actively projecting (`!RadarAppState.carSessionActive`).
 */
internal fun shouldKeepPhoneMapActive(
    isLifecycleResumed: Boolean,
    isMapTabActive: Boolean,
    carSessionActive: Boolean
): Boolean = isLifecycleResumed && isMapTabActive && !carSessionActive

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

    fun isHistoricalOrHeatmapAlert(alert: RoadAlert): Boolean {
        val sourceUpper = alert.source.trim().uppercase(Locale.US)
        if (HISTORICAL_OR_HEATMAP_SOURCE_TOKENS.any { token -> sourceUpper.contains(token) }) {
            return true
        }
        val idUpper = alert.id.trim().uppercase(Locale.US)
        if (HISTORICAL_OR_HEATMAP_ID_PREFIXES.any { prefix -> idUpper.startsWith(prefix) }) {
            return true
        }
        val subtypeUpper = alert.rawSubtype.trim().uppercase(Locale.US)
        if (subtypeUpper.contains("HEATMAP") || subtypeUpper.contains("HISTORICAL")) {
            return true
        }
        return false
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
        nowEpochMs: Long
    ): List<RoadAlert> {
        if (!isRouteInProgress || alerts.isEmpty()) return emptyList()
        return alerts.filter { alert ->
            if (!alert.lat.isFinite() || !alert.lng.isFinite()) return@filter false
            if (alert.lat == 0.0 && alert.lng == 0.0) return@filter false
            if (isHistoricalOrHeatmapAlert(alert)) return@filter false
            if (isExpiredOrStale(alert, nowEpochMs)) return@filter false
            if (isUnderCar(alert.lat, alert.lng, carPoint)) return@filter false
            if (WzSabreMarkerDrawables.isEventCulledAfterPassing(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints
                )
            ) {
                return@filter false
            }
            true
        }
    }
}

internal const val MAX_ROAD_CONTROL_MARKER_POOL_SIZE = 32
internal const val MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE = 32
internal const val MAX_SABRE_MARKER_POOL_SIZE = 64
internal const val MAX_SABRE_DRAWABLE_CACHE_SIZE = 64

internal data class RoadControlDrawableCacheKey(
    val controlType: RoadControlType,
    val useDarkMap: Boolean,
    val isUserLocked: Boolean,
    val isLearned: Boolean,
    val sizePx: Int
)

internal data class SabreDrawableCacheKey(
    val alertType: SabreAlertType,
    val subtypeBucket: String,
    val useDarkMap: Boolean,
    val dismissed: Boolean,
    val sizePx: Int
)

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

    fun dispose(mapView: MapView) {
        val overlays = mapView.overlays
        for (i in 0 until pool.size) {
            val marker = pool[i]
            runCatching { marker.closeInfoWindow() }
            marker.setOnMarkerClickListener(null)
            marker.setInfoWindow(null)
            marker.relatedObject = null
            overlays.remove(marker)
            runCatching { marker.onDetach(mapView) }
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

    fun areAllActiveAttached(overlays: List<Overlay>): Boolean {
        for (i in 0 until activeCount) {
            if (i >= pool.size || !overlays.contains(pool[i])) return false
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
            runCatching { marker.onDetach(mapView) }
        }
        pool.clear()
        drawableCache.clear()
        visibleAlertsScratch.clear()
        activeCount = 0
        lastSignature = null
    }
}

private fun findRoadControlInsertCeiling(
    overlays: List<Overlay>,
    sabreLayerState: PooledSabreLayerState,
    routeOverlays: List<Overlay>,
    carMarker: Marker?
): Int {
    var ceiling = overlays.size
    val sabreIdx = sabreLayerState.firstAttachedIndex(overlays)
    if (sabreIdx in 0 until ceiling) ceiling = sabreIdx
    for (i in 0 until routeOverlays.size) {
        val idx = overlays.indexOf(routeOverlays[i])
        if (idx in 0 until ceiling) ceiling = idx
    }
    if (carMarker != null) {
        val carIdx = overlays.indexOf(carMarker)
        if (carIdx in 0 until ceiling) ceiling = carIdx
    }
    return ceiling
}

private fun findSabreInsertCeiling(
    overlays: List<Overlay>,
    routeOverlays: List<Overlay>,
    carMarker: Marker?
): Int {
    var ceiling = overlays.size
    for (i in 0 until routeOverlays.size) {
        val idx = overlays.indexOf(routeOverlays[i])
        if (idx in 0 until ceiling) ceiling = idx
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
    onMapViewThemeChange: ((MapViewTheme) -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val tomTomKeyRevision by RadarAppState.tomTomKeyRevision.collectAsStateWithLifecycle()
    val hasTomTomKey = remember(tomTomKeyRevision) { MapsConfig.hasConfiguredTomTomKey() }
    val dismissedSabreAlertIds by RadarAppState.dismissedSabreAlertIds.collectAsStateWithLifecycle()
    val upcomingRoadControls by RadarAppState.upcomingRoadControls.collectAsStateWithLifecycle()
    val activeVehicleProfile by RadarAppState.activeVehicleProfile.collectAsStateWithLifecycle()
    val activeHazardIconScale = remember(activeVehicleProfile) {
        activeVehicleProfile.effectiveHazardIconScale()
    }
    val latestOnSelectAlternative by rememberUpdatedState(onSelectAlternativeRoute)

    val appCarSessionActive by RadarAppState.carSessionActive.collectAsStateWithLifecycle()
    val isAndroidAutoProjecting = carSessionActive || appCarSessionActive

    var isLifecycleResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val shouldKeepMapActive = shouldKeepPhoneMapActive(
        isLifecycleResumed = isLifecycleResumed,
        isMapTabActive = isMapTabActive,
        carSessionActive = isAndroidAutoProjecting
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
    val routeOverlays = remember { mutableListOf<Overlay>() }
    val sabrePoolState = remember { PooledSabreLayerState() }
    val roadControlPoolState = remember { PooledRoadControlLayerState() }
    var carMarker by remember { mutableStateOf<Marker?>(null) }
    var previousLocation by remember { mutableStateOf<Location?>(null) }
    val headingSession = remember { HeadingSmoother.Session() }

    var initialIdleCentered by remember { mutableStateOf(false) }
    var isUserPanned by remember { mutableStateOf(false) }
    var recenterTrigger by remember { mutableIntStateOf(0) }
    val isProgrammaticCameraMove = remember { AtomicBoolean(false) }
    var lastAppliedTileTheme by remember { mutableStateOf<Pair<Boolean, MapViewTheme>?>(null) }
    var lastAppliedKeyRevision by remember { mutableStateOf(tomTomKeyRevision) }

    val hasActiveRoute = routeAlternatives.isNotEmpty() || routePoints.size >= 2 || activeDestination != null
    val isRouteInProgress = hasActiveRoute && !tripCompleted

    val routeSetSignature = remember(activeDestination?.placeId, routeAlternatives, routePoints.size) {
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
            }
            if (routeAlternatives.isEmpty()) {
                append("|pts=")
                append(routePoints.size)
            }
        }
    }

    // Track user pan/zoom gestures so we only show "Fit Route / Recenter" when the user moves the map
    DisposableEffect(mapView) {
        val listener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                if (!isProgrammaticCameraMove.get()) {
                    isUserPanned = true
                }
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean {
                if (!isProgrammaticCameraMove.get()) {
                    isUserPanned = true
                }
                return false
            }
        }
        mapView.addMapListener(listener)
        onDispose {
            mapView.removeMapListener(listener)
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
            roadControlPoolState.dispose(mapView)
            sabrePoolState.dispose(mapView)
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
            runCatching {
                mapView.setUseDataConnection(false)
                mapView.onPause()
            }
        } else {
            val snapLoc = latestCurrentLocation
            if (snapLoc != null) {
                val snapGeo = GeoPoint(snapLoc.latitude, snapLoc.longitude)
                carMarker?.let { marker ->
                    marker.position = snapGeo
                    if (snapLoc.hasBearing()) {
                        marker.rotation = -HeadingSmoother.normalizeDegrees(snapLoc.bearing)
                    }
                }
                if (!hasActiveRoute && !isUserPanned && initialIdleCentered) {
                    isProgrammaticCameraMove.set(true)
                    mapView.controller.setCenter(snapGeo)
                    mapView.post { isProgrammaticCameraMove.set(false) }
                }
            }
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
        settings.machEHeadlightMode,
        settings.headlightSolarOffsetMinutes,
        useDarkMap,
        currentLocation?.latitude,
        currentLocation?.longitude,
        settings.lastValidGpsLat,
        settings.lastValidGpsLng,
        ambientWeather?.isPrecipitating
    ) {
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

    val liveSpeedMph by RadarAppState.currentSpeedMph.collectAsStateWithLifecycle()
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
    val filteredPhoneMapAlerts = remember(
        isRouteInProgress,
        sabreAlerts,
        currentCarPoint,
        currentCarHeadingDeg,
        routePoints,
        alertClockEpochMs
    ) {
        PhoneNavigateMapAlertFilter.filterActiveRouteAlerts(
            isRouteInProgress = isRouteInProgress,
            alerts = sabreAlerts,
            carPoint = currentCarPoint,
            carHeadingDeg = currentCarHeadingDeg,
            routePoints = routePoints,
            nowEpochMs = alertClockEpochMs
        )
    }

    val avatarAppearance = remember(settings) { settings.toVehicleAvatarAppearance() }
    val activeMapIconScale = activeVehicleProfile.effectiveMapIconScale()
    val convertibleTopDown = remember(avatarAppearance, ambientWeather) {
        avatarAppearance.isConvertibleTopDown(ambientWeather)
    }
    val effectiveLiveSpeedMph = remember(liveSpeedMph, currentLocation?.speed) {
        when {
            liveSpeedMph > 0.0 -> liveSpeedMph
            currentLocation != null && currentLocation.hasSpeed() && currentLocation.speed > 0f ->
                currentLocation.speed * 2.23693629
            else -> 0.0
        }
    }
    val hasLiveBogeyOrPoliceAlert = remember(
        isRouteInProgress,
        activeRadarAlert,
        activeThreatUiState,
        bandDashboard,
        filteredPhoneMapAlerts
    ) {
        if (!isRouteInProgress) {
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
    val telemetryGaugeState by RadarAppState.telemetryGaugeState.collectAsStateWithLifecycle()
    val liveLongitudinalG = remember(telemetryGaugeState.currentLongitudinalG, currentLocation?.time) {
        if (TelemetryRenderDataHub.lastGUpdateMs > 0L) {
            TelemetryRenderDataHub.sanitizeAxisG(TelemetryRenderDataHub.liveLongG)
        } else {
            TelemetryRenderDataHub.sanitizeAxisG(telemetryGaugeState.currentLongitudinalG.toFloat())
        }
    }
    val hasLiveReactiveAlert = remember(
        isRouteInProgress,
        activeRadarAlert,
        activeThreatUiState,
        bandDashboard,
        filteredPhoneMapAlerts
    ) {
        if (!isRouteInProgress) {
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
    val pitWallRainLightState = remember(
        runtimeTheme.isPitWallVectorAvatarActive,
        isPitWallWetTrack,
        hasPitWallBogeyOrGhostTail,
        alertFlashesAllowed,
        pitWallRainLightNowMs
    ) {
        if (!runtimeTheme.isPitWallVectorAvatarActive) {
            com.example.overlays.PitWallVehicleAvatarRenderer.RainLightRenderState(
                mode = com.example.overlays.PitWallVehicleAvatarRenderer.RainLightMode.OFF,
                intensityBucket = 0
            )
        } else {
            com.example.overlays.PitWallVehicleAvatarRenderer.resolveRainLightState(
                isWetTrack = isPitWallWetTrack,
                hasActiveBogeyOrGhostTail = hasPitWallBogeyOrGhostTail,
                alertFlashesAllowed = alertFlashesAllowed,
                nowMs = if (pitWallRainLightNowMs > 0L) {
                    pitWallRainLightNowMs
                } else {
                    System.currentTimeMillis()
                }
            )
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

    LaunchedEffect(
        mapView,
        labelsTileOverlay,
        currentLocation?.latitude,
        currentLocation?.longitude,
        currentLocation?.bearing,
        avatarAppearance,
        activeMapIconScale,
        convertibleTopDown,
        vehicleHeadlightsOn,
        liveMysteryFrame,
        liveBanditRenderState,
        liveReactiveEffects,
        deadReckoningState.isActive,
        runtimeTheme,
        themeAlertFlashOn,
        pitWallRainLightState,
        ambientWeather,
        hasLiveBogeyOrPoliceAlert,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val loc = currentLocation ?: return@LaunchedEffect
        val geo = GeoPoint(loc.latitude, loc.longitude)
        val avatarPoint = LatLngPoint(loc.latitude, loc.longitude)
        (labelsTileOverlay as? TomTomVectorLabelOverlay)?.updateVehicleAvatarExclusion(
            location = avatarPoint,
            radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
        )
        val phoneBaseAvatarDp =
            MachEVehicleDrawable.PHONE_MAP_SIZE_DP / com.example.state.VehicleProfile.MAP_ICON_SCALE_LARGE
        val phoneDensity = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val scaledPhoneAvatarPx = com.example.auto.CarMapOverlayRenderer.resolveVehicleAvatarTargetSizePx(
            baseSizeDp = phoneBaseAvatarDp,
            density = phoneDensity,
            mapIconScale = activeMapIconScale,
            minDp = 44f,
            maxDp = 140f
        )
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
        val marker = carMarker ?: Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            isFlat = true
            setInfoWindow(null)
            mapView.overlays.add(this)
            carMarker = this
        }
        marker.icon = avatarIcon
        marker.position = geo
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
        marker.rotation = -smoothedHeading

        // Ensure vehicle marker stays above route polylines
        mapView.overlays.remove(marker)
        mapView.overlays.add(marker)

        if (!hasActiveRoute && !initialIdleCentered) {
            initialIdleCentered = true
            isProgrammaticCameraMove.set(true)
            mapView.controller.setZoom(14.2)
            mapView.controller.setCenter(geo)
            mapView.post { isProgrammaticCameraMove.set(false) }
        }
        mapView.invalidate()
    }

    // Render opt-in 0.5-mile upcoming traffic light & stop sign pins ONLY while a route is actively in progress
    // using a bounded reusable Marker pool (<= 32) and keyed Drawable cache with signature gating.
    LaunchedEffect(
        mapView,
        isRouteInProgress,
        settings.showRoadControlsEnabled,
        upcomingRoadControls,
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
        val sizePx = WzSabreMarkerDrawables.recommendedRoadControlSizePx(
            hazardIconScale = normalizedScale,
            density = density
        )
        val visibleControls = roadControlPoolState.visibleControlsScratch
        val visibleAlphas = roadControlPoolState.visibleAlphasScratch
        visibleControls.clear()

        if (isRouteInProgress && settings.showRoadControlsEnabled && upcomingRoadControls.isNotEmpty()) {
            val carPoint = currentLocation?.let { LatLngPoint(it.latitude, it.longitude) }
            val carHeadingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble()
                ?: headingSession.currentHeadingDeg?.toDouble()
            val limit = minOf(upcomingRoadControls.size, MAX_ROAD_CONTROL_MARKER_POOL_SIZE)
            for (i in 0 until limit) {
                val rc = upcomingRoadControls[i]
                if (PhoneNavigateMapAlertFilter.isUnderCar(rc.latitude, rc.longitude, carPoint)) {
                    continue
                }
                if (WzSabreMarkerDrawables.isEventCulledAfterPassing(
                        eventLat = rc.latitude,
                        eventLng = rc.longitude,
                        carPoint = carPoint,
                        carHeadingDeg = carHeadingDeg,
                        routePoints = routePoints
                    )
                ) {
                    continue
                }
                val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = rc.latitude,
                    eventLng = rc.longitude,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    baseAlpha = 0.92f
                )
                if (fadeAlpha <= 0.01f) continue
                val slotIdx = visibleControls.size
                visibleControls.add(rc)
                visibleAlphas[slotIdx] = fadeAlpha
            }
        }

        var nextSig = if (isRouteInProgress && settings.showRoadControlsEnabled) 1 else 0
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
        if (roadControlPoolState.lastSignature == nextSig &&
            roadControlPoolState.activeCount == visibleControls.size &&
            roadControlPoolState.areAllActiveAttached(overlays)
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

        var minFloor = labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
        var insertCeiling = findRoadControlInsertCeiling(
            overlays = overlays,
            sabreLayerState = sabrePoolState,
            routeOverlays = routeOverlays,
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

            val drawableKey = RoadControlDrawableCacheKey(
                controlType = rc.controlType,
                useDarkMap = useDarkMap,
                isUserLocked = isUserLocked,
                isLearned = isLearned,
                sizePx = sizePx
            )
            if (marker.relatedObject != drawableKey || marker.icon == null) {
                marker.icon = roadControlPoolState.getOrCreateDrawable(drawableKey) {
                    WzSabreMarkerDrawables.createRoadControlMarkerDrawable(
                        context = context,
                        controlType = rc.controlType,
                        hazardIconScale = normalizedScale,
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
            val limit = minOf(filteredPhoneMapAlerts.size, MAX_SABRE_MARKER_POOL_SIZE)
            for (i in 0 until limit) {
                val alert = filteredPhoneMapAlerts[i]
                val isDismissed = alert.id in dismissedSabreAlertIds
                val baseAlpha = if (isDismissed) WzSabreMarkerDrawables.DISMISSED_MARKER_ALPHA else 1.0f
                val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    baseAlpha = baseAlpha
                )
                if (fadeAlpha <= 0f) continue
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
        if (sabrePoolState.lastSignature == nextSig &&
            sabrePoolState.activeCount == visibleAlerts.size &&
            sabrePoolState.areAllActiveAttached(overlays)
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

        val afterLabelsFloor = labelsTileOverlay?.let { overlays.indexOf(it) + 1 }?.coerceAtLeast(0) ?: 0
        var afterRoadControlsFloor = (roadControlPoolState.lastAttachedIndex(overlays) + 1)
            .coerceAtLeast(afterLabelsFloor)
        var insertCeiling = findSabreInsertCeiling(
            overlays = overlays,
            routeOverlays = routeOverlays,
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
            val drawableKey = SabreDrawableCacheKey(
                alertType = alert.type,
                subtypeBucket = alert.rawSubtype.trim().uppercase(Locale.US),
                useDarkMap = useDarkMap,
                dismissed = isDismissed,
                sizePx = sizePx
            )
            if (marker.relatedObject != drawableKey || marker.icon == null) {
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

    // Render layered routes (muted alternatives underneath, bold cyan + traffic active route on top),
    // Start/Destination pins, and tappable time-delta callout pills
    val activeRouteColorArgb = if (!runtimeTheme.isBanditOverride && runtimeTheme.isCustomOrNonDefaultActive) {
        runtimeTheme.routeColorArgb
    } else {
        AndroidColor.rgb(0, 229, 255)
    }

    LaunchedEffect(
        mapView,
        routeAlternatives,
        selectedRouteIndex,
        routePoints,
        activeDestination?.placeId,
        useDarkMap,
        activeRouteColorArgb,
        shouldKeepMapActive
    ) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        routeOverlays.forEach { mapView.overlays.remove(it) }
        routeOverlays.clear()

        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val clampedSelectedIdx = if (routeAlternatives.isNotEmpty()) {
            selectedRouteIndex.coerceIn(0, routeAlternatives.lastIndex)
        } else {
            0
        }
        val activePlan = routeAlternatives.getOrNull(clampedSelectedIdx)
        val rawActivePts = activePlan?.points?.takeIf { it.size >= 2 } ?: routePoints
        val activePts = if (rawActivePts.size >= 4) {
            TomTomRoadSnapper.cleanPlannedRouteGeometry(rawActivePts)
        } else {
            rawActivePts
        }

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
                val cleanedAltPts = if (altPlan.points.size >= 4) {
                    TomTomRoadSnapper.cleanPlannedRouteGeometry(altPlan.points)
                } else {
                    altPlan.points
                }
                val altGeoPts = cleanedAltPts.map { GeoPoint(it.lat, it.lng) }

                val altCasing = Polyline(mapView).apply {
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

        routeOverlays.forEach { mapView.overlays.add(it) }

        // Keep live vehicle arrow above route lines but beneath callout pills
        carMarker?.let { marker ->
            mapView.overlays.remove(marker)
            val firstPillIdx = routeOverlays.indexOfFirst { it is Marker && !it.title.isNullOrBlank() }
            if (firstPillIdx >= 0) {
                val targetOverlayIndex = mapView.overlays.indexOf(routeOverlays[firstPillIdx])
                if (targetOverlayIndex >= 0) {
                    mapView.overlays.add(targetOverlayIndex, marker)
                } else {
                    mapView.overlays.add(marker)
                }
            } else {
                mapView.overlays.add(marker)
            }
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
            val padded = combinedBounds.paddedForOverview(
                topFraction = 0.28,
                bottomFraction = 0.16,
                horizontalFraction = 0.16
            )
            val bbox = BoundingBox(padded.north, padded.east, padded.south, padded.west)
            val padPx = (28f * context.resources.displayMetrics.density).roundToInt()

            fun performZoom() {
                isProgrammaticCameraMove.set(true)
                runCatching {
                    mapView.zoomToBoundingBox(bbox, true, padPx)
                }
                mapView.postDelayed({ isProgrammaticCameraMove.set(false) }, 450L)
            }

            if (mapView.width > 0 && mapView.height > 0) {
                performZoom()
            } else {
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
                            performZoom()
                        }
                    }
                }
                mapView.addOnLayoutChangeListener(layoutListener)
            }
        } else if (recenterTrigger > 0 && currentLocation != null) {
            isUserPanned = false
            isProgrammaticCameraMove.set(true)
            mapView.controller.animateTo(
                GeoPoint(currentLocation.latitude, currentLocation.longitude),
                14.5,
                380L
            )
            mapView.postDelayed({ isProgrammaticCameraMove.set(false) }, 450L)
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
            visible = isUserPanned && (hasActiveRoute || currentLocation != null),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 18.dp)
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
        onUpdated = onLabelsOverlayUpdated
    )
    mapView.invalidate()
}

private fun syncLabelTileOverlay(
    mapView: MapView,
    context: Context,
    stack: MapThemeResolver.TileStackSpec,
    existingOverlay: Overlay?,
    onUpdated: (Overlay?) -> Unit
) {
    existingOverlay?.let { existing ->
        runCatching { existing.onDetach(mapView) }
        mapView.overlays.remove(existing)
    }
    if (stack.useUprightVectorLabels) {
        val density = context.resources.displayMetrics.density
        val vectorOverlay = TomTomVectorLabelOverlay(
            apiKey = stack.vectorLabelApiKey,
            density = density
        )
        mapView.overlays.add(0, vectorOverlay)
        onUpdated(vectorOverlay)
        return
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
