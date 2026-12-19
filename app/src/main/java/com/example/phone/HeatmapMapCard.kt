package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import android.view.ViewGroup
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.MapThemeResolver
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapAlertGroup
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.HeatmapSpatialCluster
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.ProximityRingStyle
import com.example.overlays.WzSabreMarkerDrawables
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.service.MapsConfig
import com.example.state.AlertEncounter
import com.example.state.HeatmapRoadControlPin
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RoadControlSource
import com.example.state.SabreHistoricalAlert
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val EARTH_RADIUS_METERS = 6_371_000.0

/** Minimum osmdroid zoom level required to long-press add or edit a road control on the Heatmap. */
const val HEATMAP_LONG_PRESS_MIN_ZOOM: Double = 16.5

/** Idle settle delay before emitting a discrete pan/zoom anchor update for OSM road-control capping. */
const val HEATMAP_PAN_SETTLE_DEBOUNCE_MS: Long = 750L

/**
 * Pure-JVM-safe guard ensuring cached [BitmapDrawable] entries are never reused after their
 * underlying [Bitmap] has been recycled (`AUD-11`).
 */
internal fun isDrawableBitmapUsable(drawable: Drawable?): Boolean {
    if (drawable == null) return false
    val bmp = (drawable as? BitmapDrawable)?.bitmap
    return bmp == null || !bmp.isRecycled
}

enum class HeatmapLongPressGateResult {
    ZOOMED_OUT,
    AUTO_ENABLE_AND_PROCEED,
    PROCEED
}

/**
 * Pure-JVM zoom gate for long-press road-control placement/editing on the Heatmap.
 * Requires [zoomLevel] >= [HEATMAP_LONG_PRESS_MIN_ZOOM] (`16.5`). When zoomed in and
 * [showRoadControls] is OFF, signals [HeatmapLongPressGateResult.AUTO_ENABLE_AND_PROCEED]
 * so the caller auto-enables the Road Controls overlay before resolving or creating a pin.
 */
fun evaluateHeatmapLongPressGate(
    showRoadControls: Boolean,
    zoomLevel: Double
): HeatmapLongPressGateResult {
    if (!zoomLevel.isFinite() || zoomLevel < HEATMAP_LONG_PRESS_MIN_ZOOM) {
        return HeatmapLongPressGateResult.ZOOMED_OUT
    }
    return if (showRoadControls) {
        HeatmapLongPressGateResult.PROCEED
    } else {
        HeatmapLongPressGateResult.AUTO_ENABLE_AND_PROCEED
    }
}

/**
 * Interactive osmdroid Alert Heatmap with:
 * - Unique-session Gaussian heatmap color shading
 * - Independently toggleable alert-count cluster circles (radar spatial clusters + SABRE groups)
 * - Toggleable Mute Zone geofence circles and directional heading cones (e.g. MRCD ±45°)
 */
