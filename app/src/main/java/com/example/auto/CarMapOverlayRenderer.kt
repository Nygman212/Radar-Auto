package com.example.auto

import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.Drawable
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.overlays.ProximityRingStyle
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.WzSabreMarkerDrawables
import com.example.sabre.AheadFilter
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TomTomRoadSnapper
import com.example.state.AircraftTarget
import com.example.state.LatLngPoint
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RiskTier
import com.example.state.ThreatRouteSegment
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.VehicleProfile
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Signature-gated OSMDroid map overlay helper shared between Android Auto [RadarNavScreen]
 * and Phone Map UI so 1Hz telemetry updates never trigger redundant polyline/marker rebuilds.
 *
 * Manages:
 * - 7-Day Breadcrumb Route Trails (semi-transparent muted slate-blue -> slate-teal -> warm amber thickening,
 *   Douglas-Peucker simplified for archived sessions, masked within 20m of the active route, and drawn
 *   strictly below concentric geofence rings, active routes, hazard markers, and the vehicle avatar)
 * - Ephemeral In-Memory Dashed Tunnel Dead-Reckoning Preview (never written to persistent 7-day storage)
 * - Active Navigation Route Corridor & Risk Segments (full-opacity cyan with dark high-contrast outer casing)
 * - Speed & Red-Light Traffic Camera Markers
 * - ADS-B Aircraft Markers
 * - Deterministic persistent layer z-ordering from bottom to top on the map canvas.
 */
class CarMapOverlayRenderer {

    private val breadcrumbPolylines = mutableListOf<Polyline>()
    private var liveBreadcrumbTailPolyline: Polyline? = null
    private var deadReckoningPreviewPolyline: Polyline? = null
    private val routePolylines = mutableListOf<Polyline>()
    private val cameraMarkers = mutableListOf<Marker>()
    private val aircraftMarkers = mutableListOf<Marker>()
    private var lastBreadcrumbSig: Int? = null
    private var lastDeadReckoningSig: Int? = null
    private var lastRouteSig: Int? = null
    private var lastCameraSig: Int? = null
    private var lastAircraftSig: Int? = null

    fun routeOverlayList(): List<Overlay> = routePolylines.toList()

    fun breadcrumbOverlayList(): List<Overlay> = buildList(breadcrumbPolylines.size + 2) {
        addAll(breadcrumbPolylines)
        liveBreadcrumbTailPolyline?.let { add(it) }
        deadReckoningPreviewPolyline?.let { add(it) }
    }

