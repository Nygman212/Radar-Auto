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
import com.example.lockout.LockoutEngine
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
import com.example.service.AddressDisplayFormatter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.MapsConfig
import com.example.service.RadarForegroundService
import com.example.service.SpeedAutoZoomController
import com.example.service.WzSabreBannerManager
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatUiState
import com.example.state.ActiveTripTelemetry
import com.example.state.AmbientWeatherSnapshot
import com.example.state.DeadReckoningState
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.OpenRoutePlan
import com.example.state.RouteDestination
import com.example.state.StandaloneLockoutCue
import com.example.state.ThreatDistanceFormatter
import com.example.state.MysteryAnimationFrame
import com.example.state.VehicleAvatarAppearance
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
import com.example.state.ActiveTelemetryGauge
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.SettingsStore
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.ThreatBanner
import com.example.state.ThreatRouteSegment
import com.example.state.ThreatSummaryStatus
import com.example.state.TrafficCamera
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.state.BogeyTelemetryStatus
import com.example.state.TrackedBogey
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
    private const val MIN_HEADING_SPEED_MPS = 1.34112f // 3.0 mph stationary lock threshold
    internal const val STOP_LOCK_MPS = 1.34112f        // 3.0 mph -> engage stationary heading lock
    internal const val STOP_UNLOCK_MPS = 1.56f         // ~3.5 mph -> release stationary lock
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

        /**
         * Builds composite deduplication keys for Waze/TomTom alerts (`alertId` and/or
         * `alertType` + rounded 3-decimal coordinate cell ~110m) so the bottom-right footer
         * never mirrors a Waze alert that is already displayed in the top-left hazard banner.
         */
        internal fun computeWazeCompositeKeys(
            alertId: String?,
            alertType: SabreAlertType?,
            lat: Double?,
            lng: Double?
        ): Set<String> {
            val keys = LinkedHashSet<String>(2)
            val cleanId = alertId?.trim().orEmpty()
            if (cleanId.isNotEmpty()) {
                keys.add("id:$cleanId")
            }
            if (alertType != null && lat != null && lng != null && lat.isFinite() && lng.isFinite()) {
                val cellLat = (lat * 1000.0).roundToInt()
                val cellLng = (lng * 1000.0).roundToInt()
                keys.add("cell:${alertType.name}:$cellLat:$cellLng")
            }
            return keys
        }

        private val STALE_RADAR_TAG_REGEX = Regex("\\bR\\d{1,3}\\b")

        internal fun stripStaleRadarFooterTag(text: String): String =
            text.replace(STALE_RADAR_TAG_REGEX, "")
                .replace(Regex("\\s*•\\s*•\\s*"), " • ")
                .replace(Regex("\\s{2,}"), " ")
                .trim()
                .trim('•')
                .trim()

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
            driverMode: DriverMode = DriverMode.ENTHUSIAST,
            standaloneLockoutCue: StandaloneLockoutCue? = null,
            activeTopLeftWazeKeys: Set<String> = emptySet(),
            primaryThreatCoordinate: LatLngPoint? = null
        ): String {
            val panTag = when {
                isMapPanned || isInPanMode -> " • PANNED"
                isAutoZoomPaused && speedAutoZoomEnabled -> " • ZOOM PAUSED"
                else -> ""
            }

            if (primaryThreat != null) {
                if (primaryThreat.isRadar || hasActiveRadarLock) {
                    val radarTitle = if (primaryThreat.isRadar) {
                        DriverModeSilo.formatThreatHeaderForMode(driverMode, primaryThreat)
                    } else {
                        activeRadarBandLabel ?: primaryThreat.shortLabel
                    }
                    return "$radarTitle • RADAR$panTag"
                }
                // Suppress duplicate bottom-bar Hotspot ticker whenever right-side Hotspot card is active
                if (suppressHotspotTicker && primaryThreat.category == ActiveThreatCategory.HOTSPOT) {
                    return if (panTag.isNotEmpty()) "$themeShort$panTag" else ""
                }
                // Deduplicate against active top-left Waze banner by composite key (id or type + cell)
                val primaryKeys = computeWazeCompositeKeys(
                    alertId = primaryThreat.id,
                    alertType = primaryThreat.sabreAlertType,
                    lat = primaryThreatCoordinate?.lat,
                    lng = primaryThreatCoordinate?.lng
                )
                val mirroredByTopLeft = activeTopLeftWazeKeys.isNotEmpty() &&
                    primaryKeys.any { it in activeTopLeftWazeKeys }
                if (!mirroredByTopLeft) {
                    // Non-radar primary threat without active R8 radar lock:
                    // unified distance formatting (<1,000 ft -> ft, >=1,000 ft -> 0.1 mi) and
                    // strictly omit stale radar band/score tags (e.g. R55).
                    val distText = when {
                        primaryThreat.distanceMeters != null ->
                            ThreatDistanceFormatter.formatDistanceMeters(primaryThreat.distanceMeters)
                        primaryThreat.distanceFeet != null ->
                            ThreatDistanceFormatter.formatDistanceFeet(primaryThreat.distanceFeet)
                        primaryThreat.distanceMiles != null ->
                            ThreatDistanceFormatter.formatDistanceMiles(primaryThreat.distanceMiles)
                        else -> primaryThreat.formattedDistance
                    }
                    val distPart = distText?.let { " • $it" }.orEmpty()
                    val cleanLabel = stripStaleRadarFooterTag(primaryThreat.shortLabel)
                        .ifBlank { primaryThreat.shortLabel }
                    return stripStaleRadarFooterTag("$cleanLabel$distPart • ${primaryThreat.source.footerTag}$panTag")
                }
            }

            if (!nearestAlertLabel.isNullOrBlank() && nearestAlertDistanceMiles != null) {
                val distText = ThreatDistanceFormatter.formatDistanceMiles(nearestAlertDistanceMiles)
                val cleanLabel = stripStaleRadarFooterTag(nearestAlertLabel)
                return stripStaleRadarFooterTag("$cleanLabel • $distText • WAZE$panTag")
            }

            if (standaloneLockoutCue != null) {
                return "${DriverModeSilo.formatStandaloneLockoutPillText(driverMode, standaloneLockoutCue)}$panTag"
            }

            val resolvedLevel = resolveCorridorStatusLevel(
                riskScore = riskScore,
                riskScoreEnabled = riskScoreEnabled,
                isInHotspotZone = isInHotspotZone,
                activeRadarBandLabel = if (hasActiveRadarLock) activeRadarBandLabel else null
            )
            if (suppressHotspotTicker && resolvedLevel == CorridorStatusLevel.HOTSPOT) {
                return if (panTag.isNotEmpty()) "$themeShort$panTag" else ""
            }
            val statusText = when (resolvedLevel) {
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
        val appearance: VehicleAvatarAppearance,
        val convertibleTopDown: Boolean,
        val isDeadReckoning: Boolean,
        val mysteryAnimationFrame: MysteryAnimationFrame,
        val avatarSizePx: Int
    )
    private var lastVehicleAvatarKey: VehicleAvatarRenderKey? = null
    private var mysteryAnimationPhaseTick: Int = 0
    private var deadReckoningState: DeadReckoningState = RadarAppState.deadReckoningState.value
    private var deadReckoningPreviewPath: List<LatLngPoint> = RadarAppState.deadReckoningPreviewPath.value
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
    private val heatmapOverlay = HeatmapOsmdroidOverlay(
        tileProvider = heatmapTileProvider,
        layerId = HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF
    )
    private val sabreHeatmapTileProvider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
    private val sabreHeatmapOverlay = HeatmapOsmdroidOverlay(
        tileProvider = sabreHeatmapTileProvider,
        layerId = HeatmapOsmdroidOverlay.LAYER_ID_SABRE_TRAP
    )
    private var weatherTileOverlay: TilesOverlay? = null
    private var trafficTileOverlay: TilesOverlay? = null
    private var incidentsTileOverlay: TilesOverlay? = null
    private var lastTrafficOverlayIsDark: Boolean? = null
    private var labelTileOverlay: TilesOverlay? = null
    private var vectorLabelOverlay: TomTomVectorLabelOverlay? = null

    private var persistentHudLayer: FrameLayout? = null
    private var transientOverlayLayer: FrameLayout? = null
    private var topCenterTransientStack: LinearLayout? = null
    private var hudContainer: LinearLayout? = null
    private var hudGaugeView: HudSpeedRadarGaugeView? = null
    private var autoTelemetryGaugeView: AutoTelemetryGaugeView? = null
    private var autoAltimeterGaugeView: AutoTelemetryGaugeView? = null
    private var detectorStatusPillView: DetectorStatusPillView? = null
    private var currentTelemetryPodTier: AutoTelemetryPodTier = AutoTelemetryPodTier.TIER_3_HIDDEN
    private var manualBleScanFeedbackUntilMs: Long = 0L
    // Lightweight Phase 8-ready detector capability properties (zero BLE refactor)
    internal var detectorSupportsArrows: Boolean = true
    internal var detectorShortName: String = TopRightAlertHudView.DEFAULT_DETECTOR_SHORT_NAME
    private var activeTrackedBogeys: List<TrackedBogey> = RadarAppState.activeTrackedBogeys.value
    private var activeTopLeftWazeKeys: Set<String> = emptySet()
    private var telemetryGaugeState: TelemetryGaugeState = RadarAppState.telemetryGaugeState.value
    private var hudSabreText: TextView? = null
    private var hudVoiceText: TextView? = null
    private var riskCircleBadgeView: RiskCircleBadgeView? = null
    private var trafficStatusBoxView: TrafficStatusBoxView? = null
    private var topRightContainer: LinearLayout? = null
    private var topMergedRowView: LinearLayout? = null
    private var topAlertSubStack: LinearLayout? = null
    private var rightActionRailView: AutoRightActionRailView? = null
    private var rightAlertStackContainer: LinearLayout? = null
    private var topLeftTurnStackView: TopLeftCascadingTurnStackView? = null
    private var topLeftWazeHazardView: TopLeftWazeHazardHudView? = null
    private var turnManeuverView: TurnManeuverHudView? = null
    private var secondaryTurnPreviewView: SecondaryTurnPreviewHudView? = null
    private var thenTurnPreviewView: SecondaryTurnPreviewHudView? = null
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
    private val routeOverviewPillMarkers = mutableListOf<Marker>()
    private val routeOverviewDeltaTagAnchors = mutableListOf<Pair<Int, GeoPoint>>()
    private var lastFramedOverviewSignature: Int? = null
    private val isRouteOverviewMode: Boolean
        get() = routeOverviewPendingDestination != null && completedTripSummary == null
    private var bottomHudBarRow: LinearLayout? = null
    private var bottomLeftContainer: LinearLayout? = null
    private var compactBottomTickerSlot: LinearLayout? = null
    private var compactBottomTickerText: TextView? = null
    private var lastCompactTickerText: String = ""
    private var lastCompactTickerColor: Int = Color.WHITE
    private var fasterRoutePromptView: AutoFasterRoutePromptView? = null
    private var quickReportButton: AutoQuickReportButtonView? = null
    private var incidentReportOverlay: AutoIncidentReportOverlayView? = null
    private var reportOverlayAutoDismissJob: kotlinx.coroutines.Job? = null
    private var lastVisibleArea: Rect = Rect()
    private var lastStableArea: Rect = Rect()
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var surfaceDpi = 0
    private var viewportMetrics: AutoViewportMetrics = AutoViewportMetrics.compute(
        surfaceWidthPx = 0,
        surfaceHeightPx = 0,
        surfaceDpi = 0,
        visibleArea = null,
        stableArea = null,
        fallbackDensity = 1.5f
    )
    private var lastCameraSafeOffsetX: Int = Int.MIN_VALUE
    private var lastCameraSafeOffsetY: Int = Int.MIN_VALUE
    private var lastCameraStationaryState: Boolean? = null
    private val hudSafeZoneLayoutListener =
        View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            syncDynamicTopClearance()
            syncCompactBottomTickerVisibility()
            syncHudSafeZones()
        }

    private var navStepPreview: NavStepPreview? = RadarAppState.navStepPreview.value
    private var activeNavigationState: ActiveNavigationState = RadarAppState.activeNavigationState.value
    private var ambientWeatherSnapshot: AmbientWeatherSnapshot? = RadarAppState.ambientWeather.value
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
    private var driverMode: DriverMode = RadarAppState.driverMode.value
    private var activeStandaloneLockoutCue: StandaloneLockoutCue? = RadarAppState.activeStandaloneLockoutCue.value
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
    private var lastRenderedSabreHazardScale: Float? = null
    private var lastRenderedSabreFadeSig: String? = null
    private var lastRenderedIncidentHazardScale: Float? = null
    private var lastRenderedIncidentFadeSig: String? = null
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
    private var interpolatedAvatarPoint: LatLngPoint? = null
    private var lastLiveTrailAnchorPoint: LatLngPoint? = null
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
                RadarAppState.visibleHeatmapBands,
                RadarAppState.ephemeralSimulationEncounters
            ) { list, zones, mode, bands, ephemeralList ->
                val merged = if (ephemeralList.isEmpty()) list else (list + ephemeralList)
                val unmuted = AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(merged, zones)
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
                appendLiveSabreAlertsToHeatmap(raw)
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
                updateTurnManeuverOverlay()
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
        // Re-evaluate weather-automated convertible top and Free-Drive ambient temp when ambient weather updates
        screenScope.launch {
            RadarAppState.ambientWeather.collect { weather ->
                ambientWeatherSnapshot = weather
                refreshVehicleMarkerHeadlights()
                updateTurnManeuverOverlay()
            }
        }
        screenScope.launch {
            RadarAppState.activeNavigationState.collect { navState ->
                activeNavigationState = navState
                updateTurnManeuverOverlay()
                updateTopCornerBadges()
                syncClusterNavigation()
            }
        }
        // Lightweight ~6 Hz Mystery (?) avatar ticker running ONLY when MYSTERY is selected
        // and real driving speed, R8/police alert, or Night UFO requires animation
        screenScope.launch {
            while (isActive) {
                val loc = RadarAppState.currentLocation.value
                val appearance = RadarAppState.settings.value.toVehicleAvatarAppearance()
                val needsTick = isScreenStarted &&
                    osmMapView != null &&
                    vehicleMarker != null &&
                    MysteryAnimationFrame.needsAnimationTicker(
                        appearance = appearance,
                        speedMph = resolveLiveVehicleSpeedMph(loc),
                        hasLiveBogeyOrPoliceAlert = resolveLiveMysteryAlertActive(),
                        headlightsOn = resolveVehicleHeadlightsOn(loc),
                        isPreviewCard = false
                    )
                if (needsTick) {
                    delay(MysteryAnimationFrame.TICK_INTERVAL_MS)
                    mysteryAnimationPhaseTick =
                        (mysteryAnimationPhaseTick + 1) % MysteryAnimationFrame.PHASE_STEP_COUNT
                    refreshVehicleMarkerHeadlights(location = RadarAppState.currentLocation.value)
                } else {
                    if (mysteryAnimationPhaseTick != 0) {
                        mysteryAnimationPhaseTick = 0
                        refreshVehicleMarkerHeadlights(location = loc)
                    }
                    delay(450L)
                }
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
                    if (completedTripSummary == null && !isRouteOverviewMode) {
                        updateTurnManeuverOverlay()
                    }
                    if (drivingSessionPanelView?.visibility == View.VISIBLE) {
                        updateDrivingSessionOverlay()
                    }
                    if ((activeThreatUiState.primaryThreat != null ||
                            activeTopRightBanner != null ||
                            activeTrackedBogeys.isNotEmpty() ||
                            activeHotspotAlert != null) &&
                        (topRightAlertView?.visibility == View.VISIBLE ||
                            topLeftWazeHazardView?.visibility == View.VISIBLE ||
                            hotspotCountdownAlertView?.visibility == View.VISIBLE)
                    ) {
                        updateTopRightAlertOverlay()
                    }
                    if (manualBleScanFeedbackUntilMs > 0L && System.currentTimeMillis() >= manualBleScanFeedbackUntilMs) {
                        manualBleScanFeedbackUntilMs = 0L
                        updateHudOverlay()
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
            if (segments.isEmpty()) {
                lastLiveTrailAnchorPoint = null
            }
            breadcrumbs7Day = segments
            renderBreadcrumbs7Day()
        }
        RadarAppState.freeDriveLocationInfoLiveData.observe(this) { info ->
            freeDriveLocationInfo = info
            updateTurnManeuverOverlay()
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
        RadarAppState.driverModeLiveData.observe(this) { mode ->
            driverMode = mode
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopRightAlertOverlay()
            renderMapOverlays()
            updateHudOverlay()
        }
        RadarAppState.activeStandaloneLockoutCueLiveData.observe(this) { cue ->
            activeStandaloneLockoutCue = cue
            updateDrivingSessionOverlay()
            renderMapOverlays()
            updateHudOverlay()
        }
        RadarAppState.telemetryGaugeStateLiveData.observe(this) { state ->
            telemetryGaugeState = state
            updateHudOverlay()
        }

        RadarAppState.drivingEnvironmentModeLiveData.observe(this) { mode ->
            drivingEnvironmentMode = mode
            updateTurnManeuverOverlay()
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
            if (!dr.isActive) {
                lastLiveTrailAnchorPoint = null
            }
            refreshVehicleMarkerHeadlights()
            renderBreadcrumbs7Day()
        }
        RadarAppState.deadReckoningPreviewPathLiveData.observe(this) { previewPts ->
            deadReckoningPreviewPath = previewPts
            val map = osmMapView ?: return@observe
            val density = carContext.resources.displayMetrics.density
            if (overlayRenderer.renderDeadReckoningPreview(
                    map = map,
                    previewPoints = previewPts,
                    isDeadReckoningActive = completedTripSummary == null && deadReckoningState.isActive,
                    density = density
                )
            ) {
                bringVehicleMarkerToFront(map)
                map.invalidate()
            }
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
            appendLiveSabreAlertsToHeatmap(alerts)
            renderSabreMarkers()
            updateHudOverlay()
        }
        RadarAppState.activeRadarAlertLiveData.observe(this) { alert ->
            activeRadar = alert
            if (alert != null) {
                appendLiveRadarAlertToHeatmap(alert)
            }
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
            if (state is UnidenConnectionState.Connected) {
                manualBleScanFeedbackUntilMs = 0L
            }
            updateTopRightAlertOverlay(syncBottomTicker = false)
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
                updateTopRightAlertOverlay(syncBottomTicker = false)
                updateHudOverlay()
            }
        }
        screenScope.launch {
            RadarAppState.activeTrackedBogeys.collect { bogeys ->
                activeTrackedBogeys = bogeys
                updateTopRightAlertOverlay(syncBottomTicker = false)
            }
        }
        screenScope.launch {
            RadarAppState.activeVehicleProfile.collect {
                refreshVehicleMarkerHeadlights()
                renderSabreMarkers(forceRefresh = true)
                renderIncidentMarkers(forceRefresh = true)
                renderTrafficCameras()
                syncClusterNavigation()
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
        surfaceDpi = surfaceContainer.dpi
        recomputeViewportMetrics()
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
            val initialIsSatellite = initialSettings.mapViewTheme == MapViewTheme.SATELLITE
            val initialZoom = SpeedAutoZoomController.targetZoomForSpeed(
                speedMph = resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value),
                isSatelliteMode = initialIsSatellite,
                zoomOffset = viewportMetrics.zoomOffset,
                isCompactLowDpi = viewportMetrics.isCompactLowDpi
            )
            currentZoomLevel = initialZoom
            val mapView = MapView(carContext, cachedProvider, null, null).apply {
                setUseDataConnection(true)
                isHorizontalMapRepetitionEnabled = true
                isVerticalMapRepetitionEnabled = false
                setMultiTouchControls(false)
                zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                isTilesScaledToDpi = true
                minZoomLevel = 3.0
                maxZoomLevel = if (initialIsSatellite) SpeedAutoZoomController.SATELLITE_MAX_ZOOM else 19.0
                controller.setZoom(initialZoom)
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

            // ── Layer 1: Persistent HUD Layer strictly pinned to stableArea edges ──
            val persistentLayer = FrameLayout(carContext).apply {
                clipToPadding = false
                clipChildren = false
            }
            persistentHudLayer = persistentLayer
            root.addView(
                persistentLayer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            // ── Layer 2: Independent Transient Overlay Layer floating above the HUD ──
            // Decouples alert banners, faster-route notices, route overview, report picker,
            // and trip debrief from persistent HUD layout containers so zero reflow occurs.
            val transientLayer = FrameLayout(carContext).apply {
                clipToPadding = false
                clipChildren = false
            }
            transientOverlayLayer = transientLayer
            root.addView(
                transientLayer,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )

            val overlay = buildHudOverlayView(carContext)
            hudContainer = overlay

            val density = viewportMetrics.surfaceDensity

            // ── 1.1 Persistent Top Row (Top-Left Turn + NEXT/THEN + Hazard Column | 16-24dp Gap | Top-Right SESSION Card) ──
            val topBarStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.START
            }
            val topMergedRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                layoutParams = buildTopMergedRowLayoutParams()
            }
            topMergedRowView = topMergedRow
            val turnCard = TurnManeuverHudView(carContext).apply {
                setCompactTopBarMode(true)
                visibility = View.VISIBLE
            }
            val secondaryPill = SecondaryTurnPreviewHudView(carContext).apply {
                visibility = View.GONE
            }
            val thenPill = SecondaryTurnPreviewHudView(carContext).apply {
                visibility = View.GONE
            }
            val wazeHazardCard = TopLeftWazeHazardHudView(carContext).apply {
                visibility = View.GONE
            }
            val turnStack = TopLeftCascadingTurnStackView(
                context = carContext,
                primaryTurnView = turnCard,
                secondaryPillView = secondaryPill,
                hazardAlertView = wazeHazardCard,
                thenPillView = thenPill
            ).apply {
                applyViewportConstraints(viewportMetrics)
            }
            topLeftTurnStackView = turnStack
            topLeftWazeHazardView = wazeHazardCard
            turnManeuverView = turnCard
            secondaryTurnPreviewView = secondaryPill
            thenTurnPreviewView = thenPill
            topMergedRow.addView(
                turnStack,
                buildTopLeftTurnColumnLayoutParams()
            )

            // Flexible middle spacer with minimum width >= 16dp (20dp on SYNC 4A, >= 16dp on compact)
            // so the top-left Turn column and top-right SESSION card always maintain >= 16dp horizontal clearance.
            val topRowGapSpacer = View(carContext).apply {
                val minTurnSessionGapPx = (AutoViewportMetrics.MIN_TURN_SESSION_CLEARANCE_DP *
                    viewportMetrics.surfaceDensity.coerceAtLeast(1f)).roundToInt()
                minimumWidth = maxOf(viewportMetrics.topRowInterCardGapPx, minTurnSessionGapPx)
            }
            topMergedRow.addView(
                topRowGapSpacer,
                LinearLayout.LayoutParams(
                    0,
                    1,
                    1.0f
                )
            )

            val sessionPanel = DrivingSessionPanelView(carContext).apply {
                setCompactTopBarMode(true)
                visibility = View.VISIBLE
            }
            drivingSessionPanelView = sessionPanel
            topMergedRow.addView(
                sessionPanel,
                buildTopRightSessionCardLayoutParams()
            )
            topBarStack.addView(topMergedRow)
            topRightContainer = topBarStack
            persistentLayer.addView(topBarStack, buildTopRightStackLayoutParams())

            // ── 1.2 Decoupled 3-Button Vertical Action Pill strictly pinned to stableArea right edge ──
            val actionRail = AutoRightActionRailView(carContext).apply {
                updateState(
                    isNight = initialIsDark,
                    isNavigating = RadarAppState.activeDestination.value != null
                )
                visibility = View.VISIBLE
            }
            rightActionRailView = actionRail
            persistentLayer.addView(actionRail, buildRightActionRailLayoutParams())

            // ── 1.2b Right-Side Multi-Bogey Radar Card + Hotspot Countdown Column (below SESSION, left of Action Rail) ──
            val radarAlertCard = TopRightAlertHudView(carContext).apply {
                supportsArrows = detectorSupportsArrows
                detectorShortName = this@RadarNavScreen.detectorShortName
                visibility = View.GONE
            }
            val hotspotCard = HotspotCountdownAlertView(carContext).apply {
                visibility = View.GONE
            }
            val rightAlertStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                clipChildren = false
                clipToPadding = false
                addView(
                    radarAlertCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                addView(
                    hotspotCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = (6f * density).roundToInt()
                    }
                )
            }
            topRightAlertView = radarAlertCard
            hotspotCountdownAlertView = hotspotCard
            rightAlertStackContainer = rightAlertStack
            persistentLayer.addView(rightAlertStack, buildRightAlertStackLayoutParams())

            // ── 1.3 Unified Bottom HUD Bar Row (REPORT + Risk/Mute + Traffic | Flex Slot | SPEED/LIMIT/R8) ──
            // Anchoring bottom-left action pills and bottom-right Speed/Limit/R8 gauge inside one
            // horizontal container guarantees text can never render behind REPORT / RISK / +0 min.
            val uniformRowHeightPx = (48f * density).roundToInt()
            val rowGapPx = (8f * density).roundToInt()
            val bottomControlsRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minimumHeight = uniformRowHeightPx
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
            bottomLeftContainer = bottomControlsRow

            val compactTickerText = TextView(carContext).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(
                    (10f * density).roundToInt(),
                    (5f * density).roundToInt(),
                    (10f * density).roundToInt(),
                    (5f * density).roundToInt()
                )
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    // High-contrast dark translucent pill/scrim (#CC0B0F17) for satellite legibility
                    setColor(0xCC0B0F17.toInt())
                    setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(145, 56, 189, 248))
                }
                visibility = View.GONE
            }
            compactBottomTickerText = compactTickerText

            val middleTickerSlot = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                addView(
                    compactTickerText,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            compactBottomTickerSlot = middleTickerSlot

            val unifiedBottomRow = LinearLayout(carContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                clipChildren = false
                clipToPadding = false
                addView(
                    bottomControlsRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = Gravity.BOTTOM
                    }
                )
                addView(
                    middleTickerSlot,
                    LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        gravity = Gravity.BOTTOM
                        marginStart = (8f * density).roundToInt()
                        marginEnd = (8f * density).roundToInt()
                    }
                )
                addView(
                    overlay,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        gravity = Gravity.BOTTOM
                    }
                )
            }
            bottomHudBarRow = unifiedBottomRow
            persistentLayer.addView(unifiedBottomRow, buildBottomHudBarLayoutParams())

            // ── 2.1 Independent Top-Center Transient Overlay Stack (Faster Route Prompt below top row) ──
            topAlertSubStack = null
            val transientCenterStack = LinearLayout(carContext).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                clipChildren = false
                clipToPadding = false
            }

            val fasterRoutePrompt = AutoFasterRoutePromptView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.GONE
            }
            fasterRoutePromptView = fasterRoutePrompt
            transientCenterStack.addView(
                fasterRoutePrompt,
                buildFasterRoutePromptLayoutParams()
            )
            topCenterTransientStack = transientCenterStack
            transientLayer.addView(transientCenterStack, buildTopCenterTransientStackLayoutParams())

            // ── 2.2 Modal / Floating Overlays in Transient Layer ──
            val summaryOverlay = TripSummaryOverlayView(carContext).apply {
                visibility = View.GONE
                addOnLayoutChangeListener(arrivalSummaryLayoutListener)
            }
            tripSummaryOverlay = summaryOverlay
            transientLayer.addView(summaryOverlay, buildTripSummaryLayoutParams())

            val overviewOverlay = AutoRouteOverviewOverlayView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.GONE
            }
            routeOverviewOverlay = overviewOverlay
            transientLayer.addView(overviewOverlay, buildRouteOverviewOverlayLayoutParams())

            val reportOverlay = AutoIncidentReportOverlayView(carContext).apply {
                applyTheme(initialIsDark)
                visibility = View.GONE
            }
            incidentReportOverlay = reportOverlay
            transientLayer.addView(reportOverlay, buildIncidentReportOverlayLayoutParams())

            applyCompactLowDpiToHudViews()

            mapView.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            overlay.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            topBarStack.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            bottomControlsRow.addOnLayoutChangeListener(hudSafeZoneLayoutListener)
            middleTickerSlot.addOnLayoutChangeListener(hudSafeZoneLayoutListener)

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
                syncDynamicTopClearance()
                syncCompactBottomTickerVisibility()
                syncHudSafeZones()
                if (completedTripSummary != null) {
                    frameArrivalFullRouteCamera(animate = true)
                }
            }
        }
    }

    private fun recomputeViewportMetrics(): AutoViewportMetrics {
        val computed = AutoViewportMetrics.compute(
            surfaceWidthPx = surfaceWidth,
            surfaceHeightPx = surfaceHeight,
            surfaceDpi = surfaceDpi,
            visibleArea = lastVisibleArea,
            stableArea = lastStableArea,
            fallbackDensity = carContext.resources.displayMetrics.density
        )
        viewportMetrics = computed
        return computed
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        lastVisibleArea = Rect(visibleArea)
        recomputeViewportMetrics()
        refreshAllOverlayBounds()
        ensurePersistentHeatmapLayersAttached(notifyViewportMoved = true)
        refreshVehicleMarkerHeadlights(invalidateMap = true)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        lastStableArea = Rect(stableArea)
        recomputeViewportMetrics()
        refreshAllOverlayBounds()
        ensurePersistentHeatmapLayersAttached(notifyViewportMoved = true)
        refreshVehicleMarkerHeadlights(invalidateMap = true)
    }

    private fun applyCompactLowDpiToHudViews() {
        val lowDpi = viewportMetrics.isCompactLowDpi
        val density = viewportMetrics.surfaceDensity
        hudGaugeView?.setCompactLowDpiMode(lowDpi)
        hudContainer?.let { container ->
            if (lowDpi) {
                val hPad = (AutoHudTextFit.COMPACT_CARD_PADDING_DP * density).roundToInt()
                val vPad = (AutoHudTextFit.COMPACT_CARD_VERTICAL_PADDING_DP * density).roundToInt()
                container.setPadding(hPad, vPad, hPad, vPad)
            } else {
                container.setPadding(
                    (14f * density).roundToInt(),
                    (10f * density).roundToInt(),
                    (14f * density).roundToInt(),
                    (14f * density).roundToInt()
                )
            }
        }
        hudSabreText?.let { AutoHudTextFit.applyScaledSingleLineText(it, 13f, isCompactLowDpi = lowDpi) }
        hudVoiceText?.let { AutoHudTextFit.applyScaledSingleLineText(it, 13.5f, isCompactLowDpi = lowDpi) }
        compactBottomTickerText?.let {
            AutoHudTextFit.applyScaledSingleLineText(it, 12.5f, isCompactLowDpi = lowDpi)
        }
        detectorStatusPillView?.setCompactLowDpiMode(lowDpi)
        riskCircleBadgeView?.setCompactLowDpiMode(lowDpi)
        trafficStatusBoxView?.setCompactLowDpiMode(lowDpi)
        quickReportButton?.setCompactLowDpiMode(lowDpi)
        topRightAlertView?.setCompactLowDpiMode(lowDpi)
        topLeftWazeHazardView?.setCompactLowDpiMode(lowDpi)
        hotspotCountdownAlertView?.setCompactLowDpiMode(lowDpi)
        drivingSessionPanelView?.setCompactLowDpiMode(lowDpi)
        topLeftTurnStackView?.setCompactLowDpiMode(lowDpi)
        turnManeuverView?.setCompactLowDpiMode(lowDpi)
        secondaryTurnPreviewView?.setCompactLowDpiMode(lowDpi)
        thenTurnPreviewView?.setCompactLowDpiMode(lowDpi)
        fasterRoutePromptView?.setCompactLowDpiMode(lowDpi)
        routeOverviewOverlay?.setCompactLowDpiMode(lowDpi)
        syncAutoTelemetrySlotLayout()
        syncCompactBottomTickerVisibility()
    }

    private fun refreshAllOverlayBounds() {
        recomputeViewportMetrics()
        applyCompactLowDpiToHudViews()
        bottomHudBarRow?.layoutParams = buildBottomHudBarLayoutParams()
        bottomHudBarRow?.requestLayout()
        topRightContainer?.layoutParams = buildTopRightStackLayoutParams()
        topMergedRowView?.let { row ->
            row.layoutParams = buildTopMergedRowLayoutParams()
            if (row.childCount >= 3) {
                val minTurnSessionGapPx = (AutoViewportMetrics.MIN_TURN_SESSION_CLEARANCE_DP *
                    viewportMetrics.surfaceDensity.coerceAtLeast(1f)).roundToInt()
                row.getChildAt(1)?.minimumWidth = maxOf(viewportMetrics.topRowInterCardGapPx, minTurnSessionGapPx)
            }
        }
        topLeftTurnStackView?.layoutParams = buildTopLeftTurnColumnLayoutParams()
        topLeftTurnStackView?.applyViewportConstraints(
            metrics = viewportMetrics,
            measuredBottomControlsHeightPx = bottomLeftContainer?.height ?: 0
        )
        drivingSessionPanelView?.layoutParams = buildTopRightSessionCardLayoutParams()
        topRightContainer?.requestLayout()
        rightActionRailView?.layoutParams = buildRightActionRailLayoutParams()
        rightActionRailView?.requestLayout()
        rightAlertStackContainer?.layoutParams = buildRightAlertStackLayoutParams()
        rightAlertStackContainer?.requestLayout()
        topCenterTransientStack?.layoutParams = buildTopCenterTransientStackLayoutParams()
        topAlertSubStack?.layoutParams = buildTopAlertSubStackLayoutParams()
        fasterRoutePromptView?.layoutParams = buildFasterRoutePromptLayoutParams()
        topCenterTransientStack?.requestLayout()
        tripSummaryOverlay?.layoutParams = buildTripSummaryLayoutParams()
        tripSummaryOverlay?.requestLayout()
        routeOverviewOverlay?.layoutParams = buildRouteOverviewOverlayLayoutParams()
        routeOverviewOverlay?.requestLayout()
        incidentReportOverlay?.layoutParams = buildIncidentReportOverlayLayoutParams()
        incidentReportOverlay?.requestLayout()
        osmMapView?.post {
            syncDynamicTopClearance()
            syncAutoTelemetrySlotLayout()
            syncCompactBottomTickerVisibility()
            syncHudSafeZones()
        }
    }

    /**
     * Dynamically anchors the right floating action rail below the top-right `SESSION` card (and
     * the top-center faster-route stack below the overall top bar) with a fixed 8dp vertical gap
     * so floating buttons never overlap END TRIP, SESSION, or stacked top-left hazard cards.
     */
    private fun computeDynamicTopClearancePx(
        metrics: AutoViewportMetrics,
        baselineTopPx: Int,
        forRightRailOnly: Boolean = false
    ): Int {
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val topBar = topRightContainer
        val sessionPanel = drivingSessionPanelView
        val measuredBottom = if (forRightRailOnly &&
            topBar != null &&
            topBar.visibility == View.VISIBLE &&
            sessionPanel != null &&
            sessionPanel.visibility == View.VISIBLE &&
            sessionPanel.height > 0
        ) {
            metrics.topContainerTopMarginPx + sessionPanel.height
        } else {
            when {
                topBar != null && topBar.visibility == View.VISIBLE && topBar.bottom > 0 -> topBar.bottom
                topBar != null && topBar.visibility == View.VISIBLE && topBar.height > 0 ->
                    metrics.topContainerTopMarginPx + topBar.height
                else -> 0
            }
        }
        val gapPx = (8f * density).roundToInt()
        val desiredTop = if (measuredBottom > 0) {
            maxOf(baselineTopPx, measuredBottom + gapPx)
        } else {
            baselineTopPx
        }
        val maxSafeTop = if (surfaceHeight > 0) {
            (surfaceHeight - (140f * density).roundToInt()).coerceAtLeast(baselineTopPx)
        } else {
            desiredTop
        }
        return desiredTop.coerceAtMost(maxSafeTop)
    }

    private fun syncDynamicTopClearance() {
        val metrics = viewportMetrics
        rightActionRailView?.let { rail ->
            val lp = rail.layoutParams as? FrameLayout.LayoutParams ?: return@let
            val desiredTop = computeDynamicTopClearancePx(
                metrics = metrics,
                baselineTopPx = metrics.rightRailTopOffsetPx,
                forRightRailOnly = true
            )
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                rail.layoutParams = lp
                rail.requestLayout()
            }
        }
        rightAlertStackContainer?.let { stack ->
            val lp = stack.layoutParams as? FrameLayout.LayoutParams ?: return@let
            val desiredTop = computeDynamicTopClearancePx(
                metrics = metrics,
                baselineTopPx = metrics.rightRailTopOffsetPx,
                forRightRailOnly = true
            )
            val desiredRight = metrics.computeRightAlertRightMarginPx(rightActionRailView?.left ?: 0)
            val desiredWidth = metrics.rightAlertMaxWidthPx
            if (lp.topMargin != desiredTop || lp.rightMargin != desiredRight || lp.width != desiredWidth) {
                lp.topMargin = desiredTop
                lp.rightMargin = desiredRight
                lp.width = desiredWidth
                stack.layoutParams = lp
                stack.requestLayout()
            }
        }
        topMergedRowView?.let { row ->
            val lp = row.layoutParams as? LinearLayout.LayoutParams ?: return@let
            val desiredMarginEnd = metrics.computeSessionEndMarginFromRailPx(
                actionRailLeftPx = rightActionRailView?.left ?: 0,
                actionRailWidthPx = rightActionRailView?.width ?: 0
            )
            if (lp.marginEnd != desiredMarginEnd) {
                lp.marginEnd = desiredMarginEnd
                row.layoutParams = lp
                row.requestLayout()
            }
        }
        topCenterTransientStack?.let { stack ->
            val lp = stack.layoutParams as? FrameLayout.LayoutParams ?: return@let
            val desiredTop = computeDynamicTopClearancePx(
                metrics = metrics,
                baselineTopPx = metrics.transientBannerTopMarginPx,
                forRightRailOnly = false
            )
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                stack.layoutParams = lp
                stack.requestLayout()
            }
        }
    }

    /**
     * Strictly gated to compact/low-DPI viewports (`<= 520px` short edge or `<= 160 dpi`):
     * places the single-line ellipsized corridor/status ticker inside the bounded middle flex slot
     * between `+0 min` and `SPEED / LIMIT`, hiding it cleanly if space is tight or Hotspot dedup
     * suppressed the text. Standard/SYNC 4A viewports leave the middle slot empty and keep the
     * card's existing bottom status line untouched.
     */
    private fun syncCompactBottomTickerVisibility() {
        val ticker = compactBottomTickerText ?: return
        val slot = compactBottomTickerSlot
        val sabreView = hudSabreText
        val isCompactLowDpi = viewportMetrics.isCompactLowDpi
        val hudActive = completedTripSummary == null && !isRouteOverviewMode

        if (!isCompactLowDpi) {
            if (ticker.visibility != View.GONE) {
                ticker.visibility = View.GONE
            }
            if (sabreView != null) {
                val targetVis = if (hudActive && lastCompactTickerText.isNotBlank()) View.VISIBLE else View.GONE
                if (sabreView.visibility != targetVis) {
                    sabreView.visibility = targetVis
                }
            }
            return
        }

        // On compact/SYNC 3 displays, keep the stacked sabre line hidden inside hudContainer so
        // SPEED / LIMIT stays sleek and never widens into the bottom-left pills.
        if (sabreView != null && sabreView.visibility != View.GONE) {
            sabreView.visibility = View.GONE
        }

        val density = viewportMetrics.surfaceDensity.coerceAtLeast(1f)
        val minReadableSlotPx = (88f * density).roundToInt()
        val slotWidth = slot?.width ?: 0
        val hasEnoughSpace = slotWidth == 0 || slotWidth >= minReadableSlotPx
        val shouldShow = hudActive && lastCompactTickerText.isNotBlank() && hasEnoughSpace
        val targetVis = if (shouldShow) View.VISIBLE else View.GONE
        if (ticker.visibility != targetVis) {
            ticker.visibility = targetVis
        }
    }

    /**
     * Resolves the 3-tier cascading layout for the bottom-right telemetry pod (`TIER_1_DUAL`,
     * `TIER_2_SINGLE_SWAP`, single-gauge fixed modes, or `TIER_3_HIDDEN`) by measuring available
     * horizontal and vertical space inside `visibleArea` while honoring all 4 `TelemetrySlotMode` states.
     */
    private fun syncAutoTelemetrySlotLayout() {
        val topGaugeView = autoTelemetryGaugeView ?: return
        val bottomAltView = autoAltimeterGaugeView
        val hudActive = completedTripSummary == null && !isRouteOverviewMode
        if (!hudActive) {
            currentTelemetryPodTier = AutoTelemetryPodTier.TIER_3_HIDDEN
            topGaugeView.configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                forcedGaugeFace = null,
                tapToSwapEnabled = false
            )
            topGaugeView.visibility = View.GONE
            bottomAltView?.configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                tapToSwapEnabled = false
            )
            bottomAltView?.visibility = View.GONE
            return
        }
        val density = viewportMetrics.surfaceDensity.coerceAtLeast(1f)
        val availableRowW = bottomHudBarRow?.width?.takeIf { it > 0 }
            ?: viewportMetrics.visibleRect.width().takeIf { it > 0 }
            ?: surfaceWidth
        val availableVisibleH = viewportMetrics.visibleRect.height().takeIf { it > 0 }
            ?: surfaceHeight
        val bottomLeftW = bottomLeftContainer?.let { if (it.width > 0) it.width else it.measuredWidth }
            ?.takeIf { it > 0 }
            ?: (176f * density).roundToInt()
        val speedLimitW = hudGaugeView?.let { if (it.width > 0) it.width else it.measuredWidth }
            ?.takeIf { it > 0 }
            ?: ((HudSpeedRadarGaugeView.STANDARD_TILE_WIDTH_DP * 2f + HudSpeedRadarGaugeView.STANDARD_TILE_GAP_DP) * density).roundToInt()
        val currentSettings = RadarAppState.settings.value
        val tier = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = currentSettings.telemetrySlotMode,
            showOnAndroidAuto = currentSettings.showTelemetryGaugeOnAuto,
            isCompactLowDpi = viewportMetrics.isCompactLowDpi,
            availableBottomRowWidthPx = availableRowW,
            bottomLeftWidthPx = bottomLeftW,
            speedLimitWidthPx = speedLimitW,
            availableVisibleHeightPx = availableVisibleH,
            density = density
        )
        currentTelemetryPodTier = tier
        when (tier) {
            AutoTelemetryPodTier.TIER_1_DUAL -> {
                // Two-row pod: Top row [SPEED | LIMIT | Circular G-Force],
                // Bottom row [Wide Altimeter Graph | R8 LIVE / NO R8 pill]. Tap-to-swap disabled.
                topGaugeView.setCompactScaledMode(false)
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_CIRCULAR_G_FORCE,
                    forcedGaugeFace = ActiveTelemetryGauge.G_FORCE,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.VISIBLE

                bottomAltView?.setCompactScaledMode(false)
                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.VISIBLE
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_SWAP -> {
                // Medium screen in Both mode: 1 shared tap-to-swap slot beside SPEED / LIMIT.
                topGaugeView.setCompactScaledMode(viewportMetrics.isCompactLowDpi)
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                    forcedGaugeFace = null,
                    tapToSwapEnabled = true
                )
                topGaugeView.visibility = View.VISIBLE

                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.GONE
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_G_FORCE -> {
                topGaugeView.setCompactScaledMode(viewportMetrics.isCompactLowDpi)
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_CIRCULAR_G_FORCE,
                    forcedGaugeFace = ActiveTelemetryGauge.G_FORCE,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.VISIBLE

                bottomAltView?.visibility = View.GONE
            }
            AutoTelemetryPodTier.TIER_2_SINGLE_FIXED_ALTIMETER -> {
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                    forcedGaugeFace = null,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.GONE

                bottomAltView?.setCompactScaledMode(viewportMetrics.isCompactLowDpi)
                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.VISIBLE
            }
            AutoTelemetryPodTier.TIER_3_HIDDEN -> {
                topGaugeView.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.COMPACT_TILE,
                    forcedGaugeFace = null,
                    tapToSwapEnabled = false
                )
                topGaugeView.visibility = View.GONE

                bottomAltView?.configureDisplayRole(
                    mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                    forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                    tapToSwapEnabled = false
                )
                bottomAltView?.visibility = View.GONE
            }
        }
    }

    private fun isTopHotspotBannerActive(): Boolean {
        return hotspotCountdownAlertView?.visibility == View.VISIBLE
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
            var p: android.view.ViewParent? = view.parent
            while (p is View) {
                if ((p as View).visibility != View.VISIBLE) return null
                p = p.parent
            }
            view.getLocationInWindow(viewLoc)
            var left = (viewLoc[0] - mapLoc[0]).toFloat()
            var top = (viewLoc[1] - mapLoc[1]).toFloat()
            if (viewLoc[0] == 0 && viewLoc[1] == 0 && (view.left != 0 || view.top != 0 || view.parent is View)) {
                var cur: View? = view
                var accX = 0f
                var accY = 0f
                while (cur != null && cur !== map) {
                    accX += cur.left - cur.scrollX
                    accY += cur.top - cur.scrollY
                    cur = cur.parent as? View
                }
                left = accX
                top = accY
            }
            return RectF(left, top, left + view.width, top + view.height)
        }

        val topBarRect = boundsInMap(topMergedRowView)
        val bottomLeftRect = boundsInMap(bottomLeftContainer)
        val bottomCompactTickerRect = boundsInMap(compactBottomTickerText)
        val bottomRightRect = boundsInMap(hudContainer)
        val rightRailRect = boundsInMap(rightActionRailView)
        val hotspotRect = boundsInMap(hotspotCountdownAlertView)
        val alertRect = boundsInMap(topRightAlertView)
        val topLeftWazeRect = boundsInMap(topLeftWazeHazardView)
        val summaryRect = boundsInMap(tripSummaryOverlay)

        val metrics = recomputeViewportMetrics()
        val density = metrics.surfaceDensity
        val rawRects = listOfNotNull(
            topBarRect,
            bottomLeftRect,
            bottomCompactTickerRect,
            bottomRightRect,
            rightRailRect,
            hotspotRect,
            alertRect,
            topLeftWazeRect,
            summaryRect
        )
        val exclusionRects = computeHudExclusionRects(rawRects, padPx = 6f * density)
        val badgesChanged = zoneBadgeOverlay.updateExclusionRects(exclusionRects)
        vectorLabelOverlay?.updateHudExclusionRects(exclusionRects)

        val topOccupiedPx = topBarRect?.bottom?.roundToInt()?.coerceAtLeast(0) ?: 0
        val bottomOccupiedPx = listOfNotNull(bottomLeftRect, bottomRightRect)
            .maxOfOrNull { (mapH - it.top).roundToInt().coerceAtLeast(0) }
            ?: 0
        val rightOccupiedPx = rightRailRect?.let { (mapW - it.left).roundToInt().coerceAtLeast(0) } ?: 0
        val isStationary = metrics.isStationarySpeedMph(
            resolveLiveVehicleSpeedMph(RadarAppState.currentLocation.value)
        )
        lastCameraStationaryState = isStationary
        val focal = metrics.computeCameraFocalOffset(
            topOccupiedPx = topOccupiedPx,
            bottomOccupiedPx = bottomOccupiedPx,
            leftOccupiedPx = 0,
            rightOccupiedPx = rightOccupiedPx,
            isOverviewOrSummary = isRouteOverviewMode || completedTripSummary != null,
            isStationary = isStationary
        )
        val offsetChanged = focal.offsetX != lastCameraSafeOffsetX || focal.offsetY != lastCameraSafeOffsetY
        if (offsetChanged) {
            lastCameraSafeOffsetX = focal.offsetX
            lastCameraSafeOffsetY = focal.offsetY
            map.setMapCenterOffset(focal.offsetX, focal.offsetY)
        }
        if (badgesChanged || offsetChanged) {
            map.invalidate()
        }
    }

    private fun hitTestViewBounds(
        view: View?,
        screenX: Float,
        screenY: Float,
        padDp: Float = 10f
    ): Boolean {
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return false
        }
        var parentView: android.view.ViewParent? = view.parent
        while (parentView is View) {
            if ((parentView as View).visibility != View.VISIBLE) return false
            parentView = parentView.parent
        }
        val density = carContext.resources.displayMetrics.density
        val pad = padDp * density
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        var left = loc[0].toFloat()
        var top = loc[1].toFloat()
        if (left == 0f && top == 0f && (view.left != 0 || view.top != 0 || view.parent is View)) {
            var cur: View? = view
            var accX = 0f
            var accY = 0f
            while (cur != null) {
                accX += cur.left - cur.scrollX
                accY += cur.top - cur.scrollY
                cur = cur.parent as? View
            }
            left = accX
            top = accY
        }
        return screenX in (left - pad)..(left + view.width + pad) &&
            screenY in (top - pad)..(top + view.height + pad)
    }

    override fun onClick(x: Float, y: Float) {
        if (completedTripSummary != null) {
            val summaryCard = tripSummaryOverlay
            if (summaryCard != null && summaryCard.hitTest(x, y)) {
                if (RadarAppState.isSimulationLoopActive.value) {
                    handleDismissTripSummary()
                    return
                }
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
        if (turnManeuverView?.hitTestEndTripButton(x, y) == true) {
            if (RadarAppState.isSimulationLoopActive.value) {
                CarToast.makeText(
                    carContext,
                    "Simulation loop active — stop in Diagnostics tab",
                    CarToast.LENGTH_SHORT
                ).show()
                return
            }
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
        if (fasterRoutePromptView?.hitTest(x, y) == true) {
            if (RadarAppState.isSimulationLoopActive.value) return
            RadarAppState.requestAcceptFasterRouteOffer()
            updateFasterRoutePromptOverlay()
            return
        }
        if (hitTestViewBounds(quickReportButton, x, y, padDp = 10f) || quickReportButton?.hitTest(x, y) == true) {
            showIncidentReportOverlay()
            return
        }
        if (detectorStatusPillView?.hitTest(x, y) == true) {
            if (unidenState !is UnidenConnectionState.Connected) {
                if (!RadarAppState.serviceRunning.value) {
                    runCatching { RadarForegroundService.start(carContext.applicationContext) }
                }
                manualBleScanFeedbackUntilMs = System.currentTimeMillis() + 8_000L
                RadarAppState.startBleScan()
                updateHudOverlay()
                CarToast.makeText(
                    carContext,
                    "Scanning for ${DetectorStatusPillView.normalizeDetectorShortName(detectorShortName)}...",
                    CarToast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (currentTelemetryPodTier == AutoTelemetryPodTier.TIER_2_SINGLE_SWAP &&
            telemetryGaugeState.slotMode == TelemetrySlotMode.BOTH &&
            autoTelemetryGaugeView?.hitTest(x, y) == true
        ) {
            // Single-purpose Android Auto tap strictly swaps between G-Force and Altimeter in Tier 2 Both mode.
            // Strictly disabled in Tier 1 dual display, Tier 3 hidden state, single-gauge modes, and None.
            val nextGauge = RadarAppState.swapActiveTelemetryGaugeIfBoth()
            if (nextGauge != null) {
                telemetryGaugeState = RadarAppState.telemetryGaugeState.value
                screenScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        SettingsStore(carContext.applicationContext).saveActiveTelemetryGauge(nextGauge)
                    }
                }
                updateHudOverlay()
                CarToast.makeText(
                    carContext,
                    "Switched to ${nextGauge.label}",
                    CarToast.LENGTH_SHORT
                ).show()
            }
            return
        }
        if (riskCircleBadgeView?.hitTest(x, y) == true || hitTestViewBounds(riskCircleBadgeView, x, y, padDp = 10f)) {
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
                if (RadarAppState.isSimulationLoopActive.value) {
                    CarToast.makeText(
                        carContext,
                        "Route search locked during simulation loop",
                        CarToast.LENGTH_SHORT
                    ).show()
                    return
                }
                screenManager.push(DestinationSearchScreen(carContext))
                return
            }
            RightRailAction.SMART_CONTEXT -> {
                if (RadarAppState.activeDestination.value != null && completedTripSummary == null) {
                    if (RadarAppState.isSimulationLoopActive.value) {
                        CarToast.makeText(
                            carContext,
                            "Detour locked during simulation loop",
                            CarToast.LENGTH_SHORT
                        ).show()
                        return
                    }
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
        val radarAlertCard = topRightAlertView
        if (radarAlertCard != null &&
            radarAlertCard.visibility == View.VISIBLE &&
            hitTestViewBounds(radarAlertCard, x, y, padDp = 0f)
        ) {
            val nowMs = System.currentTimeMillis()
            val radarId = activeRadar?.id ?: activeTrackedBogeys.firstOrNull()?.alertId ?: "radar_primary"
            val deadline = RadarAppState.muteAlertOnTap(alertId = radarId, isRadar = true, nowMs = nowMs)
            val mutedSecs = (((deadline - nowMs) + 999L) / 1000L).toInt().coerceIn(1, 30)
            CarToast.makeText(carContext, "Radar muted for ${mutedSecs}s", CarToast.LENGTH_SHORT).show()
            updateTopRightAlertOverlay()
            updateHudOverlay()
            invalidateTemplateIfChanged()
            return
        }
        val wazeCard = topLeftWazeHazardView
        if (wazeCard != null &&
            wazeCard.visibility == View.VISIBLE &&
            hitTestViewBounds(wazeCard, x, y, padDp = 12f)
        ) {
            handleAlertBannerTap()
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

    private fun resolveMaxMapZoom(): Double =
        if (RadarAppState.settings.value.mapViewTheme == MapViewTheme.SATELLITE) {
            SpeedAutoZoomController.SATELLITE_MAX_ZOOM
        } else {
            19.0
        }

    internal fun handleMapScale(scaleFactor: Float) {
        if (scaleFactor <= 0f || scaleFactor == 1f) return
        speedAutoZoomController.pauseForManualZoom()
        val delta = kotlin.math.ln(scaleFactor.toDouble()) / kotlin.math.ln(2.0)
        val baseZoom = osmMapView?.zoomLevelDouble ?: currentZoomLevel
        val targetZoom = (baseZoom + delta).coerceIn(3.0, resolveMaxMapZoom())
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
        val targetZoom = (baseZoom + 1.0).coerceIn(3.0, resolveMaxMapZoom())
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
        val targetZoom = (baseZoom - 1.0).coerceIn(3.0, resolveMaxMapZoom())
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
        val currentSettings = RadarAppState.settings.value
        if (currentSettings.speedAutoZoomEnabled) {
            val resumedZoom = speedAutoZoomController.computeNextZoom(
                rawSpeedMph = resolveLiveVehicleSpeedMph(loc),
                enabled = true,
                distanceToNextTurnMeters = navStepPreview?.distanceMeters,
                force = true,
                isSatelliteMode = currentSettings.mapViewTheme == MapViewTheme.SATELLITE,
                zoomOffset = viewportMetrics.zoomOffset,
                isCompactLowDpi = viewportMetrics.isCompactLowDpi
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
            val speedMps = resolveLiveVehicleSpeedMph(loc) / 2.23693629
            val heading = smoothedHeadingDeg
                ?: if (speedMps >= HeadingSmoother.STOP_LOCK_MPS) (loc?.takeIf { it.hasBearing() }?.bearing ?: 0f) else 0f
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
            val speedMps = resolveLiveVehicleSpeedMph(loc) / 2.23693629
            val heading = smoothedHeadingDeg
                ?: if (speedMps >= HeadingSmoother.STOP_LOCK_MPS) (loc?.takeIf { it.hasBearing() }?.bearing ?: 0f) else 0f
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

    private fun resolveLiveVehicleSpeedMph(location: Location?): Double = when {
        speedMph > 0.0 -> speedMph
        RadarAppState.currentSpeedMph.value > 0.0 -> RadarAppState.currentSpeedMph.value
        location != null && location.hasSpeed() && location.speed > 0f -> location.speed * 2.23693629
        else -> 0.0
    }

    private fun resolveLiveMysteryAlertActive(): Boolean =
        MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
            activeRadarAlert = RadarAppState.activeRadarAlert.value,
            bandDashboard = RadarAppState.bandDashboardState.value,
            sabreAlerts = RadarAppState.filteredSabreAlerts.value,
            activeThreatUiState = activeThreatUiState
        )

    private fun buildVehicleAvatarRenderKey(location: Location? = RadarAppState.currentLocation.value): VehicleAvatarRenderKey {
        val currentSettings = RadarAppState.settings.value
        val appearance = currentSettings.toVehicleAvatarAppearance()
        val topDown = appearance.isConvertibleTopDown(RadarAppState.ambientWeather.value)
        val headlightsOn = resolveVehicleHeadlightsOn(location)
        val mysteryFrame = MysteryAnimationFrame.resolve(
            appearance = appearance,
            speedMph = resolveLiveVehicleSpeedMph(location),
            hasLiveBogeyOrPoliceAlert = resolveLiveMysteryAlertActive(),
            headlightsOn = headlightsOn,
            rawPhaseTick = mysteryAnimationPhaseTick,
            isPreviewCard = false
        )
        val activeScale = RadarAppState.activeVehicleProfile.value.effectiveMapIconScale()
        val scaledAvatarSizePx = viewportMetrics.resolveVehicleAvatarSizePx(activeScale)
        return VehicleAvatarRenderKey(
            headlightsOn = headlightsOn,
            appearance = appearance,
            convertibleTopDown = topDown,
            isDeadReckoning = deadReckoningState.isActive,
            mysteryAnimationFrame = mysteryFrame,
            avatarSizePx = scaledAvatarSizePx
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
            marker.icon = MachEVehicleDrawable.createWithPixelSize(
                context = carContext,
                sizePx = desiredKey.avatarSizePx,
                headlightsOn = desiredKey.headlightsOn,
                model = desiredKey.appearance.model,
                paintColor = desiredKey.appearance.effectivePaintColor,
                stripeStyle = desiredKey.appearance.effectiveStripeStyle,
                isDeadReckoning = desiredKey.isDeadReckoning,
                appearance = desiredKey.appearance,
                convertibleTopDown = desiredKey.convertibleTopDown,
                mysteryAnimationFrame = desiredKey.mysteryAnimationFrame,
                normalizePadding = true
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
        val activePlan = if (isRouteOverviewMode) {
            null
        } else {
            routeAlternatives.getOrNull(selectedRouteIndex.coerceIn(0, (routeAlternatives.size - 1).coerceAtLeast(0)))
        }
        val normalizedCurrentRoad = currentRoadName
            ?.let { AddressDisplayFormatter.normalizeTriStateRoadName(it) }
            ?.takeIf { it.isNotBlank() }
            ?: currentRoadName
        val normalizedStep = if (isRouteOverviewMode) {
            null
        } else {
            navStepPreview?.let { rawStep ->
                rawStep.copy(
                    instruction = AddressDisplayFormatter.normalizeNavigationInstruction(rawStep.instruction)
                        .ifBlank { rawStep.instruction },
                    roadName = AddressDisplayFormatter.normalizeTriStateRoadName(rawStep.roadName)
                        .ifBlank { rawStep.roadName },
                    nextStep = rawStep.nextStep?.let { next ->
                        next.copy(
                            instruction = AddressDisplayFormatter.normalizeNavigationInstruction(next.instruction)
                                .ifBlank { next.instruction },
                            roadName = AddressDisplayFormatter.normalizeTriStateRoadName(next.roadName)
                                .ifBlank { next.roadName }
                        )
                    }
                )
            }
        }
        clusterNavController.syncState(
            mode = currentSettings.clusterTbtMode,
            destination = if (isRouteOverviewMode) null else RadarAppState.activeDestination.value,
            step = normalizedStep,
            currentRoadName = normalizedCurrentRoad,
            currentSpeedMps = speedMps,
            drivingEnvironmentMode = drivingEnvironmentMode,
            isTripCompleted = completedTripSummary != null || RadarAppState.tripCompleted.value,
            isHandedOffToExternalNav = RadarAppState.clusterHandedOffToExternalNav.value,
            highwayAdvanceMiles = maxOf(3.0f, currentSettings.tbtHighwayAdvanceMiles),
            surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet,
            forceUpdate = forceUpdate,
            telemetryMode = currentSettings.clusterTelemetryMode,
            activeVehicleProfile = RadarAppState.activeVehicleProfile.value,
            connectedVehicleIdentity = RadarAppState.connectedVehicleIdentity.value,
            activeRoutePlan = activePlan,
            useMetricUnits = currentSettings.useMetricUnits
        )
    }

    private fun handleClusterStopNavigation() {
        if (RadarAppState.isSimulationLoopActive.value ||
            RadarAppState.clusterHandedOffToExternalNav.value
        ) {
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

    private fun smoothAvatarCoordinate(rawPoint: LatLngPoint, speedMph: Double): LatLngPoint {
        val prev = interpolatedAvatarPoint
        if (prev == null) {
            interpolatedAvatarPoint = rawPoint
            return rawPoint
        }
        val jumpMeters = AheadFilter.haversineMeters(prev, rawPoint)
        val next = when {
            !jumpMeters.isFinite() || jumpMeters > 120.0 -> {
                lastLiveTrailAnchorPoint = null
                rawPoint
            }
            // Suppress parked/idle GPS wander (< 2.2 m below 3 mph) to eliminate avatar micro-shake
            speedMph < SpeedAutoZoomController.STATIONARY_SPEED_THRESHOLD_MPH && jumpMeters < 2.2 -> prev
            else -> {
                val alpha = when {
                    jumpMeters >= 20.0 -> 0.82
                    speedMph >= 25.0 -> 0.78
                    else -> 0.65
                }
                LatLngPoint(
                    lat = prev.lat + (rawPoint.lat - prev.lat) * alpha,
                    lng = prev.lng + (rawPoint.lng - prev.lng) * alpha
                )
            }
        }
        interpolatedAvatarPoint = next
        return next
    }

    private fun updateVehiclePosition(location: Location) {
        val map = osmMapView ?: return
        val effectiveMph = if (location.hasSpeed()) {
            location.speed * 2.23693629
        } else {
            speedMph
        }
        val rawPoint = LatLngPoint(location.latitude, location.longitude)
        val smoothPoint = smoothAvatarCoordinate(rawPoint, effectiveMph)
        val geo = GeoPoint(smoothPoint.lat, smoothPoint.lng)
        val marker = vehicleMarker ?: PixelSnappedVehicleMarker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            val initialKey = buildVehicleAvatarRenderKey(location)
            lastVehicleAvatarKey = initialKey
            icon = MachEVehicleDrawable.createWithPixelSize(
                context = carContext,
                sizePx = initialKey.avatarSizePx,
                headlightsOn = initialKey.headlightsOn,
                model = initialKey.appearance.model,
                paintColor = initialKey.appearance.effectivePaintColor,
                stripeStyle = initialKey.appearance.effectiveStripeStyle,
                isDeadReckoning = initialKey.isDeadReckoning,
                appearance = initialKey.appearance,
                convertibleTopDown = initialKey.convertibleTopDown,
                mysteryAnimationFrame = initialKey.mysteryAnimationFrame,
                normalizePadding = true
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
                    rawPoint
                )
                if (movedMeters >= 5.0) {
                    AheadFilter.bearingDegrees(
                        LatLngPoint(prevGeo.latitude, prevGeo.longitude),
                        rawPoint
                    ).toFloat()
                } else {
                    null
                }
            }
            else -> null
        }
        lastFixGeoPoint = GeoPoint(rawPoint.lat, rawPoint.lng)

        if (derivedBearing != null) {
            headingSession.update(targetDeg = derivedBearing, speedMps = speedMps)
        } else if (speedMps < HeadingSmoother.STOP_LOCK_MPS) {
            headingSession.currentHeadingDeg?.let { lockedHeading ->
                headingSession.update(targetDeg = lockedHeading, speedMps = speedMps)
            }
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
            // Hold last valid moving bearing strictly below 3 mph (zero stationary icon shake)
            val displayBearing = smoothedHeadingDeg
                ?: if (speedMps >= HeadingSmoother.STOP_LOCK_MPS) (derivedBearing ?: 0f) else 0f
            marker.rotation = -displayBearing
        }

        val isDeadReckonedFix = deadReckoningState.isActive ||
            location.provider == com.example.service.TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING

        // Auto-dismiss stale GPS SIGNAL LOST banner immediately when valid GNSS lock (< 20m) and movement (> 3 mph) resume
        if (!isDeadReckonedFix &&
            (gpsLossMuteState.isGpsLost || gpsLossMuteState.shouldPromptSaveZone || gpsLossMuteState.isMutedForGpsLoss) &&
            com.example.service.GpsSignalLossMonitor.shouldAutoDismissGpsLoss(location, effectiveMph)
        ) {
            gpsLossMuteState = GpsLossMuteState()
            RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
            updateDrivingSessionOverlay()
            updateHudOverlay()
        }

        if (isDeadReckonedFix) {
            lastLiveTrailAnchorPoint = null
        } else if (effectiveMph >= com.example.service.RouteBreadcrumbRepository.MIN_RECORD_SPEED_MPH) {
            val prevTrailAnchor = lastLiveTrailAnchorPoint
            if (prevTrailAnchor == null || AheadFilter.haversineMeters(prevTrailAnchor, smoothPoint) > CarMapOverlayRenderer.CHAIN_CONNECT_MAX_METERS) {
                lastLiveTrailAnchorPoint = smoothPoint
            }
        }
        updateLiveBreadcrumbTailForPoint(map, smoothPoint)
        overlayRenderer.renderDeadReckoningPreview(
            map = map,
            previewPoints = deadReckoningPreviewPath,
            isDeadReckoningActive = completedTripSummary == null && deadReckoningState.isActive,
            density = carContext.resources.displayMetrics.density
        )
        bringVehicleMarkerToFront(map, marker)
        val isStationaryNow = viewportMetrics.isStationarySpeedMph(effectiveMph)
        if (lastCameraStationaryState != isStationaryNow) {
            syncHudSafeZones()
        }
        if (!isMapPanned && !isInPanMode && !isRouteOverviewMode && completedTripSummary == null) {
            val currentSettings = RadarAppState.settings.value
            if (currentSettings.speedAutoZoomEnabled) {
                val nextZoom = speedAutoZoomController.computeNextZoom(
                    rawSpeedMph = effectiveMph,
                    enabled = true,
                    distanceToNextTurnMeters = navStepPreview?.distanceMeters,
                    isSatelliteMode = currentSettings.mapViewTheme == MapViewTheme.SATELLITE,
                    zoomOffset = viewportMetrics.zoomOffset,
                    isCompactLowDpi = viewportMetrics.isCompactLowDpi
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
                    smoothPoint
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
        val locPt = smoothPoint
        val activeHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: derivedBearing?.toDouble()
            ?: location.takeIf { it.hasBearing() }?.bearing?.toDouble()
        vectorLabelOverlay?.updateVehicleAvatarExclusion(
            location = locPt,
            radiusDp = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
        )
        vectorLabelOverlay?.updateFallbackRouteLabels(
            currentRoadName = RadarAppState.currentRoadName.value?.let {
                AddressDisplayFormatter.normalizeTriStateRoadName(it).ifBlank { it }
            },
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
        renderTrafficCameras()
        // Throttled (never debounced or canceled) heatmap viewport refreshes during continuous GPS motion
        heatmapOverlay.notifyViewportOrLocationMoved(map)
        sabreHeatmapOverlay.notifyViewportOrLocationMoved(map)
        updateTopCornerBadges()
        updateHudOverlay()
        syncClusterNavigation(speedMpsOverride = speedMps.toDouble())
        map.invalidate()
    }

    private fun ensurePersistentHeatmapLayersAttached(
        mapOverride: MapView? = null,
        notifyViewportMoved: Boolean = false
    ) {
        val map = mapOverride ?: osmMapView ?: return
        if (completedTripSummary != null) return
        val settings = RadarAppState.settings.value
        var reordered = false
        if (settings.showHeatmapLayer && heatmapTileProvider.hasData()) {
            heatmapOverlay.isEnabled = true
            if (!map.overlays.contains(heatmapOverlay)) {
                map.overlays.add(heatmapOverlay)
                reordered = true
            }
            if (notifyViewportMoved) {
                heatmapOverlay.notifyViewportOrLocationMoved(map)
            }
        }
        if (settings.showSabreHeatmapLayer && sabreHeatmapTileProvider.hasData()) {
            sabreHeatmapOverlay.isEnabled = true
            if (!map.overlays.contains(sabreHeatmapOverlay)) {
                map.overlays.add(sabreHeatmapOverlay)
                reordered = true
            }
            if (notifyViewportMoved) {
                sabreHeatmapOverlay.notifyViewportOrLocationMoved(map)
            }
        }
        if (reordered) {
            enforceOverlayLayerStack(map, vehicleMarker)
            map.postInvalidate()
        }
    }

    private fun appendLiveRadarAlertToHeatmap(alert: UnidenAlert) {
        if (alert.isMuted || alert.isGhostTail) return
        val loc = RadarAppState.currentLocation.value ?: return
        if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) return
        val bucketLat = kotlin.math.round(loc.latitude * 2000.0).toLong()
        val bucketLng = kotlin.math.round(loc.longitude * 2000.0).toLong()
        val liveEncounter = AlertEncounter(
            id = "live_rf_${alert.band.name}_${bucketLat}_$bucketLng",
            lat = loc.latitude,
            lng = loc.longitude,
            bearingDeg = smoothedHeadingDeg?.toDouble() ?: loc.takeIf { it.hasBearing() }?.bearing?.toDouble(),
            roadName = currentRoadName.orEmpty(),
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            initialBars = alert.signalBars.coerceAtLeast(1),
            peakBars = alert.signalBars.coerceAtLeast(1),
            isInstantOn = alert.isInstantOnHit,
            direction = alert.direction,
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            sabreCorroborated = alert.isCorrelatedThreat
        )
        if (heatmapTileProvider.appendLiveEncounters(listOf(liveEncounter))) {
            val map = osmMapView
            if (map != null && completedTripSummary == null && RadarAppState.settings.value.showHeatmapLayer) {
                heatmapOverlay.isEnabled = true
                if (!map.overlays.contains(heatmapOverlay)) {
                    map.overlays.add(heatmapOverlay)
                    enforceOverlayLayerStack(map, vehicleMarker)
                }
                heatmapOverlay.invalidateTiles(map)
            }
        }
    }

    private fun appendLiveSabreAlertsToHeatmap(alerts: List<RoadAlert>) {
        if (alerts.isEmpty()) return
        val liveHistorical = alerts.mapNotNull { alert ->
            if (!alert.lat.isFinite() || !alert.lng.isFinite()) return@mapNotNull null
            val isTrap = alert.type == SabreAlertType.POLICE ||
                alert.type == SabreAlertType.SPEED_TRAP ||
                alert.type == SabreAlertType.CAMERA
            if (!isTrap) return@mapNotNull null
            val tsMs = if (alert.timestampSec > 0L) alert.timestampSec * 1_000L else System.currentTimeMillis()
            SabreHistoricalAlert(
                id = "live_sabre_${alert.id}",
                lat = alert.lat,
                lng = alert.lng,
                type = alert.type,
                roadName = alert.roadName,
                description = alert.description,
                hitCount = 1,
                totalConfidenceThumbs = alert.confidenceThumbs.coerceAtLeast(1),
                firstSeenMs = tsMs,
                lastSeenMs = tsMs
            )
        }
        if (liveHistorical.isEmpty()) return
        if (sabreHeatmapTileProvider.appendLiveSabreAlerts(liveHistorical)) {
            val map = osmMapView
            if (map != null && completedTripSummary == null && RadarAppState.settings.value.showSabreHeatmapLayer) {
                sabreHeatmapOverlay.isEnabled = true
                if (!map.overlays.contains(sabreHeatmapOverlay)) {
                    map.overlays.add(sabreHeatmapOverlay)
                    enforceOverlayLayerStack(map, vehicleMarker)
                }
                sabreHeatmapOverlay.invalidateTiles(map)
            }
        }
    }

    private fun bringVehicleMarkerToFront(map: MapView, marker: Marker? = vehicleMarker) {
        ensurePersistentHeatmapLayersAttached(mapOverride = map, notifyViewportMoved = false)
        enforceOverlayLayerStack(map, marker)
    }

    private fun enforceOverlayLayerStack(map: MapView, marker: Marker? = vehicleMarker) {
        val overlays = map.overlays
        if (zoneBadgeOverlay.currentBadges().isNotEmpty() && !overlays.contains(zoneBadgeOverlay)) {
            overlays.add(zoneBadgeOverlay)
        }
        if (marker != null && !overlays.contains(marker)) {
            overlays.add(marker)
        }
        if (isRouteOverviewMode && routeOverviewPillMarkers.isNotEmpty()) {
            routeOverviewPillMarkers.forEach { pillMarker ->
                if (!overlays.contains(pillMarker)) {
                    overlays.add(pillMarker)
                }
            }
        }
        val activeRoutePolylines = buildList<Overlay> {
            addAll(overlayRenderer.routeOverlayList())
            routeOverviewMapOverlays.forEach { ov ->
                if (ov is Polyline) add(ov)
            }
        }
        CarMapOverlayRenderer.enforcePersistentLayerOrder(
            overlays = overlays,
            vectorLabelOverlay = vectorLabelOverlay,
            labelTileOverlay = labelTileOverlay,
            weatherTileOverlay = weatherTileOverlay,
            trafficTileOverlay = trafficTileOverlay,
            incidentsTileOverlay = incidentsTileOverlay,
            rfHeatmapOverlay = heatmapOverlay,
            sabreHeatmapOverlay = sabreHeatmapOverlay,
            routeOverlays = activeRoutePolylines,
            zoneBadgeOverlay = zoneBadgeOverlay.takeIf { it.currentBadges().isNotEmpty() },
            vehicleMarker = marker,
            routeOverviewPillMarkers = if (isRouteOverviewMode) routeOverviewPillMarkers else emptyList()
        )
    }

    /**
     * Anchors the unified bottom HUD row (`REPORT + RISK + +0 min` on the left, bounded flex slot
     * in the center, and `SPEED / LIMIT / R8` card on the right) strictly inside `visibleArea` and
     * `stableArea` safe insets so action pills and status text can never overlap.
     */
    private fun buildBottomHudBarLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val bottomMarginPx = computeBottomSafeMarginPx(
            surfaceHeight = metrics.surfaceHeightPx,
            stableAreaBottom = metrics.stableRect.bottom,
            visibleAreaBottom = metrics.visibleRect.bottom,
            density = density
        )
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM
            setMargins(
                metrics.bottomLeftMarginPx,
                0,
                metrics.bottomRightMarginPx,
                bottomMarginPx
            )
        }
    }

    /**
     * Anchors the top HUD stack strictly within `visibleArea` safe insets (`visibleArea.left + 12.dp`
     * and `visibleArea.top + 8.dp`) so ultrawide side rails, Coolwalk docks, and portrait status bars
     * never clip the top navigation or alert overlays.
     */
    private fun buildTopRightStackLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val leftMarginPx = maxOf(metrics.visibleLeftInsetPx, metrics.safeLeftInsetPx) +
            (12f * density).roundToInt()
        // Strictly anchored to visibleArea.top + 8.dp (metrics.topContainerTopMarginPx)
        val topMarginPx = metrics.topContainerTopMarginPx.coerceAtLeast(0)
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setMargins(
                leftMarginPx,
                topMarginPx,
                metrics.topContainerRightMarginPx,
                (8f * density).roundToInt()
            )
        }
    }

    /**
     * Sizes the merged Navigation + Driving Session top bar from `AutoViewportMetrics`:
     * caps horizontal width cleanly on ultrawide displays (BMW E93 10.33" CIC, Lucid Air UX 3.0)
     * so banners never stretch horizontally, while keeping full usable width on 16:9 and portrait
     * and maintaining >= 8.dp horizontal clearance from `AutoRightActionRailView` on the far right.
     */
    private fun buildTopMergedRowLayoutParams(): LinearLayout.LayoutParams {
        val metrics = viewportMetrics
        val targetWidth = if (metrics.viewportClass == AutoViewportClass.ULTRAWIDE && metrics.surfaceWidthPx > 0) {
            metrics.topMergedBarMaxWidthPx
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        return LinearLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = if (metrics.viewportClass == AutoViewportClass.ULTRAWIDE) {
                Gravity.CENTER_HORIZONTAL
            } else {
                Gravity.START
            }
            marginEnd = metrics.computeSessionEndMarginFromRailPx(
                actionRailLeftPx = rightActionRailView?.left ?: 0,
                actionRailWidthPx = rightActionRailView?.width ?: 0
            )
        }
    }

    /**
     * Constrains the top-left Turn + `NEXT`/`THEN` + Waze Hazard stack column width to
     * `topLeftTurnColumnMaxWidthPx` so there is always at least a `16dp-24dp` clear map gap
     * between the top-left Turn column and top-right `SESSION` card on SYNC 4A displays.
     */
    private fun buildTopLeftTurnColumnLayoutParams(): LinearLayout.LayoutParams {
        val metrics = viewportMetrics
        val targetWidth = if (metrics.surfaceWidthPx > 0 && metrics.topLeftTurnColumnMaxWidthPx > 0) {
            metrics.topLeftTurnColumnMaxWidthPx
        } else {
            0
        }
        return LinearLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (targetWidth == 0) 1.0f else 0f
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
    }

    /**
     * Constrains the top-right `SESSION` Telemetry Card width to `topRightSessionCardMaxWidthPx`
     * so it sits cleanly on the top-right with at least `16dp-24dp` separation from the Turn Card.
     */
    private fun buildTopRightSessionCardLayoutParams(): LinearLayout.LayoutParams {
        val metrics = viewportMetrics
        val targetWidth = if (metrics.surfaceWidthPx > 0 && metrics.topRightSessionCardMaxWidthPx > 0) {
            metrics.topRightSessionCardMaxWidthPx
        } else {
            0
        }
        return LinearLayout.LayoutParams(
            targetWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (targetWidth == 0) 1.0f else 0f
        ).apply {
            gravity = Gravity.TOP or Gravity.END
        }
    }

    private fun buildTopAlertSubStackLayoutParams(): LinearLayout.LayoutParams {
        val metrics = viewportMetrics
        return LinearLayout.LayoutParams(
            metrics.threatBannerWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    /**
     * Pins the 3-button vertical action pill strictly to the right edge of `stableArea`, dynamically
     * anchored below the top-right `SESSION` card with a clean vertical gap.
     */
    private fun buildRightActionRailLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(
                0,
                computeDynamicTopClearancePx(
                    metrics = metrics,
                    baselineTopPx = metrics.rightRailTopOffsetPx,
                    forRightRailOnly = true
                ),
                metrics.rightRailRightMarginPx,
                0
            )
        }
    }

    /**
     * Anchors the right-side alert column (Multi-Bogey Radar Card + Hotspot Countdown) directly
     * below `DrivingSessionPanelView` (`SESSION`) and constrains its right edge strictly to
     * `right <= actionRail.left - 8.dp` so it never covers map buttons on [AutoRightActionRailView].
     */
    private fun buildRightAlertStackLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        return FrameLayout.LayoutParams(
            metrics.rightAlertMaxWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(
                metrics.topContainerLeftMarginPx,
                computeDynamicTopClearancePx(
                    metrics = metrics,
                    baselineTopPx = metrics.rightRailTopOffsetPx,
                    forRightRailOnly = true
                ),
                metrics.computeRightAlertRightMarginPx(rightActionRailView?.left ?: 0),
                0
            )
        }
    }

    /**
     * Positions the independent top-center transient overlay stack strictly below the live bottom
     * boundary of the top Navigation and Driving Session cards inside [transientOverlayLayer] so
     * Hotspot, Ka-band, radar alerts, and faster-route notices never overlap END TRIP or top cards.
     */
    private fun buildTopCenterTransientStackLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            setMargins(
                metrics.topContainerLeftMarginPx,
                computeDynamicTopClearancePx(metrics, metrics.transientBannerTopMarginPx),
                metrics.rightRailRightMarginPx + (64f * metrics.surfaceDensity).roundToInt(),
                0
            )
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
        syncDynamicTopClearance()
    }

    private fun buildFasterRoutePromptLayoutParams(): LinearLayout.LayoutParams {
        val metrics = viewportMetrics
        return LinearLayout.LayoutParams(
            metrics.fasterRoutePromptWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (6f * metrics.surfaceDensity).roundToInt()
        }
    }

    /**
     * Positions the large-target Sabre / Waze incident reporting overlay anchored near the
     * lower-left corner strictly inside `visibleArea` safe insets with zero clipping.
     */
    private fun buildIncidentReportOverlayLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        val defaultPad = (16f * metrics.surfaceDensity).roundToInt()
        return FrameLayout.LayoutParams(
            metrics.incidentOverlayWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(
                metrics.bottomLeftMarginPx,
                defaultPad,
                metrics.bottomRightMarginPx,
                metrics.bottomSafeMarginPx
            )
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

    private fun resolveEffectiveActiveNavigationState(): ActiveNavigationState {
        val stateFromFlow = RadarAppState.activeNavigationState.value
        activeNavigationState = stateFromFlow
        if (stateFromFlow.isActive) return stateFromFlow

        val activeDest = RadarAppState.activeDestination.value
        val step = navStepPreview
        if (activeDest != null && step != null && TurnManeuverHudView.shouldShowForActiveRoute(step)) {
            return ActiveNavigationState.fromPreviewAndPlan(
                destination = activeDest,
                plan = RadarAppState.activeRoutePlan.value,
                stepIndex = RadarAppState.activeRouteStepIndex.value,
                preview = step,
                currentRoad = currentRoadName
                    ?.let { AddressDisplayFormatter.normalizeTriStateRoadName(it).ifBlank { it } }
                    ?: AddressDisplayFormatter.normalizeTriStateRoadName(step.roadName).ifBlank { step.roadName }
            )
        }
        return stateFromFlow
    }

    private fun updateTurnManeuverOverlay() {
        val stack = topLeftTurnStackView
        val card = turnManeuverView ?: return
        if (completedTripSummary != null || isRouteOverviewMode) {
            if (stack != null) {
                stack.hideAll()
            } else {
                card.visibility = View.GONE
                secondaryTurnPreviewView?.visibility = View.GONE
                thenTurnPreviewView?.visibility = View.GONE
            }
            topRightContainer?.post { syncDynamicTopClearance() }
            return
        }

        val currentSettings = RadarAppState.settings.value
        val isNight = resolveOverlayIsNight()
        val loc = RadarAppState.currentLocation.value
        val bearingDeg = smoothedHeadingDeg?.toDouble()
            ?: loc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val effectiveNavState = resolveEffectiveActiveNavigationState()
        val fallbackRoad = currentRoadName?.takeIf { it.isNotBlank() }
            ?: freeDriveLocationInfo.streetName
        val cityStateLabel = freeDriveLocationInfo.formattedCityState()
        val altitudeMeters = loc?.takeIf { it.hasAltitude() }?.altitude
            ?: freeDriveLocationInfo.altitudeFeet?.let { it / 3.2808399 }
        val gpsAccuracyMeters = loc?.takeIf { it.hasAccuracy() }?.accuracy
        val weather = ambientWeatherSnapshot ?: RadarAppState.ambientWeather.value

        if (stack != null) {
            stack.applyViewportConstraints(
                metrics = viewportMetrics,
                measuredBottomControlsHeightPx = bottomLeftContainer?.height ?: 0
            )
            stack.bindActiveNavigationState(
                navState = effectiveNavState,
                isNight = isNight,
                bearingDeg = bearingDeg,
                fallbackCurrentRoadName = fallbackRoad,
                freeDriveCityState = cityStateLabel,
                altitudeMeters = altitudeMeters,
                gpsAccuracyMeters = gpsAccuracyMeters,
                ambientWeather = weather,
                useMetricUnits = currentSettings.useMetricUnits,
                highwayAdvanceMiles = currentSettings.tbtHighwayAdvanceMiles,
                surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet
            )
        } else {
            card.bindActiveNavigationState(
                navState = effectiveNavState,
                isNight = isNight,
                bearingDeg = bearingDeg,
                fallbackCurrentRoadName = fallbackRoad,
                freeDriveCityState = cityStateLabel,
                altitudeMeters = altitudeMeters,
                gpsAccuracyMeters = gpsAccuracyMeters,
                ambientWeather = weather,
                useMetricUnits = currentSettings.useMetricUnits,
                highwayAdvanceMiles = currentSettings.tbtHighwayAdvanceMiles,
                surfaceAdvanceFeet = currentSettings.tbtSurfaceAdvanceFeet
            )
            card.visibility = View.VISIBLE
        }
        topRightContainer?.post { syncDynamicTopClearance() }
    }

    private fun updateDrivingSessionOverlay() {
        val panel = drivingSessionPanelView ?: return
        val currentSettings = RadarAppState.settings.value
        val enabled = currentSettings.showDrivingSessionPanel
        if (completedTripSummary != null || isRouteOverviewMode || !enabled) {
            panel.visibility = View.GONE
            topRightContainer?.post { syncDynamicTopClearance() }
            return
        }
        val rawRoad = currentRoadName ?: navStepPreview?.roadName
        val normalizedRoad = rawRoad?.let {
            AddressDisplayFormatter.normalizeTriStateRoadName(it).ifBlank { it }
        }
        panel.updateSession(
            trip = activeTripTelemetry,
            isNight = resolveOverlayIsNight(),
            drivingMode = drivingEnvironmentMode,
            isFreeDrive = RadarAppState.activeDestination.value == null,
            freeDriveLocation = freeDriveLocationInfo,
            showAltitudeInStatusPill = currentSettings.showAltitudeInStatusPill,
            bearingDeg = smoothedHeadingDeg?.toDouble(),
            currentRoadName = normalizedRoad,
            gpsLossMuteState = gpsLossMuteState,
            activeRadarBand = activeRadar?.band,
            driverMode = driverMode,
            standaloneLockoutCue = activeStandaloneLockoutCue
        )
        panel.visibility = View.VISIBLE
        updateRightActionRail()
        topRightContainer?.post { syncDynamicTopClearance() }
    }

    private fun updateTopRightAlertOverlay(syncBottomTicker: Boolean = true) {
        val radarCard = topRightAlertView
        val wazeCard = topLeftWazeHazardView
        val hotspotCard = hotspotCountdownAlertView
        val stack = topLeftTurnStackView
        val wasHotspotActive = isTopHotspotBannerActive()
        val prevWazeKeys = activeTopLeftWazeKeys

        if (completedTripSummary != null || isRouteOverviewMode) {
            activeTopLeftWazeKeys = emptySet()
            stack?.setHazardAlertVisible(false)
            wazeCard?.visibility = View.GONE
            radarCard?.visibility = View.GONE
            hotspotCard?.visibility = View.GONE
            if (syncBottomTicker && (wasHotspotActive || prevWazeKeys.isNotEmpty())) {
                updateHudOverlay()
            }
            return
        }

        val isNight = resolveOverlayIsNight()

        // 1. Top-Left Waze / TomTom Hazard Slot (strictly below THEN — single home for Waze alerts)
        val crowdThreats = activeThreatUiState.rankedThreats.filter {
            !it.isRadar && !it.isHotspot && it.category != ActiveThreatCategory.HOTSPOT
        }
        val topCrowd = crowdThreats.firstOrNull()
        if (topCrowd != null && wazeCard != null) {
            val mutedSec = RadarAppState.remainingAlertMuteSeconds(topCrowd.id)
            val syncedCrowd = if (mutedSec != topCrowd.mutedRemainingSeconds) {
                topCrowd.copy(mutedRemainingSeconds = mutedSec, isSilent = topCrowd.isSilent || mutedSec > 0)
            } else {
                topCrowd
            }
            wazeCard.updateWazeThreat(
                threat = syncedCrowd,
                additionalCrowdCount = (crowdThreats.size - 1).coerceAtLeast(0),
                isNight = isNight,
                driverMode = driverMode
            )
            stack?.setHazardAlertVisible(true)
            val matchedRoadAlert = aheadAlerts.firstOrNull { it.id == syncedCrowd.id }
            val matchedIncident = trafficIncidents.firstOrNull { it.id == syncedCrowd.id }
            activeTopLeftWazeKeys = computeWazeCompositeKeys(
                alertId = syncedCrowd.id,
                alertType = syncedCrowd.sabreAlertType,
                lat = matchedRoadAlert?.lat ?: matchedIncident?.lat,
                lng = matchedRoadAlert?.lng ?: matchedIncident?.lng
            )
        } else {
            val fallbackBanner = activeTopRightBanner?.takeIf { !it.isRadar && it.isSabreAlert }
            if (fallbackBanner != null && wazeCard != null) {
                val mutedSec = RadarAppState.remainingAlertMuteSeconds(fallbackBanner.id)
                wazeCard.updateBanner(
                    banner = fallbackBanner,
                    isNight = isNight,
                    mutedRemainingSeconds = mutedSec,
                    driverMode = driverMode
                )
                stack?.setHazardAlertVisible(true)
                val matchedRoadAlert = aheadAlerts.firstOrNull { it.id == fallbackBanner.id }
                activeTopLeftWazeKeys = computeWazeCompositeKeys(
                    alertId = fallbackBanner.id,
                    alertType = fallbackBanner.sabreAlertType,
                    lat = matchedRoadAlert?.lat,
                    lng = matchedRoadAlert?.lng
                )
            } else {
                activeTopLeftWazeKeys = emptySet()
                stack?.setHazardAlertVisible(false)
                wazeCard?.visibility = View.GONE
            }
        }

        // 2. Right-Side Multi-Bogey Radar Alert Card (strictly GONE when disconnected or 0 bogeys)
        val isDetectorConnected = unidenState is UnidenConnectionState.Connected
        val liveBogeys: List<TrackedBogey> = when {
            !isDetectorConnected -> emptyList()
            activeTrackedBogeys.isNotEmpty() -> activeTrackedBogeys
            activeRadar != null -> {
                val r = activeRadar!!
                listOf(
                    TrackedBogey(
                        key = r.id,
                        alertId = r.id,
                        band = r.band,
                        frequencyGhz = r.frequencyGhz,
                        direction = r.direction,
                        signalBars = r.signalBars.coerceAtLeast(1),
                        maxBars = r.maxBars.coerceAtLeast(1),
                        status = if (r.isMuted) BogeyTelemetryStatus.LOCKED_OUT else BogeyTelemetryStatus.LIVE_THREAT,
                        isInstantOn = r.isInstantOnHit,
                        isCorrelatedThreat = r.isCorrelatedThreat
                    )
                )
            }
            else -> emptyList()
        }
        val primaryRadarId = activeRadar?.id ?: liveBogeys.firstOrNull()?.alertId.orEmpty()
        val radarMutedSec = maxOf(
            if (primaryRadarId.isNotEmpty()) RadarAppState.remainingAlertMuteSeconds(primaryRadarId) else 0,
            maxOf(
                RadarAppState.remainingInstantMuteSeconds(),
                RadarAppState.remainingManualMuteSeconds()
            )
        )
        radarCard?.updateRadarBogeys(
            isDetectorConnected = isDetectorConnected,
            activeBogeys = liveBogeys,
            isNight = isNight,
            supportsArrows = detectorSupportsArrows,
            detectorShortName = detectorShortName,
            isMuted = RadarAppState.r8Muted.value || radarMutedSec > 0,
            mutedRemainingSeconds = radarMutedSec,
            isGhostTail = activeRadar?.isGhostTail == true,
            ghostRemainingSec = activeRadar?.ghostTailRemainingSec ?: 0,
            driverMode = driverMode
        )

        // 3. Right-Side Silent Hotspot Countdown Coordination (full below SESSION when clear;
        //    compact single-row strip beneath Radar Card if vertical clearance allows; deferred if tight)
        if (hotspotCard != null) {
            val hotspot = activeHotspotAlert
            val radarVisible = radarCard?.visibility == View.VISIBLE
            val density = viewportMetrics.surfaceDensity.coerceAtLeast(1f)
            val radarStackTop = (rightAlertStackContainer?.layoutParams as? FrameLayout.LayoutParams)?.topMargin
                ?: viewportMetrics.rightRailTopOffsetPx
            val estimatedRadarBottom = if (radarVisible) {
                val h = radarCard?.height?.takeIf { it > 0 } ?: (96f * density).roundToInt()
                radarStackTop + h
            } else {
                0
            }
            val bottomPodTop = hudContainer?.let { pod ->
                val podLoc = IntArray(2)
                pod.getLocationInWindow(podLoc)
                podLoc[1].takeIf { it > 0 }
            } ?: if (surfaceHeight > 0) {
                surfaceHeight - viewportMetrics.bottomSafeMarginPx - (150f * density).roundToInt()
            } else {
                0
            }
            val placement = HotspotCountdownAlertView.resolveRightSidePlacement(
                hasActiveHotspot = hotspot != null,
                radarCardVisible = radarVisible,
                radarCardBottomPx = estimatedRadarBottom,
                bottomPodTopPx = bottomPodTop,
                density = density
            )
            when (placement) {
                HotspotRightSidePlacement.FULL_BELOW_SESSION -> {
                    (hotspotCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        if (lp.topMargin != 0) {
                            lp.topMargin = 0
                            hotspotCard.layoutParams = lp
                        }
                    }
                    hotspotCard.updateAlert(hotspot!!, isNight = isNight, compactStrip = false)
                    hotspotCard.visibility = View.VISIBLE
                }
                HotspotRightSidePlacement.COMPACT_BELOW_RADAR -> {
                    val gapPx = (6f * density).roundToInt()
                    (hotspotCard.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        if (lp.topMargin != gapPx) {
                            lp.topMargin = gapPx
                            hotspotCard.layoutParams = lp
                        }
                    }
                    hotspotCard.updateAlert(hotspot!!, isNight = isNight, compactStrip = true)
                    hotspotCard.visibility = View.VISIBLE
                }
                HotspotRightSidePlacement.DEFERRED_HIDDEN -> {
                    hotspotCard.visibility = View.GONE
                }
            }
        }

        topRightContainer?.post { syncDynamicTopClearance() }
        if (syncBottomTicker &&
            (wasHotspotActive != isTopHotspotBannerActive() || prevWazeKeys != activeTopLeftWazeKeys)
        ) {
            updateHudOverlay()
        }
    }

    private fun showTopRightAlertBanner(threat: ThreatBanner) {
        activeTopRightBanner = threat
        updateTopRightAlertOverlay()
        alertAutoHideJob?.cancel()
        // Persistent WzSabre banners and active 6s IO Ghost Tail holds manage their own lifecycles.
        if (threat.isSabreAlert || threat.isGhostTail) {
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
        updateTopRightAlertOverlay(syncBottomTicker = true)
    }

    private fun buildTripSummaryLayoutParams(): FrameLayout.LayoutParams {
        val metrics = viewportMetrics
        val density = metrics.surfaceDensity
        val pad = (16f * density).roundToInt()
        val leftMargin = maxOf(pad, metrics.safeLeftInsetPx + pad, metrics.topActionStripClearancePx)
        val rightMargin = maxOf(pad, metrics.safeRightInsetPx + pad, metrics.topActionStripClearancePx)
        return FrameLayout.LayoutParams(
            metrics.tripSummaryWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setMargins(leftMargin, pad, rightMargin, metrics.bottomSafeMarginPx)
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
            bottomHudBarRow?.visibility = View.GONE
            hudContainer?.visibility = View.GONE
            riskCircleBadgeView?.visibility = View.GONE
            trafficStatusBoxView?.visibility = View.GONE
            topLeftTurnStackView?.hideAll(includeHazardAlert = true)
            turnManeuverView?.visibility = View.GONE
            secondaryTurnPreviewView?.visibility = View.GONE
            thenTurnPreviewView?.visibility = View.GONE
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
                bottomHudBarRow?.visibility = View.VISIBLE
                hudContainer?.visibility = View.VISIBLE
                quickReportButton?.visibility = View.VISIBLE
                updateTopCornerBadges()
                updateTurnManeuverOverlay()
                updateDrivingSessionOverlay()
                updateHotspotCountdownOverlay()
                updateTopRightAlertOverlay()
                updateRightActionRail()
                updateFasterRoutePromptOverlay()
                syncCompactBottomTickerVisibility()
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

        val metrics = viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val sidePadPx = (ArrivalDebriefMapController.TOP_SIDE_CAMERA_PADDING_DP * density).roundToInt()
        val leftPadPx = maxOf(sidePadPx, metrics.safeLeftInsetPx + sidePadPx)
        val topPadPx = maxOf(sidePadPx, metrics.visibleTopInsetPx + sidePadPx)
        val rightPadPx = maxOf(sidePadPx, metrics.safeRightInsetPx + metrics.topActionStripClearancePx)
        val bottomDockClearancePx = metrics.bottomSafeMarginPx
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

        val frameKey = "${summary.id}|${summary.completedRoutePoints.size}|${summary.encounterPins.size}|${map.width}x${map.height}|$leftPadPx|$topPadPx|$rightPadPx|$padBottomPx"
        if (lastFramedArrivalKey == frameKey) return
        lastFramedArrivalKey = frameKey

        val tileScale = map.tilesScaleFactor.toDouble().takeIf { it.isFinite() && it > 0.0 }
            ?: density.toDouble()
        val target = ArrivalDebriefMapController.computeAsymmetricRouteCameraTarget(
            points = framePoints,
            viewportWidthPx = map.width,
            viewportHeightPx = map.height,
            padLeftPx = leftPadPx,
            padTopPx = topPadPx,
            padRightPx = rightPadPx,
            padBottomPx = padBottomPx,
            tileScaleFactor = tileScale
        ) ?: return

        if (lastCameraSafeOffsetX != 0 || lastCameraSafeOffsetY != 0) {
            lastCameraSafeOffsetX = 0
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
        val metrics = viewportMetrics
        val pad = (12f * metrics.surfaceDensity).roundToInt()
        val hasMeasuredSurface = metrics.surfaceWidthPx > 0 && metrics.routeOverviewWidthPx > 0
        return FrameLayout.LayoutParams(
            if (hasMeasuredSurface) metrics.routeOverviewWidthPx else ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            setMargins(
                metrics.routeOverviewLeftMarginPx,
                pad,
                metrics.routeOverviewRightMarginPx,
                metrics.bottomSafeMarginPx
            )
        }
    }

    private fun updateRouteOverviewOverlay() {
        val overlay = routeOverviewOverlay ?: return
        val dest = routeOverviewPendingDestination
        if (completedTripSummary != null || dest == null) {
            overlay.visibility = View.GONE
            if (completedTripSummary == null) {
                bottomHudBarRow?.visibility = View.VISIBLE
                hudContainer?.visibility = View.VISIBLE
                quickReportButton?.visibility = View.VISIBLE
                updateTopCornerBadges()
                updateTurnManeuverOverlay()
                updateDrivingSessionOverlay()
                updateHotspotCountdownOverlay()
                updateTopRightAlertOverlay()
                updateRightActionRail()
                updateFasterRoutePromptOverlay()
                syncCompactBottomTickerVisibility()
            }
            osmMapView?.post { syncHudSafeZones() }
            return
        }
        val isNight = resolveOverlayIsNight()
        val canonicalSnapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(
            alternatives = routeAlternatives,
            selectedIndex = selectedRouteIndex
        )
        overlay.updateState(
            destination = dest,
            alternatives = routeAlternatives,
            selectedIndex = selectedRouteIndex,
            autoStartSnapshot = routeOverviewAutoStartController.currentSnapshot(),
            isNight = isNight,
            precomputedSnapshot = canonicalSnapshot
        )
        overlay.visibility = View.VISIBLE
        bottomHudBarRow?.visibility = View.GONE
        hudContainer?.visibility = View.GONE
        quickReportButton?.visibility = View.GONE
        riskCircleBadgeView?.visibility = View.GONE
        trafficStatusBoxView?.visibility = View.GONE
        topLeftTurnStackView?.hideAll(includeHazardAlert = true)
        turnManeuverView?.visibility = View.GONE
        secondaryTurnPreviewView?.visibility = View.GONE
        thenTurnPreviewView?.visibility = View.GONE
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
                    val canonicalSnapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(
                        alternatives = routeAlternatives,
                        selectedIndex = selectedRouteIndex
                    )
                    routeOverviewOverlay?.updateState(
                        destination = dest,
                        alternatives = routeAlternatives,
                        selectedIndex = selectedRouteIndex,
                        autoStartSnapshot = snap,
                        isNight = resolveOverlayIsNight(),
                        precomputedSnapshot = canonicalSnapshot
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
        ensurePersistentHeatmapLayersAttached(notifyViewportMoved = true)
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
        if (map != null && routeOverviewPillMarkers.isNotEmpty()) {
            map.overlays.removeAll(routeOverviewPillMarkers)
        }
        routeOverviewMapOverlays.clear()
        routeOverviewPillMarkers.clear()
        routeOverviewDeltaTagAnchors.clear()
    }

    private fun renderRouteOverviewMapOverlays(map: MapView) {
        clearRouteOverviewMapOverlays()
        val isDark = resolveOverlayIsNight()
        val metrics = viewportMetrics
        val density = metrics.surfaceDensity.coerceAtLeast(1f)
        val snapshot = RouteOverviewGeometry.computeRouteOverviewSnapshot(
            alternatives = routeAlternatives,
            selectedIndex = selectedRouteIndex
        )
        val clampedSelected = snapshot.selectedIndex
        val activePlan = routeAlternatives.getOrNull(clampedSelected)
        val activePts = activePlan?.points?.takeIf { it.size >= 2 } ?: routePoints

        // 1) Non-selected alternative routes underneath
        if (snapshot.entries.size > 1) {
            val altOutlineArgb = if (isDark) Color.argb(145, 10, 16, 28) else Color.argb(105, 30, 41, 59)
            val altFillArgb = if (isDark) Color.argb(190, 134, 156, 186) else Color.argb(180, 100, 116, 139)
            snapshot.entries.forEach { entry ->
                val plan = routeAlternatives.getOrNull(entry.routeIndex) ?: return@forEach
                if (entry.isSelected || plan.points.size < 2) return@forEach
                val altGeoPts = plan.points.map { GeoPoint(it.lat, it.lng) }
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

        // 4) Canonical on-map route duration & delta pills (Selected = total e.g. "40 min";
        //    Alternatives = relative delta e.g. "+2 min", "-3 min", "Same"; zero duplicates)
        val placedCallouts = mutableListOf<LatLngPoint>()
        val selectedEntry = snapshot.selectedEntry
        if (selectedEntry != null && activePlan != null && activePlan.points.size >= 2) {
            val primaryAnchor = RouteOverviewGeometry.findSelectedRouteCalloutPoint(
                activePoints = activePlan.points,
                existingCalloutPoints = placedCallouts
            )
            if (primaryAnchor != null) {
                placedCallouts.add(primaryAnchor)
                val geo = GeoPoint(primaryAnchor.lat, primaryAnchor.lng)
                routeOverviewDeltaTagAnchors.add(selectedEntry.routeIndex to geo)
                val primaryPillMarker = Marker(map).apply {
                    position = geo
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = RouteOverviewMarkerDrawables.createDeltaCalloutPillDrawable(
                        context = carContext,
                        pill = selectedEntry.mapPill,
                        isDarkMap = isDark,
                        densityOverride = density,
                        textScaleMultiplier = metrics.hudTextScaleMultiplier
                    )
                    title = selectedEntry.mapPill.text
                    setInfoWindow(null)
                }
                routeOverviewPillMarkers.add(primaryPillMarker)
            }
        }
        if (snapshot.entries.size > 1 && activePlan != null) {
            snapshot.entries.forEach { entry ->
                val altPlan = routeAlternatives.getOrNull(entry.routeIndex) ?: return@forEach
                if (entry.isSelected || altPlan.points.size < 2) return@forEach
                val anchorPt = RouteOverviewGeometry.findDivergentCalloutPoint(
                    alternativePoints = altPlan.points,
                    activePoints = activePlan.points,
                    existingCalloutPoints = placedCallouts
                ) ?: return@forEach
                placedCallouts.add(anchorPt)
                val geo = GeoPoint(anchorPt.lat, anchorPt.lng)
                routeOverviewDeltaTagAnchors.add(entry.routeIndex to geo)
                val tagMarker = Marker(map).apply {
                    position = geo
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    icon = RouteOverviewMarkerDrawables.createDeltaCalloutPillDrawable(
                        context = carContext,
                        pill = entry.mapPill,
                        isDarkMap = isDark,
                        densityOverride = density,
                        textScaleMultiplier = metrics.hudTextScaleMultiplier
                    )
                    title = entry.mapPill.text
                    setInfoWindow(null)
                }
                routeOverviewPillMarkers.add(tagMarker)
            }
        }

        routeOverviewMapOverlays.forEach { map.overlays.add(it) }

        // Keep active WzSabre warning triangle & police siren pins above route polylines
        sabreMarkers.forEach { m ->
            map.overlays.remove(m)
            map.overlays.add(m)
        }
        // bringVehicleMarkerToFront hoists routeOverviewPillMarkers strictly above all heatmaps & markers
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
                isNight = isNight,
                useMetricUnits = currentSettings.useMetricUnits
            )
        }
        val telemetryView = AutoTelemetryGaugeView(context).apply {
            updateState(
                nextState = telemetryGaugeState,
                useMetricUnits = currentSettings.useMetricUnits,
                isNight = isNight
            )
            visibility = View.GONE
        }
        val altimeterView = AutoTelemetryGaugeView(context).apply {
            configureDisplayRole(
                mode = AutoTelemetryGaugeRenderMode.TIER1_WIDE_ALTIMETER_BAR,
                forcedGaugeFace = ActiveTelemetryGauge.ALTIMETER,
                tapToSwapEnabled = false
            )
            updateState(
                nextState = telemetryGaugeState,
                useMetricUnits = currentSettings.useMetricUnits,
                isNight = isNight
            )
            visibility = View.GONE
        }
        val detectorPill = DetectorStatusPillView(context).apply {
            updateStatus(
                unidenState = unidenState,
                detectorShortName = detectorShortName,
                isManualScanFeedbackActive = System.currentTimeMillis() < manualBleScanFeedbackUntilMs
            )
        }

        // Row 1 (Top Row): SPEED (>=58dp), LIMIT (>=58dp), and Circular G-Force meter (or Tier 2 swap tile)
        val podTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(gaugeView)
            addView(
                telemetryView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (8f * density).roundToInt()
                    gravity = Gravity.CENTER_VERTICAL
                }
            )
        }

        // Row 2 (Bottom Row): Wide Altimeter elevation graph on the left + always-red/emerald detector status pill on the right
        val podBottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6f * density).roundToInt()
            }
            addView(
                altimeterView,
                LinearLayout.LayoutParams(
                    0,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = (8f * density).roundToInt()
                    gravity = Gravity.CENTER_VERTICAL
                }
            )
            addView(
                detectorPill,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.END
                }
            )
        }

        val sabreView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.rgb(226, 232, 240)) // #E2E8F0
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(
                (10f * density).roundToInt(),
                (4.5f * density).roundToInt(),
                (10f * density).roundToInt(),
                (4.5f * density).roundToInt()
            )
            // High-contrast dark translucent pill/scrim (#CC0B0F17) beneath the speed/gauge cluster
            // so SATELLITE • [Corridor State] is always legible over bright satellite imagery.
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xCC0B0F17.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(92, 148, 163, 184))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                // Enforce exact 6.dp spacing above the 13sp #E2E8F0 footer
                topMargin = (6f * density).roundToInt()
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        val voiceView = TextView(context).apply {
            textSize = 13.5f
            setTypeface(Typeface.DEFAULT_BOLD)
            setTextColor(if (isNight) Color.rgb(0, 230, 118) else Color.rgb(2, 132, 199))
            visibility = View.GONE
        }

        lastHudOverlayIsNight = isNight
        hudGaugeView = gaugeView
        autoTelemetryGaugeView = telemetryView
        autoAltimeterGaugeView = altimeterView
        detectorStatusPillView = detectorPill
        hudSabreText = sabreView
        hudVoiceText = voiceView

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(hPad, vPad, hPad, (10 * density).toInt())
            addView(podTopRow)
            addView(podBottomRow)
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
                        currentRoadName = RadarAppState.currentRoadName.value?.let {
                            AddressDisplayFormatter.normalizeTriStateRoadName(it).ifBlank { it }
                        },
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
            // Enforce 17.5 ceiling in Satellite mode
            val isSatellite = viewTheme == MapViewTheme.SATELLITE
            val maxZoom = if (isSatellite) SpeedAutoZoomController.SATELLITE_MAX_ZOOM else 19.0
            map.maxZoomLevel = maxZoom
            if (isSatellite && map.zoomLevelDouble > SpeedAutoZoomController.SATELLITE_MAX_ZOOM) {
                currentZoomLevel = SpeedAutoZoomController.SATELLITE_MAX_ZOOM
                map.controller.setZoom(SpeedAutoZoomController.SATELLITE_MAX_ZOOM)
            }
            // Always re-bind persistent heatmap layers & enforce overlay stack on any map style,
            // satellite, or traffic reload (equivalent to onStyleLoaded).
            if (lastTrafficOverlayIsDark != decision.isDark) {
                renderMapOverlays()
            } else {
                ensurePersistentHeatmapLayersAttached(mapOverride = map, notifyViewportMoved = true)
                bringVehicleMarkerToFront(map)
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
            compactBottomTickerText?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xCC0B0F17.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(145, 56, 189, 248))
            }
            sabreView.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xCC0B0F17.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), Color.argb(92, 148, 163, 184))
            }
            sabreView.setTextColor(Color.rgb(226, 232, 240))
            tripSummaryOverlay?.refreshTheme(isNight)
            quickReportButton?.applyTheme(isNight)
            fasterRoutePromptView?.applyTheme(isNight)
            incidentReportOverlay?.applyTheme(isNight)
            updateTopCornerBadges()
            updateTurnManeuverOverlay()
            updateDrivingSessionOverlay()
            updateTopRightAlertOverlay(syncBottomTicker = false)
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
            bogeyCount = RadarAppState.activeBogeyCount.value,
            useMetricUnits = currentSettings.useMetricUnits
        )
        autoTelemetryGaugeView?.updateState(
            nextState = telemetryGaugeState,
            useMetricUnits = currentSettings.useMetricUnits,
            isNight = isNight
        )
        autoAltimeterGaugeView?.updateState(
            nextState = telemetryGaugeState,
            useMetricUnits = currentSettings.useMetricUnits,
            isNight = isNight
        )
        detectorStatusPillView?.updateStatus(
            unidenState = unidenState,
            detectorShortName = detectorShortName,
            isManualScanFeedbackActive = System.currentTimeMillis() < manualBleScanFeedbackUntilMs
        )
        syncAutoTelemetrySlotLayout()

        val themeShort = currentSettings.mapViewTheme.shortLabel.uppercase(Locale.US)
        val primaryThreat = activeThreatUiState.primaryThreat
        val syncedRiskScore = activeThreatUiState.enforcementRisk.score
        val hasRadarLock = (unidenState is UnidenConnectionState.Connected) &&
            (activeThreatUiState.hasActiveRadarLock || activeRadar != null || activeTrackedBogeys.isNotEmpty())
        val inHotspotZone = primaryThreat?.category == ActiveThreatCategory.HOTSPOT ||
            isNearActiveHeatmapZone(
                location = RadarAppState.currentLocation.value,
                activeHotspotAlert = activeHotspotAlert,
                rfClusters = hotspotClusters,
                sabreZones = sabreHeatZones
            )
        val activeRadarBand = if (hasRadarLock) activeRadar?.takeIf { !it.isMuted }?.band?.displayName else null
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
        val suppressHotspotTicker = isTopHotspotBannerActive()
        val matchedThreatCoord = primaryThreat?.let { pt ->
            aheadAlerts.firstOrNull { it.id == pt.id }?.let { LatLngPoint(it.lat, it.lng) }
                ?: trafficIncidents.firstOrNull { it.id == pt.id }?.let { LatLngPoint(it.lat, it.lng) }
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
            hasActiveRadarLock = hasRadarLock,
            suppressHotspotTicker = suppressHotspotTicker,
            driverMode = driverMode,
            standaloneLockoutCue = activeStandaloneLockoutCue,
            activeTopLeftWazeKeys = activeTopLeftWazeKeys,
            primaryThreatCoordinate = matchedThreatCoord
        )
        // High-contrast light text colors inside the #CC0B0F17 dark translucent status pill (#E2E8F0 baseline)
        val nextSabreColor = when {
            nextSabreText.startsWith(themeShort) && corridorLevel == CorridorStatusLevel.CLEAR ->
                Color.rgb(226, 232, 240)
            corridorLevel == CorridorStatusLevel.HOTSPOT ||
                corridorLevel == CorridorStatusLevel.HIGH_RISK ||
                corridorLevel == CorridorStatusLevel.LIVE_ALERT ->
                Color.rgb(255, 118, 138)
            corridorLevel == CorridorStatusLevel.MODERATE_RISK ->
                Color.rgb(255, 196, 61)
            else ->
                Color.rgb(226, 232, 240)
        }
        lastCompactTickerText = nextSabreText
        lastCompactTickerColor = nextSabreColor
        val sabreStateKey = "$nextSabreText|$nextSabreColor|$suppressHotspotTicker|${viewportMetrics.isCompactLowDpi}"
        if (sabreStateKey != lastHudSabreKey) {
            lastHudSabreKey = sabreStateKey
            sabreView.text = nextSabreText
            sabreView.setTextColor(nextSabreColor)
            compactBottomTickerText?.let { compactTicker ->
                compactTicker.text = nextSabreText
                compactTicker.setTextColor(nextSabreColor)
            }
        }
        syncCompactBottomTickerVisibility()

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
        lastCameraSafeOffsetX = Int.MIN_VALUE
        lastCameraSafeOffsetY = Int.MIN_VALUE
        lastCameraStationaryState = null
        osmMapView?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        hudContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        topRightContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        bottomLeftContainer?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        compactBottomTickerSlot?.removeOnLayoutChangeListener(hudSafeZoneLayoutListener)
        osmMapView = null
        persistentHudLayer = null
        transientOverlayLayer = null
        topCenterTransientStack = null
        bottomHudBarRow = null
        compactBottomTickerSlot = null
        compactBottomTickerText = null
        lastCompactTickerText = ""
        hudContainer = null
        hudGaugeView = null
        autoTelemetryGaugeView = null
        autoAltimeterGaugeView = null
        detectorStatusPillView = null
        currentTelemetryPodTier = AutoTelemetryPodTier.TIER_3_HIDDEN
        hudSabreText = null
        hudVoiceText = null
        riskCircleBadgeView = null
        trafficStatusBoxView = null
        topRightContainer = null
        topMergedRowView = null
        topAlertSubStack = null
        rightActionRailView = null
        rightAlertStackContainer = null
        topLeftTurnStackView = null
        topLeftWazeHazardView = null
        turnManeuverView = null
        secondaryTurnPreviewView = null
        thenTurnPreviewView = null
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
        interpolatedAvatarPoint = null
        lastLiveTrailAnchorPoint = null
        runCatching { presentation?.dismiss() }
        presentation = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
    }

    private fun updateLiveBreadcrumbTailForPoint(map: MapView, avatarPoint: LatLngPoint?): Boolean {
        val showBreadcrumbs = completedTripSummary == null && RadarAppState.settings.value.showBreadcrumbs7Day
        val density = carContext.resources.displayMetrics.density
        val activeRouteMask = if (RadarAppState.activeDestination.value != null && routePoints.size >= 2) {
            routePoints
        } else {
            emptyList()
        }
        return overlayRenderer.updateLiveBreadcrumbTail(
            map = map,
            showBreadcrumbs = showBreadcrumbs,
            liveAvatarPoint = avatarPoint,
            segments = breadcrumbs7Day,
            density = density,
            activeRoutePoints = activeRouteMask,
            sessionAnchorPoint = lastLiveTrailAnchorPoint,
            isDeadReckoningActive = deadReckoningState.isActive
        )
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
        val activeSessionStartedAtMs = activeTripTelemetry.startedAtMs.takeIf { it > 0L }
            ?: (System.currentTimeMillis() - com.example.service.RouteBreadcrumbRepository.ARCHIVED_SESSION_CUTOFF_AGE_MS)
        val historyChanged = overlayRenderer.renderBreadcrumbs7Day(
            map = map,
            showBreadcrumbs = showBreadcrumbs,
            segments = breadcrumbs7Day,
            density = density,
            activeRoutePoints = activeRouteMask,
            activeSessionStartedAtMs = activeSessionStartedAtMs
        )
        val livePoint = interpolatedAvatarPoint ?: RadarAppState.currentLocation.value?.let {
            LatLngPoint(it.latitude, it.longitude)
        }
        val tailChanged = updateLiveBreadcrumbTailForPoint(map, livePoint)
        val previewChanged = overlayRenderer.renderDeadReckoningPreview(
            map = map,
            previewPoints = deadReckoningPreviewPath,
            isDeadReckoningActive = completedTripSummary == null && deadReckoningState.isActive,
            density = density
        )
        if (historyChanged || tailChanged || previewChanged) {
            bringVehicleMarkerToFront(map)
            map.invalidate()
        }
    }

    private fun renderTrafficCameras() {
        val map = osmMapView ?: return
        val currentSettings = RadarAppState.settings.value
        val activeCameras = if (completedTripSummary != null) emptyList() else trafficCameras
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()
        val density = carContext.resources.displayMetrics.density.coerceAtLeast(1f)
        if (overlayRenderer.renderTrafficCameras(
                map = map,
                cameras = activeCameras,
                speedCamEnabled = currentSettings.speedCameraAlertsEnabled,
                redLightCamEnabled = currentSettings.redLightCameraAlertsEnabled,
                hazardIconScale = hazardScale,
                density = density,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                activeRoutePoints = routePoints,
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

        if (settings.showHeatmapLayer && (filteredEncounters.isNotEmpty() || heatmapTileProvider.hasData())) {
            val encountersChanged = filteredEncounters.isNotEmpty() &&
                lastRenderedEncounters !== filteredEncounters &&
                lastRenderedEncounters != filteredEncounters
            if (encountersChanged || !map.overlays.contains(heatmapOverlay) || !heatmapOverlay.isEnabled) {
                val datasetChanged = if (filteredEncounters.isNotEmpty()) {
                    lastRenderedEncounters = filteredEncounters
                    heatmapTileProvider.updateEncounters(filteredEncounters, allowClear = false)
                } else {
                    // State Preservation: keep last-known-good dataset on empty background refresh
                    false
                }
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

        if (settings.showSabreHeatmapLayer && (sabreHistoricalAlerts.isNotEmpty() || sabreHeatmapTileProvider.hasData())) {
            val sabreChanged = sabreHistoricalAlerts.isNotEmpty() &&
                lastRenderedSabreHistory !== sabreHistoricalAlerts &&
                lastRenderedSabreHistory != sabreHistoricalAlerts
            if (sabreChanged || !map.overlays.contains(sabreHeatmapOverlay) || !sabreHeatmapOverlay.isEnabled) {
                val datasetChanged = if (sabreHistoricalAlerts.isNotEmpty()) {
                    lastRenderedSabreHistory = sabreHistoricalAlerts
                    sabreHeatmapTileProvider.updateSabreAlerts(sabreHistoricalAlerts, allowClear = false)
                } else {
                    // State Preservation: keep last-known-good dataset on empty background refresh
                    false
                }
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

        val carLocForZones = RadarAppState.currentLocation.value
        val carPtForZones = carLocForZones?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingForZones = smoothedHeadingDeg?.toDouble()
            ?: carLocForZones?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val activeSabreHeatZones = sabreHeatZones.filterNot { zone ->
            ZoneLabelBadgeOverlay.isHazardAlertType(zone.dominantType) &&
                WzSabreMarkerDrawables.isEventCulledAfterPassing(
                    eventLat = zone.centerLat,
                    eventLng = zone.centerLng,
                    carPoint = carPtForZones,
                    carHeadingDeg = carHeadingForZones,
                    routePoints = routePoints
                )
        }
        val sabreZonesChanged = lastRenderedSabreHeatmapEnabled != settings.showSabreHeatmapLayer ||
            (lastRenderedSabreZones !== activeSabreHeatZones && lastRenderedSabreZones != activeSabreHeatZones)
        if (sabreZonesChanged) {
            lastRenderedSabreHeatmapEnabled = settings.showSabreHeatmapLayer
            lastRenderedSabreZones = activeSabreHeatZones
            map.overlays.removeAll(sabreZonePolygons)
            sabreZonePolygons.clear()
            if (settings.showSabreHeatmapLayer) {
                activeSabreHeatZones.forEach { zone ->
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
        // Strictly heading-gated & position-gated so opposite-direction, cross-street, or already-passed
        // lockouts stay hidden/ignored and never clutter the screen.
        val visibleLockoutZones = resolveHeadingFilteredMapLockoutZones()
        val lockoutSig = visibleLockoutZones.joinToString("|") { z ->
            "${z.id}:${z.lat}:${z.lng}:${z.radiusMeters}:${z.radarBand}"
        }
        if (lastRenderedLockoutZoneSig != lockoutSig) {
            lastRenderedLockoutZoneSig = lockoutSig
            map.overlays.removeAll(lockoutZonePolygons)
            lockoutZonePolygons.clear()
            visibleLockoutZones.take(24).forEach { zone ->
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
                activeSabreHeatZones.forEach { add(ZoneLabelBadgeOverlay.fromSabreZone(it)) }
            }
            visibleLockoutZones.take(24).forEach { add(ZoneLabelBadgeOverlay.fromLockoutZone(it)) }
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

    /**
     * Filters map lockout rings strictly against vehicle position, approach window, and directional
     * heading cone so opposite-direction, cross-street, or already-passed lockouts stay hidden.
     * In STANDARD mode, ambient off-corridor lockout rings are omitted unless the zone is the active
     * standalone lockout zone.
     */
    private fun resolveHeadingFilteredMapLockoutZones(): List<AutoMuteZoneEntity> {
        val uiPolicy = DriverModeSilo.uiPolicyFor(driverMode)
        val loc = RadarAppState.currentLocation.value
        val activeHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: loc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val activeCueId = activeStandaloneLockoutCue?.zoneId
        if (!uiPolicy.showAmbientMapLockoutRings) {
            return if (activeCueId != null) {
                enabledAutoMuteZones.filter { it.id == activeCueId }
            } else {
                emptyList()
            }
        }
        if (loc == null) return enabledAutoMuteZones
        return enabledAutoMuteZones.filter { zone ->
            if (!zone.enabled) return@filter false
            // Evaluate within an approach envelope (max of zone radius or 350m ahead) while
            // strictly rejecting opposite-direction, cross-street, or already-passed lockouts.
            val approachEnvelopeMeters = maxOf(zone.radiusMeters.coerceIn(60.0, 600.0), 350.0)
            LockoutEngine.isLockoutActiveForVehiclePositionAndHeading(
                carLat = loc.latitude,
                carLng = loc.longitude,
                zoneLat = zone.lat,
                zoneLng = zone.lng,
                radiusMeters = approachEnvelopeMeters,
                zoneBearingDeg = zone.bearingDeg,
                headingToleranceDeg = zone.headingToleranceDeg,
                vehicleHeadingDeg = activeHeadingDeg
            )
        }
    }

    private fun renderSabreMarkers(forceRefresh: Boolean = false) {
        val map = osmMapView ?: return
        if (completedTripSummary != null) {
            if (sabreMarkers.isNotEmpty() || lastRenderedAheadAlerts != null || lastRenderedRawAlerts != null) {
                map.overlays.removeAll(sabreMarkers)
                sabreMarkers.clear()
                lastRenderedAheadAlerts = null
                lastRenderedRawAlerts = null
                lastRenderedSabreHazardScale = null
                lastRenderedSabreFadeSig = null
                map.invalidate()
            }
            return
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()

        val activeAhead = aheadAlerts.filterNot { alert ->
            WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = alert.lat,
                eventLng = alert.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints
            )
        }
        val activeRaw = rawAlerts.filterNot { alert ->
            WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = alert.lat,
                eventLng = alert.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints
            )
        }
        val aheadIds = activeAhead.map { it.id }.toSet()
        val activeOffCorridor = activeRaw.filterNot { it.id in aheadIds }
        val fadeSig = buildString {
            activeAhead.forEach { alert ->
                val alphaPct = (WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    baseAlpha = 1.0f
                ) * 100f).roundToInt()
                append(alert.id).append(':').append(alphaPct).append('|')
            }
            activeOffCorridor.forEach { alert ->
                val alphaPct = (WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = alert.lat,
                    eventLng = alert.lng,
                    carPoint = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    baseAlpha = 0.62f
                ) * 100f).roundToInt()
                append(alert.id).append(':').append(alphaPct).append('|')
            }
        }

        val scaleChanged = lastRenderedSabreHazardScale != hazardScale
        val fadeChanged = lastRenderedSabreFadeSig != fadeSig
        val alertsChanged = forceRefresh ||
            scaleChanged ||
            fadeChanged ||
            (lastRenderedAheadAlerts !== activeAhead && lastRenderedAheadAlerts != activeAhead) ||
            (lastRenderedRawAlerts !== activeRaw && lastRenderedRawAlerts != activeRaw)
        if (!alertsChanged) return
        if (forceRefresh && !scaleChanged && !fadeChanged &&
            lastRenderedAheadAlerts == activeAhead && lastRenderedRawAlerts == activeRaw
        ) return
        lastRenderedAheadAlerts = activeAhead
        lastRenderedRawAlerts = activeRaw
        lastRenderedSabreHazardScale = hazardScale
        lastRenderedSabreFadeSig = fadeSig
        map.overlays.removeAll(sabreMarkers)
        sabreMarkers.clear()
        activeAhead.forEach { alert ->
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = alert.lat,
                eventLng = alert.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints,
                baseAlpha = 1.0f
            )
            if (fadeAlpha <= 0f) return@forEach
            val m = Marker(map).apply {
                position = GeoPoint(alert.lat, alert.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Viewport-locked upright orientation (iconRotationAlignment = "viewport", iconRotate = 0f)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                alpha = fadeAlpha
                title = alert.label
                snippet = "${WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)} ahead"
                icon = WzSabreMarkerDrawables.createMarkerDrawable(
                    context = carContext,
                    alertType = alert.type,
                    sizeDp = WzSabreMarkerDrawables.recommendedSizeDpFor(
                        type = alert.type,
                        offCorridor = false,
                        hazardIconScale = hazardScale
                    ),
                    dimmed = false,
                    hazardIconScale = hazardScale
                )
            }
            sabreMarkers.add(m)
            map.overlays.add(m)
        }
        activeOffCorridor.forEach { alert ->
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = alert.lat,
                eventLng = alert.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints,
                baseAlpha = 0.62f
            )
            if (fadeAlpha <= 0f) return@forEach
            val m = Marker(map).apply {
                position = GeoPoint(alert.lat, alert.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = "${alert.label} (Off Corridor)"
                snippet = WzSabreBannerManager.formatDistanceFeet(alert.distanceMiles * WzSabreBannerManager.METERS_PER_MILE)
                alpha = fadeAlpha
                icon = WzSabreMarkerDrawables.createMarkerDrawable(
                    context = carContext,
                    alertType = alert.type,
                    sizeDp = WzSabreMarkerDrawables.recommendedSizeDpFor(
                        type = alert.type,
                        offCorridor = true,
                        hazardIconScale = hazardScale
                    ),
                    dimmed = true,
                    hazardIconScale = hazardScale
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
                lastRenderedIncidentHazardScale = null
                lastRenderedIncidentFadeSig = null
                map.invalidate()
            }
            return
        }
        val carLoc = RadarAppState.currentLocation.value
        val carPt = carLoc?.let { LatLngPoint(it.latitude, it.longitude) }
        val carHeadingDeg = smoothedHeadingDeg?.toDouble()
            ?: carLoc?.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val hazardScale = RadarAppState.activeVehicleProfile.value.effectiveHazardIconScale()
        val visibleIncidents = trafficIncidents.filterNot { incident ->
            WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = incident.lat,
                eventLng = incident.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints
            )
        }
        val fadeSig = buildString {
            visibleIncidents.take(12).forEach { incident ->
                val alphaPct = (WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = incident.lat,
                    eventLng = incident.lng,
                    carPoint = carPt,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = routePoints,
                    baseAlpha = 1.0f
                ) * 100f).roundToInt()
                append(incident.id).append(':').append(alphaPct).append('|')
            }
        }
        val scaleChanged = lastRenderedIncidentHazardScale != hazardScale
        val fadeChanged = lastRenderedIncidentFadeSig != fadeSig
        if (!forceRefresh && !scaleChanged && !fadeChanged &&
            (lastRenderedIncidents === visibleIncidents || lastRenderedIncidents == visibleIncidents)
        ) return
        if (forceRefresh && !scaleChanged && !fadeChanged && lastRenderedIncidents == visibleIncidents) return
        lastRenderedIncidents = visibleIncidents
        lastRenderedIncidentHazardScale = hazardScale
        lastRenderedIncidentFadeSig = fadeSig
        map.overlays.removeAll(incidentMarkers)
        incidentMarkers.clear()
        val scaledHazardSizeDp = WzSabreMarkerDrawables.recommendedInlineHazardSizeDp(
            hazardIconScale = hazardScale,
            offCorridor = false
        )
        visibleIncidents.take(12).forEach { incident ->
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = incident.lat,
                eventLng = incident.lng,
                carPoint = carPt,
                carHeadingDeg = carHeadingDeg,
                routePoints = routePoints,
                baseAlpha = 1.0f
            )
            if (fadeAlpha <= 0f) return@forEach
            val m = Marker(map).apply {
                position = GeoPoint(incident.lat, incident.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Viewport-locked upright orientation (iconRotationAlignment = "viewport", iconRotate = 0f)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                alpha = fadeAlpha
                title = incident.category.label
                snippet = incident.formattedSummary()
                icon = WzSabreMarkerDrawables.createHazardBadgeDrawable(
                    context = carContext,
                    sizeDp = scaledHazardSizeDp,
                    dimmed = false,
                    hazardIconScale = hazardScale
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
