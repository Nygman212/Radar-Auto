package com.example.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.sabre.AheadFilter
import com.example.sabre.RouteProjectionCache
import com.example.service.VoiceAlertPolicy
import com.example.state.LatLngPoint
import com.example.state.RoadControlType
import com.example.state.SabreAlertType
import com.example.state.TrafficCameraType
import com.example.state.VehicleProfile
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders cached, high-contrast map-pinned markers for WzSabre alerts and traffic cameras shared
 * across both Android Auto active driving maps and the phone route overview map:
 * - **Police / Speed Trap**: Police siren (`🚨`) beacon badge with glowing red/blue dome, flare rays & `#0F172A` dark outer contrast halo
 * - **Silent / Hazard Alerts**: High-visibility amber Warning Triangle (`⚠️`) marker with bold `!` & `#0F172A` dark outer contrast halo
 * - **Dismissed Waze Alerts**: Desaturated muted slate/gray badge (`DISMISSED_MARKER_ALPHA = 0.48f`) pinned upright until passed (`> 150 ft`) or expired
 * - **Traffic Cameras**: High-contrast camera lens badge with `#0F172A` dark outer contrast stroke/halo
 * - **Road Controls (0.5 mi)**: Compact, low-clutter Stop Sign octagon and Traffic Light 3-lens signal markers rendered below threat markers
 * - **Per-Vehicle Scale**: Base `22dp` at `1.0x` multiplied by the active vehicle's `hazardIconScale` (`1.0x`–`4.0x`, default `2.0x` = `44dp`)
 * - **Passed-Event Smooth Fade & Culling**: Fades smoothly from `50 ft` to `150 ft` behind the vehicle and culls at `> 150 ft` behind
 */
object WzSabreMarkerDrawables {

    enum class MarkerVisualKind {
        POLICE_SIREN,
        WARNING_TRIANGLE
    }

    private data class CacheKey(
        val kind: MarkerVisualKind,
        val sizePx: Int,
        val borderPx: Int,
        val dimmed: Boolean,
        val dismissed: Boolean
    )

    private data class CameraCacheKey(
        val cameraType: TrafficCameraType,
        val sizePx: Int,
        val dimmed: Boolean,
        val mrcdVerified: Boolean = false
    )

    private data class RoadControlCacheKey(
        val controlType: RoadControlType,
        val sizePx: Int,
        val isLearned: Boolean
    )

