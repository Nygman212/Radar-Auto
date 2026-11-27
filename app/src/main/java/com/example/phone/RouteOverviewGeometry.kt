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
 * Display model for a tappable route callout pill placed along the selected or an alternative route.
 */
data class RouteDeltaPillModel(
    val text: String,
    val deltaMinutes: Int,
    val totalMinutes: Int,
    val isFaster: Boolean,
    val isSameEta: Boolean,
    val isSelected: Boolean = false
)

/**
 * Single-source-of-truth display entry for one route option in route selection overview.
 */
data class RouteOverviewRouteEntry(
    val routeIndex: Int,
    val routeNumber: Int,
    val canonicalMinutes: Int,
    val distanceMeters: Int,
    val isSelected: Boolean,
    val mapPill: RouteDeltaPillModel
)

/**
 * Immutable snapshot computed once from TomTom [OpenRoutePlan]s and bound identically to BOTH
 * the bottom route-selection header/buttons and every on-map route callout pill.
 */
data class RouteOverviewSnapshot(
    val selectedIndex: Int,
    val selectedEntry: RouteOverviewRouteEntry?,
    val entries: List<RouteOverviewRouteEntry>,
    val headerSummaryText: String
)

/**
 * Pure geometry and canonical ETA/pill formatting utilities shared across phone and Android Auto
 * route overview screens.
 */
object RouteOverviewGeometry {

    private const val MIN_INTERIOR_FRACTION = 0.18
    private const val MAX_INTERIOR_FRACTION = 0.82
    private const val MAX_CANDIDATE_SAMPLES = 36
    private const val COLLISION_RADIUS_METERS = 450.0
    private const val METERS_PER_MILE = 1_609.344

    /**
     * Single canonical minute conversion from TomTom's routed travel time (`totalDurationSeconds`)
     * so bottom headers, numbered route buttons, and on-map route pills never disagree.
     */
    fun canonicalDurationMinutes(durationSeconds: Int): Int {
        return ((durationSeconds.coerceAtLeast(1) + 30) / 60).coerceAtLeast(1)
    }

    fun canonicalDurationMinutes(plan: OpenRoutePlan): Int {
        return canonicalDurationMinutes(plan.totalDurationSeconds)
    }

    /**
     * Formats the total duration pill for the currently selected route (e.g., `40 min`).
     * Never emits duplicate parenthetical text like `40 min (40 min)`.
     */
    fun formatSelectedRoutePill(durationSeconds: Int): RouteDeltaPillModel {
        val totalMin = canonicalDurationMinutes(durationSeconds)
        return RouteDeltaPillModel(
            text = "$totalMin min",
            deltaMinutes = 0,
            totalMinutes = totalMin,
            isFaster = false,
            isSameEta = true,
            isSelected = true
        )
    }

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
     * duration against the currently selected active route using [canonicalDurationMinutes].
     *
     * Never appends duplicate parenthetical total times (e.g., never `42 min (42 min)`).
     * Examples:
     * - `+2 min`
     * - `-3 min`
     * - `Same`
     */
    fun formatAlternativeDeltaPill(
        altDurationSeconds: Int,
        activeDurationSeconds: Int
    ): RouteDeltaPillModel {
        val totalMin = canonicalDurationMinutes(altDurationSeconds)
        val activeMin = canonicalDurationMinutes(activeDurationSeconds)
        val deltaMin = totalMin - activeMin
        val label = when {
            deltaMin == 0 -> "Same"
            deltaMin < 0 -> "$deltaMin min"
            else -> "+$deltaMin min"
        }
        return RouteDeltaPillModel(
            text = label,
            deltaMinutes = deltaMin,
            totalMinutes = totalMin,
            isFaster = deltaMin < 0,
            isSameEta = deltaMin == 0,
            isSelected = false
        )
    }

