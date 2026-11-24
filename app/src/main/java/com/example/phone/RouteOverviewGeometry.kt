package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.sabre.AheadFilter
import com.example.service.NavigatorHolder
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.RouteDestination
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure bounding box in decimal degrees used to auto-fit the phone overview map
 * around the active route, all alternative routes, and start/destination pins.
 */
data class OverviewGeoBounds(
    val north: Double,
    val south: Double,
    val east: Double,
    val west: Double
) {
    /**
     * Expands the bounding box with extra asymmetric margins (e.g., top space for the floating
     * search bar and breathing room around alternative route callout pills).
     */
    fun paddedForOverview(
        topFraction: Double = 0.24,
        bottomFraction: Double = 0.14,
        horizontalFraction: Double = 0.14
    ): OverviewGeoBounds {
        val latSpan = (north - south).coerceAtLeast(MIN_SPAN_DEG)
        val lngSpan = (east - west).coerceAtLeast(MIN_SPAN_DEG)
        val padNorth = latSpan * topFraction.coerceAtLeast(0.0)
        val padSouth = latSpan * bottomFraction.coerceAtLeast(0.0)
        val padHoriz = lngSpan * horizontalFraction.coerceAtLeast(0.0)
        return OverviewGeoBounds(
            north = (north + padNorth).coerceAtMost(85.0),
            south = (south - padSouth).coerceAtLeast(-85.0),
            east = (east + padHoriz).coerceAtMost(180.0),
            west = (west - padHoriz).coerceAtLeast(-180.0)
        )
    }

    companion object {
        const val MIN_SPAN_DEG: Double = 0.004
    }
}

/**
 * Display model for a tappable time-delta callout pill placed along an alternative route.
 */
data class RouteDeltaPillModel(
    val text: String,
    val deltaMinutes: Int,
    val totalMinutes: Int,
    val isFaster: Boolean,
    val isSameEta: Boolean
)

/**
 * Pure geometry and formatting utilities for the high-level phone route overview map.
 */
object RouteOverviewGeometry {

    private const val MIN_INTERIOR_FRACTION = 0.18
    private const val MAX_INTERIOR_FRACTION = 0.82
    private const val MAX_CANDIDATE_SAMPLES = 36
    private const val COLLISION_RADIUS_METERS = 450.0

    /**
     * Computes a bounding box that encompasses every point across [routes] (primary + alternatives),
     * [fallbackRoutePoints], [origin], and [destination].
     */
    fun computeCombinedBounds(
        routes: List<OpenRoutePlan>,
        fallbackRoutePoints: List<LatLngPoint>,
        origin: LatLngPoint?,
        destination: RouteDestination?
    ): OverviewGeoBounds? {
        var north = -Double.MAX_VALUE
        var south = Double.MAX_VALUE
        var east = -Double.MAX_VALUE
        var west = Double.MAX_VALUE
        var count = 0

        fun include(lat: Double, lng: Double) {
            if (!lat.isFinite() || !lng.isFinite()) return
            if (lat == 0.0 && lng == 0.0) return
            north = max(north, lat)
            south = min(south, lat)
            east = max(east, lng)
            west = min(west, lng)
            count++
        }

        routes.forEach { plan ->
            plan.points.forEach { pt -> include(pt.lat, pt.lng) }
        }
        if (routes.isEmpty()) {
            fallbackRoutePoints.forEach { pt -> include(pt.lat, pt.lng) }
        }
        origin?.let { include(it.lat, it.lng) }
        destination?.let { include(it.lat, it.lng) }

        if (count == 0) return null

        val latSpan = north - south
        val lngSpan = east - west
        val halfMin = OverviewGeoBounds.MIN_SPAN_DEG * 0.5
        if (latSpan < OverviewGeoBounds.MIN_SPAN_DEG) {
            val midLat = (north + south) * 0.5
            north = (midLat + halfMin).coerceAtMost(85.0)
            south = (midLat - halfMin).coerceAtLeast(-85.0)
        }
        if (lngSpan < OverviewGeoBounds.MIN_SPAN_DEG) {
            val midLng = (east + west) * 0.5
            east = (midLng + halfMin).coerceAtMost(180.0)
            west = (midLng - halfMin).coerceAtLeast(-180.0)
        }
        return OverviewGeoBounds(north = north, south = south, east = east, west = west)
    }

