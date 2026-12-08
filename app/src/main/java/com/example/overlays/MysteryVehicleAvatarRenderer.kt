package com.example.overlays

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.example.state.MysteryAnimationFrame
import com.example.state.MysterySpeedStage
import com.example.state.MysteryVehicleVariant
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Dedicated top-down renderer for the 5 Phase 3B2 Mystery (?) novelty avatars:
 * 1. Batmobile (1966 George Barris): 3-stage speed afterburner + ~3 Hz red hood Bat-Beacon
 * 2. Bluesmobile (1974 Police Cruiser): roof PA megaphone + ~3 Hz red roof beacon on alert
 * 3. Wienermobile: Oscar Mayer orange/yellow hot-dog-on-a-bun with road lights
 * 4. UFO: Day brushed-silver metallic disc vs. Night dark charcoal-gray saucer with pulsing
 *    cyan/amber dome-ring lights (strictly NO automotive headlights or taillights)
 * 5. Time Machine (DeLorean): brushed stainless steel, rear reactor vents, cyan flux bands
 *    pulsing brighter above 74 mph or during active radar/police alerts
 */
internal object MysteryVehicleAvatarRenderer {

    fun drawMysteryVehicle(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        variant: MysteryVehicleVariant,
        headlightsOn: Boolean,
        animationFrame: MysteryAnimationFrame,
        isDeadReckoning: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        when (variant) {
            MysteryVehicleVariant.BATMOBILE -> drawBatmobile(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                headlightsOn = headlightsOn,
                frame = animationFrame,
                isDeadReckoning = isDeadReckoning,
                drawHeadlights = drawHeadlights,
                drawTaillights = drawTaillights
            )
            MysteryVehicleVariant.BLUESMOBILE -> drawBluesmobile(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                headlightsOn = headlightsOn,
                frame = animationFrame,
                isDeadReckoning = isDeadReckoning,
                drawGlass = drawGlass,
                drawHeadlights = drawHeadlights,
                drawTaillights = drawTaillights
            )
            MysteryVehicleVariant.WIENERMOBILE -> drawWienermobile(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                headlightsOn = headlightsOn,
                frame = animationFrame,
                isDeadReckoning = isDeadReckoning,
                drawGlass = drawGlass,
                drawHeadlights = drawHeadlights,
                drawTaillights = drawTaillights
            )
            MysteryVehicleVariant.UFO -> drawUfo(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                nightMode = headlightsOn,
                frame = animationFrame,
                isDeadReckoning = isDeadReckoning
            )
            MysteryVehicleVariant.TIME_MACHINE -> drawTimeMachine(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                headlightsOn = headlightsOn,
                frame = animationFrame,
                isDeadReckoning = isDeadReckoning,
                drawGlass = drawGlass,
                drawHeadlights = drawHeadlights,
                drawTaillights = drawTaillights
            )
        }
    }

    // ── Shared Road-Going Headlight Cones & Silhouette Halos ──────────────────────────────

