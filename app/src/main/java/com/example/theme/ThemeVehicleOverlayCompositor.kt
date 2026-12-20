package com.example.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import com.example.state.AmbientWeatherSnapshot
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Ephemeral layered 256×256 PNG compositor for custom Universal Theme Engine vehicle packs.
 *
 * Composites:
 * 1. Optional headlight beam glow matching `vehicle.headlightTemp` (`cool_led`, `warm_halogen`, `french_yellow`).
 * 2. Active swatch PNG (`colorSwatches[i].asset`) or `layers.base` (respecting Locked Artwork when
 *    `colorSwatches` is empty; tinting `layers.base` only when a swatch omits its own `asset`).
 * 3. Weather-gated `layers.roofDown` or `layers.sunroofOpen` when dry & warm.
 * 4. Optional `layers.stripes`.
 * 5. Bogey-reactive `layers.alertFlash` (or subtle colored alert halo when `alertFlash` PNG is omitted),
 *    pulsed at `vehicle.alertFlashHz` (1.5–3.5 Hz).
 *
 * Scales identically to built-in silhouettes via the caller's Garage `Map Icon Scale` (1.0x–2.5x)
 * and viewport-proportional pixel size without ever mutating saved `VehicleProfile` records.
 */
object ThemeVehicleOverlayCompositor {

    private const val OPEN_ROOF_MIN_TEMP_F = 62.0
    private const val RAW_CACHE_MAX_ENTRIES = 24
    private const val COMPOSITE_CACHE_MAX_ENTRIES = 32

    /**
     * Normalized `.zip` theme sprites from [ThemeAssetNormalizer] occupy `236 / 256 = 92.1875%`
     * of the 256×256 canvas, whereas standard Garage vehicle silhouettes
     * ([com.example.overlays.VehicleAvatarSilhouetteRenderer] / [com.example.overlays.MachEVehicleDrawable])
     * have a painted car-body footprint of ~65–68% (`~66.5%`) inner canvas height and ~46.5% canvas width.
     * Scaling the normalized sprite into a centered sub-rect matching those physical car-body
     * proportions brings custom `.zip` vehicle icons into exact 1:1 visual footprint parity with
     * standard Garage vehicle avatars before `Map Icon Scale` (`1.0x`–`2.5x`) is applied once.
     */
    const val NORMALIZED_THEME_SPRITE_FILL_FRACTION: Float = 236f / 256f // 0.921875f
    const val STANDARD_GARAGE_BODY_HEIGHT_FRACTION: Float = 0.665f
    const val STANDARD_GARAGE_BODY_WIDTH_FRACTION: Float = 0.465f
    const val CUSTOM_SPRITE_MAX_PARITY_SCALE: Float =
        STANDARD_GARAGE_BODY_HEIGHT_FRACTION / NORMALIZED_THEME_SPRITE_FILL_FRACTION // ~0.7214f
    const val VISIBLE_ALPHA_THRESHOLD: Int = 8
    private const val CUSTOM_SPRITE_MIN_PARITY_SCALE: Float = 0.48f

