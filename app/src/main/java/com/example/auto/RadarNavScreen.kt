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
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.MachEHeadlightController
import com.example.overlays.MachEVehicleDrawable
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.PoiMarkerDrawable
import com.example.overlays.ProximityRingStyle
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.WzSabreMarkerDrawables
import com.example.overlays.ZoneLabelBadgeOverlay
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewMarkerDrawables
import com.example.sabre.AheadFilter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.MapsConfig
import com.example.service.RadarForegroundService
import com.example.service.SpeedAutoZoomController
import com.example.service.WzSabreBannerManager
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatUiState
import com.example.state.ActiveTripTelemetry
import com.example.state.DeadReckoningState
import com.example.state.OpenRoutePlan
import com.example.state.RouteDestination
import com.example.state.ThreatDistanceFormatter
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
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
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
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

        enum class CorridorStatusLevel {
            CLEAR,
            MODERATE_RISK,
            HIGH_RISK,
            HOTSPOT,
            LIVE_ALERT
        }

        const val HEATMAP_PROXIMITY_METERS: Double = 300.0
        const val BOTTOM_FLOAT_MARGIN_DP: Float = 14f

        internal fun isNearActiveHeatmapZone(
            location: Location?,
            activeHotspotAlert: UpcomingHotspotAlert?,
            rfClusters: List<HeatMapCluster>,
            sabreZones: List<SabreHeatZone>,
            proximityMeters: Double = HEATMAP_PROXIMITY_METERS
        ): Boolean {
            if (activeHotspotAlert != null) return true
            val loc = location ?: return false
            val carPt = LatLngPoint(loc.latitude, loc.longitude)
            if (rfClusters.any {
                    AheadFilter.haversineMeters(carPt, LatLngPoint(it.centerLat, it.centerLng)) <= proximityMeters
                }
            ) {
                return true
            }
            return sabreZones.any {
                AheadFilter.haversineMeters(carPt, LatLngPoint(it.centerLat, it.centerLng)) <= proximityMeters
            }
        }

        internal fun resolveCorridorStatusLevel(
            riskScore: Int,
            riskScoreEnabled: Boolean = true,
            isInHotspotZone: Boolean = false,
            activeRadarBandLabel: String? = null,
            nearestAlertLabel: String? = null,
            nearestAlertDistanceMiles: Double? = null
        ): CorridorStatusLevel {
            if (!nearestAlertLabel.isNullOrBlank() && nearestAlertDistanceMiles != null) {
                return CorridorStatusLevel.LIVE_ALERT
            }
            if (isInHotspotZone || !activeRadarBandLabel.isNullOrBlank()) {
                return CorridorStatusLevel.HOTSPOT
            }
            if (!riskScoreEnabled) {
                return CorridorStatusLevel.CLEAR
            }
            return when {
                riskScore >= 55 -> CorridorStatusLevel.HIGH_RISK
                riskScore >= 30 -> CorridorStatusLevel.MODERATE_RISK
                else -> CorridorStatusLevel.CLEAR
            }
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
            nearestAlertDistanceMiles: Double?,
            isInHotspotZone: Boolean = false,
            activeRadarBandLabel: String? = null,
            primaryThreat: ActiveThreatItem? = null,
            hasActiveRadarLock: Boolean = false
        ): String {
            val panTag = when {
                isMapPanned || isInPanMode -> " • PANNED"
                isAutoZoomPaused && speedAutoZoomEnabled -> " • ZOOM PAUSED"
                else -> ""
            }

            if (primaryThreat != null) {
                if (primaryThreat.isRadar || hasActiveRadarLock) {
                    val radarTitle = if (primaryThreat.isRadar) {
                        primaryThreat.primaryHeader
                    } else {
                        activeRadarBandLabel ?: primaryThreat.shortLabel
                    }
                    return "$radarTitle • RADAR$panTag"
                }
                // Non-radar primary threat without active R8 radar lock:
                // omit radar band/frequency & R<score> tags and show explicit data source (WAZE / TOMTOM / HEATMAP)
                val distPart = primaryThreat.formattedDistance?.let { " • $it" }.orEmpty()
                return "${primaryThreat.shortLabel}$distPart • ${primaryThreat.source.footerTag}$panTag"
            }

            if (!nearestAlertLabel.isNullOrBlank() && nearestAlertDistanceMiles != null) {
                val distText = ThreatDistanceFormatter.formatDistanceMiles(nearestAlertDistanceMiles)
                return "$nearestAlertLabel • $distText • WAZE$panTag"
            }

            val statusText = when (
                resolveCorridorStatusLevel(
                    riskScore = riskScore,
                    riskScoreEnabled = riskScoreEnabled,
                    isInHotspotZone = isInHotspotZone,
                    activeRadarBandLabel = activeRadarBandLabel
                )
            ) {
                CorridorStatusLevel.HOTSPOT -> "Hotspot Zone"
                CorridorStatusLevel.HIGH_RISK -> "High Risk"
                CorridorStatusLevel.MODERATE_RISK -> "Moderate Risk"
                CorridorStatusLevel.CLEAR, CorridorStatusLevel.LIVE_ALERT -> "Corridor Clear"
            }
            return "$themeShort$panTag • $statusText"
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
         * Reserves clean upper-right clearance for Android Auto's mandatory single-action
         * NavigationTemplate ActionStrip (Voice Mic) so it never overlaps the merged top HUD
         * dialogue bar while preserving the locked 8dp top bezel.
         */
        internal fun computeTopHudActionStripClearancePx(density: Float): Int {
            return (68f * density).toInt()
        }

        /**
         * Computes uniform bottom floating margin (`14dp` above the bottom safe inset) for
         * bottom-anchored HUD controls and telemetry bars so they float cleanly above the lower
         * screen edge and align evenly with Android Auto's `+`, `-`, and recenter map controls.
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
            val floatMarginPx = kotlin.math.round(BOTTOM_FLOAT_MARGIN_DP * density).toInt()
            return systemBottomInset + floatMarginPx
        }

        /**
         * Expands rendered HUD card bounds by [padPx] so map zone pills (`• LOCKOUT`,
         * `• HAZARD`, `• RADAR`) never overlap or clip beneath floating HUD widgets.
         */
        internal fun computeHudExclusionRects(
            rawBounds: List<RectF>,
            padPx: Float
        ): List<RectF> {
            val safePad = padPx.coerceAtLeast(0f)
            return rawBounds.mapNotNull { rect ->
                if (rect.width() <= 0f || rect.height() <= 0f) {
                    null
                } else {
                    RectF(
                        rect.left - safePad,
                        rect.top - safePad,
                        rect.right + safePad,
                        rect.bottom + safePad
                    )
                }
            }
        }

        /**
         * Computes vertical map center offset (px) to keep the vehicle icon centered within the
         * unobstructed vertical band between the top HUD bar and bottom-left/bottom-right cards.
         */
        internal fun computeCameraSafeZoneOffsetY(
            surfaceHeight: Int,
            topOccupiedPx: Int,
            bottomOccupiedPx: Int
        ): Int {
            if (surfaceHeight <= 0) return 0
            val maxShift = (surfaceHeight / 5).coerceAtLeast(0)
            val rawShift = (topOccupiedPx.coerceAtLeast(0) - bottomOccupiedPx.coerceAtLeast(0)) / 2
            return rawShift.coerceIn(-maxShift, maxShift)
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
    private val lockoutZonePolygons = mutableListOf<Polygon>()
    private var enabledAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
    private var lastRenderedLockoutZoneSig: String? = null
    private val zoneBadgeOverlay by lazy {
        ZoneLabelBadgeOverlay(density = carContext.resources.displayMetrics.density)
    }
    private val overlayRenderer = CarMapOverlayRenderer()
    private var vehicleMarker: Marker? = null
    private data class VehicleAvatarRenderKey(
        val headlightsOn: Boolean,
        val model: VehicleAvatarModel,
        val paintColor: VehiclePaintColor,
        val stripeStyle: VehicleStripeStyle,
        val isDeadReckoning: Boolean
    )
    private var lastVehicleAvatarKey: VehicleAvatarRenderKey? = null
    private var deadReckoningState: DeadReckoningState = RadarAppState.deadReckoningState.value
    private var activePersistentSabreBanner: ThreatBanner? = RadarAppState.activePersistentSabreBanner.value
    private var carSpeedListenerRegistered: Boolean = false
    private val carHardwareSpeedListener = OnCarDataAvailableListener<Speed> { speed ->
        val rawMps = speed.rawSpeedMetersPerSecond.value?.toDouble()
            ?: speed.displaySpeedMetersPerSecond.value?.toDouble()
        if (rawMps != null && rawMps.isFinite() && rawMps >= 0.0) {
            RadarAppState.updateCarHardwareSpeedMps(rawMps)
        }
    }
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
    private var vectorLabelOverlay: TomTomVectorLabelOverlay? = null

    private var hudContainer: LinearLayout? = null
    private var hudGaugeView: HudSpeedRadarGaugeView? = null
    private var hudSabreText: TextView? = null
    private var hudVoiceText: TextView? = null
    private var riskCircleBadgeView: RiskCircleBadgeView? = null
    private var trafficStatusBoxView: TrafficStatusBoxView? = null
    private var topRightContainer: LinearLayout? = null
    private var topMergedRowView: LinearLayout? = null
    private var topAlertSubStack: LinearLayout? = null
    private var rightActionRailView: AutoRightActionRailView? = null
    private var turnManeuverView: TurnManeuverHudView? = null
    private var drivingSessionPanelView: DrivingSessionPanelView? = null
    private var hotspotCountdownAlertView: HotspotCountdownAlertView? = null
    private var topRightAlertView: TopRightAlertHudView? = null
    private var tripSummaryOverlay: TripSummaryOverlayView? = null
    private val arrivalDebriefController = ArrivalDebriefMapController()
    private var lastFramedArrivalKey: String? = null
    private var lastStartedCountdownSummaryId: String? = null
    private val arrivalSummaryLayoutListener =
        View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            val newH = bottom - top
            val oldH = oldBottom - oldTop
            if (completedTripSummary != null && newH > 0 && newH != oldH) {
                frameArrivalFullRouteCamera(animate = false)
            }
        }
    private var routeOverviewOverlay: AutoRouteOverviewOverlayView? = null
    private val routeOverviewAutoStartController = RouteOverviewAutoStartController()
    private var routeOverviewAutoStartJob: kotlinx.coroutines.Job? = null
    private var routeOverviewPendingDestination: RouteDestination? = RadarAppState.routeOverviewPendingDestination.value
    private var routeAlternatives: List<OpenRoutePlan> = RadarAppState.routeAlternatives.value
    private var selectedRouteIndex: Int = RadarAppState.selectedRouteIndex.value
    private val routeOverviewMapOverlays = mutableListOf<Overlay>()
    private val routeOverviewDeltaTagAnchors = mutableListOf<Pair<Int, GeoPoint>>()
    private var lastFramedOverviewSignature: Int? = null
    private val isRouteOverviewMode: Boolean
        get() = routeOverviewPendingDestination != null && completedTripSummary == null
    private var bottomLeftContainer: LinearLayout? = null
    private var fasterRoutePromptView: AutoFasterRoutePromptView? = null
    private var quickReportButton: AutoQuickReportButtonView? = null
    private var incidentReportOverlay: AutoIncidentReportOverlayView? = null
    private var reportOverlayAutoDismissJob: kotlinx.coroutines.Job? = null
    private var lastVisibleArea: Rect = Rect()
    private var lastStableArea: Rect = Rect()
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var lastCameraSafeOffsetY: Int = Int.MIN_VALUE
    private val hudSafeZoneLayoutListener =
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncHudSafeZones()
        }

    private var navStepPreview: NavStepPreview? = RadarAppState.navStepPreview.value
    private var activeFasterRouteOffer: FasterRouteOffer? = RadarAppState.fasterRouteOffer.value
    private var activeHotspotAlert: UpcomingHotspotAlert? = RadarAppState.activeHotspotAlert.value
    private var activeThreatUiState: ActiveThreatUiState = RadarAppState.activeThreatUiState.value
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
        registerCarHardwareSpeedListener()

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
                unregisterCarHardwareSpeedListener()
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
                    updateHudOverlay()
                }
        }
        screenScope.launch {
            combine(
                alertDbRepository.rollingSabreHistoryFlow,
                alertDbRepository.autoMuteZonesFlow
            ) { history, zones ->
                val unmuted = AutoMuteIntelligenceEngine.filterUnmutedSabreHistory(history, zones)
                Triple(unmuted, HeatmapClusterEngine.buildSabreZones(unmuted).take(15), zones.filter { it.enabled })
            }
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .collect { (unmuted, zones, activeLockouts) ->
                    sabreHistoricalAlerts = unmuted
                    sabreHeatZones = zones
                    enabledAutoMuteZones = activeLockouts
                    renderMapOverlays()
                    updateHudOverlay()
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
                    if ((activeThreatUiState.primaryThreat != null || activeTopRightBanner != null) &&
                        topRightAlertView?.visibility == View.VISIBLE
                    ) {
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
        RadarAppState.activeThreatUiStateLiveData.observe(this) { state ->
            activeThreatUiState = state
            enforcementRisk = state.enforcementRisk
            updateTopRightAlertOverlay()
            updateTopCornerBadges()
            updateHudOverlay()
        }
        RadarAppState.activeHotspotAlertLiveData.observe(this) { alert ->
            activeHotspotAlert = alert
            updateTopRightAlertOverlay()
            updateHudOverlay()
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
        RadarAppState.deadReckoningStateLiveData.observe(this) { dr ->
            deadReckoningState = dr
            refreshVehicleMarkerHeadlights()
        }
        RadarAppState.clusterHandedOffToExternalNavLiveData.observe(this) { handedOff ->
            if (handedOff) {
                clusterNavController.releaseForExternalNavigation()
            } else {
                syncClusterNavigation(forceUpdate = true)
            }
        }
        RadarAppState.activePersistentSabreBannerLiveData.observe(this) { sabreBanner ->
            activePersistentSabreBanner = sabreBanner
            if (activeThreatUiState.primaryThreat == null && activeRadar == null) {
                if (sabreBanner != null) {
                    showTopRightAlertBanner(sabreBanner)
                } else if (activeTopRightBanner?.isSabreAlert == true) {
                    clearTopRightAlertBanner()
                }
            }
        }
        RadarAppState.activeThreatEvent.observe(this) { threat ->
            if (activeThreatUiState.primaryThreat == null) {
                threat?.let { showTopRightAlertBanner(it) }
            } else {
                updateTopRightAlertOverlay()
            }
        }
        RadarAppState.filteredSabreAlertsLiveData.observe(this) { alerts ->
            aheadAlerts = alerts
            renderSabreMarkers()
            updateHudOverlay()
        }
        RadarAppState.activeRadarAlertLiveData.observe(this) { alert ->
            activeRadar = alert
            if (alert == null && activeTopRightBanner?.isRadar == true) {
                val queuedSabre = activePersistentSabreBanner
                if (queuedSabre != null) {
                    showTopRightAlertBanner(queuedSabre)
                } else {
                    clearTopRightAlertBanner()
                }
            }
            updateTopRightAlertOverlay()
            updateHudOverlay()
            updateDrivingSessionOverlay()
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
            val wasArrivalActive = completedTripSummary != null
            completedTripSummary = summary
            if (summary != null) {
                clusterNavController.endTrip()
                stopRouteOverviewAutoStartLoop()
                isMapPanned = false
                updateTripSummaryOverlay()
                updateRouteOverviewOverlay()
                refreshArrivalDebriefMapLayers()
                osmMapView?.post { frameArrivalFullRouteCamera(animate = !wasArrivalActive) }
            } else {
                tripSummaryOverlay?.cancelAutoDismiss()
                arrivalDebriefController.cancelCameraAnimation()
                arrivalDebriefController.clearArrivalOverlays(osmMapView)
                lastFramedArrivalKey = null
                lastStartedCountdownSummaryId = null
                updateTripSummaryOverlay()
                updateRouteOverviewOverlay()
                if (wasArrivalActive) {
                    refreshArrivalDebriefMapLayers()
                    handleRecenter()
                }
            }
            invalidateTemplateIfChanged()
        }
        RadarAppState.routeOverviewPendingDestinationLiveData.observe(this) { pendingDest ->
            val wasOverview = routeOverviewPendingDestination != null
            routeOverviewPendingDestination = pendingDest
            if (pendingDest != null) {
                lastFramedOverviewSignature = null
                isMapPanned = false
                startRouteOverviewAutoStartLoop()
                clusterNavController.endTrip()
            } else {
                stopRouteOverviewAutoStartLoop()
                clearRouteOverviewMapOverlays()
                if (wasOverview) {
                    handleRecenter()
                }
            }
            updateRouteOverviewOverlay()
            renderRouteCorridor()
            renderSabreMarkers()
            syncClusterNavigation(forceUpdate = true)
            invalidateTemplateIfChanged()
        }
        RadarAppState.routeAlternativesLiveData.observe(this) { alternatives ->
            routeAlternatives = alternatives
            if (isRouteOverviewMode) {
                updateRouteOverviewOverlay()
                renderRouteCorridor()
                renderSabreMarkers()
            }
        }
        RadarAppState.selectedRouteIndexLiveData.observe(this) { idx ->
            selectedRouteIndex = idx
            if (isRouteOverviewMode) {
                updateRouteOverviewOverlay()
                renderRouteCorridor()
            }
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
        return "${summary?.id}|${routeOverviewPendingDestination?.placeId}|${activeDest?.placeId}|$voiceKey|$isInPanMode"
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
                ).apply {
                    marginEnd = computeTopHudActionStripClearancePx(density)
                }
            }
            topMergedRowView = topMergedRow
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
            //   Left of rail: Single unified Priority Alert Card (maxHeight = 84dp, "+N MORE" badge)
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
            // Legacy stacked hotspotCountdownAlertView is retired into the single unified
            // TopRightAlertHudView Priority Alert Card so alerts never stack vertically.
            hotspotCountdownAlertView = null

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
                addOnLayoutChangeListener(arrivalSummaryLayoutListener)
            }
            tripSummaryOverlay = summaryOverlay
            root.addView(summaryOverlay, buildTripSummaryLayoutParams())

            val overviewOverlay = AutoRouteOverviewOverlayView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.GONE
            }
            routeOverviewOverlay = overviewOverlay
            root.addView(overviewOverlay, buildRouteOverviewOverlayLayoutParams())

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

            val uniformRowHeightPx = (48f * density).roundToInt()
            val rowGapPx = (8f * density).roundToInt()
            val bottomControlsRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    uniformRowHeightPx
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
                    uniformRowHeightPx
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginEnd = rowGapPx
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
                    uniformRowHeightPx,
                    uniformRowHeightPx
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginEnd = rowGapPx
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
                    uniformRowHeightPx
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                }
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

            mapView.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            overlay.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            topBarStack.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            bottomLeftStack.addOnLayoutChangeListener(hudSafeZoneLayoutListener)

            setContentView(
                root,
                ViewGroup.LayoutParams(surfaceContainer.width, surfaceContainer.height)
            )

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
            window?.setLayout(surfaceContainer.width, surfaceContainer.height)
            updateHudOverlay()
            updateTopCornerBadges()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateHotspotCountdownOverlay()
            updateTopRightAlertOverlay()
            updateRightActionRail()
            updateFasterRoutePromptOverlay()
            updateTripSummaryOverlay()
            updateRouteOverviewOverlay()
            root.post {
                syncHudSafeZones()
                if (completedTripSummary != null) {
                    frameArrivalFullRouteCamera(animate = true)
                }
            }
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
        routeOverviewOverlay?.layoutParams = buildRouteOverviewOverlayLayoutParams()
        routeOverviewOverlay?.requestLayout()
        bottomLeftContainer?.layoutParams = buildBottomLeftStackLayoutParams()
        bottomLeftContainer?.requestLayout()
        incidentReportOverlay?.layoutParams = buildIncidentReportOverlayLayoutParams()
        incidentReportOverlay?.requestLayout()
        osmMapView?.post { syncHudSafeZones() }
    }

    /**
     * Reads live rendered bounding boxes of the floating HUD cards (bottom-left action bar,
     * bottom-right speed/radar cluster, locked top bar, right action rail, and active alerts),
     * pushes padded exclusion rects into [zoneBadgeOverlay] so map pills never draw underneath
     * HUD chrome, and applies dynamic camera safe-zone margins on [osmMapView].
     */
    private fun syncHudSafeZones() {
        val map = osmMapView ?: return
        val mapW = map.width
        val mapH = map.height
        if (mapW <= 0 || mapH <= 0) return

        val mapLoc = IntArray(2)
        map.getLocationInWindow(mapLoc)
        val viewLoc = IntArray(2)
        fun boundsInMap(view: View?): RectF? {
            if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
                return null
            }
            view.getLocationInWindow(viewLoc)
            val left = (viewLoc[0] - mapLoc[0]).toFloat()
            val top = (viewLoc[1] - mapLoc[1]).toFloat()
            return RectF(left, top, left + view.width, top + view.height)
        }

        val topBarRect = boundsInMap(topMergedRowView)
        val bottomLeftRect = boundsInMap(bottomLeftContainer)
        val bottomRightRect = boundsInMap(hudContainer)
        val rightRailRect = boundsInMap(rightActionRailView)
        val hotspotRect = boundsInMap(hotspotCountdownAlertView)
        val alertRect = boundsInMap(topRightAlertView)
        val summaryRect = boundsInMap(tripSummaryOverlay)

        val density = carContext.resources.displayMetrics.density
        val rawRects = listOfNotNull(
            topBarRect,
            bottomLeftRect,
            bottomRightRect,
            rightRailRect,
            hotspotRect,
            alertRect,
            summaryRect
        )
        val exclusionRects = computeHudExclusionRects(rawRects, padPx = 6f * density)
        val badgesChanged = zoneBadgeOverlay.updateExclusionRects(exclusionRects)
        vectorLabelOverlay?.updateHudExclusionRects(exclusionRects)

        val topOccupiedPx = topBarRect?.bottom?.roundToInt()?.coerceAtLeast(0) ?: 0
        val bottomOccupiedPx = listOfNotNull(bottomLeftRect, bottomRightRect)
            .maxOfOrNull { (mapH - it.top).roundToInt().coerceAtLeast(0) }
            ?: 0
        val targetOffsetY = if (isRouteOverviewMode || completedTripSummary != null) {
            0
        } else {
            computeCameraSafeZoneOffsetY(
                surfaceHeight = mapH,
                topOccupiedPx = topOccupiedPx,
                bottomOccupiedPx = bottomOccupiedPx
            )
        }
        val offsetChanged = targetOffsetY != lastCameraSafeOffsetY
        if (offsetChanged) {
            lastCameraSafeOffsetY = targetOffsetY
            map.setMapCenterOffset(0, targetOffsetY)
        }
        if (badgesChanged || offsetChanged) {
            map.invalidate()
        }
    }

    override fun onClick(x: Float, y: Float) {
        if (completedTripSummary != null) {
            val summaryCard = tripSummaryOverlay
            if (summaryCard != null && summaryCard.hitTest(x, y)) {
                val dismissed = summaryCard.handleCardTap {
                    handleDismissTripSummary()
                }
                if (!dismissed) {
                    CarToast.makeText(
                        carContext,
                        "Auto-dismiss paused • Tap card again to dismiss",
                        CarToast.LENGTH_SHORT
                    ).show()
                }
            } else if (summaryCard?.pauseAndResetAutoDismiss() == true) {
                CarToast.makeText(
                    carContext,
                    "Auto-dismiss paused • Tap card to dismiss",
                    CarToast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (isRouteOverviewMode) {
            when (val hit = routeOverviewOverlay?.hitTest(x, y)) {
                is RouteOverviewOverlayHit.Go -> {
                    commitRouteOverviewToActiveNavigation(autoStarted = false)
                    return
                }
                is RouteOverviewOverlayHit.Cancel -> {
                    cancelRouteOverviewPreview()
                    return
                }
                is RouteOverviewOverlayHit.SelectRoute -> {
                    selectRouteOverviewAlternative(hit.index)
                    return
                }
                null -> {
                    val tappedAltIdx = hitTestRouteOverviewMapTap(x, y)
                    if (tappedAltIdx != null) {
                        selectRouteOverviewAlternative(tappedAltIdx)
                        return
                    }
                }
            }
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
        if (alertCard != null &&
            alertCard.visibility == View.VISIBLE &&
            (activeThreatUiState.primaryThreat != null || activeTopRightBanner != null)
        ) {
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
        val nowMs = System.currentTimeMillis()
        val primary = activeThreatUiState.primaryThreat
        if (primary != null) {
            val toastLabel = RadarAppState.dismissPrimaryThreatOnTap(primary, nowMs)
            activeThreatUiState = RadarAppState.activeThreatUiState.value
            enforcementRisk = activeThreatUiState.enforcementRisk
            renderSabreMarkers()
            CarToast.makeText(carContext, toastLabel, CarToast.LENGTH_SHORT).show()
            updateTopRightAlertOverlay()
            updateTopCornerBadges()
            updateHudOverlay()
            invalidateTemplateIfChanged()
            return true
        }

        val banner = activeTopRightBanner ?: return false
        if (banner.isSabreAlert) {
            val nextQueued = RadarAppState.dismissSabreAlertOnTap(
                alertId = banner.id,
                nowMs = nowMs
            )
            activePersistentSabreBanner = nextQueued
            if (nextQueued != null) {
                showTopRightAlertBanner(nextQueued)
            } else {
                clearTopRightAlertBanner()
            }
            renderSabreMarkers()
            CarToast.makeText(carContext, "Alert muted & dismissed", CarToast.LENGTH_SHORT).show()
            updateHudOverlay()
            invalidateTemplateIfChanged()
            return true
        }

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
        if (completedTripSummary != null) {
            lastFramedArrivalKey = null
            frameArrivalFullRouteCamera(animate = true)
            return
        }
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
        if (isRouteOverviewMode || completedTripSummary != null) {
            if (lastAppliedMapOrientationDeg != 0f) {
                lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
            }
            val loc = RadarAppState.currentLocation.value
            val heading = smoothedHeadingDeg ?: loc?.takeIf { it.hasBearing() }?.bearing ?: 0f
            vehicleMarker?.rotation = -heading
            map.invalidate()
            return
        }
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

    private fun buildVehicleAvatarRenderKey(location: Location? = RadarAppState.currentLocation.value): VehicleAvatarRenderKey {
        val currentSettings = RadarAppState.settings.value
        return VehicleAvatarRenderKey(
            headlightsOn = resolveVehicleHeadlightsOn(location),
            model = currentSettings.vehicleAvatarModel,
            paintColor = currentSettings.vehiclePaintColor,
            stripeStyle = currentSettings.effectiveVehicleStripeStyle,
            isDeadReckoning = deadReckoningState.isActive
        )
    }

    private fun refreshVehicleMarkerHeadlights(
        location: Location? = RadarAppState.currentLocation.value,
        invalidateMap: Boolean = true
    ) {
        val marker = vehicleMarker ?: return
        val desiredKey = buildVehicleAvatarRenderKey(location)
        if (lastVehicleAvatarKey != desiredKey) {
            lastVehicleAvatarKey = desiredKey
            marker.icon = MachEVehicleDrawable.create(
                context = carContext,
                sizeDp = MachEVehicleDrawable.DEFAULT_SIZE_DP,
                headlightsOn = desiredKey.headlightsOn,
                model = desiredKey.model,
                paintColor = desiredKey.paintColor,
                stripeStyle = desiredKey.stripeStyle,
                isDeadReckoning = desiredKey.isDeadReckoning
            )
            if (invalidateMap) {
                osmMapView?.invalidate()
            }
        }
    }

    private fun registerCarHardwareSpeedListener() {
        if (carSpeedListenerRegistered) return
        runCatching {
            val hardwareManager = carContext.getCarService(CarHardwareManager::class.java)
            val mainExecutor = ContextCompat.getMainExecutor(carContext)
            hardwareManager.carInfo.addSpeedListener(
                mainExecutor,
                carHardwareSpeedListener
            )
            if (carContext.carAppApiLevel >= 3) {
                runCatching {
                    hardwareManager.carInfo.fetchModel(mainExecutor) { model ->
                        val make = model.manufacturer.value
                        val modelName = model.name.value
                        val year = model.year.value
                        RadarAppState.updateCarHardwareModelInfo(
                            make = make,
                            model = modelName,
                            year = year
                        )
                    }
                }
            }
            carSpeedListenerRegistered = true
        }
    }

    private fun unregisterCarHardwareSpeedListener() {
        if (!carSpeedListenerRegistered) return
        carSpeedListenerRegistered = false
        runCatching {
            val hardwareManager = carContext.getCarService(CarHardwareManager::class.java)
            hardwareManager.carInfo.removeSpeedListener(carHardwareSpeedListener)
        }
        RadarAppState.updateCarHardwareSpeedMps(null)
        RadarAppState.updateCarHardwareModelInfo(make = null, model = null, year = null)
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
        val currentSettings = RadarAppState.settings.value
        clusterNavController.syncState(
            mode = currentSettings.clusterTbtMode,
            destination = if (isRouteOverviewMode) null else RadarAppState.activeDestination.value,
            step = if (isRouteOverviewMode) null else navStepPreview,
            currentRoadName = currentRoadName,
            currentSpeedMps = speedMps,
            drivingEnvironmentMode = drivingEnvironmentMode,
            isTripCompleted = completedTripSummary != null || RadarAppState.tripCompleted.value,
            isHandedOffToExternalNav = RadarAppState.clusterHandedOffToExternalNav.value,
            highwayAdvanceMiles = currentSettings.tbtHighwayAdvanceMiles,
            surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet,
            forceUpdate = forceUpdate,
            telemetryMode = currentSettings.clusterTelemetryMode,
            activeVehicleProfile = RadarAppState.activeVehicleProfile.value,
            connectedVehicleIdentity = RadarAppState.connectedVehicleIdentity.value
        )
    }

    private fun handleClusterStopNavigation() {
        if (RadarAppState.clusterHandedOffToExternalNav.value) {
            return
        }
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
            val initialKey = buildVehicleAvatarRenderKey(location)
            lastVehicleAvatarKey = initialKey
            icon = MachEVehicleDrawable.create(
                context = carContext,
                sizeDp = MachEVehicleDrawable.DEFAULT_SIZE_DP,
                headlightsOn = initialKey.headlightsOn,
                model = initialKey.model,
                paintColor = initialKey.paintColor,
                stripeStyle = initialKey.stripeStyle,
                isDeadReckoning = initialKey.isDeadReckoning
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

        val headingUp = RadarAppState.settings.value.mapHeadingUp &&
            !isRouteOverviewMode &&
            completedTripSummary == null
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
            if (completedTripSummary == null && lastAppliedMapOrientationDeg != 0f) {
                lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
            }
            val displayBearing = smoothedHeadingDeg ?: if (speedMps >= HeadingSmoother.STOP_UNLOCK_MPS) (derivedBearing ?: 0f) else 0f
            marker.rotation = -displayBearing
        }

        bringVehicleMarkerToFront(map, marker)
        if (!isMapPanned && !isInPanMode && !isRouteOverviewMode && completedTripSummary == null) {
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
        val locPt = LatLngPoint(location.latitude, location.longitude)
        val activeHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: derivedBearing?.toDouble()
            ?: location.takeIf { it.hasBearing() }?.bearing?.toDouble()
        vectorLabelOverlay?.updateVehicleAvatarExclusion(
            location = locPt,
            radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
        )
        vectorLabelOverlay?.updateFallbackRouteLabels(
            currentRoadName = RadarAppState.currentRoadName.value,
            anchorPoint = locPt,
            headingDeg = activeHeadingDeg
        )
        zoneBadgeOverlay.updateVehicleContext(
            location = locPt,
            headingDeg = activeHeadingDeg,
            routePoints = routePoints,
            avatarExclusionRadiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
        )
        renderSabreMarkers(forceRefresh = true)
        renderIncidentMarkers(forceRefresh = true)
        updateTopCornerBadges()
        updateHudOverlay()
        syncClusterNavigation(speedMpsOverride = speedMps.toDouble())
        map.invalidate()
    }

    private fun bringVehicleMarkerToFront(map: MapView, marker: Marker? = vehicleMarker) {
        val overlays = map.overlays
        // 1. Keep upright satellite vector labels strictly at index 0 beneath routes & geofence rings
        vectorLabelOverlay?.let { labelLayer ->
            if (overlays.contains(labelLayer) && overlays.firstOrNull() !== labelLayer) {
                overlays.remove(labelLayer)
                overlays.add(0, labelLayer)
            }
        }
        // 2. Keep zone center pill badges above heatmaps/geofences/routes and below vehicle avatar
        if (zoneBadgeOverlay.currentBadges().isNotEmpty()) {
            overlays.remove(zoneBadgeOverlay)
            overlays.add(zoneBadgeOverlay)
        }
        // 3. Keep 150% Mach-E vehicle avatar strictly on top
        if (marker != null && overlays.lastOrNull() !== marker) {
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
        if (completedTripSummary != null || isRouteOverviewMode) {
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
        if (completedTripSummary != null || isRouteOverviewMode) {
            riskBadge?.visibility = View.GONE
            trafficBox?.visibility = View.GONE
            return
        }
        val isNight = resolveOverlayIsNight()
        val showRisk = RadarAppState.settings.value.riskScoreEnabled
        if (riskBadge != null) {
            // Keep the Risk Score circle always visible on the bottom control bar so one-tap Mute
            // remains accessible at all times while driving, synced directly from ActiveThreatUiState.
            val syncedRiskScore = activeThreatUiState.enforcementRisk.score
            riskBadge.updateRisk(
                score = if (showRisk) syncedRiskScore else 0,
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
        // Hotspots are now consolidated inside the single unified TopRightAlertHudView
        // Priority Alert Card so they never stack above POLICE or ROAD HAZARD banners.
        updateTopRightAlertOverlay()
    }

    private fun updateFasterRoutePromptOverlay() {
        val prompt = fasterRoutePromptView ?: return
        val offer = activeFasterRouteOffer
        if (completedTripSummary != null ||
            isRouteOverviewMode ||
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
        if (completedTripSummary != null ||
            isRouteOverviewMode ||
            activeDest == null ||
            !TurnManeuverHudView.shouldShowForActiveRoute(step)
        ) {
            card.visibility = View.GONE
            return
        }
        val currentSettings = RadarAppState.settings.value
        card.updateManeuver(
            step = step!!,
            isNight = resolveOverlayIsNight(),
            bearingDeg = smoothedHeadingDeg?.toDouble(),
            currentRoadName = currentRoadName,
            highwayAdvanceMiles = currentSettings.tbtHighwayAdvanceMiles,
            surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet
        )
        card.visibility = View.VISIBLE
    }

    private fun updateDrivingSessionOverlay() {
        val panel = drivingSessionPanelView ?: return
        val currentSettings = RadarAppState.settings.value
        val enabled = currentSettings.showDrivingSessionPanel
        if (completedTripSummary != null || isRouteOverviewMode || !enabled) {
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
            gpsLossMuteState = gpsLossMuteState,
            activeRadarBand = activeRadar?.band
        )
        panel.visibility = View.VISIBLE
        updateRightActionRail()
    }

    private fun updateTopRightAlertOverlay() {
        val card = topRightAlertView ?: return
        if (completedTripSummary != null || isRouteOverviewMode) {
            card.visibility = View.GONE
            return
        }
        val primary = activeThreatUiState.primaryThreat
        if (primary != null) {
            val mutedSec = maxOf(
                RadarAppState.remainingAlertMuteSeconds(primary.id),
                if (primary.isRadar) {
                    maxOf(
                        RadarAppState.remainingInstantMuteSeconds(),
                        RadarAppState.remainingManualMuteSeconds()
                    )
                } else {
                    0
                }
            )
            val syncedState = if (mutedSec != primary.mutedRemainingSeconds) {
                activeThreatUiState.copy(
                    primaryThreat = primary.copy(
                        mutedRemainingSeconds = mutedSec,
                        isSilent = primary.isSilent || mutedSec > 0
                    )
                )
            } else {
                activeThreatUiState
            }
            card.updateThreat(
                state = syncedState,
                isNight = resolveOverlayIsNight()
            )
            card.visibility = View.VISIBLE
            return
        }

        val banner = activeTopRightBanner
        if (banner == null) {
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
        // Persistent WzSabre banners (both silent hazards and police/speed traps) stay visible
        // with live feet countdown until tapped to mute/dismiss or passed by the vehicle.
        if (threat.isSabreAlert) {
            alertAutoHideJob = null
            return
        }
        alertAutoHideJob = screenScope.launch {
            delay(8_000L)
            if (activeTopRightBanner?.id == threat.id) {
                if (!threat.isRadar || activeRadar == null) {
                    val queuedSabre = activePersistentSabreBanner
                    if (queuedSabre != null) {
                        showTopRightAlertBanner(queuedSabre)
                    } else {
                        clearTopRightAlertBanner()
                    }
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
        val actionStripClearancePx = computeTopHudActionStripClearancePx(density) // 68dp
        val leftInset = maxOf(lastVisibleArea.left, lastStableArea.left)
        val rightInset = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            surfaceWidth - lastStableArea.right
        } else {
            0
        }
        val leftMargin = maxOf(pad, leftInset + pad, actionStripClearancePx)
        val rightMargin = maxOf(pad, rightInset + pad, actionStripClearancePx)
        val bottomMargin = computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = lastStableArea.bottom,
            visibleAreaBottom = lastVisibleArea.bottom,
            density = density
        )
        val availableWidth = if (surfaceWidth > 0) {
            (surfaceWidth - leftMargin - rightMargin).coerceAtLeast((360 * density).toInt())
        } else {
            (660 * density).toInt()
        }
        // Expand Trip Summary footprint to match the generous Direction/Maneuver box width
        // while keeping bottom-centered above the 68dp ActionStrip / system dock safe zone.
        val maneuverMatchedWidth = topMergedRowView?.width?.takeIf { it > 0 }
            ?.let { (it * 0.72f).roundToInt() }
            ?: (680 * density).toInt()
        val desiredWidth = maxOf((620 * density).toInt(), maneuverMatchedWidth)
            .coerceAtMost((760 * density).toInt())
        val targetWidth = minOf(availableWidth, desiredWidth)
        return FrameLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setMargins(leftMargin, pad, rightMargin, bottomMargin)
        }
    }

    private fun updateTripSummaryOverlay() {
        val summary = completedTripSummary
        val overlay = tripSummaryOverlay
        if (summary != null) {
            val isNight = resolveOverlayIsNight()
            overlay?.layoutParams = buildTripSummaryLayoutParams()
            overlay?.updateSummary(summary, isNight = isNight)
            overlay?.visibility = View.VISIBLE
            if (overlay != null && lastStartedCountdownSummaryId != summary.id) {
                lastStartedCountdownSummaryId = summary.id
                val debriefDurationSec = RadarAppState.settings.value.arrivalDebriefDurationSec.coerceIn(1, 60)
                overlay.startAutoDismissCountdown(durationMs = debriefDurationSec * 1_000L) {
                    handleDismissTripSummary()
                }
            }
            routeOverviewOverlay?.visibility = View.GONE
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
            overlay?.cancelAutoDismiss()
            overlay?.visibility = View.GONE
            lastStartedCountdownSummaryId = null
            if (!isRouteOverviewMode) {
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
        osmMapView?.post { syncHudSafeZones() }
    }

    /**
     * Smoothly animates the map camera (~800ms ease-out) to North-up (`bearing = 0`, `tilt = 0`)
     * fitting the entire driven route polyline, Start/Arrived pins, trip encounters, and Mach-E
     * avatar above the expanded End-of-Trip Summary card using exact asymmetric padding:
     * `paddingBottom = renderedSummaryCardHeight + 24dp + bottomDockClearance`, `top/left/right = 48dp`
     * (preserving 68dp ActionStrip clearance on the right).
     */
    private fun frameArrivalFullRouteCamera(animate: Boolean) {
        val summary = completedTripSummary ?: return
        val map = osmMapView ?: return
        if (map.width <= 0 || map.height <= 0) return

        val density = carContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val sidePadPx = (ArrivalDebriefMapController.TOP_SIDE_CAMERA_PADDING_DP * density).roundToInt()
        val rightPadPx = maxOf(sidePadPx, computeTopHudActionStripClearancePx(density))
        val bottomDockClearancePx = computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = lastStableArea.bottom,
            visibleAreaBottom = lastVisibleArea.bottom,
            density = density
        )
        val cardHeightPx = tripSummaryOverlay?.height?.takeIf { it > 0 }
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
            lastFixGeoPoint?.let { add(LatLngPoint(it.latitude, it.longitude)) }
        }
        if (framePoints.isEmpty()) return

        val frameKey = "${summary.id}|${summary.completedRoutePoints.size}|${summary.encounterPins.size}|${map.width}x${map.height}|$padBottomPx"
        if (lastFramedArrivalKey == frameKey) return
        lastFramedArrivalKey = frameKey

        val tileScale = map.tilesScaleFactor.toDouble().takeIf { it.isFinite() && it > 0.0 }
            ?: density.toDouble()
        val target = ArrivalDebriefMapController.computeAsymmetricRouteCameraTarget(
            points = framePoints,
            viewportWidthPx = map.width,
            viewportHeightPx = map.height,
            padLeftPx = sidePadPx,
            padTopPx = sidePadPx,
            padRightPx = rightPadPx,
            padBottomPx = padBottomPx,
            tileScaleFactor = tileScale
        ) ?: return

        if (lastCameraSafeOffsetY != 0) {
            lastCameraSafeOffsetY = 0
            map.setMapCenterOffset(0, 0)
        }
        arrivalDebriefController.animateNorthUpFullRouteCamera(
            map = map,
            target = target,
            animate = animate,
            durationMs = ArrivalDebriefMapController.CAMERA_ANIMATION_DURATION_MS,
            onOrientationApplied = { appliedDeg ->
                lastAppliedMapOrientationDeg = appliedDeg
            }
        )
    }

    private fun refreshArrivalDebriefMapLayers() {
        renderMapOverlays()
        renderRouteCorridor()
        renderBreadcrumbs7Day()
        renderTrafficCameras()
        renderAircraftMarkers()
        renderSabreMarkers(forceRefresh = true)
        renderIncidentMarkers(forceRefresh = true)
        renderPoiMarkers()
    }

    private fun handleDismissTripSummary() {
        tripSummaryOverlay?.cancelAutoDismiss()
        arrivalDebriefController.cancelCameraAnimation()
        arrivalDebriefController.clearArrivalOverlays(osmMapView)
        lastFramedArrivalKey = null
        lastStartedCountdownSummaryId = null
        clusterNavController.endTrip()
        RadarAppState.dismissCompletedTripSummary()
        completedTripSummary = null
        updateTripSummaryOverlay()
        updateRouteOverviewOverlay()
        refreshArrivalDebriefMapLayers()
        handleRecenter()
        invalidateTemplateIfChanged()
        CarToast.makeText(carContext, "Trip ended • Summary dismissed", CarToast.LENGTH_SHORT).show()
    }

    private fun buildRouteOverviewOverlayLayoutParams(): FrameLayout.LayoutParams {
        val density = carContext.resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val leftMargin = maxOf(pad, lastStableArea.left + pad)
        val rightMargin = if (surfaceWidth > 0 && lastStableArea.right in 1 until surfaceWidth) {
            (surfaceWidth - lastStableArea.right) + pad
        } else {
            pad
        }
        val bottomMargin = computeBottomSafeMarginPx(
            surfaceHeight = surfaceHeight,
            stableAreaBottom = lastStableArea.bottom,
            visibleAreaBottom = lastVisibleArea.bottom,
            density = density
        )
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setMargins(leftMargin, pad, rightMargin, bottomMargin)
        }
    }

    private fun updateRouteOverviewOverlay() {
        val overlay = routeOverviewOverlay ?: return
        val dest = routeOverviewPendingDestination
        if (completedTripSummary != null || dest == null) {
            overlay.visibility = View.GONE
            if (completedTripSummary == null) {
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
            osmMapView?.post { syncHudSafeZones() }
            return
        }
        val isNight = resolveOverlayIsNight()
        overlay.updateState(
            destination = dest,
            alternatives = routeAlternatives,
            selectedIndex = selectedRouteIndex,
            autoStartSnapshot = routeOverviewAutoStartController.currentSnapshot(),
            isNight = isNight
        )
        overlay.visibility = View.VISIBLE
        hudContainer?.visibility = View.GONE
        quickReportButton?.visibility = View.GONE
        riskCircleBadgeView?.visibility = View.GONE
        trafficStatusBoxView?.visibility = View.GONE
        turnManeuverView?.visibility = View.GONE
        drivingSessionPanelView?.visibility = View.GONE
        hotspotCountdownAlertView?.visibility = View.GONE
        topRightAlertView?.visibility = View.GONE
        rightActionRailView?.visibility = View.GONE
        fasterRoutePromptView?.visibility = View.GONE
        dismissIncidentReportOverlay()
        osmMapView?.post { syncHudSafeZones() }
    }

    private fun startRouteOverviewAutoStartLoop() {
        routeOverviewAutoStartController.enterOverview()
        routeOverviewAutoStartJob?.cancel()
        routeOverviewAutoStartJob = screenScope.launch {
            while (isActive && isRouteOverviewMode) {
                val hwMps = RadarAppState.carHardwareSpeedMps.value
                val effectiveMph = if (hwMps != null && hwMps.isFinite() && hwMps >= 0.0) {
                    hwMps * 2.23693629
                } else {
                    speedMph
                }
                val snap = routeOverviewAutoStartController.onTick(
                    speedMph = effectiveMph,
                    nowMs = System.currentTimeMillis()
                )
                if (snap.shouldAutoStartNow) {
                    commitRouteOverviewToActiveNavigation(autoStarted = true)
                    break
                }
                routeOverviewPendingDestination?.let { dest ->
                    routeOverviewOverlay?.updateState(
                        destination = dest,
                        alternatives = routeAlternatives,
                        selectedIndex = selectedRouteIndex,
                        autoStartSnapshot = snap,
                        isNight = resolveOverlayIsNight()
                    )
                }
                delay(1_000L)
            }
        }
    }

    private fun stopRouteOverviewAutoStartLoop() {
        routeOverviewAutoStartJob?.cancel()
        routeOverviewAutoStartJob = null
        routeOverviewAutoStartController.exitOverview()
    }

    private fun selectRouteOverviewAlternative(index: Int) {
        if (routeAlternatives.isEmpty()) return
        val clamped = index.coerceIn(0, routeAlternatives.lastIndex)
        selectedRouteIndex = clamped
        routeOverviewAutoStartController.onUserInteractedWithAlternatives()
        RadarAppState.requestSelectRouteAlternative(clamped)
        updateRouteOverviewOverlay()
        renderRouteCorridor()
        renderSabreMarkers()
        CarToast.makeText(carContext, "Selected Route ${clamped + 1}", CarToast.LENGTH_SHORT).show()
    }

    private fun commitRouteOverviewToActiveNavigation(autoStarted: Boolean) {
        stopRouteOverviewAutoStartLoop()
        clearRouteOverviewMapOverlays()
        RadarAppState.commitRouteOverviewToActiveNavigation()
        val msg = if (autoStarted) {
            "Auto-started navigation on selected route"
        } else {
            "Navigation started"
        }
        CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
        updateRouteOverviewOverlay()
        renderRouteCorridor()
        handleRecenter()
        syncClusterNavigation(forceUpdate = true)
        invalidateTemplateIfChanged()
    }

    private fun cancelRouteOverviewPreview() {
        stopRouteOverviewAutoStartLoop()
        clearRouteOverviewMapOverlays()
        RadarAppState.cancelRouteOverviewPreview()
        CarToast.makeText(carContext, "Route preview canceled", CarToast.LENGTH_SHORT).show()
        updateRouteOverviewOverlay()
        renderRouteCorridor()
        handleRecenter()
        invalidateTemplateIfChanged()
    }

    private fun hitTestRouteOverviewMapTap(screenX: Float, screenY: Float): Int? {
        val map = osmMapView ?: return null
        val projection = map.projection ?: return null
        val density = carContext.resources.displayMetrics.density
        val tagRadiusPx = 44f * density
        val pt = android.graphics.Point()

        // 1) Check floating "+/- X min" delta callout tag markers first
        var bestIdx: Int? = null
        var bestDistSq = tagRadiusPx * tagRadiusPx
        for ((altIdx, geo) in routeOverviewDeltaTagAnchors) {
            projection.toPixels(geo, pt)
            val dx = screenX - pt.x
            val dy = screenY - pt.y
            val distSq = dx * dx + dy * dy
            if (distSq <= bestDistSq) {
                bestDistSq = distSq
                bestIdx = altIdx
            }
        }
        if (bestIdx != null) return bestIdx

        // 2) Fallback: check proximity to non-selected alternative route polylines
        val lineRadiusPx = 30f * density
        var bestLineDistSq = lineRadiusPx * lineRadiusPx
        val clampedSelected = selectedRouteIndex.coerceIn(0, (routeAlternatives.size - 1).coerceAtLeast(0))
        routeAlternatives.forEachIndexed { idx, plan ->
            if (idx == clampedSelected || plan.points.size < 2) return@forEachIndexed
            val step = (plan.points.size / 40).coerceAtLeast(1)
            var i = 0
            while (i < plan.points.size) {
                val p = plan.points[i]
                projection.toPixels(GeoPoint(p.lat, p.lng), pt)
                val dx = screenX - pt.x
                val dy = screenY - pt.y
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

    private fun clearRouteOverviewMapOverlays() {
        val map = osmMapView
        if (map != null && routeOverviewMapOverlays.isNotEmpty()) {
            map.overlays.removeAll(routeOverviewMapOverlays)
        }
        routeOverviewMapOverlays.clear()
        routeOverviewDeltaTagAnchors.clear()
    }

    private fun renderRouteOverviewMapOverlays(map: MapView) {
        clearRouteOverviewMapOverlays()
        val isDark = resolveOverlayIsNight()
        val density = carContext.resources.displayMetrics.density.coerceAtLeast(1f)
        val clampedSelected = if (routeAlternatives.isNotEmpty()) {
            selectedRouteIndex.coerceIn(0, routeAlternatives.lastIndex)
        } else {
            0
        }
        val activePlan = routeAlternatives.getOrNull(clampedSelected)
        val activePts = activePlan?.points?.takeIf { it.size >= 2 } ?: routePoints

        // 1) Non-selected alternative routes underneath
        if (routeAlternatives.size > 1) {
            val altOutlineArgb = if (isDark) Color.argb(145, 10, 16, 28) else Color.argb(105, 30, 41, 59)
            val altFillArgb = if (isDark) Color.argb(190, 134, 156, 186) else Color.argb(180, 100, 116, 139)
            routeAlternatives.forEachIndexed { idx, altPlan ->
                if (idx == clampedSelected || altPlan.points.size < 2) return@forEachIndexed
                val altGeoPts = altPlan.points.map { GeoPoint(it.lat, it.lng) }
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
                routeOverviewMapOverlays.add(casing)
                routeOverviewMapOverlays.add(stroke)
            }
        }

        // 2) Selected primary route on top (Electric Cyan + traffic sections)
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
            routeOverviewMapOverlays.add(casing)
            routeOverviewMapOverlays.add(primary)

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
                routeOverviewMapOverlays.add(seg)
            }
        }

        // 3) Start & Destination pins
        val originPt = activePts.firstOrNull()
            ?: RadarAppState.currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
        if (originPt != null) {
            val startMarker = Marker(map).apply {
                position = GeoPoint(originPt.lat, originPt.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                icon = RouteOverviewMarkerDrawables.createStartPinDrawable(carContext)
                setInfoWindow(null)
            }
            routeOverviewMapOverlays.add(startMarker)
        }
        val destPt = routeOverviewPendingDestination?.let { LatLngPoint(it.lat, it.lng) }
            ?: activePts.lastOrNull()
        if (destPt != null) {
            val destMarker = Marker(map).apply {
                position = GeoPoint(destPt.lat, destPt.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                icon = RouteOverviewMarkerDrawables.createDestinationPinDrawable(carContext)
                setInfoWindow(null)
            }
            routeOverviewMapOverlays.add(destMarker)
        }

        // 4) Floating "+/- X min" delta callout tags on each diverging alternative route
        if (routeAlternatives.size > 1 && activePlan != null) {
            val placed = mutableListOf<LatLngPoint>()
            routeAlternatives.forEachIndexed { idx, altPlan ->
                if (idx == clampedSelected || altPlan.points.size < 2) return@forEachIndexed
                val anchorPt = RouteOverviewGeometry.findDivergentCalloutPoint(
                    alternativePoints = altPlan.points,
                    activePoints = activePlan.points,
                    existingCalloutPoints = placed
                ) ?: return@forEachIndexed
                placed.add(anchorPt)
                val pill = RouteOverviewGeometry.formatAlternativeDeltaPill(
                    altDurationSeconds = altPlan.totalDurationSeconds,
                    activeDurationSeconds = activePlan.totalDurationSeconds
                )
                val geo = GeoPoint(anchorPt.lat, anchorPt.lng)
                routeOverviewDeltaTagAnchors.add(idx to geo)
                val tagMarker = Marker(map).apply {
                    position = geo
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = RouteOverviewMarkerDrawables.createDeltaCalloutPillDrawable(
                        context = carContext,
                        pill = pill,
                        isDarkMap = isDark
                    )
                    title = pill.text
                    setInfoWindow(null)
                }
                routeOverviewMapOverlays.add(tagMarker)
            }
        }

        routeOverviewMapOverlays.forEach { map.overlays.add(it) }

        // Keep active WzSabre warning triangle & police siren pins clearly above route polylines
        sabreMarkers.forEach { m ->
            map.overlays.remove(m)
            map.overlays.add(m)
        }
        bringVehicleMarkerToFront(map)

        // Frame the zoomed-out bounding box around origin, destination, and all route alternatives
        val frameSig = routeAlternatives.hashCode() * 31 + activePts.size + (routeOverviewPendingDestination?.placeId?.hashCode() ?: 0)
        if (lastFramedOverviewSignature != frameSig) {
            val bounds = RouteOverviewGeometry.computeCombinedBounds(
                routes = routeAlternatives,
                fallbackRoutePoints = activePts,
                origin = originPt,
                destination = routeOverviewPendingDestination
            )
            if (bounds != null) {
                lastFramedOverviewSignature = frameSig
                val padded = bounds.paddedForOverview(
                    topFraction = 0.16,
                    bottomFraction = 0.34,
                    horizontalFraction = 0.14
                )
                val bbox = BoundingBox(padded.north, padded.east, padded.south, padded.west)
                val padPx = (24f * density).toInt()
                lastAppliedMapOrientationDeg = 0f
                map.setMapOrientation(0f)
                runCatching {
                    map.zoomToBoundingBox(bbox, false, padPx)
                }
            }
        }
        map.invalidate()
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (isNight) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59))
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
            vectorLabelOverlay?.let { existing ->
                runCatching { existing.onDetach(map) }
                map.overlays.remove(existing)
            }
            vectorLabelOverlay = null
            if (stack.useUprightVectorLabels) {
                val density = carContext.resources.displayMetrics.density
                val vOverlay = TomTomVectorLabelOverlay(
                    apiKey = stack.vectorLabelApiKey,
                    density = density
                ).apply {
                    val loc = RadarAppState.currentLocation.value
                    updateFallbackRouteLabels(
                        currentRoadName = RadarAppState.currentRoadName.value,
                        anchorPoint = loc?.let { LatLngPoint(it.latitude, it.longitude) }
                    )
                }
                vectorLabelOverlay = vOverlay
                map.overlays.add(0, vOverlay)
            } else {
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
            sabreView.setTextColor(if (isNight) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59))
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
        val primaryThreat = activeThreatUiState.primaryThreat
        val syncedRiskScore = activeThreatUiState.enforcementRisk.score
        val hasRadarLock = activeThreatUiState.hasActiveRadarLock || activeRadar != null
        val inHotspotZone = primaryThreat?.category == ActiveThreatCategory.HOTSPOT ||
            isNearActiveHeatmapZone(
                location = RadarAppState.currentLocation.value,
                activeHotspotAlert = activeHotspotAlert,
                rfClusters = hotspotClusters,
                sabreZones = sabreHeatZones
            )
        val activeRadarBand = activeRadar?.takeIf { !it.isMuted }?.band?.displayName
        val corridorLevel = when {
            primaryThreat != null && (primaryThreat.isRadar || primaryThreat.category == ActiveThreatCategory.POLICE) ->
                CorridorStatusLevel.LIVE_ALERT
            primaryThreat != null && primaryThreat.category == ActiveThreatCategory.HAZARD ->
                if (primaryThreat.isCritical) CorridorStatusLevel.LIVE_ALERT else CorridorStatusLevel.MODERATE_RISK
            primaryThreat != null && primaryThreat.category == ActiveThreatCategory.HOTSPOT ->
                CorridorStatusLevel.HOTSPOT
            else -> resolveCorridorStatusLevel(
                riskScore = syncedRiskScore,
                riskScoreEnabled = currentSettings.riskScoreEnabled,
                isInHotspotZone = inHotspotZone,
                activeRadarBandLabel = activeRadarBand,
                nearestAlertLabel = null,
                nearestAlertDistanceMiles = null
            )
        }
        val nextSabreText = formatGaugeFooterStatus(
            themeShort = themeShort,
            riskScore = syncedRiskScore,
            riskScoreEnabled = currentSettings.riskScoreEnabled,
            isMapPanned = isMapPanned,
            isInPanMode = isInPanMode,
            isAutoZoomPaused = isAutoZoomPaused,
            speedAutoZoomEnabled = currentSettings.speedAutoZoomEnabled,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            isInHotspotZone = inHotspotZone,
            activeRadarBandLabel = activeRadarBand,
            primaryThreat = primaryThreat,
            hasActiveRadarLock = hasRadarLock
        )
        val nextSabreColor = when (corridorLevel) {
            CorridorStatusLevel.HOTSPOT, CorridorStatusLevel.HIGH_RISK, CorridorStatusLevel.LIVE_ALERT ->
                if (isNight) Color.rgb(255, 118, 138) else Color.rgb(185, 28, 28)
            CorridorStatusLevel.MODERATE_RISK ->
                if (isNight) Color.rgb(255, 196, 61) else Color.rgb(180, 83, 9)
            CorridorStatusLevel.CLEAR ->
                if (isNight) Color.rgb(226, 232, 240) else Color.rgb(30, 41, 59)
        }
        val sabreStateKey = "$nextSabreText|$nextSabreColor"
        if (sabreStateKey != lastHudSabreKey) {
            lastHudSabreKey = sabreStateKey
            sabreView.text = nextSabreText
            sabreView.setTextColor(nextSabreColor)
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
            runCatching { vectorLabelOverlay?.onDetach(map) }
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
        vectorLabelOverlay = null
        overlayRenderer.reset()
        vehicleMarker = null
        lastVehicleAvatarKey = null
        lastCameraCenterPoint = null
        lastAppliedMapOrientationDeg = null
        headingSession.reset()
        circleDrawableCache.clear()
        MachEVehicleDrawable.clearCache()
        WzSabreMarkerDrawables.clearCache()
        clusterPolygons.clear()
        sabreZonePolygons.clear()
        lockoutZonePolygons.clear()
        lastRenderedLockoutZoneSig = null
        zoneBadgeOverlay.updateBadges(emptyList())
        zoneBadgeOverlay.updateExclusionRects(emptyList())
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
        lastCameraSafeOffsetY = Int.MIN_VALUE
        osmMapView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        hudContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        topRightContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        bottomLeftContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        osmMapView = null
        hudContainer = null
        hudGaugeView = null
        hudSabreText = null
        hudVoiceText = null
        riskCircleBadgeView = null
        trafficStatusBoxView = null
        topRightContainer = null
        topMergedRowView = null
        topAlertSubStack = null
        rightActionRailView = null
        turnManeuverView = null
        drivingSessionPanelView = null
        hotspotCountdownAlertView?.stopFlashing()
        hotspotCountdownAlertView = null
        topRightAlertView = null
        tripSummaryOverlay?.removeOnLayoutChangeListener(arrivalSummaryLayoutListener)
        tripSummaryOverlay?.cancelAutoDismiss()
        tripSummaryOverlay = null
        arrivalDebriefController.reset(map)
        lastFramedArrivalKey = null
        lastStartedCountdownSummaryId = null
        routeOverviewOverlay = null
        stopRouteOverviewAutoStartLoop()
        clearRouteOverviewMapOverlays()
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
        val showBreadcrumbs = completedTripSummary == null && RadarAppState.settings.value.showBreadcrumbs7Day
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
        val activeCameras = if (completedTripSummary != null) emptyList() else trafficCameras
        if (overlayRenderer.renderTrafficCameras(
                map = map,
                cameras = activeCameras,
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
        val arrivalSummary = completedTripSummary
        if (arrivalSummary != null) {
            clearRouteOverviewMapOverlays()
            overlayRenderer.renderRouteCorridor(map, emptyList(), emptyList())
            val density = carContext.resources.displayMetrics.density.coerceAtLeast(1f)
            arrivalDebriefController.renderArrivalOverlays(
                map = map,
                context = carContext,
                summary = arrivalSummary,
                density = density
            )
            bringVehicleMarkerToFront(map)
            map.invalidate()
            return
        }
        arrivalDebriefController.clearArrivalOverlays(map)
        if (isRouteOverviewMode) {
            overlayRenderer.renderRouteCorridor(map, emptyList(), emptyList())
            renderRouteOverviewMapOverlays(map)
            return
        }
        clearRouteOverviewMapOverlays()
        if (overlayRenderer.renderRouteCorridor(map, routePoints, threatRouteSegments)) {
            bringVehicleMarkerToFront(map)
            map.invalidate()
        }
    }

    private fun renderAircraftMarkers() {
        val map = osmMapView ?: return
        val showAircraft = completedTripSummary == null && RadarAppState.settings.value.showAircraftLayer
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

        // While the End-of-Trip Arrival Summary card is visible, hide ambient TomTom traffic
        // overlays, weather radar, RF/SABRE heatmaps, and unrelated geofence circles (LOCKOUT, MRCD)
        // so only the #38BDF8 completed route and trip-specific encounter pins appear.
        if (completedTripSummary != null) {
            if (map.overlays.contains(heatmapOverlay) || lastRenderedEncounters != null) {
                heatmapOverlay.isEnabled = false
                map.overlays.remove(heatmapOverlay)
                lastRenderedEncounters = null
            }
            if (clusterPolygons.isNotEmpty() || lastRenderedHeatmapEnabled != null) {
                map.overlays.removeAll(clusterPolygons)
                clusterPolygons.clear()
                lastRenderedHeatmapEnabled = null
                lastRenderedClusters = null
            }
            if (map.overlays.contains(sabreHeatmapOverlay) || lastRenderedSabreHistory != null) {
                sabreHeatmapOverlay.isEnabled = false
                map.overlays.remove(sabreHeatmapOverlay)
                lastRenderedSabreHistory = null
            }
            if (sabreZonePolygons.isNotEmpty() || lastRenderedSabreHeatmapEnabled != null) {
                map.overlays.removeAll(sabreZonePolygons)
                sabreZonePolygons.clear()
                lastRenderedSabreHeatmapEnabled = null
                lastRenderedSabreZones = null
            }
            if (trafficTileOverlay != null || incidentsTileOverlay != null) {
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
            if (weatherTileOverlay != null) {
                weatherTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                weatherTileOverlay = null
            }
            if (lockoutZonePolygons.isNotEmpty() || lastRenderedLockoutZoneSig != null) {
                map.overlays.removeAll(lockoutZonePolygons)
                lockoutZonePolygons.clear()
                lastRenderedLockoutZoneSig = null
            }
            zoneBadgeOverlay.updateBadges(emptyList())
            map.overlays.remove(zoneBadgeOverlay)
            bringVehicleMarkerToFront(map)
            map.invalidate()
            return
        }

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
        val ringDensity = carContext.resources.displayMetrics.density.coerceAtLeast(1f)
        if (clustersChanged) {
            lastRenderedHeatmapEnabled = settings.showHeatmapLayer
            lastRenderedClusters = hotspotClusters
            map.overlays.removeAll(clusterPolygons)
            clusterPolygons.clear()
            if (settings.showHeatmapLayer) {
                hotspotClusters.forEach { cluster ->
                    val circle = Polygon(map).apply {
                        points = Polygon.pointsAsCircle(
                            GeoPoint(cluster.centerLat, cluster.centerLng),
                            260.0
                        )
                        ProximityRingStyle.applyDashedProximityRingStyle(this, ringDensity)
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
                    val circle = Polygon(map).apply {
                        points = Polygon.pointsAsCircle(
                            GeoPoint(zone.centerLat, zone.centerLng),
                            290.0
                        )
                        ProximityRingStyle.applyDashedProximityRingStyle(this, ringDensity)
                    }
                    sabreZonePolygons.add(circle)
                    map.overlays.add(circle)
                }
            }
        }

        val tomTomKey = MapsConfig.tomTomApiKey()
        val isDark = resolveOverlayIsNight()
        val headingUpActive = settings.mapHeadingUp && !isRouteOverviewMode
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
            // In heading-up mode, suppress north-up raster incident tiles so construction/hazard
            // icons never render upside-down; live incidents render via upright viewport-locked
            // 30dp badges in renderIncidentMarkers().
            if (!headingUpActive) {
                val incidentsLayer = incidentsTileOverlay ?: MapOverlaysRepository
                    .createTomTomIncidentsOsmdroidOverlay(carContext, tomTomKey, isDark = isDark)
                    .also { incidentsTileOverlay = it }
                if (!map.overlays.contains(incidentsLayer)) {
                    map.overlays.add(1.coerceAtMost(map.overlays.size), incidentsLayer)
                }
            } else {
                incidentsTileOverlay?.let { existing ->
                    runCatching { existing.onDetach(map) }
                    map.overlays.remove(existing)
                }
                incidentsTileOverlay = null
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

        // Thin 1dp, 25%-opacity dashed neutral (#94A3B8) geofence lockout / auto-mute rings
        val lockoutSig = enabledAutoMuteZones.joinToString("|") { z ->
            "${z.id}:${z.lat}:${z.lng}:${z.radiusMeters}:${z.radarBand}"
        }
        if (lastRenderedLockoutZoneSig != lockoutSig) {
            lastRenderedLockoutZoneSig = lockoutSig
            map.overlays.removeAll(lockoutZonePolygons)
            lockoutZonePolygons.clear()
            enabledAutoMuteZones.take(24).forEach { zone ->
                val circle = Polygon(map).apply {
                    points = Polygon.pointsAsCircle(
                        GeoPoint(zone.lat, zone.lng),
                        zone.radiusMeters.coerceIn(60.0, 600.0)
                    )
                    ProximityRingStyle.applyDashedProximityRingStyle(this, ringDensity)
                }
                lockoutZonePolygons.add(circle)
                map.overlays.add(circle)
            }
        }

        // High-contrast upright pill badges at the center of each RF heatmap blob, WzSabre trap zone, and geofence lockout ring
        val badges = buildList {
            if (settings.showHeatmapLayer) {
                hotspotClusters.forEach { add(ZoneLabelBadgeOverlay.fromRadarCluster(it)) }
            }
            if (settings.showSabreHeatmapLayer) {
                sabreHeatZones.forEach { add(ZoneLabelBadgeOverlay.fromSabreZone(it)) }
            }
            enabledAutoMuteZones.take(24).forEach { add(ZoneLabelBadgeOverlay.fromLockoutZone(it)) }
        }
        zoneBadgeOverlay.updateBadges(badges)
        if (badges.isEmpty()) {
            map.overlays.remove(zoneBadgeOverlay)
        } else if (!map.overlays.contains(zoneBadgeOverlay)) {
            map.overlays.add(zoneBadgeOverlay)
        }

        bringVehicleMarkerToFront(map)
        map.invalidate()
    }

    private fun renderSabreMarkers(forceRefresh: Boolean = false) {
        val map = osmMapView ?: return
        if (completedTripSummary != null) {
            if (sabreMarkers.isNotEmpty() || lastRenderedAheadAlerts != null || lastRenderedRawAlerts != null) {
                map.overlays.removeAll(sabreMarkers)
                sabreMarkers.clear()
                lastRenderedAheadAlerts = null
                lastRenderedRawAlerts = null
                map.invalidate()
            }
            return
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()

        val activeAhead = aheadAlerts.filterNot { alert ->
            ZoneLabelBadgeOverlay.isHazardAlertType(alert.type) &&
                ProximityRingStyle.isEventPassedBeyondFeet(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints
                )
        }
        val activeRaw = rawAlerts.filterNot { alert ->
            ZoneLabelBadgeOverlay.isHazardAlertType(alert.type) &&
                ProximityRingStyle.isEventPassedBeyondFeet(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints
                )
        }

        val alertsChanged = forceRefresh ||
            (lastRenderedAheadAlerts !== activeAhead && lastRenderedAheadAlerts != activeAhead) ||
            (lastRenderedRawAlerts !== activeRaw && lastRenderedRawAlerts != activeRaw)
        if (!alertsChanged) return
        if (forceRefresh && lastRenderedAheadAlerts == activeAhead && lastRenderedRawAlerts == activeRaw) return
        lastRenderedAheadAlerts = activeAhead
        lastRenderedRawAlerts = activeRaw
        map.overlays.removeAll(sabreMarkers)
        sabreMarkers.clear()
        val aheadIds = activeAhead.map { it.id }.toSet()
        activeAhead.forEach { alert ->
            val m = Marker(map).apply {
                position = GeoPoint(alert.lat, alert.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Viewport-locked upright orientation (iconRotationAlignment = "viewport", iconRotate = 0f)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = alert.label
                snippet = "${WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)} ahead"
                icon = WzSabreMarkerDrawables.createMarkerDrawable(
                    context = carContext,
                    alertType = alert.type,
                    sizeDp = WzSabreMarkerDrawables.recommendedSizeDpFor(alert.type, offCorridor = false),
                    dimmed = false
                )
            }
            sabreMarkers.add(m)
            map.overlays.add(m)
        }
        activeRaw.filterNot { it.id in aheadIds }.forEach { alert ->
            val m = Marker(map).apply {
                position = GeoPoint(alert.lat, alert.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = "${alert.label} (Off Corridor)"
                snippet = WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)
                alpha = 0.62f
                icon = WzSabreMarkerDrawables.createMarkerDrawable(
                    context = carContext,
                    alertType = alert.type,
                    sizeDp = WzSabreMarkerDrawables.recommendedSizeDpFor(alert.type, offCorridor = true),
                    dimmed = true
                )
            }
            sabreMarkers.add(m)
            map.overlays.add(m)
        }
        bringVehicleMarkerToFront(map)
        map.invalidate()
    }

    private fun renderIncidentMarkers(forceRefresh: Boolean = false) {
        val map = osmMapView ?: return
        if (completedTripSummary != null) {
            if (incidentMarkers.isNotEmpty() || lastRenderedIncidents != null) {
                map.overlays.removeAll(incidentMarkers)
                incidentMarkers.clear()
                lastRenderedIncidents = null
                map.invalidate()
            }
            return
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val visibleIncidents = trafficIncidents.filterNot { incident ->
            ProximityRingStyle.isEventPassedBeyondFeet(
                eventLat = incident.lat,
                eventLng = incident.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints
            )
        }
        if (!forceRefresh && (lastRenderedIncidents === visibleIncidents || lastRenderedIncidents == visibleIncidents)) return
        if (forceRefresh && lastRenderedIncidents == visibleIncidents) return
        lastRenderedIncidents = visibleIncidents
        map.overlays.removeAll(incidentMarkers)
        incidentMarkers.clear()
        visibleIncidents.take(12).forEach { incident ->
            val m = Marker(map).apply {
                position = GeoPoint(incident.lat, incident.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Viewport-locked upright orientation (iconRotationAlignment = "viewport", iconRotate = 0f)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = incident.category.label
                snippet = incident.formattedSummary()
                icon = WzSabreMarkerDrawables.createHazardBadgeDrawable(
                    context = carContext,
                    sizeDp = WzSabreMarkerDrawables.INLINE_HAZARD_MARKER_SIZE_DP,
                    dimmed = false
                )
            }
            incidentMarkers.add(m)
            map.overlays.add(m)
        }
        bringVehicleMarkerToFront(map)
        map.invalidate()
    }

    private fun renderPoiMarkers() {
        val map = osmMapView ?: return
        if (completedTripSummary != null) {
            if (poiMarkers.isNotEmpty() || lastRenderedRoutePois != null || lastRenderedPitStopId != null) {
                map.overlays.removeAll(poiMarkers)
                poiMarkers.clear()
                lastRenderedRoutePois = null
                lastRenderedPitStopId = null
                map.invalidate()
            }
            return
        }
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
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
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
                            handleDismissTripSummary()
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
                    updateHudOverlay()
                }
                invalidate()
            }
        }

        return builder.build()
    }
}
