package com.example.auto

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import kotlin.math.roundToInt

/**
 * Safe text-fitting helpers for Android Auto compact/low-DPI displays (e.g., Ford Flex 800x480
 * SYNC 3 @ 120-160 dpi) so 1.2x enlarged HUD typography stays single-line and never clips.
 */
object AutoHudTextFit {

    const val COMPACT_LOW_DPI_TEXT_SCALE: Float = 1.2f
    const val STANDARD_TEXT_SCALE: Float = 1.0f
    const val LARGE_TOP_BOX_WIDTH_MULTIPLIER: Float = 1.10f
    const val XL_TOP_BOX_WIDTH_MULTIPLIER: Float = 1.20f
    const val COMPACT_CARD_PADDING_DP: Float = 6f
    const val COMPACT_CARD_VERTICAL_PADDING_DP: Float = 5f

    /**
     * Resolves the effective top-box typography multiplier combining the user's Top HUD Text Size
     * preset (`1.0f`, `1.15f`, `1.30f`) with SYNC 3 compact/low-DPI rules without runaway
     * double-scaling (`1.20 * 1.30 = 1.56x`).
     *
     * When [playCompliantModeEnabled] is true (Step 9.8.3b hook), user top-box font scaling is
     * cleanly bypassed (`1.0f` user scale).
     */
    fun resolveEffectiveTopHudFontScale(
        topHudFontScale: Float,
        isCompactLowDpi: Boolean,
        playCompliantModeEnabled: Boolean = false
    ): Float {
        val snappedUserScale = if (playCompliantModeEnabled) {
            STANDARD_TEXT_SCALE
        } else {
            com.example.state.TopHudFontScale.snap(topHudFontScale)
        }
        return if (!isCompactLowDpi) {
            snappedUserScale
        } else {
            // Smoothly blend compact/low-DPI 1.20x baseline with Large (1.15x -> 1.28x) and XL (1.30x -> 1.36x)
            when {
                snappedUserScale >= 1.25f -> 1.36f
                snappedUserScale >= 1.10f -> 1.28f
                else -> COMPACT_LOW_DPI_TEXT_SCALE
            }
        }
    }

    /**
     * Resolves the pre-clamp horizontal box width expansion factor for top-left and top-right
     * Android Auto HUD containers:
     * - `Standard (1.0x)` -> `1.00f` (exact baseline width)
     * - `Large (1.15x)` -> `1.10f` (+10% target max width before center-gap budget clamp)
     * - `XL (1.30x)` -> `1.20f` (+20% target max width before center-gap budget clamp)
     * - Bypassed (`1.00f`) when [playCompliantModeEnabled] is true.
     */
    fun resolveTopBoxWidthMultiplier(
        topHudFontScale: Float,
        playCompliantModeEnabled: Boolean = false
    ): Float {
        if (playCompliantModeEnabled) return 1.0f
        val snapped = com.example.state.TopHudFontScale.snap(topHudFontScale)
        return when {
            snapped >= 1.25f -> XL_TOP_BOX_WIDTH_MULTIPLIER
            snapped >= 1.10f -> LARGE_TOP_BOX_WIDTH_MULTIPLIER
            else -> 1.0f
        }
    }

    /**
     * Measures single-line width for [text], using [Layout.getDesiredWidth] whenever a
     * [ReplacementSpan] (such as an inline route-shield [android.text.style.ImageSpan]) is present,
     * and falling back safely to [Paint.measureText] for plain or color-only text.
     */
    fun measureSpanAwareTextWidthPx(
        paint: Paint,
        text: CharSequence
    ): Float {
        if (text.isEmpty()) return 0f
        val hasReplacementSpan = text is Spanned &&
            text.getSpans(0, text.length, ReplacementSpan::class.java).isNotEmpty()
        if (hasReplacementSpan) {
            val textPaint = if (paint is TextPaint) paint else TextPaint(paint)
            val desired = Layout.getDesiredWidth(text, textPaint)
            if (desired.isFinite() && desired > 0f) return desired
        }
        val measured = paint.measureText(text, 0, text.length)
        return if (measured.isFinite() && measured > 0f) measured else 0f
    }

