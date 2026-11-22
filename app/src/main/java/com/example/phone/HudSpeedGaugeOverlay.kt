package com.example.phone

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.state.HudGaugeSnapshot
import com.example.state.SpeedLimitEvaluator
import com.example.state.SpeedZone
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.HudPlaqueDark
import com.example.ui.theme.HudPlaqueDarkBorder
import com.example.ui.theme.HudPlaqueInk
import com.example.ui.theme.HudPlaqueLight
import com.example.ui.theme.HudPlaqueLightBorder
import com.example.ui.theme.HudPlaqueLightMuted
import com.example.ui.theme.HudPlaqueLightSub
import com.example.ui.theme.HudPlaqueMutedInk
import com.example.ui.theme.HudPlaqueSubInk
import com.example.ui.theme.HudSpeedOrange
import com.example.ui.theme.HudSpeedOrangeText
import com.example.ui.theme.HudSpeedRedText
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import java.util.Locale

@Composable
fun HudSpeedRadarGaugeOverlay(
    speedMph: Double,
    speedLimitMph: Int?,
    activeRadar: UnidenAlert?,
    unidenState: UnidenConnectionState,
    isMuted: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onRadarGaugeClick: (() -> Unit)? = null
) {
    val snapshot = remember(speedMph, speedLimitMph, activeRadar, unidenState, isMuted) {
        SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = activeRadar,
            unidenState = unidenState,
            isMuted = isMuted
        )
    }

    val targetBorderColor = when {
        snapshot.isLaserAlert || snapshot.speedZone == SpeedZone.DANGER_RED -> LaserCrimson
        snapshot.speedZone == SpeedZone.WARNING_ORANGE -> HudSpeedOrange
        snapshot.isRadarAlertActive -> RadarAmber
        else -> ElectricCyan.copy(alpha = 0.42f)
    }
    val zoneBorderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = tween(220),
        label = "hudBorderColor"
    )

    val themeColors = RadarTheme.colors
    val containerBrush = remember(compact, themeColors) {
        if (compact) {
            Brush.verticalGradient(
                listOf(
                    themeColors.canvas.copy(alpha = 0.94f),
                    themeColors.card.copy(alpha = 0.94f)
                )
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    themeColors.cardElevated,
                    themeColors.card
                )
            )
        }
    }

    Surface(
        modifier = modifier
            .testTag(if (compact) "map_hud_speed_gauge_overlay" else "cockpit_hud_speed_gauge_overlay")
            .semantics {
                contentDescription = buildString {
                    append("HUD speed ${snapshot.actualSpeedMph} miles per hour")
                    snapshot.speedLimitMph?.let { append(", speed limit $it") }
                    if (snapshot.isRadarAlertActive) {
                        append(", radar ${snapshot.radarTitle} signal ${snapshot.radarBars} of ${snapshot.radarMaxBars}")
                    }
                }
            },
        shape = RoundedCornerShape(if (compact) 16.dp else 20.dp),
        color = Color.Transparent,
        border = BorderStroke(
            width = if (snapshot.speedZone == SpeedZone.NORMAL && !snapshot.isRadarAlertActive) 1.dp else 1.5.dp,
            color = zoneBorderColor
        )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .background(containerBrush)
                .padding(
                    horizontal = if (compact) 10.dp else 14.dp,
                    vertical = if (compact) 8.dp else 12.dp
                )
        ) {
            val isTightWidth = maxWidth < 310.dp
            val gaugeSize = when {
                compact && isTightWidth -> 64.dp
                compact -> 74.dp
                isTightWidth -> 84.dp
                else -> 98.dp
            }
            val boxWidth = when {
                compact && isTightWidth -> 48.dp
                compact -> 54.dp
                isTightWidth -> 58.dp
                else -> 68.dp
            }
            val boxHeight = if (compact) 68.dp else 86.dp

            Column(verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
                if (!compact) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "INSTRUMENT CLUSTER",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                        SpeedZoneStatusChip(snapshot = snapshot)
                    }
                }

                Row(
                    modifier = if (compact) Modifier else Modifier.fillMaxWidth(),
                    horizontalArrangement = if (compact) {
                        Arrangement.spacedBy(if (isTightWidth) 5.dp else 8.dp)
                    } else {
                        Arrangement.SpaceBetween
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SpeedometerArcGauge(
                        snapshot = snapshot,
                        size = gaugeSize,
                        compact = compact
                    )

                    SpeedAndLimitPlaquesRow(
                        snapshot = snapshot,
                        compact = compact,
                        boxWidth = boxWidth,
                        boxHeight = boxHeight
                    )

                    RadarIntensityArcGauge(
                        snapshot = snapshot,
                        activeRadar = activeRadar,
                        size = gaugeSize,
                        compact = compact,
                        onClick = onRadarGaugeClick
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedZoneStatusChip(snapshot: HudGaugeSnapshot) {
    val colors = RadarTheme.colors
    val (label, bg, fg) = when (snapshot.speedZone) {
        SpeedZone.NORMAL -> {
            if (snapshot.speedLimitMph != null) Triple("WITHIN LIMIT", colors.successBg, colors.onSuccess)
            else Triple("LIMIT N/A", colors.cardElevated, colors.textSecondary)
        }
        SpeedZone.WARNING_ORANGE -> {
            val maxO = snapshot.orangeMaxMph ?: snapshot.actualSpeedMph
            Triple("+1 TO $maxO MPH (+8%)", colors.warningBg, colors.onWarning)
        }
        SpeedZone.DANGER_RED -> Triple(">8% OVER LIMIT", colors.dangerBg, colors.onDanger)
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = fg,
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 3.dp)
                .testTag("hud_speed_zone_badge")
        )
    }
}

@Composable
private fun SpeedAndLimitPlaquesRow(
    snapshot: HudGaugeSnapshot,
    compact: Boolean,
    boxWidth: Dp,
    boxHeight: Dp
) {
    val targetSpeedColor = when (snapshot.speedZone) {
        SpeedZone.NORMAL -> HudPlaqueInk
        SpeedZone.WARNING_ORANGE -> HudSpeedOrangeText
        SpeedZone.DANGER_RED -> HudSpeedRedText
    }
    val speedColor by animateColorAsState(
        targetValue = targetSpeedColor,
        animationSpec = tween(200),
        label = "speedInkColor"
    )
    val speedBoxBorder by animateColorAsState(
        targetValue = when (snapshot.speedZone) {
            SpeedZone.NORMAL -> HudPlaqueLightBorder
            SpeedZone.WARNING_ORANGE -> HudSpeedOrange
            SpeedZone.DANGER_RED -> LaserCrimson
        },
        animationSpec = tween(200),
        label = "speedBorderColor"
    )

    Row(
        modifier = Modifier.height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // White actual Speed Box
        Column(
            modifier = Modifier
                .width(boxWidth)
                .height(boxHeight)
                .clip(RoundedCornerShape(12.dp))
                .background(HudPlaqueLight)
                .border(2.dp, speedBoxBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 4.dp, vertical = 5.dp)
                .testTag("hud_actual_speed_box"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "SPEED",
                fontSize = if (compact) 8.sp else 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.7.sp,
                color = HudPlaqueSubInk
            )
            Text(
                text = String.format(Locale.US, "%02d", snapshot.actualSpeedMph),
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.ExtraBold,
                fontSize = if (compact) 21.sp else 28.sp,
                lineHeight = if (compact) 23.sp else 30.sp,
                color = speedColor,
                modifier = Modifier.testTag("hud_actual_speed_text")
            )
            Text(
                text = "MPH",
                fontSize = if (compact) 8.sp else 9.sp,
                fontWeight = FontWeight.SemiBold,
                color = HudPlaqueMutedInk
            )
        }

        // Black Speed Limit Box right next to White actual Speed Box
        Column(
            modifier = Modifier
                .width(boxWidth)
                .height(boxHeight)
                .clip(RoundedCornerShape(12.dp))
                .background(HudPlaqueDark)
                .border(1.5.dp, HudPlaqueDarkBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 4.dp, vertical = 5.dp)
                .testTag("hud_speed_limit_box"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "LIMIT",
                fontSize = if (compact) 8.sp else 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.7.sp,
                color = HudPlaqueLightSub
            )
            Text(
                text = snapshot.speedLimitMph?.toString() ?: "--",
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.ExtraBold,
                fontSize = if (compact) 21.sp else 28.sp,
                lineHeight = if (compact) 23.sp else 30.sp,
                color = HudPlaqueLight,
                modifier = Modifier.testTag("hud_speed_limit_text")
            )
            Text(
                text = if (snapshot.speedLimitMph != null) "MPH" else "N/A",
                fontSize = if (compact) 8.sp else 9.sp,
                fontWeight = FontWeight.SemiBold,
                color = HudPlaqueLightMuted
            )
        }
    }
}

@Composable
private fun SpeedometerArcGauge(
    snapshot: HudGaugeSnapshot,
    size: Dp,
    compact: Boolean
) {
    val animatedProgress by animateFloatAsState(
        targetValue = snapshot.speedGaugeProgress,
        animationSpec = tween(durationMillis = 280),
        label = "speedGaugeProgress"
    )
    val zoneColor by animateColorAsState(
        targetValue = when (snapshot.speedZone) {
            SpeedZone.NORMAL -> ElectricCyan
            SpeedZone.WARNING_ORANGE -> HudSpeedOrange
            SpeedZone.DANGER_RED -> LaserCrimson
        },
        animationSpec = tween(durationMillis = 220),
        label = "speedZoneColor"
    )

    Box(
        modifier = Modifier
            .size(size)
            .testTag("hud_speed_gauge"),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokePx = if (compact) 6.5.dp.toPx() else 8.5.dp.toPx()
            val inset = strokePx / 2f + 4.dp.toPx()
            val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
            val topLeft = Offset(inset, inset)
            val startAngle = 155f
            val totalSweep = 230f

            // Subtle dial halo
            drawArc(
                color = zoneColor.copy(alpha = 0.10f),
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx * 1.45f, cap = StrokeCap.Round)
            )

            // Background dial track
            drawArc(
                color = CockpitCardElevated,
                startAngle = startAngle,
                sweepAngle = totalSweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )

            // Overspeed zone bands along track when speed limit is available
            val limit = snapshot.speedLimitMph
            val orangeMax = snapshot.orangeMaxMph
            if (limit != null && orangeMax != null) {
                val maxScale = snapshot.maxGaugeSpeedMph.toFloat()
                val orangeStartFrac = (limit.toFloat() / maxScale).coerceIn(0f, 1f)
                val orangeEndFrac = (orangeMax.toFloat() / maxScale).coerceIn(orangeStartFrac, 1f)

                if (orangeEndFrac > orangeStartFrac) {
                    drawArc(
                        color = HudSpeedOrange.copy(alpha = 0.45f),
                        startAngle = startAngle + totalSweep * orangeStartFrac,
                        sweepAngle = totalSweep * (orangeEndFrac - orangeStartFrac),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx * 0.65f, cap = StrokeCap.Butt)
                    )
                }
                if (orangeEndFrac < 1f) {
                    drawArc(
                        color = LaserCrimson.copy(alpha = 0.40f),
                        startAngle = startAngle + totalSweep * orangeEndFrac,
                        sweepAngle = totalSweep * (1f - orangeEndFrac),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx * 0.65f, cap = StrokeCap.Butt)
                    )
                }
            }

            if (animatedProgress > 0.005f) {
                drawArc(
                    color = zoneColor,
                    startAngle = startAngle,
                    sweepAngle = totalSweep * animatedProgress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }

            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val radius = (this.size.minDimension / 2f) - inset
            val tickCount = snapshot.maxGaugeSpeedMph / 20
            for (i in 0..tickCount) {
                val frac = i.toFloat() / tickCount.toFloat()
                val angleDeg = startAngle + totalSweep * frac
                val rad = angleDeg * (PI / 180.0)
                val innerR = radius - strokePx * 0.9f
                val outerR = radius - strokePx * 0.35f
                drawLine(
                    color = TextMuted.copy(alpha = 0.65f),
                    start = Offset(
                        center.x + (innerR * cos(rad)).toFloat(),
                        center.y + (innerR * sin(rad)).toFloat()
                    ),
                    end = Offset(
                        center.x + (outerR * cos(rad)).toFloat(),
                        center.y + (outerR * sin(rad)).toFloat()
                    ),
                    strokeWidth = 1.4.dp.toPx()
                )
            }

            snapshot.speedLimitGaugeProgress?.let { limitFrac ->
                val limitAngleRad = (startAngle + totalSweep * limitFrac) * (PI / 180.0)
                val rIn = radius - strokePx * 1.15f
                val rOut = radius + strokePx * 0.45f
                drawLine(
                    color = TextPrimary,
                    start = Offset(
                        center.x + (rIn * cos(limitAngleRad)).toFloat(),
                        center.y + (rIn * sin(limitAngleRad)).toFloat()
                    ),
                    end = Offset(
                        center.x + (rOut * cos(limitAngleRad)).toFloat(),
                        center.y + (rOut * sin(limitAngleRad)).toFloat()
                    ),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Needle pointer
            val needleAngleRad = (startAngle + totalSweep * animatedProgress) * (PI / 180.0)
            val needleLen = radius - strokePx * 1.15f
            drawLine(
                color = TextPrimary,
                start = center,
                end = Offset(
                    center.x + (needleLen * cos(needleAngleRad)).toFloat(),
                    center.y + (needleLen * sin(needleAngleRad)).toFloat()
                ),
                strokeWidth = if (compact) 2.dp.toPx() else 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawCircle(
                color = zoneColor,
                radius = if (compact) 3.5.dp.toPx() else 4.5.dp.toPx(),
                center = center
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (compact) 2.dp else 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "SPD",
                fontSize = if (compact) 8.sp else 9.sp,
                fontWeight = FontWeight.Bold,
                color = zoneColor
            )
            Text(
                text = "0-${snapshot.maxGaugeSpeedMph}",
                fontFamily = MonoFontFamily,
                fontSize = if (compact) 7.5.sp else 8.5.sp,
                color = TextMuted
            )
        }
    }
}

@Composable
private fun RadarIntensityArcGauge(
    snapshot: HudGaugeSnapshot,
    activeRadar: UnidenAlert?,
    size: Dp,
    compact: Boolean,
    onClick: (() -> Unit)? = null
) {
    val animatedIntensity by animateFloatAsState(
        targetValue = snapshot.radarIntensity,
        animationSpec = tween(durationMillis = 220),
        label = "radarIntensity"
    )
    val accent by animateColorAsState(
        targetValue = when {
            snapshot.isLaserAlert || snapshot.radarBars >= 6 -> LaserCrimson
            snapshot.isRadarAlertActive -> HudSpeedOrange
            snapshot.isR8Connected && snapshot.isR8Muted -> RadarAmber
            snapshot.isR8Connected -> SignalEmerald
            else -> TextMuted
        },
        animationSpec = tween(durationMillis = 220),
        label = "radarAccentColor"
    )

    val clickLabel = if (snapshot.isR8Muted) "Unmute radar detector" else "Mute radar detector"
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(16.dp))
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClickLabel = clickLabel, onClick = onClick)
                } else {
                    Modifier
                }
            )
            .testTag("hud_radar_intensity_gauge"),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val strokePx = if (compact) 6.5.dp.toPx() else 8.5.dp.toPx()
            val inset = strokePx / 2f + 4.dp.toPx()
            val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
            val topLeft = Offset(inset, inset)
            val startAngle = 155f
            val totalSweep = 230f
            val segments = snapshot.radarMaxBars.coerceAtLeast(1)
            val gapDeg = 5f
            val segSweep = (totalSweep - gapDeg * (segments - 1)) / segments

            if (snapshot.isRadarAlertActive) {
                drawArc(
                    color = accent.copy(alpha = 0.16f),
                    startAngle = startAngle,
                    sweepAngle = totalSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx * 1.45f, cap = StrokeCap.Round)
                )
            }

            for (i in 0 until segments) {
                val active = snapshot.isLaserAlert || i < snapshot.radarBars
                val segColor = when {
                    !active -> CockpitCardElevated
                    i >= segments - 2 || snapshot.isLaserAlert -> LaserCrimson
                    i >= segments / 2 -> HudSpeedOrange
                    else -> SignalEmerald
                }
                drawArc(
                    color = segColor,
                    startAngle = startAngle + i * (segSweep + gapDeg),
                    sweepAngle = segSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Butt)
                )
            }

            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val radius = (this.size.minDimension / 2f) - inset
            val needleAngleRad = (startAngle + totalSweep * animatedIntensity) * (PI / 180.0)
            val needleLen = radius - strokePx * 1.15f
            drawLine(
                color = if (snapshot.isRadarAlertActive) accent else TextMuted,
                start = center,
                end = Offset(
                    center.x + (needleLen * cos(needleAngleRad)).toFloat(),
                    center.y + (needleLen * sin(needleAngleRad)).toFloat()
                ),
                strokeWidth = if (compact) 2.dp.toPx() else 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
            drawCircle(
                color = accent,
                radius = if (compact) 3.5.dp.toPx() else 4.5.dp.toPx(),
                center = center
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (compact) 1.dp else 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = snapshot.radarTitle,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = if (compact) 9.sp else 10.5.sp,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = activeRadar?.frequencyGhz?.takeIf { it > 0.0 }?.let {
                    String.format(Locale.US, "%.2fG", it)
                } ?: snapshot.radarSubtitle,
                fontFamily = MonoFontFamily,
                fontSize = if (compact) 7.5.sp else 8.5.sp,
                color = TextSecondary,
                maxLines = 1
            )
        }
    }
}
