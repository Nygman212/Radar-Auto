package com.example.auto

import com.example.state.AaDisplayShapeClass
import com.example.state.AaDisplayShapeOverride
import com.example.state.AaRightControlsLayout
import com.example.state.AaSessionBarMode
import com.example.state.AaVehicleDisplayConfig
import com.example.state.ViewportBoundsPx
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-JVM persistent overhang classification derived from comparing active `visibleBounds` and
 * `stableBounds` against full surface dimensions.
 */
data class AaOverhangClassification(
    val detectedShape: AaDisplayShapeClass = AaDisplayShapeClass.STANDARD_RECT,
    val leftOverhangRatio: Float = 0f,
    val topOverhangRatio: Float = 0f,
    val rightOverhangRatio: Float = 0f,
    val bottomOverhangRatio: Float = 0f,
    val persistentLeftOverhangDp: Float = 0f,
    val persistentTopOverhangDp: Float = 0f,
    val persistentRightOverhangDp: Float = 0f,
    val persistentBottomOverhangDp: Float = 0f,
    val persistentLeftOverhangPx: Int = 0,
    val persistentTopOverhangPx: Int = 0,
    val persistentRightOverhangPx: Int = 0,
    val persistentBottomOverhangPx: Int = 0
)

/**
 * Latched display shape and right visible boundary keyed by `(width, height, dpi)` and
 * `stableBounds` so transient `visibleArea`-only changes (such as MapActionStrip wake/hide)
 * never churn shape classification or right-wing width budgets.
 */
data class AaShapeLatch(
    val surfaceKey: Long,
    val classification: AaOverhangClassification,
    val latchedVisibleRightPx: Int,
    val latchedStableBounds: ViewportBoundsPx?
)

/**
 * Anchor gravity for floating modal cards inside the full-surface FrameLayout overlay layer.
 */
enum class DialogAnchorGravity {
    TOP_END,
    TOP_CENTER,
    BOTTOM_START,
    BOTTOM_CENTER
}

/**
 * Width- and height-clamped pixel margins for floating modal cards after applying per-vehicle
 * `(dialogOffsetXDp, dialogOffsetYDp)` nudges.
 */
data class ClampedDialogMarginsPx(
    val leftMarginPx: Int,
    val topMarginPx: Int,
    val rightMarginPx: Int,
    val bottomMarginPx: Int
)

/**
 * Resolved per-frame pure-JVM display geometry combining hardware overhang classification,
 * per-vehicle overrides, Play-Compliant guardrails, and converted pixel trims/offsets.
 */
data class AaResolvedDisplayGeometry(
    val classification: AaOverhangClassification,
    val effectiveShape: AaDisplayShapeClass,
    val effectiveSessionBarMode: AaSessionBarMode,
    val effectiveRightControlsLayout: AaRightControlsLayout,
    val useRightWingOverhang: Boolean,
    val useCompactLeftTuckedSession: Boolean,
    val isHorizontalRightRail: Boolean,
    val wingWidthPx: Int,
    val topTrimPx: Int,
    val leftTrimPx: Int,
    val rightTrimPx: Int,
    val bottomTrimPx: Int,
    val dialogOffsetXPx: Int,
    val dialogOffsetYPx: Int
) {
    val detectedShape: AaDisplayShapeClass
        get() = classification.detectedShape
}

/**
 * Pure-JVM Android Auto display shape classifier, latch manager, wing-budget calculator, and
 * modal dialog margin clamper.
 */
object AaDisplayGeometryResolver {

    const val MIN_SAFE_DENSITY: Float = 0.75f
    const val MAX_SAFE_DENSITY: Float = 4.0f

    const val CIRCULAR_MIN_EDGE_RATIO: Float = 0.08f
    const val CIRCULAR_MIN_EDGE_DP: Float = 44f

    const val TRAPEZOID_MIN_SIDE_RATIO: Float = 0.075f
    const val TRAPEZOID_MIN_SIDE_DP: Float = 88f
    const val TRAPEZOID_MIN_SYMMETRY_RATIO: Float = 0.55f

