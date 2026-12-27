package com.example.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.lockout.LockoutEngine
import com.example.overlays.ProximityRingStyle
import com.example.overlays.TomTomVectorLabelOverlay
import com.example.overlays.WzSabreMarkerDrawables
import com.example.sabre.AheadFilter
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TomTomRoadSnapper
import com.example.service.TrafficCameraRepository
import com.example.state.AircraftTarget
import com.example.state.DetectorGpsPoi
import com.example.state.DetectorGpsPoiType
import com.example.state.LatLngPoint
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.RoadControlSource
import com.example.state.RoadControlType
import com.example.state.SabreAlertType
import com.example.state.ThreatRouteSegment
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleProfile
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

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
 * - deterministic persistent layer z-ordering from bottom to top on the map canvas.
 */
class CarMapOverlayRenderer {

    private val breadcrumbPolylines = mutableListOf<Polyline>()
    private var liveBreadcrumbTailCasingPolyline: Polyline? = null
    private var liveBreadcrumbTailPolyline: Polyline? = null
    private var deadReckoningPreviewPolyline: Polyline? = null
    private val routePolylines = mutableListOf<Polyline>()
    private val readOnlyRouteOverlays: List<Overlay> = Collections.unmodifiableList(routePolylines)
    private val breadcrumbOverlayScratch = ArrayList<Overlay>(32)
    private val cameraMarkers = mutableListOf<Marker>()
    private val userMarkMarkers = mutableListOf<Marker>()
    private val aircraftMarkers = mutableListOf<Marker>()
    private val roadControlMarkers = mutableListOf<Marker>()
    private var lastBreadcrumbSig: Int? = null
    private var lastDeadReckoningSig: Int? = null
    private var lastRouteSig: Int? = null
    private var lastCameraSig: Int? = null
    private var lastUserMarkSig: Int? = null
    private var lastAircraftSig: Int? = null
    private var lastRoadControlSig: Int? = null

    // Reusable per-instance drawing primitives & scratch buffers for 60fps camera/location ticks
    private val scratchPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scratchPath = Path()
    private val scratchRect = RectF()
    private val scratchSrcRect = Rect()
    private val scratchDstRect = Rect()
    private val scratchMatrix = Matrix()

    // Bounded multi-vertex live trail scratch state (zero per-tick heap allocations)
    private val liveTailHistoryLats = DoubleArray(MAX_LIVE_TAIL_VERTICES)
    private val liveTailHistoryLngs = DoubleArray(MAX_LIVE_TAIL_VERTICES)
    private val liveTailHistoryHeadings = FloatArray(MAX_LIVE_TAIL_VERTICES) { Float.NaN }
    private var liveTailHistoryCount: Int = 0
    private var liveTailLastSampleAtMs: Long = 0L
    private val liveTailRawLatsScratch = DoubleArray(MAX_LIVE_TAIL_VERTICES + 2)
    private val liveTailRawLngsScratch = DoubleArray(MAX_LIVE_TAIL_VERTICES + 2)
    private val liveTailGeoPool = ArrayList<GeoPoint>(MAX_LIVE_TAIL_VERTICES * 4 + 8).apply {
        repeat(MAX_LIVE_TAIL_VERTICES * 4 + 8) { add(GeoPoint(0.0, 0.0)) }
    }
    private val liveTailPointsScratch = ArrayList<GeoPoint>(MAX_LIVE_TAIL_VERTICES * 4 + 8)
    private var lastLiveTailHash: Int = Int.MIN_VALUE
    private var lastLiveTailTier: Int = -1
    private var lastLiveTailDensity: Float = Float.NaN
    private var lastLiveTailSatellite: Boolean = false

    // Pre-allocated zero-allocation Chaikin corner-cutting scratch buffers (used strictly at render time)
    private val chaikinSrcLatsScratch = DoubleArray(MAX_CHAIKIN_SCRATCH_VERTICES)
    private val chaikinSrcLngsScratch = DoubleArray(MAX_CHAIKIN_SCRATCH_VERTICES)
    private val chaikinPass1LatsScratch = DoubleArray(MAX_CHAIKIN_SCRATCH_VERTICES)
    private val chaikinPass1LngsScratch = DoubleArray(MAX_CHAIKIN_SCRATCH_VERTICES)
    private val chaikinPass2LatsScratch = DoubleArray(MAX_CHAIKIN_SCRATCH_VERTICES)
    private val chaikinPass2LngsScratch = DoubleArray(MAX_CHAIKIN_SCRATCH_VERTICES)

    // Resolved live-tail scratch outputs (avoids Pair/LatLngPoint/LiveBreadcrumbTail heap churn)
    private var scratchLiveTailAnchorLat: Double = 0.0
    private var scratchLiveTailAnchorLng: Double = 0.0
    private var scratchLiveTailTier: Int = 1
    private var scratchLiveTailAnchorFromSegment: Boolean = false

    private val deadReckoningGeoPool = ArrayList<GeoPoint>(64)
    private val deadReckoningGeoScratch = ArrayList<GeoPoint>(64)
    private var cachedDeadReckoningDashDensity: Float = Float.NaN
    private var cachedDeadReckoningDashEffect: DashPathEffect? = null

    private val visibleCamerasScratch = ArrayList<TrafficCamera>(60)
    private val visibleCameraAlphasScratch = FloatArray(60)
    private var lastCameraMapRef: WeakReference<MapView>? = null
    private val cameraMarkerPool = HashMap<String, Marker>(64)
    private val cameraDirectionalBitmapCache = HashMap<String, Bitmap>(64)
    private var lastCameraIconScale: Float = Float.NaN
    private var lastCameraIconDensity: Float = Float.NaN

    private val visibleUserMarksScratch = ArrayList<DetectorGpsPoi>(48)
    private var lastUserMarkMapRef: WeakReference<MapView>? = null
    private val userMarkMarkerPool = HashMap<String, Marker>(48)
    private val userMarkBitmapCache = HashMap<Int, Bitmap>(8)

    private var lastAircraftMapRef: WeakReference<MapView>? = null
    private val aircraftMarkerPool = HashMap<String, Marker>(32)

    private var lastRoadControlMapRef: WeakReference<MapView>? = null
    private val roadControlMarkerPool = HashMap<String, Marker>(48)
    private val roadControlBitmapCache = HashMap<String, Bitmap>(16)
    private val activeRenderedRlcCameras = ArrayList<TrafficCamera>(32)
    private var lastRenderedRedLightCamEnabled: Boolean = false
    private val routeGeometryCleanCache = PlannedRouteGeometryCleanCache(maxEntries = 16)

    fun routeOverlayList(): List<Overlay> = readOnlyRouteOverlays

    fun breadcrumbOverlayList(): List<Overlay> {
        breadcrumbOverlayScratch.clear()
        breadcrumbOverlayScratch.addAll(breadcrumbPolylines)
        liveBreadcrumbTailCasingPolyline?.let { breadcrumbOverlayScratch.add(it) }
        liveBreadcrumbTailPolyline?.let { breadcrumbOverlayScratch.add(it) }
        deadReckoningPreviewPolyline?.let { breadcrumbOverlayScratch.add(it) }
        return breadcrumbOverlayScratch
    }

    /**
     * Records a live smoothed vehicle position into the bounded multi-vertex live trail buffer
     * (up to [MAX_LIVE_TAIL_VERTICES] = 32 vertices) without heap allocations:
     * - Appends a vertex whenever the vehicle travels `>= 10m` OR heading changes `>= 15°` (after `>= 4m`).
     * - Resets and re-anchors cleanly on dead-reckoning or teleport jumps `> CHAIN_CONNECT_MAX_METERS (150m)`.
     */
    fun recordLiveTailSample(
        lat: Double,
        lng: Double,
        headingDeg: Float?,
        isDeadReckoningActive: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (isDeadReckoningActive || !lat.isFinite() || !lng.isFinite()) {
            clearLiveTailHistory()
            return
        }
        val cleanHeading = headingDeg?.takeIf { it.isFinite() } ?: Float.NaN
        if (liveTailHistoryCount > 0 && liveTailLastSampleAtMs > 0L) {
            val elapsedMs = nowMs - liveTailLastSampleAtMs
            if (elapsedMs < 0L || elapsedMs >= RouteBreadcrumbRepository.MAX_GAP_DURATION_MS) {
                liveTailHistoryLats[0] = lat
                liveTailHistoryLngs[0] = lng
                liveTailHistoryHeadings[0] = cleanHeading
                liveTailHistoryCount = 1
                liveTailLastSampleAtMs = nowMs
                return
            }
        }
        if (liveTailHistoryCount == 0) {
            liveTailHistoryLats[0] = lat
            liveTailHistoryLngs[0] = lng
            liveTailHistoryHeadings[0] = cleanHeading
            liveTailHistoryCount = 1
            liveTailLastSampleAtMs = nowMs
            return
        }
        val lastIdx = liveTailHistoryCount - 1
        val prevLat = liveTailHistoryLats[lastIdx]
        val prevLng = liveTailHistoryLngs[lastIdx]
        val movedMeters = haversineMeters(prevLat, prevLng, lat, lng)
        if (!movedMeters.isFinite() || movedMeters > LIVE_TAIL_MAX_AVATAR_GAP_METERS) {
            liveTailHistoryLats[0] = lat
            liveTailHistoryLngs[0] = lng
            liveTailHistoryHeadings[0] = cleanHeading
            liveTailHistoryCount = 1
            liveTailLastSampleAtMs = nowMs
            return
        }
        liveTailLastSampleAtMs = nowMs
        val effectiveHeading = if (!cleanHeading.isNaN()) {
            cleanHeading
        } else if (movedMeters >= LIVE_TAIL_TURN_MIN_DIST_METERS) {
            bearingDegrees(prevLat, prevLng, lat, lng).toFloat()
        } else {
            Float.NaN
        }
        val prevHeading = liveTailHistoryHeadings[lastIdx]
        val stepBearing = if (movedMeters >= 1.5) {
            bearingDegrees(prevLat, prevLng, lat, lng).toFloat()
        } else {
            Float.NaN
        }
        // Anti-crisscross guard: only reset on extreme U-turn / opposing-lane teleports (> 135°),
        // preserving smooth live corner vertices through normal 45°-110° street turns.
        val headingDiscontinuity = (!prevHeading.isNaN() && !effectiveHeading.isNaN() &&
            movedMeters >= 12.0 &&
            kotlin.math.abs(shortestHeadingDeltaDeg(prevHeading, effectiveHeading)) > LIVE_TAIL_MAX_TURN_DELTA_DEG) ||
            (!prevHeading.isNaN() && !stepBearing.isNaN() && movedMeters >= 12.0 &&
                kotlin.math.abs(shortestHeadingDeltaDeg(prevHeading, stepBearing)) > LIVE_TAIL_MAX_TURN_DELTA_DEG)
        if (headingDiscontinuity) {
            liveTailHistoryLats[0] = lat
            liveTailHistoryLngs[0] = lng
            liveTailHistoryHeadings[0] = effectiveHeading
            liveTailHistoryCount = 1
            return
        }
        if (prevHeading.isNaN() && !effectiveHeading.isNaN() && movedMeters >= LIVE_TAIL_TURN_MIN_DIST_METERS) {
            liveTailHistoryHeadings[lastIdx] = effectiveHeading
        }
        val headingTurned = !prevHeading.isNaN() && !effectiveHeading.isNaN() &&
            kotlin.math.abs(shortestHeadingDeltaDeg(prevHeading, effectiveHeading)) >= LIVE_TAIL_TURN_HEADING_DELTA_DEG
        val shouldAppend = movedMeters >= LIVE_TAIL_MIN_STEP_METERS ||
            (movedMeters >= LIVE_TAIL_TURN_MIN_DIST_METERS && headingTurned)
        if (!shouldAppend) return

        if (liveTailHistoryCount >= MAX_LIVE_TAIL_VERTICES) {
            System.arraycopy(liveTailHistoryLats, 1, liveTailHistoryLats, 0, MAX_LIVE_TAIL_VERTICES - 1)
            System.arraycopy(liveTailHistoryLngs, 1, liveTailHistoryLngs, 0, MAX_LIVE_TAIL_VERTICES - 1)
            System.arraycopy(liveTailHistoryHeadings, 1, liveTailHistoryHeadings, 0, MAX_LIVE_TAIL_VERTICES - 1)
            liveTailHistoryCount = MAX_LIVE_TAIL_VERTICES - 1
        }
        val writeIdx = liveTailHistoryCount
        liveTailHistoryLats[writeIdx] = lat
        liveTailHistoryLngs[writeIdx] = lng
        liveTailHistoryHeadings[writeIdx] = effectiveHeading
        liveTailHistoryCount = writeIdx + 1
    }

    fun clearLiveTailHistory() {
        liveTailHistoryCount = 0
        liveTailLastSampleAtMs = 0L
        lastLiveTailHash = Int.MIN_VALUE
    }

    /**
     * Zero-allocation Chaikin corner-cutting into pre-allocated instance scratch arrays
     * ([chaikinPass1LatsScratch]/[chaikinPass1LngsScratch] and [chaikinPass2LatsScratch]/[chaikinPass2LngsScratch]).
     * Leaves the smoothed vertices in [chaikinPass2LatsScratch]/[chaikinPass2LngsScratch] and returns
     * the final vertex count.
     */
    internal fun smoothVerticesChaikinToScratch(
        rawLats: DoubleArray,
        rawLngs: DoubleArray,
        rawCount: Int,
        passes: Int = CHAIKIN_SMOOTHING_PASSES,
        maxBridgeMeters: Double = CHAIN_CONNECT_MAX_METERS
    ): Int {
        val clampedCount = rawCount.coerceIn(0, MAX_CHAIKIN_SCRATCH_VERTICES)
        if (clampedCount < 3 || passes <= 0) {
            if (clampedCount > 0) {
                System.arraycopy(rawLats, 0, chaikinPass2LatsScratch, 0, clampedCount)
                System.arraycopy(rawLngs, 0, chaikinPass2LngsScratch, 0, clampedCount)
            }
            return clampedCount
        }
        val pass1Count = runChaikinPassInto(
            inLats = rawLats,
            inLngs = rawLngs,
            inCount = clampedCount,
            outLats = chaikinPass1LatsScratch,
            outLngs = chaikinPass1LngsScratch,
            maxBridgeMeters = maxBridgeMeters
        )
        if (passes == 1 || pass1Count < 3) {
            System.arraycopy(chaikinPass1LatsScratch, 0, chaikinPass2LatsScratch, 0, pass1Count)
            System.arraycopy(chaikinPass1LngsScratch, 0, chaikinPass2LngsScratch, 0, pass1Count)
            return pass1Count
        }
        return runChaikinPassInto(
            inLats = chaikinPass1LatsScratch,
            inLngs = chaikinPass1LngsScratch,
            inCount = pass1Count,
            outLats = chaikinPass2LatsScratch,
            outLngs = chaikinPass2LngsScratch,
            maxBridgeMeters = maxBridgeMeters
        )
    }

    private fun acquireDeadReckoningDashEffect(density: Float): DashPathEffect {
        val existing = cachedDeadReckoningDashEffect
        if (existing != null && cachedDeadReckoningDashDensity == density) {
            return existing
        }
        return DashPathEffect(floatArrayOf(10f * density, 7f * density), 0f).also {
            cachedDeadReckoningDashDensity = density
            cachedDeadReckoningDashEffect = it
        }
    }

    private fun populateDeadReckoningGeoScratch(points: List<LatLngPoint>) {
        deadReckoningGeoScratch.clear()
        val count = points.size
        while (deadReckoningGeoPool.size < count) {
            deadReckoningGeoPool.add(GeoPoint(0.0, 0.0))
        }
        for (i in 0 until count) {
            val src = points[i]
            val geo = deadReckoningGeoPool[i]
            geo.setCoords(src.lat, src.lng)
            deadReckoningGeoScratch.add(geo)
        }
    }

