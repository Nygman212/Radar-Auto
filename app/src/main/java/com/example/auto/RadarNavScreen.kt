package com.example.auto

import android.app.Presentation
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.VirtualDisplay
import android.location.Location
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
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.service.DrivingEnvironmentMode
import com.example.service.RadarForegroundService
import com.example.service.SpeedAutoZoomController
import com.example.service.WzSabreBannerManager
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatUiState
import com.example.state.ActiveTripTelemetry
import com.example.state.AircraftTarget
import com.example.state.AlertEncounter
import com.example.state.AmbientWeatherSnapshot
import com.example.state.AverageSpeedZoneState
import com.example.state.DeadReckoningState
import com.example.state.DriverMode
import com.example.state.EnforcementRiskState
import com.example.state.FasterRouteOffer
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RoadAlert
import com.example.state.RoutingFallbackNotice
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import com.example.state.legDistanceMeters
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.StandaloneLockoutCue
import com.example.state.TelemetryGaugeState
import com.example.state.ThreatBanner
import com.example.state.ThreatRouteSegment
import com.example.state.TrackedBogey
import com.example.state.TrafficCamera
import com.example.state.TrafficIncident
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UpcomingHotspotAlert
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay

/**
 * Primary Android Auto Screen rendering a pure TomTom map canvas (Map Display + Satellite Hybrid +
 * Orbis Traffic Flow/Incidents) onto a VirtualDisplay, paired with a live dark-glass Radar &
 * Telemetry HUD overlay respecting SurfaceCallback stableArea, SABRE & Traffic Incident markers,
 * Heatmap layers, TomTom Extended Routing turn cards, and non-blocking alerts.
 *
 * Thin Android Auto [Screen] coordinator delegating HUD inflation/layout/hit-testing to
 * [RadarNavHudBinder], surface/camera/overlay rendering to [RadarNavSurfaceController], and
 * reactive state observation to [RadarNavStateObserver].
 */
class RadarNavScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {

