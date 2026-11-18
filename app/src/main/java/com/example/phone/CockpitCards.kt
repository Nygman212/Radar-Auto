package com.example.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.state.ActiveTripTelemetry
import com.example.state.CrowdVoteType
import com.example.state.FilterMode
import com.example.state.HeatMapCluster
import com.example.state.NavSdkStatus
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
import com.example.state.ThreatSummaryStatus
import com.example.state.TripSummary
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.LaserCrimsonDim
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarAmberDim
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.SignalEmeraldDim
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.uniden.RadarSignalIntelligence
import com.example.voice.VoiceListeningState
import java.util.Locale

@Composable
internal fun HeroTelemetryBanner(
    destinationName: String?,
    navStatus: NavSdkStatus,
    unidenState: UnidenConnectionState,
    sabreStatus: SabreStatus,
    serviceRunning: Boolean,
    onToggleService: () -> Unit
) {
    val pulseTransition = rememberInfiniteTransition(label = "hudServicePulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1_100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .border(
                1.dp,
                if (serviceRunning) ElectricCyan.copy(alpha = 0.45f) else CockpitOutline,
                RoundedCornerShape(22.dp)
            )
            .background(CockpitCard)
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_radar_cockpit_banner_1794623437717),
            contentDescription = "RadarHUD telemetry cockpit horizon",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            CockpitObsidian.copy(alpha = 0.50f),
                            CockpitObsidian.copy(alpha = 0.90f)
                        )
                    )
                )
                .padding(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "RADAR HUD",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (serviceRunning) SignalEmerald.copy(alpha = pulseAlpha)
                                        else TextMuted
                                    )
                            )
                            Text(
                                text = if (serviceRunning) "Telemetry Active" else "Service Standby",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (serviceRunning) SignalEmerald else TextSecondary
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = onToggleService,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("toggle_service_button"),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = if (serviceRunning) LaserCrimsonDim else ElectricCyanDim,
                            contentColor = if (serviceRunning) LaserCrimson else ElectricCyan
                        )
                    ) {
                        Icon(
                            imageVector = if (serviceRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (serviceRunning) "Stop HUD" else "Start HUD")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (destinationName != null) "ACTIVE ROUTE" else "MODE",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                        Text(
                            text = destinationName ?: "Cruise Protection",
                            style = MaterialTheme.typography.titleMedium,
                            color = ElectricCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusDotPill(
                            label = "NAV",
                            active = navStatus == NavSdkStatus.READY || navStatus == NavSdkStatus.NAVIGATING,
                            activeColor = ElectricCyan
                        )
                        StatusDotPill(
                            label = "R8",
                            active = unidenState is UnidenConnectionState.Connected,
                            activeColor = SignalEmerald
                        )
                        StatusDotPill(
                            label = "SABRE",
                            active = sabreStatus != SabreStatus.IDLE && sabreStatus != SabreStatus.ERROR,
                            activeColor = RadarAmber
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusDotPill(label: String, active: Boolean, activeColor: Color) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) activeColor.copy(alpha = 0.18f) else CockpitCardElevated.copy(alpha = 0.85f),
        border = BorderStroke(
            1.dp,
            if (active) activeColor.copy(alpha = 0.6f) else CockpitOutline
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (active) activeColor else TextMuted)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) activeColor else TextSecondary
            )
        }
    }
}