    fun renderBreadcrumbs7Day(
        map: MapView,
        showBreadcrumbs: Boolean,
        segments: List<RenderedBreadcrumbSegment>,
        density: Float = 1.5f,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        activeSessionStartedAtMs: Long = System.currentTimeMillis() - RouteBreadcrumbRepository.ARCHIVED_SESSION_CUTOFF_AGE_MS,
        isSatelliteOrHybrid: Boolean = false
    ): Boolean {
        val nextSig = computeBreadcrumbsSignature(
            showBreadcrumbs = showBreadcrumbs,
            segments = segments,
            activeRoutePoints = activeRoutePoints,
            isSatelliteOrHybrid = isSatelliteOrHybrid
        )
        if (lastBreadcrumbSig == nextSig) return false
        lastBreadcrumbSig = nextSig

        if (breadcrumbPolylines.isNotEmpty()) {
            map.overlays.removeAll(breadcrumbPolylines)
            breadcrumbPolylines.clear()
        }
        if (!showBreadcrumbs) {
            removeLiveTailOverlays(map)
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
            val beforeTailOrGeofencesOrRoutes = map.overlays.indexOfFirst { ov ->
                ov === liveBreadcrumbTailCasingPolyline ||
                    ov === liveBreadcrumbTailPolyline ||
                    ov === deadReckoningPreviewPolyline ||
                    ov is Polygon ||
                    ov in routePolylines
            }.takeIf { it >= minInsertIndex }
            val insertIndex = beforeTailOrGeofencesOrRoutes ?: map.overlays.size.coerceAtLeast(minInsertIndex)
            val casingColorArgb = breadcrumbCasingColor(isSatelliteOrHybrid)
            val subSegmentTiers = ArrayList<Int>(chains.size)
            val subSegmentGeoLists = ArrayList<ArrayList<GeoPoint>>(chains.size)
            for (cIdx in 0 until chains.size) {
                val chain = chains[cIdx]
                // Break strictly into separate contiguous sub-segments whenever a gap exceeds
                // RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS (250 m), and smooth each
                // sub-segment independently so Chaikin never bridges or draws a diagonal chord.
                val contiguousParts = splitPolylineOnGaps(
                    points = chain.points,
                    maxGapMeters = RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS
                )
                for (partIdx in 0 until contiguousParts.size) {
                    val rawPts = contiguousParts[partIdx]
                    val rawCount = rawPts.size.coerceAtMost(MAX_CHAIKIN_SCRATCH_VERTICES)
                    if (rawCount < 2) continue
                    for (pIdx in 0 until rawCount) {
                        val pt = rawPts[pIdx]
                        chaikinSrcLatsScratch[pIdx] = pt.lat
                        chaikinSrcLngsScratch[pIdx] = pt.lng
                    }
                    val smoothedCount = smoothVerticesChaikinToScratch(
                        rawLats = chaikinSrcLatsScratch,
                        rawLngs = chaikinSrcLngsScratch,
                        rawCount = rawCount,
                        passes = CHAIKIN_SMOOTHING_PASSES,
                        maxBridgeMeters = RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS
                    )
                    if (smoothedCount < 2) continue
                    val geoPoints = ArrayList<GeoPoint>(smoothedCount)
                    for (pIdx in 0 until smoothedCount) {
                        geoPoints.add(GeoPoint(chaikinPass2LatsScratch[pIdx], chaikinPass2LngsScratch[pIdx]))
                    }
                    subSegmentTiers.add(chain.tier)
                    subSegmentGeoLists.add(geoPoints)
                }
            }
            var cursor = insertIndex
            // Render all dark outer contrast casings first, then inner trail strokes above them so
            // intersecting breadcrumb chains blend cleanly without casing bars slicing across cores.
            for (sIdx in 0 until subSegmentGeoLists.size) {
                val tier = subSegmentTiers[sIdx]
                val casingWidthDp = breadcrumbCasingWidthDpForTier(tier, isSatelliteOrHybrid)
                val casingPoly = Polyline(map).apply {
                    setPoints(subSegmentGeoLists[sIdx])
                    outlinePaint.color = casingColorArgb
                    outlinePaint.strokeWidth = casingWidthDp * density
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                breadcrumbPolylines.add(casingPoly)
                map.overlays.add(cursor.coerceIn(minInsertIndex, map.overlays.size), casingPoly)
                cursor++
            }
            for (sIdx in 0 until subSegmentGeoLists.size) {
                val tier = subSegmentTiers[sIdx]
                val colorArgb = breadcrumbColorForTier(tier, isSatelliteOrHybrid)
                val widthDp = breadcrumbWidthDpForTier(tier, isSatelliteOrHybrid)
                val poly = Polyline(map).apply {
                    setPoints(subSegmentGeoLists[sIdx])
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

    private fun removeLiveTailOverlays(map: MapView): Boolean {
        var removed = false
        liveBreadcrumbTailCasingPolyline?.let { casing ->
            map.overlays.remove(casing)
            liveBreadcrumbTailCasingPolyline = null
            removed = true
        }
        liveBreadcrumbTailPolyline?.let { tail ->
            map.overlays.remove(tail)
            liveBreadcrumbTailPolyline = null
            removed = true
        }
        lastLiveTailTier = -1
        lastLiveTailHash = Int.MIN_VALUE
        return removed
    }

    /**
     * Anchors the leading multi-vertex live breadcrumb trail directly to [liveAvatarPoint]
     * in-place without rebuilding historical 7-day polylines, hugging turns accurately via the
     * bounded 32-vertex scratch history and trimming vertices as persisted segments catch up.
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
        isDeadReckoningActive: Boolean = false,
        isSatelliteOrHybrid: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (liveTailHistoryCount > 0 && liveTailLastSampleAtMs > 0L) {
            val elapsedMs = nowMs - liveTailLastSampleAtMs
            if (elapsedMs < 0L || elapsedMs >= RouteBreadcrumbRepository.MAX_GAP_DURATION_MS) {
                clearLiveTailHistory()
            }
        }
        val hasTail = if (showBreadcrumbs && !isDeadReckoningActive && liveAvatarPoint != null) {
            resolveLiveTailIntoScratch(
                liveAvatarPoint = liveAvatarPoint,
                segments = segments,
                activeRoutePoints = activeRoutePoints,
                sessionAnchorPoint = sessionAnchorPoint,
                nowMs = nowMs
            )
        } else {
            if (isDeadReckoningActive || !showBreadcrumbs) {
                clearLiveTailHistory()
            }
            false
        }

        if (!hasTail || liveAvatarPoint == null) {
            return removeLiveTailOverlays(map)
        }

        val anchorLat = scratchLiveTailAnchorLat
        val anchorLng = scratchLiveTailAnchorLng
        val avatarLat = liveAvatarPoint.lat
        val avatarLng = liveAvatarPoint.lng

        if (scratchLiveTailAnchorFromSegment && liveTailHistoryCount > 0) {
            trimConsumedLiveTailHistory(anchorLat, anchorLng, avatarLat, avatarLng)
        }

        val pointCount = populateMultiVertexLiveTailScratch(
            anchorLat = anchorLat,
            anchorLng = anchorLng,
            avatarLat = avatarLat,
            avatarLng = avatarLng
        )
        if (pointCount < 2) {
            return removeLiveTailOverlays(map)
        }
        val tier = scratchLiveTailTier

        var nextHash = tier
        nextHash = 31 * nextHash + (density * 100f).roundToInt()
        nextHash = 31 * nextHash + if (isSatelliteOrHybrid) 1 else 0
        nextHash = 31 * nextHash + pointCount
        for (i in 0 until pointCount) {
            val pt = liveTailPointsScratch[i]
            nextHash = 31 * nextHash + (pt.latitude * 1_000_000.0).roundToInt()
            nextHash = 31 * nextHash + (pt.longitude * 1_000_000.0).roundToInt()
        }

        val existingCore = liveBreadcrumbTailPolyline
        val existingCasing = liveBreadcrumbTailCasingPolyline
        if (existingCore != null &&
            existingCasing != null &&
            lastLiveTailHash == nextHash &&
            lastLiveTailTier == tier &&
            lastLiveTailDensity == density &&
            lastLiveTailSatellite == isSatelliteOrHybrid &&
            map.overlays.contains(existingCasing) &&
            map.overlays.contains(existingCore)
        ) {
            return false
        }

        lastLiveTailHash = nextHash
        lastLiveTailTier = tier
        lastLiveTailDensity = density
        lastLiveTailSatellite = isSatelliteOrHybrid

        val casingColorArgb = breadcrumbCasingColor(isSatelliteOrHybrid)
        val casingWidthPx = breadcrumbCasingWidthDpForTier(tier, isSatelliteOrHybrid) * density
        val colorArgb = breadcrumbColorForTier(tier, isSatelliteOrHybrid)
        val widthPx = breadcrumbWidthDpForTier(tier, isSatelliteOrHybrid) * density

        if (existingCasing != null) {
            existingCasing.setPoints(liveTailPointsScratch)
            existingCasing.outlinePaint.color = casingColorArgb
            existingCasing.outlinePaint.strokeWidth = casingWidthPx
            if (!map.overlays.contains(existingCasing)) {
                insertLiveTailOverlay(map, existingCasing)
            }
        } else {
            val casingPoly = Polyline(map).apply {
                setPoints(liveTailPointsScratch)
                outlinePaint.color = casingColorArgb
                outlinePaint.strokeWidth = casingWidthPx
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            liveBreadcrumbTailCasingPolyline = casingPoly
            insertLiveTailOverlay(map, casingPoly)
        }

        if (existingCore != null) {
            existingCore.setPoints(liveTailPointsScratch)
            existingCore.outlinePaint.color = colorArgb
            existingCore.outlinePaint.strokeWidth = widthPx
            if (!map.overlays.contains(existingCore)) {
                insertLiveTailOverlay(map, existingCore)
            }
        } else {
            val poly = Polyline(map).apply {
                setPoints(liveTailPointsScratch)
                outlinePaint.color = colorArgb
                outlinePaint.strokeWidth = widthPx
                outlinePaint.strokeCap = Paint.Cap.ROUND
                outlinePaint.strokeJoin = Paint.Join.ROUND
            }
            liveBreadcrumbTailPolyline = poly
            insertLiveTailOverlay(map, poly)
        }
        return true
    }

    /**
     * Trims consumed leading vertices from [liveTailHistoryLats]/[liveTailHistoryLngs] as
     * persisted Room segments advance past them, preserving all upcoming corner vertices between
     * the persisted anchor and the live vehicle position.
     */
    private fun trimConsumedLiveTailHistory(
        anchorLat: Double,
        anchorLng: Double,
        avatarLat: Double,
        avatarLng: Double
    ) {
        val count = liveTailHistoryCount
        if (count <= 0) return

        // Project anchor onto each segment v[i] -> v[i+1] (where v[count] = avatar) in flat-earth meters.
        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(Math.toRadians(anchorLat))).coerceAtLeast(1.0)
        var bestSegIdx = -1
        var bestSegDistMeters = Double.MAX_VALUE
        var bestSegT = 0.0

        for (i in 0 until count) {
            val ax = (liveTailHistoryLngs[i] - anchorLng) * metersPerDegLng
            val ay = (liveTailHistoryLats[i] - anchorLat) * metersPerDegLat
            val nextLat = if (i + 1 < count) liveTailHistoryLats[i + 1] else avatarLat
            val nextLng = if (i + 1 < count) liveTailHistoryLngs[i + 1] else avatarLng
            val bx = (nextLng - anchorLng) * metersPerDegLng
            val by = (nextLat - anchorLat) * metersPerDegLat
            val abx = bx - ax
            val aby = by - ay
            val abLenSq = abx * abx + aby * aby
            val t = if (abLenSq > 1e-6) {
                ((-ax * abx - ay * aby) / abLenSq).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
            val projX = ax + abx * t
            val projY = ay + aby * t
            val dist = sqrt(projX * projX + projY * projY)
            if (dist < bestSegDistMeters) {
                bestSegDistMeters = dist
                bestSegIdx = i
                bestSegT = t
            }
        }

        if (bestSegIdx >= 0 && bestSegDistMeters <= LIVE_TAIL_TRIM_SNAP_METERS) {
            val dropCount = if (bestSegT >= 0.92 && bestSegIdx + 1 < count) {
                bestSegIdx + 2
            } else {
                bestSegIdx + 1
            }.coerceAtMost(count)
            if (dropCount > 0) {
                val remaining = count - dropCount
                if (remaining > 0) {
                    System.arraycopy(liveTailHistoryLats, dropCount, liveTailHistoryLats, 0, remaining)
                    System.arraycopy(liveTailHistoryLngs, dropCount, liveTailHistoryLngs, 0, remaining)
                    System.arraycopy(liveTailHistoryHeadings, dropCount, liveTailHistoryHeadings, 0, remaining)
                }
                liveTailHistoryCount = remaining
            }
        }
    }

    private fun populateMultiVertexLiveTailScratch(
        anchorLat: Double,
        anchorLng: Double,
        avatarLat: Double,
        avatarLng: Double
    ): Int {
        liveTailPointsScratch.clear()
        var rawCount = 0

        fun appendRawVertex(lat: Double, lng: Double) {
            if (rawCount < liveTailRawLatsScratch.size) {
                liveTailRawLatsScratch[rawCount] = lat
                liveTailRawLngsScratch[rawCount] = lng
                rawCount++
            }
        }

        appendRawVertex(anchorLat, anchorLng)
        var lastEmittedLat = anchorLat
        var lastEmittedLng = anchorLng
        var prevBearingDeg = Float.NaN

        val maxIntermediate = MAX_LIVE_TAIL_VERTICES - 2
        val startIdx = (liveTailHistoryCount - maxIntermediate).coerceAtLeast(0)
        for (i in startIdx until liveTailHistoryCount) {
            val vLat = liveTailHistoryLats[i]
            val vLng = liveTailHistoryLngs[i]
            val distFromPrev = haversineMeters(lastEmittedLat, lastEmittedLng, vLat, vLng)
            if (!distFromPrev.isFinite() || distFromPrev < 1.5 || distFromPrev > LIVE_TAIL_MAX_AVATAR_GAP_METERS) {
                continue
            }
            val distToAvatar = haversineMeters(vLat, vLng, avatarLat, avatarLng)
            if (!distToAvatar.isFinite() || distToAvatar < 1.5 || distToAvatar > LIVE_TAIL_MAX_AVATAR_GAP_METERS) {
                continue
            }
            val legBearing = bearingDegrees(lastEmittedLat, lastEmittedLng, vLat, vLng).toFloat()
            if (!prevBearingDeg.isNaN() &&
                kotlin.math.abs(shortestHeadingDeltaDeg(prevBearingDeg, legBearing)) > LIVE_TAIL_MAX_TURN_DELTA_DEG
            ) {
                continue
            }
            appendRawVertex(vLat, vLng)
            prevBearingDeg = legBearing
            lastEmittedLat = vLat
            lastEmittedLng = vLng
        }

        // Continuously append the vehicle avatar's live interpolated coordinate as the dynamic
        // leading vertex on every render tick whenever within 150.0 m so there is zero gap;
        // never emit a disconnected chord if the anchor/last vertex exceeds 150.0 m.
        var finalGap = haversineMeters(lastEmittedLat, lastEmittedLng, avatarLat, avatarLng)
        if (scratchLiveTailAnchorFromSegment &&
            liveTailHistoryCount >= 2 &&
            rawCount == 1 &&
            (!finalGap.isFinite() || finalGap > CHAIN_CONNECT_MAX_METERS)
        ) {
            // Zero live-history vertices could bridge from the segment anchor while the direct
            // gap exceeds 40.0 m: fall back cleanly to building the live tail from
            // liveTailHistory[0..liveTailHistoryCount-1] -> avatar instead of drawing a long
            // 2-point diagonal chord from the disconnected segment.
            rawCount = 0
            var seededFromHistory = false
            lastEmittedLat = 0.0
            lastEmittedLng = 0.0
            prevBearingDeg = Float.NaN
            for (i in 0 until liveTailHistoryCount) {
                val vLat = liveTailHistoryLats[i]
                val vLng = liveTailHistoryLngs[i]
                if (!vLat.isFinite() || !vLng.isFinite()) continue
                val distToAvatar = haversineMeters(vLat, vLng, avatarLat, avatarLng)
                if (!distToAvatar.isFinite() || distToAvatar > LIVE_TAIL_MAX_AVATAR_GAP_METERS) {
                    continue
                }
                if (!seededFromHistory) {
                    if (distToAvatar < 0.05 && i == liveTailHistoryCount - 1) continue
                    appendRawVertex(vLat, vLng)
                    lastEmittedLat = vLat
                    lastEmittedLng = vLng
                    seededFromHistory = true
                    scratchLiveTailAnchorFromSegment = false
                    scratchLiveTailTier = 1
                    continue
                }
                if (distToAvatar < 1.5) continue
                val distFromPrev = haversineMeters(lastEmittedLat, lastEmittedLng, vLat, vLng)
                if (!distFromPrev.isFinite() || distFromPrev < 1.5 || distFromPrev > LIVE_TAIL_MAX_AVATAR_GAP_METERS) {
                    continue
                }
                val legBearing = bearingDegrees(lastEmittedLat, lastEmittedLng, vLat, vLng).toFloat()
                if (!prevBearingDeg.isNaN() &&
                    kotlin.math.abs(shortestHeadingDeltaDeg(prevBearingDeg, legBearing)) > LIVE_TAIL_MAX_TURN_DELTA_DEG
                ) {
                    continue
                }
                appendRawVertex(vLat, vLng)
                prevBearingDeg = legBearing
                lastEmittedLat = vLat
                lastEmittedLng = vLng
            }
            if (!seededFromHistory) {
                return 0
            }
            finalGap = haversineMeters(lastEmittedLat, lastEmittedLng, avatarLat, avatarLng)
        }
        if (!finalGap.isFinite() || finalGap > LIVE_TAIL_MAX_AVATAR_GAP_METERS) {
            return 0
        }
        if (finalGap >= 0.05 || rawCount >= 2) {
            appendRawVertex(avatarLat, avatarLng)
        }
        if (rawCount < 2) return 0

        val smoothedCount = smoothVerticesChaikinToScratch(
            rawLats = liveTailRawLatsScratch,
            rawLngs = liveTailRawLngsScratch,
            rawCount = rawCount,
            passes = CHAIKIN_SMOOTHING_PASSES,
            maxBridgeMeters = LIVE_TAIL_MAX_AVATAR_GAP_METERS
        )
        for (i in 0 until smoothedCount) {
            if (i >= liveTailGeoPool.size) {
                liveTailGeoPool.add(GeoPoint(chaikinPass2LatsScratch[i], chaikinPass2LngsScratch[i]))
            }
            val geo = liveTailGeoPool[i]
            geo.setCoords(chaikinPass2LatsScratch[i], chaikinPass2LngsScratch[i])
            liveTailPointsScratch.add(geo)
        }
        return liveTailPointsScratch.size
    }

    private fun resolveLiveTailIntoScratch(
        liveAvatarPoint: LatLngPoint,
        segments: List<RenderedBreadcrumbSegment>,
        activeRoutePoints: List<LatLngPoint>,
        sessionAnchorPoint: LatLngPoint?,
        nowMs: Long = 0L
    ): Boolean {
        val hasActiveRoute = activeRoutePoints.size >= 2
        val corridorMask = if (hasActiveRoute) {
            if (RouteBreadcrumbRepository.distanceToPolylineMeters(liveAvatarPoint, activeRoutePoints) <= ACTIVE_ROUTE_BREADCRUMB_MASK_METERS) {
                return false
            }
            val mask = getOrBuildActiveRouteCorridorCells(activeRoutePoints)
            if (mask.isNotEmpty() && isPointInCellMask(liveAvatarPoint.lat, liveAvatarPoint.lng, mask)) {
                return false
            }
            mask
        } else {
            null
        }

        val avatarLat = liveAvatarPoint.lat
        val avatarLng = liveAvatarPoint.lng
        val hasLiveHistory = liveTailHistoryCount > 0
        val oldestHistoryLat = if (hasLiveHistory) liveTailHistoryLats[0] else Double.NaN
        val oldestHistoryLng = if (hasLiveHistory) liveTailHistoryLngs[0] else Double.NaN
        val currentTravelHeadingDeg = if (hasLiveHistory) {
            liveTailHistoryHeadings[liveTailHistoryCount - 1]
        } else {
            Float.NaN
        }
        var newestSegmentAtMs = Long.MIN_VALUE
        for (i in 0 until segments.size) {
            val ts = segments[i].lastRecordedAtMs
            if (ts > newestSegmentAtMs) newestSegmentAtMs = ts
        }

        var foundBestAnchor = false
        var bestAnchorLat = 0.0
        var bestAnchorLng = 0.0
        var bestTier = 1
        var bestDistMeters = LIVE_TAIL_MAX_AVATAR_GAP_METERS
        var bestRecordedAtMs = Long.MIN_VALUE

        for (i in 0 until segments.size) {
            val seg = segments[i]
            if (hasActiveRoute && isSegmentMaskedByActiveRoute(seg, activeRoutePoints, corridorMask, ACTIVE_ROUTE_BREADCRUMB_MASK_METERS)) {
                continue
            }
            if (newestSegmentAtMs > 0L && seg.lastRecordedAtMs > 0L &&
                newestSegmentAtMs - seg.lastRecordedAtMs >= RouteBreadcrumbRepository.MAX_GAP_DURATION_MS
            ) {
                continue
            }
            val segLenMeters = haversineMeters(seg.startLat, seg.startLng, seg.endLat, seg.endLng)
            val segBearingDeg = if (segLenMeters >= 0.5) {
                bearingDegrees(seg.startLat, seg.startLng, seg.endLat, seg.endLng).toFloat()
            } else {
                Float.NaN
            }

            // Connect from the segment's forward exit endpoint (seg.end) so the live tail never
            // snaps backward to an opposing lane's entry point.
            val dEnd = haversineMeters(avatarLat, avatarLng, seg.endLat, seg.endLng)
            val dStart = haversineMeters(avatarLat, avatarLng, seg.startLat, seg.startLng)
            val useEnd = dEnd <= LIVE_TAIL_MAX_AVATAR_GAP_METERS && (dEnd <= dStart + 6.0 || !segBearingDeg.isNaN())
            val candLat = if (useEnd) seg.endLat else seg.startLat
            val candLng = if (useEnd) seg.endLng else seg.startLng
            val candDist = if (useEnd) dEnd else dStart
            if (!isLiveTailSegmentAnchorCompatible(
                    anchorLat = candLat,
                    anchorLng = candLng,
                    segBearingDeg = segBearingDeg,
                    segLastRecordedAtMs = seg.lastRecordedAtMs,
                    avatarLat = avatarLat,
                    avatarLng = avatarLng,
                    currentTravelHeadingDeg = currentTravelHeadingDeg,
                    oldestHistoryLat = oldestHistoryLat,
                    oldestHistoryLng = oldestHistoryLng,
                    hasLiveHistory = hasLiveHistory,
                    nowMs = nowMs
                )
            ) continue

            // Guard against short-range (20..40 m) opposite-direction parallel road snaps (> 135°
            // when no close live turn history bridges from this anchor), while preserving normal
            // 45°-115° intersection turns.
            val hasCloseHistoryToCandidate = hasLiveHistory &&
                oldestHistoryLat.isFinite() &&
                oldestHistoryLng.isFinite() &&
                haversineMeters(candLat, candLng, oldestHistoryLat, oldestHistoryLng) <= CHAIN_CONNECT_MAX_METERS
            if (!hasCloseHistoryToCandidate && candDist > 20.0 && !currentTravelHeadingDeg.isNaN() && !segBearingDeg.isNaN()) {
                val headingDelta = kotlin.math.abs(shortestHeadingDeltaDeg(segBearingDeg, currentTravelHeadingDeg))
                if (headingDelta > LIVE_TAIL_MAX_TURN_DELTA_DEG) continue
                val bridgeBearingDeg = bearingDegrees(candLat, candLng, avatarLat, avatarLng).toFloat()
                if (kotlin.math.abs(shortestHeadingDeltaDeg(segBearingDeg, bridgeBearingDeg)) > LIVE_TAIL_MAX_TURN_DELTA_DEG) {
                    continue
                }
            }

            val isClearlyCloser = candDist + 8.0 < bestDistMeters
            val isSimilarDistanceAndNewer = kotlin.math.abs(candDist - bestDistMeters) <= 8.0 &&
                seg.lastRecordedAtMs > bestRecordedAtMs
            if (!foundBestAnchor || isClearlyCloser || isSimilarDistanceAndNewer) {
                foundBestAnchor = true
                bestAnchorLat = candLat
                bestAnchorLng = candLng
                bestTier = breadcrumbTier(seg.tripCount)
                bestDistMeters = candDist
                bestRecordedAtMs = seg.lastRecordedAtMs
            }
        }

        if (foundBestAnchor && (bestDistMeters >= 0.05 || hasLiveHistory)) {
            scratchLiveTailAnchorLat = bestAnchorLat
            scratchLiveTailAnchorLng = bestAnchorLng
            scratchLiveTailTier = bestTier
            scratchLiveTailAnchorFromSegment = true
            return true
        }

        if (sessionAnchorPoint != null) {
            if (hasActiveRoute &&
                RouteBreadcrumbRepository.distanceToPolylineMeters(sessionAnchorPoint, activeRoutePoints) <= ACTIVE_ROUTE_BREADCRUMB_MASK_METERS
            ) {
                return false
            }
            val sessionDist = haversineMeters(avatarLat, avatarLng, sessionAnchorPoint.lat, sessionAnchorPoint.lng)
            val sessionConnectedToHistory = !hasLiveHistory ||
                !oldestHistoryLat.isFinite() ||
                !oldestHistoryLng.isFinite() ||
                haversineMeters(sessionAnchorPoint.lat, sessionAnchorPoint.lng, oldestHistoryLat, oldestHistoryLng) <= CHAIN_CONNECT_MAX_METERS
            if (sessionConnectedToHistory &&
                isLiveTailAnchorBridgeValid(
                    anchorLat = sessionAnchorPoint.lat,
                    anchorLng = sessionAnchorPoint.lng,
                    avatarLat = avatarLat,
                    avatarLng = avatarLng
                ) && (sessionDist >= 0.05 || hasLiveHistory)
            ) {
                scratchLiveTailAnchorLat = sessionAnchorPoint.lat
                scratchLiveTailAnchorLng = sessionAnchorPoint.lng
                scratchLiveTailTier = 1
                scratchLiveTailAnchorFromSegment = false
                return true
            }
        }

        if (hasLiveHistory) {
            for (i in 0 until liveTailHistoryCount) {
                val candHistLat = liveTailHistoryLats[i]
                val candHistLng = liveTailHistoryLngs[i]
                val histDist = haversineMeters(avatarLat, avatarLng, candHistLat, candHistLng)
                if (isLiveTailAnchorBridgeValid(
                        anchorLat = candHistLat,
                        anchorLng = candHistLng,
                        avatarLat = avatarLat,
                        avatarLng = avatarLng
                    ) && (histDist >= 0.05 || i + 1 < liveTailHistoryCount)
                ) {
                    scratchLiveTailAnchorLat = candHistLat
                    scratchLiveTailAnchorLng = candHistLng
                    scratchLiveTailTier = 1
                    scratchLiveTailAnchorFromSegment = false
                    return true
                }
            }
        }

        return false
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
            val mid = previewPoints[previewPoints.size / 2]
            val last = previewPoints.last()
            hash = 31 * hash + (density * 100f).roundToInt()
            hash = 31 * hash + (first.lat * 100000).toInt()
            hash = 31 * hash + (first.lng * 100000).toInt()
            hash = 31 * hash + (mid.lat * 100000).toInt()
            hash = 31 * hash + (mid.lng * 100000).toInt()
            hash = 31 * hash + (last.lat * 100000).toInt()
            hash = 31 * hash + (last.lng * 100000).toInt()
            hash
        }
        if (lastDeadReckoningSig == nextSig) {
            if (!shouldRender || (deadReckoningPreviewPolyline != null && map.overlays.contains(deadReckoningPreviewPolyline))) {
                return false
            }
        }
        lastDeadReckoningSig = nextSig

        if (!shouldRender) {
            val existing = deadReckoningPreviewPolyline ?: return false
            map.overlays.remove(existing)
            deadReckoningPreviewPolyline = null
            return true
        }

        populateDeadReckoningGeoScratch(previewPoints)
        val dashEffect = acquireDeadReckoningDashEffect(density)
        val existing = deadReckoningPreviewPolyline
        if (existing != null) {
            existing.setPoints(deadReckoningGeoScratch)
            existing.outlinePaint.color = DEAD_RECKONING_PREVIEW_COLOR_ARGB
            existing.outlinePaint.strokeWidth = DEAD_RECKONING_PREVIEW_WIDTH_DP * density
            existing.outlinePaint.pathEffect = dashEffect
            if (!map.overlays.contains(existing)) {
                insertLiveTailOverlay(map, existing)
            }
        } else {
            val poly = Polyline(map).apply {
                setPoints(deadReckoningGeoScratch)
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
        val afterTailCasing = if (poly === liveBreadcrumbTailPolyline) {
            liveBreadcrumbTailCasingPolyline?.let { casing ->
                map.overlays.indexOf(casing).takeIf { it >= 0 }?.plus(1)
            }
        } else {
            null
        }
        val afterBreadcrumbs = breadcrumbPolylines.lastOrNull()?.let { lastCrumb ->
            map.overlays.indexOf(lastCrumb).takeIf { it >= 0 }?.plus(1)
        }
        val beforeGeofencesOrRoutes = map.overlays.indexOfFirst { ov ->
            ov is Polygon || ov in routePolylines
        }.takeIf { it >= minInsertIndex }
        val targetIndex = (afterTailCasing ?: afterBreadcrumbs ?: beforeGeofencesOrRoutes ?: map.overlays.size)
            .coerceIn(minInsertIndex, map.overlays.size)
        map.overlays.add(targetIndex, poly)
    }

    fun renderRouteCorridor(
        map: MapView,
        routePoints: List<LatLngPoint>,
        threatSegments: List<ThreatRouteSegment>,
        carPoint: LatLngPoint? = null,
        carHeadingDeg: Double? = null,
        preservedTraversedPoints: List<LatLngPoint> = com.example.service.NavigatorHolder.getPreservedTraversedRouteTail()
    ): Boolean {
        val effectivePreservedTail = if (routePoints.size >= 2) preservedTraversedPoints else emptyList()
        val activeRouteColorArgb = resolveActiveRouteColorArgb()
        val nextSig = computeRouteSignature(
            routePoints = routePoints,
            threatSegments = threatSegments,
            activeRouteColorArgb = activeRouteColorArgb,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            preservedTraversedPoints = effectivePreservedTail
        )
        if (lastRouteSig == nextSig) return false
        lastRouteSig = nextSig

        // Strictly mutate only routePolylines so custom overlays (RF/SABRE heatmaps, traffic, etc.)
        // are never wiped during Active Navigation transitions or >5 mph auto-start.
        if (routePolylines.isNotEmpty()) {
            map.overlays.removeAll(routePolylines)
            routePolylines.clear()
        }

        val cleanedRoutePts = if (routePoints.size >= 2) {
            routeGeometryCleanCache.getOrClean(routePoints, minSizeToClean = 2)
        } else {
            emptyList()
        }
        val splitRoute = if (cleanedRoutePts.size >= 2 && carPoint != null) {
            splitRouteAtVehicleProgress(
                routePoints = cleanedRoutePts,
                carPoint = carPoint,
                carHeadingDeg = carHeadingDeg
            )
        } else {
            null
        }

        if (threatSegments.isNotEmpty()) {
            val passedPts = mergeTraversedRouteTail(
                preservedTail = effectivePreservedTail,
                currentPassedPoints = splitRoute?.passedPoints.orEmpty(),
                carPoint = carPoint
            )
            val forwardPts = splitRoute?.forwardPoints ?: cleanedRoutePts

            // 1. Render passed (already-driven) route behind the vehicle in low-alpha muted slate
            // so cloverleafs and complex interchanges clearly de-emphasize driven loops.
            if (passedPts.size >= 2) {
                val passedGeo = toGeoPointsList(passedPts)
                val passedCasing = Polyline(map).apply {
                    setPoints(passedGeo)
                    outlinePaint.color = PASSED_ROUTE_CASING_COLOR_ARGB
                    outlinePaint.strokeWidth = PASSED_ROUTE_CASING_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                val passedInner = Polyline(map).apply {
                    setPoints(passedGeo)
                    outlinePaint.color = PASSED_ROUTE_INNER_COLOR_ARGB
                    outlinePaint.strokeWidth = PASSED_ROUTE_INNER_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                routePolylines.add(passedCasing)
                routePolylines.add(passedInner)
                map.overlays.add(passedCasing)
                map.overlays.add(passedInner)
            }

            // 2. Draw crisp dark outer casing (#0F172A) for the forward route path first so the forward
            // corridor stands out cleanly over cyan/magenta radar heatmap blobs and satellite tiles.
            if (forwardPts.size >= 2) {
                val casingPoly = Polyline(map).apply {
                    setPoints(toGeoPointsList(forwardPts))
                    outlinePaint.color = ACTIVE_ROUTE_CASING_COLOR_ARGB
                    outlinePaint.strokeWidth = ACTIVE_ROUTE_CASING_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                routePolylines.add(casingPoly)
                map.overlays.add(casingPoly)
            }

            val forwardAnchor = splitRoute?.splitPoint
            for (sIdx in 0 until threatSegments.size) {
                val seg = threatSegments[sIdx]
                val rawSegPts = routeGeometryCleanCache.getOrClean(seg.points, minSizeToClean = 2)
                val forwardSegPts = if (splitRoute != null && forwardAnchor != null && cleanedRoutePts.size >= 2) {
                    trimThreatSegmentToForwardRoute(
                        segmentPoints = rawSegPts,
                        fullRoutePoints = cleanedRoutePts,
                        passedSegmentIndex = splitRoute.segmentIndex,
                        passedSegmentT = splitRoute.segmentFraction,
                        splitPoint = forwardAnchor
                    )
                } else {
                    rawSegPts
                }
                if (forwardSegPts.size >= 2) {
                    val segGeoPoints = toGeoPointsList(forwardSegPts)
                    if (forwardPts.size < 2) {
                        val segCasing = Polyline(map).apply {
                            setPoints(segGeoPoints)
                            outlinePaint.color = ACTIVE_ROUTE_CASING_COLOR_ARGB
                            outlinePaint.strokeWidth = ACTIVE_ROUTE_CASING_WIDTH_PX
                            outlinePaint.strokeCap = Paint.Cap.ROUND
                            outlinePaint.strokeJoin = Paint.Join.ROUND
                        }
                        routePolylines.add(segCasing)
                        map.overlays.add(segCasing)
                    }
                    val colorArgb = colorForRiskTier(seg.riskTier, activeRouteColorArgb)
                    val poly = Polyline(map).apply {
                        setPoints(segGeoPoints)
                        outlinePaint.color = colorArgb
                        outlinePaint.strokeWidth = ACTIVE_ROUTE_INNER_WIDTH_PX
                        outlinePaint.strokeCap = Paint.Cap.ROUND
                        outlinePaint.strokeJoin = Paint.Join.ROUND
                    }
                    routePolylines.add(poly)
                    map.overlays.add(poly)
                }
            }
        } else if (cleanedRoutePts.size >= 2) {
            val passedPts = mergeTraversedRouteTail(
                preservedTail = effectivePreservedTail,
                currentPassedPoints = splitRoute?.passedPoints.orEmpty(),
                carPoint = carPoint
            )
            val forwardPts = splitRoute?.forwardPoints ?: cleanedRoutePts

            if (passedPts.size >= 2) {
                val passedGeo = toGeoPointsList(passedPts)
                val passedCasing = Polyline(map).apply {
                    setPoints(passedGeo)
                    outlinePaint.color = PASSED_ROUTE_CASING_COLOR_ARGB
                    outlinePaint.strokeWidth = PASSED_ROUTE_CASING_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                val passedInner = Polyline(map).apply {
                    setPoints(passedGeo)
                    outlinePaint.color = PASSED_ROUTE_INNER_COLOR_ARGB
                    outlinePaint.strokeWidth = PASSED_ROUTE_INNER_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                routePolylines.add(passedCasing)
                routePolylines.add(passedInner)
                map.overlays.add(passedCasing)
                map.overlays.add(passedInner)
            }

            if (forwardPts.size >= 2) {
                val geoPoints = toGeoPointsList(forwardPts)
                val casingPoly = Polyline(map).apply {
                    setPoints(geoPoints)
                    outlinePaint.color = ACTIVE_ROUTE_CASING_COLOR_ARGB
                    outlinePaint.strokeWidth = ACTIVE_ROUTE_CASING_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                val innerPoly = Polyline(map).apply {
                    setPoints(geoPoints)
                    outlinePaint.color = activeRouteColorArgb
                    outlinePaint.strokeWidth = ACTIVE_ROUTE_INNER_WIDTH_PX
                    outlinePaint.strokeCap = Paint.Cap.ROUND
                    outlinePaint.strokeJoin = Paint.Join.ROUND
                }
                routePolylines.add(casingPoly)
                routePolylines.add(innerPoly)
                map.overlays.add(casingPoly)
                map.overlays.add(innerPoly)
            }
        }
        return true
    }

    private fun toGeoPointsList(points: List<LatLngPoint>): ArrayList<GeoPoint> {
        val out = ArrayList<GeoPoint>(points.size)
        for (i in 0 until points.size) {
            val p = points[i]
            out.add(GeoPoint(p.lat, p.lng))
        }
        return out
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
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        detectorGpsPois: List<DetectorGpsPoi> = emptyList(),
        sabreAlerts: List<RoadAlert> = emptyList(),
        mapOrientationDeg: Float = map.mapOrientation,
        promotedRlcCameras: List<TrafficCamera> = emptyList()
    ): Boolean {
        val normalizedScale = VehicleProfile.normalizeHazardIconScale(hazardIconScale)
        val withDetectorCameras = if (detectorGpsPois.any {
                it.type == DetectorGpsPoiType.SPEED_CAMERA || it.type == DetectorGpsPoiType.RED_LIGHT_CAMERA
            }
        ) {
            TrafficCameraRepository.mergeDetectorGpsCameras(
                baseCameras = cameras,
                detectorGpsPois = detectorGpsPois,
                radiusMeters = TrafficCameraRepository.DETECTOR_GPS_DEDUP_RADIUS_METERS
            )
        } else {
            cameras
        }
        val mergedCameras = if (promotedRlcCameras.isNotEmpty()) {
            TrafficCameraRepository.mergePromotedMrcdRlcCameras(
                baseCameras = withDetectorCameras,
                promotedRlcCameras = promotedRlcCameras,
                mergeRadiusMeters = TrafficCameraRepository.PROMOTED_RLC_MERGE_RADIUS_METERS
            )
        } else {
            withDetectorCameras
        }
        visibleCamerasScratch.clear()
        val eligibleCameras = ArrayList<TrafficCamera>(mergedCameras.size)
        for (i in 0 until mergedCameras.size) {
            val cam = mergedCameras[i]
            val enabledForType = when (cam.type) {
                TrafficCameraType.SPEED_CAMERA -> speedCamEnabled
                TrafficCameraType.RED_LIGHT_CAMERA -> redLightCamEnabled
                TrafficCameraType.COMBINED -> speedCamEnabled || redLightCamEnabled
            }
            if (!enabledForType) continue
            if (isDetectorGpsCameraSource(cam.source) &&
                isNearSabreCameraAlert(
                    cam = cam,
                    sabreAlerts = sabreAlerts,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    activeRoutePoints = activeRoutePoints
                )
            ) {
                continue
            }
            if (WzSabreMarkerDrawables.isEventCulledAfterPassing(
                    eventLat = cam.lat,
                    eventLng = cam.lng,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = activeRoutePoints
                )
            ) {
                continue
            }
            eligibleCameras.add(cam)
        }
        if (eligibleCameras.size > 60 && carPoint != null) {
            eligibleCameras.sortWith { a, b ->
                val aDet = isDetectorGpsCameraSource(a.source)
                val bDet = isDetectorGpsCameraSource(b.source)
                if (aDet != bDet) {
                    if (aDet) -1 else 1
                } else {
                    val da = haversineMeters(carPoint.lat, carPoint.lng, a.lat, a.lng)
                    val db = haversineMeters(carPoint.lat, carPoint.lng, b.lat, b.lng)
                    da.compareTo(db)
                }
            }
        }
        val cleanOrientationDeg = if (mapOrientationDeg.isFinite()) mapOrientationDeg else 0f
        var fadeHash = 1
        val limit = minOf(eligibleCameras.size, 60)
        for (i in 0 until limit) {
            val cam = eligibleCameras[i]
            val idx = visibleCamerasScratch.size
            val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = cam.lat,
                eventLng = cam.lng,
                carPoint = carPoint,
                carHeadingDeg = carHeadingDeg,
                routePoints = activeRoutePoints
            )
            visibleCamerasScratch.add(cam)
            visibleCameraAlphasScratch[idx] = fadeAlpha
            fadeHash = 31 * fadeHash + (fadeAlpha * 20f).roundToInt()
        }
        lastRenderedRedLightCamEnabled = redLightCamEnabled
        val orientationBucket = quantizeDirectionBucket(cleanOrientationDeg)
        val nextSig = computeCameraSignature(
            speedCamEnabled = speedCamEnabled,
            redLightCamEnabled = redLightCamEnabled,
            cameras = visibleCamerasScratch,
            hazardIconScale = normalizedScale,
            fadeSignature = fadeHash * 31 + orientationBucket
        )
        if (lastCameraSig == nextSig) {
            rebuildActiveRenderedRlcCamerasFromVisible(map, redLightCamEnabled)
            return false
        }
        lastCameraSig = nextSig

        if (lastCameraMapRef?.get() !== map) {
            cameraMarkerPool.clear()
            lastCameraMapRef = WeakReference(map)
        }

        val sizeDp = WzSabreMarkerDrawables.recommendedCameraSizeDp(normalizedScale)
        val sizePx = WzSabreMarkerDrawables.recommendedCameraSizePx(normalizedScale, density)
        val iconStyleChanged = lastCameraIconScale != normalizedScale || lastCameraIconDensity != density
        lastCameraIconScale = normalizedScale
        lastCameraIconDensity = density
        val ctx = map.context

        // Fast path: if the exact same markers are already attached, update alpha/position in-place
        var canUpdateInPlace = true
        var activeCount = 0
        for (i in 0 until visibleCamerasScratch.size) {
            if (visibleCameraAlphasScratch[i] > 0.01f) activeCount++
        }
        if (cameraMarkers.size != activeCount) {
            canUpdateInPlace = false
        } else {
            var markerIdx = 0
            for (i in 0 until visibleCamerasScratch.size) {
                if (visibleCameraAlphasScratch[i] <= 0.01f) continue
                val cam = visibleCamerasScratch[i]
                val pooled = cameraMarkerPool[cam.id]
                if (pooled == null || cameraMarkers[markerIdx] !== pooled || !map.overlays.contains(pooled)) {
                    canUpdateInPlace = false
                    break
                }
                markerIdx++
            }
        }

        if (!canUpdateInPlace && cameraMarkers.isNotEmpty()) {
            map.overlays.removeAll(cameraMarkers)
            cameraMarkers.clear()
        }

        var markerCursor = 0
        for (i in 0 until visibleCamerasScratch.size) {
            val fadeAlpha = visibleCameraAlphasScratch[i]
            if (fadeAlpha <= 0.01f) continue
            val cam = visibleCamerasScratch[i]
            val existingMarker = cameraMarkerPool[cam.id]
            val marker = existingMarker ?: Marker(map).also { created ->
                created.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                // Upright viewport lock regardless of heading-up map rotation (iconRotate = 0f)
                created.isFlat = false
                created.rotation = ProximityRingStyle.ICON_ROTATE_DEG
                cameraMarkerPool[cam.id] = created
            }
            val pos = marker.position
            if (pos == null || pos.latitude != cam.lat || pos.longitude != cam.lng) {
                if (pos != null) {
                    pos.setCoords(cam.lat, cam.lng)
                } else {
                    marker.position = GeoPoint(cam.lat, cam.lng)
                }
            }
            marker.alpha = fadeAlpha
            val dirBucket = cam.bearingDeg?.takeIf { it.isFinite() }?.let { bearing ->
                quantizeDirectionBucket((bearing.toFloat() + cleanOrientationDeg))
            } ?: -1
            val styleTag = "${cam.type.ordinal}|$dirBucket|${if (cam.mrcdVerified) 1 else 0}"
            if (existingMarker == null || marker.relatedObject != styleTag || iconStyleChanged) {
                val fill = when (cam.type) {
                    TrafficCameraType.SPEED_CAMERA -> Color.rgb(168, 85, 247) // Vivid Violet
                    TrafficCameraType.RED_LIGHT_CAMERA -> Color.rgb(239, 68, 68) // Crimson Red
                    TrafficCameraType.COMBINED -> Color.rgb(245, 158, 11) // Warm Amber
                }
                val limitPart = cam.speedLimitMph?.let { " • Limit $it mph" }.orEmpty()
                val roadPart = cam.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                val headingPart = cam.bearingDeg?.takeIf { it.isFinite() }?.let { " • ${it.roundToInt()}°" }.orEmpty()
                marker.title = if (cam.mrcdVerified) {
                    "${cam.type.label} (MRCD Verified)"
                } else {
                    cam.type.label
                }
                marker.snippet = "${cam.source}$limitPart$headingPart$roadPart"
                marker.icon = if (ctx != null) {
                    val baseDrawable = WzSabreMarkerDrawables.createCameraMarkerDrawable(
                        context = ctx,
                        cameraType = cam.type,
                        sizeDp = sizeDp,
                        hazardIconScale = normalizedScale,
                        mrcdVerified = cam.mrcdVerified
                    )
                    if (dirBucket >= 0) {
                        createDirectionalCameraDrawable(
                            context = ctx,
                            baseDrawable = baseDrawable,
                            cameraType = cam.type,
                            sizePx = sizePx,
                            screenAngleBucketDeg = dirBucket * DIRECTION_TICK_STEP_DEG,
                            mrcdVerified = cam.mrcdVerified
                        )
                    } else {
                        baseDrawable
                    }
                } else {
                    circleIconFactory(fill, WzSabreMarkerDrawables.OUTER_CONTRAST_HALO_COLOR_ARGB, sizePx)
                }
                marker.relatedObject = styleTag
            }
            if (!canUpdateInPlace) {
                cameraMarkers.add(marker)
                map.overlays.add(marker)
            } else {
                markerCursor++
            }
        }
        if (cameraMarkerPool.size > 160) {
            cameraMarkerPool.clear()
            var k = 0
            for (j in 0 until visibleCamerasScratch.size) {
                if (visibleCameraAlphasScratch[j] > 0.01f && k < cameraMarkers.size) {
                    cameraMarkerPool[visibleCamerasScratch[j].id] = cameraMarkers[k++]
                }
            }
        }
        rebuildActiveRenderedRlcCamerasFromVisible(map, redLightCamEnabled)
        return true
    }

    /**
     * Populates [activeRenderedRlcCameras] strictly from [TrafficCameraType.RED_LIGHT_CAMERA] and
     * [TrafficCameraType.COMBINED] entries whose [Marker] is actively attached to `map.overlays`
     * with visible opacity (`alpha > 0.01f`), guaranteeing a `TRAFFIC_LIGHT` marker is never
     * suppressed unless a real RLC/Combined camera icon is visibly drawn on the map.
     */
    private fun rebuildActiveRenderedRlcCamerasFromVisible(
        map: MapView,
        redLightCamEnabled: Boolean
    ) {
        activeRenderedRlcCameras.clear()
        if (!redLightCamEnabled) return
        for (i in 0 until visibleCamerasScratch.size) {
            if (visibleCameraAlphasScratch[i] <= 0.01f) continue
            val cam = visibleCamerasScratch[i]
            if (cam.id.isBlank()) continue
            if (cam.type != TrafficCameraType.RED_LIGHT_CAMERA &&
                cam.type != TrafficCameraType.COMBINED
            ) {
                continue
            }
            val marker = cameraMarkerPool[cam.id]
            if (marker != null && marker.alpha > 0.01f && map.overlays.contains(marker)) {
                activeRenderedRlcCameras.add(cam)
            }
        }
    }

    internal fun computeActiveRenderedRlcSignature(): Int {
        var sig = if (lastRenderedRedLightCamEnabled) 1 else 0
        sig = 31 * sig + activeRenderedRlcCameras.size
        for (i in 0 until activeRenderedRlcCameras.size) {
            val cam = activeRenderedRlcCameras[i]
            sig = 31 * sig + cam.id.hashCode()
            sig = 31 * sig + cam.type.ordinal
            sig = 31 * sig + (cam.lat * 100_000.0).roundToInt()
            sig = 31 * sig + (cam.lng * 100_000.0).roundToInt()
            sig = 31 * sig + if (cam.mrcdVerified) 1 else 0
        }
        return sig
    }

    /**
     * Renders live Uniden R8w `15005991` [DetectorGpsPoiType.USER_MARK] (`0x03`) bookmark pins
     * as compact, low-clutter viewport-upright markers strictly below active threat markers and
     * the vehicle avatar (clearly distinct from lockout/mute icons).
     */
    fun renderDetectorUserMarks(
        map: MapView,
        detectorGpsPois: List<DetectorGpsPoi>,
        hazardIconScale: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE,
        density: Float = map.context?.resources?.displayMetrics?.density?.coerceAtLeast(1f) ?: 1.5f,
        carPoint: LatLngPoint? = null
    ): Boolean {
        visibleUserMarksScratch.clear()
        val allUserMarks = ArrayList<DetectorGpsPoi>(detectorGpsPois.size)
        for (i in 0 until detectorGpsPois.size) {
            val poi = detectorGpsPois[i]
            if (poi.type != DetectorGpsPoiType.USER_MARK) continue
            if (!poi.latitude.isFinite() || !poi.longitude.isFinite() ||
                poi.latitude !in -90.0..90.0 || poi.longitude !in -180.0..180.0
            ) {
                continue
            }
            allUserMarks.add(poi)
        }
        if (allUserMarks.size > 48 && carPoint != null) {
            allUserMarks.sortWith { a, b ->
                val da = haversineMeters(carPoint.lat, carPoint.lng, a.latitude, a.longitude)
                val db = haversineMeters(carPoint.lat, carPoint.lng, b.latitude, b.longitude)
                da.compareTo(db)
            }
        }
        val limit = minOf(allUserMarks.size, 48)
        for (i in 0 until limit) {
            visibleUserMarksScratch.add(allUserMarks[i])
        }

        val clampedScale = VehicleProfile.normalizeHazardIconScale(hazardIconScale).coerceIn(1.0f, 2.5f)
        val sizeDp = (18f * (0.72f + 0.28f * clampedScale)).coerceIn(18f, 26f)
        val sizePx = (sizeDp * density.coerceAtLeast(1f)).roundToInt().coerceIn(18, 128)
        var nextSig = visibleUserMarksScratch.size
        nextSig = 31 * nextSig + sizePx
        for (i in 0 until visibleUserMarksScratch.size) {
            val p = visibleUserMarksScratch[i]
            nextSig = 31 * nextSig + (p.latitude * 100_000.0).roundToInt()
            nextSig = 31 * nextSig + (p.longitude * 100_000.0).roundToInt()
        }
        if (lastUserMarkSig == nextSig) return false
        lastUserMarkSig = nextSig

        if (lastUserMarkMapRef?.get() !== map) {
            userMarkMarkerPool.clear()
            lastUserMarkMapRef = WeakReference(map)
        }
        if (userMarkMarkers.isNotEmpty()) {
            map.overlays.removeAll(userMarkMarkers)
            userMarkMarkers.clear()
        }
        if (visibleUserMarksScratch.isEmpty()) return true

        val ctx = map.context ?: return true
        val iconBmp = createUserMarkBookmarkBitmap(sizePx)
        for (i in 0 until visibleUserMarksScratch.size) {
            val poi = visibleUserMarksScratch[i]
            val key = "${(poi.latitude * 100_000.0).roundToInt()}_${(poi.longitude * 100_000.0).roundToInt()}"
            val existing = userMarkMarkerPool[key]
            val marker = existing ?: Marker(map).also { created ->
                created.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                created.isFlat = false
                created.rotation = ProximityRingStyle.ICON_ROTATE_DEG
                created.subDescription = USER_MARK_MARKER_TAG
                userMarkMarkerPool[key] = created
            }
            marker.isFlat = false
            marker.rotation = ProximityRingStyle.ICON_ROTATE_DEG
            marker.subDescription = USER_MARK_MARKER_TAG
            val pos = marker.position
            if (pos == null) {
                marker.position = GeoPoint(poi.latitude, poi.longitude)
            } else if (pos.latitude != poi.latitude || pos.longitude != poi.longitude) {
                pos.setCoords(poi.latitude, poi.longitude)
            }
            marker.alpha = 0.92f
            if (existing == null || (marker.relatedObject as? Int) != sizePx) {
                marker.title = "User Mark"
                marker.snippet = "Uniden R8w GPS Mark"
                marker.icon = BitmapDrawable(ctx.resources, iconBmp)
                marker.relatedObject = sizePx
            }
            userMarkMarkers.add(marker)
            map.overlays.add(marker)
        }
        if (userMarkMarkerPool.size > 96) {
            userMarkMarkerPool.clear()
            for (i in 0 until minOf(visibleUserMarksScratch.size, userMarkMarkers.size)) {
                val p = visibleUserMarksScratch[i]
                val key = "${(p.latitude * 100_000.0).roundToInt()}_${(p.longitude * 100_000.0).roundToInt()}"
                userMarkMarkerPool[key] = userMarkMarkers[i]
            }
        }
        return true
    }

    private fun createDirectionalCameraDrawable(
        context: android.content.Context,
        baseDrawable: Drawable,
        cameraType: TrafficCameraType,
        sizePx: Int,
        screenAngleBucketDeg: Float,
        mrcdVerified: Boolean = false
    ): Drawable {
        val safeSize = sizePx.coerceIn(18, 360)
        val cacheKey = "${cameraType.ordinal}|$safeSize|${screenAngleBucketDeg.roundToInt()}|${if (mrcdVerified) 1 else 0}"
        val cached = cameraDirectionalBitmapCache[cacheKey]
        if (cached != null && !cached.isRecycled) {
            return BitmapDrawable(context.resources, cached)
        }
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        baseDrawable.setBounds(0, 0, safeSize, safeSize)
        baseDrawable.draw(canvas)

        val s = safeSize.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f
        val rad = Math.toRadians((screenAngleBucketDeg - 90f).toDouble())
        val tipR = s * 0.495f
        val baseR = s * 0.375f
        val halfSpreadRad = 0.24

        val tipX = cx + (tipR * cos(rad)).toFloat()
        val tipY = cy + (tipR * sin(rad)).toFloat()
        val leftX = cx + (baseR * cos(rad - halfSpreadRad)).toFloat()
        val leftY = cy + (baseR * sin(rad - halfSpreadRad)).toFloat()
        val rightX = cx + (baseR * cos(rad + halfSpreadRad)).toFloat()
        val rightY = cy + (baseR * sin(rad + halfSpreadRad)).toFloat()

        scratchPath.rewind()
        scratchPath.moveTo(tipX, tipY)
        scratchPath.lineTo(leftX, leftY)
        scratchPath.lineTo(rightX, rightY)
        scratchPath.close()

        scratchPaint.reset()
        scratchPaint.isAntiAlias = true
        scratchPaint.style = Paint.Style.STROKE
        scratchPaint.strokeJoin = Paint.Join.ROUND
        scratchPaint.strokeWidth = (s * 0.065f).coerceAtLeast(1.8f)
        scratchPaint.color = Color.argb(245, 2, 6, 23) // #020617 dark contrast casing
        canvas.drawPath(scratchPath, scratchPaint)

        scratchPaint.style = Paint.Style.FILL
        scratchPaint.color = Color.argb(252, 248, 250, 252) // crisp white directional tick
        canvas.drawPath(scratchPath, scratchPaint)

        if (cameraDirectionalBitmapCache.size >= 160) {
            cameraDirectionalBitmapCache.clear()
        }
        cameraDirectionalBitmapCache[cacheKey] = bmp
        return BitmapDrawable(context.resources, bmp)
    }

    private fun createUserMarkBookmarkBitmap(sizePx: Int): Bitmap {
        val safeSize = sizePx.coerceIn(18, 128)
        userMarkBitmapCache[safeSize]?.takeIf { !it.isRecycled }?.let { return it }

        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = safeSize.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f

        // Dark #020617 outer contrast halo
        scratchPaint.reset()
        scratchPaint.isAntiAlias = true
        scratchPaint.style = Paint.Style.FILL
        scratchPaint.color = Color.argb(244, 2, 6, 23)
        canvas.drawRoundRect(
            RectF(s * 0.14f, s * 0.08f, s * 0.86f, s * 0.92f),
            s * 0.22f,
            s * 0.22f,
            scratchPaint
        )

        // Crisp white inner rim
        scratchPaint.style = Paint.Style.STROKE
        scratchPaint.strokeWidth = (s * 0.06f).coerceAtLeast(1.4f)
        scratchPaint.color = Color.argb(242, 248, 250, 252)
        canvas.drawRoundRect(
            RectF(s * 0.19f, s * 0.13f, s * 0.81f, s * 0.87f),
            s * 0.18f,
            s * 0.18f,
            scratchPaint
        )

        // Obsidian inner badge
        scratchPaint.style = Paint.Style.FILL
        scratchPaint.color = Color.rgb(15, 23, 42)
        canvas.drawRoundRect(
            RectF(s * 0.22f, s * 0.16f, s * 0.78f, s * 0.84f),
            s * 0.15f,
            s * 0.15f,
            scratchPaint
        )

        // Distinct notched Emerald-Teal (#10B981) bookmark ribbon glyph
        scratchPath.rewind()
        scratchPath.moveTo(s * 0.34f, s * 0.27f)
        scratchPath.lineTo(s * 0.66f, s * 0.27f)
        scratchPath.lineTo(s * 0.66f, s * 0.74f)
        scratchPath.lineTo(cx, s * 0.59f)
        scratchPath.lineTo(s * 0.34f, s * 0.74f)
        scratchPath.close()

        scratchPaint.color = Color.rgb(16, 185, 129) // #10B981 distinct from lockout/mute/camera/threat
        canvas.drawPath(scratchPath, scratchPaint)

        scratchPaint.style = Paint.Style.STROKE
        scratchPaint.strokeWidth = (s * 0.038f).coerceAtLeast(1.0f)
        scratchPaint.color = Color.argb(220, 209, 250, 229)
        canvas.drawPath(scratchPath, scratchPaint)

        userMarkBitmapCache[safeSize] = bmp
        return bmp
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

        if (lastAircraftMapRef?.get() !== map) {
            aircraftMarkerPool.clear()
            lastAircraftMapRef = WeakReference(map)
        }

        if (aircraftMarkers.isNotEmpty()) {
            map.overlays.removeAll(aircraftMarkers)
            aircraftMarkers.clear()
        }

        if (showAircraft) {
            for (i in 0 until targets.size) {
                val target = targets[i]
                val styleCode = (if (target.orbitDetected) 2 else 0) or
                    (if (target.isLikelyLawEnforcementOrbit) 1 else 0)
                val existingMarker = aircraftMarkerPool[target.icao24]
                val marker = existingMarker ?: Marker(map).also { created ->
                    created.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    aircraftMarkerPool[target.icao24] = created
                }
                val pos = marker.position
                if (pos == null) {
                    marker.position = GeoPoint(target.lat, target.lng)
                } else if (pos.latitude != target.lat || pos.longitude != target.lng) {
                    pos.setCoords(target.lat, target.lng)
                }
                marker.rotation = -target.headingDeg.toFloat()
                if (existingMarker == null || (marker.relatedObject as? Int) != styleCode) {
                    val fill = when {
                        target.orbitDetected -> Color.rgb(255, 59, 92)
                        target.isLikelyLawEnforcementOrbit -> Color.rgb(255, 184, 0)
                        else -> Color.rgb(0, 229, 255)
                    }
                    val stroke = if (target.orbitDetected) Color.rgb(255, 214, 102) else Color.WHITE
                    marker.title = if (target.isLikelyLawEnforcementOrbit) {
                        "✈ ${target.callsign} (LE)"
                    } else {
                        "✈ ${target.callsign}"
                    }
                    marker.icon = circleIconFactory(fill, stroke, if (target.isLikelyLawEnforcementOrbit) 24 else 18)
                    marker.relatedObject = styleCode
                }
                val reasonSuffix = target.lawEnforcementMatchReason?.let { " • $it" }.orEmpty()
                val turnSuffix = if (target.orbitDetected) " • Orbit ${target.cumulativeTurnDeg.toInt()}°" else ""
                marker.snippet = String.format(
                    Locale.US,
                    "%d ft • %d kt • %s%s%s",
                    target.altitudeFeet,
                    target.speedKnots,
                    target.feedSource,
                    reasonSuffix,
                    turnSuffix
                )
                aircraftMarkers.add(marker)
                map.overlays.add(marker)
            }
        }
        return true
    }

    fun renderRoadControlMarkers(
        map: MapView,
        showRoadControls: Boolean,
        controls: List<UpcomingRoadControl>,
        hazardIconScale: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE,
        carPoint: LatLngPoint? = null,
        carHeadingDeg: Double? = null,
        activeRoutePoints: List<LatLngPoint> = emptyList(),
        surfaceDensity: Float? = null,
        isCompact: Boolean = false,
        renderedCameras: List<TrafficCamera> = activeRenderedRlcCameras,
        redLightCamEnabled: Boolean = lastRenderedRedLightCamEnabled
    ): Boolean {
        val normalizedScale = VehicleProfile.normalizeHazardIconScale(hazardIconScale)
        val density = (surfaceDensity ?: map.context?.resources?.displayMetrics?.density ?: 1.5f)
            .coerceAtLeast(1f)
        val effectiveCompact = isCompact || (map.width in 1..850 && density <= 1.25f)
        val targetSizePx = resolveAaRoadControlSizePx(
            hazardIconScale = normalizedScale,
            density = density,
            isCompact = effectiveCompact
        )
        val filteredControls = filterRoadControlsSuppressedByRenderedRlc(
            controls = controls,
            renderedCameras = renderedCameras,
            redLightCamEnabled = redLightCamEnabled
        )
        val sig = computeRoadControlLayerSignature(
            showRoadControls = showRoadControls,
            normalizedHazardScale = normalizedScale,
            targetSizePx = targetSizePx,
            controls = controls,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            activeRoutePoints = activeRoutePoints,
            renderedCameras = renderedCameras,
            redLightCamEnabled = redLightCamEnabled
        )
        if (lastRoadControlSig == sig) return false
        lastRoadControlSig = sig

        if (lastRoadControlMapRef?.get() !== map) {
            roadControlMarkerPool.clear()
            lastRoadControlMapRef = WeakReference(map)
        }

        if (roadControlMarkers.isNotEmpty()) {
            map.overlays.removeAll(roadControlMarkers)
            roadControlMarkers.clear()
        }

        if (showRoadControls && filteredControls.isNotEmpty()) {
            val ctx = map.context
            val limit = minOf(filteredControls.size, 32)
            for (i in 0 until limit) {
                val rc = filteredControls[i]
                if (WzSabreMarkerDrawables.isEventCulledAfterPassing(
                        eventLat = rc.latitude,
                        eventLng = rc.longitude,
                        carPoint = carPoint,
                        carHeadingDeg = carHeadingDeg,
                        routePoints = activeRoutePoints
                    )
                ) {
                    continue
                }
                val fadeAlpha = WzSabreMarkerDrawables.computePassedEventOpacity(
                    eventLat = rc.latitude,
                    eventLng = rc.longitude,
                    carPoint = carPoint,
                    carHeadingDeg = carHeadingDeg,
                    routePoints = activeRoutePoints,
                    baseAlpha = AA_ROAD_CONTROL_BASE_ALPHA
                )
                if (fadeAlpha <= 0.01f) continue
                val existing = roadControlMarkerPool[rc.id]
                val marker = existing ?: Marker(map).also { created ->
                    created.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    // Upright viewport lock regardless of heading-up map rotation (iconRotate = 0f)
                    created.isFlat = false
                    created.rotation = AA_ROAD_CONTROL_ICON_ROTATE_DEG
                    created.subDescription = ROAD_CONTROL_MARKER_TAG
                    roadControlMarkerPool[rc.id] = created
                }
                marker.isFlat = false
                marker.rotation = AA_ROAD_CONTROL_ICON_ROTATE_DEG
                val pos = marker.position
                if (pos == null) {
                    marker.position = GeoPoint(rc.latitude, rc.longitude)
                } else if (pos.latitude != rc.latitude || pos.longitude != rc.longitude) {
                    pos.setCoords(rc.latitude, rc.longitude)
                }
                marker.alpha = fadeAlpha
                val isLearned = rc.source == RoadControlSource.LEARNED || rc.source == RoadControlSource.USER_LOCKED
                val styleTag = "${rc.controlType.name}_${isLearned}_${targetSizePx}_${effectiveCompact}"
                if (existing == null || marker.relatedObject != styleTag) {
                    if (ctx != null) {
                        marker.icon = createAaRoadControlDrawable(
                            context = ctx,
                            controlType = rc.controlType,
                            hazardIconScale = normalizedScale,
                            isLearned = isLearned,
                            surfaceDensity = density,
                            isCompact = effectiveCompact
                        )
                    }
                    marker.title = rc.controlType.label
                    val roadSuffix = rc.roadName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                    marker.snippet = "${rc.source.label}$roadSuffix"
                    marker.relatedObject = styleTag
                }
                // Enforce Z-order strictly above heatmaps, geofence polygons, and route/traffic polylines,
                // and below Tier 8 camera/hazard markers and Tier 10 vehicle avatar.
                var afterFloorIdx = 0
                for (ovIdx in 0 until map.overlays.size) {
                    val ov = map.overlays[ovIdx]
                    if (ov is HeatmapOsmdroidOverlay || ov is Polygon || ov is Polyline) {
                        afterFloorIdx = ovIdx + 1
                    }
                }
                val beforeHazardIdx = map.overlays.indexOfFirst { ov ->
                    ov is Marker &&
                        ov.subDescription != ROAD_CONTROL_MARKER_TAG &&
                        ov.subDescription != USER_MARK_MARKER_TAG
                }.takeIf { it >= afterFloorIdx }
                val insertIdx = (beforeHazardIdx ?: map.overlays.size)
                    .coerceIn(afterFloorIdx, map.overlays.size)
                roadControlMarkers.add(marker)
                map.overlays.add(insertIdx, marker)
            }
        }
        return true
    }

    private fun createAaRoadControlDrawable(
        context: android.content.Context,
        controlType: RoadControlType,
        hazardIconScale: Float,
        isLearned: Boolean,
        surfaceDensity: Float? = null,
        isCompact: Boolean = false
    ): Drawable {
        val density = (surfaceDensity ?: context.resources.displayMetrics.density).coerceAtLeast(1f)
        val totalSizePx = resolveAaRoadControlSizePx(
            hazardIconScale = hazardIconScale,
            density = density,
            isCompact = isCompact
        )
        val cacheKey = "${controlType.ordinal}|$totalSizePx|$isLearned"
        val cached = roadControlBitmapCache[cacheKey]
        if (cached != null && !cached.isRecycled) {
            cached.density = context.resources.displayMetrics.densityDpi
            return BitmapDrawable(context.resources, cached)
        }

        val bmp = Bitmap.createBitmap(totalSizePx, totalSizePx, Bitmap.Config.ARGB_8888).apply {
            this.density = context.resources.displayMetrics.densityDpi
        }
        val canvas = Canvas(bmp)
        val s = totalSizePx.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f

        // Crisp dark contrast halo (#CC0F172A) + clean white outer ring for instant Street & Satellite legibility
        val ringStrokeWidth = (s * 0.055f).coerceAtLeast(1.8f * density)
        val haloRadius = (s * 0.485f - ringStrokeWidth * 0.35f).coerceAtLeast(s * 0.42f)

        scratchPaint.reset()
        scratchPaint.isAntiAlias = true
        scratchPaint.style = Paint.Style.FILL
        scratchPaint.color = AA_ROAD_CONTROL_HALO_COLOR_ARGB
        canvas.drawCircle(cx, cy, haloRadius, scratchPaint)

        scratchPaint.style = Paint.Style.STROKE
        scratchPaint.strokeWidth = ringStrokeWidth
        scratchPaint.color = AA_ROAD_CONTROL_OUTER_RING_COLOR_ARGB
        canvas.drawCircle(cx, cy, haloRadius - ringStrokeWidth * 0.5f, scratchPaint)

        // Mathematically centered ~70% Traffic Light / Stop Sign vector glyph inside the dark halo.
        // Draw via explicit pixel src->dst Rect so Android's Bitmap.density vs Canvas.density
        // implicit scaling can never shrink or shift the inner glyph into the top-left corner on
        // SYNC 3 / SYNC 4A virtual displays.
        val innerBounds = computeAaRoadControlInnerBoundsPx(
            totalSizePx = totalSizePx,
            fillRatio = AA_ROAD_CONTROL_INNER_GLYPH_RATIO
        )
        val innerSizePx = (innerBounds[2] - innerBounds[0]).coerceIn(16, totalSizePx)
        val innerBmp = WzSabreMarkerDrawables.createRoadControlBitmap(
            controlType = controlType,
            sizePx = innerSizePx,
            isLearned = isLearned
        ).apply {
            this.density = bmp.density
        }
        scratchSrcRect.set(0, 0, innerBmp.width, innerBmp.height)
        scratchDstRect.set(innerBounds[0], innerBounds[1], innerBounds[2], innerBounds[3])
        scratchPaint.reset()
        scratchPaint.isAntiAlias = true
        scratchPaint.isFilterBitmap = true
        canvas.drawBitmap(innerBmp, scratchSrcRect, scratchDstRect, scratchPaint)

        if (roadControlBitmapCache.size >= 32) {
            roadControlBitmapCache.clear()
        }
        roadControlBitmapCache[cacheKey] = bmp
        return BitmapDrawable(context.resources, bmp)
    }

    fun reset() {
        breadcrumbPolylines.clear()
        liveBreadcrumbTailCasingPolyline = null
        liveBreadcrumbTailPolyline = null
        deadReckoningPreviewPolyline = null
        routePolylines.clear()
        breadcrumbOverlayScratch.clear()
        cameraMarkers.clear()
        userMarkMarkers.clear()
        aircraftMarkers.clear()
        roadControlMarkers.clear()
        cameraMarkerPool.clear()
        cameraDirectionalBitmapCache.clear()
        userMarkMarkerPool.clear()
        userMarkBitmapCache.clear()
        aircraftMarkerPool.clear()
        roadControlMarkerPool.clear()
        roadControlBitmapCache.clear()
        routeGeometryCleanCache.clear()
        lastCameraMapRef = null
        lastUserMarkMapRef = null
        lastAircraftMapRef = null
        lastRoadControlMapRef = null
        lastCameraIconScale = Float.NaN
        lastCameraIconDensity = Float.NaN
        deadReckoningGeoScratch.clear()
        deadReckoningGeoPool.clear()
        cachedDeadReckoningDashEffect = null
        cachedDeadReckoningDashDensity = Float.NaN
        visibleCamerasScratch.clear()
        activeRenderedRlcCameras.clear()
        lastRenderedRedLightCamEnabled = false
        visibleUserMarksScratch.clear()
        liveTailHistoryCount = 0
        liveTailLastSampleAtMs = 0L
        liveTailPointsScratch.clear()
        lastLiveTailHash = Int.MIN_VALUE
        lastLiveTailTier = -1
        lastLiveTailDensity = Float.NaN
        lastLiveTailSatellite = false
        scratchLiveTailAnchorFromSegment = false
        lastBreadcrumbSig = null
        lastDeadReckoningSig = null
        lastRouteSig = null
        lastCameraSig = null
        lastUserMarkSig = null
        lastAircraftSig = null
        lastRoadControlSig = null
        scratchPaint.reset()
        scratchPath.rewind()
        scratchRect.setEmpty()
        scratchSrcRect.setEmpty()
        scratchDstRect.setEmpty()
        scratchMatrix.reset()
    }

    /**
     * Pass C `AUD-10`: Reference-identity (`===`) and size-keyed cache for
     * [TomTomRoadSnapper.cleanPlannedRouteGeometry] so steady-state redraws skip redundant O(N)
     * geometry cleaning when the source route point list instance has not changed.
     */
    class PlannedRouteGeometryCleanCache(private val maxEntries: Int = 16) {
        private val entries = IdentityHashMap<List<LatLngPoint>, Pair<Int, List<LatLngPoint>>>()

        fun getOrClean(
            rawPoints: List<LatLngPoint>,
            minSizeToClean: Int = 2,
            cleaner: (List<LatLngPoint>) -> List<LatLngPoint> = {
                TomTomRoadSnapper.cleanPlannedRouteGeometry(it)
            }
        ): List<LatLngPoint> {
            val size = rawPoints.size
            if (size < minSizeToClean) return rawPoints
            val cached = entries[rawPoints]
            if (cached != null && cached.first == size) {
                return cached.second
            }
            val cleaned = cleaner(rawPoints)
            if (entries.size >= maxEntries) {
                entries.clear()
            }
            entries[rawPoints] = size to cleaned
            return cleaned
        }

        fun clear() {
            entries.clear()
        }

        fun size(): Int = entries.size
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
        const val CHAIN_CONNECT_MAX_METERS: Double = 40.0
        const val LIVE_TAIL_MAX_AVATAR_GAP_METERS: Double = 150.0
        private const val CHAIN_SNAP_DEDUPE_METERS: Double = 3.0
        private const val CHAIN_GRID_CELL_DEG = 0.00045 // ~50m latitude bucket for <=40m bridging
        const val CHAIN_MAX_HEADING_DELTA_DEG: Float = 45.0f
        const val LIVE_TAIL_MAX_TURN_DELTA_DEG: Float = 135.0f
        const val CHAIN_MAX_TIME_GAP_MS: Long = 30_000L

        const val MAX_CHAIKIN_SCRATCH_VERTICES: Int = 2048
        const val CHAIKIN_SMOOTHING_PASSES: Int = 2

        const val MAX_LIVE_TAIL_VERTICES: Int = 32
        const val LIVE_TAIL_MIN_STEP_METERS: Double = 10.0
        const val LIVE_TAIL_TURN_MIN_DIST_METERS: Double = 4.0
        const val LIVE_TAIL_TURN_HEADING_DELTA_DEG: Float = 15.0f
        private const val LIVE_TAIL_TRIM_SNAP_METERS: Double = 30.0
        const val ROAD_CONTROL_MARKER_TAG: String = "ROAD_CONTROL_MARKER"
        const val AA_ROAD_CONTROL_TARGET_SIZE_DP: Float = 42f
        const val AA_ROAD_CONTROL_COMPACT_TARGET_SIZE_DP: Float = 38f
        const val AA_ROAD_CONTROL_INNER_GLYPH_RATIO: Float = 0.70f
        const val AA_ROAD_CONTROL_HALO_COLOR_ARGB: Int = 0xCC0F172A.toInt()
        const val AA_ROAD_CONTROL_OUTER_RING_COLOR_ARGB: Int = 0xFFFFFFFF.toInt()
        const val AA_ROAD_CONTROL_BASE_ALPHA: Float = 0.92f
        const val AA_ROAD_CONTROL_ICON_ROTATE_DEG: Float = ProximityRingStyle.ICON_ROTATE_DEG
        const val BREADCRUMB_TIGHT_CORNER_PRESERVE_DEG: Float = 65.0f
        const val LIVE_TAIL_MAX_ANCHOR_AGE_MS: Long = RouteBreadcrumbRepository.MAX_GAP_DURATION_MS
        const val AA_OVERVIEW_VEHICLE_TARGET_DP: Float = 36f
        const val AA_OVERVIEW_VEHICLE_MAX_DP: Float = 44f
        const val AA_OVERVIEW_VEHICLE_HARD_MAX_PX: Int = 96
        const val USER_MARK_MARKER_TAG: String = "USER_MARK_MARKER"
        private const val DIRECTION_TICK_STEP_DEG: Float = 15f
        private const val DETECTOR_GPS_LEARNED_SOURCE: String = "DETECTOR_GPS_LEARNED"

        /**
         * Morning Drive #2 (Part 2): Computes the mathematically centered pixel bounds
         * `[left, top, right, bottom]` for the inner Stop Sign / Traffic Light glyph inside the
         * `42 dp` dark contrast halo + white outer ring (~70% diameter fill, immune to density scaling).
         */
        fun computeAaRoadControlInnerBoundsPx(
            totalSizePx: Int,
            fillRatio: Float = AA_ROAD_CONTROL_INNER_GLYPH_RATIO
        ): IntArray {
            val safeTotal = totalSizePx.coerceAtLeast(1)
            val clampedRatio = if (fillRatio.isFinite()) {
                fillRatio.coerceIn(0.40f, 0.90f)
            } else {
                AA_ROAD_CONTROL_INNER_GLYPH_RATIO
            }
            val innerSize = (safeTotal * clampedRatio).roundToInt().coerceIn(1, safeTotal)
            val left = ((safeTotal - innerSize) * 0.5f).roundToInt().coerceIn(0, safeTotal - innerSize)
            val top = left
            return intArrayOf(left, top, left + innerSize, top + innerSize)
        }

        /**
         * Pass C `AUD-08` (Part 1): Resolves the effective directional bearing for an AA lockout
         * ring. When [AutoMuteZoneEntity.matchHeading] is `false` (360° omnidirectional zone),
         * returns `null` so the ring renders from every approach direction.
         */
        fun resolveEffectiveLockoutRingBearingDeg(zone: AutoMuteZoneEntity): Double? =
            if (zone.matchHeading) zone.bearingDeg?.takeIf { it.isFinite() } else null

        /**
         * Pass C `AUD-08` (Part 1): Evaluates whether an AA lockout zone ring is visible for the
         * current vehicle position and heading while honoring [AutoMuteZoneEntity.matchHeading].
         */
        fun isLockoutZoneRingVisible(
            zone: AutoMuteZoneEntity,
            carLat: Double,
            carLng: Double,
            vehicleHeadingDeg: Double?,
            minApproachEnvelopeMeters: Double = 350.0
        ): Boolean {
            if (!zone.enabled) return false
            val approachEnvelopeMeters = maxOf(
                zone.radiusMeters.coerceIn(60.0, 600.0),
                minApproachEnvelopeMeters
            )
            return LockoutEngine.isLockoutActiveForVehiclePositionAndHeading(
                carLat = carLat,
                carLng = carLng,
                vehicleHeadingDeg = vehicleHeadingDeg,
                zoneLat = zone.lat,
                zoneLng = zone.lng,
                radiusMeters = approachEnvelopeMeters,
                zoneBearingDeg = resolveEffectiveLockoutRingBearingDeg(zone),
                headingToleranceDeg = zone.headingToleranceDeg,
                omnidirectionalFallback = !zone.matchHeading
            )
        }

        /**
         * Pass C `AUD-08` (Part 1): Filters enabled lockout zones for AA map ring rendering,
         * keeping 360° omnidirectional zones (`matchHeading == false`) visible from every approach
         * heading while preserving directional heading filtering when `matchHeading == true`.
         */
        fun filterVisibleLockoutZoneRings(
            zones: List<AutoMuteZoneEntity>,
            carLat: Double?,
            carLng: Double?,
            vehicleHeadingDeg: Double?,
            showAmbientRings: Boolean = true,
            activeCueZoneId: String? = null,
            minApproachEnvelopeMeters: Double = 350.0
        ): List<AutoMuteZoneEntity> {
            if (!showAmbientRings) {
                return if (activeCueZoneId != null) {
                    zones.filter { it.id == activeCueZoneId }
                } else {
                    emptyList()
                }
            }
            if (carLat == null || carLng == null || !carLat.isFinite() || !carLng.isFinite()) {
                return zones.filter { it.enabled }
            }
            return zones.filter { zone ->
                isLockoutZoneRingVisible(
                    zone = zone,
                    carLat = carLat,
                    carLng = carLng,
                    vehicleHeadingDeg = vehicleHeadingDeg,
                    minApproachEnvelopeMeters = minApproachEnvelopeMeters
                )
            }
        }

        /**
         * Morning Drive #4 (Part 3): Splits a point sequence into separate contiguous sub-segments
         * whenever consecutive finite points exceed [maxGapMeters] (default `250.0 m`) so sparse
         * or jumped breadcrumbs never render as straight diagonal chords across blocks.
         */
        fun splitPolylineOnGaps(
            points: List<LatLngPoint>,
            maxGapMeters: Double = RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS
        ): List<List<LatLngPoint>> {
            if (points.size < 2) return emptyList()
            val safeMaxGap = if (maxGapMeters.isFinite() && maxGapMeters > 0.0) {
                maxGapMeters
            } else {
                RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS
            }
            val segments = ArrayList<List<LatLngPoint>>(2)
            var current = ArrayList<LatLngPoint>()
            for (i in 0 until points.size) {
                val pt = points[i]
                if (!pt.lat.isFinite() || !pt.lng.isFinite()) {
                    if (current.size >= 2) {
                        segments.add(current)
                    }
                    current = ArrayList()
                    continue
                }
                val prev = current.lastOrNull()
                if (prev != null) {
                    val dist = haversineMeters(prev.lat, prev.lng, pt.lat, pt.lng)
                    if (!dist.isFinite() || dist > safeMaxGap) {
                        if (current.size >= 2) {
                            segments.add(current)
                        }
                        current = ArrayList()
                    }
                }
                current.add(pt)
            }
            if (current.size >= 2) {
                segments.add(current)
            }
            return segments
        }

        /**
         * Morning Drive #4 (Part 3): Splits [points] on gaps exceeding [maxGapMeters] into
         * separate contiguous sub-segments and runs Chaikin smoothing strictly per contiguous
         * sub-segment (never smoothing across a gap and preserving tight corner vertices).
         */
        fun smoothBreadcrumbSubSegments(
            points: List<LatLngPoint>,
            maxGapMeters: Double = RouteBreadcrumbRepository.MAX_GAP_DISTANCE_METERS,
            passes: Int = CHAIKIN_SMOOTHING_PASSES
        ): List<List<LatLngPoint>> {
            val parts = splitPolylineOnGaps(points = points, maxGapMeters = maxGapMeters)
            if (parts.isEmpty()) return emptyList()
            val result = ArrayList<List<LatLngPoint>>(parts.size)
            for (pIdx in 0 until parts.size) {
                val part = parts[pIdx]
                if (part.size < 3 || passes <= 0) {
                    result.add(part)
                    continue
                }
                val count = part.size.coerceAtMost(MAX_CHAIKIN_SCRATCH_VERTICES)
                var inLats = DoubleArray(count) { part[it].lat }
                var inLngs = DoubleArray(count) { part[it].lng }
                var curCount = count
                val safePasses = passes.coerceIn(1, 3)
                for (pass in 0 until safePasses) {
                    val capacity = (curCount * 2 + 2).coerceAtMost(MAX_CHAIKIN_SCRATCH_VERTICES)
                    val outLats = DoubleArray(capacity)
                    val outLngs = DoubleArray(capacity)
                    curCount = runChaikinPassInto(
                        inLats = inLats,
                        inLngs = inLngs,
                        inCount = curCount,
                        outLats = outLats,
                        outLngs = outLngs,
                        maxBridgeMeters = maxGapMeters
                    )
                    inLats = outLats
                    inLngs = outLngs
                    if (curCount < 3) break
                }
                val smoothed = ArrayList<LatLngPoint>(curCount)
                for (i in 0 until curCount) {
                    smoothed.add(LatLngPoint(inLats[i], inLngs[i]))
                }
                if (smoothed.size >= 2) {
                    result.add(smoothed)
                }
            }
            return result
        }

        /**
         * Morning Drive #4 (Part 3): Validates that a live-tail anchor bridge lies within both
         * the `150.0 m` spatial cap ([maxGapMeters]) and the `120_000L ms` temporal cap
         * ([maxGapDurationMs]).
         */
        fun isLiveTailAnchorBridgeValid(
            anchorLat: Double,
            anchorLng: Double,
            avatarLat: Double,
            avatarLng: Double,
            elapsedMs: Long? = null,
            maxGapMeters: Double = LIVE_TAIL_MAX_AVATAR_GAP_METERS,
            maxGapDurationMs: Long = RouteBreadcrumbRepository.MAX_GAP_DURATION_MS
        ): Boolean {
            if (!anchorLat.isFinite() || !anchorLng.isFinite() || !avatarLat.isFinite() || !avatarLng.isFinite()) {
                return false
            }
            if (elapsedMs != null && (elapsedMs < 0L || elapsedMs >= maxGapDurationMs)) {
                return false
            }
            val dist = haversineMeters(anchorLat, anchorLng, avatarLat, avatarLng)
            return dist.isFinite() && dist <= maxGapMeters
        }

        /**
         * Pure-JVM live-tail segment anchor compatibility predicate (Slice 117.11.21.8f):
         * Guards against diagonal `#22D3EE` chords across blocks by enforcing wall-clock freshness
         * against [nowMs], the `150.0 m` avatar distance ceiling, `<= 40.0 m` continuity with the
         * live history trail when [hasLiveHistory] is active, and `<= 45.0°` direct-chord heading
         * alignment whenever bridging `> 40.0 m` without a close history bridge.
         */
        fun isLiveTailSegmentAnchorCompatible(
            anchorLat: Double,
            anchorLng: Double,
            segBearingDeg: Float,
            segLastRecordedAtMs: Long,
            avatarLat: Double,
            avatarLng: Double,
            currentTravelHeadingDeg: Float = Float.NaN,
            oldestHistoryLat: Double = Double.NaN,
            oldestHistoryLng: Double = Double.NaN,
            hasLiveHistory: Boolean = false,
            nowMs: Long = 0L,
            maxAnchorAgeMs: Long = LIVE_TAIL_MAX_ANCHOR_AGE_MS,
            maxDirectBridgeMeters: Double = CHAIN_CONNECT_MAX_METERS,
            maxAvatarGapMeters: Double = LIVE_TAIL_MAX_AVATAR_GAP_METERS,
            maxHeadingDeltaDeg: Float = CHAIN_MAX_HEADING_DELTA_DEG
        ): Boolean {
            if (!anchorLat.isFinite() || !anchorLng.isFinite() || !avatarLat.isFinite() || !avatarLng.isFinite()) {
                return false
            }
            if (nowMs > 0L && segLastRecordedAtMs > 0L &&
                (nowMs - segLastRecordedAtMs >= maxAnchorAgeMs || segLastRecordedAtMs - nowMs > 30_000L)
            ) {
                return false
            }
            val distToAvatar = haversineMeters(anchorLat, anchorLng, avatarLat, avatarLng)
            if (!distToAvatar.isFinite() || distToAvatar > maxAvatarGapMeters) {
                return false
            }
            val hasValidHistoryStart = hasLiveHistory && oldestHistoryLat.isFinite() && oldestHistoryLng.isFinite()
            val hasCloseHistoryBridge = if (hasValidHistoryStart) {
                val distToHistoryStart = haversineMeters(anchorLat, anchorLng, oldestHistoryLat, oldestHistoryLng)
                if ((!distToHistoryStart.isFinite() || distToHistoryStart > maxDirectBridgeMeters) &&
                    distToAvatar > maxDirectBridgeMeters
                ) {
                    return false
                }
                distToHistoryStart.isFinite() && distToHistoryStart <= maxDirectBridgeMeters
            } else {
                false
            }
            if (distToAvatar > maxDirectBridgeMeters && !hasCloseHistoryBridge) {
                if (segBearingDeg.isNaN() || !segBearingDeg.isFinite()) return false
                val bridgeBearingDeg = bearingDegrees(anchorLat, anchorLng, avatarLat, avatarLng).toFloat()
                if (!bridgeBearingDeg.isFinite() ||
                    kotlin.math.abs(shortestHeadingDeltaDeg(segBearingDeg, bridgeBearingDeg)) > maxHeadingDeltaDeg
                ) {
                    return false
                }
                if (!currentTravelHeadingDeg.isNaN()) {
                    if (!currentTravelHeadingDeg.isFinite() ||
                        kotlin.math.abs(shortestHeadingDeltaDeg(currentTravelHeadingDeg, bridgeBearingDeg)) > maxHeadingDeltaDeg
                    ) {
                        return false
                    }
                }
            }
            return true
        }

        /**
         * Enlarged Android Auto road-control marker footprint (`42.dp` default within `40..44.dp`,
         * or `38.dp` within `36..40.dp` on compact/low-DPI SYNC 3 viewports) so Stop Signs and
         * Traffic Lights remain instantly glanceable over Street and Satellite tiles.
         */
        fun resolveAaRoadControlSizeDp(
            hazardIconScale: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE,
            isCompact: Boolean = false
        ): Float {
            val clampedScale = VehicleProfile.normalizeHazardIconScale(hazardIconScale).coerceIn(1.0f, 2.5f)
            val baseDp = if (isCompact) AA_ROAD_CONTROL_COMPACT_TARGET_SIZE_DP else AA_ROAD_CONTROL_TARGET_SIZE_DP
            val minDp = if (isCompact) 36f else 40f
            val maxDp = if (isCompact) 40f else 44f
            return (baseDp + (clampedScale - VehicleProfile.DEFAULT_HAZARD_ICON_SCALE) * 2.0f)
                .coerceIn(minDp, maxDp)
        }

        /**
         * Surface-density-scaled pixel size for enlarged Android Auto road-control markers
         * (`resolveAaRoadControlSizeDp(...) * surfaceDensity`, never raw unscaled pixels).
         */
        fun resolveAaRoadControlSizePx(
            hazardIconScale: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE,
            density: Float = 1.5f,
            isCompact: Boolean = false
        ): Int {
            val safeDensity = if (density.isFinite()) density.coerceAtLeast(1f) else 1.5f
            val sizeDp = resolveAaRoadControlSizeDp(
                hazardIconScale = hazardIconScale,
                isCompact = isCompact
            )
            return (sizeDp * safeDensity).roundToInt().coerceIn(36, 220)
        }

        /**
         * Pure-JVM fade/cull quantizer (`AUD-10`) mapping a road control's visibility & `fadeAlpha`
         * into a discrete `0..100` bucket (`0` when culled or invisible) for 1 Hz diff signatures.
         */
        fun quantizeRoadControlFadeBucket(
            fadeAlpha: Float,
            isCulled: Boolean
        ): Int {
            if (isCulled || !fadeAlpha.isFinite() || fadeAlpha <= 0.01f) return 0
            return (fadeAlpha.coerceIn(0f, 1f) * 100f).roundToInt().coerceIn(1, 100)
        }

        /** Intersection clustering radius within which an active rendered RLC/COMBINED camera replaces a Traffic Light marker. */
        const val RLC_TRAFFIC_LIGHT_REPLACEMENT_RADIUS_METERS: Double = 50.0

        /**
         * Pure-JVM intersection icon priority filter (Phase 11.20.4f-1):
         * Suppresses ONLY [RoadControlType.TRAFFIC_LIGHT] markers (never [RoadControlType.STOP_SIGN])
         * when [redLightCamEnabled] is `true` AND at least one active rendered [TrafficCamera] of type
         * [TrafficCameraType.RED_LIGHT_CAMERA] or [TrafficCameraType.COMBINED] lies within [radiusMeters].
         */
        fun shouldSuppressTrafficLightForColocatedRlc(
            control: UpcomingRoadControl,
            renderedCameras: List<TrafficCamera>,
            redLightCamEnabled: Boolean,
            radiusMeters: Double = RLC_TRAFFIC_LIGHT_REPLACEMENT_RADIUS_METERS
        ): Boolean {
            if (!redLightCamEnabled) return false
            if (control.controlType != RoadControlType.TRAFFIC_LIGHT) return false
            if (renderedCameras.isEmpty()) return false
            if (!control.latitude.isFinite() || !control.longitude.isFinite()) return false
            val safeRadius = if (radiusMeters.isFinite()) {
                radiusMeters.coerceAtLeast(0.0)
            } else {
                RLC_TRAFFIC_LIGHT_REPLACEMENT_RADIUS_METERS
            }
            for (i in 0 until renderedCameras.size) {
                val cam = renderedCameras[i]
                if (cam.id.isBlank()) continue
                if (cam.type != TrafficCameraType.RED_LIGHT_CAMERA &&
                    cam.type != TrafficCameraType.COMBINED
                ) {
                    continue
                }
                if (!cam.lat.isFinite() || !cam.lng.isFinite()) continue
                val distMeters = haversineMeters(control.latitude, control.longitude, cam.lat, cam.lng)
                if (distMeters.isFinite() && distMeters <= safeRadius) {
                    return true
                }
            }
            return false
        }

        /**
         * Pure-JVM batch filter removing co-located [RoadControlType.TRAFFIC_LIGHT] markers when an
         * active rendered RLC/COMBINED camera already owns that intersection (leaving all
         * [RoadControlType.STOP_SIGN] markers and any intersection with RLC icons toggled off untouched).
         */
        fun filterRoadControlsSuppressedByRenderedRlc(
            controls: List<UpcomingRoadControl>,
            renderedCameras: List<TrafficCamera>,
            redLightCamEnabled: Boolean,
            radiusMeters: Double = RLC_TRAFFIC_LIGHT_REPLACEMENT_RADIUS_METERS
        ): List<UpcomingRoadControl> {
            if (!redLightCamEnabled || controls.isEmpty() || renderedCameras.isEmpty()) return controls
            var anySuppressed = false
            val out = ArrayList<UpcomingRoadControl>(controls.size)
            for (i in 0 until controls.size) {
                val rc = controls[i]
                if (shouldSuppressTrafficLightForColocatedRlc(
                        control = rc,
                        renderedCameras = renderedCameras,
                        redLightCamEnabled = redLightCamEnabled,
                        radiusMeters = radiusMeters
                    )
                ) {
                    anySuppressed = true
                } else {
                    out.add(rc)
                }
            }
            return if (anySuppressed) out else controls
        }

        /**
         * Pure-JVM marker-layer diff signature (`AUD-10` + Phase 11.20.4f-1 RLC priority) including
         * each rendered road control's quantized fade/cull visibility state and active RLC suppression
         * state so toggling RLC icons ON/OFF triggers an immediate clean redraw.
         */
        fun computeRoadControlLayerSignature(
            showRoadControls: Boolean,
            normalizedHazardScale: Float,
            targetSizePx: Int,
            controls: List<UpcomingRoadControl>,
            carPoint: LatLngPoint? = null,
            carHeadingDeg: Double? = null,
            activeRoutePoints: List<LatLngPoint> = emptyList(),
            renderedCameras: List<TrafficCamera> = emptyList(),
            redLightCamEnabled: Boolean = false
        ): Int {
            var sig = if (showRoadControls) 1 else 0
            if (showRoadControls) {
                val visibleControls = filterRoadControlsSuppressedByRenderedRlc(
                    controls = controls,
                    renderedCameras = renderedCameras,
                    redLightCamEnabled = redLightCamEnabled
                )
                sig = 31 * sig + (normalizedHazardScale * 100f).roundToInt()
                sig = 31 * sig + targetSizePx
                sig = 31 * sig + if (redLightCamEnabled) 1 else 0
                sig = 31 * sig + visibleControls.size
                val limit = minOf(visibleControls.size, 32)
                for (i in 0 until limit) {
                    val rc = visibleControls[i]
                    val isCulled = WzSabreMarkerDrawables.isEventCulledAfterPassing(
                        eventLat = rc.latitude,
                        eventLng = rc.longitude,
                        carPoint = carPoint,
                        carHeadingDeg = carHeadingDeg,
                        routePoints = activeRoutePoints
                    )
                    val fadeAlpha = if (isCulled) {
                        0f
                    } else {
                        WzSabreMarkerDrawables.computePassedEventOpacity(
                            eventLat = rc.latitude,
                            eventLng = rc.longitude,
                            carPoint = carPoint,
                            carHeadingDeg = carHeadingDeg,
                            routePoints = activeRoutePoints,
                            baseAlpha = AA_ROAD_CONTROL_BASE_ALPHA
                        )
                    }
                    val fadeBucket = quantizeRoadControlFadeBucket(
                        fadeAlpha = fadeAlpha,
                        isCulled = isCulled
                    )
                    sig = 31 * sig + rc.id.hashCode()
                    sig = 31 * sig + rc.controlType.ordinal
                    sig = 31 * sig + rc.source.ordinal
                    sig = 31 * sig + (rc.latitude * 10_000).roundToInt()
                    sig = 31 * sig + (rc.longitude * 10_000).roundToInt()
                    sig = 31 * sig + fadeBucket
                }
            }
            return sig
        }

        /**
         * Pure-JVM strict dp target and hard max-pixel cap for vehicle avatars rendered on Android
         * Auto Route Overview so custom theme vehicles never blow up 3–4x and bury nearby hazard pins.
         */
        fun resolveAaOverviewVehicleMaxSizePx(
            surfaceDensity: Float,
            targetDp: Float = AA_OVERVIEW_VEHICLE_TARGET_DP,
            maxDp: Float = AA_OVERVIEW_VEHICLE_MAX_DP,
            hardMaxPx: Int = AA_OVERVIEW_VEHICLE_HARD_MAX_PX
        ): Int {
            val safeDensity = if (surfaceDensity.isFinite()) surfaceDensity.coerceAtLeast(1f) else 1.5f
            val safeHardMaxPx = hardMaxPx.coerceAtLeast(28)
            val safeMaxDp = (if (maxDp.isFinite()) maxDp else AA_OVERVIEW_VEHICLE_MAX_DP).coerceAtLeast(24f)
            val safeTargetDp = (if (targetDp.isFinite()) targetDp else AA_OVERVIEW_VEHICLE_TARGET_DP)
                .coerceIn(24f, safeMaxDp)
            val desiredPx = (safeTargetDp * safeDensity).roundToInt()
            val maxByDpPx = (safeMaxDp * safeDensity).roundToInt()
            return minOf(desiredPx, maxByDpPx, safeHardMaxPx).coerceAtLeast(28)
        }

        /**
         * Canonical vehicle avatar target canvas pixel size shared across Android Auto and Phone Map,
         * applying [mapIconScale] (`1.0x`–`2.5x`) exactly once to the standard Garage vehicle avatar
         * base dp footprint and enforcing [resolveAaOverviewVehicleMaxSizePx] in Route Overview.
         */
        fun resolveVehicleAvatarTargetSizePx(
            baseSizeDp: Float,
            density: Float,
            mapIconScale: Float,
            minDp: Float = 28f,
            maxDp: Float = 180f,
            isRouteOverview: Boolean = false
        ): Int {
            val normalizedPx = com.example.theme.ThemeVehicleOverlayCompositor.resolveNormalizedAvatarTargetSizePx(
                baseSizeDp = baseSizeDp,
                density = density,
                mapIconScale = mapIconScale,
                minDp = minDp,
                maxDp = maxDp
            )
            return if (isRouteOverview) {
                normalizedPx.coerceAtMost(resolveAaOverviewVehicleMaxSizePx(surfaceDensity = density))
            } else {
                normalizedPx
            }
        }

        /**
         * Executes one zero-allocation pass of Chaikin corner-cutting (`0.75/0.25` & `0.25/0.75`)
         * from [inLats]/[inLngs] (`0 until inCount`) into [outLats]/[outLngs] while pinning the
         * first and last endpoints and preserving separation on segments longer than [CHAIN_CONNECT_MAX_METERS].
         */
        internal fun runChaikinPassInto(
            inLats: DoubleArray,
            inLngs: DoubleArray,
            inCount: Int,
            outLats: DoubleArray,
            outLngs: DoubleArray,
            maxBridgeMeters: Double = CHAIN_CONNECT_MAX_METERS
        ): Int {
            val maxOut = minOf(outLats.size, outLngs.size)
            if (inCount <= 0 || maxOut <= 0) return 0
            if (inCount < 3 || maxOut < 4) {
                val copyCount = minOf(inCount, maxOut)
                System.arraycopy(inLats, 0, outLats, 0, copyCount)
                System.arraycopy(inLngs, 0, outLngs, 0, copyCount)
                return copyCount
            }
            var writeIdx = 0
            outLats[writeIdx] = inLats[0]
            outLngs[writeIdx] = inLngs[0]
            writeIdx++

            for (i in 0 until inCount - 1) {
                val p0Lat = inLats[i]
                val p0Lng = inLngs[i]
                val p1Lat = inLats[i + 1]
                val p1Lng = inLngs[i + 1]
                val segDist = haversineMeters(p0Lat, p0Lng, p1Lat, p1Lng)
                if (!segDist.isFinite() || segDist < 1.5 || segDist > maxBridgeMeters) {
                    if (i < inCount - 2 && writeIdx < maxOut - 1) {
                        outLats[writeIdx] = p1Lat
                        outLngs[writeIdx] = p1Lng
                        writeIdx++
                    }
                    continue
                }
                // Preserve tight corner vertices (>= 65° turn) so city-grid right angles stay crisp
                // while gently curving gradual highway/arterial bends.
                val preserveCornerAtP0 = if (i > 0) {
                    val prevDist = haversineMeters(inLats[i - 1], inLngs[i - 1], p0Lat, p0Lng)
                    if (prevDist.isFinite() && prevDist >= 1.5) {
                        val inBearing = bearingDegrees(inLats[i - 1], inLngs[i - 1], p0Lat, p0Lng).toFloat()
                        val outBearing = bearingDegrees(p0Lat, p0Lng, p1Lat, p1Lng).toFloat()
                        kotlin.math.abs(shortestHeadingDeltaDeg(inBearing, outBearing)) >= BREADCRUMB_TIGHT_CORNER_PRESERVE_DEG
                    } else {
                        false
                    }
                } else {
                    false
                }
                if (preserveCornerAtP0) {
                    if (writeIdx + 2 >= maxOut) break
                    outLats[writeIdx] = p0Lat
                    outLngs[writeIdx] = p0Lng
                    writeIdx++
                    if (i < inCount - 2) {
                        val rLat = 0.25 * p0Lat + 0.75 * p1Lat
                        val rLng = 0.25 * p0Lng + 0.75 * p1Lng
                        outLats[writeIdx] = rLat
                        outLngs[writeIdx] = rLng
                        writeIdx++
                    }
                    continue
                }
                if (writeIdx + 2 >= maxOut) break
                val qLat = 0.75 * p0Lat + 0.25 * p1Lat
                val qLng = 0.75 * p0Lng + 0.25 * p1Lng
                val rLat = 0.25 * p0Lat + 0.75 * p1Lat
                val rLng = 0.25 * p0Lng + 0.75 * p1Lng
                if (i > 0) {
                    outLats[writeIdx] = qLat
                    outLngs[writeIdx] = qLng
                    writeIdx++
                }
                if (i < inCount - 2) {
                    outLats[writeIdx] = rLat
                    outLngs[writeIdx] = rLng
                    writeIdx++
                }
            }

            if (writeIdx < maxOut) {
                outLats[writeIdx] = inLats[inCount - 1]
                outLngs[writeIdx] = inLngs[inCount - 1]
                writeIdx++
            } else {
                outLats[maxOut - 1] = inLats[inCount - 1]
                outLngs[maxOut - 1] = inLngs[inCount - 1]
                writeIdx = maxOut
            }
            return writeIdx
        }

        /** High-contrast dark outer casing (#020617) behind breadcrumb trails for crisp tile separation. */
        val BREADCRUMB_STANDARD_CASING_COLOR_ARGB: Int = 0xD8020617.toInt()   // #020617 @ ~85%
        val BREADCRUMB_SATELLITE_CASING_COLOR_ARGB: Int = 0xEB020617.toInt()  // #020617 @ ~92%
        const val BREADCRUMB_STANDARD_CASING_EXTRA_DP: Float = 1.8f
        const val BREADCRUMB_SATELLITE_CASING_EXTRA_DP: Float = 2.2f
        const val BREADCRUMB_SATELLITE_WIDTH_BOOST_DP: Float = 0.0f

        /** Hollow 1dp, ~25% alpha (64/255) dashed neutral slate geofence / proximity ring styling (zero fill). */
        const val GEOFENCE_RING_STROKE_WIDTH_DP: Float = ProximityRingStyle.RING_STROKE_WIDTH_DP // 1f
        val GEOFENCE_RING_STROKE_ARGB: Int = ProximityRingStyle.RING_STROKE_ARGB // Color.argb(64, 148, 163, 184)
        val GEOFENCE_RING_FILL_ARGB: Int = ProximityRingStyle.RING_FILL_ARGB // Color.TRANSPARENT

        /** Full-opacity dark outer casing (#0F172A) and high-contrast cyan (#00E5FF) for the active route corridor. */
        val ACTIVE_ROUTE_CASING_COLOR_ARGB: Int = 0xFF0F172A.toInt()
        val ACTIVE_ROUTE_PRIMARY_CYAN_ARGB: Int = 0xFF00E5FF.toInt()
        const val ACTIVE_ROUTE_CASING_WIDTH_PX: Float = 15.5f
        const val ACTIVE_ROUTE_INNER_WIDTH_PX: Float = 11f

        /** Low-alpha muted slate casing & fill for the already-driven portion of the active route behind the vehicle. */
        val PASSED_ROUTE_CASING_COLOR_ARGB: Int = 0x6C0F172A
        val PASSED_ROUTE_INNER_COLOR_ARGB: Int = 0x7064748B
        const val PASSED_ROUTE_CASING_WIDTH_PX: Float = 12.5f
        const val PASSED_ROUTE_INNER_WIDTH_PX: Float = 8.5f
        private const val ROUTE_SNAP_MAX_OFF_TRACK_METERS: Double = 140.0

        data class RouteProgressSplit(
            val passedPoints: List<LatLngPoint>,
            val forwardPoints: List<LatLngPoint>,
            val splitPoint: LatLngPoint,
            val segmentIndex: Int,
            val segmentFraction: Double
        )

        /**
         * Splits [routePoints] at the vehicle's live projection ([carPoint], weighted by [carHeadingDeg]
         * so cloverleafs and overpasses snap to the active leg rather than an intersecting ramp).
         * Returns null when the vehicle is > 140 m off-route or at the very start of the route.
         */
        fun splitRouteAtVehicleProgress(
            routePoints: List<LatLngPoint>,
            carPoint: LatLngPoint,
            carHeadingDeg: Double? = null
        ): RouteProgressSplit? {
            if (routePoints.size < 2 || !carPoint.lat.isFinite() || !carPoint.lng.isFinite()) return null
            val validHeading = carHeadingDeg?.takeIf { it.isFinite() }
            val cosLat = cos(Math.toRadians(carPoint.lat)).coerceAtLeast(0.1)
            val mPerDegLat = 111_132.0
            val mPerDegLng = 111_320.0 * cosLat

            var bestSegIdx = -1
            var bestT = 0.0
            var bestScoreMeters = Double.MAX_VALUE
            var bestPhysicalDistMeters = Double.MAX_VALUE
            var bestProjLat = routePoints[0].lat
            var bestProjLng = routePoints[0].lng

            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                val ax = (a.lng - carPoint.lng) * mPerDegLng
                val ay = (a.lat - carPoint.lat) * mPerDegLat
                val bx = (b.lng - carPoint.lng) * mPerDegLng
                val by = (b.lat - carPoint.lat) * mPerDegLat
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq <= 1e-6) {
                    0.0
                } else {
                    ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
                }
                val px = ax + dx * t
                val py = ay + dy * t
                val distMeters = sqrt(px * px + py * py)
                val headingPenaltyMeters = if (validHeading != null && lenSq > 1.0) {
                    val segBearing = bearingDegrees(a.lat, a.lng, b.lat, b.lng)
                    val delta = kotlin.math.abs(shortestHeadingDeltaDeg(validHeading.toFloat(), segBearing.toFloat()))
                    when {
                        delta > 110f -> 95.0
                        delta > 70f -> 42.0
                        else -> delta * 0.22
                    }
                } else {
                    0.0
                }
                val score = distMeters + headingPenaltyMeters
                if (score < bestScoreMeters) {
                    bestScoreMeters = score
                    bestPhysicalDistMeters = distMeters
                    bestSegIdx = i
                    bestT = t
                    bestProjLat = a.lat + (b.lat - a.lat) * t
                    bestProjLng = a.lng + (b.lng - a.lng) * t
                }
            }

            if (bestSegIdx < 0 || bestPhysicalDistMeters > ROUTE_SNAP_MAX_OFF_TRACK_METERS) {
                return null
            }
            val splitPt = LatLngPoint(bestProjLat, bestProjLng)
            if (bestSegIdx == 0 && haversineMeters(routePoints[0].lat, routePoints[0].lng, splitPt.lat, splitPt.lng) <= 1.0) {
                return null
            }

            val passed = ArrayList<LatLngPoint>(bestSegIdx + 2)
            for (i in 0..bestSegIdx) {
                passed.add(routePoints[i])
            }
            val lastPassed = passed.last()
            if (haversineMeters(lastPassed.lat, lastPassed.lng, splitPt.lat, splitPt.lng) > 1.0) {
                passed.add(splitPt)
            }

            val forward = ArrayList<LatLngPoint>((routePoints.size - bestSegIdx) + 1)
            forward.add(splitPt)
            for (i in (bestSegIdx + 1) until routePoints.size) {
                val nextPt = routePoints[i]
                val prevPt = forward.last()
                if (haversineMeters(prevPt.lat, prevPt.lng, nextPt.lat, nextPt.lng) > 1.0 || i == routePoints.lastIndex) {
                    forward.add(nextPt)
                }
            }

            return RouteProgressSplit(
                passedPoints = passed,
                forwardPoints = forward,
                splitPoint = splitPt,
                segmentIndex = bestSegIdx,
                segmentFraction = bestT
            )
        }

        private const val MERGED_TAIL_MIN_POINT_SPACING_METERS: Double = 1.5
        private const val MERGED_TAIL_OVERLAP_MATCH_METERS: Double = 18.0
        private const val MERGED_TAIL_SEAM_BRIDGE_MAX_METERS: Double = 140.0

        /**
         * Merges an accumulated pre-reroute traversed route tail ([preservedTail]) with the active
         * route's passed prefix ([currentPassedPoints]) in chronological order without duplicating
         * seam junctions or shared-origin stems.
         */
        fun mergeTraversedRouteTail(
            preservedTail: List<LatLngPoint>,
            currentPassedPoints: List<LatLngPoint>,
            carPoint: LatLngPoint? = null
        ): List<LatLngPoint> {
            if (preservedTail.size < 2) return currentPassedPoints
            val merged = ArrayList<LatLngPoint>(preservedTail.size + currentPassedPoints.size + 1)
            for (i in 0 until preservedTail.size) {
                val pt = preservedTail[i]
                if (!pt.lat.isFinite() || !pt.lng.isFinite()) continue
                val prev = merged.lastOrNull()
                if (prev == null ||
                    haversineMeters(prev.lat, prev.lng, pt.lat, pt.lng) > MERGED_TAIL_MIN_POINT_SPACING_METERS
                ) {
                    merged.add(pt)
                }
            }
            if (merged.size < 2) return currentPassedPoints

            if (currentPassedPoints.size >= 2) {
                var startIdx = 0
                val tailStart = merged.first()
                val tailEnd = merged.last()
                val sharesOriginStem = haversineMeters(
                    currentPassedPoints.first().lat,
                    currentPassedPoints.first().lng,
                    tailStart.lat,
                    tailStart.lng
                ) <= MERGED_TAIL_OVERLAP_MATCH_METERS
                var bestMatchIdx = -1
                var bestMatchDist = Double.MAX_VALUE
                for (i in 0 until currentPassedPoints.size) {
                    val p = currentPassedPoints[i]
                    val d = haversineMeters(p.lat, p.lng, tailEnd.lat, tailEnd.lng)
                    if (d < bestMatchDist) {
                        bestMatchDist = d
                        bestMatchIdx = i
                    }
                }
                if (bestMatchIdx >= 0 && bestMatchDist <= MERGED_TAIL_OVERLAP_MATCH_METERS) {
                    if (sharesOriginStem) {
                        startIdx = bestMatchIdx + 1
                    } else if (bestMatchIdx > 0) {
                        // Pass C AUD-01 seam guard: if a mid-route reroute starts slightly behind
                        // tailEnd along the preserved tail stem, advance past tailEnd so the
                        // passed polyline never backtracks/overlaps the preserved tail.
                        val firstPassed = currentPassedPoints.first()
                        val startsOnPreservedTail = merged.any { tailPt ->
                            haversineMeters(firstPassed.lat, firstPassed.lng, tailPt.lat, tailPt.lng) <= MERGED_TAIL_OVERLAP_MATCH_METERS
                        }
                        if (startsOnPreservedTail) {
                            startIdx = bestMatchIdx + 1
                        }
                    }
                }
                for (i in startIdx until currentPassedPoints.size) {
                    val pt = currentPassedPoints[i]
                    if (!pt.lat.isFinite() || !pt.lng.isFinite()) continue
                    val prev = merged.last()
                    if (haversineMeters(prev.lat, prev.lng, pt.lat, pt.lng) > MERGED_TAIL_MIN_POINT_SPACING_METERS) {
                        merged.add(pt)
                    }
                }
            } else if (carPoint != null && carPoint.lat.isFinite() && carPoint.lng.isFinite()) {
                val tailEnd = merged.last()
                val gapMeters = haversineMeters(tailEnd.lat, tailEnd.lng, carPoint.lat, carPoint.lng)
                if (gapMeters > MERGED_TAIL_MIN_POINT_SPACING_METERS &&
                    gapMeters <= MERGED_TAIL_SEAM_BRIDGE_MAX_METERS
                ) {
                    merged.add(carPoint)
                }
            }
            return merged
        }

        /**
         * Pure-JVM forward threat-segment clipper (Phase 11.20.4f-1):
         * Projects each segment vertex onto the continuous segments of [fullRoutePoints] (`index + t`),
         * strictly drops every vertex and sub-segment behind `(passedSegmentIndex, passedSegmentT)`,
         * and anchors any straddling segment cleanly at [splitPoint] with zero colored backward stubs.
         */
        fun trimThreatSegmentToForwardRoute(
            segmentPoints: List<LatLngPoint>,
            fullRoutePoints: List<LatLngPoint>,
            passedSegmentIndex: Int,
            passedSegmentT: Double,
            splitPoint: LatLngPoint
        ): List<LatLngPoint> {
            if (segmentPoints.size < 2 || fullRoutePoints.size < 2) return emptyList()
            val maxSegIdx = (fullRoutePoints.size - 2).coerceAtLeast(0)
            val safeSegIdx = passedSegmentIndex.coerceIn(0, maxSegIdx)
            val safeT = if (passedSegmentT.isFinite()) passedSegmentT.coerceIn(0.0, 1.0) else 0.0
            val passedProgress = safeSegIdx.toDouble() + safeT
            val progressEps = 1e-6

            val progresses = DoubleArray(segmentPoints.size)
            var hasStrictlyAheadVertex = false
            var startsBehindOrAtSplit = false
            for (i in 0 until segmentPoints.size) {
                val progress = computePointRouteProgress(segmentPoints[i], fullRoutePoints)
                progresses[i] = progress
                if (i == 0 && progress <= passedProgress + progressEps) {
                    startsBehindOrAtSplit = true
                }
                if (progress > passedProgress + progressEps) {
                    hasStrictlyAheadVertex = true
                }
            }
            if (!hasStrictlyAheadVertex) return emptyList()

            val out = ArrayList<LatLngPoint>(segmentPoints.size + 1)
            if (startsBehindOrAtSplit) {
                out.add(splitPoint)
            }
            for (i in 0 until segmentPoints.size) {
                if (progresses[i] <= passedProgress + progressEps) continue
                val pt = segmentPoints[i]
                if (out.isEmpty()) {
                    out.add(pt)
                } else {
                    val distFromLast = haversineMeters(out.last().lat, out.last().lng, pt.lat, pt.lng)
                    if (distFromLast > 1.0 || (i == segmentPoints.lastIndex && distFromLast > 0.05)) {
                        out.add(pt)
                    }
                }
            }
            return if (out.size >= 2) out else emptyList()
        }

        /**
         * Pure-JVM verification helper confirming whether any vertex in [trimmedSegmentPoints]
         * projects behind `(passedSegmentIndex, passedSegmentT)` along [fullRoutePoints].
         */
        fun hasColoredVerticesBehindSplitPoint(
            trimmedSegmentPoints: List<LatLngPoint>,
            fullRoutePoints: List<LatLngPoint>,
            passedSegmentIndex: Int,
            passedSegmentT: Double,
            toleranceProgress: Double = 1e-4
        ): Boolean {
            if (trimmedSegmentPoints.isEmpty() || fullRoutePoints.size < 2) return false
            val safeSegIdx = passedSegmentIndex.coerceIn(0, (fullRoutePoints.size - 2).coerceAtLeast(0))
            val safeT = if (passedSegmentT.isFinite()) passedSegmentT.coerceIn(0.0, 1.0) else 0.0
            val passedProgress = safeSegIdx.toDouble() + safeT
            val safeTol = if (toleranceProgress.isFinite()) toleranceProgress.coerceAtLeast(0.0) else 1e-4
            for (i in 0 until trimmedSegmentPoints.size) {
                val vertexProgress = computePointRouteProgress(trimmedSegmentPoints[i], fullRoutePoints)
                if (vertexProgress < passedProgress - safeTol) {
                    return true
                }
            }
            return false
        }

        /**
         * Projects [point] orthogonally onto each segment of [routePoints] in flat-earth meters,
         * returning continuous fractional route progress (`segmentIndex + t`).
         */
        fun computePointRouteProgress(
            point: LatLngPoint,
            routePoints: List<LatLngPoint>
        ): Double {
            if (routePoints.size < 2 || !point.lat.isFinite() || !point.lng.isFinite()) return 0.0
            val cosLat = cos(Math.toRadians(point.lat)).coerceAtLeast(0.1)
            val mPerDegLat = 111_132.0
            val mPerDegLng = 111_320.0 * cosLat

            var bestSegIdx = 0
            var bestT = 0.0
            var bestDistMeters = Double.MAX_VALUE

            for (i in 0 until routePoints.size - 1) {
                val a = routePoints[i]
                val b = routePoints[i + 1]
                val ax = (a.lng - point.lng) * mPerDegLng
                val ay = (a.lat - point.lat) * mPerDegLat
                val bx = (b.lng - point.lng) * mPerDegLng
                val by = (b.lat - point.lat) * mPerDegLat
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq <= 1e-6) {
                    0.0
                } else {
                    ((-ax * dx - ay * dy) / lenSq).coerceIn(0.0, 1.0)
                }
                val px = ax + dx * t
                val py = ay + dy * t
                val distMeters = sqrt(px * px + py * py)
                if (distMeters < bestDistMeters) {
                    bestDistMeters = distMeters
                    bestSegIdx = i
                    bestT = t
                }
            }
            return bestSegIdx.toDouble() + bestT
        }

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
        val DEAD_RECKONING_PREVIEW_COLOR_ARGB: Int = 0xAF7DD3FC.toInt()
        const val DEAD_RECKONING_PREVIEW_WIDTH_DP: Float = 2.6f

        /** Heatmap opacity tiers: vivid in Free Drive, balanced in active nav, and softened (~19% = 48/255) in route overview. */
        const val HEATMAP_FREE_DRIVE_ALPHA: Int = 245
        const val HEATMAP_ACTIVE_NAV_ALPHA: Int = 168
        const val HEATMAP_ROUTE_OVERVIEW_ALPHA: Int = 48

        fun resolveHeatmapOverlayAlpha(
            isNavigating: Boolean,
            isRouteOverview: Boolean
        ): Int = when {
            isRouteOverview -> HEATMAP_ROUTE_OVERVIEW_ALPHA
            isNavigating -> HEATMAP_ACTIVE_NAV_ALPHA
            else -> HEATMAP_FREE_DRIVE_ALPHA
        }

        fun applyActiveNavigationHeatmapAlpha(
            rfHeatmapOverlay: HeatmapOsmdroidOverlay?,
            sabreHeatmapOverlay: HeatmapOsmdroidOverlay?,
            isNavigating: Boolean,
            isRouteOverview: Boolean? = null
        ): Int {
            val effectiveDimmed = isRouteOverview
                ?: (rfHeatmapOverlay?.isRouteOverviewDimmed == true || sabreHeatmapOverlay?.isRouteOverviewDimmed == true)
            val targetAlpha = resolveHeatmapOverlayAlpha(
                isNavigating = isNavigating,
                isRouteOverview = effectiveDimmed
            )
            setHeatmapOverlayAlpha(rfHeatmapOverlay, targetAlpha)
            setHeatmapOverlayAlpha(sabreHeatmapOverlay, targetAlpha)
            if (isRouteOverview != null) {
                rfHeatmapOverlay?.setRouteOverviewDimmed(dimmed = isRouteOverview)
                sabreHeatmapOverlay?.setRouteOverviewDimmed(dimmed = isRouteOverview)
            }
            return targetAlpha
        }

        private val heatmapBitmapPaintField: Field? by lazy(LazyThreadSafetyMode.PUBLICATION) {
            runCatching {
                HeatmapOsmdroidOverlay::class.java.getDeclaredField("bitmapPaint").apply {
                    isAccessible = true
                }
            }.getOrNull()
        }

        private class LayerOrderScratch {
            val breadcrumbSet: MutableSet<Overlay> = Collections.newSetFromMap(IdentityHashMap())
            val geofenceSet: MutableSet<Overlay> = Collections.newSetFromMap(IdentityHashMap())
            val trafficPolySet: MutableSet<Overlay> = Collections.newSetFromMap(IdentityHashMap())
            val routeSet: MutableSet<Overlay> = Collections.newSetFromMap(IdentityHashMap())
            val pillSet: MutableSet<Overlay> = Collections.newSetFromMap(IdentityHashMap())
            val tier0Labels = ArrayList<Overlay>(2)
            val tier1Weather = ArrayList<Overlay>(1)
            val tier2TrafficTiles = ArrayList<Overlay>(2)
            val tier3Heatmaps = ArrayList<Overlay>(2)
            val tier4Breadcrumbs = ArrayList<Overlay>(16)
            val tier5GeofenceRings = ArrayList<Overlay>(16)
            val tier6TrafficPolylines = ArrayList<Overlay>(16)
            val tier7ActiveRoutes = ArrayList<Overlay>(8)
            val tier75RoadControls = ArrayList<Overlay>(32)
            val tier76UserMarks = ArrayList<Overlay>(48)
            val tier8MarkersAndHazards = ArrayList<Overlay>(64)
            val tier9ZoneBadges = ArrayList<Overlay>(1)
            val tier10Vehicle = ArrayList<Overlay>(1)
            val tier11RoutePills = ArrayList<Overlay>(8)
            val ordered = ArrayList<Overlay>(128)
            val trafficPolylinesScratch = ArrayList<Polyline>(16)

            fun clear() {
                breadcrumbSet.clear()
                geofenceSet.clear()
                trafficPolySet.clear()
                routeSet.clear()
                pillSet.clear()
                tier0Labels.clear()
                tier1Weather.clear()
                tier2TrafficTiles.clear()
                tier3Heatmaps.clear()
                tier4Breadcrumbs.clear()
                tier5GeofenceRings.clear()
                tier6TrafficPolylines.clear()
                tier7ActiveRoutes.clear()
                tier75RoadControls.clear()
                tier76UserMarks.clear()
                tier8MarkersAndHazards.clear()
                tier9ZoneBadges.clear()
                tier10Vehicle.clear()
                tier11RoutePills.clear()
                ordered.clear()
                trafficPolylinesScratch.clear()
            }
        }

        private val layerOrderScratchLocal = ThreadLocal.withInitial { LayerOrderScratch() }

        private class CorridorMaskCacheEntry(
            val routeSignature: Long,
            val routeSize: Int,
            val cells: HashSet<Long>
        )

        @Volatile
        private var cachedCorridorMask: CorridorMaskCacheEntry? = null

        private fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLng = Math.toRadians(lng2 - lng1)
            val sinHalfLat = sin(dLat * 0.5)
            val sinHalfLng = sin(dLng * 0.5)
            val h = sinHalfLat * sinHalfLat +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sinHalfLng * sinHalfLng
            return 2.0 * 6_371_000.0 * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
        }

        private fun bearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dLambda = Math.toRadians(lng2 - lng1)
            val y = sin(dLambda) * cos(phi2)
            val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
            val deg = Math.toDegrees(atan2(y, x))
            return ((deg % 360.0) + 360.0) % 360.0
        }

        private fun shortestHeadingDeltaDeg(fromDeg: Float, toDeg: Float): Float =
            ((toDeg - fromDeg + 540f) % 360f) - 180f

        private fun setHeatmapOverlayAlpha(overlay: HeatmapOsmdroidOverlay?, alpha: Int) {
            if (overlay == null) return
            val clamped = alpha.coerceIn(64, 255)
            val field = heatmapBitmapPaintField ?: return
            runCatching {
                val paint = field.get(overlay) as? Paint
                if (paint != null && paint.alpha != clamped) {
                    paint.alpha = clamped
                }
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

        fun breadcrumbColorForTier(
            tripCount: Int,
            isSatelliteOrHybrid: Boolean = false
        ): Int = if (isSatelliteOrHybrid) {
            when {
                tripCount >= 4 -> Color.argb(242, 245, 158, 11)  // ~95% warm amber (#F59E0B)
                tripCount == 3 -> Color.argb(232, 250, 204, 21)  // ~91% bright gold (#FACC15)
                tripCount == 2 -> Color.argb(222, 45, 212, 191)  // ~87% vivid teal (#2DD4BF)
                else -> Color.argb(209, 34, 211, 238)            // ~82% Electric Cyan/Teal (#22D3EE)
            }
        } else {
            when {
                tripCount >= 4 -> Color.argb(238, 245, 158, 11)  // ~93% warm amber (#F59E0B)
                tripCount == 3 -> Color.argb(228, 250, 204, 21)  // ~89% bright gold (#FACC15)
                tripCount == 2 -> Color.argb(218, 45, 212, 191)  // ~85% vivid teal (#2DD4BF)
                else -> Color.argb(209, 34, 211, 238)            // ~82% Electric Cyan/Teal (#22D3EE)
            }
        }

        fun breadcrumbWidthDpForTier(
            tripCount: Int,
            isSatelliteOrHybrid: Boolean = false
        ): Float {
            val baseDp = when {
                tripCount >= 4 -> 4.5f
                tripCount == 3 -> 4.0f
                tripCount == 2 -> 3.5f
                else -> 3.0f
            }
            return if (isSatelliteOrHybrid) baseDp + BREADCRUMB_SATELLITE_WIDTH_BOOST_DP else baseDp
        }

        fun breadcrumbCasingColor(isSatelliteOrHybrid: Boolean): Int =
            if (isSatelliteOrHybrid) BREADCRUMB_SATELLITE_CASING_COLOR_ARGB else BREADCRUMB_STANDARD_CASING_COLOR_ARGB

        fun breadcrumbCasingWidthDpForTier(
            tripCount: Int,
            isSatelliteOrHybrid: Boolean = false
        ): Float {
            val innerDp = breadcrumbWidthDpForTier(tripCount, isSatelliteOrHybrid)
            val extraDp = if (isSatelliteOrHybrid) {
                BREADCRUMB_SATELLITE_CASING_EXTRA_DP
            } else {
                BREADCRUMB_STANDARD_CASING_EXTRA_DP
            }
            return innerDp + extraDp
        }

        /**
         * Returns `(colorArgb, strokeWidthDp)` for a 7-day breadcrumb corridor based on repeat trips.
         * Restyled from bright coral-orange to a thinner, semi-transparent muted slate-blue base ramp
         * with a dark outer contrast casing (`#0F172A`) and moderate Satellite/Hybrid boost (`+0.7dp`,
         * ~80% alpha) so past tracks pop on dark aerial imagery without competing with the active route.
         */
        fun styleForBreadcrumbTripCount(
            tripCount: Int,
            isSatelliteOrHybrid: Boolean = false
        ): Pair<Int, Float> =
            breadcrumbColorForTier(tripCount, isSatelliteOrHybrid) to
                breadcrumbWidthDpForTier(tripCount, isSatelliteOrHybrid)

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
            val corridorMask = getOrBuildActiveRouteCorridorCells(activeRoutePoints)
            val result = ArrayList<RenderedBreadcrumbSegment>(segments.size)
            for (i in 0 until segments.size) {
                val seg = segments[i]
                if (!isSegmentMaskedByActiveRoute(seg, activeRoutePoints, corridorMask, maskRadiusMeters)) {
                    result.add(seg)
                }
            }
            return result
        }

        private fun isSegmentMaskedByActiveRoute(
            seg: RenderedBreadcrumbSegment,
            activeRoutePoints: List<LatLngPoint>,
            corridorMask: HashSet<Long>?,
            maskRadiusMeters: Double
        ): Boolean {
            if (RouteBreadcrumbRepository.isSegmentWithinRouteCorridor(
                    segment = seg,
                    activeRoutePoints = activeRoutePoints,
                    maskRadiusMeters = maskRadiusMeters
                )
            ) {
                return true
            }
            if (corridorMask != null && corridorMask.isNotEmpty()) {
                val midLat = (seg.startLat + seg.endLat) * 0.5
                val midLng = (seg.startLng + seg.endLng) * 0.5
                return isPointInCellMask(seg.startLat, seg.startLng, corridorMask) ||
                    isPointInCellMask(midLat, midLng, corridorMask) ||
                    isPointInCellMask(seg.endLat, seg.endLng, corridorMask)
            }
            return false
        }

        private data class ChainSegmentMatch(
            val segIndex: Int,
            val nearPoint: LatLngPoint,
            val farPoint: LatLngPoint,
            val gapMeters: Double
        )

        private data class RawTierChain(
            val points: ArrayDeque<LatLngPoint>,
            var headRecordedAtMs: Long,
            var tailRecordedAtMs: Long,
            var newestRecordedAtMs: Long
        )

        private fun isHeadingAndBridgeCompatible(
            fromHeadingDeg: Float,
            toHeadingDeg: Float,
            fromPoint: LatLngPoint,
            toPoint: LatLngPoint,
            gapMeters: Double
        ): Boolean {
            if (!fromHeadingDeg.isNaN() && !toHeadingDeg.isNaN()) {
                val headingDelta = kotlin.math.abs(shortestHeadingDeltaDeg(fromHeadingDeg, toHeadingDeg))
                if (headingDelta > CHAIN_MAX_HEADING_DELTA_DEG) return false
            }
            if (gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                val bridgeBearingDeg = bearingDegrees(
                    fromPoint.lat,
                    fromPoint.lng,
                    toPoint.lat,
                    toPoint.lng
                ).toFloat()
                if (!fromHeadingDeg.isNaN() &&
                    kotlin.math.abs(shortestHeadingDeltaDeg(fromHeadingDeg, bridgeBearingDeg)) > CHAIN_MAX_HEADING_DELTA_DEG
                ) {
                    return false
                }
                if (!toHeadingDeg.isNaN() &&
                    kotlin.math.abs(shortestHeadingDeltaDeg(bridgeBearingDeg, toHeadingDeg)) > CHAIN_MAX_HEADING_DELTA_DEG
                ) {
                    return false
                }
            }
            return true
        }

        private fun isTimeGapCompatibleForBridge(
            firstRecordedAtMs: Long,
            secondRecordedAtMs: Long,
            gapMeters: Double
        ): Boolean {
            if (gapMeters <= CHAIN_SNAP_DEDUPE_METERS) return true
            if (firstRecordedAtMs <= 0L || secondRecordedAtMs <= 0L) return true
            return kotlin.math.abs(secondRecordedAtMs - firstRecordedAtMs) <= CHAIN_MAX_TIME_GAP_MS
        }

        /**
         * Groups breadcrumb segments by visual tier (`1x`, `2x`, `3x`, `4x+`) and chains contiguous
         * or jitter-separated endpoints (bridging sample/road-snap gaps up to [CHAIN_CONNECT_MAX_METERS]
         * = 40 m when heading delta `<= 45°` and trip/time gap `<= 30s`) into continuous multi-point
         * polylines. Never bridges across opposing lanes (`> 45°`), different trips, or `> 40 m` gaps.
         * Applies Douglas-Peucker polyline simplification to archived breadcrumb segments older than
         * the active driving session ([activeSessionCutoffMs]).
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
                val segBearings = FloatArray(n) { idx ->
                    val s = tierSegs[idx]
                    val span = haversineMeters(s.startLat, s.startLng, s.endLat, s.endLng)
                    if (span >= 0.5) {
                        bearingDegrees(s.startLat, s.startLng, s.endLat, s.endLng).toFloat()
                    } else {
                        Float.NaN
                    }
                }
                val startCellToIndices = HashMap<Long, MutableList<Int>>(n * 2)
                val endCellToIndices = HashMap<Long, MutableList<Int>>(n * 2)

                fun indexEndpoint(
                    map: HashMap<Long, MutableList<Int>>,
                    lat: Double,
                    lng: Double,
                    segIdx: Int
                ) {
                    val latCell = kotlin.math.floor(lat / CHAIN_GRID_CELL_DEG).toLong()
                    val lngCell = kotlin.math.floor(lng / CHAIN_GRID_CELL_DEG).toLong()
                    val key = packGridCell(latCell, lngCell)
                    map.getOrPut(key) { mutableListOf() }.add(segIdx)
                }

                for (i in 0 until n) {
                    val s = tierSegs[i]
                    indexEndpoint(startCellToIndices, s.startLat, s.startLng, i)
                    indexEndpoint(endCellToIndices, s.endLat, s.endLng, i)
                }

                fun findForwardConnectingSegment(
                    tailAnchor: LatLngPoint,
                    tailHeadingDeg: Float,
                    tailRecordedAtMs: Long
                ): ChainSegmentMatch? {
                    val baseLat = kotlin.math.floor(tailAnchor.lat / CHAIN_GRID_CELL_DEG).toLong()
                    val baseLng = kotlin.math.floor(tailAnchor.lng / CHAIN_GRID_CELL_DEG).toLong()
                    var bestMatch: ChainSegmentMatch? = null
                    var bestDistMeters = CHAIN_CONNECT_MAX_METERS

                    for (dLat in -1L..1L) {
                        for (dLng in -2L..2L) {
                            val candidates = startCellToIndices[packGridCell(baseLat + dLat, baseLng + dLng)] ?: continue
                            for (idx in candidates) {
                                if (used[idx]) continue
                                val cand = tierSegs[idx]
                                val candStart = LatLngPoint(cand.startLat, cand.startLng)
                                val candEnd = LatLngPoint(cand.endLat, cand.endLng)
                                val startDist = AheadFilter.haversineMeters(tailAnchor, candStart)
                                if (startDist > bestDistMeters) continue
                                if (!isTimeGapCompatibleForBridge(tailRecordedAtMs, cand.lastRecordedAtMs, startDist)) {
                                    continue
                                }
                                if (!isHeadingAndBridgeCompatible(
                                        fromHeadingDeg = tailHeadingDeg,
                                        toHeadingDeg = segBearings[idx],
                                        fromPoint = tailAnchor,
                                        toPoint = candStart,
                                        gapMeters = startDist
                                    )
                                ) {
                                    continue
                                }
                                bestDistMeters = startDist
                                bestMatch = ChainSegmentMatch(idx, candStart, candEnd, startDist)
                            }
                        }
                    }
                    return bestMatch
                }

                fun findBackwardConnectingSegment(
                    headAnchor: LatLngPoint,
                    headHeadingDeg: Float,
                    headRecordedAtMs: Long
                ): ChainSegmentMatch? {
                    val baseLat = kotlin.math.floor(headAnchor.lat / CHAIN_GRID_CELL_DEG).toLong()
                    val baseLng = kotlin.math.floor(headAnchor.lng / CHAIN_GRID_CELL_DEG).toLong()
                    var bestMatch: ChainSegmentMatch? = null
                    var bestDistMeters = CHAIN_CONNECT_MAX_METERS

                    for (dLat in -1L..1L) {
                        for (dLng in -2L..2L) {
                            val candidates = endCellToIndices[packGridCell(baseLat + dLat, baseLng + dLng)] ?: continue
                            for (idx in candidates) {
                                if (used[idx]) continue
                                val cand = tierSegs[idx]
                                val candStart = LatLngPoint(cand.startLat, cand.startLng)
                                val candEnd = LatLngPoint(cand.endLat, cand.endLng)
                                val endDist = AheadFilter.haversineMeters(candEnd, headAnchor)
                                if (endDist > bestDistMeters) continue
                                if (!isTimeGapCompatibleForBridge(cand.lastRecordedAtMs, headRecordedAtMs, endDist)) {
                                    continue
                                }
                                if (!isHeadingAndBridgeCompatible(
                                        fromHeadingDeg = segBearings[idx],
                                        toHeadingDeg = headHeadingDeg,
                                        fromPoint = candEnd,
                                        toPoint = headAnchor,
                                        gapMeters = endDist
                                    )
                                ) {
                                    continue
                                }
                                bestDistMeters = endDist
                                bestMatch = ChainSegmentMatch(idx, candEnd, candStart, endDist)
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
                    var headAtMs = seed.lastRecordedAtMs
                    var tailAtMs = seed.lastRecordedAtMs
                    var newestAtMs = seed.lastRecordedAtMs
                    var headHeadingDeg = segBearings[i]
                    var tailHeadingDeg = segBearings[i]

                    // Extend forward from tail (bridging same-trip gaps <= 40 m with heading delta <= 45°)
                    while (true) {
                        val match = findForwardConnectingSegment(
                            tailAnchor = chain.last(),
                            tailHeadingDeg = tailHeadingDeg,
                            tailRecordedAtMs = tailAtMs
                        ) ?: break
                        used[match.segIndex] = true
                        val matchedSeg = tierSegs[match.segIndex]
                        tailAtMs = matchedSeg.lastRecordedAtMs
                        if (matchedSeg.lastRecordedAtMs > newestAtMs) {
                            newestAtMs = matchedSeg.lastRecordedAtMs
                        }
                        if (!segBearings[match.segIndex].isNaN()) {
                            tailHeadingDeg = segBearings[match.segIndex]
                        }
                        if (match.gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                            chain.addLast(match.nearPoint)
                        }
                        chain.addLast(match.farPoint)
                    }
                    // Extend backward from head (bridging same-trip gaps <= 40 m with heading delta <= 45°)
                    while (true) {
                        val match = findBackwardConnectingSegment(
                            headAnchor = chain.first(),
                            headHeadingDeg = headHeadingDeg,
                            headRecordedAtMs = headAtMs
                        ) ?: break
                        used[match.segIndex] = true
                        val matchedSeg = tierSegs[match.segIndex]
                        headAtMs = matchedSeg.lastRecordedAtMs
                        if (matchedSeg.lastRecordedAtMs > newestAtMs) {
                            newestAtMs = matchedSeg.lastRecordedAtMs
                        }
                        if (!segBearings[match.segIndex].isNaN()) {
                            headHeadingDeg = segBearings[match.segIndex]
                        }
                        if (match.gapMeters > CHAIN_SNAP_DEDUPE_METERS) {
                            chain.addFirst(match.nearPoint)
                        }
                        chain.addFirst(match.farPoint)
                    }
                    tierChains.add(
                        RawTierChain(
                            points = chain,
                            headRecordedAtMs = headAtMs,
                            tailRecordedAtMs = tailAtMs,
                            newestRecordedAtMs = newestAtMs
                        )
                    )
                }
                mutableChainsByTier[tier] = tierChains
            }

            // Seam-stitch open chain endpoints across adjacent repeat-pass tiers ONLY when separated
            // by 3–40 m AND travelling in the same direction (<= 45° heading delta) so tier transitions
            // never bridge across opposing lanes.
            data class DirectedEndpoint(val point: LatLngPoint, val headingDeg: Float)
            for (lowerTier in 1..3) {
                val lowerChains = mutableChainsByTier[lowerTier] ?: continue
                val higherHeadEndpoints = mutableListOf<DirectedEndpoint>()
                val higherTailEndpoints = mutableListOf<DirectedEndpoint>()
                for (higherTier in (lowerTier + 1)..4) {
                    mutableChainsByTier[higherTier]?.forEach { higherChain ->
                        val pts = higherChain.points
                        if (pts.size >= 2) {
                            val first = pts.first()
                            val second = pts.elementAt(1)
                            val preLast = pts.elementAt(pts.size - 2)
                            val last = pts.last()
                            val headBearing = bearingDegrees(first.lat, first.lng, second.lat, second.lng).toFloat()
                            val tailBearing = bearingDegrees(preLast.lat, preLast.lng, last.lat, last.lng).toFloat()
                            higherHeadEndpoints.add(DirectedEndpoint(first, headBearing))
                            higherTailEndpoints.add(DirectedEndpoint(last, tailBearing))
                        }
                    }
                }
                if (higherHeadEndpoints.isEmpty() && higherTailEndpoints.isEmpty()) continue
                lowerChains.forEach { rawChain ->
                    val chain = rawChain.points
                    if (chain.size < 2) return@forEach
                    val head = chain.first()
                    val second = chain.elementAt(1)
                    val headBearing = bearingDegrees(head.lat, head.lng, second.lat, second.lng).toFloat()
                    var bestHeadBridge: LatLngPoint? = null
                    var bestHeadDist = CHAIN_CONNECT_MAX_METERS
                    for (ep in higherTailEndpoints) {
                        val d = AheadFilter.haversineMeters(ep.point, head)
                        if (d <= CHAIN_SNAP_DEDUPE_METERS) {
                            bestHeadBridge = null
                            break
                        }
                        if (d <= bestHeadDist &&
                            isHeadingAndBridgeCompatible(
                                fromHeadingDeg = ep.headingDeg,
                                toHeadingDeg = headBearing,
                                fromPoint = ep.point,
                                toPoint = head,
                                gapMeters = d
                            )
                        ) {
                            bestHeadDist = d
                            bestHeadBridge = ep.point
                        }
                    }
                    if (bestHeadBridge != null) {
                        chain.addFirst(bestHeadBridge)
                    }

                    val preLast = chain.elementAt(chain.size - 2)
                    val tail = chain.last()
                    val tailBearing = bearingDegrees(preLast.lat, preLast.lng, tail.lat, tail.lng).toFloat()
                    var bestTailBridge: LatLngPoint? = null
                    var bestTailDist = CHAIN_CONNECT_MAX_METERS
                    for (ep in higherHeadEndpoints) {
                        val d = AheadFilter.haversineMeters(tail, ep.point)
                        if (d <= CHAIN_SNAP_DEDUPE_METERS) {
                            bestTailBridge = null
                            break
                        }
                        if (d <= bestTailDist &&
                            isHeadingAndBridgeCompatible(
                                fromHeadingDeg = tailBearing,
                                toHeadingDeg = ep.headingDeg,
                                fromPoint = tail,
                                toPoint = ep.point,
                                gapMeters = d
                            )
                        ) {
                            bestTailDist = d
                            bestTailBridge = ep.point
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
         * breadcrumb endpoint (or active-session anchor within [CHAIN_CONNECT_MAX_METERS] = 40 m
         * and heading delta `<= 45°`) directly to [liveAvatarPoint]. Returns null when masked by an
         * active navigation corridor (within 20m) or when no compatible anchor lies within 40 m.
         */
        fun computeLiveTailSegment(
            liveAvatarPoint: LatLngPoint,
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint> = emptyList(),
            sessionAnchorPoint: LatLngPoint? = null,
            liveHeadingDeg: Float? = null
        ): LiveBreadcrumbTail? {
            val hasActiveRoute = activeRoutePoints.size >= 2
            val corridorMask = if (hasActiveRoute) {
                if (RouteBreadcrumbRepository.distanceToPolylineMeters(liveAvatarPoint, activeRoutePoints) <= ACTIVE_ROUTE_BREADCRUMB_MASK_METERS) {
                    return null
                }
                val mask = getOrBuildActiveRouteCorridorCells(activeRoutePoints)
                if (mask.isNotEmpty() && isPointInCellMask(liveAvatarPoint.lat, liveAvatarPoint.lng, mask)) {
                    return null
                }
                mask
            } else {
                null
            }

            val avatarLat = liveAvatarPoint.lat
            val avatarLng = liveAvatarPoint.lng
            val cleanLiveHeading = liveHeadingDeg?.takeIf { it.isFinite() } ?: Float.NaN
            var newestSegmentAtMs = Long.MIN_VALUE
            for (i in 0 until segments.size) {
                val ts = segments[i].lastRecordedAtMs
                if (ts > newestSegmentAtMs) newestSegmentAtMs = ts
            }

            var foundBestAnchor = false
            var bestAnchorLat = 0.0
            var bestAnchorLng = 0.0
            var bestTier = 1
            var bestDistMeters = CHAIN_CONNECT_MAX_METERS
            var bestRecordedAtMs = Long.MIN_VALUE

            for (i in 0 until segments.size) {
                val seg = segments[i]
                if (hasActiveRoute && isSegmentMaskedByActiveRoute(seg, activeRoutePoints, corridorMask, ACTIVE_ROUTE_BREADCRUMB_MASK_METERS)) {
                    continue
                }
                if (newestSegmentAtMs > 0L && seg.lastRecordedAtMs > 0L &&
                    newestSegmentAtMs - seg.lastRecordedAtMs > CHAIN_MAX_TIME_GAP_MS
                ) {
                    continue
                }
                val segLenMeters = haversineMeters(seg.startLat, seg.startLng, seg.endLat, seg.endLng)
                val segBearingDeg = if (segLenMeters >= 0.5) {
                    bearingDegrees(seg.startLat, seg.startLng, seg.endLat, seg.endLng).toFloat()
                } else {
                    Float.NaN
                }
                if (!cleanLiveHeading.isNaN() && !segBearingDeg.isNaN()) {
                    if (kotlin.math.abs(shortestHeadingDeltaDeg(segBearingDeg, cleanLiveHeading)) > CHAIN_MAX_HEADING_DELTA_DEG) {
                        continue
                    }
                }

                val dEnd = haversineMeters(avatarLat, avatarLng, seg.endLat, seg.endLng)
                val dStart = haversineMeters(avatarLat, avatarLng, seg.startLat, seg.startLng)
                val useEnd = dEnd <= CHAIN_CONNECT_MAX_METERS && (dEnd <= dStart + 6.0 || !segBearingDeg.isNaN())
                val candLat = if (useEnd) seg.endLat else seg.startLat
                val candLng = if (useEnd) seg.endLng else seg.startLng
                val candDist = if (useEnd) dEnd else dStart
                if (candDist > CHAIN_CONNECT_MAX_METERS) continue

                if (candDist > CHAIN_SNAP_DEDUPE_METERS && !segBearingDeg.isNaN()) {
                    val bridgeBearingDeg = bearingDegrees(candLat, candLng, avatarLat, avatarLng).toFloat()
                    if (kotlin.math.abs(shortestHeadingDeltaDeg(segBearingDeg, bridgeBearingDeg)) > CHAIN_MAX_HEADING_DELTA_DEG) {
                        continue
                    }
                    if (!cleanLiveHeading.isNaN() &&
                        kotlin.math.abs(shortestHeadingDeltaDeg(bridgeBearingDeg, cleanLiveHeading)) > CHAIN_MAX_HEADING_DELTA_DEG
                    ) {
                        continue
                    }
                }

                val isClearlyCloser = candDist + 8.0 < bestDistMeters
                val isSimilarDistanceAndNewer = kotlin.math.abs(candDist - bestDistMeters) <= 8.0 &&
                    seg.lastRecordedAtMs > bestRecordedAtMs
                if (!foundBestAnchor || isClearlyCloser || isSimilarDistanceAndNewer) {
                    foundBestAnchor = true
                    bestAnchorLat = candLat
                    bestAnchorLng = candLng
                    bestTier = breadcrumbTier(seg.tripCount)
                    bestDistMeters = candDist
                    bestRecordedAtMs = seg.lastRecordedAtMs
                }
            }

            if (foundBestAnchor && bestDistMeters >= 0.5) {
                return LiveBreadcrumbTail(
                    tier = bestTier,
                    points = listOf(LatLngPoint(bestAnchorLat, bestAnchorLng), liveAvatarPoint)
                )
            }

            if (sessionAnchorPoint != null) {
                if (hasActiveRoute &&
                    RouteBreadcrumbRepository.distanceToPolylineMeters(sessionAnchorPoint, activeRoutePoints) <= ACTIVE_ROUTE_BREADCRUMB_MASK_METERS
                ) {
                    return null
                }
                val sessionDist = haversineMeters(avatarLat, avatarLng, sessionAnchorPoint.lat, sessionAnchorPoint.lng)
                if (sessionDist in 1.5..CHAIN_CONNECT_MAX_METERS) {
                    val sessionBridgeValid = if (!cleanLiveHeading.isNaN() && sessionDist > CHAIN_SNAP_DEDUPE_METERS) {
                        val bridgeBearing = bearingDegrees(
                            sessionAnchorPoint.lat,
                            sessionAnchorPoint.lng,
                            avatarLat,
                            avatarLng
                        ).toFloat()
                        kotlin.math.abs(shortestHeadingDeltaDeg(bridgeBearing, cleanLiveHeading)) <= CHAIN_MAX_HEADING_DELTA_DEG
                    } else {
                        true
                    }
                    if (sessionBridgeValid) {
                        return LiveBreadcrumbTail(
                            tier = 1,
                            points = listOf(sessionAnchorPoint, liveAvatarPoint)
                        )
                    }
                }
            }

            return null
        }

        private fun computeCorridorRouteSignature(routePoints: List<LatLngPoint>): Long {
            var hash = routePoints.size.toLong()
            for (i in 0 until routePoints.size) {
                val p = routePoints[i]
                hash = 31L * hash + p.lat.toRawBits()
                hash = 31L * hash + p.lng.toRawBits()
            }
            return hash
        }

        private fun getOrBuildActiveRouteCorridorCells(routePoints: List<LatLngPoint>): HashSet<Long> {
            val sig = computeCorridorRouteSignature(routePoints)
            val cached = cachedCorridorMask
            if (cached != null && cached.routeSignature == sig && cached.routeSize == routePoints.size) {
                return cached.cells
            }
            val built = buildActiveRouteCorridorCells(routePoints)
            cachedCorridorMask = CorridorMaskCacheEntry(sig, routePoints.size, built)
            return built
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

        fun resolveActiveRouteColorArgb(): Int {
            val runtime = com.example.theme.RuntimeThemeResolver.current()
            return if (!runtime.isBanditOverride && runtime.isCustomOrNonDefaultActive) {
                runtime.routeColorArgb
            } else {
                ACTIVE_ROUTE_PRIMARY_CYAN_ARGB
            }
        }

        fun colorForRiskTier(
            tier: RiskTier,
            lowRiskColorArgb: Int = ACTIVE_ROUTE_PRIMARY_CYAN_ARGB
        ): Int = when (tier) {
            RiskTier.LOW -> lowRiskColorArgb
            RiskTier.MODERATE -> Color.argb(255, 255, 184, 0)
            RiskTier.HIGH -> Color.argb(255, 255, 107, 53)
            RiskTier.CRITICAL -> Color.argb(255, 255, 59, 92)
        }

        fun computeBreadcrumbsSignature(
            showBreadcrumbs: Boolean,
            segments: List<RenderedBreadcrumbSegment>,
            activeRoutePoints: List<LatLngPoint> = emptyList(),
            isSatelliteOrHybrid: Boolean = false
        ): Int {
            if (!showBreadcrumbs) return -1
            var hash = segments.size
            hash = 31 * hash + if (isSatelliteOrHybrid) 1 else 0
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

        private fun isDetectorGpsCameraSource(source: String): Boolean =
            source.equals(TrafficCameraRepository.DETECTOR_GPS_SOURCE, ignoreCase = true) ||
                source.equals(DETECTOR_GPS_LEARNED_SOURCE, ignoreCase = true)

        private fun isNearSabreCameraAlert(
            cam: TrafficCamera,
            sabreAlerts: List<RoadAlert>,
            carPoint: LatLngPoint? = null,
            carHeadingDeg: Double? = null,
            activeRoutePoints: List<LatLngPoint> = emptyList(),
            radiusMeters: Double = TrafficCameraRepository.DETECTOR_GPS_DEDUP_RADIUS_METERS
        ): Boolean {
            if (sabreAlerts.isEmpty()) return false
            for (i in 0 until sabreAlerts.size) {
                val alert = sabreAlerts[i]
                if (!alert.lat.isFinite() || !alert.lng.isFinite()) continue
                val isCameraAlert = alert.type == SabreAlertType.CAMERA ||
                    alert.rawSubtype.contains("CAMERA", ignoreCase = true) ||
                    alert.label.contains("Camera", ignoreCase = true)
                if (!isCameraAlert) continue
                if (WzSabreMarkerDrawables.isEventCulledAfterPassing(
                        eventLat = alert.lat,
                        eventLng = alert.lng,
                        carPoint = carPoint,
                        carHeadingDeg = carHeadingDeg,
                        routePoints = activeRoutePoints
                    )
                ) {
                    continue
                }
                if (WzSabreMarkerDrawables.computePassedEventOpacity(
                        eventLat = alert.lat,
                        eventLng = alert.lng,
                        carPoint = carPoint,
                        carHeadingDeg = carHeadingDeg,
                        routePoints = activeRoutePoints
                    ) <= 0.01f
                ) {
                    continue
                }
                val d = haversineMeters(cam.lat, cam.lng, alert.lat, alert.lng)
                if (d.isFinite() && d <= radiusMeters) return true
            }
            return false
        }

        private fun quantizeDirectionBucket(deg: Float): Int {
            val norm = ((deg % 360f) + 360f) % 360f
            return ((norm / DIRECTION_TICK_STEP_DEG).roundToInt()) % (360 / DIRECTION_TICK_STEP_DEG.toInt())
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
            for (i in 0 until cameras.size) {
                val cam = cameras[i]
                hash = 31 * hash + cam.id.hashCode()
                hash = 31 * hash + cam.type.ordinal
                hash = 31 * hash + (cam.bearingDeg?.roundToInt() ?: -1)
                hash = 31 * hash + if (cam.mrcdVerified) 1 else 0
            }
            return hash
        }

        fun computeRouteSignature(
            routePoints: List<LatLngPoint>,
            threatSegments: List<ThreatRouteSegment>,
            activeRouteColorArgb: Int = ACTIVE_ROUTE_PRIMARY_CYAN_ARGB,
            carPoint: LatLngPoint? = null,
            carHeadingDeg: Double? = null,
            preservedTraversedPoints: List<LatLngPoint> = emptyList()
        ): Int {
            var hash = routePoints.size
            hash = 31 * hash + activeRouteColorArgb
            if (routePoints.isNotEmpty()) {
                val first = routePoints.first()
                val last = routePoints.last()
                hash = 31 * hash + (first.lat * 10000).toInt()
                hash = 31 * hash + (first.lng * 10000).toInt()
                hash = 31 * hash + (last.lat * 10000).toInt()
                hash = 31 * hash + (last.lng * 10000).toInt()
            }
            hash = 31 * hash + preservedTraversedPoints.size
            if (preservedTraversedPoints.isNotEmpty()) {
                val tailFirst = preservedTraversedPoints.first()
                val tailLast = preservedTraversedPoints.last()
                hash = 31 * hash + (tailFirst.lat * 10000).toInt()
                hash = 31 * hash + (tailFirst.lng * 10000).toInt()
                hash = 31 * hash + (tailLast.lat * 10000).toInt()
                hash = 31 * hash + (tailLast.lng * 10000).toInt()
            }
            if (carPoint != null && routePoints.size >= 2) {
                // ~5.5m quantization bucket so passed-route dimming updates smoothly as the vehicle advances
                hash = 31 * hash + (carPoint.lat * 20000.0).roundToInt()
                hash = 31 * hash + (carPoint.lng * 20000.0).roundToInt()
                if (carHeadingDeg != null && carHeadingDeg.isFinite()) {
                    hash = 31 * hash + (carHeadingDeg / 15.0).roundToInt()
                }
            }
            hash = 31 * hash + threatSegments.size
            for (i in 0 until threatSegments.size) {
                val seg = threatSegments[i]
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
            for (i in 0 until targets.size) {
                val t = targets[i]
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
            isActiveNavigation: Boolean = routeOverlays.isNotEmpty(),
            isRouteOverview: Boolean? = null
        ) {
            val resolvedOverviewDimming = isRouteOverview ?: if (routeOverviewPillMarkers.isNotEmpty()) true else null
            applyActiveNavigationHeatmapAlpha(
                rfHeatmapOverlay = rfHeatmapOverlay,
                sabreHeatmapOverlay = sabreHeatmapOverlay,
                isNavigating = isActiveNavigation,
                isRouteOverview = resolvedOverviewDimming
            )

            val scratch = layerOrderScratchLocal.get()!!
            scratch.clear()
            try {
                if (trafficPolylineOverlays.isNotEmpty()) {
                    for (ov in trafficPolylineOverlays) {
                        if (ov is Polyline) scratch.trafficPolylinesScratch.add(ov)
                    }
                }
                applyActiveNavigationTrafficContrast(
                    trafficTileOverlay = trafficTileOverlay,
                    incidentsTileOverlay = incidentsTileOverlay,
                    nonRouteTrafficPolylines = scratch.trafficPolylinesScratch,
                    isNavigating = isActiveNavigation
                )
                if (overlays.size <= 1) return

                scratch.breadcrumbSet.addAll(breadcrumbOverlays)
                scratch.geofenceSet.addAll(geofenceOverlays)
                scratch.trafficPolySet.addAll(trafficPolylineOverlays)
                scratch.routeSet.addAll(routeOverlays)
                scratch.pillSet.addAll(routeOverviewPillMarkers)

                val breadcrumbSet = scratch.breadcrumbSet
                val geofenceSet = scratch.geofenceSet
                val trafficPolySet = scratch.trafficPolySet
                val routeSet = scratch.routeSet
                val pillSet = scratch.pillSet

                val tier0Labels = scratch.tier0Labels
                val tier1Weather = scratch.tier1Weather
                val tier2TrafficTiles = scratch.tier2TrafficTiles
                val tier3Heatmaps = scratch.tier3Heatmaps
                val tier4Breadcrumbs = scratch.tier4Breadcrumbs
                val tier5GeofenceRings = scratch.tier5GeofenceRings
                val tier6TrafficPolylines = scratch.tier6TrafficPolylines
                val tier7ActiveRoutes = scratch.tier7ActiveRoutes
                val tier75RoadControls = scratch.tier75RoadControls
                val tier76UserMarks = scratch.tier76UserMarks
                val tier8MarkersAndHazards = scratch.tier8MarkersAndHazards
                val tier9ZoneBadges = scratch.tier9ZoneBadges
                val tier10Vehicle = scratch.tier10Vehicle
                val tier11RoutePills = scratch.tier11RoutePills

                for (i in 0 until overlays.size) {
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
                        ov is Marker && ov.subDescription == ROAD_CONTROL_MARKER_TAG -> tier75RoadControls.add(ov)
                        ov is Marker && ov.subDescription == USER_MARK_MARKER_TAG -> tier76UserMarks.add(ov)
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
                if (tier3Heatmaps.size == 2) {
                    val r0 = heatmapRank(tier3Heatmaps[0], rfHeatmapOverlay, sabreHeatmapOverlay)
                    val r1 = heatmapRank(tier3Heatmaps[1], rfHeatmapOverlay, sabreHeatmapOverlay)
                    if (r0 > r1) {
                        val tmp = tier3Heatmaps[0]
                        tier3Heatmaps[0] = tier3Heatmaps[1]
                        tier3Heatmaps[1] = tmp
                    }
                } else if (tier3Heatmaps.size > 2) {
                    for (i in 1 until tier3Heatmaps.size) {
                        val keyOv = tier3Heatmaps[i]
                        val keyRank = heatmapRank(keyOv, rfHeatmapOverlay, sabreHeatmapOverlay)
                        var j = i - 1
                        while (j >= 0 && heatmapRank(tier3Heatmaps[j], rfHeatmapOverlay, sabreHeatmapOverlay) > keyRank) {
                            tier3Heatmaps[j + 1] = tier3Heatmaps[j]
                            j--
                        }
                        tier3Heatmaps[j + 1] = keyOv
                    }
                }

                val ordered = scratch.ordered
                ordered.addAll(tier0Labels)
                ordered.addAll(tier1Weather)
                ordered.addAll(tier2TrafficTiles)
                ordered.addAll(tier3Heatmaps)
                ordered.addAll(tier4Breadcrumbs)
                ordered.addAll(tier5GeofenceRings)
                ordered.addAll(tier6TrafficPolylines)
                ordered.addAll(tier7ActiveRoutes)
                ordered.addAll(tier75RoadControls)
                ordered.addAll(tier76UserMarks)
                ordered.addAll(tier9ZoneBadges)
                ordered.addAll(tier8MarkersAndHazards)
                ordered.addAll(tier10Vehicle)
                ordered.addAll(tier11RoutePills)

                // Skip mutating OSMDroid's list when already strictly ordered
                var identical = ordered.size == overlays.size
                if (identical) {
                    for (i in 0 until ordered.size) {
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
            } finally {
                scratch.clear()
            }
        }

        private fun heatmapRank(
            ov: Overlay,
            rfHeatmapOverlay: HeatmapOsmdroidOverlay?,
            sabreHeatmapOverlay: HeatmapOsmdroidOverlay?
        ): Int = when {
            ov === rfHeatmapOverlay -> 0
            ov === sabreHeatmapOverlay -> 1
            ov is HeatmapOsmdroidOverlay && ov.layerId == HeatmapOsmdroidOverlay.LAYER_ID_RADAR_RF -> 0
            ov is HeatmapOsmdroidOverlay && ov.layerId == HeatmapOsmdroidOverlay.LAYER_ID_SABRE_TRAP -> 1
            else -> 2
        }

        /**
         * Resolves the ephemeral Pit Wall vector race-car drawable when the built-in Pit Wall
         * theme is active in Enthusiast mode with Bandit Mode off and [PitWallPreferences.pitWallCarAvatarEnabled]
         * enabled. Never mutates persisted Garage [com.example.state.VehicleProfile] records.
         */
        fun resolveEphemeralPitWallDrawable(
            context: android.content.Context,
            runtimeTheme: com.example.theme.ResolvedRuntimeTheme,
            pixelSizePx: Int,
            headlightsOn: Boolean,
            headlightTemp: com.example.state.HeadlightTemp,
            isWetTrack: Boolean,
            hasActiveBogeyOrGhostTail: Boolean,
            alertFlashesAllowed: Boolean = true,
            isBraking: Boolean,
            normalizePadding: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ): Drawable? {
            if (!runtimeTheme.isPitWallVectorAvatarActive) return null
            val safeSizePx = pixelSizePx.coerceAtLeast(32)
            return com.example.overlays.PitWallVehicleAvatarRenderer.createWithPixelSize(
                resources = context.resources,
                pixelSize = safeSizePx,
                preferences = runtimeTheme.pitWallPreferences,
                headlightsOn = headlightsOn,
                headlightTemp = headlightTemp,
                isWetTrack = isWetTrack,
                hasActiveBogeyOrGhostTail = hasActiveBogeyOrGhostTail,
                alertFlashesAllowed = alertFlashesAllowed,
                isBraking = isBraking,
                compactDpiMode = safeSizePx <= com.example.overlays.MachEVehicleDrawable.COMPACT_MODE_AUTO_MAX_PX,
                normalizePadding = normalizePadding,
                nowMs = nowMs
            )
        }

        private const val AUTO_ROUTE_PILL_MAX_CACHE = 48
        private val autoRoutePillBitmapCache = LinkedHashMap<String, Bitmap>(AUTO_ROUTE_PILL_MAX_CACHE, 0.75f, true)

        const val AUTO_DELTA_PILL_TEXT_SIZE_SP: Float = 21.0f
        const val AUTO_DELTA_PILL_H_PAD_DP: Float = 20f
        const val AUTO_DELTA_PILL_V_PAD_DP: Float = 10.5f

        /**
         * Enlarged, ultra-high-contrast Android Auto on-map route-overview delta pill bitmap
         * (`+0` / `Same`, `+1 min`, `-2 min`, or selected route duration) engineered to stand out
         * cleanly over bright daytime satellite imagery at arm's length.
         */
        fun createAutoRouteDeltaPillBitmap(
            pill: com.example.phone.RouteDeltaPillModel,
            isDarkMap: Boolean,
            density: Float,
            textScaleMultiplier: Float = 1.0f
        ): Bitmap {
            val d = density.coerceAtLeast(1f)
            val scale = textScaleMultiplier.coerceIn(1.0f, 1.35f)
            val cacheKey = "aa_v1|${pill.text}|${pill.isSelected}|${pill.isFaster}|${pill.isSameEta}|${isDarkMap}|${(d * 10f).roundToInt()}|${(scale * 100f).roundToInt()}"
            synchronized(autoRoutePillBitmapCache) {
                autoRoutePillBitmapCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
            }

            val textSizePx = AUTO_DELTA_PILL_TEXT_SIZE_SP * scale * d
            val textTypeface = android.graphics.Typeface.create(
                android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD
            )
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = textTypeface
                color = Color.WHITE
                isSubpixelText = true
            }
            val textHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = textSizePx
                typeface = textTypeface
                color = Color.argb(235, 2, 6, 23)
                style = Paint.Style.STROKE
                strokeWidth = (2.4f * d).coerceAtLeast(2.0f)
                strokeJoin = Paint.Join.ROUND
                isSubpixelText = true
            }

            val textWidth = textPaint.measureText(pill.text)
            val fm = textPaint.fontMetrics
            val textHeight = fm.descent - fm.ascent

            val hPad = AUTO_DELTA_PILL_H_PAD_DP * d
            val vPad = AUTO_DELTA_PILL_V_PAD_DP * d
            val pillW = (textWidth + hPad * 2f).coerceAtLeast(106f * d)
            val pillH = (textHeight + vPad * 2f).coerceAtLeast(48f * d)

            val marginX = 9f * d
            val marginY = kotlin.math.max(9f * d, (56f * d - pillH) * 0.5f)
            val totalW = (pillW + marginX * 2f).roundToInt().coerceAtLeast((108f * d).roundToInt())
            val totalH = (pillH + marginY * 2f).roundToInt().coerceAtLeast((56f * d).roundToInt())

            val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)

            val pillLeft = (totalW - pillW) * 0.5f
            val pillTop = (totalH - pillH) * 0.5f
            val pillRect = RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
            val cornerRadius = pillH * 0.5f

            // Deep drop shadow for instant figure-ground separation over satellite tiles
            val shadowRect = RectF(pillRect).apply { offset(0f, 3.6f * d) }
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(235, 0, 0, 0)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

            // Outer dark halo ring so bright borders remain crisp against sunlit concrete/roofs
            val outerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(235, 2, 6, 23)
                style = Paint.Style.STROKE
                strokeWidth = (5.4f * d).coerceAtLeast(4.5f)
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, outerHaloPaint)

            // Near-opaque high-contrast capsule fill
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (pill.isSelected) {
                    Color.argb(254, 2, 132, 199) // Vivid Ocean Cyan #0284C7
                } else {
                    Color.argb(252, 8, 13, 24)   // Deep Obsidian #080D18
                }
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)

            // Vibrant 3.2dp semantic border
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = when {
                    pill.isSelected -> Color.rgb(56, 229, 255)   // #38E5FF
                    pill.isFaster -> Color.rgb(34, 197, 94)      // #22C55E
                    pill.isSameEta -> Color.rgb(248, 250, 252)   // #F8FAFC
                    else -> Color.rgb(251, 191, 36)              // #FBBF24
                }
                style = Paint.Style.STROKE
                strokeWidth = (3.2f * d).coerceAtLeast(3.0f)
            }
            canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, borderPaint)

            val textX = pillRect.centerX() - textWidth * 0.5f
            val textBaselineY = pillRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(pill.text, textX, textBaselineY, textHaloPaint)
            canvas.drawText(pill.text, textX, textBaselineY, textPaint)

            synchronized(autoRoutePillBitmapCache) {
                autoRoutePillBitmapCache[cacheKey] = bmp
                while (autoRoutePillBitmapCache.size > AUTO_ROUTE_PILL_MAX_CACHE) {
                    val eldestKey = autoRoutePillBitmapCache.keys.firstOrNull() ?: break
                    autoRoutePillBitmapCache.remove(eldestKey)
                }
            }
            return bmp
        }

        fun createAutoRouteDeltaPillDrawable(
            context: android.content.Context,
            pill: com.example.phone.RouteDeltaPillModel,
            isDarkMap: Boolean,
            densityOverride: Float? = null,
            textScaleMultiplier: Float = 1.0f
        ): Drawable {
            val d = (densityOverride ?: context.resources.displayMetrics.density).coerceAtLeast(1f)
            return BitmapDrawable(
                context.resources,
                createAutoRouteDeltaPillBitmap(
                    pill = pill,
                    isDarkMap = isDarkMap,
                    density = d,
                    textScaleMultiplier = textScaleMultiplier
                )
            ).apply {
                isFilterBitmap = true
                paint.isFilterBitmap = true
                paint.isAntiAlias = true
            }
        }
    }
}
