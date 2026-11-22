package com.example.wear

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.ForkLeft
import androidx.compose.material.icons.filled.ForkRight
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.RampLeft
import androidx.compose.material.icons.filled.RampRight
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Straight
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText

private val CrimsonAlert = Color(0xFFFF1744)
private val AmberWarning = Color(0xFFFFB300)
private val CyanInfo = Color(0xFF00E5FF)
private val EmeraldClear = Color(0xFF00E676)
private val AmbientPrimaryInk = Color(0xFFB0BEC5)
private val AmbientSecondaryInk = Color(0xFF64748B)
private val ActivePrimaryInk = Color(0xFFF8FAFC)
private val ActiveSecondaryInk = Color(0xFF94A3B8)

@Composable
fun WearHudApp(
    state: WearHudUiState,
    isAmbient: Boolean,
    onTapToMute30s: () -> Unit,
    nowMs: Long = System.currentTimeMillis()
) {
    MaterialTheme {
        AppScaffold(
            timeText = {
                if (!state.hasUnmutedActiveAlert || isAmbient) {
                    TimeText()
                }
            }
        ) {
            ScreenScaffold {
                WearHudContent(
                    state = state,
                    isAmbient = isAmbient,
                    onTapToMute30s = onTapToMute30s,
                    nowMs = nowMs
                )
            }
        }
    }
}

@Composable
fun WearHudContent(
    state: WearHudUiState,
    isAmbient: Boolean,
    onTapToMute30s: () -> Unit,
    nowMs: Long = System.currentTimeMillis()
) {
    when {
        isAmbient -> AmbientWatchHud(state = state, nowMs = nowMs)
        state.hasUnmutedActiveAlert -> FlashingAlertWatchHud(
            state = state,
            onTapToMute30s = onTapToMute30s
        )
        else -> ActiveCruisingWatchHud(state = state)
    }
}