    const val RIGHT_WING_MIN_RIGHT_RATIO: Float = 0.10f
    const val RIGHT_WING_MIN_RIGHT_DP: Float = 96f
    const val RIGHT_WING_MIN_ASYMMETRY_DELTA: Float = 0.05f

    fun computeSurfaceKey(
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
        surfaceDpi: Int
    ): Long =
        ((surfaceWidthPx.toLong() and 0xFFFFFFL) shl 40) or
            ((surfaceHeightPx.toLong() and 0xFFFFFFL) shl 16) or
            (surfaceDpi.toLong() and 0xFFFFL)

    /**
     * Classifies physical display mask geometry from persistent overhang insets present in both
     * [visibleBounds] and [stableBounds].
     *
     * OPUS-01 Guard: Returns [AaDisplayShapeClass.STANDARD_RECT] with safe finite ratios/dp
     * whenever surface dimensions are non-positive or [stableBounds] is null/empty, preventing
     * unconfirmed transient `visibleArea` insets from false-triggering non-rectangular layouts.
     */
    fun classifyDisplayShape(
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
        density: Float,
        visibleBounds: ViewportBoundsPx,
        stableBounds: ViewportBoundsPx?
    ): AaOverhangClassification {
        val safeDensity = (if (density.isFinite()) density else 1f).coerceAtLeast(MIN_SAFE_DENSITY)
        if (surfaceWidthPx <= 0 ||
            surfaceHeightPx <= 0 ||
            visibleBounds.isEmpty ||
            stableBounds == null ||
            stableBounds.isEmpty
        ) {
            return AaOverhangClassification(detectedShape = AaDisplayShapeClass.STANDARD_RECT)
        }

        val visLeft = visibleBounds.left.coerceIn(0, surfaceWidthPx)
        val visTop = visibleBounds.top.coerceIn(0, surfaceHeightPx)
        val visRight = (surfaceWidthPx - visibleBounds.right.coerceIn(0, surfaceWidthPx)).coerceAtLeast(0)
        val visBottom = (surfaceHeightPx - visibleBounds.bottom.coerceIn(0, surfaceHeightPx)).coerceAtLeast(0)

        val stableLeft = stableBounds.left.coerceIn(0, surfaceWidthPx)
        val stableTop = stableBounds.top.coerceIn(0, surfaceHeightPx)
        val stableRight = (surfaceWidthPx - stableBounds.right.coerceIn(0, surfaceWidthPx)).coerceAtLeast(0)
        val stableBottom = (surfaceHeightPx - stableBounds.bottom.coerceIn(0, surfaceHeightPx)).coerceAtLeast(0)

        val leftPx = min(visLeft, stableLeft)
        val topPx = min(visTop, stableTop)
        val rightPx = min(visRight, stableRight)
        val bottomPx = min(visBottom, stableBottom)

        val surfaceWf = surfaceWidthPx.toFloat()
        val surfaceHf = surfaceHeightPx.toFloat()
        val leftRatio = leftPx.toFloat() / surfaceWf
        val topRatio = topPx.toFloat() / surfaceHf
        val rightRatio = rightPx.toFloat() / surfaceWf
        val bottomRatio = bottomPx.toFloat() / surfaceHf

        val leftDp = leftPx.toFloat() / safeDensity
        val topDp = topPx.toFloat() / safeDensity
        val rightDp = rightPx.toFloat() / safeDensity
        val bottomDp = bottomPx.toFloat() / safeDensity

        val isCircularOrFourCorner =
            leftRatio >= CIRCULAR_MIN_EDGE_RATIO &&
                topRatio >= CIRCULAR_MIN_EDGE_RATIO &&
                rightRatio >= CIRCULAR_MIN_EDGE_RATIO &&
                bottomRatio >= CIRCULAR_MIN_EDGE_RATIO &&
                leftDp >= CIRCULAR_MIN_EDGE_DP &&
                topDp >= CIRCULAR_MIN_EDGE_DP &&
                rightDp >= CIRCULAR_MIN_EDGE_DP &&
                bottomDp >= CIRCULAR_MIN_EDGE_DP

        val maxSideRatio = max(leftRatio, rightRatio)
        val isSlantedTrapezoid = !isCircularOrFourCorner &&
            leftRatio >= TRAPEZOID_MIN_SIDE_RATIO &&
            rightRatio >= TRAPEZOID_MIN_SIDE_RATIO &&
            leftDp >= TRAPEZOID_MIN_SIDE_DP &&
            rightDp >= TRAPEZOID_MIN_SIDE_DP &&
            maxSideRatio > 0f &&
            (min(leftRatio, rightRatio) / maxSideRatio) >= TRAPEZOID_MIN_SYMMETRY_RATIO

        val isRightWingTeardrop = !isCircularOrFourCorner &&
            !isSlantedTrapezoid &&
            rightRatio >= RIGHT_WING_MIN_RIGHT_RATIO &&
            rightDp >= RIGHT_WING_MIN_RIGHT_DP &&
            (rightRatio - leftRatio) >= RIGHT_WING_MIN_ASYMMETRY_DELTA

        val detectedShape = when {
            isCircularOrFourCorner -> AaDisplayShapeClass.CIRCULAR_OR_FOUR_CORNER
            isSlantedTrapezoid -> AaDisplayShapeClass.SLANTED_TRAPEZOID
            isRightWingTeardrop -> AaDisplayShapeClass.RIGHT_WING_TEARDROP
            else -> AaDisplayShapeClass.STANDARD_RECT
        }

        return AaOverhangClassification(
            detectedShape = detectedShape,
            leftOverhangRatio = leftRatio,
            topOverhangRatio = topRatio,
            rightOverhangRatio = rightRatio,
            bottomOverhangRatio = bottomRatio,
            persistentLeftOverhangDp = leftDp,
            persistentTopOverhangDp = topDp,
            persistentRightOverhangDp = rightDp,
            persistentBottomOverhangDp = bottomDp,
            persistentLeftOverhangPx = leftPx,
            persistentTopOverhangPx = topPx,
            persistentRightOverhangPx = rightPx,
            persistentBottomOverhangPx = bottomPx
        )
    }

