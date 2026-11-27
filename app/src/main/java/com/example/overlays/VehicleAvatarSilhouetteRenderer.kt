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
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.LucidRoofArchTrim
import com.example.state.LucidRoofStyle
import com.example.state.ModelPaintSwatch
import com.example.state.VehicleAvatarAppearance

/**
 * Top-down silhouette geometry and model-specific interior/roof/trim renderers for the
 * Phase 3B1 vehicle lineup:
 * - Mustang Convertible (soft-top & open cabin)
 * - BMW E93 (body-color 3-piece retractable hardtop & open cabin)
 * - Lucid Air (Glass Canopy vs. Solid Metal + Platinum Chrome vs. Stealth Dark arches)
 * - Ford Flex (Body-Color 4-pane Vista Roof vs. Gloss Black cap + None/Black/Silver rails)
 * - Generic Sedan, Generic SUV, Generic Pickup Truck, and static Mystery (?) slot
 */
internal object VehicleAvatarSilhouetteRenderer {

    // ── Body Silhouette Paths ──────────────────────────────────────────────────────────────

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

    fun buildGenericPickupBodyPath(w: Float, h: Float): Path {
        val rect = RectF(w * 0.245f, h * 0.145f, w * 0.755f, h * 0.935f)
        return Path().apply {
            addRoundRect(rect, w * 0.072f, h * 0.044f, Path.Direction.CW)
        }
    }

    // ── Model-Specific Detail Renderers ────────────────────────────────────────────────────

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
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        // Long sculpted coupe hood vents
        val ventPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(135, 30, 41, 59) else Color.argb(165, 8, 13, 24)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(w * 0.355f, h * 0.265f, w * 0.405f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)
        canvas.drawRoundRect(RectF(w * 0.595f, h * 0.265f, w * 0.645f, h * 0.335f), size * 0.01f, size * 0.01f, ventPaint)

