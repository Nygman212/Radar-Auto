package com.example.auto

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.TextUtils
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
    const val COMPACT_CARD_PADDING_DP: Float = 6f
    const val COMPACT_CARD_VERTICAL_PADDING_DP: Float = 5f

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
    ): Float {
        if (text.isEmpty() || maxWidthPx <= 0f) return desiredSizePx
        val safeMin = minSizePx.coerceAtLeast(1f).coerceAtMost(desiredSizePx)
        paint.textSize = desiredSizePx
        val measured = paint.measureText(text)
        if (measured <= maxWidthPx || measured <= 0f) {
            return desiredSizePx
        }
        val scaled = (desiredSizePx * (maxWidthPx / measured) * 0.98f)
            .coerceIn(safeMin, desiredSizePx)
        paint.textSize = scaled
        // One conservative check in case hinting widens glyphs slightly
        if (paint.measureText(text) > maxWidthPx && scaled > safeMin) {
            val tightened = (scaled * 0.95f).coerceAtLeast(safeMin)
            paint.textSize = tightened
            return tightened
        }
        return scaled
    }

    /**
     * Applies scaled single-line auto-fit sizing to a [TextView] when compact/low-DPI scaling is
     * enabled, or restores clean fixed SP sizing when disabled.
     */
    fun applyScaledSingleLineText(
        textView: TextView,
        baseSp: Float,
        isCompactLowDpi: Boolean,
        minSpRatio: Float = 0.72f
    ) {
        textView.maxLines = 1
        textView.ellipsize = TextUtils.TruncateAt.END
        if (isCompactLowDpi) {
            val maxSp = (baseSp * COMPACT_LOW_DPI_TEXT_SCALE).roundToInt().coerceAtLeast(8)
            val minSp = (baseSp * minSpRatio).roundToInt().coerceIn(7, maxSp)
            if (maxSp > minSp) {
                runCatching {
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                        textView,
                        minSp,
                        maxSp,
                        1,
                        TypedValue.COMPLEX_UNIT_SP
                    )
                }.onFailure {
                    textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp * COMPACT_LOW_DPI_TEXT_SCALE)
                }
            } else {
                runCatching {
                    TextViewCompat.setAutoSizeTextTypeWithDefaults(
                        textView,
                        TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
                    )
                }
                textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp * COMPACT_LOW_DPI_TEXT_SCALE)
            }
        } else {
            runCatching {
                TextViewCompat.setAutoSizeTextTypeWithDefaults(
                    textView,
                    TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
                )
            }
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp)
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
        minBadgeDp: Float = 56f
    ) {
        textView.setSingleLine(true)
        textView.maxLines = 1
        textView.ellipsize = null
        val targetSp = if (isCompactLowDpi) baseSp * 1.05f else baseSp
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
        minStageDp: Float = 44f
    ) {
        textView.setSingleLine(true)
        textView.maxLines = 1
        textView.ellipsize = null
        runCatching {
            TextViewCompat.setAutoSizeTextTypeWithDefaults(
                textView,
                TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE
            )
        }
        textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp)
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