@Composable
internal fun CockpitQuickActionDock(
    isR8Connected: Boolean,
    isMuted: Boolean,
    voiceState: VoiceListeningState,
    isAnalyzingR8: Boolean,
    onToggleMute: () -> Unit,
    onUserMark: () -> Unit,
    onReportTrap: () -> Unit,
    onVoiceClick: () -> Unit,
    onSummarizeR8: () -> Unit
) {
    val isListening = voiceState is VoiceListeningState.Listening

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DockActionTile(
                label = if (isMuted) "Unmute" else "Mute",
                icon = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                tint = when {
                    isMuted -> RadarAmber
                    isR8Connected -> ElectricCyan
                    else -> RadarAmber.copy(alpha = 0.85f)
                },
                highlighted = isMuted,
                enabled = true,
                onClick = onToggleMute,
                modifier = Modifier
                    .weight(1f)
                    .testTag("mute_r8_button")
            )
            DockActionTile(
                label = "Mark",
                icon = Icons.Default.BookmarkAdd,
                tint = if (isR8Connected) SignalEmerald else SignalEmerald.copy(alpha = 0.8f),
                highlighted = false,
                enabled = true,
                onClick = onUserMark,
                modifier = Modifier
                    .weight(1f)
                    .testTag("cockpit_mark_button")
            )
            DockActionTile(
                label = "Trap",
                icon = Icons.Default.ReportProblem,
                tint = ElectricCyan,
                highlighted = false,
                enabled = true,
                onClick = onReportTrap,
                modifier = Modifier
                    .weight(1f)
                    .testTag("report_trap_button")
            )
            DockActionTile(
                label = if (isListening) "Stop" else "Voice",
                icon = if (isListening) Icons.Default.MicOff else Icons.Default.Mic,
                tint = if (isListening) LaserCrimson else SignalEmerald,
                highlighted = isListening,
                enabled = true,
                onClick = onVoiceClick,
                modifier = Modifier
                    .weight(1f)
                    .testTag("voice_command_button")
            )
            DockActionTile(
                label = if (isAnalyzingR8) "Busy..." else "Triage",
                icon = Icons.Default.AutoAwesome,
                tint = RadarAmber,
                highlighted = isAnalyzingR8,
                enabled = !isAnalyzingR8,
                onClick = onSummarizeR8,
                modifier = Modifier
                    .weight(1f)
                    .testTag("cockpit_triage_quick_button")
            )
        }

        AnimatedVisibility(visible = voiceState !is VoiceListeningState.Idle) {
            val (bannerText, bannerColor) = when (voiceState) {
                is VoiceListeningState.Listening -> {
                    val txt = if (voiceState.partialTranscript.isBlank()) {
                        "Listening... say \"Mute Radar\", \"Find nearest gas station\", or \"Brief me\""
                    } else {
                        "\"${voiceState.partialTranscript}\""
                    }
                    txt to SignalEmerald
                }
                is VoiceListeningState.Executed -> {
                    "\"${voiceState.transcript}\" → ${voiceState.feedback}" to ElectricCyan
                }
                is VoiceListeningState.Error -> voiceState.message to RadarAmber
                VoiceListeningState.Idle -> "" to TextSecondary
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = bannerColor.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, bannerColor.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = null,
                        tint = bannerColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = bannerColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun DockActionTile(
    label: String,
    icon: ImageVector,
    tint: Color,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTint = if (enabled) tint else TextMuted
    val bgColor = when {
        !enabled -> CockpitCard.copy(alpha = 0.6f)
        highlighted -> tint.copy(alpha = 0.18f)
        else -> CockpitCard
    }
    val borderColor = when {
        !enabled -> CockpitDivider
        highlighted -> tint.copy(alpha = 0.7f)
        else -> CockpitOutline
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = activeTint,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun OnboardingActionCard(
    navStatus: NavSdkStatus,
    navMessage: String,
    permissionsGranted: Boolean,
    onAcceptTerms: () -> Unit,
    onOpenDevices: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = RadarAmberDim.copy(alpha = 0.45f)),
        border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = RadarAmber)
                Text(
                    text = "Pre-Drive Setup Required",
                    style = MaterialTheme.typography.titleMedium,
                    color = RadarAmber
                )
            }
            Text(
                text = navMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (navStatus == NavSdkStatus.TERMS_REQUIRED ||
                    navStatus == NavSdkStatus.UNINITIALIZED ||
                    navStatus == NavSdkStatus.ERROR
                ) {
                    Button(
                        onClick = onAcceptTerms,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("accept_terms_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RadarAmber,
                            contentColor = CockpitObsidian
                        )
                    ) {
                        Text(
                            if (navStatus == NavSdkStatus.ERROR) "Retry OpenMaps"
                            else stringResource(R.string.accept_nav_terms)
                        )
                    }
                }
                if (!permissionsGranted) {
                    OutlinedButton(
                        onClick = onOpenDevices,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_permissions_button")
                    ) {
                        Text("Permissions")
                    }
                }
            }
        }
    }
}