    private fun drawRoadHeadlightBeams(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        beamOriginY: Float,
        isDeadReckoning: Boolean
    ) {
        val beamTopY = h * 0.02f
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

    private fun drawSilhouetteAuraAndRim(
        canvas: Canvas,
        bodyPath: Path,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        isLightBody: Boolean,
        isDeadReckoning: Boolean,
        auraBottomFactor: Float = 0.94f
    ) {
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = if (isDeadReckoning) {
                RadialGradient(
                    cx, h * 0.53f, w * 0.45f,
                    intArrayOf(
                        Color.argb(60, 148, 163, 184),
                        Color.argb(28, 245, 158, 11),
                        Color.argb(0, 148, 163, 184)
                    ),
                    floatArrayOf(0.45f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                RadialGradient(
                    cx, h * 0.53f, w * 0.45f,
                    intArrayOf(
                        Color.argb(95, 148, 226, 255),
                        Color.argb(45, 190, 238, 255),
                        Color.argb(0, 190, 238, 255)
                    ),
                    floatArrayOf(0.45f, 0.78f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        canvas.drawOval(RectF(w * 0.14f, h * 0.12f, w * 0.86f, h * auraBottomFactor), auraPaint)

        val darkShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(if (isDeadReckoning) 135 else 180, 4, 10, 24)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.082f).coerceAtLeast(4.2f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, darkShadowPaint)

        val rimHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when {
                isDeadReckoning -> Color.argb(140, 203, 213, 225)
                isLightBody -> Color.rgb(30, 41, 59)
                else -> Color.rgb(235, 246, 255)
            }
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.042f).coerceAtLeast(2.4f)
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(bodyPath, rimHaloPaint)
    }

    // ── 1. 1966 George Barris Batmobile ───────────────────────────────────────────────────

    private fun drawBatmobile(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        frame: MysteryAnimationFrame,
        isDeadReckoning: Boolean,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        if (headlightsOn) {
            drawRoadHeadlightBeams(canvas, w, h, cx, h * 0.185f, isDeadReckoning)
        }

        // Sculpted 1966 Batmobile silhouette with twin nose intakes & scalloped bat-fin rear fenders
        val bodyPath = Path().apply {
            moveTo(cx, h * 0.165f)
            // Right twin nose brow & sweeping front fender
            lineTo(w * 0.56f, h * 0.148f)
            cubicTo(w * 0.66f, h * 0.155f, w * 0.725f, h * 0.195f, w * 0.732f, h * 0.29f)
            // Slight coke-bottle waist
            cubicTo(w * 0.718f, h * 0.44f, w * 0.715f, h * 0.56f, w * 0.748f, h * 0.675f)
            // Scalloped bat-fin rear fender flare
            cubicTo(w * 0.768f, h * 0.755f, w * 0.755f, h * 0.835f, w * 0.715f, h * 0.878f)
            // Scallop inward toward jet turbine nozzle
            quadTo(w * 0.64f, h * 0.848f, w * 0.575f, h * 0.858f)
            lineTo(cx, h * 0.865f)
            lineTo(w * 0.425f, h * 0.858f)
            quadTo(w * 0.36f, h * 0.848f, w * 0.285f, h * 0.878f)
            cubicTo(w * 0.245f, h * 0.835f, w * 0.232f, h * 0.755f, w * 0.252f, h * 0.675f)
            cubicTo(w * 0.285f, h * 0.56f, w * 0.282f, h * 0.44f, w * 0.268f, h * 0.29f)
            cubicTo(w * 0.275f, h * 0.195f, w * 0.34f, h * 0.155f, w * 0.44f, h * 0.148f)
            close()
        }

        drawSilhouetteAuraAndRim(
            canvas = canvas,
            bodyPath = bodyPath,
            w = w,
            h = h,
            cx = cx,
            size = size,
            isLightBody = false,
            isDeadReckoning = isDeadReckoning,
            auraBottomFactor = 0.895f
        )

        // Draw rear jet flame plume AFTER rim shadow and BEFORE gloss body fill so it emerges cleanly from the nozzle
        drawBatmobileAfterburner(canvas, w, h, cx, size, frame)

        // Gloss jet-black body fill with dramatic metallic specular center crease
        val glossBlackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.24f, h * 0.50f,
                w * 0.76f, h * 0.50f,
                intArrayOf(
                    Color.rgb(8, 10, 15),
                    Color.rgb(22, 27, 38),
                    Color.rgb(42, 49, 64),
                    Color.rgb(20, 24, 34),
                    Color.rgb(7, 9, 14)
                ),
                floatArrayOf(0f, 0.26f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, glossBlackPaint)

        // Iconic 1966 red-orange pinstripe trim along fenders, hood scoop, and scalloped rear fins
        val pinstripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 72, 24)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.018f).coerceAtLeast(1.4f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val leftTrim = Path().apply {
            moveTo(w * 0.43f, h * 0.168f)
            cubicTo(w * 0.345f, h * 0.18f, w * 0.295f, h * 0.22f, w * 0.292f, h * 0.31f)
            lineTo(w * 0.302f, h * 0.57f)
            cubicTo(w * 0.272f, h * 0.675f, w * 0.262f, h * 0.775f, w * 0.296f, h * 0.858f)
        }
        val rightTrim = Path().apply {
            moveTo(w * 0.57f, h * 0.168f)
            cubicTo(w * 0.655f, h * 0.18f, w * 0.705f, h * 0.22f, w * 0.708f, h * 0.31f)
            lineTo(w * 0.698f, h * 0.57f)
            cubicTo(w * 0.728f, h * 0.675f, w * 0.738f, h * 0.775f, w * 0.704f, h * 0.858f)
        }
        canvas.drawPath(leftTrim, pinstripePaint)
        canvas.drawPath(rightTrim, pinstripePaint)

        // Hood bat-nose V-pinstripe accent
        val hoodVTrim = Path().apply {
            moveTo(w * 0.44f, h * 0.175f)
            lineTo(cx, h * 0.245f)
            lineTo(w * 0.56f, h * 0.175f)
        }
        canvas.drawPath(hoodVTrim, pinstripePaint)

        // Twin 1966 bubble canopies separated by central roll-arch spine
        val leftBubble = RectF(w * 0.335f, h * 0.415f, w * 0.482f, h * 0.655f)
        val rightBubble = RectF(w * 0.518f, h * 0.415f, w * 0.665f, h * 0.655f)
        val bubbleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                cx, h * 0.41f, cx, h * 0.66f,
                intArrayOf(Color.rgb(52, 86, 128), Color.rgb(12, 22, 38), Color.rgb(24, 38, 62)),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val bubbleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 186, 230, 253)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
        }
        canvas.drawOval(leftBubble, bubbleFill)
        canvas.drawOval(rightBubble, bubbleFill)
        canvas.drawOval(leftBubble, bubbleRim)
        canvas.drawOval(rightBubble, bubbleRim)

        // Center roll-bar arch & red-orange accent stripe between twin bubbles
        val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(18, 22, 30)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(w * 0.478f, h * 0.405f, w * 0.522f, h * 0.72f),
            size * 0.012f,
            size * 0.012f,
            spinePaint
        )
        canvas.drawLine(cx, h * 0.44f, cx, h * 0.71f, pinstripePaint)

        // Rear jet turbine exhaust nozzle housing
        val nozzleRect = RectF(w * 0.435f, h * 0.818f, w * 0.565f, h * 0.875f)
        val nozzleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(42, 48, 58)
            style = Paint.Style.FILL
        }
        val nozzleRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(160, 174, 192)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.015f).coerceAtLeast(1.2f)
        }
        canvas.drawRoundRect(nozzleRect, size * 0.02f, size * 0.02f, nozzleFill)
        canvas.drawRoundRect(nozzleRect, size * 0.02f, size * 0.02f, nozzleRim)

        // Stage 1 (<= 50 mph) subtle steady warm amber-orange turbine pilot glow inside nozzle
        val pilotGlowColor = when (frame.speedStage) {
            MysterySpeedStage.PILOT_LOW -> Color.rgb(255, 145, 0)
            MysterySpeedStage.AFTERBURNER_MID -> Color.rgb(255, 82, 0)
            MysterySpeedStage.SHOCK_DIAMOND_HIGH -> Color.rgb(190, 244, 255)
        }
        val pilotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx, h * 0.855f, w * 0.068f,
                intArrayOf(Color.rgb(255, 240, 185), pilotGlowColor, Color.argb(0, 255, 110, 0)),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, h * 0.855f, w * 0.056f, pilotPaint)

        // Standard front headlights (Night beams ON / Daytime DRL OFF) + crimson rear fin taillights
        drawHeadlights(0.32f, 0.415f, 0.195f, 0.18f)
        drawTaillights(0.295f, 0.375f, 0.865f, 0.855f)

        // Bogey-reactive ~3 Hz flashing red center hood Bat-Beacon
        drawRedStrobeBeacon(
            canvas = canvas,
            x = cx,
            y = h * 0.355f,
            size = size,
            isAlertActive = frame.alertActive,
            isFlashOn = frame.isBeaconFlashOn
        )
    }

    private fun drawBatmobileAfterburner(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        frame: MysteryAnimationFrame
    ) {
        when (frame.speedStage) {
            MysterySpeedStage.PILOT_LOW -> {
                // Subtle warm amber-orange pilot aura right at the nozzle lip (stays strictly <= 0.905)
                val subtleGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = RadialGradient(
                        cx, h * 0.860f, w * 0.045f,
                        intArrayOf(
                            Color.argb(190, 255, 165, 20),
                            Color.argb(85, 255, 110, 0),
                            Color.argb(0, 255, 90, 0)
                        ),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawCircle(cx, h * 0.860f, w * 0.042f, subtleGlow)
            }
            MysterySpeedStage.AFTERBURNER_MID -> {
                // 51-74 mph: Active orange-red rear jet afterburner flame plume
                val flicker = if (frame.phaseStep % 2 == 0) 0.012f else -0.008f
                val tipY = h * (0.948f + flicker)
                val outerFlame = Path().apply {
                    moveTo(w * 0.445f, h * 0.862f)
                    quadTo(w * 0.43f, h * 0.91f, cx, tipY)
                    quadTo(w * 0.57f, h * 0.91f, w * 0.555f, h * 0.862f)
                    close()
                }
                val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        cx, h * 0.86f, cx, tipY,
                        intArrayOf(
                            Color.argb(245, 255, 180, 40),
                            Color.argb(235, 255, 68, 12),
                            Color.argb(40, 220, 38, 38)
                        ),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawPath(outerFlame, outerPaint)

                val coreFlame = Path().apply {
                    moveTo(w * 0.472f, h * 0.864f)
                    quadTo(w * 0.468f, h * 0.895f, cx, h * (0.918f + flicker * 0.6f))
                    quadTo(w * 0.532f, h * 0.895f, w * 0.528f, h * 0.864f)
                    close()
                }
                val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(235, 255, 240, 150)
                    style = Paint.Style.FILL
                }
                canvas.drawPath(coreFlame, corePaint)
            }
            MysterySpeedStage.SHOCK_DIAMOND_HIGH -> {
                // > 74 mph (or Test Animations): Elongated blue-white/orange shock-diamond plume with rapid flicker
                val flickerLen = when (frame.phaseStep % 3) {
                    0 -> 0.010f
                    1 -> -0.012f
                    else -> 0.004f
                }
                val widthPulse = if (frame.phaseStep % 2 == 0) 0.009f else -0.005f
                val tipY = (h * (0.985f + flickerLen)).coerceAtMost(h * 0.996f)

                // Outer orange-amber plasma halo
                val outerHalo = Path().apply {
                    moveTo(w * (0.425f - widthPulse), h * 0.86f)
                    quadTo(w * (0.405f - widthPulse), h * 0.93f, cx, tipY)
                    quadTo(w * (0.595f + widthPulse), h * 0.93f, w * (0.575f + widthPulse), h * 0.86f)
                    close()
                }
                val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        cx, h * 0.86f, cx, tipY,
                        intArrayOf(
                            Color.argb(225, 255, 130, 20),
                            Color.argb(190, 255, 80, 10),
                            Color.argb(0, 255, 90, 0)
                        ),
                        floatArrayOf(0f, 0.6f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawPath(outerHalo, haloPaint)

                // Inner electric blue-white Mach plasma jet
                val blueJet = Path().apply {
                    moveTo(w * 0.448f, h * 0.862f)
                    quadTo(w * 0.442f, h * 0.925f, cx, tipY - h * 0.01f)
                    quadTo(w * 0.558f, h * 0.925f, w * 0.552f, h * 0.862f)
                    close()
                }
                val bluePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        cx, h * 0.862f, cx, tipY,
                        intArrayOf(
                            Color.argb(255, 235, 252, 255),
                            Color.argb(245, 56, 189, 248),
                            Color.argb(150, 37, 99, 235)
                        ),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawPath(blueJet, bluePaint)

                // Three crisp white-hot Mach shock-diamond nodes flickering along the core
                val diamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(248, 255, 255, 255)
                    style = Paint.Style.FILL
                }
                val diamondOffsets = listOf(0.885f, 0.922f, 0.955f)
                diamondOffsets.forEachIndexed { idx, baseY ->
                    val shiftY = if ((frame.phaseStep + idx) % 2 == 0) 0.004f else -0.004f
                    val dy = h * (baseY + shiftY)
                    val rx = w * (0.032f - idx * 0.007f)
                    val ry = h * (0.015f - idx * 0.002f)
                    val diamond = Path().apply {
                        moveTo(cx, dy - ry)
                        lineTo(cx + rx, dy)
                        lineTo(cx, dy + ry)
                        lineTo(cx - rx, dy)
                        close()
                    }
                    canvas.drawPath(diamond, diamondPaint)
                }
            }
        }
    }

    // ── 2. 1974 Bluesmobile (Black & White Cruiser + Roof PA Loudspeaker + Strobe) ────────

    private fun drawBluesmobile(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        frame: MysteryAnimationFrame,
        isDeadReckoning: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        if (headlightsOn) {
            drawRoadHeadlightBeams(canvas, w, h, cx, h * 0.178f, isDeadReckoning)
        }

        // Classic boxy 1974 Dodge Monaco full-size cruiser silhouette
        val bodyRect = RectF(w * 0.258f, h * 0.155f, w * 0.742f, h * 0.922f)
        val bodyPath = Path().apply {
            addRoundRect(bodyRect, w * 0.055f, h * 0.038f, Path.Direction.CW)
        }
        drawSilhouetteAuraAndRim(canvas, bodyPath, w, h, cx, size, isLightBody = false, isDeadReckoning = isDeadReckoning)

        // Base gloss black hood & rear trunk
        val blackBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.26f, h * 0.50f, w * 0.74f, h * 0.50f,
                intArrayOf(
                    Color.rgb(12, 16, 22),
                    Color.rgb(34, 41, 54),
                    Color.rgb(16, 20, 28)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, blackBodyPaint)

        // Crisp white police doors & roof mid-section (signature black-and-white livery)
        canvas.save()
        canvas.clipPath(bodyPath)
        val whiteCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.26f, h * 0.56f, w * 0.74f, h * 0.56f,
                intArrayOf(
                    Color.rgb(212, 220, 230),
                    Color.rgb(248, 250, 252),
                    Color.rgb(206, 214, 226)
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(RectF(w * 0.25f, h * 0.385f, w * 0.75f, h * 0.755f), whiteCenterPaint)

        // Chrome front & rear bumpers
        val chromePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(203, 213, 225)
            style = Paint.Style.FILL
        }
        canvas.drawRect(RectF(w * 0.25f, h * 0.155f, w * 0.75f, h * 0.182f), chromePaint)
        canvas.drawRect(RectF(w * 0.25f, h * 0.896f, w * 0.75f, h * 0.922f), chromePaint)
        canvas.restore()

        // Front & rear windshields
        val frontGlass = Path().apply {
            moveTo(w * 0.305f, h * 0.375f)
            lineTo(w * 0.695f, h * 0.375f)
            lineTo(w * 0.672f, h * 0.472f)
            lineTo(w * 0.328f, h * 0.472f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.332f, h * 0.688f)
            lineTo(w * 0.668f, h * 0.688f)
            lineTo(w * 0.692f, h * 0.768f)
            lineTo(w * 0.308f, h * 0.768f)
            close()
        }
        drawGlass(frontGlass, h * 0.37f, h * 0.475f, true)
        drawGlass(rearGlass, h * 0.685f, h * 0.77f, false)

        // Giant roof-mounted PA loudspeaker megaphone angled forward + mounting straps
        val strapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(51, 65, 85)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.015f).coerceAtLeast(1.2f)
        }
        canvas.drawLine(w * 0.315f, h * 0.585f, w * 0.685f, h * 0.585f, strapPaint)

        val megaphoneBell = Path().apply {
            moveTo(w * 0.365f, h * 0.495f)
            lineTo(w * 0.525f, h * 0.495f)
            lineTo(w * 0.485f, h * 0.635f)
            lineTo(w * 0.405f, h * 0.635f)
            close()
        }
        val megaphoneFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 232, 240)
            style = Paint.Style.FILL
        }
        val megaphoneOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.015f).coerceAtLeast(1.2f)
            strokeJoin = Paint.Join.ROUND
        }
        canvas.drawPath(megaphoneBell, megaphoneFill)
        canvas.drawPath(megaphoneBell, megaphoneOutline)

        // Dark acoustic interior throat at front of PA horn
        val hornThroat = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(w * 0.382f, h * 0.503f, w * 0.508f, h * 0.542f),
            size * 0.01f,
            size * 0.01f,
            hornThroat
        )

        // Roof beacon right next to the PA loudspeaker: OFF during normal cruising, ~3 Hz red strobe on alert
        drawRedStrobeBeacon(
            canvas = canvas,
            x = w * 0.605f,
            y = h * 0.578f,
            size = size,
            isAlertActive = frame.alertActive,
            isFlashOn = frame.isBeaconFlashOn
        )

        // Standard front headlights (Night beams ON / Daytime DRL OFF) + crimson rear taillights
        drawHeadlights(0.285f, 0.395f, 0.188f, 0.185f)
        drawTaillights(0.285f, 0.405f, 0.892f, 0.892f)
    }

    // ── 3. Oscar Mayer Wienermobile ───────────────────────────────────────────────────────

    private fun drawWienermobile(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        frame: MysteryAnimationFrame,
        isDeadReckoning: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        if (headlightsOn) {
            drawRoadHeadlightBeams(canvas, w, h, cx, h * 0.175f, isDeadReckoning)
        }

        // Golden-yellow hot-dog bun outer silhouette
        val bunRect = RectF(w * 0.255f, h * 0.155f, w * 0.745f, h * 0.922f)
        val bunPath = Path().apply {
            addRoundRect(bunRect, w * 0.22f, h * 0.14f, Path.Direction.CW)
        }
        drawSilhouetteAuraAndRim(canvas, bunPath, w, h, cx, size, isLightBody = true, isDeadReckoning = isDeadReckoning)

        // Alternating Ketchup-Red (#DC2626) & Mustard-Amber (#F59E0B) contoured alert flash halo (~3 Hz)
        if (frame.alertActive) {
            VehicleAvatarSilhouetteRenderer.drawWienermobileCondimentAlertHalo(
                canvas = canvas,
                bodyPath = bunPath,
                size = size,
                isKetchupPhase = frame.isKetchupFlashPhase
            )
        }

        val bunFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.255f, h * 0.54f, w * 0.745f, h * 0.54f,
                intArrayOf(
                    Color.rgb(217, 138, 12),
                    Color.rgb(252, 211, 77),
                    Color.rgb(254, 240, 138),
                    Color.rgb(252, 211, 77),
                    Color.rgb(202, 124, 8)
                ),
                floatArrayOf(0f, 0.24f, 0.5f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bunPath, bunFillPaint)

        // Signature Oscar Mayer orange-red frankfurter running prominently down the center
        val dogRect = RectF(w * 0.345f, h * 0.135f, w * 0.655f, h * 0.935f)
        val dogFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.345f, h * 0.53f, w * 0.655f, h * 0.53f,
                intArrayOf(
                    Color.rgb(185, 58, 14),
                    Color.rgb(249, 115, 22),
                    Color.rgb(253, 164, 72),
                    Color.rgb(234, 88, 12),
                    Color.rgb(168, 48, 10)
                ),
                floatArrayOf(0f, 0.28f, 0.50f, 0.74f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val dogOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(124, 45, 18)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        canvas.drawRoundRect(dogRect, w * 0.155f, h * 0.115f, dogFillPaint)
        canvas.drawRoundRect(dogRect, w * 0.155f, h * 0.115f, dogOutlinePaint)

        // Recessed panoramic cab windshield near the front + subtle roof skylight
        val cabWindshield = Path().apply {
            moveTo(w * 0.36f, h * 0.275f)
            quadTo(cx, h * 0.232f, w * 0.64f, h * 0.275f)
            lineTo(w * 0.625f, h * 0.375f)
            quadTo(cx, h * 0.352f, w * 0.375f, h * 0.375f)
            close()
        }
        drawGlass(cabWindshield, h * 0.23f, h * 0.38f, true)

        val roofHatch = Path().apply {
            addRoundRect(
                RectF(w * 0.425f, h * 0.49f, w * 0.575f, h * 0.655f),
                size * 0.025f,
                size * 0.025f,
                Path.Direction.CW
            )
        }
        drawGlass(roofHatch, h * 0.49f, h * 0.655f, false)

        // Active alert flashes: alternating Ketchup-Red (#DC2626) & Mustard-Amber (#F59E0B) wig-wag beacons (~3 Hz)
        if (frame.alertActive) {
            val isKetchupPhase = frame.isKetchupFlashPhase
            val ketchupRed = Color.rgb(0xDC, 0x26, 0x26)
            val mustardAmber = Color.rgb(0xF5, 0x9E, 0x0B)
            val frontBeaconColor = if (isKetchupPhase) ketchupRed else mustardAmber
            val rearBeaconColor = if (isKetchupPhase) mustardAmber else ketchupRed

            // Wavy condiment ribbon along the frankfurter spine alternating ketchup/mustard
            val ribbonPath = Path().apply {
                moveTo(cx, h * 0.405f)
                cubicTo(cx - w * 0.085f, h * 0.48f, cx + w * 0.085f, h * 0.57f, cx, h * 0.645f)
                cubicTo(cx - w * 0.085f, h * 0.715f, cx + w * 0.085f, h * 0.79f, cx, h * 0.855f)
            }
            val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                strokeWidth = (size * 0.026f).coerceAtLeast(1.6f)
                color = frontBeaconColor
            }
            canvas.drawPath(ribbonPath, ribbonPaint)

            val beaconR = (size * 0.085f).coerceAtLeast(4.5f)
            val frontY = h * 0.195f
            val rearY = h * 0.765f

            val frontGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = RadialGradient(
                    cx,
                    frontY,
                    beaconR,
                    intArrayOf(
                        Color.argb(250, 255, 255, 255),
                        Color.argb(235, Color.red(frontBeaconColor), Color.green(frontBeaconColor), Color.blue(frontBeaconColor)),
                        Color.argb(0, Color.red(frontBeaconColor), Color.green(frontBeaconColor), Color.blue(frontBeaconColor))
                    ),
                    floatArrayOf(0f, 0.46f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(cx, frontY, beaconR, frontGlowPaint)

            val rearGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = RadialGradient(
                    cx,
                    rearY,
                    beaconR,
                    intArrayOf(
                        Color.argb(250, 255, 255, 255),
                        Color.argb(235, Color.red(rearBeaconColor), Color.green(rearBeaconColor), Color.blue(rearBeaconColor)),
                        Color.argb(0, Color.red(rearBeaconColor), Color.green(rearBeaconColor), Color.blue(rearBeaconColor))
                    ),
                    floatArrayOf(0f, 0.46f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(cx, rearY, beaconR, rearGlowPaint)
        }

        // Standard front headlights (Night beams ON / Daytime DRL OFF) + crimson rear taillights
        drawHeadlights(0.31f, 0.395f, 0.205f, 0.19f)
        drawTaillights(0.305f, 0.395f, 0.892f, 0.898f)
    }

    // ── 4. UFO Flying Saucer (NO Automotive Headlights/Taillights) ────────────────────────

    private fun drawUfo(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        nightMode: Boolean,
        frame: MysteryAnimationFrame,
        isDeadReckoning: Boolean
    ) {
        val cy = h * 0.52f
        val discRadius = w * 0.375f

        // Outer ambient saucer aura (cyan/amber glow in Night mode; subtle silver halo in Day)
        val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = when {
                isDeadReckoning -> RadialGradient(
                    cx, cy, discRadius * 1.25f,
                    intArrayOf(Color.argb(70, 245, 158, 11), Color.argb(0, 245, 158, 11)),
                    floatArrayOf(0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
                nightMode && frame.alertActive -> RadialGradient(
                    cx, cy, discRadius * 1.28f,
                    intArrayOf(
                        Color.argb(if (frame.phaseStep % 2 == 0) 145 else 90, 34, 211, 238),
                        Color.argb(50, 251, 191, 36),
                        Color.argb(0, 34, 211, 238)
                    ),
                    floatArrayOf(0.55f, 0.80f, 1f),
                    Shader.TileMode.CLAMP
                )
                nightMode -> RadialGradient(
                    cx, cy, discRadius * 1.22f,
                    intArrayOf(Color.argb(95, 34, 211, 238), Color.argb(0, 34, 211, 238)),
                    floatArrayOf(0.60f, 1f),
                    Shader.TileMode.CLAMP
                )
                else -> RadialGradient(
                    cx, cy, discRadius * 1.18f,
                    intArrayOf(Color.argb(70, 226, 232, 240), Color.argb(0, 226, 232, 240)),
                    floatArrayOf(0.65f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        canvas.drawCircle(cx, cy, discRadius * 1.24f, auraPaint)

        // Contrast shadow + crisp rim ring
        val shadowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 4, 10, 24)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.068f).coerceAtLeast(3.5f)
        }
        canvas.drawCircle(cx, cy, discRadius, shadowStroke)

        val rimStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (nightMode) Color.rgb(148, 163, 184) else Color.rgb(51, 65, 85)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.032f).coerceAtLeast(2.0f)
        }
        canvas.drawCircle(cx, cy, discRadius, rimStroke)

        // Saucer body fill: Daytime = bright brushed-silver metallic disc; Night = dark charcoal-gray saucer
        val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = if (!nightMode) {
                RadialGradient(
                    cx - discRadius * 0.22f, cy - discRadius * 0.22f, discRadius * 1.15f,
                    intArrayOf(
                        Color.rgb(248, 250, 252),
                        Color.rgb(218, 226, 236),
                        Color.rgb(176, 188, 204),
                        Color.rgb(138, 152, 170)
                    ),
                    floatArrayOf(0f, 0.35f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
            } else {
                RadialGradient(
                    cx - discRadius * 0.18f, cy - discRadius * 0.18f, discRadius * 1.1f,
                    intArrayOf(
                        Color.rgb(71, 82, 98),
                        Color.rgb(46, 54, 68),
                        Color.rgb(30, 36, 48),
                        Color.rgb(20, 24, 34)
                    ),
                    floatArrayOf(0f, 0.40f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        canvas.drawCircle(cx, cy, discRadius, discPaint)

        // Subtle metallic concentric hull seam + radial panel lines
        val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (!nightMode) Color.argb(120, 71, 85, 105) else Color.argb(115, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.011f).coerceAtLeast(1f)
        }
        canvas.drawCircle(cx, cy, discRadius * 0.82f, seamPaint)
        for (i in 0 until 8) {
            val angle = i * (PI / 4.0)
            val x1 = cx + (cos(angle) * discRadius * 0.56f).toFloat()
            val y1 = cy + (sin(angle) * discRadius * 0.56f).toFloat()
            val x2 = cx + (cos(angle) * discRadius * 0.96f).toFloat()
            val y2 = cy + (sin(angle) * discRadius * 0.96f).toFloat()
            canvas.drawLine(x1, y1, x2, y2, seamPaint)
        }

        // Night mode ONLY: Ring of glowing cyan/amber lights encircling the base of the central bubble dome
        val domeRadius = discRadius * 0.44f
        val lightRingRadius = discRadius * 0.61f
        if (nightMode) {
            val lightCount = 12
            // Calm night pulses slowly (half-speed wave); alert mode pulses rapidly & brightly every step
            val waveStep = if (frame.alertActive) frame.phaseStep else (frame.phaseStep / 2)
            for (i in 0 until lightCount) {
                val angle = (i * 2.0 * PI / lightCount) - (PI / 2.0)
                val lx = cx + (cos(angle) * lightRingRadius).toFloat()
                val ly = cy + (sin(angle) * lightRingRadius).toFloat()
                val isCyan = (i % 2 == 0)
                val isBrightNode = if (frame.alertActive) {
                    (i + waveStep) % 2 == 0
                } else {
                    (i + waveStep) % 3 == 0
                }
                val baseR = if (isCyan) 34 else 255
                val baseG = if (isCyan) 225 else 191
                val baseB = if (isCyan) 255 else 36

                val glowRadius = size * when {
                    frame.alertActive && isBrightNode -> 0.068f
                    frame.alertActive -> 0.044f
                    isBrightNode -> 0.052f
                    else -> 0.036f
                }
                val glowAlpha = when {
                    frame.alertActive && isBrightNode -> 245
                    frame.alertActive -> 145
                    isBrightNode -> 205
                    else -> 125
                }
                val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = RadialGradient(
                        lx, ly, glowRadius,
                        intArrayOf(
                            Color.argb(glowAlpha, 255, 255, 255),
                            Color.argb(glowAlpha, baseR, baseG, baseB),
                            Color.argb(0, baseR, baseG, baseB)
                        ),
                        floatArrayOf(0f, 0.42f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawCircle(lx, ly, glowRadius, haloPaint)

                val bulbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (isBrightNode) {
                        Color.rgb(
                            (baseR + 255) / 2,
                            (baseG + 255) / 2,
                            (baseB + 255) / 2
                        )
                    } else {
                        Color.rgb(baseR, baseG, baseB)
                    }
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(lx, ly, (size * 0.017f).coerceAtLeast(1.6f), bulbPaint)
            }
        } else {
            // Subtle unlit metallic dome-base port dimples in Daytime silver mode
            val portPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 71, 85, 105)
                style = Paint.Style.FILL
            }
            for (i in 0 until 12) {
                val angle = (i * 2.0 * PI / 12.0) - (PI / 2.0)
                val lx = cx + (cos(angle) * lightRingRadius).toFloat()
                val ly = cy + (sin(angle) * lightRingRadius).toFloat()
                canvas.drawCircle(lx, ly, (size * 0.012f).coerceAtLeast(1.1f), portPaint)
            }
        }

        // Central translucent bubble cockpit dome
        val domeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                cx - domeRadius * 0.28f, cy - domeRadius * 0.28f, domeRadius * 1.1f,
                if (!nightMode) {
                    intArrayOf(
                        Color.rgb(224, 242, 254),
                        Color.rgb(125, 211, 252),
                        Color.rgb(51, 85, 122)
                    )
                } else {
                    intArrayOf(
                        Color.rgb(103, 232, 249),
                        Color.rgb(22, 78, 99),
                        Color.rgb(10, 22, 38)
                    )
                },
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val domeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (nightMode) Color.argb(215, 103, 232, 249) else Color.rgb(71, 85, 105)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.016f).coerceAtLeast(1.2f)
        }
        canvas.drawCircle(cx, cy, domeRadius, domeFill)
        canvas.drawCircle(cx, cy, domeRadius, domeRim)

        // Subtle forward directional chevron notch etched at 12 o'clock on the dome glass
        val notchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (nightMode) Color.argb(220, 224, 248, 255) else Color.argb(180, 15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.015f).coerceAtLeast(1.2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val chevron = Path().apply {
            moveTo(cx - domeRadius * 0.26f, cy - domeRadius * 0.28f)
            lineTo(cx, cy - domeRadius * 0.56f)
            lineTo(cx + domeRadius * 0.26f, cy - domeRadius * 0.28f)
        }
        canvas.drawPath(chevron, notchPaint)
    }

    // ── 5. DeLorean Time Machine (Brushed Stainless + Reactor Vents + Cyan Flux Bands) ────

    private fun drawTimeMachine(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        headlightsOn: Boolean,
        frame: MysteryAnimationFrame,
        isDeadReckoning: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        if (headlightsOn) {
            drawRoadHeadlightBeams(canvas, w, h, cx, h * 0.175f, isDeadReckoning)
        }

        val fluxSurging = frame.speedStage == MysterySpeedStage.SHOCK_DIAMOND_HIGH || frame.alertActive
        val surgePulse = fluxSurging && (frame.phaseStep % 2 == 0)

        // Energized rear blue-cyan flux plasma aura when surging (> 74 mph or alert)
        if (fluxSurging) {
            val rearFluxGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = RadialGradient(
                    cx, h * 0.89f, w * (if (surgePulse) 0.28f else 0.22f),
                    intArrayOf(
                        Color.argb(if (surgePulse) 220 else 155, 224, 252, 255),
                        Color.argb(if (surgePulse) 175 else 110, 0, 229, 255),
                        Color.argb(0, 0, 180, 255)
                    ),
                    floatArrayOf(0f, 0.50f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawOval(RectF(w * 0.24f, h * 0.74f, w * 0.76f, h * 0.99f), rearFluxGlow)
        }

        // Angular DMC-12 wedge silhouette
        val bodyPath = Path().apply {
            moveTo(w * 0.305f, h * 0.155f)
            lineTo(w * 0.695f, h * 0.155f)
            lineTo(w * 0.732f, h * 0.245f)
            lineTo(w * 0.742f, h * 0.855f)
            lineTo(w * 0.708f, h * 0.912f)
            lineTo(w * 0.292f, h * 0.912f)
            lineTo(w * 0.258f, h * 0.855f)
            lineTo(w * 0.268f, h * 0.245f)
            close()
        }
        drawSilhouetteAuraAndRim(canvas, bodyPath, w, h, cx, size, isLightBody = true, isDeadReckoning = isDeadReckoning)

        // Brushed stainless-steel metallic body gradient
        val stainlessPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.26f, h * 0.50f, w * 0.74f, h * 0.50f,
                intArrayOf(
                    Color.rgb(138, 150, 166),
                    Color.rgb(212, 222, 232),
                    Color.rgb(242, 246, 250),
                    Color.rgb(198, 210, 222),
                    Color.rgb(126, 138, 154)
                ),
                floatArrayOf(0f, 0.24f, 0.50f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, stainlessPaint)

        // Crisp hood crease & gullwing roof T-seam lines
        val panelLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(140, 51, 65, 85)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
        }
        canvas.drawLine(w * 0.355f, h * 0.18f, w * 0.34f, h * 0.365f, panelLinePaint)
        canvas.drawLine(w * 0.645f, h * 0.18f, w * 0.66f, h * 0.365f, panelLinePaint)
        canvas.drawLine(cx, h * 0.49f, cx, h * 0.665f, panelLinePaint)

        // Raked windshield
        val windshield = Path().apply {
            moveTo(w * 0.315f, h * 0.375f)
            lineTo(w * 0.685f, h * 0.375f)
            lineTo(w * 0.658f, h * 0.505f)
            lineTo(w * 0.342f, h * 0.505f)
            close()
        }
        drawGlass(windshield, h * 0.37f, h * 0.51f, true)

        // Rear black louvered engine deck & twin dark reactor vents
        val louverRect = RectF(w * 0.345f, h * 0.675f, w * 0.655f, h * 0.845f)
        val deckPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(24, 30, 40)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(louverRect, size * 0.016f, size * 0.016f, deckPaint)

        // Horizontal engine louver slats
        val slatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(71, 85, 105)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.01f).coerceAtLeast(0.9f)
        }
        for (row in 0..3) {
            val y = h * (0.70f + row * 0.032f)
            canvas.drawLine(w * 0.365f, y, w * 0.635f, y, slatPaint)
        }

        // Twin rear reactor exhaust vents protruding at the rear deck
        val ventFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(34, 42, 56)
            style = Paint.Style.FILL
        }
        val ventBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (fluxSurging) Color.rgb(56, 229, 255) else Color.rgb(148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        val leftVent = RectF(w * 0.34f, h * 0.785f, w * 0.455f, h * 0.892f)
        val rightVent = RectF(w * 0.545f, h * 0.785f, w * 0.66f, h * 0.892f)
        canvas.drawRoundRect(leftVent, size * 0.015f, size * 0.015f, ventFill)
        canvas.drawRoundRect(rightVent, size * 0.015f, size * 0.015f, ventFill)
        canvas.drawRoundRect(leftVent, size * 0.015f, size * 0.015f, ventBorder)
        canvas.drawRoundRect(rightVent, size * 0.015f, size * 0.015f, ventBorder)

        // Glowing cyan flux bands wrapping along both fenders & rear deck
        val fluxGlowAlpha = when {
            surgePulse -> 235
            fluxSurging -> 185
            else -> 130
        }
        val fluxGlowWidth = (size * when {
            surgePulse -> 0.048f
            fluxSurging -> 0.038f
            else -> 0.026f
        }).coerceAtLeast(2.2f)

        val fluxGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(fluxGlowAlpha, 0, 229, 255)
            style = Paint.Style.STROKE
            strokeWidth = fluxGlowWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fluxCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (surgePulse) Color.rgb(236, 254, 255) else Color.rgb(56, 232, 255)
            style = Paint.Style.STROKE
            strokeWidth = (size * (if (fluxSurging) 0.020f else 0.015f)).coerceAtLeast(1.4f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val leftFluxBand = Path().apply {
            moveTo(w * 0.292f, h * 0.24f)
            lineTo(w * 0.285f, h * 0.825f)
            lineTo(w * 0.34f, h * 0.845f)
        }
        val rightFluxBand = Path().apply {
            moveTo(w * 0.708f, h * 0.24f)
            lineTo(w * 0.715f, h * 0.825f)
            lineTo(w * 0.66f, h * 0.845f)
        }
        canvas.drawPath(leftFluxBand, fluxGlowPaint)
        canvas.drawPath(rightFluxBand, fluxGlowPaint)
        canvas.drawPath(leftFluxBand, fluxCorePaint)
        canvas.drawPath(rightFluxBand, fluxCorePaint)

        // Standard front headlights (Night beams ON / Daytime DRL OFF) + crimson rear taillights
        drawHeadlights(0.305f, 0.42f, 0.175f, 0.175f)
        drawTaillights(0.30f, 0.43f, 0.896f, 0.896f)
    }

    // ── Shared ~3 Hz Bogey-Reactive Crimson Strobe Beacon ─────────────────────────────────

    private fun drawRedStrobeBeacon(
        canvas: Canvas,
        x: Float,
        y: Float,
        size: Int,
        isAlertActive: Boolean,
        isFlashOn: Boolean
    ) {
        val domeRadius = (size * 0.032f).coerceAtLeast(2.8f)
        if (isAlertActive && isFlashOn) {
            // High-intensity crimson strobe bloom
            val haloRadius = size * 0.115f
            val strobeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = RadialGradient(
                    x, y, haloRadius,
                    intArrayOf(
                        Color.argb(255, 255, 235, 238),
                        Color.argb(240, 255, 23, 68),
                        Color.argb(120, 239, 68, 68),
                        Color.argb(0, 239, 68, 68)
                    ),
                    floatArrayOf(0f, 0.28f, 0.62f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawCircle(x, y, haloRadius, strobeGlow)

            val hotCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 255, 255)
                style = Paint.Style.FILL
            }
            canvas.drawCircle(x, y, domeRadius * 0.72f, hotCore)
        } else {
            // Unlit / dark ruby dormant beacon dome
            val dormantFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isAlertActive) Color.rgb(120, 18, 28) else Color.rgb(64, 22, 28)
                style = Paint.Style.FILL
            }
            val dormantRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(1f)
            }
            canvas.drawCircle(x, y, domeRadius, dormantFill)
            canvas.drawCircle(x, y, domeRadius, dormantRim)
        }
    }
}
