package com.example.overlays

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.example.state.ModelPaintCatalog
import com.example.state.ModelPaintSwatch
import com.example.state.MustangBodyStyle
import com.example.state.MysteryAnimationFrame
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import kotlin.math.roundToInt

/**
 * Renders a high-visibility top-down vehicle map avatar (pointing strictly to 12 o'clock)
 * shared across Android Auto (`DEFAULT_SIZE_DP = 156f`), phone map (`PHONE_MAP_SIZE_DP = 76f`),
 * and the phone Settings preview studio.
 *
 * Enforces:
 * - 5 family models (Mach-E, Mustang Fastback/Convertible, Ford Flex, BMW E93, Lucid Air),
 *   3 generic rental styles (Generic Sedan, Generic SUV, Generic Pickup Truck), plus static `?` slot
 * - Model-aware paint palettes (Lucid Air 8 colors, BMW E93 10 labels, Standard 10 colors)
 * - Strictly panel-clipped racing stripes (Mach-E & Mustang only — never on glass or soft top)
 * - Day/Night headlight rules: Daytime DRL turns OFF front headlight beams while keeping
 *   rear crimson taillights illuminated; Night mode turns ON front LED headlight cones + taillights
 * - Bounded LRU bitmap cache keyed by full [VehicleAvatarAppearance] + lighting + convertible state
 */
object MachEVehicleDrawable {

    private data class CacheKey(
        val sizePx: Int,
        val headlightsOn: Boolean,
        val appearance: VehicleAvatarAppearance,
        val convertibleTopDown: Boolean,
        val isDeadReckoning: Boolean,
        val mysteryAnimationFrame: MysteryAnimationFrame,
        val normalizePadding: Boolean
    )

    private const val MAX_CACHE_ENTRIES = 64
    private const val NORMALIZED_CONTENT_FILL_FRACTION = 0.90f
    private const val NORMALIZED_ALPHA_THRESHOLD = 12
    private const val NORMALIZED_BODY_ALPHA_THRESHOLD = 245
    private val bitmapCache = LinkedHashMap<CacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    const val DEFAULT_SIZE_DP: Float = 156f // 150% of original 104dp Android Auto scale
    const val PHONE_MAP_SIZE_DP: Float = 76f

