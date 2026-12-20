package com.example.auto

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.animation.DecelerateInterpolator
import com.example.overlays.ProximityRingStyle
import com.example.overlays.WzSabreMarkerDrawables
import com.example.phone.RouteOverviewMarkerDrawables
import com.example.service.TomTomRoadSnapper
import com.example.state.LatLngPoint
import com.example.state.SabreAlertType
import com.example.state.TripEncounterKind
import com.example.state.TripEncounterPin
import com.example.state.TripSummary
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Manages the de-cluttered End-of-Trip Arrival Debrief map presentation:
 *
 * 1. **North-Up Full-Route Camera Framing (`~800ms` ease-out)**:
 *    Computes an exact Web Mercator zoom and asymmetric center offset so the entire driven
 *    route polyline, Start/Arrived pins, trip encounters, and Mustang Mach-E avatar fit
 *    unobstructed inside `[padLeft, padTop, width - padRight, height - padBottom]` where
 *    `padBottom = expandedSummaryCardHeight + 24dp + bottomDockClearance` and top/left/right
 *    margins are at least `48dp`.
 * 2. **De-Cluttered Arrival Overlays**:
 *    Draws strictly the completed route polyline (`#38BDF8`, `6dp` width), Start & Arrived pins,
 *    and compact upright viewport-locked encounter pins for radar hits, reported traps, and
 *    hazards encountered on that trip.
 */
class ArrivalDebriefMapController {