@Composable
internal fun GroupedAlertHeatmapCard(
    currentLocation: Location?,
    radarEncounters: List<AlertEncounter>,
    sabreHistory: List<SabreHistoricalAlert>,
    spatialClusters: List<HeatmapSpatialCluster>,
    sabreGroups: List<HeatmapAlertGroup>,
    selectedSpatialClusterId: String?,
    selectedSabreGroupId: String?,
    savedZones: List<AutoMuteZoneEntity>,
    showCountCircles: Boolean,
    showMutedZones: Boolean,
    focusTarget: Pair<Double, Double>?,
    focusNonce: Int,
    useDarkMap: Boolean,
    viewTheme: MapViewTheme,
    onSpatialClusterTapped: (HeatmapSpatialCluster) -> Unit,
    onSabreGroupTapped: (HeatmapAlertGroup) -> Unit,
    modifier: Modifier = Modifier,
    roadControlPins: List<HeatmapRoadControlPin> = emptyList(),
    selectedRoadControlId: String? = null,
    showRoadControls: Boolean = false,
    onRoadControlTapped: (HeatmapRoadControlPin) -> Unit = {},
    carSessionActive: Boolean = false,
    isMapTabActive: Boolean = true,
    focusZoomLevel: Double = 14.8,
    onRoadControlLongPressed: (lat: Double, lon: Double, zoomLevel: Double) -> Unit = { _, _, _ -> },
    onMapViewportSettled: (lat: Double, lon: Double) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = RadarTheme.colors
    val tomTomKeyRevision by RadarAppState.tomTomKeyRevision.collectAsStateWithLifecycle()
    val hasTomTomKey = remember(tomTomKeyRevision) { MapsConfig.hasConfiguredTomTomKey() }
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
    val latestOnSpatialClusterTapped by rememberUpdatedState(onSpatialClusterTapped)
    val latestOnSabreGroupTapped by rememberUpdatedState(onSabreGroupTapped)
    val latestOnRoadControlTapped by rememberUpdatedState(onRoadControlTapped)
    val latestOnRoadControlLongPressed by rememberUpdatedState(onRoadControlLongPressed)
    val latestOnMapViewportSettled by rememberUpdatedState(onMapViewportSettled)
    val density = context.resources.displayMetrics.density
    var mapViewportPx by remember { mutableStateOf(IntSize.Zero) }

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
            controller.setZoom(13.2)
            val initGeo = currentLocation?.let { GeoPoint(it.latitude, it.longitude) }
                ?: spatialClusters.firstOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) }
                ?: sabreGroups.firstOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) }
                ?: GeoPoint(34.0522, -118.2437)
            controller.setCenter(initGeo)
            if (latestShouldKeepMapActive) {
                runCatching { onResume() }
            } else {
                runCatching { onPause() }
            }
        }
    }

    val radarHeatProvider = remember { RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.RADAR_RF) }
    val radarHeatOverlay = remember { HeatmapOsmdroidOverlay(radarHeatProvider) }
    val sabreHeatProvider = remember { RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP) }
    val sabreHeatOverlay = remember { HeatmapOsmdroidOverlay(sabreHeatProvider) }
    var labelsTileOverlay by remember { mutableStateOf<Overlay?>(null) }
    val zoneBadgeOverlay = remember(context) {
        ZoneLabelBadgeOverlay(density = context.resources.displayMetrics.density)
    }
    val mapEventsOverlay = remember(mapView) {
        MapEventsOverlay(
            object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean = false

                override fun longPressHelper(p: GeoPoint?): Boolean {
                    if (p == null || !p.latitude.isFinite() || !p.longitude.isFinite()) return false
                    latestOnRoadControlLongPressed(
                        p.latitude,
                        p.longitude,
                        mapView.zoomLevelDouble
                    )
                    return true
                }
            }
        )
    }
    val clusterMarkers = remember { mutableListOf<Marker>() }
    val clusterMarkerBySpatialId = remember { HashMap<String, Marker>() }
    val clusterMarkerBySabreId = remember { HashMap<String, Marker>() }
    val spatialClusterById = remember { HashMap<String, HeatmapSpatialCluster>() }
    val sabreGroupById = remember { HashMap<String, HeatmapAlertGroup>() }
    val roadControlMarkers = remember { mutableListOf<Marker>() }
    val roadControlMarkerById = remember { HashMap<String, Marker>() }
    val roadControlPinById = remember { HashMap<String, HeatmapRoadControlPin>() }
    val mutedZonePolygons = remember { mutableListOf<Polygon>() }
    val badgeDrawableCache = remember { HashMap<String, Drawable>(64) }
    var initialAutoCentered by remember { mutableStateOf(false) }

    fun cachedBadgeDrawable(key: String, factory: () -> Drawable): Drawable {
        val existing = badgeDrawableCache[key]
        if (isDrawableBitmapUsable(existing)) {
            return existing!!
        }
        badgeDrawableCache.remove(key)
        val created = factory()
        badgeDrawableCache[key] = created
        return created
    }

    fun spatialClusterIcon(cluster: HeatmapSpatialCluster, isSelected: Boolean): Drawable {
        val fillArgb = when {
            cluster.isFullyMuted -> android.graphics.Color.rgb(100, 116, 139)
            cluster.dominantBand == RadarBand.KA ||
                cluster.dominantBand == RadarBand.LASER ||
                cluster.dominantBand == RadarBand.POP -> LaserCrimson.toArgb()
            cluster.dominantBand == RadarBand.MRCD -> RadarAmber.toArgb()
            else -> ElectricCyan.toArgb()
        }
        val countText = cluster.totalSessionCount.toString()
        val badgeKey = "r:$countText:$fillArgb:$isSelected:${cluster.isFullyMuted}:${cluster.hasMutedSignatures}"
        return cachedBadgeDrawable(badgeKey) {
            createClusterCountBadgeDrawable(
                context = context,
                countText = countText,
                fillArgb = fillArgb,
                selected = isSelected,
                isMuted = cluster.isFullyMuted,
                hasPartialMute = cluster.hasMutedSignatures && !cluster.isFullyMuted
            )
        }
    }

    fun sabreGroupIcon(group: HeatmapAlertGroup, isSelected: Boolean): Drawable {
        val fillArgb = RadarAmber.toArgb()
        val countText = group.hitCount.toString()
        val badgeKey = "s:$countText:$fillArgb:$isSelected"
        return cachedBadgeDrawable(badgeKey) {
            createClusterCountBadgeDrawable(
                context = context,
                countText = countText,
                fillArgb = fillArgb,
                selected = isSelected,
                isMuted = false,
                hasPartialMute = false
            )
        }
    }

    fun roadControlIcon(pin: HeatmapRoadControlPin, isSelected: Boolean): Drawable {
        val isLearnedOrLocked = pin.source == RoadControlSource.LEARNED ||
            pin.source == RoadControlSource.USER_LOCKED
        return if (isSelected) {
            val selectedKey = "rc_sel:${pin.controlType.name}:$isLearnedOrLocked"
            cachedBadgeDrawable(selectedKey) {
                val baseDrawable = WzSabreMarkerDrawables.createRoadControlMarkerDrawable(
                    context = context,
                    controlType = pin.controlType,
                    hazardIconScale = 1.25f,
                    isLearned = isLearnedOrLocked
                )
                createSelectedRoadControlMarkerDrawable(
                    context = context,
                    baseDrawable = baseDrawable,
                    ringArgb = ElectricCyan.toArgb()
                )
            }
        } else {
            val unselectedKey = "rc_unsel:${pin.controlType.name}:$isLearnedOrLocked"
            cachedBadgeDrawable(unselectedKey) {
                WzSabreMarkerDrawables.createRoadControlMarkerDrawable(
                    context = context,
                    controlType = pin.controlType,
                    hazardIconScale = 1.05f,
                    isLearned = isLearnedOrLocked
                )
            }
        }
    }

    val cache = remember {
        object {
            var useDarkMap: Boolean? = null
            var viewTheme: MapViewTheme? = null
            var tomTomKeyRevision: Long? = null
            var radarList: List<AlertEncounter>? = null
            var sabreList: List<SabreHistoricalAlert>? = null
            var spatialClusters: List<HeatmapSpatialCluster>? = null
            var sabreGroups: List<HeatmapAlertGroup>? = null
            var selectedSpatialId: String? = null
            var selectedSabreId: String? = null
            var showCircles: Boolean? = null
            var enabledZonesSig: List<String>? = null
            var showMuted: Boolean? = null
            var roadControlPins: List<HeatmapRoadControlPin>? = null
            var selectedRoadControlId: String? = null
            var showRoadControls: Boolean? = null
        }
    }

    LaunchedEffect(focusNonce, focusTarget, focusZoomLevel, shouldKeepMapActive) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        val target = focusTarget ?: return@LaunchedEffect
        val safeZoom = if (focusZoomLevel.isFinite()) focusZoomLevel.coerceIn(10.0, 18.8) else 14.8
        mapView.controller.animateTo(GeoPoint(target.first, target.second), safeZoom, 360L)
    }

    val hasInitialLocationFix = currentLocation != null
    LaunchedEffect(spatialClusters.size, sabreGroups.size, hasInitialLocationFix, shouldKeepMapActive) {
        if (!shouldKeepMapActive) return@LaunchedEffect
        if (!initialAutoCentered) {
            val initialLoc = currentLocation ?: RadarAppState.currentLocation.value
            val anchor = spatialClusters.firstOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) }
                ?: sabreGroups.firstOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) }
                ?: initialLoc
                    ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
                    ?.let { GeoPoint(it.latitude, it.longitude) }
            if (anchor != null) {
                initialAutoCentered = true
                mapView.controller.setCenter(anchor)
                mapView.controller.setZoom(13.5)
            }
        }
    }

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

        val settleRunnable = Runnable {
            if (!latestShouldKeepMapActive) return@Runnable
            val center = mapView.mapCenter
            if (center != null && center.latitude.isFinite() && center.longitude.isFinite()) {
                latestOnMapViewportSettled(center.latitude, center.longitude)
            }
        }
        val panSettleListener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                mapView.removeCallbacks(settleRunnable)
                mapView.postDelayed(settleRunnable, HEATMAP_PAN_SETTLE_DEBOUNCE_MS)
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean {
                mapView.removeCallbacks(settleRunnable)
                mapView.postDelayed(settleRunnable, HEATMAP_PAN_SETTLE_DEBOUNCE_MS)
                return false
            }
        }
        mapView.addMapListener(panSettleListener)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.removeCallbacks(settleRunnable)
            runCatching { mapView.removeMapListener(panSettleListener) }
            clusterMarkers.forEach { marker ->
                runCatching {
                    mapView.overlays.remove(marker)
                    marker.onDetach(mapView)
                }
            }
            clusterMarkers.clear()
            clusterMarkerBySpatialId.clear()
            clusterMarkerBySabreId.clear()
            spatialClusterById.clear()
            sabreGroupById.clear()
            roadControlMarkers.forEach { marker ->
                runCatching {
                    mapView.overlays.remove(marker)
                    marker.onDetach(mapView)
                }
            }
            roadControlMarkers.clear()
            roadControlMarkerById.clear()
            roadControlPinById.clear()
            mutedZonePolygons.forEach { polygon ->
                runCatching {
                    mapView.overlays.remove(polygon)
                    polygon.onDetach(mapView)
                }
            }
            mutedZonePolygons.clear()
            runCatching {
                mapView.overlays.remove(mapEventsOverlay)
                mapEventsOverlay.onDetach(mapView)
            }
            runCatching {
                labelsTileOverlay?.onDetach(mapView)
                mapView.setUseDataConnection(false)
                mapView.onPause()
                mapView.onDetach()
            }
            badgeDrawableCache.clear()
        }
    }

    LaunchedEffect(mapView, shouldKeepMapActive) {
        if (!shouldKeepMapActive) {
            runCatching {
                mapView.setUseDataConnection(false)
                mapView.onPause()
            }
        } else {
            runCatching {
                mapView.setUseDataConnection(true)
                mapView.onResume()
                mapView.invalidate()
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            colors.cardBorderWidth,
            if (colors.isBanditMode) colors.outline else colors.accent.copy(alpha = 0.45f)
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { size ->
                    if (size.width > 0 && size.height > 0 && size != mapViewportPx) {
                        mapViewportPx = size
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val exclusionRects = listOf(
                            RectF(0f, 0f, (268f * density).coerceAtMost(w * 0.72f), 54f * density),
                            RectF((w - 72f * density).coerceAtLeast(0f), 0f, w, 72f * density),
                            RectF(0f, (h - 56f * density).coerceAtLeast(0f), (210f * density).coerceAtMost(w * 0.65f), h)
                        )
                        zoneBadgeOverlay.updateExclusionRects(exclusionRects)
                        if (latestShouldKeepMapActive) {
                            mapView.post {
                                if (latestShouldKeepMapActive) {
                                    mapView.requestLayout()
                                    mapView.invalidate()
                                }
                            }
                        }
                    }
                }
                .testTag("heatmap_review_map")
        ) {
            AndroidView(
                factory = {
                    mapView.apply {
                        if (latestShouldKeepMapActive) {
                            applyTileStackToMapView(
                                mapView = this,
                                context = context,
                                useDarkMap = useDarkMap,
                                viewTheme = viewTheme,
                                existingLabelsOverlay = labelsTileOverlay,
                                clearCache = false,
                                onLabelsOverlayUpdated = { updated -> labelsTileOverlay = updated }
                            )
                            cache.useDarkMap = useDarkMap
                            cache.viewTheme = viewTheme
                            cache.tomTomKeyRevision = tomTomKeyRevision
                        }
                    }
                },
                update = { view ->
                    if (!shouldKeepMapActive) return@AndroidView
                    var dirty = false
                    val themeChanged = cache.useDarkMap != useDarkMap || cache.viewTheme != viewTheme
                    val keyChanged = cache.tomTomKeyRevision != tomTomKeyRevision
                    if (themeChanged || keyChanged) {
                        cache.useDarkMap = useDarkMap
                        cache.viewTheme = viewTheme
                        cache.tomTomKeyRevision = tomTomKeyRevision
                        applyTileStackToMapView(
                            mapView = view,
                            context = context,
                            useDarkMap = useDarkMap,
                            viewTheme = viewTheme,
                            existingLabelsOverlay = labelsTileOverlay,
                            clearCache = themeChanged,
                            forceTileSourceRefresh = keyChanged,
                            onLabelsOverlayUpdated = { updated -> labelsTileOverlay = updated }
                        )
                        dirty = true
                    }

                    // 1. Radar unique-session Gaussian heatmap layer
                    if (radarEncounters.isNotEmpty()) {
                        if (cache.radarList != radarEncounters || !view.overlays.contains(radarHeatOverlay)) {
                            val updated = radarHeatProvider.updateEncounters(radarEncounters)
                            cache.radarList = radarEncounters
                            radarHeatOverlay.isEnabled = true
                            if (!view.overlays.contains(radarHeatOverlay)) view.overlays.add(radarHeatOverlay)
                            if (updated) radarHeatOverlay.invalidateTiles(view)
                            dirty = true
                        }
                    } else if (view.overlays.contains(radarHeatOverlay)) {
                        radarHeatOverlay.isEnabled = false
                        view.overlays.remove(radarHeatOverlay)
                        cache.radarList = null
                        dirty = true
                    }

                    // 2. SABRE heatmap layer
                    if (sabreHistory.isNotEmpty()) {
                        if (cache.sabreList != sabreHistory || !view.overlays.contains(sabreHeatOverlay)) {
                            val updated = sabreHeatProvider.updateSabreAlerts(sabreHistory)
                            cache.sabreList = sabreHistory
                            sabreHeatOverlay.isEnabled = true
                            if (!view.overlays.contains(sabreHeatOverlay)) view.overlays.add(sabreHeatOverlay)
                            if (updated) sabreHeatOverlay.invalidateTiles(view)
                            dirty = true
                        }
                    } else if (view.overlays.contains(sabreHeatOverlay)) {
                        sabreHeatOverlay.isEnabled = false
                        view.overlays.remove(sabreHeatOverlay)
                        cache.sabreList = null
                        dirty = true
                    }

                    // 3. Toggleable Mute Zones geofence circles + directional heading cones
                    val enabledZones = if (showMutedZones) savedZones.filter { it.enabled } else emptyList()
                    val enabledZonesSig = enabledZones.map {
                        "${it.id}:${it.lat}:${it.lng}:${it.radiusMeters}:${it.matchHeading}:${it.bearingDeg}:${it.headingToleranceDeg}:${it.radarBand}"
                    }
                    if (cache.enabledZonesSig != enabledZonesSig || cache.showMuted != showMutedZones) {
                        cache.enabledZonesSig = enabledZonesSig
                        cache.showMuted = showMutedZones
                        mutedZonePolygons.forEach { polygon ->
                            view.overlays.remove(polygon)
                            runCatching { polygon.onDetach(view) }
                        }
                        mutedZonePolygons.clear()
                        if (showMutedZones) {
                            val ringDensity = context.resources.displayMetrics.density
                            enabledZones.forEach { zone ->
                                val circlePoly = Polygon(view).apply {
                                    points = Polygon.pointsAsCircle(
                                        GeoPoint(zone.lat, zone.lng),
                                        zone.radiusMeters
                                    )
                                    ProximityRingStyle.applyDashedProximityRingStyle(this, ringDensity)
                                    title = "Muted: ${zone.roadName}"
                                }
                                mutedZonePolygons.add(circlePoly)
                                view.overlays.add(circlePoly)

                                // Directional heading cone wedge for heading-matched zones (e.g. MRCD ±45°)
                                val bearing = zone.bearingDeg
                                if (zone.matchHeading && bearing != null) {
                                    val wedgePoly = Polygon(view).apply {
                                        points = buildHeadingWedgePoints(
                                            centerLat = zone.lat,
                                            centerLng = zone.lng,
                                            radiusMeters = zone.radiusMeters,
                                            bearingDeg = bearing,
                                            halfToleranceDeg = zone.headingToleranceDeg.coerceIn(15.0, 120.0)
                                        )
                                        fillPaint.color = android.graphics.Color.argb(72, 255, 179, 0)
                                        outlinePaint.color = android.graphics.Color.argb(235, 255, 213, 79)
                                        outlinePaint.strokeWidth = 3.5f
                                        title = "Heading ${AutoMuteIntelligenceEngine.formatCardinalHeading(bearing)} ±${zone.headingToleranceDeg.toInt()}°"
                                    }
                                    mutedZonePolygons.add(wedgePoly)
                                    view.overlays.add(wedgePoly)
                                }
                            }
                        }
                        dirty = true
                    }

                    // 4. Independently toggleable alert-count circles (full rebuild vs. selection-only swap)
                    val clusterDataChanged = cache.spatialClusters != spatialClusters ||
                        cache.sabreGroups != sabreGroups ||
                        cache.showCircles != showCountCircles
                    val clusterSelectionChanged = cache.selectedSpatialId != selectedSpatialClusterId ||
                        cache.selectedSabreId != selectedSabreGroupId
                    if (clusterDataChanged) {
                        cache.spatialClusters = spatialClusters
                        cache.sabreGroups = sabreGroups
                        cache.selectedSpatialId = selectedSpatialClusterId
                        cache.selectedSabreId = selectedSabreGroupId
                        cache.showCircles = showCountCircles

                        clusterMarkers.forEach { oldMarker ->
                            view.overlays.remove(oldMarker)
                            runCatching { oldMarker.onDetach(view) }
                        }
                        clusterMarkers.clear()
                        clusterMarkerBySpatialId.clear()
                        clusterMarkerBySabreId.clear()
                        spatialClusterById.clear()
                        sabreGroupById.clear()

                        if (showCountCircles) {
                            if (badgeDrawableCache.size > 110) {
                                badgeDrawableCache.clear()
                            }
                            spatialClusters.forEach { cluster ->
                                val isSelected = cluster.id == selectedSpatialClusterId
                                val marker = Marker(view).apply {
                                    position = GeoPoint(cluster.centerLat, cluster.centerLng)
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                    isFlat = false
                                    rotation = ProximityRingStyle.ICON_ROTATE_DEG
                                    title = "${cluster.roadName} (${cluster.totalSessionCount}×)"
                                    icon = spatialClusterIcon(cluster, isSelected)
                                    setOnMarkerClickListener { _, _ ->
                                        latestOnSpatialClusterTapped(cluster)
                                        true
                                    }
                                }
                                clusterMarkers.add(marker)
                                clusterMarkerBySpatialId[cluster.id] = marker
                                spatialClusterById[cluster.id] = cluster
                                view.overlays.add(marker)
                            }

                            sabreGroups.forEach { group ->
                                val isSelected = group.id == selectedSabreGroupId
                                val marker = Marker(view).apply {
                                    position = GeoPoint(group.centerLat, group.centerLng)
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                    isFlat = false
                                    rotation = ProximityRingStyle.ICON_ROTATE_DEG
                                    title = "${group.primaryLabel} (${group.hitCount}×)"
                                    icon = sabreGroupIcon(group, isSelected)
                                    setOnMarkerClickListener { _, _ ->
                                        latestOnSabreGroupTapped(group)
                                        true
                                    }
                                }
                                clusterMarkers.add(marker)
                                clusterMarkerBySabreId[group.id] = marker
                                sabreGroupById[group.id] = group
                                view.overlays.add(marker)
                            }
                        }
                        dirty = true
                    } else if (clusterSelectionChanged) {
                        val prevSpatialId = cache.selectedSpatialId
                        val prevSabreId = cache.selectedSabreId
                        cache.selectedSpatialId = selectedSpatialClusterId
                        cache.selectedSabreId = selectedSabreGroupId
                        if (showCountCircles) {
                            if (prevSpatialId != selectedSpatialClusterId) {
                                prevSpatialId?.let { id ->
                                    val m = clusterMarkerBySpatialId[id]
                                    val c = spatialClusterById[id]
                                    if (m != null && c != null) {
                                        m.icon = spatialClusterIcon(c, isSelected = false)
                                        dirty = true
                                    }
                                }
                                selectedSpatialClusterId?.let { id ->
                                    val m = clusterMarkerBySpatialId[id]
                                    val c = spatialClusterById[id]
                                    if (m != null && c != null) {
                                        m.icon = spatialClusterIcon(c, isSelected = true)
                                        dirty = true
                                    }
                                }
                            }
                            if (prevSabreId != selectedSabreGroupId) {
                                prevSabreId?.let { id ->
                                    val m = clusterMarkerBySabreId[id]
                                    val g = sabreGroupById[id]
                                    if (m != null && g != null) {
                                        m.icon = sabreGroupIcon(g, isSelected = false)
                                        dirty = true
                                    }
                                }
                                selectedSabreGroupId?.let { id ->
                                    val m = clusterMarkerBySabreId[id]
                                    val g = sabreGroupById[id]
                                    if (m != null && g != null) {
                                        m.icon = sabreGroupIcon(g, isSelected = true)
                                        dirty = true
                                    }
                                }
                            }
                        }
                    }

                    // 4b. OFF-by-default editable Road Controls layer (full rebuild vs. selection-only swap)
                    val roadControlDataChanged = cache.roadControlPins != roadControlPins ||
                        cache.showRoadControls != showRoadControls
                    val roadControlSelectionChanged = cache.selectedRoadControlId != selectedRoadControlId
                    if (roadControlDataChanged) {
                        cache.roadControlPins = roadControlPins
                        cache.selectedRoadControlId = selectedRoadControlId
                        cache.showRoadControls = showRoadControls

                        roadControlMarkers.forEach { oldMarker ->
                            view.overlays.remove(oldMarker)
                            runCatching { oldMarker.onDetach(view) }
                        }
                        roadControlMarkers.clear()
                        roadControlMarkerById.clear()
                        roadControlPinById.clear()

                        if (showRoadControls && roadControlPins.isNotEmpty()) {
                            roadControlPins.forEach { pin ->
                                val isSelected = pin.id == selectedRoadControlId
                                val marker = Marker(view).apply {
                                    position = GeoPoint(pin.latitude, pin.longitude)
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                    isFlat = false
                                    rotation = ProximityRingStyle.ICON_ROTATE_DEG
                                    alpha = if (isSelected) 1.0f else 0.96f
                                    title = pin.controlType.label
                                    snippet = pin.roadName.ifBlank { pin.source.label }
                                    icon = roadControlIcon(pin, isSelected)
                                    setOnMarkerClickListener { _, _ ->
                                        latestOnRoadControlTapped(pin)
                                        true
                                    }
                                }
                                roadControlMarkers.add(marker)
                                roadControlMarkerById[pin.id] = marker
                                roadControlPinById[pin.id] = pin
                                view.overlays.add(marker)
                            }
                        }
                        dirty = true
                    } else if (roadControlSelectionChanged) {
                        val prevRoadControlId = cache.selectedRoadControlId
                        cache.selectedRoadControlId = selectedRoadControlId
                        if (showRoadControls) {
                            prevRoadControlId?.let { id ->
                                val m = roadControlMarkerById[id]
                                val p = roadControlPinById[id]
                                if (m != null && p != null) {
                                    m.alpha = 0.96f
                                    m.icon = roadControlIcon(p, isSelected = false)
                                    dirty = true
                                }
                            }
                            selectedRoadControlId?.let { id ->
                                val m = roadControlMarkerById[id]
                                val p = roadControlPinById[id]
                                if (m != null && p != null) {
                                    m.alpha = 1.0f
                                    m.icon = roadControlIcon(p, isSelected = true)
                                    dirty = true
                                }
                            }
                        }
                    }

                    // 5. High-contrast upright pill badges pinned cleanly below count circles when visible
                    //    (no 1 Hz vehicle avatar context or phantom avatar exclusion on Heatmap)
                    if (zoneBadgeOverlay.updateVerticalAnchorOffsetDp(if (showCountCircles) 30f else 0f)) {
                        dirty = true
                    }
                    val zoneBadges = buildList {
                        spatialClusters.forEach { add(ZoneLabelBadgeOverlay.fromSpatialCluster(it)) }
                        sabreGroups.forEach { add(ZoneLabelBadgeOverlay.fromSabreGroup(it)) }
                        if (showMutedZones) {
                            enabledZones.forEach { add(ZoneLabelBadgeOverlay.fromLockoutZone(it)) }
                        }
                    }
                    if (zoneBadgeOverlay.updateBadges(zoneBadges)) {
                        dirty = true
                    }
                    if (zoneBadges.isNotEmpty()) {
                        if (!view.overlays.contains(zoneBadgeOverlay)) {
                            view.overlays.add(zoneBadgeOverlay)
                            dirty = true
                        }
                    } else if (view.overlays.contains(zoneBadgeOverlay)) {
                        view.overlays.remove(zoneBadgeOverlay)
                        dirty = true
                    }

                    // Ensure satellite vector labels stay at index 0 and MapEventsOverlay stays beneath markers
                    labelsTileOverlay?.let { labelLayer ->
                        if (view.overlays.contains(labelLayer) && view.overlays.firstOrNull() !== labelLayer) {
                            view.overlays.remove(labelLayer)
                            view.overlays.add(0, labelLayer)
                        }
                    }
                    val targetEventsIdx = if (labelsTileOverlay != null && view.overlays.firstOrNull() === labelsTileOverlay) 1 else 0
                    val currentEventsIdx = view.overlays.indexOf(mapEventsOverlay)
                    if (currentEventsIdx != targetEventsIdx) {
                        if (currentEventsIdx >= 0) view.overlays.removeAt(currentEventsIdx)
                        view.overlays.add(targetEventsIdx.coerceAtMost(view.overlays.size), mapEventsOverlay)
                        dirty = true
                    }

                    if (dirty) view.invalidate()
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            )

            // Top-left status pill (end clearance prevents collision with top-right 48dp recenter button on 360dp widths)
            val totalClusterCount = spatialClusters.size + sabreGroups.size
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.canvas.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 10.dp, end = 68.dp, bottom = 10.dp)
                    .testTag("heatmap_map_status_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Whatshot,
                        contentDescription = null,
                        tint = colors.warningAccent,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = when {
                            !hasTomTomKey -> "Add TomTom key in Settings → API Keys & Integrations"
                            !showCountCircles -> "Shading only • Count circles hidden"
                            else -> "$totalClusterCount cluster(s) • Tap circle for signatures"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (hasTomTomKey) colors.textPrimary else RadarAmber,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Top-right recenter map button
            Surface(
                shape = CircleShape,
                color = colors.canvas.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .size(48.dp)
            ) {
                IconButton(
                    onClick = {
                        val liveLoc = RadarAppState.currentLocation.value ?: currentLocation
                        val target = liveLoc
                            ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
                            ?.let { GeoPoint(it.latitude, it.longitude) }
                            ?: spatialClusters.firstOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) }
                            ?: sabreGroups.firstOrNull()?.let { GeoPoint(it.centerLat, it.centerLng) }
                        if (target != null) {
                            mapView.controller.animateTo(target, 13.5, 350L)
                            latestOnMapViewportSettled(target.latitude, target.longitude)
                        }
                    },
                    modifier = Modifier.testTag("recenter_heatmap_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = "Recenter heatmap",
                        tint = SignalEmerald
                    )
                }
            }

            // Bottom-left compact thermal gradient legend (Low -> High)
            val legendCd = stringResource(R.string.heatmap_legend_cd)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = colors.canvas.copy(alpha = 0.90f),
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
                    .semantics(mergeDescendants = true) { contentDescription = legendCd }
                    .testTag("heatmap_thermal_legend")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.heatmap_legend_low),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Box(
                        modifier = Modifier
                            .width(84.dp)
                            .height(8.dp)
                            .background(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        ElectricCyan,
                                        SignalEmerald,
                                        RadarAmber,
                                        LaserCrimson
                                    )
                                ),
                                shape = RoundedCornerShape(4.dp)
                            )
                    )
                    Text(
                        text = stringResource(R.string.heatmap_legend_high),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * Generates polygon vertices for a directional heading cone wedge centered at (centerLat, centerLng)
 * spanning [bearingDeg - halfToleranceDeg, bearingDeg + halfToleranceDeg] at [radiusMeters].
 */
internal fun buildHeadingWedgePoints(
    centerLat: Double,
    centerLng: Double,
    radiusMeters: Double,
    bearingDeg: Double,
    halfToleranceDeg: Double,
    arcSteps: Int = 12
): List<GeoPoint> {
    val points = ArrayList<GeoPoint>(arcSteps + 3)
    val center = GeoPoint(centerLat, centerLng)
    points.add(center)
    val startDeg = bearingDeg - halfToleranceDeg
    val spanDeg = halfToleranceDeg * 2.0
    for (step in 0..arcSteps) {
        val az = startDeg + (spanDeg * step.toDouble() / arcSteps.toDouble())
        points.add(destinationPoint(centerLat, centerLng, radiusMeters, az))
    }
    points.add(center)
    return points
}

private fun destinationPoint(
    latDeg: Double,
    lngDeg: Double,
    distanceMeters: Double,
    bearingDeg: Double
): GeoPoint {
    val angularDist = distanceMeters / EARTH_RADIUS_METERS
    val bearingRad = Math.toRadians(bearingDeg)
    val lat1 = Math.toRadians(latDeg)
    val lng1 = Math.toRadians(lngDeg)

    val sinLat2 = sin(lat1) * cos(angularDist) + cos(lat1) * sin(angularDist) * cos(bearingRad)
    val lat2 = asin(sinLat2.coerceIn(-1.0, 1.0))
    val y = sin(bearingRad) * sin(angularDist) * cos(lat1)
    val x = cos(angularDist) - sin(lat1) * sin(lat2)
    val lng2 = lng1 + atan2(y, x)
    return GeoPoint(Math.toDegrees(lat2), Math.toDegrees(lng2))
}

private val clusterBadgeBoldTypeface: Typeface by lazy { Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
private val clusterHaloPaint: Paint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
private val clusterFillPaint: Paint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
private val clusterStrokePaint: Paint by lazy {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
    }
}
private val clusterMutedStrokePaint: Paint by lazy {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(255, 193, 7)
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
}
private val clusterTextPaint: Paint by lazy {
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        typeface = clusterBadgeBoldTypeface
        textAlign = Paint.Align.CENTER
    }
}