    /**
     * Computes the largest text size <= [desiredSizePx] (stepping down to [minSizePx]) that fits
     * [text] cleanly within [maxWidthPx] on a single line.
     */
    fun fitSingleLinePaintTextSize(
        paint: Paint,
        text: String,
        desiredSizePx: Float,
        minSizePx: Float,
        maxWidthPx: Float
    ): Float = fitSingleLinePaintTextSize(
        paint = paint,
        text = text as CharSequence,
        desiredSizePx = desiredSizePx,
        minSizePx = minSizePx,
        maxWidthPx = maxWidthPx
    )

    /**
     * Span-aware [CharSequence] overload computing the largest text size <= [desiredSizePx]
     * (stepping down to [minSizePx]) that fits [text] — including inline shield
     * [ReplacementSpan]s — within [maxWidthPx] on a single line via [Layout.getDesiredWidth].
     */
    fun fitSingleLinePaintTextSize(
        paint: Paint,
        text: CharSequence,
        desiredSizePx: Float,
        minSizePx: Float,
        maxWidthPx: Float
    ): Float {
        if (text.isEmpty() || maxWidthPx <= 0f) return desiredSizePx
        val safeMin = minSizePx.coerceAtLeast(1f).coerceAtMost(desiredSizePx)
        paint.textSize = desiredSizePx
        val measured = measureSpanAwareTextWidthPx(paint, text)
        if (measured <= maxWidthPx || measured <= 0f) {
            return desiredSizePx
        }
        val scaled = (desiredSizePx * (maxWidthPx / measured) * 0.98f)
            .coerceIn(safeMin, desiredSizePx)
        paint.textSize = scaled
        // One conservative check in case hinting widens glyphs slightly
        if (measureSpanAwareTextWidthPx(paint, text) > maxWidthPx && scaled > safeMin) {
            val tightened = (scaled * 0.95f).coerceAtLeast(safeMin)
            paint.textSize = tightened
            return tightened
        }
        return scaled
    }