    companion object {
        internal fun formatAvgZoneTopLeftText(
            avgZone: AverageSpeedZoneState,
            leadIncident: TrafficIncident?
        ): String = RadarNavHudBinder.formatAvgZoneTopLeftText(avgZone, leadIncident)

        enum class CorridorStatusLevel {
            CLEAR,
            MODERATE_RISK,
            HIGH_RISK,
            HOTSPOT,
            LIVE_ALERT
        }

        const val HEATMAP_PROXIMITY_METERS: Double = 300.0
        const val BOTTOM_FLOAT_MARGIN_DP: Float = 16f

        internal fun isNearActiveHeatmapZone(
            location: Location?,
            activeHotspotAlert: UpcomingHotspotAlert?,
            rfClusters: List<HeatMapCluster>,
            sabreZones: List<SabreHeatZone>,
            proximityMeters: Double = HEATMAP_PROXIMITY_METERS
        ): Boolean = RadarNavHudBinder.isNearActiveHeatmapZone(
            location = location,
            activeHotspotAlert = activeHotspotAlert,
            rfClusters = rfClusters,
            sabreZones = sabreZones,
            proximityMeters = proximityMeters
        )

        internal fun resolveCorridorStatusLevel(
            riskScore: Int,
            riskScoreEnabled: Boolean = true,
            isInHotspotZone: Boolean = false,
            activeRadarBandLabel: String? = null,
            nearestAlertLabel: String? = null,
            nearestAlertDistanceMiles: Double? = null
        ): CorridorStatusLevel = RadarNavHudBinder.resolveCorridorStatusLevel(
            riskScore = riskScore,
            riskScoreEnabled = riskScoreEnabled,
            isInHotspotZone = isInHotspotZone,
            activeRadarBandLabel = activeRadarBandLabel,
            nearestAlertLabel = nearestAlertLabel,
            nearestAlertDistanceMiles = nearestAlertDistanceMiles
        )

        internal fun computeWazeCompositeKeys(
            alertId: String?,
            alertType: SabreAlertType?,
            lat: Double?,
            lng: Double?
        ): Set<String> = RadarNavHudBinder.computeWazeCompositeKeys(
            alertId = alertId,
            alertType = alertType,
            lat = lat,
            lng = lng
        )

        internal fun stripStaleRadarFooterTag(text: String): String =
            RadarNavHudBinder.stripStaleRadarFooterTag(text)

        internal fun formatGaugeFooterStatus(
            themeShort: String,
            riskScore: Int,
            riskScoreEnabled: Boolean,
            isMapPanned: Boolean,
            isInPanMode: Boolean,
            isAutoZoomPaused: Boolean,
            speedAutoZoomEnabled: Boolean,
            nearestAlertLabel: String?,
            nearestAlertDistanceMiles: Double?,
            isInHotspotZone: Boolean = false,
            activeRadarBandLabel: String? = null,
            primaryThreat: ActiveThreatItem? = null,
            hasActiveRadarLock: Boolean = false,
            suppressHotspotTicker: Boolean = false,
            suppressRadarTicker: Boolean = false,
            driverMode: DriverMode = DriverMode.ENTHUSIAST,
            standaloneLockoutCue: StandaloneLockoutCue? = null,
            activeTopLeftWazeKeys: Set<String> = emptySet(),
            primaryThreatCoordinate: LatLngPoint? = null
        ): String = RadarNavHudBinder.formatGaugeFooterStatus(
            themeShort = themeShort,
            riskScore = riskScore,
            riskScoreEnabled = riskScoreEnabled,
            isMapPanned = isMapPanned,
            isInPanMode = isInPanMode,
            isAutoZoomPaused = isAutoZoomPaused,
            speedAutoZoomEnabled = speedAutoZoomEnabled,
            nearestAlertLabel = nearestAlertLabel,
            nearestAlertDistanceMiles = nearestAlertDistanceMiles,
            isInHotspotZone = isInHotspotZone,
            activeRadarBandLabel = activeRadarBandLabel,
            primaryThreat = primaryThreat,
            hasActiveRadarLock = hasActiveRadarLock,
            suppressHotspotTicker = suppressHotspotTicker,
            suppressRadarTicker = suppressRadarTicker,
            driverMode = driverMode,
            standaloneLockoutCue = standaloneLockoutCue,
            activeTopLeftWazeKeys = activeTopLeftWazeKeys,
            primaryThreatCoordinate = primaryThreatCoordinate
        )

        /**
         * Evaluates whether Native Android Auto (`playCompliantAaLayoutEnabled == true`) should
         * populate `RoutingInfo.Builder.setNextStep(...)` for `activeStepIndex + 1`.
         *
         * Native Android Auto supports only a single `NEXT` strip (never a third `THEN` tier):
         * - Populates `setNextStep(...)` when `activeStepIndex + 1` exists and either the active
         *   Highway/City `Early "NEXT"` setting equals [RadarHudSettings.TURN_PREVIEW_ALWAYS] or
         *   the vehicle's live distance to `activeStepIndex + 1` is `<=` the threshold.
         * - Omits `setNextStep(...)` outside that gate.
         */
        internal fun shouldPopulateNativeNextStep(
            navState: ActiveNavigationState,
            step: NavStepPreview?,
            drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode: DriverMode = DriverMode.STANDARD,
            settings: RadarHudSettings = RadarHudSettings()
        ): Boolean {
            val primaryStep = navState.primaryStep ?: navState.steps.getOrNull(navState.activeStepIndex)
            val candidateNextStep = navState.nextStep?.takeIf {
                it != primaryStep && !ActiveNavigationState.isDuplicateManeuverSlot(it, primaryStep)
            }
            val hasNextStep = candidateNextStep != null ||
                (step?.nextStep != null &&
                    (step.nextStep.instruction.isNotBlank() || step.nextStep.roadName.isNotBlank()))
            if (!hasNextStep) return false

            val isHighway = if (navState.isActive && (navState.primaryStep != null || navState.activeStepPreview != null)) {
                CascadingTurnPreviewEvaluator.isHighwayTurnPreviewContext(navState, drivingEnvironmentMode)
            } else if (step != null) {
                CascadingTurnPreviewEvaluator.isHighwayManeuverContext(step, drivingEnvironmentMode)
            } else {
                drivingEnvironmentMode == DrivingEnvironmentMode.HIGHWAY
            }

            val remainingToPrimaryMeters = when {
                navState.isActive && navState.remainingManeuverDistanceMeters > 0 ->
                    navState.remainingManeuverDistanceMeters
                step != null -> step.distanceMeters.coerceAtLeast(0)
                else -> 0
            }
            val nextLegMeters = when {
                candidateNextStep != null && navState.nextStepLegDistanceMeters > 0 ->
                    navState.nextStepLegDistanceMeters
                candidateNextStep != null -> candidateNextStep.legDistanceMeters
                step?.nextStep != null -> step.nextStep.distanceMeters.coerceAtLeast(0)
                else -> 0
            }
            return CascadingTurnPreviewEvaluator.shouldShowNextTurnPreview(
                distanceToNextStepMeters = remainingToPrimaryMeters + nextLegMeters,
                isHighwayContext = isHighway,
                driverMode = driverMode,
                settings = settings
            )
        }

        internal fun buildGatedPlayCompliantNavigationModels(
            destination: RouteDestination,
            step: NavStepPreview?,
            currentRoadName: String?,
            currentSpeedMps: Double,
            activeRoutePlan: OpenRoutePlan? = null,
            useMetricUnits: Boolean = false,
            activeStepIndex: Int = 0,
            activeNavigationState: ActiveNavigationState? = null,
            drivingEnvironmentMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
            driverMode: DriverMode = DriverMode.STANDARD,
            settings: RadarHudSettings = RadarHudSettings()
        ): ClusterNavigationController.Companion.PlayCompliantNavigationModels {
            val navState = activeNavigationState ?: ActiveNavigationState.INACTIVE
            val allowNextStep = shouldPopulateNativeNextStep(
                navState = navState,
                step = step,
                drivingEnvironmentMode = drivingEnvironmentMode,
                driverMode = driverMode,
                settings = settings
            )
            if (allowNextStep) {
                return ClusterNavigationController.buildPlayCompliantNavigationModels(
                    destination = destination,
                    step = step,
                    currentRoadName = currentRoadName,
                    currentSpeedMps = currentSpeedMps,
                    activeRoutePlan = activeRoutePlan,
                    useMetricUnits = useMetricUnits,
                    activeStepIndex = activeStepIndex,
                    activeNavigationState = activeNavigationState
                )
            }
            val primaryRouteStep = navState.primaryStep
                ?: navState.steps.getOrNull(navState.activeStepIndex)
                ?: activeRoutePlan?.steps?.getOrNull(activeStepIndex)
            val singleStepList = listOfNotNull(primaryRouteStep)
            val gatedPlan = activeRoutePlan?.copy(steps = singleStepList)
            val gatedNavState = activeNavigationState?.copy(
                steps = singleStepList,
                activeStepIndex = if (singleStepList.isNotEmpty()) 0 else -1,
                activeStep = primaryRouteStep,
                nextStep = null,
                thenStep = null,
                activeStepPreview = activeNavigationState.activeStepPreview?.copy(nextStep = null)
            )
            return ClusterNavigationController.buildPlayCompliantNavigationModels(
                destination = destination,
                step = step?.copy(nextStep = null),
                currentRoadName = currentRoadName,
                currentSpeedMps = currentSpeedMps,
                activeRoutePlan = gatedPlan,
                useMetricUnits = useMetricUnits,
                activeStepIndex = 0,
                activeNavigationState = gatedNavState
            )
        }

        internal fun computeFlushRightMarginPx(
            surfaceWidth: Int,
            visibleAreaRight: Int,
            density: Float
        ): Int = RadarNavHudBinder.computeFlushRightMarginPx(surfaceWidth, visibleAreaRight, density)

        internal fun computeLockedTopHudMarginsPx(density: Float): Rect =
            RadarNavHudBinder.computeLockedTopHudMarginsPx(density)

        internal fun resolveTopHudTopMarginPx(
            metrics: AutoViewportMetrics,
            playCompliantModeEnabled: Boolean
        ): Int = RadarNavHudBinder.resolveTopHudTopMarginPx(metrics, playCompliantModeEnabled)

        internal fun computeTopHudActionStripClearancePx(density: Float): Int =
            RadarNavHudBinder.computeTopHudActionStripClearancePx(density)

        internal fun computeBottomSafeMarginPx(
            surfaceHeight: Int,
            stableAreaBottom: Int,
            visibleAreaBottom: Int,
            density: Float,
            playCompliantModeEnabled: Boolean = false
        ): Int = RadarNavHudBinder.computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = stableAreaBottom,
            visibleAreaBottom = visibleAreaBottom,
            density = density,
            playCompliantModeEnabled = playCompliantModeEnabled
        )