private fun createClusterCountBadgeDrawable(
    context: Context,
    countText: String,
    fillArgb: Int,
    selected: Boolean,
    isMuted: Boolean,
    hasPartialMute: Boolean
): Drawable {
    val density = context.resources.displayMetrics.density
    val sizeDp = if (selected) 40f else 32f
    val sizePx = (sizeDp * density).roundToInt().coerceAtLeast(36)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx / 2f
    val cy = sizePx / 2f
    val r = sizePx * 0.42f

    if (selected) {
        clusterHaloPaint.color = fillArgb
        clusterHaloPaint.alpha = 95
        canvas.drawCircle(cx, cy, sizePx * 0.49f, clusterHaloPaint)
        clusterStrokePaint.color = android.graphics.Color.WHITE
        clusterStrokePaint.strokeWidth = 2.0f * density
        canvas.drawCircle(cx, cy, sizePx * 0.465f, clusterStrokePaint)
    }

    clusterFillPaint.color = fillArgb
    clusterFillPaint.alpha = if (isMuted) 175 else 255
    canvas.drawCircle(cx, cy, r, clusterFillPaint)

    if (isMuted || hasPartialMute) {
        clusterMutedStrokePaint.strokeWidth = (if (selected) 3f else 2.2f) * density
        canvas.drawCircle(cx, cy, r, clusterMutedStrokePaint)
    } else {
        clusterStrokePaint.color = android.graphics.Color.WHITE
        clusterStrokePaint.strokeWidth = (if (selected) 3f else 2f) * density
        canvas.drawCircle(cx, cy, r, clusterStrokePaint)
    }

    clusterTextPaint.textSize = (if (countText.length > 2) 11f else 13f) * density
    val textY = cy - (clusterTextPaint.descent() + clusterTextPaint.ascent()) / 2f
    canvas.drawText(countText, cx, textY, clusterTextPaint)
    return BitmapDrawable(context.resources, bmp)
}

