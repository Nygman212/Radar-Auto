package com.example.overlays

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleSoftTopColor
import com.example.state.CustomColorHexUtils
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.GenericRoofStyle
import com.example.state.HeadlightTemp
import com.example.state.LucidRoofArchTrim
import com.example.state.LucidRoofStyle
import com.example.state.ModelPaintSwatch
import com.example.state.MustangBodyStyle
import com.example.state.PaintFinish
import com.example.state.PickupBedLength
import com.example.state.PickupCabStyle
import com.example.state.ReactiveAlertHaloStage
import com.example.state.RoofCargoBoxStyle
import com.example.state.SunroofPanelType
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleStripeStyle
import kotlin.math.roundToInt

/**
 * Top-down silhouette geometry and model-specific interior/roof/trim renderers for:
 * - 5 Featured Models: Mustang Convertible (soft-top & open cabin), BMW E93 (body-color 3-piece
 *   retractable hardtop & open cabin), Lucid Air (Glass Canopy vs. Solid Metal + Platinum Chrome
 *   vs. Stealth Dark arches), Ford Flex (Body-Color 4-pane Vista Roof vs. Gloss Black cap + rails)
 * - 10 Modular Generic Archetypes (Garage 2.0):
 *   1. Station Wagon (sleek tapered longroof profile, distinct from boxy Ford Flex)
 *   2. Sedan (classic 3-box 4-door saloon)
 *   3. Hot Hatch (compact wide-stance 2-box performance hatch + Rear Hatch Spoiler mod)
 *   4. Sports Coupe / Supercar (pinched-waist exotic coupe + Rear Wing mod)
 *   5. Muscle Car (chiselled long-hood V8 coupe + Hood Scoop mod)
 *   6. Convertible / Roadster (2-door open-air roadster with soft top & leather interior)
 *   7. Crossover / EV Fastback (modern sculpted coupe-crossover)
 *   8. SUV / 4x4 (full-size utility 4x4 + Roof Rack & Rear Spare mod)
 *   9. Pickup Truck (4 dynamic Cab Style x Bed Length combinations + Tonneau Cover vs. Open Bed)
 *   10. Motorcycle (single-track sportbike + Rider Helmet Color + single center headlamp & taillight)
 */
internal object VehicleAvatarSilhouetteRenderer {

    // ── Paint Finish Shaders & Overlays (Gloss | Matte | Metallic) ───────────────────────

