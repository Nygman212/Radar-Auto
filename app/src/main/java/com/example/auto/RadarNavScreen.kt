package com.example.auto

import android.Manifest
import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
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
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.MapOverlaysRepository
import com.example.service.NavigatorHolder
import com.example.state.AlertEncounter
import com.example.state.HeatMapCluster
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.ThreatSummaryStatus
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.voice.VoiceListeningState
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.Circle
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.TileOverlay
import com.google.android.gms.maps.model.TileOverlayOptions
import com.google.android.libraries.mapsplatform.turnbyturn.model.NavInfo
import com.google.android.libraries.navigation.NavigationViewForAuto
import com.google.android.libraries.navigation.RouteSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Primary Android Auto Screen combining NavigationViewForAuto rendered onto a VirtualDisplay,
 * a live dark-glass Radar & Telemetry HUD overlay respecting SurfaceCallback stableArea,
 * SABRE road alert markers on GoogleMap, TurnByTurn RoutingInfo + TravelEstimate,
 * and non-blocking AppManager heads-up Alerts.
 */
class RadarNavScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val encounterStore = AlertEncounterStore(carContext.applicationContext)

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var navView: NavigationViewForAuto? = null
    private var googleMap: GoogleMap? = null
    private val sabreMarkers = mutableListOf<Marker>()
    private val clusterCircles = mutableListOf<Circle>()
    private var corridorPolyline: Polyline? = null
    private val heatmapTileProvider = RadarHeatmapTileProvider()
    private var heatmapTileOverlay: TileOverlay? = null
    private val weatherTileProvider = MapOverlaysRepository.createNexradTileProvider()
    private var weatherTileOverlay: TileOverlay? = null

    private var hudContainer: LinearLayout? = null
    private var hudGaugeView: HudSpeedRadarGaugeView? = null
    private var hudSabreText: TextView? = null
    private var hudVoiceText: TextView? = null
    private var lastStableArea: Rect = Rect()
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    private var navInfo: NavInfo? = null
    private var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    private var unidenState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var speedMph: Double = RadarAppState.currentSpeedMph.value
    private var speedLimitMph: Int? = RadarAppState.speedLimitMph.value
    private var aheadAlerts: List<RoadAlert> = RadarAppState.filteredSabreAlerts.value
    private var rawAlerts: List<RoadAlert> = RadarAppState.rawSabreAlerts.value
    private var routeSegments: List<RouteSegment> = RadarAppState.routeSegments.value
    private var filteredEncounters: List<AlertEncounter> = emptyList()
    private var hotspotClusters: List<HeatMapCluster> = emptyList()
    private var lastRenderedEncounters: List<AlertEncounter>? = null
    private var lastRenderedClusters: List<HeatMapCluster>? = null
    private var lastRenderedHeatmapEnabled: Boolean? = null
    private var lastRenderedRouteSegments: List<RouteSegment>? = null
    private var lastRenderedAheadAlerts: List<RoadAlert>? = null
    private var lastRenderedRawAlerts: List<RoadAlert>? = null
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value
    private var lastVoiceToastState: VoiceListeningState? = null
    private var lastThreatSummaryToastAtMs: Long = 0L
    private var lastAppliedDarkTheme: Boolean? = null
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
            RadarAppState.rawSabreAlerts.collect { raw ->
                rawAlerts = raw
                renderSabreMarkers()
            }
        }
        screenScope.launch {
            RadarAppState.routeSegments.collect { segments ->
                routeSegments = segments
                renderRouteCorridor()
            }
        }
        screenScope.launch {
            RadarAppState.settings.collect {
                renderMapOverlays()
            }
        }

        RadarAppState.navInfoLiveData.observe(this) { info ->
            navInfo = info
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

    @SuppressLint("MissingPermission")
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
            val mapNavView = NavigationViewForAuto(carContext)
            navView = mapNavView
            root.addView(
                mapNavView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            val overlay = buildHudOverlayView(carContext)
            hudContainer = overlay
            root.addView(overlay, buildOverlayLayoutParams())
            setContentView(root)

            mapNavView.onCreate(null)
            mapNavView.onStart()
            mapNavView.onResume()
            mapNavView.getMapAsync { map ->
                googleMap = map.apply {
                    isTrafficEnabled = true
                    runCatching {
                        isMyLocationEnabled = true
                        followMyLocation(GoogleMap.CameraPerspective.TILTED)
                    }
                }
                lastAppliedDarkTheme = null
                lastRenderedEncounters = null
                lastRenderedClusters = null
                lastRenderedHeatmapEnabled = null
                lastRenderedRouteSegments = null
                lastRenderedAheadAlerts = null
                lastRenderedRawAlerts = null
                applyAutomaticMapStyle()
                renderRouteCorridor()
                renderSabreMarkers()
                renderMapOverlays()
            }
            show()
            updateHudOverlay()
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        // Keep map padding synchronized with Car App Library visible area if GoogleMap is ready
        googleMap?.setPadding(
            visibleArea.left,
            visibleArea.top,
            (surfaceWidth - visibleArea.right).coerceAtLeast(0),
            (surfaceHeight - visibleArea.bottom).coerceAtLeast(0)
        )
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        hudContainer?.layoutParams = buildOverlayLayoutParams()
        hudContainer?.requestLayout()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        releaseSurfaceResources()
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

        val isNight = MapThemeResolver.resolve(
            mode = RadarAppState.settings.value.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value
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
        val map = googleMap ?: return
        val decision = MapThemeResolver.resolve(
            mode = RadarAppState.settings.value.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value
        )
        if (lastAppliedDarkTheme == decision.isDark) return
        lastAppliedDarkTheme = decision.isDark

        runCatching {
            map.setMapStyle(
                if (decision.isDark) MapThemeResolver.darkMapStyleOptions() else null
            )
        }
        RadarAppState.appendLog(
            "MAP THEME",
            "Switched Auto map to ${if (decision.isDark) "Dark" else "Light"} (${decision.reason})"
        )
    }

    private fun updateHudOverlay() {
        val gaugeView = hudGaugeView ?: return
        val sabreView = hudSabreText ?: return

        val isNight = MapThemeResolver.resolve(
            mode = RadarAppState.settings.value.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value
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
        heatmapTileOverlay?.remove()
        heatmapTileOverlay = null
        weatherTileOverlay?.remove()
        weatherTileOverlay = null
        corridorPolyline?.remove()
        corridorPolyline = null
        clusterCircles.forEach { it.remove() }
        clusterCircles.clear()
        lastRenderedEncounters = null
        lastRenderedClusters = null
        lastRenderedHeatmapEnabled = null
        lastRenderedRouteSegments = null
        lastRenderedAheadAlerts = null
        lastRenderedRawAlerts = null
        navView?.apply {
            runCatching {
                onPause()
                onStop()
                onDestroy()
            }
        }
        navView = null
        googleMap = null
        hudContainer = null
        hudGaugeView = null
        hudSabreText = null
        hudVoiceText = null
        lastHudOverlayIsNight = null
        sabreMarkers.clear()
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun renderRouteCorridor() {
        val map = googleMap ?: return
        if (lastRenderedRouteSegments === routeSegments || lastRenderedRouteSegments == routeSegments) return
        lastRenderedRouteSegments = routeSegments
        corridorPolyline?.remove()
        corridorPolyline = null
        val points = routeSegments.flatMap { it.latLngs }
        if (points.size >= 2) {
            corridorPolyline = map.addPolyline(
                PolylineOptions()
                    .addAll(points)
                    .width(14f)
                    .color(Color.argb(105, 0, 229, 255))
                    .geodesic(true)
                    .zIndex(2f)
            )
        }
    }

    private fun renderMapOverlays() {
        val map = googleMap ?: return
        val settings = RadarAppState.settings.value

        if (settings.showHeatmapLayer && filteredEncounters.isNotEmpty()) {
            val encountersChanged = lastRenderedEncounters !== filteredEncounters &&
                lastRenderedEncounters != filteredEncounters
            if (encountersChanged || heatmapTileOverlay == null) {
                lastRenderedEncounters = filteredEncounters
                val datasetChanged = heatmapTileProvider.updateEncounters(filteredEncounters)
                if (heatmapTileOverlay == null) {
                    heatmapTileOverlay = map.addTileOverlay(
                        TileOverlayOptions()
                            .tileProvider(heatmapTileProvider)
                            .zIndex(1.5f)
                    )
                } else if (datasetChanged) {
                    heatmapTileOverlay?.clearTileCache()
                }
            }
        } else if (heatmapTileOverlay != null || lastRenderedEncounters != null) {
            heatmapTileOverlay?.remove()
            heatmapTileOverlay = null
            lastRenderedEncounters = null
        }

        val clustersChanged = lastRenderedHeatmapEnabled != settings.showHeatmapLayer ||
            (lastRenderedClusters !== hotspotClusters && lastRenderedClusters != hotspotClusters)
        if (clustersChanged) {
            lastRenderedHeatmapEnabled = settings.showHeatmapLayer
            lastRenderedClusters = hotspotClusters
            clusterCircles.forEach { it.remove() }
            clusterCircles.clear()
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
                    map.addCircle(
                        CircleOptions()
                            .center(LatLng(cluster.centerLat, cluster.centerLng))
                            .radius(260.0)
                            .strokeWidth(3f)
                            .strokeColor(ringArgb)
                            .fillColor(fillArgb)
                            .zIndex(2.1f)
                    )?.let { clusterCircles.add(it) }
                }
            }
        }

        if (settings.showWeatherRadarLayer) {
            if (weatherTileOverlay == null) {
                weatherTileOverlay = map.addTileOverlay(
                    TileOverlayOptions()
                        .tileProvider(weatherTileProvider)
                        .transparency(0.45f)
                        .zIndex(1.0f)
                )
            }
        } else if (weatherTileOverlay != null) {
            weatherTileOverlay?.remove()
            weatherTileOverlay = null
        }
    }

    private fun renderSabreMarkers() {
        val map = googleMap ?: return
        val alertsChanged = (lastRenderedAheadAlerts !== aheadAlerts && lastRenderedAheadAlerts != aheadAlerts) ||
            (lastRenderedRawAlerts !== rawAlerts && lastRenderedRawAlerts != rawAlerts)
        if (!alertsChanged) return
        lastRenderedAheadAlerts = aheadAlerts
        lastRenderedRawAlerts = rawAlerts
        sabreMarkers.forEach { it.remove() }
        sabreMarkers.clear()
        val aheadIds = aheadAlerts.map { it.id }.toSet()
        aheadAlerts.forEach { alert ->
            val hue = when (alert.type) {
                SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> BitmapDescriptorFactory.HUE_AZURE
                SabreAlertType.ACCIDENT -> BitmapDescriptorFactory.HUE_RED
                SabreAlertType.CAMERA -> BitmapDescriptorFactory.HUE_VIOLET
                else -> BitmapDescriptorFactory.HUE_ORANGE
            }
            map.addMarker(
                MarkerOptions()
                    .position(LatLng(alert.lat, alert.lng))
                    .title(alert.label)
                    .snippet("${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi ahead")
                    .icon(BitmapDescriptorFactory.defaultMarker(hue))
                    .alpha(1.0f)
                    .zIndex(3f)
            )?.let { sabreMarkers.add(it) }
        }
        rawAlerts.filterNot { it.id in aheadIds }.forEach { alert ->
            map.addMarker(
                MarkerOptions()
                    .position(LatLng(alert.lat, alert.lng))
                    .title("${alert.label} (Off Corridor)")
                    .snippet("${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi away")
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_BLUE))
                    .alpha(0.36f)
                    .zIndex(1f)
            )?.let { sabreMarkers.add(it) }
        }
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
                            RadarAppState.sendR8Mute()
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
                        RadarAppState.sendR8Mute()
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

        val currentStep = navInfo?.currentStep
        if (currentStep != null) {
            val carStep = Step.Builder(currentStep.fullInstructionText ?: "Proceed")
                .setRoad(currentStep.fullRoadName ?: "")
                .build()
            val distance = Distance.create(
                maxOf(0, navInfo?.distanceToCurrentStepMeters ?: 0).toDouble(),
                Distance.UNIT_METERS
            )
            builder.setNavigationInfo(
                RoutingInfo.Builder()
                    .setCurrentStep(carStep, distance)
                    .build()
            )

            val remainingMeters = navInfo?.distanceToFinalDestinationMeters
            val remainingSec = navInfo?.timeToFinalDestinationSeconds
            if (remainingMeters != null && remainingSec != null && remainingMeters > 0) {
                val arrivalTime = ZonedDateTime.now().plusSeconds(remainingSec.toLong())
                val estDistance = Distance.create(
                    remainingMeters / 1609.344,
                    Distance.UNIT_MILES
                )
                builder.setDestinationTravelEstimate(
                    TravelEstimate.Builder(estDistance, arrivalTime)
                        .setRemainingTimeSeconds(remainingSec.toLong())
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
