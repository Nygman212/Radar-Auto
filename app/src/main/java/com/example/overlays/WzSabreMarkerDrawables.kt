package com.example.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.state.SabreAlertType
import kotlin.math.roundToInt

/**
 * Renders cached, high-contrast map-pinned markers for WzSabre alerts shared across
 * both Android Auto active driving maps and the phone route overview map:
 * - **Police / Speed Trap**: Police siren (`🚨`) beacon badge with glowing red/blue dome & flare rays
 * - **Silent / Hazard Alerts**: High-visibility amber Warning Triangle (`⚠️`) marker with bold `!`
 */
object WzSabreMarkerDrawables {

    enum class MarkerVisualKind {
        POLICE_SIREN,
        WARNING_TRIANGLE
    }

    private data class CacheKey(
        val kind: MarkerVisualKind,
        val sizePx: Int,
        val borderPx: Int,
        val dimmed: Boolean
    )

    private const val MAX_CACHE_ENTRIES = 24
    private val bitmapCache = LinkedHashMap<CacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    const val ICON_ROTATION_ALIGNMENT: String = ProximityRingStyle.ICON_ROTATION_ALIGNMENT
    const val ICON_ROTATE_DEG: Float = ProximityRingStyle.ICON_ROTATE_DEG

    const val DEFAULT_MARKER_SIZE_DP: Float = 44f
    const val INLINE_HAZARD_MARKER_SIZE_DP: Float = 42f
    const val OFF_CORRIDOR_MARKER_SIZE_DP: Float = 36f
    const val HAZARD_BADGE_BORDER_DP: Float = 2.5f

    fun visualKindFor(type: SabreAlertType): MarkerVisualKind = when (type) {
        SabreAlertType.POLICE,
        SabreAlertType.SPEED_TRAP -> MarkerVisualKind.POLICE_SIREN
        else -> MarkerVisualKind.WARNING_TRIANGLE
    }

    fun recommendedSizeDpFor(type: SabreAlertType, offCorridor: Boolean = false): Float {
        if (offCorridor) return OFF_CORRIDOR_MARKER_SIZE_DP
        return when (visualKindFor(type)) {
            MarkerVisualKind.POLICE_SIREN -> DEFAULT_MARKER_SIZE_DP
            MarkerVisualKind.WARNING_TRIANGLE -> INLINE_HAZARD_MARKER_SIZE_DP
        }
    }

    fun createMarkerDrawable(
        context: Context,
        alertType: SabreAlertType,
        sizeDp: Float = recommendedSizeDpFor(alertType),
        dimmed: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val sizePx = (sizeDp * density).roundToInt().coerceIn(36, 224)
        val borderPx = (HAZARD_BADGE_BORDER_DP * density).roundToInt().coerceAtLeast(2)
        val kind = visualKindFor(alertType)
        val bmp = createBitmap(kind, sizePx, dimmed, borderPx)
        return BitmapDrawable(context.resources, bmp)
    }

    fun createHazardBadgeDrawable(
        context: Context,
        sizeDp: Float = INLINE_HAZARD_MARKER_SIZE_DP,
        dimmed: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val sizePx = (sizeDp * density).roundToInt().coerceIn(36, 224)
        val borderPx = (HAZARD_BADGE_BORDER_DP * density).roundToInt().coerceAtLeast(2)
        val bmp = createBitmap(MarkerVisualKind.WARNING_TRIANGLE, sizePx, dimmed, borderPx)
        return BitmapDrawable(context.resources, bmp)
    }

