package com.example.overlays

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.example.state.ActiveThreatUiState
import com.example.state.AmbientWeatherSnapshot
import com.example.state.MysteryAnimationFrame
import com.example.state.RadarBandDashboardState
import com.example.state.RoadAlert
import com.example.state.UnidenAlert
import kotlin.math.roundToInt

/**
 * Ephemeral render-time state for the 1977 "Bandit" T-top fastback coupe map avatar override.
 * Never persisted into [com.example.state.VehicleProfile], Garage pickers, or Performance records.
 */
data class BanditAvatarRenderState(
    val isOverrideActive: Boolean = false,
    val tTopsOpen: Boolean = false,
    val alertFlashPhase: Int = FLASH_PHASE_OFF
) {
    companion object {
        val INACTIVE = BanditAvatarRenderState()
        const val T_TOP_OPEN_MIN_TEMP_F: Double = 56.0
        const val FLASH_PHASE_OFF: Int = 0
        const val FLASH_PHASE_LEFT: Int = 1
        const val FLASH_PHASE_RIGHT: Int = 2
        const val PREVIEW_FLASH_HALF_CYCLE_MS: Long = 200L

        /**
         * Returns true when live ambient weather from [com.example.service.AmbientWeatherRepository]
         * is strictly above 56°F and dry (no precipitation).
         * Returns false when `<= 56°F`, raining/precipitating, or weather data is unavailable.
         */
        fun isBanditTTopWeatherFavorable(weather: AmbientWeatherSnapshot?): Boolean {
            if (weather == null) return false
            if (weather.isPrecipitating) return false
            return weather.temperatureF.isFinite() && weather.temperatureF > T_TOP_OPEN_MIN_TEMP_F
        }

        fun needsAlertFlashTicker(
            banditModeEnabled: Boolean,
            banditCarAvatarEnabled: Boolean,
            banditAlertFlashesEnabled: Boolean,
            hasLiveBogeyOrPoliceAlert: Boolean,
            alertFlashesAllowed: Boolean = true
        ): Boolean {
            return banditModeEnabled &&
                banditCarAvatarEnabled &&
                banditAlertFlashesEnabled &&
                alertFlashesAllowed &&
                hasLiveBogeyOrPoliceAlert
        }

        fun resolve(
            banditModeEnabled: Boolean,
            banditCarAvatarEnabled: Boolean,
            banditAlertFlashesEnabled: Boolean,
            weather: AmbientWeatherSnapshot?,
            hasLiveBogeyOrPoliceAlert: Boolean,
            rawPhaseTick: Int = 0,
            alertFlashesAllowed: Boolean = true,
            tTopsOpenOverride: Boolean? = null,
            ignoreCarAvatarToggle: Boolean = false,
            forceAlertFlashesAllowed: Boolean = false
        ): BanditAvatarRenderState {
            if (!banditModeEnabled || (!banditCarAvatarEnabled && !ignoreCarAvatarToggle)) {
                return INACTIVE
            }
            val tTopsOpen = tTopsOpenOverride ?: isBanditTTopWeatherFavorable(weather)
            val effectiveAlertFlashesAllowed = alertFlashesAllowed || forceAlertFlashesAllowed
            val effectiveAlertFlashesEnabled = banditAlertFlashesEnabled || forceAlertFlashesAllowed
            val flashPhase = if (
                effectiveAlertFlashesEnabled &&
                effectiveAlertFlashesAllowed &&
                hasLiveBogeyOrPoliceAlert
            ) {
                val normalizedTick = ((rawPhaseTick % MysteryAnimationFrame.PHASE_STEP_COUNT) +
                    MysteryAnimationFrame.PHASE_STEP_COUNT) % MysteryAnimationFrame.PHASE_STEP_COUNT
                if (normalizedTick % 2 == 0) FLASH_PHASE_LEFT else FLASH_PHASE_RIGHT
            } else {
                FLASH_PHASE_OFF
            }
            return BanditAvatarRenderState(
                isOverrideActive = true,
                tTopsOpen = tTopsOpen,
                alertFlashPhase = flashPhase
            )
        }

        fun hasActiveBogeyOrPoliceAlert(
            activeRadarAlert: UnidenAlert?,
            bandDashboard: RadarBandDashboardState?,
            sabreAlerts: List<RoadAlert>,
            activeThreatUiState: ActiveThreatUiState? = null
        ): Boolean = MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
            activeRadarAlert = activeRadarAlert,
            bandDashboard = bandDashboard,
            sabreAlerts = sabreAlerts,
            activeThreatUiState = activeThreatUiState
        )
    }
}

/**
 * Pure vector Canvas renderer for the ephemeral 1977 "Bandit" fastback T-top muscle coupe.
 *
 * Uses pre-allocated [Paint], [Path], and [RectF] objects inside a synchronized render lock
 * so zero `.png`/`.webp` raster assets are bundled and zero per-frame allocations occur in `draw()`.
 */
internal object BanditVehicleAvatarRenderer {

    private val renderLock = Any()

