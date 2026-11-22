package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.MyLocation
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.MapThemeResolver
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.PoiMarkerDrawable
import com.example.overlays.VehicleArrowDrawable
import com.example.service.DirectionProgressFormatter
import com.example.service.MapsConfig
import com.example.service.SpeedAutoZoomController
import com.example.state.AircraftTarget
import com.example.state.AlertEncounter
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RoadAlert
import com.example.state.RoutePoi
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.ThreatRouteSegment
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@Composable
internal fun LiveTomTomMapCard(
    currentLocation: Location?,
    currentRoadName: String?,
    alertsAhead: List<RoadAlert>,
    rawAlerts: List<RoadAlert>,
    trafficIncidents: List<TrafficIncident>,
    routePoints: List<LatLngPoint>,
    routePois: List<RoutePoi>,
    activePitStop: RoutePoi?,
    heatmapEncounters: List<AlertEncounter>,
    heatmapClusters: List<HeatMapCluster>,
    selectedCluster: HeatMapCluster?,
    sabreHistory: List<SabreHistoricalAlert>,
    sabreZones: List<SabreHeatZone>,
    selectedSabreZone: SabreHeatZone?,
    aircraftTargets: List<AircraftTarget>,
    visibleBands: Set<RadarBand>,
    showHeatmap: Boolean,
    showSabreHeatmap: Boolean,
    showTraffic: Boolean,
    showWeatherRadar: Boolean,
    showAircraft: Boolean,
    useDarkMap: Boolean,
    viewTheme: MapViewTheme,
    speedMph: Double,
    speedLimitMph: Int?,
    activeRadar: UnidenAlert?,
    unidenState: UnidenConnectionState,
    isMuted: Boolean,
    onClusterSelected: (HeatMapCluster) -> Unit,
    onSabreZoneSelected: (SabreHeatZone) -> Unit,
    onPoiSelected: (RoutePoi) -> Unit,
    onToggleBandGroup: (RadarBandFilterGroup) -> Unit,
    onSetVisibleBands: (Set<RadarBand>) -> Unit,
    onSelectViewTheme: (MapViewTheme) -> Unit,
    onRadarGaugeClick: () -> Unit = {},
    onMuteActiveAlert: () -> Unit = onRadarGaugeClick,
    speedAutoZoomEnabled: Boolean = true,
    distanceToNextTurnMeters: Int? = null,
    threatRouteSegments: List<ThreatRouteSegment> = emptyList(),
    defaultExpandedHeight: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val hasTomTomKey = MapsConfig.hasConfiguredTomTomKey()
    val mapView = remember {
        MapView(context).apply {
            setUseDataConnection(true)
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
            onResume()
        }
    }
    var isMapExpanded by rememberSaveable { mutableStateOf(defaultExpandedHeight) }
    var isFocusedOnCluster by rememberSaveable { mutableStateOf(false) }
    val mapHeight by animateDpAsState(
        targetValue = if (isMapExpanded) 410.dp else 270.dp,
        animationSpec = tween(250),
        label = "mapCardHeight"
    )

    val heatmapProvider = remember { RadarHeatmapTileProvider() }
    val heatmapOverlay = remember { HeatmapOsmdroidOverlay(heatmapProvider) }
    val sabreHeatmapProvider = remember {
        RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
    }
    val sabreHeatmapOverlay = remember { HeatmapOsmdroidOverlay(sabreHeatmapProvider) }
    var trafficOverlay by remember { mutableStateOf<TilesOverlay?>(null) }
    var incidentsTileOverlay by remember { mutableStateOf<TilesOverlay?>(null) }
    var weatherOverlay by remember { mutableStateOf<TilesOverlay?>(null) }
    var labelsTileOverlay by remember { mutableStateOf<TilesOverlay?>(null) }
    val sabreMarkers = remember { mutableListOf<Marker>() }
    val incidentMarkers = remember { mutableListOf<Marker>() }
    val poiMarkers = remember { mutableListOf<Marker>() }
    val clusterPolygons = remember { mutableListOf<Polygon>() }
    val sabreZonePolygons = remember { mutableListOf<Polygon>() }
    val overlayRenderer = remember { CarMapOverlayRenderer() }
    var carMarker by remember { mutableStateOf<Marker?>(null) }
    var previousLocation by remember { mutableStateOf<Location?>(null) }
    var lastArrowBearing by remember { mutableStateOf(0f) }
    var initialCentered by remember { mutableStateOf(false) }
    val autoZoomController = remember { SpeedAutoZoomController() }
    var isAutoZoomPaused by remember { mutableStateOf(false) }
    val isProgrammaticCameraMove = remember { AtomicBoolean(false) }

    val renderCache = remember {
        object {
            var useDarkMap: Boolean? = null
            var viewTheme: MapViewTheme? = null
            var routePois: List<RoutePoi>? = null
            var activePitStopId: String? = null
            var alertsAhead: List<RoadAlert>? = null
            var rawAlerts: List<RoadAlert>? = null
            var trafficIncidents: List<TrafficIncident>? = null
            var heatmapEncounters: List<AlertEncounter>? = null
            var clusters: List<HeatMapCluster>? = null
            var showHeatmap: Boolean? = null
            var sabreHistory: List<SabreHistoricalAlert>? = null
            var sabreZones: List<SabreHeatZone>? = null
            var showSabreHeatmap: Boolean? = null
            var selectedSabreZoneId: String? = null
            var showTraffic: Boolean? = null
            var trafficIsDark: Boolean? = null
            var showWeatherRadar: Boolean? = null
            var selectedClusterId: String? = null
        }
    }

    LaunchedEffect(mapView, selectedCluster?.id, selectedSabreZone?.id) {
        when {
            selectedCluster != null -> {
                isFocusedOnCluster = true
                isProgrammaticCameraMove.set(true)
                mapView.controller.animateTo(
                    GeoPoint(selectedCluster.centerLat, selectedCluster.centerLng),
                    14.2,
                    400L
                )
                mapView.post { isProgrammaticCameraMove.set(false) }
            }
            selectedSabreZone != null -> {
                isFocusedOnCluster = true
                isProgrammaticCameraMove.set(true)
                mapView.controller.animateTo(
                    GeoPoint(selectedSabreZone.centerLat, selectedSabreZone.centerLng),
                    14.2,
                    400L
                )
                mapView.post { isProgrammaticCameraMove.set(false) }
            }
            else -> {
                isFocusedOnCluster = false
            }
        }
    }

    LaunchedEffect(
        mapView,
        currentLocation,
        speedMph,
        speedAutoZoomEnabled,
        isFocusedOnCluster,
        distanceToNextTurnMeters
    ) {
        val loc = currentLocation ?: return@LaunchedEffect
        val geo = GeoPoint(loc.latitude, loc.longitude)
        val prev = previousLocation
        val displayBearing = when {
            loc.hasBearing() -> loc.bearing
            prev != null && prev.distanceTo(loc) >= 4f -> prev.bearingTo(loc)
            else -> lastArrowBearing
        }
        lastArrowBearing = displayBearing
        previousLocation = Location(loc)

        val marker = carMarker ?: Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = "Vehicle"
            icon = VehicleArrowDrawable.create(context, sizeDp = 42f)
            carMarker = this
        }
        marker.position = geo
        marker.rotation = -displayBearing
        mapView.overlays.remove(marker)
        mapView.overlays.add(marker)
        if (!isFocusedOnCluster && !isAutoZoomPaused) {
            isProgrammaticCameraMove.set(true)
            if (!initialCentered) {
                initialCentered = true
                val initialZoom = if (speedAutoZoomEnabled) {
                    autoZoomController.computeNextZoom(
                        rawSpeedMph = speedMph,
                        enabled = true,
                        distanceToNextTurnMeters = distanceToNextTurnMeters,
                        force = true
                    ) ?: SpeedAutoZoomController.targetZoomForSpeed(speedMph, distanceToNextTurnMeters)
                } else {
                    14.0
                }
                mapView.controller.setZoom(initialZoom)
                mapView.controller.setCenter(geo)
            } else {
                mapView.controller.animateTo(geo)
                if (speedAutoZoomEnabled) {
                    val targetZoom = autoZoomController.computeNextZoom(
                        rawSpeedMph = speedMph,
                        enabled = true,
                        distanceToNextTurnMeters = distanceToNextTurnMeters
                    )
                    if (targetZoom != null) {
                        mapView.controller.setZoom(targetZoom)
                    }
                }
            }
            mapView.post { isProgrammaticCameraMove.set(false) }
        }
        mapView.invalidate()
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val userGestureListener = object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                if (!isProgrammaticCameraMove.get() && initialCentered) {
                    autoZoomController.pauseForManualZoom()
                    isAutoZoomPaused = true
                }
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean {
                if (!isProgrammaticCameraMove.get() && initialCentered) {
                    autoZoomController.pauseForManualZoom()
                    isAutoZoomPaused = true
                }
                return false
            }
        }
        mapView.addMapListener(userGestureListener)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> runCatching { mapView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { mapView.onPause() }
                Lifecycle.Event.ON_DESTROY -> runCatching { mapView.onDetach() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.removeMapListener(userGestureListener)
            overlayRenderer.reset()
            runCatching {
                trafficOverlay?.onDetach(mapView)
                incidentsTileOverlay?.onDetach(mapView)
                weatherOverlay?.onDetach(mapView)
                labelsTileOverlay?.onDetach(mapView)
                mapView.onPause()
                mapView.onDetach()
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(mapHeight)
                .testTag("live_navigation_map")
        ) {
            AndroidView(
                factory = {
                    mapView.apply {
                        applyTileStackToMapView(
                            mapView = this,
                            context = context,
                            useDarkMap = useDarkMap,
                            viewTheme = viewTheme,
                            existingLabelsOverlay = labelsTileOverlay,
                            clearCache = false,
                            onLabelsOverlayUpdated = { updated -> labelsTileOverlay = updated }
                        )
                        renderCache.useDarkMap = useDarkMap
                        renderCache.viewTheme = viewTheme
                    }
                },
                update = { view ->
                    var needsInvalidate = false

                    if (renderCache.useDarkMap != useDarkMap ||
                        renderCache.viewTheme != viewTheme
                    ) {
                        renderCache.useDarkMap = useDarkMap
                        renderCache.viewTheme = viewTheme
                        applyTileStackToMapView(
                            mapView = view,
                            context = context,
                            useDarkMap = useDarkMap,
                            viewTheme = viewTheme,
                            existingLabelsOverlay = labelsTileOverlay,
                            clearCache = true,
                            onLabelsOverlayUpdated = { updated -> labelsTileOverlay = updated }
                        )
                        needsInvalidate = true
                    }

                    // 0. TomTom Orbis Traffic Flow v2 + Orbis Traffic Incidents v1 Tiles
                    val tomTomKey = MapsConfig.tomTomApiKey()
                    val wantTraffic = showTraffic && !tomTomKey.isNullOrBlank()
                    val trafficThemeChanged = wantTraffic && renderCache.trafficIsDark != useDarkMap
                    if (renderCache.showTraffic != wantTraffic || trafficThemeChanged) {
                        renderCache.showTraffic = wantTraffic
                        renderCache.trafficIsDark = useDarkMap
                        trafficOverlay?.let { existing ->
                            runCatching { existing.onDetach(view) }
                            view.overlays.remove(existing)
                        }
                        trafficOverlay = null
                        incidentsTileOverlay?.let { existing ->
                            runCatching { existing.onDetach(view) }
                            view.overlays.remove(existing)
                        }
                        incidentsTileOverlay = null
                        if (wantTraffic) {
                            val key = requireNotNull(tomTomKey)
                            val flow = MapOverlaysRepository.createTomTomTrafficOsmdroidOverlay(
                                context = context,
                                apiKey = key,
                                isDark = useDarkMap
                            ).also { trafficOverlay = it }
                            val incidents = MapOverlaysRepository.createTomTomIncidentsOsmdroidOverlay(
                                context = context,
                                apiKey = key,
                                isDark = useDarkMap
                            ).also { incidentsTileOverlay = it }
                            val baseInsert = if (labelsTileOverlay != null && view.overlays.contains(labelsTileOverlay)) 1 else 0
                            view.overlays.add(baseInsert.coerceAtMost(view.overlays.size), flow)
                            view.overlays.add((baseInsert + 1).coerceAtMost(view.overlays.size), incidents)
                        }
                        needsInvalidate = true
                    }

                    // 1. NWS NEXRAD Precipitation Layer (lazily created only when enabled)
                    if (renderCache.showWeatherRadar != showWeatherRadar) {
                        renderCache.showWeatherRadar = showWeatherRadar
                        if (showWeatherRadar) {
                            val wx = weatherOverlay ?: MapOverlaysRepository.createNexradOsmdroidOverlay(context).also {
                                weatherOverlay = it
                            }
                            if (!view.overlays.contains(wx)) {
                                val insertIdx = if (labelsTileOverlay != null && view.overlays.contains(labelsTileOverlay)) 1 else 0
                                view.overlays.add(insertIdx.coerceAtMost(view.overlays.size), wx)
                            }
                        } else {
                            weatherOverlay?.let { existing ->
                                runCatching { existing.onDetach(view) }
                                view.overlays.remove(existing)
                            }
                            weatherOverlay = null
                        }
                        needsInvalidate = true
                    }

                    // 2. Heatmap Tile Overlay
                    if (showHeatmap && heatmapEncounters.isNotEmpty()) {
                        val listChanged = renderCache.heatmapEncounters !== heatmapEncounters &&
                            renderCache.heatmapEncounters != heatmapEncounters
                        if (listChanged || !view.overlays.contains(heatmapOverlay)) {
                            val datasetUpdated = heatmapProvider.updateEncounters(heatmapEncounters)
                            renderCache.heatmapEncounters = heatmapEncounters
                            heatmapOverlay.isEnabled = true
                            if (!view.overlays.contains(heatmapOverlay)) {
                                view.overlays.add(heatmapOverlay)
                            }
                            if (datasetUpdated) {
                                heatmapOverlay.invalidateTiles(view)
                            }
                            needsInvalidate = true
                        }
                    } else if (view.overlays.contains(heatmapOverlay)) {
                        heatmapOverlay.isEnabled = false
                        view.overlays.remove(heatmapOverlay)
                        renderCache.heatmapEncounters = null
                        needsInvalidate = true
                    }

                    // 2b. Historical SABRE Alert Heatmap Tile Overlay
                    if (showSabreHeatmap && sabreHistory.isNotEmpty()) {
                        val sabreChanged = renderCache.sabreHistory !== sabreHistory &&
                            renderCache.sabreHistory != sabreHistory
                        if (sabreChanged || !view.overlays.contains(sabreHeatmapOverlay)) {
                            val datasetUpdated = sabreHeatmapProvider.updateSabreAlerts(sabreHistory)
                            renderCache.sabreHistory = sabreHistory
                            sabreHeatmapOverlay.isEnabled = true
                            if (!view.overlays.contains(sabreHeatmapOverlay)) {
                                view.overlays.add(sabreHeatmapOverlay)
                            }
                            if (datasetUpdated) {
                                sabreHeatmapOverlay.invalidateTiles(view)
                            }
                            needsInvalidate = true
                        }
                    } else if (view.overlays.contains(sabreHeatmapOverlay)) {
                        sabreHeatmapOverlay.isEnabled = false
                        view.overlays.remove(sabreHeatmapOverlay)
                        renderCache.sabreHistory = null
                        needsInvalidate = true
                    }

                    // 3. Hotspot Rings (R8 + Historical SABRE Zones)
                    val selectedId = selectedCluster?.id
                    val clustersChanged = renderCache.showHeatmap != showHeatmap ||
                        renderCache.selectedClusterId != selectedId ||
                        (renderCache.clusters !== heatmapClusters && renderCache.clusters != heatmapClusters)
                    if (clustersChanged) {
                        renderCache.showHeatmap = showHeatmap
                        renderCache.clusters = heatmapClusters
                        renderCache.selectedClusterId = selectedId
                        view.overlays.removeAll(clusterPolygons)
                        clusterPolygons.clear()
                        if (showHeatmap) {
                            heatmapClusters.take(20).forEach { cluster ->
                                val isSelected = cluster.id == selectedId
                                val ringColor = when (cluster.dominantBand) {
                                    RadarBand.LASER, RadarBand.KA -> LaserCrimson
                                    RadarBand.MRCD, RadarBand.POP -> RadarAmber
                                    else -> ElectricCyan
                                }
                                val circle = Polygon(view).apply {
                                    points = Polygon.pointsAsCircle(
                                        GeoPoint(cluster.centerLat, cluster.centerLng),
                                        if (isSelected) 310.0 else 260.0
                                    )
                                    outlinePaint.color = ringColor.copy(alpha = if (isSelected) 0.96f else 0.72f).toArgb()
                                    outlinePaint.strokeWidth = if (isSelected) 5.5f else 3f
                                    fillPaint.color = ringColor.copy(alpha = if (isSelected) 0.24f else 0.14f).toArgb()
                                    setOnClickListener { _, _, _ ->
                                        onClusterSelected(cluster)
                                        true
                                    }
                                }
                                clusterPolygons.add(circle)
                                view.overlays.add(circle)
                            }
                        }
                        needsInvalidate = true
                    }

                    val selectedSabreId = selectedSabreZone?.id
                    val sabreZonesChanged = renderCache.showSabreHeatmap != showSabreHeatmap ||
                        renderCache.selectedSabreZoneId != selectedSabreId ||
                        (renderCache.sabreZones !== sabreZones && renderCache.sabreZones != sabreZones)
                    if (sabreZonesChanged) {
                        renderCache.showSabreHeatmap = showSabreHeatmap
                        renderCache.sabreZones = sabreZones
                        renderCache.selectedSabreZoneId = selectedSabreId
                        view.overlays.removeAll(sabreZonePolygons)
                        sabreZonePolygons.clear()
                        if (showSabreHeatmap) {
                            sabreZones.take(20).forEach { zone ->
                                val isSelected = zone.id == selectedSabreId
                                val ringColor = when (zone.dominantType) {
                                    SabreAlertType.SPEED_TRAP, SabreAlertType.POLICE -> LaserCrimson
                                    SabreAlertType.CAMERA -> RadarAmber
                                    else -> ElectricCyan
                                }
                                val circle = Polygon(view).apply {
                                    points = Polygon.pointsAsCircle(
                                        GeoPoint(zone.centerLat, zone.centerLng),
                                        if (isSelected) 340.0 else 290.0
                                    )
                                    outlinePaint.color = ringColor.copy(alpha = if (isSelected) 0.95f else 0.65f).toArgb()
                                    outlinePaint.strokeWidth = if (isSelected) 5.5f else 3f
                                    fillPaint.color = ringColor.copy(alpha = if (isSelected) 0.22f else 0.11f).toArgb()
                                    setOnClickListener { _, _, _ ->
                                        onSabreZoneSelected(zone)
                                        true
                                    }
                                }
                                sabreZonePolygons.add(circle)
                                view.overlays.add(circle)
                            }
                        }
                        needsInvalidate = true
                    }

                    // 4. Threat-Colored Route Corridor Polylines (Signature-gated)
                    if (overlayRenderer.renderRouteCorridor(view, routePoints, threatRouteSegments)) {
                        needsInvalidate = true
                    }

                    // 5. SABRE Markers
                    val alertsChanged = (renderCache.alertsAhead !== alertsAhead && renderCache.alertsAhead != alertsAhead) ||
                        (renderCache.rawAlerts !== rawAlerts && renderCache.rawAlerts != rawAlerts)
                    if (alertsChanged) {
                        renderCache.alertsAhead = alertsAhead
                        renderCache.rawAlerts = rawAlerts
                        view.overlays.removeAll(sabreMarkers)
                        sabreMarkers.clear()
                        val aheadIds = alertsAhead.map { it.id }.toSet()
                        alertsAhead.forEach { alert ->
                            val markerColor = when (alert.type) {
                                SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> ElectricCyan.toArgb()
                                SabreAlertType.ACCIDENT -> LaserCrimson.toArgb()
                                SabreAlertType.CAMERA -> android.graphics.Color.rgb(168, 85, 247)
                                else -> RadarAmber.toArgb()
                            }
                            val m = Marker(view).apply {
                                position = GeoPoint(alert.lat, alert.lng)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = alert.label
                                snippet = "${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi ahead • +${alert.confidenceThumbs}"
                                icon = createCircleBadgeDrawable(context, markerColor, android.graphics.Color.BLACK, 24)
                            }
                            sabreMarkers.add(m)
                            view.overlays.add(m)
                        }
                        rawAlerts.filterNot { it.id in aheadIds }.forEach { alert ->
                            val m = Marker(view).apply {
                                position = GeoPoint(alert.lat, alert.lng)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = "${alert.label} (Off Corridor)"
                                snippet = "${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi away • filtered"
                                alpha = 0.42f
                                icon = createCircleBadgeDrawable(context, ElectricCyan.toArgb(), android.graphics.Color.DKGRAY, 18)
                            }
                            sabreMarkers.add(m)
                            view.overlays.add(m)
                        }
                        needsInvalidate = true
                    }

                    // 5b. TomTom Traffic Incident Details v5 Markers
                    val incidentsChanged = renderCache.trafficIncidents !== trafficIncidents &&
                        renderCache.trafficIncidents != trafficIncidents
                    if (incidentsChanged) {
                        renderCache.trafficIncidents = trafficIncidents
                        view.overlays.removeAll(incidentMarkers)
                        incidentMarkers.clear()
                        trafficIncidents.take(16).forEach { incident ->
                            val markerColor = when (incident.category) {
                                TrafficIncidentCategory.ACCIDENT,
                                TrafficIncidentCategory.ROAD_CLOSED -> LaserCrimson.toArgb()
                                else -> RadarAmber.toArgb()
                            }
                            val m = Marker(view).apply {
                                position = GeoPoint(incident.lat, incident.lng)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = incident.shortBanner()
                                snippet = incident.description.ifBlank { incident.roadNumber }
                                icon = createCircleBadgeDrawable(
                                    context,
                                    markerColor,
                                    android.graphics.Color.WHITE,
                                    24
                                )
                            }
                            incidentMarkers.add(m)
                            view.overlays.add(m)
                        }
                        needsInvalidate = true
                    }

                    // 6. ADS-B Aircraft Markers (LE/orbiting highlights, signature-gated)
                    if (overlayRenderer.renderAircraftMarkers(
                            map = view,
                            showAircraft = showAircraft,
                            targets = aircraftTargets
                        ) { fillArgb, strokeArgb, sizePx ->
                            createCircleBadgeDrawable(context, fillArgb, strokeArgb, sizePx)
                        }
                    ) {
                        needsInvalidate = true
                    }

                    // 6b. TomTom Along-Route POI & Active Pit-Stop Markers
                    val pitStopId = activePitStop?.id
                    val poisChanged = (renderCache.routePois !== routePois && renderCache.routePois != routePois) ||
                        renderCache.activePitStopId != pitStopId
                    if (poisChanged) {
                        renderCache.routePois = routePois
                        renderCache.activePitStopId = pitStopId
                        view.overlays.removeAll(poiMarkers)
                        poiMarkers.clear()
                        val displayPois = buildList {
                            activePitStop?.let { add(it) }
                            routePois.forEach { poi ->
                                if (poi.id != pitStopId) add(poi)
                            }
                        }.take(24)
                        displayPois.forEach { poi ->
                            val isStop = poi.id == pitStopId
                            val m = Marker(view).apply {
                                position = GeoPoint(poi.lat, poi.lng)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = if (isStop) "★ Stop: ${poi.name}" else poi.name
                                snippet = "${poi.category.shortLabel} • ${poi.formattedDetourLabel()}"
                                icon = PoiMarkerDrawable.create(
                                    context = context,
                                    category = poi.category,
                                    sizeDp = if (isStop) 34f else 26f,
                                    isActivePitStop = isStop
                                )
                                setOnMarkerClickListener { _, _ ->
                                    onPoiSelected(poi)
                                    true
                                }
                            }
                            poiMarkers.add(m)
                            view.overlays.add(m)
                        }
                        needsInvalidate = true
                    }

                    // Keep directional vehicle arrow on top of route/traffic/marker overlays
                    carMarker?.let { vehicle ->
                        if (view.overlays.contains(vehicle) && view.overlays.lastOrNull() !== vehicle) {
                            view.overlays.remove(vehicle)
                            view.overlays.add(vehicle)
                        }
                    }

                    if (needsInvalidate) {
                        view.invalidate()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (activeRadar != null) {
                EnlargedMapRadarAlertBanner(
                    alert = activeRadar,
                    isMuted = isMuted,
                    onClick = onMuteActiveAlert,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                )
            } else {
                val hasR8Points = showHeatmap && heatmapEncounters.isNotEmpty()
                val hasSabrePoints = showSabreHeatmap && sabreHistory.isNotEmpty()
                if (hasR8Points || hasSabrePoints) {
                    HeatmapDensityLegendPill(
                        clusterCount = if (hasR8Points) heatmapClusters.size else 0,
                        encounterCount = if (hasR8Points) heatmapEncounters.size else 0,
                        sabreZoneCount = if (hasSabrePoints) sabreZones.size else 0,
                        sabreReportCount = if (hasSabrePoints) sabreHistory.size else 0,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MapViewThemePickerButton(
                        selectedTheme = viewTheme,
                        onSelectTheme = onSelectViewTheme,
                        buttonTestTag = "map_theme_picker_button"
                    )

                    RadarBandFilterMenuButton(
                        visibleBands = visibleBands,
                        onToggleBandGroup = onToggleBandGroup,
                        onSetVisibleBands = onSetVisibleBands,
                        buttonTestTag = "map_band_filter_button",
                        compactOverlay = true
                    )

                    if ((isFocusedOnCluster || isAutoZoomPaused) && currentLocation != null) {
                        Surface(
                            shape = CircleShape,
                            color = CockpitObsidian.copy(alpha = 0.85f),
                            border = BorderStroke(1.dp, CockpitOutline),
                            modifier = Modifier.size(48.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    isFocusedOnCluster = false
                                    isAutoZoomPaused = false
                                    autoZoomController.resumeAutoZoom()
                                    currentLocation?.let { loc ->
                                        isProgrammaticCameraMove.set(true)
                                        val recenterZoom = if (speedAutoZoomEnabled) {
                                            autoZoomController.computeNextZoom(
                                                rawSpeedMph = speedMph,
                                                enabled = true,
                                                distanceToNextTurnMeters = distanceToNextTurnMeters,
                                                force = true
                                            ) ?: SpeedAutoZoomController.targetZoomForSpeed(speedMph, distanceToNextTurnMeters)
                                        } else {
                                            14.0
                                        }
                                        mapView.controller.animateTo(
                                            GeoPoint(loc.latitude, loc.longitude),
                                            recenterZoom,
                                            400L
                                        )
                                        mapView.post { isProgrammaticCameraMove.set(false) }
                                    }
                                },
                                modifier = Modifier.testTag("map_recenter_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MyLocation,
                                    contentDescription = "Recenter map on vehicle",
                                    tint = SignalEmerald
                                )
                            }
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = CockpitObsidian.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, CockpitOutline),
                        modifier = Modifier.size(48.dp)
                    ) {
                        IconButton(
                            onClick = { isMapExpanded = !isMapExpanded },
                            modifier = Modifier.testTag("toggle_map_expand_button")
                        ) {
                            Icon(
                                imageVector = if (isMapExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                contentDescription = if (isMapExpanded) "Collapse map" else "Expand map",
                                tint = ElectricCyan
                            )
                        }
                    }
                }
            }

            if (!hasTomTomKey && activeRadar == null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CockpitObsidian.copy(alpha = 0.92f),
                    border = BorderStroke(1.2.dp, RadarAmber.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 20.dp)
                        .testTag("tomtom_key_setup_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = RadarAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = stringResource(R.string.tomtom_key_setup_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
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

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!currentRoadName.isNullOrBlank()) {
                    val travelingPillText = DirectionProgressFormatter.formatNowTraveling(
                        bearingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble(),
                        roadName = currentRoadName
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CockpitObsidian.copy(alpha = 0.88f),
                        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.5f)),
                        modifier = Modifier.testTag("map_current_road_pill")
                    ) {
                        Text(
                            text = travelingPillText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ElectricCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                HudSpeedRadarGaugeOverlay(
                    speedMph = speedMph,
                    speedLimitMph = speedLimitMph,
                    activeRadar = activeRadar,
                    unidenState = unidenState,
                    isMuted = isMuted,
                    compact = true,
                    onRadarGaugeClick = onRadarGaugeClick
                )
            }
        }
    }
}

private fun createCircleBadgeDrawable(
    context: Context,
    fillArgb: Int,
    strokeArgb: Int,
    sizePx: Int
): Drawable {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val radius = sizePx * 0.42f
    val center = sizePx * 0.5f
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillArgb
        style = Paint.Style.FILL
    }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = strokeArgb
        style = Paint.Style.STROKE
        strokeWidth = sizePx * 0.14f
    }
    canvas.drawCircle(center, center, radius, fillPaint)
    canvas.drawCircle(center, center, radius, strokePaint)
    return BitmapDrawable(context.resources, bmp)
}

internal fun applyTileStackToMapView(
    mapView: MapView,
    context: Context,
    useDarkMap: Boolean,
    viewTheme: MapViewTheme,
    existingLabelsOverlay: TilesOverlay?,
    clearCache: Boolean,
    onLabelsOverlayUpdated: (TilesOverlay?) -> Unit
) {
    val stack = MapThemeResolver.resolveTileStack(useDarkMap, viewTheme)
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
    if (sourceChanged) {
        mapView.setTileSource(stack.baseTileSource)
    }
    syncLabelTileOverlay(mapView, context, stack.overlayTileSource, existingLabelsOverlay, onLabelsOverlayUpdated)
    mapView.invalidate()
}

private fun syncLabelTileOverlay(
    mapView: MapView,
    context: Context,
    labelSource: org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase?,
    existingOverlay: TilesOverlay?,
    onUpdated: (TilesOverlay?) -> Unit
) {
    existingOverlay?.let { existing ->
        runCatching { existing.onDetach(mapView) }
        mapView.overlays.remove(existing)
    }
    if (labelSource == null) {
        onUpdated(null)
        return
    }
    val provider = org.osmdroid.tileprovider.MapTileProviderBasic(context.applicationContext, labelSource).apply {
        setUseDataConnection(true)
    }
    val overlay = TilesOverlay(provider, context).apply {
        loadingBackgroundColor = android.graphics.Color.TRANSPARENT
        loadingLineColor = android.graphics.Color.TRANSPARENT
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