    fun createBitmap(
        sizePx: Int,
        headlightsOn: Boolean = true,
        model: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
        stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
        isDeadReckoning: Boolean = false,
        appearance: VehicleAvatarAppearance? = null,
        convertibleTopDown: Boolean = false,
        mysteryAnimationFrame: MysteryAnimationFrame = MysteryAnimationFrame.STATIC,
        normalizePadding: Boolean = false
    ): Bitmap {
        val safeSize = sizePx.coerceIn(48, 720)
        val resolvedAppearance = (appearance ?: VehicleAvatarAppearance(
            model = model,
            paintColor = paintColor,
            stripeStyle = stripeStyle
        )).normalized()
        val effectiveTopDown = resolvedAppearance.isConvertibleActive && convertibleTopDown
        val effectiveMysteryFrame = if (resolvedAppearance.model == VehicleAvatarModel.MYSTERY) {
            mysteryAnimationFrame
        } else {
            MysteryAnimationFrame.STATIC
        }
        val key = CacheKey(
            sizePx = safeSize,
            headlightsOn = headlightsOn,
            appearance = resolvedAppearance,
            convertibleTopDown = effectiveTopDown,
            isDeadReckoning = isDeadReckoning,
            mysteryAnimationFrame = effectiveMysteryFrame,
            normalizePadding = normalizePadding
        )
        synchronized(bitmapCache) {
            bitmapCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rawRendered = renderVehicleBitmap(
            size = safeSize,
            headlightsOn = headlightsOn,
            appearance = resolvedAppearance,
            convertibleTopDown = effectiveTopDown,
            isDeadReckoning = isDeadReckoning,
            mysteryAnimationFrame = effectiveMysteryFrame
        )
        val rendered = if (normalizePadding) {
            normalizeTransparentCanvasPadding(rawRendered, targetSizePx = safeSize)
        } else {
            rawRendered
        }
        synchronized(bitmapCache) {
            bitmapCache[key] = rendered
            while (bitmapCache.size > MAX_CACHE_ENTRIES) {
                val eldestKey = bitmapCache.keys.firstOrNull() ?: break
                bitmapCache.remove(eldestKey)
            }
        }
        return rendered
    }

    /**
     * Trims excessive transparent outer margins from a rendered vehicle bitmap and scales/centers
     * the vehicle silhouette uniformly into [targetSizePx] so every vehicle model has consistent
     * visual weight on Android Auto maps in both daytime and nighttime lighting.
     *
     * When soft translucent aura or nighttime headlight projection cones (`alpha < 245`) extend
     * beyond the opaque painted vehicle body (`alpha >= 245`), scales from the opaque body bounds
     * centered on the body's geometric midpoint so headlight beams never shrink or decenter the
     * vehicle silhouette.
     */
    fun normalizeTransparentCanvasPadding(
        source: Bitmap,
        targetSizePx: Int = source.width,
        fillFraction: Float = NORMALIZED_CONTENT_FILL_FRACTION
    ): Bitmap {
        val srcW = source.width
        val srcH = source.height
        val dstSize = targetSizePx.coerceIn(48, 720)
        if (srcW <= 0 || srcH <= 0) return source

        val pixels = IntArray(srcW * srcH)
        source.getPixels(pixels, 0, srcW, 0, 0, srcW, srcH)

        var visMinX = srcW
        var visMinY = srcH
        var visMaxX = -1
        var visMaxY = -1

        var bodyMinX = srcW
        var bodyMinY = srcH
        var bodyMaxX = -1
        var bodyMaxY = -1

        for (y in 0 until srcH) {
            val rowOffset = y * srcW
            for (x in 0 until srcW) {
                val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
                if (alpha > NORMALIZED_ALPHA_THRESHOLD) {
                    if (x < visMinX) visMinX = x
                    if (x > visMaxX) visMaxX = x
                    if (y < visMinY) visMinY = y
                    if (y > visMaxY) visMaxY = y
                    if (alpha >= NORMALIZED_BODY_ALPHA_THRESHOLD) {
                        if (x < bodyMinX) bodyMinX = x
                        if (x > bodyMaxX) bodyMaxX = x
                        if (y < bodyMinY) bodyMinY = y
                        if (y > bodyMaxY) bodyMaxY = y
                    }
                }
            }
        }

        if (visMaxX < visMinX || visMaxY < visMinY) {
            return source
        }

        val hasOpaqueBody = bodyMaxX >= bodyMinX && bodyMaxY >= bodyMinY
        val hasSoftOverhang = hasOpaqueBody && (
            visMinX < bodyMinX - 2 ||
                visMaxX > bodyMaxX + 2 ||
                visMinY < bodyMinY - 2 ||
                visMaxY > bodyMaxY + 2
            )

        val out = Bitmap.createBitmap(dstSize, dstSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val clampedFill = fillFraction.coerceIn(0.75f, 0.96f)

        if (hasSoftOverhang) {
            val bodyW = (bodyMaxX - bodyMinX + 1).toFloat()
            val bodyH = (bodyMaxY - bodyMinY + 1).toFloat()
            val maxBodyDim = maxOf(bodyW, bodyH).coerceAtLeast(1f)
            // Keep opaque car body at a uniform ~80% visual weight across all models & lighting states,
            // reserving clean symmetric headroom for nighttime headlight projection cones and rim glow.
            val targetBodyExtent = dstSize * (clampedFill * 0.88f).coerceIn(0.74f, 0.86f)
            val scale = targetBodyExtent / maxBodyDim
            val bodyCenterX = (bodyMinX + bodyMaxX + 1) * 0.5f
            val bodyCenterY = (bodyMinY + bodyMaxY + 1) * 0.5f
            val matrix = Matrix().apply {
                postTranslate(-bodyCenterX, -bodyCenterY)
                postScale(scale, scale)
                postTranslate(dstSize * 0.5f, dstSize * 0.5f)
            }
            canvas.drawBitmap(source, matrix, paint)
            return out
        }

        val contentW = (visMaxX - visMinX + 1).toFloat()
        val contentH = (visMaxY - visMinY + 1).toFloat()
        val maxContentDim = maxOf(contentW, contentH).coerceAtLeast(1f)
        val targetExtent = dstSize * clampedFill
        val scale = targetExtent / maxContentDim

        val scaledW = contentW * scale
        val scaledH = contentH * scale
        val dstLeft = (dstSize - scaledW) * 0.5f
        val dstTop = (dstSize - scaledH) * 0.5f

        val srcRect = android.graphics.Rect(visMinX, visMinY, visMaxX + 1, visMaxY + 1)
        val dstRect = RectF(dstLeft, dstTop, dstLeft + scaledW, dstTop + scaledH)
        canvas.drawBitmap(source, srcRect, dstRect, paint)
        return out
    }

    /**
     * Viewport-proportional Android Auto marker builder sized directly in surface pixels
     * (e.g., 14% of `stableArea.height`, clamped to `72..140 px`), with normalized transparent
     * canvas padding and bilinear bitmap filtering enabled.
     */
    fun createWithPixelSize(
        context: Context,
        sizePx: Int,
        headlightsOn: Boolean = true,
        model: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
        stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
        isDeadReckoning: Boolean = false,
        appearance: VehicleAvatarAppearance? = null,
        convertibleTopDown: Boolean = false,
        mysteryAnimationFrame: MysteryAnimationFrame = MysteryAnimationFrame.STATIC,
        normalizePadding: Boolean = true
    ): Drawable {
        val safePx = sizePx.coerceIn(48, 720)
        return BitmapDrawable(
            context.resources,
            createBitmap(
                sizePx = safePx,
                headlightsOn = headlightsOn,
                model = model,
                paintColor = paintColor,
                stripeStyle = stripeStyle,
                isDeadReckoning = isDeadReckoning,
                appearance = appearance,
                convertibleTopDown = convertibleTopDown,
                mysteryAnimationFrame = mysteryAnimationFrame,
                normalizePadding = normalizePadding
            )
        ).apply {
            isFilterBitmap = true
            paint.isFilterBitmap = true
            paint.isAntiAlias = true
            paint.isDither = true
        }
    }

    fun create(
        context: Context,
        sizeDp: Float = DEFAULT_SIZE_DP,
        headlightsOn: Boolean = true,
        model: VehicleAvatarModel = VehicleAvatarModel.MACH_E,
        paintColor: VehiclePaintColor = VehiclePaintColor.VELOCITY_BLUE,
        stripeStyle: VehicleStripeStyle = VehicleStripeStyle.NONE,
        isDeadReckoning: Boolean = false,
        appearance: VehicleAvatarAppearance? = null,
        convertibleTopDown: Boolean = false,
        mysteryAnimationFrame: MysteryAnimationFrame = MysteryAnimationFrame.STATIC,
        densityOverride: Float? = null,
        normalizePadding: Boolean = false
    ): Drawable {
        val density = (densityOverride ?: context.resources.displayMetrics.density).coerceAtLeast(0.75f)
        val px = (sizeDp * density).roundToInt().coerceAtLeast(64)
        return createWithPixelSize(
            context = context,
            sizePx = px,
            headlightsOn = headlightsOn,
            model = model,
            paintColor = paintColor,
            stripeStyle = stripeStyle,
            isDeadReckoning = isDeadReckoning,
            appearance = appearance,
            convertibleTopDown = convertibleTopDown,
            mysteryAnimationFrame = mysteryAnimationFrame,
            normalizePadding = normalizePadding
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
        appearance: VehicleAvatarAppearance,
        convertibleTopDown: Boolean,
        isDeadReckoning: Boolean,
        mysteryAnimationFrame: MysteryAnimationFrame
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val w = size.toFloat()
        val h = size.toFloat()
        val cx = w * 0.5f
        val model = appearance.model

        // Phase 3B2 Mystery (?) novelty avatars have fully bespoke silhouettes, lighting & FX
        if (model == VehicleAvatarModel.MYSTERY) {
            MysteryVehicleAvatarRenderer.drawMysteryVehicle(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                variant = appearance.mysteryVehicleVariant,
                headlightsOn = headlightsOn,
                animationFrame = mysteryAnimationFrame,
                isDeadReckoning = isDeadReckoning,
                drawGlass = { path, startY, endY, glare ->
                    drawTintedGlassCanopy(canvas, path, w, h, cx, size, startY, endY, glare)
                },
                drawHeadlights = { x1, x2, y1, y2 ->
                    drawNoseHeadlights(canvas, w, h, size, headlightsOn, x1, x2, y1, y2)
                },
                drawTaillights = { x1, x2, y1, y2 ->
                    drawCrimsonTaillights(canvas, w, h, size, x1, x2, y1, y2)
                }
            )
            if (isDeadReckoning) {
                drawDeadReckoningBadge(canvas, w, h, cx, size)
            }
            return bmp
        }

        val swatch: ModelPaintSwatch = ModelPaintCatalog.resolveSwatch(model, appearance.effectivePaintColor)

        // 1. Bright forward LED headlight projection cones (Night mode ONLY; OFF in Daytime DRL)
        if (headlightsOn) {
            drawHeadlightBeams(canvas, w, h, cx, model, isDeadReckoning)
        }

        // 2. Model-specific top-down silhouette
        val bodyPath = when (model) {
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY -> buildMachEBodyPath(w, h)
            VehicleAvatarModel.MUSTANG -> buildMustangCoupeBodyPath(w, h)
            VehicleAvatarModel.FLEX -> buildFlexBodyPath(w, h)
            VehicleAvatarModel.BMW_E93 -> VehicleAvatarSilhouetteRenderer.buildBmwE93BodyPath(w, h)
            VehicleAvatarModel.LUCID_AIR -> VehicleAvatarSilhouetteRenderer.buildLucidAirBodyPath(w, h)
            VehicleAvatarModel.GENERIC_SEDAN -> VehicleAvatarSilhouetteRenderer.buildGenericSedanBodyPath(w, h)
            VehicleAvatarModel.GENERIC_SUV -> VehicleAvatarSilhouetteRenderer.buildGenericSuvBodyPath(w, h)
            VehicleAvatarModel.GENERIC_PICKUP -> VehicleAvatarSilhouetteRenderer.buildGenericPickupBodyPath(w, h)
            VehicleAvatarModel.EXPLORER -> buildExplorerBodyPath(w, h)
            VehicleAvatarModel.BRONCO -> buildBroncoBodyPath(w, h)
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

        // Subtle dark drop anchor beneath rim halo for crisp daylight map legibility
        val darkShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (isDeadReckoning) 135 else 175, 4, 10, 24)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.088f).coerceAtLeast(4.5f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, darkShadowPaint)

        // Crisp silhouette rim halo
        val rimHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isDeadReckoning -> Color.argb(140, 203, 213, 225)
                swatch.isLightPaint -> Color.rgb(30, 41, 59)
                else -> Color.rgb(240, 249, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.048f).coerceAtLeast(2.6f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, rimHaloPaint)

        // Side mirrors
        drawSideMirrors(canvas, w, h, size, model, swatch, isDeadReckoning)

        // Legacy Bronco tailgate spare tire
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
            color = swatch.baseArgb
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.22f, h * 0.50f,
                w * 0.78f, h * 0.50f,
                intArrayOf(
                    swatch.shadowArgb,
                    swatch.midtoneArgb,
                    swatch.highlightArgb,
                    swatch.baseArgb,
                    swatch.shadowArgb
                ),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, bodyFillPaint)

        // 5. Dual Racing Stripes (STRICTLY Mach-E and Mustang only; clipped strictly to painted panels)
        val stripeStyle = appearance.effectiveStripeStyle
        val stripeArgb = stripeStyle.stripeArgb
        if (model.supportsStripes && stripeArgb != null) {
            drawPanelClippedRacingStripes(
                canvas = canvas,
                bodyPath = bodyPath,
                w = w,
                h = h,
                size = size,
                model = model,
                mustangBodyStyle = appearance.mustangBodyStyle,
                stripeStyle = stripeStyle,
                stripeArgb = stripeArgb
            )
        }

        val drawGlassHelper: (Path, Float, Float, Boolean) -> Unit = { path, startY, endY, glare ->
            drawTintedGlassCanopy(canvas, path, w, h, cx, size, startY, endY, glare)
        }
        val drawHeadlightsHelper: (Float, Float, Float, Float) -> Unit = { x1, x2, y1, y2 ->
            drawNoseHeadlights(canvas, w, h, size, headlightsOn, x1, x2, y1, y2)
        }
        val drawTaillightsHelper: (Float, Float, Float, Float) -> Unit = { x1, x2, y1, y2 ->
            drawCrimsonTaillights(canvas, w, h, size, x1, x2, y1, y2)
        }

        // 6. Model-specific body creases, glass canopy, roof/trim/convertible, headlights & taillights
        when (model) {
            VehicleAvatarModel.MACH_E -> drawMachEDetails(
                canvas, w, h, cx, size, swatch, headlightsOn
            )
            VehicleAvatarModel.MUSTANG -> if (appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) {
                VehicleAvatarSilhouetteRenderer.drawMustangConvertibleDetails(
                    canvas = canvas,
                    w = w,
                    h = h,
                    cx = cx,
                    size = size,
                    swatch = swatch,
                    appearance = appearance,
                    topDown = convertibleTopDown,
                    headlightsOn = headlightsOn,
                    drawGlass = drawGlassHelper,
                    drawHeadlights = drawHeadlightsHelper,
                    drawTaillights = drawTaillightsHelper
                )
            } else {
                drawMustangFastbackDetails(canvas, w, h, cx, size, swatch, headlightsOn)
            }
            VehicleAvatarModel.FLEX -> VehicleAvatarSilhouetteRenderer.drawFlexDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper
            )
            VehicleAvatarModel.BMW_E93 -> VehicleAvatarSilhouetteRenderer.drawBmwE93Details(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                topDown = convertibleTopDown,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper
            )
            VehicleAvatarModel.LUCID_AIR -> VehicleAvatarSilhouetteRenderer.drawLucidAirDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                headlightsOn = headlightsOn,
                drawGlass = drawGlassHelper
            )
            VehicleAvatarModel.GENERIC_SEDAN -> VehicleAvatarSilhouetteRenderer.drawGenericSedanDetails(
                canvas, w, h, cx, size, swatch, drawGlassHelper, drawHeadlightsHelper, drawTaillightsHelper
            )
            VehicleAvatarModel.GENERIC_SUV -> VehicleAvatarSilhouetteRenderer.drawGenericSuvDetails(
                canvas, w, h, cx, size, swatch, drawGlassHelper, drawHeadlightsHelper, drawTaillightsHelper
            )
            VehicleAvatarModel.GENERIC_PICKUP -> VehicleAvatarSilhouetteRenderer.drawGenericPickupDetails(
                canvas, w, h, cx, size, swatch, drawGlassHelper, drawHeadlightsHelper, drawTaillightsHelper
            )
            VehicleAvatarModel.MYSTERY -> VehicleAvatarSilhouetteRenderer.drawMysteryStaticOverlay(
                canvas, w, h, cx, size, drawHeadlightsHelper, drawTaillightsHelper
            )
            VehicleAvatarModel.EXPLORER -> drawExplorerDetails(canvas, w, h, cx, size, swatch, headlightsOn)
            VehicleAvatarModel.BRONCO -> drawBroncoDetails(canvas, w, h, cx, size, headlightsOn)
        }