private fun createSelectedRoadControlMarkerDrawable(
    context: Context,
    baseDrawable: Drawable,
    ringArgb: Int
): Drawable {
    val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    val baseW = baseDrawable.intrinsicWidth.takeIf { it > 0 } ?: (30f * density).roundToInt()
    val baseH = baseDrawable.intrinsicHeight.takeIf { it > 0 } ?: (30f * density).roundToInt()
    val padPx = (6f * density).roundToInt().coerceAtLeast(6)
    val sizePx = (maxOf(baseW, baseH) + padPx * 2).coerceAtLeast(40)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx / 2f
    val cy = sizePx / 2f

    clusterHaloPaint.color = ringArgb
    clusterHaloPaint.alpha = 72
    canvas.drawCircle(cx, cy, sizePx * 0.48f, clusterHaloPaint)

    clusterStrokePaint.color = ringArgb
    clusterStrokePaint.strokeWidth = 2.4f * density
    canvas.drawCircle(cx, cy, sizePx * 0.455f, clusterStrokePaint)

    val left = ((sizePx - baseW) / 2f).roundToInt()
    val top = ((sizePx - baseH) / 2f).roundToInt()
    baseDrawable.setBounds(left, top, left + baseW, top + baseH)
    baseDrawable.draw(canvas)
    return BitmapDrawable(context.resources, bmp)
}