    /**
     * Single source of truth binding both the Android Auto bottom route-selection card and
     * all on-map route callout pills to the exact same TomTom duration calculation.
     */
    fun computeRouteOverviewSnapshot(
        alternatives: List<OpenRoutePlan>,
        selectedIndex: Int
    ): RouteOverviewSnapshot {
        if (alternatives.isEmpty()) {
            return RouteOverviewSnapshot(
                selectedIndex = 0,
                selectedEntry = null,
                entries = emptyList(),
                headerSummaryText = "Calculating routes..."
            )
        }
        val clampedIdx = selectedIndex.coerceIn(0, alternatives.lastIndex)
        val activePlan = alternatives[clampedIdx]
        val entries = alternatives.mapIndexed { idx, plan ->
            val isSelected = idx == clampedIdx
            val canonicalMin = canonicalDurationMinutes(plan)
            val pill = if (isSelected) {
                formatSelectedRoutePill(plan.totalDurationSeconds)
            } else {
                formatAlternativeDeltaPill(
                    altDurationSeconds = plan.totalDurationSeconds,
                    activeDurationSeconds = activePlan.totalDurationSeconds
                )
            }
            RouteOverviewRouteEntry(
                routeIndex = idx,
                routeNumber = idx + 1,
                canonicalMinutes = canonicalMin,
                distanceMeters = plan.totalDistanceMeters,
                isSelected = isSelected,
                mapPill = pill
            )
        }
        val selectedEntry = entries[clampedIdx]
        val miles = (selectedEntry.distanceMeters / METERS_PER_MILE).coerceAtLeast(0.1)
        val distStr = String.format(java.util.Locale.US, "%.1f mi", miles)
        val headerSummary = "${selectedEntry.canonicalMinutes} min • $distStr"
        return RouteOverviewSnapshot(
            selectedIndex = clampedIdx,
            selectedEntry = selectedEntry,
            entries = entries,
            headerSummaryText = headerSummary
        )
    }

