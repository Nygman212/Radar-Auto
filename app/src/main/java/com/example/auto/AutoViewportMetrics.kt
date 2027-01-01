package com.example.auto

import android.graphics.Rect
import com.example.state.AaDisplayShapeClass
import com.example.state.AaRightControlsLayout
import com.example.state.AaSessionBarMode
import com.example.state.AaVehicleDisplayConfig
import com.example.state.ViewportBoundsPx
import kotlin.math.roundToInt

/**
 * Display form-factor class derived strictly from the Android Auto surface's active
 * [visibleArea] dimensions (not fixed hardcoded aspect ratios).
 */
enum class AutoViewportClass {
    /** Ultrawide displays (aspect >= 2.0:1, e.g., BMW E93 10.33" Android 13 CIC, Lucid Air UX 3.0). */
    ULTRAWIDE,
    /** Standard landscape / 16:9 / 8" head units (e.g., Ford Flex 8" SYNC 3, rental units). */
    STANDARD_LANDSCAPE,
    /** Tall portrait displays (aspect <= 0.85:1, e.g., Mustang Mach-E 15.5" SYNC 4A). */
    PORTRAIT
}

/**
 * 2D map camera focal offset in surface pixels to keep the vehicle avatar centered within
 * the unobstructed visible corridor on ultrawide, portrait, and standard Android Auto screens.
 */
data class CameraFocalOffsetPx(
    val offsetX: Int,
    val offsetY: Int
)

/**
 * Pure-JVM 2D camera focal offset interpolator with zero Android framework timing calls.
 *
 * - Before initialization (prior to first [resetImmediate] or [updateTarget], or immediately
 *   following [clearForSurfaceRelease]), the first [updateTarget] snaps immediately to `target`.
 * - Once initialized (including after [resetImmediate]), [updateTarget] glides smoothly from the
 *   currently sampled `(offsetX, offsetY)` using [glideDownDurationMs] (`700 ms`) when
 *   `target.offsetY > current.offsetY` and [floatUpDurationMs] (`850 ms`) otherwise via
 *   [AutoViewportMetrics.cubicEaseInOut].
 */
class CameraFocalOffsetInterpolator(
    private val glideDownDurationMs: Long = AutoViewportMetrics.MOVING_GLIDE_DOWN_DURATION_MS,
    private val floatUpDurationMs: Long = AutoViewportMetrics.STATIONARY_FLOAT_UP_DURATION_MS
) {
    private val lock = Any()
    private var initialized: Boolean = false
    private var startOffset: CameraFocalOffsetPx = CameraFocalOffsetPx(0, 0)
    private var targetOffset: CameraFocalOffsetPx = CameraFocalOffsetPx(0, 0)
    private var animStartUptimeMs: Long = 0L
    private var activeDurationMs: Long = 0L

    fun updateTarget(
        target: CameraFocalOffsetPx,
        nowUptimeMs: Long,
        immediate: Boolean = false,
        customDurationMs: Long? = null
    ): CameraFocalOffsetPx = synchronized(lock) {
        if (!initialized || immediate) {
            initialized = true
            startOffset = target
            targetOffset = target
            animStartUptimeMs = nowUptimeMs
            activeDurationMs = 0L
            return@synchronized target
        }
        if (target == targetOffset) {
            val sampled = sampleLocked(nowUptimeMs)
            if (!isAnimatingLocked(nowUptimeMs)) {
                startOffset = targetOffset
                activeDurationMs = 0L
            }
            return@synchronized sampled
        }
        val current = sampleLocked(nowUptimeMs)
        if (current == target) {
            startOffset = target
            targetOffset = target
            animStartUptimeMs = nowUptimeMs
            activeDurationMs = 0L
            return@synchronized target
        }
        val resolvedDurationMs = (
            customDurationMs ?: if (target.offsetY > current.offsetY) {
                glideDownDurationMs
            } else {
                floatUpDurationMs
            }
            ).coerceAtLeast(0L)
        if (resolvedDurationMs <= 0L) {
            startOffset = target
            targetOffset = target
            animStartUptimeMs = nowUptimeMs
            activeDurationMs = 0L
            return@synchronized target
        }
        startOffset = current
        targetOffset = target
        animStartUptimeMs = nowUptimeMs
        activeDurationMs = resolvedDurationMs
        current
    }

    fun sample(nowUptimeMs: Long): CameraFocalOffsetPx = synchronized(lock) {
        sampleLocked(nowUptimeMs)
    }

    fun resetImmediate(
        offset: CameraFocalOffsetPx = CameraFocalOffsetPx(0, 0)
    ): CameraFocalOffsetPx = synchronized(lock) {
        initialized = true
        startOffset = offset
        targetOffset = offset
        animStartUptimeMs = 0L
        activeDurationMs = 0L
        offset
    }

    fun clearForSurfaceRelease() {
        synchronized(lock) {
            initialized = false
            startOffset = CameraFocalOffsetPx(0, 0)
            targetOffset = CameraFocalOffsetPx(0, 0)
            animStartUptimeMs = 0L
            activeDurationMs = 0L
        }
    }

    fun isAnimating(nowUptimeMs: Long): Boolean = synchronized(lock) {
        isAnimatingLocked(nowUptimeMs)
    }

    private fun sampleLocked(nowUptimeMs: Long): CameraFocalOffsetPx {
        if (!initialized) return CameraFocalOffsetPx(0, 0)
        if (activeDurationMs <= 0L || startOffset == targetOffset) return targetOffset
        if (nowUptimeMs <= animStartUptimeMs) return startOffset
        val elapsedMs = nowUptimeMs - animStartUptimeMs
        if (elapsedMs < 0L || elapsedMs >= activeDurationMs) return targetOffset
        val fraction = elapsedMs.toFloat() / activeDurationMs.toFloat()
        val eased = AutoViewportMetrics.cubicEaseInOut(fraction)
        val x = (startOffset.offsetX + (targetOffset.offsetX - startOffset.offsetX) * eased)
            .roundToInt()
        val y = (startOffset.offsetY + (targetOffset.offsetY - startOffset.offsetY) * eased)
            .roundToInt()
        return CameraFocalOffsetPx(offsetX = x, offsetY = y)
    }

    private fun isAnimatingLocked(nowUptimeMs: Long): Boolean {
        if (!initialized || activeDurationMs <= 0L || startOffset == targetOffset) return false
        if (nowUptimeMs <= animStartUptimeMs) return true
        val elapsedMs = nowUptimeMs - animStartUptimeMs
        return elapsedMs in 0L until activeDurationMs
    }
}

/**
 * Pure, deterministic multi-display viewport & aspect-ratio scaling calculator for the
 * Android Auto navigation surface.
 *
 * Driven directly by `SurfaceContainer` (`width`, `height`, `dpi`) and `SurfaceCallback`
 * (`onVisibleAreaChanged(Rect)` / `onStableAreaChanged(Rect)`):
 * - Prevents horizontal stretching on ultrawide screens (BMW E93 10.33" CIC, Lucid Air UX 3.0)
 *   by capping top navigation/session bar and threat banner widths inside `visibleArea`.
 * - Guarantees zero clipping on tall portrait (Mach-E 15.5" SYNC 4A) and compact 16:9 / 8"
 *   screens (Ford Flex SYNC 3 & rentals) by clamping every overlay strictly inside safe insets.
 * - Scales the top-down vehicle map avatar proportionally from visible dimensions & `densityDpi`.
 * - Computes 2D camera focal padding `(offsetX, offsetY)` accounting for asymmetric docks,
 *   side rails, top bars, and bottom telemetry clusters.
 */