    fun renderBreadcrumbs7Day(
        map: MapView,
        showBreadcrumbs: Boolean,
        segments: List<RenderedBreadcrumbSegment>,
        density: Float = 1.5f,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        activeSessionStartedAtMs: Long = System.currentTimeMillis() - RouteBreadcrumbRepository.ARCHIVED_SESSION_CUTOFF_AGE_MS
    ): Boolean {
        val nextSig = computeBreadcrumbsSignature(showBreadcrumbs, segments, activeRoutePoints)
        if (lastBreadcrumbSig == nextSig) return false
        lastBreadcrumbSig = nextSig

        if (breadcrumbPolylines.isNotEmpty()) {
            map.overlays.removeAll(breadcrumbPolylines)
            breadcrumbPolylines.clear()
        }
        if (!showBreadcrumbs) {
            liveBreadcrumbTailPolyline?.let { tail ->
                map.overlays.remove(tail)
                liveBreadcrumbTailPolyline = null
            }
        }

        if (showBreadcrumbs && segments.isNotEmpty()) {
            // Suppress breadcrumbs lying within 20m of the active navigation corridor (while continuing
            // to record them in Room for later display) so past tracks never compete with upcoming turns.
            val visibleSegments = filterBreadcrumbsOutsideActiveRoute(segments, activeRoutePoints)
            if (visibleSegments.isEmpty()) return true

            // Merge contiguous and <= 150 m bridged segments into continuous multi-point polylines
            // and apply Douglas-Peucker simplification to archived chains older than the active session.
            val chains = batchSegmentsIntoChains(
                segments = visibleSegments,
                activeSessionCutoffMs = activeSessionStartedAtMs
            )
            val minInsertIndex = (map.overlays.indexOfLast {
                it is TomTomVectorLabelOverlay || it is TilesOverlay || it is HeatmapOsmdroidOverlay
            } + 1).coerceIn(0, map.overlays.size)
            val beforeGeofencesOrRoutes = map.overlays.indexOfFirst { ov ->
                ov is Polygon || ov in routePolylines
            }.takeIf { it >= minInsertIndex }
            val insertIndex = beforeGeofencesOrRoutes ?: map.overlays.size.coerceAtLeast(minInsertIndex)
            var cursor = insertIndex
            chains.forEach { chain ->
                val (colorArgb, widthDp) = styleForBreadcrumbTripCount(chain.tier)
                val poly = Polyline(map).apply {
                    setPoints(chain.points.map { GeoPoint(it.lat, it.lng) })
                    outlinePaint.color = colorArgb
                    outlinePaint.strokeWidth = widthDp * density
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                breadcrumbPolylines.add(poly)
                map.overlays.add(cursor.coerceIn(minInsertIndex, map.overlays.size), poly)
                cursor++
            }
        }
        return true
    }

    /**
     * Anchors the leading vertex of the active breadcrumb trail directly to [liveAvatarPoint]
     * in-place without rebuilding historical 7-day polylines, eliminating any trailing gap
     * between the last persisted breadcrumb vertex and the live interpolated vehicle marker.
     * Suppressed while tunnel dead-reckoning is active so unverified coordinates never extend
     * the persistent breadcrumb trail.
     */
    fun updateLiveBreadcrumbTail(
        map: MapView,
        showBreadcrumbs: Boolean,
        liveAvatarPoint: LatLngPoint?,
        segments: List<RenderedBreadcrumbSegment>,
        density: Float = 1.5f,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        sessionAnchorPoint: LatLngPoint? = null,
        isDeadReckoningActive: Boolean = false
    ): Boolean {
        val tail = if (showBreadcrumbs && !isDeadReckoningActive && liveAvatarPoint != null) {
            computeLiveTailSegment(
                liveAvatarPoint = liveAvatarPoint,
                segments = segments,
                activeRoutePoints = activeRoutePoints,
                sessionAnchorPoint = sessionAnchorPoint
            )
        } else {
            null
        }

        if (tail == null) {
            val existing = liveBreadcrumbTailPolyline ?: return false
            map.overlays.remove(existing)
            liveBreadcrumbTailPolyline = null
            return true
        }

        val (colorArgb, widthDp) = styleForBreadcrumbTripCount(tail.tier)
        val geoPoints = tail.points.map { GeoPoint(it.lat, it.lng) }
        val existing = liveBreadcrumbTailPolyline
        if (existing != null) {
            existing.setPoints(geoPoints)
            existing.outlinePaint.color = colorArgb
            existing.outlinePaint.strokeWidth = widthDp * density
            if (existing !in map.overlays) {
                insertLiveTailOverlay(map, existing)
            }
        } else {
            val poly = Polyline(map).apply {
                setPoints(geoPoints)
                outlinePaint.color = colorArgb
                outlinePaint.strokeWidth = widthDp * density
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            liveBreadcrumbTailPolyline = poly
            insertLiveTailOverlay(map, poly)
        }
        return true
    }

    /**
     * Renders the ephemeral in-memory projected path during `GPS SIGNAL LOST` / tunnel
     * dead-reckoning strictly as a dashed preview polyline above satellite/heatmap tiles and
     * strictly below the active route polyline, scaled hazard markers, and vehicle avatar.
     */
    fun renderDeadReckoningPreview(
        map: MapView,
        previewPoints: List<LatLngPoint>,
        isDeadReckoningActive: Boolean,
        density: Float = 1.5f
    ): Boolean {
        val shouldRender = isDeadReckoningActive && previewPoints.size >= 2
        val nextSig = if (!shouldRender) {
            -1
        } else {
            var hash = previewPoints.size
            val first = previewPoints.first()
            val last = previewPoints.last()
            hash = 31 * hash + (first.lat * 100000).toInt()
            hash = 31 * hash + (first.lng * 100000).toInt()
            hash = 31 * hash + (last.lat * 100000).toInt()
            hash = 31 * hash + (last.lng * 100000).toInt()
            hash
        }
        if (lastDeadReckoningSig == nextSig) return false
        lastDeadReckoningSig = nextSig

        if (!shouldRender) {
            val existing = deadReckoningPreviewPolyline ?: return false
            map.overlays.remove(existing)
            deadReckoningPreviewPolyline = null
            return true
        }

        val geoPoints = previewPoints.map { GeoPoint(it.lat, it.lng) }
        val dashEffect = DashPathEffect(floatArrayOf(10f * density, 7f * density), 0f)
        val existing = deadReckoningPreviewPolyline
        if (existing != null) {
            existing.setPoints(geoPoints)
            existing.outlinePaint.color = DEAD_RECKONING_PREVIEW_COLOR_ARGB
            existing.outlinePaint.strokeWidth = DEAD_RECKONING_PREVIEW_WIDTH_DP * density
            existing.outlinePaint.pathEffect = dashEffect
            if (existing !in map.overlays) {
                insertLiveTailOverlay(map, existing)
            }
        } else {
            val poly = Polyline(map).apply {
                setPoints(geoPoints)
                outlinePaint.color = DEAD_RECKONING_PREVIEW_COLOR_ARGB
                outlinePaint.strokeWidth = DEAD_RECKONING_PREVIEW_WIDTH_DP * density
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
                outlinePaint.pathEffect = dashEffect
            }
            deadReckoningPreviewPolyline = poly
            insertLiveTailOverlay(map, poly)
        }
        return true
    }

    private fun insertLiveTailOverlay(map: MapView, poly: Polyline) {
        val minInsertIndex = (map.overlays.indexOfLast {
            it is TomTomVectorLabelOverlay || it is TilesOverlay || it is HeatmapOsmdroidOverlay
        } + 1).coerceIn(0, map.overlays.size)
        val afterBreadcrumbs = breadcrumbPolylines.lastOrNull()?.let { lastCrumb ->
            map.overlays.indexOf(lastCrumb).takeIf { it >= 0 }?.plus(1)
        }
        val beforeGeofencesOrRoutes = map.overlays.indexOfFirst { ov ->
            ov is Polygon || ov in routePolylines
        }.takeIf { it >= minInsertIndex }
        val targetIndex = (afterBreadcrumbs ?: beforeGeofencesOrRoutes ?: map.overlays.size)
            .coerceIn(minInsertIndex, map.overlays.size)
        map.overlays.add(targetIndex, poly)
    }

    fun renderRouteCorridor(
        map: MapView,
        routePoints: List<LatLngPoint>,
        threatSegments: List<ThreatRouteSegment>
    ): Boolean {
        val nextSig = computeRouteSignature(routePoints, threatSegments)
        if (lastRouteSig == nextSig) return false
        lastRouteSig = nextSig

        // Strictly mutate only routePolylines so custom overlays (RF/SABRE heatmaps, traffic, etc.)
        // are never wiped during Active Navigation transitions or >5 mph auto-start.
        if (routePolylines.isNotEmpty()) {
            map.overlays.removeAll(routePolylines)
            routePolylines.clear()
        }

        if (threatSegments.isNotEmpty()) {
            // Draw crisp dark outer casing (#0F172A) first so the route polyline stands out cleanly
            // over cyan/magenta radar heatmap blobs, dashed geofence rings, and bright satellite tiles.
            val fullCasingPts = if (routePoints.size >= 2) {
                TomTomRoadSnapper.cleanPlannedRouteGeometry(routePoints)
            } else {
                emptyList()
            }
            if (fullCasingPts.size >= 2) {
                val casingPoly = Polyline(map).apply {
                    setPoints(fullCasingPts.map { GeoPoint(it.lat, it.lng) })
                    outlinePaint.color = ACTIVE_ROUTE_CASING_COLOR_ARGB
                    outlinePaint.strokeWidth = ACTIVE_ROUTE_CASING_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                routePolylines.add(casingPoly)
                map.overlays.add(casingPoly)
            }
            threatSegments.forEach { seg ->
                val snappedSegPts = TomTomRoadSnapper.cleanPlannedRouteGeometry(seg.points)
                if (snappedSegPts.size >= 2) {
                    if (fullCasingPts.size < 2) {
                        val segCasing = Polyline(map).apply {
                            setPoints(snappedSegPts.map { GeoPoint(it.lat, it.lng) })
                            outlinePaint.color = ACTIVE_ROUTE_CASING_COLOR_ARGB
                            outlinePaint.strokeWidth = ACTIVE_ROUTE_CASING_WIDTH_PX
                            outlinePaint.strokeCap = Paint.Cap.ROUND
                            outlinePaint.strokeJoin = Paint.Join.ROUND
                        }
                        routePolylines.add(segCasing)
                        map.overlays.add(segCasing)
                    }
                    val colorArgb = colorForRiskTier(seg.riskTier)
                    val poly = Polyline(map).apply {
                        setPoints(snappedSegPts.map { GeoPoint(it.lat, it.lng) })
                        outlinePaint.color = colorArgb
                        outlinePaint.strokeWidth = ACTIVE_ROUTE_INNER_WIDTH_PX
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                        outlinePaint.strokeJoin = Paint.Join.ROUND
                    }
                    routePolylines.add(poly)
                    map.overlays.add(poly)
                }
            }
        } else if (routePoints.size >= 2) {
            val snappedRoutePts = TomTomRoadSnapper.cleanPlannedRouteGeometry(routePoints)
            val geoPoints = snappedRoutePts.map { GeoPoint(it.lat, it.lng) }
            val casingPoly = Polyline(map).apply {
                setPoints(geoPoints)
                outlinePaint.color = ACTIVE_ROUTE_CASING_COLOR_ARGB
                outlinePaint.strokeWidth = ACTIVE_ROUTE_CASING_WIDTH_PX
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            val innerPoly = Polyline(map).apply {
                setPoints(geoPoints)
                outlinePaint.color = ACTIVE_ROUTE_PRIMARY_CYAN_ARGB
                outlinePaint.strokeWidth = ACTIVE_ROUTE_INNER_WIDTH_PX
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            routePolylines.add(casingPoly)
            routePolylines.add(innerPoly)
            map.overlays.add(casingPoly)
            map.overlays.add(innerPoly)
        }
        return true
    }

    fun renderTrafficCameras(
        map: MapView,
        cameras: List<TrafficCamera>,
        speedCamEnabled: Boolean,
        redLightCamEnabled: Boolean,
        circleIconFactory: (fillArgb: Int, strokeArgb: Int, sizePx: Int) -> Drawable,
        hazardIconScale: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE,
        density: Float = map.context?.resources?.displayMetrics?.density?.coerceAtLeast(1f) ?: 1.5f,
        carPoint: LatLngPoint? = null,
        carHeadingDeg: Double? = null,
        activeRoutePoints: List<LatLngPoint> = emptyList()
    ): Boolean {
        val normalizedScale = VehicleProfile.normalizeHazardIconScale(hazardIconScale)
        val visible = cameras.filter { cam ->
            val enabledForType = when (cam.type) {
                TrafficCameraType.SPEED_CAMERA -> speedCamEnabled
                TrafficCameraType.RED_LIGHT_CAMERA -> redLightCamEnabled
                TrafficCameraType.COMBINED -> speedCamEnabled || redLightCamEnabled
            }
            enabledForType && !WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = cam.lat,
                eventLng = cam.lng,
                carPoint = carPoint,
                carHeadingDeg = carHeadingDeg,
                routePoints = activeRoutePoints
            )
        }.take(60)
        val fadeSteps = visible.map { cam ->
            (WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = cam.lat,
                eventLng = cam.lng,
                carPoint = carPoint,
                carHeadingDeg = carHeadingDeg,
                routePoints = activeRoutePoints
            ) * 20f).roundToInt()
        }
        val nextSig = computeCameraSignature(
            speedCamEnabled = speedCamEnabled,
            redLightCamEnabled = redLightCamEnabled,
            cameras = visible,
            hazardIconScale = normalizedScale,
            fadeSignature = fadeSteps.hashCode()
        )
        if (lastCameraSig == nextSig) return false
        lastCameraSig = nextSig

        if (cameraMarkers.isNotEmpty()) {
            map.overlays.removeAll(cameraMarkers)
            cameraMarkers.clear()
        }

        val sizeDp = WzSabreMarkerDrawables.recommendedCameraSizeDp(normalizedScale)
        val sizePx = WzSabreMarkerDrawables.recommendedCameraSizePx(normalizedScale, density)
        val ctx = map.context

        visible.forEach { cam ->
            val fill = when (cam.type) {
                TrafficCameraType.SPEED_CAMERA -> Color.rgb(168, 85, 247) // Vivid Violet
                TrafficCameraType.RED_LIGHT_CAMERA -> Color.rgb(239, 68, 68) // Crimson Red
                TrafficCameraType.COMBINED -> Color.rgb(245, 158, 11) // Warm Amber
            }
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = cam.lat,
                eventLng = cam.lng,
                carPoint = carPoint,
                carHeadingDeg = carHeadingDeg,
                routePoints = activeRoutePoints
            )
            if (fadeAlpha <= 0.01f) return@forEach
            val limitPart = cam.speedLimitMph?.let { " • Limit $it mph" }.orEmpty()
            val roadPart = cam.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
            val marker = Marker(map).apply {
                position = GeoPoint(cam.lat, cam.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Upright viewport lock regardless of heading-up map rotation (iconRotate = 0f)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                alpha = fadeAlpha
                title = cam.type.label
                snippet = "${cam.source}$limitPart$roadPart"
                icon = if (ctx != null) {
                    WzSabreMarkerDrawables.createCameraMarkerDrawable(
                        context = ctx,
                        cameraType = cam.type,
                        sizeDp = sizeDp,
                        hazardIconScale = normalizedScale
                    )
                } else {
                    circleIconFactory(fill, WzSabreMarkerDrawables.OUTER_CONTRAST_HALO_COLOR_ARGB, sizePx)
                }
            }
            cameraMarkers.add(marker)
            map.overlays.add(marker)
        }
        return true
    }

    fun renderAircraftMarkers(
        map: MapView,
        showAircraft: Boolean,
        targets: List<AircraftTarget>,
        circleIconFactory: (fillArgb: Int, strokeArgb: Int, sizePx: Int) -> Drawable
    ): Boolean {
        val nextSig = computeAircraftSignature(showAircraft, targets)
        if (lastAircraftSig == nextSig) return false
        lastAircraftSig = nextSig

        if (aircraftMarkers.isNotEmpty()) {
            map.overlays.removeAll(aircraftMarkers)
            aircraftMarkers.clear()
        }

        if (showAircraft) {
            targets.forEach { target ->
                val fill = when {
                    target.orbitDetected -> Color.rgb(255, 59, 92)
                    target.isLikelyLawEnforcementOrbit -> Color.rgb(255, 184, 0)
                    else -> Color.rgb(0, 229, 255)
                }
                val stroke = if (target.orbitDetected) Color.rgb(255, 214, 102) else Color.WHITE
                val reasonSuffix = target.lawEnforcementMatchReason?.let { " • $it" }.orEmpty()
                val turnSuffix = if (target.orbitDetected) " • Orbit ${target.cumulativeTurnDeg.toInt()}°" else ""
                val marker = Marker(map).apply {
                    position = GeoPoint(target.lat, target.lng)
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    title = if (target.isLikelyLawEnforcementOrbit) {
                        "✈ ${target.callsign} (LE)"
                    } else {
                        "✈ ${target.callsign}"
                    }
                    snippet = String.format(
                        Locale.US,
                        "%d ft • %d kt • %s%s%s",
                        target.altitudeFeet,
                        target.speedKnots,
                        target.feedSource,
                        reasonSuffix,
                        turnSuffix
                    )
                    rotation = -target.headingDeg.toFloat()
                    icon = circleIconFactory(fill, stroke, if (target.isLikelyLawEnforcementOrbit) 24 else 18)
                }
                aircraftMarkers.add(marker)
                map.overlays.add(marker)
            }
        }
        return true
    }

    fun reset() {
        breadcrumbPolylines.clear()
        liveBreadcrumbTailPolyline = null
        deadReckoningPreviewPolyline = null
        routePolylines.clear()
        cameraMarkers.clear()
        aircraftMarkers.clear()
        lastBreadcrumbSig = null
        lastDeadReckoningSig = null
        lastRouteSig = null
        lastCameraSig = null
        lastAircraftSig = null
    }

    data class BatchedBreadcrumbChain(
        val tier: Int,
        val points: List<LatLngPoint>
    )

    data class LiveBreadcrumbTail(
        val tier: Int,
        val points: List<LatLngPoint>
    )

    companion object {
        const val ACTIVE_ROUTE_BREADCRUMB_MASK_METERS: Double =
            RouteBreadcrumbRepository.ACTIVE_ROUTE_MASK_RADIUS_METERS // 20.0 m
        private const val ROUTE_MASK_CELL_DEG = 0.00018 // ~20m quantization cell
        const val CHAIN_CONNECT_MAX_METERS: Double = 150.0
        private const val CHAIN_SNAP_DEDUPE_METERS: Double = 3.0
        private const val CHAIN_GRID_CELL_DEG = 0.00145 // ~160m latitude bucket for <=150m bridging

        /** Hollow 1dp, ~25% alpha (64/255) dashed neutral slate geofence / proximity ring styling (zero fill). */
        const val GEOFENCE_RING_STROKE_WIDTH_DP: Float = ProximityRingStyle.RING_STROKE_WIDTH_DP // 1f
        val GEOFENCE_RING_STROKE_ARGB: Int = ProximityRingStyle.RING_STROKE_ARGB // Color.argb(64, 148, 163, 184)
        val GEOFENCE_RING_FILL_ARGB: Int = ProximityRingStyle.RING_FILL_ARGB // Color.TRANSPARENT

        /** Full-opacity dark outer casing (#0F172A) and high-contrast cyan (#00E5FF) for the active route corridor. */
        val ACTIVE_ROUTE_CASING_COLOR_ARGB: Int = Color.argb(255, 15, 23, 42)
        val ACTIVE_ROUTE_PRIMARY_CYAN_ARGB: Int = Color.argb(255, 0, 229, 255)
        const val ACTIVE_ROUTE_CASING_WIDTH_PX: Float = 15.5f
        const val ACTIVE_ROUTE_INNER_WIDTH_PX: Float = 11f

        /**
         * Non-primary side-street traffic de-emphasis parameters:
         * - Free-Drive: moderate softening (~56% alpha = 143/255, 0.78 saturation, 0.72x stroke width)
         *   so dense urban cross-street grids never wash out thermal heatmap clouds or the vehicle avatar.
         * - Active Navigation: stronger softening (~46% alpha = 118/255, 0.72 saturation, 0.58x stroke width)
         *   so the dark-cased cyan active route corridor remains unmistakable.
         */
        const val SIDE_STREET_TRAFFIC_BASE_WIDTH_DP: Float = 3.4f
        const val SIDE_STREET_TRAFFIC_FREE_DRIVE_ALPHA: Int = 143
        const val SIDE_STREET_TRAFFIC_FREE_DRIVE_SATURATION: Float = 0.78f
        const val SIDE_STREET_TRAFFIC_FREE_DRIVE_WIDTH_SCALE: Float = 0.72f
        const val SIDE_STREET_TRAFFIC_FREE_DRIVE_WIDTH_DP: Float =
            SIDE_STREET_TRAFFIC_BASE_WIDTH_DP * SIDE_STREET_TRAFFIC_FREE_DRIVE_WIDTH_SCALE

        const val SIDE_STREET_TRAFFIC_ACTIVE_NAV_ALPHA: Int = 118
        const val SIDE_STREET_TRAFFIC_ACTIVE_NAV_SATURATION: Float = 0.72f
        const val SIDE_STREET_TRAFFIC_ACTIVE_NAV_WIDTH_SCALE: Float = 0.58f
        const val SIDE_STREET_TRAFFIC_ACTIVE_NAV_WIDTH_DP: Float =
            SIDE_STREET_TRAFFIC_BASE_WIDTH_DP * SIDE_STREET_TRAFFIC_ACTIVE_NAV_WIDTH_SCALE

        private var cachedFreeDriveTrafficFilter: ColorMatrixColorFilter? = null
        private var cachedActiveNavTrafficFilter: ColorMatrixColorFilter? = null

        private fun trafficColorFilterFor(isNavigating: Boolean): ColorMatrixColorFilter {
            if (isNavigating) {
                cachedActiveNavTrafficFilter?.let { return it }
            } else {
                cachedFreeDriveTrafficFilter?.let { return it }
            }
            val targetAlpha = if (isNavigating) {
                SIDE_STREET_TRAFFIC_ACTIVE_NAV_ALPHA
            } else {
                SIDE_STREET_TRAFFIC_FREE_DRIVE_ALPHA
            }
            val targetSaturation = if (isNavigating) {
                SIDE_STREET_TRAFFIC_ACTIVE_NAV_SATURATION
            } else {
                SIDE_STREET_TRAFFIC_FREE_DRIVE_SATURATION
            }
            val alphaFactor = targetAlpha / 255f
            val saturationMatrix = ColorMatrix().apply { setSaturation(targetSaturation) }
            val alphaMatrix = ColorMatrix().apply {
                setScale(1f, 1f, 1f, alphaFactor)
            }
            saturationMatrix.postConcat(alphaMatrix)
            return ColorMatrixColorFilter(saturationMatrix).also { filter ->
                if (isNavigating) {
                    cachedActiveNavTrafficFilter = filter
                } else {
                    cachedFreeDriveTrafficFilter = filter
                }
            }
        }

        /** Ephemeral dashed tunnel dead-reckoning preview styling (rendered strictly in memory). */
        val DEAD_RECKONING_PREVIEW_COLOR_ARGB: Int = Color.argb(175, 125, 211, 252)
        const val DEAD_RECKONING_PREVIEW_WIDTH_DP: Float = 2.6f

        /** Heatmap opacity tiers: lowered during active navigation so cyan/magenta blobs never wash out street turns. */
        const val HEATMAP_FREE_DRIVE_ALPHA: Int = 245
        const val HEATMAP_ACTIVE_NAV_ALPHA: Int = 152

        fun applyActiveNavigationHeatmapAlpha(
            rfHeatmapOverlay: HeatmapOsmdroidOverlay?,
            sabreHeatmapOverlay: HeatmapOsmdroidOverlay?,
            isNavigating: Boolean
        ): Int {
            val targetAlpha = if (isNavigating) HEATMAP_ACTIVE_NAV_ALPHA else HEATMAP_FREE_DRIVE_ALPHA
            setHeatmapOverlayAlpha(rfHeatmapOverlay, targetAlpha)
            setHeatmapOverlayAlpha(sabreHeatmapOverlay, targetAlpha)
            return targetAlpha
        }

        private fun setHeatmapOverlayAlpha(overlay: HeatmapOsmdroidOverlay?, alpha: Int) {
            if (overlay == null) return
            val clamped = alpha.coerceIn(64, 255)
            runCatching {
                val field = HeatmapOsmdroidOverlay::class.java.getDeclaredField("bitmapPaint")
                field.isAccessible = true
                (field.get(overlay) as? Paint)?.alpha = clamped
            }
        }

        /**
         * Configures a geofence / proximity [Polygon] as a strictly hollow (`0%` fill), thin (`1dp`),
         * low-opacity (`~25%` alpha) dashed neutral slate (`#94A3B8`) outline so ambient rings never
         * compete with thermal radar heatmap clouds or the cyan active route line.
         */
        fun applyThinDashedGeofenceRingStyle(polygon: Polygon, density: Float = 1.5f) {
            ProximityRingStyle.applyDashedProximityRingStyle(polygon, density)
            polygon.fillPaint.color = Color.TRANSPARENT
            polygon.fillPaint.alpha = 0
        }

        /**
         * Softens non-primary / side-street traffic overlays across both Free-Drive (56% alpha,
         * 0.78 saturation, 0.72x width) and Active Navigation (46% alpha, 0.72 saturation,
         * 0.58x width) so cross-street congestion grids never wash out thermal heatmaps, upright
         * police markers, or the vehicle avatar.
         */
        fun applyActiveNavigationTrafficContrast(
            trafficTileOverlay: Overlay?,
            incidentsTileOverlay: Overlay?,
            nonRouteTrafficPolylines: Collection<Polyline> = emptyList(),
            isNavigating: Boolean,
            density: Float = 1.5f
        ): Int {
            val targetAlpha = if (isNavigating) {
                SIDE_STREET_TRAFFIC_ACTIVE_NAV_ALPHA
            } else {
                SIDE_STREET_TRAFFIC_FREE_DRIVE_ALPHA
            }
            val safeDensity = density.coerceAtLeast(1f)
            val targetWidthPx = (if (isNavigating) {
                SIDE_STREET_TRAFFIC_ACTIVE_NAV_WIDTH_DP
            } else {
                SIDE_STREET_TRAFFIC_FREE_DRIVE_WIDTH_DP
            }) * safeDensity

            val colorFilter = trafficColorFilterFor(isNavigating)

            (trafficTileOverlay as? TilesOverlay)?.setColorFilter(colorFilter)
            (incidentsTileOverlay as? TilesOverlay)?.setColorFilter(colorFilter)

            nonRouteTrafficPolylines.forEach { poly ->
                val baseColor = poly.outlinePaint.color
                poly.outlinePaint.color = Color.argb(
                    targetAlpha,
                    Color.red(baseColor),
                    Color.green(baseColor),
                    Color.blue(baseColor)
                )
                poly.outlinePaint.strokeWidth = targetWidthPx
            }
            return targetAlpha
        }

        fun breadcrumbTier(tripCount: Int): Int = when {
            tripCount >= 4 -> 4
            tripCount == 3 -> 3
            tripCount == 2 -> 2
            else -> 1
        }

        /**
         * Returns `(colorArgb, strokeWidthDp)` for a 7-day breadcrumb corridor based on repeat trips.
         * Restyled from bright coral-orange to a thinner, semi-transparent muted slate-blue base ramp
         * so past tracks never visually compete with upcoming turns or the cased cyan active route:
         * - 1x pass: Semi-transparent muted slate-blue (`1.9dp`)
         * - 2x passes: Semi-transparent muted slate-teal (`2.6dp`)
         * - 3x passes: Semi-transparent muted seafoam-slate (`3.3dp`)
         * - 4x+ passes: Semi-transparent muted warm amber (`4.1dp`)
         */
        fun styleForBreadcrumbTripCount(tripCount: Int): Pair<Int, Float> = when {
            tripCount >= 4 -> Color.argb(164, 198, 148, 76) to 4.1f
            tripCount == 3 -> Color.argb(148, 110, 174, 178) to 3.3f
            tripCount == 2 -> Color.argb(132, 96, 158, 194) to 2.6f
            else -> Color.argb(115, 100, 149, 188) to 1.9f
        }

        /**
         * Masks and suppresses breadcrumb segments within [maskRadiusMeters] (`20m` default) of the
         * active route polyline whenever active navigation is running, while leaving off-route
         * historical trails visible and preserving background recording in Room.
         */
        fun filterBreadcrumbsOutsideActiveRoute(
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint>,
            maskRadiusMeters: Double = ACTIVE_ROUTE_BREADCRUMB_MASK_METERS
        ): List<RenderedBreadcrumbSegment> {
            if (activeRoutePoints.size < 2 || segments.isEmpty()) return segments
            val corridorMask = buildActiveRouteCorridorCells(activeRoutePoints)
            return segments.filterNot { seg ->
                if (RouteBreadcrumbRepository.isSegmentWithinRouteCorridor(
                        segment = seg,
                        activeRoutePoints = activeRoutePoints,
                        maskRadiusMeters = maskRadiusMeters
                    )
                ) {
                    true
                } else if (corridorMask.isNotEmpty()) {
                    val midLat = (seg.startLat + seg.endLat) * 0.5
                    val midLng = (seg.startLng + seg.endLng) * 0.5
                    isPointInCellMask(seg.startLat, seg.startLng, corridorMask) ||
                        isPointInCellMask(midLat, midLng, corridorMask) ||
                        isPointInCellMask(seg.endLat, seg.endLng, corridorMask)
                } else {
                    false
                }
            }
        }

        private data class ChainSegmentMatch(
            val segIndex: Int,
            val nearPoint: LatLngPoint,
            val farPoint: LatLngPoint,
            val gapMeters: Double
        )

        private data class RawTierChain(
            val points: ArrayDeque<LatLngPoint>,
            var newestRecordedAtMs: Long
        )

        /**
         * Groups breadcrumb segments by visual tier (`1x`, `2x`, `3x`, `4x+`) and chains contiguous
         * or jitter-separated endpoints (bridging sample/road-snap gaps up to [CHAIN_CONNECT_MAX_METERS]
         * = 150 m) into continuous multi-point polylines. Applies Douglas-Peucker polyline
         * simplification to archived breadcrumb segments older than the active driving session
         * ([activeSessionCutoffMs]) so a full 7-day history renders smoothly at 60 fps on SYNC 4A.
         */
        fun batchSegmentsIntoChains(
            segments: List<RenderedBreadcrumbSegment>,
            activeSessionCutoffMs: Long = System.currentTimeMillis() - RouteBreadcrumbRepository.ARCHIVED_SESSION_CUTOFF_AGE_MS,
            simplifyToleranceMeters: Double = RouteBreadcrumbRepository.DEFAULT_SIMPLIFY_TOLERANCE_METERS
        ): List<BatchedBreadcrumbChain> {
            if (segments.isEmpty()) return emptyList()
            val byTier = segments.groupBy { breadcrumbTier(it.tripCount) }
            val mutableChainsByTier = LinkedHashMap<Int, MutableList<RawTierChain>>()

            for (tier in 1..4) {
                val tierSegs = byTier[tier] ?: continue
                val n = tierSegs.size
                val used = BooleanArray(n)
                val cellToIndices = HashMap<Long, MutableList<Int>>(n * 2)

                fun indexEndpoint(lat: Double, lng: Double, segIdx: Int) {
                    val latCell = kotlin.math.floor(lat / CHAIN_GRID_CELL_DEG).toLong()
                    val lngCell = kotlin.math.floor(lng / CHAIN_GRID_CELL_DEG).toLong()
                    val key = packGridCell(latCell, lngCell)
                    cellToIndices.getOrPut(key) { mutableListOf() }.add(segIdx)
                }

                for (i in 0 until n) {
                    val s = tierSegs[i]
                    indexEndpoint(s.startLat, s.startLng, i)
                    indexEndpoint(s.endLat, s.endLng, i)
                }

                fun findConnectingSegment(anchor: LatLngPoint): ChainSegmentMatch? {
                    val baseLat = kotlin.math.floor(anchor.lat / CHAIN_GRID_CELL_DEG).toLong()
                    val baseLng = kotlin.math.floor(anchor.lng / CHAIN_GRID_CELL_DEG).toLong()
                    var bestMatch: ChainSegmentMatch? = null
                    var bestDistMeters = CHAIN_CONNECT_MAX_METERS

                    for (dLat in -1L..1L) {
                        for (dLng in -2L..2L) {
                            val candidates = cellToIndices[packGridCell(baseLat + dLat, baseLng + dLng)] ?: continue
                            for (idx in candidates) {
                                if (used[idx]) continue
                                val cand = tierSegs[idx]
                                val candStart = LatLngPoint(cand.startLat, cand.startLng)
                                val candEnd = LatLngPoint(cand.endLat, cand.endLng)
                                val startDist = AheadFilter.haversineMeters(anchor, candStart)
                                if (startDist <= bestDistMeters) {
                                    bestDistMeters = startDist
                                    bestMatch = ChainSegmentMatch(idx, candStart, candEnd, startDist)
                                }
                                val endDist = AheadFilter.haversineMeters(anchor, candEnd)
                                if (endDist <= bestDistMeters) {
                                    bestDistMeters = endDist
                                    bestMatch = ChainSegmentMatch(idx, candEnd, candStart, endDist)
                                }
                            }
                        }
                    }
                    return bestMatch
                }

                val tierChains = mutableListOf<RawTierChain>()
                for (i in 0 until n) {
                    if (used[i]) continue
                    used[i] = true
                    val seed = tierSegs[i]
                    val chain = ArrayDeque<LatLngPoint>()
                    chain.addLast(LatLngPoint(seed.startLat, seed.startLng))
                    chain.addLast(LatLngPoint(seed.endLat, seed.endLng))
                    var newestAtMs = seed.lastRecordedAtMs

                    // Extend forward from tail (bridging minor GPS jitter & gaps <= 150 m)
                    while (true) {
                        val match = findConnectingSegment(chain.last()) ?: break
                        used[match.segIndex] = true
                        val matchedSeg = tierSegs[match.segIndex]
                        if (matchedSeg.lastRecordedAtMs > newestAtMs) {
                            newestAtMs = matchedSeg.lastRecordedAtMs
                        }
                        if (match.gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                            chain.addLast(match.nearPoint)
                        }
                        chain.addLast(match.farPoint)
                    }
                    // Extend backward from head
                    while (true) {
                        val match = findConnectingSegment(chain.first()) ?: break
                        used[match.segIndex] = true
                        val matchedSeg = tierSegs[match.segIndex]
                        if (matchedSeg.lastRecordedAtMs > newestAtMs) {
                            newestAtMs = matchedSeg.lastRecordedAtMs
                        }
                        if (match.gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                            chain.addFirst(match.nearPoint)
                        }
                        chain.addFirst(match.farPoint)
                    }
                    tierChains.add(RawTierChain(points = chain, newestRecordedAtMs = newestAtMs))
                }
                mutableChainsByTier[tier] = tierChains
            }

            // Seam-stitch open chain endpoints across adjacent repeat-pass tiers when separated by
            // 3–150 m so tier transitions never show a visual gap while higher tiers stay on top.
            for (lowerTier in 1..3) {
                val lowerChains = mutableChainsByTier[lowerTier] ?: continue
                val higherEndpoints = mutableListOf<LatLngPoint>()
                for (higherTier in (lowerTier + 1)..4) {
                    mutableChainsByTier[higherTier]?.forEach { higherChain ->
                        if (higherChain.points.size >= 2) {
                            higherEndpoints.add(higherChain.points.first())
                            higherEndpoints.add(higherChain.points.last())
                        }
                    }
                }
                if (higherEndpoints.isEmpty()) continue
                lowerChains.forEach { rawChain ->
                    val chain = rawChain.points
                    if (chain.size < 2) return@forEach
                    val head = chain.first()
                    var bestHeadBridge: LatLngPoint? = null
                    var bestHeadDist = CHAIN_CONNECT_MAX_METERS
                    for (ep in higherEndpoints) {
                        val d = AheadFilter.haversineMeters(head, ep)
                        if (d <= CHAIN_SNAP_DEDUPE_METERS) {
                            bestHeadBridge = null
                            break
                        }
                        if (d <= bestHeadDist) {
                            bestHeadDist = d
                            bestHeadBridge = ep
                        }
                    }
                    if (bestHeadBridge != null) {
                        chain.addFirst(bestHeadBridge)
                    }

                    val tail = chain.last()
                    var bestTailBridge: LatLngPoint? = null
                    var bestTailDist = CHAIN_CONNECT_MAX_METERS
                    for (ep in higherEndpoints) {
                        val d = AheadFilter.haversineMeters(tail, ep)
                        if (d <= CHAIN_SNAP_DEDUPE_METERS) {
                            bestTailBridge = null
                            break
                        }
                        if (d <= bestTailDist) {
                            bestTailDist = d
                            bestTailBridge = ep
                        }
                    }
                    if (bestTailBridge != null) {
                        chain.addLast(bestTailBridge)
                    }
                }
            }

            val result = mutableListOf<BatchedBreadcrumbChain>()
            for (tier in 1..4) {
                mutableChainsByTier[tier]?.forEach { rawChain ->
                    val rawPoints = rawChain.points.toList()
                    val finalPoints = if (rawChain.newestRecordedAtMs in 1 until activeSessionCutoffMs &&
                        rawPoints.size > 2
                    ) {
                        RouteBreadcrumbRepository.simplifyDouglasPeucker(
                            points = rawPoints,
                            toleranceMeters = simplifyToleranceMeters
                        )
                    } else {
                        rawPoints
                    }
                    result.add(BatchedBreadcrumbChain(tier = tier, points = finalPoints))
                }
            }
            return result
        }

        /**
         * Computes the live leading-edge breadcrumb segment connecting the nearest recent visible
         * breadcrumb endpoint (or active-session anchor within [CHAIN_CONNECT_MAX_METERS] = 150 m)
         * directly to [liveAvatarPoint]. Returns null when masked by an active navigation corridor
         * (within 20m) or when no anchor lies within 150 m.
         */
        fun computeLiveTailSegment(
            liveAvatarPoint: LatLngPoint,
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint> = emptyList(),
            sessionAnchorPoint: LatLngPoint? = null
        ): LiveBreadcrumbTail? {
            if (activeRoutePoints.size >= 2) {
                if (RouteBreadcrumbRepository.distanceToPolylineMeters(liveAvatarPoint, activeRoutePoints) <= ACTIVE_ROUTE_BREADCRUMB_MASK_METERS) {
                    return null
                }
                val corridorMask = buildActiveRouteCorridorCells(activeRoutePoints)
                if (corridorMask.isNotEmpty() && isPointInCellMask(liveAvatarPoint.lat, liveAvatarPoint.lng, corridorMask)) {
                    return null
                }
            }

            val visibleSegments = filterBreadcrumbsOutsideActiveRoute(segments, activeRoutePoints)
            var bestAnchor: LatLngPoint? = null
            var bestTier = 1
            var bestDistMeters = CHAIN_CONNECT_MAX_METERS
            var bestRecordedAtMs = Long.MIN_VALUE

            for (seg in visibleSegments) {
                val sPt = LatLngPoint(seg.startLat, seg.startLng)
                val ePt = LatLngPoint(seg.endLat, seg.endLng)
                val dStart = AheadFilter.haversineMeters(liveAvatarPoint, sPt)
                val dEnd = AheadFilter.haversineMeters(liveAvatarPoint, ePt)
                val (candPt, candDist) = if (dStart <= dEnd) sPt to dStart else ePt to dEnd
                if (candDist > CHAIN_CONNECT_MAX_METERS) continue

                val isClearlyCloser = candDist + 8.0 < bestDistMeters
                val isSimilarDistanceAndNewer = kotlin.math.abs(candDist - bestDistMeters) <= 8.0 &&
                    seg.lastRecordedAtMs > bestRecordedAtMs
                if (bestAnchor == null || isClearlyCloser || isSimilarDistanceAndNewer) {
                    bestAnchor = candPt
                    bestTier = breadcrumbTier(seg.tripCount)
                    bestDistMeters = candDist
                    bestRecordedAtMs = seg.lastRecordedAtMs
                }
            }

            if (bestAnchor != null && bestDistMeters >= 0.5) {
                return LiveBreadcrumbTail(
                    tier = bestTier,
                    points = listOf(bestAnchor, liveAvatarPoint)
                )
            }

            if (sessionAnchorPoint != null) {
                if (activeRoutePoints.size >= 2 &&
                    RouteBreadcrumbRepository.distanceToPolylineMeters(sessionAnchorPoint, activeRoutePoints) <= ACTIVE_ROUTE_BREADCRUMB_MASK_METERS
                ) {
                    return null
                }
                val sessionDist = AheadFilter.haversineMeters(liveAvatarPoint, sessionAnchorPoint)
                if (sessionDist in 1.5..CHAIN_CONNECT_MAX_METERS) {
                    return LiveBreadcrumbTail(
                        tier = 1,
                        points = listOf(sessionAnchorPoint, liveAvatarPoint)
                    )
                }
            }

            return null
        }

        private fun buildActiveRouteCorridorCells(routePoints: List<LatLngPoint>): HashSet<Long> {
            val cells = HashSet<Long>((routePoints.size * 4).coerceAtLeast(64))
            val stepDeg = ROUTE_MASK_CELL_DEG * 0.5
            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                val span = maxOf(kotlin.math.abs(b.lat - a.lat), kotlin.math.abs(b.lng - a.lng))
                val steps = kotlin.math.ceil(span / stepDeg).toInt().coerceIn(1, 240)
                for (s in 0..steps) {
                    val t = s.toDouble() / steps.toDouble()
                    val lat = a.lat + (b.lat - a.lat) * t
                    val lng = a.lng + (b.lng - a.lng) * t
                    val cLat = kotlin.math.floor(lat / ROUTE_MASK_CELL_DEG).toLong()
                    val cLng = kotlin.math.floor(lng / ROUTE_MASK_CELL_DEG).toLong()
                    cells.add(packGridCell(cLat, cLng))
                }
            }
            return cells
        }

        private fun isPointInCellMask(lat: Double, lng: Double, mask: HashSet<Long>): Boolean {
            val cLat = kotlin.math.floor(lat / ROUTE_MASK_CELL_DEG).toLong()
            val cLng = kotlin.math.floor(lng / ROUTE_MASK_CELL_DEG).toLong()
            return packGridCell(cLat, cLng) in mask
        }

        private fun packGridCell(latIdx: Long, lngIdx: Long): Long =
            (latIdx shl 32) xor (lngIdx and 0xFFFF_FFFFL)

        fun colorForRiskTier(tier: RiskTier): Int = when (tier) {
            RiskTier.LOW -> ACTIVE_ROUTE_PRIMARY_CYAN_ARGB
            RiskTier.MODERATE -> Color.argb(255, 255, 184, 0)
            RiskTier.HIGH -> Color.argb(255, 255, 107, 53)
            RiskTier.CRITICAL -> Color.argb(255, 255, 59, 92)
        }

        fun computeBreadcrumbsSignature(
            showBreadcrumbs: Boolean,
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint> = emptyList()
        ): Int {
            if (!showBreadcrumbs) return -1
            var hash = segments.size
            segments.take(24).forEach { seg ->
                hash = 31 * hash + (seg.startLat * 10000).toInt()
                hash = 31 * hash + (seg.endLng * 10000).toInt()
                hash = 31 * hash + seg.tripCount
            }
            if (segments.isNotEmpty()) {
                hash = 31 * hash + segments.last().tripCount
                hash = 31 * hash + (segments.last().lastRecordedAtMs / 1000L).toInt()
            }
            // Include active route corridor fingerprint so breadcrumbs mask/unmask cleanly
            // whenever navigation starts, reroutes, or ends.
            hash = 31 * hash + activeRoutePoints.size
            if (activeRoutePoints.size >= 2) {
                val first = activeRoutePoints.first()
                val mid = activeRoutePoints[activeRoutePoints.size / 2]
                val last = activeRoutePoints.last()
                hash = 31 * hash + (first.lat * 10000).toInt()
                hash = 31 * hash + (first.lng * 10000).toInt()
                hash = 31 * hash + (mid.lat * 10000).toInt()
                hash = 31 * hash + (mid.lng * 10000).toInt()
                hash = 31 * hash + (last.lat * 10000).toInt()
                hash = 31 * hash + (last.lng * 10000).toInt()
            }
            return hash
        }

        fun computeCameraSignature(
            speedCamEnabled: Boolean,
            redLightCamEnabled: Boolean,
            cameras: List<TrafficCamera>,
            hazardIconScale: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE,
            fadeSignature: Int = 0
        ): Int {
            var hash = (if (speedCamEnabled) 1 else 0) + (if (redLightCamEnabled) 2 else 0)
            hash = 31 * hash + (hazardIconScale * 100f).roundToInt()
            hash = 31 * hash + fadeSignature
            hash = 31 * hash + cameras.size
            cameras.forEach { cam ->
                hash = 31 * hash + cam.id.hashCode()
                hash = 31 * hash + cam.type.ordinal
            }
            return hash
        }

        fun computeRouteSignature(
            routePoints: List<LatLngPoint>,
            threatSegments: List<ThreatRouteSegment>
        ): Int {
            var hash = routePoints.size
            if (routePoints.isNotEmpty()) {
                val first = routePoints.first()
                val last = routePoints.last()
                hash = 31 * hash + (first.lat * 10000).toInt()
                hash = 31 * hash + (first.lng * 10000).toInt()
                hash = 31 * hash + (last.lat * 10000).toInt()
                hash = 31 * hash + (last.lng * 10000).toInt()
            }
            hash = 31 * hash + threatSegments.size
            threatSegments.forEach { seg ->
                hash = 31 * hash + seg.riskTier.ordinal
                hash = 31 * hash + seg.points.size
            }
            return hash
        }

        fun computeAircraftSignature(
            showAircraft: Boolean,
            targets: List<AircraftTarget>
        ): Int {
            if (!showAircraft) return -1
            var hash = targets.size
            targets.forEach { t ->
                hash = 31 * hash + t.icao24.hashCode()
                hash = 31 * hash + (t.lat * 1000).toInt()
                hash = 31 * hash + (t.lng * 1000).toInt()
                hash = 31 * hash + (if (t.isLikelyLawEnforcementOrbit) 1 else 0)
                hash = 31 * hash + (if (t.orbitDetected) 2 else 0)
            }
            return hash
        }

        /**
         * Deterministically enforces the Android Auto map overlay stack order from bottom to top:
         * 1. Base / Satellite tiles & vector labels + Weather + Traffic tiles + Heatmap tiles
         *    (reduced heatmap alpha & de-emphasized side-street traffic during active navigation)
         * 2. Persistent 7-day breadcrumbs (muted slate-blue, masked within 20m of active route)
         * 3. Concentric geofence / proximity rings (thin 1dp, ~25% alpha dashed muted rings)
         * 4. Non-route traffic polylines (de-emphasized on non-route side streets during active nav)
         * 5. Active navigation cyan route polyline (with a dark high-contrast outer casing)
         * 6. Enlarged upright Hazard / Police / Camera markers (with dark outer stroke/halo) & zone badges
         * 7. Blue Mach-E vehicle avatar (strictly on top of all map layers, with route-overview delta pills preserved when route-overview mode is active)
         */
        fun enforcePersistentLayerOrder(
            overlays: MutableList<Overlay>,
            vectorLabelOverlay: Overlay? = null,
            labelTileOverlay: Overlay? = null,
            weatherTileOverlay: Overlay? = null,
            trafficTileOverlay: Overlay? = null,
            incidentsTileOverlay: Overlay? = null,
            rfHeatmapOverlay: HeatmapOsmdroidOverlay? = null,
            sabreHeatmapOverlay: HeatmapOsmdroidOverlay? = null,
            breadcrumbOverlays: Collection<Overlay> = emptyList(),
            geofenceOverlays: Collection<Overlay> = emptyList(),
            trafficPolylineOverlays: Collection<Overlay> = emptyList(),
            routeOverlays: Collection<Overlay> = emptyList(),
            zoneBadgeOverlay: Overlay? = null,
            vehicleMarker: Overlay? = null,
            routeOverviewPillMarkers: Collection<Overlay> = emptyList(),
            isActiveNavigation: Boolean = routeOverlays.isNotEmpty()
        ) {
            applyActiveNavigationHeatmapAlpha(
                rfHeatmapOverlay = rfHeatmapOverlay,
                sabreHeatmapOverlay = sabreHeatmapOverlay,
                isNavigating = isActiveNavigation
            )
            applyActiveNavigationTrafficContrast(
                trafficTileOverlay = trafficTileOverlay,
                incidentsTileOverlay = incidentsTileOverlay,
                nonRouteTrafficPolylines = trafficPolylineOverlays.filterIsInstance<Polyline>(),
                isNavigating = isActiveNavigation
            )
            if (overlays.size <= 1) return

            val breadcrumbSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            breadcrumbOverlays.forEach { breadcrumbSet.add(it) }
            val geofenceSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            geofenceOverlays.forEach { geofenceSet.add(it) }
            val trafficPolySet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            trafficPolylineOverlays.forEach { trafficPolySet.add(it) }
            val routeSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            routeOverlays.forEach { routeSet.add(it) }
            val pillSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            routeOverviewPillMarkers.forEach { pillSet.add(it) }

            val tier0Labels = ArrayList<Overlay>(2)
            val tier1Weather = ArrayList<Overlay>(1)
            val tier2TrafficTiles = ArrayList<Overlay>(2)
            val tier3Heatmaps = ArrayList<Overlay>(2)
            val tier4Breadcrumbs = ArrayList<Overlay>()
            val tier5GeofenceRings = ArrayList<Overlay>()
            val tier6TrafficPolylines = ArrayList<Overlay>()
            val tier7ActiveRoutes = ArrayList<Overlay>()
            val tier8MarkersAndHazards = ArrayList<Overlay>()
            val tier9ZoneBadges = ArrayList<Overlay>(1)
            val tier10Vehicle = ArrayList<Overlay>(1)
            val tier11RoutePills = ArrayList<Overlay>()

            for (i in overlays.indices) {
                val ov = overlays[i]
                when {
                    ov === vectorLabelOverlay || ov === labelTileOverlay -> tier0Labels.add(ov)
                    ov === weatherTileOverlay -> tier1Weather.add(ov)
                    ov === trafficTileOverlay || ov === incidentsTileOverlay -> tier2TrafficTiles.add(ov)
                    ov === rfHeatmapOverlay || ov === sabreHeatmapOverlay || ov is HeatmapOsmdroidOverlay -> tier3Heatmaps.add(ov)
                    ov in pillSet -> tier11RoutePills.add(ov)
                    ov === vehicleMarker -> tier10Vehicle.add(ov)
                    ov === zoneBadgeOverlay -> tier9ZoneBadges.add(ov)
                    ov in routeSet -> tier7ActiveRoutes.add(ov)
                    ov in trafficPolySet -> tier6TrafficPolylines.add(ov)
                    ov in geofenceSet || ov is Polygon -> {
                        if (ov is Polygon && ov.fillPaint.alpha != 0) {
                            ov.fillPaint.color = Color.TRANSPARENT
                            ov.fillPaint.alpha = 0
                        }
                        tier5GeofenceRings.add(ov)
                    }
                    ov in breadcrumbSet || ov is Polyline -> tier4Breadcrumbs.add(ov)
                    else -> tier8MarkersAndHazards.add(ov)
                }
            }

            // Guarantee deterministic internal order within pinned tiers
            if (tier0Labels.size == 2 && vectorLabelOverlay != null && tier0Labels[0] !== vectorLabelOverlay) {
                tier0Labels.reverse()
            }
            if (tier2TrafficTiles.size == 2 && trafficTileOverlay != null && tier2TrafficTiles[0] !== trafficTileOverlay) {
                tier2TrafficTiles.reverse()
            }
            if (tier3Heatmaps.size > 1) {
                tier3Heatmaps.sortBy { ov ->
                    when {
                        ov === rfHeatmapOverlay -> 0
                        ov === sabreHeatmapOverlay -> 1
                        ov is HeatmapOsmdroidOverlay && ov.layerId == HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF -> 0
                        ov is HeatmapOsmdroidOverlay && ov.layerId == HeatmapOsmdroidOverlay.LAYER_ID_SABRE_TRAP -> 1
                        else -> 2
                    }
                }
            }

            val ordered = ArrayList<Overlay>(overlays.size).apply {
                addAll(tier0Labels)
                addAll(tier1Weather)
                addAll(tier2TrafficTiles)
                addAll(tier3Heatmaps)
                addAll(tier4Breadcrumbs)
                addAll(tier5GeofenceRings)
                addAll(tier6TrafficPolylines)
                addAll(tier7ActiveRoutes)
                addAll(tier8MarkersAndHazards)
                addAll(tier9ZoneBadges)
                addAll(tier10Vehicle)
                addAll(tier11RoutePills)
            }

            // Skip mutating OSMDroid's list when already strictly ordered
            var identical = ordered.size == overlays.size
            if (identical) {
                for (i in ordered.indices) {
                    if (ordered[i] !== overlays[i]) {
                        identical = false
                        break
                    }
                }
            }
            if (!identical) {
                overlays.clear()
                overlays.addAll(ordered)
            }
        }
    }
}
