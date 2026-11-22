package com.example.phone

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.RampLeft
import androidx.compose.material.icons.filled.RampRight
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.ManeuverDirection
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.wear.WearAlertSeverity
import com.example.wear.WearHudSnapshot
import java.util.Locale

/**
 * Interactive Google Watch (Wear OS) Companion card in the Devices tab.
 * Isolates live Wear snapshot collection so high-frequency speed/flash ticks stay local
 * to this card and never recompose sibling Devices cards.
 */
@Composable
internal fun WatchCompanionCard(viewModel: RadarHudViewModel) {
    val colors = RadarTheme.colors
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val watchStatus by viewModel.wearNodeStatus.collectAsStateWithLifecycle()
    val snapshot by viewModel.latestWearSnapshot.collectAsStateWithLifecycle()
    var previewAmbient by rememberSaveable { mutableStateOf(false) }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            1.dp,
            if (watchStatus.watchAppInstalled) colors.successAccent.copy(alpha = 0.6f)
            else colors.accent.copy(alpha = 0.4f)
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("watch_companion_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Watch,
                        contentDescription = null,
                        tint = colors.accent
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.wear_companion_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = watchStatus.lastSyncSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = { viewModel.refreshWatchConnection() },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("refresh_watch_nodes_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh Google Watch connection",
                        tint = colors.accent
                    )
                }
            }

            // Live Circular OLED Watch HUD Preview
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                CircularWatchHudPreview(
                    snapshot = snapshot,
                    ambientMode = previewAmbient,
                    onTapFlashToMute = { viewModel.muteActiveWatchAlert() }
                )
            }

            // Quick Test & Ambient Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = { viewModel.sendWatchTestKaAlert() },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("watch_test_ka_button")
                ) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.wear_test_ka_flash), maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { viewModel.sendWatchTestTurnPreview() },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("watch_test_turn_button")
                ) {
                    Icon(Icons.Default.TurnRight, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.wear_test_turn), maxLines = 1, softWrap = false)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = previewAmbient,
                    onClick = { previewAmbient = !previewAmbient },
                    label = { Text(stringResource(R.string.wear_ambient_preview)) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("watch_ambient_preview_chip")
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (watchStatus.watchAppForeground) {
                        colors.successAccent.copy(alpha = 0.16f)
                    } else {
                        colors.accentContainer
                    }
                ) {
                    Text(
                        text = when {
                            watchStatus.watchAppForeground -> "WATCH HUD OPEN"
                            watchStatus.watchAppInstalled -> "WATCH LINKED"
                            else -> "WEAR MODULE + BRIDGED"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (watchStatus.watchAppForeground) colors.successAccent else colors.onAccentContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.wear_sync_toggle),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Stream live speed, turn arrows, and flashing alerts to Wear OS",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                Switch(
                    checked = settings.wearCompanionEnabled,
                    onCheckedChange = {
                        viewModel.saveSettings(settings.copy(wearCompanionEnabled = it))
                    },
                    modifier = Modifier.testTag("toggle_wear_companion_sync")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.wear_bridged_toggle),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Push high-priority watch alerts with Mute 30s when Watch HUD is closed",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                Switch(
                    checked = settings.wearBridgedAlertsEnabled,
                    onCheckedChange = {
                        viewModel.saveSettings(settings.copy(wearBridgedAlertsEnabled = it))
                    },
                    modifier = Modifier.testTag("toggle_wear_bridged_alerts")
                )
            }
        }
    }
}