data class AutoViewportMetrics(
    val surfaceWidthPx: Int,
    val surfaceHeightPx: Int,
    val surfaceDpi: Int,
    val surfaceDensity: Float,
    val visibleRect: Rect,
    val stableRect: Rect,
    val viewportClass: AutoViewportClass,
    val visibleAspectRatio: Float,
    val isCompactLowDpi: Boolean,
    val hudTextScaleMultiplier: Float,
    val zoomOffset: Double,
    val visibleLeftInsetPx: Int,
    val visibleTopInsetPx: Int,
    val visibleRightInsetPx: Int,
    val visibleBottomInsetPx: Int,
    val safeLeftInsetPx: Int,
    val safeRightInsetPx: Int,
    val safeBottomInsetPx: Int,
    val topContainerLeftMarginPx: Int,
    val topContainerTopMarginPx: Int,
    val topContainerRightMarginPx: Int,
    val topContainerWidthPx: Int,
    val topMergedBarMaxWidthPx: Int,
    val topActionStripClearancePx: Int,
    val topRowInterCardGapPx: Int,
    val topLeftTurnColumnMaxWidthPx: Int,
    val topRightSessionCardMaxWidthPx: Int,
    val rightRailTopOffsetPx: Int,
    val rightRailRightMarginPx: Int,
    val transientBannerTopMarginPx: Int,
    val threatBannerWidthPx: Int,
    val bottomLeftMarginPx: Int,
    val bottomRightMarginPx: Int,
    val bottomSafeMarginPx: Int,
    val fasterRoutePromptWidthPx: Int,
    val incidentOverlayWidthPx: Int,
    val tripSummaryWidthPx: Int,
    val routeOverviewWidthPx: Int,
    val routeOverviewLeftMarginPx: Int,
    val routeOverviewRightMarginPx: Int,
    val routeOverviewHorizontalEdgeMarginPx: Int,
    val vehicleAvatarSizeDp: Float,
    val vehicleAvatarSizePx: Int,
    val rightAlertRightMarginPx: Int = rightRailRightMarginPx + (RIGHT_RAIL_AND_GAP_DP * surfaceDensity).roundToInt(),
    val rightAlertMaxWidthPx: Int = threatBannerWidthPx,
    val topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE,
    val effectiveTopHudFontScale: Float = hudTextScaleMultiplier,
    val topBoxWidthMultiplier: Float = 1.0f,
    val availableTopRowWidthPx: Int = topMergedBarMaxWidthPx,
    val minCenterGapPx: Int = topRowInterCardGapPx,
    val isCompactHeightViewport: Boolean = isCompactLowDpi,
    val detectedShapeClass: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT,
    val effectiveShapeClass: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT,
    val effectiveSessionBarMode: AaSessionBarMode = AaSessionBarMode.STANDARD_TOP_RIGHT,
    val effectiveRightControlsLayout: AaRightControlsLayout = AaRightControlsLayout.VERTICAL_RAIL,
    val useRightWingOverhang: Boolean = false,
    val useCompactLeftTuckedSession: Boolean = false,
    val useCompactSessionWithAlertHide: Boolean = isCompactHeightViewport || useCompactLeftTuckedSession,
    val isHorizontalRightRail: Boolean = false,
    val wingWidthPx: Int = 0,
    val topCenterTransientRightMarginPx: Int = rightRailRightMarginPx + (64f * surfaceDensity).roundToInt(),
    val topTrimPx: Int = 0,
    val leftTrimPx: Int = 0,
    val rightTrimPx: Int = 0,
    val bottomTrimPx: Int = 0,
    val dialogOffsetXPx: Int = 0,
    val dialogOffsetYPx: Int = 0,
    val leftOverhangRatio: Float = 0f,
    val topOverhangRatio: Float = 0f,
    val rightOverhangRatio: Float = 0f,
    val bottomOverhangRatio: Float = 0f,
    val persistentLeftOverhangDp: Float = 0f,
    val persistentTopOverhangDp: Float = 0f,
    val persistentRightOverhangDp: Float = 0f,
    val persistentBottomOverhangDp: Float = 0f,
    val appliedDisplayConfig: AaVehicleDisplayConfig = AaVehicleDisplayConfig.DEFAULT
) {
    /**
     * Computes the exact right margin from the surface right edge so right-side alert overlays
     * (Multi-Bogey Radar Card, right-slot WzSabre banner, and Hotspot Countdown) strictly satisfy
     * `right <= actionRail.left - 10.dp` (within `8dp–12dp`) whenever the right action rail is
     * visible (even before `actionRail.left` is measured on first frame or when carContext density
     * exceeds virtual-surface density).
     */
    fun computeRightAlertRightMarginPx(
        actionRailLeftPx: Int = 0,
        actionRailWidthPx: Int = 0,
        isRailVisible: Boolean = actionRailLeftPx > 0 || actionRailWidthPx > 0,
        viewDensity: Float = surfaceDensity,
        containerWidthPx: Int = surfaceWidthPx
    ): Int {
        val effectiveVerticalRailActive = isRailVisible && !isHorizontalRightRail && !useRightWingOverhang
        val effectiveDensity = maxOf(surfaceDensity, viewDensity).coerceAtLeast(1f)
        val effectiveContainerW = containerWidthPx.takeIf { it > 0 } ?: surfaceWidthPx
        val gapPx = (RIGHT_ALERT_RAIL_GAP_DP * effectiveDensity).roundToInt()
        val mapActionStripLaneClearancePx = maxOf(
            visibleRightInsetPx,
            (ACTION_STRIP_CLEARANCE_DP * effectiveDensity).roundToInt()
        ) + gapPx
        val expectedRailWidthPx = if (actionRailWidthPx > 0) {
            actionRailWidthPx
        } else {
            val expectedDp = if (isCompactLowDpi) COMPACT_RIGHT_RAIL_WIDTH_DP else RIGHT_RAIL_WIDTH_DP
            (expectedDp * effectiveDensity).roundToInt()
        }
        val minRailClearanceMarginPx = if (effectiveVerticalRailActive) {
            maxOf(rightRailRightMarginPx + expectedRailWidthPx + gapPx, mapActionStripLaneClearancePx)
        } else {
            maxOf(rightAlertRightMarginPx, mapActionStripLaneClearancePx)
        }
        return if (effectiveVerticalRailActive && effectiveContainerW > 0 && actionRailLeftPx in 1 until effectiveContainerW) {
            maxOf(minRailClearanceMarginPx, (effectiveContainerW - actionRailLeftPx) + gapPx)
        } else {
            maxOf(rightAlertRightMarginPx, minRailClearanceMarginPx)
        }
    }

    /**
     * Computes the right-side alert column width constrained strictly within the available
     * corridor to the left of [AutoRightActionRailView] (`right <= actionRail.left - 10.dp`)
     * while preserving `topHudFontScale` and `playCompliantAaLayoutEnabled`.
     */
    fun computeRightAlertMaxWidthPx(
        actionRailLeftPx: Int = 0,
        actionRailWidthPx: Int = 0,
        isRailVisible: Boolean = actionRailLeftPx > 0 || actionRailWidthPx > 0,
        viewDensity: Float = surfaceDensity,
        containerWidthPx: Int = surfaceWidthPx
    ): Int {
        val effectiveRightMarginPx = computeRightAlertRightMarginPx(
            actionRailLeftPx = actionRailLeftPx,
            actionRailWidthPx = actionRailWidthPx,
            isRailVisible = isRailVisible,
            viewDensity = viewDensity,
            containerWidthPx = containerWidthPx
        )
        val effectiveContainerW = containerWidthPx.takeIf { it > 0 } ?: surfaceWidthPx
        if (effectiveContainerW <= 0) return rightAlertMaxWidthPx
        val effectiveDensity = maxOf(surfaceDensity, viewDensity).coerceAtLeast(1f)
        val minFloorPx = (140f * effectiveDensity).roundToInt()
        val availableCorridorPx = (effectiveContainerW - topContainerLeftMarginPx - effectiveRightMarginPx - minCenterGapPx)
            .coerceAtLeast(minFloorPx)
        return minOf(rightAlertMaxWidthPx, availableCorridorPx)
    }

    /**
     * Computes the end margin on the top merged HUD row (inside `topRightContainer`, whose right
     * margin is already `topContainerRightMarginPx = safeRightInsetPx + 8.dp`) so
     * `DrivingSessionPanelView` (`SESSION`) sits flush at the top safe inset (`topInset + 8.dp`)
     * and aligns its right edge clear of `AutoRightActionRailView` (`>= 10.dp` left of the Search
     * button rail, or strictly above the Search button with `>= 8.dp` vertical clearance).
     */
    fun computeSessionEndMarginFromRailPx(
        actionRailLeftPx: Int = 0,
        actionRailWidthPx: Int = 0,
        viewDensity: Float = surfaceDensity,
        containerWidthPx: Int = surfaceWidthPx,
        isRailVisible: Boolean = actionRailLeftPx > 0 || actionRailWidthPx > 0
    ): Int {
        if (useCompactLeftTuckedSession) return 0
        val effectiveVerticalRailActive = isRailVisible && !isHorizontalRightRail && !useRightWingOverhang
        val effectiveDensity = maxOf(surfaceDensity, viewDensity).coerceAtLeast(1f)
        val effectiveContainerW = containerWidthPx.takeIf { it > 0 } ?: surfaceWidthPx
        val gapPx = (RIGHT_ALERT_RAIL_GAP_DP * effectiveDensity).roundToInt()
        val defaultEndMarginPx = (rightAlertRightMarginPx - topContainerRightMarginPx).coerceAtLeast(0)
        return if (effectiveVerticalRailActive && effectiveContainerW > 0 && actionRailLeftPx in 1 until effectiveContainerW) {
            val containerRightPx = (effectiveContainerW - topContainerRightMarginPx).coerceAtLeast(0)
            maxOf(defaultEndMarginPx, (containerRightPx - (actionRailLeftPx - gapPx)).coerceAtLeast(0))
        } else {
            defaultEndMarginPx
        }
    }

    /**
     * Clamps the top margin of [AutoRightActionRailView] so its bottom edge (the Settings gear
     * button) stays at least `8.dp` above [bottomPodTopPx] (the top border of
     * [HudSpeedRadarGaugeView] / bottom-right telemetry pod) while keeping its top edge at least
     * `8.dp` below `visibleArea.top` (`topContainerTopMarginPx`).
     */
    fun clampRightRailTopOffsetPx(
        desiredTopPx: Int,
        railHeightPx: Int,
        bottomPodTopPx: Int
    ): Int {
        val minClearancePx = (8f * surfaceDensity.coerceAtLeast(1f)).roundToInt()
        val minTopPx = maxOf(topContainerTopMarginPx, visibleTopInsetPx + minClearancePx)
        if (bottomPodTopPx <= 0 || railHeightPx <= 0) {
            return maxOf(desiredTopPx, minTopPx)
        }
        val maxAllowedTopPx = (bottomPodTopPx - minClearancePx - railHeightPx)
            .coerceAtLeast(minTopPx)
        return desiredTopPx.coerceIn(minTopPx, maxAllowedTopPx)
    }
    /**
     * Computes 2D `(offsetX, offsetY)` focal padding in pixels for OSMDroid's `setMapCenterOffset`
     * so the vehicle avatar stays centered within the unobstructed region of [visibleRect] /
     * [stableRect]. When [isStationary] is true (`< 3 mph`), centers strictly within [stableRect]
     * below the top HUD card so it never crowds the top banner on short landscape displays.
     */
    fun computeCameraFocalOffset(
        topOccupiedPx: Int,
        bottomOccupiedPx: Int,
        leftOccupiedPx: Int = 0,
        rightOccupiedPx: Int = 0,
        isOverviewOrSummary: Boolean = false,
        isStationary: Boolean = false
    ): CameraFocalOffsetPx {
        if (isOverviewOrSummary || surfaceWidthPx <= 0 || surfaceHeightPx <= 0) {
            return CameraFocalOffsetPx(offsetX = 0, offsetY = 0)
        }

        if (isStationary) {
            val effLeft = maxOf(stableRect.left, leftOccupiedPx.coerceAtLeast(0))
                .coerceAtMost((surfaceWidthPx * 0.42f).roundToInt())
            val effRight = maxOf(surfaceWidthPx - stableRect.right, rightOccupiedPx.coerceAtLeast(0))
                .coerceAtMost((surfaceWidthPx * 0.42f).roundToInt())
            val stableCenterX = (effLeft + (surfaceWidthPx - effRight)) / 2f
            val maxShiftX = (surfaceWidthPx / 6).coerceAtLeast(0)
            val offsetX = (stableCenterX - surfaceWidthPx / 2f)
                .roundToInt()
                .coerceIn(-maxShiftX, maxShiftX)

            val stableTop = maxOf(stableRect.top, topOccupiedPx.coerceAtLeast(0))
                .coerceAtMost((surfaceHeightPx * 0.55f).roundToInt())
            val stableBottom = minOf(
                stableRect.bottom,
                surfaceHeightPx - bottomOccupiedPx.coerceAtLeast(0)
            ).coerceAtLeast(stableTop)
            val stableCenterY = (stableTop + stableBottom) / 2f
            val maxShiftY = (surfaceHeightPx / 4).coerceAtLeast(0)
            val offsetY = (stableCenterY - surfaceHeightPx / 2f)
                .roundToInt()
                .coerceIn(-maxShiftY, maxShiftY)

            return CameraFocalOffsetPx(offsetX = offsetX, offsetY = offsetY)
        }

        val effLeft = maxOf(visibleLeftInsetPx, leftOccupiedPx.coerceAtLeast(0))
            .coerceAtMost((surfaceWidthPx * 0.40f).roundToInt())
        val effRight = maxOf(visibleRightInsetPx, rightOccupiedPx.coerceAtLeast(0))
            .coerceAtMost((surfaceWidthPx * 0.40f).roundToInt())
        val unobstructedCenterX = (effLeft + (surfaceWidthPx - effRight)) / 2f
        val maxShiftX = (surfaceWidthPx / 6).coerceAtLeast(0)
        val offsetX = (unobstructedCenterX - surfaceWidthPx / 2f)
            .roundToInt()
            .coerceIn(-maxShiftX, maxShiftX)

        val effTop = maxOf(visibleTopInsetPx, topOccupiedPx.coerceAtLeast(0))
            .coerceAtMost((surfaceHeightPx * MAX_SAFE_CORRIDOR_INSET_FRACTION).roundToInt())
        val effBottom = maxOf(visibleBottomInsetPx, bottomOccupiedPx.coerceAtLeast(0))
            .coerceAtMost((surfaceHeightPx * MAX_SAFE_CORRIDOR_INSET_FRACTION).roundToInt())
        val offsetY = Companion.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = surfaceHeightPx,
            aaCarVerticalAnchorPct = appliedDisplayConfig.carVerticalAnchorPct,
            safeTopInsetPx = effTop,
            safeBottomInsetPx = effBottom
        )

        return CameraFocalOffsetPx(offsetX = offsetX, offsetY = offsetY)
    }

    /**
     * Resolves the vertical `offsetYPx` pixel distance from the true center of the map canvas
     * (`[canvasHeightPx] / 2f`) for [aaCarVerticalAnchorPct] (`50..80`), interpolated strictly
     * inside this viewport's unobstructed safe vertical corridor.
     */
    fun computeCarVerticalAnchorOffsetYPx(
        aaCarVerticalAnchorPct: Int = appliedDisplayConfig.carVerticalAnchorPct,
        topOccupiedPx: Int = topContainerTopMarginPx,
        bottomOccupiedPx: Int = bottomSafeMarginPx,
        canvasHeightPx: Int = surfaceHeightPx
    ): Int {
        val effHeight = if (canvasHeightPx > 0) canvasHeightPx else surfaceHeightPx
        if (effHeight <= 0) return 0
        val maxInsetPx = (effHeight * MAX_SAFE_CORRIDOR_INSET_FRACTION).roundToInt()
        val effTop = maxOf(
            visibleTopInsetPx,
            topContainerTopMarginPx,
            topOccupiedPx.coerceAtLeast(0)
        ).coerceIn(0, maxInsetPx)
        val effBottom = maxOf(
            visibleBottomInsetPx,
            safeBottomInsetPx,
            bottomSafeMarginPx,
            bottomOccupiedPx.coerceAtLeast(0)
        ).coerceIn(0, maxInsetPx)
        return Companion.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = effHeight,
            aaCarVerticalAnchorPct = aaCarVerticalAnchorPct,
            safeTopInsetPx = effTop,
            safeBottomInsetPx = effBottom
        )
    }

    /**
     * Returns true when [speedMph] should use stationary camera centering within [stableRect]
     * below the top HUD card: 0–5 mph on compact/low-DPI (SYNC 3), < 3 mph on standard/SYNC 4A.
     */
    fun isStationarySpeedMph(speedMph: Double): Boolean = if (isCompactLowDpi) {
        speedMph <= com.example.service.SpeedAutoZoomController.COMPACT_LOW_SPEED_MAX_MPH
    } else {
        speedMph < com.example.service.SpeedAutoZoomController.STATIONARY_SPEED_THRESHOLD_MPH
    }

    /**
     * Hysteresis-aware stationary camera state resolver preventing 3.0 / 5.0 mph threshold jitter
     * while preserving initial seed parity when [previousIsStationary] is `null`.
     */
    fun isStationarySpeedMph(
        speedMph: Double,
        previousIsStationary: Boolean?
    ): Boolean = Companion.resolveStationaryCameraStateWithHysteresis(
        speedMph = speedMph,
        previousIsStationary = previousIsStationary,
        isCompactLowDpi = isCompactLowDpi
    )

    /**
     * Applies per-vehicle `Map Icon Scale` (`1.0x / 1.25x / 1.5x / 2.0x / 2.5x`) directly on top of
     * the display-gated base avatar size:
     * - Compact/low-DPI (`isCompactLowDpi`): `clamp(14% * stableArea.height, 72..140)` × `mapIconScale`
     * - Standard / SYNC 4A (`!isCompactLowDpi`): native `104dp * surfaceDensity` × `mapIconScale`
     *   (keeping Mustang Mach-E default at `1.5x` / `156dp`).
     */
    fun resolveVehicleAvatarSizePx(mapIconScale: Float): Int {
        val clampedScale = mapIconScale.coerceIn(0.75f, 2.5f)
        val maxPx = if (isCompactLowDpi) AVATAR_SCALED_COMPACT_MAX_PX else AVATAR_SCALED_STANDARD_MAX_PX
        return (vehicleAvatarSizePx * clampedScale)
            .roundToInt()
            .coerceIn(AVATAR_MIN_SIZE_PX, maxPx)
    }

    companion object {
        private const val ULTRAWIDE_ASPECT_THRESHOLD = 2.0f
        private const val PORTRAIT_ASPECT_THRESHOLD = 0.85f
        const val COMPACT_LOW_DPI_SHORT_EDGE_PX: Int = 520
        const val COMPACT_LOW_DPI_MAX_DPI: Int = 160
        const val COMPACT_HEIGHT_VIEWPORT_MAX_DP: Float = 480f
        const val AVATAR_STABLE_HEIGHT_FRACTION: Float = 0.14f
        const val AVATAR_MIN_SIZE_PX: Int = 72
        const val AVATAR_MAX_SIZE_PX: Int = 140
        const val AVATAR_SCALED_COMPACT_MAX_PX: Int = 350
        const val AVATAR_SCALED_STANDARD_MAX_PX: Int = 680
        const val STANDARD_AVATAR_BASE_DP: Float = 104f
        private const val BEZEL_PAD_DP = 8f
        const val LEFT_SAFE_MARGIN_DP: Float = 12f
        const val TOP_LEFT_LAYERS_BUTTON_WIDTH_DP: Float = 56f
        const val TOP_LEFT_LAYERS_BUTTON_GAP_DP: Float = 12f
        private const val ROUTE_OVERVIEW_SIDE_PAD_DP = 16f
        private const val ACTION_STRIP_CLEARANCE_DP = 68f
        const val PLAY_COMPLIANT_ACTION_STRIP_HEIGHT_DP: Float = 76f
        const val PLAY_COMPLIANT_TRAVEL_ESTIMATE_HEIGHT_DP: Float = 68f
        const val PLAY_COMPLIANT_TRAVEL_ESTIMATE_GAP_DP: Float = 16f
        const val MIN_BOTTOM_CLUSTER_FLOAT_DP: Float = 16f
        const val PLAY_COMPLIANT_FLUSH_RIGHT_MARGIN_DP: Float = 14f
        const val PLAY_COMPLIANT_VISIBLE_RAIL_THRESHOLD_DP: Float = 16f
        const val PLAY_COMPLIANT_VISIBLE_RAIL_GAP_DP: Float = 10f
        private const val ULTRAWIDE_TOP_BAR_MAX_DP = 760f
        private const val THREAT_BANNER_MAX_DP = 224f
        private const val THREAT_BANNER_MIN_DP = 188f
        const val RIGHT_RAIL_WIDTH_DP: Float = 60f
        const val COMPACT_RIGHT_RAIL_WIDTH_DP: Float = 54f
        const val RIGHT_ALERT_RAIL_GAP_DP: Float = 10f
        private const val RIGHT_RAIL_AND_GAP_DP = 70f
        private const val FIXED_TOP_ROW_CLEARANCE_DP = 88f
        private const val COMPACT_TOP_ROW_CLEARANCE_DP = 78f
        const val STANDARD_TOP_ROW_GAP_DP: Float = 20f
        const val COMPACT_TOP_ROW_GAP_DP: Float = 8f
        const val MIN_TURN_SESSION_CLEARANCE_DP: Float = 16f
        const val STANDARD_LEFT_TURN_MAX_WIDTH_DP: Float = 340f
        const val COMPACT_LEFT_TURN_MAX_WIDTH_DP: Float = 264f
        const val UNIFORM_RIGHT_CARD_MAX_WIDTH_DP: Float = 224f
        const val COMPACT_UNIFORM_RIGHT_CARD_MAX_WIDTH_DP: Float = 204f
        private const val STANDARD_BOTTOM_FLOAT_DP = 18f
        private const val COMPACT_VERTICAL_BOTTOM_FLOAT_DP = 16f
        private const val PORTRAIT_CORNER_SAFE_INSET_DP = 18f
        const val MAX_SAFE_CORRIDOR_INSET_FRACTION: Float = 0.42f
        const val STANDARD_STATIONARY_ENTER_MPH: Double = 1.8
        const val STANDARD_MOVING_EXIT_MPH: Double = 3.8
        const val COMPACT_LOW_DPI_STATIONARY_ENTER_MPH: Double = 3.8
        const val COMPACT_LOW_DPI_MOVING_EXIT_MPH: Double = 5.8
        const val MOVING_GLIDE_DOWN_DURATION_MS: Long = 700L
        const val STATIONARY_FLOAT_UP_DURATION_MS: Long = 850L

        /**
         * Pure-JVM hysteresis resolver for stationary vs. moving camera centering:
         * - Non-finite or negative [speedMph] fails safe to stationary (`true`).
         * - Compact/low-DPI (`isCompactLowDpi == true`): `<= 3.8 mph -> true`, `>= 5.8 mph -> false`,
         *   deadband `(3.8, 5.8)` preserves `previousIsStationary ?: (speedMph <= 5.0)`.
         * - Standard (`isCompactLowDpi == false`): `<= 1.8 mph -> true`, `>= 3.8 mph -> false`,
         *   deadband `(1.8, 3.8)` preserves `previousIsStationary ?: (speedMph < 3.0)`.
         */
        fun resolveStationaryCameraStateWithHysteresis(
            speedMph: Double,
            previousIsStationary: Boolean? = null,
            isCompactLowDpi: Boolean = false
        ): Boolean {
            if (!speedMph.isFinite() || speedMph < 0.0) return true
            return if (isCompactLowDpi) {
                when {
                    speedMph <= COMPACT_LOW_DPI_STATIONARY_ENTER_MPH -> true
                    speedMph >= COMPACT_LOW_DPI_MOVING_EXIT_MPH -> false
                    else -> previousIsStationary
                        ?: (speedMph <= com.example.service.SpeedAutoZoomController.COMPACT_LOW_SPEED_MAX_MPH)
                }
            } else {
                when {
                    speedMph <= STANDARD_STATIONARY_ENTER_MPH -> true
                    speedMph >= STANDARD_MOVING_EXIT_MPH -> false
                    else -> previousIsStationary
                        ?: (speedMph < com.example.service.SpeedAutoZoomController.STATIONARY_SPEED_THRESHOLD_MPH)
                }
            }
        }

        /**
         * Pure-JVM symmetric cubic ease-in-out curve (`4 * t^3` for `t < 0.5f`,
         * `1 - (-2 * t + 2)^3 / 2` for `t >= 0.5f`), clamped strictly to `0f..1f`.
         */
        fun cubicEaseInOut(fraction: Float): Float {
            if (fraction.isNaN()) return 0f
            val t = fraction.coerceIn(0f, 1f)
            if (t <= 0f) return 0f
            if (t >= 1f) return 1f
            return if (t < 0.5f) {
                (4f * t * t * t).coerceIn(0f, 1f)
            } else {
                val u = -2f * t + 2f
                (1f - (u * u * u) / 2f).coerceIn(0f, 1f)
            }
        }

        /**
         * Pure-JVM vertical map-center offset helper mapping [aaCarVerticalAnchorPct] (`50..80`,
         * default `68`) to an exact `offsetYPx` pixel distance from the true vertical center of
         * the canvas (`[canvasHeightPx] / 2f`), interpolated strictly inside the unobstructed
         * safe vertical corridor `[safeTopInsetPx, canvasHeightPx - safeBottomInsetPx]`.
         *
         * - When `safeTopInsetPx == 0` and `safeBottomInsetPx == 0`:
         *   `50` -> `0 px` (true center), `68` -> `+0.18 * canvasHeightPx`, `80` -> `+0.30 * canvasHeightPx`.
         * - Returns `0` when [canvasHeightPx] `<= 0`.
         */
        fun computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx: Int,
            aaCarVerticalAnchorPct: Int = AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT,
            safeTopInsetPx: Int = 0,
            safeBottomInsetPx: Int = 0
        ): Int {
            val clampedPct = aaCarVerticalAnchorPct.coerceIn(
                AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
                AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
            )
            return computeCarVerticalAnchorOffsetYPxFractional(
                canvasHeightPx = canvasHeightPx,
                aaCarVerticalAnchorPct = clampedPct.toFloat(),
                safeTopInsetPx = safeTopInsetPx,
                safeBottomInsetPx = safeBottomInsetPx
            )
        }

        /**
         * Fractional pure-JVM vertical map-center offset helper mapping [aaCarVerticalAnchorPct]
         * (`50f..80f`) continuously inside `[safeTopInsetPx, canvasHeightPx - safeBottomInsetPx]`
         * for smooth preview and glide transitions without integer percentage stair-stepping.
         */
        fun computeCarVerticalAnchorOffsetYPxFractional(
            canvasHeightPx: Int,
            aaCarVerticalAnchorPct: Float,
            safeTopInsetPx: Int = 0,
            safeBottomInsetPx: Int = 0
        ): Int {
            if (canvasHeightPx <= 0) return 0
            val safePct = if (aaCarVerticalAnchorPct.isNaN()) {
                AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT.toFloat()
            } else {
                aaCarVerticalAnchorPct
            }
            val clampedPct = safePct.coerceIn(
                AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT.toFloat(),
                AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT.toFloat()
            )
            val cleanTop = safeTopInsetPx.coerceIn(0, canvasHeightPx)
            val cleanBottom = safeBottomInsetPx.coerceIn(0, canvasHeightPx)
            val rawCorridorTop = cleanTop.toFloat()
            val rawCorridorBottom = (canvasHeightPx - cleanBottom).toFloat()
            val corridorTop: Float
            val corridorBottom: Float
            if (rawCorridorTop <= rawCorridorBottom) {
                corridorTop = rawCorridorTop
                corridorBottom = rawCorridorBottom
            } else {
                val midpoint = ((rawCorridorTop + rawCorridorBottom) * 0.5f)
                    .coerceIn(0f, canvasHeightPx.toFloat())
                corridorTop = midpoint
                corridorBottom = midpoint
            }
            val anchorFraction = clampedPct / 100f
            val targetAnchorYPx = corridorTop + (corridorBottom - corridorTop) * anchorFraction
            val trueCanvasCenterYPx = canvasHeightPx * 0.5f
            val maxHalfCanvasPx = canvasHeightPx / 2
            return (targetAnchorYPx - trueCanvasCenterYPx)
                .roundToInt()
                .coerceIn(-maxHalfCanvasPx, maxHalfCanvasPx)
        }

        /**
         * Enforces the hard minimum bottom clearance floor for the bottom-left `REPORT` / `RISK` /
         * `+N min` cluster across both Custom HUD and Native Android Auto (`NavigationTemplate`) layouts:
         * anchors strictly above `min(visibleArea.bottom, stableArea.bottom)` with
         * `bottomMargin = max(bottomSafeInset, nativeTravelEstimateHeightIfPresent) + 16.dp`.
         */
        fun computeBottomLeftClusterTotalMarginPx(
            surfaceHeightPx: Int,
            visibleAreaBottomPx: Int,
            stableAreaBottomPx: Int,
            density: Float,
            hasNativeTravelEstimate: Boolean,
            bottomTrimPx: Int = 0
        ): Int {
            val safeDensity = density.coerceAtLeast(1f)
            val minFloatPx = (MIN_BOTTOM_CLUSTER_FLOAT_DP * safeDensity).roundToInt()
            val effVisibleBottom = if (surfaceHeightPx > 0 && visibleAreaBottomPx in 1..surfaceHeightPx) {
                visibleAreaBottomPx
            } else {
                surfaceHeightPx
            }
            val effStableBottom = if (surfaceHeightPx > 0 && stableAreaBottomPx in 1..surfaceHeightPx) {
                stableAreaBottomPx
            } else {
                surfaceHeightPx
            }
            val minSafeBottomY = minOf(effVisibleBottom, effStableBottom)
            val bottomSafeInsetPx = if (surfaceHeightPx > 0 && minSafeBottomY in 1..surfaceHeightPx) {
                (surfaceHeightPx - minSafeBottomY).coerceAtLeast(0)
            } else {
                0
            }
            val nativeTravelEstimateHeightPx = if (hasNativeTravelEstimate) {
                (PLAY_COMPLIANT_TRAVEL_ESTIMATE_HEIGHT_DP * safeDensity).roundToInt()
            } else {
                0
            }
            val baseTotalMarginPx = maxOf(bottomSafeInsetPx, nativeTravelEstimateHeightPx) + minFloatPx
            val minVisibleFloorPx = (surfaceHeightPx - effVisibleBottom).coerceAtLeast(0) +
                (4f * safeDensity).roundToInt()
            return (baseTotalMarginPx + bottomTrimPx).coerceAtLeast(minVisibleFloorPx)
        }

        fun compute(
            surfaceWidthPx: Int,
            surfaceHeightPx: Int,
            surfaceDpi: Int,
            visibleArea: Rect?,
            stableArea: Rect?,
            fallbackDensity: Float = 1.5f,
            topHudFontScale: Float = AutoHudTextFit.STANDARD_TEXT_SCALE,
            playCompliantModeEnabled: Boolean = false,
            aaDisplayConfig: AaVehicleDisplayConfig = AaVehicleDisplayConfig.DEFAULT,
            shapeLatch: AaShapeLatch? = null
        ): AutoViewportMetrics {
            val safeW = surfaceWidthPx.coerceAtLeast(0)
            val safeH = surfaceHeightPx.coerceAtLeast(0)
            val density = if (surfaceDpi > 0) {
                (surfaceDpi / 160f).coerceIn(0.75f, 4.0f)
            } else {
                fallbackDensity.coerceIn(0.75f, 4.0f)
            }
            val effectiveDpi = if (surfaceDpi > 0) surfaceDpi else (density * 160f).roundToInt()
            fun dp(value: Float): Int = (value * density).roundToInt()

            val fullRect = Rect(0, 0, safeW, safeH)
            val effectiveVisible = sanitizeAreaRect(visibleArea, fullRect)
            val effectiveStable = sanitizeAreaRect(stableArea, effectiveVisible)

            val visW = effectiveVisible.width().coerceAtLeast(1)
            val visH = effectiveVisible.height().coerceAtLeast(1)
            val aspectRatio = visW.toFloat() / visH.toFloat()
            val viewportClass = when {
                aspectRatio >= ULTRAWIDE_ASPECT_THRESHOLD -> AutoViewportClass.ULTRAWIDE
                aspectRatio <= PORTRAIT_ASPECT_THRESHOLD -> AutoViewportClass.PORTRAIT
                else -> AutoViewportClass.STANDARD_LANDSCAPE
            }

            // Compact/Low-DPI trigger (Ford Flex 800x480 SYNC 3 and similar displays)
            val isCompactLowDpi = (safeW > 0 && safeH > 0) &&
                (minOf(visW, visH) <= COMPACT_LOW_DPI_SHORT_EDGE_PX || effectiveDpi <= COMPACT_LOW_DPI_MAX_DPI)
            // Compact-height viewport trigger (720p landscape / DHU, 800x480 SYNC 3, Coolwalk split-screen)
            // while remaining false on tall portrait SYNC 4A (visibleHeightDp >= 480f).
            val isCompactHeightViewport = isCompactLowDpi ||
                (effectiveVisible.height() > 0 && (visH / density) < COMPACT_HEIGHT_VIEWPORT_MAX_DP)
            val hudTextScaleMultiplier = if (isCompactLowDpi) {
                AutoHudTextFit.COMPACT_LOW_DPI_TEXT_SCALE
            } else {
                AutoHudTextFit.STANDARD_TEXT_SCALE
            }
            val snappedTopHudFontScale = if (playCompliantModeEnabled) {
                AutoHudTextFit.STANDARD_TEXT_SCALE
            } else {
                com.example.state.TopHudFontScale.snap(topHudFontScale)
            }
            val effectiveTopHudFontScale = AutoHudTextFit.resolveEffectiveTopHudFontScale(
                topHudFontScale = snappedTopHudFontScale,
                isCompactLowDpi = isCompactLowDpi,
                playCompliantModeEnabled = playCompliantModeEnabled
            )
            val topBoxWidthMultiplier = AutoHudTextFit.resolveTopBoxWidthMultiplier(
                topHudFontScale = snappedTopHudFontScale,
                playCompliantModeEnabled = playCompliantModeEnabled
            )
            val zoomOffset = if (isCompactLowDpi) {
                com.example.service.SpeedAutoZoomController.COMPACT_LOW_DPI_ZOOM_OFFSET
            } else {
                0.0
            }

            val visLeftInset = effectiveVisible.left.coerceAtLeast(0)
            val visTopInset = effectiveVisible.top.coerceAtLeast(0)
            val visRightInset = (safeW - effectiveVisible.right).coerceAtLeast(0)
            val visBottomInset = (safeH - effectiveVisible.bottom).coerceAtLeast(0)

            val stableLeftInset = effectiveStable.left.coerceAtLeast(0)
            val stableTopInset = effectiveStable.top.coerceAtLeast(0)
            val stableRightInset = (safeW - effectiveStable.right).coerceAtLeast(0)
            val stableBottomInset = (safeH - effectiveStable.bottom).coerceAtLeast(0)

            val safeLeftInset = maxOf(visLeftInset, stableLeftInset)
            val safeTopInset = maxOf(visTopInset, stableTopInset)
            val safeRightInset = maxOf(visRightInset, stableRightInset)
            val safeBottomInset = maxOf(visBottomInset, stableBottomInset)

            val bezelPad = dp(BEZEL_PAD_DP)
            val layersGapPx = dp(TOP_LEFT_LAYERS_BUTTON_GAP_DP)
            val layersButtonWidthPx = dp(TOP_LEFT_LAYERS_BUTTON_WIDTH_DP)
            val actionStripClearance = dp(ACTION_STRIP_CLEARANCE_DP)

            val hasExplicitStableArea = stableArea != null && !stableArea.isEmpty
            val normalizedDisplayConfig = aaDisplayConfig.normalized()
            val visibleBoundsPx = effectiveVisible.toViewportBoundsPx()
            val stableBoundsPx = if (hasExplicitStableArea) effectiveStable.toViewportBoundsPx() else null
            val resolved = AaDisplayGeometryResolver.resolve(
                surfaceWidthPx = safeW,
                surfaceHeightPx = safeH,
                density = density,
                visibleBounds = visibleBoundsPx,
                stableBounds = stableBoundsPx,
                config = normalizedDisplayConfig,
                playCompliantModeEnabled = playCompliantModeEnabled,
                latch = shapeLatch
            )

            // Persistent system left inset (excludes NavigationTemplate's transient top-left Layers ActionStrip)
            val trueLeftSafeInset = if (hasExplicitStableArea) {
                stableLeftInset
            } else {
                0
            }
            val templateLeftDeltaPx = (visLeftInset - trueLeftSafeInset).coerceAtLeast(0)
            // Only reserve TOP_LEFT_LAYERS_BUTTON_WIDTH_DP (56dp) + TOP_LEFT_LAYERS_BUTTON_GAP_DP (12dp)
            // when Android Auto's left ActionStrip is actually visible (templateLeftDeltaPx > 0).
            // When Android Auto auto-hides the left ActionStrip (templateLeftDeltaPx == 0), collapse
            // cleanly to trueLeftSafeInset + 12dp so the top-left Free-Drive / Turn card sits flush
            // to the left safe edge instead of leaving a dead 68dp gap.
            val layersButtonRightPx = if (templateLeftDeltaPx > 0) {
                trueLeftSafeInset + templateLeftDeltaPx.coerceIn(dp(44f), layersButtonWidthPx)
            } else {
                trueLeftSafeInset
            }
            val baseTopContainerLeftMargin = if (playCompliantModeEnabled) {
                visLeftInset + bezelPad
            } else {
                layersButtonRightPx + if (templateLeftDeltaPx > 0) {
                    layersGapPx
                } else {
                    dp(LEFT_SAFE_MARGIN_DP)
                }
            }
            val topContainerLeftMargin = (baseTopContainerLeftMargin + resolved.leftTrimPx)
                .coerceAtLeast(bezelPad)

            // Strictly anchor both TopLeftCascadingTurnStackView and DrivingSessionPanelView (SESSION)
            // flush to the true top safe inset (topInset + 8.dp) with zero duplicate vertical padding
            // from NavigationTemplate's top-left ActionStrip header reservation (~35-40dp).
            // Step 9.9.5b-2: In Play-Compliant AA Layout mode, anchor top-right SESSION using ONLY
            // top-right ActionStrip clearance (never dragged down by the tall top-left native Turn Card's
            // stableArea.top), while preserving the 68dp right-edge clearance.
            val trueTopSafeInset = if (playCompliantModeEnabled) {
                val topRightSystemBarInset = if (visTopInset <= dp(PLAY_COMPLIANT_ACTION_STRIP_HEIGHT_DP)) {
                    visTopInset
                } else {
                    0
                }
                topRightSystemBarInset + dp(PLAY_COMPLIANT_ACTION_STRIP_HEIGHT_DP)
            } else {
                when {
                    hasExplicitStableArea -> minOf(visTopInset, stableTopInset)
                    visTopInset <= actionStripClearance -> 0
                    else -> visTopInset
                }
            }
            val topContainerTopMargin = (trueTopSafeInset + bezelPad + resolved.topTrimPx)
                .coerceAtLeast(dp(4f))
            // Anchor top row container >= 8.dp inside the right safe edge (never dragged into outer wing)
            val topContainerRightMargin = (if (playCompliantModeEnabled) visRightInset else safeRightInset) + bezelPad
            val topContainerWidth = (safeW - topContainerLeftMargin - topContainerRightMargin)
                .coerceAtLeast(dp(220f))

            val usableTopBarWidth = topContainerWidth.coerceAtLeast(dp(180f))

            // Cap max top HUD bar width inside stableArea on ultrawide screens so banners never stretch
            val topMergedBarMaxWidth = when {
                playCompliantModeEnabled -> usableTopBarWidth
                viewportClass == AutoViewportClass.ULTRAWIDE -> {
                    val proportionalCap = (visW * 0.72f).roundToInt()
                    val hardMaxPx = dp((ULTRAWIDE_TOP_BAR_MAX_DP * topBoxWidthMultiplier).coerceAtMost(880f))
                    val desiredCap = minOf(hardMaxPx, maxOf(dp(520f), proportionalCap))
                    minOf(usableTopBarWidth, desiredCap)
                }
                else -> usableTopBarWidth
            }

            // Bottom float & corner safe margin: keeps REPORT, RISK, +N min detour pill, and INSTANT MUTE clear of rounded corners
            val visibleHeightDp = visH / density
            val bottomFloatDp = if (isCompactLowDpi || visibleHeightDp < 440f) {
                COMPACT_VERTICAL_BOTTOM_FLOAT_DP
            } else {
                STANDARD_BOTTOM_FLOAT_DP
            }
            val bottomSafeMargin = (safeBottomInset + dp(bottomFloatDp) + resolved.bottomTrimPx)
                .coerceAtLeast(visBottomInset + dp(4f))

            // Explicit top offset & right margin for the decoupled vertical action rail aligned along safeRightInset + 8.dp
            val fixedTopRowClearance = dp(
                if (isCompactLowDpi) COMPACT_TOP_ROW_CLEARANCE_DP else FIXED_TOP_ROW_CLEARANCE_DP
            )
            val rawRightRailTopOffsetPx = topContainerTopMargin + fixedTopRowClearance
            val rightRailTopOffsetPx = if (isCompactLowDpi && safeH > 0) {
                val expectedRailH = AutoRightActionRailView.expectedHeightPx(density, isCompactLowDpi = true)
                val estimatedCompactPodH = dp(HudSpeedRadarGaugeView.COMPACT_POD_ESTIMATED_HEIGHT_DP)
                val estimatedPodTop = safeH - bottomSafeMargin - estimatedCompactPodH
                val minClearancePx = dp(8f)
                val minTopPx = maxOf(topContainerTopMargin, visTopInset + minClearancePx)
                val maxAllowedTopPx = (estimatedPodTop - minClearancePx - expectedRailH)
                    .coerceAtLeast(minTopPx)
                rawRightRailTopOffsetPx.coerceIn(minTopPx, maxAllowedTopPx)
            } else {
                rawRightRailTopOffsetPx
            }
            val wingSurfaceRightMarginPx = (dp(if (isCompactLowDpi) 16f else 18f) + resolved.rightTrimPx)
                .coerceIn(bezelPad, (safeW - dp(220f)).coerceAtLeast(bezelPad))
            val rightRailRightMarginPx = if (resolved.useRightWingOverhang) {
                wingSurfaceRightMarginPx
            } else {
                val baseRightRailMargin = (if (playCompliantModeEnabled) visRightInset else safeRightInset) + bezelPad
                (baseRightRailMargin + resolved.rightTrimPx).coerceAtLeast(bezelPad)
            }
            val transientBannerTopMarginPx = rawRightRailTopOffsetPx

            // Right-side column (SESSION + Multi-Bogey Radar + Waze/Hotspot alerts): aligned clear
            // of BOTH AutoRightActionRailView (`right <= actionRail.left - 10.dp`) and the full
            // 68dp Android Auto MapActionStrip lane (`+`, `-`, recenter, Layers) + 10dp gap when
            // surfaced on tap, while keeping alerts inside safeRightInset + bezelPad when wing overhang
            // or horizontal-above-pod controls are active.
            val mapActionStripLaneClearancePx = maxOf(visRightInset, actionStripClearance) + dp(RIGHT_ALERT_RAIL_GAP_DP)
            val hasVerticalRightRailInMainPane = !playCompliantModeEnabled &&
                !resolved.isHorizontalRightRail &&
                !resolved.useRightWingOverhang
            val rightAlertRightMarginPx = when {
                playCompliantModeEnabled || resolved.useRightWingOverhang -> {
                    maxOf(topContainerRightMargin, mapActionStripLaneClearancePx)
                }
                !hasVerticalRightRailInMainPane -> {
                    maxOf(topContainerRightMargin, rightRailRightMarginPx, mapActionStripLaneClearancePx)
                }
                else -> {
                    maxOf(
                        topContainerRightMargin,
                        rightRailRightMarginPx + dp(RIGHT_RAIL_WIDTH_DP + RIGHT_ALERT_RAIL_GAP_DP),
                        mapActionStripLaneClearancePx
                    )
                }
            }
            val sessionEndMarginFromRailPx = if (resolved.useCompactLeftTuckedSession) {
                0
            } else {
                (rightAlertRightMarginPx - topContainerRightMargin).coerceAtLeast(0)
            }
            val topCenterTransientRightMarginPx =
                (if (resolved.useRightWingOverhang) safeRightInset + bezelPad else rightRailRightMarginPx) +
                    if (resolved.isHorizontalRightRail && !playCompliantModeEnabled) 0 else dp(64f)

            // Hard horizontal viewport budget inside stableArea:
            // topLeftTurnColumnMaxWidthPx + topRightSessionCardMaxWidthPx <= availableTopRowWidthPx - minCenterGapPx
            // where minCenterGapPx >= 16dp (never 0).
            val topRowGapPx = dp(if (isCompactLowDpi) COMPACT_TOP_ROW_GAP_DP else STANDARD_TOP_ROW_GAP_DP)
            val minCenterGapPx = maxOf(topRowGapPx, dp(MIN_TURN_SESSION_CLEARANCE_DP)).coerceAtLeast(16)
            val availableTopRowWidthPx = (topMergedBarMaxWidth - sessionEndMarginFromRailPx)
                .coerceAtLeast(minCenterGapPx + dp(120f))
            val availableForTopCards = (availableTopRowWidthPx - minCenterGapPx).coerceAtLeast(0)

            val baseRightCardMaxPx = dp(
                if (isCompactLowDpi) COMPACT_UNIFORM_RIGHT_CARD_MAX_WIDTH_DP else UNIFORM_RIGHT_CARD_MAX_WIDTH_DP
            )
            val baseLeftCardMaxPx = dp(
                if (isCompactLowDpi) COMPACT_LEFT_TURN_MAX_WIDTH_DP else STANDARD_LEFT_TURN_MAX_WIDTH_DP
            )
            val desiredRightMaxPx = (baseRightCardMaxPx * topBoxWidthMultiplier).roundToInt().coerceAtLeast(1)
            val desiredLeftMaxPx = (baseLeftCardMaxPx * topBoxWidthMultiplier).roundToInt().coerceAtLeast(1)
            val totalDesiredTopCardsPx = desiredLeftMaxPx + desiredRightMaxPx

            val (topLeftTurnMaxW, topRightSessionMaxW) = if (totalDesiredTopCardsPx <= availableForTopCards) {
                desiredLeftMaxPx to desiredRightMaxPx
            } else {
                // Narrow viewport (Coolwalk split-screen or SYNC 3 <= 520px): clamp both widths proportionally
                // so top-left and top-right boxes never touch or overlap under any font scale.
                val clampedRight = ((availableForTopCards.toLong() * desiredRightMaxPx) / totalDesiredTopCardsPx)
                    .toInt()
                    .coerceIn(0, availableForTopCards)
                val clampedLeft = (availableForTopCards - clampedRight).coerceIn(0, availableForTopCards)
                clampedLeft to clampedRight
            }

            val usableAlertWidth = (safeW - topContainerLeftMargin - rightAlertRightMarginPx - minCenterGapPx)
                .coerceAtLeast(dp(140f))
            val threatBannerWidth = minOf(usableAlertWidth, desiredRightMaxPx)
            val rightAlertMaxWidthPx = minOf(
                usableAlertWidth,
                minOf(desiredRightMaxPx, topRightSessionMaxW)
            ).coerceAtLeast(minOf(usableAlertWidth, topRightSessionMaxW))

            val cornerSidePadDp = if (isCompactLowDpi) 10f else PORTRAIT_CORNER_SAFE_INSET_DP
            // Step 9.9.5b-2 Per-Corner Dynamic Native AA Alignment:
            // - Bottom-Left REPORT + RISK cluster sits flush along the left edge (12dp) directly above
            //   the native bottom-left Travel Estimate card, eliminating the stableArea.left double-offset
            //   that pushed it inboard into the center route corridor.
            // - Bottom-Right SPEED / LIMIT / R8 pod reacts dynamically to onVisibleAreaChanged (visRightInset):
            //   sliding flush to the right edge (14dp margin, within 12–16dp) whenever the native +/- rail
            //   auto-hides, and shifting inboard only while the native +/- rail is tapped/visible.
            val baseBottomLeftMargin = if (playCompliantModeEnabled) {
                dp(LEFT_SAFE_MARGIN_DP)
            } else {
                safeLeftInset + dp(if (isCompactLowDpi) 16f else 22f)
            }
            val bottomLeftMargin = (baseBottomLeftMargin + resolved.leftTrimPx)
                .coerceAtLeast(bezelPad)
            val bottomRightMargin = if (resolved.useRightWingOverhang) {
                wingSurfaceRightMarginPx
            } else {
                val baseBottomRightMargin = if (playCompliantModeEnabled) {
                    if (visRightInset > dp(PLAY_COMPLIANT_VISIBLE_RAIL_THRESHOLD_DP)) {
                        visRightInset + dp(PLAY_COMPLIANT_VISIBLE_RAIL_GAP_DP)
                    } else {
                        maxOf(visRightInset + bezelPad, dp(PLAY_COMPLIANT_FLUSH_RIGHT_MARGIN_DP))
                    }
                } else {
                    maxOf(dp(if (isCompactLowDpi) 16f else 18f), safeRightInset + dp(cornerSidePadDp))
                }
                (baseBottomRightMargin + resolved.rightTrimPx).coerceAtLeast(bezelPad)
            }

            val innerBottomUsableWidth = (safeW - bottomLeftMargin - bottomRightMargin)
                .coerceAtLeast(dp(220f))

            val fasterRoutePromptWidth = minOf(
                dp(332f),
                when (viewportClass) {
                    AutoViewportClass.PORTRAIT -> (innerBottomUsableWidth * 0.86f).roundToInt()
                    AutoViewportClass.ULTRAWIDE -> minOf(dp(332f), (innerBottomUsableWidth * 0.42f).roundToInt())
                    AutoViewportClass.STANDARD_LANDSCAPE -> (innerBottomUsableWidth * 0.58f).roundToInt()
                }.coerceAtLeast(dp(200f))
            ).coerceAtMost(innerBottomUsableWidth)

            val incidentOverlayWidth = minOf(dp(430f), innerBottomUsableWidth)

            val tripSummarySideMargin = maxOf(dp(16f), safeLeftInset + dp(16f), actionStripClearance)
            val tripSummaryRightMargin = maxOf(dp(16f), safeRightInset + dp(16f), actionStripClearance)
            val tripSummaryAvailable = (safeW - tripSummarySideMargin - tripSummaryRightMargin)
                .coerceAtLeast(dp(260f))
            val tripSummaryWidth = minOf(
                tripSummaryAvailable,
                dp(740f)
            )

            // Symmetric horizontal margins strictly inside stableArea so the bottom route-selection
            // card never clips on the left edge (even with asymmetric Coolwalk left docks)
            val stableW = effectiveStable.width().coerceAtLeast(0)
            val desiredEdgeMargin = dp(ROUTE_OVERVIEW_SIDE_PAD_DP)
            val maxEdgeMargin = ((stableW - dp(240f)) / 2).coerceAtLeast(0)
            val edgeMarginInsideStable = minOf(desiredEdgeMargin, maxEdgeMargin)
            val maxCardWidthInStable = (stableW - edgeMarginInsideStable * 2)
                .coerceAtLeast(minOf(stableW, dp(240f)))
            val routeOverviewWidth = when (viewportClass) {
                AutoViewportClass.ULTRAWIDE -> minOf(maxCardWidthInStable, dp(760f))
                else -> maxCardWidthInStable
            }
            val extraSlack = (stableW - routeOverviewWidth).coerceAtLeast(0)
            val symmetricSlackEachSide = extraSlack / 2
            val routeOverviewLeftMargin = effectiveStable.left + symmetricSlackEachSide
            val routeOverviewRightMargin = (safeW - effectiveStable.right).coerceAtLeast(0) + symmetricSlackEachSide

            // Strictly gated vehicle avatar base sizing:
            // - Compact/Low-DPI (<= 520px short edge or <= 160 dpi): 14% of stableArea.height clamped [72px, 140px]
            // - Standard / SYNC 4A (!isCompactLowDpi): preserve native 104dp base (1.5x Mach-E = exact 156dp)
            val stableH = effectiveStable.height().coerceAtLeast(0)
            val avatarSizePx = if (isCompactLowDpi) {
                if (stableH > 0) {
                    (stableH * AVATAR_STABLE_HEIGHT_FRACTION)
                        .roundToInt()
                        .coerceIn(AVATAR_MIN_SIZE_PX, AVATAR_MAX_SIZE_PX)
                } else {
                    AVATAR_MIN_SIZE_PX
                }
            } else {
                (STANDARD_AVATAR_BASE_DP * density).roundToInt().coerceAtLeast(AVATAR_MIN_SIZE_PX)
            }
            val avatarSizeDp = avatarSizePx / density

            return AutoViewportMetrics(
                surfaceWidthPx = safeW,
                surfaceHeightPx = safeH,
                surfaceDpi = effectiveDpi,
                surfaceDensity = density,
                visibleRect = effectiveVisible,
                stableRect = effectiveStable,
                viewportClass = viewportClass,
                visibleAspectRatio = aspectRatio,
                isCompactLowDpi = isCompactLowDpi,
                hudTextScaleMultiplier = hudTextScaleMultiplier,
                zoomOffset = zoomOffset,
                visibleLeftInsetPx = visLeftInset,
                visibleTopInsetPx = visTopInset,
                visibleRightInsetPx = visRightInset,
                visibleBottomInsetPx = visBottomInset,
                safeLeftInsetPx = safeLeftInset,
                safeRightInsetPx = safeRightInset,
                safeBottomInsetPx = safeBottomInset,
                topContainerLeftMarginPx = topContainerLeftMargin,
                topContainerTopMarginPx = topContainerTopMargin,
                topContainerRightMarginPx = topContainerRightMargin,
                topContainerWidthPx = topContainerWidth,
                topMergedBarMaxWidthPx = topMergedBarMaxWidth,
                topActionStripClearancePx = actionStripClearance,
                topRowInterCardGapPx = topRowGapPx,
                topLeftTurnColumnMaxWidthPx = topLeftTurnMaxW,
                topRightSessionCardMaxWidthPx = topRightSessionMaxW,
                rightRailTopOffsetPx = rightRailTopOffsetPx,
                rightRailRightMarginPx = rightRailRightMarginPx,
                transientBannerTopMarginPx = transientBannerTopMarginPx,
                threatBannerWidthPx = threatBannerWidth,
                bottomLeftMarginPx = bottomLeftMargin,
                bottomRightMarginPx = bottomRightMargin,
                bottomSafeMarginPx = bottomSafeMargin,
                fasterRoutePromptWidthPx = fasterRoutePromptWidth,
                incidentOverlayWidthPx = incidentOverlayWidth,
                tripSummaryWidthPx = tripSummaryWidth,
                routeOverviewWidthPx = routeOverviewWidth,
                routeOverviewLeftMarginPx = routeOverviewLeftMargin,
                routeOverviewRightMarginPx = routeOverviewRightMargin,
                routeOverviewHorizontalEdgeMarginPx = symmetricSlackEachSide,
                vehicleAvatarSizeDp = avatarSizeDp,
                vehicleAvatarSizePx = avatarSizePx,
                rightAlertRightMarginPx = rightAlertRightMarginPx,
                rightAlertMaxWidthPx = rightAlertMaxWidthPx,
                topHudFontScale = snappedTopHudFontScale,
                effectiveTopHudFontScale = effectiveTopHudFontScale,
                topBoxWidthMultiplier = topBoxWidthMultiplier,
                availableTopRowWidthPx = availableTopRowWidthPx,
                minCenterGapPx = minCenterGapPx,
                isCompactHeightViewport = isCompactHeightViewport,
                detectedShapeClass = resolved.classification.detectedShape,
                effectiveShapeClass = resolved.effectiveShape,
                effectiveSessionBarMode = resolved.effectiveSessionBarMode,
                effectiveRightControlsLayout = resolved.effectiveRightControlsLayout,
                useRightWingOverhang = resolved.useRightWingOverhang,
                useCompactLeftTuckedSession = resolved.useCompactLeftTuckedSession,
                useCompactSessionWithAlertHide = isCompactHeightViewport || resolved.useCompactLeftTuckedSession,
                isHorizontalRightRail = resolved.isHorizontalRightRail,
                wingWidthPx = resolved.wingWidthPx,
                topCenterTransientRightMarginPx = topCenterTransientRightMarginPx,
                topTrimPx = resolved.topTrimPx,
                leftTrimPx = resolved.leftTrimPx,
                rightTrimPx = resolved.rightTrimPx,
                bottomTrimPx = resolved.bottomTrimPx,
                dialogOffsetXPx = resolved.dialogOffsetXPx,
                dialogOffsetYPx = resolved.dialogOffsetYPx,
                leftOverhangRatio = resolved.classification.leftOverhangRatio,
                topOverhangRatio = resolved.classification.topOverhangRatio,
                rightOverhangRatio = resolved.classification.rightOverhangRatio,
                bottomOverhangRatio = resolved.classification.bottomOverhangRatio,
                persistentLeftOverhangDp = resolved.classification.persistentLeftOverhangDp,
                persistentTopOverhangDp = resolved.classification.persistentTopOverhangDp,
                persistentRightOverhangDp = resolved.classification.persistentRightOverhangDp,
                persistentBottomOverhangDp = resolved.classification.persistentBottomOverhangDp,
                appliedDisplayConfig = normalizedDisplayConfig
            )
        }

        private fun Rect.toViewportBoundsPx(): ViewportBoundsPx =
            ViewportBoundsPx(left = left, top = top, right = right, bottom = bottom)

        private fun sanitizeAreaRect(candidate: Rect?, bounds: Rect): Rect {
            if (bounds.width() <= 0 || bounds.height() <= 0) return Rect(0, 0, 0, 0)
            if (candidate == null || candidate.isEmpty) return Rect(bounds)
            val left = candidate.left.coerceIn(bounds.left, bounds.right)
            val top = candidate.top.coerceIn(bounds.top, bounds.bottom)
            val right = candidate.right.coerceIn(left, bounds.right)
            val bottom = candidate.bottom.coerceIn(top, bounds.bottom)
            val clamped = Rect(left, top, right, bottom)
            return if (clamped.width() >= 120 && clamped.height() >= 120) clamped else Rect(bounds)
        }
    }
}