@Composable
private fun FlashingAlertWatchHud(
    state: WearHudUiState,
    onTapToMute30s: () -> Unit
) {
    val severityColor = when (state.alertSeverity) {
        WearAlertSeverity.CRITICAL_KA_LASER -> CrimsonAlert
        WearAlertSeverity.WARNING_K_POLICE -> AmberWarning
        WearAlertSeverity.INFO_CAMERA_HAZARD -> CyanInfo
        WearAlertSeverity.NONE -> EmeraldClear
    }
    val strobeDurationMs = when (state.alertSeverity) {
        WearAlertSeverity.CRITICAL_KA_LASER -> 220
        WearAlertSeverity.WARNING_K_POLICE -> 380
        else -> 520
    }
    val transition = rememberInfiniteTransition(label = "wear_alert_strobe")
    val flashAlpha by transition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = strobeDurationMs),
            repeatMode = RepeatMode.Reverse
        ),
        label = "wear_alert_strobe_alpha"
    )
    val tapDesc = "${state.alertTitle}. Tap anywhere to mute for 30 seconds"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .background(severityColor.copy(alpha = flashAlpha))
            .border(width = 6.dp, color = severityColor, shape = CircleShape)
            .semantics { contentDescription = tapDesc }
            .clickable(role = Role.Button, onClick = onTapToMute30s)
            .padding(horizontal = 18.dp, vertical = 22.dp)
            .testTag("wear_flashing_alert_surface"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${state.speedMph} ${stringResource(R.string.wear_mph_unit)}",
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.testTag("wear_alert_speed_text")
            )

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = state.alertTitle.ifBlank { "ALERT" },
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("wear_alert_title")
                )
                if (state.alertSubtitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = state.alertSubtitle,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White.copy(alpha = 0.94f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (state.signalBars > 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        val total = state.maxBars.coerceIn(4, 8)
                        repeat(total) { idx ->
                            Box(
                                modifier = Modifier
                                    .width(10.dp)
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (idx < state.signalBars) Color.White
                                        else Color.White.copy(alpha = 0.25f)
                                    )
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .border(1.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = stringResource(R.string.wear_tap_mute_30s),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun ActiveCruisingWatchHud(state: WearHudUiState) {
    val speedColor = if (state.isOverSpeedLimit) CrimsonAlert else ActivePrimaryInk

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(top = 24.dp, bottom = 14.dp, start = 16.dp, end = 16.dp)
            .testTag("wear_active_hud"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top speed limit badge (under curved TimeText)
            val limitLabel = state.speedLimitMph?.let { "LIM $it" } ?: "RADARHUD"
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (state.isOverSpeedLimit) CrimsonAlert.copy(alpha = 0.25f)
                        else Color(0xFF141B26)
                    )
                    .border(
                        1.dp,
                        if (state.isOverSpeedLimit) CrimsonAlert else Color(0xFF283548),
                        RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    text = limitLabel,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (state.isOverSpeedLimit) CrimsonAlert else ActiveSecondaryInk,
                    modifier = Modifier.testTag("wear_speed_limit_badge")
                )
            }

            // Center: Next turn directional arrow (when navigating) + live speed readout
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.isNavigating) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("wear_turn_row")
                    ) {
                        Icon(
                            imageVector = wearTurnIcon(state.maneuverDirection),
                            contentDescription = "Next turn ${state.maneuverDirection.name}",
                            tint = CyanInfo,
                            modifier = Modifier.size(34.dp)
                        )
                        Column {
                            Text(
                                text = WearHudUiState.formatCountdownDistance(state.turnDistanceMeters),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = ActivePrimaryInk,
                                modifier = Modifier.testTag("wear_turn_distance")
                            )
                            if (state.turnRoadName.isNotBlank()) {
                                Text(
                                    text = state.turnRoadName,
                                    fontSize = 11.sp,
                                    color = ActiveSecondaryInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.width(96.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "${state.speedMph}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = if (state.isNavigating) 38.sp else 50.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = speedColor,
                        modifier = Modifier.testTag("wear_speed_value")
                    )
                    Text(
                        text = stringResource(R.string.wear_mph_unit),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = ActiveSecondaryInk,
                        modifier = Modifier.padding(bottom = 7.dp)
                    )
                }
            }

            // Bottom status pill
            val statusColor = when {
                state.isMuted -> AmberWarning
                state.phoneConnected || state.serviceRunning -> EmeraldClear
                else -> ActiveSecondaryInk
            }
            val statusText = when {
                state.isMuted && state.muteRemainingSec > 0 -> "MUTED ${state.muteRemainingSec}s"
                state.isMuted -> "MUTED"
                state.phoneConnected || state.serviceRunning -> stringResource(R.string.wear_clear_road)
                else -> stringResource(R.string.wear_waiting_phone)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.testTag("wear_status_pill")
            ) {
                Icon(
                    imageVector = if (state.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.Default.Shield,
                    contentDescription = null,
                    tint = statusColor,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = statusText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * OLED-safe Always-On Display layout: >85% pure black canvas, zero animations,
 * monochrome outlines/text, >=16dp burn-in safe padding, and `--` for stale values (>60s).
 */
@Composable
private fun AmbientWatchHud(
    state: WearHudUiState,
    nowMs: Long
) {
    val stale = state.isStale(nowMs)
    val speedDisplay = if (stale) "--" else "${state.speedMph}"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 20.dp, vertical = 26.dp)
            .testTag("wear_ambient_hud"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = state.speedLimitMph?.let { "LIM $it" } ?: stringResource(R.string.wear_ambient_label),
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = AmbientSecondaryInk
            )

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.isNavigating && !stale) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = wearTurnIcon(state.maneuverDirection),
                            contentDescription = "Ambient next turn arrow",
                            tint = AmbientPrimaryInk,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = WearHudUiState.formatCountdownDistance(state.turnDistanceMeters),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 14.sp,
                            color = AmbientPrimaryInk
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                }
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = speedDisplay,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 40.sp,
                        fontWeight = FontWeight.Normal,
                        color = AmbientPrimaryInk,
                        modifier = Modifier.testTag("wear_ambient_speed_value")
                    )
                    Text(
                        text = stringResource(R.string.wear_mph_unit),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = AmbientSecondaryInk,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }
            }

            Text(
                text = if (state.isMuted) "MUTED" else "OLED DIM",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = AmbientSecondaryInk
            )
        }
    }
}

internal fun wearTurnIcon(direction: WearTurnDirection): ImageVector = when (direction) {
    WearTurnDirection.LEFT -> Icons.Default.TurnLeft
    WearTurnDirection.RIGHT -> Icons.Default.TurnRight
    WearTurnDirection.SLIGHT_LEFT -> Icons.Default.TurnSlightLeft
    WearTurnDirection.SLIGHT_RIGHT -> Icons.Default.TurnSlightRight
    WearTurnDirection.SHARP_LEFT -> Icons.Default.TurnSharpLeft
    WearTurnDirection.SHARP_RIGHT -> Icons.Default.TurnSharpRight
    WearTurnDirection.RAMP_LEFT -> Icons.Default.RampLeft
    WearTurnDirection.RAMP_RIGHT -> Icons.Default.RampRight
    WearTurnDirection.FORK_LEFT -> Icons.Default.ForkLeft
    WearTurnDirection.FORK_RIGHT -> Icons.Default.ForkRight
    WearTurnDirection.MERGE, WearTurnDirection.MERGE_LEFT, WearTurnDirection.MERGE_RIGHT -> Icons.Default.Merge
    WearTurnDirection.ROUNDABOUT -> Icons.Default.RoundaboutRight
    WearTurnDirection.U_TURN -> Icons.Default.UTurnLeft
    WearTurnDirection.ARRIVE -> Icons.Default.Flag
    WearTurnDirection.STRAIGHT -> Icons.Default.Straight
}