    /**
     * Selects a clear interior coordinate along the currently selected route for its total-time
     * pill, preferring midpoint visibility while steering away from [existingCalloutPoints].
     */
    fun findSelectedRouteCalloutPoint(
        activePoints: List<LatLngPoint>,
        existingCalloutPoints: List<LatLngPoint> = emptyList()
    ): LatLngPoint? {
        if (activePoints.isEmpty()) return null
        if (activePoints.size <= 2) return activePoints[activePoints.size / 2]

        val startIdx = (activePoints.lastIndex * 0.25).roundToInt()
            .coerceIn(1, activePoints.lastIndex - 1)
        val endIdx = (activePoints.lastIndex * 0.75).roundToInt()
            .coerceIn(startIdx, activePoints.lastIndex - 1)
        val span = (endIdx - startIdx).coerceAtLeast(1)
        val stride = max(1, span / 24)

        var bestPoint = activePoints[(startIdx + endIdx) / 2]
        var bestScore = -Double.MAX_VALUE
        var i = startIdx
        while (i <= endIdx) {
            val candidate = activePoints[i]
            val normalizedPos = (i - startIdx).toDouble() / span.toDouble()
            // Prefer centered placement along the selected route
            var score = (1.0 - kotlin.math.abs(normalizedPos - 0.5)) * 1_000.0
            if (existingCalloutPoints.isNotEmpty()) {
                val nearestPillDist = existingCalloutPoints.minOf {
                    AheadFilter.haversineMeters(candidate, it)
                }
                if (nearestPillDist < COLLISION_RADIUS_METERS * 1.4) {
                    score -= (COLLISION_RADIUS_METERS * 1.4 - nearestPillDist) * 5.0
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
 * Generates crisp, cached vector-painted map drawables for the phone & Android Auto route overview:
 * - Start origin pin (emerald beacon)
 * - Destination teardrop pin (crimson marker)
 * - High-contrast in-car route total & relative-delta callout pills
 */
object RouteOverviewMarkerDrawables {

    private const val MAX_PILL_CACHE = 32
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
        return BitmapDrawable(context.resources, createStartPinBitmap(d)).apply {
            isFilterBitmap = true
        }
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
        return BitmapDrawable(context.resources, createDestinationPinBitmap(d)).apply {
            isFilterBitmap = true
        }
    }

    const val DELTA_PILL_TEXT_SIZE_SP: Float = 17.5f
    const val DELTA_PILL_HORIZONTAL_PAD_DP: Float = 18f
    const val DELTA_PILL_VERTICAL_PAD_DP: Float = 10f
    val DELTA_PILL_BG_ARGB: Int = Color.argb(235, 15, 23, 42) // rgba(15, 23, 42, 0.92)
    val SELECTED_PILL_BG_ARGB: Int = Color.argb(248, 2, 132, 199) // High-contrast Ocean Cyan
    const val DELTA_PILL_TEXT_ARGB: Int = Color.WHITE // #FFFFFF

    fun createDeltaCalloutPillBitmap(
        pill: RouteDeltaPillModel,
        isDarkMap: Boolean,
        density: Float,
        textScaleMultiplier: Float = 1.0f
    ): Bitmap {
        val d = density.coerceAtLeast(1f)
        val scale = textScaleMultiplier.coerceIn(1.0f, 1.4f)
        val cacheKey = "v4|${pill.text}|${pill.isSelected}|${pill.isFaster}|${pill.isSameEta}|${(d * 10f).roundToInt()}|${(scale * 100f).roundToInt()}"
        synchronized(pillBitmapCache) {
            pillBitmapCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = DELTA_PILL_TEXT_SIZE_SP * scale * d
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            color = DELTA_PILL_TEXT_ARGB
            isSubpixelText = true
        }
        val textWidth = textPaint.measureText(pill.text)
        val fm = textPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent

        val hPad = DELTA_PILL_HORIZONTAL_PAD_DP * d
        val vPad = DELTA_PILL_VERTICAL_PAD_DP * d
        val pillW = (textWidth + hPad * 2f).coerceAtLeast(96f * d)
        val pillH = (textHeight + vPad * 2f).coerceAtLeast(42f * d)

        // Include generous outer tap/shadow margin so total bitmap meets ergonomic >= 52dp tap target
        val marginX = 7f * d
        val marginY = max(7f * d, (52f * d - pillH) * 0.5f)
        val totalW = (pillW + marginX * 2f).roundToInt().coerceAtLeast((96f * d).roundToInt())
        val totalH = (pillH + marginY * 2f).roundToInt().coerceAtLeast((52f * d).roundToInt())

        val bmp = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val pillLeft = (totalW - pillW) * 0.5f
        val pillTop = (totalH - pillH) * 0.5f
        val pillRect = RectF(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
        val cornerRadius = pillH * 0.5f

        // Crisp drop shadow for unmistakable separation over satellite, daylight, and heatmap layers
        val shadowRect = RectF(pillRect).apply { offset(0f, 3.0f * d) }
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(205, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(shadowRect, cornerRadius, cornerRadius, shadowPaint)

        // High-contrast capsule fill: Ocean Cyan for selected route, deep opaque slate for alternatives
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (pill.isSelected) SELECTED_PILL_BG_ARGB else DELTA_PILL_BG_ARGB
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)

        // Crisp 2.6dp semantic accent border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                pill.isSelected -> Color.rgb(0, 229, 255)
                pill.isFaster -> Color.rgb(0, 230, 118)
                pill.isSameEta -> Color.rgb(203, 213, 225)
                else -> Color.rgb(255, 179, 0)
            }
            style = Paint.Style.STROKE
            strokeWidth = (2.6f * d).coerceAtLeast(2.4f)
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
        isDarkMap: Boolean,
        densityOverride: Float? = null,
        textScaleMultiplier: Float = 1.0f
    ): Drawable {
        val d = (densityOverride ?: context.resources.displayMetrics.density).coerceAtLeast(1f)
        return BitmapDrawable(
            context.resources,
            createDeltaCalloutPillBitmap(pill, isDarkMap, d, textScaleMultiplier)
        ).apply {
            isFilterBitmap = true
            paint.isFilterBitmap = true
            paint.isAntiAlias = true
        }
    }
}
