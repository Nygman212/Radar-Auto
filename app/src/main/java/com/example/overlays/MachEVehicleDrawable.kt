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
import com.example.state.GenericRoofStyle
import com.example.state.HeadlightTemp
import com.example.state.ModelPaintCatalog
import com.example.state.ModelPaintSwatch
import com.example.state.MustangBodyStyle
import com.example.state.MysteryAnimationFrame
import com.example.state.ReactiveAlertHaloStage
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.RoofCargoBoxStyle
import com.example.state.SunroofPanelType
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
 * - 5 Featured Models (Mach-E, Mustang Fastback/Convertible, Ford Flex, BMW E93, Lucid Air),
 *   10 Modular Generic Archetypes (Station Wagon, Sedan, Hot Hatch, Sports Coupe / Supercar,
 *   Muscle Car, Convertible / Roadster, Crossover / EV Fastback, SUV / 4x4, Pickup Truck,
 *   Motorcycle), plus the Mystery (`?`) 5-pack slot
 * - Model-aware paint palettes (Lucid Air 8 colors, BMW E93 10 labels, Standard 10 colors)
 * - Strictly panel-clipped racing stripes (never on glass, open sunroofs, cargo boxes, or soft tops)
 * - Day/Night headlight rules & 3-way Headlight Beam Temperature (`Cool LED`, `Warm Halogen`,
 *   `French Yellow`): Daytime DRL turns OFF front headlight beams while keeping rear crimson
 *   taillights illuminated; Night mode turns ON front headlight cones + taillights (single
 *   centered headlamp cone & single rear taillight on Motorcycle)
 * - Compact-Mode guardrail (`compactMode: Boolean`, auto-enabled at `<= 32dp` / `<= 64px`)
 *   that strips headlight cones and fine hairline details so small icons stay crisp and legible
 * - Bounded LRU bitmap cache keyed by full [VehicleAvatarAppearance] + lighting + convertible
 *   + compactMode state
 */
object MachEVehicleDrawable {

    private data class CacheKey(
        val sizePx: Int,
        val headlightsOn: Boolean,
        val appearance: VehicleAvatarAppearance,
        val convertibleTopDown: Boolean,
        val isDeadReckoning: Boolean,
        val mysteryAnimationFrame: MysteryAnimationFrame,
        val normalizePadding: Boolean,
        val banditRenderState: BanditAvatarRenderState = BanditAvatarRenderState.INACTIVE,
        val compactMode: Boolean = false,
        val reactiveEffects: ReactiveAvatarEffectsState = ReactiveAvatarEffectsState.INACTIVE
    )