    /**
     * Formats a concise, glanceable time-delta callout pill label comparing an alternative route's
     * duration against the currently selected active route.
     *
     * Examples:
     * - `+4 min (32 min)`
     * - `Same ETA (28 min)`
     * - `-3 min faster (25 min)`
     */
    fun formatAlternativeDeltaPill(
        altDurationSeconds: Int,
        activeDurationSeconds: Int
    ): RouteDeltaPillModel {
        val totalMin = ((altDurationSeconds.coerceAtLeast(1) + 30) / 60).coerceAtLeast(1)
        val activeMin = ((activeDurationSeconds.coerceAtLeast(1) + 30) / 60).coerceAtLeast(1)
        val deltaMin = totalMin - activeMin
        val label = when {
            deltaMin == 0 -> "Same ETA ($totalMin min)"
            deltaMin < 0 -> "$deltaMin min faster ($totalMin min)"
            else -> "+$deltaMin min ($totalMin min)"
        }
        return RouteDeltaPillModel(
            text = label,
            deltaMinutes = deltaMin,
            totalMinutes = totalMin,
            isFaster = deltaMin < 0,
            isSameEta = deltaMin == 0
        )
    }

    /**
     * Selects the interior coordinate along [alternativePoints] that diverges furthest from
     * [activePoints] while avoiding proximity collisions with already-placed [existingCalloutPoints].
     */
    fun findDivergentCalloutPoint(
        alternativePoints: List<LatLngPoint>,
        activePoints: List<LatLngPoint>,
        existingCalloutPoints: List<LatLngPoint> = emptyList()
    ): LatLngPoint? {
        if (alternativePoints.isEmpty()) return null
        if (alternativePoints.size <= 2) return alternativePoints[alternativePoints.size / 2]

        val startIdx = (alternativePoints.lastIndex * MIN_INTERIOR_FRACTION).roundToInt()
            .coerceIn(1, alternativePoints.lastIndex - 1)
        val endIdx = (alternativePoints.lastIndex * MAX_INTERIOR_FRACTION).roundToInt()
            .coerceIn(startIdx, alternativePoints.lastIndex - 1)
        val span = (endIdx - startIdx).coerceAtLeast(1)
        val stride = max(1, span / MAX_CANDIDATE_SAMPLES)

        var bestPoint = alternativePoints[(startIdx + endIdx) / 2]
        var bestScore = -Double.MAX_VALUE

        var i = startIdx
        while (i <= endIdx) {
            val candidate = alternativePoints[i]
            val distFromActive = if (activePoints.isNotEmpty()) {
                NavigatorHolder.computeDistanceToPolylineMeters(candidate, activePoints)
            } else {
                0.0
            }
            // Gently prefer points closer to the middle of the corridor when separation is similar
            val normalizedPos = (i - startIdx).toDouble() / span.toDouble()
            val centerBias = 1.0 - kotlin.math.abs(normalizedPos - 0.5) * 0.25
            var score = distFromActive * centerBias

            // Penalize candidates that would visually collide with another alternative's callout pill
            if (existingCalloutPoints.isNotEmpty()) {
                val nearestPillDist = existingCalloutPoints.minOf {
                    AheadFilter.haversineMeters(candidate, it)
                }
                if (nearestPillDist < COLLISION_RADIUS_METERS) {
                    score -= (COLLISION_RADIUS_METERS - nearestPillDist) * 4.0
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestPoint = candidate
            }
            i += stride
        }
        return bestPoint
    }
}

/**
 * Generates crisp, cached vector-painted map drawables for the phone route overview:
 * - Start origin pin (emerald beacon)
 * - Destination teardrop pin (crimson marker)
 * - Tappable alternative-route time-delta callout pills
 */
object RouteOverviewMarkerDrawables {

    private const val MAX_PILL_CACHE = 24
    private val pillBitmapCache = LinkedHashMap<String, Bitmap>(MAX_PILL_CACHE, 0.75f, true)

    fun createStartPinBitmap(density: Float): Bitmap {
        val d = density.coerceAtLeast(1f)
        val size = (30f * d).roundToInt().coerceIn(30, 128)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = size * 0.5f
        val cy = size * 0.5f

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(68, 0, 230, 118)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.46f, haloPaint)