    /**
     * Resolves and latches [AaOverhangClassification] across frames so `visibleArea`-only
     * fluctuations (e.g. MapActionStrip wake/auto-hide) preserve both classification and
     * `latchedVisibleRightPx`.
     */
    fun resolveLatchedShape(
        previous: AaShapeLatch?,
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
        surfaceDpi: Int,
        density: Float,
        visibleBounds: ViewportBoundsPx,
        stableBounds: ViewportBoundsPx?,
        isStableAreaChange: Boolean = false
    ): AaShapeLatch {
        val surfaceKey = computeSurfaceKey(
            surfaceWidthPx = surfaceWidthPx,
            surfaceHeightPx = surfaceHeightPx,
            surfaceDpi = surfaceDpi
        )
        val shouldReclassify = previous == null ||
            previous.surfaceKey != surfaceKey ||
            isStableAreaChange ||
            previous.latchedStableBounds != stableBounds
        if (!shouldReclassify) {
            return previous
        }

        val classification = classifyDisplayShape(
            surfaceWidthPx = surfaceWidthPx,
            surfaceHeightPx = surfaceHeightPx,
            density = density,
            visibleBounds = visibleBounds,
            stableBounds = stableBounds
        )
        val safeWidth = surfaceWidthPx.coerceAtLeast(0)
        val latchedVisibleRightPx = (stableBounds?.right?.takeIf { it > 0 } ?: visibleBounds.right)
            .coerceIn(0, safeWidth)
        return AaShapeLatch(
            surfaceKey = surfaceKey,
            classification = classification,
            latchedVisibleRightPx = latchedVisibleRightPx,
            latchedStableBounds = stableBounds
        )
    }

