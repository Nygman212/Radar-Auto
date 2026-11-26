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
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import kotlin.math.roundToInt

/**
 * Renders a high-visibility top-down Ford vehicle map avatar (pointing strictly to 12 o'clock)
 * shared across both Android Auto (`DEFAULT_SIZE_DP = 156f`, 150% scale) and the phone map screen.
 *
 * Supports:
 * - Four distinct top-down Ford silhouettes: Mustang Mach-E, Mustang, Explorer, and Bronco
 * - Ten standard Ford factory paint colors (defaulting to Velocity Blue)
 * - Dual over-the-top racing stripes (strictly restricted to Mustang Mach-E and Mustang)
 * - Daytime (subtle DRL accents) and nighttime (twin forward LED headlight cones + glow) rendering
 * - Subtle dead-reckoning signifier (`isDeadReckoning = true`): dimmed halo + compact `DR` badge
 * - Bounded LRU bitmap cache so map refreshes allocate zero redundant bitmaps
 */
object MachEVehicleDrawable {

    private data class CacheKey(
        val sizePx: Int,
        val headlightsOn: Boolean,
        val model: VehicleAvatarModel,
        val paintColor: VehiclePaintColor,
        val stripeStyle: VehicleStripeStyle,
        val isDeadReckoning: Boolean
    )

    private const val MAX_CACHE_ENTRIES = 32
    private val bitmapCache = LinkedHashMap<CacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    const val DEFAULT_SIZE_DP: Float = 156f // 150% of original 104dp Android Auto scale
    const val PHONE_MAP_SIZE_DP: Float = 76f

    fun createBitmap(
        sizePx: Int,
        headlightsOn: Boolean = true,
        model: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
        stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
        isDeadReckoning: Boolean = false
    ): Bitmap {
        val safeSize = sizePx.coerceIn(48, 720)
        val normalizedStripe = VehicleStripeStyle.normalizeForModel(model, stripeStyle)
        val key = CacheKey(
            sizePx = safeSize,
            headlightsOn = headlightsOn,
            model = model,
            paintColor = paintColor,
            stripeStyle = normalizedStripe,
            isDeadReckoning = isDeadReckoning
        )
        synchronized(bitmapCache) {
            bitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rendered = renderVehicleBitmap(
            size = safeSize,
            headlightsOn = headlightsOn,
            model = model,
            paintColor = paintColor,
            stripeStyle = normalizedStripe,
            isDeadReckoning = isDeadReckoning
        )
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
        headlightsOn: Boolean = true,
        model: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
        stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
        isDeadReckoning: Boolean = false
    ): Drawable {
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val px = (sizeDp * density).roundToInt().coerceAtLeast(64)
        return BitmapDrawable(
            context.resources,
            createBitmap(
                sizePx = px,
                headlightsOn = headlightsOn,
                model = model,
                paintColor = paintColor,
                stripeStyle = stripeStyle,
                isDeadReckoning = isDeadReckoning
            )
        )
    }

    fun clearCache() {
        synchronized(bitmapCache) {
            bitmapCache.clear()
        }
    }

    internal fun cachedEntryCount(): Int = synchronized(bitmapCache) { bitmapCache.size }

    private fun renderVehicleBitmap(
        size: Int,
        headlightsOn: Boolean,
        model: VehicleAvatarModel,
        paintColor: VehiclePaintColor,
        stripeStyle: VehicleStripeStyle,
        isDeadReckoning: Boolean
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val w = size.toFloat()
        val h = size.toFloat()
        val cx = w * 0.5f

        // 1. Bright forward LED headlight projection cones (Nighttime mode only)
        if (headlightsOn) {
            drawHeadlightBeams(canvas, w, h, cx, model, isDeadReckoning)
        }

        // 2. Model-specific top-down silhouette
        val bodyPath = when (model) {
            VehicleAvatarModel.MACH_E -> buildMachEBodyPath(w, h)
            VehicleAvatarModel.MUSTANG -> buildMustangCoupeBodyPath(w, h)
            VehicleAvatarModel.EXPLORER -> buildExplorerBodyPath(w, h)
            VehicleAvatarModel.BRONCO -> buildBroncoBodyPath(w, h)
            VehicleAvatarModel.FLEX -> buildFlexBodyPath(w, h)
        }

        // 3. Outer aura / halo (dimmed slate-amber aura while dead reckoning is active)
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = if (isDeadReckoning) {
                RadialGradient(
                    cx, h * 0.54f, w * 0.45f,
                    intArrayOf(
                        Color.argb(62, 148, 163, 184),
                        Color.argb(30, 245, 158, 11),
                        Color.argb(0, 148, 163, 184)
                    ),
                    floatArrayOf(0.45f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                RadialGradient(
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
        }
        canvas.drawOval(
            RectF(w * 0.14f, h * 0.12f, w * 0.86f, h * 0.96f),
            auraPaint
        )

        // Subtle dark drop anchor beneath the rim halo for crisp daylight contrast
        val darkShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (isDeadReckoning) 135 else 175, 4, 10, 24)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.088f).coerceAtLeast(4.5f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, darkShadowPaint)

        // Crisp silhouette rim halo (dimmed when dead reckoning is active)
        val rimHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isDeadReckoning -> Color.argb(140, 203, 213, 225)
                paintColor.isLightPaint -> Color.rgb(30, 41, 59)
                else -> Color.rgb(240, 249, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.048f).coerceAtLeast(2.6f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, rimHaloPaint)

        // Side mirrors (scaled/styled per model)
        drawSideMirrors(canvas, w, h, size, model, paintColor, isDeadReckoning)

        // Bronco tailgate-mounted rear spare tire (signature boxy 4x4 cue)
        if (model == VehicleAvatarModel.BRONCO) {
            val spareRect = RectF(w * 0.37f, h * 0.865f, w * 0.63f, h * 0.945f)
            val tirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(24, 28, 36)
                style = Paint.Style.FILL
            }
            val tireStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.015f).coerceAtLeast(1.2f)
            }
            canvas.drawRoundRect(spareRect, size * 0.025f, size * 0.025f, tirePaint)
            canvas.drawRoundRect(spareRect, size * 0.025f, size * 0.025f, tireStroke)
        }

