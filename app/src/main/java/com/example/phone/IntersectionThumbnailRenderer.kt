package com.example.phone

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import com.example.auto.MapThemeResolver
import com.example.sabre.AheadFilter
import com.example.service.MapTileCacheManager
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Immutable cache key identifying when off-screen intersection thumbnails must be regenerated.
 * Regeneration occurs strictly when:
 * 1. The active route changes ([routeSignature]),
 * 2. The current step index advances ([activeStepIndex]), or
 * 3. The resolved Day/Night map theme flips ([isDarkMapTheme]).
 */
data class IntersectionThumbnailGenerationKey(
    val routeSignature: String,
    val activeStepIndex: Int,
    val isDarkMapTheme: Boolean
)

/**
 * Local route geometry slice (`~150m` before to `~150m` after the maneuver vertex) extracted
 * for heading-up off-screen intersection thumbnail rendering.
 */
data class LocalRouteSlice(
    val maneuverVertex: LatLngPoint,
    val incomingPoints: List<LatLngPoint>,
    val outgoingPoints: List<LatLngPoint>,
    val allPoints: List<LatLngPoint>,
    val incomingBearingDeg: Float,
    val outgoingBearingDeg: Float,
    val beforeLengthMeters: Double,
    val afterLengthMeters: Double
)

/**
 * Single pre-rendered static [Bitmap] intersection thumbnail for an upcoming turn step.
 */
data class IntersectionThumbnailItem(
    val stepIndex: Int,
    val instruction: String,
    val roadName: String,
    val maneuverDirection: ManeuverDirection,
    val maneuverLat: Double,
    val maneuverLng: Double,
    val zoomLevel: Double,
    val incomingBearingDeg: Float,
    val outgoingBearingDeg: Float,
    val canvasRotationDeg: Float,
    val sizeDp: Int,
    val widthPx: Int,
    val heightPx: Int,
    val routeSlice: LocalRouteSlice,
    val cachedTilesComposited: Int,
    val fallbackTilesRendered: Int,
    val bitmap: Bitmap
) {
    val isRecycled: Boolean
        get() = bitmap.isRecycled
}

/**
 * Complete pre-rendered thumbnail set for the active route step:
 * - [primaryThumbnail]: `84dp x 84dp` rounded-square [Bitmap] for the immediate upcoming turn.
 * - [subsequentThumbnails]: up to `4` `56dp x 56dp` rounded-square [Bitmap] thumbnails for the
 *   subsequent upcoming turns.
 */
data class IntersectionThumbnailBatch(
    val generationKey: IntersectionThumbnailGenerationKey,
    val primaryThumbnail: IntersectionThumbnailItem?,
    val subsequentThumbnails: List<IntersectionThumbnailItem>,
    val generatedAtMs: Long = System.currentTimeMillis()
) {
    fun allItems(): List<IntersectionThumbnailItem> = buildList {
        primaryThumbnail?.let(::add)
        addAll(subsequentThumbnails)
    }

    /**
     * Returns up to [maxTotalSteps] upcoming thumbnails (1 primary + up to `maxTotalSteps - 1`
     * subsequent turns, supporting the user's `"Cockpit Upcoming Steps"` setting of `3` or `4`).
     */
    fun visibleUpcomingItems(maxTotalSteps: Int): List<IntersectionThumbnailItem> {
        val clampedTotal = maxTotalSteps.coerceIn(1, 1 + IntersectionThumbnailRenderer.MAX_SUBSEQUENT_THUMBNAILS)
        val primary = primaryThumbnail ?: return emptyList()
        val subsequentCount = (clampedTotal - 1).coerceAtLeast(0)
        return listOf(primary) + subsequentThumbnails.take(subsequentCount)
    }
}

/**
 * Dedicated off-screen static [Bitmap] thumbnail renderer for Phone Cockpit turn-by-turn guidance.
 *
 * - Runs on [Dispatchers.Default] with zero live `osmdroid` `MapView` widgets mounted in `CockpitScreen`.
 * - Regenerates strictly when the active route changes, the current step index advances, or the
 *   Day/Night map theme flips, recycling superseded [Bitmap] instances cleanly.
 * - Composites local base map tiles from [MapTileCacheManager] (active Day/Night theme only;
 *   suppressing live traffic lines, heatmaps, and ambient geofences) centered on the maneuver's
 *   exact `LatLng` at zoom `17.5` (`16.5` for highway exits/merges).
 * - Rotates the off-screen canvas heading-up (`-incomingBearing`) along the incoming route segment
 *   so intersection geometry matches the forward view out the windshield.
 * - Draws the local route slice (`~150m` before to `~150m` after the maneuver vertex) as a bold
 *   `#00E5FF` stroke with a crisp directional arrowhead at the outgoing end and a subtle dot at
 *   the maneuver vertex.
 * - Pre-renders one `84dp x 84dp` rounded-square [Bitmap] for the immediate upcoming turn and up
 *   to `4` `56dp x 56dp` rounded-square [Bitmap] thumbnails for subsequent upcoming turns.
 */
object IntersectionThumbnailRenderer {

    const val PRIMARY_THUMBNAIL_SIZE_DP: Int = 84
    const val SUBSEQUENT_THUMBNAIL_SIZE_DP: Int = 56
    const val MAX_SUBSEQUENT_THUMBNAILS: Int = 4