@Composable
internal fun CircularWatchHudPreview(
    snapshot: WearHudSnapshot,
    ambientMode: Boolean,
    onTapFlashToMute: () -> Unit
) {
    val isFlashing = snapshot.hasUnmutedActiveAlert && !ambientMode
    val severityColor = when (snapshot.alertSeverity) {
        WearAlertSeverity.CRITICAL_KA_LASER -> Color(0xFFFF1744)
        WearAlertSeverity.WARNING_K_POLICE -> Color(0xFFFFB300)
        WearAlertSeverity.INFO_CAMERA_HAZARD -> Color(0xFF00E5FF)
        WearAlertSeverity.NONE -> Color(0xFF00E676)
    }

    val flashAlpha = if (isFlashing) {
        val transition = rememberInfiniteTransition(label = "watch_preview_flash")
        val anim by transition.animateFloat(
            initialValue = 0.16f,
            targetValue = 0.62f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (snapshot.alertSeverity == WearAlertSeverity.CRITICAL_KA_LASER) 240 else 440
                ),
                repeatMode = RepeatMode.Reverse
            ),
            label = "watch_preview_flash_alpha"
        )
        anim
    } else {
        0f
    }

    val bezelColor = when {
        ambientMode -> Color(0xFF334155)
        isFlashing -> severityColor
        snapshot.isOverSpeedLimit -> Color(0xFFFF1744)
        else -> Color(0xFF1E293B)
    }
    val canvasColor = if (isFlashing) {
        severityColor.copy(alpha = flashAlpha)
    } else {
        Color.Black
    }

    Box(
        modifier = Modifier
            .size(204.dp)
            .clip(CircleShape)
            .background(Color.Black)
            .background(canvasColor)
            .border(width = if (isFlashing) 5.dp else 3.dp, color = bezelColor, shape = CircleShape)
            .then(
                if (snapshot.hasUnmutedActiveAlert) {
                    Modifier.clickable(onClick = onTapFlashToMute)
                } else {
                    Modifier
                }
            )
            .testTag("watch_live_preview_circle"),
        contentAlignment = Alignment.Center
    ) {
        if (isFlashing) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${snapshot.speedMph} MPH",
                    fontFamily = MonoFontFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White.copy(alpha = 0.9f)
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = snapshot.alertTitle.ifBlank { "ALERT" },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                    if (snapshot.alertSubtitle.isNotBlank()) {
                        Text(
                            text = snapshot.alertSubtitle,
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (snapshot.signalBars > 0) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            val total = snapshot.maxBars.coerceIn(4, 8)
                            repeat(total) { idx ->
                                Box(
                                    modifier = Modifier
                                        .width(9.dp)
                                        .height(6.dp)
                                        .background(
                                            if (idx < snapshot.signalBars) Color.White
                                            else Color.White.copy(alpha = 0.25f),
                                            RoundedCornerShape(2.dp)
                                        )
                                )
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Black.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.7f))
                ) {
                    Text(
                        text = stringResource(R.string.wear_tap_to_mute),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        } else {
            val primaryInk = if (ambientMode) Color(0xFFB0BEC5) else Color(0xFFF8FAFC)
            val secondaryInk = if (ambientMode) Color(0xFF64748B) else Color(0xFF94A3B8)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top: Speed limit badge or Ambient label
                val limitText = snapshot.speedLimitMph?.let { "LIM $it" } ?: if (ambientMode) "AMBIENT" else "RADARHUD"
                Text(
                    text = limitText,
                    fontFamily = MonoFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (!ambientMode && snapshot.isOverSpeedLimit) Color(0xFFFF1744) else secondaryInk
                )

                // Center: Next turn arrow (if navigating) + Speed readout
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (snapshot.isNavigating) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = watchManeuverIcon(snapshot.maneuverDirection),
                                contentDescription = "Next turn arrow",
                                tint = if (ambientMode) primaryInk else Color(0xFF00E5FF),
                                modifier = Modifier.size(28.dp)
                            )
                            Column {
                                Text(
                                    text = formatWatchDistanceShort(snapshot.turnDistanceMeters),
                                    fontFamily = MonoFontFamily,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryInk
                                )
                                if (snapshot.turnRoadName.isNotBlank()) {
                                    Text(
                                        text = snapshot.turnRoadName,
                                        fontSize = 10.sp,
                                        color = secondaryInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.width(86.dp)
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
                            text = "${snapshot.speedMph}",
                            fontFamily = MonoFontFamily,
                            fontSize = if (snapshot.isNavigating) 34.sp else 44.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = primaryInk
                        )
                        Text(
                            text = "MPH",
                            fontFamily = MonoFontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = secondaryInk,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }
                }

                // Bottom status chip
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (snapshot.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.Default.Shield,
                        contentDescription = null,
                        tint = when {
                            ambientMode -> secondaryInk
                            snapshot.isMuted -> Color(0xFFFFB300)
                            else -> Color(0xFF00E676)
                        },
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = when {
                            snapshot.isMuted && snapshot.muteRemainingSec > 0 -> "MUTED ${snapshot.muteRemainingSec}s"
                            snapshot.isMuted -> "MUTED"
                            ambientMode -> "OLED DIM"
                            else -> "CLEAR"
                        },
                        fontFamily = MonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            ambientMode -> secondaryInk
                            snapshot.isMuted -> Color(0xFFFFB300)
                            else -> Color(0xFF00E676)
                        }
                    )
                }
            }
        }
    }
}

private fun watchManeuverIcon(directionName: String): ImageVector {
    return when (ManeuverDirection.entries.firstOrNull { it.name == directionName }) {
        ManeuverDirection.LEFT -> Icons.Default.TurnLeft
        ManeuverDirection.RIGHT -> Icons.Default.TurnRight
        ManeuverDirection.SLIGHT_LEFT -> Icons.Default.TurnSlightLeft
        ManeuverDirection.SLIGHT_RIGHT -> Icons.Default.TurnSlightRight
        ManeuverDirection.SHARP_LEFT -> Icons.Default.TurnSharpLeft
        ManeuverDirection.SHARP_RIGHT -> Icons.Default.TurnSharpRight
        ManeuverDirection.RAMP_LEFT -> Icons.Default.RampLeft
        ManeuverDirection.RAMP_RIGHT -> Icons.Default.RampRight
        ManeuverDirection.FORK_LEFT -> Icons.Default.ForkLeft
        ManeuverDirection.FORK_RIGHT -> Icons.Default.ForkRight
        ManeuverDirection.MERGE, ManeuverDirection.MERGE_LEFT, ManeuverDirection.MERGE_RIGHT -> Icons.Default.Merge
        ManeuverDirection.ROUNDABOUT -> Icons.Default.RoundaboutRight
        ManeuverDirection.U_TURN -> Icons.Default.UTurnLeft
        ManeuverDirection.ARRIVE -> Icons.Default.Flag
        else -> Icons.Default.Straight
    }
}

private fun formatWatchDistanceShort(meters: Int): String {
    if (meters <= 0) return "Now"
    val feet = (meters * 3.28084).toInt()
    return if (feet < 1000) {
        val rounded = ((feet + 25) / 50) * 50
        "${rounded.coerceAtLeast(50)} ft"
    } else {
        String.format(Locale.US, "%.1f mi", meters / 1609.344)
    }
}
