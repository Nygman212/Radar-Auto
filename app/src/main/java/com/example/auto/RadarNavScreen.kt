package com.example.auto

import android.app.Presentation
import android.content.Context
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
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.db.AlertDatabaseRepository
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.PoiMarkerDrawable
import com.example.overlays.VehicleArrowDrawable
import com.example.sabre.AheadFilter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.MapsConfig
import com.example.service.RadarForegroundService
import com.example.service.SpeedAutoZoomController
import com.example.state.ActiveTripTelemetry
import com.example.state.AircraftTarget
import com.example.state.AlertEncounter
import com.example.state.AverageSpeedZoneState
import com.example.state.EnforcementRiskState
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.RoutePoi
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.ThreatBanner
import com.example.state.ThreatRouteSegment
import com.example.state.ThreatSummaryStatus
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale

/**
 * Shortest-arc bearing smoother for Heading-Up map rotation with low-speed lock
 * so the map remains rock-steady while stopped at traffic lights.
 */
object HeadingSmoother {
    private const val MIN_HEADING_SPEED_MPS = 1.3f // ~3 mph deadband

    fun smoothBearing(
        currentDeg: Float?,
        targetDeg: Float,
        speedMps: Float,
        alpha: Float = 0.28f
    ): Float {
        val normalizedTarget = ((targetDeg % 360f) + 360f) % 360f
        if (currentDeg == null) return normalizedTarget
        if (speedMps < MIN_HEADING_SPEED_MPS) return currentDeg
        val delta = ((normalizedTarget - currentDeg + 540f) % 360f) - 180f
        val next = currentDeg + delta * alpha.coerceIn(0.05f, 1.0f)
        return ((next % 360f) + 360f) % 360f
    }
}

/**
 * Primary Android Auto Screen rendering a pure TomTom map canvas (Map Display + Satellite Hybrid +
 * Orbis Traffic Flow/Incidents) onto a VirtualDisplay, paired with a live dark-glass Radar &
 * Telemetry HUD overlay respecting SurfaceCallback stableArea, SABRE & Traffic Incident markers,
 * Heatmap layers, TomTom Extended Routing turn cards, and non-blocking alerts.
 */
class RadarNavScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {

    companion object {
        internal fun formatAvgZoneTopLeftText(
            avgZone: AverageSpeedZoneState,
            leadIncident: TrafficIncident?
        ): String {
            val avgInt = kotlin.math.round(avgZone.currentAverageMph).toInt()
            val recInt = kotlin.math.round(
                avgZone.recommendedExitSpeedMph ?: avgZone.speedLimitMph.toDouble()
            ).toInt()
            val base = "AVG ZONE $avgInt mph (Lim ${avgZone.speedLimitMph}) • Exit ≤ $recInt mph"
            if (leadIncident == null) return base
            val delayMin = if (leadIncident.delaySeconds >= 60) {
                " +${(leadIncident.delaySeconds + 30) / 60}m"
            } else {
                ""
            }
            return "$base • ⚠ ${leadIncident.category.shortLabel}$delayMin"
        }

        internal fun formatGaugeFooterStatus(
            themeShort: String,
            riskScore: Int,
            riskScoreEnabled: Boolean,
            isMapPanned: Boolean,
            isInPanMode: Boolean,
            isAutoZoomPaused: Boolean,
            speedAutoZoomEnabled: Boolean,
            nearestAlertLabel: String?,
            nearestAlertDistanceMiles: Double?
        ): String {
            val riskTag = if (riskScoreEnabled && riskScore > 0) " • R$riskScore" else ""
            val panTag = when {
                isMapPanned || isInPanMode -> " • PANNED"
                isAutoZoomPaused && speedAutoZoomEnabled -> " • ZOOM PAUSED"
                else -> ""
            }
            return if (!nearestAlertLabel.isNullOrBlank() && nearestAlertDistanceMiles != null) {
                val distText = String.format(Locale.US, "%.1f mi ahead", nearestAlertDistanceMiles)
                "$nearestAlertLabel • $distText$riskTag • $themeShort$panTag"
            } else {
                "$themeShort$riskTag$panTag • Corridor Clear"
            }
        }
    }

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val alertDbRepository = AlertDatabaseRepository.getInstance(carContext.applicationContext)

    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var osmMapView: MapView? = null
    private val sabreMarkers = mutableListOf<Marker>()
    private val incidentMarkers = mutableListOf<Marker>()
    private val poiMarkers = mutableListOf<Marker>()
    private val clusterPolygons = mutableListOf<Polygon>()
    private val sabreZonePolygons = mutableListOf<Polygon>()
    private val overlayRenderer = CarMapOverlayRenderer()
    private var vehicleMarker: Marker? = null
    private val heatmapTileProvider = RadarHeatmapTileProvider()
    private val heatmapOverlay = HeatmapOsmdroidOverlay(heatmapTileProvider)
    private val sabreHeatmapTileProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
    private val sabreHeatmapOverlay = HeatmapOsmdroidOverlay(sabreHeatmapTileProvider)
    private var weatherTileOverlay: TilesOverlay? = null
    private var trafficTileOverlay: TilesOverlay? = null
    private var incidentsTileOverlay: TilesOverlay? = null
    private var lastTrafficOverlayIsDark: Boolean? = null
    private var labelTileOverlay: TilesOverlay? = null

    private var hudContainer: LinearLayout? = null
    private var hudGaugeView: HudSpeedRadarGaugeView? = null
    private var hudSabreText: TextView? = null
    private var hudVoiceText: TextView? = null
    private var topLeftContainer: LinearLayout? = null
    private var topLeftStatusPill: TextView? = null
    private var topRightContainer: LinearLayout? = null
    private var turnManeuverView: TurnManeuverHudView? = null
    private var drivingSessionPanelView: DrivingSessionPanelView? = null
    private var topRightAlertView: TopRightAlertHudView? = null
    private var tripSummaryOverlay: TripSummaryOverlayView? = null
    private var lastStableArea: Rect = Rect()
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    private var navStepPreview: NavStepPreview? = RadarAppState.navStepPreview.value
    private var completedTripSummary: TripSummary? = RadarAppState.completedTripSummary.value
    private var activeTripTelemetry: ActiveTripTelemetry = RadarAppState.activeTrip.value
    private var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    private var unidenState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var speedMph: Double = RadarAppState.currentSpeedMph.value
    private var speedLimitMph: Int? = RadarAppState.speedLimitMph.value
    private var currentRoadName: String? = RadarAppState.currentRoadName.value
    private var trafficIncidents: List<TrafficIncident> = RadarAppState.trafficIncidents.value
    private var aheadAlerts: List<RoadAlert> = RadarAppState.filteredSabreAlerts.value
    private var rawAlerts: List<RoadAlert> = RadarAppState.rawSabreAlerts.value
    private var routePoints: List<LatLngPoint> = RadarAppState.routePoints.value
    private var threatRouteSegments: List<ThreatRouteSegment> = RadarAppState.threatRouteSegments.value
    private var aircraftTargets: List<AircraftTarget> = RadarAppState.aircraftTargets.value
    private var enforcementRisk: EnforcementRiskState = RadarAppState.enforcementRisk.value
    private var averageSpeedZone: AverageSpeedZoneState = RadarAppState.averageSpeedZone.value
    private var unidenAutomation: UnidenAutomationState = RadarAppState.unidenAutomation.value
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
    private var lastRenderedAheadAlerts: List<RoadAlert>? = null
    private var lastRenderedRawAlerts: List<RoadAlert>? = null
    private var lastRenderedIncidents: List<TrafficIncident>? = null
    private var lastTopLeftPillSig: String? = null
    private var lastHudSabreKey: String? = null
    private var routePois: List<RoutePoi> = RadarAppState.routePois.value
    private var activePitStop: RoutePoi? = RadarAppState.activePitStop.value
    private var lastRenderedRoutePois: List<RoutePoi>? = null
    private var lastRenderedPitStopId: String? = null
    private var lastTrafficNoticeShown: String? = null
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value
    private var lastVoiceToastState: VoiceListeningState? = null
    private var lastThreatSummaryToastAtMs: Long = 0L
    private var lastAppliedDarkTheme: Boolean? = null
    private var lastAppliedViewTheme: MapViewTheme? = null
    private var lastAppliedBaseTileSourceName: String? = null
    private var lastHudOverlayIsNight: Boolean? = null
    private var lastHeadingUpSetting: Boolean = RadarAppState.settings.value.mapHeadingUp
    private data class OverlaySettingsKey(
        val showHeatmap: Boolean,
        val showSabreHeatmap: Boolean,
        val showWeather: Boolean,
        val showTraffic: Boolean,
        val showAircraft: Boolean
    )