    const val STANDARD_INTERSECTION_ZOOM: Double = 17.5
    const val HIGHWAY_EXIT_MERGE_ZOOM: Double = 16.5

    const val ROUTE_SLICE_BEFORE_METERS: Double = 150.0
    const val ROUTE_SLICE_AFTER_METERS: Double = 150.0

    const val ROUTE_STROKE_COLOR_ARGB: Int = 0xFF00E5FF.toInt() // #00E5FF
    const val ROUTE_CASING_DARK_ARGB: Int = 0xCC041421.toInt()
    const val ROUTE_CASING_LIGHT_ARGB: Int = 0xCC082F49.toInt()
    const val VERTEX_DOT_INNER_ARGB: Int = 0xFFFFFFFF.toInt()

    private const val OSM_TILE_SIZE_PX = 256
    private const val EARTH_CIRCUMFERENCE_METERS = 40_075_016.686

    private val HIGHWAY_MANEUVER_DIRECTIONS = setOf(
        ManeuverDirection.RAMP_LEFT,
        ManeuverDirection.RAMP_RIGHT,
        ManeuverDirection.MERGE,
        ManeuverDirection.MERGE_LEFT,
        ManeuverDirection.MERGE_RIGHT,
        ManeuverDirection.FORK_LEFT,
        ManeuverDirection.FORK_RIGHT
    )

