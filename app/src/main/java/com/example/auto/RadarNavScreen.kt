package com.example.auto

import android.Manifest
import android.app.Presentation
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.heatmap.SabreAlertHistoryStore
import com.example.overlays.MapOverlaysRepository
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.state.AlertEncounter
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.ThreatBanner
import com.example.state.ThreatSummaryStatus
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Primary Android Auto Screen rendering an OpenMaps (osmdroid) canvas onto a VirtualDisplay,
 * paired with a live dark-glass Radar & Telemetry HUD overlay respecting SurfaceCallback stableArea,
 * SABRE road alert markers, Heatmap + NEXRAD layers, OSRM RoutingInfo + TravelEstimate,
 * and non-blocking AppManager heads-up Alerts.
 */
class RadarNavScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val encounterStore = AlertEncounterStore(carContext.applicationContext)
    private val sabreHistoryStore = SabreAlertHistoryStore(carContext.applicationContext)

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var osmMapView: MapView? = null
    private val sabreMarkers = mutableListOf<Marker>()
    private val clusterPolygons = mutableListOf<Polygon>()
    private val sabreZonePolygons = mutableListOf<Polygon>()
    private var corridorPolyline: Polyline? = null
    private var vehicleMarker: Marker? = null
    private val heatmapTileProvider = RadarHeatmapTileProvider()
    private val heatmapOverlay = HeatmapOsmdroidOverlay(heatmapTileProvider)
    private val sabreHeatmapTileProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
    private val sabreHeatmapOverlay = HeatmapOsmdroidOverlay(sabreHeatmapTileProvider)
    private var weatherTileOverlay: TilesOverlay? = null
    private var labelTileOverlay: TilesOverlay? = null

    private var hudContainer: LinearLayout? = null
    private var hudGaugeView: HudSpeedRadarGaugeView? = null
    private var hudSabreText: TextView? = null
    private var hudVoiceText: TextView? = null
    private var lastStableArea: Rect = Rect()
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    private var navStepPreview: NavStepPreview? = RadarAppState.navStepPreview.value
    private var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    private var unidenState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var speedMph: Double = RadarAppState.currentSpeedMph.value
    private var speedLimitMph: Int? = RadarAppState.speedLimitMph.value
    private var aheadAlerts: List<RoadAlert> = RadarAppState.filteredSabreAlerts.value
    private var rawAlerts: List<RoadAlert> = RadarAppState.rawSabreAlerts.value
    private var routePoints: List<LatLngPoint> = RadarAppState.routePoints.value
    private var filteredEncounters: List<AlertEncounter> = emptyList()
    private var hotspotClusters: List<HeatMapCluster> = emptyList()
    private var sabreHistoricalAlerts: List<SabreHistoricalAlert> = emptyList()
    private var sabreHeatZones: List<SabreHeatZone> = emptyList()
    private var lastRenderedEncounters: List<AlertEncounter>? = null
    private var lastRenderedClusters: List<HeatMapCluster>? = null
    private var lastRenderedHeatmapEnabled: Boolean? = null
    private var lastRenderedSabreHistory: List<SabreHistoricalAlert>? = null
    private var lastRenderedSabreZones: List<SabreHeatZone>? = null
    private var lastRenderedSabreHeatmapEnabled: Boolean? = null
    private var lastRenderedRoutePoints: List<LatLngPoint>? = null
    private var lastRenderedAheadAlerts: List<RoadAlert>? = null
    private var lastRenderedRawAlerts: List<RoadAlert>? = null
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value
    private var lastVoiceToastState: VoiceListeningState? = null
    private var lastThreatSummaryToastAtMs: Long = 0L
    private var lastAppliedDarkTheme: Boolean? = null
    private var lastAppliedViewTheme: MapViewTheme? = null
    private var lastAppliedTileProvider: OpenMapsTileProvider? = null
    private var lastHudOverlayIsNight: Boolean? = null
    private var lastAlertId = 100

    private val navigationManager: NavigationManager =
        carContext.getCarService(NavigationManager::class.java)

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)

        navigationManager.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                RadarAppState.stopNavigation()
            }

            override fun onAutoDriveEnabled() {
                NavigatorHolder.enableAutoDriveSimulation()
            }
        })

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                screenScope.cancel()
                releaseSurfaceResources()
                navigationManager.clearNavigationManagerCallback()
            }
        })

        screenScope.launch {
            combine(
                encounterStore.encountersFlow,
                RadarAppState.heatmapFilterMode,
                RadarAppState.visibleHeatmapBands
            ) { list, mode, bands ->
                val filtered = HeatmapClusterEngine.filterEncounters(list, mode, bands)
                val clusters = HeatmapClusterEngine.buildClusters(filtered).take(15)
                filtered to clusters
            }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { (filtered, clusters) ->
                    filteredEncounters = filtered
                    hotspotClusters = clusters
                    renderMapOverlays()
                }
        }
        screenScope.launch {
            sabreHistoryStore.historyFlow
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { history ->
                    sabreHistoricalAlerts = history
                    sabreHeatZones = HeatmapClusterEngine.buildSabreZones(history).take(15)
                    renderMapOverlays()
                }
        }
        screenScope.launch {
            RadarAppState.rawSabreAlerts.collect { raw ->
                rawAlerts = raw
                renderSabreMarkers()
            }
        }
        screenScope.launch {
            RadarAppState.routePoints.collect { points ->
                routePoints = points
                renderRouteCorridor()
            }
        }
        screenScope.launch {
            RadarAppState.currentLocation.collect { loc ->
                if (loc != null) {
                    updateVehiclePosition(loc)
                }
            }
        }
        screenScope.launch {
            RadarAppState.settings.collect {
                renderMapOverlays()
            }
        }
        screenScope.launch {
            MapThemeResolver.activeTileProvider.collect {
                applyAutomaticMapStyle()
            }
        }

        RadarAppState.navStepPreviewLiveData.observe(this) { preview ->
            navStepPreview = preview
            invalidate()
        }
        RadarAppState.activeThreatEvent.observe(this) { threat ->
            threat?.let { showCarHeadsUpAlert(it) }
        }
        RadarAppState.filteredSabreAlertsLiveData.observe(this) { alerts ->
            aheadAlerts = alerts
            renderSabreMarkers()
            updateHudOverlay()
        }
        RadarAppState.activeRadarAlertLiveData.observe(this) { alert ->
            activeRadar = alert
            updateHudOverlay()
            invalidate()
        }
        RadarAppState.unidenConnectionStateLiveData.observe(this) { state ->
            unidenState = state
            updateHudOverlay()
            invalidate()
        }
        RadarAppState.currentSpeedMphLiveData.observe(this) { mph ->
            speedMph = mph
            applyAutomaticMapStyle()
            updateHudOverlay()
        }
        RadarAppState.speedLimitMphLiveData.observe(this) { limit ->
            speedLimitMph = limit
            updateHudOverlay()
        }
        RadarAppState.carDarkModeLiveData.observe(this) {
            applyAutomaticMapStyle()
            updateHudOverlay()
        }
        RadarAppState.mapStyleModeLiveData.observe(this) {
            applyAutomaticMapStyle()
            updateHudOverlay()
        }
        RadarAppState.mapViewThemeLiveData.observe(this) {
            applyAutomaticMapStyle()
            updateHudOverlay()
        }
        RadarAppState.voiceStateLiveData.observe(this) { state ->
            voiceState = state
            if (state != lastVoiceToastState) {
                lastVoiceToastState = state
                when (state) {
                    is VoiceListeningState.Executed -> {
                        CarToast.makeText(carContext, state.feedback, CarToast.LENGTH_SHORT).show()
                    }
                    is VoiceListeningState.Error -> {
                        CarToast.makeText(carContext, state.message, CarToast.LENGTH_LONG).show()
                    }
                    else -> Unit
                }
            }
            updateHudOverlay()
            invalidate()
        }
        RadarAppState.r8ThreatSummaryLiveData.observe(this) { status ->
            if (status is ThreatSummaryStatus.Ready &&
                status.summary.generatedAtMs > lastThreatSummaryToastAtMs
            ) {
                lastThreatSummaryToastAtMs = status.summary.generatedAtMs
                CarToast.makeText(
                    carContext,
                    "R8 ${status.summary.threatLevel}: ${status.summary.headline}",
                    CarToast.LENGTH_SHORT
                ).show()
            }
        }
        RadarAppState.tripCompletedLiveData.observe(this) { completed ->
            if (completed) {
                CarToast.makeText(
                    carContext,
                    "Trip finished • Auto will disconnect and exit on unplug",
                    CarToast.LENGTH_SHORT
                ).show()
                invalidate()
            }
        }
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        if (surfaceContainer.width <= 0 || surfaceContainer.height <= 0) return

        surfaceWidth = surfaceContainer.width
        surfaceHeight = surfaceContainer.height
        releaseSurfaceResources()

        val displayManager = carContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        virtualDisplay = displayManager.createVirtualDisplay(
            "RadarNavAutoDisplay",
            surfaceContainer.width,
            surfaceContainer.height,
            surfaceContainer.dpi,
            surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        )

        presentation = Presentation(carContext, virtualDisplay!!.display).apply {
            val root = FrameLayout(carContext)
            val mapView = MapView(carContext).apply {
                setUseDataConnection(true)
                isHorizontalMapRepetitionEnabled = true
                isVerticalMapRepetitionEnabled = false
                setMultiTouchControls(false)
                zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                isTilesScaledToDpi = true
                minZoomLevel = 3.0
                maxZoomLevel = 19.0
                controller.setZoom(14.5)
                val initialLoc = RadarAppState.currentLocation.value
                controller.setCenter(
                    if (initialLoc != null) GeoPoint(initialLoc.latitude, initialLoc.longitude)
                    else GeoPoint(34.0522, -118.2437)
                )
            }
            osmMapView = mapView
            root.addView(
                mapView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            val overlay = buildHudOverlayView(carContext)
            hudContainer = overlay
            root.addView(overlay, buildOverlayLayoutParams())
            setContentView(root)

            mapView.onResume()
            lastAppliedDarkTheme = null
            lastAppliedViewTheme = null
            lastAppliedTileProvider = null
            lastRenderedEncounters = null
            lastRenderedClusters = null
            lastRenderedHeatmapEnabled = null
            lastRenderedSabreHistory = null
            lastRenderedSabreZones = null
            lastRenderedSabreHeatmapEnabled = null
            lastRenderedRoutePoints = null
            lastRenderedAheadAlerts = null
            lastRenderedRawAlerts = null
            applyAutomaticMapStyle()
            renderRouteCorridor()
            renderSabreMarkers()
            renderMapOverlays()
            RadarAppState.currentLocation.value?.let { updateVehiclePosition(it) }

            show()
            updateHudOverlay()
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        // Stable overlay padding handles HUD placement inside Car App visible area
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        hudContainer?.layoutParams = buildOverlayLayoutParams()
        hudContainer?.requestLayout()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        releaseSurfaceResources()
    }

    private fun updateVehiclePosition(location: Location) {
        val map = osmMapView ?: return
        val geo = GeoPoint(location.latitude, location.longitude)
        val marker = vehicleMarker ?: Marker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = createCircleDrawable(Color.rgb(0, 230, 118), Color.WHITE, 26)
            vehicleMarker = this
        }
        marker.position = geo
        if (location.hasBearing()) {
            marker.rotation = -location.bearing
        }
        if (!map.overlays.contains(marker)) {
            map.overlays.add(marker)
        }
        map.controller.animateTo(geo)
        map.invalidate()
    }

    private fun buildOverlayLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (16 * density).toInt()
        val leftMargin = maxOf(defaultPad, lastStableArea.left + (12 * density).toInt())
        val bottomMargin = if (surfaceHeight > 0 && lastStableArea.bottom in 1 until surfaceHeight) {
            (surfaceHeight - lastStableArea.bottom) + (12 * density).toInt()
        } else {
            defaultPad
        }
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(leftMargin, defaultPad, defaultPad, bottomMargin)
        }
    }

    private fun buildHudOverlayView(context: Context): LinearLayout {
        val density = context.resources.displayMetrics.density
        val hPad = (14 * density).toInt()
        val vPad = (10 * density).toInt()

        val viewTheme = RadarAppState.settings.value.mapViewTheme
        val isNight = MapThemeResolver.resolve(
            mode = RadarAppState.settings.value.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = viewTheme
        ).isDark

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * density
            if (isNight) {
                setColor(Color.argb(220, 11, 17, 30))
                setStroke((1.2f * density).toInt(), Color.argb(180, 0, 229, 255))
            } else {
                setColor(Color.argb(235, 241, 245, 249))
                setStroke((1.2f * density).toInt(), Color.argb(190, 15, 23, 42))
            }
        }

        val gaugeView = HudSpeedRadarGaugeView(context).apply {
            updateTelemetry(
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                activeRadar = activeRadar,
                unidenState = unidenState,
                isMuted = RadarAppState.r8Muted.value,
                isNight = isNight
            )
        }
        val sabreView = TextView(context).apply {
            textSize = 13f
            setTextColor(if (isNight) Color.rgb(203, 213, 225) else Color.rgb(30, 41, 59))
            setPadding(0, (4 * density).toInt(), 0, 0)
        }
        val voiceView = TextView(context).apply {
            textSize = 12f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (isNight) Color.rgb(0, 230, 118) else Color.rgb(2, 132, 199))
            visibility = View.GONE
        }

        lastHudOverlayIsNight = isNight
        hudGaugeView = gaugeView
        hudSabreText = sabreView
        hudVoiceText = voiceView

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(hPad, vPad, hPad, vPad)
            addView(gaugeView)
            addView(sabreView)
            addView(voiceView)
        }
    }

    private fun applyAutomaticMapStyle() {
        val map = osmMapView ?: return
        val viewTheme = RadarAppState.settings.value.mapViewTheme
        val decision = MapThemeResolver.resolve(
            mode = RadarAppState.settings.value.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = viewTheme
        )
        val activeProvider = MapThemeResolver.activeTileProvider.value
        if (lastAppliedDarkTheme == decision.isDark &&
            lastAppliedViewTheme == viewTheme &&
            lastAppliedTileProvider == activeProvider
        ) return
        lastAppliedDarkTheme = decision.isDark
        lastAppliedViewTheme = viewTheme
        lastAppliedTileProvider = activeProvider

        runCatching {
            val stack = MapThemeResolver.resolveTileStack(decision.isDark, viewTheme)
            map.setTileSource(stack.baseTileSource)
            map.overlayManager.tilesOverlay.setColorFilter(
                if (stack.invertBaseColors) TilesOverlay.INVERT_COLORS else null
            )
            labelTileOverlay?.let { map.overlays.remove(it) }
            labelTileOverlay = null
            stack.overlayTileSource?.let { labelSrc ->
                val provider = org.osmdroid.tileprovider.MapTileProviderBasic(
                    carContext.applicationContext,
                    labelSrc
                ).apply { setUseDataConnection(true) }
                val overlay = TilesOverlay(provider, carContext).apply {
                    loadingBackgroundColor = Color.TRANSPARENT
                    loadingLineColor = Color.TRANSPARENT
                }
                labelTileOverlay = overlay
                map.overlays.add(0, overlay)
            }
            map.invalidate()
        }
        RadarAppState.appendLog(
            "MAP THEME",
            "Auto ${viewTheme.shortLabel} (${activeProvider.label}) -> ${if (decision.isDark) "Dark" else "Light"} (${decision.reason})"
        )
    }

    private fun updateHudOverlay() {
        val gaugeView = hudGaugeView ?: return
        val sabreView = hudSabreText ?: return

        val isNight = MapThemeResolver.resolve(
            mode = RadarAppState.settings.value.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = RadarAppState.settings.value.mapViewTheme
        ).isDark

        if (lastHudOverlayIsNight != isNight) {
            lastHudOverlayIsNight = isNight
            val density = carContext.resources.displayMetrics.density
            hudContainer?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                if (isNight) {
                    setColor(Color.argb(226, 11, 17, 30))
                    setStroke((1.2f * density).toInt(), Color.argb(180, 0, 229, 255))
                } else {
                    setColor(Color.argb(235, 241, 245, 249))
                    setStroke((1.2f * density).toInt(), Color.argb(190, 15, 23, 42))
                }
            }
            sabreView.setTextColor(if (isNight) Color.rgb(203, 213, 225) else Color.rgb(30, 41, 59))
        }

        gaugeView.updateTelemetry(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = activeRadar,
            unidenState = unidenState,
            isMuted = RadarAppState.r8Muted.value,
            isNight = isNight
        )

        val nearest = aheadAlerts.firstOrNull()
        sabreView.text = if (nearest != null) {
            "${nearest.label} • ${String.format(Locale.US, "%.1f mi ahead", nearest.distanceMiles)}"
        } else {
            "Corridor Clear"
        }

        hudVoiceText?.let { voiceView ->
            when (val vs = voiceState) {
                is VoiceListeningState.Listening -> {
                    voiceView.visibility = View.VISIBLE
                    voiceView.setTextColor(Color.rgb(0, 230, 118))
                    voiceView.text = if (vs.partialTranscript.isBlank()) {
                        "MIC LISTENING..."
                    } else {
                        "\"${vs.partialTranscript}\""
                    }
                }
                is VoiceListeningState.Executed -> {
                    voiceView.visibility = View.VISIBLE
                    voiceView.setTextColor(if (isNight) Color.rgb(0, 229, 255) else Color.rgb(2, 132, 199))
                    voiceView.text = "VOICE: ${vs.feedback}"
                }
                else -> {
                    voiceView.visibility = View.GONE
                }
            }
        }
    }

    private fun releaseSurfaceResources() {
        osmMapView?.overlays?.clear()
        weatherTileOverlay = null
        labelTileOverlay = null
        corridorPolyline = null
        vehicleMarker = null
        clusterPolygons.clear()
        sabreZonePolygons.clear()
        sabreMarkers.clear()
        lastRenderedEncounters = null
        lastRenderedClusters = null
        lastRenderedHeatmapEnabled = null
        lastRenderedSabreHistory = null
        lastRenderedSabreZones = null
        lastRenderedSabreHeatmapEnabled = null
        lastRenderedRoutePoints = null
        lastRenderedAheadAlerts = null
        lastRenderedRawAlerts = null
        osmMapView?.apply {
            runCatching {
                onPause()
                onDetach()
            }
        }
        osmMapView = null
        hudContainer = null
        hudGaugeView = null
        hudSabreText = null
        hudVoiceText = null
        lastHudOverlayIsNight = null
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun renderRouteCorridor() {
        val map = osmMapView ?: return
        if (lastRenderedRoutePoints === routePoints || lastRenderedRoutePoints == routePoints) return
        lastRenderedRoutePoints = routePoints
        corridorPolyline?.let { map.overlays.remove(it) }
        corridorPolyline = null
        if (routePoints.size >= 2) {
            val poly = Polyline(map).apply {
                setPoints(routePoints.map { GeoPoint(it.lat, it.lng) })
                outlinePaint.color = Color.argb(180, 0, 229, 255)
                outlinePaint.strokeWidth = 10f
            }
            corridorPolyline = poly
            map.overlays.add(poly)
        }
        map.invalidate()
    }

    private fun renderMapOverlays() {
        val map = osmMapView ?: return
        val settings = RadarAppState.settings.value

        if (settings.showHeatmapLayer && filteredEncounters.isNotEmpty()) {
            val encountersChanged = lastRenderedEncounters !== filteredEncounters &&
                lastRenderedEncounters != filteredEncounters
            if (encountersChanged || !map.overlays.contains(heatmapOverlay)) {
                lastRenderedEncounters = filteredEncounters
                val datasetChanged = heatmapTileProvider.updateEncounters(filteredEncounters)
                heatmapOverlay.isEnabled = true
                if (!map.overlays.contains(heatmapOverlay)) {
                    map.overlays.add(heatmapOverlay)
                }
                if (datasetChanged) {
                    heatmapOverlay.invalidateTiles(map)
                }
            }
        } else if (map.overlays.contains(heatmapOverlay) || lastRenderedEncounters != null) {
            heatmapOverlay.isEnabled = false
            map.overlays.remove(heatmapOverlay)
            lastRenderedEncounters = null
        }

        val clustersChanged = lastRenderedHeatmapEnabled != settings.showHeatmapLayer ||
            (lastRenderedClusters !== hotspotClusters && lastRenderedClusters != hotspotClusters)
        if (clustersChanged) {
            lastRenderedHeatmapEnabled = settings.showHeatmapLayer
            lastRenderedClusters = hotspotClusters
            map.overlays.removeAll(clusterPolygons)
            clusterPolygons.clear()
            if (settings.showHeatmapLayer) {
                hotspotClusters.forEach { cluster ->
                    val ringArgb = when (cluster.dominantBand) {
                        RadarBand.LASER, RadarBand.KA -> Color.argb(190, 255, 59, 92)
                        RadarBand.MRCD, RadarBand.POP -> Color.argb(190, 255, 184, 0)
                        else -> Color.argb(175, 0, 229, 255)
                    }
                    val fillArgb = when (cluster.dominantBand) {
                        RadarBand.LASER, RadarBand.KA -> Color.argb(38, 255, 59, 92)
                        RadarBand.MRCD, RadarBand.POP -> Color.argb(36, 255, 184, 0)
                        else -> Color.argb(32, 0, 229, 255)
                    }
                    val circle = Polygon(map).apply {
                        points = Polygon.pointsAsCircle(
                            GeoPoint(cluster.centerLat, cluster.centerLng),
                            260.0
                        )
                        outlinePaint.strokeWidth = 3f
                        outlinePaint.color = ringArgb
                        fillPaint.color = fillArgb
                    }
                    clusterPolygons.add(circle)
                    map.overlays.add(circle)
                }
            }
        }

        if (settings.showSabreHeatmapLayer && sabreHistoricalAlerts.isNotEmpty()) {
            val sabreChanged = lastRenderedSabreHistory !== sabreHistoricalAlerts &&
                lastRenderedSabreHistory != sabreHistoricalAlerts
            if (sabreChanged || !map.overlays.contains(sabreHeatmapOverlay)) {
                lastRenderedSabreHistory = sabreHistoricalAlerts
                val datasetChanged = sabreHeatmapTileProvider.updateSabreAlerts(sabreHistoricalAlerts)
                sabreHeatmapOverlay.isEnabled = true
                if (!map.overlays.contains(sabreHeatmapOverlay)) {
                    map.overlays.add(sabreHeatmapOverlay)
                }
                if (datasetChanged) {
                    sabreHeatmapOverlay.invalidateTiles(map)
                }
            }
        } else if (map.overlays.contains(sabreHeatmapOverlay) || lastRenderedSabreHistory != null) {
            sabreHeatmapOverlay.isEnabled = false
            map.overlays.remove(sabreHeatmapOverlay)
            lastRenderedSabreHistory = null
        }

        val sabreZonesChanged = lastRenderedSabreHeatmapEnabled != settings.showSabreHeatmapLayer ||
            (lastRenderedSabreZones !== sabreHeatZones && lastRenderedSabreZones != sabreHeatZones)
        if (sabreZonesChanged) {
            lastRenderedSabreHeatmapEnabled = settings.showSabreHeatmapLayer
            lastRenderedSabreZones = sabreHeatZones
            map.overlays.removeAll(sabreZonePolygons)
            sabreZonePolygons.clear()
            if (settings.showSabreHeatmapLayer) {
                sabreHeatZones.forEach { zone ->
                    val ringArgb = when (zone.dominantType) {
                        SabreAlertType.SPEED_TRAP, SabreAlertType.POLICE -> Color.argb(195, 255, 59, 92)
                        SabreAlertType.CAMERA -> Color.argb(195, 255, 184, 0)
                        else -> Color.argb(175, 0, 229, 255)
                    }
                    val fillArgb = when (zone.dominantType) {
                        SabreAlertType.SPEED_TRAP, SabreAlertType.POLICE -> Color.argb(34, 255, 59, 92)
                        SabreAlertType.CAMERA -> Color.argb(34, 255, 184, 0)
                        else -> Color.argb(28, 0, 229, 255)
                    }
                    val circle = Polygon(map).apply {
                        points = Polygon.pointsAsCircle(
                            GeoPoint(zone.centerLat, zone.centerLng),
                            290.0
                        )
                        outlinePaint.strokeWidth = 3f
                        outlinePaint.color = ringArgb
                        fillPaint.color = fillArgb
                    }
                    sabreZonePolygons.add(circle)
                    map.overlays.add(circle)
                }
            }
        }

        if (settings.showWeatherRadarLayer) {
            val wx = weatherTileOverlay ?: MapOverlaysRepository.createNexradOsmdroidOverlay(carContext).also {
                weatherTileOverlay = it
            }
            if (!map.overlays.contains(wx)) {
                map.overlays.add(0, wx)
            }
        } else if (weatherTileOverlay != null) {
            weatherTileOverlay?.let { map.overlays.remove(it) }
        }
        map.invalidate()
    }

    private fun renderSabreMarkers() {
        val map = osmMapView ?: return
        val alertsChanged = (lastRenderedAheadAlerts !== aheadAlerts && lastRenderedAheadAlerts != aheadAlerts) ||
            (lastRenderedRawAlerts !== rawAlerts && lastRenderedRawAlerts != rawAlerts)
        if (!alertsChanged) return
        lastRenderedAheadAlerts = aheadAlerts
        lastRenderedRawAlerts = rawAlerts
        map.overlays.removeAll(sabreMarkers)
        sabreMarkers.clear()
        val aheadIds = aheadAlerts.map { it.id }.toSet()
        aheadAlerts.forEach { alert ->
            val tint = when (alert.type) {
                SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> Color.rgb(0, 229, 255)
                SabreAlertType.ACCIDENT -> Color.rgb(255, 59, 92)
                SabreAlertType.CAMERA -> Color.rgb(168, 85, 247)
                else -> Color.rgb(255, 184, 0)
            }
            val m = Marker(map).apply {
                position = GeoPoint(alert.lat, alert.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                title = alert.label
                snippet = "${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi ahead"
                icon = createCircleDrawable(tint, Color.BLACK, 24)
            }
            sabreMarkers.add(m)
            map.overlays.add(m)
        }
        rawAlerts.filterNot { it.id in aheadIds }.forEach { alert ->
            val m = Marker(map).apply {
                position = GeoPoint(alert.lat, alert.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                title = "${alert.label} (Off Corridor)"
                snippet = "${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi away"
                alpha = 0.42f
                icon = createCircleDrawable(Color.rgb(0, 229, 255), Color.DKGRAY, 18)
            }
            sabreMarkers.add(m)
            map.overlays.add(m)
        }
        map.invalidate()
    }

    private fun createCircleDrawable(fillArgb: Int, strokeArgb: Int, sizePx: Int): Drawable {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val r = sizePx * 0.42f
        val c = sizePx * 0.5f
        canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fillArgb
            style = Paint.Style.FILL
        })
        canvas.drawCircle(c, c, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeArgb
            style = Paint.Style.STROKE
            strokeWidth = sizePx * 0.14f
        })
        return BitmapDrawable(carContext.resources, bmp)
    }

    private fun showCarHeadsUpAlert(threat: ThreatBanner) {
        lastAlertId++
        val alert = Alert.Builder(lastAlertId, CarText.create(threat.title), 8_000L)
            .setSubtitle(CarText.create(threat.subtitle))
            .setIcon(CarIcon.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle(if (threat.isRadar) "Mute R8" else "Ack")
                    .setOnClickListener {
                        if (threat.isRadar) {
                            if (!RadarAppState.serviceRunning.value) {
                                RadarForegroundService.start(carContext.applicationContext)
                            }
                            val fb = RadarAppState.sendR8Mute()
                            CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        }
                    }
                    .build()
            )
            .build()

        carContext.getCarService(AppManager::class.java).showAlert(alert)
    }

    private fun triggerAutoVoiceCommand() {
        if (voiceState is VoiceListeningState.Listening) {
            RadarAppState.stopVoiceRecognition()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            RadarAppState.startVoiceRecognition()
        } else {
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { approved, _ ->
                if (approved.contains(Manifest.permission.RECORD_AUDIO)) {
                    RadarAppState.startVoiceRecognition()
                } else {
                    CarToast.makeText(
                        carContext,
                        "Grant Microphone permission on phone for hands-free voice commands",
                        CarToast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun carIcon(@androidx.annotation.DrawableRes resId: Int): CarIcon {
        return CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()
    }

    override fun onGetTemplate(): Template {
        val muted = RadarAppState.r8Muted.value
        val activeDest = RadarAppState.activeDestination.value
        val isListening = voiceState is VoiceListeningState.Listening

        // NavigationTemplate ActionStrip supports up to 4 buttons with at most 1 labeled button.
        val actionStripBuilder = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (isListening) "Listening" else "Voice")
                    .setIcon(carIcon(if (isListening) R.drawable.ic_voice_mic_active else R.drawable.ic_voice_mic))
                    .setOnClickListener {
                        triggerAutoVoiceCommand()
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(carIcon(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up))
                    .setOnClickListener {
                        if (!RadarAppState.serviceRunning.value) {
                            RadarForegroundService.start(carContext.applicationContext)
                        }
                        val fb = RadarAppState.sendR8Mute()
                        CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )

        if (activeDest != null) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(carIcon(R.drawable.ic_stop_nav))
                    .setOnClickListener {
                        RadarAppState.stopNavigation()
                        invalidate()
                    }
                    .build()
            )
        } else {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(carIcon(R.drawable.ic_route_search))
                    .setOnClickListener {
                        screenManager.push(DestinationSearchScreen(carContext))
                    }
                    .build()
            )
        }

        actionStripBuilder.addAction(
            Action.Builder()
                .setIcon(carIcon(R.drawable.ic_radar_telemetry))
                .setOnClickListener {
                    screenManager.push(RadarTelemetryScreen(carContext))
                }
                .build()
        )

        val builder = NavigationTemplate.Builder()
            .setActionStrip(actionStripBuilder.build())

        val step = navStepPreview
        if (step != null && activeDest != null) {
            val carStep = Step.Builder(step.instruction)
                .setRoad(step.roadName)
                .build()
            val distance = Distance.create(
                maxOf(0, step.distanceMeters).toDouble(),
                Distance.UNIT_METERS
            )
            builder.setNavigationInfo(
                RoutingInfo.Builder()
                    .setCurrentStep(carStep, distance)
                    .build()
            )

            if (step.remainingMeters > 0 && step.remainingSeconds > 0) {
                val arrivalTime = ZonedDateTime.now().plusSeconds(step.remainingSeconds.toLong())
                val estDistance = Distance.create(
                    step.remainingMeters / 1609.344,
                    Distance.UNIT_MILES
                )
                builder.setDestinationTravelEstimate(
                    TravelEstimate.Builder(estDistance, arrivalTime)
                        .setRemainingTimeSeconds(step.remainingSeconds.toLong())
                        .build()
                )
            }
        } else if (voiceState is VoiceListeningState.Listening) {
            val partial = (voiceState as VoiceListeningState.Listening).partialTranscript
            builder.setNavigationInfo(
                MessageInfo.Builder("Listening for Command...")
                    .setText(
                        if (partial.isNotBlank()) "\"$partial\""
                        else "Say 'Mute Radar' or 'Find nearest gas station'"
                    )
                    .setImage(carIcon(R.drawable.ic_voice_mic_active))
                    .build()
            )
        } else if (activeRadar != null) {
            val hit = activeRadar!!
            builder.setNavigationInfo(
                MessageInfo.Builder("${hit.band.displayName} ${hit.formattedFrequency()}")
                    .setText("${hit.direction.displayName} • Signal ${hit.signalBars}/${hit.maxBars}")
                    .setImage(CarIcon.APP_ICON)
                    .build()
            )
        }

        return builder.build()
    }
}