        internal fun computeHudExclusionRects(
            rawBounds: List<RectF>,
            padPx: Float
        ): List<RectF> = RadarNavHudBinder.computeHudExclusionRects(rawBounds, padPx)

        internal fun computeCameraSafeZoneOffsetY(
            surfaceHeight: Int,
            topOccupiedPx: Int,
            bottomOccupiedPx: Int
        ): Int = RadarNavHudBinder.computeCameraSafeZoneOffsetY(
            surfaceHeight = surfaceHeight,
            topOccupiedPx = topOccupiedPx,
            bottomOccupiedPx = bottomOccupiedPx
        )

        internal fun isDrivingUxRestricted(
            speedMph: Double,
            carHardwareSpeedMps: Double? = RadarAppState.carHardwareSpeedMps.value
        ): Boolean {
            val effectiveMph = if (carHardwareSpeedMps != null && carHardwareSpeedMps.isFinite() && carHardwareSpeedMps >= 0.0) {
                carHardwareSpeedMps * 2.23693629
            } else {
                speedMph
            }
            return effectiveMph.isFinite() && effectiveMph >= SpeedAutoZoomController.STATIONARY_SPEED_THRESHOLD_MPH
        }
    }

    internal val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val alertDbRepository = AlertDatabaseRepository.getInstance(carContext.applicationContext)

    internal var virtualDisplay: VirtualDisplay? = null
    internal var presentation: Presentation? = null
    internal var osmMapView: MapView? = null
    internal val sabreMarkers = mutableListOf<Marker>()
    internal val incidentMarkers = mutableListOf<Marker>()
    internal val poiMarkers = mutableListOf<Marker>()
    internal val clusterPolygons = mutableListOf<Polygon>()
    internal val sabreZonePolygons = mutableListOf<Polygon>()
    internal val lockoutZonePolygons = mutableListOf<Polygon>()
    internal var enabledAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
    internal var lastRenderedLockoutZoneSig: String? = null
    internal val zoneBadgeOverlay by lazy {
        ZoneLabelBadgeOverlay(density = carContext.resources.displayMetrics.density)
    }
    internal val overlayRenderer = CarMapOverlayRenderer()
    internal var vehicleMarker: Marker? = null
    internal var mysteryAnimationPhaseTick: Int = 0
    internal var deadReckoningState: DeadReckoningState = RadarAppState.deadReckoningState.value
    internal var deadReckoningPreviewPath: List<LatLngPoint> = RadarAppState.deadReckoningPreviewPath.value
    internal var activePersistentSabreBanner: ThreatBanner? = RadarAppState.activePersistentSabreBanner.value
    internal val wazeBannerLifecycleTracker = WzSabreBannerManager.BannerLifecycleTracker()
    internal var lastRecordedSabreIpcResponseAtMs: Long? = null
    internal val clusterNavController = ClusterNavigationController(carContext) {
        stateObserver.handleClusterStopNavigation()
    }
    internal val heatmapTileProvider = RadarHeatmapTileProvider()
    internal val heatmapOverlay = HeatmapOsmdroidOverlay(
        tileProvider = heatmapTileProvider,
        layerId = HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF
    )
    internal val sabreHeatmapTileProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
    internal val sabreHeatmapOverlay = HeatmapOsmdroidOverlay(
        tileProvider = sabreHeatmapTileProvider,
        layerId = HeatmapOsmdroidOverlay.LAYER_ID_SABRE_TRAP
    )
    internal var weatherTileOverlay: TilesOverlay? = null
    internal var trafficTileOverlay: TilesOverlay? = null
    internal var incidentsTileOverlay: TilesOverlay? = null
    internal var lastTrafficOverlayIsDark: Boolean? = null
    internal var labelTileOverlay: TilesOverlay? = null
    internal var vectorLabelOverlay: TomTomVectorLabelOverlay? = null

    internal var persistentHudLayer: FrameLayout? = null
    internal var transientOverlayLayer: FrameLayout? = null
    internal var topCenterTransientStack: LinearLayout? = null
    internal var hudContainer: LinearLayout? = null
    internal var hudGaugeView: HudSpeedRadarGaugeView? = null
    internal var autoTelemetryGaugeView: AutoTelemetryGaugeView? = null
    internal var autoAltimeterGaugeView: AutoTelemetryGaugeView? = null
    internal var detectorStatusPillView: DetectorStatusPillView? = null
    internal var currentTelemetryPodTier: AutoTelemetryPodTier = AutoTelemetryPodTier.TIER_3_HIDDEN
    internal var manualBleScanFeedbackUntilMs: Long = 0L
    internal var activeDetectorCapabilities: com.example.state.DetectorCapabilities =
        RadarAppState.activeDetectorCapabilities.value
    internal var activeNormalizedBogeys: List<com.example.state.Bogey> =
        RadarAppState.activeNormalizedBogeys.value
    internal var detectorSupportsArrows: Boolean = activeDetectorCapabilities.supportsArrows
    internal var detectorShortName: String = activeDetectorCapabilities.shortName
    internal var activeTrackedBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value
    internal var activeTopLeftWazeKeys: Set<String> = emptySet()
    internal var telemetryGaugeState: TelemetryGaugeState = RadarAppState.telemetryGaugeState.value
    internal var hudSabreText: TextView? = null
    internal var hudVoiceText: TextView? = null
    internal var riskCircleBadgeView: RiskCircleBadgeView? = null
    internal var trafficStatusBoxView: TrafficStatusBoxView? = null
    internal var topRightContainer: LinearLayout? = null
    internal var topMergedRowView: LinearLayout? = null
    internal var topAlertSubStack: LinearLayout? = null
    internal var rightActionRailView: AutoRightActionRailView? = null
    internal var rightAlertStackContainer: LinearLayout? = null
    internal var topLeftTurnStackView: TopLeftCascadingTurnStackView? = null
    internal var startupDestinationChipsView: StartupDestinationChipsHudView? = null
    internal val startupDestinationChipsTracker = StartupDestinationChipsSessionTracker()
    internal var startupChipsAutoDismissJob: Job? = null
    internal var topLeftWazeHazardView: TopLeftWazeHazardHudView? = null
    internal var playCompliantWazeAlertView: TopLeftWazeHazardHudView? = null
    internal var turnManeuverView: TurnManeuverHudView? = null
    internal var secondaryTurnPreviewView: SecondaryTurnPreviewHudView? = null
    internal var thenTurnPreviewView: SecondaryTurnPreviewHudView? = null
    internal var drivingSessionPanelView: DrivingSessionPanelView? = null
    internal var sessionAlertRestoreJob: Job? = null
    internal var isSessionHiddenForAlert: Boolean = false
    internal var hotspotCountdownAlertView: HotspotCountdownAlertView? = null
    internal var topRightAlertView: TopRightAlertHudView? = null
    internal var tripSummaryOverlay: TripSummaryOverlayView? = null
    internal val arrivalDebriefController = ArrivalDebriefMapController()
    internal var lastFramedArrivalKey: String? = null
    internal var lastStartedCountdownSummaryId: String? = null
    internal var routeOverviewOverlay: AutoRouteOverviewOverlayView? = null
    internal var routeOverviewFallbackNoticeView: TextView? = null
    internal var routingFallbackNotice: RoutingFallbackNotice = RadarAppState.routingFallbackNotice.value
    internal var lastShownRoutingFallbackEventId: Long = 0L
    internal val routeOverviewAutoStartController = RouteOverviewAutoStartController()
    internal var routeOverviewAutoStartJob: Job? = null
    internal var routeOverviewPendingDestination: RouteDestination? = RadarAppState.routeOverviewPendingDestination.value
    internal var routeAlternatives: List<OpenRoutePlan> = RadarAppState.routeAlternatives.value
    internal var selectedRouteIndex: Int = RadarAppState.selectedRouteIndex.value
    internal val routeOverviewMapOverlays = mutableListOf<Overlay>()
    internal val routeOverviewPillMarkers = mutableListOf<Marker>()
    internal val routeOverviewDeltaTagAnchors = mutableListOf<Pair<Int, GeoPoint>>()
    internal var lastFramedOverviewSignature: Int? = null
    internal val isRouteOverviewMode: Boolean
        get() = routeOverviewPendingDestination != null && completedTripSummary == null
    internal var bottomHudBarRow: LinearLayout? = null
    internal var bottomLeftContainer: LinearLayout? = null
    internal var compactBottomTickerSlot: LinearLayout? = null
    internal var compactBottomTickerText: TextView? = null
    internal var lastCompactTickerText: String = ""
    internal var lastCompactTickerColor: Int = Color.WHITE
    internal var fasterRoutePromptView: AutoFasterRoutePromptView? = null
    internal var quickReportButton: AutoQuickReportButtonView? = null
    internal var incidentReportOverlay: AutoIncidentReportOverlayView? = null
    internal var reportOverlayAutoDismissJob: Job? = null
    internal var lastVisibleArea: Rect = Rect()
    internal var lastStableArea: Rect = Rect()
    internal var surfaceWidth = 0
    internal var surfaceHeight = 0
    internal var surfaceDpi = 0
    internal var viewportMetrics: AutoViewportMetrics = AutoViewportMetrics.compute(
        surfaceWidthPx = 0,
        surfaceHeightPx = 0,
        surfaceDpi = 0,
        visibleArea = null,
        stableArea = null,
        fallbackDensity = 1.5f
    )
    internal var lastCameraSafeOffsetX: Int = Int.MIN_VALUE
    internal var lastCameraSafeOffsetY: Int = Int.MIN_VALUE
    internal var lastCameraStationaryState: Boolean? = null

    internal var navStepPreview: NavStepPreview? = RadarAppState.navStepPreview.value
    internal var activeNavigationState: ActiveNavigationState = RadarAppState.activeNavigationState.value
    internal var ambientWeatherSnapshot: AmbientWeatherSnapshot? = RadarAppState.ambientWeather.value
    internal var activeFasterRouteOffer: FasterRouteOffer? = RadarAppState.fasterRouteOffer.value
    internal var activeHotspotAlert: UpcomingHotspotAlert? = RadarAppState.activeHotspotAlert.value
    internal var activeThreatUiState: ActiveThreatUiState = RadarAppState.activeThreatUiState.value
    internal var completedTripSummary: TripSummary? = RadarAppState.completedTripSummary.value
    internal var activeTripTelemetry: ActiveTripTelemetry = RadarAppState.activeTrip.value
    internal var activeRadar: UnidenAlert? = RadarAppState.activeRadarAlert.value
    internal var unidenState: UnidenConnectionState = RadarAppState.unidenConnectionState.value
    internal var speedMph: Double = RadarAppState.currentSpeedMph.value
    internal var speedLimitMph: Int? = RadarAppState.speedLimitMph.value
    internal var currentRoadName: String? = RadarAppState.currentRoadName.value
    internal var freeDriveLocationInfo: FreeDriveLocationInfo = RadarAppState.freeDriveLocationInfo.value
    internal var breadcrumbs7Day: List<RenderedBreadcrumbSegment> = RadarAppState.breadcrumbs7Day.value
    internal var trafficCameras: List<TrafficCamera> = RadarAppState.trafficCameras.value
    internal var gpsLossMuteState: GpsLossMuteState = RadarAppState.gpsLossMuteState.value
    internal var driverMode: DriverMode = RadarAppState.driverMode.value
    internal var activeStandaloneLockoutCue: StandaloneLockoutCue? = RadarAppState.activeStandaloneLockoutCue.value
    internal var trafficIncidents: List<TrafficIncident> = RadarAppState.trafficIncidents.value
    internal var aheadAlerts: List<RoadAlert> = RadarAppState.filteredSabreAlerts.value
    internal var rawAlerts: List<RoadAlert> = RadarAppState.rawSabreAlerts.value
    internal var routePoints: List<LatLngPoint> = RadarAppState.routePoints.value
    internal var threatRouteSegments: List<ThreatRouteSegment> = RadarAppState.threatRouteSegments.value
    internal var aircraftTargets: List<AircraftTarget> = RadarAppState.aircraftTargets.value
    internal var enforcementRisk: EnforcementRiskState = RadarAppState.enforcementRisk.value
    internal var averageSpeedZone: AverageSpeedZoneState = RadarAppState.averageSpeedZone.value
    internal var unidenAutomation: UnidenAutomationState = RadarAppState.unidenAutomation.value
    internal var filteredEncounters: List<AlertEncounter> = emptyList()
    internal var hotspotClusters: List<HeatMapCluster> = emptyList()
    internal var sabreHistoricalAlerts: List<SabreHistoricalAlert> = emptyList()
    internal var sabreHeatZones: List<SabreHeatZone> = emptyList()
    internal var lastRenderedEncounters: List<AlertEncounter>? = null
    internal var lastRenderedClusters: List<HeatMapCluster>? = null
    internal var lastRenderedHeatmapEnabled: Boolean? = null
    internal var lastRenderedSabreHistory: List<SabreHistoricalAlert>? = null
    internal var lastRenderedSabreZones: List<SabreHeatZone>? = null
    internal var lastRenderedSabreHeatmapEnabled: Boolean? = null
    internal var lastRenderedAheadAlerts: List<RoadAlert>? = null
    internal var lastRenderedRawAlerts: List<RoadAlert>? = null
    internal var lastRenderedIncidents: List<TrafficIncident>? = null
    internal var lastRenderedSabreHazardScale: Float? = null
    internal var lastRenderedSabreFadeSig: String? = null
    internal var lastRenderedIncidentHazardScale: Float? = null
    internal var lastRenderedIncidentFadeSig: String? = null
    internal var lastHudSabreKey: String? = null
    internal var routePois: List<RoutePoi> = RadarAppState.routePois.value
    internal var activePitStop: RoutePoi? = RadarAppState.activePitStop.value
    internal var lastRenderedRoutePois: List<RoutePoi>? = null
    internal var lastRenderedPitStopId: String? = null
    internal var voiceState: VoiceListeningState = RadarAppState.voiceState.value
    internal var lastAppliedDarkTheme: Boolean? = null
    internal var lastAppliedViewTheme: MapViewTheme? = null
    internal var lastAppliedBaseTileSourceName: String? = null
    internal var lastHudOverlayIsNight: Boolean? = null
    internal var lastHudOverlayBanditMode: Boolean? = null

    internal val headingSession = HeadingSmoother.Session()
    internal val smoothedHeadingDeg: Float? get() = headingSession.currentHeadingDeg
    internal var lastAppliedMapOrientationDeg: Float? = null
    internal var lastFixGeoPoint: GeoPoint? = null
    internal var interpolatedAvatarPoint: LatLngPoint? = null
    internal var lastObservedActiveStepIndex: Int = -1
    internal var lastLiveTrailAnchorPoint: LatLngPoint? = null
    internal var lastCameraCenterPoint: GeoPoint? = null
    internal var activeTopRightBanner: ThreatBanner? = null
    internal var alertAutoHideJob: Job? = null
    internal var isScreenStarted: Boolean = false
    internal var isOsmMapPaused: Boolean = false
    private var lastServiceStartRetryAtMs: Long = 0L
    private var lastTemplateRenderKey: String? = null
    internal var drivingEnvironmentMode: DrivingEnvironmentMode = RadarAppState.drivingEnvironmentMode.value
    internal val speedAutoZoomController = SpeedAutoZoomController()
    internal var isMapPanned: Boolean = false
    internal var isInPanMode: Boolean = false
    internal var currentZoomLevel: Double = 14.5
    internal val isAutoZoomPaused: Boolean
        get() = speedAutoZoomController.isPausedByUser

    internal val hudBinder = RadarNavHudBinder(this)
    internal val surfaceController = RadarNavSurfaceController(this)
    internal val stateObserver = RadarNavStateObserver(this)

    private fun pauseAttachedMapView() {
        val map = osmMapView ?: return
        isOsmMapPaused = true
        runCatching {
            map.setUseDataConnection(false)
            map.onPause()
        }
    }

    private fun resumeAttachedMapView() {
        val map = osmMapView ?: return
        isOsmMapPaused = false
        runCatching {
            map.setUseDataConnection(true)
            map.onResume()
            map.invalidate()
        }
    }

    private fun ensureForegroundServiceRunning(trigger: String) {
        if (RadarAppState.serviceRunning.value || RadarAppState.userStoppedService.value) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastServiceStartRetryAtMs < 2_500L) return
        lastServiceStartRetryAtMs = nowMs
        val started = runCatching {
            RadarForegroundService.start(carContext.applicationContext)
        }.getOrDefault(false)
        if (started) {
            RadarAppState.appendLog("AUTO", "Retried foreground telemetry service start ($trigger)")
        }
    }

    init {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                isScreenStarted = true
                ensureForegroundServiceRunning("ON_START")
                resumeAttachedMapView()
            }

            override fun onResume(owner: LifecycleOwner) {
                isScreenStarted = true
                ensureForegroundServiceRunning("ON_RESUME")
                resumeAttachedMapView()
            }

            override fun onStop(owner: LifecycleOwner) {
                isScreenStarted = false
                pauseAttachedMapView()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                isScreenStarted = false
                isOsmMapPaused = false
                alertAutoHideJob?.cancel()
                sessionAlertRestoreJob?.cancel()
                sessionAlertRestoreJob = null
                isSessionHiddenForAlert = false
                reportOverlayAutoDismissJob?.cancel()
                wazeBannerLifecycleTracker.clear()
                lastRecordedSabreIpcResponseAtMs = null
                lastShownRoutingFallbackEventId = 0L
                routingFallbackNotice = RoutingFallbackNotice.INACTIVE
                screenScope.cancel()
                clusterNavController.release()
                runCatching {
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                }
                surfaceController.releaseSurfaceResources()
            }
        })

        stateObserver.startObserving()
    }

    private fun computeTemplateRenderKey(): String {
        val activeDest = RadarAppState.activeDestination.value
        val summary = completedTripSummary
        val voice = voiceState
        val voiceKey = when (voice) {
            is VoiceListeningState.Listening -> "L:${voice.partialTranscript}"
            else -> voice.javaClass.simpleName
        }
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value
        if (!playCompliant) {
            return "${summary?.id}|${routeOverviewPendingDestination?.placeId}|${activeDest?.placeId}|$voiceKey|$isInPanMode|false"
        }
        val step = navStepPreview
        val navState = activeNavigationState
        val drivingRestricted = isDrivingUxRestricted(speedMph)
        val muted = RadarAppState.isUnifiedHudMuted()
        val currentSettings = RadarAppState.settings.value
        val useMetric = currentSettings.useMetricUnits
        val navSig = if (activeDest != null && summary == null && !isRouteOverviewMode) {
            val allowNativeNextStep = shouldPopulateNativeNextStep(
                navState = navState,
                step = step,
                drivingEnvironmentMode = drivingEnvironmentMode,
                driverMode = driverMode,
                settings = currentSettings
            )
            "${step?.maneuverDirection?.name}:${step?.instruction}:${step?.roadName}:${step?.distanceMeters}:" +
                "${step?.remainingMeters}:${step?.remainingSeconds}:${step?.isRecalculating}:" +
                "${step?.nextStep?.maneuverDirection?.name}:${step?.nextStep?.instruction}:${step?.nextStep?.distanceMeters}:" +
                "${navState.activeStepIndex}:${navState.isRerouting}:$allowNativeNextStep"
        } else {
            "IDLE"
        }
        return "${summary?.id}|${routeOverviewPendingDestination?.placeId}|${activeDest?.placeId}|$voiceKey|" +
            "$isInPanMode|true|$muted|$drivingRestricted|$useMetric|$navSig"
    }

    internal fun invalidateTemplateIfChanged() {
        val nextKey = computeTemplateRenderKey()
        if (nextKey != lastTemplateRenderKey) {
            lastTemplateRenderKey = nextKey
            invalidate()
        }
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        isOsmMapPaused = false
        if (surfaceContainer.width > 0 && surfaceContainer.height > 0 &&
            (lastVisibleArea.right > surfaceContainer.width ||
                lastVisibleArea.bottom > surfaceContainer.height ||
                lastStableArea.right > surfaceContainer.width ||
                lastStableArea.bottom > surfaceContainer.height ||
                surfaceWidth != surfaceContainer.width ||
                surfaceHeight != surfaceContainer.height)
        ) {
            lastVisibleArea.setEmpty()
            lastStableArea.setEmpty()
        }
        ensureForegroundServiceRunning("SURFACE_ATTACH")
        surfaceController.onSurfaceAvailable(surfaceContainer)
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        surfaceController.onVisibleAreaChanged(visibleArea)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        surfaceController.onStableAreaChanged(stableArea)
    }

    override fun onClick(x: Float, y: Float) {
        hudBinder.ensureBottomHudLayoutSyncedForHitTest()
        if (surfaceController.isEmptyMapTap(x, y)) {
            surfaceController.wakeMapControlsOnEmptyTap()
            return
        }
        hudBinder.handleClick(x, y)
    }

    internal fun wakeNavigationControls() {
        invalidate()
        if (RadarAppState.playCompliantAaLayoutEnabled.value) {
            hudBinder.updateTopCornerBadges()
            hudBinder.refreshAllOverlayBounds()
        }
    }

    internal fun handleAlertBannerTap(): Boolean = hudBinder.handleAlertBannerTap()

    internal fun syncQuickReportButtonVisibility() = hudBinder.syncQuickReportButtonVisibility()

    internal fun renderRoadControlMarkers() = surfaceController.renderRoadControlMarkers()

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        surfaceController.onSurfaceDestroyed(surfaceContainer)
        lastVisibleArea.setEmpty()
        lastStableArea.setEmpty()
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        surfaceController.onScroll(distanceX, distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        surfaceController.onScale(focusX, focusY, scaleFactor)
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        surfaceController.onFling(velocityX, velocityY)
    }

    internal fun handlePanScroll(distanceX: Float, distanceY: Float) {
        surfaceController.handlePanScroll(distanceX, distanceY)
    }

    internal fun handleMapScale(scaleFactor: Float) {
        surfaceController.handleMapScale(scaleFactor)
    }

    internal fun handleZoomIn(): Double = surfaceController.handleZoomIn()

    internal fun handleZoomOut(): Double = surfaceController.handleZoomOut()

    internal fun handleRecenter() {
        surfaceController.handleRecenter()
    }

    internal fun bringVehicleToFront(map: MapView, marker: Marker? = vehicleMarker) {
        bringVehicleMarkerToFront(map, marker)
    }

    private fun bringVehicleMarkerToFront(map: MapView, marker: Marker? = vehicleMarker) {
        surfaceController.ensurePersistentHeatmapLayersAttached(mapOverride = map, notifyViewportMoved = false)
        enforceOverlayLayerStack(map, marker)
    }

    internal fun enforceOverlayLayerStack(map: MapView, marker: Marker? = vehicleMarker) {
        val overlays = map.overlays
        if (zoneBadgeOverlay.currentBadges().isNotEmpty() && !overlays.contains(zoneBadgeOverlay)) {
            overlays.add(zoneBadgeOverlay)
        }
        if (marker != null && !overlays.contains(marker)) {
            overlays.add(marker)
        }
        val inRouteOverview = isRouteOverviewMode
        if (inRouteOverview && routeOverviewPillMarkers.isNotEmpty()) {
            routeOverviewPillMarkers.forEach { pillMarker ->
                if (!overlays.contains(pillMarker)) {
                    overlays.add(pillMarker)
                }
            }
        }
        heatmapOverlay.setRouteOverviewDimmed(dimmed = inRouteOverview, mapView = map)
        sabreHeatmapOverlay.setRouteOverviewDimmed(dimmed = inRouteOverview, mapView = map)
        val activeRoutePolylines = buildList<Overlay> {
            addAll(overlayRenderer.routeOverlayList())
            routeOverviewMapOverlays.forEach { ov ->
                if (ov is Polyline) add(ov)
            }
        }
        val geofencePolygons = buildList<Overlay>(
            clusterPolygons.size + sabreZonePolygons.size + lockoutZonePolygons.size
        ) {
            addAll(clusterPolygons)
            addAll(sabreZonePolygons)
            addAll(lockoutZonePolygons)
        }
        val isNavigatingNow = completedTripSummary == null && (
            activeRoutePolylines.isNotEmpty() ||
                (RadarAppState.activeDestination.value != null && routePoints.size >= 2)
        )
        CarMapOverlayRenderer.enforcePersistentLayerOrder(
            overlays = overlays,
            vectorLabelOverlay = vectorLabelOverlay,
            labelTileOverlay = labelTileOverlay,
            weatherTileOverlay = weatherTileOverlay,
            trafficTileOverlay = trafficTileOverlay,
            incidentsTileOverlay = incidentsTileOverlay,
            rfHeatmapOverlay = heatmapOverlay,
            sabreHeatmapOverlay = sabreHeatmapOverlay,
            breadcrumbOverlays = overlayRenderer.breadcrumbOverlayList(),
            geofenceOverlays = geofencePolygons,
            routeOverlays = activeRoutePolylines,
            zoneBadgeOverlay = zoneBadgeOverlay.takeIf { it.currentBadges().isNotEmpty() },
            vehicleMarker = marker,
            routeOverviewPillMarkers = if (inRouteOverview) routeOverviewPillMarkers else emptyList(),
            isActiveNavigation = isNavigatingNow
        )
    }

    private fun carIcon(@androidx.annotation.DrawableRes resId: Int): CarIcon {
        return CarIcon.Builder(IconCompat.createWithResource(carContext, resId)).build()
    }

    override fun onGetTemplate(): Template {
        val summary = completedTripSummary
        val playCompliant = RadarAppState.playCompliantAaLayoutEnabled.value

        if (!playCompliant) {
            // Map actions (Search, Detour/Radar Bands, Settings) live cleanly in the right-edge
            // vertical rail below the locked top HUD. Android Auto's NavigationTemplate requires a
            // non-empty ActionStrip, so we provide a single one-tap Map Layers control (replacing the
            // redundant top-right microphone button since Android Auto provides native voice on the
            // bottom dock) while preserving the 68dp right-edge clearance on topMergedRow.
            val actionStrip = if (summary != null) {
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle("Dismiss")
                            .setIcon(carIcon(R.drawable.ic_stop_nav))
                            .setOnClickListener {
                                hudBinder.handleDismissTripSummary()
                            }
                            .build()
                    )
                    .build()
            } else {
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setIcon(carIcon(R.drawable.ic_map_layers))
                            .setOnClickListener {
                                screenManager.push(CarMapThemeScreen(carContext))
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
                        hudBinder.updateHudOverlay()
                    }
                    invalidate()
                }
            }

            return builder.build()
        }

        // ── Play-Compliant AA Layout Mode (playCompliantAaLayoutEnabled == true) ──
        val drivingRestricted = isDrivingUxRestricted(speedMph)
        val isMuted = RadarAppState.isUnifiedHudMuted()
        val playCompliantActionStrip = if (summary != null) {
            ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setTitle("Dismiss")
                        .setIcon(carIcon(R.drawable.ic_stop_nav))
                        .setOnClickListener {
                            hudBinder.handleDismissTripSummary()
                        }
                        .build()
                )
                .build()
        } else {
            val settingsActionBuilder = Action.Builder()
                .setIcon(carIcon(R.drawable.ic_settings_gear))
                .setOnClickListener {
                    if (isDrivingUxRestricted(speedMph)) {
                        CarToast.makeText(
                            carContext,
                            "Settings locked while driving (CarUxRestrictions)",
                            CarToast.LENGTH_SHORT
                        ).show()
                    } else {
                        screenManager.push(CarSettingsScreen(carContext))
                    }
                }
            if (carContext.carAppApiLevel >= 5) {
                settingsActionBuilder.setEnabled(!drivingRestricted)
            }
            ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setIcon(carIcon(R.drawable.ic_route_search))
                        .setOnClickListener {
                            if (RadarAppState.isSimulationLoopActive.value) {
                                CarToast.makeText(
                                    carContext,
                                    "Route search locked during simulation loop",
                                    CarToast.LENGTH_SHORT
                                ).show()
                            } else {
                                screenManager.push(DestinationSearchScreen(carContext))
                            }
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
                .addAction(
                    Action.Builder()
                        .setIcon(carIcon(if (isMuted) R.drawable.ic_volume_off else R.drawable.ic_volume_up))
                        .setOnClickListener {
                            if (!RadarAppState.serviceRunning.value) {
                                runCatching { RadarForegroundService.start(carContext.applicationContext) }
                            }
                            val fb = RadarAppState.toggleUnifiedHudMute()
                            hudBinder.updateTopCornerBadges()
                            hudBinder.updateTopRightAlertOverlay(syncBottomTicker = false)
                            hudBinder.updateHudOverlay()
                            CarToast.makeText(carContext, fb.message, CarToast.LENGTH_SHORT).show()
                            invalidateTemplateIfChanged()
                        }
                        .build()
                )
                .addAction(settingsActionBuilder.build())
                .build()
        }

        val builder = NavigationTemplate.Builder()
            .setActionStrip(playCompliantActionStrip)

        val activeDest = RadarAppState.activeDestination.value
        if (summary == null && !isRouteOverviewMode && activeDest != null) {
            val activePlan = routeAlternatives.getOrNull(
                selectedRouteIndex.coerceIn(0, (routeAlternatives.size - 1).coerceAtLeast(0))
            ) ?: RadarAppState.activeRoutePlan.value
            val effectiveNavState = hudBinder.resolveEffectiveActiveNavigationState()
            val loc = RadarAppState.currentLocation.value
            val currentSpeedMps = when {
                loc != null && loc.hasSpeed() && loc.speed > 0f -> loc.speed.toDouble()
                speedMph > 0.0 -> speedMph / 2.23693629
                else -> 0.0
            }
            val currentSettings = RadarAppState.settings.value
            val models = buildGatedPlayCompliantNavigationModels(
                destination = activeDest,
                step = navStepPreview,
                currentRoadName = currentRoadName,
                currentSpeedMps = currentSpeedMps,
                activeRoutePlan = activePlan,
                useMetricUnits = currentSettings.useMetricUnits,
                activeStepIndex = RadarAppState.activeRouteStepIndex.value,
                activeNavigationState = effectiveNavState,
                drivingEnvironmentMode = drivingEnvironmentMode,
                driverMode = driverMode,
                settings = currentSettings
            )
            builder.setNavigationInfo(models.routingInfo)
            builder.setDestinationTravelEstimate(models.destinationTravelEstimate)
        }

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
                    hudBinder.updateHudOverlay()
                }
                invalidate()
            }
        }

        return builder.build()
    }
}