        // 7. Subtle Dead-Reckoning ("DR") badge anchored neatly at bottom center when DR is active
        if (isDeadReckoning) {
            drawDeadReckoningBadge(canvas, w, h, cx, size)
        }

        return bmp
    }

    /**
     * Clips dual racing stripes strictly to painted bodywork panels:
     * - Mach-E: Front hood + rear liftgate ONLY (never across windshield or panoramic glass roof)
     * - Mustang Fastback: Front hood + painted roof panel + rear decklid (never across windshields)
     * - Mustang Convertible: Front hood + rear trunk decklid ONLY (never across soft top or open cabin)
     */
    private fun drawPanelClippedRacingStripes(
        canvas: Canvas,
        bodyPath: Path,
        w: Float,
        h: Float,
        size: Int,
        model: VehicleAvatarModel,
        mustangBodyStyle: MustangBodyStyle,
        stripeStyle: VehicleStripeStyle,
        stripeArgb: Int
    ) {
        canvas.save()
        canvas.clipPath(bodyPath)
        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stripeArgb
            style = Paint.Style.FILL
        }
        val isLightStripe = stripeStyle == VehicleStripeStyle.WHITE ||
            stripeStyle == VehicleStripeStyle.GOLD ||
            stripeStyle == VehicleStripeStyle.SILVER
        val stripeEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isLightStripe) Color.argb(95, 15, 23, 42) else Color.argb(95, 241, 245, 249)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
        }

        val ySegments: List<Pair<Float, Float>> = when {
            model == VehicleAvatarModel.MACH_E -> listOf(
                0.155f to 0.362f, // Front hood/fascia (stops cleanly before windshield cowl)
                0.818f to 0.922f  // Rear liftgate/decklid (starts cleanly behind rear glass)
            )
            model == VehicleAvatarModel.MUSTANG && mustangBodyStyle == MustangBodyStyle.CONVERTIBLE -> listOf(
                0.145f to 0.388f, // Front hood (stops cleanly before windshield cowl)
                0.798f to 0.928f  // Rear trunk decklid (never across soft top or open cabin)
            )
            else -> listOf(
                0.145f to 0.388f, // Mustang Fastback front hood
                0.518f to 0.672f, // Mustang Fastback painted hard roof (strictly between front & rear glass)
                0.822f to 0.928f  // Mustang Fastback rear decklid
            )
        }

        ySegments.forEach { (startY, endY) ->
            val leftSeg = RectF(w * 0.425f, h * startY, w * 0.482f, h * endY)
            val rightSeg = RectF(w * 0.518f, h * startY, w * 0.575f, h * endY)
            canvas.drawRect(leftSeg, stripePaint)
            canvas.drawRect(rightSeg, stripePaint)
            canvas.drawRect(leftSeg, stripeEdgePaint)
            canvas.drawRect(rightSeg, stripeEdgePaint)
        }
        canvas.restore()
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
            VehicleAvatarModel.LUCID_AIR -> h * 0.185f
            VehicleAvatarModel.BMW_E93 -> h * 0.19f
            VehicleAvatarModel.GENERIC_SEDAN -> h * 0.192f
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.EXPLORER -> h * 0.185f
            VehicleAvatarModel.GENERIC_PICKUP,
            VehicleAvatarModel.FLEX -> h * 0.172f
            VehicleAvatarModel.BRONCO,
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY -> h * 0.21f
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
        swatch: ModelPaintSwatch,
        isDeadReckoning: Boolean
    ) {
        val mirrorY = when (model) {
            VehicleAvatarModel.MUSTANG -> h * 0.41f
            VehicleAvatarModel.BMW_E93 -> h * 0.405f
            VehicleAvatarModel.LUCID_AIR -> h * 0.37f
            VehicleAvatarModel.GENERIC_SEDAN -> h * 0.375f
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.EXPLORER -> h * 0.35f
            VehicleAvatarModel.GENERIC_PICKUP,
            VehicleAvatarModel.FLEX -> h * 0.34f
            VehicleAvatarModel.BRONCO -> h * 0.38f
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY -> h * 0.39f
        }
        val innerX = when (model) {
            VehicleAvatarModel.EXPLORER,
            VehicleAvatarModel.BRONCO,
            VehicleAvatarModel.FLEX,
            VehicleAvatarModel.GENERIC_SUV,
            VehicleAvatarModel.GENERIC_PICKUP -> 0.245f
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.BMW_E93 -> 0.282f
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.GENERIC_SEDAN -> 0.275f
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY -> 0.275f
        }
        val outerX = innerX - 0.075f
        val mirrorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (model == VehicleAvatarModel.BRONCO) Color.rgb(30, 36, 46) else swatch.shadowArgb
            style = Paint.Style.FILL
        }
        val mirrorStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isDeadReckoning -> Color.argb(150, 203, 213, 225)
                swatch.isLightPaint -> Color.rgb(51, 65, 85)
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
        swatch: ModelPaintSwatch,
        headlightsOn: Boolean
    ) {
        val accentAlpha = if (swatch.isLightPaint) 95 else 120
        val accentColor = if (swatch.isLightPaint) Color.argb(accentAlpha, 51, 65, 85) else Color.argb(accentAlpha, 147, 197, 253)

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

        // Panoramic Glass Canopy (completely clear of racing stripes on Mach-E)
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

    private fun drawMustangFastbackDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        headlightsOn: Boolean
    ) {
        val ventPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(135, 30, 41, 59) else Color.argb(165, 8, 13, 24)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(w * 0.355f, h * 0.265f, w * 0.405f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
        canvas.drawRoundRect(RectF(w * 0.595f, h * 0.265f, w * 0.645f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)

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

        val spoilerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.02f).coerceAtLeast(1.4f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.31f, h * 0.865f, w * 0.69f, h * 0.865f, spoilerPaint)

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.315f, leftX2 = 0.405f, y1 = 0.195f, y2 = 0.18f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.32f, leftX2 = 0.43f, y1 = 0.902f, y2 = 0.905f)
    }

    private fun drawExplorerDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        headlightsOn: Boolean
    ) {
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

        val sunroofPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 16, 26, 44)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(w * 0.365f, h * 0.475f, w * 0.635f, h * 0.745f), size * 0.025f, size * 0.025f, sunroofPaint)

        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.rgb(71, 85, 105) else Color.rgb(203, 213, 225)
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
        headlightsOn: Boolean
    ) {
        val trailSightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 36, 46)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.024f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.29f, h * 0.235f, w * 0.29f, h * 0.295f, trailSightPaint)
        canvas.drawLine(w * 0.71f, h * 0.235f, w * 0.71f, h * 0.295f, trailSightPaint)

        val windshield = Path().apply {
            moveTo(w * 0.30f, h * 0.37f)
            lineTo(w * 0.70f, h * 0.37f)
            lineTo(w * 0.69f, h * 0.46f)
            lineTo(w * 0.31f, h * 0.46f)
            close()
        }
        drawTintedGlassCanopy(canvas, windshield, w, h, cx, size, h * 0.37f, h * 0.46f, drawGlare = true)

        val hardtopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 41, 52)
            style = Paint.Style.FILL
        }
        val hardtopRect = RectF(w * 0.305f, h * 0.47f, w * 0.695f, h * 0.855f)
        canvas.drawRoundRect(hardtopRect, size * 0.025f, size * 0.025f, hardtopPaint)

        val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(145, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.013f).coerceAtLeast(1f)
        }
        canvas.drawLine(w * 0.31f, h * 0.61f, w * 0.69f, h * 0.61f, seamPaint)
        canvas.drawLine(cx, h * 0.475f, cx, h * 0.61f, seamPaint)
        canvas.drawRoundRect(hardtopRect, size * 0.025f, size * 0.025f, seamPaint)

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, leftX1 = 0.295f, leftX2 = 0.39f, y1 = 0.21f, y2 = 0.21f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.275f, leftX2 = 0.34f, y1 = 0.875f, y2 = 0.875f)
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
                RectF(
                    w * 0.30f,
                    gradStartY + (gradEndY - gradStartY) * 0.08f,
                    w * 0.70f,
                    gradStartY + (gradEndY - gradStartY) * 0.24f
                ),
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
            color = Color.rgb(245, 158, 11)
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
        val rect = RectF(w * 0.245f, h * 0.185f, w * 0.755f, h * 0.895f)
        return Path().apply {
            addRoundRect(rect, w * 0.085f, h * 0.055f, Path.Direction.CW)
        }
    }

    private fun buildFlexBodyPath(w: Float, h: Float): Path {
        val rect = RectF(w * 0.238f, h * 0.145f, w * 0.762f, h * 0.932f)
        return Path().apply {
            addRoundRect(rect, w * 0.068f, h * 0.042f, Path.Direction.CW)
        }
    }
}