    /**
     * Pure-JVM half-open pixel bounding box `[left, right) x [top, bottom)` representing the
     * tight visible non-transparent region of a custom vehicle sprite.
     */
    data class VisiblePixelBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int
    ) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val isEmpty: Boolean get() = width <= 0 || height <= 0
    }

    /**
     * Pure-JVM placement mapping a trimmed visible sprite bounding box uniformly centered into
     * the target avatar canvas to match built-in Garage vehicle body proportions.
     */
    data class NormalizedSpritePlacement(
        val sourceBounds: VisiblePixelBounds,
        val destLeft: Float,
        val destTop: Float,
        val destRight: Float,
        val destBottom: Float,
        val uniformScale: Float
    ) {
        val destWidth: Float get() = (destRight - destLeft).coerceAtLeast(0f)
        val destHeight: Float get() = (destBottom - destTop).coerceAtLeast(0f)
    }

    private val cacheLock = Any()

    private val rawLayerCache = object : LruCache<String, Bitmap>(RAW_CACHE_MAX_ENTRIES) {}
    private val layerOpaqueBoundsCache = object : LruCache<String, Rect>(RAW_CACHE_MAX_ENTRIES) {}
    private val compositeCache = object : LruCache<String, Bitmap>(COMPOSITE_CACHE_MAX_ENTRIES) {}

    /**
     * Pure-JVM scanner computing the tight bounding box of pixels whose alpha strictly exceeds
     * [alphaThreshold] (default `8`), returning `null` when the sprite is empty or fully transparent.
     */
    fun computeVisibleAlphaBounds(
        width: Int,
        height: Int,
        alphaAt: (x: Int, y: Int) -> Int,
        alphaThreshold: Int = VISIBLE_ALPHA_THRESHOLD
    ): VisiblePixelBounds? {
        if (width <= 0 || height <= 0) return null
        val threshold = alphaThreshold.coerceIn(0, 254)
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                val alpha = alphaAt(x, y) and 0xFF
                if (alpha > threshold) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return null
        return VisiblePixelBounds(
            left = minX,
            top = minY,
            right = maxX + 1,
            bottom = maxY + 1
        )
    }

    /**
     * Pure-JVM helper computing the centered uniform destination rect for a trimmed visible
     * silhouette inside a [targetSizePx]×[targetSizePx] avatar box. Falls back safely to full
     * source bounds `(0, 0, sourceWidth, sourceHeight)` when [visibleBounds] is null or empty.
     */
    fun resolveNormalizedTrimmedPlacement(
        sourceWidth: Int,
        sourceHeight: Int,
        visibleBounds: VisiblePixelBounds?,
        targetSizePx: Int,
        targetWidthFraction: Float = STANDARD_GARAGE_BODY_WIDTH_FRACTION,
        targetHeightFraction: Float = STANDARD_GARAGE_BODY_HEIGHT_FRACTION
    ): NormalizedSpritePlacement {
        val safeSrcW = sourceWidth.coerceAtLeast(1)
        val safeSrcH = sourceHeight.coerceAtLeast(1)
        val safeTargetPx = targetSizePx.coerceAtLeast(1).toFloat()
        val safeWidthFrac = (if (targetWidthFraction.isFinite()) targetWidthFraction else STANDARD_GARAGE_BODY_WIDTH_FRACTION)
            .coerceIn(0.1f, 1.0f)
        val safeHeightFrac = (if (targetHeightFraction.isFinite()) targetHeightFraction else STANDARD_GARAGE_BODY_HEIGHT_FRACTION)
            .coerceIn(0.1f, 1.0f)

        val clampedBounds = visibleBounds
            ?.let { b ->
                val l = b.left.coerceIn(0, safeSrcW)
                val t = b.top.coerceIn(0, safeSrcH)
                val r = b.right.coerceIn(l, safeSrcW)
                val bt = b.bottom.coerceIn(t, safeSrcH)
                VisiblePixelBounds(l, t, r, bt).takeUnless { it.isEmpty }
            }
            ?: VisiblePixelBounds(0, 0, safeSrcW, safeSrcH)

        val maxBodyW = safeTargetPx * safeWidthFrac
        val maxBodyH = safeTargetPx * safeHeightFrac
        val scaleX = maxBodyW / clampedBounds.width.toFloat()
        val scaleY = maxBodyH / clampedBounds.height.toFloat()
        val uniformScale = minOf(scaleX, scaleY)
        val outW = clampedBounds.width.toFloat() * uniformScale
        val outH = clampedBounds.height.toFloat() * uniformScale
        val destLeft = (safeTargetPx - outW) * 0.5f
        val destTop = (safeTargetPx - outH) * 0.5f
        return NormalizedSpritePlacement(
            sourceBounds = clampedBounds,
            destLeft = destLeft,
            destTop = destTop,
            destRight = destLeft + outW,
            destBottom = destTop + outH,
            uniformScale = uniformScale
        )
    }

    /**
     * Computes the canonical target canvas pixel size for a map vehicle avatar so that
     * `Map Icon Scale` (`1.0x`–`2.5x`) is applied strictly once to the base physical pixel height.
     */
    fun resolveNormalizedAvatarTargetSizePx(
        baseSizeDp: Float,
        density: Float,
        mapIconScale: Float,
        minDp: Float = 28f,
        maxDp: Float = 180f
    ): Int {
        val safeDensity = density.coerceAtLeast(1f)
        val clampedScale = if (mapIconScale.isFinite()) {
            mapIconScale.coerceIn(1.0f, 2.5f)
        } else {
            1.0f
        }
        val basePx = baseSizeDp * safeDensity
        val minPx = (minDp * safeDensity).roundToInt().coerceAtLeast(28)
        val maxPx = (maxDp * safeDensity).roundToInt().coerceAtLeast(minPx)
        return (basePx * clampedScale).roundToInt().coerceIn(minPx, maxPx)
    }

    /**
     * Resolves the uniform body-footprint parity scale factor `[0.52..0.803]` for a normalized
     * `256×256` custom `.zip` theme vehicle sprite so its rendered car body height (`<= 0.74 * targetPx`)
     * and width (`<= 0.52 * targetPx`) match [com.example.overlays.VehicleAvatarSilhouetteRenderer].
     */
    internal fun computeCanonicalBodyParityScale(
        themeId: String,
        canonicalBaseAsset: String,
        canonicalBaseBitmap: Bitmap
    ): Float {
        val w = canonicalBaseBitmap.width.coerceAtLeast(1).toFloat()
        val h = canonicalBaseBitmap.height.coerceAtLeast(1).toFloat()
        val opaqueBounds = loadOpaqueBounds(themeId, canonicalBaseAsset, canonicalBaseBitmap)
            ?: return CUSTOM_SPRITE_MAX_PARITY_SCALE
        val bodyWFraction = (opaqueBounds.width().toFloat() / w).coerceIn(0.25f, 1.0f)
        val bodyHFraction = (opaqueBounds.height().toFloat() / h).coerceIn(0.25f, 1.0f)
        val heightParity = STANDARD_GARAGE_BODY_HEIGHT_FRACTION / bodyHFraction
        val widthParity = STANDARD_GARAGE_BODY_WIDTH_FRACTION / bodyWFraction
        return minOf(heightParity, widthParity, CUSTOM_SPRITE_MAX_PARITY_SCALE)
            .coerceIn(CUSTOM_SPRITE_MIN_PARITY_SCALE, CUSTOM_SPRITE_MAX_PARITY_SCALE)
    }

    fun evictTheme(themeId: String) {
        if (themeId.isBlank()) return
        val prefix = "$themeId|"
        synchronized(cacheLock) {
            rawLayerCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { rawLayerCache.remove(it) }
            layerOpaqueBoundsCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { layerOpaqueBoundsCache.remove(it) }
            compositeCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { compositeCache.remove(it) }
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            rawLayerCache.evictAll()
            layerOpaqueBoundsCache.evictAll()
            compositeCache.evictAll()
        }
    }

    fun isOpenRoofWeatherFavorable(weather: AmbientWeatherSnapshot?): Boolean {
        if (weather == null || weather.isPrecipitating) return false
        return weather.temperatureF.isFinite() && weather.temperatureF >= OPEN_ROOF_MIN_TEMP_F
    }

    fun needsAlertFlashTicker(
        runtimeTheme: ResolvedRuntimeTheme,
        hasLiveBogeyOrPoliceAlert: Boolean,
        alertFlashesAllowed: Boolean = true
    ): Boolean {
        return alertFlashesAllowed && runtimeTheme.hasCustomVehicleArtwork && hasLiveBogeyOrPoliceAlert
    }

    /**
     * Half-period interval in milliseconds for toggling the `alertFlash` layer at `vehicle.alertFlashHz`.
     */
    fun alertFlashToggleIntervalMs(runtimeTheme: ResolvedRuntimeTheme): Long {
        val hz = runtimeTheme.spec.vehicle.alertFlashHz.coerceIn(
            ThemeVehicleSpec.MIN_ALERT_FLASH_HZ,
            ThemeVehicleSpec.MAX_ALERT_FLASH_HZ
        )
        return (500f / hz).roundToLong().coerceIn(140L, 350L)
    }

    /**
     * Computes whether the alert flash phase is currently ON for [nowMs] at `vehicle.alertFlashHz`.
     */
    fun isAlertFlashOn(
        runtimeTheme: ResolvedRuntimeTheme,
        hasLiveBogeyOrPoliceAlert: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        alertFlashesAllowed: Boolean = true,
        ignoreCarAvatarToggle: Boolean = false
    ): Boolean {
        val hasArtwork = if (ignoreCarAvatarToggle) {
            runtimeTheme.hasAvailableCustomVehicleArtwork
        } else {
            runtimeTheme.hasCustomVehicleArtwork
        }
        if (!alertFlashesAllowed || !hasLiveBogeyOrPoliceAlert || !hasArtwork) return false
        val halfPeriodMs = alertFlashToggleIntervalMs(runtimeTheme).coerceAtLeast(1L)
        return ((nowMs / halfPeriodMs) % 2L) == 0L
    }

    /**
     * Resolves a composited [BitmapDrawable] sized to [pixelSizePx]×[pixelSizePx] for [runtimeTheme],
     * or returns `null` when no custom theme vehicle PNG artwork is active (so callers seamlessly
     * render the built-in Garage / Bandit vector vehicle drawable).
     *
     * Note: The output [Bitmap]'s density is locked to `context.resources.displayMetrics.densityDpi`
     * and wrapped in `BitmapDrawable(context.resources, ...)` so `intrinsicWidth` and `intrinsicHeight`
     * equal [pixelSizePx] (`1:1` physical pixels) on both Phone Map and Android Auto surfaces without
     * cross-display density inflation.
     */
    fun resolveDrawable(
        context: Context,
        runtimeTheme: ResolvedRuntimeTheme,
        pixelSizePx: Int,
        headlightsOn: Boolean,
        weather: AmbientWeatherSnapshot?,
        hasLiveBogeyOrPoliceAlert: Boolean,
        alertFlashOn: Boolean,
        alertFlashesAllowed: Boolean = true,
        openRoofOverride: Boolean? = null,
        ignoreCarAvatarToggle: Boolean = false
    ): BitmapDrawable? {
        val hasArtwork = if (ignoreCarAvatarToggle) {
            runtimeTheme.hasAvailableCustomVehicleArtwork
        } else {
            runtimeTheme.hasCustomVehicleArtwork
        }
        if (!hasArtwork) return null
        val appContext = context.applicationContext
        val targetResources = context.resources
        val targetDensityDpi = targetResources.displayMetrics.densityDpi
        val spec = runtimeTheme.spec
        val targetPx = pixelSizePx.coerceIn(28, 512)
        val openRoof = openRoofOverride ?: isOpenRoofWeatherFavorable(weather)
        val effectiveFlashOn = alertFlashesAllowed && hasLiveBogeyOrPoliceAlert && alertFlashOn
        val baseAsset = spec.vehicle.resolveAssetForSwatch(runtimeTheme.activeSwatchIndex)
            ?: return null

        val key = buildString {
            append(spec.id).append('|')
            append(spec.version).append('|')
            append(runtimeTheme.activeSwatchIndex).append('|')
            append(targetPx).append('|')
            append(targetDensityDpi).append('|')
            append(if (headlightsOn) '1' else '0').append('|')
            append(if (openRoof) '1' else '0').append('|')
            append(if (effectiveFlashOn) '1' else '0')
        }

        val cached = synchronized(cacheLock) { compositeCache.get(key) }
        if (cached != null && !cached.isRecycled) {
            cached.density = targetDensityDpi
            return BitmapDrawable(targetResources, cached)
        }

        val baseBitmap = loadLayerBitmap(appContext, spec.id, baseAsset) ?: return null
        val canonicalBaseAsset = spec.vehicle.layers.base
            ?: spec.vehicle.colorSwatches.firstNotNullOfOrNull { it.asset }
            ?: baseAsset
        val canonicalBaseBitmap = if (canonicalBaseAsset == baseAsset) {
            baseBitmap
        } else {
            loadLayerBitmap(appContext, spec.id, canonicalBaseAsset) ?: baseBitmap
        }
        val roofAsset = if (openRoof) {
            spec.vehicle.layers.roofDown ?: spec.vehicle.layers.sunroofOpen
        } else {
            null
        }
        val roofBitmap = roofAsset?.let { loadLayerBitmap(appContext, spec.id, it) }
        val stripesBitmap = spec.vehicle.layers.stripes?.let { loadLayerBitmap(appContext, spec.id, it) }
        val alertFlashBitmap = if (effectiveFlashOn) {
            spec.vehicle.layers.alertFlash?.let { loadLayerBitmap(appContext, spec.id, it) }
        } else {
            null
        }

        if (baseBitmap.isRecycled || canonicalBaseBitmap.isRecycled) return null

        val canonicalBounds = loadOpaqueBounds(spec.id, canonicalBaseAsset, canonicalBaseBitmap)
        val canonicalVisible = canonicalBounds?.let {
            VisiblePixelBounds(it.left, it.top, it.right, it.bottom)
        }
        val canonicalPlacement = resolveNormalizedTrimmedPlacement(
            sourceWidth = canonicalBaseBitmap.width,
            sourceHeight = canonicalBaseBitmap.height,
            visibleBounds = canonicalVisible,
            targetSizePx = targetPx
        )

        val output = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888).apply {
            density = targetDensityDpi
        }
        val canvas = Canvas(output)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Trimmed visible car-body rect matching exact built-in Garage silhouette proportions,
        // plus pixel-locked full-canvas projection for companion overlays (roofDown/stripes/alertFlash).
        val bodyDestRect = RectF(
            canonicalPlacement.destLeft,
            canonicalPlacement.destTop,
            canonicalPlacement.destRight,
            canonicalPlacement.destBottom
        )
        val layerOriginX = canonicalPlacement.destLeft -
            canonicalPlacement.sourceBounds.left * canonicalPlacement.uniformScale
        val layerOriginY = canonicalPlacement.destTop -
            canonicalPlacement.sourceBounds.top * canonicalPlacement.uniformScale
        val canonicalLayerDestRect = RectF(
            layerOriginX,
            layerOriginY,
            layerOriginX + canonicalBaseBitmap.width.toFloat() * canonicalPlacement.uniformScale,
            layerOriginY + canonicalBaseBitmap.height.toFloat() * canonicalPlacement.uniformScale
        )

        // 1. Optional headlight beam cones driven by vehicle.headlightTemp
        if (headlightsOn) {
            drawHeadlightBeams(
                canvas = canvas,
                size = targetPx.toFloat(),
                headlightTemp = spec.vehicle.headlightTemp
            )
        }

        // 2. Base artwork (or per-swatch PNG) with outer transparent padding trimmed to tight visible bounds.
        val swatch = runtimeTheme.activeSwatch
        if (swatch != null && swatch.asset == null) {
            val tintColor = ThemeColorUtils.parseArgb(swatch.hex, Color.WHITE)
            drawPaint.colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.MULTIPLY)
        } else {
            drawPaint.colorFilter = null
        }
        val basePlacement = if (baseAsset == canonicalBaseAsset) {
            canonicalPlacement
        } else {
            val swatchBounds = loadOpaqueBounds(spec.id, baseAsset, baseBitmap)
            val swatchVisible = swatchBounds?.let {
                VisiblePixelBounds(it.left, it.top, it.right, it.bottom)
            }
            resolveNormalizedTrimmedPlacement(
                sourceWidth = baseBitmap.width,
                sourceHeight = baseBitmap.height,
                visibleBounds = swatchVisible,
                targetSizePx = targetPx
            )
        }
        val baseSrcRect = Rect(
            basePlacement.sourceBounds.left,
            basePlacement.sourceBounds.top,
            basePlacement.sourceBounds.right,
            basePlacement.sourceBounds.bottom
        )
        val baseDestRect = if (baseAsset == canonicalBaseAsset) {
            bodyDestRect
        } else {
            RectF(
                basePlacement.destLeft,
                basePlacement.destTop,
                basePlacement.destRight,
                basePlacement.destBottom
            )
        }
        canvas.drawBitmap(
            baseBitmap,
            baseSrcRect,
            baseDestRect,
            drawPaint
        )
        drawPaint.colorFilter = null

        // 3. Weather-gated roofDown / sunroofOpen overlay (pixel-locked to trimmed canonical body)
        if (roofBitmap != null && !roofBitmap.isRecycled) {
            canvas.drawBitmap(
                roofBitmap,
                Rect(0, 0, roofBitmap.width, roofBitmap.height),
                canonicalLayerDestRect,
                drawPaint
            )
        }

        // 4. Optional stripes overlay (pixel-locked to trimmed canonical body)
        if (stripesBitmap != null && !stripesBitmap.isRecycled) {
            canvas.drawBitmap(
                stripesBitmap,
                Rect(0, 0, stripesBitmap.width, stripesBitmap.height),
                canonicalLayerDestRect,
                drawPaint
            )
        }

        // 5. Bogey-reactive alertFlash overlay (or crisp colored alert flash pulse)
        if (effectiveFlashOn) {
            if (alertFlashBitmap != null && !alertFlashBitmap.isRecycled) {
                canvas.drawBitmap(
                    alertFlashBitmap,
                    Rect(0, 0, alertFlashBitmap.width, alertFlashBitmap.height),
                    canonicalLayerDestRect,
                    drawPaint
                )
            } else {
                drawFallbackAlertFlashHalo(
                    canvas = canvas,
                    size = targetPx.toFloat(),
                    flashColorArgb = runtimeTheme.alertFlashArgb
                )
            }
        }

        synchronized(cacheLock) {
            compositeCache.put(key, output)
        }
        return BitmapDrawable(targetResources, output)
    }

    private fun loadLayerBitmap(
        appContext: Context,
        themeId: String,
        relativePath: String
    ): Bitmap? {
        val cacheKey = "$themeId|$relativePath"
        val cached = synchronized(cacheLock) { rawLayerCache.get(cacheKey) }
        if (cached != null && !cached.isRecycled) return cached

        val file = resolveAssetFile(appContext, themeId, relativePath) ?: return null
        val decoded = runCatching {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull() ?: return null

        synchronized(cacheLock) {
            rawLayerCache.put(cacheKey, decoded)
        }
        return decoded
    }

    /**
     * Ensures secondary color-swatch PNGs (e.g., `car_white.png`, `car_blue.png`) map to the exact
     * same car-body bounding rectangle as `layers.base` (`car_red.png`) inside the composited
     * canvas. On newly imported packs (normalized with pack-wide `sharedLayerBounds`) this is an
     * identity transform; on already-imported packs where secondary swatch PNGs were normalized
     * without the `alertFlash` halo margin, this eliminates per-swatch size jumps and keeps
     * `layers.stripes` pixel-locked to the hood.
     */
    private fun resolveAlignedSwatchTransform(
        themeId: String,
        baseAsset: String,
        baseBitmap: Bitmap,
        canonicalBaseAsset: String,
        canonicalBaseBitmap: Bitmap,
        fullDestRect: RectF
    ): Pair<Rect, RectF> {
        val fullSrcRect = Rect(0, 0, baseBitmap.width, baseBitmap.height)
        if (baseAsset == canonicalBaseAsset || canonicalBaseBitmap.isRecycled) {
            return fullSrcRect to fullDestRect
        }
        val canonicalBounds = loadOpaqueBounds(themeId, canonicalBaseAsset, canonicalBaseBitmap)
            ?: return fullSrcRect to fullDestRect
        val swatchBounds = loadOpaqueBounds(themeId, baseAsset, baseBitmap)
            ?: return fullSrcRect to fullDestRect
        if (canonicalBounds == swatchBounds) {
            return fullSrcRect to fullDestRect
        }
        val scaleX = fullDestRect.width() / canonicalBaseBitmap.width.coerceAtLeast(1).toFloat()
        val scaleY = fullDestRect.height() / canonicalBaseBitmap.height.coerceAtLeast(1).toFloat()
        val alignedDest = RectF(
            fullDestRect.left + canonicalBounds.left * scaleX,
            fullDestRect.top + canonicalBounds.top * scaleY,
            fullDestRect.left + canonicalBounds.right * scaleX,
            fullDestRect.top + canonicalBounds.bottom * scaleY
        )
        return swatchBounds to alignedDest
    }

    private fun loadOpaqueBounds(
        themeId: String,
        relativePath: String,
        bitmap: Bitmap
    ): Rect? {
        if (bitmap.isRecycled) return null
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return null
        val cacheKey = "$themeId|$relativePath"
        val cached = synchronized(cacheLock) { layerOpaqueBoundsCache.get(cacheKey) }
        if (cached != null) return cached
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val visible = computeVisibleAlphaBounds(
            width = width,
            height = height,
            alphaAt = { x, y -> (pixels[y * width + x] ushr 24) and 0xFF },
            alphaThreshold = VISIBLE_ALPHA_THRESHOLD
        ) ?: return null
        val computed = Rect(visible.left, visible.top, visible.right, visible.bottom)
        synchronized(cacheLock) {
            layerOpaqueBoundsCache.put(cacheKey, computed)
        }
        return computed
    }

    private fun resolveAssetFile(
        appContext: Context,
        themeId: String,
        relativeAssetPath: String
    ): File? {
        if (!CockpitThemeSpec.isValidCustomThemeId(themeId)) return null
        if (!relativeAssetPath.startsWith("assets/") || relativeAssetPath.contains("..")) return null
        val themeDir = ThemePackImporter.themeDirectory(appContext, themeId)
        val candidate = File(themeDir, relativeAssetPath)
        val rootCanonical = runCatching { themeDir.canonicalPath + File.separator }.getOrNull() ?: return null
        val fileCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!fileCanonical.startsWith(rootCanonical)) return null
        return candidate.takeIf { it.isFile }
    }

    private fun drawHeadlightBeams(
        canvas: Canvas,
        size: Float,
        headlightTemp: ThemeHeadlightTemp
    ) {
        val temp = headlightTemp.toAvatarHeadlightTemp()
        val beamColor = Color.argb(
            135,
            Color.red(temp.beamMidArgb),
            Color.green(temp.beamMidArgb),
            Color.blue(temp.beamMidArgb)
        )
        val beamFade = Color.argb(
            0,
            Color.red(temp.beamMidArgb),
            Color.green(temp.beamMidArgb),
            Color.blue(temp.beamMidArgb)
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                size * 0.5f,
                size * 0.22f,
                size * 0.36f,
                intArrayOf(beamColor, beamFade),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val leftBeam = Path().apply {
            moveTo(size * 0.34f, size * 0.22f)
            lineTo(size * 0.16f, 0f)
            lineTo(size * 0.45f, 0f)
            close()
        }
        val rightBeam = Path().apply {
            moveTo(size * 0.66f, size * 0.22f)
            lineTo(size * 0.55f, 0f)
            lineTo(size * 0.84f, 0f)
            close()
        }
        canvas.drawPath(leftBeam, paint)
        canvas.drawPath(rightBeam, paint)
    }

    private fun drawFallbackAlertFlashHalo(
        canvas: Canvas,
        size: Float,
        flashColorArgb: Int
    ) {
        val r = Color.red(flashColorArgb)
        val g = Color.green(flashColorArgb)
        val b = Color.blue(flashColorArgb)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.045f).coerceAtLeast(2.5f)
            color = Color.argb(215, r, g, b)
        }
        val inset = (paint.strokeWidth * 0.8f).roundToInt().toFloat()
        canvas.drawOval(RectF(inset, inset, size - inset, size - inset), paint)
    }
}