    private val HIGHWAY_INSTRUCTION_REGEX = Regex(
        pattern = """\b(exit|ramp|merge|motorway|freeway|interstate|highway|I-\d+|US-\d+|SR-\d+)\b""",
        option = RegexOption.IGNORE_CASE
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var renderDispatcher: CoroutineDispatcher = Dispatchers.Default

    @Volatile
    private var activeRenderJob: Job? = null

    @Volatile
    private var lastCompletedKey: IntersectionThumbnailGenerationKey? = null

    @Volatile
    private var regenerationCounter: Long = 0L

    private val _currentBatch = MutableStateFlow<IntersectionThumbnailBatch?>(null)
    val currentBatch: StateFlow<IntersectionThumbnailBatch?> = _currentBatch.asStateFlow()

    fun totalRegenerationCount(): Long = regenerationCounter

    /**
     * Resolves the target intersection zoom level:
     * - `16.5` for highway exits, ramps, forks, and merges.
     * - `17.5` for standard surface street intersections.
     */
    fun resolveZoomForStep(
        step: OpenRouteStep,
        plan: OpenRoutePlan? = null
    ): Double {
        if (step.isHighwayApproach || !step.exitNumber.isNullOrBlank()) {
            return HIGHWAY_EXIT_MERGE_ZOOM
        }
        if (step.maneuverDirection in HIGHWAY_MANEUVER_DIRECTIONS) {
            return HIGHWAY_EXIT_MERGE_ZOOM
        }
        if (HIGHWAY_INSTRUCTION_REGEX.containsMatchIn(step.instruction)) {
            return HIGHWAY_EXIT_MERGE_ZOOM
        }
        if (plan != null && plan.motorwayPointRanges.isNotEmpty() && plan.points.isNotEmpty()) {
            val target = LatLngPoint(step.maneuverLat, step.maneuverLng)
            val nearestIdx = findNearestVertexIndex(target, plan.points)
            if (nearestIdx >= 0 && plan.motorwayPointRanges.any { nearestIdx in it || (nearestIdx - 1) in it }) {
                return HIGHWAY_EXIT_MERGE_ZOOM
            }
        }
        return STANDARD_INTERSECTION_ZOOM
    }

    /**
     * Computes a deterministic signature for an [OpenRoutePlan] so thumbnail regeneration only
     * fires when the route geometry or step list actually changes.
     */
    fun computeRouteSignature(plan: OpenRoutePlan?): String {
        if (plan == null) return ""
        val firstPt = plan.points.firstOrNull()
        val lastPt = plan.points.lastOrNull()
        val stepHash = plan.steps.fold(17) { acc, step ->
            var h = acc
            h = 31 * h + step.maneuverDirection.ordinal
            h = 31 * h + (step.maneuverLat * 1e5).roundToInt()
            h = 31 * h + (step.maneuverLng * 1e5).roundToInt()
            h = 31 * h + step.instruction.hashCode()
            h
        }
        return buildString {
            append(plan.destination.placeId)
            append('|')
            append(plan.totalDistanceMeters)
            append('|')
            append(plan.points.size)
            append('|')
            append(plan.steps.size)
            append('|')
            append(stepHash)
            if (firstPt != null && lastPt != null) {
                append('|')
                append((firstPt.lat * 1e5).roundToInt())
                append(',')
                append((firstPt.lng * 1e5).roundToInt())
                append("->")
                append((lastPt.lat * 1e5).roundToInt())
                append(',')
                append((lastPt.lng * 1e5).roundToInt())
            }
        }
    }

    /**
     * Evaluates whether the active route, current step index, or Day/Night map theme has changed.
     * If unchanged, returns immediately without re-rendering.
     * If changed, schedules off-screen static [Bitmap] generation on [Dispatchers.Default] and
     * recycles superseded bitmaps cleanly once the new batch is published.
     */
    fun onNavigationOrThemeStateChanged(
        plan: OpenRoutePlan?,
        activeStepIndex: Int,
        isDarkMapTheme: Boolean,
        density: Float = 2.0f,
        onBatchPublished: ((IntersectionThumbnailBatch?) -> Unit)? = null
    ) {
        if (plan == null || plan.steps.isEmpty()) {
            clearAndRecycle(onBatchPublished)
            return
        }

        val clampedStepIdx = activeStepIndex.coerceIn(0, plan.steps.lastIndex)
        val nextKey = IntersectionThumbnailGenerationKey(
            routeSignature = computeRouteSignature(plan),
            activeStepIndex = clampedStepIdx,
            isDarkMapTheme = isDarkMapTheme
        )

        if (nextKey == lastCompletedKey && _currentBatch.value?.generationKey == nextKey) {
            return
        }

        activeRenderJob?.cancel()
        activeRenderJob = scope.launch(renderDispatcher) {
            val batch = renderBatchSync(
                plan = plan,
                activeStepIndex = clampedStepIdx,
                isDarkMapTheme = isDarkMapTheme,
                density = density,
                keyOverride = nextKey
            )
            publishBatchAndRecyclePrevious(batch, onBatchPublished)
        }
    }

    /**
     * Synchronously renders the primary (`84dp x 84dp`) and up to 4 subsequent (`56dp x 56dp`)
     * rounded-square intersection thumbnails and publishes them, recycling any superseded bitmaps.
     */
    suspend fun regenerateNow(
        plan: OpenRoutePlan?,
        activeStepIndex: Int,
        isDarkMapTheme: Boolean,
        density: Float = 2.0f,
        onBatchPublished: ((IntersectionThumbnailBatch?) -> Unit)? = null
    ): IntersectionThumbnailBatch? {
        if (plan == null || plan.steps.isEmpty()) {
            clearAndRecycle(onBatchPublished)
            return null
        }
        val clampedStepIdx = activeStepIndex.coerceIn(0, plan.steps.lastIndex)
        val nextKey = IntersectionThumbnailGenerationKey(
            routeSignature = computeRouteSignature(plan),
            activeStepIndex = clampedStepIdx,
            isDarkMapTheme = isDarkMapTheme
        )
        if (nextKey == lastCompletedKey && _currentBatch.value?.generationKey == nextKey) {
            return _currentBatch.value
        }
        activeRenderJob?.cancel()
        val batch = withContext(renderDispatcher) {
            renderBatchSync(
                plan = plan,
                activeStepIndex = clampedStepIdx,
                isDarkMapTheme = isDarkMapTheme,
                density = density,
                keyOverride = nextKey
            )
        }
        publishBatchAndRecyclePrevious(batch, onBatchPublished)
        return batch
    }

    /**
     * Pure synchronous batch renderer executing off-screen Canvas operations.
     */
    fun renderBatchSync(
        plan: OpenRoutePlan,
        activeStepIndex: Int,
        isDarkMapTheme: Boolean,
        density: Float = 2.0f,
        keyOverride: IntersectionThumbnailGenerationKey? = null
    ): IntersectionThumbnailBatch {
        val steps = plan.steps
        val clampedStepIdx = if (steps.isEmpty()) 0 else activeStepIndex.coerceIn(0, steps.lastIndex)
        val key = keyOverride ?: IntersectionThumbnailGenerationKey(
            routeSignature = computeRouteSignature(plan),
            activeStepIndex = clampedStepIdx,
            isDarkMapTheme = isDarkMapTheme
        )

        if (steps.isEmpty()) {
            return IntersectionThumbnailBatch(
                generationKey = key,
                primaryThumbnail = null,
                subsequentThumbnails = emptyList()
            )
        }

        val primaryStep = steps[clampedStepIdx]
        val primaryThumbnail = renderStepThumbnailSync(
            plan = plan,
            step = primaryStep,
            stepIndex = clampedStepIdx,
            sizeDp = PRIMARY_THUMBNAIL_SIZE_DP,
            isDarkMapTheme = isDarkMapTheme,
            density = density
        )

        val subsequent = ArrayList<IntersectionThumbnailItem>(MAX_SUBSEQUENT_THUMBNAILS)
        val maxSubsequentIdx = min(steps.lastIndex, clampedStepIdx + MAX_SUBSEQUENT_THUMBNAILS)
        for (idx in (clampedStepIdx + 1)..maxSubsequentIdx) {
            val item = renderStepThumbnailSync(
                plan = plan,
                step = steps[idx],
                stepIndex = idx,
                sizeDp = SUBSEQUENT_THUMBNAIL_SIZE_DP,
                isDarkMapTheme = isDarkMapTheme,
                density = density
            )
            subsequent.add(item)
        }

        return IntersectionThumbnailBatch(
            generationKey = key,
            primaryThumbnail = primaryThumbnail,
            subsequentThumbnails = subsequent
        )
    }

    /**
     * Renders a single static rounded-square [Bitmap] thumbnail for [step] at [sizeDp] (`84dp`
     * for primary turn, `56dp` for subsequent turns).
     */
    fun renderStepThumbnailSync(
        plan: OpenRoutePlan,
        step: OpenRouteStep,
        stepIndex: Int,
        sizeDp: Int,
        isDarkMapTheme: Boolean,
        density: Float = 2.0f
    ): IntersectionThumbnailItem {
        val safeDensity = density.takeIf { it.isFinite() && it > 0f } ?: 1.0f
        val sizePx = (sizeDp * safeDensity).roundToInt().coerceAtLeast(sizeDp)
        val zoomLevel = resolveZoomForStep(step, plan)
        val slice = extractLocalRouteSlice(
            plan = plan,
            stepIndex = stepIndex,
            beforeMeters = ROUTE_SLICE_BEFORE_METERS,
            afterMeters = ROUTE_SLICE_AFTER_METERS
        )
        val canvasRotationDeg = normalizeSignedDegrees(-slice.incomingBearingDeg)

        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val centerX = sizePx * 0.5f
        val centerY = sizePx * 0.5f
        val cornerRadiusPx = (if (sizeDp >= PRIMARY_THUMBNAIL_SIZE_DP) 14f else 10f) * safeDensity

        val clipPath = Path().apply {
            addRoundRect(
                RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()),
                cornerRadiusPx,
                cornerRadiusPx,
                Path.Direction.CW
            )
        }
        canvas.save()
        canvas.clipPath(clipPath)

        // 1. Base Day/Night canvas fill
        canvas.drawColor(MapThemeResolver.loadingBackgroundArgb(isDarkMapTheme))

        // 2. Rotate off-screen canvas heading-up (-incomingBearing) around the maneuver vertex
        canvas.save()
        canvas.rotate(canvasRotationDeg, centerX, centerY)

        // 3. Composite local static base map tiles from MapTileCacheManager (Day/Night only)
        val (cachedCount, fallbackCount) = drawBaseTilesCenteredOnManeuver(
            canvas = canvas,
            maneuverLat = step.maneuverLat,
            maneuverLng = step.maneuverLng,
            zoomLevel = zoomLevel,
            isDarkMapTheme = isDarkMapTheme,
            centerX = centerX,
            centerY = centerY,
            sizePx = sizePx,
            density = safeDensity
        )

        // 4. Project local route slice (~150m before to ~150m after vertex) and draw bold #00E5FF stroke + arrowhead + vertex dot
        drawLocalRouteSliceOnCanvas(
            canvas = canvas,
            slice = slice,
            zoomLevel = zoomLevel,
            isDarkMapTheme = isDarkMapTheme,
            centerX = centerX,
            centerY = centerY,
            sizePx = sizePx,
            sizeDp = sizeDp,
            density = safeDensity
        )

        canvas.restore() // Undo heading-up rotation for crisp border frame

        // 5. Subtle rounded-square border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 1f * safeDensity)
            color = if (isDarkMapTheme) Color.argb(110, 56, 189, 248) else Color.argb(95, 15, 23, 42)
        }
        val inset = borderPaint.strokeWidth * 0.5f
        canvas.drawRoundRect(
            RectF(inset, inset, sizePx - inset, sizePx - inset),
            cornerRadiusPx,
            cornerRadiusPx,
            borderPaint
        )
        canvas.restore()

