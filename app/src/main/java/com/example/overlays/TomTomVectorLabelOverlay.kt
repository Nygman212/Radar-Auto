package com.example.overlays

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import com.example.service.MapsConfig
import com.example.state.LatLngPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Clean, zero-dependency TomTom Mapbox Vector Tile (`.pbf`) decoder and heading-up upright
 * road-label / highway-shield Canvas [Overlay] paired with clean `sat/main` satellite imagery.
 *
 * Key guarantees:
 * 1. **Always Upright in Heading-Up Mode**: Counter-rotates every highway shield and street name
 *    by `-mapView.mapOrientation` around its projected screen anchor so text never appears inverted.
 * 2. **Driving-Zoom Decluttering**: Strictly suppresses POI, transit, neighborhood, hamlet, suburb,
 *    building, and minor residential labels, retaining only highway shields and major arterials.
 * 3. **Low Z-Order Priority**: Mounted at overlay index `0` so road labels always render strictly
 *    beneath the active cyan route polyline, breadcrumbs, heatmaps, and geofence rings.
 */
class TomTomVectorLabelOverlay(
    private val apiKey: String?,
    private val density: Float = 1.5f,
    private val httpClient: OkHttpClient = defaultHttpClient
) : Overlay() {

    enum class ShieldKind {
        INTERSTATE,
        US_HIGHWAY,
        STATE_ROUTE,
        STREET_NAME
    }

    data class VectorRoadLabel(
        val lat: Double,
        val lng: Double,
        val text: String,
        val kind: ShieldKind,
        val roadClassRank: Int, // 0 = motorway/interstate, 1 = trunk/US, 2 = primary, 3 = secondary, 4 = tertiary
        val dedupeKey: String
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tileCache = LruCache<String, List<VectorRoadLabel>>(MAX_CACHED_TILES)
    private val failedTileRetryAfterMs = LruCache<String, Long>(MAX_CACHED_TILES)
    private val inFlightTiles = Collections.synchronizedSet(HashSet<String>())

    @Volatile
    private var fallbackRouteLabels: List<VectorRoadLabel> = emptyList()

    @Volatile
    private var vehicleAvatarPoint: LatLngPoint? = null

    @Volatile
    private var avatarExclusionRadiusDp: Float = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP

    @Volatile
    private var hudExclusionRects: List<RectF> = emptyList()

    private val screenPt = Point()
    private val avatarScreenPt = Point()
    private val scratchGeoPoint = GeoPoint(0.0, 0.0)
    private val scratchLabelBox = RectF()
    private val scratchPaddedBox = RectF()
    private val scratchShieldRect = RectF()
    private val scratchCrestRect = RectF()
    private val scratchFontMetrics = Paint.FontMetrics()
    private val occupiedRectPool = Array(MAX_ONSCREEN_LABELS + 4) { RectF() }
    private var occupiedCount: Int = 0
    private val candidatesScratch = ArrayList<VectorRoadLabel>(64)
    private val filteredScratch = ArrayList<VectorRoadLabel>(64)
    private val drawnNamesScratch = HashSet<String>(MAX_ONSCREEN_LABELS * 2)
    private val labelComparator = Comparator<VectorRoadLabel> { a, b ->
        val rankCmp = a.roadClassRank.compareTo(b.roadClassRank)
        if (rankCmp != 0) return@Comparator rankCmp
        val aIsStreet = if (a.kind == ShieldKind.STREET_NAME) 1 else 0
        val bIsStreet = if (b.kind == ShieldKind.STREET_NAME) 1 else 0
        val kindCmp = aIsStreet.compareTo(bIsStreet)
        if (kindCmp != 0) return@Comparator kindCmp
        a.dedupeKey.compareTo(b.dedupeKey)
    }

    private val interstateBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 16, 62, 134)
        style = Paint.Style.FILL
    }
    private val interstateCrestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 198, 40, 40)
        style = Paint.Style.FILL
    }
    private val usHighwayBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(232, 236, 242, 248)
        style = Paint.Style.FILL
    }
    private val stateRouteBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(226, 20, 29, 44)
        style = Paint.Style.FILL
    }
    private val shieldBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 241, 245, 249)
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val usShieldBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 15, 23, 42)
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * density
    }
    private val shieldTextLightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10.5f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val shieldTextDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(15, 23, 42)
        textSize = 10.5f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val streetHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 7, 11, 19)
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        strokeJoin = Paint.Join.ROUND
        textSize = 10.5f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val streetTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 241, 245, 249)
        style = Paint.Style.FILL
        textSize = 10.5f * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    /**
     * Optional fallback labels from the active TomTom route / current road name so major corridor
     * labels appear immediately while vector tiles stream or when offline. Offsets the fallback
     * anchor forward along [headingDeg] when available so it never collides with the 36dp vehicle
     * avatar exclusion zone.
     */
    fun updateFallbackRouteLabels(
        currentRoadName: String?,
        anchorPoint: LatLngPoint?,
        headingDeg: Double? = null
    ) {
        val cleaned = currentRoadName?.trim().orEmpty()
        if (cleaned.isBlank() || anchorPoint == null) {
            fallbackRouteLabels = emptyList()
            return
        }
        val placedAnchor = if (headingDeg != null && headingDeg.isFinite()) {
            offsetPointAlongBearing(anchorPoint, headingDeg, FALLBACK_AHEAD_OFFSET_METERS)
        } else {
            anchorPoint
        }
        val shield = classifyHighwayRef(cleaned)
        fallbackRouteLabels = listOf(
            VectorRoadLabel(
                lat = placedAnchor.lat,
                lng = placedAnchor.lng,
                text = shield?.first ?: truncateStreetLabelAtWordBoundary(cleaned, MAX_STREET_LABEL_CHARS),
                kind = shield?.second ?: ShieldKind.STREET_NAME,
                roadClassRank = if (shield != null) 0 else 2,
                dedupeKey = "route_${cleaned.lowercase(Locale.US)}"
            )
        )
    }

    /**
     * Updates the live blue Mustang Mach-E avatar anchor so a 36dp radius label-exclusion circle
     * prevents road names (I-95 South, I-287, North State Street) from clipping under the car icon.
     */
    fun updateVehicleAvatarExclusion(
        location: LatLngPoint?,
        radiusDp: Float = ProximityRingStyle.AVATAR_EXCLUSION_RADIUS_DP
    ) {
        vehicleAvatarPoint = location
        avatarExclusionRadiusDp = radiusDp.coerceAtLeast(0f)
    }

    fun updateHudExclusionRects(rects: List<RectF>): Boolean {
        val sanitized = rects
            .filter { !it.isEmpty && it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }
            .map { RectF(it) }
        if (hudExclusionRects == sanitized) return false
        hudExclusionRects = sanitized
        return true
    }

    override fun onDetach(mapView: MapView?) {
        tileCache.evictAll()
        failedTileRetryAfterMs.evictAll()
        inFlightTiles.clear()
        scope.cancel()
        super.onDetach(mapView)
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || !isEnabled) return
        val projection = mapView.projection ?: return
        val viewW = mapView.width.toFloat()
        val viewH = mapView.height.toFloat()
        if (viewW <= 0f || viewH <= 0f) return
        val zoomDouble = mapView.zoomLevelDouble
        if (!zoomDouble.isFinite() || zoomDouble < MIN_VISIBLE_ZOOM) return

        val tileZoom = zoomDouble.roundToInt().coerceIn(MIN_TILE_ZOOM, MAX_TILE_ZOOM)
        val n = 1 shl tileZoom
        val bbox = mapView.boundingBox ?: return
        if (!bbox.lonWest.isFinite() || !bbox.lonEast.isFinite() ||
            !bbox.latNorth.isFinite() || !bbox.latSouth.isFinite()
        ) return
        val minTx = floor(((bbox.lonWest + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
        val maxTx = floor(((bbox.lonEast + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
        val minTy = latToTileY(bbox.latNorth, n)
        val maxTy = latToTileY(bbox.latSouth, n)

        candidatesScratch.clear()
        val tileSpan = (maxTx - minTx + 1) * (maxTy - minTy + 1)
        val cleanKey = MapsConfig.sanitizeApiKey(apiKey)
        val nowMs = System.currentTimeMillis()

        if (cleanKey != null && tileSpan <= MAX_VIEWPORT_TILES) {
            for (ty in minTy..maxTy) {
                for (tx in minTx..maxTx) {
                    val key = "$tileZoom/$tx/$ty"
                    val cached = tileCache.get(key)
                    if (cached != null) {
                        candidatesScratch.addAll(cached)
                    } else {
                        val retryAfter = failedTileRetryAfterMs.get(key) ?: 0L
                        if (nowMs >= retryAfter && inFlightTiles.add(key)) {
                            scope.launch {
                                try {
                                    val parsed = fetchAndDecodeTile(cleanKey, tileZoom, tx, ty)
                                    if (parsed != null) {
                                        failedTileRetryAfterMs.remove(key)
                                        tileCache.put(key, parsed)
                                        if (parsed.isNotEmpty()) {
                                            mapView.postInvalidate()
                                        }
                                    } else {
                                        // Transient network/HTTP error: allow retry after brief backoff
                                        failedTileRetryAfterMs.put(key, System.currentTimeMillis() + FAILED_TILE_RETRY_BACKOFF_MS)
                                    }
                                } finally {
                                    inFlightTiles.remove(key)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (candidatesScratch.isEmpty()) {
            val fallbacks = fallbackRouteLabels
            if (fallbacks.isNotEmpty()) {
                candidatesScratch.addAll(fallbacks)
            }
        }
        if (candidatesScratch.isEmpty()) return

        // Declutter by driving zoom level: suppress lower-rank roads unless zoomed in closely
        val maxAllowedRank = maxAllowedRoadRankForZoom(zoomDouble)
        filteredScratch.clear()
        for (i in 0 until candidatesScratch.size) {
            val cand = candidatesScratch[i]
            if (cand.roadClassRank <= maxAllowedRank && cand.lat.isFinite() && cand.lng.isFinite()) {
                filteredScratch.add(cand)
            }
        }
        if (filteredScratch.isEmpty()) return
        filteredScratch.sortWith(labelComparator)

        val mapOrientationDeg = mapView.mapOrientation
        val counterRotation = -mapOrientationDeg + ICON_ROTATE_DEG
        val isRotated = abs(mapOrientationDeg) > 0.05f
        val centerX = viewW * 0.5f
        val centerY = viewH * 0.5f
        val orientRad = Math.toRadians(mapOrientationDeg.toDouble())
        val cosOrient = if (isRotated) cos(orientRad).toFloat() else 1f
        val sinOrient = if (isRotated) sin(orientRad).toFloat() else 0f

        val edgePad = 36f * density
        val collisionPad = 10f * density
        val avatarPt = vehicleAvatarPoint
        val avatarExclusionRadiusPx = avatarExclusionRadiusDp * density
        val hasAvatarExclusion = avatarPt != null &&
            avatarPt.lat.isFinite() &&
            avatarPt.lng.isFinite() &&
            avatarExclusionRadiusPx > 0f
        var avatarPhysX = 0f
        var avatarPhysY = 0f
        if (hasAvatarExclusion && avatarPt != null) {
            scratchGeoPoint.setCoords(avatarPt.lat, avatarPt.lng)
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
        val hudExclusions = hudExclusionRects

        occupiedCount = 0
        drawnNamesScratch.clear()
        var drawnCount = 0

        for (i in 0 until filteredScratch.size) {
            val label = filteredScratch[i]
            if (drawnCount >= MAX_ONSCREEN_LABELS) break
            if (!drawnNamesScratch.add(label.dedupeKey)) continue

            scratchGeoPoint.setCoords(label.lat, label.lng)
            projection.toPixels(scratchGeoPoint, screenPt)
            val ux = screenPt.x.toFloat()
            val uy = screenPt.y.toFloat()

            // Transform unrotated canvas projection into physical screen space around the map center
            // BEFORE testing viewport clipping, avatar exclusion, HUD exclusions, and label collisions.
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

            if (physX < edgePad || physX > viewW - edgePad || physY < edgePad || physY > viewH - edgePad) {
                continue
            }

            measureLabelBoundsInto(label, physX, physY, scratchLabelBox)
            if (hasAvatarExclusion && rectIntersectsCircle(
                    rect = scratchLabelBox,
                    cx = avatarPhysX,
                    cy = avatarPhysY,
                    radiusPx = avatarExclusionRadiusPx
                )
            ) {
                continue
            }
            if (overlapsAnyRect(hudExclusions, scratchLabelBox)) continue

            scratchPaddedBox.set(
                scratchLabelBox.left - collisionPad,
                scratchLabelBox.top - collisionPad,
                scratchLabelBox.right + collisionPad,
                scratchLabelBox.bottom + collisionPad
            )
            if (overlapsExisting(scratchPaddedBox)) continue

            if (occupiedCount < occupiedRectPool.size) {
                occupiedRectPool[occupiedCount++].set(scratchPaddedBox)
            }
            drawUprightLabel(canvas, label, ux, uy, counterRotation)
            drawnCount++
        }
    }

    private fun overlapsExisting(candidate: RectF): Boolean {
        for (i in 0 until occupiedCount) {
            if (RectF.intersects(occupiedRectPool[i], candidate)) return true
        }
        return false
    }

    private fun overlapsAnyRect(rects: List<RectF>, candidate: RectF): Boolean {
        for (i in rects.indices) {
            if (RectF.intersects(rects[i], candidate)) return true
        }
        return false
    }

    private fun measureLabelBoundsInto(label: VectorRoadLabel, cx: Float, cy: Float, outRect: RectF) {
        when (label.kind) {
            ShieldKind.INTERSTATE, ShieldKind.US_HIGHWAY, ShieldKind.STATE_ROUTE -> {
                val tw = shieldTextLightPaint.measureText(label.text)
                val halfW = max(18f * density, tw * 0.5f + 8f * density)
                val halfH = 10.5f * density
                outRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
            }
            ShieldKind.STREET_NAME -> {
                val tw = streetTextPaint.measureText(label.text)
                val halfW = tw * 0.5f + 6f * density
                val halfH = 8.5f * density
                outRect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
            }
        }
    }

    private fun drawUprightLabel(
        canvas: Canvas,
        label: VectorRoadLabel,
        cx: Float,
        cy: Float,
        counterRotationDeg: Float
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        if (abs(counterRotationDeg) > 0.05f) {
            canvas.rotate(counterRotationDeg)
        }

        when (label.kind) {
            ShieldKind.INTERSTATE -> {
                val tw = shieldTextLightPaint.measureText(label.text)
                val halfW = max(18f * density, tw * 0.5f + 7f * density)
                val halfH = 10f * density
                scratchShieldRect.set(-halfW, -halfH, halfW, halfH)
                val radius = 5f * density
                canvas.drawRoundRect(scratchShieldRect, radius, radius, interstateBgPaint)
                scratchCrestRect.set(-halfW, -halfH, halfW, -halfH + 4f * density)
                canvas.drawRoundRect(scratchCrestRect, radius, radius, interstateCrestPaint)
                canvas.drawRoundRect(scratchShieldRect, radius, radius, shieldBorderPaint)
                shieldTextLightPaint.getFontMetrics(scratchFontMetrics)
                val baselineY = (1.5f * density) - (scratchFontMetrics.ascent + scratchFontMetrics.descent) * 0.5f
                canvas.drawText(label.text, 0f, baselineY, shieldTextLightPaint)
            }
            ShieldKind.US_HIGHWAY -> {
                val tw = shieldTextDarkPaint.measureText(label.text)
                val halfW = max(18f * density, tw * 0.5f + 7f * density)
                val halfH = 9.5f * density
                scratchShieldRect.set(-halfW, -halfH, halfW, halfH)
                val radius = 5.5f * density
                canvas.drawRoundRect(scratchShieldRect, radius, radius, usHighwayBgPaint)
                canvas.drawRoundRect(scratchShieldRect, radius, radius, usShieldBorderPaint)
                shieldTextDarkPaint.getFontMetrics(scratchFontMetrics)
                val baselineY = -(scratchFontMetrics.ascent + scratchFontMetrics.descent) * 0.5f
                canvas.drawText(label.text, 0f, baselineY, shieldTextDarkPaint)
            }
            ShieldKind.STATE_ROUTE -> {
                val tw = shieldTextLightPaint.measureText(label.text)
                val halfW = max(17f * density, tw * 0.5f + 7f * density)
                val halfH = 9.5f * density
                scratchShieldRect.set(-halfW, -halfH, halfW, halfH)
                val radius = 9.5f * density
                canvas.drawRoundRect(scratchShieldRect, radius, radius, stateRouteBgPaint)
                canvas.drawRoundRect(scratchShieldRect, radius, radius, shieldBorderPaint)
                shieldTextLightPaint.getFontMetrics(scratchFontMetrics)
                val baselineY = -(scratchFontMetrics.ascent + scratchFontMetrics.descent) * 0.5f
                canvas.drawText(label.text, 0f, baselineY, shieldTextLightPaint)
            }
            ShieldKind.STREET_NAME -> {
                streetTextPaint.getFontMetrics(scratchFontMetrics)
                val baselineY = -(scratchFontMetrics.ascent + scratchFontMetrics.descent) * 0.5f
                canvas.drawText(label.text, 0f, baselineY, streetHaloPaint)
                canvas.drawText(label.text, 0f, baselineY, streetTextPaint)
            }
        }

        canvas.restore()
    }

    private fun fetchAndDecodeTile(apiKey: String, z: Int, x: Int, y: Int): List<VectorRoadLabel>? {
        val url = buildTomTomVectorTileUrl(z = z, x = x, y = y, apiKey = apiKey)
        val req = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "gzip")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 204 || resp.code == 404) return emptyList()
                if (!resp.isSuccessful) return null
                val raw = resp.body?.bytes() ?: return emptyList()
                if (raw.isEmpty()) return emptyList()
                val bytes = maybeGunzip(raw)
                decodeMvtRoadLabels(bytes, z = z, x = x, y = y)
            }
        }.getOrNull()
    }

    companion object {
        const val TEXT_ROTATION_ALIGNMENT: String = ProximityRingStyle.TEXT_ROTATION_ALIGNMENT
        const val ICON_ROTATION_ALIGNMENT: String = ProximityRingStyle.ICON_ROTATION_ALIGNMENT
        const val ICON_ROTATE_DEG: Float = ProximityRingStyle.ICON_ROTATE_DEG
        private const val FALLBACK_AHEAD_OFFSET_METERS = 180.0

        private const val MIN_VISIBLE_ZOOM = 9.5
        private const val MIN_TILE_ZOOM = 10
        private const val MAX_TILE_ZOOM = 16
        private const val MAX_CACHED_TILES = 48
        private const val FAILED_TILE_RETRY_BACKOFF_MS = 15_000L
        private const val MAX_VIEWPORT_TILES = 16
        const val MAX_STREET_LABEL_CHARS: Int = 28
        private const val MAX_ONSCREEN_LABELS = 14
        private const val DEFAULT_MVT_EXTENT = 4096

        /**
         * Truncates a floating street label at a clean word or `•` separator boundary instead of
         * slicing mid-word (e.g., keeping `"NY-22 • 11 North Broadway"` intact up to 28 chars, and
         * trimming longer strings back to the last space or `•` separator with `"…"`).
         */
        fun truncateStreetLabelAtWordBoundary(
            raw: String,
            maxChars: Int = MAX_STREET_LABEL_CHARS
        ): String {
            val normalized = raw.trim().replace(Regex("""\s+"""), " ")
            if (normalized.length <= maxChars || maxChars <= 1) return normalized
            val limit = maxChars - 1
            if (normalized[limit] == ' ' || normalized[limit] == '•') {
                val clean = normalized.substring(0, limit).trimEnd(' ', '•', '-', ',')
                if (clean.isNotEmpty()) return "$clean…"
            }
            var splitIdx = -1
            for (i in (limit - 1) downTo 1) {
                val ch = normalized[i]
                if (ch == ' ' || ch == '•') {
                    splitIdx = i
                    break
                }
            }
            if (splitIdx > 0) {
                val candidate = normalized.substring(0, splitIdx).trimEnd(' ', '•', '-', ',')
                if (candidate.length >= 4) {
                    return "$candidate…"
                }
            }
            val hardCut = normalized.substring(0, limit).trimEnd(' ', '•', '-', ',')
            return if (hardCut.isNotEmpty()) "$hardCut…" else normalized.take(limit) + "…"
        }

        internal fun rectIntersectsCircle(rect: RectF, cx: Float, cy: Float, radiusPx: Float): Boolean {
            val closestX = cx.coerceIn(rect.left, rect.right)
            val closestY = cy.coerceIn(rect.top, rect.bottom)
            val dx = cx - closestX
            val dy = cy - closestY
            return (dx * dx + dy * dy) <= (radiusPx * radiusPx)
        }

        private fun offsetPointAlongBearing(
            origin: LatLngPoint,
            bearingDeg: Double,
            distanceMeters: Double
        ): LatLngPoint {
            val metersPerDegLat = 111_320.0
            val metersPerDegLng = (111_320.0 * kotlin.math.cos(Math.toRadians(origin.lat))).coerceAtLeast(1.0)
            val rad = Math.toRadians(bearingDeg)
            val dLat = (kotlin.math.cos(rad) * distanceMeters) / metersPerDegLat
            val dLng = (kotlin.math.sin(rad) * distanceMeters) / metersPerDegLng
            return LatLngPoint(
                lat = (origin.lat + dLat).coerceIn(-85.0, 85.0),
                lng = origin.lng + dLng
            )
        }

        private val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .build()
        }

        private val SUPPRESSED_LAYER_KEYWORDS = listOf(
            "poi",
            "transit",
            "rail",
            "station",
            "bus",
            "subway",
            "metro",
            "ferry",
            "building",
            "landuse",
            "park",
            "water",
            "place",
            "neighbourhood",
            "neighborhood",
            "suburb",
            "hamlet",
            "village",
            "housenumber",
            "address"
        )

        private val INTERSTATE_REGEX = Regex("""^(?:I|IS|INTERSTATE)[\s-]?(\d{1,3}[A-Z]?)$""")
        private val US_HIGHWAY_REGEX = Regex("""^(?:US|U\.S\.)[\s-]?(\d{1,3}[A-Z]?)$""")
        private val STATE_ROUTE_REGEX = Regex("""^(?:SR|SH|HWY|RT|RTE|[A-Z]{1,2})[\s-]?(\d{1,4}[A-Z]?)$""")

        fun buildTomTomVectorTileUrl(z: Int, x: Int, y: Int, apiKey: String): String {
            return "${MapsConfig.TOMTOM_MAP_TILE_BASE_URL}/basic/main/$z/$x/$y.pbf?key=$apiKey"
        }

        /**
         * Driving-zoom decluttering ceiling:
         * - Zoom < 11.5: Motorways/Interstates & US trunks only (rank <= 1)
         * - Zoom 11.5..13.5: Motorways, trunks, primary arterials (rank <= 2)
         * - Zoom 13.5..15.2: Up to secondary arterials (rank <= 3)
         * - Zoom >= 15.2: Includes tertiary collector streets (rank <= 4), still suppressing minor residential/POI/transit
         */
        fun maxAllowedRoadRankForZoom(zoom: Double): Int = when {
            zoom < 11.5 -> 1
            zoom < 13.5 -> 2
            zoom < 15.2 -> 3
            else -> 4
        }

        /**
         * Classifies a route reference string (`I-94`, `US 23`, `M-14`) into a concise highway shield,
         * or returns null if it is a normal street name.
         */
        fun classifyHighwayRef(raw: String): Pair<String, ShieldKind>? {
            val cleaned = raw.trim().uppercase(Locale.US).replace(Regex("""\s+"""), " ")
            if (cleaned.isEmpty() || cleaned.length > 14) return null
            INTERSTATE_REGEX.matchEntire(cleaned)?.let { m ->
                return "I-${m.groupValues[1]}" to ShieldKind.INTERSTATE
            }
            US_HIGHWAY_REGEX.matchEntire(cleaned)?.let { m ->
                return "US ${m.groupValues[1]}" to ShieldKind.US_HIGHWAY
            }
            STATE_ROUTE_REGEX.matchEntire(cleaned)?.let { m ->
                val compact = cleaned.replace(' ', '-')
                return compact to ShieldKind.STATE_ROUTE
            }
            return null
        }

        /**
         * Decodes Mapbox Vector Tile v2 protobuf bytes into decluttered highway shields and major
         * road labels anchored at Web Mercator WGS84 coordinates.
         */
        fun decodeMvtRoadLabels(bytes: ByteArray, z: Int, x: Int, y: Int): List<VectorRoadLabel> {
            if (bytes.isEmpty()) return emptyList()
            val results = ArrayList<VectorRoadLabel>(16)
            val seenKeys = HashSet<String>(24)
            val reader = ProtoReader(bytes, 0, bytes.size)

            while (reader.hasRemaining()) {
                val tag = reader.readVarint() ?: break
                val fieldNumber = (tag ushr 3).toInt()
                val wireType = (tag and 0x7L).toInt()
                if (fieldNumber == 3 && wireType == 2) {
                    val len = reader.readVarint()?.toInt() ?: break
                    val end = (reader.pos + len).coerceAtMost(reader.limit)
                    parseLayer(bytes, reader.pos, end, z, x, y, seenKeys, results)
                    reader.pos = end
                } else {
                    if (!reader.skipField(wireType)) break
                }
            }
            return results
        }

        private fun parseLayer(
            buf: ByteArray,
            start: Int,
            end: Int,
            z: Int,
            x: Int,
            y: Int,
            seenKeys: HashSet<String>,
            out: MutableList<VectorRoadLabel>
        ) {
            var layerName = ""
            var extent = DEFAULT_MVT_EXTENT
            val keys = ArrayList<String>(16)
            val values = ArrayList<String>(32)
            val featureRanges = ArrayList<Pair<Int, Int>>(32)

            val reader = ProtoReader(buf, start, end)
            while (reader.hasRemaining()) {
                val tag = reader.readVarint() ?: break
                val field = (tag ushr 3).toInt()
                val wire = (tag and 0x7L).toInt()
                when {
                    field == 1 && wire == 2 -> layerName = reader.readString() ?: ""
                    field == 2 && wire == 2 -> {
                        val len = reader.readVarint()?.toInt() ?: break
                        val fEnd = (reader.pos + len).coerceAtMost(end)
                        featureRanges.add(reader.pos to fEnd)
                        reader.pos = fEnd
                    }
                    field == 3 && wire == 2 -> keys.add(reader.readString() ?: "")
                    field == 4 && wire == 2 -> {
                        val len = reader.readVarint()?.toInt() ?: break
                        val vEnd = (reader.pos + len).coerceAtMost(end)
                        values.add(parseMvtValueAsString(buf, reader.pos, vEnd))
                        reader.pos = vEnd
                    }
                    field == 5 && wire == 0 -> extent = (reader.readVarint()?.toInt() ?: DEFAULT_MVT_EXTENT).coerceAtLeast(1)
                    else -> if (!reader.skipField(wire)) break
                }
            }

            if (featureRanges.isEmpty()) return
            val lowerLayer = layerName.lowercase(Locale.US)
            if (isSuppressedLayer(lowerLayer)) return
            // Only keep road/transportation/shield/label layers (skip polygons/boundaries)
            val isRoadRelatedLayer = lowerLayer.contains("road") ||
                lowerLayer.contains("transport") ||
                lowerLayer.contains("highway") ||
                lowerLayer.contains("shield") ||
                lowerLayer.contains("label") ||
                lowerLayer.contains("street") ||
                lowerLayer.contains("motorway")
            if (!isRoadRelatedLayer) return

            for ((fStart, fEnd) in featureRanges) {
                parseFeature(buf, fStart, fEnd, keys, values, extent, z, x, y, seenKeys, out)
            }
        }

        private fun isSuppressedLayer(lowerLayer: String): Boolean {
            return SUPPRESSED_LAYER_KEYWORDS.any { lowerLayer.contains(it) }
        }

        private fun parseFeature(
            buf: ByteArray,
            start: Int,
            end: Int,
            keys: List<String>,
            values: List<String>,
            extent: Int,
            z: Int,
            x: Int,
            y: Int,
            seenKeys: HashSet<String>,
            out: MutableList<VectorRoadLabel>
        ) {
            var geomType = 0
            val tags = ArrayList<Int>(8)
            val geomInts = ArrayList<Int>(16)

            val reader = ProtoReader(buf, start, end)
            while (reader.hasRemaining()) {
                val tag = reader.readVarint() ?: break
                val field = (tag ushr 3).toInt()
                val wire = (tag and 0x7L).toInt()
                when {
                    field == 2 && wire == 2 -> reader.readPackedVarintsInto(tags)
                    field == 2 && wire == 0 -> reader.readVarint()?.let { tags.add(it.toInt()) }
                    field == 3 && wire == 0 -> geomType = reader.readVarint()?.toInt() ?: 0
                    field == 4 && wire == 2 -> reader.readPackedVarintsInto(geomInts)
                    field == 4 && wire == 0 -> reader.readVarint()?.let { geomInts.add(it.toInt()) }
                    else -> if (!reader.skipField(wire)) break
                }
            }

            // Retain POINT (1) and LINESTRING (2) road/shield geometries; skip POLYGON (3)
            if (geomType != 1 && geomType != 2) return
            if (tags.size < 2 || geomInts.isEmpty()) return

            var name: String? = null
            var shieldRef: String? = null
            var roadClass: String? = null
            var categoryOrType: String? = null

            var i = 0
            while (i + 1 < tags.size) {
                val kIdx = tags[i]
                val vIdx = tags[i + 1]
                i += 2
                if (kIdx !in keys.indices || vIdx !in values.indices) continue
                val key = keys[kIdx].lowercase(Locale.US)
                val value = values[vIdx].trim()
                if (value.isEmpty()) continue
                when (key) {
                    "name", "name:en", "name_en", "road_name", "street_name" ->
                        if (name == null || key == "name:en") name = value
                    "ref", "shield_text", "route_number", "road_number", "shield", "route_num" ->
                        if (shieldRef == null) shieldRef = value
                    "class", "road_class", "road_category", "highway", "frc", "subclass", "layer_class" ->
                        if (roadClass == null) roadClass = value.lowercase(Locale.US)
                    "type", "poi_class", "category", "place" ->
                        if (categoryOrType == null) categoryOrType = value.lowercase(Locale.US)
                }
            }

            // Suppress any feature tagged as POI, transit, neighborhood, or minor local/service street
            if (categoryOrType != null && SUPPRESSED_LAYER_KEYWORDS.any { categoryOrType.contains(it) }) {
                return
            }

            val rank = resolveRoadClassRank(roadClass, shieldRef) ?: return
            val anchorTile = extractAnchorTilePoint(geomInts) ?: return
            val (lat, lng) = tileLocalToLatLng(
                localX = anchorTile.first,
                localY = anchorTile.second,
                extent = extent,
                z = z,
                tx = x,
                ty = y
            )

            // Prefer highway shield when available
            val shieldPair = shieldRef?.let { classifyHighwayRef(it) }
                ?: name?.let { classifyHighwayRef(it) }

            if (shieldPair != null) {
                val (shieldText, kind) = shieldPair
                val dedupeKey = "shield_${shieldText.uppercase(Locale.US)}"
                if (seenKeys.add(dedupeKey)) {
                    out.add(
                        VectorRoadLabel(
                            lat = lat,
                            lng = lng,
                            text = shieldText,
                            kind = kind,
                            roadClassRank = min(rank, if (kind == ShieldKind.INTERSTATE) 0 else 1),
                            dedupeKey = dedupeKey
                        )
                    )
                }
                return
            }

            val rawName = name?.trim()?.takeIf { it.length >= 2 } ?: return
            val cleanName = truncateStreetLabelAtWordBoundary(rawName, MAX_STREET_LABEL_CHARS)
            val dedupeKey = "road_${cleanName.lowercase(Locale.US)}"
            if (seenKeys.add(dedupeKey)) {
                out.add(
                    VectorRoadLabel(
                        lat = lat,
                        lng = lng,
                        text = cleanName,
                        kind = ShieldKind.STREET_NAME,
                        roadClassRank = rank,
                        dedupeKey = dedupeKey
                    )
                )
            }
        }

        /**
         * Maps TomTom / MVT road class strings or FRC numbers to driving importance ranks (0..4),
         * returning null for minor residential, service, footpath, alley, and transit features.
         */
        fun resolveRoadClassRank(roadClass: String?, shieldRef: String?): Int? {
            if (roadClass == null) {
                return if (!shieldRef.isNullOrBlank()) 1 else null
            }
            return when {
                roadClass == "0" || roadClass.contains("motorway") || roadClass.contains("freeway") ||
                    roadClass.contains("interstate") || roadClass.contains("expressway") -> 0
                roadClass == "1" || roadClass.contains("trunk") || roadClass.contains("major_highway") ||
                    roadClass.contains("major") -> 1
                roadClass == "2" || roadClass.contains("primary") || roadClass.contains("arterial") -> 2
                roadClass == "3" || roadClass.contains("secondary") -> 3
                roadClass == "4" || roadClass.contains("tertiary") || roadClass.contains("connecting") -> 4
                // Explicitly drop residential, local, service, track, footway, transit, neighborhood, POI
                else -> null
            }
        }

        private fun extractAnchorTilePoint(geomInts: List<Int>): Pair<Int, Int>? {
            val pts = ArrayList<Pair<Int, Int>>(8)
            var idx = 0
            var curX = 0
            var curY = 0
            while (idx < geomInts.size) {
                val cmdInt = geomInts[idx++]
                val cmdId = cmdInt and 0x7
                val count = cmdInt ushr 3
                when (cmdId) {
                    1, 2 -> { // MoveTo / LineTo
                        for (c in 0 until count) {
                            if (idx + 1 >= geomInts.size) break
                            curX += zigzagDecode(geomInts[idx++])
                            curY += zigzagDecode(geomInts[idx++])
                            pts.add(curX to curY)
                        }
                    }
                    7 -> { // ClosePath
                        // No parameters
                    }
                    else -> break
                }
            }
            if (pts.isEmpty()) return null
            return pts[pts.size / 2]
        }

        private fun zigzagDecode(v: Int): Int = (v ushr 1) xor -(v and 1)

        private fun parseMvtValueAsString(buf: ByteArray, start: Int, end: Int): String {
            val reader = ProtoReader(buf, start, end)
            while (reader.hasRemaining()) {
                val tag = reader.readVarint() ?: break
                val field = (tag ushr 3).toInt()
                val wire = (tag and 0x7L).toInt()
                when {
                    field == 1 && wire == 2 -> return reader.readString() ?: ""
                    field == 4 && wire == 0 -> return (reader.readVarint() ?: 0L).toString()
                    field == 5 && wire == 0 -> return (reader.readVarint() ?: 0L).toString()
                    field == 6 && wire == 0 -> {
                        val v = reader.readVarint() ?: 0L
                        val signed = (v ushr 1) xor -(v and 1L)
                        return signed.toString()
                    }
                    else -> if (!reader.skipField(wire)) break
                }
            }
            return ""
        }

        private fun tileLocalToLatLng(
            localX: Int,
            localY: Int,
            extent: Int,
            z: Int,
            tx: Int,
            ty: Int
        ): Pair<Double, Double> {
            val n = (1 shl z).toDouble()
            val worldX = (tx.toDouble() + localX.toDouble() / extent.toDouble()) / n
            val worldY = (ty.toDouble() + localY.toDouble() / extent.toDouble()) / n
            val lng = worldX * 360.0 - 180.0
            val latRad = atan(sinh(PI * (1.0 - 2.0 * worldY)))
            val lat = Math.toDegrees(latRad).coerceIn(-85.0511, 85.0511)
            return lat to lng
        }

        private fun latToTileY(latDeg: Double, n: Int): Int {
            val safeLat = latDeg.coerceIn(-85.0511, 85.0511)
            val latRad = Math.toRadians(safeLat)
            val raw = floor((1.0 - ln(tan(latRad) + 1.0 / kotlin.math.cos(latRad)) / PI) / 2.0 * n).toInt()
            return raw.coerceIn(0, n - 1)
        }

        private fun maybeGunzip(raw: ByteArray): ByteArray {
            if (raw.size >= 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) {
                return runCatching {
                    GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
                }.getOrDefault(raw)
            }
            return raw
        }

        private class ProtoReader(
            private val buf: ByteArray,
            var pos: Int,
            val limit: Int
        ) {
            fun hasRemaining(): Boolean = pos < limit

            fun readVarint(): Long? {
                var shift = 0
                var result = 0L
                while (pos < limit && shift < 64) {
                    val b = buf[pos++].toInt() and 0xFF
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if ((b and 0x80) == 0) return result
                    shift += 7
                }
                return null
            }

            fun readString(): String? {
                val len = readVarint()?.toInt() ?: return null
                if (len < 0 || pos + len > limit) {
                    pos = limit
                    return null
                }
                val s = String(buf, pos, len, Charsets.UTF_8)
                pos += len
                return s
            }

            fun readPackedVarintsInto(dest: MutableList<Int>) {
                val len = readVarint()?.toInt() ?: return
                val end = (pos + len).coerceAtMost(limit)
                while (pos < end) {
                    val v = readVarint() ?: break
                    dest.add(v.toInt())
                }
                pos = end
            }

            fun skipField(wireType: Int): Boolean {
                return when (wireType) {
                    0 -> readVarint() != null
                    1 -> {
                        pos = (pos + 8).coerceAtMost(limit)
                        true
                    }
                    2 -> {
                        val len = readVarint()?.toInt() ?: return false
                        pos = (pos + max(0, len)).coerceAtMost(limit)
                        true
                    }
                    5 -> {
                        pos = (pos + 4).coerceAtMost(limit)
                        true
                    }
                    else -> false
                }
            }
        }
    }
}