        val shadowRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 8, 13, 24)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.34f, shadowRingPaint)

        val whiteRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.29f, whiteRingPaint)

        val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, size * 0.20f, corePaint)

        return bmp
    }

    fun createStartPinDrawable(context: Context): Drawable {
        val d = context.resources.displayMetrics.density
        return BitmapDrawable(context.resources, createStartPinBitmap(d))
    }

    fun createDestinationPinBitmap(density: Float): Bitmap {
        val d = density.coerceAtLeast(1f)
        val width = (34f * d).roundToInt().coerceIn(34, 144)
        val height = (44f * d).roundToInt().coerceIn(44, 186)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val cx = width * 0.5f
        val headRadius = width * 0.36f
        val headCy = headRadius + (3f * d)
        val tipY = height - (2f * d)

        // Soft ground shadow ellipse under pin tip
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawOval(
            RectF(cx - width * 0.22f, tipY - 3.5f * d, cx + width * 0.22f, tipY + 1.5f * d),
            shadowPaint
        )

        val pinPath = Path().apply {
            moveTo(cx, tipY)
            cubicTo(
                cx - headRadius * 1.15f, headCy + headRadius * 0.9f,
                cx - headRadius * 1.15f, headCy - headRadius * 0.25f,
                cx, headCy - headRadius
            )
            cubicTo(
                cx + headRadius * 1.15f, headCy - headRadius * 0.25f,
                cx + headRadius * 1.15f, headCy + headRadius * 0.9f,
                cx, tipY
            )
            close()
        }

        val outerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = (2.4f * d).coerceAtLeast(2f)
            strokeJoin = Paint.Join.ROUND
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 59, 92)
            style = Paint.Style.FILL
        }
        canvas.drawPath(pinPath, fillPaint)
        canvas.drawPath(pinPath, outerStrokePaint)

        val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, headCy - headRadius * 0.05f, headRadius * 0.36f, centerDotPaint)

        return bmp
    }

    fun createDestinationPinDrawable(context: Context): Drawable {
        val d = context.resources.displayMetrics.density
        return BitmapDrawable(context.resources, createDestinationPinBitmap(d))
    }

    fun createDeltaCalloutPillBitmap(
        pill: RouteDeltaPillModel,
        isDarkMap: Boolean,
        density: Float
    ): Bitmap {
        val d = density.coerceAtLeast(1f)
        val cacheKey = "${pill.text}|$isDarkMap|${(d * 10f).roundToInt()}"
        synchronized(pillBitmapCache) {
            pillBitmapCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12.5f * d
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            color = when {
                pill.isFaster -> if (isDarkMap) Color.rgb(0, 230, 118) else Color.rgb(0, 128, 64)
                pill.isSameEta -> if (isDarkMap) Color.rgb(226, 236, 248) else Color.rgb(15, 23, 42)
                else -> if (isDarkMap) Color.rgb(255, 200, 87) else Color.rgb(146, 64, 14)
            }
        }
        val textWidth = textPaint.measureText(pill.text)
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        val hPad = 12f * d
        val vPad = 7f * d
        val pillW = (textWidth + hPad * 2f).coerceAtLeast(78f * d)
        val pillH = (textHeight + vPad * 2f).coerceAtLeast(30f * d)

        // Include subtle outer tap/shadow margin so total bitmap meets ergonomic >= 48dp tap target
        val marginX = 6f * d
        val marginY = max(6f * d, (48f * d - pillH) * 0.5f)
        val totalW = (pillW + marginX * 2f).roundToInt().coerceAtLeast(64)
        val totalH = (pillH + marginY * 2f).roundToInt().coerceAtLeast((48f * d).roundToInt())

        val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val pillLeft = (totalW - pillW) * 0.5f
        val pillTop = (totalH - pillH) * 0.5f
        val pillRect = RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
        val cornerRadius = pillH * 0.5f

        // Drop shadow
        val shadowRect = RectF(pillRect).apply { offset(0f, 2f * d) }
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (isDarkMap) 150 else 85, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

        // Capsule background
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDarkMap) {
                Color.argb(242, 13, 21, 36)
            } else {
                Color.argb(248, 255, 255, 255)
            }
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)

        // Crisp accent border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                pill.isFaster -> Color.rgb(0, 230, 118)
                pill.isSameEta -> if (isDarkMap) Color.argb(210, 148, 163, 184) else Color.argb(210, 100, 116, 139)
                else -> if (isDarkMap) Color.argb(220, 255, 179, 0) else Color.argb(220, 217, 119, 6)
            }
            style = Paint.Style.STROKE
            strokeWidth = (1.6f * d).coerceAtLeast(1.5f)
        }
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, borderPaint)

        val textX = pillRect.centerX() - textWidth * 0.5f
        val textBaselineY = pillRect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(pill.text, textX, textBaselineY, textPaint)

        synchronized(pillBitmapCache) {
            pillBitmapCache[cacheKey] = bmp
            while (pillBitmapCache.size > MAX_PILL_CACHE) {
                val eldestKey = pillBitmapCache.keys.firstOrNull() ?: break
                pillBitmapCache.remove(eldestKey)
            }
        }
        return bmp
    }

    fun createDeltaCalloutPillDrawable(
        context: Context,
        pill: RouteDeltaPillModel,
        isDarkMap: Boolean
    ): Drawable {
        val d = context.resources.displayMetrics.density
        return BitmapDrawable(context.resources, createDeltaCalloutPillBitmap(pill, isDarkMap, d))
    }
}