    // Core color tokens
    private const val GLOSS_BLACK_BASE = 0xFF0B0B0E.toInt()
    private const val GLOSS_BLACK_SHADOW = 0xFF050507.toInt()
    private const val GLOSS_BLACK_MID = 0xFF14151B.toInt()
    private const val GLOSS_BLACK_HIGHLIGHT = 0xFF272934.toInt()
    private const val METALLIC_GOLD = 0xFFD4AF37.toInt()
    private const val WARM_AMBER_GOLD = 0xFFF59E0B.toInt()
    private const val BRIGHT_GOLD_HIGHLIGHT = 0xFFFDE68A.toInt()
    private const val CABIN_BLACK_FLOOR = 0xFF08090C.toInt()
    private const val CABIN_SEAT_BOLSTER = 0xFF16181F.toInt()
    private const val CABIN_SEAT_CENTER = 0xFF0F1117.toInt()
    private const val SMOKED_GLASS_DARK = 0xFF111824.toInt()
    private const val SMOKED_GLASS_TINT = 0xFF1E293B.toInt()
    private const val TAILLIGHT_CRIMSON = 0xFFFF2A4B.toInt()
    private const val TAILLIGHT_GLOW = 0xB8EF4444.toInt()
    private const val CB_AMBER_CORE = 0xFFFFB800.toInt()
    private const val CB_AMBER_GLOW = 0xCCFF9500.toInt()

    // Pre-allocated Paths (reset & populated inside synchronized renderLock)
    private val bodyPath = Path()
    private val innerPinstripePath = Path()
    private val leftBeamPath = Path()
    private val rightBeamPath = Path()
    private val leftMirrorPath = Path()
    private val rightMirrorPath = Path()
    private val phoenixOuterWingPath = Path()
    private val phoenixInnerWingPath = Path()
    private val phoenixBodyCrestPath = Path()
    private val windshieldPath = Path()
    private val rearFastbackGlassPath = Path()
    private val leftTTopPanelPath = Path()
    private val rightTTopPanelPath = Path()
    private val rearLouversPath = Path()

    // Pre-allocated RectFs
    private val tempRect = RectF()
    private val shakerBaseRect = RectF()
    private val shakerInnerRect = RectF()
    private val tBarSpineRect = RectF()
    private val cabinBayRect = RectF()
    private val leftSeatRect = RectF()
    private val rightSeatRect = RectF()
    private val spoilerRect = RectF()
    private val taillightBarRect = RectF()