    private fun blendColor(fromArgb: Int, toArgb: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        val r = (Color.red(fromArgb) + (Color.red(toArgb) - Color.red(fromArgb)) * t).roundToInt().coerceIn(0, 255)
        val g = (Color.green(fromArgb) + (Color.green(toArgb) - Color.green(fromArgb)) * t).roundToInt().coerceIn(0, 255)
        val b = (Color.blue(fromArgb) + (Color.blue(toArgb) - Color.blue(fromArgb)) * t).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    /**
     * Builds a finish-specific horizontal body contour shader for [PaintFinish]:
     * - [PaintFinish.GLOSS]: High-contrast clear-coat contour with a crisp specular crown.
     * - [PaintFinish.MATTE]: Flat/satin low-contrast shading with specular peaks suppressed.
     * - [PaintFinish.METALLIC]: Multi-stop luminous metallic gradient across the body width.
     */
    fun buildBodyPaintShader(
        leftX: Float,
        rightX: Float,
        centerY: Float,
        swatch: ModelPaintSwatch,
        paintFinish: PaintFinish
    ): Shader = when (paintFinish) {
        PaintFinish.GLOSS -> {
            val crispPeak = blendColor(swatch.highlightArgb, Color.WHITE, if (swatch.isLightPaint) 0.35f else 0.24f)
            LinearGradient(
                leftX, centerY,
                rightX, centerY,
                intArrayOf(
                    swatch.shadowArgb,
                    swatch.midtoneArgb,
                    crispPeak,
                    swatch.baseArgb,
                    swatch.shadowArgb
                ),
                floatArrayOf(0f, 0.30f, 0.48f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        PaintFinish.MATTE -> {
            // Flat/satin low-contrast fill: pull shadows & highlights closely toward baseArgb
            val matteEdge = blendColor(swatch.shadowArgb, swatch.baseArgb, 0.56f)
            val matteMid = blendColor(swatch.baseArgb, swatch.midtoneArgb, 0.35f)
            val matteCrown = blendColor(swatch.baseArgb, swatch.highlightArgb, 0.22f)
            LinearGradient(
                leftX, centerY,
                rightX, centerY,
                intArrayOf(
                    matteEdge,
                    matteMid,
                    matteCrown,
                    matteMid,
                    matteEdge
                ),
                floatArrayOf(0f, 0.24f, 0.50f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        PaintFinish.METALLIC -> {
            val metallicSpark = blendColor(swatch.highlightArgb, Color.WHITE, if (swatch.isLightPaint) 0.42f else 0.32f)
            val deepMetallicFlank = blendColor(swatch.shadowArgb, Color.BLACK, 0.14f)
            LinearGradient(
                leftX, centerY,
                rightX, centerY,
                intArrayOf(
                    deepMetallicFlank,
                    swatch.baseArgb,
                    swatch.midtoneArgb,
                    metallicSpark,
                    swatch.highlightArgb,
                    swatch.baseArgb,
                    deepMetallicFlank
                ),
                floatArrayOf(0f, 0.16f, 0.34f, 0.48f, 0.62f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
        }
    }

    /**
     * Renders finish-specific top-down specular/sheen overlays clipped strictly to [bodyPath]:
     * - [PaintFinish.GLOSS]: Crisp wet-look specular clear-coat reflection ribbon & subtle body reflection.
     * - [PaintFinish.MATTE]: Specular highlights suppressed; subtle satin longitudinal velvet diffusion.
     * - [PaintFinish.METALLIC]: Richer luminous metallic sheen gradient across hood, roof, and fenders
     *   (simplifies fine micro-sheen contours cleanly when `compactMode == true`).
     */
    fun drawBodyPaintFinishOverlay(
        canvas: Canvas,
        bodyPath: Path,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        paintFinish: PaintFinish,
        compactMode: Boolean
    ) {
        canvas.save()
        canvas.clipPath(bodyPath)
        when (paintFinish) {
            PaintFinish.MATTE -> {
                // Suppress all specular highlights; apply a subtle low-contrast satin velvet wash
                val satinDiffusionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        cx, h * 0.14f,
                        cx, h * 0.94f,
                        intArrayOf(
                            Color.argb(18, 255, 255, 255),
                            Color.argb(0, 128, 128, 128),
                            Color.argb(26, 15, 23, 42)
                        ),
                        floatArrayOf(0f, 0.52f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, w, h, satinDiffusionPaint)
            }
            PaintFinish.GLOSS -> {
                // Crisp clear-coat longitudinal reflection across hood, roof, and rear deck
                val clearCoatAlpha = if (swatch.isLightPaint) 58 else 72
                val clearCoatReflection = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        cx, h * 0.14f,
                        cx, h * 0.92f,
                        intArrayOf(
                            Color.argb(clearCoatAlpha, 255, 255, 255),
                            Color.argb(12, 255, 255, 255),
                            Color.argb(clearCoatAlpha - 14, 255, 255, 255),
                            Color.argb(0, 255, 255, 255)
                        ),
                        floatArrayOf(0f, 0.36f, 0.62f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(w * 0.24f, h * 0.14f, w * 0.76f, h * 0.92f, clearCoatReflection)

                if (!compactMode) {
                    // Sharp wet-look specular highlight ribbon along the left-center crown
                    val specularRibbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        shader = LinearGradient(
                            w * 0.41f, h * 0.16f,
                            w * 0.49f, h * 0.16f,
                            intArrayOf(
                                Color.argb(0, 255, 255, 255),
                                Color.argb(if (swatch.isLightPaint) 70 else 92, 255, 255, 255),
                                Color.argb(0, 255, 255, 255)
                            ),
                            floatArrayOf(0f, 0.5f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRoundRect(
                        RectF(w * 0.41f, h * 0.17f, w * 0.49f, h * 0.89f),
                        size * 0.02f,
                        size * 0.02f,
                        specularRibbonPaint
                    )
                }
            }
            PaintFinish.METALLIC -> {
                // Luminous metallic sheen across hood, roof arch, and rear fenders
                val metallicPeak = blendColor(swatch.highlightArgb, Color.WHITE, 0.45f)
                val sheenAlpha = if (swatch.isLightPaint) 78 else 96
                val peakColor = Color.argb(
                    sheenAlpha,
                    Color.red(metallicPeak),
                    Color.green(metallicPeak),
                    Color.blue(metallicPeak)
                )
                val midSheenColor = Color.argb(
                    sheenAlpha / 3,
                    Color.red(swatch.highlightArgb),
                    Color.green(swatch.highlightArgb),
                    Color.blue(swatch.highlightArgb)
                )
                val shadowDepthColor = Color.argb(
                    44,
                    Color.red(swatch.shadowArgb),
                    Color.green(swatch.shadowArgb),
                    Color.blue(swatch.shadowArgb)
                )
                val metallicLongitudinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        cx, h * 0.14f,
                        cx, h * 0.93f,
                        intArrayOf(
                            peakColor,
                            midSheenColor,
                            shadowDepthColor,
                            peakColor,
                            midSheenColor,
                            shadowDepthColor
                        ),
                        floatArrayOf(0f, 0.24f, 0.40f, 0.58f, 0.78f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(w * 0.22f, h * 0.14f, w * 0.78f, h * 0.93f, metallicLongitudinalPaint)

                // Simplify micro-sheen fender/hood highlights cleanly when compactMode == true
                if (!compactMode) {
                    val microSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(if (swatch.isLightPaint) 72 else 95, 255, 255, 255)
                        style = Paint.Style.STROKE
                        strokeWidth = (size * 0.015f).coerceAtLeast(1.1f)
                        strokeCap = Paint.Cap.ROUND
                    }
                    // Left & right metallic fender & hood crown micro-sheen arcs
                    val leftFenderSheen = Path().apply {
                        moveTo(w * 0.33f, h * 0.20f)
                        quadTo(w * 0.30f, h * 0.48f, w * 0.33f, h * 0.84f)
                    }
                    val rightFenderSheen = Path().apply {
                        moveTo(w * 0.67f, h * 0.20f)
                        quadTo(w * 0.70f, h * 0.48f, w * 0.67f, h * 0.84f)
                    }
                    canvas.drawPath(leftFenderSheen, microSheenPaint)
                    canvas.drawPath(rightFenderSheen, microSheenPaint)
                }
            }
        }
        canvas.restore()
    }

    // ── Featured & Generic Body Silhouette Paths ──────────────────────────────────────────

    fun buildBmwE93BodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            // Classic balanced 2-door BMW E93 coupe/convertible stance
            moveTo(cx, h * 0.155f)
            cubicTo(w * 0.605f, h * 0.155f, w * 0.69f, h * 0.175f, w * 0.715f, h * 0.245f)
            cubicTo(w * 0.728f, h * 0.40f, w * 0.728f, h * 0.62f, w * 0.725f, h * 0.80f)
            cubicTo(w * 0.722f, h * 0.88f, w * 0.688f, h * 0.908f, w * 0.62f, h * 0.916f)
            quadTo(cx, h * 0.926f, w * 0.38f, h * 0.916f)
            cubicTo(w * 0.312f, h * 0.908f, w * 0.278f, h * 0.88f, w * 0.275f, h * 0.80f)
            cubicTo(w * 0.272f, h * 0.62f, w * 0.272f, h * 0.40f, w * 0.285f, h * 0.245f)
            cubicTo(w * 0.31f, h * 0.175f, w * 0.395f, h * 0.155f, cx, h * 0.155f)
            close()
        }
    }

    fun buildLucidAirBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            // Ultra-sleek aerodynamic luxury fastback sedan silhouette
            moveTo(cx, h * 0.14f)
            cubicTo(w * 0.61f, h * 0.14f, w * 0.695f, h * 0.17f, w * 0.722f, h * 0.255f)
            cubicTo(w * 0.742f, h * 0.41f, w * 0.742f, h * 0.62f, w * 0.724f, h * 0.79f)
            cubicTo(w * 0.708f, h * 0.885f, w * 0.655f, h * 0.918f, w * 0.59f, h * 0.926f)
            quadTo(cx, h * 0.935f, w * 0.41f, h * 0.926f)
            cubicTo(w * 0.345f, h * 0.918f, w * 0.292f, h * 0.885f, w * 0.276f, h * 0.79f)
            cubicTo(w * 0.258f, h * 0.62f, w * 0.258f, h * 0.41f, w * 0.278f, h * 0.255f)
            cubicTo(w * 0.305f, h * 0.17f, w * 0.39f, h * 0.14f, cx, h * 0.14f)
            close()
        }
    }

    /**
     * 1. Station Wagon: Sleek European sport-estate longroof profile with tapered nose,
     * sculpted D-pillar taper, and aerodynamic tail — visually distinct from the boxy Ford Flex.
     */
    fun buildStationWagonBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.145f)
            cubicTo(w * 0.60f, h * 0.145f, w * 0.688f, h * 0.172f, w * 0.718f, h * 0.25f)
            cubicTo(w * 0.732f, h * 0.38f, w * 0.732f, h * 0.68f, w * 0.716f, h * 0.835f)
            cubicTo(w * 0.704f, h * 0.902f, w * 0.658f, h * 0.926f, w * 0.585f, h * 0.934f)
            quadTo(cx, h * 0.942f, w * 0.415f, h * 0.934f)
            cubicTo(w * 0.342f, h * 0.926f, w * 0.296f, h * 0.902f, w * 0.284f, h * 0.835f)
            cubicTo(w * 0.268f, h * 0.68f, w * 0.268f, h * 0.38f, w * 0.282f, h * 0.25f)
            cubicTo(w * 0.312f, h * 0.172f, w * 0.40f, h * 0.145f, cx, h * 0.145f)
            close()
        }
    }

    /**
     * 2. Sedan: Balanced 3-box four-door touring sedan silhouette.
     */
    fun buildGenericSedanBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.16f)
            cubicTo(w * 0.61f, h * 0.16f, w * 0.70f, h * 0.185f, w * 0.725f, h * 0.26f)
            lineTo(w * 0.73f, h * 0.81f)
            cubicTo(w * 0.728f, h * 0.882f, w * 0.69f, h * 0.908f, w * 0.625f, h * 0.914f)
            quadTo(cx, h * 0.924f, w * 0.375f, h * 0.914f)
            cubicTo(w * 0.31f, h * 0.908f, w * 0.272f, h * 0.882f, w * 0.27f, h * 0.81f)
            lineTo(w * 0.275f, h * 0.26f)
            cubicTo(w * 0.30f, h * 0.185f, w * 0.39f, h * 0.16f, cx, h * 0.16f)
            close()
        }
    }

    /**
     * 3. Hot Hatch: Compact, wide-track 2-box performance hatchback with flared arches and Kammback tail.
     */
    fun buildHotHatchBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.185f)
            cubicTo(w * 0.615f, h * 0.185f, w * 0.715f, h * 0.21f, w * 0.738f, h * 0.29f)
            cubicTo(w * 0.748f, h * 0.44f, w * 0.752f, h * 0.66f, w * 0.742f, h * 0.815f)
            cubicTo(w * 0.734f, h * 0.875f, w * 0.692f, h * 0.896f, w * 0.62f, h * 0.902f)
            quadTo(cx, h * 0.908f, w * 0.38f, h * 0.902f)
            cubicTo(w * 0.308f, h * 0.896f, w * 0.266f, h * 0.875f, w * 0.258f, h * 0.815f)
            cubicTo(w * 0.248f, h * 0.66f, w * 0.252f, h * 0.44f, w * 0.262f, h * 0.29f)
            cubicTo(w * 0.285f, h * 0.21f, w * 0.385f, h * 0.185f, cx, h * 0.185f)
            close()
        }
    }

    /**
     * 4. Sports Coupe / Supercar: Pinched aero waist, pointed nose splitter, and dramatic rear haunches.
     */
    fun buildSportsCoupeBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.142f)
            cubicTo(w * 0.59f, h * 0.145f, w * 0.695f, h * 0.18f, w * 0.728f, h * 0.275f)
            cubicTo(w * 0.74f, h * 0.36f, w * 0.695f, h * 0.48f, w * 0.705f, h * 0.56f)
            cubicTo(w * 0.72f, h * 0.65f, w * 0.762f, h * 0.72f, w * 0.752f, h * 0.825f)
            cubicTo(w * 0.742f, h * 0.892f, w * 0.69f, h * 0.916f, w * 0.61f, h * 0.922f)
            quadTo(cx, h * 0.93f, w * 0.39f, h * 0.922f)
            cubicTo(w * 0.31f, h * 0.916f, w * 0.258f, h * 0.892f, w * 0.248f, h * 0.825f)
            cubicTo(w * 0.238f, h * 0.72f, w * 0.28f, h * 0.65f, w * 0.295f, h * 0.56f)
            cubicTo(w * 0.305f, h * 0.48f, w * 0.26f, h * 0.36f, w * 0.272f, h * 0.275f)
            cubicTo(w * 0.305f, h * 0.18f, w * 0.41f, h * 0.145f, cx, h * 0.142f)
            close()
        }
    }

    /**
     * 5. Muscle Car: Chiselled flat-brow nose, long V8 hood, Coke-bottle quarter panels, and squared tail.
     */
    fun buildMuscleCarBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(w * 0.33f, h * 0.152f)
            quadTo(cx, h * 0.144f, w * 0.67f, h * 0.152f)
            cubicTo(w * 0.718f, h * 0.162f, w * 0.738f, h * 0.205f, w * 0.738f, h * 0.28f)
            cubicTo(w * 0.738f, h * 0.41f, w * 0.718f, h * 0.52f, w * 0.722f, h * 0.60f)
            cubicTo(w * 0.728f, h * 0.69f, w * 0.748f, h * 0.75f, w * 0.744f, h * 0.855f)
            cubicTo(w * 0.742f, h * 0.905f, w * 0.708f, h * 0.922f, w * 0.65f, h * 0.924f)
            lineTo(w * 0.35f, h * 0.924f)
            cubicTo(w * 0.292f, h * 0.922f, w * 0.258f, h * 0.905f, w * 0.256f, h * 0.855f)
            cubicTo(w * 0.252f, h * 0.75f, w * 0.272f, h * 0.69f, w * 0.278f, h * 0.60f)
            cubicTo(w * 0.282f, h * 0.52f, w * 0.262f, h * 0.41f, w * 0.262f, h * 0.28f)
            cubicTo(w * 0.262f, h * 0.205f, w * 0.282f, h * 0.162f, w * 0.33f, h * 0.152f)
            close()
        }
    }

    /**
     * 6. Convertible / Roadster: Nimble 2-door open-top roadster silhouette with rounded rear deck.
     */
    fun buildConvertibleRoadsterBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.158f)
            cubicTo(w * 0.60f, h * 0.158f, w * 0.69f, h * 0.185f, w * 0.714f, h * 0.265f)
            cubicTo(w * 0.726f, h * 0.40f, w * 0.712f, h * 0.56f, w * 0.724f, h * 0.71f)
            cubicTo(w * 0.73f, h * 0.825f, w * 0.692f, h * 0.898f, w * 0.61f, h * 0.912f)
            quadTo(cx, h * 0.924f, w * 0.39f, h * 0.912f)
            cubicTo(w * 0.308f, h * 0.898f, w * 0.27f, h * 0.825f, w * 0.276f, h * 0.71f)
            cubicTo(w * 0.288f, h * 0.56f, w * 0.274f, h * 0.40f, w * 0.286f, h * 0.265f)
            cubicTo(w * 0.31f, h * 0.185f, w * 0.40f, h * 0.158f, cx, h * 0.158f)
            close()
        }
    }

    /**
     * 7. Crossover / EV Fastback: Sculpted modern CUV with wide shoulders and tapered fastback tail.
     */
    fun buildCrossoverFastbackBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.16f)
            cubicTo(w * 0.62f, h * 0.16f, w * 0.715f, h * 0.19f, w * 0.742f, h * 0.27f)
            cubicTo(w * 0.756f, h * 0.42f, w * 0.754f, h * 0.62f, w * 0.736f, h * 0.785f)
            cubicTo(w * 0.722f, h * 0.875f, w * 0.672f, h * 0.908f, w * 0.595f, h * 0.918f)
            quadTo(cx, h * 0.928f, w * 0.405f, h * 0.918f)
            cubicTo(w * 0.328f, h * 0.908f, w * 0.278f, h * 0.875f, w * 0.264f, h * 0.785f)
            cubicTo(w * 0.246f, h * 0.62f, w * 0.244f, h * 0.42f, w * 0.258f, h * 0.27f)
            cubicTo(w * 0.285f, h * 0.19f, w * 0.38f, h * 0.16f, cx, h * 0.16f)
            close()
        }
    }

    /**
     * 8. SUV / 4x4: Commanding full-size utility SUV with squared shoulders.
     */
    fun buildGenericSuvBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            moveTo(cx, h * 0.155f)
            cubicTo(w * 0.63f, h * 0.155f, w * 0.73f, h * 0.18f, w * 0.752f, h * 0.255f)
            lineTo(w * 0.755f, h * 0.835f)
            cubicTo(w * 0.755f, h * 0.892f, w * 0.715f, h * 0.916f, w * 0.648f, h * 0.922f)
            quadTo(cx, h * 0.93f, w * 0.352f, h * 0.922f)
            cubicTo(w * 0.285f, h * 0.916f, w * 0.245f, h * 0.892f, w * 0.245f, h * 0.835f)
            lineTo(w * 0.248f, h * 0.255f)
            cubicTo(w * 0.27f, h * 0.18f, w * 0.37f, h * 0.155f, cx, h * 0.155f)
            close()
        }
    }

    /**
     * 9. Pickup Truck: Dynamically adjusts overall truck length and cab-to-bed split for all 4
     * `PickupCabStyle` (Crew Cab / Regular Cab) x `PickupBedLength` (Short Bed / Long Bed) combinations.
     */
    internal data class PickupDimensions(
        val topY: Float,
        val bottomY: Float,
        val windshieldTopY: Float,
        val windshieldBottomY: Float,
        val cabRoofTopY: Float,
        val cabRoofBottomY: Float,
        val rearWindowTopY: Float,
        val rearWindowBottomY: Float,
        val bedTopY: Float,
        val bedBottomY: Float
    )

    internal fun resolvePickupDimensions(
        cabStyle: PickupCabStyle,
        bedLength: PickupBedLength
    ): PickupDimensions = when (cabStyle) {
        PickupCabStyle.CREW_CAB -> when (bedLength) {
            PickupBedLength.SHORT_BED -> PickupDimensions(
                topY = 0.148f,
                bottomY = 0.928f,
                windshieldTopY = 0.312f,
                windshieldBottomY = 0.415f,
                cabRoofTopY = 0.420f,
                cabRoofBottomY = 0.618f,
                rearWindowTopY = 0.620f,
                rearWindowBottomY = 0.648f,
                bedTopY = 0.662f,
                bedBottomY = 0.892f
            )
            PickupBedLength.LONG_BED -> PickupDimensions(
                topY = 0.125f,
                bottomY = 0.952f,
                windshieldTopY = 0.275f,
                windshieldBottomY = 0.372f,
                cabRoofTopY = 0.377f,
                cabRoofBottomY = 0.562f,
                rearWindowTopY = 0.564f,
                rearWindowBottomY = 0.590f,
                bedTopY = 0.604f,
                bedBottomY = 0.918f
            )
        }
        PickupCabStyle.REGULAR_CAB -> when (bedLength) {
            PickupBedLength.SHORT_BED -> PickupDimensions(
                topY = 0.165f,
                bottomY = 0.905f,
                windshieldTopY = 0.328f,
                windshieldBottomY = 0.425f,
                cabRoofTopY = 0.430f,
                cabRoofBottomY = 0.542f,
                rearWindowTopY = 0.544f,
                rearWindowBottomY = 0.570f,
                bedTopY = 0.585f,
                bedBottomY = 0.870f
            )
            PickupBedLength.LONG_BED -> PickupDimensions(
                topY = 0.140f,
                bottomY = 0.942f,
                windshieldTopY = 0.300f,
                windshieldBottomY = 0.398f,
                cabRoofTopY = 0.403f,
                cabRoofBottomY = 0.515f,
                rearWindowTopY = 0.517f,
                rearWindowBottomY = 0.542f,
                bedTopY = 0.556f,
                bedBottomY = 0.908f
            )
        }
    }

    fun buildGenericPickupBodyPath(
        w: Float,
        h: Float,
        appearance: VehicleAvatarAppearance? = null
    ): Path {
        val dims = resolvePickupDimensions(
            cabStyle = appearance?.pickupCabStyle ?: PickupCabStyle.CREW_CAB,
            bedLength = appearance?.pickupBedLength ?: PickupBedLength.SHORT_BED
        )
        val rect = RectF(w * 0.245f, h * dims.topY, w * 0.755f, h * dims.bottomY)
        return Path().apply {
            addRoundRect(rect, w * 0.072f, h * 0.044f, Path.Direction.CW)
        }
    }

    /**
     * 10. Motorcycle: Single-track sport motorcycle silhouette with front fairing, sculpted fuel tank,
     * rider shoulders, and tapered tail section.
     */
    fun buildMotorcycleBodyPath(w: Float, h: Float): Path {
        val cx = w * 0.5f
        return Path().apply {
            // Front fairing nose cone -> sculpted tank -> rider torso -> tapered tail cowl
            moveTo(cx, h * 0.195f)
            cubicTo(w * 0.56f, h * 0.195f, w * 0.61f, h * 0.245f, w * 0.62f, h * 0.33f)
            cubicTo(w * 0.625f, h * 0.40f, w * 0.595f, h * 0.45f, w * 0.635f, h * 0.51f)
            cubicTo(w * 0.655f, h * 0.56f, w * 0.635f, h * 0.64f, w * 0.585f, h * 0.70f)
            cubicTo(w * 0.57f, h * 0.77f, w * 0.555f, h * 0.845f, cx, h * 0.875f)
            cubicTo(w * 0.445f, h * 0.845f, w * 0.43f, h * 0.77f, w * 0.415f, h * 0.70f)
            cubicTo(w * 0.365f, h * 0.64f, w * 0.345f, h * 0.56f, w * 0.365f, h * 0.51f)
            cubicTo(w * 0.405f, h * 0.45f, w * 0.375f, h * 0.40f, w * 0.38f, h * 0.33f)
            cubicTo(w * 0.39f, h * 0.245f, w * 0.44f, h * 0.195f, cx, h * 0.195f)
            close()
        }
    }

    // ── Featured Model Detail Renderers ────────────────────────────────────────────────────

    fun drawMustangConvertibleDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        topDown: Boolean,
        headlightsOn: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false
    ) {
        if (!compactMode) {
            // Long sculpted coupe hood vents
            val ventPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(135, 30, 41, 59) else Color.argb(165, 8, 13, 24)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(RectF(w * 0.355f, h * 0.265f, w * 0.405f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
            canvas.drawRoundRect(RectF(w * 0.595f, h * 0.265f, w * 0.645f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
        }

        // Swept convertible windshield frame
        val windshield = Path().apply {
            moveTo(w * 0.34f, h * 0.41f)
            quadTo(cx, h * 0.375f, w * 0.66f, h * 0.41f)
            lineTo(w * 0.64f, h * 0.505f)
            quadTo(cx, h * 0.488f, w * 0.36f, h * 0.505f)
            close()
        }
        drawGlass(windshield, h * 0.375f, h * 0.51f, !compactMode)

        if (topDown) {
            drawOpenConvertibleCabin(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                interior = appearance.convertibleInteriorColor,
                cabinTopY = h * 0.50f,
                cabinBottomY = h * 0.79f,
                bootColorArgb = appearance.convertibleSoftTopColor.baseArgb,
                compactMode = compactMode
            )
        } else {
            drawMustangSoftTopRoof(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                softTop = appearance.convertibleSoftTopColor,
                drawGlass = drawGlass,
                compactMode = compactMode
            )
        }

        if (!compactMode) {
            // Rear deck spoiler lip
            val spoilerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 15, 23, 42)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.018f).coerceAtLeast(1.3f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.315f, h * 0.872f, w * 0.685f, h * 0.872f, spoilerPaint)
        }

        drawHeadlights(0.315f, 0.405f, 0.195f, 0.18f)
        drawTaillights(0.32f, 0.43f, 0.902f, 0.905f)
    }

    private fun drawMustangSoftTopRoof(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        softTop: ConvertibleSoftTopColor,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        compactMode: Boolean = false
    ) {
        val topPath = Path().apply {
            moveTo(w * 0.355f, h * 0.502f)
            quadTo(cx, h * 0.488f, w * 0.645f, h * 0.502f)
            lineTo(w * 0.645f, h * 0.782f)
            quadTo(cx, h * 0.798f, w * 0.355f, h * 0.782f)
            close()
        }
        val fabricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                w * 0.34f, h * 0.64f,
                w * 0.66f, h * 0.64f,
                intArrayOf(softTop.seamArgb, softTop.baseArgb, softTop.highlightArgb, softTop.baseArgb, softTop.seamArgb),
                floatArrayOf(0f, 0.22f, 0.50f, 0.78f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(topPath, fabricPaint)

        if (!compactMode) {
            // Subtle convertible fabric bow ribs & perimeter welt
            val bowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (softTop.isLightFabric) Color.argb(120, 71, 85, 105) else Color.argb(120, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.010f).coerceAtLeast(0.9f)
            }
            canvas.drawLine(w * 0.365f, h * 0.575f, w * 0.635f, h * 0.575f, bowPaint)
            canvas.drawLine(w * 0.365f, h * 0.655f, w * 0.635f, h * 0.655f, bowPaint)
        }

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = softTop.seamArgb
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        canvas.drawPath(topPath, borderPaint)

        // Compact soft-top rear window
        val rearWindow = Path().apply {
            moveTo(w * 0.39f, h * 0.708f)
            lineTo(w * 0.61f, h * 0.708f)
            lineTo(w * 0.60f, h * 0.768f)
            quadTo(cx, h * 0.778f, w * 0.40f, h * 0.768f)
            close()
        }
        drawGlass(rearWindow, h * 0.705f, h * 0.78f, false)
    }

    fun drawBmwE93Details(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        topDown: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false
    ) {
        if (!compactMode) {
            // Signature BMW E93 long sculpted hood power lines + twin-kidney nose hint
            val creaseColor = if (swatch.isLightPaint) Color.argb(105, 51, 65, 85) else Color.argb(125, 191, 219, 254)
            val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = creaseColor
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.415f, h * 0.175f, w * 0.365f, h * 0.385f, creasePaint)
            canvas.drawLine(w * 0.585f, h * 0.175f, w * 0.635f, h * 0.385f, creasePaint)

            // Subtle BMW twin kidney grille outline at leading nose edge
            val grillePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(175, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1f)
            }
            canvas.drawRoundRect(RectF(w * 0.425f, h * 0.160f, w * 0.492f, h * 0.178f), size * 0.008f, size * 0.008f, grillePaint)
            canvas.drawRoundRect(RectF(w * 0.508f, h * 0.160f, w * 0.575f, h * 0.178f), size * 0.008f, size * 0.008f, grillePaint)
        }

        // E93 raked windshield
        val windshield = Path().apply {
            moveTo(w * 0.33f, h * 0.405f)
            quadTo(cx, h * 0.378f, w * 0.67f, h * 0.405f)
            lineTo(w * 0.65f, h * 0.502f)
            quadTo(cx, h * 0.486f, w * 0.35f, h * 0.502f)
            close()
        }
        drawGlass(windshield, h * 0.378f, h * 0.505f, !compactMode)

        if (topDown) {
            // Retracted hardtop stowed seamlessly inside rear trunk — render open cabin in chosen leather color
            drawOpenConvertibleCabin(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                interior = appearance.convertibleInteriorColor,
                cabinTopY = h * 0.498f,
                cabinBottomY = h * 0.778f,
                bootColorArgb = swatch.shadowArgb,
                compactMode = compactMode
            )
            if (!compactMode) {
                // E93 hardtop tonneau decklid seam behind headrests
                val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (swatch.isLightPaint) Color.argb(120, 51, 65, 85) else Color.argb(125, 226, 232, 240)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                }
                canvas.drawLine(w * 0.315f, h * 0.798f, w * 0.685f, h * 0.798f, seamPaint)
            }
        } else {
            // Closed E93 Retractable Hardtop ALWAYS painted in exact exterior body color
            val hardtopPath = Path().apply {
                moveTo(w * 0.352f, h * 0.502f)
                quadTo(cx, h * 0.488f, w * 0.648f, h * 0.502f)
                lineTo(w * 0.642f, h * 0.695f)
                quadTo(cx, h * 0.688f, w * 0.358f, h * 0.695f)
                close()
            }
            val hardtopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = buildBodyPaintShader(
                    leftX = w * 0.34f,
                    rightX = w * 0.66f,
                    centerY = h * 0.60f,
                    swatch = swatch,
                    paintFinish = appearance.paintFinish
                )
            }
            canvas.drawPath(hardtopPath, hardtopPaint)

            // Signature 3-piece retractable hardtop fold seam lines & roof perimeter outline
            val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(145, 51, 65, 85) else Color.argb(150, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            }
            canvas.drawPath(hardtopPath, seamPaint)
            if (!compactMode) {
                canvas.drawLine(w * 0.356f, h * 0.595f, w * 0.644f, h * 0.595f, seamPaint)
            }

            // E93 rear hardtop glass panel
            val rearGlass = Path().apply {
                moveTo(w * 0.362f, h * 0.698f)
                quadTo(cx, h * 0.690f, w * 0.638f, h * 0.698f)
                lineTo(w * 0.620f, h * 0.798f)
                quadTo(cx, h * 0.812f, w * 0.380f, h * 0.798f)
                close()
            }
            drawGlass(rearGlass, h * 0.69f, h * 0.812f, false)
        }

        // BMW Corona-ring inspired headlamps + crisp L-shaped rear taillights
        drawHeadlights(0.305f, 0.398f, 0.195f, 0.182f)
        drawTaillights(0.305f, 0.425f, 0.896f, 0.902f)
    }

    fun drawLucidAirDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        headlightsOn: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        compactMode: Boolean = false
    ) {
        if (!compactMode) {
            // Sculpted aero hood lines
            val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(90, 51, 65, 85) else Color.argb(115, 191, 219, 254)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.365f, h * 0.21f, w * 0.34f, h * 0.35f, creasePaint)
            canvas.drawLine(w * 0.635f, h * 0.21f, w * 0.66f, h * 0.35f, creasePaint)
        }

        // Roof Style: Glass Canopy (sweeping panoramic canopy) vs Solid Metal (body-color)
        if (appearance.lucidRoofStyle == LucidRoofStyle.GLASS_CANOPY) {
            val fullCanopy = Path().apply {
                moveTo(w * 0.33f, h * 0.36f)
                quadTo(cx, h * 0.32f, w * 0.67f, h * 0.36f)
                lineTo(w * 0.665f, h * 0.56f)
                quadTo(w * 0.655f, h * 0.72f, w * 0.605f, h * 0.825f)
                quadTo(cx, h * 0.848f, w * 0.395f, h * 0.825f)
                quadTo(w * 0.345f, h * 0.72f, w * 0.335f, h * 0.56f)
                close()
            }
            drawGlass(fullCanopy, h * 0.32f, h * 0.848f, !compactMode)
            if (!compactMode) {
                // Signature Lucid subtle crossbar bow inside glass canopy
                val bowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(135, 30, 41, 59)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.016f).coerceAtLeast(1.2f)
                }
                canvas.drawLine(w * 0.345f, h * 0.54f, w * 0.655f, h * 0.54f, bowPaint)
            }
        } else {
            // Solid Metal (Body-Color): separate front windshield, painted metal roof, rear fastback glass
            val windshield = Path().apply {
                moveTo(w * 0.33f, h * 0.36f)
                quadTo(cx, h * 0.325f, w * 0.67f, h * 0.36f)
                lineTo(w * 0.655f, h * 0.495f)
                quadTo(cx, h * 0.475f, w * 0.345f, h * 0.495f)
                close()
            }
            val rearGlass = Path().apply {
                moveTo(w * 0.355f, h * 0.695f)
                quadTo(cx, h * 0.685f, w * 0.645f, h * 0.695f)
                lineTo(w * 0.605f, h * 0.825f)
                quadTo(cx, h * 0.848f, w * 0.395f, h * 0.825f)
                close()
            }
            drawGlass(windshield, h * 0.325f, h * 0.498f, !compactMode)
            drawGlass(rearGlass, h * 0.685f, h * 0.848f, false)

            // Crisp metallic roof panel outline matching body paint
            val metalRoof = Path().apply {
                moveTo(w * 0.348f, h * 0.498f)
                quadTo(cx, h * 0.48f, w * 0.652f, h * 0.498f)
                lineTo(w * 0.645f, h * 0.692f)
                quadTo(cx, h * 0.682f, w * 0.355f, h * 0.692f)
                close()
            }
            val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(105, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.010f).coerceAtLeast(0.9f)
            }
            canvas.drawPath(metalRoof, roofOutline)
        }

        // Roof Arch Trim: Platinum Chrome (signature bright silver/chrome two-tone cant rails)
        // vs. Stealth Dark (gloss black/graphite trim)
        val isChrome = appearance.lucidRoofArchTrim == LucidRoofArchTrim.PLATINUM_CHROME
        val archBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isChrome) Color.rgb(226, 234, 244) else Color.rgb(20, 25, 34)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.032f).coerceAtLeast(2.4f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val archHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isChrome) Color.rgb(255, 255, 255) else Color.argb(145, 71, 85, 105)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
            strokeCap = Paint.Cap.ROUND
        }
        val leftArch = Path().apply {
            moveTo(w * 0.322f, h * 0.365f)
            quadTo(w * 0.302f, h * 0.57f, w * 0.372f, h * 0.832f)
        }
        val rightArch = Path().apply {
            moveTo(w * 0.678f, h * 0.365f)
            quadTo(w * 0.698f, h * 0.57f, w * 0.628f, h * 0.832f)
        }
        canvas.drawPath(leftArch, archBasePaint)
        canvas.drawPath(rightArch, archBasePaint)
        canvas.drawPath(leftArch, archHighlightPaint)
        canvas.drawPath(rightArch, archHighlightPaint)

        // Signature Lucid Air full-width micro-lens front light blade
        val temp = appearance.headlightTemp
        if (headlightsOn) {
            val bladeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (temp == HeadlightTemp.COOL_LED) {
                    Color.argb(200, 147, 236, 255)
                } else {
                    temp.noseGlowArgb
                }
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.036f).coerceAtLeast(2.4f)
                strokeCap = Paint.Cap.ROUND
            }
            val bladeCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = temp.noseCoreArgb
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.018f).coerceAtLeast(1.4f)
                strokeCap = Paint.Cap.ROUND
            }
            val bladePath = Path().apply {
                moveTo(w * 0.315f, h * 0.195f)
                quadTo(cx, h * 0.168f, w * 0.685f, h * 0.195f)
            }
            canvas.drawPath(bladePath, bladeGlow)
            canvas.drawPath(bladePath, bladeCore)
        } else {
            val drlBlade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (temp == HeadlightTemp.COOL_LED) {
                    Color.argb(175, 210, 232, 250)
                } else {
                    temp.drlArgb
                }
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.015f).coerceAtLeast(1.1f)
                strokeCap = Paint.Cap.ROUND
            }
            val bladePath = Path().apply {
                moveTo(w * 0.315f, h * 0.195f)
                quadTo(cx, h * 0.168f, w * 0.685f, h * 0.195f)
            }
            canvas.drawPath(bladePath, drlBlade)
        }

        // Signature Lucid Air full-width crimson rear light bar (always illuminated Day & Night)
        val tailBarPath = Path().apply {
            moveTo(w * 0.33f, h * 0.896f)
            quadTo(cx, h * 0.916f, w * 0.67f, h * 0.896f)
        }
        val tailGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.044f).coerceAtLeast(2.8f)
            strokeCap = Paint.Cap.ROUND
        }
        val tailCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 59, 92)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.022f).coerceAtLeast(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        val tailHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 190, 200)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.010f).coerceAtLeast(0.8f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawPath(tailBarPath, tailGlow)
        canvas.drawPath(tailBarPath, tailCore)
        canvas.drawPath(tailBarPath, tailHighlight)
    }

    fun drawFlexDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false
    ) {
        // Upright wide Flex windshield + squared-off rear liftgate glass
        val windshield = Path().apply {
            moveTo(w * 0.29f, h * 0.31f)
            quadTo(cx, h * 0.295f, w * 0.71f, h * 0.31f)
            lineTo(w * 0.70f, h * 0.415f)
            quadTo(cx, h * 0.405f, w * 0.30f, h * 0.415f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.305f, h * 0.845f)
            lineTo(w * 0.695f, h * 0.845f)
            lineTo(w * 0.705f, h * 0.90f)
            lineTo(w * 0.295f, h * 0.90f)
            close()
        }
        drawGlass(windshield, h * 0.295f, h * 0.415f, !compactMode)
        drawGlass(rearGlass, h * 0.845f, h * 0.90f, false)

        val roofRect = RectF(w * 0.298f, h * 0.422f, w * 0.702f, h * 0.838f)

        if (appearance.flexRoofFinish == FlexRoofFinish.GLOSS_BLACK) {
            drawGlossBlackRoofCap(canvas, w, h, size, roofRect)
        } else {
            // Body-Color roof finish with Ford's signature 4-pane tri-row Vista Roof glass layout
            val roofOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.rgb(30, 41, 59) else Color.argb(180, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
            }
            canvas.drawRoundRect(roofRect, size * 0.018f, size * 0.018f, roofOutlinePaint)

            val vistaGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(230, 14, 24, 42)
                style = Paint.Style.FILL
            }
            val vistaTrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(125, 148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.010f).coerceAtLeast(0.9f)
            }
            // Row 1: Wide front moonroof
            val frontSkylight = RectF(w * 0.352f, h * 0.446f, w * 0.648f, h * 0.558f)
            // Row 2: Dual left & right middle Vista skylights
            val midLeftSkylight = RectF(w * 0.352f, h * 0.582f, w * 0.486f, h * 0.706f)
            val midRightSkylight = RectF(w * 0.514f, h * 0.582f, w * 0.648f, h * 0.706f)
            // Row 3: Wide third-row skylight
            val rearSkylight = RectF(w * 0.352f, h * 0.730f, w * 0.648f, h * 0.814f)
            listOf(frontSkylight, midLeftSkylight, midRightSkylight, rearSkylight).forEach { pane ->
                canvas.drawRoundRect(pane, size * 0.014f, size * 0.014f, vistaGlassPaint)
                canvas.drawRoundRect(pane, size * 0.014f, size * 0.014f, vistaTrimPaint)
            }
        }

        // Roof Rails: None (default flush), Black, or Silver
        drawRoofRailsPair(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            rails = appearance.flexRoofRails,
            railX = 0.314f,
            topY = 0.435f,
            bottomY = 0.825f
        )

        if (!compactMode) {
            // Hood character ribs
            val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(120, 148, 197, 253)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.34f, h * 0.195f, w * 0.33f, h * 0.30f, groovePaint)
            canvas.drawLine(w * 0.66f, h * 0.195f, w * 0.67f, h * 0.30f, groovePaint)
        }

        drawHeadlights(0.275f, 0.395f, 0.168f, 0.168f)
        drawTaillights(0.275f, 0.385f, 0.916f, 0.916f)
    }

    // ── 10 Generic Modular Archetype Detail Renderers (Garage 2.0) ─────────────────────────

    /**
     * 1. Station Wagon: Sleek longroof sport estate with modular Roof (`Solid` / `Gloss Black` /
     * `Sunroof` / `Pano`), Roof Rails (`None` / `Black` / `Silver`), and Roof Cargo Box
     * (`None` / `Gloss Black` / `Body-Color`).
     */
    fun drawStationWagonDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        if (!compactMode) {
            val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 191, 219, 254)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.365f, h * 0.195f, w * 0.34f, h * 0.33f, creasePaint)
            canvas.drawLine(w * 0.635f, h * 0.195f, w * 0.66f, h * 0.33f, creasePaint)
        }

        val windshield = Path().apply {
            moveTo(w * 0.32f, h * 0.355f)
            quadTo(cx, h * 0.325f, w * 0.68f, h * 0.355f)
            lineTo(w * 0.66f, h * 0.46f)
            quadTo(cx, h * 0.442f, w * 0.34f, h * 0.46f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.345f, h * 0.815f)
            quadTo(cx, h * 0.805f, w * 0.655f, h * 0.815f)
            lineTo(w * 0.635f, h * 0.895f)
            quadTo(cx, h * 0.91f, w * 0.365f, h * 0.895f)
            close()
        }
        drawGlass(windshield, h * 0.325f, h * 0.462f, !compactMode)
        drawGlass(rearGlass, h * 0.805f, h * 0.91f, false)

        val roofRect = RectF(w * 0.335f, h * 0.465f, w * 0.665f, h * 0.808f)
        drawModularGenericRoof(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            swatch = swatch,
            appearance = appearance,
            roofRect = roofRect,
            sunroofTopY = 0.495f,
            sunroofBottomY = 0.595f,
            panoTopY = 0.485f,
            panoBottomY = 0.780f,
            compactMode = compactMode,
            sunroofOpen = sunroofOpen
        )

        drawRoofRailsPair(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            rails = appearance.effectiveRoofRails,
            railX = 0.325f,
            topY = 0.478f,
            bottomY = 0.795f
        )

        drawRoofCargoBoxIfEnabled(
            canvas = canvas,
            w = w,
            h = h,
            cx = cx,
            size = size,
            swatch = swatch,
            cargoStyle = appearance.effectiveRoofCargoBoxStyle,
            topY = 0.50f,
            bottomY = 0.78f,
            compactMode = compactMode
        )

        drawHeadlights(0.305f, 0.402f, 0.192f, 0.180f)
        drawTaillights(0.325f, 0.425f, 0.912f, 0.918f)
    }

    /**
     * 2. Sedan: Classic 3-box 4-door sedan with modular Roof (`Solid` / `Gloss Black` /
     * `Sunroof` / `Pano`).
     */
    fun drawGenericSedanDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        appearance: VehicleAvatarAppearance? = null,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        val windshield = Path().apply {
            moveTo(w * 0.325f, h * 0.365f)
            quadTo(cx, h * 0.338f, w * 0.675f, h * 0.365f)
            lineTo(w * 0.655f, h * 0.475f)
            quadTo(cx, h * 0.458f, w * 0.345f, h * 0.475f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.355f, h * 0.685f)
            quadTo(cx, h * 0.675f, w * 0.645f, h * 0.685f)
            lineTo(w * 0.665f, h * 0.795f)
            quadTo(cx, h * 0.812f, w * 0.335f, h * 0.795f)
            close()
        }
        drawGlass(windshield, h * 0.338f, h * 0.478f, !compactMode)
        drawGlass(rearGlass, h * 0.675f, h * 0.812f, false)

        val roofRect = RectF(w * 0.345f, h * 0.478f, w * 0.655f, h * 0.682f)
        if (appearance != null) {
            drawModularGenericRoof(
                canvas = canvas,
                w = w,
                h = h,
                size = size,
                swatch = swatch,
                appearance = appearance,
                roofRect = roofRect,
                sunroofTopY = 0.498f,
                sunroofBottomY = 0.582f,
                panoTopY = 0.488f,
                panoBottomY = 0.670f,
                compactMode = compactMode,
                sunroofOpen = sunroofOpen
            )
        } else {
            val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            }
            canvas.drawRoundRect(roofRect, size * 0.016f, size * 0.016f, roofOutline)
        }

        drawHeadlights(0.305f, 0.405f, 0.196f, 0.186f)
        drawTaillights(0.305f, 0.415f, 0.896f, 0.902f)
    }

    /**
     * 3. Hot Hatch: Compact wide-stance performance hatch with Roof (`Solid` / `Gloss Black` /
     * `Sunroof` / `Pano`), Roof Rails (`None` / `Black` / `Silver`), and Special Mod
     * (`Rear Hatch Spoiler`).
     */
    fun drawHotHatchDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        if (!compactMode) {
            val hoodCrease = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(100, 51, 65, 85) else Color.argb(120, 191, 219, 254)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(0.9f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.35f, h * 0.225f, w * 0.33f, h * 0.36f, hoodCrease)
            canvas.drawLine(w * 0.65f, h * 0.225f, w * 0.67f, h * 0.36f, hoodCrease)
        }

        val windshield = Path().apply {
            moveTo(w * 0.315f, h * 0.375f)
            quadTo(cx, h * 0.348f, w * 0.685f, h * 0.375f)
            lineTo(w * 0.665f, h * 0.482f)
            quadTo(cx, h * 0.465f, w * 0.335f, h * 0.482f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.34f, h * 0.785f)
            lineTo(w * 0.66f, h * 0.785f)
            lineTo(w * 0.675f, h * 0.858f)
            quadTo(cx, h * 0.872f, w * 0.325f, h * 0.858f)
            close()
        }
        drawGlass(windshield, h * 0.348f, h * 0.484f, !compactMode)
        drawGlass(rearGlass, h * 0.785f, h * 0.872f, false)

        val roofRect = RectF(w * 0.332f, h * 0.486f, w * 0.668f, h * 0.780f)
        drawModularGenericRoof(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            swatch = swatch,
            appearance = appearance,
            roofRect = roofRect,
            sunroofTopY = 0.508f,
            sunroofBottomY = 0.602f,
            panoTopY = 0.498f,
            panoBottomY = 0.762f,
            compactMode = compactMode,
            sunroofOpen = sunroofOpen
        )

        drawRoofRailsPair(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            rails = appearance.effectiveRoofRails,
            railX = 0.322f,
            topY = 0.498f,
            bottomY = 0.768f
        )

        // Special Mod: Rear Hatch Spoiler (WRC-style dual-plane roof-edge wing)
        if (appearance.specialModEnabled) {
            val wingRect = RectF(w * 0.295f, h * 0.805f, w * 0.705f, h * 0.852f)
            val wingFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(18, 23, 34)
                style = Paint.Style.FILL
            }
            val wingEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = swatch.highlightArgb
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
            }
            canvas.drawRoundRect(wingRect, size * 0.014f, size * 0.014f, wingFill)
            canvas.drawRoundRect(wingRect, size * 0.014f, size * 0.014f, wingEdge)
        }

        drawHeadlights(0.295f, 0.402f, 0.220f, 0.205f)
        drawTaillights(0.305f, 0.420f, 0.882f, 0.888f)
    }

    /**
     * 4. Sports Coupe / Supercar: Exotic mid/rear-haunch silhouette with Roof (`Solid` / `Gloss Black` /
     * `Sunroof` / `Pano`) and Special Mod (`Rear Wing`).
     */
    fun drawSportsCoupeDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        if (!compactMode) {
            // Front aero hood ducts & rear engine deck louver slats
            val ductPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(145, 15, 23, 42) else Color.argb(175, 8, 13, 24)
                style = Paint.Style.FILL
            }
            canvas.drawRoundRect(RectF(w * 0.37f, h * 0.24f, w * 0.43f, h * 0.295f), size * 0.01f, size * 0.01f, ductPaint)
            canvas.drawRoundRect(RectF(w * 0.57f, h * 0.24f, w * 0.63f, h * 0.295f), size * 0.01f, size * 0.01f, ductPaint)
        }

        // Deeply raked wrap-around supercar teardrop windshield
        val windshield = Path().apply {
            moveTo(w * 0.335f, h * 0.385f)
            quadTo(cx, h * 0.340f, w * 0.665f, h * 0.385f)
            lineTo(w * 0.635f, h * 0.495f)
            quadTo(cx, h * 0.475f, w * 0.365f, h * 0.495f)
            close()
        }
        // Tapered engine-bay / fastback rear glass
        val rearGlass = Path().apply {
            moveTo(w * 0.38f, h * 0.665f)
            quadTo(cx, h * 0.655f, w * 0.62f, h * 0.665f)
            lineTo(w * 0.585f, h * 0.815f)
            quadTo(cx, h * 0.832f, w * 0.415f, h * 0.815f)
            close()
        }
        drawGlass(windshield, h * 0.340f, h * 0.498f, !compactMode)
        drawGlass(rearGlass, h * 0.655f, h * 0.832f, false)

        val roofRect = RectF(w * 0.362f, h * 0.498f, w * 0.638f, h * 0.662f)
        drawModularGenericRoof(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            swatch = swatch,
            appearance = appearance,
            roofRect = roofRect,
            sunroofTopY = 0.512f,
            sunroofBottomY = 0.592f,
            panoTopY = 0.504f,
            panoBottomY = 0.652f,
            compactMode = compactMode,
            sunroofOpen = sunroofOpen
        )

        // Special Mod: GT Swan-Neck Carbon Rear Wing with endplates
        if (appearance.specialModEnabled) {
            val strutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.016f).coerceAtLeast(1.2f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.43f, h * 0.815f, w * 0.43f, h * 0.875f, strutPaint)
            canvas.drawLine(w * 0.57f, h * 0.815f, w * 0.57f, h * 0.875f, strutPaint)

            val wingPath = Path().apply {
                moveTo(w * 0.255f, h * 0.848f)
                quadTo(cx, h * 0.865f, w * 0.745f, h * 0.848f)
                lineTo(w * 0.745f, h * 0.892f)
                quadTo(cx, h * 0.908f, w * 0.255f, h * 0.892f)
                close()
            }
            val wingFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(18, 22, 32)
                style = Paint.Style.FILL
            }
            val wingBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(215, 148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
            }
            canvas.drawPath(wingPath, wingFill)
            canvas.drawPath(wingPath, wingBorder)
        }

        drawHeadlights(0.310f, 0.398f, 0.205f, 0.175f)
        drawTaillights(0.305f, 0.430f, 0.898f, 0.905f)
    }

    /**
     * 5. Muscle Car: Chiselled long-hood American V8 coupe with Roof (`Solid` / `Gloss Black` /
     * `Sunroof`) and Special Mod (`Hood Scoop`).
     */
    fun drawMuscleCarDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        if (!compactMode) {
            val powerBulgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(105, 51, 65, 85) else Color.argb(125, 191, 219, 254)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.36f, h * 0.185f, w * 0.35f, h * 0.395f, powerBulgePaint)
            canvas.drawLine(w * 0.64f, h * 0.185f, w * 0.65f, h * 0.395f, powerBulgePaint)
        }

        // Special Mod: Raised Shaker / Supercharger Hood Scoop with dark intake mouth
        if (appearance.specialModEnabled) {
            val scoopRect = RectF(w * 0.415f, h * 0.225f, w * 0.585f, h * 0.375f)
            val scoopFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(18, 23, 34)
                style = Paint.Style.FILL
            }
            val scoopTrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(190, 148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
            }
            canvas.drawRoundRect(scoopRect, size * 0.015f, size * 0.015f, scoopFill)
            canvas.drawRoundRect(scoopRect, size * 0.015f, size * 0.015f, scoopTrim)
            if (!compactMode) {
                val intakeLip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(226, 232, 240)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(w * 0.435f, h * 0.232f, w * 0.565f, h * 0.232f, intakeLip)
            }
        }

        val windshield = Path().apply {
            moveTo(w * 0.325f, h * 0.42f)
            quadTo(cx, h * 0.402f, w * 0.675f, h * 0.42f)
            lineTo(w * 0.655f, h * 0.52f)
            quadTo(cx, h * 0.506f, w * 0.345f, h * 0.52f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.36f, h * 0.695f)
            lineTo(w * 0.64f, h * 0.695f)
            lineTo(w * 0.615f, h * 0.818f)
            lineTo(w * 0.385f, h * 0.818f)
            close()
        }
        drawGlass(windshield, h * 0.402f, h * 0.522f, !compactMode)
        drawGlass(rearGlass, h * 0.695f, h * 0.818f, false)

        val roofRect = RectF(w * 0.345f, h * 0.524f, w * 0.655f, h * 0.692f)
        drawModularGenericRoof(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            swatch = swatch,
            appearance = appearance,
            roofRect = roofRect,
            sunroofTopY = 0.542f,
            sunroofBottomY = 0.620f,
            panoTopY = 0.535f,
            panoBottomY = 0.680f,
            compactMode = compactMode,
            sunroofOpen = sunroofOpen
        )

        drawHeadlights(0.285f, 0.398f, 0.168f, 0.168f)
        drawTaillights(0.295f, 0.435f, 0.908f, 0.908f)
    }

    /**
     * 6. Convertible / Roadster: Soft-Top Roof Color (`Black`, `Tan / Saddle`, `White`, `Burgundy / Red`)
     * + Weather-Automated Top + Cabin Interior (`Black`, `Coral / Carmine Red`, `Tan / Cream`).
     */
    fun drawGenericConvertibleDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        topDown: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false
    ) {
        if (!compactMode) {
            val hoodCrease = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 191, 219, 254)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.38f, h * 0.20f, w * 0.355f, h * 0.37f, hoodCrease)
            canvas.drawLine(w * 0.62f, h * 0.20f, w * 0.645f, h * 0.37f, hoodCrease)
        }

        val windshield = Path().apply {
            moveTo(w * 0.335f, h * 0.40f)
            quadTo(cx, h * 0.368f, w * 0.665f, h * 0.40f)
            lineTo(w * 0.645f, h * 0.495f)
            quadTo(cx, h * 0.478f, w * 0.355f, h * 0.495f)
            close()
        }
        drawGlass(windshield, h * 0.368f, h * 0.498f, !compactMode)

        if (topDown) {
            drawOpenConvertibleCabin(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                interior = appearance.convertibleInteriorColor,
                cabinTopY = h * 0.492f,
                cabinBottomY = h * 0.775f,
                bootColorArgb = appearance.convertibleSoftTopColor.baseArgb,
                compactMode = compactMode
            )
        } else {
            drawMustangSoftTopRoof(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                softTop = appearance.convertibleSoftTopColor,
                drawGlass = drawGlass,
                compactMode = compactMode
            )
        }

        drawHeadlights(0.312f, 0.402f, 0.198f, 0.184f)
        drawTaillights(0.315f, 0.422f, 0.896f, 0.902f)
    }

    /**
     * 7. Crossover / EV Fastback: Sculpted coupe-crossover with Roof (`Solid` / `Gloss Black` /
     * `Sunroof` / `Pano`), Roof Rails (`None` / `Black` / `Silver`), and Roof Cargo Box
     * (`None` / `Gloss Black` / `Body-Color`).
     */
    fun drawCrossoverFastbackDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        if (!compactMode) {
            val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(120, 148, 197, 253)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(0.9f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.37f, h * 0.21f, w * 0.345f, h * 0.35f, creasePaint)
            canvas.drawLine(w * 0.63f, h * 0.21f, w * 0.655f, h * 0.35f, creasePaint)
        }

        val windshield = Path().apply {
            moveTo(w * 0.32f, h * 0.365f)
            quadTo(cx, h * 0.335f, w * 0.68f, h * 0.365f)
            lineTo(w * 0.665f, h * 0.475f)
            quadTo(cx, h * 0.455f, w * 0.335f, h * 0.475f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.35f, h * 0.735f)
            quadTo(cx, h * 0.725f, w * 0.65f, h * 0.735f)
            lineTo(w * 0.615f, h * 0.835f)
            quadTo(cx, h * 0.852f, w * 0.385f, h * 0.835f)
            close()
        }
        drawGlass(windshield, h * 0.335f, h * 0.478f, !compactMode)
        drawGlass(rearGlass, h * 0.725f, h * 0.852f, false)

        val roofRect = RectF(w * 0.335f, h * 0.478f, w * 0.665f, h * 0.732f)
        drawModularGenericRoof(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            swatch = swatch,
            appearance = appearance,
            roofRect = roofRect,
            sunroofTopY = 0.500f,
            sunroofBottomY = 0.592f,
            panoTopY = 0.490f,
            panoBottomY = 0.720f,
            compactMode = compactMode,
            sunroofOpen = sunroofOpen
        )

        drawRoofRailsPair(
            canvas = canvas,
            w = w,
            h = h,
            size = size,
            rails = appearance.effectiveRoofRails,
            railX = 0.324f,
            topY = 0.488f,
            bottomY = 0.722f
        )

        drawRoofCargoBoxIfEnabled(
            canvas = canvas,
            w = w,
            h = h,
            cx = cx,
            size = size,
            swatch = swatch,
            cargoStyle = appearance.effectiveRoofCargoBoxStyle,
            topY = 0.502f,
            bottomY = 0.728f,
            compactMode = compactMode
        )

        drawHeadlights(0.305f, 0.405f, 0.200f, 0.184f)
        drawTaillights(0.320f, 0.425f, 0.892f, 0.900f)
    }

    /**
     * 8. SUV / 4x4: Full-size utility SUV with Roof (`Solid` / `Gloss Black` / `Sunroof` / `Pano`),
     * Roof Rails (`None` / `Black` / `Silver`), Roof Cargo Box (`None` / `Gloss Black` / `Body-Color`),
     * and Special Mod (`Roof Rack & Rear Spare`).
     */
    fun drawGenericSuvDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        appearance: VehicleAvatarAppearance? = null,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        val windshield = Path().apply {
            moveTo(w * 0.305f, h * 0.335f)
            quadTo(cx, h * 0.308f, w * 0.695f, h * 0.335f)
            lineTo(w * 0.675f, h * 0.445f)
            quadTo(cx, h * 0.428f, w * 0.325f, h * 0.445f)
            close()
        }
        val rearGlass = Path().apply {
            moveTo(w * 0.33f, h * 0.79f)
            lineTo(w * 0.67f, h * 0.79f)
            lineTo(w * 0.688f, h * 0.878f)
            quadTo(cx, h * 0.89f, w * 0.312f, h * 0.878f)
            close()
        }
        drawGlass(windshield, h * 0.308f, h * 0.448f, !compactMode)
        drawGlass(rearGlass, h * 0.79f, h * 0.89f, false)

        val roofRect = RectF(w * 0.322f, h * 0.452f, w * 0.678f, h * 0.782f)
        if (appearance != null) {
            drawModularGenericRoof(
                canvas = canvas,
                w = w,
                h = h,
                size = size,
                swatch = swatch,
                appearance = appearance,
                roofRect = roofRect,
                sunroofTopY = 0.478f,
                sunroofBottomY = 0.578f,
                panoTopY = 0.468f,
                panoBottomY = 0.762f,
                compactMode = compactMode,
                sunroofOpen = sunroofOpen
            )

            drawRoofRailsPair(
                canvas = canvas,
                w = w,
                h = h,
                size = size,
                rails = appearance.effectiveRoofRails,
                railX = 0.312f,
                topY = 0.465f,
                bottomY = 0.772f
            )

            // Special Mod: Expedition Roof Rack Crossbars & Tailgate Spare Tire (rendered in MachEVehicleDrawable)
            if (appearance.specialModEnabled &&
                appearance.effectiveRoofCargoBoxStyle == RoofCargoBoxStyle.NONE
            ) {
                val rackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(24, 30, 42)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.015f).coerceAtLeast(1.1f)
                    strokeCap = Paint.Cap.ROUND
                }
                val rackFrame = RectF(w * 0.34f, h * 0.55f, w * 0.66f, h * 0.755f)
                canvas.drawRoundRect(rackFrame, size * 0.014f, size * 0.014f, rackPaint)
                if (!compactMode) {
                    listOf(0.59f, 0.64f, 0.69f, 0.73f).forEach { cy ->
                        canvas.drawLine(w * 0.345f, h * cy, w * 0.655f, h * cy, rackPaint)
                    }
                }
            }

            drawRoofCargoBoxIfEnabled(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                swatch = swatch,
                cargoStyle = appearance.effectiveRoofCargoBoxStyle,
                topY = 0.49f,
                bottomY = 0.768f,
                compactMode = compactMode
            )
        } else {
            val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1f)
            }
            canvas.drawRoundRect(roofRect, size * 0.02f, size * 0.02f, roofOutline)
        }

        drawHeadlights(0.285f, 0.395f, 0.19f, 0.184f)
        drawTaillights(0.295f, 0.415f, 0.905f, 0.908f)
    }

    /**
     * 9. Pickup Truck: Dynamically renders all 4 `PickupCabStyle` x `PickupBedLength` combinations
     * with Roof (`Solid` / `Gloss Black` / `Sunroof`), Roof Rails (`None` / `Black` / `Silver`),
     * and Special Mod (`Tonneau Cover` vs. `Open Bed`).
     */
    fun drawGenericPickupDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit,
        appearance: VehicleAvatarAppearance? = null,
        compactMode: Boolean = false,
        sunroofOpen: Boolean = false
    ) {
        val dims = resolvePickupDimensions(
            cabStyle = appearance?.pickupCabStyle ?: PickupCabStyle.CREW_CAB,
            bedLength = appearance?.pickupBedLength ?: PickupBedLength.SHORT_BED
        )

        // Upright truck windshield
        val windshield = Path().apply {
            moveTo(w * 0.295f, h * dims.windshieldTopY)
            quadTo(cx, h * (dims.windshieldTopY - 0.015f), w * 0.705f, h * dims.windshieldTopY)
            lineTo(w * 0.69f, h * dims.windshieldBottomY)
            quadTo(cx, h * (dims.windshieldBottomY - 0.010f), w * 0.31f, h * dims.windshieldBottomY)
            close()
        }
        // Vertical rear cab window
        val rearCabWindow = Path().apply {
            moveTo(w * 0.32f, h * dims.rearWindowTopY)
            lineTo(w * 0.68f, h * dims.rearWindowTopY)
            lineTo(w * 0.685f, h * dims.rearWindowBottomY)
            lineTo(w * 0.315f, h * dims.rearWindowBottomY)
            close()
        }
        drawGlass(windshield, h * (dims.windshieldTopY - 0.015f), h * dims.windshieldBottomY, !compactMode)
        drawGlass(rearCabWindow, h * dims.rearWindowTopY, h * dims.rearWindowBottomY, false)

        // Cab roof panel with modular Roof (`Solid` / `Gloss Black` / `Sunroof`) & Rails
        val cabRoofRect = RectF(w * 0.31f, h * dims.cabRoofTopY, w * 0.69f, h * dims.cabRoofBottomY)
        if (appearance != null) {
            val cabSpan = dims.cabRoofBottomY - dims.cabRoofTopY
            drawModularGenericRoof(
                canvas = canvas,
                w = w,
                h = h,
                size = size,
                swatch = swatch,
                appearance = appearance,
                roofRect = cabRoofRect,
                sunroofTopY = dims.cabRoofTopY + cabSpan * 0.16f,
                sunroofBottomY = dims.cabRoofTopY + cabSpan * 0.62f,
                panoTopY = dims.cabRoofTopY + cabSpan * 0.12f,
                panoBottomY = dims.cabRoofBottomY - cabSpan * 0.12f,
                compactMode = compactMode,
                sunroofOpen = sunroofOpen
            )
            drawRoofRailsPair(
                canvas = canvas,
                w = w,
                h = h,
                size = size,
                rails = appearance.effectiveRoofRails,
                railX = 0.302f,
                topY = dims.cabRoofTopY + 0.012f,
                bottomY = dims.cabRoofBottomY - 0.012f
            )
        } else {
            val cabOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(105, 51, 65, 85) else Color.argb(120, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1f)
            }
            canvas.drawRoundRect(cabRoofRect, size * 0.015f, size * 0.015f, cabOutline)
        }

        // Pickup Cargo Bed: Special Mod (`Tonneau Cover` when specialModEnabled == true vs `Open Bed` when false)
        val bedRect = RectF(w * 0.305f, h * dims.bedTopY, w * 0.695f, h * dims.bedBottomY)
        if (appearance?.specialModEnabled == true) {
            // Flush tri-fold hard tonneau cover with satin finish & cross-panel latches
            val tonneauFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    w * 0.30f, bedRect.centerY(),
                    w * 0.70f, bedRect.centerY(),
                    intArrayOf(
                        Color.rgb(18, 22, 30),
                        Color.rgb(34, 41, 54),
                        Color.rgb(52, 62, 78),
                        Color.rgb(34, 41, 54),
                        Color.rgb(18, 22, 30)
                    ),
                    floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            val tonneauBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(190, 148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
            }
            canvas.drawRoundRect(bedRect, size * 0.014f, size * 0.014f, tonneauFill)
            canvas.drawRoundRect(bedRect, size * 0.014f, size * 0.014f, tonneauBorder)
            if (!compactMode) {
                val foldSeamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(150, 15, 23, 42)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                }
                val third1 = bedRect.top + bedRect.height() * 0.33f
                val third2 = bedRect.top + bedRect.height() * 0.67f
                canvas.drawLine(bedRect.left + w * 0.012f, third1, bedRect.right - w * 0.012f, third1, foldSeamPaint)
                canvas.drawLine(bedRect.left + w * 0.012f, third2, bedRect.right - w * 0.012f, third2, foldSeamPaint)
            }
        } else {
            // Open dark pickup cargo bed with ribbed bedliner floor & tailgate
            val bedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(20, 26, 36)
                style = Paint.Style.FILL
            }
            val bedWallStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(150, 100, 116, 139)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
            }
            canvas.drawRoundRect(bedRect, size * 0.014f, size * 0.014f, bedFill)
            canvas.drawRoundRect(bedRect, size * 0.014f, size * 0.014f, bedWallStroke)

            if (!compactMode) {
                val ribPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(90, 148, 163, 184)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
                }
                listOf(0.38f, 0.44f, 0.50f, 0.56f, 0.62f).forEach { rx ->
                    canvas.drawLine(w * rx, bedRect.top + h * 0.014f, w * rx, bedRect.bottom - h * 0.014f, ribPaint)
                }
            }
        }

        // Squared truck headlights & vertical-edge rear taillights positioned dynamically at nose & tailgate
        val headY = (dims.topY + 0.022f).coerceAtLeast(0.145f)
        val tailY = (dims.bottomY - 0.018f).coerceAtMost(0.935f)
        drawHeadlights(0.275f, 0.39f, headY, headY)
        drawTaillights(0.27f, 0.35f, tailY, tailY)
    }

    /**
     * 10. Motorcycle: Single-track silhouette with exposed front/rear tires, handlebars, fairing windscreen,
     * rider shoulders + `Rider Helmet Color` selector, SINGLE center front headlight lens, and
     * SINGLE rear red taillight (never dual automotive beams).
     */
    fun drawMotorcycleDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        headlightsOn: Boolean,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        compactMode: Boolean = false
    ) {
        // Exposed front and rear single-track tires extending fore & aft of the painted fairing/tail
        val tireFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(18, 22, 30)
            style = Paint.Style.FILL
        }
        val tireStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        }
        val frontTire = RectF(w * 0.455f, h * 0.125f, w * 0.545f, h * 0.225f)
        val rearTire = RectF(w * 0.448f, h * 0.835f, w * 0.552f, h * 0.935f)
        canvas.drawRoundRect(frontTire, size * 0.022f, size * 0.022f, tireFill)
        canvas.drawRoundRect(frontTire, size * 0.022f, size * 0.022f, tireStroke)
        canvas.drawRoundRect(rearTire, size * 0.024f, size * 0.024f, tireFill)
        canvas.drawRoundRect(rearTire, size * 0.024f, size * 0.024f, tireStroke)

        // Wide clip-on handlebars + bar-end grips
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.024f).coerceAtLeast(1.8f)
            strokeCap = Paint.Cap.ROUND
        }
        val barCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(203, 213, 225)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.275f, h * 0.345f, w * 0.435f, h * 0.315f, barPaint)
        canvas.drawLine(w * 0.725f, h * 0.345f, w * 0.565f, h * 0.315f, barPaint)
        canvas.drawLine(w * 0.275f, h * 0.345f, w * 0.435f, h * 0.315f, barCorePaint)
        canvas.drawLine(w * 0.725f, h * 0.345f, w * 0.565f, h * 0.315f, barCorePaint)

        // Tinted aero bubble windscreen on front fairing
        val windscreen = Path().apply {
            moveTo(w * 0.425f, h * 0.265f)
            quadTo(cx, h * 0.235f, w * 0.575f, h * 0.265f)
            lineTo(w * 0.560f, h * 0.355f)
            quadTo(cx, h * 0.335f, w * 0.440f, h * 0.355f)
            close()
        }
        drawGlass(windscreen, h * 0.235f, h * 0.355f, !compactMode)

        // Rider leather jacket shoulders & arms gripping bars
        val jacketFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 28, 38)
            style = Paint.Style.FILL
        }
        val jacketEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(165, 100, 116, 139)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(0.9f)
        }
        val riderShoulders = RectF(w * 0.358f, h * 0.475f, w * 0.642f, h * 0.655f)
        canvas.drawRoundRect(riderShoulders, size * 0.045f, size * 0.045f, jacketFill)
        canvas.drawRoundRect(riderShoulders, size * 0.045f, size * 0.045f, jacketEdge)

        // Rider Helmet rendered in selected `riderHelmetColor` (Body Match / White / Black / Red / Blue / Silver)
        val helmetArgb = appearance.riderHelmetColor.resolveArgb(swatch)
        val helmetCenterY = h * 0.535f
        val helmetRx = w * 0.088f
        val helmetRy = h * 0.095f
        val helmetRect = RectF(cx - helmetRx, helmetCenterY - helmetRy, cx + helmetRx, helmetCenterY + helmetRy)

        val helmetFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = helmetArgb
            style = Paint.Style.FILL
        }
        val helmetOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        canvas.drawOval(helmetRect, helmetFill)
        canvas.drawOval(helmetRect, helmetOutline)

        // Dark tinted helmet visor arc facing forward (12 o'clock)
        val visorPath = Path().apply {
            moveTo(cx - helmetRx * 0.78f, helmetCenterY - helmetRy * 0.25f)
            quadTo(cx, helmetCenterY - helmetRy * 0.92f, cx + helmetRx * 0.78f, helmetCenterY - helmetRy * 0.25f)
            quadTo(cx, helmetCenterY - helmetRy * 0.45f, cx - helmetRx * 0.78f, helmetCenterY - helmetRy * 0.25f)
            close()
        }
        val visorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawPath(visorPath, visorPaint)

        // SINGLE center front headlamp lens (uses `appearance.headlightTemp` in Night mode; subtle DRL in Daytime)
        val temp = appearance.headlightTemp
        if (headlightsOn) {
            val headGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = temp.noseGlowArgb
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.046f).coerceAtLeast(2.8f)
                strokeCap = Paint.Cap.ROUND
            }
            val headCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = temp.noseCoreArgb
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.025f).coerceAtLeast(1.6f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.445f, h * 0.205f, w * 0.555f, h * 0.205f, headGlow)
            canvas.drawLine(w * 0.445f, h * 0.205f, w * 0.555f, h * 0.205f, headCore)
        } else {
            val drlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = temp.drlArgb
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.018f).coerceAtLeast(1.2f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(w * 0.445f, h * 0.205f, w * 0.555f, h * 0.205f, drlPaint)
        }

        // SINGLE center rear crimson taillight (always illuminated Day & Night)
        val tailGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 239, 68, 68)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.048f).coerceAtLeast(3.0f)
            strokeCap = Paint.Cap.ROUND
        }
        val tailCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 59, 92)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.025f).coerceAtLeast(1.8f)
            strokeCap = Paint.Cap.ROUND
        }
        val tailHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 255, 190, 200)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.452f, h * 0.865f, w * 0.548f, h * 0.865f, tailGlow)
        canvas.drawLine(w * 0.452f, h * 0.865f, w * 0.548f, h * 0.865f, tailCore)
        canvas.drawLine(w * 0.452f, h * 0.865f, w * 0.548f, h * 0.865f, tailHighlight)
    }

    // ── Shared Modular Roof, Rails & Cargo Box Helpers ─────────────────────────────────────

    private fun drawGlossBlackRoofCap(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        roofRect: RectF,
        appearance: VehicleAvatarAppearance? = null,
        compactMode: Boolean = false
    ) {
        val glossCapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                roofRect.left, roofRect.centerY(),
                roofRect.right, roofRect.centerY(),
                intArrayOf(
                    Color.rgb(8, 10, 14),
                    Color.rgb(20, 24, 32),
                    Color.rgb(42, 49, 62),
                    Color.rgb(18, 22, 30),
                    Color.rgb(8, 10, 14)
                ),
                floatArrayOf(0f, 0.24f, 0.50f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        val glossBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        }
        canvas.drawRoundRect(roofRect, size * 0.018f, size * 0.018f, glossCapPaint)

        // When a Gloss Black roof cap is selected on a stripe-capable generic vehicle (and not covered by a cargo box),
        // render the roof segment of the dual racing stripes across the painted Gloss Black roof cap.
        val stripeStyle = appearance?.effectiveStripeStyle
        val stripeArgb = appearance?.resolvedStripeArgb
        val hasCargoBox = appearance?.effectiveRoofCargoBoxStyle != null &&
            appearance.effectiveRoofCargoBoxStyle != RoofCargoBoxStyle.NONE
        if (appearance != null &&
            appearance.model.supportsStripes &&
            stripeStyle != null &&
            stripeArgb != null &&
            !hasCargoBox
        ) {
            val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = stripeArgb
                style = Paint.Style.FILL
            }
            val isLightStripe = stripeStyle == VehicleStripeStyle.WHITE ||
                stripeStyle == VehicleStripeStyle.GOLD ||
                stripeStyle == VehicleStripeStyle.SILVER ||
                (stripeStyle == VehicleStripeStyle.CUSTOM &&
                    CustomColorHexUtils.derivePaintSwatch(appearance.customStripeColorHex).isLightPaint)
            val stripeEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isLightStripe) Color.argb(95, 15, 23, 42) else Color.argb(95, 241, 245, 249)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
            }
            val insetY = h * 0.004f
            val leftSeg = RectF(w * 0.425f, roofRect.top + insetY, w * 0.482f, roofRect.bottom - insetY)
            val rightSeg = RectF(w * 0.518f, roofRect.top + insetY, w * 0.575f, roofRect.bottom - insetY)
            canvas.drawRect(leftSeg, stripePaint)
            canvas.drawRect(rightSeg, stripePaint)
            if (!compactMode) {
                canvas.drawRect(leftSeg, stripeEdgePaint)
                canvas.drawRect(rightSeg, stripeEdgePaint)
            }
        }

        canvas.drawRoundRect(roofRect, size * 0.018f, size * 0.018f, glossBorderPaint)
    }

    private fun drawModularGenericRoof(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        appearance: VehicleAvatarAppearance,
        roofRect: RectF,
        sunroofTopY: Float,
        sunroofBottomY: Float,
        panoTopY: Float,
        panoBottomY: Float,
        compactMode: Boolean,
        sunroofOpen: Boolean = false
    ) {
        when (appearance.effectiveGenericRoofStyle) {
            GenericRoofStyle.SOLID -> {
                val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                }
                canvas.drawRoundRect(roofRect, size * 0.016f, size * 0.016f, roofOutline)
            }
            GenericRoofStyle.GLOSS_BLACK -> {
                drawGlossBlackRoofCap(canvas, w, h, size, roofRect, appearance, compactMode)
            }
            GenericRoofStyle.SUNROOF -> {
                val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                }
                canvas.drawRoundRect(roofRect, size * 0.016f, size * 0.016f, roofOutline)

                val insetX = roofRect.width() * 0.14f
                val paneRect = RectF(
                    roofRect.left + insetX,
                    h * sunroofTopY,
                    roofRect.right - insetX,
                    h * sunroofBottomY
                )
                // Collision Guard: an active Roof Cargo Box always keeps the sunroof closed beneath the box
                val effectiveOpen = sunroofOpen &&
                    appearance.effectiveRoofCargoBoxStyle == RoofCargoBoxStyle.NONE

                if (effectiveOpen) {
                    drawOpenSunroofFrontCabinCutout(
                        canvas = canvas,
                        w = w,
                        h = h,
                        size = size,
                        paneRect = paneRect,
                        interior = appearance.convertibleInteriorColor,
                        compactMode = compactMode
                    )
                } else if (appearance.sunroofPanelType == SunroofPanelType.BODY_COLOR) {
                    // Closed Body-Color sliding metal sunroof panel matching exterior paint:
                    // Outlined by a crisp dark perimeter weatherstrip seam (stripped when compactMode == true)
                    if (!compactMode) {
                        if (!swatch.isLightPaint) {
                            val outerHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.argb(150, 203, 213, 225)
                                style = Paint.Style.STROKE
                                strokeWidth = (size * 0.018f).coerceAtLeast(1.4f)
                            }
                            canvas.drawRoundRect(paneRect, size * 0.012f, size * 0.012f, outerHalo)
                        }
                        val darkWeatherstripSeam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(235, 15, 23, 42)
                            style = Paint.Style.STROKE
                            strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
                        }
                        canvas.drawRoundRect(paneRect, size * 0.012f, size * 0.012f, darkWeatherstripSeam)
                    }
                } else {
                    // Closed Glass moonroof: dark tinted glass with subtle diagonal sheen
                    val glassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        shader = LinearGradient(
                            paneRect.left, paneRect.top,
                            paneRect.right, paneRect.bottom,
                            intArrayOf(
                                Color.rgb(18, 32, 56),
                                Color.rgb(10, 18, 34),
                                Color.rgb(15, 26, 46)
                            ),
                            floatArrayOf(0f, 0.55f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    val glassTrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(150, 125, 211, 252)
                        style = Paint.Style.STROKE
                        strokeWidth = (size * 0.010f).coerceAtLeast(0.9f)
                    }
                    canvas.drawRoundRect(paneRect, size * 0.012f, size * 0.012f, glassFill)
                    if (!compactMode) {
                        // Subtle diagonal specular sheen across closed tinted moonroof glass
                        val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(95, 186, 230, 253)
                            style = Paint.Style.STROKE
                            strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                            strokeCap = Paint.Cap.ROUND
                        }
                        canvas.drawLine(
                            paneRect.left + paneRect.width() * 0.18f,
                            paneRect.bottom - paneRect.height() * 0.20f,
                            paneRect.right - paneRect.width() * 0.22f,
                            paneRect.top + paneRect.height() * 0.18f,
                            sheenPaint
                        )
                    }
                    canvas.drawRoundRect(paneRect, size * 0.012f, size * 0.012f, glassTrim)
                }
            }
            GenericRoofStyle.PANO -> {
                val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                }
                canvas.drawRoundRect(roofRect, size * 0.016f, size * 0.016f, roofOutline)

                val insetX = roofRect.width() * 0.10f
                val panoRect = RectF(
                    roofRect.left + insetX,
                    h * panoTopY,
                    roofRect.right - insetX,
                    h * panoBottomY
                )
                val panoFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    shader = LinearGradient(
                        panoRect.centerX(), panoRect.top,
                        panoRect.centerX(), panoRect.bottom,
                        intArrayOf(
                            Color.rgb(22, 42, 72),
                            Color.rgb(10, 18, 34),
                            Color.rgb(16, 28, 48)
                        ),
                        floatArrayOf(0f, 0.50f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                val panoTrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(145, 125, 211, 252)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
                }
                canvas.drawRoundRect(panoRect, size * 0.014f, size * 0.014f, panoFill)
                canvas.drawRoundRect(panoRect, size * 0.014f, size * 0.014f, panoTrim)

                if (!compactMode) {
                    val midCrossbar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.argb(150, 30, 41, 59)
                        style = Paint.Style.STROKE
                        strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
                    }
                    val midY = panoRect.top + panoRect.height() * 0.46f
                    canvas.drawLine(panoRect.left + w * 0.008f, midY, panoRect.right - w * 0.008f, midY, midCrossbar)
                }
            }
        }
    }

    /**
     * Retracted front-row sunroof cutout revealing front bucket seats, steering wheel, and center console
     * in the selected [ConvertibleInteriorColor] (`Black`, `Coral / Carmine Red`, `Tan / Cream`).
     */
    private fun drawOpenSunroofFrontCabinCutout(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        paneRect: RectF,
        interior: ConvertibleInteriorColor,
        compactMode: Boolean
    ) {
        val cornerR = size * 0.012f
        val carpetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.carpetArgb
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(paneRect, cornerR, cornerR, carpetPaint)

        val clipPath = Path().apply {
            addRoundRect(paneRect, cornerR, cornerR, Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(clipPath)

        val paneW = paneRect.width()
        val paneH = paneRect.height()

        // Leading wind-deflector / front dash lip at top of sunroof opening
        val deflectorBottom = paneRect.top + paneH * 0.16f
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 28, 38)
            style = Paint.Style.FILL
        }
        canvas.drawRect(paneRect.left, paneRect.top, paneRect.right, deflectorBottom, dashPaint)

        // Left-hand steering wheel rim visible ahead of driver seat
        if (!compactMode) {
            val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            }
            val wheelCx = paneRect.left + paneW * 0.27f
            val wheelCy = paneRect.top + paneH * 0.22f
            val wheelR = (paneW * 0.11f).coerceAtLeast(1.8f)
            canvas.drawCircle(wheelCx, wheelCy, wheelR, wheelPaint)
        }

        // Center console tunnel between front bucket seats
        val consolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(26, 33, 46)
            style = Paint.Style.FILL
        }
        val consoleRect = RectF(
            paneRect.centerX() - paneW * 0.075f,
            deflectorBottom,
            paneRect.centerX() + paneW * 0.075f,
            paneRect.bottom
        )
        canvas.drawRoundRect(consoleRect, size * 0.008f, size * 0.008f, consolePaint)

        // Left & right front leather bucket seats in selected interior swatch
        val seatFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.seatBaseArgb
            style = Paint.Style.FILL
        }
        val seatBolster = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.seatBolsterArgb
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        }
        val headrestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.seatBolsterArgb
            style = Paint.Style.FILL
        }

        val seatTop = paneRect.top + paneH * 0.26f
        val seatBottom = paneRect.bottom - paneH * 0.06f
        val leftSeat = RectF(
            paneRect.left + paneW * 0.08f,
            seatTop,
            paneRect.centerX() - paneW * 0.11f,
            seatBottom
        )
        val rightSeat = RectF(
            paneRect.centerX() + paneW * 0.11f,
            seatTop,
            paneRect.right - paneW * 0.08f,
            seatBottom
        )
        listOf(leftSeat, rightSeat).forEach { seat ->
            canvas.drawRoundRect(seat, size * 0.012f, size * 0.012f, seatFill)
            canvas.drawRoundRect(seat, size * 0.012f, size * 0.012f, seatBolster)
            if (!compactMode) {
                val hr = RectF(
                    seat.left + seat.width() * 0.16f,
                    seat.bottom - seat.height() * 0.28f,
                    seat.right - seat.width() * 0.16f,
                    seat.bottom - seat.height() * 0.04f
                )
                canvas.drawRoundRect(hr, size * 0.008f, size * 0.008f, headrestPaint)
            }
        }

        canvas.restore()

        // Crisp dark weatherstrip aperture rim
        val apertureRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
        }
        canvas.drawRoundRect(paneRect, cornerR, cornerR, apertureRim)
    }

    /**
     * Resolves strict bodywork-only Y-axis stripe segments `[startY, endY]` for dual racing stripes,
     * guaranteeing zero bleed over windshields, rear glass, panoramic glass canopies, glass sunroofs,
     * open sunroof cabin cutouts, roof cargo boxes, or convertible soft-tops/open cabins:
     * - `SOLID` / `GLOSS_BLACK`: Full-length dual stripes across hood, painted roof, and rear decklid/tailgate.
     * - `PANO`: Stripes clip strictly to front hood and rear decklid/tailgate with zero bleed over panoramic glass.
     * - `SUNROOF` (`GLASS`, open or closed): Stripes run on hood, clip cleanly around the sunroof opening,
     *   and resume on the painted rear roof and tailgate/decklid.
     * - `SUNROOF` (`BODY_COLOR`, closed): Stripes run continuously across the painted sunroof panel,
     *   with the thin dark perimeter seam drawn over them (when `!compactMode`).
     * - `SUNROOF` (`BODY_COLOR`, open): Stripes clip cleanly out of the open aperture so they never bleed
     *   over the exposed seats.
     * - `Convertible / Roadster`: Stripes clip strictly to front hood and rear decklid (never over the soft top or open cabin).
     */
    internal fun resolveBodyworkStripeYSegments(
        appearance: VehicleAvatarAppearance,
        roofOpen: Boolean
    ): List<Pair<Float, Float>> {
        val model = appearance.model
        val roofStyle = appearance.effectiveGenericRoofStyle
        val hasCargoBox = appearance.effectiveRoofCargoBoxStyle != RoofCargoBoxStyle.NONE
        val effectiveSunroofOpen = appearance.isSunroofWeatherActive &&
            roofOpen &&
            !hasCargoBox

        val includeFullPaintedRoof = !hasCargoBox && (
            roofStyle == GenericRoofStyle.SOLID ||
                roofStyle == GenericRoofStyle.GLOSS_BLACK ||
                (roofStyle == GenericRoofStyle.SUNROOF &&
                    appearance.sunroofPanelType == SunroofPanelType.BODY_COLOR &&
                    !effectiveSunroofOpen)
            )
        val clipAroundSunroofAperture = !hasCargoBox &&
            roofStyle == GenericRoofStyle.SUNROOF &&
            !includeFullPaintedRoof

        return when {
            model == VehicleAvatarModel.MACH_E -> listOf(
                0.155f to 0.362f, // Front hood/fascia (stops cleanly before windshield cowl)
                0.818f to 0.922f  // Rear liftgate/decklid (starts cleanly behind rear glass)
            )
            model == VehicleAvatarModel.MUSTANG && appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE -> listOf(
                0.145f to 0.388f, // Front hood (stops cleanly before windshield cowl)
                0.798f to 0.928f  // Rear trunk decklid (never across soft top or open cabin)
            )
            model == VehicleAvatarModel.MUSTANG -> listOf(
                0.145f to 0.388f, // Mustang Fastback front hood
                0.518f to 0.672f, // Mustang Fastback painted hard roof (strictly between front & rear glass)
                0.822f to 0.928f  // Mustang Fastback rear decklid
            )
            model == VehicleAvatarModel.CONVERTIBLE -> listOf(
                0.160f to 0.375f, // Convertible / Roadster front hood
                0.798f to 0.918f  // Convertible / Roadster rear decklid (never across soft top or open cabin)
            )
            model == VehicleAvatarModel.STATION_WAGON -> buildList {
                add(0.148f to 0.330f) // Front hood
                if (includeFullPaintedRoof) {
                    add(0.469f to 0.802f) // Continuous painted roof + closed Body-Color sunroof
                } else if (clipAroundSunroofAperture) {
                    add(0.469f to 0.491f) // Painted roof header ahead of sunroof aperture
                    add(0.599f to 0.802f) // Painted rear roof behind sunroof aperture
                }
                add(0.906f to 0.936f) // Rear tailgate
            }
            model == VehicleAvatarModel.SEDAN -> buildList {
                add(0.162f to 0.344f) // Front hood
                if (includeFullPaintedRoof) {
                    add(0.481f to 0.678f) // Continuous painted roof + closed Body-Color sunroof
                } else if (clipAroundSunroofAperture) {
                    add(0.481f to 0.494f) // Painted roof header ahead of sunroof aperture
                    add(0.586f to 0.678f) // Painted rear roof behind sunroof aperture
                }
                add(0.808f to 0.918f) // Rear decklid
            }
            model == VehicleAvatarModel.HOT_HATCH -> buildList {
                add(0.188f to 0.354f) // Front hood
                if (includeFullPaintedRoof) {
                    add(0.490f to 0.776f) // Continuous painted roof + closed Body-Color sunroof
                } else if (clipAroundSunroofAperture) {
                    add(0.490f to 0.504f) // Painted roof header ahead of sunroof aperture
                    add(0.606f to 0.776f) // Painted rear roof behind sunroof aperture
                }
                add(0.868f to 0.904f) // Rear tailgate
            }
            model == VehicleAvatarModel.SPORTS_COUPE -> buildList {
                add(0.146f to 0.352f) // Front hood
                if (includeFullPaintedRoof) {
                    add(0.501f to 0.658f) // Continuous painted roof + closed Body-Color sunroof
                } else if (clipAroundSunroofAperture) {
                    add(0.501f to 0.509f) // Painted roof header ahead of sunroof aperture
                    add(0.596f to 0.658f) // Painted rear roof behind sunroof aperture
                }
                add(0.826f to 0.924f) // Rear decklid
            }
            model == VehicleAvatarModel.MUSCLE_CAR -> buildList {
                if (appearance.specialModEnabled) {
                    // Split hood stripes cleanly around raised Shaker Hood Scoop
                    add(0.148f to 0.220f)
                    add(0.380f to 0.405f)
                } else {
                    add(0.148f to 0.405f)
                }
                if (includeFullPaintedRoof) {
                    add(0.527f to 0.688f) // Continuous painted roof + closed Body-Color sunroof
                } else if (clipAroundSunroofAperture) {
                    add(0.527f to 0.538f) // Painted roof header ahead of sunroof aperture
                    add(0.624f to 0.688f) // Painted rear roof behind sunroof aperture
                }
                add(0.822f to 0.922f) // Rear decklid
            }
            model == VehicleAvatarModel.CROSSOVER_CUV -> buildList {
                add(0.162f to 0.340f) // Front hood
                if (includeFullPaintedRoof) {
                    add(0.482f to 0.728f)
                } else if (clipAroundSunroofAperture) {
                    add(0.482f to 0.496f)
                    add(0.596f to 0.728f)
                }
                add(0.856f to 0.918f) // Rear liftgate
            }
            model == VehicleAvatarModel.SUV_4X4 -> buildList {
                add(0.158f to 0.312f) // Front hood
                if (includeFullPaintedRoof) {
                    add(0.456f to 0.778f)
                } else if (clipAroundSunroofAperture) {
                    add(0.456f to 0.474f)
                    add(0.582f to 0.778f)
                }
                add(0.892f to 0.924f) // Rear tailgate
            }
            model == VehicleAvatarModel.PICKUP_TRUCK -> {
                val dims = resolvePickupDimensions(appearance.pickupCabStyle, appearance.pickupBedLength)
                val cabSpan = dims.cabRoofBottomY - dims.cabRoofTopY
                val sunTop = dims.cabRoofTopY + cabSpan * 0.16f
                val sunBottom = dims.cabRoofTopY + cabSpan * 0.62f
                buildList {
                    add((dims.topY + 0.004f) to (dims.windshieldTopY - 0.018f))
                    if (includeFullPaintedRoof) {
                        add((dims.cabRoofTopY + 0.004f) to (dims.cabRoofBottomY - 0.004f))
                    } else if (clipAroundSunroofAperture) {
                        add((dims.cabRoofTopY + 0.004f) to (sunTop - 0.004f))
                        add((sunBottom + 0.004f) to (dims.cabRoofBottomY - 0.004f))
                    }
                    add((dims.bedBottomY + 0.004f) to (dims.bottomY - 0.004f))
                }
            }
            else -> listOf(
                0.155f to 0.362f,
                0.818f to 0.922f
            )
        }
    }

    /**
     * Renders strict bodywork-clipped dual racing stripes (or single center spine stripe on Motorcycle).
     */
    fun drawPanelClippedRacingStripes(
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
        val model = appearance.model
        canvas.save()
        canvas.clipPath(bodyPath)
        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = stripeArgb
            style = Paint.Style.FILL
        }
        val isLightStripe = stripeStyle == VehicleStripeStyle.WHITE ||
            stripeStyle == VehicleStripeStyle.GOLD ||
            stripeStyle == VehicleStripeStyle.SILVER ||
            (stripeStyle == VehicleStripeStyle.CUSTOM &&
                CustomColorHexUtils.derivePaintSwatch(appearance.customStripeColorHex).isLightPaint)
        val stripeEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isLightStripe) Color.argb(95, 15, 23, 42) else Color.argb(95, 241, 245, 249)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
        }

        if (model == VehicleAvatarModel.MOTORCYCLE) {
            // Single center accent spine stripe along front nose cone, fuel tank & rear tail cowl
            val bikeSegments = listOf(
                0.215f to 0.238f, // Front fairing nose ahead of bubble windscreen
                0.360f to 0.468f, // Fuel tank ahead of rider torso
                0.665f to 0.850f  // Rear tail cowl behind rider
            )
            bikeSegments.forEach { (startY, endY) ->
                val centerSeg = RectF(w * 0.472f, h * startY, w * 0.528f, h * endY)
                canvas.drawRect(centerSeg, stripePaint)
                if (!compactMode) {
                    canvas.drawRect(centerSeg, stripeEdgePaint)
                }
            }
            canvas.restore()
            return
        }

        val ySegments = resolveBodyworkStripeYSegments(
            appearance = appearance,
            roofOpen = roofOpen
        )
        ySegments.forEach { (startY, endY) ->
            if (endY > startY) {
                val leftSeg = RectF(w * 0.425f, h * startY, w * 0.482f, h * endY)
                val rightSeg = RectF(w * 0.518f, h * startY, w * 0.575f, h * endY)
                canvas.drawRect(leftSeg, stripePaint)
                canvas.drawRect(rightSeg, stripePaint)
                if (!compactMode) {
                    canvas.drawRect(leftSeg, stripeEdgePaint)
                    canvas.drawRect(rightSeg, stripeEdgePaint)
                }
            }
        }
        canvas.restore()
    }

    private fun drawRoofRailsPair(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        rails: FlexRoofRails,
        railX: Float,
        topY: Float,
        bottomY: Float
    ) {
        val rightX = 1f - railX
        when (rails) {
            FlexRoofRails.NONE -> Unit
            FlexRoofRails.BLACK -> {
                val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(18, 22, 30)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.024f).coerceAtLeast(1.8f)
                    strokeCap = Paint.Cap.ROUND
                }
                val railEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(135, 100, 116, 139)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(w * railX, h * topY, w * railX, h * bottomY, railPaint)
                canvas.drawLine(w * rightX, h * topY, w * rightX, h * bottomY, railPaint)
                canvas.drawLine(w * railX, h * topY, w * railX, h * bottomY, railEdge)
                canvas.drawLine(w * rightX, h * topY, w * rightX, h * bottomY, railEdge)
            }
            FlexRoofRails.SILVER -> {
                val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(214, 224, 236)
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.024f).coerceAtLeast(1.8f)
                    strokeCap = Paint.Cap.ROUND
                }
                val railCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.STROKE
                    strokeWidth = (size * 0.009f).coerceAtLeast(0.8f)
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawLine(w * railX, h * topY, w * railX, h * bottomY, railPaint)
                canvas.drawLine(w * rightX, h * topY, w * rightX, h * bottomY, railPaint)
                canvas.drawLine(w * railX, h * topY, w * railX, h * bottomY, railCore)
                canvas.drawLine(w * rightX, h * topY, w * rightX, h * bottomY, railCore)
            }
        }
    }

    private fun drawRoofCargoBoxIfEnabled(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        cargoStyle: RoofCargoBoxStyle,
        topY: Float,
        bottomY: Float,
        compactMode: Boolean
    ) {
        if (cargoStyle == RoofCargoBoxStyle.NONE) return

        val boxLeft = w * 0.405f
        val boxRight = w * 0.595f
        val boxTop = h * topY
        val boxBottom = h * bottomY

        // Crossbars anchoring the aerodynamic ski/cargo box
        if (!compactMode) {
            val crossbarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 41, 59)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.014f).coerceAtLeast(1.0f)
                strokeCap = Paint.Cap.ROUND
            }
            val bar1Y = boxTop + (boxBottom - boxTop) * 0.25f
            val bar2Y = boxTop + (boxBottom - boxTop) * 0.75f
            canvas.drawLine(w * 0.328f, bar1Y, w * 0.672f, bar1Y, crossbarPaint)
            canvas.drawLine(w * 0.328f, bar2Y, w * 0.672f, bar2Y, crossbarPaint)
        }

        // Streamlined teardrop Thule/Yakima-style aero cargo carrier path
        val boxPath = Path().apply {
            moveTo(cx, boxTop)
            cubicTo(boxRight - w * 0.015f, boxTop, boxRight, boxTop + h * 0.045f, boxRight, boxTop + (boxBottom - boxTop) * 0.35f)
            lineTo(boxRight - w * 0.006f, boxBottom - h * 0.032f)
            quadTo(cx, boxBottom, boxLeft + w * 0.006f, boxBottom - h * 0.032f)
            lineTo(boxLeft, boxTop + (boxBottom - boxTop) * 0.35f)
            cubicTo(boxLeft, boxTop + h * 0.045f, boxLeft + w * 0.015f, boxTop, cx, boxTop)
            close()
        }

        val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = if (cargoStyle == RoofCargoBoxStyle.BODY_COLOR) {
                buildBodyPaintShader(
                    leftX = boxLeft,
                    rightX = boxRight,
                    centerY = (boxTop + boxBottom) * 0.5f,
                    swatch = swatch,
                    paintFinish = PaintFinish.GLOSS
                )
            } else {
                LinearGradient(
                    boxLeft, (boxTop + boxBottom) * 0.5f,
                    boxRight, (boxTop + boxBottom) * 0.5f,
                    intArrayOf(
                        Color.rgb(10, 12, 18),
                        Color.rgb(24, 30, 40),
                        Color.rgb(52, 62, 78),
                        Color.rgb(24, 30, 40),
                        Color.rgb(10, 12, 18)
                    ),
                    floatArrayOf(0f, 0.24f, 0.50f, 0.76f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        }
        val boxBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (cargoStyle == RoofCargoBoxStyle.BODY_COLOR && swatch.isLightPaint) {
                Color.rgb(30, 41, 59)
            } else {
                Color.argb(185, 203, 213, 225)
            }
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.013f).coerceAtLeast(1.0f)
        }
        canvas.drawPath(boxPath, boxFill)
        canvas.drawPath(boxPath, boxBorder)

        if (!compactMode) {
            val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(135, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.009f).coerceAtLeast(0.8f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(cx, boxTop + h * 0.025f, cx, boxBottom - h * 0.025f, spinePaint)
        }
    }

    /**
     * Static placeholder avatar for the Mystery (?) selector slot.
     */
    fun drawMysteryStaticOverlay(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        val badgeRadius = w * 0.155f
        val cy = h * 0.54f
        val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 15, 23, 42)
            style = Paint.Style.FILL
        }
        val badgeRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(56, 189, 248)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.018f).coerceAtLeast(1.4f)
        }
        canvas.drawCircle(cx, cy, badgeRadius, badgeBg)
        canvas.drawCircle(cx, cy, badgeRadius, badgeRing)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(224, 242, 254)
            textSize = (badgeRadius * 1.42f).coerceAtLeast(12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        canvas.drawText("?", cx, baseline, textPaint)

        drawHeadlights(0.32f, 0.405f, 0.21f, 0.195f)
        drawTaillights(0.325f, 0.425f, 0.888f, 0.894f)
    }

    // ── Shared Open-Cabin Convertible Interior Renderer ───────────────────────────────────

    private fun drawOpenConvertibleCabin(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        interior: ConvertibleInteriorColor,
        cabinTopY: Float,
        cabinBottomY: Float,
        bootColorArgb: Int,
        compactMode: Boolean = false
    ) {
        val cabinRect = RectF(w * 0.345f, cabinTopY, w * 0.655f, cabinBottomY)
        val carpetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.carpetArgb
            style = Paint.Style.FILL
        }
        val rimStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        canvas.drawRoundRect(cabinRect, size * 0.025f, size * 0.025f, carpetPaint)
        canvas.drawRoundRect(cabinRect, size * 0.025f, size * 0.025f, rimStroke)

        // Dashboard cowl + compact left-hand steering wheel
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 28, 38)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(w * 0.352f, cabinTopY + h * 0.005f, w * 0.648f, cabinTopY + h * 0.048f),
            size * 0.012f,
            size * 0.012f,
            dashPaint
        )
        if (!compactMode) {
            val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
            }
            canvas.drawCircle(w * 0.425f, cabinTopY + h * 0.056f, w * 0.032f, wheelPaint)
        }

        // Center console tunnel
        val consolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(26, 33, 46)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(w * 0.478f, cabinTopY + h * 0.048f, w * 0.522f, cabinBottomY - h * 0.095f),
            size * 0.010f,
            size * 0.010f,
            consolePaint
        )

        // Leather front bucket seats + rear 2-seat bench in chosen interior color
        val seatFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.seatBaseArgb
            style = Paint.Style.FILL
        }
        val seatBolster = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.seatBolsterArgb
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.014f).coerceAtLeast(1.1f)
        }
        val headrestPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = interior.seatBolsterArgb
            style = Paint.Style.FILL
        }

        // Front Left & Right Bucket Seats
        val frontTop = cabinTopY + h * 0.068f
        val frontBottom = cabinTopY + h * 0.165f
        val leftSeat = RectF(w * 0.365f, frontTop, w * 0.468f, frontBottom)
        val rightSeat = RectF(w * 0.532f, frontTop, w * 0.635f, frontBottom)
        listOf(leftSeat, rightSeat).forEach { seat ->
            canvas.drawRoundRect(seat, size * 0.016f, size * 0.016f, seatFill)
            canvas.drawRoundRect(seat, size * 0.016f, size * 0.016f, seatBolster)
            if (!compactMode) {
                val hr = RectF(seat.left + w * 0.018f, seat.bottom - h * 0.032f, seat.right - w * 0.018f, seat.bottom - h * 0.004f)
                canvas.drawRoundRect(hr, size * 0.010f, size * 0.010f, headrestPaint)
            }
        }

        // Rear 2-seat bench
        val rearTop = frontBottom + h * 0.022f
        val rearBottom = cabinBottomY - h * 0.038f
        val rearLeft = RectF(w * 0.372f, rearTop, w * 0.492f, rearBottom)
        val rearRight = RectF(w * 0.508f, rearTop, w * 0.628f, rearBottom)
        listOf(rearLeft, rearRight).forEach { bench ->
            canvas.drawRoundRect(bench, size * 0.014f, size * 0.014f, seatFill)
            canvas.drawRoundRect(bench, size * 0.014f, size * 0.014f, seatBolster)
        }

        // Compact folded top boot / rear rollover deck bar
        val bootPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bootColorArgb
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(
            RectF(w * 0.358f, cabinBottomY - h * 0.032f, w * 0.642f, cabinBottomY - h * 0.004f),
            size * 0.010f,
            size * 0.010f,
            bootPaint
        )
    }

    // ── Step 9.6.5: Zero-Allocation Reactive Telemetry Effect Renderers ───────────────────
    // All Paint & Path instances are pre-allocated once at object initialization so live
    // reactive effects (Brake Lights + CHMSL, Alert Perimeter Halo, Aero Slipstream Streaks)
    // add zero heap/GC churn on low-DPI SYNC 3 or SYNC 4A head units.

    private val reactiveHaloOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val reactiveHaloCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val reactiveSlipstreamOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val reactiveSlipstreamCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val reactiveSlipstreamPath = Path()
    private val reactiveBrakeOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val reactiveBrakeCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val reactiveBrakeHotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val reactiveChmslGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val reactiveChmslCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val reactiveChmslHotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    /**
     * Renders a contoured perimeter halo around [bodyPath] for [ReactiveAlertHaloStage].
     * Uses translucent alphas (`<= 232`, below `NORMALIZED_BODY_ALPHA_THRESHOLD = 245`) so
     * [MachEVehicleDrawable.normalizeTransparentCanvasPadding] treats the halo as soft overhang
     * and never shrinks or clips the vehicle silhouette at `1.0x–2.5x` Map Icon Scale.
     */
    @Synchronized
    fun drawReactiveAlertPerimeterHalo(
        canvas: Canvas,
        bodyPath: Path,
        size: Int,
        stage: ReactiveAlertHaloStage,
        alertFlashesAllowed: Boolean = true
    ) {
        if (stage == ReactiveAlertHaloStage.NONE) return
        if (!alertFlashesAllowed &&
            (stage == ReactiveAlertHaloStage.ALERT_PULSE_A || stage == ReactiveAlertHaloStage.ALERT_PULSE_B)
        ) {
            return
        }
        when (stage) {
            ReactiveAlertHaloStage.NIGHT_AMBIENT -> {
                reactiveHaloOuterPaint.color = Color.argb(115, 56, 189, 248)
                reactiveHaloOuterPaint.strokeWidth = (size * 0.132f).coerceAtLeast(6.5f)
                reactiveHaloCorePaint.color = Color.argb(178, 186, 230, 253)
                reactiveHaloCorePaint.strokeWidth = (size * 0.076f).coerceAtLeast(3.8f)
            }
            ReactiveAlertHaloStage.ALERT_PULSE_A -> {
                reactiveHaloOuterPaint.color = Color.argb(182, 239, 68, 68)
                reactiveHaloOuterPaint.strokeWidth = (size * 0.148f).coerceAtLeast(7.4f)
                reactiveHaloCorePaint.color = Color.argb(232, 255, 92, 118)
                reactiveHaloCorePaint.strokeWidth = (size * 0.084f).coerceAtLeast(4.2f)
            }
            ReactiveAlertHaloStage.ALERT_PULSE_B -> {
                reactiveHaloOuterPaint.color = Color.argb(164, 245, 158, 11)
                reactiveHaloOuterPaint.strokeWidth = (size * 0.136f).coerceAtLeast(6.8f)
                reactiveHaloCorePaint.color = Color.argb(224, 251, 191, 36)
                reactiveHaloCorePaint.strokeWidth = (size * 0.078f).coerceAtLeast(3.9f)
            }
            ReactiveAlertHaloStage.NONE -> return
        }
        canvas.drawPath(bodyPath, reactiveHaloOuterPaint)
        canvas.drawPath(bodyPath, reactiveHaloCorePaint)
    }

    /**
     * Renders an alternating ketchup-red (`#DC2626`) and mustard-amber (`#F59E0B`) perimeter halo
     * around the Mystery Wienermobile silhouette during active alerts or animation previews.
     */
    @Synchronized
    fun drawWienermobileCondimentAlertHalo(
        canvas: Canvas,
        bodyPath: Path,
        size: Int,
        isKetchupPhase: Boolean
    ) {
        if (isKetchupPhase) {
            // Ketchup-Red (#DC2626) outer halo + warm Mustard-Amber (#F59E0B) inner rim
            reactiveHaloOuterPaint.color = Color.argb(184, 0xDC, 0x26, 0x26)
            reactiveHaloOuterPaint.strokeWidth = (size * 0.146f).coerceAtLeast(7.2f)
            reactiveHaloCorePaint.color = Color.argb(228, 0xF5, 0x9E, 0x0B)
            reactiveHaloCorePaint.strokeWidth = (size * 0.078f).coerceAtLeast(3.9f)
        } else {
            // Mustard-Amber (#F59E0B) outer halo + crisp Ketchup-Red (#DC2626) inner rim
            reactiveHaloOuterPaint.color = Color.argb(184, 0xF5, 0x9E, 0x0B)
            reactiveHaloOuterPaint.strokeWidth = (size * 0.142f).coerceAtLeast(7.0f)
            reactiveHaloCorePaint.color = Color.argb(228, 0xDC, 0x26, 0x26)
            reactiveHaloCorePaint.strokeWidth = (size * 0.080f).coerceAtLeast(4.0f)
        }
        canvas.drawPath(bodyPath, reactiveHaloOuterPaint)
        canvas.drawPath(bodyPath, reactiveHaloCorePaint)
    }

    /**
     * Renders faint animated aerodynamic wind streaks off the front fenders and side mirrors
     * (or front fairing and handlebars on [VehicleAvatarModel.MOTORCYCLE]) when speed exceeds
     * `reactiveSlipstreamMinMph`.
     */
    @Synchronized
    fun drawReactiveSlipstreamStreaks(
        canvas: Canvas,
        w: Float,
        h: Float,
        size: Int,
        model: VehicleAvatarModel,
        appearance: VehicleAvatarAppearance,
        phase: Int
    ) {
        if (phase !in 1..3) return
        val phaseShift = (phase - 1) * 0.022f

        reactiveSlipstreamOuterPaint.color = Color.argb(92, 125, 211, 252)
        reactiveSlipstreamOuterPaint.strokeWidth = (size * 0.024f).coerceAtLeast(1.6f)
        reactiveSlipstreamCorePaint.color = Color.argb(182, 224, 242, 254)
        reactiveSlipstreamCorePaint.strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)

        reactiveSlipstreamPath.rewind()

        if (model == VehicleAvatarModel.MOTORCYCLE) {
            // Front fairing bow streaks + handlebar tip slipstream trails
            val noseStart = 0.21f + phaseShift * 0.6f
            val noseEnd = noseStart + 0.125f
            reactiveSlipstreamPath.moveTo(w * 0.37f, h * noseStart)
            reactiveSlipstreamPath.quadTo(w * 0.32f, h * ((noseStart + noseEnd) * 0.5f), w * 0.31f, h * noseEnd)
            reactiveSlipstreamPath.moveTo(w * 0.63f, h * noseStart)
            reactiveSlipstreamPath.quadTo(w * 0.68f, h * ((noseStart + noseEnd) * 0.5f), w * 0.69f, h * noseEnd)

            val barStart = 0.355f + phaseShift
            val barEnd = barStart + 0.165f
            reactiveSlipstreamPath.moveTo(w * 0.275f, h * barStart)
            reactiveSlipstreamPath.lineTo(w * 0.265f, h * barEnd)
            reactiveSlipstreamPath.moveTo(w * 0.725f, h * barStart)
            reactiveSlipstreamPath.lineTo(w * 0.735f, h * barEnd)
        } else {
            val fenderX = when (model) {
                VehicleAvatarModel.EXPLORER,
                VehicleAvatarModel.BRONCO,
                VehicleAvatarModel.FLEX,
                VehicleAvatarModel.SUV_4X4,
                VehicleAvatarModel.PICKUP_TRUCK -> 0.232f
                VehicleAvatarModel.CROSSOVER_CUV,
                VehicleAvatarModel.HOT_HATCH -> 0.244f
                else -> 0.258f
            }
            val mirrorOuterX = (fenderX - 0.058f).coerceAtLeast(0.155f)
            val fenderTopY = when (model) {
                VehicleAvatarModel.PICKUP_TRUCK -> {
                    val dims = resolvePickupDimensions(appearance.pickupCabStyle, appearance.pickupBedLength)
                    dims.topY + 0.035f
                }
                VehicleAvatarModel.HOT_HATCH -> 0.22f
                else -> 0.185f
            } + phaseShift * 0.75f
            val fenderBottomY = fenderTopY + 0.145f

            // Front fender aero wake arcs
            reactiveSlipstreamPath.moveTo(w * (fenderX + 0.042f), h * fenderTopY)
            reactiveSlipstreamPath.quadTo(
                w * (fenderX - 0.015f),
                h * ((fenderTopY + fenderBottomY) * 0.5f),
                w * (fenderX - 0.022f),
                h * fenderBottomY
            )
            reactiveSlipstreamPath.moveTo(w * (1f - fenderX - 0.042f), h * fenderTopY)
            reactiveSlipstreamPath.quadTo(
                w * (1f - fenderX + 0.015f),
                h * ((fenderTopY + fenderBottomY) * 0.5f),
                w * (1f - fenderX + 0.022f),
                h * fenderBottomY
            )

            // Side-mirror trailing slipstream streaks
            val mirrorStartY = 0.425f + phaseShift
            val mirrorEndY = mirrorStartY + 0.185f
            reactiveSlipstreamPath.moveTo(w * mirrorOuterX, h * mirrorStartY)
            reactiveSlipstreamPath.lineTo(w * (mirrorOuterX - 0.008f), h * mirrorEndY)
            reactiveSlipstreamPath.moveTo(w * (1f - mirrorOuterX), h * mirrorStartY)
            reactiveSlipstreamPath.lineTo(w * (1f - mirrorOuterX + 0.008f), h * mirrorEndY)
        }

        canvas.drawPath(reactiveSlipstreamPath, reactiveSlipstreamOuterPaint)
        canvas.drawPath(reactiveSlipstreamPath, reactiveSlipstreamCorePaint)
    }

    /**
     * Flares the rear taillights brighter and illuminates a center high-mount third brake light
     * (CHMSL) when deceleration exceeds the `-0.15G` engage threshold (held until `-0.08G` release
     * while speed `> 3.0 mph`).
     */
    @Synchronized
    fun drawReactiveBrakeLightsAndChmsl(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        model: VehicleAvatarModel,
        appearance: VehicleAvatarAppearance
    ) {
        reactiveBrakeOuterPaint.color = Color.argb(215, 239, 68, 68)
        reactiveBrakeOuterPaint.strokeWidth = (size * 0.074f).coerceAtLeast(4.4f)
        reactiveBrakeCorePaint.color = Color.argb(242, 255, 42, 74)
        reactiveBrakeCorePaint.strokeWidth = (size * 0.040f).coerceAtLeast(2.6f)
        reactiveBrakeHotPaint.color = Color.argb(240, 255, 228, 214)
        reactiveBrakeHotPaint.strokeWidth = (size * 0.017f).coerceAtLeast(1.2f)

        if (model == VehicleAvatarModel.MOTORCYCLE) {
            // Single centered high-output motorcycle rear brake lamp flare
            val y = h * 0.858f
            canvas.drawLine(w * 0.445f, y, w * 0.555f, y, reactiveBrakeOuterPaint)
            canvas.drawLine(w * 0.452f, y, w * 0.548f, y, reactiveBrakeCorePaint)
            canvas.drawLine(w * 0.465f, y, w * 0.535f, y, reactiveBrakeHotPaint)
            return
        }

        if (model == VehicleAvatarModel.LUCID_AIR) {
            // Full-width Lucid Air rear light blade brake flare + upper glass canopy CHMSL bar
            reactiveSlipstreamPath.rewind()
            reactiveSlipstreamPath.moveTo(w * 0.32f, h * 0.896f)
            reactiveSlipstreamPath.quadTo(cx, h * 0.916f, w * 0.68f, h * 0.896f)
            canvas.drawPath(reactiveSlipstreamPath, reactiveBrakeOuterPaint)
            canvas.drawPath(reactiveSlipstreamPath, reactiveBrakeCorePaint)
            canvas.drawPath(reactiveSlipstreamPath, reactiveBrakeHotPaint)
            drawChmslBar(canvas, w, h, cx, size, chmslY = 0.822f, halfWidthFraction = 0.088f)
            return
        }

        var leftX1 = 0.32f
        var leftX2 = 0.425f
        var y1 = 0.900f
        var y2 = 0.904f
        var chmslY = 0.818f
        var chmslHalfW = 0.082f

        when (model) {
            VehicleAvatarModel.MACH_E -> {
                leftX1 = 0.325f; leftX2 = 0.425f; y1 = 0.885f; y2 = 0.892f
                chmslY = 0.798f; chmslHalfW = 0.082f
            }
            VehicleAvatarModel.MUSTANG -> {
                leftX1 = 0.32f; leftX2 = 0.43f; y1 = 0.902f; y2 = 0.905f
                chmslY = if (appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) 0.842f else 0.812f
                chmslHalfW = 0.084f
            }
            VehicleAvatarModel.BMW_E93 -> {
                leftX1 = 0.305f; leftX2 = 0.425f; y1 = 0.896f; y2 = 0.902f
                chmslY = 0.835f; chmslHalfW = 0.082f
            }
            VehicleAvatarModel.FLEX -> {
                leftX1 = 0.285f; leftX2 = 0.385f; y1 = 0.914f; y2 = 0.914f
                chmslY = 0.845f; chmslHalfW = 0.095f
            }
            VehicleAvatarModel.STATION_WAGON -> {
                leftX1 = 0.31f; leftX2 = 0.42f; y1 = 0.912f; y2 = 0.918f
                chmslY = 0.838f; chmslHalfW = 0.088f
            }
            VehicleAvatarModel.SEDAN -> {
                leftX1 = 0.305f; leftX2 = 0.415f; y1 = 0.896f; y2 = 0.900f
                chmslY = 0.792f; chmslHalfW = 0.082f
            }
            VehicleAvatarModel.HOT_HATCH -> {
                leftX1 = 0.295f; leftX2 = 0.410f; y1 = 0.884f; y2 = 0.890f
                chmslY = 0.795f; chmslHalfW = 0.088f
            }
            VehicleAvatarModel.SPORTS_COUPE -> {
                leftX1 = 0.290f; leftX2 = 0.415f; y1 = 0.898f; y2 = 0.904f
                chmslY = 0.795f; chmslHalfW = 0.078f
            }
            VehicleAvatarModel.MUSCLE_CAR -> {
                leftX1 = 0.290f; leftX2 = 0.420f; y1 = 0.908f; y2 = 0.908f
                chmslY = 0.795f; chmslHalfW = 0.086f
            }
            VehicleAvatarModel.CONVERTIBLE -> {
                leftX1 = 0.310f; leftX2 = 0.420f; y1 = 0.892f; y2 = 0.898f
                chmslY = 0.832f; chmslHalfW = 0.080f
            }
            VehicleAvatarModel.CROSSOVER_CUV -> {
                leftX1 = 0.305f; leftX2 = 0.418f; y1 = 0.898f; y2 = 0.904f
                chmslY = 0.812f; chmslHalfW = 0.086f
            }
            VehicleAvatarModel.SUV_4X4 -> {
                leftX1 = 0.280f; leftX2 = 0.395f; y1 = 0.905f; y2 = 0.908f
                chmslY = 0.828f; chmslHalfW = 0.092f
            }
            VehicleAvatarModel.PICKUP_TRUCK -> {
                val dims = resolvePickupDimensions(appearance.pickupCabStyle, appearance.pickupBedLength)
                leftX1 = 0.275f; leftX2 = 0.370f
                y1 = dims.bottomY - 0.014f
                y2 = dims.bottomY - 0.014f
                chmslY = dims.rearWindowTopY + 0.008f
                chmslHalfW = 0.086f
            }
            VehicleAvatarModel.EXPLORER -> {
                leftX1 = 0.295f; leftX2 = 0.415f; y1 = 0.905f; y2 = 0.908f
                chmslY = 0.785f; chmslHalfW = 0.090f
            }
            VehicleAvatarModel.BRONCO -> {
                leftX1 = 0.275f; leftX2 = 0.340f; y1 = 0.875f; y2 = 0.875f
                chmslY = 0.835f; chmslHalfW = 0.076f
            }
            else -> Unit
        }

        // Flared left & right rear brake light clusters
        canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, reactiveBrakeOuterPaint)
        canvas.drawLine(w * (1f - leftX2), h * y2, w * (1f - leftX1), h * y1, reactiveBrakeOuterPaint)
        canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, reactiveBrakeCorePaint)
        canvas.drawLine(w * (1f - leftX2), h * y2, w * (1f - leftX1), h * y1, reactiveBrakeCorePaint)
        canvas.drawLine(w * leftX1, h * y1, w * leftX2, h * y2, reactiveBrakeHotPaint)
        canvas.drawLine(w * (1f - leftX2), h * y2, w * (1f - leftX1), h * y1, reactiveBrakeHotPaint)

        // Center High-Mount Stop Lamp (CHMSL / Third Brake Light)
        drawChmslBar(canvas, w, h, cx, size, chmslY = chmslY, halfWidthFraction = chmslHalfW)
    }

    private fun drawChmslBar(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        chmslY: Float,
        halfWidthFraction: Float
    ) {
        val y = h * chmslY
        val x1 = cx - w * halfWidthFraction
        val x2 = cx + w * halfWidthFraction

        reactiveChmslGlowPaint.color = Color.argb(205, 239, 68, 68)
        reactiveChmslGlowPaint.strokeWidth = (size * 0.044f).coerceAtLeast(2.8f)
        reactiveChmslCorePaint.color = Color.argb(242, 255, 52, 82)
        reactiveChmslCorePaint.strokeWidth = (size * 0.024f).coerceAtLeast(1.7f)
        reactiveChmslHotPaint.color = Color.argb(240, 255, 234, 218)
        reactiveChmslHotPaint.strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)

        canvas.drawLine(x1, y, x2, y, reactiveChmslGlowPaint)
        canvas.drawLine(x1 + w * 0.008f, y, x2 - w * 0.008f, y, reactiveChmslCorePaint)
        canvas.drawLine(x1 + w * 0.018f, y, x2 - w * 0.018f, y, reactiveChmslHotPaint)
    }
}

