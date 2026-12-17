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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.state.HudGaugeSnapshot
import com.example.state.RadarAppState
import com.example.state.SpeedLimitEvaluator
import com.example.state.SpeedZone
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetryTripMode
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
    onRadarGaugeClick: (() -> Unit)? = null,
    telemetryState: TelemetryGaugeState? = null,
    useMetricUnits: Boolean = false,
    onSwapTelemetryGauge: () -> Unit = {},
    onSelectTelemetryTripMode: (TelemetryTripMode) -> Unit = {},
    onHoldResetTelemetryTrip: (TelemetryTripMode) -> Unit = {}
) {
    val settings by RadarAppState.settings.collectAsStateWithLifecycle()
    val detectorCapabilities by RadarAppState.activeDetectorCapabilities.collectAsStateWithLifecycle()
    val disconnectedStatusLabel = remember(
        settings.adapterType,
        detectorCapabilities,
        settings.preferredR8Address,
        settings.unidenDetectorModel
    ) {
        SpeedLimitEvaluator.formatDisconnectedDetectorStatus(
            adapterType = settings.adapterType,
            capabilities = detectorCapabilities,
            preferredAddress = settings.preferredR8Address,
            selectedUnidenModel = settings.unidenDetectorModel
        )
    }
    val snapshot = remember(
        speedMph,
        speedLimitMph,
        activeRadar,
        unidenState,
        isMuted,
        settings.adapterType,
        detectorCapabilities,
        settings.preferredR8Address,
        settings.unidenDetectorModel
    ) {
        SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = speedMph,
            speedLimitMph = speedLimitMph,
            activeRadar = activeRadar,
            unidenState = unidenState,
            isMuted = isMuted,
            adapterType = settings.adapterType,
            capabilities = detectorCapabilities,
            preferredAddress = settings.preferredR8Address,
            selectedUnidenModel = settings.unidenDetectorModel
        )
    }

    val themeColors = RadarTheme.colors
    val targetBorderColor = when {
        snapshot.isLaserAlert || snapshot.speedZone == SpeedZone.DANGER_RED -> LaserCrimson
        snapshot.speedZone == SpeedZone.WARNING_ORANGE -> HudSpeedOrange
        snapshot.isRadarAlertActive -> RadarAmber
        else -> themeColors.outline
    }
    val zoneBorderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = tween(220),
        label = "hudBorderColor"
    )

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
                    themeColors.card,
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
        shape = RoundedCornerShape(themeColors.cardCornerRadius),
        color = Color.Transparent,
        border = BorderStroke(
            width = when {
                snapshot.speedZone == SpeedZone.NORMAL && !snapshot.isRadarAlertActive -> themeColors.cardBorderWidth
                themeColors.isBanditMode -> themeColors.cardBorderWidth
                else -> maxOf(themeColors.cardBorderWidth, 1.5.dp)
            },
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
            val showTelemetrySlot = telemetryState != null && telemetryState.isVisibleOnPhone
            val canPlaceTelemetryInline = showTelemetrySlot && !compact && maxWidth >= 360.dp
            val isTightWidth = maxWidth < 310.dp || canPlaceTelemetryInline
            val gaugeSize = when {
                compact && isTightWidth -> 64.dp
                compact -> 74.dp
                canPlaceTelemetryInline -> 82.dp
                isTightWidth -> 84.dp
                else -> 98.dp
            }
            val boxWidth = when {
                compact && isTightWidth -> 48.dp
                compact -> 54.dp
                canPlaceTelemetryInline -> 56.dp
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
                            color = themeColors.headerText
                        )
                        SpeedZoneStatusChip(snapshot = snapshot)
                    }
                }

                Row(
                    modifier = if (compact) Modifier else Modifier.fillMaxWidth(),
                    horizontalArrangement = if (compact || canPlaceTelemetryInline) {
                        Arrangement.spacedBy(if (isTightWidth) 8.dp else 10.dp)
                    } else {
                        Arrangement.SpaceEvenly
                    },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SpeedAndLimitPlaquesRow(
                        snapshot = snapshot,
                        compact = compact,
                        boxWidth = boxWidth,
                        boxHeight = boxHeight
                    )

                    if (canPlaceTelemetryInline && telemetryState != null) {
                        PhoneTelemetryGaugeTile(
                            state = telemetryState,
                            useMetricUnits = useMetricUnits,
                            compact = true,
                            onTapSwap = onSwapTelemetryGauge,
                            onSelectTripMode = onSelectTelemetryTripMode,
                            onHoldResetTrip = onHoldResetTelemetryTrip,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    RadarIntensityArcGauge(
                        snapshot = snapshot,
                        activeRadar = activeRadar,
                        disconnectedStatusLabel = disconnectedStatusLabel,
                        size = gaugeSize,
                        compact = compact,
                        onClick = onRadarGaugeClick
                    )
                }

                if (showTelemetrySlot && !canPlaceTelemetryInline && telemetryState != null) {
                    PhoneTelemetryGaugeTile(
                        state = telemetryState,
                        useMetricUnits = useMetricUnits,
                        compact = compact,
                        onTapSwap = onSwapTelemetryGauge,
                        onSelectTripMode = onSelectTelemetryTripMode,
                        onHoldResetTrip = onHoldResetTelemetryTrip,
                        modifier = Modifier.fillMaxWidth()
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
private fun RadarIntensityArcGauge(
    snapshot: HudGaugeSnapshot,
    activeRadar: UnidenAlert?,
    disconnectedStatusLabel: String,
    size: Dp,
    compact: Boolean,
    onClick: (() -> Unit)? = null
) {
    val disconnectRed = Color(0xFFEF4444)
    val pairedEmerald = Color(0xFF10B981)
    val mutedAmber = Color(0xFFF59E0B)

    val animatedIntensity by animateFloatAsState(
        targetValue = snapshot.radarIntensity,
        animationSpec = tween(durationMillis = 220),
        label = "radarIntensity"
    )
    val accent by animateColorAsState(
        targetValue = when {
            snapshot.isLaserAlert || snapshot.radarBars >= 6 -> disconnectRed
            snapshot.isRadarAlertActive -> mutedAmber
            snapshot.isR8Connected && snapshot.isR8Muted -> mutedAmber
            snapshot.isR8Connected -> pairedEmerald
            else -> disconnectRed
        },
        animationSpec = tween(durationMillis = 220),
        label = "radarAccentColor"
    )

    val themeColors = RadarTheme.colors
    val inactiveSegmentColor = themeColors.cardElevated
    val idleNeedleColor = themeColors.textMuted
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
                    !active -> inactiveSegmentColor
                    i >= segments - 2 || snapshot.isLaserAlert -> disconnectRed
                    i >= segments / 2 -> mutedAmber
                    else -> pairedEmerald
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
                color = if (snapshot.isRadarAlertActive) accent else idleNeedleColor,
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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            val badgeBorder = when {
                snapshot.isRadarAlertActive -> accent
                !snapshot.isR8Connected -> disconnectRed
                snapshot.isR8Muted -> mutedAmber
                else -> pairedEmerald
            }
            val badgeBg = when {
                snapshot.isRadarAlertActive -> accent.copy(alpha = 0.24f)
                !snapshot.isR8Connected -> Color(0xFF450A0A)
                snapshot.isR8Muted -> Color(0xFF451A03)
                else -> Color(0xFF064E3B)
            }
            val badgeLabel = when {
                snapshot.isRadarAlertActive -> snapshot.radarTitle
                snapshot.isR8Connected -> snapshot.radarTitle
                else -> disconnectedStatusLabel
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = badgeBg,
                border = BorderStroke(1.2.dp, badgeBorder),
                modifier = Modifier.testTag("hud_r8_status_badge")
            ) {
                Text(
                    text = badgeLabel,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 8.sp else 9.5.sp,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            Text(
                text = activeRadar?.frequencyGhz?.takeIf { it > 0.0 }?.let {
                    String.format(Locale.US, "%.2fG", it)
                } ?: if (snapshot.isR8Connected) snapshot.radarSubtitle else snapshot.radarTitle,
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Medium,
                fontSize = if (compact) 7.5.sp else 8.5.sp,
                color = if (!snapshot.isR8Connected && !snapshot.isRadarAlertActive) {
                    Color(0xFFFCA5A5)
                } else {
                    Color(0xFFE2E8F0)
                },
                maxLines = 1
            )
        }
    }
}