    private var lastOverlaySettingsKey: OverlaySettingsKey? = null
    private var smoothedHeadingDeg: Float? = null
    private var lastFixGeoPoint: GeoPoint? = null
    private var lastCameraCenterPoint: GeoPoint? = null
    private var activeTopRightBanner: ThreatBanner? = null
    private var alertAutoHideJob: kotlinx.coroutines.Job? = null
    private var isScreenStarted: Boolean = false
    private var lastTemplateRenderKey: String? = null
    private val circleDrawableCache = mutableMapOf<String, Drawable>()
    private var drivingEnvironmentMode: DrivingEnvironmentMode = RadarAppState.drivingEnvironmentMode.value
    private val speedAutoZoomController = SpeedAutoZoomController()
    internal var isMapPanned: Boolean = false
        private set
    internal var isInPanMode: Boolean = false
        private set
    internal var currentZoomLevel: Double = 14.5
        private set
    internal val isAutoZoomPaused: Boolean
        get() = speedAutoZoomController.isPausedByUser

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                isScreenStarted = true
            }

            override fun onStop(owner: LifecycleOwner) {
                isScreenStarted = false
            }

            override fun onDestroy(owner: LifecycleOwner) {
                isScreenStarted = false
                alertAutoHideJob?.cancel()
                screenScope.cancel()
                releaseSurfaceResources()
            }
        })

        screenScope.launch {
            combine(
                alertDbRepository.rollingRadarEncountersFlow,
                alertDbRepository.autoMuteZonesFlow,
                RadarAppState.heatmapFilterMode,
                RadarAppState.visibleHeatmapBands
            ) { list, zones, mode, bands ->
                val unmuted = AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(list, zones)
                val filtered = HeatmapClusterEngine.filterEncounters(unmuted, mode, bands)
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
            combine(
                alertDbRepository.rollingSabreHistoryFlow,
                alertDbRepository.autoMuteZonesFlow
            ) { history, zones ->
                val unmuted = AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(history, zones)
                unmuted to HeatmapClusterEngine.buildSabreZones(unmuted).take(15)
            }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { (unmuted, zones) ->
                    sabreHistoricalAlerts = unmuted
                    sabreHeatZones = zones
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
            RadarAppState.threatRouteSegments.collect { segments ->
                threatRouteSegments = segments
                renderRouteCorridor()
            }
        }
        screenScope.launch {
            RadarAppState.aircraftTargets.collect { targets ->
                aircraftTargets = targets
                renderAircraftMarkers()
            }
        }
        screenScope.launch {
            RadarAppState.enforcementRisk.collect { risk ->
                enforcementRisk = risk
                updateTopLeftStatusPill()
                updateHudOverlay()
            }
        }
        screenScope.launch {
            RadarAppState.averageSpeedZone.collect { zone ->
                averageSpeedZone = zone
                updateTopLeftStatusPill()
            }
        }
        screenScope.launch {
            RadarAppState.unidenAutomation.collect { autoState ->
                unidenAutomation = autoState
                updateHudOverlay()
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
            RadarAppState.settings.collect { updated ->
                if (updated.mapHeadingUp != lastHeadingUpSetting) {
                    lastHeadingUpSetting = updated.mapHeadingUp
                    applyMapOrientationForCurrentMode()
                }
                updateDrivingSessionOverlay()
                val overlayKey = OverlaySettingsKey(
                    showHeatmap = updated.showHeatmapLayer,
                    showSabreHeatmap = updated.showSabreHeatmapLayer,
                    showWeather = updated.showWeatherRadarLayer,
                    showTraffic = updated.showTrafficLayer,
                    showAircraft = updated.showAircraftLayer
                )
                if (overlayKey != lastOverlaySettingsKey) {
                    lastOverlaySettingsKey = overlayKey
                    renderMapOverlays()
                    renderAircraftMarkers()
                }
                updateTopLeftStatusPill()
                updateHudOverlay()
            }
        }
        screenScope.launch {
            RadarAppState.activeTrip.collect { trip ->
                activeTripTelemetry = trip
                updateDrivingSessionOverlay()
            }
        }
        screenScope.launch {
            while (isActive) {
                delay(1_000L)
                RadarAppState.enforceMuteExpirations()
                if (isScreenStarted && osmMapView != null) {
                    if (drivingSessionPanelView?.visibility == View.VISIBLE) {
                        updateDrivingSessionOverlay()
                    }
                    if (activeTopRightBanner != null && topRightAlertView?.visibility == View.VISIBLE) {
                        updateTopRightAlertOverlay()
                    }
                }
            }
        }
        screenScope.launch {
            RadarAppState.mutedAlertDeadlines.collect {
                updateTopRightAlertOverlay()
            }
        }
        screenScope.launch {
            RadarAppState.activeDestination.collect {
                updateTurnManeuverOverlay()
                updateTopLeftStatusPill()
                invalidateTemplateIfChanged()
            }
        }

        RadarAppState.drivingEnvironmentModeLiveData.observe(this) { mode ->
            drivingEnvironmentMode = mode
            updateDrivingSessionOverlay()
            updateHudOverlay()
        }
        RadarAppState.navStepPreviewLiveData.observe(this) { preview ->
            navStepPreview = preview
            updateTurnManeuverOverlay()
            updateTopLeftStatusPill()
            invalidateTemplateIfChanged()
        }
        RadarAppState.currentRoadNameLiveData.observe(this) { road ->
            currentRoadName = road
            updateTurnManeuverOverlay()
            updateTopLeftStatusPill()
        }
        RadarAppState.trafficIncidentsLiveData.observe(this) { incidents ->
            trafficIncidents = incidents
            renderIncidentMarkers()
            updateTopLeftStatusPill()
        }
        RadarAppState.r8MutedLiveData.observe(this) {
            updateHudOverlay()
            invalidateTemplateIfChanged()
        }
        RadarAppState.activeThreatEvent.observe(this) { threat ->
            threat?.let { showTopRightAlertBanner(it) }
        }
        RadarAppState.filteredSabreAlertsLiveData.observe(this) { alerts ->
            aheadAlerts = alerts
            renderSabreMarkers()
            updateHudOverlay()
        }
        RadarAppState.activeRadarAlertLiveData.observe(this) { alert ->
            activeRadar = alert
            if (alert == null && activeTopRightBanner?.isRadar == true) {
                clearTopRightAlertBanner()
            }
            updateHudOverlay()
            invalidateTemplateIfChanged()
        }
        RadarAppState.unidenConnectionStateLiveData.observe(this) { state ->
            unidenState = state
            updateHudOverlay()
            invalidateTemplateIfChanged()
        }
        RadarAppState.currentSpeedMphLiveData.observe(this) { mph ->
            speedMph = mph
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
        screenScope.launch {
            RadarAppState.activeBogeyCount.collect {
                updateHudOverlay()
            }
        }

        RadarAppState.mapStyleModeLiveData.observe(this) {
            applyAutomaticMapStyle()
            updateHudOverlay()
            invalidateTemplateIfChanged()
        }
        RadarAppState.mapViewThemeLiveData.observe(this) {
            applyAutomaticMapStyle()
            updateHudOverlay()
            invalidateTemplateIfChanged()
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
            invalidateTemplateIfChanged()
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
                val arrivalSummary = RadarAppState.completedTripSummary.value
                val toastText = if (arrivalSummary != null) {
                    "Destination reached • Trip Summary ready"
                } else {
                    "Trip finished • Auto will disconnect and exit on unplug"
                }
                CarToast.makeText(carContext, toastText, CarToast.LENGTH_SHORT).show()
                invalidateTemplateIfChanged()
            }
        }
        RadarAppState.completedTripSummaryLiveData.observe(this) { summary ->
            completedTripSummary = summary
            updateTripSummaryOverlay()
            invalidateTemplateIfChanged()
        }
        RadarAppState.routePoisLiveData.observe(this) { pois ->
            routePois = pois
            renderPoiMarkers()
        }
        RadarAppState.activePitStopLiveData.observe(this) { stop ->
            activePitStop = stop
            renderPoiMarkers()
        }
        RadarAppState.trafficSavingsNoticeLiveData.observe(this) { notice ->
            if (!notice.isNullOrBlank() && notice != lastTrafficNoticeShown) {
                lastTrafficNoticeShown = notice
                CarToast.makeText(carContext, notice, CarToast.LENGTH_LONG).show()
            }
        }
    }

    private fun computeTemplateRenderKey(): String {
        val muted = RadarAppState.r8Muted.value
        val activeDest = RadarAppState.activeDestination.value
        val summary = completedTripSummary
        val step = navStepPreview
        val voice = voiceState
        val voiceKey = when (voice) {
            is VoiceListeningState.Listening -> "L:${voice.partialTranscript}"
            else -> voice.javaClass.simpleName
        }
        val radarKey = activeRadar?.let { "${it.band.ordinal}:${it.frequencyGhz}:${it.signalBars}:${it.direction.ordinal}" } ?: "-"
        val stepKey = step?.let {
            "${it.instruction}|${it.maneuverDirection.ordinal}|${it.distanceMeters / 15}|${it.remainingSeconds / 30}|${it.trafficDelaySeconds / 60}|${it.isRecalculating}"
        } ?: "-"
        return "${summary?.id}|${activeDest?.placeId}|$muted|$voiceKey|$radarKey|$stepKey|$isInPanMode"
    }

    private fun invalidateTemplateIfChanged() {
        val nextKey = computeTemplateRenderKey()
        if (nextKey != lastTemplateRenderKey) {
            lastTemplateRenderKey = nextKey
            invalidate()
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

            val density = carContext.resources.displayMetrics.density

            // Top-Left: TomTom Traffic Incident / Live-vs-Historic / Road Name / Key Setup pill
            val topLeftStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
            }
            val statusPill = TextView(carContext).apply {
                textSize = 13f
                setTypeface(Typeface.DEFAULT_BOLD)
                setPadding(
                    (12 * density).toInt(),
                    (7 * density).toInt(),
                    (12 * density).toInt(),
                    (7 * density).toInt()
                )
                maxWidth = (360 * density).toInt()
                visibility = View.GONE
            }
            topLeftStatusPill = statusPill
            topLeftStack.addView(
                statusPill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            topLeftContainer = topLeftStack
            root.addView(topLeftStack, buildTopLeftStatusLayoutParams())

            // Top-Right vertical stack (zero overlap):
            //   1) Turn-by-Turn maneuver + Now Traveling progress bar card (ABOVE session)
            //   2) Driving Session summary card (directly BELOW turn-by-turn)
            //   3) Tap-to-mute Radar / Road Alert card (directly BELOW Driving Session)
            val topRightStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val turnCard = TurnManeuverHudView(carContext).apply {
                visibility = View.GONE
            }
            turnManeuverView = turnCard
            topRightStack.addView(
                turnCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            )

            val sessionPanel = DrivingSessionPanelView(carContext).apply {
                visibility = View.VISIBLE
            }
            drivingSessionPanelView = sessionPanel
            topRightStack.addView(
                sessionPanel,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8 * density).toInt()
                }
            )

            val alertCard = TopRightAlertHudView(carContext).apply {
                visibility = View.GONE
            }
            topRightAlertView = alertCard
            topRightStack.addView(
                alertCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            topRightContainer = topRightStack
            root.addView(topRightStack, buildTopRightStackLayoutParams())

            val summaryOverlay = TripSummaryOverlayView(carContext).apply {
                visibility = View.GONE
            }
            tripSummaryOverlay = summaryOverlay
            root.addView(summaryOverlay, buildTripSummaryLayoutParams())

            setContentView(root)

            mapView.onResume()
            lastAppliedDarkTheme = null
            lastAppliedViewTheme = null
            lastAppliedBaseTileSourceName = null
            lastTrafficOverlayIsDark = null
            lastRenderedEncounters = null
            lastRenderedClusters = null
            lastRenderedHeatmapEnabled = null
            lastRenderedSabreHistory = null
            lastRenderedSabreZones = null
            lastRenderedSabreHeatmapEnabled = null
            lastRenderedAheadAlerts = null
            lastRenderedRawAlerts = null
            lastRenderedIncidents = null
            lastRenderedRoutePois = null
            lastRenderedPitStopId = null
            lastTopLeftPillSig = null
            lastHudSabreKey = null
            overlayRenderer.reset()
            applyAutomaticMapStyle()
            renderRouteCorridor()
            renderSabreMarkers()
            renderIncidentMarkers()
            renderPoiMarkers()
            renderAircraftMarkers()
            renderMapOverlays()
            RadarAppState.currentLocation.value?.let { updateVehiclePosition(it) }

            show()
            updateHudOverlay()
            updateTopLeftStatusPill()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopRightAlertOverlay()
            updateTripSummaryOverlay()
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        // Stable overlay padding handles HUD placement inside Car App visible area
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        hudContainer?.layoutParams = buildOverlayLayoutParams()
        hudContainer?.requestLayout()
        topLeftContainer?.layoutParams = buildTopLeftStatusLayoutParams()
        topLeftContainer?.requestLayout()
        topRightContainer?.layoutParams = buildTopRightStackLayoutParams()
        topRightContainer?.requestLayout()
        tripSummaryOverlay?.layoutParams = buildTripSummaryLayoutParams()
        tripSummaryOverlay?.requestLayout()
    }

    override fun onClick(x: Float, y: Float) {
        if (completedTripSummary != null) {
            RadarAppState.dismissCompletedTripSummary()
            CarToast.makeText(carContext, "Trip Summary dismissed", CarToast.LENGTH_SHORT).show()
            return
        }
        val alertCard = topRightAlertView
        if (alertCard != null && alertCard.visibility == View.VISIBLE && activeTopRightBanner != null) {
            val loc = IntArray(2)
            alertCard.getLocationInWindow(loc)
            val pad = (14f * carContext.resources.displayMetrics.density)
            val left = loc[0] - pad
            val top = loc[1] - pad
            val right = loc[0] + alertCard.width + pad
            val bottom = loc[1] + alertCard.height + pad
            if (x in left..right && y in top..bottom) {
                handleAlertBannerTap()
            }
        }
    }

    internal fun handleAlertBannerTap(): Boolean {
        val banner = activeTopRightBanner ?: return false
        val nowMs = System.currentTimeMillis()
        val deadline = RadarAppState.muteAlertOnTap(
            alertId = banner.id,
            isRadar = banner.isRadar,
            nowMs = nowMs
        )
        val mutedSecs = (((deadline - nowMs) + 999L) / 1000L).toInt().coerceIn(1, 30)
        val toastLabel = if (banner.isRadar) {
            "Radar muted for ${mutedSecs}s"
        } else {
            "Alert muted for ${mutedSecs}s"
        }
        CarToast.makeText(carContext, toastLabel, CarToast.LENGTH_SHORT).show()
        updateTopRightAlertOverlay()
        updateHudOverlay()
        invalidateTemplateIfChanged()
        return true
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        releaseSurfaceResources()
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        handlePanScroll(distanceX, distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        handleMapScale(scaleFactor)
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        val dx = (-velocityX * 0.08f).coerceIn(-220f, 220f)
        val dy = (-velocityY * 0.08f).coerceIn(-220f, 220f)
        handlePanScroll(dx, dy)
    }

    internal fun handlePanScroll(distanceX: Float, distanceY: Float) {
        isMapPanned = true
        speedAutoZoomController.pauseForManualZoom()
        osmMapView?.let { map ->
            map.scrollBy(distanceX.toInt(), distanceY.toInt())
            map.invalidate()
        }
        updateHudOverlay()
    }

    internal fun handleMapScale(scaleFactor: Float) {
        if (scaleFactor <= 0f || scaleFactor == 1f) return
        speedAutoZoomController.pauseForManualZoom()
        val delta = kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)
        val baseZoom = osmMapView?.zoomLevelDouble ?: currentZoomLevel
        val targetZoom = (baseZoom + delta).coerceIn(3.0, 19.0)
        currentZoomLevel = targetZoom
        osmMapView?.let { map ->
            map.controller.setZoom(targetZoom)
            map.invalidate()
        }
        updateHudOverlay()
    }

    internal fun handleZoomIn(): Double {
        speedAutoZoomController.pauseForManualZoom()
        val baseZoom = osmMapView?.zoomLevelDouble ?: currentZoomLevel
        val targetZoom = (baseZoom + 1.0).coerceIn(3.0, 19.0)
        currentZoomLevel = targetZoom
        osmMapView?.let { map ->
            map.controller.setZoom(targetZoom)
            map.invalidate()
        }
        updateHudOverlay()
        return targetZoom
    }

    internal fun handleZoomOut(): Double {
        speedAutoZoomController.pauseForManualZoom()
        val baseZoom = osmMapView?.zoomLevelDouble ?: currentZoomLevel
        val targetZoom = (baseZoom - 1.0).coerceIn(3.0, 19.0)
        currentZoomLevel = targetZoom
        osmMapView?.let { map ->
            map.controller.setZoom(targetZoom)
            map.invalidate()
        }
        updateHudOverlay()
        return targetZoom
    }

    internal fun handleRecenter() {
        isMapPanned = false
        speedAutoZoomController.resumeAutoZoom()
        val loc = RadarAppState.currentLocation.value
        val map = osmMapView
        if (RadarAppState.settings.value.speedAutoZoomEnabled) {
            val resumedZoom = speedAutoZoomController.computeNextZoom(
                rawSpeedMph = speedMph,
                enabled = true,
                distanceToNextTurnMeters = navStepPreview?.distanceMeters,
                force = true
            )
            if (resumedZoom != null) {
                currentZoomLevel = resumedZoom
                map?.controller?.setZoom(resumedZoom)
            }
        }
        if (map != null && loc != null) {
            map.controller.animateTo(GeoPoint(loc.latitude, loc.longitude))
            applyMapOrientationForCurrentMode()
            map.invalidate()
        }
        updateHudOverlay()
    }

    private fun applyMapOrientationForCurrentMode() {
        val map = osmMapView ?: return
        val headingUp = RadarAppState.settings.value.mapHeadingUp
        if (headingUp) {
            val heading = smoothedHeadingDeg
            if (heading != null && !isMapPanned && !isInPanMode) {
                map.setMapOrientation(-heading)
            }
            vehicleMarker?.rotation = 0f
        } else {
            map.setMapOrientation(0f)
            val loc = RadarAppState.currentLocation.value
            val heading = smoothedHeadingDeg ?: loc?.takeIf { it.hasBearing() }?.bearing ?: 0f
            vehicleMarker?.rotation = -heading
        }
        map.invalidate()
    }

    private fun updateVehiclePosition(location: Location) {
        val map = osmMapView ?: return
        val geo = GeoPoint(location.latitude, location.longitude)
        val marker = vehicleMarker ?: Marker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = VehicleArrowDrawable.create(carContext, sizeDp = 44f)
            vehicleMarker = this
        }
        marker.position = geo

        val speedMps = if (location.hasSpeed()) location.speed else 0f
        val prevGeo = lastFixGeoPoint
        val derivedBearing: Float? = when {
            location.hasBearing() -> location.bearing
            prevGeo != null -> {
                val movedMeters = AheadFilter.haversineMeters(
                    LatLngPoint(prevGeo.latitude, prevGeo.longitude),
                    LatLngPoint(location.latitude, location.longitude)
                )
                if (movedMeters >= 5.0) {
                    AheadFilter.bearingDegrees(
                        LatLngPoint(prevGeo.latitude, prevGeo.longitude),
                        LatLngPoint(location.latitude, location.longitude)
                    ).toFloat()
                } else {
                    null
                }
            }
            else -> null
        }
        lastFixGeoPoint = geo

        if (derivedBearing != null) {
            smoothedHeadingDeg = HeadingSmoother.smoothBearing(
                currentDeg = smoothedHeadingDeg,
                targetDeg = derivedBearing,
                speedMps = speedMps
            )
        }

        val headingUp = RadarAppState.settings.value.mapHeadingUp
        if (headingUp) {
            marker.rotation = 0f
            if (!isMapPanned && !isInPanMode) {
                smoothedHeadingDeg?.let { heading ->
                    map.setMapOrientation(-heading)
                }
            }
        } else {
            map.setMapOrientation(0f)
            val displayBearing = smoothedHeadingDeg ?: derivedBearing ?: 0f
            marker.rotation = -displayBearing
        }

        bringVehicleMarkerToFront(map, marker)
        if (!isMapPanned && !isInPanMode) {
            val currentSettings = RadarAppState.settings.value
            if (currentSettings.speedAutoZoomEnabled) {
                val effectiveMph = if (location.hasSpeed()) {
                    location.speed * 2.23693629
                } else {
                    speedMph
                }
                val nextZoom = speedAutoZoomController.computeNextZoom(
                    rawSpeedMph = effectiveMph,
                    enabled = true,
                    distanceToNextTurnMeters = navStepPreview?.distanceMeters
                )
                if (nextZoom != null) {
                    currentZoomLevel = nextZoom
                    map.controller.setZoom(nextZoom)
                }
            }
            val prevCenter = lastCameraCenterPoint
            val movedMeters = if (prevCenter != null) {
                AheadFilter.haversineMeters(
                    LatLngPoint(prevCenter.latitude, prevCenter.longitude),
                    LatLngPoint(geo.latitude, geo.longitude)
                )
            } else {
                Double.MAX_VALUE
            }
            if (movedMeters >= 2.5) {
                lastCameraCenterPoint = geo
                map.controller.animateTo(geo)
            }
        }
        updateTurnManeuverOverlay()
        updateTopLeftStatusPill()
        map.invalidate()
    }

    private fun bringVehicleMarkerToFront(map: MapView, marker: Marker? = vehicleMarker) {
        if (marker == null) return
        val overlays = map.overlays
        if (overlays.lastOrNull() !== marker) {
            overlays.remove(marker)
            overlays.add(marker)
        }
    }

    /**
     * Pins the telemetry info box (speed, Uniden R8 radar, SABRE corridor status) to the
     * BOTTOM-RIGHT corner of the Android Auto display so the bottom-left stays completely
     * unobstructed for the native ETA + arrival battery bar.
     */
    private fun buildOverlayLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (16 * density).toInt()
        val rightMargin = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            (surfaceWidth - lastStableArea.right) + (12 * density).toInt()
        } else {
            defaultPad
        }
        val bottomMargin = if (surfaceHeight > 0 && lastStableArea.bottom in 1 until surfaceHeight) {
            (surfaceHeight - lastStableArea.bottom) + (12 * density).toInt()
        } else {
            defaultPad
        }
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(defaultPad, defaultPad, rightMargin, bottomMargin)
        }
    }

    /**
     * Pins the TomTom status / incident / key-setup pill to the TOP-LEFT corner inside the stable area.
     */
    private fun buildTopLeftStatusLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (16 * density).toInt()
        val leftMargin = maxOf(defaultPad, lastStableArea.left + (12 * density).toInt())
        val topMargin = maxOf(defaultPad, lastStableArea.top + (12 * density).toInt())
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            setMargins(leftMargin, topMargin, defaultPad, defaultPad)
        }
    }

    /**
     * Pins the Top-Right vertical HUD stack (Turn-by-Turn card ABOVE Driving Session summary,
     * with tap-to-mute alerts directly below) inside the Android Auto stable safe area with a
     * clamped responsive width so neither card overlaps or clips side-by-side.
     */
    private fun buildTopRightStackLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (16 * density).toInt()
        val topMargin = maxOf(defaultPad, lastStableArea.top + (12 * density).toInt())
        val rightMargin = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            (surfaceWidth - lastStableArea.right) + (12 * density).toInt()
        } else {
            defaultPad
        }
        val availableWidth = if (surfaceWidth > 0) {
            val leftInset = maxOf(defaultPad, lastStableArea.left + (12 * density).toInt())
            (surfaceWidth - leftInset - rightMargin).coerceAtLeast((240 * density).toInt())
        } else {
            (320 * density).toInt()
        }
        val maxStackWidth = minOf(
            (336 * density).toInt(),
            (availableWidth * 0.48f).toInt().coerceAtLeast((248 * density).toInt())
        )
        return FrameLayout.LayoutParams(
            maxStackWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(defaultPad, topMargin, rightMargin, defaultPad)
        }
    }

    private fun resolveOverlayIsNight(): Boolean {
        val currentSettings = RadarAppState.settings.value
        return MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = currentSettings.mapViewTheme,
            appThemeMode = currentSettings.appThemeMode
        ).isDark
    }

    private fun updateTopLeftStatusPill() {
        val pill = topLeftStatusPill ?: return
        if (completedTripSummary != null) {
            pill.visibility = View.GONE
            lastTopLeftPillSig = null
            return
        }
        val density = carContext.resources.displayMetrics.density
        val isNight = resolveOverlayIsNight()
        val hasKey = MapsConfig.hasConfiguredTomTomKey()
        val leadIncident = trafficIncidents.firstOrNull()
        val avgZone = averageSpeedZone
        val risk = enforcementRisk
        val showRisk = RadarAppState.settings.value.riskScoreEnabled
        val historicLabel = if (RadarAppState.activeDestination.value != null) {
            navStepPreview?.formattedLiveVsHistoricLabel()
        } else {
            null
        }
        val roadLabel = currentRoadName ?: navStepPreview?.roadName?.takeIf { it.isNotBlank() }

        val (text, strokeColor, textColor) = when {
            avgZone.active -> {
                val mergedText = formatAvgZoneTopLeftText(avgZone, leadIncident)
                val isCriticalAlert = avgZone.isOverLimit || (leadIncident?.isCritical == true)
                val hasIncident = leadIncident != null
                Triple(
                    mergedText,
                    when {
                        isCriticalAlert -> Color.argb(235, 255, 59, 92)
                        hasIncident -> Color.argb(225, 255, 184, 0)
                        else -> Color.argb(220, 0, 230, 118)
                    },
                    when {
                        isCriticalAlert -> if (isNight) Color.rgb(254, 202, 202) else Color.rgb(153, 27, 27)
                        hasIncident -> if (isNight) Color.rgb(254, 240, 138) else Color.rgb(180, 83, 9)
                        else -> if (isNight) Color.rgb(167, 243, 208) else Color.rgb(6, 95, 70)
                    }
                )
            }
            !hasKey -> Triple(
                "TomTom Key Required • Add TOMTOM_API_KEY in Secrets",
                Color.argb(220, 255, 184, 0),
                if (isNight) Color.rgb(255, 214, 102) else Color.rgb(180, 83, 9)
            )
            leadIncident != null -> Triple(
                "⚠ ${leadIncident.category.shortLabel} • ${leadIncident.formattedSummary()}",
                if (leadIncident.isCritical) Color.argb(230, 255, 59, 92) else Color.argb(220, 255, 184, 0),
                if (isNight) Color.rgb(254, 240, 138) else Color.rgb(153, 27, 27)
            )
            historicLabel != null -> {
                val prefix = roadLabel?.let { "$it • " }.orEmpty()
                val riskSuffix = if (showRisk && risk.score >= 30) " • RISK ${risk.score}" else ""
                Triple(
                    "$prefix$historicLabel$riskSuffix",
                    if (showRisk && risk.score >= 55) Color.argb(220, 255, 184, 0) else Color.argb(190, 0, 229, 255),
                    if (isNight) Color.rgb(226, 232, 240) else Color.rgb(15, 23, 42)
                )
            }
            !roadLabel.isNullOrBlank() || smoothedHeadingDeg != null -> {
                val travelingText = DirectionProgressFormatter.formatNowTraveling(
                    bearingDeg = smoothedHeadingDeg?.toDouble(),
                    roadName = roadLabel
                )
                val riskSuffix = if (showRisk && risk.score >= 30) " • RISK ${risk.score} ${risk.tier.label}" else ""
                Triple(
                    "$travelingText$riskSuffix",
                    if (showRisk && risk.score >= 55) Color.argb(220, 255, 184, 0) else Color.argb(160, 0, 229, 255),
                    if (isNight) Color.rgb(226, 232, 240) else Color.rgb(15, 23, 42)
                )
            }
            showRisk && risk.score >= 30 -> Triple(
                "ENFORCEMENT RISK ${risk.score}/100 (${risk.tier.label})",
                when (risk.tier) {
                    RiskTier.CRITICAL -> Color.argb(235, 255, 59, 92)
                    RiskTier.HIGH -> Color.argb(225, 255, 107, 53)
                    else -> Color.argb(215, 255, 184, 0)
                },
                if (isNight) Color.rgb(254, 240, 138) else Color.rgb(153, 27, 27)
            )
            else -> {
                pill.visibility = View.GONE
                lastTopLeftPillSig = null
                return
            }
        }

        val nextSig = "$isNight|$strokeColor|$textColor|$text"
        if (nextSig != lastTopLeftPillSig) {
            lastTopLeftPillSig = nextSig
            pill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(if (isNight) Color.argb(224, 11, 17, 30) else Color.argb(238, 248, 250, 252))
                setStroke((1.3f * density).toInt(), strokeColor)
            }
            pill.setTextColor(textColor)
            pill.text = text
        }
        pill.visibility = View.VISIBLE
    }

    private fun updateTurnManeuverOverlay() {
        val card = turnManeuverView ?: return
        val step = navStepPreview
        val activeDest = RadarAppState.activeDestination.value
        if (completedTripSummary != null || activeDest == null || !TurnManeuverHudView.shouldShowForActiveRoute(step)) {
            card.visibility = View.GONE
            return
        }
        card.updateManeuver(
            step = step!!,
            isNight = resolveOverlayIsNight(),
            bearingDeg = smoothedHeadingDeg?.toDouble(),
            currentRoadName = currentRoadName
        )
        card.visibility = View.VISIBLE
    }

    private fun updateDrivingSessionOverlay() {
        val panel = drivingSessionPanelView ?: return
        val enabled = RadarAppState.settings.value.showDrivingSessionPanel
        if (completedTripSummary != null || !enabled) {
            panel.visibility = View.GONE
            return
        }
        panel.updateSession(
            trip = activeTripTelemetry,
            isNight = resolveOverlayIsNight(),
            drivingMode = drivingEnvironmentMode
        )
        panel.visibility = View.VISIBLE
    }

    private fun updateTopRightAlertOverlay() {
        val card = topRightAlertView ?: return
        val banner = activeTopRightBanner
        if (completedTripSummary != null || banner == null) {
            card.visibility = View.GONE
            return
        }
        val mutedSec = maxOf(
            RadarAppState.remainingAlertMuteSeconds(banner.id),
            if (banner.isRadar) {
                maxOf(
                    RadarAppState.remainingInstantMuteSeconds(),
                    RadarAppState.remainingManualMuteSeconds()
                )
            } else {
                0
            }
        )
        card.updateBanner(
            banner = banner,
            isNight = resolveOverlayIsNight(),
            mutedRemainingSeconds = mutedSec
        )
        card.visibility = View.VISIBLE
    }

    private fun showTopRightAlertBanner(threat: ThreatBanner) {
        activeTopRightBanner = threat
        updateTopRightAlertOverlay()
        alertAutoHideJob?.cancel()
        alertAutoHideJob = screenScope.launch {
            delay(8_000L)
            if (activeTopRightBanner?.id == threat.id) {
                if (!threat.isRadar || activeRadar == null) {
                    clearTopRightAlertBanner()
                }
            }
        }
    }

    private fun clearTopRightAlertBanner() {
        alertAutoHideJob?.cancel()
        alertAutoHideJob = null
        activeTopRightBanner = null
        topRightAlertView?.visibility = View.GONE
    }

    private fun buildTripSummaryLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val leftMargin = maxOf(pad, lastStableArea.left + pad)
        val topMargin = maxOf(pad, lastStableArea.top + pad)
        val rightMargin = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            (surfaceWidth - lastStableArea.right) + pad
        } else {
            pad
        }
        val bottomMargin = if (surfaceHeight > 0 && lastStableArea.bottom in 1 until surfaceHeight) {
            (surfaceHeight - lastStableArea.bottom) + pad
        } else {
            pad
        }
        val availableWidth = if (surfaceWidth > 0) {
            (surfaceWidth - leftMargin - rightMargin).coerceAtLeast((320 * density).toInt())
        } else {
            (500 * density).toInt()
        }
        val targetWidth = minOf(availableWidth, (540 * density).toInt())
        return FrameLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            setMargins(leftMargin, topMargin, rightMargin, bottomMargin)
        }
    }

    private fun updateTripSummaryOverlay() {
        val summary = completedTripSummary
        val overlay = tripSummaryOverlay
        if (summary != null) {
            val isNight = resolveOverlayIsNight()
            overlay?.updateSummary(summary, isNight = isNight)
            overlay?.visibility = View.VISIBLE
            hudContainer?.visibility = View.GONE
            topLeftStatusPill?.visibility = View.GONE
            turnManeuverView?.visibility = View.GONE
            drivingSessionPanelView?.visibility = View.GONE
            topRightAlertView?.visibility = View.GONE
        } else {
            overlay?.visibility = View.GONE
            hudContainer?.visibility = View.VISIBLE
            updateTopLeftStatusPill()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopRightAlertOverlay()
        }
    }

    private fun buildHudOverlayView(context: Context): LinearLayout {
        val density = context.resources.displayMetrics.density
        val hPad = (14 * density).toInt()
        val vPad = (10 * density).toInt()

        val currentSettings = RadarAppState.settings.value
        val viewTheme = currentSettings.mapViewTheme
        val isNight = MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = viewTheme,
            appThemeMode = currentSettings.appThemeMode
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
        val currentSettings = RadarAppState.settings.value
        val viewTheme = currentSettings.mapViewTheme
        val decision = MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = viewTheme,
            appThemeMode = currentSettings.appThemeMode
        )
        if (lastAppliedDarkTheme == decision.isDark &&
            lastAppliedViewTheme == viewTheme
        ) return
        lastAppliedDarkTheme = decision.isDark
        lastAppliedViewTheme = viewTheme

        runCatching {
            val stack = MapThemeResolver.resolveTileStack(decision.isDark, viewTheme)
            val bgColor = MapThemeResolver.loadingBackgroundArgb(decision.isDark)
            val gridColor = MapThemeResolver.loadingGridLineArgb(decision.isDark)
            val baseSourceName = stack.baseTileSource.name()
            val baseSourceChanged = lastAppliedBaseTileSourceName != baseSourceName
            if (lastAppliedBaseTileSourceName != null && baseSourceChanged) {
                runCatching { map.tileProvider.clearTileCache() }
            }
            lastAppliedBaseTileSourceName = baseSourceName
            map.setBackgroundColor(bgColor)
            map.overlayManager.tilesOverlay.apply {
                loadingBackgroundColor = bgColor
                loadingLineColor = gridColor
                setColorFilter(MapThemeResolver.colorFilterForTileStack(stack, decision.isDark))
            }
            if (baseSourceChanged) {
                map.setTileSource(stack.baseTileSource)
            }
            labelTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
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
            // Refresh Orbis Traffic overlays if light/dark style flipped
            if (lastTrafficOverlayIsDark != decision.isDark) {
                renderMapOverlays()
            } else {
                map.invalidate()
            }
        }
        RadarAppState.appendLog(
            "MAP THEME",
            "Auto ${viewTheme.shortLabel} (TomTom) -> ${if (decision.isDark) "Dark" else "Light"} (${decision.reason})"
        )
    }

    private fun updateHudOverlay() {
        val gaugeView = hudGaugeView ?: return
        val sabreView = hudSabreText ?: return

        val currentSettings = RadarAppState.settings.value
        val isNight = MapThemeResolver.resolve(
            mode = currentSettings.mapStyleMode,
            carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            viewTheme = currentSettings.mapViewTheme,
            appThemeMode = currentSettings.appThemeMode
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
            tripSummaryOverlay?.refreshTheme(isNight)
            updateTopLeftStatusPill()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopRightAlertOverlay()
        }

        gaugeView.updateTelemetry(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = activeRadar,
            unidenState = unidenState,
            isMuted = RadarAppState.r8Muted.value,
            isNight = isNight,
            bogeyCount = RadarAppState.activeBogeyCount.value
        )

        val themeShort = currentSettings.mapViewTheme.shortLabel.uppercase(Locale.US)
        val nearest = aheadAlerts.firstOrNull()
        val nextSabreText = formatGaugeFooterStatus(
            themeShort = themeShort,
            riskScore = enforcementRisk.score,
            riskScoreEnabled = currentSettings.riskScoreEnabled,
            isMapPanned = isMapPanned,
            isInPanMode = isInPanMode,
            isAutoZoomPaused = isAutoZoomPaused,
            speedAutoZoomEnabled = currentSettings.speedAutoZoomEnabled,
            nearestAlertLabel = nearest?.label,
            nearestAlertDistanceMiles = nearest?.distanceMiles
        )
        if (nextSabreText != lastHudSabreKey) {
            lastHudSabreKey = nextSabreText
            sabreView.text = nextSabreText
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
        val map = osmMapView
        if (map != null) {
            runCatching { weatherTileOverlay?.onDetach(map) }
            runCatching { trafficTileOverlay?.onDetach(map) }
            runCatching { incidentsTileOverlay?.onDetach(map) }
            runCatching { labelTileOverlay?.onDetach(map) }
            runCatching {
                map.onPause()
                map.onDetach()
            }
            runCatching { map.overlays.clear() }
        }
        weatherTileOverlay = null
        trafficTileOverlay = null
        incidentsTileOverlay = null
        lastTrafficOverlayIsDark = null
        labelTileOverlay = null
        overlayRenderer.reset()
        vehicleMarker = null
        lastCameraCenterPoint = null
        circleDrawableCache.clear()
        clusterPolygons.clear()
        sabreZonePolygons.clear()
        sabreMarkers.clear()
        incidentMarkers.clear()
        poiMarkers.clear()
        lastRenderedEncounters = null
        lastRenderedClusters = null
        lastRenderedHeatmapEnabled = null
        lastRenderedSabreHistory = null
        lastRenderedSabreZones = null
        lastRenderedSabreHeatmapEnabled = null
        lastRenderedAheadAlerts = null
        lastRenderedRawAlerts = null
        lastRenderedIncidents = null
        lastRenderedRoutePois = null
        lastRenderedPitStopId = null
        lastTopLeftPillSig = null
        lastHudSabreKey = null
        osmMapView = null
        hudContainer = null
        hudGaugeView = null
        hudSabreText = null
        hudVoiceText = null
        topLeftContainer = null
        topLeftStatusPill = null
        topRightContainer = null
        turnManeuverView = null
        drivingSessionPanelView = null
        topRightAlertView = null
        tripSummaryOverlay = null
        lastHudOverlayIsNight = null
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun renderRouteCorridor() {
        val map = osmMapView ?: return
        if (overlayRenderer.renderRouteCorridor(map, routePoints, threatRouteSegments)) {
            bringVehicleMarkerToFront(map)
            map.invalidate()
        }
    }

    private fun renderAircraftMarkers() {
        val map = osmMapView ?: return
        val showAircraft = RadarAppState.settings.value.showAircraftLayer
        if (overlayRenderer.renderAircraftMarkers(
                map = map,
                showAircraft = showAircraft,
                targets = aircraftTargets,
                circleIconFactory = { fillArgb, strokeArgb, sizePx ->
                    createCircleDrawable(fillArgb, strokeArgb, sizePx)
                }
            )
        ) {
            bringVehicleMarkerToFront(map)
            map.invalidate()
        }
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

        val tomTomKey = MapsConfig.tomTomApiKey()
        val isDark = resolveOverlayIsNight()
        if (settings.showTrafficLayer && tomTomKey != null) {
            if (lastTrafficOverlayIsDark != isDark) {
                trafficTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                incidentsTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                trafficTileOverlay = null
                incidentsTileOverlay = null
                lastTrafficOverlayIsDark = isDark
            }
            val traffic = trafficTileOverlay ?: MapOverlaysRepository
                .createTomTomTrafficOsmdroidOverlay(carContext, tomTomKey, isDark = isDark)
                .also { trafficTileOverlay = it }
            if (!map.overlays.contains(traffic)) {
                map.overlays.add(0, traffic)
            }
            val incidentsLayer = incidentsTileOverlay ?: MapOverlaysRepository
                .createTomTomIncidentsOsmdroidOverlay(carContext, tomTomKey, isDark = isDark)
                .also { incidentsTileOverlay = it }
            if (!map.overlays.contains(incidentsLayer)) {
                map.overlays.add(1.coerceAtMost(map.overlays.size), incidentsLayer)
            }
        } else if (trafficTileOverlay != null || incidentsTileOverlay != null) {
            trafficTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            incidentsTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            trafficTileOverlay = null
            incidentsTileOverlay = null
            lastTrafficOverlayIsDark = null
        }

        if (settings.showWeatherRadarLayer) {
            val wx = weatherTileOverlay ?: MapOverlaysRepository.createNexradOsmdroidOverlay(carContext).also {
                weatherTileOverlay = it
            }
            if (!map.overlays.contains(wx)) {
                map.overlays.add(0, wx)
            }
        } else if (weatherTileOverlay != null) {
            weatherTileOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            weatherTileOverlay = null
        }
        bringVehicleMarkerToFront(map)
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
        bringVehicleMarkerToFront(map)
        map.invalidate()
    }

    private fun renderIncidentMarkers() {
        val map = osmMapView ?: return
        if (lastRenderedIncidents === trafficIncidents || lastRenderedIncidents == trafficIncidents) return
        lastRenderedIncidents = trafficIncidents
        map.overlays.removeAll(incidentMarkers)
        incidentMarkers.clear()
        trafficIncidents.take(12).forEach { incident ->
            val tint = when (incident.category) {
                TrafficIncidentCategory.ACCIDENT, TrafficIncidentCategory.ROAD_CLOSED -> Color.rgb(255, 59, 92)
                TrafficIncidentCategory.JAM, TrafficIncidentCategory.ROADWORKS -> Color.rgb(255, 184, 0)
                else -> Color.rgb(251, 146, 60)
            }
            val m = Marker(map).apply {
                position = GeoPoint(incident.lat, incident.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                title = incident.category.label
                snippet = incident.formattedSummary()
                icon = createCircleDrawable(tint, Color.WHITE, 26)
            }
            incidentMarkers.add(m)
            map.overlays.add(m)
        }
        bringVehicleMarkerToFront(map)
        map.invalidate()
    }

    private fun renderPoiMarkers() {
        val map = osmMapView ?: return
        val pitStopId = activePitStop?.id
        val changed = (lastRenderedRoutePois !== routePois && lastRenderedRoutePois != routePois) ||
            lastRenderedPitStopId != pitStopId
        if (!changed) return
        lastRenderedRoutePois = routePois
        lastRenderedPitStopId = pitStopId

        map.overlays.removeAll(poiMarkers)
        poiMarkers.clear()

        val displayList = buildList {
            activePitStop?.let { add(it) }
            routePois.forEach { poi ->
                if (poi.id != pitStopId) add(poi)
            }
        }.take(24)

        displayList.forEach { poi ->
            val isPitStop = poi.id == pitStopId
            val m = Marker(map).apply {
                position = GeoPoint(poi.lat, poi.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                title = if (isPitStop) "★ Stop: ${poi.name}" else poi.name
                snippet = "${poi.category.shortLabel} • ${poi.formattedDetourLabel()}"
                icon = PoiMarkerDrawable.create(
                    context = carContext,
                    category = poi.category,
                    sizeDp = if (isPitStop) 34f else 26f,
                    isActivePitStop = isPitStop
                )
            }
            poiMarkers.add(m)
            map.overlays.add(m)
        }
        bringVehicleMarkerToFront(map)
        map.invalidate()
    }

    private fun createCircleDrawable(fillArgb: Int, strokeArgb: Int, sizePx: Int): Drawable {
        val cacheKey = "$fillArgb|$strokeArgb|$sizePx"
        return circleDrawableCache.getOrPut(cacheKey) {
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
            BitmapDrawable(carContext.resources, bmp)
        }
    }

    private fun carIcon(@androidx.annotation.DrawableRes resId: Int): CarIcon {
        return CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()
    }

    override fun onGetTemplate(): Template {
        val muted = RadarAppState.r8Muted.value
        val activeDest = RadarAppState.activeDestination.value
        val summary = completedTripSummary

        // Tap-to-reveal 4-button NavigationTemplate ActionStrip (max 4 buttons, max 1 labeled):
        // 1. Mute / Muted (labeled; or Dismiss when arrival Trip Summary overlay is visible)
        // 2. Search Destination (ALWAYS pinned on the tap overlay even while actively navigating)
        // 3. Smart Context Slot: Detour (while navigating) OR Radar Bands (when cruising)
        // 4. Settings (Map Style, Silent Low-Level Alerts, X/K Band Mute, Heading-Up, R8 & SABRE)
        val primaryAction = if (summary != null) {
            Action.Builder()
                .setTitle("Dismiss")
                .setIcon(carIcon(R.drawable.ic_stop_nav))
                .setOnClickListener {
                    RadarAppState.dismissCompletedTripSummary()
                    invalidate()
                }
                .build()
        } else {
            Action.Builder()
                .setTitle(if (muted) "Muted" else "Mute")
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
        }

        val searchAction = Action.Builder()
            .setIcon(carIcon(R.drawable.ic_route_search))
            .setOnClickListener {
                screenManager.push(DestinationSearchScreen(carContext))
            }
            .build()

        val smartContextAction = if (activeDest != null && summary == null) {
            Action.Builder()
                .setIcon(carIcon(R.drawable.ic_detour))
                .setOnClickListener {
                    CarToast.makeText(carContext, "Finding fastest detour...", CarToast.LENGTH_SHORT).show()
                    RadarAppState.requestDetourRoute()
                }
                .build()
        } else {
            Action.Builder()
                .setIcon(carIcon(R.drawable.ic_radar_telemetry))
                .setOnClickListener {
                    screenManager.push(CarRadarBandDashboardScreen(carContext))
                }
                .build()
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(primaryAction)
            .addAction(searchAction)
            .addAction(smartContextAction)
            .addAction(
                Action.Builder()
                    .setIcon(carIcon(R.drawable.ic_settings_gear))
                    .setOnClickListener {
                        screenManager.push(CarSettingsScreen(carContext))
                    }
                    .build()
            )
            .build()

        val builder = NavigationTemplate.Builder()
            .setActionStrip(actionStrip)

        // Interactive Map Action Strip & Pan Mode require Car App API Level >= 2
        if (carContext.carAppApiLevel >= 2) {
            val mapActionStrip = ActionStrip.Builder()
                .addAction(Action.PAN)
                .addAction(
                    Action.Builder()
                        .setIcon(carIcon(R.drawable.ic_zoom_in))
                        .setOnClickListener {
                            handleZoomIn()
                        }
                        .build()
                )
                .addAction(
                    Action.Builder()
                        .setIcon(carIcon(R.drawable.ic_zoom_out))
                        .setOnClickListener {
                            handleZoomOut()
                        }
                        .build()
                )
                .addAction(
                    Action.Builder()
                        .setIcon(carIcon(R.drawable.ic_recenter))
                        .setOnClickListener {
                            handleRecenter()
                            CarToast.makeText(carContext, "Map recentered", CarToast.LENGTH_SHORT).show()
                        }
                        .build()
                )
                .build()

            builder.setMapActionStrip(mapActionStrip)
            builder.setPanModeListener { panMode ->
                isInPanMode = panMode
                if (!panMode && !isMapPanned) {
                    handleRecenter()
                } else {
                    updateHudOverlay()
                }
                invalidate()
            }
        }

        val step = navStepPreview
        if (summary != null) {
            builder.setNavigationInfo(
                MessageInfo.Builder("Trip Summary")
                    .setText(TripSummaryOverlayView.formatCompactHeaderText(summary))
                    .setImage(CarIcon.APP_ICON)
                    .build()
            )
        } else if (step != null && activeDest != null) {
            // Turn-by-turn guidance, "Now traveling" direction progress bar, and stabilized ETA
            // are rendered inside the top-right vertical stack (TurnManeuverHudView stacked cleanly
            // above DrivingSessionPanelView) so there is zero side-by-side overlap or clipping.
        } else if (voiceState is VoiceListeningState.Listening) {
            val partial = (voiceState as VoiceListeningState.Listening).partialTranscript
            builder.setNavigationInfo(
                MessageInfo.Builder("Listening for Command...")
                    .setText(
                        if (partial.isNotBlank()) "\"$partial\""
                        else "Say 'Mute Radar' or 'Navigate to ...'"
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
