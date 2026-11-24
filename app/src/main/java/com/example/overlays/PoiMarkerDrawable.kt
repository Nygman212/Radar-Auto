package com.example.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.state.PoiCategory
import kotlin.math.roundToInt

/**
 * Generates high-contrast, color-coded circular POI marker pins for EV chargers, gas stations,
 * restaurants, banks, coffee shops, and rest/parking areas on both Phone and Android Auto maps.
 */
object PoiMarkerDrawable {

    private const val MAX_CACHE_ENTRIES = 32
    private val bitmapCache = LinkedHashMap<String, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    fun createBitmap(category: PoiCategory, sizePx: Int, isActivePitStop: Boolean = false): Bitmap {
        val safeSize = sizePx.coerceIn(28, 160)
        val cacheKey = "${category.name}|$safeSize|$isActivePitStop"
        synchronized(bitmapCache) {
            bitmapCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val bmp = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cx = safeSize * 0.5f
        val cy = safeSize * 0.5f
        val radius = safeSize * 0.40f

        // Dark outer halo for instant readability over daylight, satellite, or traffic lines
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 8, 12, 22)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, safeSize * 0.48f, haloPaint)

        // Category fill
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = category.markerColorArgb
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Crisp white ring (thicker if selected as active pit-stop waypoint)
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = (safeSize * if (isActivePitStop) 0.10f else 0.06f).coerceAtLeast(2f)
        }
        canvas.drawCircle(cx, cy, radius, ringPaint)

        // Bold dark/white glyph centered inside badge
        val glyph = if (isActivePitStop) "★" else category.badgeGlyph
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(10, 15, 26)
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = safeSize * if (glyph.length > 1) 0.31f else 0.42f
        }
        val fm = textPaint.fontMetrics
        val baselineY = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText(glyph, cx, baselineY, textPaint)

        synchronized(bitmapCache) {
            bitmapCache[cacheKey] = bmp
            while (bitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldestKey = bitmapCache.keys.firstOrNull() ?: break
                bitmapCache.remove(eldestKey)
            }
        }
        return bmp
    }

    fun create(
        context: Context,
        category: PoiCategory,
        sizeDp: Float = 28f,
        isActivePitStop: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val px = (sizeDp * density).roundToInt().coerceAtLeast(32)
        return BitmapDrawable(context.resources, createBitmap(category, px, isActivePitStop))
    }

    fun clearCache() {
        synchronized(bitmapCache) {
            bitmapCache.clear()
        }
    }

    internal fun cachedEntryCount(): Int = synchronized(bitmapCache) { bitmapCache.size }
}