@Composable
internal fun UnidenTelemetryCard(
    connectionState: UnidenConnectionState,
    activeAlert: UnidenAlert?,
    isMuted: Boolean,
    bogeyCount: Int = 0,
    isInstantOn: Boolean = false,
    suppressionReason: String? = null,
    onLockoutActive: () -> Unit = {},
    onOpenDevices: () -> Unit,
    onOpenDiagnostics: () -> Unit = {}
) {
    val isConnected = connectionState is UnidenConnectionState.Connected
    val targetAccent = when {
        activeAlert?.band == RadarBand.LASER -> LaserCrimson
        activeAlert != null -> RadarAmber
        isConnected -> SignalEmerald
        else -> TextMuted
    }
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(220),
        label = "unidenCardAccent"
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(
            width = if (activeAlert != null) 1.5.dp else 1.dp,
            color = if (activeAlert != null) accent else CockpitOutline
        ),
        shape = RoundedCornerShape(18.dp)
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
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = accent.copy(alpha = 0.14f),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Radar, contentDescription = null, tint = accent)
                        }
                    }
                    Column {
                        Text(
                            text = "Uniden R8 Receiver",
                            style = MaterialTheme.typography.titleMedium
                        )
                        val sub = when (connectionState) {
                            is UnidenConnectionState.Connected -> "${connectionState.deviceName} • ${if (isMuted) "MUTED" else "ARMED"}"
                            is UnidenConnectionState.Connecting -> "Connecting to ${connectionState.deviceName}..."
                            is UnidenConnectionState.PairingRequired -> "System Bluetooth pairing required"
                            is UnidenConnectionState.Scanning -> "Scanning for R8..."
                            is UnidenConnectionState.Error -> connectionState.message
                            UnidenConnectionState.Disconnected -> "Disconnected • Tap Pair / Link"
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IconButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("cockpit_open_diagnostics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Terminal,
                            contentDescription = "Open BLE Hex Diagnostics",
                            tint = ElectricCyan
                        )
                    }
                    if (!isConnected) {
                        OutlinedButton(
                            onClick = onOpenDevices,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("setup_r8_button")
                        ) {
                            Icon(Icons.Default.BluetoothConnected, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Pair / Link")
                        }
                    }
                }
            }

            AnimatedContent(
                targetState = activeAlert,
                label = "r8AlertTransition"
            ) { alert ->
                if (alert != null) {
                    val gunFamily = RadarSignalIntelligence.identifyGunFamilyHint(alert.band, alert.frequencyGhz)
                    val canLockOut = alert.band == RadarBand.K || alert.band == RadarBand.X
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(CockpitCardElevated)
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = alert.band.displayName.uppercase(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent
                                    )
                                    if (gunFamily != null) {
                                        Text(
                                            text = "• $gunFamily",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ElectricCyan
                                        )
                                    }
                                    if (isInstantOn) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = LaserCrimsonDim
                                        ) {
                                            Text(
                                                text = "I/O!",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = LaserCrimson,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    if (bogeyCount > 1) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = ElectricCyanDim
                                        ) {
                                            Text(
                                                text = "x$bogeyCount BOGEY",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = ElectricCyan,
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = alert.formattedFrequency(),
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 24.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (suppressionReason != null) {
                                    Text(
                                        text = suppressionReason,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SignalEmerald
                                    )
                                }
                            }
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                DirectionBadge(direction = alert.direction, accent = accent)
                                if (canLockOut && suppressionReason == null) {
                                    OutlinedButton(
                                        onClick = onLockoutActive,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("lockout_active_button")
                                    ) {
                                        Text("Lock Out", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        SignalStrengthMeter(
                            bars = alert.signalBars,
                            maxBars = alert.maxBars,
                            activeColor = accent
                        )
                    }
                } else {
                    SignalStrengthMeter(
                        bars = 0,
                        maxBars = 8,
                        activeColor = SignalEmerald
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectionBadge(direction: RadarDirection, accent: Color) {
    val icon = when (direction) {
        RadarDirection.FRONT -> Icons.Default.ArrowUpward
        RadarDirection.REAR -> Icons.Default.ArrowDownward
        RadarDirection.SIDE -> Icons.Default.SwapHoriz
        RadarDirection.UNKNOWN -> Icons.Default.GpsFixed
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(icon, contentDescription = direction.displayName, tint = accent, modifier = Modifier.size(18.dp))
            Text(
                text = direction.shortLabel,
                style = MaterialTheme.typography.labelSmall,
                color = accent
            )
        }
    }
}

@Composable
private fun SignalStrengthMeter(bars: Int, maxBars: Int, activeColor: Color) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(12.dp)
    ) {
        val gap = 6.dp.toPx()
        val totalGap = gap * (maxBars - 1)
        val barWidth = (size.width - totalGap) / maxBars
        for (i in 0 until maxBars) {
            val active = i < bars
            val barColor = when {
                !active -> CockpitCardElevated
                i >= maxBars - 2 -> LaserCrimson
                i >= maxBars / 2 -> RadarAmber
                else -> activeColor
            }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x = i * (barWidth + gap), y = 0f),
                size = Size(width = barWidth, height = size.height),
                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            )
        }
    }
}

@Composable
internal fun RouteAndTripCombinedCard(
    destinationName: String?,
    instruction: String?,
    roadName: String?,
    distanceMeters: Int?,
    trip: ActiveTripTelemetry,
    latestSavedTrip: TripSummary?,
    onOpenRoute: () -> Unit,
    onStopGuidance: () -> Unit,
    onSaveTrip: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(1.dp, CockpitOutline),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = ElectricCyanDim,
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (destinationName != null) Icons.Default.Navigation else Icons.Default.DirectionsCar,
                                contentDescription = null,
                                tint = ElectricCyan
                            )
                        }
                    }
                    Column {
                        Text(
                            text = destinationName ?: "Cruise Mode Active",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subtitle = when {
                            instruction != null && distanceMeters != null ->
                                "${formatMetersShort(distanceMeters)} • $instruction"
                            destinationName != null -> "Calculating TurnByTurn route..."
                            else -> "Monitoring ahead cone without active destination"
                        }
                        Text(
                            text = if (!roadName.isNullOrBlank()) "$subtitle ($roadName)" else subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                if (destinationName != null) {
                    OutlinedButton(
                        onClick = onStopGuidance,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("stop_guidance_button")
                    ) {
                        Text("Stop")
                    }
                } else {
                    FilledTonalButton(
                        onClick = onOpenRoute,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_route_button")
                    ) {
                        Text("Route")
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = CockpitDivider)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TripStatColumn(
                    label = "DISTANCE",
                    value = String.format(Locale.US, "%.1f mi", trip.distanceMiles)
                )
                TripStatColumn(
                    label = "AVG SPD",
                    value = "${trip.averageSpeedMph.toInt()} mph"
                )
                TripStatColumn(
                    label = "ALERTS",
                    value = "${trip.totalAlerts} (${trip.radarAlertsCount} R8)"
                )
                if (trip.isActive) {
                    OutlinedButton(
                        onClick = onSaveTrip,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("save_trip_button")
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save")
                    }
                }
            }

            if (latestSavedTrip != null) {
                Text(
                    text = String.format(
                        Locale.US,
                        "Last saved: %.1f mi • Avg %d mph • %d alerts",
                        latestSavedTrip.distanceMiles,
                        latestSavedTrip.averageSpeedMph.toInt(),
                        latestSavedTrip.totalAlerts
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
            }
        }
    }
}

@Composable
private fun TripStatColumn(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextMuted
        )
        Text(
            text = value,
            fontFamily = MonoFontFamily,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
            color = ElectricCyan
        )
    }
}