    /**
     * Applies scaled single-line auto-fit sizing to a [TextView] when compact/low-DPI scaling or
     * a user Top HUD Text Size preset (`1.15x` / `1.30x`) is active, or restores clean fixed SP
     * sizing at `1.0x` standard density.
     */
    fun applyScaledSingleLineText(
        textView: TextView,
        baseSp: Float,
        isCompactLowDpi: Boolean,
        minSpRatio: Float = 0.72f,
        topHudFontScale: Float = STANDARD_TEXT_SCALE,
        playCompliantModeEnabled: Boolean = false
    ) {
        textView.isSingleLine = true
        textView.maxLines = 1
        textView.ellipsize = TextUtils.TruncateAt.END
        textView.includeFontPadding = false
        val effectiveScale = resolveEffectiveTopHudFontScale(
            topHudFontScale = topHudFontScale,
            isCompactLowDpi = isCompactLowDpi,
            playCompliantModeEnabled = playCompliantModeEnabled
        )
        val minFloorSp = (baseSp * minSpRatio).coerceAtLeast(7f)
        val targetSp = (baseSp * effectiveScale).coerceAtLeast(minFloorSp)
        runCatching {
            TextViewCompat.setAutoSizeTextTypeWithDefaults(
                textView,
                TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
            )
        }
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp)
        textView.requestLayout()
    }

    /**
     * Span-aware [CharSequence] overload that enforces `isSingleLine = true`, `maxLines = 1`, and
     * [TextUtils.TruncateAt.END] (so leading Interstate shields like `[I] 287 E` remain visible
     * while trailing expressway names truncate cleanly on the right), preserves inline
     * [ReplacementSpan]s without flattening via `.toString()`, and optionally fits within
     * [maxWidthPx] using [Layout.getDesiredWidth].
     */
    fun applyScaledSingleLineText(
        textView: TextView,
        text: CharSequence,
        baseSp: Float,
        isCompactLowDpi: Boolean,
        minSpRatio: Float = 0.72f,
        topHudFontScale: Float = STANDARD_TEXT_SCALE,
        playCompliantModeEnabled: Boolean = false,
        maxWidthPx: Float = 0f
    ) {
        applyScaledSingleLineText(
            textView = textView,
            baseSp = baseSp,
            isCompactLowDpi = isCompactLowDpi,
            minSpRatio = minSpRatio,
            topHudFontScale = topHudFontScale,
            playCompliantModeEnabled = playCompliantModeEnabled
        )
        if (maxWidthPx > 0f && text.isNotEmpty()) {
            val desiredPx = textView.textSize
            val minPx = (desiredPx * minSpRatio.coerceIn(0.4f, 1.0f)).coerceAtLeast(1f)
            val measurePaint = TextPaint(textView.paint)
            val fittedPx = fitSingleLinePaintTextSize(
                paint = measurePaint,
                text = text,
                desiredSizePx = desiredPx,
                minSizePx = minPx,
                maxWidthPx = maxWidthPx
            )
            textView.setTextSize(TypedValue.COMPLEX_UNIT_PX, fittedPx)
        }
        val current = textView.text
        val needsSet = if (text is Spanned || current is Spanned) {
            current !== text
        } else {
            current?.toString() != text.toString()
        }
        if (needsSet) {
            textView.text = text
        }
    }

    /**
     * Computes a guaranteed non-crushing minimum pixel width for exit/shield badges (`Exit 8E`,
     * `I-287 E`) and sub-turn stage tags (`NEXT`, `THEN`) so horizontal layout compression never
     * truncates or clips leading/trailing characters.
     */
    fun computeMinNonCrushingBadgeWidthPx(
        paint: Paint,
        text: String,
        horizontalPaddingPx: Int,
        minFloorPx: Int = 0
    ): Int {
        if (text.isEmpty()) return minFloorPx.coerceAtLeast(0)
        val glyphWidth = paint.measureText(text).roundToInt().coerceAtLeast(0)
        val safetySlackPx = 4
        return (glyphWidth + horizontalPaddingPx * 2 + safetySlackPx).coerceAtLeast(minFloorPx)
    }

    /**
     * Configures an exit or highway shield badge [TextView] (`Exit 8E`, `I-287 E`, `NY-9A N`)
     * with single-line non-crushing minimum width so the badge never collapses under long road names.
     */
    fun applyNonCrushingShieldOrExitBadge(
        textView: TextView,
        badgeText: String,
        baseSp: Float,
        isCompactLowDpi: Boolean,
        density: Float,
        minBadgeDp: Float = 56f,
        topHudFontScale: Float = STANDARD_TEXT_SCALE,
        playCompliantModeEnabled: Boolean = false
    ) {
        textView.setSingleLine(true)
        textView.maxLines = 1
        textView.ellipsize = null
        val userScale = if (playCompliantModeEnabled) {
            STANDARD_TEXT_SCALE
        } else {
            com.example.state.TopHudFontScale.snap(topHudFontScale)
        }
        val targetSp = when {
            isCompactLowDpi && userScale >= 1.25f -> baseSp * 1.18f
            isCompactLowDpi && userScale >= 1.10f -> baseSp * 1.12f
            isCompactLowDpi -> baseSp * 1.05f
            else -> baseSp * userScale
        }
        runCatching {
            TextViewCompat.setAutoSizeTextTypeWithDefaults(
                textView,
                TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
            )
        }
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp)
        val horizontalPaddingPx = textView.paddingLeft + textView.paddingRight
        val minFloorPx = (minBadgeDp * density).roundToInt()
        val requiredWidthPx = computeMinNonCrushingBadgeWidthPx(
            paint = textView.paint,
            text = badgeText,
            horizontalPaddingPx = horizontalPaddingPx / 2,
            minFloorPx = minFloorPx
        )
        textView.minimumWidth = requiredWidthPx
        textView.minWidth = requiredWidthPx
    }

    /**
     * Configures a `NEXT` or `THEN` sub-pill stage badge [TextView] with fixed non-crushing width
     * so leading letters (`N` in `NEXT`, `T` in `THEN`) can never clip off the left edge (`EXT`).
     */
    fun applyNonCrushingTurnStageBadge(
        textView: TextView,
        stageLabel: String,
        baseSp: Float,
        density: Float,
        minStageDp: Float = 44f,
        topHudFontScale: Float = STANDARD_TEXT_SCALE,
        isCompactLowDpi: Boolean = false,
        playCompliantModeEnabled: Boolean = false
    ) {
        textView.setSingleLine(true)
        textView.maxLines = 1
        textView.ellipsize = null
        val userScale = if (playCompliantModeEnabled) {
            STANDARD_TEXT_SCALE
        } else {
            com.example.state.TopHudFontScale.snap(topHudFontScale)
        }
        val targetSp = when {
            isCompactLowDpi && userScale >= 1.25f -> baseSp * 1.18f
            isCompactLowDpi && userScale >= 1.10f -> baseSp * 1.12f
            else -> baseSp * userScale
        }
        runCatching {
            TextViewCompat.setAutoSizeTextTypeWithDefaults(
                textView,
                TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
            )
        }
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp)
        val minFloorPx = (minStageDp * density).roundToInt()
        val padHalf = ((textView.paddingLeft + textView.paddingRight) / 2).coerceAtLeast((6f * density).roundToInt())
        val requiredWidthPx = computeMinNonCrushingBadgeWidthPx(
            paint = textView.paint,
            text = stageLabel,
            horizontalPaddingPx = padHalf,
            minFloorPx = minFloorPx
        )
        textView.minimumWidth = requiredWidthPx
        textView.minWidth = requiredWidthPx
    }
}