        // Swept convertible windshield frame
        val windshield = Path().apply {
            moveTo(w * 0.34f, h * 0.41f)
            quadTo(cx, h * 0.375f, w * 0.66f, h * 0.41f)
            lineTo(w * 0.64f, h * 0.505f)
            quadTo(cx, h * 0.488f, w * 0.36f, h * 0.505f)
            close()
        }
        drawGlass(windshield, h * 0.375f, h * 0.51f, true)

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
                bootColorArgb = appearance.convertibleSoftTopColor.baseArgb
            )
        } else {
            drawMustangSoftTopRoof(
                canvas = canvas,
                w = w,
                h = h,
                cx = cx,
                size = size,
                softTop = appearance.convertibleSoftTopColor,
                drawGlass = drawGlass
            )
        }

        // Rear deck spoiler lip
        val spoilerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 15, 23, 42)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.018f).coerceAtLeast(1.3f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.315f, h * 0.872f, w * 0.685f, h * 0.872f, spoilerPaint)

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
        drawGlass: (Path, Float, Float, Boolean) -> Unit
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

        // Subtle convertible fabric bow ribs & perimeter welt
        val bowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (softTop.isLightFabric) Color.argb(120, 71, 85, 105) else Color.argb(120, 226, 232, 240)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.010f).coerceAtLeast(0.9f)
        }
        canvas.drawLine(w * 0.365f, h * 0.575f, w * 0.635f, h * 0.575f, bowPaint)
        canvas.drawLine(w * 0.365f, h * 0.655f, w * 0.635f, h * 0.655f, bowPaint)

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
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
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

        // E93 raked windshield
        val windshield = Path().apply {
            moveTo(w * 0.33f, h * 0.405f)
            quadTo(cx, h * 0.378f, w * 0.67f, h * 0.405f)
            lineTo(w * 0.65f, h * 0.502f)
            quadTo(cx, h * 0.486f, w * 0.35f, h * 0.502f)
            close()
        }
        drawGlass(windshield, h * 0.378f, h * 0.505f, true)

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
                bootColorArgb = swatch.shadowArgb
            )
            // E93 hardtop tonneau decklid seam behind headrests
            val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (swatch.isLightPaint) Color.argb(120, 51, 65, 85) else Color.argb(125, 226, 232, 240)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            }
            canvas.drawLine(w * 0.315f, h * 0.798f, w * 0.685f, h * 0.798f, seamPaint)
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
                shader = LinearGradient(
                    w * 0.34f, h * 0.60f,
                    w * 0.66f, h * 0.60f,
                    intArrayOf(swatch.shadowArgb, swatch.midtoneArgb, swatch.highlightArgb, swatch.baseArgb, swatch.shadowArgb),
                    floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f),
                    Shader.TileMode.CLAMP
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
            canvas.drawLine(w * 0.356f, h * 0.595f, w * 0.644f, h * 0.595f, seamPaint)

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
        drawGlass: (Path, Float, Float, Boolean) -> Unit
    ) {
        // Sculpted aero hood lines
        val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(90, 51, 65, 85) else Color.argb(115, 191, 219, 254)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.365f, h * 0.21f, w * 0.34f, h * 0.35f, creasePaint)
        canvas.drawLine(w * 0.635f, h * 0.21f, w * 0.66f, h * 0.35f, creasePaint)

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
            drawGlass(fullCanopy, h * 0.32f, h * 0.848f, true)
            // Signature Lucid subtle crossbar bow inside glass canopy
            val bowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(135, 30, 41, 59)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.016f).coerceAtLeast(1.2f)
            }
            canvas.drawLine(w * 0.345f, h * 0.54f, w * 0.655f, h * 0.54f, bowPaint)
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
            drawGlass(windshield, h * 0.325f, h * 0.498f, true)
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
        if (headlightsOn) {
            val bladeGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(200, 147, 236, 255)
                style = Paint.Style.STROKE
                strokeWidth = (size * 0.036f).coerceAtLeast(2.4f)
                strokeCap = Paint.Cap.ROUND
            }
            val bladeCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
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
                color = Color.argb(175, 210, 232, 250)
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
        drawTaillights: (Float, Float, Float, Float) -> Unit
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
        drawGlass(windshield, h * 0.295f, h * 0.415f, true)
        drawGlass(rearGlass, h * 0.845f, h * 0.90f, false)

        val roofRect = RectF(w * 0.298f, h * 0.422f, w * 0.702f, h * 0.838f)

        if (appearance.flexRoofFinish == FlexRoofFinish.GLOSS_BLACK) {
            // Solid Gloss Black Appearance Package roof cap (no glass skylights)
            val glossCapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    w * 0.30f, h * 0.63f,
                    w * 0.70f, h * 0.63f,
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
            canvas.drawRoundRect(roofRect, size * 0.018f, size * 0.018f, glossBorderPaint)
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
        when (appearance.flexRoofRails) {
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
                canvas.drawLine(w * 0.314f, h * 0.435f, w * 0.314f, h * 0.825f, railPaint)
                canvas.drawLine(w * 0.686f, h * 0.435f, w * 0.686f, h * 0.825f, railPaint)
                canvas.drawLine(w * 0.314f, h * 0.435f, w * 0.314f, h * 0.825f, railEdge)
                canvas.drawLine(w * 0.686f, h * 0.435f, w * 0.686f, h * 0.825f, railEdge)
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
                canvas.drawLine(w * 0.314f, h * 0.435f, w * 0.314f, h * 0.825f, railPaint)
                canvas.drawLine(w * 0.686f, h * 0.435f, w * 0.686f, h * 0.825f, railPaint)
                canvas.drawLine(w * 0.314f, h * 0.435f, w * 0.314f, h * 0.825f, railCore)
                canvas.drawLine(w * 0.686f, h * 0.435f, w * 0.686f, h * 0.825f, railCore)
            }
        }

        // Hood character ribs
        val groovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(120, 148, 197, 253)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(w * 0.34f, h * 0.195f, w * 0.33f, h * 0.30f, groovePaint)
        canvas.drawLine(w * 0.66f, h * 0.195f, w * 0.67f, h * 0.30f, groovePaint)

        drawHeadlights(0.275f, 0.395f, 0.168f, 0.168f)
        drawTaillights(0.275f, 0.385f, 0.916f, 0.916f)
    }

    fun drawGenericSedanDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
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
        drawGlass(windshield, h * 0.338f, h * 0.478f, true)
        drawGlass(rearGlass, h * 0.675f, h * 0.812f, false)

        // Clean sedan roof panel outline
        val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.011f).coerceAtLeast(0.9f)
        }
        canvas.drawRoundRect(RectF(w * 0.345f, h * 0.478f, w * 0.655f, h * 0.682f), size * 0.016f, size * 0.016f, roofOutline)

        drawHeadlights(0.305f, 0.405f, 0.196f, 0.186f)
        drawTaillights(0.305f, 0.415f, 0.896f, 0.902f)
    }

    fun drawGenericSuvDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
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
        drawGlass(windshield, h * 0.308f, h * 0.448f, true)
        drawGlass(rearGlass, h * 0.79f, h * 0.89f, false)

        // Subtle roof contours
        val roofOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(95, 51, 65, 85) else Color.argb(115, 226, 232, 240)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
        }
        canvas.drawRoundRect(RectF(w * 0.322f, h * 0.452f, w * 0.678f, h * 0.782f), size * 0.02f, size * 0.02f, roofOutline)

        drawHeadlights(0.285f, 0.395f, 0.19f, 0.184f)
        drawTaillights(0.295f, 0.415f, 0.905f, 0.908f)
    }

    fun drawGenericPickupDetails(
        canvas: Canvas,
        w: Float,
        h: Float,
        cx: Float,
        size: Int,
        swatch: ModelPaintSwatch,
        drawGlass: (Path, Float, Float, Boolean) -> Unit,
        drawHeadlights: (Float, Float, Float, Float) -> Unit,
        drawTaillights: (Float, Float, Float, Float) -> Unit
    ) {
        // Upright truck windshield
        val windshield = Path().apply {
            moveTo(w * 0.295f, h * 0.325f)
            quadTo(cx, h * 0.31f, w * 0.705f, h * 0.325f)
            lineTo(w * 0.69f, h * 0.42f)
            quadTo(cx, h * 0.41f, w * 0.31f, h * 0.42f)
            close()
        }
        // Vertical rear crew-cab window
        val rearCabWindow = Path().apply {
            moveTo(w * 0.32f, h * 0.595f)
            lineTo(w * 0.68f, h * 0.595f)
            lineTo(w * 0.685f, h * 0.625f)
            lineTo(w * 0.315f, h * 0.625f)
            close()
        }
        drawGlass(windshield, h * 0.31f, h * 0.422f, true)
        drawGlass(rearCabWindow, h * 0.595f, h * 0.628f, false)

        // Cab roof seam
        val cabOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (swatch.isLightPaint) Color.argb(105, 51, 65, 85) else Color.argb(120, 226, 232, 240)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1f)
        }
        canvas.drawRoundRect(RectF(w * 0.31f, h * 0.425f, w * 0.69f, h * 0.592f), size * 0.015f, size * 0.015f, cabOutline)

        // Open dark pickup cargo bed with ribbed bedliner floor & tailgate
        val bedRect = RectF(w * 0.305f, h * 0.642f, w * 0.695f, h * 0.892f)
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

        // Bedliner floor ribs
        val ribPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(90, 148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.008f).coerceAtLeast(0.8f)
        }
        listOf(0.38f, 0.44f, 0.50f, 0.56f, 0.62f).forEach { rx ->
            canvas.drawLine(w * rx, h * 0.658f, w * rx, h * 0.876f, ribPaint)
        }

        // Squared truck headlights & vertical-edge rear taillights
        drawHeadlights(0.275f, 0.39f, 0.168f, 0.168f)
        drawTaillights(0.27f, 0.35f, 0.916f, 0.916f)
    }

    /**
     * Static placeholder avatar for the Mystery (?) selector slot.
     * Dynamic bogey/speed animation is deferred to Phase 3B2.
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
        bootColorArgb: Int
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
        val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(148, 163, 184)
            style = Paint.Style.STROKE
            strokeWidth = (size * 0.012f).coerceAtLeast(1.0f)
        }
        canvas.drawCircle(w * 0.425f, cabinTopY + h * 0.056f, w * 0.032f, wheelPaint)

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
            val hr = RectF(seat.left + w * 0.018f, seat.bottom - h * 0.032f, seat.right - w * 0.018f, seat.bottom - h * 0.004f)
            canvas.drawRoundRect(hr, size * 0.010f, size * 0.010f, headrestPaint)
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
}