    /**
     * Resolves effective display shape, session bar placement, right controls layout, wing
     * activation, and pixel trims/offsets for the active vehicle profile.
     */
    fun resolve(
        surfaceWidthPx: Int,
        surfaceHeightPx: Int,
        density: Float,
        visibleBounds: ViewportBoundsPx,
        stableBounds: ViewportBoundsPx?,
        config: AaVehicleDisplayConfig = AaVehicleDisplayConfig.DEFAULT,
        playCompliantModeEnabled: Boolean = false,
        latch: AaShapeLatch? = null
    ): AaResolvedDisplayGeometry {
        val safeDensity = (if (density.isFinite()) density else 1f)
            .coerceIn(MIN_SAFE_DENSITY, MAX_SAFE_DENSITY)
        val normalized = config.normalized()
        val classification = latch?.classification ?: classifyDisplayShape(
            surfaceWidthPx = surfaceWidthPx,
            surfaceHeightPx = surfaceHeightPx,
            density = safeDensity,
            visibleBounds = visibleBounds,
            stableBounds = stableBounds
        )
        val effectiveShape = normalized.shapeOverride.resolve(classification.detectedShape)
        val useRightWingOverhang = effectiveShape == AaDisplayShapeClass.RIGHT_WING_TEARDROP &&
            !playCompliantModeEnabled &&
            (normalized.shapeOverride == AaDisplayShapeOverride.RIGHT_WING_TEARDROP || normalized.autoWingConfirmed)
        val effectiveSessionBarMode = normalized.sessionBarMode.resolveEffective(
            effectiveShape = effectiveShape,
            playCompliantModeEnabled = playCompliantModeEnabled
        )
        val effectiveRightControlsLayout = normalized.rightControlsLayout.resolveEffective(
            effectiveShape = effectiveShape,
            playCompliantModeEnabled = playCompliantModeEnabled
        )
        val useCompactLeftTuckedSession = !playCompliantModeEnabled &&
            effectiveSessionBarMode == AaSessionBarMode.COMPACT_LEFT_TUCK
        val isHorizontalRightRail = !playCompliantModeEnabled &&
            effectiveRightControlsLayout == AaRightControlsLayout.HORIZONTAL_ABOVE_POD

        val effTopTrimDp = if (playCompliantModeEnabled) normalized.topTrimDp.coerceAtLeast(0) else normalized.topTrimDp
        val effLeftTrimDp = if (playCompliantModeEnabled) normalized.leftTrimDp.coerceAtLeast(0) else normalized.leftTrimDp
        val effRightTrimDp = if (playCompliantModeEnabled) normalized.rightTrimDp.coerceAtLeast(0) else normalized.rightTrimDp
        val effBottomTrimDp = if (playCompliantModeEnabled) normalized.bottomTrimDp.coerceAtLeast(0) else normalized.bottomTrimDp

        val topTrimPx = (effTopTrimDp * safeDensity).roundToInt()
        val leftTrimPx = (effLeftTrimDp * safeDensity).roundToInt()
        val rightTrimPx = (effRightTrimDp * safeDensity).roundToInt()
        val bottomTrimPx = (effBottomTrimDp * safeDensity).roundToInt()
        val dialogOffsetXPx = (normalized.dialogOffsetXDp * safeDensity).roundToInt()
        val dialogOffsetYPx = (normalized.dialogOffsetYDp * safeDensity).roundToInt()

        val safeWidth = surfaceWidthPx.coerceAtLeast(0)
        val fallbackVisibleRight = if (visibleBounds.isEmpty) {
            safeWidth
        } else {
            visibleBounds.right.coerceIn(0, safeWidth)
        }
        val latchedRight = latch?.latchedVisibleRightPx?.takeIf { it in 1..safeWidth }
            ?: fallbackVisibleRight
        val wingWidthPx = if (useRightWingOverhang) {
            (safeWidth - latchedRight).coerceAtLeast(0)
        } else {
            0
        }

        return AaResolvedDisplayGeometry(
            classification = classification,
            effectiveShape = effectiveShape,
            effectiveSessionBarMode = effectiveSessionBarMode,
            effectiveRightControlsLayout = effectiveRightControlsLayout,
            useRightWingOverhang = useRightWingOverhang,
            useCompactLeftTuckedSession = useCompactLeftTuckedSession,
            isHorizontalRightRail = isHorizontalRightRail,
            wingWidthPx = wingWidthPx,
            topTrimPx = topTrimPx,
            leftTrimPx = leftTrimPx,
            rightTrimPx = rightTrimPx,
            bottomTrimPx = bottomTrimPx,
            dialogOffsetXPx = dialogOffsetXPx,
            dialogOffsetYPx = dialogOffsetYPx
        )
    }