@Composable
internal fun AiIntelligenceHubCard(
    recentAlertsCount: Int,
    threatStatus: ThreatSummaryStatus,
    briefState: AiBriefUiState,
    onSummarizeR8: () -> Unit,
    onGenerateBrief: () -> Unit,
    onSpeak: (String) -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(
            1.dp,
            if (selectedTab == 0) RadarAmber.copy(alpha = 0.4f) else ElectricCyan.copy(alpha = 0.4f)
        ),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (selectedTab == 0) RadarAmber else ElectricCyan
                    )
                    Text(
                        text = "AI Threat Intelligence",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))

                // Segmented switcher between R8 Threat Triage and Full Drive Brief
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(CockpitObsidian)
                        .border(1.dp, CockpitOutline, RoundedCornerShape(10.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SegmentTabPill(
                        text = "R8 Triage",
                        selected = selectedTab == 0,
                        accent = RadarAmber,
                        onClick = { selectedTab = 0 }
                    )
                    SegmentTabPill(
                        text = "Drive Brief",
                        selected = selectedTab == 1,
                        accent = ElectricCyan,
                        onClick = { selectedTab = 1 }
                    )
                }
            }

            if (selectedTab == 0) {
                R8ThreatSection(
                    recentAlertsCount = recentAlertsCount,
                    status = threatStatus,
                    onSummarizeAndSpeak = onSummarizeR8,
                    onSpeakAgain = onSpeak
                )
            } else {
                DriveBriefSection(
                    state = briefState,
                    onGenerateBrief = onGenerateBrief,
                    onSpeakBrief = onSpeak
                )
            }
        }
    }
}

