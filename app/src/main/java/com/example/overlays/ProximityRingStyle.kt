package com.example.overlays

import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import com.example.sabre.AheadFilter
import com.example.sabre.RouteProjectionCache
import com.example.service.VoiceAlertPolicy
import com.example.state.LatLngPoint
import org.osmdroid.views.overlay.Polygon

/**
 * Shared map overlay visual constants and spatial helpers for Phase 3 map legibility:
 * - Concentric proximity & geofence rings: hollow 1dp, 25%-opacity dashed neutral slate (#94A3B8)
 *   with zero interior fill so cyan route polylines and thermal heatmaps stand out cleanly.
 * - Viewport-locked symbol alignment metadata (`viewport`, `0f`) for labels and hazard markers.
 * - 36dp screen-space exclusion radius around the blue Mustang Mach-E avatar.
 * - Auto-dismiss check for passed hazards more than 150 ft behind the vehicle.
 */
object ProximityRingStyle {

    const val TEXT_ROTATION_ALIGNMENT: String = "viewport"
    const val ICON_ROTATION_ALIGNMENT: String = "viewport"
    const val ICON_ROTATE_DEG: Float = 0f

    const val AVATAR_EXCLUSION_RADIUS_DP: Float = 36f
    const val PASSED_HAZARD_DISMISS_FEET: Double = 150.0
    const val PASSED_HAZARD_DISMISS_METERS: Double = PASSED_HAZARD_DISMISS_FEET * 0.3048 // 45.72 m
    private const val PASSED_BEARING_DELTA_DEG: Double = 100.0
    private const val ROUTE_CORRIDOR_LATERAL_MAX_METERS: Double = 90.0

    /** Thin 1dp stroke width for concentric proximity and geofence rings. */
    const val RING_STROKE_WIDTH_DP: Float = 1f

    /** Neutral slate #94A3B8 at 25% opacity (alpha = 64 / 255). */
    val RING_STROKE_ARGB: Int = 0x4094A3B8

    /** Strictly hollow interior fill (0% alpha) so rings never compete with thermal heatmap clouds. */
    val RING_FILL_ARGB: Int = Color.TRANSPARENT

    /**
     * Configures an OSMDroid circular [Polygon] as a hollow 1dp, 25%-opacity dashed #94A3B8 ring
     * with zero interior fill.
     */
    fun applyDashedProximityRingStyle(polygon: Polygon, density: Float) {
        val safeDensity = density.coerceAtLeast(1f)
        polygon.outlinePaint.apply {
            isAntiAlias = true
            style = Paint.Style.STROKE
            color = RING_STROKE_ARGB
            strokeWidth = RING_STROKE_WIDTH_DP * safeDensity
            pathEffect = DashPathEffect(
                floatArrayOf(6f * safeDensity, 5f * safeDensity),
                0f
            )
        }
        polygon.fillPaint.apply {
            isAntiAlias = false
            style = Paint.Style.FILL
            color = RING_FILL_ARGB
            alpha = 0
        }
    }

    /**
     * Returns true once the vehicle has passed more than [thresholdFeet] (default 150 ft)
     * beyond the event coordinate — using signed along-route progress when on an active route,
     * and heading-relative bearing check (`delta > 100°` and distance `> 150 ft`) otherwise.
     */
    fun isEventPassedBeyondFeet(
        eventLat: Double,
        eventLng: Double,
        carPoint: LatLngPoint?,
        carHeadingDeg: Double?,
        routePoints: List<LatLngPoint> = emptyList(),
        thresholdFeet: Double = PASSED_HAZARD_DISMISS_FEET,
        routeProjection: RouteProjectionCache? = null,
        eventKey: String? = null
    ): Boolean {
        if (carPoint == null || !eventLat.isFinite() || !eventLng.isFinite()) return false
        val thresholdMeters = thresholdFeet.coerceAtLeast(0.0) * 0.3048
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
                if (eventLateralMeters <= ROUTE_CORRIDOR_LATERAL_MAX_METERS &&
                    aheadMeters < -thresholdMeters
                ) {
                    return true
                }
            }
        }

        if (carHeadingDeg == null || !carHeadingDeg.isFinite()) return false
        val distMeters = AheadFilter.haversineMeters(carPoint, eventPt)
        if (distMeters <= thresholdMeters) return false
        val bearingToEvent = VoiceAlertPolicy.initialBearingDegrees(
            carPoint.lat,
            carPoint.lng,
            eventLat,
            eventLng
        )
        val deltaDeg = VoiceAlertPolicy.angularDeltaDegrees(carHeadingDeg, bearingToEvent)
        return deltaDeg > PASSED_BEARING_DELTA_DEG
    }
}
