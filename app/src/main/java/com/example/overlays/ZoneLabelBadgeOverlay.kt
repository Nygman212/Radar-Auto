package com.example.overlays

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.HeatmapAlertGroup
import com.example.heatmap.HeatmapSpatialCluster
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compact, high-contrast upright pill badge [Overlay] anchored directly at the center of each
 * RF radar heatmap blob, WzSabre trap heatmap zone, and cyan/amber geofence lockout ring.
 *
 * Counter-rotates each pill by `-mapView.mapOrientation` so labels stay crisp and horizontal
 * in heading-up orientation across both Android Auto and Phone maps without cluttering the view.
 */
class ZoneLabelBadgeOverlay(
    private val density: Float = 1.5f
) : Overlay() {

    enum class BadgeStyle(val strokeArgb: Int, val dotArgb: Int, val textArgb: Int) {
        RADAR_HIGH_THREAT(
            strokeArgb = Color.rgb(255, 59, 92),
            dotArgb = Color.rgb(255, 59, 92),
            textArgb = Color.rgb(255, 232, 237)
        ),
        RADAR_MEDIUM_THREAT(
            strokeArgb = Color.rgb(255, 184, 0),
            dotArgb = Color.rgb(255, 184, 0),
            textArgb = Color.rgb(255, 248, 225)
        ),
        RADAR_STANDARD(
            strokeArgb = Color.rgb(0, 229, 255),
            dotArgb = Color.rgb(0, 229, 255),
            textArgb = Color.rgb(224, 247, 250)
        ),
        SABRE_POLICE(
            strokeArgb = Color.rgb(192, 132, 252),
            dotArgb = Color.rgb(255, 59, 92),
            textArgb = Color.rgb(245, 235, 255)
        ),
        SABRE_CAMERA(
            strokeArgb = Color.rgb(255, 184, 0),
            dotArgb = Color.rgb(255, 184, 0),
            textArgb = Color.rgb(255, 248, 225)
        ),
        SABRE_HAZARD(
            strokeArgb = Color.rgb(56, 189, 248),
            dotArgb = Color.rgb(56, 189, 248),
            textArgb = Color.rgb(224, 242, 254)
        ),
        GEOFENCE_LOCKOUT(
            strokeArgb = Color.rgb(0, 229, 255),
            dotArgb = Color.rgb(0, 229, 255),
            textArgb = Color.rgb(207, 250, 254)
        )
    }

    data class ZoneBadge(
        val id: String,
        val lat: Double,
        val lng: Double,
        val label: String,
        val style: BadgeStyle,
        val priority: Int = 0,
        val autoDismissWhenPassed: Boolean = false,
        val isHistoricalCluster: Boolean = true
    )

    @Volatile
    private var badges: List<ZoneBadge> = emptyList()

    @Volatile
    private var exclusionRects: List<RectF> = emptyList()

    @Volatile
    private var vehicleAvatarPoint: LatLngPoint? = null

    @Volatile
    private var vehicleHeadingDeg: Double? = null

    @Volatile
    private var activeRoutePoints: List<LatLngPoint> = emptyList()

    @Volatile
    private var avatarExclusionRadiusDp: Float = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP

    @Volatile
    private var verticalAnchorOffsetDp: Float = 0f

    private val screenPt = Point()
    private val avatarScreenPt = Point()
    private val scratchGeoPoint = GeoPoint(0.0, 0.0)
    private val occupiedRectPool = Array(MAX_ONSCREEN_BADGES + 4) { RectF() }
    private var occupiedCount: Int = 0
    private val scratchPillBounds = RectF()
    private val scratchCheckRect = RectF()
    private val scratchDrawRect = RectF()
    private val scratchCandidatePhysYs = FloatArray(2)
    private val scratchFontMetrics = Paint.FontMetrics()

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 10, 16, 28)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.35f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 9.5f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }

    fun updateBadges(newBadges: List<ZoneBadge>): Boolean {
        val sorted = newBadges.sortedWith(
            compareByDescending<ZoneBadge> { it.priority }
                .thenBy { it.id }
        )
        if (badges == sorted) return false
        badges = sorted
        return true
    }

    fun currentBadges(): List<ZoneBadge> = badges

    /**
     * Updates dynamic screen-space exclusion bounding boxes (e.g., rendered bottom-left,
     * bottom-right, and top HUD cards) so map pills never render underneath floating UI widgets.
     */
    fun updateExclusionRects(rects: List<RectF>): Boolean {
        val sanitized = rects
            .filter { !it.isEmpty && it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }
            .map { RectF(it) }
        if (exclusionRects == sanitized) return false
        exclusionRects = sanitized
        return true
    }

    fun currentExclusionRects(): List<RectF> = exclusionRects

    /**
     * Offsets drawn pills vertically (in dp) relative to each badge's geo-coordinate anchor.
     * On the Alert Heatmap when cluster count circles are visible, pinning pills cleanly below
     * the circle prevents count badges (e.g. "2") from overlapping MRCD or LOCKOUT pills.
     */
    fun updateVerticalAnchorOffsetDp(offsetDp: Float): Boolean {
        val sanitized = if (offsetDp.isFinite()) offsetDp else 0f
        if (verticalAnchorOffsetDp == sanitized) return false
        verticalAnchorOffsetDp = sanitized
        return true
    }

    fun currentVerticalAnchorOffsetDp(): Float = verticalAnchorOffsetDp

    internal fun lastDrawnBadgeBounds(): List<RectF> =
        List(occupiedCount) { idx -> RectF(occupiedRectPool[idx]) }

    /**
     * Updates the live vehicle location/heading/route context so zone pills:
     * 1) Respect a 36dp radius exclusion halo around the Mustang Mach-E avatar, and
     * 2) Auto-dismiss passed hazard geofence pills (`• HAZARD`) once >150 ft past the coordinate.
     */
    fun updateVehicleContext(
        location: LatLngPoint?,
        headingDeg: Double? = null,
        routePoints: List<LatLngPoint> = emptyList(),
        avatarExclusionRadiusDp: Float = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
    ) {
        vehicleAvatarPoint = location
        vehicleHeadingDeg = headingDeg
        activeRoutePoints = routePoints
        this.avatarExclusionRadiusDp = avatarExclusionRadiusDp.coerceAtLeast(0f)
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || !isEnabled) return
        val snapshot = badges
        if (snapshot.isEmpty()) return

        val projection = mapView.projection ?: return
        val mapOrientationDeg = mapView.mapOrientation
        val counterRotation = -mapOrientationDeg + ICON_ROTATE_DEG
        val viewW = mapView.width.toFloat()
        val viewH = mapView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return

        val isRotated = abs(mapOrientationDeg) > 0.05f
        val centerX = viewW * 0.5f
        val centerY = viewH * 0.5f
        val orientRad = Math.toRadians(mapOrientationDeg.toDouble())
        val cosOrient = if (isRotated) cos(orientRad).toFloat() else 1f
        val sinOrient = if (isRotated) sin(orientRad).toFloat() else 0f

        val margin = 20f * density
        val collisionPad = 4f * density
        val verticalAnchorOffsetPx = verticalAnchorOffsetDp * density
        val hudExclusions = exclusionRects
        val carPt = vehicleAvatarPoint
        val carHeading = vehicleHeadingDeg
        val routePts = activeRoutePoints
        val avatarRadiusPx = avatarExclusionRadiusDp * density
        val hasAvatarExclusion = carPt != null &&
            carPt.lat.isFinite() &&
            carPt.lng.isFinite() &&
            avatarRadiusPx > 0f
        var avatarPhysX = 0f
        var avatarPhysY = 0f
        if (hasAvatarExclusion && carPt != null) {
            scratchGeoPoint.setCoords(carPt.lat, carPt.lng)
            projection.toPixels(scratchGeoPoint, avatarScreenPt)
            val aux = avatarScreenPt.x.toFloat()
            val auy = avatarScreenPt.y.toFloat()
            if (isRotated) {
                val dx = aux - centerX
                val dy = auy - centerY
                avatarPhysX = centerX + dx * cosOrient - dy * sinOrient
                avatarPhysY = centerY + dx * sinOrient + dy * cosOrient
            } else {
                avatarPhysX = aux
                avatarPhysY = auy
            }
        }

        occupiedCount = 0
        var drawn = 0

        for (bIdx in 0 until snapshot.size) {
            val badge = snapshot[bIdx]
            if (drawn >= MAX_ONSCREEN_BADGES) break
            if (!badge.lat.isFinite() || !badge.lng.isFinite()) continue
            if (badge.autoDismissWhenPassed &&
                ProximityRingStyle.isEventPassedBeyondFeet(
                    eventLat = badge.lat,
                    eventLng = badge.lng,
                    carPoint = carPt,
                    carHeadingDeg = carHeading,
                    routePoints = routePts,
                    thresholdFeet = ProximityRingStyle.PASSED_HAZARD_DISMISS_FEET
                )
            ) {
                continue
            }
            scratchGeoPoint.setCoords(badge.lat, badge.lng)
            projection.toPixels(scratchGeoPoint, screenPt)
            val ux = screenPt.x.toFloat()
            val uy = screenPt.y.toFloat()

            // Transform unrotated canvas projection into physical screen space around the map center
            // so HUD card exclusion rects, viewport clipping, and pill collisions match Heading-Up rendering.
            val physX: Float
            val physY: Float
            if (isRotated) {
                val dx = ux - centerX
                val dy = uy - centerY
                physX = centerX + dx * cosOrient - dy * sinOrient
                physY = centerY + dx * sinOrient + dy * cosOrient
            } else {
                physX = ux
                physY = uy
            }

            val basePhysY = physY + verticalAnchorOffsetPx
            if (physX < -margin || physX > viewW + margin || basePhysY < -margin || basePhysY > viewH + margin) {
                continue
            }

            val textW = textPaint.measureText(badge.label)
            val dotRadius = 2.6f * density
            val padH = 6.5f * density
            val dotGap = 4.2f * density
            val pillW = padH + dotRadius * 2f + dotGap + textW + padH
            val pillH = 16.5f * density
            val halfW = pillW * 0.5f
            val halfH = pillH * 0.5f

            // Try primary position cleanly below count circle; if co-located with another pill
            // (e.g. MRCD + LOCKOUT at same cluster), step down one row in physical screen space.
            scratchCandidatePhysYs[0] = basePhysY
            scratchCandidatePhysYs[1] = basePhysY + pillH + collisionPad
            var resolvedPhysY = Float.NaN
            for (candIdx in 0 until 2) {
                val candPhysY = scratchCandidatePhysYs[candIdx]
                scratchPillBounds.set(
                    physX - halfW,
                    candPhysY - halfH,
                    physX + halfW,
                    candPhysY + halfH
                )
                if (overlapsAnyRect(hudExclusions, scratchPillBounds)) continue
                if (hasAvatarExclusion && TomTomVectorLabelOverlay.rectIntersectsCircle(
                        rect = scratchPillBounds,
                        cx = avatarPhysX,
                        cy = avatarPhysY,
                        radiusPx = avatarRadiusPx
                    )
                ) {
                    continue
                }
                scratchCheckRect.set(
                    physX - halfW - collisionPad,
                    candPhysY - halfH - collisionPad,
                    physX + halfW + collisionPad,
                    candPhysY + halfH + collisionPad
                )
                if (overlapsAnyOccupied(scratchCheckRect)) continue
                resolvedPhysY = candPhysY
                break
            }
            if (resolvedPhysY.isNaN()) continue
            if (occupiedCount < occupiedRectPool.size) {
                occupiedRectPool[occupiedCount++].set(scratchCheckRect)
            }

            // Map physical vertical offset back into unrotated canvas coordinates so the pill
            // lands at (physX, resolvedPhysY) after OSMDroid's mapOrientation canvas rotation.
            val dyPhys = resolvedPhysY - physY
            val drawX = if (isRotated) ux + dyPhys * sinOrient else ux
            val drawY = if (isRotated) uy + dyPhys * cosOrient else uy + dyPhys

            canvas.save()
            canvas.translate(drawX, drawY)
            if (abs(counterRotationDeg(counterRotation)) > 0.05f) {
                canvas.rotate(counterRotation)
            }

            scratchDrawRect.set(-halfW, -halfH, halfW, halfH)
            val cornerRadius = halfH
            if (badge.isHistoricalCluster) {
                bgPaint.color = HISTORICAL_PILL_BG_ARGB
                borderPaint.strokeWidth = 1.05f * density
                borderPaint.color = muteHistoricalColor(badge.style.strokeArgb, alpha = HISTORICAL_BORDER_ALPHA, blendToSlate = 0.38f)
                dotPaint.color = muteHistoricalColor(badge.style.dotArgb, alpha = HISTORICAL_DOT_ALPHA, blendToSlate = 0.32f)
                textPaint.color = muteHistoricalColor(badge.style.textArgb, alpha = HISTORICAL_TEXT_ALPHA, blendToSlate = 0.28f)
            } else {
                bgPaint.color = LIVE_LOCKOUT_PILL_BG_ARGB
                borderPaint.strokeWidth = 1.35f * density
                borderPaint.color = badge.style.strokeArgb
                dotPaint.color = badge.style.dotArgb
                textPaint.color = badge.style.textArgb
            }
            canvas.drawRoundRect(scratchDrawRect, cornerRadius, cornerRadius, bgPaint)
            canvas.drawRoundRect(scratchDrawRect, cornerRadius, cornerRadius, borderPaint)

            val dotRadiusDraw = if (badge.isHistoricalCluster) dotRadius * 0.88f else dotRadius
            val dotCx = -halfW + padH + dotRadius
            canvas.drawCircle(dotCx, 0f, dotRadiusDraw, dotPaint)

            textPaint.getFontMetrics(scratchFontMetrics)
            val baselineY = -(scratchFontMetrics.ascent + scratchFontMetrics.descent) * 0.5f
            val textX = dotCx + dotRadius + dotGap
            canvas.drawText(badge.label, textX, baselineY, textPaint)

            canvas.restore()
            drawn++
        }
    }

    private fun counterRotationDeg(deg: Float): Float = deg

    private fun overlapsAnyOccupied(rect: RectF): Boolean {
        for (i in 0 until occupiedCount) {
            if (RectF.intersects(occupiedRectPool[i], rect)) return true
        }
        return false
    }

    private fun overlapsAnyRect(rects: List<RectF>, target: RectF): Boolean {
        for (i in rects.indices) {
            if (RectF.intersects(rects[i], target)) return true
        }
        return false
    }

    companion object {
        const val TEXT_ROTATION_ALIGNMENT: String = ProximityRingStyle.TEXT_ROTATION_ALIGNMENT
        const val ICON_ROTATION_ALIGNMENT: String = ProximityRingStyle.ICON_ROTATION_ALIGNMENT
        const val ICON_ROTATE_DEG: Float = ProximityRingStyle.ICON_ROTATE_DEG
        private const val MAX_ONSCREEN_BADGES = 36

        /** Step 9.9.5b-2: Dimmer/muted history pill styling so historical heatmap clusters never look like live cruisers when W 0. */
        val HISTORICAL_PILL_BG_ARGB: Int = Color.argb(168, 15, 23, 42)
        val LIVE_LOCKOUT_PILL_BG_ARGB: Int = Color.argb(232, 10, 16, 28)
        const val HISTORICAL_BORDER_ALPHA: Int = 142
        const val HISTORICAL_DOT_ALPHA: Int = 156
        const val HISTORICAL_TEXT_ALPHA: Int = 194

        fun muteHistoricalColor(
            baseArgb: Int,
            alpha: Int,
            blendToSlate: Float = 0.32f
        ): Int {
            val t = blendToSlate.coerceIn(0f, 1f)
            val r = (Color.red(baseArgb) * (1f - t) + 148f * t).toInt().coerceIn(0, 255)
            val g = (Color.green(baseArgb) * (1f - t) + 163f * t).toInt().coerceIn(0, 255)
            val b = (Color.blue(baseArgb) * (1f - t) + 184f * t).toInt().coerceIn(0, 255)
            return Color.argb(alpha.coerceIn(0, 255), r, g, b)
        }

        /**
         * Formats a concise pill label for an RF radar heatmap cluster (e.g., `Ka 34.7`, `K`, `MRCD`, `LASER`).
         */
        fun formatRadarBandBadge(band: RadarBand, frequencyGhz: Double?): String {
            return when (band) {
                RadarBand.KA -> {
                    val freq = frequencyGhz?.takeIf { it.isFinite() && it in 33.0..36.5 }
                    if (freq != null) String.format(Locale.US, "Ka %.1f", freq) else "Ka"
                }
                RadarBand.K -> "K"
                RadarBand.MRCD -> "MRCD"
                RadarBand.GATSO -> "GATSO"
                RadarBand.LASER -> "LASER"
                RadarBand.POP -> "POP"
                RadarBand.X -> "X"
                RadarBand.UNKNOWN -> "RADAR"
            }
        }

        fun styleForRadarBand(band: RadarBand): BadgeStyle = when (band) {
            RadarBand.LASER, RadarBand.KA -> BadgeStyle.RADAR_HIGH_THREAT
            RadarBand.MRCD, RadarBand.GATSO, RadarBand.POP -> BadgeStyle.RADAR_MEDIUM_THREAT
            RadarBand.K, RadarBand.X, RadarBand.UNKNOWN -> BadgeStyle.RADAR_STANDARD
        }

        fun formatSabreAlertBadge(type: SabreAlertType): String = when (type) {
            SabreAlertType.POLICE -> "POLICE"
            SabreAlertType.SPEED_TRAP -> "POLICE"
            SabreAlertType.CAMERA -> "CAM"
            SabreAlertType.ACCIDENT -> "CRASH"
            SabreAlertType.CONSTRUCTION -> "WORK"
            SabreAlertType.WEATHER -> "WEATHER"
            SabreAlertType.HAZARD, SabreAlertType.OTHER -> "HAZARD"
        }

        fun styleForSabreAlert(type: SabreAlertType): BadgeStyle = when (type) {
            SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> BadgeStyle.SABRE_POLICE
            SabreAlertType.CAMERA -> BadgeStyle.SABRE_CAMERA
            else -> BadgeStyle.SABRE_HAZARD
        }

        fun isHazardAlertType(type: SabreAlertType): Boolean = when (type) {
            SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP, SabreAlertType.CAMERA -> false
            else -> true
        }

        fun formatLockoutZoneBadge(zone: AutoMuteZoneEntity): String {
            val band = zone.resolvedRadarBand()
            return when (band) {
                RadarBand.MRCD -> "LOCKOUT · MRCD"
                RadarBand.K -> "LOCKOUT"
                RadarBand.X -> "LOCKOUT · X"
                else -> "LOCKOUT"
            }
        }

        fun fromRadarCluster(cluster: HeatMapCluster): ZoneBadge {
            val priority = when (cluster.dominantBand) {
                RadarBand.LASER -> 95
                RadarBand.KA -> 90
                RadarBand.MRCD, RadarBand.POP -> 75
                else -> 60
            } + cluster.encounterCount.coerceAtMost(10)
            return ZoneBadge(
                id = "rf_${cluster.id}",
                lat = cluster.centerLat,
                lng = cluster.centerLng,
                label = formatRadarBandBadge(cluster.dominantBand, cluster.dominantFrequencyGhz),
                style = styleForRadarBand(cluster.dominantBand),
                priority = priority
            )
        }

        fun fromSpatialCluster(cluster: HeatmapSpatialCluster): ZoneBadge {
            val topFreq = cluster.signatures
                .firstOrNull { it.band == cluster.dominantBand && it.frequencyGhz != null }
                ?.frequencyGhz
                ?: cluster.signatures.firstNotNullOfOrNull { it.frequencyGhz }
            val priority = when (cluster.dominantBand) {
                RadarBand.LASER -> 95
                RadarBand.KA -> 90
                RadarBand.MRCD, RadarBand.POP -> 75
                else -> 60
            } + cluster.totalSessionCount.coerceAtMost(10)
            return ZoneBadge(
                id = "spatial_${cluster.id}",
                lat = cluster.centerLat,
                lng = cluster.centerLng,
                label = formatRadarBandBadge(cluster.dominantBand, topFreq),
                style = styleForRadarBand(cluster.dominantBand),
                priority = priority
            )
        }

        fun fromSabreZone(zone: SabreHeatZone): ZoneBadge {
            val priority = when (zone.dominantType) {
                SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> 88
                SabreAlertType.CAMERA -> 74
                else -> 58
            } + zone.totalReports.coerceAtMost(10)
            return ZoneBadge(
                id = "sabre_${zone.id}",
                lat = zone.centerLat,
                lng = zone.centerLng,
                label = formatSabreAlertBadge(zone.dominantType),
                style = styleForSabreAlert(zone.dominantType),
                priority = priority,
                autoDismissWhenPassed = isHazardAlertType(zone.dominantType)
            )
        }

        fun fromSabreGroup(group: HeatmapAlertGroup): ZoneBadge {
            val type = group.sabreType ?: SabreAlertType.POLICE
            return ZoneBadge(
                id = "sabre_grp_${group.id}",
                lat = group.centerLat,
                lng = group.centerLng,
                label = formatSabreAlertBadge(type),
                style = styleForSabreAlert(type),
                priority = 84 + group.hitCount.coerceAtMost(10)
            )
        }

        fun fromLockoutZone(zone: AutoMuteZoneEntity): ZoneBadge {
            return ZoneBadge(
                id = "lockout_${zone.id}",
                lat = zone.lat,
                lng = zone.lng,
                label = formatLockoutZoneBadge(zone),
                style = BadgeStyle.GEOFENCE_LOCKOUT,
                priority = 70,
                isHistoricalCluster = false
            )
        }
    }
}