/**
 * Jitter-free osmdroid [Marker] subclass for the Android Auto vehicle avatar:
 * - Snaps the final projected marker center to exact integer screen pixels via [roundToInt]
 *   so low-DPI displays never exhibit sub-pixel shimmer or crawl.
 * - Forces bilinear bitmap filtering (`isFilterBitmap = true`) on the active icon drawable so
 *   rotated vehicle silhouettes stay crisp without nearest-neighbor pixel staircasing.
 */
class PixelSnappedVehicleMarker(mapView: MapView) : Marker(mapView) {

    var lastSnappedDrawX: Int = 0
        private set
    var lastSnappedDrawY: Int = 0
        private set

    override fun setIcon(icon: Drawable?) {
        enableBilinearFiltering(icon)
        super.setIcon(icon)
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val drawable = mIcon ?: return
        val proj = mapView.projection ?: return
        enableBilinearFiltering(drawable)

        proj.toPixels(mPosition, mPositionPixels)
        val snappedX = mPositionPixels.x.toFloat().roundToInt()
        val snappedY = mPositionPixels.y.toFloat().roundToInt()
        mPositionPixels.x = snappedX
        mPositionPixels.y = snappedY
        lastSnappedDrawX = snappedX
        lastSnappedDrawY = snappedY

        val rotationOnScreen = if (mFlat) -mBearing else -mapView.mapOrientation - mBearing
        drawAt(drawable, snappedX, snappedY, rotationOnScreen, canvas)
    }

    private fun drawAt(
        drawable: Drawable,
        x: Int,
        y: Int,
        rotationDeg: Float,
        canvas: Canvas
    ) {
        val width = drawable.intrinsicWidth
        val height = drawable.intrinsicHeight
        if (width <= 0 || height <= 0) return

        val offsetX = -(mAnchorU * width).roundToInt()
        val offsetY = -(mAnchorV * height).roundToInt()
        drawable.setBounds(offsetX, offsetY, offsetX + width, offsetY + height)
        drawable.alpha = (mAlpha * 255f).roundToInt().coerceIn(0, 255)

        canvas.save()
        canvas.translate(x.toFloat(), y.toFloat())
        if (rotationDeg != 0f) {
            canvas.rotate(rotationDeg)
        }
        drawable.draw(canvas)
        canvas.restore()
    }

    companion object {
        fun enableBilinearFiltering(drawable: Drawable?) {
            if (drawable == null) return
            drawable.isFilterBitmap = true
            if (drawable is BitmapDrawable) {
                drawable.paint.isFilterBitmap = true
                drawable.paint.isAntiAlias = true
                drawable.paint.isDither = true
            }
        }

        fun snapPointToPixels(rawX: Float, rawY: Float): Point =
            Point(rawX.roundToInt(), rawY.roundToInt())
    }
}