    // Pre-allocated Paints
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val darkShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val rimHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val bodyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val solidFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val goldPinstripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = METALLIC_GOLD
    }
    private val subtleGoldAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val phoenixWingFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val phoenixInnerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val phoenixStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strobeBeamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val lightStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    // Cached shader size tracker to avoid recreating gradients when size is unchanged
    private var cachedShaderSize: Int = -1
    private var cachedNormalAuraShader: RadialGradient? = null
    private var cachedDrAuraShader: RadialGradient? = null
    private var cachedBodyFillShader: LinearGradient? = null
    private var cachedPhoenixOuterShader: LinearGradient? = null
    private var cachedNightBeamShader: LinearGradient? = null
    private var cachedStrobeBeamShader: LinearGradient? = null
    private var cachedWindshieldShader: LinearGradient? = null
    private var cachedRearGlassShader: LinearGradient? = null

    private fun ensureShadersForSize(size: Int, w: Float, h: Float, cx: Float) {
        if (cachedShaderSize == size) return
        cachedShaderSize = size

        cachedNormalAuraShader = RadialGradient(
            cx, h * 0.53f, w * 0.46f,
            intArrayOf(
                Color.argb(115, 212, 175, 55),
                Color.argb(48, 245, 158, 11),
                Color.argb(0, 212, 175, 55)
            ),
            floatArrayOf(0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedDrAuraShader = RadialGradient(
            cx, h * 0.53f, w * 0.45f,
            intArrayOf(
                Color.argb(65, 148, 163, 184),
                Color.argb(30, 245, 158, 11),
                Color.argb(0, 148, 163, 184)
            ),
            floatArrayOf(0.45f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedBodyFillShader = LinearGradient(
            w * 0.22f, h * 0.50f,
            w * 0.78f, h * 0.50f,
            intArrayOf(
                GLOSS_BLACK_SHADOW,
                GLOSS_BLACK_MID,
                GLOSS_BLACK_HIGHLIGHT,
                GLOSS_BLACK_BASE,
                GLOSS_BLACK_SHADOW
            ),
            floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedPhoenixOuterShader = LinearGradient(
            w * 0.31f, h * 0.27f,
            w * 0.69f, h * 0.27f,
            intArrayOf(
                WARM_AMBER_GOLD,
                METALLIC_GOLD,
                BRIGHT_GOLD_HIGHLIGHT,
                METALLIC_GOLD,
                WARM_AMBER_GOLD
            ),
            floatArrayOf(0f, 0.24f, 0.50f, 0.76f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedNightBeamShader = LinearGradient(
            cx, h * 0.175f,
            cx, h * 0.015f,
            intArrayOf(
                Color.argb(235, 255, 248, 220),
                Color.argb(145, 253, 224, 138),
                Color.argb(0, 245, 158, 11)
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedStrobeBeamShader = LinearGradient(
            cx, h * 0.175f,
            cx, h * 0.01f,
            intArrayOf(
                Color.argb(252, 255, 255, 245),
                Color.argb(190, 253, 224, 71),
                Color.argb(0, 245, 158, 11)
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedWindshieldShader = LinearGradient(
            cx, h * 0.39f,
            cx, h * 0.50f,
            intArrayOf(
                Color.rgb(34, 46, 66),
                Color.rgb(14, 20, 32),
                Color.rgb(22, 30, 46)
            ),
            floatArrayOf(0f, 0.50f, 1f),
            Shader.TileMode.CLAMP
        )
        cachedRearGlassShader = LinearGradient(
            cx, h * 0.67f,
            cx, h * 0.81f,
            intArrayOf(
                Color.rgb(20, 28, 42),
                Color.rgb(10, 14, 22),
                Color.rgb(24, 32, 48)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    fun drawBanditTTopCoupe(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        banditState: BanditAvatarRenderState,
        isDeadReckoning: Boolean,
        tTopsOpenOverride: Boolean? = null,
        alertFlashPhaseOverride: Int? = null
    ) = synchronized(renderLock) {
        ensureShadersForSize(size, w, h, cx)

        val effectiveFlashPhase = alertFlashPhaseOverride ?: banditState.alertFlashPhase
        val effectiveTTopsOpen = tTopsOpenOverride ?: banditState.tTopsOpen
        val leftStrobeOn = effectiveFlashPhase == BanditAvatarRenderState.FLASH_PHASE_LEFT
        val rightStrobeOn = effectiveFlashPhase == BanditAvatarRenderState.FLASH_PHASE_RIGHT

        // 1. Forward headlight projection beams (Night mode warm/white cones + alternating bogey high-beam strobes)
        if (headlightsOn || leftStrobeOn || rightStrobeOn) {
            drawForwardHeadlightCones(
                canvas = canvas,
                w = w,
                h = h,
                headlightsOn = headlightsOn,
                leftStrobeOn = leftStrobeOn,
                rightStrobeOn = rightStrobeOn
            )
        }

        // 2. Sculpted 1977 fastback muscle coupe silhouette (split beak nose, coke-bottle waist, flared rear quarters)
        buildBanditBodyPath(w, h)

        // 3. Outer gold-tinted map visibility aura + dark drop shadow + metallic gold rim halo
        auraPaint.shader = if (isDeadReckoning) cachedDrAuraShader else cachedNormalAuraShader
        tempRect.set(w * 0.14f, h * 0.11f, w * 0.86f, h * 0.96f)
        canvas.drawOval(tempRect, auraPaint)

        darkShadowPaint.color = Color.argb(if (isDeadReckoning) 140 else 185, 4, 8, 18)
        darkShadowPaint.strokeWidth = (size * 0.084f).coerceAtLeast(4.2f)
        canvas.drawPath(bodyPath, darkShadowPaint)

        rimHaloPaint.color = if (isDeadReckoning) {
            Color.argb(150, 212, 175, 55)
        } else {
            METALLIC_GOLD
        }
        rimHaloPaint.strokeWidth = (size * 0.042f).coerceAtLeast(2.4f)
        canvas.drawPath(bodyPath, rimHaloPaint)

        // 4. Gloss-black aerodynamic bullet side mirrors with gold accent trim
        drawBulletMirrors(canvas, w, h, size)

        // 5. Deep gloss-black (#0B0B0E) body fill
        bodyFillPaint.color = GLOSS_BLACK_BASE
        bodyFillPaint.shader = cachedBodyFillShader
        canvas.drawPath(bodyPath, bodyFillPaint)

        // 6. Metallic gold (#D4AF37) pinstripe trim along body edges/fenders & wheel-arch flares
        drawGoldBodyPinstripes(canvas, w, h, size)

        // 7. Spread-winged gold/amber rising phoenix hood graphic + center black raised shaker hood scoop
        drawRisingPhoenixAndShakerHood(canvas, w, h, cx, size)

        // 8. Front windshield, T-Top roof bay (Open > 56°F & dry = Open, or preview override vs. Closed smoked glass) & center T-bar spine
        drawCabinTTopsAndGlass(
            canvas = canvas,
            w = w,
            h = h,
            cx = cx,
            size = size,
            tTopsOpen = effectiveTTopsOpen
        )

        // 9. Rear fastback decklid, gold-trimmed ducktail spoiler & crisp red taillight bar
        drawRearDeckSpoilerAndTaillights(canvas, w, h, cx, size)

        // 10. Quad front headlamps + bogey-reactive alternating high-beam / amber CB flashes
        drawFrontQuadHeadlampsAndCbFlashes(
            canvas = canvas,
            w = w,
            h = h,
            cx = cx,
            size = size,
            headlightsOn = headlightsOn,
            leftStrobeOn = leftStrobeOn,
            rightStrobeOn = rightStrobeOn
        )
    }

    private fun buildBanditBodyPath(w: Float, h: Float) {
        val cx = w * 0.5f
        bodyPath.reset()
        // Center pointed split-bumper beak at 12 o'clock
        bodyPath.moveTo(cx, h * 0.135f)
        // Right slanted front fascia & muscular front fender bulge
        bodyPath.lineTo(w * 0.625f, h * 0.155f)
        bodyPath.cubicTo(w * 0.708f, h * 0.172f, w * 0.738f, h * 0.245f, w * 0.735f, h * 0.355f)
        // Coke-bottle door waist pinch
        bodyPath.cubicTo(w * 0.714f, h * 0.445f, w * 0.714f, h * 0.545f, w * 0.742f, h * 0.645f)
        // Flared rear quarter panel haunch
        bodyPath.cubicTo(w * 0.758f, h * 0.735f, w * 0.742f, h * 0.855f, w * 0.688f, h * 0.912f)
        // Kammback ducktail rear tail panel
        bodyPath.quadTo(cx, h * 0.928f, w * 0.312f, h * 0.912f)
        // Left flared rear quarter panel haunch
        bodyPath.cubicTo(w * 0.258f, h * 0.855f, w * 0.242f, h * 0.735f, w * 0.258f, h * 0.645f)
        // Left coke-bottle door waist pinch
        bodyPath.cubicTo(w * 0.286f, h * 0.545f, w * 0.286f, h * 0.445f, w * 0.265f, h * 0.355f)
        // Left muscular front fender bulge & slanted front fascia
        bodyPath.cubicTo(w * 0.262f, h * 0.245f, w * 0.292f, h * 0.172f, w * 0.375f, h * 0.155f)
        bodyPath.close()
    }

    private fun drawForwardHeadlightCones(
        canvas: Canvas,
        w: Float,
        h: Float,
        headlightsOn: Boolean,
        leftStrobeOn: Boolean,
        rightStrobeOn: Boolean
    ) {
        val beamOriginY = h * 0.165f
        val beamTopY = h * 0.015f

        leftBeamPath.reset()
        leftBeamPath.moveTo(w * 0.315f, beamOriginY)
        leftBeamPath.lineTo(w * 0.145f, beamTopY)
        leftBeamPath.lineTo(w * 0.44f, beamTopY)
        leftBeamPath.lineTo(w * 0.415f, beamOriginY - h * 0.008f)
        leftBeamPath.close()

        rightBeamPath.reset()
        rightBeamPath.moveTo(w * 0.685f, beamOriginY)
        rightBeamPath.lineTo(w * 0.855f, beamTopY)
        rightBeamPath.lineTo(w * 0.56f, beamTopY)
        rightBeamPath.lineTo(w * 0.585f, beamOriginY - h * 0.008f)
        rightBeamPath.close()

        if (headlightsOn) {
            beamPaint.shader = cachedNightBeamShader
            canvas.drawPath(leftBeamPath, beamPaint)
            canvas.drawPath(rightBeamPath, beamPaint)
        }

        if (leftStrobeOn) {
            strobeBeamPaint.shader = cachedStrobeBeamShader
            canvas.drawPath(leftBeamPath, strobeBeamPaint)
        }
        if (rightStrobeOn) {
            strobeBeamPaint.shader = cachedStrobeBeamShader
            canvas.drawPath(rightBeamPath, strobeBeamPaint)
        }
    }

    private fun drawBulletMirrors(canvas: Canvas, w: Float, h: Float, size: Int) {
        val mirrorY = h * 0.425f
        val innerX = 0.276f
        val outerX = 0.205f

        leftMirrorPath.reset()
        leftMirrorPath.moveTo(w * innerX, mirrorY)
        leftMirrorPath.lineTo(w * outerX, mirrorY + h * 0.025f)
        leftMirrorPath.lineTo(w * (outerX + 0.014f), mirrorY + h * 0.062f)
        leftMirrorPath.lineTo(w * innerX, mirrorY + h * 0.048f)
        leftMirrorPath.close()

        rightMirrorPath.reset()
        rightMirrorPath.moveTo(w * (1f - innerX), mirrorY)
        rightMirrorPath.lineTo(w * (1f - outerX), mirrorY + h * 0.025f)
        rightMirrorPath.lineTo(w * (1f - outerX - 0.014f), mirrorY + h * 0.062f)
        rightMirrorPath.lineTo(w * (1f - innerX), mirrorY + h * 0.048f)
        rightMirrorPath.close()

        solidFillPaint.color = GLOSS_BLACK_BASE
        canvas.drawPath(leftMirrorPath, solidFillPaint)
        canvas.drawPath(rightMirrorPath, solidFillPaint)

        goldPinstripePaint.strokeWidth = (size * 0.015f).coerceAtLeast(1.1f)
        canvas.drawPath(leftMirrorPath, goldPinstripePaint)
        canvas.drawPath(rightMirrorPath, goldPinstripePaint)
    }

    private fun drawGoldBodyPinstripes(canvas: Canvas, w: Float, h: Float, size: Int) {
        val cx = w * 0.5f
        // Inset metallic gold (#D4AF37) beltline pinstripe following the fenders and hood edge
        innerPinstripePath.reset()
        innerPinstripePath.moveTo(cx, h * 0.155f)
        innerPinstripePath.lineTo(w * 0.605f, h * 0.174f)
        innerPinstripePath.cubicTo(w * 0.678f, h * 0.19f, w * 0.704f, h * 0.255f, w * 0.702f, h * 0.355f)
        innerPinstripePath.cubicTo(w * 0.684f, h * 0.445f, w * 0.684f, h * 0.545f, w * 0.708f, h * 0.645f)
        innerPinstripePath.cubicTo(w * 0.722f, h * 0.73f, w * 0.708f, h * 0.84f, w * 0.662f, h * 0.892f)
        innerPinstripePath.quadTo(cx, h * 0.905f, w * 0.338f, h * 0.892f)
        innerPinstripePath.cubicTo(w * 0.292f, h * 0.84f, w * 0.278f, h * 0.73f, w * 0.292f, h * 0.645f)
        innerPinstripePath.cubicTo(w * 0.316f, h * 0.545f, w * 0.316f, h * 0.445f, w * 0.298f, h * 0.355f)
        innerPinstripePath.cubicTo(w * 0.296f, h * 0.255f, w * 0.322f, h * 0.19f, w * 0.395f, h * 0.174f)
        innerPinstripePath.close()

        goldPinstripePaint.color = METALLIC_GOLD
        goldPinstripePaint.strokeWidth = (size * 0.015f).coerceAtLeast(1.2f)
        canvas.drawPath(innerPinstripePath, goldPinstripePaint)

        // Subtle gold fender flare & split-grille nose accents
        subtleGoldAccentPaint.color = Color.argb(210, 212, 175, 55)
        subtleGoldAccentPaint.strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        // Center nose beak divider
        canvas.drawLine(cx, h * 0.138f, cx, h * 0.185f, subtleGoldAccentPaint)
        // Front wheel-arch gold Accent flares
        canvas.drawLine(w * 0.278f, h * 0.24f, w * 0.274f, h * 0.34f, subtleGoldAccentPaint)
        canvas.drawLine(w * 0.722f, h * 0.24f, w * 0.726f, h * 0.34f, subtleGoldAccentPaint)
        // Rear quarter haunch gold accent sweeps
        canvas.drawLine(w * 0.276f, h * 0.67f, w * 0.285f, h * 0.82f, subtleGoldAccentPaint)
        canvas.drawLine(w * 0.724f, h * 0.67f, w * 0.715f, h * 0.82f, subtleGoldAccentPaint)
    }

    private fun drawRisingPhoenixAndShakerHood(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int
    ) {
        // Bold spread-winged gold/amber rising phoenix hood graphic centered forward of the windshield
        phoenixOuterWingPath.reset()
        // Tail base right ahead of windshield cowl
        phoenixOuterWingPath.moveTo(cx, h * 0.378f)
        phoenixOuterWingPath.lineTo(w * 0.555f, h * 0.365f)
        // Right swept wingtip reaching toward front fender
        phoenixOuterWingPath.cubicTo(w * 0.655f, h * 0.352f, w * 0.692f, h * 0.285f, w * 0.678f, h * 0.205f)
        // Right primary feather notches curving inward toward hood center
        phoenixOuterWingPath.lineTo(w * 0.625f, h * 0.232f)
        phoenixOuterWingPath.lineTo(w * 0.648f, h * 0.195f)
        phoenixOuterWingPath.cubicTo(w * 0.592f, h * 0.205f, w * 0.555f, h * 0.242f, w * 0.532f, h * 0.258f)
        // Phoenix head & flame crest pointing to 12 o'clock
        phoenixOuterWingPath.lineTo(w * 0.518f, h * 0.198f)
        phoenixOuterWingPath.lineTo(cx, h * 0.176f)
        phoenixOuterWingPath.lineTo(w * 0.482f, h * 0.198f)
        phoenixOuterWingPath.lineTo(w * 0.468f, h * 0.258f)
        // Left primary feather notches
        phoenixOuterWingPath.cubicTo(w * 0.445f, h * 0.242f, w * 0.408f, h * 0.205f, w * 0.352f, h * 0.195f)
        phoenixOuterWingPath.lineTo(w * 0.375f, h * 0.232f)
        phoenixOuterWingPath.lineTo(w * 0.322f, h * 0.205f)
        // Left swept wingtip
        phoenixOuterWingPath.cubicTo(w * 0.308f, h * 0.285f, w * 0.345f, h * 0.352f, w * 0.445f, h * 0.365f)
        phoenixOuterWingPath.close()

        phoenixWingFillPaint.shader = cachedPhoenixOuterShader
        canvas.drawPath(phoenixOuterWingPath, phoenixWingFillPaint)

        // Inner layered feather filigree in bright gold highlight
        phoenixInnerWingPath.reset()
        phoenixInnerWingPath.moveTo(cx, h * 0.355f)
        phoenixInnerWingPath.cubicTo(w * 0.585f, h * 0.342f, w * 0.638f, h * 0.292f, w * 0.632f, h * 0.232f)
        phoenixInnerWingPath.cubicTo(w * 0.585f, h * 0.255f, w * 0.548f, h * 0.282f, cx, h * 0.292f)
        phoenixInnerWingPath.cubicTo(w * 0.452f, h * 0.282f, w * 0.415f, h * 0.255f, w * 0.368f, h * 0.232f)
        phoenixInnerWingPath.cubicTo(w * 0.362f, h * 0.292f, w * 0.415f, h * 0.342f, cx, h * 0.355f)
        phoenixInnerWingPath.close()

        phoenixInnerFillPaint.color = Color.argb(215, 253, 230, 138)
        canvas.drawPath(phoenixInnerWingPath, phoenixInnerFillPaint)

        // Crisp metallic gold feather outline & wing rib strokes
        phoenixStrokePaint.color = BRIGHT_GOLD_HIGHLIGHT
        phoenixStrokePaint.strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
        canvas.drawPath(phoenixOuterWingPath, phoenixStrokePaint)

        // Center black raised shaker hood scoop framed inside the phoenix wings
        val scoopHalfW = w * 0.056f
        shakerBaseRect.set(cx - scoopHalfW, h * 0.262f, cx + scoopHalfW, h * 0.352f)
        val scoopCorner = size * 0.022f

        solidFillPaint.color = GLOSS_BLACK_SHADOW
        canvas.drawRoundRect(shakerBaseRect, scoopCorner, scoopCorner, solidFillPaint)

        goldPinstripePaint.color = METALLIC_GOLD
        goldPinstripePaint.strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        canvas.drawRoundRect(shakerBaseRect, scoopCorner, scoopCorner, goldPinstripePaint)

        shakerInnerRect.set(cx - scoopHalfW * 0.62f, h * 0.276f, cx + scoopHalfW * 0.62f, h * 0.336f)
        solidFillPaint.color = Color.rgb(24, 26, 34)
        canvas.drawRoundRect(shakerInnerRect, scoopCorner * 0.6f, scoopCorner * 0.6f, solidFillPaint)
    }

    private fun drawCabinTTopsAndGlass(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        tTopsOpen: Boolean
    ) {
        // 1. Locked dark/black interior cabin base under the roof bay
        cabinBayRect.set(w * 0.325f, h * 0.465f, w * 0.675f, h * 0.685f)
        solidFillPaint.color = CABIN_BLACK_FLOOR
        canvas.drawRoundRect(cabinBayRect, size * 0.03f, size * 0.03f, solidFillPaint)

        // 2. Steeply raked front windshield
        windshieldPath.reset()
        windshieldPath.moveTo(w * 0.332f, h * 0.405f)
        windshieldPath.quadTo(cx, h * 0.376f, w * 0.668f, h * 0.405f)
        windshieldPath.lineTo(w * 0.648f, h * 0.495f)
        windshieldPath.quadTo(cx, h * 0.478f, w * 0.352f, h * 0.495f)
        windshieldPath.close()

        glassFillPaint.shader = cachedWindshieldShader
        canvas.drawPath(windshieldPath, glassFillPaint)

        subtleGoldAccentPaint.color = Color.argb(175, 212, 175, 55)
        subtleGoldAccentPaint.strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        canvas.drawPath(windshieldPath, subtleGoldAccentPaint)

        // 3. Weather-Automated T-Top Roof Bay (> 56°F & dry = Open revealing black cockpit; else closed smoked glass)
        buildLeftAndRightTTopPaths(w, h, cx)

        if (tTopsOpen) {
            // Open T-Tops: reveal locked dark/black high-back bucket seats, center console & gold-spoked wheel
            val seatCorner = size * 0.02f
            leftSeatRect.set(w * 0.352f, h * 0.515f, w * 0.462f, h * 0.642f)
            rightSeatRect.set(w * 0.538f, h * 0.515f, w * 0.648f, h * 0.642f)

            solidFillPaint.color = CABIN_SEAT_BOLSTER
            canvas.drawRoundRect(leftSeatRect, seatCorner, seatCorner, solidFillPaint)
            canvas.drawRoundRect(rightSeatRect, seatCorner, seatCorner, solidFillPaint)

            // Ribbed black seat inserts
            tempRect.set(w * 0.368f, h * 0.532f, w * 0.446f, h * 0.618f)
            solidFillPaint.color = CABIN_SEAT_CENTER
            canvas.drawRoundRect(tempRect, seatCorner * 0.6f, seatCorner * 0.6f, solidFillPaint)

            tempRect.set(w * 0.554f, h * 0.532f, w * 0.632f, h * 0.618f)
            canvas.drawRoundRect(tempRect, seatCorner * 0.6f, seatCorner * 0.6f, solidFillPaint)

            // Headrests
            tempRect.set(w * 0.374f, h * 0.616f, w * 0.440f, h * 0.648f)
            solidFillPaint.color = Color.rgb(30, 33, 42)
            canvas.drawRoundRect(tempRect, seatCorner * 0.5f, seatCorner * 0.5f, solidFillPaint)

            tempRect.set(w * 0.560f, h * 0.616f, w * 0.626f, h * 0.648f)
            canvas.drawRoundRect(tempRect, seatCorner * 0.5f, seatCorner * 0.5f, solidFillPaint)

            // Driver gold-spoked formula steering wheel on left side
            subtleGoldAccentPaint.color = METALLIC_GOLD
            subtleGoldAccentPaint.strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
            canvas.drawArc(
                w * 0.372f,
                h * 0.492f,
                w * 0.442f,
                h * 0.532f,
                195f,
                150f,
                false,
                subtleGoldAccentPaint
            )

            // Crisp recessed T-top bay perimeter trim
            subtleGoldAccentPaint.color = Color.argb(150, 212, 175, 55)
            subtleGoldAccentPaint.strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            canvas.drawPath(leftTTopPanelPath, subtleGoldAccentPaint)
            canvas.drawPath(rightTTopPanelPath, subtleGoldAccentPaint)
        } else {
            // Closed T-Tops (<= 56°F, raining/precipitating, or weather unavailable): tinted smoked-glass panels
            solidFillPaint.color = SMOKED_GLASS_DARK
            canvas.drawPath(leftTTopPanelPath, solidFillPaint)
            canvas.drawPath(rightTTopPanelPath, solidFillPaint)

            // Subtle smoked-glass specular sheen
            solidFillPaint.color = Color.argb(85, 148, 163, 184)
            tempRect.set(w * 0.362f, h * 0.515f, w * 0.455f, h * 0.555f)
            canvas.drawRoundRect(tempRect, size * 0.012f, size * 0.012f, solidFillPaint)
            tempRect.set(w * 0.545f, h * 0.515f, w * 0.638f, h * 0.555f)
            canvas.drawRoundRect(tempRect, size * 0.012f, size * 0.012f, solidFillPaint)

            // Smoked-glass T-top perimeter seals
            subtleGoldAccentPaint.color = Color.argb(200, 212, 175, 55)
            subtleGoldAccentPaint.strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
            canvas.drawPath(leftTTopPanelPath, subtleGoldAccentPaint)
            canvas.drawPath(rightTTopPanelPath, subtleGoldAccentPaint)
        }

        // 4. Strictly intact center black-and-gold T-bar spine (ALWAYS present in both open & closed T-top states)
        val spineHalfW = (w * 0.024f).coerceAtLeast(2.2f)
        tBarSpineRect.set(cx - spineHalfW, h * 0.484f, cx + spineHalfW, h * 0.676f)
        solidFillPaint.color = GLOSS_BLACK_BASE
        canvas.drawRect(tBarSpineRect, solidFillPaint)

        goldPinstripePaint.color = METALLIC_GOLD
        goldPinstripePaint.strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        canvas.drawLine(tBarSpineRect.left, tBarSpineRect.top, tBarSpineRect.left, tBarSpineRect.bottom, goldPinstripePaint)
        canvas.drawLine(tBarSpineRect.right, tBarSpineRect.top, tBarSpineRect.right, tBarSpineRect.bottom, goldPinstripePaint)

        // Rear B-pillar roll hoop cross-band at the back of the T-top bay
        tempRect.set(w * 0.342f, h * 0.652f, w * 0.658f, h * 0.680f)
        solidFillPaint.color = GLOSS_BLACK_BASE
        canvas.drawRect(tempRect, solidFillPaint)
        canvas.drawLine(w * 0.342f, h * 0.652f, w * 0.658f, h * 0.652f, goldPinstripePaint)

        // 5. Wraparound fastback rear glass canopy
        rearFastbackGlassPath.reset()
        rearFastbackGlassPath.moveTo(w * 0.352f, h * 0.680f)
        rearFastbackGlassPath.lineTo(w * 0.648f, h * 0.680f)
        rearFastbackGlassPath.lineTo(w * 0.618f, h * 0.812f)
        rearFastbackGlassPath.quadTo(cx, h * 0.828f, w * 0.382f, h * 0.812f)
        rearFastbackGlassPath.close()

        glassFillPaint.shader = cachedRearGlassShader
        canvas.drawPath(rearFastbackGlassPath, glassFillPaint)

        subtleGoldAccentPaint.color = Color.argb(165, 212, 175, 55)
        subtleGoldAccentPaint.strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
        canvas.drawPath(rearFastbackGlassPath, subtleGoldAccentPaint)
    }

    private fun buildLeftAndRightTTopPaths(w: Float, h: Float, cx: Float) {
        val spineGap = (w * 0.026f).coerceAtLeast(2.4f)
        val topY = h * 0.496f
        val bottomY = h * 0.650f

        leftTTopPanelPath.reset()
        leftTTopPanelPath.moveTo(w * 0.348f, topY)
        leftTTopPanelPath.lineTo(cx - spineGap, topY)
        leftTTopPanelPath.lineTo(cx - spineGap, bottomY)
        leftTTopPanelPath.lineTo(w * 0.344f, bottomY)
        leftTTopPanelPath.close()

        rightTTopPanelPath.reset()
        rightTTopPanelPath.moveTo(cx + spineGap, topY)
        rightTTopPanelPath.lineTo(w * 0.652f, topY)
        rightTTopPanelPath.lineTo(w * 0.656f, bottomY)
        rightTTopPanelPath.lineTo(cx + spineGap, bottomY)
        rightTTopPanelPath.close()
    }

    private fun drawRearDeckSpoilerAndTaillights(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int
    ) {
        // Rear ducktail spoiler with gold edge pinstripe
        spoilerRect.set(w * 0.305f, h * 0.858f, w * 0.695f, h * 0.886f)
        val corner = size * 0.016f
        solidFillPaint.color = GLOSS_BLACK_MID
        canvas.drawRoundRect(spoilerRect, corner, corner, solidFillPaint)

        goldPinstripePaint.color = METALLIC_GOLD
        goldPinstripePaint.strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
        canvas.drawRoundRect(spoilerRect, corner, corner, goldPinstripePaint)

        // Crisp full-width segmented red taillight bar across rear tail panel
        lightStrokePaint.color = TAILLIGHT_GLOW
        lightStrokePaint.strokeWidth = (size * 0.046f).coerceAtLeast(2.8f)
        canvas.drawLine(w * 0.328f, h * 0.902f, w * 0.468f, h * 0.906f, lightStrokePaint)
        canvas.drawLine(w * 0.532f, h * 0.906f, w * 0.672f, h * 0.902f, lightStrokePaint)

        lightStrokePaint.color = TAILLIGHT_CRIMSON
        lightStrokePaint.strokeWidth = (size * 0.024f).coerceAtLeast(1.6f)
        canvas.drawLine(w * 0.328f, h * 0.902f, w * 0.468f, h * 0.906f, lightStrokePaint)
        canvas.drawLine(w * 0.532f, h * 0.906f, w * 0.672f, h * 0.902f, lightStrokePaint)

        // Center gold trunk emblem dot between taillight banks
        solidFillPaint.color = METALLIC_GOLD
        canvas.drawCircle(cx, h * 0.906f, (size * 0.012f).coerceAtLeast(1.1f), solidFillPaint)
    }

    private fun drawFrontQuadHeadlampsAndCbFlashes(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        leftStrobeOn: Boolean,
        rightStrobeOn: Boolean
    ) {
        val leftOuterX1 = w * 0.305f
        val leftInnerX2 = w * 0.415f
        val rightInnerX1 = w * 0.585f
        val rightOuterX2 = w * 0.695f
        val outerY = h * 0.168f
        val innerY = h * 0.156f

        // Base quad nose headlamps (warm/white in Night mode; crisp DRL in Daytime)
        if (headlightsOn) {
            lightStrokePaint.color = Color.argb(210, 253, 224, 138)
            lightStrokePaint.strokeWidth = (size * 0.044f).coerceAtLeast(2.6f)
            canvas.drawLine(leftOuterX1, outerY, leftInnerX2, innerY, lightStrokePaint)
            canvas.drawLine(rightInnerX1, innerY, rightOuterX2, outerY, lightStrokePaint)

            lightStrokePaint.color = Color.rgb(255, 251, 235)
            lightStrokePaint.strokeWidth = (size * 0.024f).coerceAtLeast(1.5f)
            canvas.drawLine(leftOuterX1, outerY, leftInnerX2, innerY, lightStrokePaint)
            canvas.drawLine(rightInnerX1, innerY, rightOuterX2, outerY, lightStrokePaint)
        } else {
            lightStrokePaint.color = Color.argb(195, 253, 230, 138)
            lightStrokePaint.strokeWidth = (size * 0.018f).coerceAtLeast(1.2f)
            canvas.drawLine(leftOuterX1, outerY, leftInnerX2, innerY, lightStrokePaint)
            canvas.drawLine(rightInnerX1, innerY, rightOuterX2, outerY, lightStrokePaint)
        }

        // Rear-deck CB whip antenna base & mast on the center-rear decklid
        val cbBaseX = cx
        val cbBaseY = h * 0.838f
        solidFillPaint.color = METALLIC_GOLD
        canvas.drawCircle(cbBaseX, cbBaseY, (size * 0.016f).coerceAtLeast(1.3f), solidFillPaint)

        // Bogey-reactive alternating high-beam strobes + amber CB grille & whip beacon flashes
        if (leftStrobeOn || rightStrobeOn) {
            val activeHeadlampX1 = if (leftStrobeOn) leftOuterX1 else rightInnerX1
            val activeHeadlampY1 = if (leftStrobeOn) outerY else innerY
            val activeHeadlampX2 = if (leftStrobeOn) leftInnerX2 else rightOuterX2
            val activeHeadlampY2 = if (leftStrobeOn) innerY else outerY

            // High-intensity warm-white/gold high-beam strobe burst on the active side
            lightStrokePaint.color = Color.argb(245, 253, 224, 71)
            lightStrokePaint.strokeWidth = (size * 0.064f).coerceAtLeast(3.8f)
            canvas.drawLine(activeHeadlampX1, activeHeadlampY1, activeHeadlampX2, activeHeadlampY2, lightStrokePaint)

            lightStrokePaint.color = Color.WHITE
            lightStrokePaint.strokeWidth = (size * 0.032f).coerceAtLeast(2.0f)
            canvas.drawLine(activeHeadlampX1, activeHeadlampY1, activeHeadlampX2, activeHeadlampY2, lightStrokePaint)

            // Alternating amber CB grille fog/signal strobe on the opposite side for classic wig-wag contrast
            val amberGrilleX = if (leftStrobeOn) w * 0.565f else w * 0.435f
            val amberGrilleY = h * 0.154f
            solidFillPaint.color = CB_AMBER_GLOW
            canvas.drawCircle(amberGrilleX, amberGrilleY, (size * 0.042f).coerceAtLeast(2.6f), solidFillPaint)
            solidFillPaint.color = CB_AMBER_CORE
            canvas.drawCircle(amberGrilleX, amberGrilleY, (size * 0.022f).coerceAtLeast(1.5f), solidFillPaint)
            solidFillPaint.color = BRIGHT_GOLD_HIGHLIGHT
            canvas.drawCircle(amberGrilleX, amberGrilleY, (size * 0.011f).coerceAtLeast(0.9f), solidFillPaint)

            // Pulsing amber CB whip antenna beacon on rear decklid
            val whipGlowRadius = if (leftStrobeOn) {
                (size * 0.048f).coerceAtLeast(3.0f)
            } else {
                (size * 0.038f).coerceAtLeast(2.4f)
            }
            solidFillPaint.color = CB_AMBER_GLOW
            canvas.drawCircle(cbBaseX, cbBaseY, whipGlowRadius, solidFillPaint)
            solidFillPaint.color = CB_AMBER_CORE
            canvas.drawCircle(cbBaseX, cbBaseY, (size * 0.022f).coerceAtLeast(1.5f), solidFillPaint)
            solidFillPaint.color = Color.WHITE
            canvas.drawCircle(cbBaseX, cbBaseY, (size * 0.010f).coerceAtLeast(0.8f), solidFillPaint)
        }
    }
}