@Composable
private fun SegmentTabPill(
    text: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) accent.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) accent else TextSecondary
        )
    }
}

@Composable
private fun R8ThreatSection(
    recentAlertsCount: Int,
    status: ThreatSummaryStatus,
    onSummarizeAndSpeak: () -> Unit,
    onSpeakAgain: (String) -> Unit
) {
    val isAnalyzing = status is ThreatSummaryStatus.Analyzing
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (recentAlertsCount == 0) "No recent R8 hits buffered"
                else "$recentAlertsCount recent R8 telemetry event(s)",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
            FilledTonalButton(
                onClick = onSummarizeAndSpeak,
                enabled = !isAnalyzing,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("r8_threat_summary_button"),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = RadarAmberDim,
                    contentColor = RadarAmber
                )
            ) {
                Text(if (isAnalyzing) "Analyzing..." else "Summarize TTS")
            }
        }

        when (status) {
            ThreatSummaryStatus.Idle -> {
                Text(
                    text = "Evaluates recent Uniden R8 band, frequency, direction, and signal strength telemetry and reads the threat level via TTS.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
            is ThreatSummaryStatus.Analyzing -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = RadarAmber)
                    Text(
                        text = "Analyzing ${status.alertsCount} recent R8 telemetry event(s)...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
            is ThreatSummaryStatus.Error -> {
                Text(
                    text = status.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LaserCrimson
                )
            }
            is ThreatSummaryStatus.Ready -> {
                val summary = status.summary
                val levelColor = when (summary.threatLevel.uppercase()) {
                    "CRITICAL", "HIGH" -> LaserCrimson
                    "ELEVATED" -> RadarAmber
                    else -> SignalEmerald
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = levelColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, levelColor.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = summary.threatLevel.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = levelColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = summary.headline,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = summary.spokenSummary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                if (summary.recommendation.isNotBlank()) {
                    Text(
                        text = summary.recommendation,
                        style = MaterialTheme.typography.labelSmall,
                        color = ElectricCyan
                    )
                }
                OutlinedButton(
                    onClick = { onSpeakAgain(summary.spokenSummary) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("speak_r8_threat_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = SignalEmerald,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Read Aloud")
                }
            }
        }
    }
}

@Composable
private fun DriveBriefSection(
    state: AiBriefUiState,
    onGenerateBrief: () -> Unit,
    onSpeakBrief: (String) -> Unit
) {
    val isLoading = state is AiBriefUiState.Loading
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Live corridor & detector synthesis",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
            FilledTonalButton(
                onClick = onGenerateBrief,
                enabled = !isLoading,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("generate_ai_brief_button"),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = ElectricCyanDim,
                    contentColor = ElectricCyan
                )
            ) {
                Text(if (state is AiBriefUiState.Success) "Refresh" else "Brief Me")
            }
        }

        when (state) {
            AiBriefUiState.Idle -> {
                Text(
                    text = "Synthesizes active Uniden R8 hits, ahead-on-my-road alerts, and active route status into a concise driver briefing.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
            AiBriefUiState.Loading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = ElectricCyan)
                    Text(
                        text = "Synthesizing live telemetry...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
            is AiBriefUiState.Error -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(LaserCrimsonDim.copy(alpha = 0.45f))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = LaserCrimson)
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            is AiBriefUiState.Success -> {
                val brief = state.brief
                val riskColor = when (brief.riskLevel.uppercase()) {
                    "HIGH" -> LaserCrimson
                    "ELEVATED" -> RadarAmber
                    else -> SignalEmerald
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = riskColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, riskColor.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = brief.riskLevel.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = riskColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Text(
                        text = brief.headline,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (brief.briefing.isNotBlank()) {
                    Text(
                        text = brief.briefing,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
                if (brief.recommendedAction.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(CockpitCardElevated)
                            .padding(12.dp)
                    ) {
                        Text(
                            text = brief.recommendedAction,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (brief.speakableSummary.isNotBlank()) {
                    OutlinedButton(
                        onClick = { onSpeakBrief(brief.speakableSummary) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("speak_ai_brief_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = SignalEmerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Speak")
                    }
                }
            }
        }
    }
}

@Composable
internal fun AheadHeaderRow(
    filterMode: FilterMode,
    count: Int,
    onPollNow: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "${stringResource(R.string.ahead_alerts_title)} ($count)",
                style = MaterialTheme.typography.titleLarge
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = ElectricCyanDim
            ) {
                Text(
                    text = filterMode.label.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        IconButton(
            onClick = onPollNow,
            modifier = Modifier
                .size(48.dp)
                .testTag("poll_sabre_button")
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = stringResource(R.string.poll_sabre_now),
                tint = ElectricCyan
            )
        }
    }
}

@Composable
internal fun ClearRoadEmptyState(filterMode: FilterMode) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(1.dp, CockpitOutline),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = SignalEmeraldDim,
                modifier = Modifier.size(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = SignalEmerald,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Text(
                text = stringResource(R.string.no_alerts_ahead),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
            Text(
                text = if (filterMode == FilterMode.NO_FIX) {
                    "Start HUD service with Location permission to activate corridor & cone filtering."
                } else {
                    "Cross-street and opposite-direction reports are suppressed automatically."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun PredictiveHotspotBanner(
    cluster: HeatMapCluster,
    distanceMiles: Double,
    onOpenHeatMap: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = RadarAmberDim.copy(alpha = 0.42f)),
        border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.65f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenHeatMap)
            .testTag("predictive_hotspot_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "HISTORICAL HOTSPOT • ${String.format(Locale.US, "%.1f mi AHEAD", distanceMiles)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = RadarAmber
                )
                val freq = cluster.dominantFrequencyGhz?.let { String.format(Locale.US, " %.2fG", it) }.orEmpty()
                Text(
                    text = "${cluster.dominantBand.displayName}$freq on ${cluster.roadName} (${cluster.encounterCount} hits)",
                    style = MaterialTheme.typography.titleMedium
                )
                if (cluster.dominantTags.isNotEmpty()) {
                    Text(
                        text = cluster.dominantTags.joinToString(" • ") { it.label },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
            Icon(Icons.Default.Radar, contentDescription = "Open heat map", tint = RadarAmber)
        }
    }
}

@Composable
internal fun RoadAlertItemCard(
    alert: RoadAlert,
    onVote: (CrowdVoteType) -> Unit = {}
) {
    val badgeColor = when (alert.type) {
        SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> ElectricCyan
        SabreAlertType.ACCIDENT -> LaserCrimson
        else -> RadarAmber
    }
    val icon = when (alert.type) {
        SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> Icons.Default.Shield
        SabreAlertType.ACCIDENT -> Icons.Default.ReportProblem
        else -> Icons.Default.Warning
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        modifier = Modifier.size(44.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(icon, contentDescription = alert.label, tint = badgeColor)
                        }
                    }
                    Column {
                        Text(
                            text = alert.label,
                            style = MaterialTheme.typography.titleMedium,
                            color = badgeColor
                        )
                        val detail = buildString {
                            append(alert.description)
                            if (alert.roadName.isNotBlank()) append(" • ${alert.roadName}")
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${alert.source} • ${alert.lateralMeters.toInt()}m offset • +${alert.confidenceThumbs}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextMuted
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = String.format(Locale.US, "%.1f mi", alert.distanceMiles),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "AHEAD",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onVote(CrowdVoteType.CONFIRM) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SignalEmerald),
                    border = BorderStroke(1.dp, SignalEmerald.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("confirm_alert_${alert.id}")
                ) {
                    Icon(Icons.Default.ThumbUp, contentDescription = null, tint = SignalEmerald, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Still There", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onVote(CrowdVoteType.NOT_THERE) },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                    border = BorderStroke(1.dp, CockpitOutline),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("dismiss_alert_${alert.id}")
                ) {
                    Icon(Icons.Default.ThumbDown, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Not There", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
