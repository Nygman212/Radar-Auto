package com.example.auto

import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.sabre.AheadFilter
import com.example.service.TomTomRoadSnapper
import com.example.state.AircraftTarget
import com.example.state.LatLngPoint
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RiskTier
import com.example.state.ThreatRouteSegment
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale

/**
 * Signature-gated OSMDroid map overlay helper shared between Android Auto [RadarNavScreen]
 * and Phone Map UI so 1Hz telemetry updates never trigger redundant polyline/marker rebuilds.
 *
 * Manages:
 * - 7-Day Breadcrumb Route Trails (Cyan 1x -> Teal/Gold 2-3x -> Warm Amber 4x+ thickening)
 * - Active Navigation Route Corridor & Risk Segments
 * - Speed & Red-Light Traffic Camera Markers
 * - ADS-B Aircraft Markers
 * - Deterministic persistent layer z-ordering keeping RF & WzSabre heatmaps above base/satellite/traffic
 *   and below active routes, vehicle avatar, and route-overview delta pills.
 */
class CarMapOverlayRenderer {

    private val breadcrumbPolylines = mutableListOf<Polyline>()
    private var liveBreadcrumbTailPolyline: Polyline? = null
    private val routePolylines = mutableListOf<Polyline>()
    private val cameraMarkers = mutableListOf<Marker>()
    private val aircraftMarkers = mutableListOf<Marker>()
    private var lastBreadcrumbSig: Int? = null
    private var lastRouteSig: Int? = null
    private var lastCameraSig: Int? = null
    private var lastAircraftSig: Int? = null

    fun routeOverlayList(): List<Overlay> = routePolylines.toList()

    fun breadcrumbOverlayList(): List<Overlay> = buildList(breadcrumbPolylines.size + 1) {
        addAll(breadcrumbPolylines)
        liveBreadcrumbTailPolyline?.let { add(it) }
    }

