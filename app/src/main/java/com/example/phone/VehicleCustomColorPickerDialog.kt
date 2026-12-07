package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.state.CustomColorHexUtils
import com.example.state.ModelPaintCatalog
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared Exterior Body Paint palette section with model-filtered factory swatches
 * plus a `+ Custom` swatch tile that launches [VehicleCustomColorPickerDialog].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BodyPaintPaletteSection(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit,
    swatchTagPrefix: String,
    sectionTitle: String,
    selectedNameTestTag: String? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val selectedModel = appearance.model
    val resolvedSwatch = appearance.resolvedPaintSwatch
    val modelSwatches = remember(selectedModel) {
        ModelPaintCatalog.swatchesFor(selectedModel)
    }
    var showCustomBodyColorDialog by remember { mutableStateOf(false) }

    val isCustomActive = appearance.isCustomBodyColorActive
    val customHexDisplay = appearance.normalizedCustomBodyColorHex
        ?: CustomColorHexUtils.formatArgbToHex(resolvedSwatch.baseArgb)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = sectionTitle,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Text(
                text = resolvedSwatch.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent,
                fontWeight = FontWeight.SemiBold,
                modifier = if (selectedNameTestTag != null) {
                    Modifier.testTag(selectedNameTestTag)
                } else {
                    Modifier
                }
            )
        }

        val columnsPerRow = if (modelSwatches.size == 8) 4 else 5
        modelSwatches.chunked(columnsPerRow).forEach { rowSwatches ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                rowSwatches.forEach { swatch ->
                    val isSelected = !isCustomActive && swatch.paintColor == appearance.effectivePaintColor
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = swatch.displayName }
                            .clip(CircleShape)
                            .clickable(role = Role.RadioButton) {
                                onUpdateAppearance(
                                    appearance.copy(
                                        paintColor = swatch.paintColor,
                                        customBodyColorHex = null
                                    )
                                )
                            }
                            .testTag("${swatchTagPrefix}_${swatch.paintColor.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (isSelected) 38.dp else 32.dp)
                                .clip(CircleShape)
                                .background(Color(swatch.baseArgb))
                                .border(
                                    width = if (isSelected) 3.dp else 1.5.dp,
                                    color = if (isSelected) colors.accent else colors.outline,
                                    shape = CircleShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = if (swatch.isLightPaint) Color(0xFF0F172A) else Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // "+ Custom" Body Paint Swatch Tile Row
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CustomColorSwatchTile(
                isSelected = isCustomActive,
                activeHex = appearance.normalizedCustomBodyColorHex,
                label = if (isCustomActive) {
                    "+ Custom ($customHexDisplay)"
                } else {
                    "+ Custom"
                },
                contentDesc = "Custom exterior paint color picker",
                onClick = { showCustomBodyColorDialog = true },
                testTag = "${swatchTagPrefix}_custom"
            )
        }
    }

    if (showCustomBodyColorDialog) {
        VehicleCustomColorPickerDialog(
            title = "Custom Exterior Paint",
            initialHex = customHexDisplay,
            isBodyPaintPreview = true,
            onDismiss = { showCustomBodyColorDialog = false },
            onApplyHex = { normalizedHex ->
                showCustomBodyColorDialog = false
                onUpdateAppearance(
                    appearance.copy(
                        paintColor = VehiclePaintColor.CUSTOM,
                        customBodyColorHex = normalizedHex
                    )
                )
            },
            tagPrefix = "${swatchTagPrefix}_picker"
        )
    }
}

/**
 * Reusable `+ Custom` swatch tile rendered in both the Exterior Body Paint palette
 * and the unified Racing Stripe swatch row.
 */
