package com.example.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * Creates a crisp, standalone directional navigation arrow/chevron bitmap (pointing to 12 o'clock)
 * with zero circular dot background so the driver's vehicle heading is immediately unmistakable
 * on both Day and Night maps (Android Auto and Phone Navigate).
 */
object VehicleArrowDrawable {

    fun createBitmap(sizePx: Int): Bitmap {
        val safeSize = sizePx.coerceIn(32, 256)
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val w = safeSize.toFloat()
        val h = safeSize.toFloat()
        val cx = w * 0.5f

        val arrowPath = Path().apply {
            moveTo(cx, h * 0.08f)          // Sharp nose tip (12 o'clock)
            lineTo(w * 0.86f, h * 0.86f)   // Right wing tip
            lineTo(cx, h * 0.67f)          // Center tail notch
            lineTo(w * 0.14f, h * 0.86f)   // Left wing tip
            close()
        }

        // Subtle dark outer halo stroke for high contrast against daylight/satellite roads
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 9, 14, 26)
            style = Paint.Style.STROKE
            strokeWidth = (safeSize * 0.13f).coerceAtLeast(3.5f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(arrowPath, haloPaint)

        // Crisp white inner outline
        val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = (safeSize * 0.065f).coerceAtLeast(2f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(arrowPath, outlinePaint)

        // Luminous emerald/cyan primary fill
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            style = Paint.Style.FILL
        }
        canvas.drawPath(arrowPath, fillPaint)

        // Right-half subtle shading facet for 3D navigation arrowhead depth
        val rightFacet = Path().apply {
            moveTo(cx, h * 0.08f)
            lineTo(w * 0.86f, h * 0.86f)
            lineTo(cx, h * 0.67f)
            close()
        }
        val facetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(58, 0, 77, 64)
            style = Paint.Style.FILL
        }
        canvas.drawPath(rightFacet, facetPaint)

        return bmp
    }

    fun create(context: Context, sizeDp: Float = 44f): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val px = (sizeDp * density).roundToInt().coerceAtLeast(44)
        return BitmapDrawable(context.resources, createBitmap(px))
    }
}
