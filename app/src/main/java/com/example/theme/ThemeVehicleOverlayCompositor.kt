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

    private val cacheLock = Any()

    private val rawLayerCache = object : LruCache<String, Bitmap>(RAW_CACHE_MAX_ENTRIES) {}
    private val compositeCache = object : LruCache<String, Bitmap>(COMPOSITE_CACHE_MAX_ENTRIES) {}

    fun evictTheme(themeId: String) {
        if (themeId.isBlank()) return
        val prefix = "$themeId|"
        synchronized(cacheLock) {
            rawLayerCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { rawLayerCache.remove(it) }
            compositeCache.snapshot().keys
                .filter { it.startsWith(prefix) }
                .forEach { compositeCache.remove(it) }
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            rawLayerCache.evictAll()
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
            append(if (headlightsOn) '1' else '0').append('|')
            append(if (openRoof) '1' else '0').append('|')
            append(if (effectiveFlashOn) '1' else '0')
        }

        val cached = synchronized(cacheLock) { compositeCache.get(key) }
        if (cached != null && !cached.isRecycled) {
            return BitmapDrawable(appContext.resources, cached)
        }

        val baseBitmap = loadLayerBitmap(appContext, spec.id, baseAsset) ?: return null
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

        val output = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        // Leave a tiny outer margin for optional headlight beam or alert glow without shrinking vehicle
        val destRect = RectF(0f, 0f, targetPx.toFloat(), targetPx.toFloat())

        // 1. Optional headlight beam cones driven by vehicle.headlightTemp
        if (headlightsOn) {
            drawHeadlightBeams(
                canvas = canvas,
                size = targetPx.toFloat(),
                headlightTemp = spec.vehicle.headlightTemp
            )
        }

        // 2. Base artwork (or per-swatch PNG).
        // Locked Artwork Rule: when colorSwatches is empty, draw layers.base untouched.
        // When a swatch specifies its own asset PNG, draw that PNG untouched.
        // Only when a swatch omits `asset` do we tint layers.base with the swatch hex.
        val swatch = runtimeTheme.activeSwatch
        if (swatch != null && swatch.asset == null) {
            val tintColor = ThemeColorUtils.parseArgb(swatch.hex, Color.WHITE)
            drawPaint.colorFilter = PorterDuffColorFilter(tintColor, PorterDuff.Mode.MULTIPLY)
        } else {
            drawPaint.colorFilter = null
        }
        if (baseBitmap.isRecycled) return null
        canvas.drawBitmap(
            baseBitmap,
            Rect(0, 0, baseBitmap.width, baseBitmap.height),
            destRect,
            drawPaint
        )
        drawPaint.colorFilter = null

        // 3. Weather-gated roofDown / sunroofOpen overlay
        if (roofBitmap != null && !roofBitmap.isRecycled) {
            canvas.drawBitmap(
                roofBitmap,
                Rect(0, 0, roofBitmap.width, roofBitmap.height),
                destRect,
                drawPaint
            )
        }

        // 4. Optional stripes overlay
        if (stripesBitmap != null && !stripesBitmap.isRecycled) {
            canvas.drawBitmap(
                stripesBitmap,
                Rect(0, 0, stripesBitmap.width, stripesBitmap.height),
                destRect,
                drawPaint
            )
        }

        // 5. Bogey-reactive alertFlash overlay (or crisp colored alert flash pulse)
        if (effectiveFlashOn) {
            if (alertFlashBitmap != null && !alertFlashBitmap.isRecycled) {
                canvas.drawBitmap(
                    alertFlashBitmap,
                    Rect(0, 0, alertFlashBitmap.width, alertFlashBitmap.height),
                    destRect,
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
        return BitmapDrawable(appContext.resources, output)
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
