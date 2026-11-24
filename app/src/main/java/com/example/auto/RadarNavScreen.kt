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
import com.example.overlays.MachEHeadlightController
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.PoiMarkerDrawable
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
import com.example.state.FasterRouteOffer
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.RoutePoi
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.ThreatBanner
import com.example.state.ThreatRouteSegment
import com.example.state.ThreatSummaryStatus
import com.example.state.TrafficCamera
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UpcomingHotspotAlert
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
 * Shortest-arc bearing smoother for Heading-Up map rotation and vehicle icon orientation with:
 * - Hysteresis stop-light jitter lock (locks below ~2.2 mph, stays locked until > ~3.5 mph)
 * - Speed-adaptive damping (steadier on straight highways, crisp through city intersections)
 * - 1.5° micro-jitter deadband so GPS bearing noise never causes constant map redraws
 */
object HeadingSmoother {
    private const val MIN_HEADING_SPEED_MPS = 1.3f // ~3 mph stateless deadband
    internal const val STOP_LOCK_MPS = 0.98f        // ~2.2 mph -> engage stop-light lock
    internal const val STOP_UNLOCK_MPS = 1.56f      // ~3.5 mph -> release stop-light lock
    private const val JITTER_DEADBAND_DEG = 1.5f

    fun smoothBearing(
        currentDeg: Float?,
        targetDeg: Float,
        speedMps: Float,
        alpha: Float = 0.28f
    ): Float {
        val normalizedTarget = normalizeDegrees(targetDeg)
        if (currentDeg == null) return normalizedTarget
        if (speedMps < MIN_HEADING_SPEED_MPS) return currentDeg
        val delta = shortestArcDelta(currentDeg, normalizedTarget)
        if (kotlin.math.abs(delta) < JITTER_DEADBAND_DEG) return currentDeg
        val next = currentDeg + delta * alpha.coerceIn(0.05f, 1.0f)
        return normalizeDegrees(next)
    }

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

        /**
         * Computes a flush right-edge margin for the top-right HUD boxes using the viewport's
         * visible right edge (rather than stableArea.right, which reserves ~70-96dp across the
         * entire height for the lower-right Map Action Strip), leaving only clean bezel padding.
         */
        internal fun computeFlushRightMarginPx(
            surfaceWidth: Int,
            visibleAreaRight: Int,
            density: Float
        ): Int {
            val bezelPad = (8f * density).toInt()
            return if (surfaceWidth > 0 && visibleAreaRight in 1 until surfaceWidth) {
                (surfaceWidth - visibleAreaRight) + bezelPad
            } else {
                bezelPad
            }
        }

        /**
         * Computes fixed, immutable bezel margins for the locked full-width top HUD container.
         * Anchors strictly to top-of-viewport safe bezel padding and intentionally ignores
         * dynamic `visibleArea` / `stableArea` chrome shifts so the top HUD never drops down
         * or collapses horizontally when floating map controls or radar alerts appear.
         */
        internal fun computeLockedTopHudMarginsPx(density: Float): Rect {
            val bezelPad = (8f * density).toInt()
            return Rect(bezelPad, bezelPad, bezelPad, bezelPad)
        }

        /**
         * Computes elevated bottom safe-area clearance for bottom-anchored HUD controls and
         * status text (REPORT, MUTE, Risk, Traffic, Speed widget + SATELLITE status line)
         * so nothing clips against Android Auto docks or system navigation/gesture bars.
         */
        internal fun computeBottomSafeMarginPx(
            surfaceHeight: Int,
            stableAreaBottom: Int,
            visibleAreaBottom: Int,
            density: Float
        ): Int {
            val stableInset = if (surfaceHeight > 0 && stableAreaBottom in 1 until surfaceHeight) {
                surfaceHeight - stableAreaBottom
            } else {
                0
            }
            val visibleInset = if (surfaceHeight > 0 && visibleAreaBottom in 1 until surfaceHeight) {
                surfaceHeight - visibleAreaBottom
            } else {
                0
            }
            val systemBottomInset = maxOf(stableInset, visibleInset)
            val extraLiftPx = (28f * density).toInt()
            val minSafePx = (32f * density).toInt()
            return maxOf(minSafePx, systemBottomInset + extraLiftPx)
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
    private var lastVehicleHeadlightsOn: Boolean? = null
    private val clusterNavController = ClusterNavigationController(carContext) {
        handleClusterStopNavigation()
    }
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
    private var riskCircleBadgeView: RiskCircleBadgeView? = null
    private var trafficStatusBoxView: TrafficStatusBoxView? = null
    private var topRightContainer: LinearLayout? = null
    private var topAlertSubStack: LinearLayout? = null
    private var rightActionRailView: AutoRightActionRailView? = null
    private var turnManeuverView: TurnManeuverHudView? = null
    private var drivingSessionPanelView: DrivingSessionPanelView? = null
    private var hotspotCountdownAlertView: HotspotCountdownAlertView? = null
    private var topRightAlertView: TopRightAlertHudView? = null
    private var tripSummaryOverlay: TripSummaryOverlayView? = null
    private var bottomLeftContainer: LinearLayout? = null
    private var fasterRoutePromptView: AutoFasterRoutePromptView? = null
    private var quickReportButton: AutoQuickReportButtonView? = null
    private var incidentReportOverlay: AutoIncidentReportOverlayView? = null
    private var reportOverlayAutoDismissJob: kotlinx.coroutines.Job? = null
    private var lastVisibleArea: Rect = Rect()
    private var lastStableArea: Rect = Rect()
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    private var navStepPreview: NavStepPreview? = RadarAppState.navStepPreview.value
    private var activeFasterRouteOffer: FasterRouteOffer? = RadarAppState.fasterRouteOffer.value
    private var activeHotspotAlert: UpcomingHotspotAlert? = RadarAppState.activeHotspotAlert.value
    private var completedTripSummary: TripSummary? = RadarAppState.completedTripSummary.value
    private var activeTripTelemetry: ActiveTripTelemetry = RadarAppState.activeTrip.value
    private var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    private var unidenState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    private var speedMph: Double = RadarAppState.currentSpeedMph.value
    private var speedLimitMph: Int? = RadarAppState.speedLimitMph.value
    private var currentRoadName: String? = RadarAppState.currentRoadName.value
    private var freeDriveLocationInfo: FreeDriveLocationInfo = RadarAppState.freeDriveLocationInfo.value
    private var breadcrumbs7Day: List<RenderedBreadcrumbSegment> = RadarAppState.breadcrumbs7Day.value
    private var trafficCameras: List<TrafficCamera> = RadarAppState.trafficCameras.value
    private var gpsLossMuteState: GpsLossMuteState = RadarAppState.gpsLossMuteState.value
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
        val showAircraft: Boolean,
        val showBreadcrumbs7Day: Boolean,
        val speedCameraAlertsEnabled: Boolean,
        val redLightCameraAlertsEnabled: Boolean
    )