    private const val MAX_CACHE_ENTRIES = 64
    private const val NORMALIZED_CONTENT_FILL_FRACTION = 0.90f
    private const val NORMALIZED_ALPHA_THRESHOLD = 12
    private const val NORMALIZED_BODY_ALPHA_THRESHOLD = 245
    private val bitmapCache = LinkedHashMap<CacheKey, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true)

    const val DEFAULT_SIZE_DP: Float = 156f // 150% of original 104dp Android Auto scale
    const val PHONE_MAP_SIZE_DP: Float = 76f
    const val COMPACT_MODE_MAX_SIZE_DP: Float = 32f
    const val COMPACT_MODE_AUTO_MAX_PX: Int = 64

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
        normalizePadding: Boolean = false,
        banditRenderState: BanditAvatarRenderState = BanditAvatarRenderState.INACTIVE,
        compactMode: Boolean = sizePx <= COMPACT_MODE_AUTO_MAX_PX,
        reactiveEffects: ReactiveAvatarEffectsState = ReactiveAvatarEffectsState.INACTIVE
    ): Bitmap {
        val safeSize = sizePx.coerceIn(48, 720)
        val resolvedAppearance = (appearance ?: VehicleAvatarAppearance(
            model = model,
            paintColor = paintColor,
            stripeStyle = stripeStyle
        )).normalized()
        val alertFlashesAllowed = resolvedAppearance.isAlertFlashesAllowed
        val effectiveBanditState = if (banditRenderState.isOverrideActive) {
            if (alertFlashesAllowed) {
                banditRenderState
            } else {
                banditRenderState.copy(alertFlashPhase = BanditAvatarRenderState.FLASH_PHASE_OFF)
            }
        } else {
            BanditAvatarRenderState.INACTIVE
        }
        val effectiveTopDown = resolvedAppearance.isRoofEffectivelyOpen(convertibleTopDown)
        val effectiveMysteryFrame = if (
            !effectiveBanditState.isOverrideActive &&
            resolvedAppearance.model == VehicleAvatarModel.MYSTERY
        ) {
            if (alertFlashesAllowed) {
                mysteryAnimationFrame
            } else {
                mysteryAnimationFrame.copy(alertActive = false)
            }
        } else {
            MysteryAnimationFrame.STATIC
        }
        val effectiveCompactMode = compactMode || sizePx <= COMPACT_MODE_AUTO_MAX_PX
        val effectiveReactiveEffects = if (
            effectiveBanditState.isOverrideActive ||
            resolvedAppearance.model == VehicleAvatarModel.MYSTERY ||
            effectiveCompactMode
        ) {
            ReactiveAvatarEffectsState.INACTIVE
        } else if (!alertFlashesAllowed &&
            (reactiveEffects.alertHaloStage == com.example.state.ReactiveAlertHaloStage.ALERT_PULSE_A ||
                reactiveEffects.alertHaloStage == com.example.state.ReactiveAlertHaloStage.ALERT_PULSE_B)
        ) {
            reactiveEffects.copy(alertHaloStage = com.example.state.ReactiveAlertHaloStage.NONE)
        } else {
            reactiveEffects
        }
        val key = CacheKey(
            sizePx = safeSize,
            headlightsOn = headlightsOn,
            appearance = resolvedAppearance,
            convertibleTopDown = effectiveTopDown,
            isDeadReckoning = isDeadReckoning,
            mysteryAnimationFrame = effectiveMysteryFrame,
            normalizePadding = normalizePadding,
            banditRenderState = effectiveBanditState,
            compactMode = effectiveCompactMode,
            reactiveEffects = effectiveReactiveEffects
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
            mysteryAnimationFrame = effectiveMysteryFrame,
            banditRenderState = effectiveBanditState,
            compactMode = effectiveCompactMode,
            reactiveEffects = effectiveReactiveEffects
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
        val dstSize = targetSizePx.coerceIn(48, 720)
        if (source.isRecycled) {
            return Bitmap.createBitmap(dstSize, dstSize, Bitmap.Config.ARGB_8888)
        }
        val srcW = source.width
        val srcH = source.height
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
        normalizePadding: Boolean = true,
        banditRenderState: BanditAvatarRenderState = BanditAvatarRenderState.INACTIVE,
        compactMode: Boolean = sizePx <= COMPACT_MODE_AUTO_MAX_PX,
        reactiveEffects: ReactiveAvatarEffectsState = ReactiveAvatarEffectsState.INACTIVE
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
                normalizePadding = normalizePadding,
                banditRenderState = banditRenderState,
                compactMode = compactMode,
                reactiveEffects = reactiveEffects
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
        normalizePadding: Boolean = false,
        banditRenderState: BanditAvatarRenderState = BanditAvatarRenderState.INACTIVE,
        compactMode: Boolean = sizeDp <= COMPACT_MODE_MAX_SIZE_DP,
        reactiveEffects: ReactiveAvatarEffectsState = ReactiveAvatarEffectsState.INACTIVE
    ): Drawable {
        val density = (densityOverride ?: context.resources.displayMetrics.density).coerceAtLeast(0.75f)
        val px = (sizeDp * density).roundToInt().coerceAtLeast(48)
        val effectiveCompact = compactMode || sizeDp <= COMPACT_MODE_MAX_SIZE_DP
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
            normalizePadding = normalizePadding,
            banditRenderState = banditRenderState,
            compactMode = effectiveCompact,
            reactiveEffects = reactiveEffects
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
        mysteryAnimationFrame: MysteryAnimationFrame,
        banditRenderState: BanditAvatarRenderState = BanditAvatarRenderState.INACTIVE,
        compactMode: Boolean = false,
        reactiveEffects: ReactiveAvatarEffectsState = ReactiveAvatarEffectsState.INACTIVE
    ): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val w = size.toFloat()
        val h = size.toFloat()
        val cx = w * 0.5f
        val model = appearance.model
        val headlightTemp = appearance.headlightTemp

        // Phase 9.5 Step 3: Ephemeral 1977 "Bandit" T-top coupe map-render override
        if (banditRenderState.isOverrideActive) {
            BanditVehicleAvatarRenderer.drawBanditTTopCoupe(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                headlightsOn = headlightsOn && !compactMode,
                banditState = banditRenderState,
                isDeadReckoning = isDeadReckoning
            )
            if (isDeadReckoning && !compactMode) {
                drawDeadReckoningBadge(canvas, w, h, cx, size)
            }
            return bmp
        }

        // Phase 3B2 Mystery (?) novelty avatars have fully bespoke silhouettes, lighting & FX
        if (model == VehicleAvatarModel.MYSTERY) {
            MysteryVehicleAvatarRenderer.drawMysteryVehicle(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                variant = appearance.mysteryVehicleVariant,
                headlightsOn = headlightsOn && !compactMode,
                animationFrame = mysteryAnimationFrame,
                isDeadReckoning = isDeadReckoning,
                drawGlass = { path, startY, endY, glare ->
                    drawTintedGlassCanopy(canvas, path, w, h, cx, size, startY, endY, glare && !compactMode)
                },
                drawHeadlights = { x1, x2, y1, y2 ->
                    drawNoseHeadlights(canvas, w, h, size, headlightsOn, headlightTemp, x1, x2, y1, y2)
                },
                drawTaillights = { x1, x2, y1, y2 ->
                    drawCrimsonTaillights(canvas, w, h, size, x1, x2, y1, y2)
                }
            )
            if (isDeadReckoning && !compactMode) {
                drawDeadReckoningBadge(canvas, w, h, cx, size)
            }
            return bmp
        }

        val swatch: ModelPaintSwatch = ModelPaintCatalog.resolveSwatch(
            model = model,
            paintColor = appearance.effectivePaintColor,
            customBodyColorHex = appearance.normalizedCustomBodyColorHex
        )

        // 1. Bright forward headlight projection cones (Night mode ONLY; OFF in Daytime DRL & stripped in compactMode)
        if (headlightsOn && !compactMode) {
            drawHeadlightBeams(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                model = model,
                appearance = appearance,
                headlightTemp = headlightTemp,
                isDeadReckoning = isDeadReckoning
            )
        }

        // 2. Model-specific top-down silhouette (5 Featured + 10 Generic Archetypes)
        val bodyPath = when (model) {
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY -> buildMachEBodyPath(w, h)
            VehicleAvatarModel.MUSTANG -> buildMustangCoupeBodyPath(w, h)
            VehicleAvatarModel.FLEX -> buildFlexBodyPath(w, h)
            VehicleAvatarModel.BMW_E93 -> VehicleAvatarSilhouetteRenderer.buildBmwE93BodyPath(w, h)
            VehicleAvatarModel.LUCID_AIR -> VehicleAvatarSilhouetteRenderer.buildLucidAirBodyPath(w, h)
            VehicleAvatarModel.STATION_WAGON -> VehicleAvatarSilhouetteRenderer.buildStationWagonBodyPath(w, h)
            VehicleAvatarModel.SEDAN -> VehicleAvatarSilhouetteRenderer.buildGenericSedanBodyPath(w, h)
            VehicleAvatarModel.HOT_HATCH -> VehicleAvatarSilhouetteRenderer.buildHotHatchBodyPath(w, h)
            VehicleAvatarModel.SPORTS_COUPE -> VehicleAvatarSilhouetteRenderer.buildSportsCoupeBodyPath(w, h)
            VehicleAvatarModel.MUSCLE_CAR -> VehicleAvatarSilhouetteRenderer.buildMuscleCarBodyPath(w, h)
            VehicleAvatarModel.CONVERTIBLE -> VehicleAvatarSilhouetteRenderer.buildConvertibleRoadsterBodyPath(w, h)
            VehicleAvatarModel.CROSSOVER_CUV -> VehicleAvatarSilhouetteRenderer.buildCrossoverFastbackBodyPath(w, h)
            VehicleAvatarModel.SUV_4X4 -> VehicleAvatarSilhouetteRenderer.buildGenericSuvBodyPath(w, h)
            VehicleAvatarModel.PICKUP_TRUCK -> VehicleAvatarSilhouetteRenderer.buildGenericPickupBodyPath(w, h, appearance)
            VehicleAvatarModel.MOTORCYCLE -> VehicleAvatarSilhouetteRenderer.buildMotorcycleBodyPath(w, h)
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

        // Step 9.6.5: Reactive Alert Perimeter Halo (contoured around bodyPath before dark shadow & rim halo)
        if (!compactMode && reactiveEffects.alertHaloStage != ReactiveAlertHaloStage.NONE) {
            VehicleAvatarSilhouetteRenderer.drawReactiveAlertPerimeterHalo(
                canvas = canvas,
                bodyPath = bodyPath,
                size = size,
                stage = reactiveEffects.alertHaloStage
            )
        }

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

        // Side mirrors (automotive models only; Motorcycle renders handlebars in drawMotorcycleDetails)
        if (model != VehicleAvatarModel.MOTORCYCLE) {
            drawSideMirrors(canvas, w, h, size, model, appearance, swatch, isDeadReckoning)
        }

        // Tailgate spare tire: Legacy Bronco OR SUV / 4x4 with "Roof Rack & Rear Spare" Special Mod enabled
        if (model == VehicleAvatarModel.BRONCO ||
            (model == VehicleAvatarModel.SUV_4X4 && appearance.specialModEnabled)
        ) {
            val spareTop = if (model == VehicleAvatarModel.SUV_4X4) h * 0.888f else h * 0.865f
            val spareBottom = if (model == VehicleAvatarModel.SUV_4X4) h * 0.958f else h * 0.945f
            val spareRect = RectF(w * 0.37f, spareTop, w * 0.63f, spareBottom)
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

        // 4. Finish-Aware Body Paint Fill (Gloss | Matte | Metallic)
        val bodyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = swatch.baseArgb
            style = Paint.Style.FILL
            shader = VehicleAvatarSilhouetteRenderer.buildBodyPaintShader(
                leftX = w * 0.22f,
                rightX = w * 0.78f,
                centerY = h * 0.50f,
                swatch = swatch,
                paintFinish = appearance.paintFinish
            )
        }
        canvas.drawPath(bodyPath, bodyFillPaint)
        VehicleAvatarSilhouetteRenderer.drawBodyPaintFinishOverlay(
            canvas = canvas,
            bodyPath = bodyPath,
            w = w,
            h = h,
            cx = cx,
            size = size,
            swatch = swatch,
            paintFinish = appearance.paintFinish,
            compactMode = compactMode
        )

        // 5. Panel-Clipped Racing Stripes / Motorcycle Accent Spine Stripe
        val stripeStyle = appearance.effectiveStripeStyle
        val stripeArgb = appearance.resolvedStripeArgb
        if (model.supportsStripes && stripeArgb != null) {
            drawPanelClippedRacingStripes(
                canvas = canvas,
                bodyPath = bodyPath,
                w = w,
                h = h,
                size = size,
                appearance = appearance,
                stripeStyle = stripeStyle,
                stripeArgb = stripeArgb,
                roofOpen = convertibleTopDown,
                compactMode = compactMode
            )
        }

        val drawGlassHelper: (Path, Float, Float, Boolean) -> Unit = { path, startY, endY, glare ->
            drawTintedGlassCanopy(canvas, path, w, h, cx, size, startY, endY, glare && !compactMode)
        }
        val drawHeadlightsHelper: (Float, Float, Float, Float) -> Unit = { x1, x2, y1, y2 ->
            drawNoseHeadlights(canvas, w, h, size, headlightsOn, headlightTemp, x1, x2, y1, y2)
        }
        val drawTaillightsHelper: (Float, Float, Float, Float) -> Unit = { x1, x2, y1, y2 ->
            drawCrimsonTaillights(canvas, w, h, size, x1, x2, y1, y2)
        }

        // 6. Model-specific body creases, glass canopy, roof/trim/convertible/special mod, headlights & taillights
        when (model) {
            VehicleAvatarModel.MACH_E -> drawMachEDetails(
                canvas, w, h, cx, size, swatch, headlightsOn, headlightTemp, compactMode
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
                    drawTaillights = drawTaillightsHelper,
                    compactMode = compactMode
                )
            } else {
                drawMustangFastbackDetails(canvas, w, h, cx, size, swatch, headlightsOn, headlightTemp, compactMode)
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
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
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
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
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
                drawGlass = drawGlassHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.STATION_WAGON -> VehicleAvatarSilhouetteRenderer.drawStationWagonDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.SEDAN -> VehicleAvatarSilhouetteRenderer.drawGenericSedanDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                compactMode = compactMode
            )
            VehicleAvatarModel.HOT_HATCH -> VehicleAvatarSilhouetteRenderer.drawHotHatchDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.SPORTS_COUPE -> VehicleAvatarSilhouetteRenderer.drawSportsCoupeDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.MUSCLE_CAR -> VehicleAvatarSilhouetteRenderer.drawMuscleCarDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.CONVERTIBLE -> VehicleAvatarSilhouetteRenderer.drawGenericConvertibleDetails(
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
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.CROSSOVER_CUV -> VehicleAvatarSilhouetteRenderer.drawCrossoverFastbackDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.SUV_4X4 -> VehicleAvatarSilhouetteRenderer.drawGenericSuvDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                compactMode = compactMode
            )
            VehicleAvatarModel.PICKUP_TRUCK -> VehicleAvatarSilhouetteRenderer.drawGenericPickupDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                drawGlass = drawGlassHelper,
                drawHeadlights = drawHeadlightsHelper,
                drawTaillights = drawTaillightsHelper,
                appearance = appearance,
                sunroofOpen = convertibleTopDown,
                compactMode = compactMode
            )
            VehicleAvatarModel.MOTORCYCLE -> VehicleAvatarSilhouetteRenderer.drawMotorcycleDetails(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                appearance = appearance,
                headlightsOn = headlightsOn,
                drawGlass = drawGlassHelper,
                compactMode = compactMode
            )
            VehicleAvatarModel.MYSTERY -> VehicleAvatarSilhouetteRenderer.drawMysteryStaticOverlay(
                canvas, w, h, cx, size, drawHeadlightsHelper, drawTaillightsHelper
            )
            VehicleAvatarModel.EXPLORER -> drawExplorerDetails(canvas, w, h, cx, size, swatch, headlightsOn, headlightTemp)
            VehicleAvatarModel.BRONCO -> drawBroncoDetails(canvas, w, h, cx, size, headlightsOn, headlightTemp)
        }

        // 6b. Step 9.6.5: Reactive Telemetry Effects (Brake Lights + CHMSL & Aero Slipstream Streaks)
        if (!compactMode) {
            if (reactiveEffects.slipstreamPhase in 1..3) {
                VehicleAvatarSilhouetteRenderer.drawReactiveSlipstreamStreaks(
                    canvas = canvas,
                    w = w,
                    h = h,
                    size = size,
                    model = model,
                    appearance = appearance,
                    phase = reactiveEffects.slipstreamPhase
                )
            }
            if (reactiveEffects.brakeLightsActive) {
                VehicleAvatarSilhouetteRenderer.drawReactiveBrakeLightsAndChmsl(
                    canvas = canvas,
                    w = w,
                    h = h,
                    cx = cx,
                    size = size,
                    model = model,
                    appearance = appearance
                )
            }
        }

        // 7. Subtle Dead-Reckoning ("DR") badge anchored neatly at bottom center when DR is active
        if (isDeadReckoning && !compactMode) {
            drawDeadReckoningBadge(canvas, w, h, cx, size)
        }

        return bmp
    }

    /**
     * Clips dual racing stripes (or single center accent spine stripe on Motorcycle) strictly to
     * painted bodywork panels via [VehicleAvatarSilhouetteRenderer.drawPanelClippedRacingStripes].
     */
    private fun drawPanelClippedRacingStripes(
        canvas: Canvas,
        bodyPath: Path,
        w: Float,
        h: Float,
        size: Int,
        appearance: VehicleAvatarAppearance,
        stripeStyle: VehicleStripeStyle,
        stripeArgb: Int,
        roofOpen: Boolean,
        compactMode: Boolean
    ) {
        VehicleAvatarSilhouetteRenderer.drawPanelClippedRacingStripes(
            canvas = canvas,
            bodyPath = bodyPath,
            w = w,
            h = h,
            size = size,
            appearance = appearance,
            stripeStyle = stripeStyle,
            stripeArgb = stripeArgb,
            roofOpen = roofOpen,
            compactMode = compactMode
        )
    }

    private fun drawHeadlightBeams(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        model: VehicleAvatarModel,
        appearance: VehicleAvatarAppearance,
        headlightTemp: HeadlightTemp,
        isDeadReckoning: Boolean
    ) {
        val beamTopY = h * 0.02f
        val beamOriginY = when (model) {
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.SPORTS_COUPE -> h * 0.19f
            VehicleAvatarModel.MUSCLE_CAR -> h * 0.172f
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.STATION_WAGON -> h * 0.185f
            VehicleAvatarModel.BMW_E93,
            VehicleAvatarModel.CONVERTIBLE -> h * 0.19f
            VehicleAvatarModel.SEDAN -> h * 0.192f
            VehicleAvatarModel.HOT_HATCH -> h * 0.212f
            VehicleAvatarModel.MOTORCYCLE -> h * 0.205f
            VehicleAvatarModel.CROSSOVER_CUV,
            VehicleAvatarModel.SUV_4X4,
            VehicleAvatarModel.EXPLORER -> h * 0.185f
            VehicleAvatarModel.PICKUP_TRUCK -> {
                val dims = VehicleAvatarSilhouetteRenderer.resolvePickupDimensions(
                    appearance.pickupCabStyle,
                    appearance.pickupBedLength
                )
                h * (dims.topY + 0.025f)
            }
            VehicleAvatarModel.FLEX -> h * 0.172f
            VehicleAvatarModel.BRONCO,
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY -> h * 0.21f
        }

        val alphaScale = if (isDeadReckoning) 0.72f else 1.0f
        val coreRgb = headlightTemp.beamCoreArgb
        val midRgb = headlightTemp.beamMidArgb
        val coreColor = Color.argb(
            (235 * alphaScale).roundToInt(),
            Color.red(coreRgb),
            Color.green(coreRgb),
            Color.blue(coreRgb)
        )
        val midColor = Color.argb(
            (140 * alphaScale).roundToInt(),
            Color.red(midRgb),
            Color.green(midRgb),
            Color.blue(midRgb)
        )
        val fadeColor = Color.argb(
            0,
            Color.red(midRgb),
            Color.green(midRgb),
            Color.blue(midRgb)
        )

        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, beamOriginY + h * 0.01f,
                cx, beamTopY,
                intArrayOf(coreColor, midColor, fadeColor),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }

        if (model == VehicleAvatarModel.MOTORCYCLE) {
            // SINGLE centered front headlight beam cone for Motorcycle (never dual automotive beams)
            val singleCenterBeam = Path().apply {
                moveTo(w * 0.44f, beamOriginY)
                lineTo(w * 0.30f, beamTopY)
                lineTo(w * 0.70f, beamTopY)
                lineTo(w * 0.56f, beamOriginY)
                close()
            }
            canvas.drawPath(singleCenterBeam, beamPaint)
            return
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
        canvas.drawPath(leftBeam, beamPaint)
        canvas.drawPath(rightBeam, beamPaint)
    }

    private fun drawSideMirrors(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        model: VehicleAvatarModel,
        appearance: VehicleAvatarAppearance,
        swatch: ModelPaintSwatch,
        isDeadReckoning: Boolean
    ) {
        val mirrorY = when (model) {
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.SPORTS_COUPE -> h * 0.41f
            VehicleAvatarModel.MUSCLE_CAR -> h * 0.43f
            VehicleAvatarModel.BMW_E93,
            VehicleAvatarModel.CONVERTIBLE -> h * 0.405f
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.STATION_WAGON -> h * 0.37f
            VehicleAvatarModel.SEDAN -> h * 0.375f
            VehicleAvatarModel.HOT_HATCH -> h * 0.385f
            VehicleAvatarModel.CROSSOVER_CUV -> h * 0.375f
            VehicleAvatarModel.SUV_4X4,
            VehicleAvatarModel.EXPLORER -> h * 0.35f
            VehicleAvatarModel.PICKUP_TRUCK -> {
                val dims = VehicleAvatarSilhouetteRenderer.resolvePickupDimensions(
                    appearance.pickupCabStyle,
                    appearance.pickupBedLength
                )
                h * (dims.windshieldTopY + 0.015f)
            }
            VehicleAvatarModel.FLEX -> h * 0.34f
            VehicleAvatarModel.BRONCO -> h * 0.38f
            VehicleAvatarModel.MACH_E,
            VehicleAvatarModel.MYSTERY,
            VehicleAvatarModel.MOTORCYCLE -> h * 0.39f
        }
        val innerX = when (model) {
            VehicleAvatarModel.EXPLORER,
            VehicleAvatarModel.BRONCO,
            VehicleAvatarModel.FLEX,
            VehicleAvatarModel.SUV_4X4,
            VehicleAvatarModel.PICKUP_TRUCK -> 0.245f
            VehicleAvatarModel.CROSSOVER_CUV,
            VehicleAvatarModel.HOT_HATCH -> 0.258f
            VehicleAvatarModel.MUSCLE_CAR -> 0.268f
            VehicleAvatarModel.MUSTANG,
            VehicleAvatarModel.SPORTS_COUPE,
            VehicleAvatarModel.BMW_E93,
            VehicleAvatarModel.CONVERTIBLE -> 0.282f
            VehicleAvatarModel.LUCID_AIR,
            VehicleAvatarModel.SEDAN,
            VehicleAvatarModel.STATION_WAGON,
            VehicleAvatarModel.MOTORCYCLE,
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
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        compactMode: Boolean = false
    ) {
        if (!compactMode) {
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
        }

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
        drawTintedGlassCanopy(canvas, glassCanopy, w, h, cx, size, h * 0.35f, h * 0.82f, drawGlare = !compactMode)

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, headlightTemp, leftX1 = 0.32f, leftX2 = 0.405f, y1 = 0.215f, y2 = 0.195f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.325f, leftX2 = 0.425f, y1 = 0.885f, y2 = 0.892f)
    }

    private fun drawMustangFastbackDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        compactMode: Boolean = false
    ) {
        if (!compactMode) {
            val ventPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(135, 30, 41, 59) else Color.argb(165, 8, 13, 24)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(RectF(w * 0.355f, h * 0.265f, w * 0.405f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
            canvas.drawRoundRect(RectF(w * 0.595f, h * 0.265f, w * 0.645f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
        }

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
        drawTintedGlassCanopy(canvas, windshield, w, h, cx, size, h * 0.38f, h * 0.53f, drawGlare = !compactMode)
        drawTintedGlassCanopy(canvas, rearGlass, w, h, cx, size, h * 0.66f, h * 0.83f, drawGlare = false)

        if (!compactMode) {
            val spoilerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 15, 23, 42)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.02f).coerceAtLeast(1.4f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.31f, h * 0.865f, w * 0.69f, h * 0.865f, spoilerPaint)
        }

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, headlightTemp, leftX1 = 0.315f, leftX2 = 0.405f, y1 = 0.195f, y2 = 0.18f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.32f, leftX2 = 0.43f, y1 = 0.902f, y2 = 0.905f)
    }

    private fun drawExplorerDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp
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

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, headlightTemp, leftX1 = 0.285f, leftX2 = 0.395f, y1 = 0.19f, y2 = 0.185f)
        drawCrimsonTaillights(canvas, w, h, size, leftX1 = 0.295f, leftX2 = 0.415f, y1 = 0.905f, y2 = 0.908f)
    }

    private fun drawBroncoDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp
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

        drawNoseHeadlights(canvas, w, h, size, headlightsOn, headlightTemp, leftX1 = 0.295f, leftX2 = 0.39f, y1 = 0.21f, y2 = 0.21f)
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
        headlightTemp: HeadlightTemp,
        leftX1: Float,
        leftX2: Float,
        y1: Float,
        y2: Float
    ) {
        if (headlightsOn) {
            val ledGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = headlightTemp.noseGlowArgb
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.044f).coerceAtLeast(2.6f)
                strokeCap = Paint.Cap.ROUND
            }
            val ledCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = headlightTemp.noseCoreArgb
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
                color = headlightTemp.drlArgb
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