    companion object {
        const val CAMERA_ANIMATION_DURATION_MS: Long = 800L
        const val ROUTE_STROKE_WIDTH_DP: Float = 6f
        const val ROUTE_CASING_WIDTH_DP: Float = 9f
        const val ROUTE_COLOR_ARGB: Int = 0xFF38BDF8.toInt() // #38BDF8
        const val ROUTE_CASING_COLOR_ARGB: Int = 0xE60F172A.toInt() // #0F172A (90%)
        const val ENCOUNTER_PIN_SIZE_DP: Float = 26f
        const val TOP_SIDE_CAMERA_PADDING_DP: Float = 48f
        const val SUMMARY_CARD_CLEARANCE_DP: Float = 24f

        private const val MERCATOR_MAX_LAT = 85.05112878
        private const val BASE_TILE_PX = 256.0

        data class AsymmetricCameraTarget(
            val center: GeoPoint,
            val zoom: Double
        )

        /**
         * Computes the highest Web Mercator zoom and asymmetrically shifted geographic center
         * that places all [points] strictly within the safe viewport sub-rectangle defined by
         * `[padLeftPx, padTopPx, viewportWidthPx - padRightPx, viewportHeightPx - padBottomPx]`.
         */
        fun computeAsymmetricRouteCameraTarget(
            points: List<LatLngPoint>,
            viewportWidthPx: Int,
            viewportHeightPx: Int,
            padLeftPx: Int,
            padTopPx: Int,
            padRightPx: Int,
            padBottomPx: Int,
            tileScaleFactor: Double = 1.0,
            minZoom: Double = 3.0,
            maxZoom: Double = 16.5
        ): AsymmetricCameraTarget? {
            val valid = points.filter { it.lat.isFinite() && it.lng.isFinite() }
            if (valid.isEmpty() || viewportWidthPx <= 0 || viewportHeightPx <= 0) return null

            val safeTileScale = tileScaleFactor.coerceIn(0.5, 4.0)
            val usableW = (viewportWidthPx - padLeftPx - padRightPx).toDouble().coerceAtLeast(64.0)
            val usableH = (viewportHeightPx - padTopPx - padBottomPx).toDouble().coerceAtLeast(64.0)

            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLng = Double.POSITIVE_INFINITY
            var maxLng = Double.NEGATIVE_INFINITY
            valid.forEach { pt ->
                val clampedLat = pt.lat.coerceIn(-MERCATOR_MAX_LAT, MERCATOR_MAX_LAT)
                if (clampedLat < minLat) minLat = clampedLat
                if (clampedLat > maxLat) maxLat = clampedLat
                if (pt.lng < minLng) minLng = pt.lng
                if (pt.lng > maxLng) maxLng = pt.lng
            }

            val minNormX = lngToNormX(minLng)
            val maxNormX = lngToNormX(maxLng)
            // Note: higher latitude corresponds to smaller Mercator Y (top of screen)
            val minNormY = latToNormY(maxLat)
            val maxNormY = latToNormY(minLat)

            val spanX = (maxNormX - minNormX).coerceAtLeast(1e-7)
            val spanY = (maxNormY - minNormY).coerceAtLeast(1e-7)

            val zoomX = log2(usableW / (spanX * BASE_TILE_PX * safeTileScale))
            val zoomY = log2(usableH / (spanY * BASE_TILE_PX * safeTileScale))
            val targetZoom = if (valid.size == 1 || (maxLat - minLat < 1e-5 && maxLng - minLng < 1e-5)) {
                15.0.coerceIn(minZoom, maxZoom)
            } else {
                minOf(zoomX, zoomY).coerceIn(minZoom, maxZoom)
            }

            val worldPx = BASE_TILE_PX * safeTileScale * Math.pow(2.0, targetZoom)
            val midNormX = (minNormX + maxNormX) * 0.5
            val midNormY = (minNormY + maxNormY) * 0.5

            // Shift camera center in world pixels so the bounding-box midpoint projects into the
            // center of the unobstructed safe viewport rect:
            //   safeCenterX = padLeft + usableW / 2 = viewportW / 2 + (padLeft - padRight) / 2
            //   To move a map feature RIGHT by dx, move camera center LEFT by dx.
            val shiftCenterXPx = (padRightPx - padLeftPx) * 0.5
            val shiftCenterYPx = (padBottomPx - padTopPx) * 0.5

            val shiftedNormX = (midNormX + shiftCenterXPx / worldPx).coerceIn(0.0, 1.0)
            val shiftedNormY = (midNormY + shiftCenterYPx / worldPx).coerceIn(0.0, 1.0)

            val targetLat = normYToLat(shiftedNormY).coerceIn(-MERCATOR_MAX_LAT, MERCATOR_MAX_LAT)
            val targetLng = normXToLng(shiftedNormX).coerceIn(-180.0, 180.0)
            return AsymmetricCameraTarget(
                center = GeoPoint(targetLat, targetLng),
                zoom = targetZoom
            )
        }

        private fun lngToNormX(lng: Double): Double = (lng + 180.0) / 360.0

        private fun normXToLng(normX: Double): Double = normX * 360.0 - 180.0

        private fun latToNormY(lat: Double): Double {
            val rad = Math.toRadians(lat.coerceIn(-MERCATOR_MAX_LAT, MERCATOR_MAX_LAT))
            val sec = 1.0 / cos(rad)
            return (1.0 - ln(tan(rad) + sec) / PI) * 0.5
        }

        private fun normYToLat(normY: Double): Double {
            val n = PI - 2.0 * PI * normY
            return Math.toDegrees(atan(sinh(n)))
        }

        /**
         * Shortest signed angular delta (in degrees, `[-180, 180]`) from [fromDeg] to [toDeg].
         */
        internal fun shortestAngleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
            var delta = (toDeg - fromDeg) % 360f
            if (delta > 180f) delta -= 360f
            if (delta < -180f) delta += 360f
            return delta
        }
    }

    private val arrivalOverlays = mutableListOf<Overlay>()
    private var lastRenderedSignature: Int? = null
    private var cameraAnimator: ValueAnimator? = null
    private var radarPinDrawableCache: Drawable? = null
    private var cachedRawRoutePointsRef: List<LatLngPoint>? = null
    private var cachedRawRoutePointsSize: Int = -1
    private var cachedCleanedRoutePoints: List<LatLngPoint>? = null

    /**
     * Pass C `AUD-10`: Caches `TomTomRoadSnapper.cleanPlannedRouteGeometry` keyed by reference
     * identity (`===`) and list size so repeated debrief redraws do not re-run geometry cleaning
     * on the UI thread.
     */
    internal fun getOrCleanCompletedRouteGeometry(
        rawPoints: List<LatLngPoint>,
        cleaner: (List<LatLngPoint>) -> List<LatLngPoint> = TomTomRoadSnapper::cleanPlannedRouteGeometry
    ): List<LatLngPoint> {
        val cached = cachedCleanedRoutePoints
        if (cached != null &&
            cachedRawRoutePointsRef === rawPoints &&
            cachedRawRoutePointsSize == rawPoints.size
        ) {
            return cached
        }
        val cleaned = if (rawPoints.size >= 4) {
            cleaner(rawPoints)
        } else {
            rawPoints
        }
        cachedRawRoutePointsRef = rawPoints
        cachedRawRoutePointsSize = rawPoints.size
        cachedCleanedRoutePoints = cleaned
        return cleaned
    }

    fun renderArrivalOverlays(
        map: MapView,
        context: Context,
        summary: TripSummary,
        density: Float
    ): Boolean {
        val cleanedRoute = getOrCleanCompletedRouteGeometry(summary.completedRoutePoints)
        val sig = buildSignature(summary, cleanedRoute)
        if (lastRenderedSignature == sig && arrivalOverlays.isNotEmpty()) return false

        clearArrivalOverlays(map)
        lastRenderedSignature = sig

        // 1. Completed route polyline: #38BDF8, 6dp width over a clean 9dp #0F172A casing
        if (cleanedRoute.size >= 2) {
            val geoPts = cleanedRoute.map { GeoPoint(it.lat, it.lng) }
            val casing = Polyline(map).apply {
                setPoints(geoPts)
                outlinePaint.apply {
                    color = ROUTE_CASING_COLOR_ARGB
                    strokeWidth = ROUTE_CASING_WIDTH_DP * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    isAntiAlias = true
                }
            }
            val primary = Polyline(map).apply {
                setPoints(geoPts)
                outlinePaint.apply {
                    color = ROUTE_COLOR_ARGB
                    strokeWidth = ROUTE_STROKE_WIDTH_DP * density
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    isAntiAlias = true
                }
            }
            arrivalOverlays.add(casing)
            arrivalOverlays.add(primary)
        }

        // 2. Start & Arrived pins (confirmed user preference)
        val startPt = summary.originPoint ?: cleanedRoute.firstOrNull()
        if (startPt != null) {
            val startMarker = Marker(map).apply {
                position = GeoPoint(startPt.lat, startPt.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = "Trip Start"
                icon = RouteOverviewMarkerDrawables.createStartPinDrawable(context)
                setInfoWindow(null)
            }
            arrivalOverlays.add(startMarker)
        }

        val endPt = summary.destinationPoint ?: cleanedRoute.lastOrNull()
        if (endPt != null) {
            val arrivedMarker = Marker(map).apply {
                position = GeoPoint(endPt.lat, endPt.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = summary.destinationName?.takeIf { it.isNotBlank() } ?: "Arrived"
                icon = RouteOverviewMarkerDrawables.createDestinationPinDrawable(context)
                setInfoWindow(null)
            }
            arrivalOverlays.add(arrivedMarker)
        }

        // 3. Compact upright pins strictly for radar hits, reported traps, and hazards encountered on this trip
        summary.encounterPins.forEach { pin ->
            val iconDrawable = when (pin.kind) {
                TripEncounterKind.RADAR_HIT -> getOrCreateRadarHitPinDrawable(context)
                TripEncounterKind.REPORTED_TRAP -> WzSabreMarkerDrawables.createMarkerDrawable(
                    context = context,
                    alertType = SabreAlertType.POLICE,
                    sizeDp = ENCOUNTER_PIN_SIZE_DP,
                    dimmed = false
                )
                TripEncounterKind.HAZARD -> WzSabreMarkerDrawables.createHazardBadgeDrawable(
                    context = context,
                    sizeDp = ENCOUNTER_PIN_SIZE_DP,
                    dimmed = false
                )
            }
            val marker = Marker(map).apply {
                position = GeoPoint(pin.lat, pin.lng)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                isFlat = false
                rotation = ProximityRingStyle.ICON_ROTATE_DEG
                title = pin.label
                icon = iconDrawable
                setInfoWindow(null)
            }
            arrivalOverlays.add(marker)
        }

        arrivalOverlays.forEach { map.overlays.add(it) }
        return true
    }

    /**
     * Smoothly eases the map camera over ~800ms to North-up (`bearing = 0`, `tilt = 0`),
     * fitting the entire driven route bounding box above the expanded End-of-Trip Summary card.
     */
    fun animateNorthUpFullRouteCamera(
        map: MapView,
        target: AsymmetricCameraTarget,
        animate: Boolean = true,
        durationMs: Long = CAMERA_ANIMATION_DURATION_MS,
        onOrientationApplied: (Float) -> Unit = {}
    ) {
        cancelCameraAnimation()
        if (!animate || durationMs <= 0L) {
            map.setMapOrientation(0f)
            onOrientationApplied(0f)
            map.controller.setZoom(target.zoom)
            map.controller.setCenter(target.center)
            map.invalidate()
            return
        }

        val startCenter = map.mapCenter
        val startLat = startCenter.latitude
        val startLng = startCenter.longitude
        val startZoom = map.zoomLevelDouble
        val startOrientation = map.mapOrientation
        val orientDelta = shortestAngleDeltaDeg(startOrientation, 0f)

        val endLat = target.center.latitude
        val endLng = target.center.longitude
        val endZoom = target.zoom

        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = DecelerateInterpolator(2.2f)
            addUpdateListener { anim ->
                val t = (anim.animatedValue as? Float ?: 1f).coerceIn(0f, 1f)
                val curOrient = if (t >= 0.999f) 0f else startOrientation + orientDelta * t
                val curZoom = startZoom + (endZoom - startZoom) * t
                val curLat = startLat + (endLat - startLat) * t
                val curLng = startLng + (endLng - startLng) * t
                map.setMapOrientation(curOrient)
                onOrientationApplied(curOrient)
                map.controller.setZoom(curZoom)
                map.controller.setCenter(GeoPoint(curLat, curLng))
                map.invalidate()
            }
        }
        cameraAnimator = animator
        animator.start()
    }

    fun cancelCameraAnimation() {
        cameraAnimator?.cancel()
        cameraAnimator = null
    }

    fun clearArrivalOverlays(map: MapView?) {
        if (map != null && arrivalOverlays.isNotEmpty()) {
            map.overlays.removeAll(arrivalOverlays)
        }
        arrivalOverlays.clear()
        lastRenderedSignature = null
    }

    fun reset(map: MapView? = null) {
        cancelCameraAnimation()
        clearArrivalOverlays(map)
        radarPinDrawableCache = null
        cachedRawRoutePointsRef = null
        cachedRawRoutePointsSize = -1
        cachedCleanedRoutePoints = null
    }

    private fun buildSignature(summary: TripSummary, cleanedRoute: List<LatLngPoint>): Int {
        var h = summary.id.hashCode()
        h = 31 * h + cleanedRoute.size
        cleanedRoute.firstOrNull()?.let { h = 31 * h + it.hashCode() }
        cleanedRoute.lastOrNull()?.let { h = 31 * h + it.hashCode() }
        h = 31 * h + summary.encounterPins.hashCode()
        h = 31 * h + (summary.originPoint?.hashCode() ?: 0)
        h = 31 * h + (summary.destinationPoint?.hashCode() ?: 0)
        return h
    }

    /**
     * Compact upright radar encounter pin: `#0F172A` dark circular badge with `1.5dp` `#EF4444`
     * crimson border and clean concentric RF emission arcs.
     */
    private fun getOrCreateRadarHitPinDrawable(context: Context): Drawable {
        radarPinDrawableCache?.let { return it }
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val sizePx = (ENCOUNTER_PIN_SIZE_DP * density).roundToInt().coerceAtLeast(28)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = sizePx / 2f
        val cy = sizePx / 2f
        val strokePx = 1.5f * density
        val radius = (sizePx * 0.5f) - strokePx

        // Dark slate circular badge fill (#0F172A)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // High-contrast crimson border (#EF4444)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = strokePx
        }
        canvas.drawCircle(cx, cy, radius, borderPaint)

        // Concentric radar arcs + center emitter dot
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(248, 113, 113)
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeCap = Paint.Cap.ROUND
        }
        val outerR = radius * 0.62f
        val innerR = radius * 0.36f
        val outerRect = RectF(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        val innerRect = RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        canvas.drawArc(outerRect, -135f, 90f, false, arcPaint)
        canvas.drawArc(innerRect, -135f, 90f, false, arcPaint)
        canvas.drawArc(outerRect, 45f, 90f, false, arcPaint)
        canvas.drawArc(innerRect, 45f, 90f, false, arcPaint)

        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(239, 68, 68)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius * 0.17f, dotPaint)

        return BitmapDrawable(context.resources, bmp).also { radarPinDrawableCache = it }
    }
}