    private var lastOverlaySettingsKey: OverlaySettingsKey? = null
    private val headingSession = HeadingSmoother.Session()
    private val smoothedHeadingDeg: Float? get() = headingSession.currentHeadingDeg
    private var lastAppliedMapOrientationDeg: Float? = null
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
                reportOverlayAutoDismissJob?.cancel()
                screenScope.cancel()
                clusterNavController.release()
                runCatching {
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                }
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
                renderBreadcrumbs7Day()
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
                updateTopCornerBadges()
                updateHudOverlay()
            }
        }
        screenScope.launch {
            RadarAppState.averageSpeedZone.collect { zone ->
                averageSpeedZone = zone
                updateTopCornerBadges()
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
                    showAircraft = updated.showAircraftLayer,
                    showBreadcrumbs7Day = updated.showBreadcrumbs7Day,
                    speedCameraAlertsEnabled = updated.speedCameraAlertsEnabled,
                    redLightCameraAlertsEnabled = updated.redLightCameraAlertsEnabled
                )
                if (overlayKey != lastOverlaySettingsKey) {
                    lastOverlaySettingsKey = overlayKey
                    renderMapOverlays()
                    renderBreadcrumbs7Day()
                    renderTrafficCameras()
                    renderAircraftMarkers()
                }
                updateTopCornerBadges()
                updateHudOverlay()
                refreshVehicleMarkerHeadlights()
                syncClusterNavigation(forceUpdate = true)
            }
        }
        // Re-evaluate local GPS sunrise/sunset headlight window every 2 minutes for dawn/dusk drives
        screenScope.launch {
            while (isActive) {
                delay(MachEHeadlightController.SOLAR_REFRESH_INTERVAL_MS)
                refreshVehicleMarkerHeadlights()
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
                if (activeFasterRouteOffer?.isExpired() == true) {
                    RadarAppState.dismissFasterRouteOffer()
                }
                if (isScreenStarted && osmMapView != null) {
                    if (turnManeuverView?.visibility == View.VISIBLE) {
                        updateTurnManeuverOverlay()
                    }
                    if (drivingSessionPanelView?.visibility == View.VISIBLE) {
                        updateDrivingSessionOverlay()
                    }
                    if (activeTopRightBanner != null && topRightAlertView?.visibility == View.VISIBLE) {
                        updateTopRightAlertOverlay()
                    }
                    if (fasterRoutePromptView?.visibility == View.VISIBLE) {
                        updateFasterRoutePromptOverlay()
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
                updateDrivingSessionOverlay()
                updateTopCornerBadges()
                updateFasterRoutePromptOverlay()
                renderBreadcrumbs7Day()
                syncClusterNavigation(forceUpdate = true)
                invalidateTemplateIfChanged()
            }
        }

        RadarAppState.breadcrumbs7DayLiveData.observe(this) { segments ->
            breadcrumbs7Day = segments
            renderBreadcrumbs7Day()
        }
        RadarAppState.freeDriveLocationInfoLiveData.observe(this) { info ->
            freeDriveLocationInfo = info
            updateDrivingSessionOverlay()
        }
        RadarAppState.trafficCamerasLiveData.observe(this) { cams ->
            trafficCameras = cams
            renderTrafficCameras()
        }
        RadarAppState.gpsLossMuteStateLiveData.observe(this) { lossState ->
            gpsLossMuteState = lossState
            updateDrivingSessionOverlay()
            updateHudOverlay()
        }

        RadarAppState.drivingEnvironmentModeLiveData.observe(this) { mode ->
            drivingEnvironmentMode = mode
            updateDrivingSessionOverlay()
            updateHudOverlay()
            syncClusterNavigation()
        }
        RadarAppState.navStepPreviewLiveData.observe(this) { preview ->
            navStepPreview = preview
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopCornerBadges()
            syncClusterNavigation()
            invalidateTemplateIfChanged()
        }
        RadarAppState.fasterRouteOfferLiveData.observe(this) { offer ->
            activeFasterRouteOffer = offer
            updateFasterRoutePromptOverlay()
        }
        RadarAppState.activeHotspotAlertLiveData.observe(this) { alert ->
            activeHotspotAlert = alert
            updateHotspotCountdownOverlay()
        }
        RadarAppState.currentRoadNameLiveData.observe(this) { road ->
            currentRoadName = road
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopCornerBadges()
            syncClusterNavigation()
        }
        RadarAppState.trafficIncidentsLiveData.observe(this) { incidents ->
            trafficIncidents = incidents
            renderIncidentMarkers()
            updateTopCornerBadges()
        }
        RadarAppState.r8MutedLiveData.observe(this) { muted ->
            riskCircleBadgeView?.updateMuted(isMuted = muted)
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
            refreshVehicleMarkerHeadlights()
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
                clusterNavController.endTrip()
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
            if (summary != null) {
                clusterNavController.endTrip()
            }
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
        val activeDest = RadarAppState.activeDestination.value
        val summary = completedTripSummary
        val voice = voiceState
        val voiceKey = when (voice) {
            is VoiceListeningState.Listening -> "L:${voice.partialTranscript}"
            else -> voice.javaClass.simpleName
        }
        return "${summary?.id}|${activeDest?.placeId}|$voiceKey|$isInPanMode"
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
            val initialSettings = RadarAppState.settings.value
            val initialIsDark = MapThemeResolver.resolve(
                mode = initialSettings.mapStyleMode,
                carHeadlightsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
                viewTheme = initialSettings.mapViewTheme,
                appThemeMode = initialSettings.appThemeMode
            ).isDark
            val initialStack = MapThemeResolver.resolveTileStack(initialIsDark, initialSettings.mapViewTheme)
            val cachedProvider = com.example.service.MapTileCacheManager.createTileProvider(
                carContext,
                initialStack.baseTileSource
            )
            val mapView = MapView(carContext, cachedProvider, null, null).apply {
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

            // ── 1.1 Locked Full-Width Single Horizontal Top Bar ──
            // Anchored strictly to top bezel (never shifted by ActionStrip or NavigationInfo insets).
            // Full 100% width for Driving Session in free-drive; fixed 50/50 split when navigating.
            val topBarStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
            }
            val topMergedRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val turnCard = TurnManeuverHudView(carContext).apply {
                setCompactTopBarMode(true)
                visibility = View.GONE
            }
            turnManeuverView = turnCard
            topMergedRow.addView(
                turnCard,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1.0f
                ).apply {
                    marginEnd = (6 * density).toInt()
                }
            )

            val sessionPanel = DrivingSessionPanelView(carContext).apply {
                setCompactTopBarMode(true)
                visibility = View.VISIBLE
            }
            drivingSessionPanelView = sessionPanel
            topMergedRow.addView(
                sessionPanel,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1.0f
                )
            )
            topBarStack.addView(topMergedRow)

            // Dedicated sub-bar row directly beneath the locked top HUD:
            //   Left of rail: Single compact right-aligned alert slot (HOTSPOT AHEAD + single Radar/Hazard alert)
            //   Right edge:   Compact vertical map action rail (Search, Detour/Radar Bands, Settings)
            val belowTopBarRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (6 * density).toInt()
                }
            }
            val alertSubStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                layoutParams = buildTopAlertSubStackLayoutParams()
            }
            val hotspotCard = HotspotCountdownAlertView(carContext).apply {
                visibility = View.GONE
            }
            hotspotCountdownAlertView = hotspotCard
            alertSubStack.addView(
                hotspotCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (6 * density).toInt()
                }
            )

            val alertCard = TopRightAlertHudView(carContext).apply {
                visibility = View.GONE
            }
            topRightAlertView = alertCard
            alertSubStack.addView(
                alertCard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            topAlertSubStack = alertSubStack
            belowTopBarRow.addView(alertSubStack)

            val actionRail = AutoRightActionRailView(carContext).apply {
                updateState(
                    isNight = initialIsDark,
                    isNavigating = RadarAppState.activeDestination.value != null
                )
                visibility = View.VISIBLE
            }
            rightActionRailView = actionRail
            belowTopBarRow.addView(
                actionRail,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            topBarStack.addView(belowTopBarRow)
            topRightContainer = topBarStack
            root.addView(topBarStack, buildTopRightStackLayoutParams())

            val summaryOverlay = TripSummaryOverlayView(carContext).apply {
                visibility = View.GONE
            }
            tripSummaryOverlay = summaryOverlay
            root.addView(summaryOverlay, buildTripSummaryLayoutParams())

            // ── 1.2 Lower-Left Bottom Control Bar ──
            //   Row 1 (above): Silent 5-minute Faster-Route prompt card
            //   Row 2 (bottom bar): REPORT + large MUTE + circular Risk badge + Traffic Light badge
            val bottomLeftStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.START or Gravity.BOTTOM
            }
            val fasterRoutePrompt = AutoFasterRoutePromptView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.GONE
            }
            fasterRoutePromptView = fasterRoutePrompt
            bottomLeftStack.addView(
                fasterRoutePrompt,
                LinearLayout.LayoutParams(
                    (332 * density).toInt(),
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * density).toInt()
                }
            )

            val bottomControlsRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM or Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val reportTrigger = AutoQuickReportButtonView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.VISIBLE
            }
            quickReportButton = reportTrigger
            bottomControlsRow.addView(
                reportTrigger,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * density).toInt()
                }
            )

            val riskBadge = RiskCircleBadgeView(carContext).apply {
                setBottomBarCompactMode(true)
                updateRisk(
                    score = enforcementRisk.score,
                    isNight = initialIsDark,
                    isMuted = RadarAppState.r8Muted.value
                )
                visibility = View.VISIBLE
            }
            riskCircleBadgeView = riskBadge
            bottomControlsRow.addView(
                riskBadge,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (8 * density).toInt()
                }
            )

            val trafficBox = TrafficStatusBoxView(carContext).apply {
                setBottomBarCompactMode(true)
                visibility = View.VISIBLE
            }
            trafficStatusBoxView = trafficBox
            bottomControlsRow.addView(
                trafficBox,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            bottomLeftStack.addView(bottomControlsRow)
            bottomLeftContainer = bottomLeftStack
            root.addView(bottomLeftStack, buildBottomLeftStackLayoutParams())

            val reportOverlay = AutoIncidentReportOverlayView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.GONE
            }
            incidentReportOverlay = reportOverlay
            root.addView(reportOverlay, buildIncidentReportOverlayLayoutParams())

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
            lastHudSabreKey = null
            overlayRenderer.reset()
            applyAutomaticMapStyle()
            renderBreadcrumbs7Day()
            renderRouteCorridor()
            renderTrafficCameras()
            renderSabreMarkers()
            renderIncidentMarkers()
            renderPoiMarkers()
            renderAircraftMarkers()
            renderMapOverlays()
            RadarAppState.currentLocation.value?.let { updateVehiclePosition(it) }

            show()
            updateHudOverlay()
            updateTopCornerBadges()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateHotspotCountdownOverlay()
            updateTopRightAlertOverlay()
            updateRightActionRail()
            updateFasterRoutePromptOverlay()
            updateTripSummaryOverlay()
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        lastVisibleArea = Rect(visibleArea)
        refreshAllOverlayBounds()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        refreshAllOverlayBounds()
    }

    private fun refreshAllOverlayBounds() {
        hudContainer?.layoutParams = buildOverlayLayoutParams()
        hudContainer?.requestLayout()
        topRightContainer?.layoutParams = buildTopRightStackLayoutParams()
        topAlertSubStack?.layoutParams = buildTopAlertSubStackLayoutParams()
        topRightContainer?.requestLayout()
        tripSummaryOverlay?.layoutParams = buildTripSummaryLayoutParams()
        tripSummaryOverlay?.requestLayout()
        bottomLeftContainer?.layoutParams = buildBottomLeftStackLayoutParams()
        bottomLeftContainer?.requestLayout()
        incidentReportOverlay?.layoutParams = buildIncidentReportOverlayLayoutParams()
        incidentReportOverlay?.requestLayout()
    }

    override fun onClick(x: Float, y: Float) {
        if (completedTripSummary != null) {
            RadarAppState.dismissCompletedTripSummary()
            CarToast.makeText(carContext, "Trip Summary dismissed", CarToast.LENGTH_SHORT).show()
            return
        }
        val reportOverlay = incidentReportOverlay
        if (reportOverlay != null && reportOverlay.visibility == View.VISIBLE) {
            when (val hit = reportOverlay.hitTest(x, y)) {
                is ReportOverlayHit.Option -> {
                    dismissIncidentReportOverlay()
                    if (!RadarAppState.serviceRunning.value) {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                    }
                    RadarAppState.reportCrowdTrap(hit.alertType)
                    CarToast.makeText(
                        carContext,
                        "Reported ${hit.label} via SABRE / Waze",
                        CarToast.LENGTH_SHORT
                    ).show()
                }
                ReportOverlayHit.Cancel, ReportOverlayHit.Outside -> {
                    dismissIncidentReportOverlay()
                }
            }
            return
        }
        if (fasterRoutePromptView?.hitTest(x, y) == true) {
            RadarAppState.requestAcceptFasterRouteOffer()
            updateFasterRoutePromptOverlay()
            return
        }
        if (quickReportButton?.hitTest(x, y) == true) {
            showIncidentReportOverlay()
            return
        }
        if (riskCircleBadgeView?.hitTest(x, y) == true) {
            if (!RadarAppState.serviceRunning.value) {
                runCatching { RadarForegroundService.start(carContext.applicationContext) }
            }
            val fb = RadarAppState.toggleUnifiedHudMute()
            riskCircleBadgeView?.updateRisk(
                score = if (RadarAppState.settings.value.riskScoreEnabled) enforcementRisk.score else 0,
                isNight = resolveOverlayIsNight(),
                isMuted = RadarAppState.r8Muted.value
            )
            CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
            updateHudOverlay()
            invalidateTemplateIfChanged()
            return
        }
        if (turnManeuverView?.hitTestEndTripButton(x, y) == true) {
            clusterNavController.endTrip()
            RadarAppState.endActiveRouteEarly()
            CarToast.makeText(
                carContext,
                "Route ended • Radar monitoring active",
                CarToast.LENGTH_SHORT
            ).show()
            updateTurnManeuverOverlay()
            updateTopCornerBadges()
            updateFasterRoutePromptOverlay()
            updateDrivingSessionOverlay()
            invalidateTemplateIfChanged()
            return
        }
        if (drivingSessionPanelView?.hitTestGpsLossSaveBanner(x, y) == true) {
            RadarAppState.requestConfirmSaveGpsLossZone()
            CarToast.makeText(
                carContext,
                "Garage dead zone saved & radar muted",
                CarToast.LENGTH_SHORT
            ).show()
            return
        }
        when (rightActionRailView?.hitTest(x, y)) {
            RightRailAction.SEARCH -> {
                screenManager.push(DestinationSearchScreen(carContext))
                return
            }
            RightRailAction.SMART_CONTEXT -> {
                if (RadarAppState.activeDestination.value != null && completedTripSummary == null) {
                    CarToast.makeText(carContext, "Finding fastest detour...", CarToast.LENGTH_SHORT).show()
                    RadarAppState.requestDetourRoute()
                } else {
                    screenManager.push(CarRadarBandDashboardScreen(carContext))
                }
                return
            }
            RightRailAction.SETTINGS -> {
                screenManager.push(CarSettingsScreen(carContext))
                return
            }
            null -> Unit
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

    private fun showIncidentReportOverlay() {
        val overlay = incidentReportOverlay ?: return
        overlay.applyTheme(resolveOverlayIsNight())
        overlay.visibility = View.VISIBLE
        reportOverlayAutoDismissJob?.cancel()
        reportOverlayAutoDismissJob = screenScope.launch {
            delay(12_000L)
            dismissIncidentReportOverlay()
        }
    }

    private fun dismissIncidentReportOverlay() {
        reportOverlayAutoDismissJob?.cancel()
        reportOverlayAutoDismissJob = null
        incidentReportOverlay?.visibility = View.GONE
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
                lastAppliedMapOrientationDeg = heading
                map.setMapOrientation(-heading)
            }
            vehicleMarker?.rotation = 0f
        } else {
            lastAppliedMapOrientationDeg = 0f
            map.setMapOrientation(0f)
            val loc = RadarAppState.currentLocation.value
            val heading = smoothedHeadingDeg ?: loc?.takeIf { it.hasBearing() }?.bearing ?: 0f
            vehicleMarker?.rotation = -heading
        }
        map.invalidate()
    }

    private fun resolveVehicleHeadlightsOn(location: Location? = RadarAppState.currentLocation.value): Boolean {
        val currentSettings = RadarAppState.settings.value
        return MachEHeadlightController.shouldEnableHeadlights(
            mode = currentSettings.machEHeadlightMode,
            offsetMinutes = currentSettings.headlightSolarOffsetMinutes,
            location = location,
            carIsDarkMode = carContext.isDarkMode || RadarAppState.carDarkMode.value,
            persistedLatitude = currentSettings.lastValidGpsLat,
            persistedLongitude = currentSettings.lastValidGpsLng
        )
    }

    private fun refreshVehicleMarkerHeadlights(
        location: Location? = RadarAppState.currentLocation.value,
        invalidateMap: Boolean = true
    ) {
        val marker = vehicleMarker ?: return
        val desiredHeadlightsOn = resolveVehicleHeadlightsOn(location)
        if (lastVehicleHeadlightsOn != desiredHeadlightsOn) {
            lastVehicleHeadlightsOn = desiredHeadlightsOn
            marker.icon = MachEVehicleDrawable.create(
                context = carContext,
                sizeDp = MachEVehicleDrawable.DEFAULT_SIZE_DP,
                headlightsOn = desiredHeadlightsOn
            )
            if (invalidateMap) {
                osmMapView?.invalidate()
            }
        }
    }

    private fun syncClusterNavigation(
        speedMpsOverride: Double? = null,
        forceUpdate: Boolean = false
    ) {
        val loc = RadarAppState.currentLocation.value
        val speedMps = speedMpsOverride ?: when {
            loc != null && loc.hasSpeed() && loc.speed > 0f -> loc.speed.toDouble()
            speedMph > 0.0 -> speedMph / 2.23693629
            else -> 0.0
        }
        clusterNavController.syncState(
            mode = RadarAppState.settings.value.clusterTbtMode,
            destination = RadarAppState.activeDestination.value,
            step = navStepPreview,
            currentRoadName = currentRoadName,
            currentSpeedMps = speedMps,
            drivingEnvironmentMode = drivingEnvironmentMode,
            isTripCompleted = completedTripSummary != null || RadarAppState.tripCompleted.value,
            forceUpdate = forceUpdate
        )
    }

    private fun handleClusterStopNavigation() {
        RadarAppState.endActiveRouteEarly()
        CarToast.makeText(
            carContext,
            "Route ended • Radar monitoring active",
            CarToast.LENGTH_SHORT
        ).show()
        updateTurnManeuverOverlay()
        updateTopCornerBadges()
        updateFasterRoutePromptOverlay()
        updateDrivingSessionOverlay()
        invalidateTemplateIfChanged()
    }

    private fun updateVehiclePosition(location: Location) {
        val map = osmMapView ?: return
        val geo = GeoPoint(location.latitude, location.longitude)
        val marker = vehicleMarker ?: Marker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            val initialHeadlightsOn = resolveVehicleHeadlightsOn(location)
            lastVehicleHeadlightsOn = initialHeadlightsOn
            icon = MachEVehicleDrawable.create(
                context = carContext,
                sizeDp = MachEVehicleDrawable.DEFAULT_SIZE_DP,
                headlightsOn = initialHeadlightsOn
            )
            vehicleMarker = this
        }
        refreshVehicleMarkerHeadlights(location = location, invalidateMap = false)
        marker.position = geo

        val speedMps = when {
            location.hasSpeed() && location.speed > 0f -> location.speed
            speedMph > 0.0 -> (speedMph / 2.23693629).toFloat()
            else -> 0f
        }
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
            headingSession.update(targetDeg = derivedBearing, speedMps = speedMps)
        }

        val headingUp = RadarAppState.settings.value.mapHeadingUp
        if (headingUp) {
            marker.rotation = 0f
            if (!isMapPanned && !isInPanMode) {
                smoothedHeadingDeg?.let { heading ->
                    val prevOrient = lastAppliedMapOrientationDeg
                    if (prevOrient == null || kotlin.math.abs(HeadingSmoother.shortestArcDelta(prevOrient, heading)) >= 0.75f) {
                        lastAppliedMapOrientationDeg = heading
                        map.setMapOrientation(-heading)
                    }
                }
            }
        } else {
            if (lastAppliedMapOrientationDeg != 0f) {
                lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
            }
            val displayBearing = smoothedHeadingDeg ?: if (speedMps >= HeadingSmoother.STOP_UNLOCK_MPS) (derivedBearing ?: 0f) else 0f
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
        updateDrivingSessionOverlay()
        updateTopCornerBadges()
        syncClusterNavigation(speedMpsOverride = speedMps.toDouble())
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
     * Pins the telemetry info box (speed, Uniden R8 radar, SABRE/SATELLITE status line) to the
     * BOTTOM-RIGHT corner with elevated safe-area clearance above Android Auto / system bars.
     */
    private fun buildOverlayLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (16 * density).toInt()
        val rightMargin = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            (surfaceWidth - lastStableArea.right) + (12 * density).toInt()
        } else {
            defaultPad
        }
        val bottomMargin = computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = lastStableArea.bottom,
            visibleAreaBottom = lastVisibleArea.bottom,
            density = density
        )
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(defaultPad, defaultPad, rightMargin, bottomMargin)
        }
    }

    /**
     * Locks the merged horizontal Navigation + Driving Session top bar strictly to the top edge
     * at 100% viewport width (bezel safe padding only), never adding dynamic `visibleArea` or
     * `stableArea` top/left offsets so the top HUD never drops down or collapses to half-width.
     */
    private fun buildTopRightStackLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val margins = computeLockedTopHudMarginsPx(density)
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setMargins(margins.left, margins.top, margins.right, margins.bottom)
        }
    }

    private fun buildTopAlertSubStackLayoutParams(): LinearLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val railAndGapPx = (64 * density).toInt()
        val maxAlertWidth = if (surfaceWidth > 0) {
            val usable = (surfaceWidth - railAndGapPx - (24 * density).toInt()).coerceAtLeast((220 * density).toInt())
            minOf((328 * density).toInt(), (usable * 0.56f).toInt().coerceAtLeast((220 * density).toInt()))
        } else {
            (296 * density).toInt()
        }
        return LinearLayout.LayoutParams(
            maxAlertWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP
            marginEnd = (8 * density).toInt()
        }
    }

    private fun updateRightActionRail() {
        val rail = rightActionRailView ?: return
        if (completedTripSummary != null) {
            rail.visibility = View.GONE
            return
        }
        rail.updateState(
            isNight = resolveOverlayIsNight(),
            isNavigating = RadarAppState.activeDestination.value != null
        )
        if (rail.visibility != View.VISIBLE) {
            rail.visibility = View.VISIBLE
        }
    }

    /**
     * Pins the lower-left bottom control bar (REPORT + large MUTE + circular Risk + Traffic Light)
     * and Faster-Route prompt cleanly above Android Auto / system navigation bars.
     */
    private fun buildBottomLeftStackLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (14 * density).toInt()
        val leftInset = maxOf(lastVisibleArea.left, lastStableArea.left)
        val leftMargin = maxOf(defaultPad, leftInset + (10 * density).toInt())
        val bottomMargin = computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = lastStableArea.bottom,
            visibleAreaBottom = lastVisibleArea.bottom,
            density = density
        )
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(leftMargin, defaultPad, defaultPad, bottomMargin)
        }
    }

    /**
     * Positions the large-target Sabre / Waze incident reporting overlay anchored near the
     * lower-left corner with elevated safe-area clearance so all 6 tiles stay easy to tap.
     */
    private fun buildIncidentReportOverlayLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val defaultPad = (16 * density).toInt()
        val leftMargin = maxOf(defaultPad, maxOf(lastVisibleArea.left, lastStableArea.left) + (12 * density).toInt())
        val rightMargin = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            (surfaceWidth - lastStableArea.right) + (12 * density).toInt()
        } else {
            defaultPad
        }
        val bottomMargin = computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = lastStableArea.bottom,
            visibleAreaBottom = lastVisibleArea.bottom,
            density = density
        )
        val availableWidth = if (surfaceWidth > 0) {
            (surfaceWidth - leftMargin - rightMargin).coerceAtLeast((300 * density).toInt())
        } else {
            (420 * density).toInt()
        }
        val targetWidth = minOf(availableWidth, (430 * density).toInt())
        return FrameLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(leftMargin, defaultPad, rightMargin, bottomMargin)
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

    private fun updateTopCornerBadges() {
        val riskBadge = riskCircleBadgeView
        val trafficBox = trafficStatusBoxView
        if (completedTripSummary != null) {
            riskBadge?.visibility = View.GONE
            trafficBox?.visibility = View.GONE
            return
        }
        val isNight = resolveOverlayIsNight()
        val showRisk = RadarAppState.settings.value.riskScoreEnabled
        if (riskBadge != null) {
            // Keep the Risk Score circle always visible on the bottom control bar so one-tap Mute
            // remains accessible at all times while driving.
            riskBadge.updateRisk(
                score = if (showRisk) enforcementRisk.score else 0,
                isNight = isNight,
                isMuted = RadarAppState.r8Muted.value
            )
            if (riskBadge.visibility != View.VISIBLE) riskBadge.visibility = View.VISIBLE
        }
        if (trafficBox != null) {
            val activeDelaySeconds = if (RadarAppState.activeDestination.value != null) {
                navStepPreview?.trafficDelaySeconds ?: 0
            } else {
                trafficIncidents.maxOfOrNull { it.delaySeconds } ?: 0
            }
            trafficBox.updateTrafficDelay(delaySeconds = activeDelaySeconds, isNight = isNight)
            if (trafficBox.visibility != View.VISIBLE) trafficBox.visibility = View.VISIBLE
        }
    }

    private fun updateHotspotCountdownOverlay() {
        val card = hotspotCountdownAlertView ?: return
        val alert = activeHotspotAlert
        if (completedTripSummary != null || alert == null) {
            if (card.visibility != View.GONE) {
                card.visibility = View.GONE
            } else {
                card.stopFlashing()
            }
            return
        }
        if (card.visibility != View.VISIBLE) {
            card.visibility = View.VISIBLE
        }
        card.updateAlert(alert = alert, isNight = resolveOverlayIsNight())
    }

    private fun updateFasterRoutePromptOverlay() {
        val prompt = fasterRoutePromptView ?: return
        val offer = activeFasterRouteOffer
        if (completedTripSummary != null ||
            RadarAppState.activeDestination.value == null ||
            offer == null ||
            offer.isExpired()
        ) {
            if (offer?.isExpired() == true) {
                RadarAppState.dismissFasterRouteOffer()
            }
            if (prompt.visibility != View.GONE) {
                prompt.visibility = View.GONE
            }
            return
        }
        prompt.updateOffer(offer = offer, isNight = resolveOverlayIsNight())
        if (prompt.visibility != View.VISIBLE) {
            prompt.visibility = View.VISIBLE
        }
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
        val currentSettings = RadarAppState.settings.value
        val enabled = currentSettings.showDrivingSessionPanel
        if (completedTripSummary != null || !enabled) {
            panel.visibility = View.GONE
            return
        }
        panel.updateSession(
            trip = activeTripTelemetry,
            isNight = resolveOverlayIsNight(),
            drivingMode = drivingEnvironmentMode,
            isFreeDrive = RadarAppState.activeDestination.value == null,
            freeDriveLocation = freeDriveLocationInfo,
            showAltitudeInStatusPill = currentSettings.showAltitudeInStatusPill,
            bearingDeg = smoothedHeadingDeg?.toDouble(),
            currentRoadName = currentRoadName ?: navStepPreview?.roadName,
            gpsLossMuteState = gpsLossMuteState
        )
        panel.visibility = View.VISIBLE
        updateRightActionRail()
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
            riskCircleBadgeView?.visibility = View.GONE
            trafficStatusBoxView?.visibility = View.GONE
            turnManeuverView?.visibility = View.GONE
            drivingSessionPanelView?.visibility = View.GONE
            hotspotCountdownAlertView?.visibility = View.GONE
            topRightAlertView?.visibility = View.GONE
            rightActionRailView?.visibility = View.GONE
            fasterRoutePromptView?.visibility = View.GONE
            quickReportButton?.visibility = View.GONE
            dismissIncidentReportOverlay()
        } else {
            overlay?.visibility = View.GONE
            hudContainer?.visibility = View.VISIBLE
            quickReportButton?.visibility = View.VISIBLE
            updateTopCornerBadges()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateHotspotCountdownOverlay()
            updateTopRightAlertOverlay()
            updateRightActionRail()
            updateFasterRoutePromptOverlay()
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
            textSize = 14.5f
            setTextColor(if (isNight) Color.rgb(203, 213, 225) else Color.rgb(30, 41, 59))
            setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
        }
        val voiceView = TextView(context).apply {
            textSize = 13.5f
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
            setPadding(hPad, vPad, hPad, (14 * density).toInt())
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
                val provider = com.example.service.MapTileCacheManager.createTileProvider(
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
            quickReportButton?.applyTheme(isNight)
            fasterRoutePromptView?.applyTheme(isNight)
            incidentReportOverlay?.applyTheme(isNight)
            updateTopCornerBadges()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateHotspotCountdownOverlay()
            updateTopRightAlertOverlay()
            updateRightActionRail()
            updateFasterRoutePromptOverlay()
        }
        riskCircleBadgeView?.updateMuted(isMuted = RadarAppState.r8Muted.value)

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
        lastVehicleHeadlightsOn = null
        lastCameraCenterPoint = null
        lastAppliedMapOrientationDeg = null
        headingSession.reset()
        circleDrawableCache.clear()
        MachEVehicleDrawable.clearCache()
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
        lastHudSabreKey = null
        osmMapView = null
        hudContainer = null
        hudGaugeView = null
        hudSabreText = null
        hudVoiceText = null
        riskCircleBadgeView = null
        trafficStatusBoxView = null
        topRightContainer = null
        topAlertSubStack = null
        rightActionRailView = null
        turnManeuverView = null
        drivingSessionPanelView = null
        hotspotCountdownAlertView?.stopFlashing()
        hotspotCountdownAlertView = null
        topRightAlertView = null
        tripSummaryOverlay = null
        bottomLeftContainer = null
        fasterRoutePromptView = null
        quickReportButton = null
        incidentReportOverlay = null
        reportOverlayAutoDismissJob?.cancel()
        reportOverlayAutoDismissJob = null
        lastHudOverlayIsNight = null
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun renderBreadcrumbs7Day() {
        val map = osmMapView ?: return
        val showBreadcrumbs = RadarAppState.settings.value.showBreadcrumbs7Day
        val density = carContext.resources.displayMetrics.density
        val activeRouteMask = if (RadarAppState.activeDestination.value != null && routePoints.size >= 2) {
            routePoints
        } else {
            emptyList()
        }
        if (overlayRenderer.renderBreadcrumbs7Day(map, showBreadcrumbs, breadcrumbs7Day, density, activeRouteMask)) {
            bringVehicleMarkerToFront(map)
            map.invalidate()
        }
    }

    private fun renderTrafficCameras() {
        val map = osmMapView ?: return
        val currentSettings = RadarAppState.settings.value
        if (overlayRenderer.renderTrafficCameras(
                map = map,
                cameras = trafficCameras,
                speedCamEnabled = currentSettings.speedCameraAlertsEnabled,
                redLightCamEnabled = currentSettings.redLightCameraAlertsEnabled,
                circleIconFactory = { fillArgb, strokeArgb, sizePx ->
                    createCircleDrawable(fillArgb, strokeArgb, sizePx)
                }
            )
        ) {
            bringVehicleMarkerToFront(map)
            map.invalidate()
        }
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
        val summary = completedTripSummary

        // Map actions (Search, Detour/Radar Bands, Settings) are docked in the compact right-edge
        // vertical rail below the locked top HUD, and Mute lives on the large bottom-bar button.
        // NavigationTemplate requires a non-empty ActionStrip, so we provide a minimal single
        // icon-only Settings button (or Dismiss during Trip Summary) with NO redundant Mute pill.
        val actionStrip = if (summary != null) {
            ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setTitle("Dismiss")
                        .setIcon(carIcon(R.drawable.ic_stop_nav))
                        .setOnClickListener {
                            RadarAppState.dismissCompletedTripSummary()
                            invalidate()
                        }
                        .build()
                )
                .build()
        } else {
            ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setIcon(carIcon(R.drawable.ic_settings_gear))
                        .setOnClickListener {
                            screenManager.push(CarSettingsScreen(carContext))
                        }
                        .build()
                )
                .build()
        }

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

        // Single source of truth for radar alerts: NEVER push activeRadar into NavigationTemplate's
        // top-left MessageInfo (which duplicated the radar alert card and collapsed the top HUD).
        if (summary != null) {
            builder.setNavigationInfo(
                MessageInfo.Builder("Trip Summary")
                    .setText(TripSummaryOverlayView.formatCompactHeaderText(summary))
                    .setImage(CarIcon.APP_ICON)
                    .build()
            )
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
        }

        return builder.build()
    }
}