    private const val MAX_CACHE_ENTRIES = 64
    private val bitmapCache = LinkedHashMap<CacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)
    private val cameraBitmapCache = LinkedHashMap<CameraCacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)
    private val roadControlBitmapCache = LinkedHashMap<RoadControlCacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    const val ICON_ROTATION_ALIGNMENT: String = ProximityRingStyle.ICON_ROTATION_ALIGNMENT
    const val ICON_ROTATE_DEG: Float = ProximityRingStyle.ICON_ROTATE_DEG

    /** Base 1.0x marker size in dp (`22dp` at `1.0x`, `44dp` at default `2.0x`, `88dp` at `4.0x`). */
    const val BASE_MARKER_SIZE_DP: Float = 22f
    const val BASE_ROAD_CONTROL_SIZE_DP: Float = 15f
    const val MIN_HAZARD_ICON_SCALE: Float = VehicleProfile.MIN_HAZARD_ICON_SCALE
    const val MAX_HAZARD_ICON_SCALE: Float = VehicleProfile.MAX_HAZARD_ICON_SCALE
    const val DEFAULT_HAZARD_ICON_SCALE: Float = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE

    const val DEFAULT_MARKER_SIZE_DP: Float = 44f
    const val INLINE_HAZARD_MARKER_SIZE_DP: Float = 42f
    const val OFF_CORRIDOR_MARKER_SIZE_DP: Float = 36f
    const val OFF_CORRIDOR_SCALE_FACTOR: Float = OFF_CORRIDOR_MARKER_SIZE_DP / DEFAULT_MARKER_SIZE_DP
    const val InlineHazardScaleFactor: Float = INLINE_HAZARD_MARKER_SIZE_DP / DEFAULT_MARKER_SIZE_DP
    const val HAZARD_BADGE_BORDER_DP: Float = 2.5f

    /** Reduced opacity multiplier applied to user-dismissed Waze map pins while they remain ahead. */
    const val DISMISSED_MARKER_ALPHA: Float = 0.48f

    /** Crisp dark outer contrast stroke/halo (`#0F172A`) for separation over satellite tiles and heatmap blobs. */
    const val OUTER_CONTRAST_HALO_COLOR_ARGB: Int = 0xFF0F172A.toInt()

    /** High-contrast Radar Amber (`#F59E0B`) & Electric Cyan (`#00E5FF`) RF verification ring accents. */
    const val MRCD_VERIFIED_RING_AMBER_ARGB: Int = 0xFFF59E0B.toInt()
    const val MRCD_VERIFIED_RING_CYAN_ARGB: Int = 0xFF00E5FF.toInt()

    /** Smooth behind-vehicle fade window (`50 ft` -> `150 ft` behind) and full culling threshold (`> 150 ft`). */
    const val PASSED_FADE_START_FEET: Double = 50.0
    const val PASSED_CULL_FEET: Double = ProximityRingStyle.PASSED_HAZARD_DISMISS_FEET // 150.0 ft
    private const val FEET_TO_METERS: Double = 0.3048
    private const val PASSED_BEARING_DELTA_DEG: Double = 100.0
    private const val ROUTE_CORRIDOR_LATERAL_MAX_METERS: Double = 90.0

    fun normalizeHazardIconScale(scale: Float): Float =
        VehicleProfile.normalizeHazardIconScale(scale)

    fun visualKindFor(type: SabreAlertType): MarkerVisualKind = when (type) {
        SabreAlertType.POLICE,
        SabreAlertType.SPEED_TRAP -> MarkerVisualKind.POLICE_SIREN
        else -> MarkerVisualKind.WARNING_TRIANGLE
    }

    /**
     * Multiplies the `22dp` (`1.0x`) base marker size by the active vehicle's [hazardIconScale]
     * (`1.0x`–`4.0x`, default `2.0x` = `44dp`), applying a subtle proportional reduction
     * (`~0.82x`, `36dp` at `2.0x`) for off-corridor markers so on-route threats stay dominant.
     */
    fun recommendedSizeDpFor(
        type: SabreAlertType,
        offCorridor: Boolean = false,
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE
    ): Float {
        val clampedScale = normalizeHazardIconScale(hazardIconScale)
        val scaledOnRouteDp = BASE_MARKER_SIZE_DP * clampedScale
        return if (offCorridor) {
            scaledOnRouteDp * OFF_CORRIDOR_SCALE_FACTOR
        } else {
            scaledOnRouteDp
        }
    }

    fun recommendedInlineHazardSizeDp(
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE,
        offCorridor: Boolean = false
    ): Float {
        val clampedScale = normalizeHazardIconScale(hazardIconScale)
        val scaledBaseDp = BASE_MARKER_SIZE_DP * clampedScale
        return if (offCorridor) {
            scaledBaseDp * OFF_CORRIDOR_SCALE_FACTOR
        } else {
            scaledBaseDp
        }
    }

    fun recommendedCameraSizeDp(
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE,
        offCorridor: Boolean = false
    ): Float {
        val clampedScale = normalizeHazardIconScale(hazardIconScale)
        val scaledBaseDp = BASE_MARKER_SIZE_DP * clampedScale
        return if (offCorridor) {
            scaledBaseDp * OFF_CORRIDOR_SCALE_FACTOR
        } else {
            scaledBaseDp
        }
    }

    fun recommendedCameraSizePx(
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE,
        density: Float = 1.5f,
        offCorridor: Boolean = false
    ): Int {
        val safeDensity = density.coerceAtLeast(1f)
        val sizeDp = recommendedCameraSizeDp(hazardIconScale = hazardIconScale, offCorridor = offCorridor)
        return (sizeDp * safeDensity).roundToInt().coerceIn(18, 360)
    }

    /**
     * Compact road-control marker size (`26dp` at default `2.0x` scale, clamped gently so traffic
     * lights and stop signs stay subordinate to active radar/police/hazard markers).
     */
    fun recommendedRoadControlSizeDp(
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE
    ): Float {
        val clampedScale = normalizeHazardIconScale(hazardIconScale).coerceIn(1.0f, 2.5f)
        return (BASE_ROAD_CONTROL_SIZE_DP * (0.65f + 0.35f * clampedScale)).coerceIn(18f, 34f)
    }

    fun recommendedRoadControlSizePx(
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE,
        density: Float = 1.5f
    ): Int {
        val safeDensity = density.coerceAtLeast(1f)
        val sizeDp = recommendedRoadControlSizeDp(hazardIconScale)
        return (sizeDp * safeDensity).roundToInt().coerceIn(16, 160)
    }

    /**
     * Computes how many feet behind the vehicle an event lies along the active route corridor
     * (when `routePoints.size >= 2` and within `90m` lateral corridor) or behind the vehicle's
     * current heading cone (`deltaDeg > 100°`). Returns `0.0` when the event is ahead or stationary without heading.
     */
    fun computePassedBehindDistanceFeet(
        eventLat: Double,
        eventLng: Double,
        carPoint: LatLngPoint?,
        carHeadingDeg: Double?,
        routePoints: List<LatLngPoint> = emptyList(),
        routeProjection: RouteProjectionCache? = null,
        eventKey: String? = null
    ): Double {
        if (carPoint == null || !eventLat.isFinite() || !eventLng.isFinite()) return 0.0
        val eventPt = LatLngPoint(eventLat, eventLng)

        if (routePoints.size >= 2 || (routeProjection != null && routeProjection.route.size >= 2)) {
            val signed = AheadFilter.signedRouteAheadMeters(
                carPt = carPoint,
                targetPt = eventPt,
                route = routePoints,
                routeProjection = routeProjection,
                targetKey = eventKey
            )
            if (signed != null) {
                val (aheadMeters, eventLateralMeters) = signed
                if (eventLateralMeters <= ROUTE_CORRIDOR_LATERAL_MAX_METERS) {
                    return if (aheadMeters < 0.0) (-aheadMeters / FEET_TO_METERS) else 0.0
                }
            }
        }

        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return 0.0
        val distMeters = AheadFilter.haversineMeters(carPoint, eventPt)
        if (distMeters <= 0.0) return 0.0
        val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
            carPoint.lat,
            carPoint.lng,
            eventLat,
            eventLng
        )
        val deltaDeg = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToEvent)
        return if (deltaDeg > PASSED_BEARING_DELTA_DEG) {
            distMeters / FEET_TO_METERS
        } else {
            0.0
        }
    }

    /**
     * Smoothly fades passed markers from `100%` of [baseAlpha] at `50 ft` behind down to `0%` at
     * `150 ft` behind, returning `0f` once the vehicle is `> 150 ft` past the event coordinate.
     */
    fun computePassedEventOpacity(
        eventLat: Double,
        eventLng: Double,
        carPoint: LatLngPoint?,
        carHeadingDeg: Double?,
        routePoints: List<LatLngPoint> = emptyList(),
        baseAlpha: Float = 1.0f,
        routeProjection: RouteProjectionCache? = null,
        eventKey: String? = null
    ): Float {
        val clampedBase = baseAlpha.coerceIn(0f, 1f)
        val behindFeet = computePassedBehindDistanceFeet(
            eventLat = eventLat,
            eventLng = eventLng,
            carPoint = carPoint,
            carHeadingDeg = carHeadingDeg,
            routePoints = routePoints,
            routeProjection = routeProjection,
            eventKey = eventKey
        )
        if (behindFeet > PASSED_CULL_FEET) return 0f
        if (behindFeet <= PASSED_FADE_START_FEET) return clampedBase
        val progress = ((behindFeet - PASSED_FADE_START_FEET) / (PASSED_CULL_FEET - PASSED_FADE_START_FEET))
            .toFloat()
            .coerceIn(0f, 1f)
        return (clampedBase * (1f - progress)).coerceIn(0f, 1f)
    }

    /**
     * Returns true once the vehicle is `> 150 ft` past the event coordinate so trailing markers
     * and hazard geofence pills are culled completely.
     */
    fun isEventCulledAfterPassing(
        eventLat: Double,
        eventLng: Double,
        carPoint: LatLngPoint?,
        carHeadingDeg: Double?,
        routePoints: List<LatLngPoint> = emptyList(),
        routeProjection: RouteProjectionCache? = null,
        eventKey: String? = null
    ): Boolean {
        if (carPoint == null || !eventLat.isFinite() || !eventLng.isFinite()) return false
        val thresholdMeters = PASSED_CULL_FEET.coerceAtLeast(0.0) * FEET_TO_METERS
        val eventPt = LatLngPoint(eventLat, eventLng)

        var onRouteCorridor = false
        if (routePoints.size >= 2 || (routeProjection != null && routeProjection.route.size >= 2)) {
            val signed = AheadFilter.signedRouteAheadMeters(
                carPt = carPoint,
                targetPt = eventPt,
                route = routePoints,
                routeProjection = routeProjection,
                targetKey = eventKey
            )
            if (signed != null) {
                val (aheadMeters, eventLateralMeters) = signed
                if (eventLateralMeters <= ROUTE_CORRIDOR_LATERAL_MAX_METERS) {
                    onRouteCorridor = true
                    if (aheadMeters < -thresholdMeters ||
                        (aheadMeters < 0.0 && (-aheadMeters / FEET_TO_METERS) > PASSED_CULL_FEET)
                    ) {
                        return true
                    }
                }
            }
        }

        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return false
        val distMeters = AheadFilter.haversineMeters(carPoint, eventPt)
        val distExceedsCull = if (onRouteCorridor) {
            distMeters > thresholdMeters
        } else {
            distMeters > thresholdMeters || (distMeters / FEET_TO_METERS) > PASSED_CULL_FEET
        }
        if (!distExceedsCull) return false
        val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
            carPoint.lat,
            carPoint.lng,
            eventLat,
            eventLng
        )
        val deltaDeg = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToEvent)
        return deltaDeg > PASSED_BEARING_DELTA_DEG
    }

    fun createMarkerDrawable(
        context: Context,
        alertType: SabreAlertType,
        sizeDp: Float = recommendedSizeDpFor(alertType),
        dimmed: Boolean = false,
        hazardIconScale: Float? = null,
        dismissed: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val effectiveSizeDp = if (hazardIconScale != null) {
            recommendedSizeDpFor(type = alertType, offCorridor = dimmed, hazardIconScale = hazardIconScale)
        } else {
            sizeDp
        }
        val sizePx = (effectiveSizeDp * density).roundToInt().coerceIn(18, 360)
        val borderPx = ((HAZARD_BADGE_BORDER_DP * (effectiveSizeDp / DEFAULT_MARKER_SIZE_DP).coerceIn(0.65f, 2.0f)) * density)
            .roundToInt()
            .coerceAtLeast(2)
        val kind = visualKindFor(alertType)
        val bmp = createBitmap(kind, sizePx, dimmed, borderPx, dismissed = dismissed)
        return BitmapDrawable(context.resources, bmp)
    }

    fun createHazardBadgeDrawable(
        context: Context,
        sizeDp: Float = INLINE_HAZARD_MARKER_SIZE_DP,
        dimmed: Boolean = false,
        hazardIconScale: Float? = null,
        dismissed: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val effectiveSizeDp = if (hazardIconScale != null) {
            recommendedInlineHazardSizeDp(hazardIconScale = hazardIconScale, offCorridor = dimmed)
        } else {
            sizeDp
        }
        val sizePx = (effectiveSizeDp * density).roundToInt().coerceIn(18, 360)
        val borderPx = ((HAZARD_BADGE_BORDER_DP * (effectiveSizeDp / DEFAULT_MARKER_SIZE_DP).coerceIn(0.65f, 2.0f)) * density)
            .roundToInt()
            .coerceAtLeast(2)
        val bmp = createBitmap(MarkerVisualKind.WARNING_TRIANGLE, sizePx, dimmed, borderPx, dismissed = dismissed)
        return BitmapDrawable(context.resources, bmp)
    }

    fun createCameraMarkerDrawable(
        context: Context,
        cameraType: TrafficCameraType,
        sizeDp: Float = recommendedCameraSizeDp(DEFAULT_HAZARD_ICON_SCALE),
        dimmed: Boolean = false,
        hazardIconScale: Float? = null,
        mrcdVerified: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val effectiveSizeDp = if (hazardIconScale != null) {
            recommendedCameraSizeDp(hazardIconScale = hazardIconScale, offCorridor = dimmed)
        } else {
            sizeDp
        }
        val sizePx = (effectiveSizeDp * density).roundToInt().coerceIn(18, 360)
        val bmp = createCameraBitmap(
            cameraType = cameraType,
            sizePx = sizePx,
            dimmed = dimmed,
            mrcdVerified = mrcdVerified
        )
        return BitmapDrawable(context.resources, bmp)
    }

    fun createRoadControlMarkerDrawable(
        context: Context,
        controlType: RoadControlType,
        hazardIconScale: Float = DEFAULT_HAZARD_ICON_SCALE,
        isLearned: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val sizePx = recommendedRoadControlSizePx(hazardIconScale = hazardIconScale, density = density)
        val bmp = createRoadControlBitmap(controlType = controlType, sizePx = sizePx, isLearned = isLearned)
        return BitmapDrawable(context.resources, bmp)
    }

    fun createRoadControlBitmap(
        controlType: RoadControlType,
        sizePx: Int,
        isLearned: Boolean = false
    ): Bitmap {
        val safeSize = sizePx.coerceIn(16, 160)
        val key = RoadControlCacheKey(controlType, safeSize, isLearned)
        synchronized(roadControlBitmapCache) {
            roadControlBitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rendered = renderRoadControlMarkerBitmap(controlType, safeSize, isLearned)
        synchronized(roadControlBitmapCache) {
            roadControlBitmapCache[key] = rendered
            while (roadControlBitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldest = roadControlBitmapCache.keys.firstOrNull() ?: break
                roadControlBitmapCache.remove(eldest)
            }
        }
        return rendered
    }

    fun createCameraBitmap(
        cameraType: TrafficCameraType,
        sizePx: Int,
        dimmed: Boolean = false,
        mrcdVerified: Boolean = false
    ): Bitmap {
        val safeSize = sizePx.coerceIn(18, 360)
        val key = CameraCacheKey(cameraType, safeSize, dimmed, mrcdVerified)
        synchronized(cameraBitmapCache) {
            cameraBitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rendered = renderCameraMarkerBitmap(cameraType, safeSize, dimmed, mrcdVerified)
        synchronized(cameraBitmapCache) {
            cameraBitmapCache[key] = rendered
            while (cameraBitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldest = cameraBitmapCache.keys.firstOrNull() ?: break
                cameraBitmapCache.remove(eldest)
            }
        }
        return rendered
    }

    fun createBitmap(
        kind: MarkerVisualKind,
        sizePx: Int,
        dimmed: Boolean = false,
        borderPx: Int = 3,
        dismissed: Boolean = false
    ): Bitmap {
        val safeSize = sizePx.coerceIn(18, 360)
        val safeBorder = borderPx.coerceIn(2, 18)
        val key = CacheKey(kind, safeSize, safeBorder, dimmed, dismissed)
        synchronized(bitmapCache) {
            bitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rendered = when (kind) {
            MarkerVisualKind.POLICE_SIREN -> renderPoliceSirenBitmap(safeSize, dimmed, dismissed)
            MarkerVisualKind.WARNING_TRIANGLE -> renderWarningTriangleBitmap(safeSize, safeBorder, dimmed, dismissed)
        }
        synchronized(bitmapCache) {
            bitmapCache[key] = rendered
            while (bitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldest = bitmapCache.keys.firstOrNull() ?: break
                bitmapCache.remove(eldest)
            }
        }
        return rendered
    }

    fun clearCache() {
        synchronized(bitmapCache) {
            bitmapCache.clear()
        }
        synchronized(cameraBitmapCache) {
            cameraBitmapCache.clear()
        }
        synchronized(roadControlBitmapCache) {
            roadControlBitmapCache.clear()
        }
    }

    private fun renderPoliceSirenBitmap(size: Int, dimmed: Boolean, dismissed: Boolean = false): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f
        val alphaScale = when {
            dismissed -> 0.72f
            dimmed -> 0.55f
            else -> 1.0f
        }

        // Crisp dark outer contrast stroke/halo (#0F172A) so markers stand out against satellite tiles & heatmaps
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((210 * alphaScale).roundToInt(), 15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + s * 0.02f, s * 0.475f, shadowPaint)

        val outerDarkHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42) // #0F172A
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.075f).coerceAtLeast(2.2f)
        }
        canvas.drawCircle(cx, cy, s * 0.452f, outerDarkHalo)

        val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((244 * alphaScale).roundToInt(), 51, 65, 85) // Muted slate #334155
            } else {
                Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42) // #0F172A
            }
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, s * 0.425f, badgeFill)

        val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((220 * alphaScale).roundToInt(), 148, 163, 184) // Muted slate rim #94A3B8
            } else {
                Color.argb((252 * alphaScale).roundToInt(), 255, 255, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.062f).coerceAtLeast(2.0f)
        }
        canvas.drawCircle(cx, cy, s * 0.405f, badgeRim)

        // Radiating emergency flare rays around the siren dome (desaturated slate when dismissed)
        val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((185 * alphaScale).roundToInt(), 148, 163, 184)
            } else {
                Color.argb((230 * alphaScale).roundToInt(), 253, 224, 71)
            }
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.045f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(cx, s * 0.14f, cx, s * 0.23f, rayPaint)
        canvas.drawLine(s * 0.20f, s * 0.25f, s * 0.28f, s * 0.32f, rayPaint)
        canvas.drawLine(s * 0.80f, s * 0.25f, s * 0.72f, s * 0.32f, rayPaint)

        // Dual-tone red/blue police siren dome (desaturated slate-gray gradient when dismissed)
        val domeRect = RectF(s * 0.27f, s * 0.31f, s * 0.73f, s * 0.76f)
        val domePath = Path().apply {
            addArc(domeRect, 180f, 180f)
            lineTo(s * 0.73f, s * 0.67f)
            lineTo(s * 0.27f, s * 0.67f)
            close()
        }
        val domeColors = if (dismissed) {
            intArrayOf(
                Color.argb((240 * alphaScale).roundToInt(), 100, 116, 139),
                Color.argb((240 * alphaScale).roundToInt(), 148, 163, 184),
                Color.argb((240 * alphaScale).roundToInt(), 71, 85, 105)
            )
        } else {
            intArrayOf(
                Color.argb((255 * alphaScale).roundToInt(), 239, 68, 68),
                Color.argb((255 * alphaScale).roundToInt(), 255, 110, 120),
                Color.argb((255 * alphaScale).roundToInt(), 59, 130, 246)
            )
        }
        val domePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                s * 0.27f, s * 0.50f,
                s * 0.73f, s * 0.50f,
                domeColors,
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(domePath, domePaint)

        // Glossy specular highlight on the siren dome
        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((210 * alphaScale).roundToInt(), 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.045f).coerceAtLeast(1.4f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(s * 0.38f, s * 0.42f, s * 0.45f, s * 0.37f, highlightPaint)

        // Metallic siren base bar
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 203, 213, 225)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(s * 0.22f, s * 0.66f, s * 0.78f, s * 0.76f),
            s * 0.04f,
            s * 0.04f,
            basePaint
        )
        return bmp
    }

    /**
     * Renders an inline hazard warning triangle inside a high-contrast dark circular badge
     * (`#0F172A` outer contrast halo/stroke + crisp white rim + `#F59E0B` amber inner ring,
     * or desaturated slate/gray when [dismissed] is true) so it stands out sharply at highway
     * speeds over satellite imagery and heatmap overlays.
     */
    private fun renderWarningTriangleBitmap(
        size: Int,
        borderPx: Int,
        dimmed: Boolean,
        dismissed: Boolean = false
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f
        val alphaScale = when {
            dismissed -> 0.72f
            dimmed -> 0.55f
            else -> 1.0f
        }
        val strokeW = borderPx.toFloat().coerceAtMost(s * 0.11f)
        val badgeRadius = (s * 0.435f) - strokeW * 0.45f

        // Crisp #0F172A dark outer contrast halo/stroke for separation over satellite tiles & heatmap blobs
        val outerHaloFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((220 * alphaScale).roundToInt(), 15, 23, 42) // #0F172A
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + s * 0.015f, badgeRadius + strokeW * 0.85f, outerHaloFillPaint)

        val outerDarkHaloStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42) // #0F172A
            style = Paint.Style.STROKE
            strokeWidth = (strokeW * 0.9f).coerceAtLeast(2.2f)
        }
        canvas.drawCircle(cx, cy, badgeRadius + strokeW * 0.65f, outerDarkHaloStrokePaint)

        // Crisp white inner contrast rim (#FFFFFF, muted #94A3B8 when dismissed)
        val outerWhiteRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((220 * alphaScale).roundToInt(), 148, 163, 184)
            } else {
                Color.argb((248 * alphaScale).roundToInt(), 255, 255, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = (strokeW * 0.68f).coerceAtLeast(1.8f)
        }
        canvas.drawCircle(cx, cy, badgeRadius + strokeW * 0.25f, outerWhiteRimPaint)

        // High-contrast #0F172A obsidian circular badge fill (#334155 slate when dismissed)
        val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((244 * alphaScale).roundToInt(), 51, 65, 85)
            } else {
                Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42)
            }
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, badgeRadius, badgeFillPaint)

        // #F59E0B amber inner perimeter ring (#64748B muted slate when dismissed)
        val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((235 * alphaScale).roundToInt(), 100, 116, 139)
            } else {
                Color.argb((255 * alphaScale).roundToInt(), 245, 158, 11)
            }
            style = Paint.Style.STROKE
            strokeWidth = (strokeW * 0.75f).coerceAtLeast(1.6f)
        }
        canvas.drawCircle(cx, cy, badgeRadius - strokeW * 0.25f, badgeBorderPaint)

        // Crisp centered warning triangle inside the circular badge
        val triangle = Path().apply {
            moveTo(cx, s * 0.22f)
            lineTo(s * 0.77f, s * 0.72f)
            lineTo(s * 0.23f, s * 0.72f)
            close()
        }
        val triangleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((235 * alphaScale).roundToInt(), 100, 116, 139)
            } else {
                Color.argb((255 * alphaScale).roundToInt(), 245, 158, 11)
            }
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.055f).coerceAtLeast(1.6f)
            strokeJoin = Paint.Join.ROUND
        }
        val triangleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (dismissed) {
                Color.argb((235 * alphaScale).roundToInt(), 148, 163, 184)
            } else {
                Color.argb((255 * alphaScale).roundToInt(), 250, 204, 21)
            }
            style = Paint.Style.FILL
        }
        canvas.drawPath(triangle, triangleStrokePaint)
        canvas.drawPath(triangle, triangleFillPaint)

        // High-contrast dark #0F172A exclamation mark (!)
        val exclPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 15, 23, 42)
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = (s * 0.068f).coerceAtLeast(1.8f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(cx, s * 0.37f, cx, s * 0.54f, exclPaint)
        exclPaint.style = Paint.Style.FILL
        canvas.drawCircle(cx, s * 0.635f, (s * 0.042f).coerceAtLeast(1.4f), exclPaint)

        return bmp
    }

    /**
     * Renders a scaled upright traffic camera marker with a crisp `#0F172A` dark outer contrast
     * stroke/halo, white inner border, vivid camera type fill, and centered camera lens glyph.
     * When [mrcdVerified] is `true`, surrounds the camera badge with a segmented Radar Amber
     * (`#F59E0B`) / Electric Cyan (`#00E5FF`) RF verification ring framed inside a `#0F172A`
     * dark contrast halo for instant recognition against unverified static cameras.
     */
    private fun renderCameraMarkerBitmap(
        cameraType: TrafficCameraType,
        size: Int,
        dimmed: Boolean,
        mrcdVerified: Boolean = false
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f
        val alphaScale = if (dimmed) 0.58f else 1.0f

        val accentFill = when (cameraType) {
            TrafficCameraType.SPEED_CAMERA -> Color.argb((252 * alphaScale).roundToInt(), 168, 85, 247)
            TrafficCameraType.RED_LIGHT_CAMERA -> Color.argb((252 * alphaScale).roundToInt(), 239, 68, 68)
            TrafficCameraType.COMBINED -> Color.argb((252 * alphaScale).roundToInt(), 245, 158, 11)
        }

        // #0F172A dark outer contrast halo/stroke
        val outerHaloRadius = if (mrcdVerified) s * 0.492f else s * 0.465f
        val outerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42) // #0F172A
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, outerHaloRadius, outerHaloPaint)

        if (mrcdVerified) {
            // Segmented Radar Amber (#F59E0B) / Electric Cyan (#00E5FF) RF verification arcs
            // framed inside the #0F172A outer & inner dark contrast halo.
            val ringRadius = s * 0.438f
            val ringOval = RectF(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius)
            val arcStrokeWidth = (s * 0.072f).coerceAtLeast(1.8f)

            val amberArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((255 * alphaScale).roundToInt(), 245, 158, 11) // #F59E0B
                style = Paint.Style.STROKE
                strokeWidth = arcStrokeWidth
                strokeCap = Paint.Cap.ROUND
            }
            val cyanArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((255 * alphaScale).roundToInt(), 0, 229, 255) // #00E5FF
                style = Paint.Style.STROKE
                strokeWidth = arcStrokeWidth
                strokeCap = Paint.Cap.ROUND
            }

            canvas.drawArc(ringOval, 202f, 56f, false, amberArcPaint)
            canvas.drawArc(ringOval, 22f, 56f, false, amberArcPaint)
            canvas.drawArc(ringOval, 292f, 56f, false, cyanArcPaint)
            canvas.drawArc(ringOval, 112f, 56f, false, cyanArcPaint)
        }

        val whiteRimRadius = if (mrcdVerified) s * 0.335f else s * 0.395f
        val whiteRimStroke = if (mrcdVerified) {
            (s * 0.052f).coerceAtLeast(1.5f)
        } else {
            (s * 0.06f).coerceAtLeast(1.6f)
        }
        val fillRadius = if (mrcdVerified) s * 0.308f else s * 0.365f
        val lensOuterRadius = if (mrcdVerified) s * 0.145f else s * 0.165f
        val lensCoreRadius = if (mrcdVerified) s * 0.082f else s * 0.095f

        // Crisp white inner contrast ring
        val whiteRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((250 * alphaScale).roundToInt(), 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = whiteRimStroke
        }
        canvas.drawCircle(cx, cy, whiteRimRadius, whiteRimPaint)

        // Vivid camera badge fill
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentFill
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, fillRadius, fillPaint)

        // Centered camera lens ring & dark aperture core (#0F172A)
        val lensOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((245 * alphaScale).roundToInt(), 255, 255, 255)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, lensOuterRadius, lensOuterPaint)

        val lensCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, lensCoreRadius, lensCorePaint)

        if (mrcdVerified) {
            val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((245 * alphaScale).roundToInt(), 0, 229, 255)
                style = Paint.Style.FILL
            }
            canvas.drawCircle(
                cx + s * 0.026f,
                cy - s * 0.026f,
                (s * 0.024f).coerceAtLeast(0.9f),
                glintPaint
            )
        }

        return bmp
    }

    /**
     * Renders a crisp, viewport-upright (`iconRotate = 0f`) Stop Sign octagon (clean red octagon
     * with white border, no text) or Traffic Light dark-housing vertical 3-lamp signal graphic,
     * both framed by a high-contrast dark halo for dark, light, and satellite map readability.
     */
    private fun renderRoadControlMarkerBitmap(
        controlType: RoadControlType,
        size: Int,
        isLearned: Boolean
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f

        when (controlType) {
            RoadControlType.STOP_SIGN -> {
                val haloOct = buildOctagonPath(cx, cy, s * 0.46f)
                val borderOct = buildOctagonPath(cx, cy, s * 0.405f)
                val faceOct = buildOctagonPath(cx, cy, s * 0.345f)

                val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(242, 15, 23, 42)
                    style = Paint.Style.FILL
                }
                canvas.drawPath(haloOct, haloPaint)

                val whiteBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(252, 248, 250, 252)
                    style = Paint.Style.FILL
                }
                canvas.drawPath(borderOct, whiteBorderPaint)

                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isLearned) Color.rgb(220, 38, 38) else Color.rgb(198, 32, 32)
                    style = Paint.Style.FILL
                }
                canvas.drawPath(faceOct, fillPaint)
            }

            RoadControlType.TRAFFIC_LIGHT -> {
                // Dark contrast outer halo pill shaped around the vertical signal housing
                val haloRect = RectF(s * 0.21f, s * 0.06f, s * 0.79f, s * 0.94f)
                val haloCorner = s * 0.19f
                val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(242, 10, 15, 28)
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(haloRect, haloCorner, haloCorner, haloPaint)

                val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isLearned) Color.argb(235, 226, 232, 240) else Color.argb(215, 148, 163, 184)
                    style = Paint.Style.STROKE
                    strokeWidth = (s * 0.045f).coerceAtLeast(1.2f)
                }
                val rimRect = RectF(s * 0.25f, s * 0.10f, s * 0.75f, s * 0.90f)
                canvas.drawRoundRect(rimRect, s * 0.15f, s * 0.15f, rimPaint)

                // Dark vertical 3-lamp housing
                val housingRect = RectF(s * 0.28f, s * 0.13f, s * 0.72f, s * 0.87f)
                val housingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(24, 33, 47)
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(housingRect, s * 0.12f, s * 0.12f, housingPaint)

                val lensR = (s * 0.095f).coerceAtLeast(1.8f)
                val bezelR = lensR * 1.18f
                val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(9, 13, 22)
                    style = Paint.Style.FILL
                }
                val lensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(120, 255, 255, 255)
                    style = Paint.Style.FILL
                }

                val lampYs = floatArrayOf(s * 0.275f, s * 0.50f, s * 0.725f)
                val lampColors = intArrayOf(
                    Color.rgb(239, 68, 68),   // Red
                    Color.rgb(245, 158, 11),  // Amber
                    Color.rgb(16, 185, 129)   // Green
                )
                for (idx in lampYs.indices) {
                    val ly = lampYs[idx]
                    canvas.drawCircle(cx, ly, bezelR, bezelPaint)
                    lensPaint.color = lampColors[idx]
                    canvas.drawCircle(cx, ly, lensR, lensPaint)
                    canvas.drawCircle(cx - lensR * 0.28f, ly - lensR * 0.28f, lensR * 0.26f, highlightPaint)
                }
            }
        }

        return bmp
    }

    private fun buildOctagonPath(cx: Float, cy: Float, radius: Float): Path {
        val path = Path()
        for (i in 0 until 8) {
            val angleRad = Math.toRadians(22.5 + i * 45.0)
            val x = cx + (radius * cos(angleRad)).toFloat()
            val y = cy + (radius * sin(angleRad)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }
}