    /**
     * Computes the maximum pixel width available to the bottom-right telemetry pod inside the
     * right-wing overhang corridor (`latchedVisibleRightPx + gapPx .. surfaceWidthPx - bottomRightMarginPx`).
     * Returns `0` when no right-wing overhang corridor is active.
     */
    fun resolveWingRightClusterBudgetPx(
        surfaceWidthPx: Int,
        latchedVisibleRightPx: Int,
        bottomRightMarginPx: Int,
        gapPx: Int
    ): Int {
        if (surfaceWidthPx <= 0 || latchedVisibleRightPx <= 0 || latchedVisibleRightPx >= surfaceWidthPx) {
            return 0
        }
        return ((surfaceWidthPx - latchedVisibleRightPx) - bottomRightMarginPx - gapPx).coerceAtLeast(1)
    }

    /**
     * Applies `(offsetXPx, offsetYPx)` (`+X` = move right, `+Y` = move down) to a floating card's
     * base FrameLayout margins while clamping all edges strictly within [clampBounds] padded by
     * [minEdgePadPx].
     *
     * Handles FrameLayout's gravity-specific layout equations directly:
     * - [DialogAnchorGravity.TOP_END]: FrameLayout ignores `leftMargin` on `END` children, so both
     *   right-edge and left-edge bounds are enforced directly on `rightMarginPx`.
     * - [DialogAnchorGravity.BOTTOM_START]: FrameLayout ignores `rightMargin` on `START` children,
     *   so both left-edge and right-edge bounds are enforced directly on `leftMarginPx`.
     * - [DialogAnchorGravity.TOP_CENTER] & [DialogAnchorGravity.BOTTOM_CENTER]: FrameLayout centers
     *   with `childLeft = (containerW - cardW) / 2 + leftMargin - rightMargin`, so both individual
     *   margin floors and `(leftMargin - rightMargin)` span bounds are clamped symmetrically.
     */
    fun applyClampedDialogOffset(
        anchorGravity: DialogAnchorGravity,
        containerWidthPx: Int,
        containerHeightPx: Int,
        cardWidthPx: Int,
        estimatedCardHeightPx: Int,
        baseLeftMarginPx: Int,
        baseTopMarginPx: Int,
        baseRightMarginPx: Int,
        baseBottomMarginPx: Int,
        offsetXPx: Int,
        offsetYPx: Int,
        minEdgePadPx: Int,
        clampBounds: ViewportBoundsPx
    ): ClampedDialogMarginsPx {
        val safeContainerW = containerWidthPx.coerceAtLeast(0)
        val safeContainerH = containerHeightPx.coerceAtLeast(0)
        if (safeContainerW == 0 || safeContainerH == 0) {
            return ClampedDialogMarginsPx(
                leftMarginPx = baseLeftMarginPx.coerceAtLeast(0),
                topMarginPx = baseTopMarginPx.coerceAtLeast(0),
                rightMarginPx = baseRightMarginPx.coerceAtLeast(0),
                bottomMarginPx = baseBottomMarginPx.coerceAtLeast(0)
            )
        }

        val pad = minEdgePadPx.coerceAtLeast(0)
        val safeCardW = cardWidthPx.coerceAtLeast(0)
        val safeCardH = estimatedCardHeightPx.coerceAtLeast(0)

        val bLeft: Int
        val bTop: Int
        val bRight: Int
        val bBottom: Int
        if (clampBounds.isEmpty) {
            bLeft = 0
            bTop = 0
            bRight = safeContainerW
            bBottom = safeContainerH
        } else {
            bLeft = clampBounds.left.coerceIn(0, safeContainerW)
            bTop = clampBounds.top.coerceIn(0, safeContainerH)
            bRight = clampBounds.right.coerceIn(bLeft, safeContainerW)
            bBottom = clampBounds.bottom.coerceIn(bTop, safeContainerH)
        }

        val minLeftMargin = bLeft + pad
        val maxLeftMargin = (bRight - safeCardW - pad).coerceAtLeast(minLeftMargin)

        val minRightMargin = (safeContainerW - bRight).coerceAtLeast(0) + pad
        val maxRightMargin = (safeContainerW - safeCardW - bLeft - pad).coerceAtLeast(minRightMargin)

        val minTopMargin = bTop + pad
        val maxTopMargin = (bBottom - safeCardH - pad).coerceAtLeast(minTopMargin)

        val minBottomMargin = (safeContainerH - bBottom).coerceAtLeast(0) + pad
        val maxBottomMargin = (safeContainerH - safeCardH - bTop - pad).coerceAtLeast(minBottomMargin)

        fun clampCenteredHorizontalMargins(): Pair<Int, Int> {
            var left = (baseLeftMarginPx + offsetXPx).coerceAtLeast(minLeftMargin)
            var right = (baseRightMarginPx - offsetXPx).coerceAtLeast(minRightMargin)
            val centerBaseLeft = (safeContainerW - safeCardW) / 2
            val minDiff = minLeftMargin - centerBaseLeft
            val maxDiff = maxLeftMargin - centerBaseLeft
            if (left - right > maxDiff) {
                left = (right + maxDiff).coerceAtLeast(minLeftMargin)
                if (left - right > maxDiff) {
                    right = (left - maxDiff).coerceAtLeast(minRightMargin)
                }
            } else if (left - right < minDiff) {
                right = (left - minDiff).coerceAtLeast(minRightMargin)
                if (left - right < minDiff) {
                    left = (right + minDiff).coerceAtLeast(minLeftMargin)
                }
            }
            return left to right
        }

        return when (anchorGravity) {
            DialogAnchorGravity.TOP_END -> {
                val clampedRight = (baseRightMarginPx - offsetXPx).coerceIn(minRightMargin, maxRightMargin)
                val clampedTop = (baseTopMarginPx + offsetYPx).coerceIn(minTopMargin, maxTopMargin)
                ClampedDialogMarginsPx(
                    leftMarginPx = baseLeftMarginPx,
                    topMarginPx = clampedTop,
                    rightMarginPx = clampedRight,
                    bottomMarginPx = baseBottomMarginPx
                )
            }
            DialogAnchorGravity.TOP_CENTER -> {
                val (clampedLeft, clampedRight) = clampCenteredHorizontalMargins()
                val clampedTop = (baseTopMarginPx + offsetYPx).coerceIn(minTopMargin, maxTopMargin)
                ClampedDialogMarginsPx(
                    leftMarginPx = clampedLeft,
                    topMarginPx = clampedTop,
                    rightMarginPx = clampedRight,
                    bottomMarginPx = baseBottomMarginPx
                )
            }
            DialogAnchorGravity.BOTTOM_START -> {
                val clampedLeft = (baseLeftMarginPx + offsetXPx).coerceIn(minLeftMargin, maxLeftMargin)
                val clampedBottom = (baseBottomMarginPx - offsetYPx).coerceIn(minBottomMargin, maxBottomMargin)
                ClampedDialogMarginsPx(
                    leftMarginPx = clampedLeft,
                    topMarginPx = baseTopMarginPx,
                    rightMarginPx = baseRightMarginPx,
                    bottomMarginPx = clampedBottom
                )
            }
            DialogAnchorGravity.BOTTOM_CENTER -> {
                val (clampedLeft, clampedRight) = clampCenteredHorizontalMargins()
                val clampedBottom = (baseBottomMarginPx - offsetYPx).coerceIn(minBottomMargin, maxBottomMargin)
                ClampedDialogMarginsPx(
                    leftMarginPx = clampedLeft,
                    topMarginPx = baseTopMarginPx,
                    rightMarginPx = clampedRight,
                    bottomMarginPx = clampedBottom
                )
            }
        }
    }
}