        // 4. Metallic Factory Paint Body Fill
        val bodyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = paintColor.baseArgb
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.22f, h * 0.50f,
                w * 0.78f, h * 0.50f,
                intArrayOf(
                    paintColor.shadowArgb,
                    paintColor.midtoneArgb,
                    paintColor.highlightArgb,
                    paintColor.baseArgb,
                    paintColor.shadowArgb
                ),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, bodyFillPaint)

        // 5. Dual Racing Stripes (strictly restricted to Mach-E and Mustang)
        // Mach-E renders stripes ONLY on the front hood/fascia and rear liftgate/decklid (no roof stripes);
        // Mustang coupe retains full over-the-top stripes across hood, painted roof, and rear deck.
        val stripeArgb = stripeStyle.stripeArgb
        if (model.supportsStripes && stripeArgb != null) {
            canvas.save()
            canvas.clipPath(bodyPath)
            val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = stripeArgb
                style = Paint.Style.FILL
            }
            val stripeEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (stripeStyle == VehicleStripeStyle.WHITE || stripeStyle == VehicleStripeStyle.GOLD) {
                    Color.argb(90, 15, 23, 42)
                } else {
                    Color.argb(90, 241, 245, 249)
                }
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
            }
            if (model == VehicleAvatarModel.MACH_E) {
                // Front hood / fascia segment (terminates cleanly at windshield cowl)
                val frontLeftStripe = RectF(w * 0.425f, h * 0.14f, w * 0.482f, h * 0.375f)
                val frontRightStripe = RectF(w * 0.518f, h * 0.14f, w * 0.575f, h * 0.375f)
                // Rear liftgate / decklid segment (starts cleanly behind rear glass edge)
                val rearLeftStripe = RectF(w * 0.425f, h * 0.80f, w * 0.482f, h * 0.93f)
                val rearRightStripe = RectF(w * 0.518f, h * 0.80f, w * 0.575f, h * 0.93f)
                listOf(frontLeftStripe, frontRightStripe, rearLeftStripe, rearRightStripe).forEach { seg ->
                    canvas.drawRect(seg, stripePaint)
                    canvas.drawRect(seg, stripeEdgePaint)
                }
            } else {
                val leftStripe = RectF(w * 0.425f, h * 0.14f, w * 0.482f, h * 0.93f)
                val rightStripe = RectF(w * 0.518f, h * 0.14f, w * 0.575f, h * 0.93f)
                canvas.drawRect(leftStripe, stripePaint)
                canvas.drawRect(rightStripe, stripePaint)
                canvas.drawRect(leftStripe, stripeEdgePaint)
                canvas.drawRect(rightStripe, stripeEdgePaint)
            }
            canvas.restore()
        }

        // 6. Model-specific body creases, glass canopy, roof accents, headlights & taillights
        when (model) {
            VehicleAvatarModel.MACH_E -> drawMachEDetails(canvas, w, h, cx, size, paintColor, stripeStyle, headlightsOn)
            VehicleAvatarModel.MUSTANG -> drawMustangCoupeDetails(canvas, w, h, cx, size, paintColor, stripeStyle, headlightsOn)
            VehicleAvatarModel.EXPLORER -> drawExplorerDetails(canvas, w, h, cx, size, paintColor, headlightsOn)
            VehicleAvatarModel.BRONCO -> drawBroncoDetails(canvas, w, h, cx, size, paintColor, headlightsOn)
            VehicleAvatarModel.FLEX -> drawFlexDetails(canvas, w, h, cx, size, paintColor, headlightsOn)
        }

        // 7. Subtle Dead-Reckoning ("DR") badge anchored neatly at bottom center when DR is active
        if (isDeadReckoning) {
            drawDeadReckoningBadge(canvas, w, h, cx, size)
        }

        return bmp
    }

    private fun drawHeadlightBeams(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        model: VehicleAvatarModel,
        isDeadReckoning: Boolean
    ) {
        val beamTopY = h * 0.02f
        val beamOriginY = when (model) {
            VehicleAvatarModel.MUSTANG -> h * 0.19f
            VehicleAvatarModel.EXPLORER -> h * 0.185f
            VehicleAvatarModel.BRONCO -> h * 0.21f
            VehicleAvatarModel.FLEX -> h * 0.175f
            VehicleAvatarModel.MACH_E -> h * 0.21f
        }
        val leftBeam = Path().apply {
            moveTo(w * 0.34f, beamOriginY)
            lineTo(w * 0.16f, beamTopY)
            lineTo(w * 0.43f, beamTopY)
            lineTo(w * 0.41f, beamOriginY - h * 0.01f)
            close()
        }
        val rightBeam = Path().apply {
            moveTo(w * 0.66f, beamOriginY)
            lineTo(w * 0.84f, beamTopY)
            lineTo(w * 0.57f, beamTopY)
            lineTo(w * 0.59f, beamOriginY - h * 0.01f)
            close()
        }
        val alphaScale = if (isDeadReckoning) 0.72f else 1.0f
        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, beamOriginY + h * 0.01f,
                cx, beamTopY,
                intArrayOf(
                    Color.argb((235 * alphaScale).roundToInt(), 224, 248, 255),
                    Color.argb((140 * alphaScale).roundToInt(), 125, 225, 255),
                    Color.argb(0, 125, 225, 255)
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(leftBeam, beamPaint)
        canvas.drawPath(rightBeam, beamPaint)
    }

    private fun drawSideMirrors(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        model: VehicleAvatarModel,
        paintColor: VehiclePaintColor,
        isDeadReckoning: Boolean
    ) {
        val mirrorY = when (model) {
            VehicleAvatarModel.MUSTANG -> h * 0.41f
            VehicleAvatarModel.EXPLORER -> h * 0.35f
            VehicleAvatarModel.BRONCO -> h * 0.38f
            VehicleAvatarModel.FLEX -> h * 0.34f
            VehicleAvatarModel.MACH_E -> h * 0.39f
        }
        val innerX = when (model) {
            VehicleAvatarModel.EXPLORER, VehicleAvatarModel.BRONCO, VehicleAvatarModel.FLEX -> 0.245f
            VehicleAvatarModel.MUSTANG -> 0.285f
            VehicleAvatarModel.MACH_E -> 0.275f
        }
        val outerX = innerX - 0.075f
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (model == VehicleAvatarModel.BRONCO) Color.rgb(30, 36, 46) else paintColor.shadowArgb
            style = Paint.Style.FILL
        }
        val mirrorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isDeadReckoning -> Color.argb(150, 203, 213, 225)
                paintColor.isLightPaint -> Color.rgb(51, 65, 85)
                else -> Color.rgb(225, 243, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.018f).coerceAtLeast(1.2f)
        }
        val leftMirror = Path().apply {
            moveTo(w * innerX, mirrorY)
            lineTo(w * outerX, mirrorY + h * 0.03f)
            lineTo(w * (outerX + 0.015f), mirrorY + h * 0.07f)
            lineTo(w * innerX, mirrorY + h * 0.055f)
            close()
        }
        val rightMirror = Path().apply {
            moveTo(w * (1f - innerX), mirrorY)
            lineTo(w * (1f - outerX), mirrorY + h * 0.03f)
            lineTo(w * (1f - outerX - 0.015f), mirrorY + h * 0.07f)
            lineTo(w * (1f - innerX), mirrorY + h * 0.055f)
            close()
        }
        canvas.drawPath(leftMirror, mirrorPaint)
        canvas.drawPath(leftMirror, mirrorStroke)
        canvas.drawPath(rightMirror, mirrorPaint)
        canvas.drawPath(rightMirror, mirrorStroke)
    }

    private fun drawMachEDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        paintColor: VehiclePaintColor,
        stripeStyle: VehicleStripeStyle,
        headlightsOn: Boolean
    ) {
        val accentAlpha = if (paintColor.isLightPaint) 95 else 120
        val accentColor = if (paintColor.isLightPaint) Color.argb(accentAlpha, 51, 65, 85) else Color.argb(accentAlpha, 147, 197, 253)

        val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.38f, h * 0.23f, w * 0.35f, h * 0.38f, creasePaint)
        canvas.drawLine(w * 0.62f, h * 0.23f, w * 0.65f, h * 0.38f, creasePaint)

        val leftHaunch = Path().apply {
            moveTo(w * 0.285f, h * 0.60f)
            quadTo(w * 0.262f, h * 0.72f, w * 0.305f, h * 0.84f)
        }
        val rightHaunch = Path().apply {
            moveTo(w * 0.715f, h * 0.60f)
            quadTo(w * 0.738f, h * 0.72f, w * 0.695f, h * 0.84f)
        }
        canvas.drawPath(leftHaunch, creasePaint)
        canvas.drawPath(rightHaunch, creasePaint)

        // Panoramic Glass Canopy (kept completely clear of racing stripes on Mach-E)
        val glassCanopy = Path().apply {
            moveTo(w * 0.34f, h * 0.38f)
            quadTo(cx, h * 0.345f, w * 0.66f, h * 0.38f)
            lineTo(w * 0.68f, h * 0.56f)
            quadTo(w * 0.665f, h * 0.72f, w * 0.62f, h * 0.80f)
            quadTo(cx, h * 0.825f, w * 0.38f, h * 0.80f)
            quadTo(w * 0.335f, h * 0.72f, w * 0.32f, h * 0.56f)
            close()
        }
        drawTintedGlassCanopy(canvas, glassCanopy, w, h, cx, size, h * 0.35f, h * 0.82f)

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.32f, leftX2 = 0.405f, y1 = 0.215f, y2 = 0.195f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.325f, leftX2 = 0.425f, y1 = 0.885f, y2 = 0.892f)
    }

    private fun drawMustangCoupeDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        paintColor: VehiclePaintColor,
        stripeStyle: VehicleStripeStyle,
        headlightsOn: Boolean
    ) {
        // Long sculpted coupe hood vents & power dome creases
        val ventPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (paintColor.isLightPaint) Color.argb(135, 30, 41, 59) else Color.argb(165, 8, 13, 24)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(w * 0.355f, h * 0.265f, w * 0.405f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
        canvas.drawRoundRect(RectF(w * 0.595f, h * 0.265f, w * 0.645f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)

        // Swept fastback windshield + painted roof panel + rear fastback glass
        val windshield = Path().apply {
            moveTo(w * 0.345f, h * 0.415f)
            quadTo(cx, h * 0.375f, w * 0.655f, h * 0.415f)
            lineTo(w * 0.635f, h * 0.525f)
            quadTo(cx, h * 0.505f, w * 0.365f, h * 0.525f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.37f, h * 0.675f)
            quadTo(cx, h * 0.665f, w * 0.63f, h * 0.675f)
            lineTo(w * 0.605f, h * 0.815f)
            quadTo(cx, h * 0.835f, w * 0.395f, h * 0.815f)
            close()
        }
        drawTintedGlassCanopy(canvas, windshield, w, h, cx, size, h * 0.38f, h * 0.53f, drawGlare = true)
        drawTintedGlassCanopy(canvas, rearGlass, w, h, cx, size, h * 0.66f, h * 0.83f, drawGlare = false)

        // Subtle rear deck spoiler lip
        val spoilerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.02f).coerceAtLeast(1.4f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.31f, h * 0.865f, w * 0.69f, h * 0.865f, spoilerPaint)

        if (stripeStyle.stripeArgb != null) {
            // Stripes naturally show clearly across the painted roof between windshield & rear glass
            drawRoofStripeAccents(canvas, w, h, stripeStyle.stripeArgb, roofStartY = 0.525f, roofEndY = 0.672f, alpha = 255)
        }

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.315f, leftX2 = 0.405f, y1 = 0.195f, y2 = 0.18f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.32f, leftX2 = 0.43f, y1 = 0.902f, y2 = 0.905f)
    }

    private fun drawExplorerDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        paintColor: VehiclePaintColor,
        headlightsOn: Boolean
    ) {
        // Large 3-row SUV windshield + rear glass + metallic roof rails
        val windshield = Path().apply {
            moveTo(w * 0.305f, h * 0.335f)
            quadTo(cx, h * 0.305f, w * 0.695f, h * 0.335f)
            lineTo(w * 0.675f, h * 0.445f)
            quadTo(cx, h * 0.425f, w * 0.325f, h * 0.445f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.33f, h * 0.785f)
            lineTo(w * 0.67f, h * 0.785f)
            lineTo(w * 0.69f, h * 0.875f)
            quadTo(cx, h * 0.888f, w * 0.31f, h * 0.875f)
            close()
        }
        drawTintedGlassCanopy(canvas, windshield, w, h, cx, size, h * 0.31f, h * 0.45f, drawGlare = true)
        drawTintedGlassCanopy(canvas, rearGlass, w, h, cx, size, h * 0.78f, h * 0.89f, drawGlare = false)

        // Panoramic twin-panel sunroof outline in roof center
        val sunroofPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 16, 26, 44)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(w * 0.365f, h * 0.475f, w * 0.635f, h * 0.745f),
            size * 0.025f,
            size * 0.025f,
            sunroofPaint
        )

        // Dual Explorer satin-silver roof rails
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (paintColor.isLightPaint) Color.rgb(71, 85, 105) else Color.rgb(203, 213, 225)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.022f).coerceAtLeast(1.5f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.32f, h * 0.455f, w * 0.32f, h * 0.79f, railPaint)
        canvas.drawLine(w * 0.68f, h * 0.455f, w * 0.68f, h * 0.79f, railPaint)

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.285f, leftX2 = 0.395f, y1 = 0.19f, y2 = 0.185f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.295f, leftX2 = 0.415f, y1 = 0.905f, y2 = 0.908f)
    }

    private fun drawBroncoDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        paintColor: VehiclePaintColor,
        headlightsOn: Boolean
    ) {
        // Bronco trail-sight hood handles near front corners
        val trailSightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 36, 46)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.024f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.29f, h * 0.235f, w * 0.29f, h * 0.295f, trailSightPaint)
        canvas.drawLine(w * 0.71f, h * 0.235f, w * 0.71f, h * 0.295f, trailSightPaint)

        // Upright boxy windshield
        val windshield = Path().apply {
            moveTo(w * 0.30f, h * 0.37f)
            lineTo(w * 0.70f, h * 0.37f)
            lineTo(w * 0.69f, h * 0.46f)
            lineTo(w * 0.31f, h * 0.46f)
            close()
        }
        drawTintedGlassCanopy(canvas, windshield, w, h, cx, size, h * 0.37f, h * 0.46f, drawGlare = true)

        // Molded-in-color charcoal modular hardtop roof panels
        val hardtopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 41, 52)
            style = Paint.Style.FILL
        }
        val hardtopRect = RectF(w * 0.305f, h * 0.47f, w * 0.695f, h * 0.855f)
        canvas.drawRoundRect(hardtopRect, size * 0.025f, size * 0.025f, hardtopPaint)

        // Modular roof panel seam lines
        val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(145, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.013f).coerceAtLeast(1f)
        }
        canvas.drawLine(w * 0.31f, h * 0.61f, w * 0.69f, h * 0.61f, seamPaint)
        canvas.drawLine(cx, h * 0.475f, cx, h * 0.61f, seamPaint)
        canvas.drawRoundRect(hardtopRect, size * 0.025f, size * 0.025f, seamPaint)

        // Signature Bronco round + horizontal bar LED headlights
        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.295f, leftX2 = 0.39f, y1 = 0.21f, y2 = 0.21f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.275f, leftX2 = 0.34f, y1 = 0.875f, y2 = 0.875f)
    }

    private fun drawFlexDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        paintColor: VehiclePaintColor,
        headlightsOn: Boolean
    ) {
        // Signature Ford Flex upright wide windshield
        val windshield = Path().apply {
            moveTo(w * 0.29f, h * 0.31f)
            quadTo(cx, h * 0.295f, w * 0.71f, h * 0.31f)
            lineTo(w * 0.70f, h * 0.415f)
            quadTo(cx, h * 0.405f, w * 0.30f, h * 0.415f)
            close()
        }
        // Steep squared-off rear liftgate glass
        val rearGlass = Path().apply {
            moveTo(w * 0.305f, h * 0.845f)
            lineTo(w * 0.695f, h * 0.845f)
            lineTo(w * 0.705f, h * 0.90f)
            lineTo(w * 0.295f, h * 0.90f)
            close()
        }
        drawTintedGlassCanopy(canvas, windshield, w, h, cx, size, h * 0.295f, h * 0.415f, drawGlare = true)
        drawTintedGlassCanopy(canvas, rearGlass, w, h, cx, size, h * 0.845f, h * 0.90f, drawGlare = false)

        // Ford Flex signature flat contrasting roof panel with multi-panel Vista Roof glass
        val roofRect = RectF(w * 0.305f, h * 0.425f, w * 0.695f, h * 0.835f)
        val roofBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (paintColor.isLightPaint) Color.rgb(30, 41, 59) else Color.argb(190, 226, 232, 240)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        canvas.drawRoundRect(roofRect, size * 0.018f, size * 0.018f, roofBasePaint)

        // Multi-panel Vista Roof skylights (front moonroof + dual middle + rear skylight)
        val vistaGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 15, 25, 44)
            style = Paint.Style.FILL
        }
        val vistaTrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.010f).coerceAtLeast(0.9f)
        }
        val frontSkylight = RectF(w * 0.355f, h * 0.448f, w * 0.645f, h * 0.56f)
        val midLeftSkylight = RectF(w * 0.355f, h * 0.585f, w * 0.485f, h * 0.705f)
        val midRightSkylight = RectF(w * 0.515f, h * 0.585f, w * 0.645f, h * 0.705f)
        val rearSkylight = RectF(w * 0.355f, h * 0.73f, w * 0.645f, h * 0.812f)
        listOf(frontSkylight, midLeftSkylight, midRightSkylight, rearSkylight).forEach { pane ->
            canvas.drawRoundRect(pane, size * 0.014f, size * 0.014f, vistaGlassPaint)
            canvas.drawRoundRect(pane, size * 0.014f, size * 0.014f, vistaTrimPaint)
        }

        // Signature Flex longitudinal roof rails & subtle side flank character grooves
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (paintColor.isLightPaint) Color.rgb(71, 85, 105) else Color.rgb(203, 213, 225)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.020f).coerceAtLeast(1.4f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.315f, h * 0.435f, w * 0.315f, h * 0.825f, railPaint)
        canvas.drawLine(w * 0.685f, h * 0.435f, w * 0.685f, h * 0.825f, railPaint)

        // Subtle hood character ribs + horizontal bar grille cue
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (paintColor.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(120, 148, 197, 253)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.34f, h * 0.195f, w * 0.33f, h * 0.30f, groovePaint)
        canvas.drawLine(w * 0.66f, h * 0.195f, w * 0.67f, h * 0.30f, groovePaint)

        // Distinctive wide rectangular Flex nose headlights & squared rear taillights
        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.275f, leftX2 = 0.395f, y1 = 0.168f, y2 = 0.168f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.275f, leftX2 = 0.385f, y1 = 0.916f, y2 = 0.916f)
    }

    private fun drawTintedGlassCanopy(
        canvas: Canvas,
        glassPath: Path,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        gradStartY: Float,
        gradEndY: Float,
        drawGlare: Boolean = true
    ) {
        val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 28, 48)
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, gradStartY,
                cx, gradEndY,
                intArrayOf(
                    Color.rgb(28, 55, 92),
                    Color.rgb(10, 18, 34),
                    Color.rgb(16, 28, 48)
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(glassPath, glassPaint)

        if (drawGlare) {
            canvas.save()
            canvas.clipPath(glassPath)
            val glarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(80, 186, 230, 253)
                style = Paint.Style.FILL
            }
            canvas.drawRect(
                RectF(w * 0.30f, gradStartY + (gradEndY - gradStartY) * 0.08f, w * 0.70f, gradStartY + (gradEndY - gradStartY) * 0.24f),
                glarePaint
            )
            canvas.restore()
        }

        val glassTrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 125, 211, 252)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
        }
        canvas.drawPath(glassPath, glassTrimPaint)
    }

    private fun drawRoofStripeAccents(
        canvas: Canvas,
        w: Float,
        h: Float,
        stripeArgb: Int,
        roofStartY: Float,
        roofEndY: Float,
        alpha: Int
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(
                alpha.coerceIn(0, 255),
                Color.red(stripeArgb),
                Color.green(stripeArgb),
                Color.blue(stripeArgb)
            )
            style = Paint.Style.FILL
        }
        canvas.drawRect(RectF(w * 0.425f, h * roofStartY, w * 0.482f, h * roofEndY), paint)
        canvas.drawRect(RectF(w * 0.518f, h * roofStartY, w * 0.575f, h * roofEndY), paint)
    }

    private fun drawNoseHeadlights(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        headlightsOn: Boolean,
        leftX1: Float,
        leftX2: Float,
        y1: Float,
        y2: Float
    ) {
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
            canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, ledGlowPaint)
            canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, ledCorePaint)
            canvas.drawLine(w * (1f - leftX1), h * y1, w * (1f - leftX2), h * y2, ledGlowPaint)
            canvas.drawLine(w * (1f - leftX1), h * y1, w * (1f - leftX2), h * y2, ledCorePaint)
        } else {
            val subtleDrlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(185, 210, 232, 250)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.017f).coerceAtLeast(1.2f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, subtleDrlPaint)
            canvas.drawLine(w * (1f - leftX1), h * y1, w * (1f - leftX2), h * y2, subtleDrlPaint)
        }
    }

    private fun drawCrimsonTaillights(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        leftX1: Float,
        leftX2: Float,
        y1: Float,
        y2: Float
    ) {
        // Rear taillights remain illuminated in both Night and Daytime DRL modes
        // (matching real-world Ford Mustang Mach-E DRL signature)
        val tailGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.048f).coerceAtLeast(3.0f)
            strokeCap = Paint.Cap.ROUND
        }
        val tailCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 59, 92)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.025f).coerceAtLeast(1.8f)
            strokeCap = Paint.Cap.ROUND
        }
        val tailHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 190, 200)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, tailGlowPaint)
        canvas.drawLine(w * (1f - leftX2), h * y2, w * (1f - leftX1), h * y1, tailGlowPaint)
        canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, tailCorePaint)
        canvas.drawLine(w * (1f - leftX2), h * y2, w * (1f - leftX1), h * y1, tailCorePaint)
        canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, tailHighlightPaint)
        canvas.drawLine(w * (1f - leftX2), h * y2, w * (1f - leftX1), h * y1, tailHighlightPaint)
    }

    private fun drawDeadReckoningBadge(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int
    ) {
        val pillW = w * 0.30f
        val pillH = h * 0.135f
        val top = h * 0.845f
        val rect = RectF(cx - pillW * 0.5f, top, cx + pillW * 0.5f, (top + pillH).coerceAtMost(h - 2f))
        val corner = pillH * 0.45f

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(232, 15, 23, 42)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(245, 158, 11) // Subtle high-contrast amber border
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.016f).coerceAtLeast(1.4f)
        }
        canvas.drawRoundRect(rect, corner, corner, bgPaint)
        canvas.drawRoundRect(rect, corner, corner, borderPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(253, 230, 138)
            textSize = (pillH * 0.70f).coerceAtLeast(9f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baseline = rect.centerY() - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText("DR", rect.centerX(), baseline, textPaint)
    }

    private fun buildMachEBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.165f)
            cubicTo(w * 0.61f, h * 0.165f, w * 0.70f, h * 0.195f, w * 0.725f, h * 0.275f)
            cubicTo(w * 0.742f, h * 0.42f, w * 0.735f, h * 0.56f, w * 0.748f, h * 0.69f)
            cubicTo(w * 0.754f, h * 0.80f, w * 0.725f, h * 0.885f, w * 0.655f, h * 0.905f)
            quadTo(cx, h * 0.922f, w * 0.345f, h * 0.905f)
            cubicTo(w * 0.275f, h * 0.885f, w * 0.246f, h * 0.80f, w * 0.252f, h * 0.69f)
            cubicTo(w * 0.265f, h * 0.56f, w * 0.258f, h * 0.42f, w * 0.275f, h * 0.275f)
            cubicTo(w * 0.30f, h * 0.195f, w * 0.39f, h * 0.165f, cx, h * 0.165f)
            close()
        }
    }

    private fun buildMustangCoupeBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            // Sleeker, slightly longer hood & sharper coupe shoulders
            moveTo(cx, h * 0.15f)
            cubicTo(w * 0.60f, h * 0.15f, w * 0.685f, h * 0.175f, w * 0.71f, h * 0.255f)
            cubicTo(w * 0.722f, h * 0.41f, w * 0.715f, h * 0.57f, w * 0.732f, h * 0.70f)
            cubicTo(w * 0.738f, h * 0.82f, w * 0.71f, h * 0.895f, w * 0.645f, h * 0.915f)
            quadTo(cx, h * 0.93f, w * 0.355f, h * 0.915f)
            cubicTo(w * 0.29f, h * 0.895f, w * 0.262f, h * 0.82f, w * 0.268f, h * 0.70f)
            cubicTo(w * 0.285f, h * 0.57f, w * 0.278f, h * 0.41f, w * 0.29f, h * 0.255f)
            cubicTo(w * 0.315f, h * 0.175f, w * 0.40f, h * 0.15f, cx, h * 0.15f)
            close()
        }
    }

    private fun buildExplorerBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            // Full-size 3-row SUV: broader squared shoulders, longer straight flanks
            moveTo(cx, h * 0.155f)
            cubicTo(w * 0.635f, h * 0.155f, w * 0.735f, h * 0.18f, w * 0.755f, h * 0.25f)
            lineTo(w * 0.76f, h * 0.825f)
            cubicTo(w * 0.76f, h * 0.89f, w * 0.72f, h * 0.915f, w * 0.65f, h * 0.92f)
            quadTo(cx, h * 0.928f, w * 0.35f, h * 0.92f)
            cubicTo(w * 0.28f, h * 0.915f, w * 0.24f, h * 0.89f, w * 0.24f, h * 0.825f)
            lineTo(w * 0.245f, h * 0.25f)
            cubicTo(w * 0.265f, h * 0.18f, w * 0.365f, h * 0.155f, cx, h * 0.155f)
            close()
        }
    }

    private fun buildBroncoBodyPath(w: Float, h: Float): Path {
        // Boxy off-road 4x4 silhouette with flared squared fenders
        val rect = RectF(w * 0.245f, h * 0.185f, w * 0.755f, h * 0.895f)
        return Path().apply {
            addRoundRect(rect, w * 0.085f, h * 0.055f, Path.Direction.CW)
        }
    }

    private fun buildFlexBodyPath(w: Float, h: Float): Path {
        // Distinctive elongated, flat-roof squared-off full-size wagon/crossover silhouette
        val rect = RectF(w * 0.238f, h * 0.145f, w * 0.762f, h * 0.932f)
        return Path().apply {
            addRoundRect(rect, w * 0.068f, h * 0.042f, Path.Direction.CW)
        }
    }
}