@Composable
internal fun CustomColorSwatchTile(
    isSelected: Boolean,
    activeHex: String?,
    label: String,
    contentDesc: String,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val parsedCustomArgb = remember(activeHex) {
        CustomColorHexUtils.parseHexToArgb(activeHex)
    }
    val rainbowBrush = remember {
        Brush.sweepGradient(
            listOf(
                Color(0xFFEF4444),
                Color(0xFFF59E0B),
                Color(0xFF22C55E),
                Color(0xFF06B6D4),
                Color(0xFF3B82F6),
                Color(0xFFA855F7),
                Color(0xFFEF4444)
            )
        )
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            colors.accent.copy(alpha = 0.20f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) colors.accent else colors.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = contentDesc }
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .then(
                        if (parsedCustomArgb != null) {
                            Modifier.background(Color(parsedCustomArgb))
                        } else {
                            Modifier.background(rainbowBrush)
                        }
                    )
                    .border(
                        width = 1.5.dp,
                        color = if (isSelected) colors.accent else Color.White.copy(alpha = 0.75f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.Check else Icons.Default.Add,
                    contentDescription = null,
                    tint = if (parsedCustomArgb != null && CustomColorHexUtils.isLightArgb(parsedCustomArgb)) {
                        Color(0xFF0F172A)
                    } else {
                        Color.White
                    },
                    modifier = Modifier.size(13.dp)
                )
            }

            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (isSelected) colors.accent else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Reusable Compose Color Picker modal featuring:
 * - Interactive 2D HSV Hue/Saturation Color Wheel
 * - Brightness / Value slider (`V` in `0.08..1.0`)
 * - Validated `#RRGGBB` hex input field synced bidirectionally with the HSV wheel
 * - Live multi-tone vehicle swatch preview (`highlight`, `midtone`, `base`, `shadow`)
 * - Apply and Cancel actions
 */
@Composable
internal fun VehicleCustomColorPickerDialog(
    title: String,
    initialHex: String,
    isBodyPaintPreview: Boolean,
    onDismiss: () -> Unit,
    onApplyHex: (String) -> Unit,
    tagPrefix: String = "custom_color_picker"
) {
    val colors = RadarTheme.colors
    val startNormalized = remember(initialHex) {
        CustomColorHexUtils.normalizeHex(initialHex) ?: CustomColorHexUtils.DEFAULT_CUSTOM_BODY_HEX
    }
    val startArgb = remember(startNormalized) {
        CustomColorHexUtils.parseHexToArgb(startNormalized) ?: 0xFF2563EB.toInt()
    }
    val initialHsv = remember(startArgb) {
        CustomColorHexUtils.argbToHsv(startArgb)
    }

    var hueDeg by remember(startArgb) { mutableFloatStateOf(initialHsv.first) }
    var saturation by remember(startArgb) { mutableFloatStateOf(initialHsv.second) }
    var brightness by remember(startArgb) { mutableFloatStateOf(initialHsv.third.coerceIn(0.08f, 1f)) }
    var hexText by remember(startNormalized) { mutableStateOf(startNormalized) }

    val currentWheelArgb = remember(hueDeg, saturation, brightness) {
        CustomColorHexUtils.hsvToArgb(hueDeg, saturation, brightness)
    }
    val currentNormalizedHex = remember(hexText, currentWheelArgb) {
        CustomColorHexUtils.normalizeHex(hexText)
            ?: CustomColorHexUtils.formatArgbToHex(currentWheelArgb)
    }
    val isHexInputValid = remember(hexText) {
        CustomColorHexUtils.isValidHex(hexText)
    }
    val previewSwatch = remember(currentNormalizedHex) {
        CustomColorHexUtils.derivePaintSwatch(currentNormalizedHex)
    }

    val syncFromWheel: (Float, Float, Float) -> Unit = { nextH, nextS, nextV ->
        hueDeg = nextH
        saturation = nextS
        brightness = nextV
        val argb = CustomColorHexUtils.hsvToArgb(nextH, nextS, nextV)
        hexText = CustomColorHexUtils.formatArgbToHex(argb)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF0F172A),
            border = BorderStroke(1.5.dp, colors.accent.copy(alpha = 0.65f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${tagPrefix}_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Modal Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Palette,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFF8FAFC)
                    )
                }

                // Live Vehicle Color Swatch Preview Card
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF1E293B),
                    border = BorderStroke(1.dp, Color(0xFF334155)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("${tagPrefix}_live_preview")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // 4-Tone Metallic / Clear-Coat Vehicle Swatch Preview Pill
                        Box(
                            modifier = Modifier
                                .size(width = 64.dp, height = 42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    brush = Brush.verticalGradient(
                                        colors = if (isBodyPaintPreview) {
                                            listOf(
                                                Color(previewSwatch.highlightArgb),
                                                Color(previewSwatch.midtoneArgb),
                                                Color(previewSwatch.baseArgb),
                                                Color(previewSwatch.shadowArgb)
                                            )
                                        } else {
                                            listOf(
                                                Color(previewSwatch.highlightArgb),
                                                Color(previewSwatch.baseArgb)
                                            )
                                        }
                                    )
                                )
                                .border(1.5.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = currentNormalizedHex,
                                style = MaterialTheme.typography.titleSmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFF8FAFC),
                                modifier = Modifier.testTag("${tagPrefix}_preview_hex_label")
                            )
                            Text(
                                text = if (isBodyPaintPreview) {
                                    "4-Tone Top-Down Body Paint Preview"
                                } else {
                                    "Top-Down Racing Stripe Preview"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }
                }

                // Interactive 2D HSV Color Wheel
                HsvColorWheelCanvas(
                    hueDeg = hueDeg,
                    saturation = saturation,
                    brightness = brightness,
                    onHueSaturationChanged = { nextH, nextS ->
                        syncFromWheel(nextH, nextS, brightness)
                    },
                    modifier = Modifier
                        .size(188.dp)
                        .testTag("${tagPrefix}_hsv_wheel")
                )

                // Brightness / Value Slider
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Brightness / Value",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFE2E8F0)
                        )
                        Text(
                            text = "${(brightness * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent
                        )
                    }
                    Slider(
                        value = brightness,
                        onValueChange = { nextV ->
                            syncFromWheel(hueDeg, saturation, nextV.coerceIn(0.08f, 1f))
                        },
                        valueRange = 0.08f..1f,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = Color(0xFF334155)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("${tagPrefix}_brightness_slider")
                    )
                }

                // Validated #RRGGBB Hex Input Field
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedTextField(
                        value = hexText,
                        onValueChange = { rawInput ->
                            val filtered = rawInput
                                .uppercase(Locale.US)
                                .filterIndexed { index, ch ->
                                    (index == 0 && ch == '#') || ch in '0'..'9' || ch in 'A'..'F'
                                }
                                .take(7)
                            hexText = filtered
                            val parsedArgb = CustomColorHexUtils.parseHexToArgb(filtered)
                            if (parsedArgb != null) {
                                val (h, s, v) = CustomColorHexUtils.argbToHsv(parsedArgb)
                                hueDeg = h
                                saturation = s
                                brightness = v.coerceIn(0.08f, 1f)
                            }
                        },
                        label = { Text("Hex Color (#RRGGBB)") },
                        placeholder = { Text("#2563EB") },
                        singleLine = true,
                        isError = !isHexInputValid,
                        supportingText = {
                            Text(
                                text = if (isHexInputValid) {
                                    "Valid #RRGGBB hex code"
                                } else {
                                    "Enter a 6-digit hex code (e.g. #FF5500)"
                                },
                                fontSize = 11.sp
                            )
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = Color(0xFF475569),
                            errorBorderColor = Color(0xFFEF4444),
                            focusedTextColor = Color(0xFFF8FAFC),
                            unfocusedTextColor = Color(0xFFF8FAFC),
                            errorTextColor = Color(0xFFFCA5A5),
                            focusedLabelColor = colors.accent,
                            unfocusedLabelColor = Color(0xFF94A3B8)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("${tagPrefix}_hex_input")
                    )
                }

                // Cancel / Apply Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color(0xFFE2E8F0)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("${tagPrefix}_cancel")
                    ) {
                        Text(
                            text = "Cancel",
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Button(
                        onClick = {
                            val finalHex = CustomColorHexUtils.normalizeHex(hexText)
                                ?: currentNormalizedHex
                            onApplyHex(finalHex)
                        },
                        enabled = isHexInputValid,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = Color(0xFF0F172A),
                            disabledContainerColor = Color(0xFF334155),
                            disabledContentColor = Color(0xFF64748B)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("${tagPrefix}_apply")
                    ) {
                        Text(
                            text = "Apply",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Interactive 2D circular HSV Hue/Saturation color wheel canvas.
 */
@Composable
private fun HsvColorWheelCanvas(
    hueDeg: Float,
    saturation: Float,
    brightness: Float,
    onHueSaturationChanged: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val hueSweepColors = remember {
        listOf(
            Color(0xFFFF0000), // 0° Red
            Color(0xFFFFFF00), // 60° Yellow
            Color(0xFF00FF00), // 120° Green
            Color(0xFF00FFFF), // 180° Cyan
            Color(0xFF0000FF), // 240° Blue
            Color(0xFFFF00FF), // 300° Magenta
            Color(0xFFFF0000)  // 360° Red
        )
    }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val updateFromOffset: (Offset) -> Unit = { pos ->
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val radius = (minOf(size.width, size.height) / 2f).coerceAtLeast(1f)
                        val dx = pos.x - cx
                        val dy = pos.y - cy
                        var angleDeg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
                        if (angleDeg < 0f) angleDeg += 360f
                        val distRatio = (hypot(dx.toDouble(), dy.toDouble()).toFloat() / radius).coerceIn(0f, 1f)
                        onHueSaturationChanged(angleDeg, distRatio)
                    }
                    updateFromOffset(down.position)
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull()
                        if (change != null && change.pressed) {
                            updateFromOffset(change.position)
                            change.consume()
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
    ) {
        val radius = minOf(size.width, size.height) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)

        // 1. Hue sweep around the wheel
        drawCircle(
            brush = Brush.sweepGradient(colors = hueSweepColors, center = center),
            radius = radius,
            center = center
        )

        // 2. Desaturation radial gradient (white at center -> transparent at edge)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White, Color.Transparent),
                center = center,
                radius = radius
            ),
            radius = radius,
            center = center
        )

        // 3. Value / Brightness darkening overlay
        val darknessAlpha = (1f - brightness.coerceIn(0f, 1f)).coerceIn(0f, 0.92f)
        if (darknessAlpha > 0.01f) {
            drawCircle(
                color = Color.Black.copy(alpha = darknessAlpha),
                radius = radius,
                center = center
            )
        }

        // 4. Outer wheel bezel ring
        drawCircle(
            color = Color(0xFF475569),
            radius = radius,
            center = center,
            style = Stroke(width = 2.dp.toPx())
        )

        // 5. Active Hue/Saturation reticle thumb
        val rad = Math.toRadians(hueDeg.toDouble())
        val thumbDist = saturation.coerceIn(0f, 1f) * radius
        val thumbCenter = Offset(
            x = center.x + (cos(rad) * thumbDist).toFloat(),
            y = center.y + (sin(rad) * thumbDist).toFloat()
        )
        val activeArgb = CustomColorHexUtils.hsvToArgb(hueDeg, saturation, brightness)
        drawCircle(
            color = Color(activeArgb),
            radius = 10.dp.toPx(),
            center = thumbCenter
        )
        drawCircle(
            color = Color.White,
            radius = 10.dp.toPx(),
            center = thumbCenter,
            style = Stroke(width = 2.5.dp.toPx())
        )
        drawCircle(
            color = Color(0xFF0F172A),
            radius = 12.dp.toPx(),
            center = thumbCenter,
            style = Stroke(width = 1.2.dp.toPx())
        )
    }
}