    fun createBitmap(
        kind: MarkerVisualKind,
        sizePx: Int,
        dimmed: Boolean = false,
        borderPx: Int = 3
    ): Bitmap {
        val safeSize = sizePx.coerceIn(30, 224)
        val safeBorder = borderPx.coerceIn(2, 14)
        val key = CacheKey(kind, safeSize, safeBorder, dimmed)
        synchronized(bitmapCache) {
            bitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rendered = when (kind) {
            MarkerVisualKind.POLICE_SIREN -> renderPoliceSirenBitmap(safeSize, dimmed)
            MarkerVisualKind.WARNING_TRIANGLE -> renderWarningTriangleBitmap(safeSize, safeBorder, dimmed)
        }
        synchronized(bitmapCache) {
            bitmapCache[key] = rendered
            while (bitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldest = bitmapCache.keys.firstOrNull() ?: break
                bitmapCache.remove(eldest)
            }
        }
        return rendered
    }

    fun clearCache() {
        synchronized(bitmapCache) {
            bitmapCache.clear()
        }
    }

    private fun renderPoliceSirenBitmap(size: Int, dimmed: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f
        val alphaScale = if (dimmed) 0.55f else 1.0f

        // Drop shadow & dark outer contrast ring (#CC0B0F17) + crisp white inner border
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((170 * alphaScale).roundToInt(), 11, 15, 23)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy + s * 0.025f, s * 0.465f, shadowPaint)

        val outerDarkHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((220 * alphaScale).roundToInt(), 11, 15, 23)
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.045f).coerceAtLeast(2.0f)
        }
        canvas.drawCircle(cx, cy, s * 0.45f, outerDarkHalo)

        val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((250 * alphaScale).roundToInt(), 15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, s * 0.43f, badgeFill)

        val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((252 * alphaScale).roundToInt(), 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.068f).coerceAtLeast(2.4f)
        }
        canvas.drawCircle(cx, cy, s * 0.415f, badgeRim)

        // Radiating emergency flare rays around the siren dome
        val rayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((230 * alphaScale).roundToInt(), 253, 224, 71)
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.045f).coerceAtLeast(1.8f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(cx, s * 0.14f, cx, s * 0.23f, rayPaint)
        canvas.drawLine(s * 0.20f, s * 0.25f, s * 0.28f, s * 0.32f, rayPaint)
        canvas.drawLine(s * 0.80f, s * 0.25f, s * 0.72f, s * 0.32f, rayPaint)

        // Dual-tone red/blue police siren dome
        val domeRect = RectF(s * 0.27f, s * 0.31f, s * 0.73f, s * 0.76f)
        val domePath = Path().apply {
            addArc(domeRect, 180f, 180f)
            lineTo(s * 0.73f, s * 0.67f)
            lineTo(s * 0.27f, s * 0.67f)
            close()
        }
        val domePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                s * 0.27f, s * 0.50f,
                s * 0.73f, s * 0.50f,
                intArrayOf(
                    Color.argb((255 * alphaScale).roundToInt(), 239, 68, 68),
                    Color.argb((255 * alphaScale).roundToInt(), 255, 110, 120),
                    Color.argb((255 * alphaScale).roundToInt(), 59, 130, 246)
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(domePath, domePaint)

        // Glossy specular highlight on the siren dome
        val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((210 * alphaScale).roundToInt(), 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.045f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(s * 0.38f, s * 0.42f, s * 0.45f, s * 0.37f, highlightPaint)

        // Metallic siren base bar
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 203, 213, 225)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(s * 0.22f, s * 0.66f, s * 0.78f, s * 0.76f),
            s * 0.04f,
            s * 0.04f,
            basePaint
        )
        return bmp
    }

    /**
     * Renders a 36dp–44dp proportioned inline hazard warning triangle inside a high-contrast dark
     * circular badge (`#0F172A` fill, crisp dark/white outer contrast border + `#F59E0B` amber ring)
     * so it stands out sharply at highway speeds over satellite imagery and traffic polylines.
     */
    private fun renderWarningTriangleBitmap(size: Int, borderPx: Int, dimmed: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size.toFloat()
        val cx = s * 0.5f
        val cy = s * 0.5f
        val alphaScale = if (dimmed) 0.55f else 1.0f
        val strokeW = borderPx.toFloat().coerceAtMost(s * 0.11f)

        // Outer dark translucent drop halo (#CC0B0F17) for separation over bright satellite tiles
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((195 * alphaScale).roundToInt(), 11, 15, 23)
            style = Paint.Style.FILL
        }
        val badgeRadius = (s * 0.445f) - strokeW * 0.5f
        canvas.drawCircle(cx, cy + s * 0.02f, badgeRadius + strokeW * 0.75f, shadowPaint)

        // Crisp white outer contrast rim (#FFFFFF)
        val outerWhiteRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((248 * alphaScale).roundToInt(), 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = (strokeW * 0.75f).coerceAtLeast(2.0f)
        }
        canvas.drawCircle(cx, cy, badgeRadius + strokeW * 0.35f, outerWhiteRimPaint)

        // High-contrast #0F172A obsidian circular badge fill
        val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((252 * alphaScale).roundToInt(), 15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(cx, cy, badgeRadius, badgeFillPaint)

        // #F59E0B amber inner perimeter ring
        val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 245, 158, 11)
            style = Paint.Style.STROKE
            strokeWidth = (strokeW * 0.78f).coerceAtLeast(1.8f)
        }
        canvas.drawCircle(cx, cy, badgeRadius - strokeW * 0.25f, badgeBorderPaint)

        // Crisp centered amber warning triangle inside the circular badge
        val triangle = Path().apply {
            moveTo(cx, s * 0.22f)
            lineTo(s * 0.77f, s * 0.72f)
            lineTo(s * 0.23f, s * 0.72f)
            close()
        }
        val triangleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 245, 158, 11)
            style = Paint.Style.STROKE
            strokeWidth = (s * 0.055f).coerceAtLeast(1.8f)
            strokeJoin = Paint.Join.ROUND
        }
        val triangleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 250, 204, 21)
            style = Paint.Style.FILL
        }
        canvas.drawPath(triangle, triangleStrokePaint)
        canvas.drawPath(triangle, triangleFillPaint)

        // High-contrast dark #0F172A exclamation mark (!)
        val exclPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((255 * alphaScale).roundToInt(), 15, 23, 42)
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = (s * 0.068f).coerceAtLeast(2.0f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(cx, s * 0.37f, cx, s * 0.54f, exclPaint)
        exclPaint.style = Paint.Style.FILL
        canvas.drawCircle(cx, s * 0.635f, (s * 0.042f).coerceAtLeast(1.6f), exclPaint)

        return bmp
    }
}