    fun renderBreadcrumbs7Day(
        map: MapView,
        showBreadcrumbs: Boolean,
        segments: List<RenderedBreadcrumbSegment>,
        density: Float = 1.5f,
        activeRoutePoints: List<LatLngPoint> = emptyList()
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
            // Suppress breadcrumbs lying along the active navigation corridor (while continuing
            // to record them in Room for later display) so the active route stays crisp and uncluttered.
            val visibleSegments = filterBreadcrumbsOutsideActiveRoute(segments, activeRoutePoints)
            if (visibleSegments.isEmpty()) return true

            // Merge contiguous and <= 150 m bridged segments into continuous multi-point polylines
            // to eliminate fragmented dashes and boost Android Auto map FPS. Draw lighter tiers
            // first so frequent Warm Amber corridors render cleanly on top.
            val chains = batchSegmentsIntoChains(visibleSegments)
            val minInsertIndex = (map.overlays.indexOfLast {
                it is TomTomVectorLabelOverlay || it is TilesOverlay || it is HeatmapOsmdroidOverlay
            } + 1).coerceIn(0, map.overlays.size)
            val insertIndex = routePolylines.firstOrNull()?.let { firstRoute ->
                map.overlays.indexOf(firstRoute).takeIf { it >= minInsertIndex }
            } ?: map.overlays.size.coerceAtLeast(minInsertIndex)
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
     */
    fun updateLiveBreadcrumbTail(
        map: MapView,
        showBreadcrumbs: Boolean,
        liveAvatarPoint: LatLngPoint?,
        segments: List<RenderedBreadcrumbSegment>,
        density: Float = 1.5f,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        sessionAnchorPoint: LatLngPoint? = null
    ): Boolean {
        val tail = if (showBreadcrumbs && liveAvatarPoint != null) {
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

    private fun insertLiveTailOverlay(map: MapView, poly: Polyline) {
        val minInsertIndex = (map.overlays.indexOfLast {
            it is TomTomVectorLabelOverlay || it is TilesOverlay || it is HeatmapOsmdroidOverlay
        } + 1).coerceIn(0, map.overlays.size)
        val afterBreadcrumbs = breadcrumbPolylines.lastOrNull()?.let { lastCrumb ->
            map.overlays.indexOf(lastCrumb).takeIf { it >= 0 }?.plus(1)
        }
        val beforeRoutes = routePolylines.firstOrNull()?.let { firstRoute ->
            map.overlays.indexOf(firstRoute).takeIf { it >= minInsertIndex }
        }
        val targetIndex = (afterBreadcrumbs ?: beforeRoutes ?: map.overlays.size)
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
            threatSegments.forEach { seg ->
                val snappedSegPts = TomTomRoadSnapper.cleanPlannedRouteGeometry(seg.points)
                if (snappedSegPts.size >= 2) {
                    val colorArgb = colorForRiskTier(seg.riskTier)
                    val poly = Polyline(map).apply {
                        setPoints(snappedSegPts.map { GeoPoint(it.lat, it.lng) })
                        outlinePaint.color = colorArgb
                        outlinePaint.strokeWidth = 11f
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                        outlinePaint.strokeJoin = Paint.Join.ROUND
                    }
                    routePolylines.add(poly)
                    map.overlays.add(poly)
                }
            }
        } else if (routePoints.size >= 2) {
            val snappedRoutePts = TomTomRoadSnapper.cleanPlannedRouteGeometry(routePoints)
            val poly = Polyline(map).apply {
                setPoints(snappedRoutePts.map { GeoPoint(it.lat, it.lng) })
                outlinePaint.color = Color.argb(190, 0, 229, 255)
                outlinePaint.strokeWidth = 10f
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            routePolylines.add(poly)
            map.overlays.add(poly)
        }
        return true
    }

    fun renderTrafficCameras(
        map: MapView,
        cameras: List<TrafficCamera>,
        speedCamEnabled: Boolean,
        redLightCamEnabled: Boolean,
        circleIconFactory: (fillArgb: Int, strokeArgb: Int, sizePx: Int) -> Drawable
    ): Boolean {
        val visible = cameras.filter { cam ->
            when (cam.type) {
                TrafficCameraType.SPEED_CAMERA -> speedCamEnabled
                TrafficCameraType.RED_LIGHT_CAMERA -> redLightCamEnabled
                TrafficCameraType.COMBINED -> speedCamEnabled || redLightCamEnabled
            }
        }.take(60)
        val nextSig = computeCameraSignature(speedCamEnabled, redLightCamEnabled, visible)
        if (lastCameraSig == nextSig) return false
        lastCameraSig = nextSig

        if (cameraMarkers.isNotEmpty()) {
            map.overlays.removeAll(cameraMarkers)
            cameraMarkers.clear()
        }

        visible.forEach { cam ->
            val fill = when (cam.type) {
                TrafficCameraType.SPEED_CAMERA -> Color.rgb(168, 85, 247) // Vivid Violet
                TrafficCameraType.RED_LIGHT_CAMERA -> Color.rgb(239, 68, 68) // Crimson Red
                TrafficCameraType.COMBINED -> Color.rgb(245, 158, 11) // Warm Amber
            }
            val limitPart = cam.speedLimitMph?.let { " • Limit $it mph" }.orEmpty()
            val roadPart = cam.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
            val marker = Marker(map).apply {
                position = GeoPoint(cam.lat, cam.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                isFlat = false
                rotation = 0f
                title = cam.type.label
                snippet = "${cam.source}$limitPart$roadPart"
                icon = circleIconFactory(fill, Color.WHITE, 24)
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
        routePolylines.clear()
        cameraMarkers.clear()
        aircraftMarkers.clear()
        lastBreadcrumbSig = null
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
        private const val ROUTE_MASK_CELL_DEG = 0.00042 // ~46m quantization cell
        const val CHAIN_CONNECT_MAX_METERS: Double = 150.0
        private const val CHAIN_SNAP_DEDUPE_METERS: Double = 3.0
        private const val CHAIN_GRID_CELL_DEG = 0.00145 // ~160m latitude bucket for <=150m bridging

        fun breadcrumbTier(tripCount: Int): Int = when {
            tripCount >= 4 -> 4
            tripCount == 3 -> 3
            tripCount == 2 -> 2
            else -> 1
        }

        /**
         * Returns `(colorArgb, strokeWidthDp)` for a 7-day breadcrumb corridor based on repeat trips:
         * - 1x pass: Cyan (`3.5dp`)
         * - 2-3x passes: Teal-Gold (`5.5dp`)
         * - 4x+ passes: Warm Amber (`8.0dp`)
         */
        fun styleForBreadcrumbTripCount(tripCount: Int): Pair<Int, Float> = when {
            tripCount >= 4 -> Color.argb(242, 245, 158, 11) to 8.0f
            tripCount == 3 -> Color.argb(222, 250, 204, 21) to 6.0f
            tripCount == 2 -> Color.argb(205, 45, 212, 191) to 5.2f
            else -> Color.argb(165, 0, 229, 255) to 3.5f
        }

        /**
         * Filters out breadcrumb segments that lie along the active navigation corridor (~50–65m
         * half-width spatial grid mask), while leaving off-route historical trails visible and
         * preserving background recording in Room for post-navigation display.
         */
        fun filterBreadcrumbsOutsideActiveRoute(
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint>
        ): List<RenderedBreadcrumbSegment> {
            if (activeRoutePoints.size < 2 || segments.isEmpty()) return segments
            val corridorMask = buildActiveRouteCorridorCells(activeRoutePoints)
            if (corridorMask.isEmpty()) return segments
            return segments.filterNot { seg ->
                val midLat = (seg.startLat + seg.endLat) * 0.5
                val midLng = (seg.startLng + seg.endLng) * 0.5
                isPointInCellMask(seg.startLat, seg.startLng, corridorMask) ||
                    isPointInCellMask(midLat, midLng, corridorMask) ||
                    isPointInCellMask(seg.endLat, seg.endLng, corridorMask)
            }
        }

        private data class ChainSegmentMatch(
            val segIndex: Int,
            val nearPoint: LatLngPoint,
            val farPoint: LatLngPoint,
            val gapMeters: Double
        )

        /**
         * Groups breadcrumb segments by visual tier (`1x`, `2x`, `3x`, `4x+`) and chains contiguous
         * or jitter-separated endpoints (bridging sample/road-snap gaps up to [CHAIN_CONNECT_MAX_METERS]
         * = 150 m) into continuous multi-point polylines. Also bridges cross-tier boundary seams
         * (`3..150 m`) underneath higher tiers so the orange trail never fragments into disconnected
         * dashes. Returned chains are ordered lightest (`1x`) to heaviest (`4x+`).
         */
        fun batchSegmentsIntoChains(
            segments: List<RenderedBreadcrumbSegment>
        ): List<BatchedBreadcrumbChain> {
            if (segments.isEmpty()) return emptyList()
            val byTier = segments.groupBy { breadcrumbTier(it.tripCount) }
            val mutableChainsByTier = LinkedHashMap<Int, MutableList<ArrayDeque<LatLngPoint>>>()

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

                val tierChains = mutableListOf<ArrayDeque<LatLngPoint>>()
                for (i in 0 until n) {
                    if (used[i]) continue
                    used[i] = true
                    val seed = tierSegs[i]
                    val chain = ArrayDeque<LatLngPoint>()
                    chain.addLast(LatLngPoint(seed.startLat, seed.startLng))
                    chain.addLast(LatLngPoint(seed.endLat, seed.endLng))

                    // Extend forward from tail (bridging minor GPS jitter & gaps <= 150 m)
                    while (true) {
                        val match = findConnectingSegment(chain.last()) ?: break
                        used[match.segIndex] = true
                        if (match.gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                            chain.addLast(match.nearPoint)
                        }
                        chain.addLast(match.farPoint)
                    }
                    // Extend backward from head
                    while (true) {
                        val match = findConnectingSegment(chain.first()) ?: break
                        used[match.segIndex] = true
                        if (match.gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                            chain.addFirst(match.nearPoint)
                        }
                        chain.addFirst(match.farPoint)
                    }
                    tierChains.add(chain)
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
                        if (higherChain.size >= 2) {
                            higherEndpoints.add(higherChain.first())
                            higherEndpoints.add(higherChain.last())
                        }
                    }
                }
                if (higherEndpoints.isEmpty()) continue
                lowerChains.forEach { chain ->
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
                mutableChainsByTier[tier]?.forEach { chain ->
                    result.add(BatchedBreadcrumbChain(tier = tier, points = chain.toList()))
                }
            }
            return result
        }

        /**
         * Computes the live leading-edge breadcrumb segment connecting the nearest recent visible
         * breadcrumb endpoint (or active-session anchor within [CHAIN_CONNECT_MAX_METERS] = 150 m)
         * directly to [liveAvatarPoint]. Returns null when masked by an active navigation corridor
         * or when no anchor lies within 150 m.
         */
        fun computeLiveTailSegment(
            liveAvatarPoint: LatLngPoint,
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint> = emptyList(),
            sessionAnchorPoint: LatLngPoint? = null
        ): LiveBreadcrumbTail? {
            if (activeRoutePoints.size >= 2) {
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
            val cells = HashSet<Long>((routePoints.size * 6).coerceAtLeast(64))
            val stepDeg = ROUTE_MASK_CELL_DEG * 0.75
            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                val span = maxOf(kotlin.math.abs(b.lat - a.lat), kotlin.math.abs(b.lng - a.lng))
                val steps = kotlin.math.ceil(span / stepDeg).toInt().coerceIn(1, 200)
                for (s in 0..steps) {
                    val t = s.toDouble() / steps.toDouble()
                    val lat = a.lat + (b.lat - a.lat) * t
                    val lng = a.lng + (b.lng - a.lng) * t
                    val cLat = kotlin.math.floor(lat / ROUTE_MASK_CELL_DEG).toLong()
                    val cLng = kotlin.math.floor(lng / ROUTE_MASK_CELL_DEG).toLong()
                    for (dLat in -1L..1L) {
                        for (dLng in -1L..1L) {
                            cells.add(packGridCell(cLat + dLat, cLng + dLng))
                        }
                    }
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
            RiskTier.LOW -> Color.argb(195, 0, 229, 255)
            RiskTier.MODERATE -> Color.argb(225, 255, 184, 0)
            RiskTier.HIGH -> Color.argb(235, 255, 107, 53)
            RiskTier.CRITICAL -> Color.argb(245, 255, 59, 92)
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
            cameras: List<TrafficCamera>
        ): Int {
            var hash = (if (speedCamEnabled) 1 else 0) + (if (redLightCamEnabled) 2 else 0)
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
         * Deterministically enforces the Android Auto map overlay stack order without removing any
         * existing overlays:
         * 0. Base upright vector labels & label tiles
         * 1. Weather radar tiles
         * 2. Live traffic flow & traffic incident tiles
         * 3. Persistent RF & WzSabre heatmaps (strictly ABOVE base/satellite/traffic, BELOW routes & avatar)
         * 4. Dashed geofence/hotspot polygons & 7-day breadcrumb trails
         * 5. Active route corridor & route-overview polylines
         * 6. Point markers (cameras, POIs, aircraft, incidents, SABRE, overview pins) & other custom layers
         * 7. Zone center pill badges
         * 8. Vehicle avatar
         * 9. Route-overview delta/ETA pills (3:40 PM baseline preserved strictly on top)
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
            routeOverlays: Collection<Overlay> = emptyList(),
            zoneBadgeOverlay: Overlay? = null,
            vehicleMarker: Overlay? = null,
            routeOverviewPillMarkers: Collection<Overlay> = emptyList()
        ) {
            if (overlays.size <= 1) return

            val routeSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            routeOverlays.forEach { routeSet.add(it) }
            val pillSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Overlay, Boolean>())
            routeOverviewPillMarkers.forEach { pillSet.add(it) }

            val tier0Labels = ArrayList<Overlay>(2)
            val tier1Weather = ArrayList<Overlay>(1)
            val tier2Traffic = ArrayList<Overlay>(2)
            val tier3Heatmaps = ArrayList<Overlay>(2)
            val tier4MidLinesAndRings = ArrayList<Overlay>()
            val tier5Routes = ArrayList<Overlay>()
            val tier6MarkersAndOther = ArrayList<Overlay>()
            val tier7ZoneBadges = ArrayList<Overlay>(1)
            val tier8Vehicle = ArrayList<Overlay>(1)
            val tier9RoutePills = ArrayList<Overlay>()

            for (i in overlays.indices) {
                val ov = overlays[i]
                when {
                    ov === vectorLabelOverlay || ov === labelTileOverlay -> tier0Labels.add(ov)
                    ov === weatherTileOverlay -> tier1Weather.add(ov)
                    ov === trafficTileOverlay || ov === incidentsTileOverlay -> tier2Traffic.add(ov)
                    ov === rfHeatmapOverlay || ov === sabreHeatmapOverlay || ov is HeatmapOsmdroidOverlay -> tier3Heatmaps.add(ov)
                    ov in pillSet -> tier9RoutePills.add(ov)
                    ov === vehicleMarker -> tier8Vehicle.add(ov)
                    ov === zoneBadgeOverlay -> tier7ZoneBadges.add(ov)
                    ov in routeSet -> tier5Routes.add(ov)
                    ov is Polygon || ov is Polyline -> tier4MidLinesAndRings.add(ov)
                    else -> tier6MarkersAndOther.add(ov)
                }
            }

            // Guarantee deterministic internal order within pinned tiers
            if (tier0Labels.size == 2 && vectorLabelOverlay != null && tier0Labels[0] !== vectorLabelOverlay) {
                tier0Labels.reverse()
            }
            if (tier2Traffic.size == 2 && trafficTileOverlay != null && tier2Traffic[0] !== trafficTileOverlay) {
                tier2Traffic.reverse()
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
                addAll(tier2Traffic)
                addAll(tier3Heatmaps)
                addAll(tier4MidLinesAndRings)
                addAll(tier5Routes)
                addAll(tier6MarkersAndOther)
                addAll(tier7ZoneBadges)
                addAll(tier8Vehicle)
                addAll(tier9RoutePills)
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
