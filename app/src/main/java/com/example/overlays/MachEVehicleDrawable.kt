package com.example.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * Renders a large, high-visibility top-down **Dark Blue Mustang Mach-E** vehicle marker
 * (pointing strictly to 12 o'clock) for the Android Auto HUD map.
 *
 * Engineered for instant glanceability on dark night maps, TomTom satellite imagery, and
 * daylight roads:
 * - Crisp luminous ice-white halo & silhouette rim so the dark-blue body never blends into dark tiles
 * - Twin bright forward LED headlight cones + signature Mach-E angled DRL bars for unmistakable heading
 * - Sculpted fastback hood, deep metallic dark-blue finish, panoramic tinted glass roof, wide rear haunches
 * - Subtle crimson Mustang tri-bar taillight accents at the tail
 * - Bounded in-memory bitmap cache so surface refreshes allocate zero redundant bitmaps
 */
object MachEVehicleDrawable {

    private data class CacheKey(val sizePx: Int, val headlightsOn: Boolean)

    private const val MAX_CACHE_ENTRIES = 16
    private val bitmapCache = LinkedHashMap<CacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    const val DEFAULT_SIZE_DP: Float = 156f // 150% of previous 104dp

    fun createBitmap(sizePx: Int, headlightsOn: Boolean = true): Bitmap {
        val safeSize = sizePx.coerceIn(48, 720)
        val key = CacheKey(safeSize, headlightsOn)
        synchronized(bitmapCache) {
            bitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rendered = renderMachEBitmap(safeSize, headlightsOn)
        synchronized(bitmapCache) {
            bitmapCache[key] = rendered
            while (bitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldestKey = bitmapCache.keys.firstOrNull() ?: break
                bitmapCache.remove(eldestKey)
            }
        }
        return rendered
    }

    fun create(
        context: Context,
        sizeDp: Float = DEFAULT_SIZE_DP,
        headlightsOn: Boolean = true
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val px = (sizeDp * density).roundToInt().coerceAtLeast(64)
        return BitmapDrawable(context.resources, createBitmap(px, headlightsOn))
    }

    fun clearCache() {
        synchronized(bitmapCache) {
            bitmapCache.clear()
        }
    }

    internal fun cachedEntryCount(): Int = synchronized(bitmapCache) { bitmapCache.size }

    private fun renderMachEBitmap(size: Int, headlightsOn: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val w = size.toFloat()
        val h = size.toFloat()
        val cx = w * 0.5f

        // 1. Bright forward LED headlight projection cones (Nighttime mode only)
        if (headlightsOn) {
            val leftBeam = Path().apply {
                moveTo(w * 0.34f, h * 0.21f)
                lineTo(w * 0.16f, h * 0.02f)
                lineTo(w * 0.43f, h * 0.02f)
                lineTo(w * 0.41f, h * 0.20f)
                close()
            }
            val rightBeam = Path().apply {
                moveTo(w * 0.66f, h * 0.21f)
                lineTo(w * 0.84f, h * 0.02f)
                lineTo(w * 0.57f, h * 0.02f)
                lineTo(w * 0.59f, h * 0.20f)
                close()
            }
            val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    cx, h * 0.22f,
                    cx, h * 0.02f,
                    intArrayOf(
                        Color.argb(235, 224, 248, 255),
                        Color.argb(140, 125, 225, 255),
                        Color.argb(0, 125, 225, 255)
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawPath(leftBeam, beamPaint)
            canvas.drawPath(rightBeam, beamPaint)
        }

        // 2. Sculpted Mustang Mach-E top-down fastback SUV body silhouette
        val bodyPath = buildMachEBodyPath(w, h)

        // Soft luminous outer aura so the dark-blue SUV separates cleanly from dark night/satellite tiles
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx, h * 0.54f, w * 0.46f,
                intArrayOf(
                    Color.argb(110, 148, 226, 255),
                    Color.argb(55, 190, 238, 255),
                    Color.argb(0, 190, 238, 255)
                ),
                floatArrayOf(0.45f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawOval(
            RectF(w * 0.14f, h * 0.12f, w * 0.86f, h * 0.96f),
            auraPaint
        )

        // Subtle dark drop anchor beneath the light halo for bright daylight contrast
        val darkShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 4, 10, 24)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.088f).coerceAtLeast(4.5f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, darkShadowPaint)

        // Crisp high-contrast ice-white rim halo around entire Mach-E silhouette
        val whiteHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(240, 249, 255)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.048f).coerceAtLeast(2.6f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, whiteHaloPaint)

        // Side mirrors (sleek aerodynamic Mach-E wing mirrors)
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(13, 42, 92)
            style = Paint.Style.FILL
        }
        val mirrorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(225, 243, 255)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.018f).coerceAtLeast(1.2f)
        }
        val leftMirror = Path().apply {
            moveTo(w * 0.275f, h * 0.39f)
            lineTo(w * 0.195f, h * 0.42f)
            lineTo(w * 0.21f, h * 0.46f)
            lineTo(w * 0.275f, h * 0.445f)
            close()
        }
        val rightMirror = Path().apply {
            moveTo(w * 0.725f, h * 0.39f)
            lineTo(w * 0.805f, h * 0.42f)
            lineTo(w * 0.79f, h * 0.46f)
            lineTo(w * 0.725f, h * 0.445f)
            close()
        }
        canvas.drawPath(leftMirror, mirrorPaint)
        canvas.drawPath(leftMirror, mirrorStroke)
        canvas.drawPath(rightMirror, mirrorPaint)
        canvas.drawPath(rightMirror, mirrorStroke)

        // 3. Deep Metallic Dark Blue Mach-E Body Fill (Antimatter / Dark Sapphire Blue)
        val bodyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(18, 56, 124)
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.24f, h * 0.50f,
                w * 0.76f, h * 0.50f,
                intArrayOf(
                    Color.rgb(8, 25, 58),    // Deep left fender shadow
                    Color.rgb(21, 66, 142),  // Metallic dark blue center sheen
                    Color.rgb(28, 86, 178),  // Crisp spine specular highlight
                    Color.rgb(18, 56, 124),  // Right metallic blue midtone
                    Color.rgb(7, 21, 50)     // Deep right fender shadow
                ),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, bodyFillPaint)

        // Sculpted Mustang Mach-E hood power-dome character creases
        val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 147, 197, 253)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.38f, h * 0.23f, w * 0.35f, h * 0.38f, creasePaint)
        canvas.drawLine(w * 0.62f, h * 0.23f, w * 0.65f, h * 0.38f, creasePaint)

        // Subtle muscular rear haunch highlights (signature Mustang hips)
        val haunchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 147, 197, 253)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.015f).coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        val leftHaunch = Path().apply {
            moveTo(w * 0.285f, h * 0.60f)
            quadTo(w * 0.262f, h * 0.72f, w * 0.305f, h * 0.84f)
        }
        val rightHaunch = Path().apply {
            moveTo(w * 0.715f, h * 0.60f)
            quadTo(w * 0.738f, h * 0.72f, w * 0.695f, h * 0.84f)
        }
        canvas.drawPath(leftHaunch, haunchPaint)
        canvas.drawPath(rightHaunch, haunchPaint)

        // 4. Panoramic Glass Roof, Swept Windshield & Fastback Rear Window
        val glassCanopy = Path().apply {
            moveTo(w * 0.34f, h * 0.38f)
            quadTo(cx, h * 0.345f, w * 0.66f, h * 0.38f)
            lineTo(w * 0.68f, h * 0.56f)
            quadTo(w * 0.665f, h * 0.72f, w * 0.62f, h * 0.80f)
            quadTo(cx, h * 0.825f, w * 0.38f, h * 0.80f)
            quadTo(w * 0.335f, h * 0.72f, w * 0.32f, h * 0.56f)
            close()
        }
        val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 28, 48)
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, h * 0.35f,
                cx, h * 0.82f,
                intArrayOf(
                    Color.rgb(28, 55, 92),  // Subtle bright windshield glare
                    Color.rgb(10, 18, 34),  // Deep tinted panoramic glass roof
                    Color.rgb(16, 28, 48)   // Sloped rear hatch glass
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(glassCanopy, glassPaint)

        // Crisp windshield top reflection bar
        val windshieldGlare = Path().apply {
            moveTo(w * 0.37f, h * 0.395f)
            quadTo(cx, h * 0.365f, w * 0.63f, h * 0.395f)
            lineTo(w * 0.61f, h * 0.44f)
            quadTo(cx, h * 0.415f, w * 0.39f, h * 0.44f)
            close()
        }
        val glarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(85, 186, 230, 253)
            style = Paint.Style.FILL
        }
        canvas.drawPath(windshieldGlare, glarePaint)

        // Subtle roof-to-hatch glass divider line
        val glassTrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 125, 211, 252)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
        }
        canvas.drawPath(glassCanopy, glassTrimPaint)

        // 5. Signature Mach-E Nose DRL Bars:
        //    - Nighttime (headlightsOn = true): bright cyan glow + high-intensity white LED core
        //    - Daytime (headlightsOn = false): no beams or glow, subtle crisp nose DRL accents only
        if (headlightsOn) {
            val ledGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(200, 125, 235, 255)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.044f).coerceAtLeast(2.6f)
                strokeCap = Paint.Cap.ROUND
            }
            val ledCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.024f).coerceAtLeast(1.6f)
                strokeCap = Paint.Cap.ROUND
            }
            // Left LED headlight + DRL bar
            canvas.drawLine(w * 0.32f, h * 0.215f, w * 0.405f, h * 0.195f, ledGlowPaint)
            canvas.drawLine(w * 0.32f, h * 0.215f, w * 0.405f, h * 0.195f, ledCorePaint)
            // Right LED headlight + DRL bar
            canvas.drawLine(w * 0.68f, h * 0.215f, w * 0.595f, h * 0.195f, ledGlowPaint)
            canvas.drawLine(w * 0.68f, h * 0.215f, w * 0.595f, h * 0.195f, ledCorePaint)
        } else {
            val subtleDrlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(185, 210, 232, 250)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.017f).coerceAtLeast(1.2f)
                strokeCap = Paint.Cap.ROUND
            }
            // Subtle crisp daytime nose DRL accents (no beams, no glow)
            canvas.drawLine(w * 0.33f, h * 0.214f, w * 0.40f, h * 0.197f, subtleDrlPaint)
            canvas.drawLine(w * 0.67f, h * 0.214f, w * 0.60f, h * 0.197f, subtleDrlPaint)
        }

        // 6. Signature Mustang Tri-Bar Crimson Taillights (rear edge)
        val tailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 59, 92)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.024f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        // Left tri-bar cluster
        canvas.drawLine(w * 0.325f, h * 0.885f, w * 0.425f, h * 0.892f, tailPaint)
        // Right tri-bar cluster
        canvas.drawLine(w * 0.575f, h * 0.892f, w * 0.675f, h * 0.885f, tailPaint)

        return bmp
    }

    private fun buildMachEBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            // Front nose tip (sculpted Mustang Mach-E closed EV grille contour)
            moveTo(cx, h * 0.165f)
            // Right front corner & sculpted front fender
            cubicTo(w * 0.61f, h * 0.165f, w * 0.70f, h * 0.195f, w * 0.725f, h * 0.275f)
            // Right flank tapering subtly then flaring into Mustang rear haunch
            cubicTo(w * 0.742f, h * 0.42f, w * 0.735f, h * 0.56f, w * 0.748f, h * 0.69f)
            // Right rear haunch into fastback tail
            cubicTo(w * 0.754f, h * 0.80f, w * 0.725f, h * 0.885f, w * 0.655f, h * 0.905f)
            // Rear tail edge
            quadTo(cx, h * 0.922f, w * 0.345f, h * 0.905f)
            // Left rear haunch
            cubicTo(w * 0.275f, h * 0.885f, w * 0.246f, h * 0.80f, w * 0.252f, h * 0.69f)
            // Left flank forward
            cubicTo(w * 0.265f, h * 0.56f, w * 0.258f, h * 0.42f, w * 0.275f, h * 0.275f)
            // Left front corner back to nose
            cubicTo(w * 0.30f, h * 0.195f, w * 0.39f, h * 0.165f, cx, h * 0.165f)
            close()
        }
    }
}