        return IntersectionThumbnailItem(
            stepIndex = stepIndex,
            instruction = step.instruction,
            roadName = step.roadName,
            maneuverDirection = step.maneuverDirection,
            maneuverLat = step.maneuverLat,
            maneuverLng = step.maneuverLng,
            zoomLevel = zoomLevel,
            incomingBearingDeg = slice.incomingBearingDeg,
            outgoingBearingDeg = slice.outgoingBearingDeg,
            canvasRotationDeg = canvasRotationDeg,
            sizeDp = sizeDp,
            widthPx = sizePx,
            heightPx = sizePx,
            routeSlice = slice,
            cachedTilesComposited = cachedCount,
            fallbackTilesRendered = fallbackCount,
            bitmap = bitmap
        )
    }

    /**
     * Extracts the local route slice (`~150m` before to `~150m` after the maneuver vertex)
     * along [plan.points], computing the incoming approach bearing (for heading-up rotation)
     * and outgoing departure bearing (for the directional arrowhead).
     */
    fun extractLocalRouteSlice(
        plan: OpenRoutePlan,
        stepIndex: Int,
        beforeMeters: Double = ROUTE_SLICE_BEFORE_METERS,
        afterMeters: Double = ROUTE_SLICE_AFTER_METERS
    ): LocalRouteSlice {
        val steps = plan.steps
        val step = steps.getOrNull(stepIndex)
        val maneuverVertex = if (step != null) {
            LatLngPoint(step.maneuverLat, step.maneuverLng)
        } else {
            plan.points.firstOrNull() ?: LatLngPoint(0.0, 0.0)
        }

        val routePoints = plan.points
        val vertexIdx = findBestManeuverVertexIndex(
            plan = plan,
            stepIndex = stepIndex,
            maneuverVertex = maneuverVertex
        )

        // Walk backward up to ~150m along routePoints
        val incomingReversed = ArrayList<LatLngPoint>()
        incomingReversed.add(maneuverVertex)
        var accumulatedBefore = 0.0
        if (vertexIdx >= 0 && routePoints.size >= 2) {
            var cursorPt = maneuverVertex
            var idx = vertexIdx
            // If vertexIdx point is distinct from maneuverVertex, include segment to vertexIdx first if it lies behind
            if (idx > 0) {
                while (idx > 0 && accumulatedBefore < beforeMeters) {
                    val prevPt = routePoints[idx - 1]
                    val segLen = AheadFilter.haversineMeters(cursorPt, prevPt)
                    if (segLen <= 0.25) {
                        idx--
                        continue
                    }
                    val needed = beforeMeters - accumulatedBefore
                    if (segLen >= needed) {
                        val ratio = (needed / segLen).coerceIn(0.0, 1.0)
                        val interp = interpolateLatLng(cursorPt, prevPt, ratio)
                        incomingReversed.add(interp)
                        accumulatedBefore = beforeMeters
                        break
                    } else {
                        incomingReversed.add(prevPt)
                        accumulatedBefore += segLen
                        cursorPt = prevPt
                        idx--
                    }
                }
            }
        }

        // Fallback if incoming slice is too short (e.g., first step or sparse test route)
        if (accumulatedBefore < 12.0) {
            val referencePrev = steps.getOrNull(stepIndex - 1)?.let {
                LatLngPoint(it.maneuverLat, it.maneuverLng)
            }?.takeIf { AheadFilter.haversineMeters(it, maneuverVertex) > 2.0 }
                ?: routePoints.firstOrNull()?.takeIf { AheadFilter.haversineMeters(it, maneuverVertex) > 2.0 }

            val approachBearing = if (referencePrev != null) {
                AheadFilter.bearingDegrees(referencePrev, maneuverVertex)
            } else {
                val nextRef = steps.getOrNull(stepIndex + 1)?.let {
                    LatLngPoint(it.maneuverLat, it.maneuverLng)
                }?.takeIf { AheadFilter.haversineMeters(maneuverVertex, it) > 2.0 }
                    ?: routePoints.lastOrNull()?.takeIf { AheadFilter.haversineMeters(maneuverVertex, it) > 2.0 }
                nextRef?.let { AheadFilter.bearingDegrees(maneuverVertex, it) } ?: 0.0
            }
            val syntheticStart = offsetLatLngMeters(
                origin = maneuverVertex,
                bearingDeg = normalizeUnsignedDegrees(approachBearing + 180.0),
                distanceMeters = beforeMeters
            )
            incomingReversed.clear()
            incomingReversed.add(maneuverVertex)
            incomingReversed.add(syntheticStart)
            accumulatedBefore = beforeMeters
        }
        val incomingPoints = incomingReversed.reversed()

        // Compute incoming bearing approaching the maneuver vertex
        val incomingAnchor = findIncomingBearingAnchor(incomingPoints, maneuverVertex)
        val incomingBearingDeg = AheadFilter.bearingDegrees(incomingAnchor, maneuverVertex).toFloat()

        // Walk forward up to ~150m along routePoints
        val outgoingPoints = ArrayList<LatLngPoint>()
        outgoingPoints.add(maneuverVertex)
        var accumulatedAfter = 0.0
        if (vertexIdx >= 0 && routePoints.size >= 2) {
            var cursorPt = maneuverVertex
            var idx = vertexIdx
            while (idx < routePoints.lastIndex && accumulatedAfter < afterMeters) {
                val nextPt = routePoints[idx + 1]
                val segLen = AheadFilter.haversineMeters(cursorPt, nextPt)
                if (segLen <= 0.25) {
                    idx++
                    continue
                }
                val needed = afterMeters - accumulatedAfter
                if (segLen >= needed) {
                    val ratio = (needed / segLen).coerceIn(0.0, 1.0)
                    val interp = interpolateLatLng(cursorPt, nextPt, ratio)
                    outgoingPoints.add(interp)
                    accumulatedAfter = afterMeters
                    break
                } else {
                    outgoingPoints.add(nextPt)
                    accumulatedAfter += segLen
                    cursorPt = nextPt
                    idx++
                }
            }
        }

        val turnDelta = turnAngleOffsetForManeuver(step?.maneuverDirection ?: ManeuverDirection.STRAIGHT)
        if (accumulatedAfter < 12.0) {
            val departBearing = normalizeUnsignedDegrees(incomingBearingDeg.toDouble() + turnDelta)
            val syntheticEnd = offsetLatLngMeters(
                origin = maneuverVertex,
                bearingDeg = departBearing,
                distanceMeters = afterMeters
            )
            outgoingPoints.clear()
            outgoingPoints.add(maneuverVertex)
            outgoingPoints.add(syntheticEnd)
            accumulatedAfter = afterMeters
        }

        val outgoingPreLast = outgoingPoints.getOrNull((outgoingPoints.lastIndex - 1).coerceAtLeast(0)) ?: maneuverVertex
        val outgoingLast = outgoingPoints.lastOrNull() ?: maneuverVertex
        val outgoingBearingDeg = if (AheadFilter.haversineMeters(outgoingPreLast, outgoingLast) > 0.5) {
            AheadFilter.bearingDegrees(outgoingPreLast, outgoingLast).toFloat()
        } else {
            normalizeUnsignedDegrees(incomingBearingDeg.toDouble() + turnDelta).toFloat()
        }

        val allPoints = ArrayList<LatLngPoint>(incomingPoints.size + outgoingPoints.size - 1).apply {
            addAll(incomingPoints)
            for (i in 1 until outgoingPoints.size) {
                add(outgoingPoints[i])
            }
        }

        return LocalRouteSlice(
            maneuverVertex = maneuverVertex,
            incomingPoints = incomingPoints,
            outgoingPoints = outgoingPoints,
            allPoints = allPoints,
            incomingBearingDeg = incomingBearingDeg,
            outgoingBearingDeg = outgoingBearingDeg,
            beforeLengthMeters = accumulatedBefore,
            afterLengthMeters = accumulatedAfter
        )
    }

    private fun drawBaseTilesCenteredOnManeuver(
        canvas: Canvas,
        maneuverLat: Double,
        maneuverLng: Double,
        zoomLevel: Double,
        isDarkMapTheme: Boolean,
        centerX: Float,
        centerY: Float,
        sizePx: Int,
        density: Float
    ): Pair<Int, Int> {
        val intZoom = floor(zoomLevel).toInt().coerceIn(1, 20)
        val zoomScale = 2.0.pow(zoomLevel - intZoom.toDouble()).toFloat()
        val renderedTileSizePx = OSM_TILE_SIZE_PX * zoomScale

        val exactTileX = lonToTileX(maneuverLng, intZoom)
        val exactTileY = latToTileY(maneuverLat, intZoom)
        val centerTileX = floor(exactTileX).toInt()
        val centerTileY = floor(exactTileY).toInt()
        val fracX = (exactTileX - centerTileX).toFloat()
        val fracY = (exactTileY - centerTileY).toFloat()

        // Center tile's top-left pixel on the canvas
        val centerTileLeft = centerX - fracX * renderedTileSizePx
        val centerTileTop = centerY - fracY * renderedTileSizePx

        // Cover diagonal rotation bounding box
        val halfDiagonal = hypot(sizePx.toDouble(), sizePx.toDouble()).toFloat() * 0.55f
        val minBounds = centerX - halfDiagonal
        val maxBounds = centerX + halfDiagonal

        val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, 0.9f * density)
            color = MapThemeResolver.loadingGridLineArgb(isDarkMapTheme)
        }
        val minorRoadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, 1.6f * density)
            color = if (isDarkMapTheme) Color.argb(90, 38, 56, 84) else Color.argb(120, 186, 198, 214)
        }

        val maxTileIndex = (1 shl intZoom) - 1
        var cachedCount = 0
        var fallbackCount = 0

        for (dy in -1..1) {
            for (dx in -1..1) {
                val left = centerTileLeft + dx * renderedTileSizePx
                val top = centerTileTop + dy * renderedTileSizePx
                val right = left + renderedTileSizePx
                val bottom = top + renderedTileSizePx

                if (right < minBounds || left > maxBounds || bottom < minBounds || top > maxBounds) {
                    continue
                }

                val rawTileX = centerTileX + dx
                val rawTileY = centerTileY + dy
                val wrappedTileX = ((rawTileX % (maxTileIndex + 1)) + (maxTileIndex + 1)) % (maxTileIndex + 1)
                val validY = rawTileY in 0..maxTileIndex

                val tileBitmap = if (validY) {
                    MapTileCacheManager.loadCachedBaseTileBitmap(
                        isDark = isDarkMapTheme,
                        zoom = intZoom,
                        tileX = wrappedTileX,
                        tileY = rawTileY
                    )
                } else {
                    null
                }

                val destRect = RectF(left, top, right, bottom)
                if (tileBitmap != null && !tileBitmap.isRecycled) {
                    canvas.drawBitmap(tileBitmap, null, destRect, tilePaint)
                    cachedCount++
                } else {
                    fallbackCount++
                    drawFallbackGridTile(
                        canvas = canvas,
                        destRect = destRect,
                        gridPaint = gridPaint,
                        minorRoadPaint = minorRoadPaint
                    )
                }
            }
        }
        return cachedCount to fallbackCount
    }

    private fun drawFallbackGridTile(
        canvas: Canvas,
        destRect: RectF,
        gridPaint: Paint,
        minorRoadPaint: Paint
    ) {
        val step = destRect.width() / 4f
        if (step <= 2f) return
        for (i in 0..4) {
            val x = destRect.left + i * step
            val y = destRect.top + i * step
            val paint = if (i == 2) minorRoadPaint else gridPaint
            canvas.drawLine(x, destRect.top, x, destRect.bottom, paint)
            canvas.drawLine(destRect.left, y, destRect.right, y, paint)
        }
    }

    private fun drawLocalRouteSliceOnCanvas(
        canvas: Canvas,
        slice: LocalRouteSlice,
        zoomLevel: Double,
        isDarkMapTheme: Boolean,
        centerX: Float,
        centerY: Float,
        sizePx: Int,
        sizeDp: Int,
        density: Float
    ) {
        if (slice.allPoints.size < 2) return

        val isPrimary = sizeDp >= PRIMARY_THUMBNAIL_SIZE_DP
        // Compute Web Mercator meters-per-pixel ratio between 17.5 and 16.5 so highway exits
        // show a slightly wider corridor perspective while keeping the ~150m incoming/outgoing
        // slice and outgoing arrowhead framed inside the rounded thumbnail.
        val zoomSpanFactor = if (zoomLevel <= HIGHWAY_EXIT_MERGE_ZOOM + 0.1) 0.34f else 0.39f
        val maxVisualRadiusPx = sizePx * zoomSpanFactor
        val maxSliceRadiusMeters = maxOf(
            slice.beforeLengthMeters,
            slice.afterLengthMeters,
            ROUTE_SLICE_BEFORE_METERS
        ).coerceAtLeast(50.0)
        val pixelsPerMeter = (maxVisualRadiusPx / maxSliceRadiusMeters.toFloat()).coerceAtLeast(0.05f)

        val projectedPoints = slice.allPoints.map { pt ->
            projectMetersOffsetToCanvas(
                origin = slice.maneuverVertex,
                target = pt,
                centerX = centerX,
                centerY = centerY,
                pixelsPerMeter = pixelsPerMeter
            )
        }

        val routePath = Path()
        projectedPoints.forEachIndexed { idx, pt ->
            if (idx == 0) {
                routePath.moveTo(pt.x, pt.y)
            } else {
                routePath.lineTo(pt.x, pt.y)
            }
        }

        val strokeWidthPx = (if (isPrimary) 5.5f else 4.2f) * density
        val casingWidthPx = strokeWidthPx + (2.4f * density)

        val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = casingWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = if (isDarkMapTheme) ROUTE_CASING_DARK_ARGB else ROUTE_CASING_LIGHT_ARGB
        }

        val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = ROUTE_STROKE_COLOR_ARGB
        }

        // Draw route casing + bold #00E5FF stroke
        canvas.drawPath(routePath, casingPaint)
        canvas.drawPath(routePath, routePaint)

        // Draw crisp directional arrowhead at the outgoing end of the route slice
        val tipPt = projectedPoints.last()
        val prevPt = findDistinctPreviousPoint(projectedPoints, tipPt) ?: PointF(centerX, centerY)
        val dx = tipPt.x - prevPt.x
        val dy = tipPt.y - prevPt.y
        val angleDeg = if (hypot(dx.toDouble(), dy.toDouble()) > 0.5) {
            Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        } else {
            // In unrotated world space, bearing B maps to screen angle (B - 90°)
            slice.outgoingBearingDeg - 90f
        }

        val arrowLength = (if (isPrimary) 10.5f else 8.0f) * density
        val arrowHalfWidth = (if (isPrimary) 6.5f else 5.0f) * density

        val arrowPath = Path().apply {
            moveTo(arrowLength * 0.45f, 0f)
            lineTo(-arrowLength * 0.65f, -arrowHalfWidth)
            lineTo(-arrowLength * 0.35f, 0f)
            lineTo(-arrowLength * 0.65f, arrowHalfWidth)
            close()
        }
        val arrowMatrix = Matrix().apply {
            postRotate(angleDeg)
            postTranslate(tipPt.x, tipPt.y)
        }
        arrowPath.transform(arrowMatrix)

        val arrowCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * density
            strokeJoin = Paint.Join.ROUND
            color = if (isDarkMapTheme) ROUTE_CASING_DARK_ARGB else ROUTE_CASING_LIGHT_ARGB
        }
        val arrowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ROUTE_STROKE_COLOR_ARGB
        }
        canvas.drawPath(arrowPath, arrowCasingPaint)
        canvas.drawPath(arrowPath, arrowFillPaint)

        // Draw subtle maneuver vertex dot at (centerX, centerY)
        val outerDotRadius = (if (isPrimary) 4.2f else 3.2f) * density
        val innerDotRadius = (if (isPrimary) 2.2f else 1.7f) * density
        val outerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ROUTE_STROKE_COLOR_ARGB
        }
        val innerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = VERTEX_DOT_INNER_ARGB
        }
        canvas.drawCircle(centerX, centerY, outerDotRadius, outerDotPaint)
        canvas.drawCircle(centerX, centerY, innerDotRadius, innerDotPaint)
    }

    private fun projectMetersOffsetToCanvas(
        origin: LatLngPoint,
        target: LatLngPoint,
        centerX: Float,
        centerY: Float,
        pixelsPerMeter: Float
    ): PointF {
        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(Math.toRadians(origin.lat))).coerceAtLeast(1.0)
        val eastMeters = (target.lng - origin.lng) * metersPerDegLng
        val northMeters = (target.lat - origin.lat) * metersPerDegLat
        val x = centerX + (eastMeters * pixelsPerMeter).toFloat()
        val y = centerY - (northMeters * pixelsPerMeter).toFloat()
        return PointF(x, y)
    }

    private fun findDistinctPreviousPoint(points: List<PointF>, tip: PointF): PointF? {
        for (i in (points.lastIndex - 1) downTo 0) {
            val candidate = points[i]
            if (hypot((tip.x - candidate.x).toDouble(), (tip.y - candidate.y).toDouble()) > 1.5) {
                return candidate
            }
        }
        return null
    }

    private fun findIncomingBearingAnchor(
        incomingPoints: List<LatLngPoint>,
        maneuverVertex: LatLngPoint
    ): LatLngPoint {
        // Prefer a point ~20-60m before the maneuver vertex so local intersection approach tangent is accurate
        for (i in (incomingPoints.lastIndex - 1) downTo 0) {
            val candidate = incomingPoints[i]
            val dist = AheadFilter.haversineMeters(candidate, maneuverVertex)
            if (dist >= 15.0) {
                return candidate
            }
        }
        return incomingPoints.firstOrNull() ?: maneuverVertex
    }

    private fun findBestManeuverVertexIndex(
        plan: OpenRoutePlan,
        stepIndex: Int,
        maneuverVertex: LatLngPoint
    ): Int {
        val points = plan.points
        if (points.isEmpty()) return -1
        return findNearestVertexIndex(maneuverVertex, points)
    }

    private fun findNearestVertexIndex(target: LatLngPoint, points: List<LatLngPoint>): Int {
        if (points.isEmpty()) return -1
        var bestIdx = 0
        var bestDist = Double.MAX_VALUE
        for (i in points.indices) {
            val d = AheadFilter.haversineMeters(points[i], target)
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun interpolateLatLng(a: LatLngPoint, b: LatLngPoint, fraction: Double): LatLngPoint {
        val t = fraction.coerceIn(0.0, 1.0)
        return LatLngPoint(
            lat = a.lat + (b.lat - a.lat) * t,
            lng = a.lng + (b.lng - a.lng) * t
        )
    }

    private fun offsetLatLngMeters(
        origin: LatLngPoint,
        bearingDeg: Double,
        distanceMeters: Double
    ): LatLngPoint {
        val rad = Math.toRadians(bearingDeg)
        val northMeters = cos(rad) * distanceMeters
        val eastMeters = sin(rad) * distanceMeters
        val metersPerDegLat = 111_320.0
        val metersPerDegLng = (111_320.0 * cos(Math.toRadians(origin.lat))).coerceAtLeast(1.0)
        return LatLngPoint(
            lat = origin.lat + (northMeters / metersPerDegLat),
            lng = origin.lng + (eastMeters / metersPerDegLng)
        )
    }

    private fun turnAngleOffsetForManeuver(direction: ManeuverDirection): Double = when (direction) {
        ManeuverDirection.LEFT -> -90.0
        ManeuverDirection.RIGHT -> 90.0
        ManeuverDirection.SLIGHT_LEFT -> -45.0
        ManeuverDirection.SLIGHT_RIGHT -> 45.0
        ManeuverDirection.SHARP_LEFT -> -135.0
        ManeuverDirection.SHARP_RIGHT -> 135.0
        ManeuverDirection.U_TURN -> 180.0
        ManeuverDirection.RAMP_LEFT, ManeuverDirection.MERGE_LEFT, ManeuverDirection.FORK_LEFT -> -35.0
        ManeuverDirection.RAMP_RIGHT, ManeuverDirection.MERGE_RIGHT, ManeuverDirection.FORK_RIGHT -> 35.0
        ManeuverDirection.ROUNDABOUT,
        ManeuverDirection.STRAIGHT,
        ManeuverDirection.MERGE,
        ManeuverDirection.DEPART,
        ManeuverDirection.ARRIVE -> 0.0
    }

    private fun lonToTileX(lon: Double, zoom: Int): Double {
        val n = (1 shl zoom).toDouble()
        return ((lon + 180.0) / 360.0) * n
    }

    private fun latToTileY(lat: Double, zoom: Int): Double {
        val clampedLat = lat.coerceIn(-85.05112878, 85.05112878)
        val latRad = Math.toRadians(clampedLat)
        val n = (1 shl zoom).toDouble()
        return (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
    }

    private fun normalizeUnsignedDegrees(deg: Double): Double {
        val mod = deg % 360.0
        return if (mod < 0.0) mod + 360.0 else mod
    }

    private fun normalizeSignedDegrees(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    @Synchronized
    private fun publishBatchAndRecyclePrevious(
        nextBatch: IntersectionThumbnailBatch,
        onBatchPublished: ((IntersectionThumbnailBatch?) -> Unit)?
    ) {
        val previous = _currentBatch.value
        lastCompletedKey = nextBatch.generationKey
        regenerationCounter++
        _currentBatch.value = nextBatch
        onBatchPublished?.invoke(nextBatch)
        if (previous != null && previous !== nextBatch) {
            recycleBatch(previous)
        }
    }

    @Synchronized
    fun clearAndRecycle(onBatchPublished: ((IntersectionThumbnailBatch?) -> Unit)? = null) {
        activeRenderJob?.cancel()
        activeRenderJob = null
        val previous = _currentBatch.value
        lastCompletedKey = null
        _currentBatch.value = null
        onBatchPublished?.invoke(null)
        if (previous != null) {
            recycleBatch(previous)
        }
    }

    fun recycleBatch(batch: IntersectionThumbnailBatch?) {
        // Intentionally do not call Bitmap.recycle() on thumbnails handed to Jetpack Compose
        // ImageBitmap / RenderThread; dropping references allows GC to reclaim native pixel
        // memory safely once in-flight HWUI frames finish drawing.
        if (batch == null) return
    }

    internal fun resetForTesting(dispatcher: CoroutineDispatcher = Dispatchers.Default) {
        clearAndRecycle()
        regenerationCounter = 0L
        renderDispatcher = dispatcher
    }
}
