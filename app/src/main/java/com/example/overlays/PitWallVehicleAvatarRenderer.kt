package com.example.overlays

import android.content.res.Resources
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
import android.util.LruCache
import com.example.state.ActiveThreatUiState
import com.example.state.AmbientWeatherSnapshot
import com.example.state.HeadlightTemp
import com.example.state.RadarBandDashboardState
import com.example.state.UnidenAlert
import com.example.theme.PitWallPreferences
import com.example.theme.PitWallRaceClass
import com.example.theme.ResolvedRuntimeTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ephemeral top-down vector race-car renderer for the built-in **Pit Wall** cockpit theme.
 *
 * Strictly isolated from persisted Garage [com.example.state.VehicleProfile] records.
 * Maintains zero-allocation Canvas draw-loop hygiene by pre-allocating all [Paint], [Path],
 * and [RectF] instances and guarding drawing with [renderLock].
 */
object PitWallVehicleAvatarRenderer {

    private const val BASE_SIZE_DP = 100f
    const val WET_PULSE_FREQUENCY_HZ = 1.5f
    const val BOGEY_STROBE_FREQUENCY_HZ = 4.0f
    private const val WET_PULSE_PERIOD_MS = 667L
    private const val BOGEY_STROBE_PERIOD_MS = 250L
    const val WET_PULSE_TICK_INTERVAL_MS = 110L
    const val BOGEY_STROBE_TICK_INTERVAL_MS = 125L
    private const val INTENSITY_STEPS = 8

    enum class RainLightMode {
        OFF,
        WET_PULSE_1_5HZ,
        BOGEY_STROBE_4_0HZ
    }

    data class RainLightRenderState(
        val mode: RainLightMode,
        val intensityBucket: Int
    ) {
        val normalizedIntensity: Float
            get() = (intensityBucket.coerceIn(0, INTENSITY_STEPS)).toFloat() / INTENSITY_STEPS.toFloat()
    }

    private data class CacheKey(
        val pixelSize: Int,
        val raceClass: PitWallRaceClass,
        val liveryId: String,
        val carNumber: String,
        val headlightsOn: Boolean,
        val headlightTemp: HeadlightTemp,
        val rainLightMode: RainLightMode,
        val rainLightBucket: Int,
        val isBraking: Boolean,
        val compactDpiMode: Boolean,
        val normalizePadding: Boolean
    )

    private val renderLock = Any()

    // Pre-allocated zero-allocation Paint instances
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(128, 0, 0, 0)
    }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val podBeamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val lampLensPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(18, 20, 24)
    }
    private val tireTreadStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(46, 52, 64)
    }
    private val suspensionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(34, 39, 46)
    }
    private val primaryBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val secondaryBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val accentStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val bodyOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(220, 8, 10, 14)
    }
    private val carbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(22, 25, 32)
    }
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(16, 22, 32)
    }
    private val glassHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(135, 186, 230, 253)
    }
    private val helmetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val helmetVisorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(12, 16, 24)
    }
    private val numberRoundelFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(215, 11, 14, 20)
    }
    private val numberRoundelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val numberOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        color = Color.rgb(10, 12, 16)
    }
    private val numberFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        color = Color.WHITE
    }
    private val rainLightHousingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(28, 10, 14)
    }
    private val rainLightHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rainLightCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val brakeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Pre-allocated zero-allocation Path and RectF instances
    private val leftBeamPath = Path()
    private val rightBeamPath = Path()
    private val podBeamPath = Path()
    private val primaryBodyPath = Path()
    private val secondaryPanelPath = Path()
    private val accentStripePath = Path()
    private val canopyPath = Path()
    private val wingPath = Path()
    private val scratchRect = RectF()
    private val numberRoundelRect = RectF()
    private val rainLightRect = RectF()

    // Pre-allocated shader cache per pixelSize + headlightTemp so draw loop allocates zero objects
    private var cachedBeamShaderSize: Int = -1
    private var cachedBeamShaderTemp: HeadlightTemp? = null
    private var cachedMainBeamShader: LinearGradient? = null
    private var cachedPodBeamShader: LinearGradient? = null

    private var cachedRainHaloSize: Int = -1
    private var cachedRainHaloY: Float = -1f
    private val cachedRainHaloShaders = arrayOfNulls<RadialGradient>(INTENSITY_STEPS + 1)

    private val bitmapCache = object : LruCache<CacheKey, Bitmap>(72) {
        override fun sizeOf(key: CacheKey, value: Bitmap): Int = 1
    }

    /**
     * Returns true when live ambient weather indicates rain/wet-track precipitation.
     */
    fun isWetTrackActive(weather: AmbientWeatherSnapshot?): Boolean =
        weather?.isPrecipitating == true

    /**
     * Returns true when an active Uniden radar/laser bogey OR an active 6-second Instant-On
     * `GHOST_TAIL` hold is present.
     */
    fun hasActiveBogeyOrGhostTail(
        activeRadarAlert: UnidenAlert?,
        bandDashboard: RadarBandDashboardState?,
        activeThreatUiState: ActiveThreatUiState? = null
    ): Boolean {
        if (activeRadarAlert != null && !activeRadarAlert.isJunked) return true
        val primary = activeThreatUiState?.primaryThreat
        if (primary != null && (primary.isGhostTail || primary.isRadar)) return true
        if (activeThreatUiState?.hasActiveRadarLock == true) return true
        if (bandDashboard != null && (bandDashboard.hasAnyActiveBand || bandDashboard.bogeyCount > 0)) {
            return true
        }
        return false
    }

    fun needsRainLightTicker(
        runtimeTheme: ResolvedRuntimeTheme,
        isWetTrack: Boolean,
        hasActiveBogeyOrGhostTail: Boolean,
        alertFlashesAllowed: Boolean = true
    ): Boolean {
        return runtimeTheme.isPitWallVectorAvatarActive &&
            (isWetTrack || (hasActiveBogeyOrGhostTail && alertFlashesAllowed))
    }

    fun rainLightTickerIntervalMs(
        hasActiveBogeyOrGhostTail: Boolean,
        alertFlashesAllowed: Boolean = true
    ): Long {
        return if (hasActiveBogeyOrGhostTail && alertFlashesAllowed) {
            BOGEY_STROBE_TICK_INTERVAL_MS
        } else {
            WET_PULSE_TICK_INTERVAL_MS
        }
    }

    /**
     * Returns the frame ticker interval in milliseconds for the ephemeral Pit Wall customizer
     * mini-preview when either `Test Alert Flash` (~4.0 Hz strobe) or `Preview Wet Track` /
     * live wet track (~1.5 Hz pulse) is active, or `null` when static.
     */
    fun previewRainLightTickerIntervalMs(
        isWetTrackOrPreviewWet: Boolean,
        previewAlertFlashActive: Boolean
    ): Long? = when {
        previewAlertFlashActive -> BOGEY_STROBE_TICK_INTERVAL_MS
        isWetTrackOrPreviewWet -> WET_PULSE_TICK_INTERVAL_MS
        else -> null
    }

    /**
     * Resolves the weather- and bogey-reactive FIA rear rain light state:
     * - Active radar bogey or `GHOST_TAIL` hold (when [alertFlashesAllowed] is true) ->
     *   rapid high-visibility red strobe (`~4.0 Hz`).
     * - When [alertFlashesAllowed] is false (`Alert Perimeter Halo = Off`), suppresses the `~4.0 Hz`
     *   bogey strobe while preserving the normal `~1.5 Hz` wet-track FIA rain light during precipitation.
     * - Rain/wet track conditions -> steady pulsing red rear FIA rain light (`~1.5 Hz`).
     * - Dry conditions & no allowed bogey flash -> `OFF` (dim unlit FIA housing only).
     */
    fun resolveRainLightState(
        isWetTrack: Boolean,
        hasActiveBogeyOrGhostTail: Boolean,
        alertFlashesAllowed: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): RainLightRenderState {
        return when {
            hasActiveBogeyOrGhostTail && alertFlashesAllowed -> {
                val phaseMs = ((nowMs % BOGEY_STROBE_PERIOD_MS) + BOGEY_STROBE_PERIOD_MS) % BOGEY_STROBE_PERIOD_MS
                // Crisp 4.0 Hz double-duty FIA strobe (high visibility on-phase, dim ember off-phase)
                val isHighPhase = phaseMs < (BOGEY_STROBE_PERIOD_MS * 58L / 100L)
                RainLightRenderState(
                    mode = RainLightMode.BOGEY_STROBE_4_0HZ,
                    intensityBucket = if (isHighPhase) INTENSITY_STEPS else 2
                )
            }
            isWetTrack -> {
                val phaseMs = ((nowMs % WET_PULSE_PERIOD_MS) + WET_PULSE_PERIOD_MS) % WET_PULSE_PERIOD_MS
                val angle = (phaseMs.toDouble() / WET_PULSE_PERIOD_MS.toDouble()) * 2.0 * PI
                // Smooth 1.5 Hz sinusoidal pulse between 25% and 100% intensity
                val wave = ((sin(angle) + 1.0) * 0.5).toFloat()
                val bucket = (2 + (wave * (INTENSITY_STEPS - 2)).roundToInt()).coerceIn(2, INTENSITY_STEPS)
                RainLightRenderState(
                    mode = RainLightMode.WET_PULSE_1_5HZ,
                    intensityBucket = bucket
                )
            }
            else -> RainLightRenderState(
                mode = RainLightMode.OFF,
                intensityBucket = 0
            )
        }
    }

    fun resolveDrawable(
        resources: Resources,
        preferences: PitWallPreferences,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp = HeadlightTemp.COOL_LED,
        isWetTrack: Boolean = false,
        hasActiveBogeyOrGhostTail: Boolean = false,
        alertFlashesAllowed: Boolean = true,
        isBraking: Boolean = false,
        mapIconScale: Float = 1.0f,
        compactDpiMode: Boolean = false,
        normalizePadding: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): BitmapDrawable {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val clampedScale = mapIconScale.coerceIn(1.0f, 2.5f)
        val baseSizePx = (BASE_SIZE_DP * density * clampedScale).roundToInt().coerceIn(48, 720)
        return createWithPixelSize(
            resources = resources,
            pixelSize = baseSizePx,
            preferences = preferences,
            headlightsOn = headlightsOn,
            headlightTemp = headlightTemp,
            isWetTrack = isWetTrack,
            hasActiveBogeyOrGhostTail = hasActiveBogeyOrGhostTail,
            alertFlashesAllowed = alertFlashesAllowed,
            isBraking = isBraking,
            compactDpiMode = compactDpiMode,
            normalizePadding = normalizePadding,
            nowMs = nowMs
        )
    }

    fun createWithPixelSize(
        resources: Resources,
        pixelSize: Int,
        preferences: PitWallPreferences,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp = HeadlightTemp.COOL_LED,
        isWetTrack: Boolean = false,
        hasActiveBogeyOrGhostTail: Boolean = false,
        alertFlashesAllowed: Boolean = true,
        isBraking: Boolean = false,
        compactDpiMode: Boolean = pixelSize <= MachEVehicleDrawable.COMPACT_MODE_AUTO_MAX_PX,
        normalizePadding: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): BitmapDrawable {
        val safeSize = pixelSize.coerceIn(36, 720)
        val effectiveCompact = compactDpiMode || safeSize <= MachEVehicleDrawable.COMPACT_MODE_AUTO_MAX_PX
        val normalizedPrefs = preferences.normalized()
        val activeLivery = normalizedPrefs.activeLivery
        val carNumber = normalizedPrefs.effectiveCarNumber
        val rainLightState = resolveRainLightState(
            isWetTrack = isWetTrack,
            hasActiveBogeyOrGhostTail = hasActiveBogeyOrGhostTail,
            alertFlashesAllowed = alertFlashesAllowed,
            nowMs = nowMs
        )
        val key = CacheKey(
            pixelSize = safeSize,
            raceClass = normalizedPrefs.pitWallRaceClass,
            liveryId = activeLivery.id,
            carNumber = carNumber,
            headlightsOn = headlightsOn,
            headlightTemp = headlightTemp,
            rainLightMode = rainLightState.mode,
            rainLightBucket = rainLightState.intensityBucket,
            isBraking = isBraking,
            compactDpiMode = effectiveCompact,
            normalizePadding = normalizePadding
        )
        val bitmap = synchronized(renderLock) {
            bitmapCache.get(key)?.takeIf { !it.isRecycled } ?: run {
                val raw = renderBitmapLocked(
                    sizePx = safeSize,
                    raceClass = normalizedPrefs.pitWallRaceClass,
                    primaryArgb = activeLivery.primaryArgb,
                    secondaryArgb = activeLivery.secondaryArgb,
                    accentArgb = activeLivery.accentArgb,
                    carNumber = carNumber,
                    headlightsOn = headlightsOn,
                    headlightTemp = headlightTemp,
                    rainLightState = rainLightState,
                    isBraking = isBraking,
                    compactDpiMode = effectiveCompact
                )
                val finalBmp = if (normalizePadding) {
                    MachEVehicleDrawable.normalizeTransparentCanvasPadding(raw, targetSizePx = safeSize)
                } else {
                    raw
                }
                bitmapCache.put(key, finalBmp)
                finalBmp
            }
        }
        return BitmapDrawable(resources, bitmap).apply {
            isFilterBitmap = true
            paint.isFilterBitmap = true
            paint.isAntiAlias = true
            paint.isDither = true
        }
    }

    private fun ensureBeamShadersLocked(sizePx: Int, headlightTemp: HeadlightTemp) {
        if (cachedBeamShaderSize == sizePx &&
            cachedBeamShaderTemp == headlightTemp &&
            cachedMainBeamShader != null &&
            cachedPodBeamShader != null
        ) {
            return
        }
        val nearColor = Color.argb(
            188,
            Color.red(headlightTemp.beamCoreArgb),
            Color.green(headlightTemp.beamCoreArgb),
            Color.blue(headlightTemp.beamCoreArgb)
        )
        val midColor = Color.argb(
            92,
            Color.red(headlightTemp.beamMidArgb),
            Color.green(headlightTemp.beamMidArgb),
            Color.blue(headlightTemp.beamMidArgb)
        )
        val farColor = Color.argb(
            0,
            Color.red(headlightTemp.beamMidArgb),
            Color.green(headlightTemp.beamMidArgb),
            Color.blue(headlightTemp.beamMidArgb)
        )
        val s = sizePx / 100f
        cachedMainBeamShader = LinearGradient(
            50f * s,
            24f * s,
            50f * s,
            1.5f * s,
            intArrayOf(nearColor, midColor, farColor),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
        val podNearColor = Color.argb(
            215,
            Color.red(headlightTemp.beamCoreArgb),
            Color.green(headlightTemp.beamCoreArgb),
            Color.blue(headlightTemp.beamCoreArgb)
        )
        cachedPodBeamShader = LinearGradient(
            50f * s,
            29f * s,
            50f * s,
            0.5f * s,
            intArrayOf(podNearColor, midColor, farColor),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedBeamShaderSize = sizePx
        cachedBeamShaderTemp = headlightTemp
    }

    private fun ensureRainHaloShaderLocked(sizePx: Int, centerY: Float, bucket: Int): RadialGradient? {
        val clampedBucket = bucket.coerceIn(0, INTENSITY_STEPS)
        if (clampedBucket == 0) return null
        val s = sizePx / 100f
        if (cachedRainHaloSize != sizePx || kotlin.math.abs(cachedRainHaloY - centerY) > 0.25f) {
            for (i in cachedRainHaloShaders.indices) {
                cachedRainHaloShaders[i] = null
            }
            cachedRainHaloSize = sizePx
            cachedRainHaloY = centerY
        }
        val existing = cachedRainHaloShaders[clampedBucket]
        if (existing != null) return existing

        val norm = clampedBucket.toFloat() / INTENSITY_STEPS.toFloat()
        val radius = (6.0f + norm * 8.5f) * s
        val centerAlpha = (95 + (norm * 150f).roundToInt()).coerceIn(0, 255)
        val midAlpha = (42 + (norm * 92f).roundToInt()).coerceIn(0, 255)
        val shader = RadialGradient(
            50f * s,
            centerY,
            radius.coerceAtLeast(1f),
            intArrayOf(
                Color.argb(centerAlpha, 255, 24, 48),
                Color.argb(midAlpha, 225, 16, 36),
                Color.argb(0, 180, 0, 16)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedRainHaloShaders[clampedBucket] = shader
        return shader
    }

    private fun renderBitmapLocked(
        sizePx: Int,
        raceClass: PitWallRaceClass,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        carNumber: String,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        rainLightState: RainLightRenderState,
        isBraking: Boolean,
        compactDpiMode: Boolean
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawToCanvasLocked(
            canvas = canvas,
            sizePx = sizePx,
            raceClass = raceClass,
            primaryArgb = primaryArgb,
            secondaryArgb = secondaryArgb,
            accentArgb = accentArgb,
            carNumber = carNumber,
            headlightsOn = headlightsOn,
            headlightTemp = headlightTemp,
            rainLightState = rainLightState,
            isBraking = isBraking,
            compactDpiMode = compactDpiMode
        )
        return bitmap
    }

    /**
     * Zero-allocation Canvas draw entry point (must be called while holding [renderLock]).
     */
    private fun drawToCanvasLocked(
        canvas: Canvas,
        sizePx: Int,
        raceClass: PitWallRaceClass,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        carNumber: String,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        rainLightState: RainLightRenderState,
        isBraking: Boolean,
        compactDpiMode: Boolean
    ) {
        val s = sizePx / 100f
        val strokeScale = if (compactDpiMode) 1.25f else 1.0f

        primaryBodyPaint.color = primaryArgb
        secondaryBodyPaint.color = secondaryArgb
        accentPaint.color = accentArgb
        accentStrokePaint.color = accentArgb
        bodyOutlinePaint.strokeWidth = (1.35f * strokeScale * s).coerceAtLeast(1f)
        tireTreadStrokePaint.strokeWidth = (0.95f * s).coerceAtLeast(0.8f)

        // 1. Nighttime Headlight Cones (+ RALLY Quad Light Pod Beams)
        if (headlightsOn) {
            ensureBeamShadersLocked(sizePx, headlightTemp)
            drawHeadlightBeamsLocked(canvas, s, raceClass, headlightTemp)
        }

        // 2. Class-Specific Vector Silhouette + Livery
        val numberCenterY: Float
        val numberScale: Float
        val rainLightY: Float
        when (raceClass) {
            PitWallRaceClass.OPEN_WHEEL -> {
                drawOpenWheelFormulaLocked(canvas, s, primaryArgb, secondaryArgb, accentArgb, strokeScale)
                numberCenterY = 33.0f * s
                numberScale = 0.90f
                rainLightY = 85.2f * s
            }
            PitWallRaceClass.STOCK_CAR -> {
                drawStockCarLocked(canvas, s, primaryArgb, secondaryArgb, accentArgb, headlightsOn, headlightTemp, isBraking)
                numberCenterY = 53.5f * s
                numberScale = 1.28f
                rainLightY = 83.2f * s
            }
            PitWallRaceClass.ENDURANCE -> {
                drawEndurancePrototypeLocked(canvas, s, primaryArgb, secondaryArgb, accentArgb, headlightsOn, headlightTemp, isBraking)
                numberCenterY = 34.5f * s
                numberScale = 0.95f
                rainLightY = 84.6f * s
            }
            PitWallRaceClass.RALLY -> {
                drawRallyStageCarLocked(canvas, s, primaryArgb, secondaryArgb, accentArgb, headlightsOn, headlightTemp, isBraking)
                numberCenterY = 52.0f * s
                numberScale = 1.18f
                rainLightY = 82.8f * s
            }
            PitWallRaceClass.GP_BIKE -> {
                drawGpBikeLocked(canvas, s, primaryArgb, secondaryArgb, accentArgb, headlightsOn, headlightTemp, isBraking)
                numberCenterY = 30.8f * s
                numberScale = 0.84f
                rainLightY = 81.8f * s
            }
        }

        // 3. Upright 1–2 Digit Car Number (High-Contrast White Fill + Dark Race Outline)
        if (carNumber.isNotEmpty()) {
            drawCarNumberLocked(
                canvas = canvas,
                s = s,
                carNumber = carNumber,
                centerY = numberCenterY,
                scaleMultiplier = numberScale * (if (compactDpiMode) 1.08f else 1.0f),
                accentArgb = accentArgb,
                showRoundel = raceClass == PitWallRaceClass.STOCK_CAR ||
                    raceClass == PitWallRaceClass.ENDURANCE ||
                    raceClass == PitWallRaceClass.RALLY
            )
        }

        // 4. Weather/Bogey-Reactive Rear FIA Wet-Track Rain Light
        drawFiaRainLightLocked(
            canvas = canvas,
            sizePx = sizePx,
            s = s,
            rainLightY = rainLightY,
            rainLightState = rainLightState
        )
    }

    private fun drawHeadlightBeamsLocked(
        canvas: Canvas,
        s: Float,
        raceClass: PitWallRaceClass,
        headlightTemp: HeadlightTemp
    ) {
        beamPaint.shader = cachedMainBeamShader
        when (raceClass) {
            PitWallRaceClass.OPEN_WHEEL -> {
                // Formula cars have no road headlights, but a subtle track telemetry nose cone glow at night
                leftBeamPath.reset()
                leftBeamPath.moveTo(46.5f * s, 20f * s)
                leftBeamPath.lineTo(39f * s, 4f * s)
                leftBeamPath.lineTo(61f * s, 4f * s)
                leftBeamPath.lineTo(53.5f * s, 20f * s)
                leftBeamPath.close()
                canvas.drawPath(leftBeamPath, beamPaint)
            }
            PitWallRaceClass.GP_BIKE -> {
                // Single central endurance/street GP nose beam
                leftBeamPath.reset()
                leftBeamPath.moveTo(46f * s, 23f * s)
                leftBeamPath.lineTo(36f * s, 2f * s)
                leftBeamPath.lineTo(64f * s, 2f * s)
                leftBeamPath.lineTo(54f * s, 23f * s)
                leftBeamPath.close()
                canvas.drawPath(leftBeamPath, beamPaint)
            }
            else -> {
                // Dual left/right headlight cones
                leftBeamPath.reset()
                leftBeamPath.moveTo(35f * s, 22f * s)
                leftBeamPath.lineTo(22f * s, 1.5f * s)
                leftBeamPath.lineTo(46f * s, 1.5f * s)
                leftBeamPath.lineTo(42f * s, 22f * s)
                leftBeamPath.close()
                canvas.drawPath(leftBeamPath, beamPaint)

                rightBeamPath.reset()
                rightBeamPath.moveTo(58f * s, 22f * s)
                rightBeamPath.lineTo(54f * s, 1.5f * s)
                rightBeamPath.lineTo(78f * s, 1.5f * s)
                rightBeamPath.lineTo(65f * s, 22f * s)
                rightBeamPath.close()
                canvas.drawPath(rightBeamPath, beamPaint)

                if (raceClass == PitWallRaceClass.RALLY) {
                    // Quad Hood Rally Light Pod Beams
                    podBeamPaint.shader = cachedPodBeamShader
                    podBeamPath.reset()
                    podBeamPath.moveTo(41f * s, 27.5f * s)
                    podBeamPath.lineTo(29f * s, 0.8f * s)
                    podBeamPath.lineTo(71f * s, 0.8f * s)
                    podBeamPath.lineTo(59f * s, 27.5f * s)
                    podBeamPath.close()
                    canvas.drawPath(podBeamPath, podBeamPaint)
                }
            }
        }
        lampLensPaint.color = headlightTemp.noseCoreArgb
    }

    private fun drawOpenWheelFormulaLocked(
        canvas: Canvas,
        s: Float,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        strokeScale: Float
    ) {
        // Drop shadow
        scratchRect.set(27f * s, 15f * s, 73f * s, 88f * s)
        canvas.drawRoundRect(scratchRect, 14f * s, 14f * s, shadowPaint)

        // Suspension wishbones (front & rear)
        suspensionPaint.strokeWidth = (1.9f * strokeScale * s).coerceAtLeast(1.2f)
        canvas.drawLine(34f * s, 28f * s, 46f * s, 26f * s, suspensionPaint)
        canvas.drawLine(34f * s, 32f * s, 46f * s, 33f * s, suspensionPaint)
        canvas.drawLine(66f * s, 28f * s, 54f * s, 26f * s, suspensionPaint)
        canvas.drawLine(66f * s, 32f * s, 54f * s, 33f * s, suspensionPaint)

        canvas.drawLine(33f * s, 72f * s, 45f * s, 70f * s, suspensionPaint)
        canvas.drawLine(33f * s, 76f * s, 45f * s, 77f * s, suspensionPaint)
        canvas.drawLine(67f * s, 72f * s, 55f * s, 70f * s, suspensionPaint)
        canvas.drawLine(67f * s, 76f * s, 55f * s, 77f * s, suspensionPaint)

        // 4 Exposed Formula Slicks
        drawWheelLocked(canvas, 25.5f * s, 23.5f * s, 34.5f * s, 36.5f * s, 3.2f * s)
        drawWheelLocked(canvas, 65.5f * s, 23.5f * s, 74.5f * s, 36.5f * s, 3.2f * s)
        drawWheelLocked(canvas, 24.5f * s, 66.5f * s, 35.0f * s, 80.5f * s, 3.5f * s)
        drawWheelLocked(canvas, 65.0f * s, 66.5f * s, 75.5f * s, 80.5f * s, 3.5f * s)

        // Carbon floor & diffuser undertray
        secondaryPanelPath.reset()
        secondaryPanelPath.moveTo(39f * s, 41f * s)
        secondaryPanelPath.lineTo(61f * s, 41f * s)
        secondaryPanelPath.lineTo(59f * s, 77f * s)
        secondaryPanelPath.lineTo(41f * s, 77f * s)
        secondaryPanelPath.close()
        canvas.drawPath(secondaryPanelPath, carbonPaint)

        // Multi-element Front Wing
        wingPath.reset()
        wingPath.moveTo(27f * s, 18.5f * s)
        wingPath.lineTo(50f * s, 15.2f * s)
        wingPath.lineTo(73f * s, 18.5f * s)
        wingPath.lineTo(73f * s, 22.2f * s)
        wingPath.lineTo(50f * s, 20.0f * s)
        wingPath.lineTo(27f * s, 22.2f * s)
        wingPath.close()
        canvas.drawPath(wingPath, secondaryBodyPaint)
        canvas.drawPath(wingPath, bodyOutlinePaint)

        // Front wing endplates in accent color
        scratchRect.set(25.8f * s, 17.2f * s, 28.6f * s, 23.0f * s)
        canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, accentPaint)
        scratchRect.set(71.4f * s, 17.2f * s, 74.2f * s, 23.0f * s)
        canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, accentPaint)

        // Sculpted Sidepods + Nosecone + Coke-Bottle Rear Bodywork
        primaryBodyPath.reset()
        primaryBodyPath.moveTo(50f * s, 14.0f * s)
        primaryBodyPath.lineTo(53.8f * s, 25.0f * s)
        primaryBodyPath.lineTo(54.8f * s, 39.0f * s)
        primaryBodyPath.lineTo(63.2f * s, 42.5f * s)
        primaryBodyPath.lineTo(62.2f * s, 60.0f * s)
        primaryBodyPath.lineTo(55.5f * s, 71.0f * s)
        primaryBodyPath.lineTo(53.2f * s, 81.5f * s)
        primaryBodyPath.lineTo(46.8f * s, 81.5f * s)
        primaryBodyPath.lineTo(44.5f * s, 71.0f * s)
        primaryBodyPath.lineTo(37.8f * s, 60.0f * s)
        primaryBodyPath.lineTo(36.8f * s, 42.5f * s)
        primaryBodyPath.lineTo(45.2f * s, 39.0f * s)
        primaryBodyPath.lineTo(46.2f * s, 25.0f * s)
        primaryBodyPath.close()
        canvas.drawPath(primaryBodyPath, primaryBodyPaint)
        canvas.drawPath(primaryBodyPath, bodyOutlinePaint)

        // Sidepod leading accent slashes & engine cover fin
        accentStrokePaint.strokeWidth = (2.1f * s).coerceAtLeast(1.2f)
        canvas.drawLine(38.2f * s, 44.5f * s, 42.5f * s, 58.0f * s, accentStrokePaint)
        canvas.drawLine(61.8f * s, 44.5f * s, 57.5f * s, 58.0f * s, accentStrokePaint)
        canvas.drawLine(50f * s, 61.5f * s, 50f * s, 79.0f * s, accentStrokePaint)

        // Open Cockpit Tub + Halo + Driver Helmet
        scratchRect.set(45.0f * s, 42.5f * s, 55.0f * s, 59.5f * s)
        canvas.drawRoundRect(scratchRect, 5f * s, 5f * s, carbonPaint)

        // Driver Helmet (accent-tinted dome + dark visor)
        helmetPaint.color = accentArgb
        canvas.drawCircle(50f * s, 51.2f * s, 3.6f * s, helmetPaint)
        scratchRect.set(47.2f * s, 48.2f * s, 52.8f * s, 51.0f * s)
        canvas.drawArc(scratchRect, 190f, 160f, true, helmetVisorPaint)

        // Titanium Halo bar
        suspensionPaint.strokeWidth = (1.6f * s).coerceAtLeast(1f)
        canvas.drawLine(50f * s, 43.2f * s, 50f * s, 48.2f * s, suspensionPaint)
        canvas.drawLine(50f * s, 45.8f * s, 45.8f * s, 53.0f * s, suspensionPaint)
        canvas.drawLine(50f * s, 45.8f * s, 54.2f * s, 53.0f * s, suspensionPaint)

        // Rear Wing Assembly
        scratchRect.set(33.5f * s, 79.0f * s, 66.5f * s, 84.8f * s)
        canvas.drawRoundRect(scratchRect, 1.8f * s, 1.8f * s, secondaryBodyPaint)
        canvas.drawRoundRect(scratchRect, 1.8f * s, 1.8f * s, bodyOutlinePaint)
        scratchRect.set(35.0f * s, 80.2f * s, 65.0f * s, 82.0f * s)
        canvas.drawRect(scratchRect, accentPaint)
    }

    private fun drawStockCarLocked(
        canvas: Canvas,
        s: Float,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        isBraking: Boolean
    ) {
        // Drop shadow
        scratchRect.set(27.5f * s, 15.5f * s, 72.5f * s, 87.5f * s)
        canvas.drawRoundRect(scratchRect, 11f * s, 11f * s, shadowPaint)

        // Wide Stock Car Body
        primaryBodyPath.reset()
        primaryBodyPath.moveTo(34.5f * s, 17.5f * s)
        primaryBodyPath.quadTo(50f * s, 14.5f * s, 65.5f * s, 17.5f * s)
        primaryBodyPath.lineTo(69.5f * s, 27.0f * s)
        primaryBodyPath.lineTo(69.8f * s, 76.5f * s)
        primaryBodyPath.lineTo(66.5f * s, 83.8f * s)
        primaryBodyPath.lineTo(33.5f * s, 83.8f * s)
        primaryBodyPath.lineTo(30.2f * s, 76.5f * s)
        primaryBodyPath.lineTo(30.5f * s, 27.0f * s)
        primaryBodyPath.close()
        canvas.drawPath(primaryBodyPath, primaryBodyPaint)

        // Quasi-Sponsor Two-Tone Hood & Quarter-Panel Wedges
        secondaryPanelPath.reset()
        secondaryPanelPath.moveTo(35.5f * s, 18.0f * s)
        secondaryPanelPath.lineTo(64.5f * s, 18.0f * s)
        secondaryPanelPath.lineTo(61.0f * s, 34.5f * s)
        secondaryPanelPath.lineTo(39.0f * s, 34.5f * s)
        secondaryPanelPath.close()
        canvas.drawPath(secondaryPanelPath, secondaryBodyPaint)

        // Side skirt sponsor flashes
        scratchRect.set(30.6f * s, 30.0f * s, 34.2f * s, 74.0f * s)
        canvas.drawRect(scratchRect, accentPaint)
        scratchRect.set(65.8f * s, 30.0f * s, 69.4f * s, 74.0f * s)
        canvas.drawRect(scratchRect, accentPaint)

        // Outer body outline
        canvas.drawPath(primaryBodyPath, bodyOutlinePaint)

        // Front windshield with tear-off & window net bars
        canopyPath.reset()
        canopyPath.moveTo(36.0f * s, 35.5f * s)
        canopyPath.quadTo(50f * s, 33.2f * s, 64.0f * s, 35.5f * s)
        canopyPath.lineTo(61.5f * s, 44.5f * s)
        canopyPath.lineTo(38.5f * s, 44.5f * s)
        canopyPath.close()
        canvas.drawPath(canopyPath, glassPaint)
        glassHighlightPaint.strokeWidth = (1.2f * s).coerceAtLeast(0.8f)
        canvas.drawLine(39f * s, 36.8f * s, 61f * s, 36.8f * s, glassHighlightPaint)

        // Rear window with aero strakes
        canopyPath.reset()
        canopyPath.moveTo(39.0f * s, 63.0f * s)
        canopyPath.lineTo(61.0f * s, 63.0f * s)
        canopyPath.lineTo(63.0f * s, 72.5f * s)
        canopyPath.lineTo(37.0f * s, 72.5f * s)
        canopyPath.close()
        canvas.drawPath(canopyPath, glassPaint)

        // Rear Ducktail Stock Spoiler Blade
        scratchRect.set(33.5f * s, 79.8f * s, 66.5f * s, 83.2f * s)
        canvas.drawRoundRect(scratchRect, 1.4f * s, 1.4f * s, carbonPaint)
        accentStrokePaint.strokeWidth = (1.5f * s).coerceAtLeast(1f)
        canvas.drawLine(34.5f * s, 81.5f * s, 65.5f * s, 81.5f * s, accentStrokePaint)

        // Headlight lenses
        if (headlightsOn) {
            lampLensPaint.color = headlightTemp.noseCoreArgb
            scratchRect.set(34.0f * s, 17.5f * s, 41.0f * s, 20.0f * s)
            canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, lampLensPaint)
            scratchRect.set(59.0f * s, 17.5f * s, 66.0f * s, 20.0f * s)
            canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, lampLensPaint)
        }

        if (isBraking) {
            drawRearBrakeTailbarsLocked(canvas, s, 35.0f, 65.0f, 82.8f)
        }
    }

    private fun drawEndurancePrototypeLocked(
        canvas: Canvas,
        s: Float,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        isBraking: Boolean
    ) {
        // Drop shadow
        scratchRect.set(27f * s, 15f * s, 73f * s, 88f * s)
        canvas.drawRoundRect(scratchRect, 12f * s, 12f * s, shadowPaint)

        // Front splitter carbon undertray
        scratchRect.set(31.5f * s, 16.0f * s, 68.5f * s, 22.5f * s)
        canvas.drawRoundRect(scratchRect, 3.0f * s, 3.0f * s, carbonPaint)

        // LMP Hypercar Wide Fenders & Sculpted Side Channels
        primaryBodyPath.reset()
        // Left front fender pontoon
        primaryBodyPath.moveTo(31.5f * s, 18.5f * s)
        primaryBodyPath.quadTo(37.5f * s, 15.2f * s, 43.0f * s, 19.5f * s)
        primaryBodyPath.lineTo(45.5f * s, 22.5f * s)
        primaryBodyPath.lineTo(54.5f * s, 22.5f * s)
        // Right front fender pontoon
        primaryBodyPath.lineTo(57.0f * s, 19.5f * s)
        primaryBodyPath.quadTo(62.5f * s, 15.2f * s, 68.5f * s, 18.5f * s)
        primaryBodyPath.lineTo(70.5f * s, 33.0f * s)
        primaryBodyPath.lineTo(68.2f * s, 46.0f * s)
        primaryBodyPath.lineTo(70.5f * s, 61.0f * s)
        primaryBodyPath.lineTo(69.2f * s, 82.5f * s)
        primaryBodyPath.lineTo(30.8f * s, 82.5f * s)
        primaryBodyPath.lineTo(29.5f * s, 61.0f * s)
        primaryBodyPath.lineTo(31.8f * s, 46.0f * s)
        primaryBodyPath.lineTo(29.5f * s, 33.0f * s)
        primaryBodyPath.close()
        canvas.drawPath(primaryBodyPath, primaryBodyPaint)

        // Center Heritage Livery Spine
        secondaryPanelPath.reset()
        secondaryPanelPath.moveTo(44.5f * s, 20.5f * s)
        secondaryPanelPath.lineTo(55.5f * s, 20.5f * s)
        secondaryPanelPath.lineTo(57.5f * s, 81.5f * s)
        secondaryPanelPath.lineTo(42.5f * s, 81.5f * s)
        secondaryPanelPath.close()
        canvas.drawPath(secondaryPanelPath, secondaryBodyPaint)

        // Fender louver cutouts (carbon wheel arch vents)
        scratchRect.set(33.2f * s, 23.5f * s, 39.2f * s, 31.5f * s)
        canvas.drawRoundRect(scratchRect, 1.5f * s, 1.5f * s, carbonPaint)
        scratchRect.set(60.8f * s, 23.5f * s, 66.8f * s, 31.5f * s)
        canvas.drawRoundRect(scratchRect, 1.5f * s, 1.5f * s, carbonPaint)

        canvas.drawPath(primaryBodyPath, bodyOutlinePaint)

        // Teardrop LMP Canopy Dome
        canopyPath.reset()
        canopyPath.moveTo(50f * s, 38.0f * s)
        canopyPath.cubicTo(59.5f * s, 38.0f, 60.5f * s, 55.0f * s, 50f * s, 64.0f * s)
        canopyPath.cubicTo(39.5f * s, 55.0f * s, 40.5f * s, 38.0f * s, 50f * s, 38.0f * s)
        canopyPath.close()
        canvas.drawPath(canopyPath, glassPaint)
        canvas.drawPath(canopyPath, bodyOutlinePaint)

        // Shark Fin Stabilizer Spine
        scratchRect.set(48.8f * s, 61.5f * s, 51.2f * s, 82.0f * s)
        canvas.drawRect(scratchRect, accentPaint)

        // Full-Width Endurance Rear Wing
        scratchRect.set(30.5f * s, 80.2f * s, 69.5f * s, 84.5f * s)
        canvas.drawRoundRect(scratchRect, 1.5f * s, 1.5f * s, carbonPaint)
        accentStrokePaint.strokeWidth = (1.6f * s).coerceAtLeast(1f)
        canvas.drawLine(32f * s, 82.3f * s, 68f * s, 82.3f * s, accentStrokePaint)

        // Multi-LED Endurance Headlight Pods
        if (headlightsOn) {
            lampLensPaint.color = headlightTemp.noseCoreArgb
            scratchRect.set(33.5f * s, 18.2f * s, 40.0f * s, 21.2f * s)
            canvas.drawRoundRect(scratchRect, 1.4f * s, 1.4f * s, lampLensPaint)
            scratchRect.set(60.0f * s, 18.2f * s, 66.5f * s, 21.2f * s)
            canvas.drawRoundRect(scratchRect, 1.4f * s, 1.4f * s, lampLensPaint)
        }

        if (isBraking) {
            drawRearBrakeTailbarsLocked(canvas, s, 32.5f, 67.5f, 83.8f)
        }
    }

    private fun drawRallyStageCarLocked(
        canvas: Canvas,
        s: Float,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        isBraking: Boolean
    ) {
        // Drop shadow
        scratchRect.set(27f * s, 17f * s, 73f * s, 86f * s)
        canvas.drawRoundRect(scratchRect, 11f * s, 11f * s, shadowPaint)

        // Widebody Rally Hatch/Coupe with Box Flares
        primaryBodyPath.reset()
        primaryBodyPath.moveTo(35.0f * s, 19.5f * s)
        primaryBodyPath.quadTo(50f * s, 16.5f * s, 65.0f * s, 19.5f * s)
        // Front box-flare fenders
        primaryBodyPath.lineTo(70.5f * s, 26.5f * s)
        primaryBodyPath.lineTo(70.5f * s, 39.0f * s)
        primaryBodyPath.lineTo(68.2f * s, 43.0f * s)
        primaryBodyPath.lineTo(68.2f * s, 58.0f * s)
        // Rear box-flare fenders
        primaryBodyPath.lineTo(71.0f * s, 62.0f * s)
        primaryBodyPath.lineTo(71.0f * s, 76.5f * s)
        primaryBodyPath.lineTo(66.5f * s, 82.5f * s)
        primaryBodyPath.lineTo(33.5f * s, 82.5f * s)
        primaryBodyPath.lineTo(29.0f * s, 76.5f * s)
        primaryBodyPath.lineTo(29.0f * s, 62.0f * s)
        primaryBodyPath.lineTo(31.8f * s, 58.0f * s)
        primaryBodyPath.lineTo(31.8f * s, 43.0f * s)
        primaryBodyPath.lineTo(29.5f * s, 39.0f * s)
        primaryBodyPath.lineTo(29.5f * s, 26.5f * s)
        primaryBodyPath.close()
        canvas.drawPath(primaryBodyPath, primaryBodyPaint)

        // Diagonal Rally Stage Graphics across hood & fenders
        secondaryPanelPath.reset()
        secondaryPanelPath.moveTo(31.0f * s, 26.0f * s)
        secondaryPanelPath.lineTo(44.5f * s, 19.5f * s)
        secondaryPanelPath.lineTo(69.5f * s, 31.0f * s)
        secondaryPanelPath.lineTo(69.5f * s, 38.0f * s)
        secondaryPanelPath.lineTo(31.0f * s, 33.5f * s)
        secondaryPanelPath.close()
        canvas.drawPath(secondaryPanelPath, secondaryBodyPaint)

        // Gold/Accent mudflap tabs peeking at rear corners
        scratchRect.set(28.0f * s, 76.0f * s, 31.2f * s, 79.8f * s)
        canvas.drawRect(scratchRect, accentPaint)
        scratchRect.set(68.8f * s, 76.0f * s, 72.0f * s, 79.8f * s)
        canvas.drawRect(scratchRect, accentPaint)

        canvas.drawPath(primaryBodyPath, bodyOutlinePaint)

        // Windshield
        canopyPath.reset()
        canopyPath.moveTo(35.8f * s, 35.5f * s)
        canopyPath.quadTo(50f * s, 33.0f * s, 64.2f * s, 35.5f * s)
        canopyPath.lineTo(61.5f * s, 45.0f * s)
        canopyPath.lineTo(38.5f * s, 45.0f * s)
        canopyPath.close()
        canvas.drawPath(canopyPath, glassPaint)

        // Roof air scoop
        scratchRect.set(47.2f * s, 45.5f * s, 52.8f * s, 50.0f * s)
        canvas.drawRoundRect(scratchRect, 1.5f * s, 1.5f * s, accentPaint)

        // Rear hatch glass
        scratchRect.set(38.5f * s, 62.5f * s, 61.5f * s, 71.0f * s)
        canvas.drawRoundRect(scratchRect, 2.5f * s, 2.5f * s, glassPaint)

        // Bi-Plane WRC Rear Box Wing
        scratchRect.set(31.5f * s, 76.5f * s, 68.5f * s, 82.2f * s)
        canvas.drawRoundRect(scratchRect, 2.0f * s, 2.0f * s, secondaryBodyPaint)
        canvas.drawRoundRect(scratchRect, 2.0f * s, 2.0f * s, bodyOutlinePaint)
        scratchRect.set(34.0f * s, 78.2f * s, 66.0f * s, 80.2f * s)
        canvas.drawRect(scratchRect, accentPaint)

        // Quad Hood Rally Light Pod Bar (always mounted; illuminated at night)
        scratchRect.set(39.0f * s, 20.2f * s, 61.0f * s, 24.4f * s)
        canvas.drawRoundRect(scratchRect, 2.0f * s, 2.0f * s, carbonPaint)
        val podLensColor = if (headlightsOn) headlightTemp.noseCoreArgb else Color.rgb(148, 163, 184)
        lampLensPaint.color = podLensColor
        val podXs = floatArrayOf(42.0f, 47.3f, 52.7f, 58.0f)
        for (px in podXs) {
            canvas.drawCircle(px * s, 22.3f * s, 1.75f * s, lampLensPaint)
        }

        if (headlightsOn) {
            scratchRect.set(33.0f * s, 19.2f * s, 38.0f * s, 21.8f * s)
            canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, lampLensPaint)
            scratchRect.set(62.0f * s, 19.2f * s, 67.0f * s, 21.8f * s)
            canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, lampLensPaint)
        }

        if (isBraking) {
            drawRearBrakeTailbarsLocked(canvas, s, 33.5f, 66.5f, 82.0f)
        }
    }

    private fun drawGpBikeLocked(
        canvas: Canvas,
        s: Float,
        primaryArgb: Int,
        secondaryArgb: Int,
        accentArgb: Int,
        headlightsOn: Boolean,
        headlightTemp: HeadlightTemp,
        isBraking: Boolean
    ) {
        // Narrow GP Bike Drop Shadow
        scratchRect.set(38.0f * s, 14.0f * s, 62.0f * s, 86.0f * s)
        canvas.drawRoundRect(scratchRect, 10f * s, 10f * s, shadowPaint)

        // Front & Rear GP Slick Tires
        drawWheelLocked(canvas, 46.2f * s, 12.5f * s, 53.8f * s, 27.5f * s, 3.8f * s)
        drawWheelLocked(canvas, 45.2f * s, 68.5f * s, 54.8f * s, 84.5f * s, 4.2f * s)

        // Carbon Aero Winglets protruding from front fairing
        wingPath.reset()
        wingPath.moveTo(37.5f * s, 33.5f * s)
        wingPath.lineTo(62.5f * s, 33.5f * s)
        wingPath.lineTo(60.5f * s, 37.5f * s)
        wingPath.lineTo(39.5f * s, 37.5f * s)
        wingPath.close()
        canvas.drawPath(wingPath, carbonPaint)
        canvas.drawPath(wingPath, bodyOutlinePaint)

        // Sleek MotoGP Fairing, Fuel Tank & Tail Section
        primaryBodyPath.reset()
        primaryBodyPath.moveTo(50f * s, 19.5f * s)
        primaryBodyPath.lineTo(57.8f * s, 31.0f * s)
        primaryBodyPath.lineTo(59.0f * s, 47.0f * s)
        primaryBodyPath.lineTo(55.5f * s, 64.0f * s)
        primaryBodyPath.lineTo(53.0f * s, 79.5f * s)
        primaryBodyPath.lineTo(47.0f * s, 79.5f * s)
        primaryBodyPath.lineTo(44.5f * s, 64.0f * s)
        primaryBodyPath.lineTo(41.0f * s, 47.0f * s)
        primaryBodyPath.lineTo(42.2f * s, 31.0f * s)
        primaryBodyPath.close()
        canvas.drawPath(primaryBodyPath, primaryBodyPaint)

        // Secondary Side Fairing & Tail Inserts
        secondaryPanelPath.reset()
        secondaryPanelPath.moveTo(42.8f * s, 36.0f * s)
        secondaryPanelPath.lineTo(57.2f * s, 36.0f * s)
        secondaryPanelPath.lineTo(55.8f * s, 56.0f * s)
        secondaryPanelPath.lineTo(44.2f * s, 56.0f * s)
        secondaryPanelPath.close()
        canvas.drawPath(secondaryPanelPath, secondaryBodyPaint)

        canvas.drawPath(primaryBodyPath, bodyOutlinePaint)

        // Clip-on handlebars & front brake lever guards
        suspensionPaint.strokeWidth = (1.8f * s).coerceAtLeast(1.1f)
        canvas.drawLine(38.5f * s, 36.5f * s, 45.0f * s, 34.5f * s, suspensionPaint)
        canvas.drawLine(61.5f * s, 36.5f * s, 55.0f * s, 34.5f * s, suspensionPaint)

        // Bubble Windscreen
        canopyPath.reset()
        canopyPath.moveTo(50f * s, 25.0f * s)
        canopyPath.quadTo(55.5f * s, 28.0f * s, 54.5f * s, 37.0f * s)
        canopyPath.lineTo(45.5f * s, 37.0f * s)
        canopyPath.quadTo(44.5f * s, 28.0f * s, 50f * s, 25.0f * s)
        canopyPath.close()
        canvas.drawPath(canopyPath, glassPaint)

        // Tucked Rider Leathers + Aero Hump + Helmet
        scratchRect.set(42.8f * s, 44.5f * s, 57.2f * s, 64.5f * s)
        canvas.drawRoundRect(scratchRect, 6.5f * s, 6.5f * s, secondaryBodyPaint)
        canvas.drawRoundRect(scratchRect, 6.5f * s, 6.5f * s, bodyOutlinePaint)

        // Rider Shoulder Pads & Aero Hump in Accent Color
        scratchRect.set(43.2f * s, 46.5f * s, 46.2f * s, 53.5f * s)
        canvas.drawRoundRect(scratchRect, 2.0f * s, 2.0f * s, accentPaint)
        scratchRect.set(53.8f * s, 46.5f * s, 56.8f * s, 53.5f * s)
        canvas.drawRoundRect(scratchRect, 2.0f * s, 2.0f * s, accentPaint)
        scratchRect.set(47.2f * s, 53.5f * s, 52.8f * s, 63.0f * s)
        canvas.drawRoundRect(scratchRect, 2.5f * s, 2.5f * s, accentPaint)

        // Tucked Rider Helmet behind bubble screen
        helmetPaint.color = accentArgb
        canvas.drawCircle(50f * s, 44.5f * s, 4.4f * s, helmetPaint)
        canvas.drawCircle(50f * s, 44.5f * s, 4.4f * s, bodyOutlinePaint)
        scratchRect.set(46.6f * s, 40.8f * s, 53.4f * s, 44.2f * s)
        canvas.drawArc(scratchRect, 190f, 160f, true, helmetVisorPaint)

        if (headlightsOn) {
            lampLensPaint.color = headlightTemp.noseCoreArgb
            scratchRect.set(47.0f * s, 20.5f * s, 53.0f * s, 23.0f * s)
            canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, lampLensPaint)
        }

        if (isBraking) {
            drawRearBrakeTailbarsLocked(canvas, s, 47.0f, 53.0f, 79.8f)
        }
    }

    private fun drawWheelLocked(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        cornerRadius: Float
    ) {
        scratchRect.set(left, top, right, bottom)
        canvas.drawRoundRect(scratchRect, cornerRadius, cornerRadius, tirePaint)
        canvas.drawRoundRect(scratchRect, cornerRadius, cornerRadius, tireTreadStrokePaint)
    }

    private fun drawRearBrakeTailbarsLocked(
        canvas: Canvas,
        s: Float,
        leftX: Float,
        rightX: Float,
        y: Float
    ) {
        brakeGlowPaint.color = Color.argb(230, 255, 30, 56)
        scratchRect.set(leftX * s, (y - 1.2f) * s, (leftX + 7.5f).coerceAtMost(rightX) * s, (y + 1.4f) * s)
        canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, brakeGlowPaint)
        if (rightX - leftX > 10f) {
            scratchRect.set((rightX - 7.5f) * s, (y - 1.2f) * s, rightX * s, (y + 1.4f) * s)
            canvas.drawRoundRect(scratchRect, 1.2f * s, 1.2f * s, brakeGlowPaint)
        }
    }

    private fun drawCarNumberLocked(
        canvas: Canvas,
        s: Float,
        carNumber: String,
        centerY: Float,
        scaleMultiplier: Float,
        accentArgb: Int,
        showRoundel: Boolean
    ) {
        val textSizePx = (10.5f * scaleMultiplier * s).coerceAtLeast(7.5f)
        numberFillPaint.textSize = textSizePx
        numberOutlinePaint.textSize = textSizePx
        numberOutlinePaint.strokeWidth = (2.8f * scaleMultiplier * s).coerceAtLeast(1.8f)

        if (showRoundel) {
            val halfW = (if (carNumber.length >= 2) 9.2f else 7.4f) * scaleMultiplier * s
            val halfH = 6.6f * scaleMultiplier * s
            numberRoundelRect.set(
                50f * s - halfW,
                centerY - halfH,
                50f * s + halfW,
                centerY + halfH
            )
            canvas.drawRoundRect(numberRoundelRect, 3.0f * s, 3.0f * s, numberRoundelFillPaint)
            numberRoundelStrokePaint.color = accentArgb
            numberRoundelStrokePaint.strokeWidth = (1.25f * s).coerceAtLeast(0.9f)
            canvas.drawRoundRect(numberRoundelRect, 3.0f * s, 3.0f * s, numberRoundelStrokePaint)
        }

        val metrics = numberFillPaint.fontMetrics
        val baselineY = centerY - (metrics.ascent + metrics.descent) * 0.5f
        canvas.drawText(carNumber, 50f * s, baselineY, numberOutlinePaint)
        canvas.drawText(carNumber, 50f * s, baselineY, numberFillPaint)
    }

    private fun drawFiaRainLightLocked(
        canvas: Canvas,
        sizePx: Int,
        s: Float,
        rainLightY: Float,
        rainLightState: RainLightRenderState
    ) {
        // Outer halo when active (1.5 Hz wet pulse or 4.0 Hz bogey/ghost-tail strobe)
        if (rainLightState.mode != RainLightMode.OFF && rainLightState.intensityBucket > 0) {
            val shader = ensureRainHaloShaderLocked(
                sizePx = sizePx,
                centerY = rainLightY,
                bucket = rainLightState.intensityBucket
            )
            if (shader != null) {
                rainLightHaloPaint.shader = shader
                val norm = rainLightState.normalizedIntensity
                val haloRadius = (6.0f + norm * 8.5f) * s
                canvas.drawCircle(50f * s, rainLightY, haloRadius, rainLightHaloPaint)
            }
        }

        // Rectangular FIA Rear Rain Light Housing
        rainLightRect.set(47.2f * s, rainLightY - 1.9f * s, 52.8f * s, rainLightY + 1.9f * s)
        canvas.drawRoundRect(rainLightRect, 1.0f * s, 1.0f * s, rainLightHousingPaint)

        if (rainLightState.mode != RainLightMode.OFF && rainLightState.intensityBucket > 0) {
            val norm = rainLightState.normalizedIntensity
            val coreAlpha = (135 + (norm * 120f).roundToInt()).coerceIn(0, 255)
            rainLightCorePaint.color = Color.argb(coreAlpha, 255, 36, 64)
            rainLightRect.inset(0.55f * s, 0.45f * s)
            canvas.drawRoundRect(rainLightRect, 0.8f * s, 0.8f * s, rainLightCorePaint)

            // Crisp white-hot center LED cluster on high intensity buckets
            if (rainLightState.intensityBucket >= 5) {
                rainLightCorePaint.color = Color.argb(
                    ((norm - 0.5f) * 2f * 235f).roundToInt().coerceIn(0, 235),
                    255,
                    228,
                    232
                )
                canvas.drawCircle(50f * s, rainLightY, 1.05f * s, rainLightCorePaint)
            }
        }
    }
}
