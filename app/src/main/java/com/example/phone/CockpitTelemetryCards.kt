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
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.service.DrivingEnvironmentMode
import com.example.state.AverageSpeedZoneState
import com.example.state.DetectorCapabilities
import com.example.state.DetectorSessionMode
import com.example.state.EnforcementRiskState
import com.example.state.NavSdkStatus
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RiskTier
import com.example.state.SabreStatus
import com.example.state.SpeedLimitEvaluator
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.UnidenSensitivityMode
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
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
    drivingMode: DrivingEnvironmentMode = DrivingEnvironmentMode.CITY,
    detectorSessionMode: DetectorSessionMode = DetectorSessionMode.STANDALONE_GPS,
    detectorCapabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
    onToggleService: () -> Unit,
    onScanForDetector: () -> Unit = {}
) {
    val pulseAlpha = if (serviceRunning) {
        val pulseTransition = rememberInfiniteTransition(label = "hudServicePulse")
        val animated by pulseTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(1_100),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulseAlpha"
        )
        animated
    } else {
        0.35f
    }

    val settings by RadarAppState.settings.collectAsStateWithLifecycle()
    val disconnectedDetectorStatus = SpeedLimitEvaluator.formatDisconnectedDetectorStatus(
        adapterType = settings.adapterType,
        capabilities = detectorCapabilities,
        preferredAddress = settings.preferredR8Address,
        selectedUnidenModel = settings.unidenDetectorModel
    )
    val themeColors = RadarTheme.colors
    val cardShape = RoundedCornerShape(themeColors.cardCornerRadius)
    val topScrimAlpha = if (themeColors.isDark) 0.58f else 0.78f
    val bottomScrimAlpha = if (themeColors.isDark) 0.94f else 0.96f
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .border(
                themeColors.cardBorderWidth,
                themeColors.outline,
                cardShape
            )
            .background(themeColors.card)
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_radar_cockpit_banner_1794623437717),
            contentDescription = "RadarHUD telemetry cockpit horizon",
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize()
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            themeColors.canvas.copy(alpha = topScrimAlpha),
                            themeColors.canvas.copy(alpha = bottomScrimAlpha)
                        )
                    )
                )
        )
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RADAR HUD",
                        style = MaterialTheme.typography.titleLarge,
                        color = themeColors.headerText,
                        maxLines = 1,
                        softWrap = false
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
                                    else themeColors.textMuted
                                )
                        )
                        Text(
                            text = if (serviceRunning) "Telemetry Active" else "Service Standby",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (serviceRunning) SignalEmerald else themeColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onToggleService,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("toggle_service_button"),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (serviceRunning) themeColors.dangerBg else themeColors.accentContainer,
                        contentColor = if (serviceRunning) themeColors.onDanger else themeColors.onAccentContainer
                    )
                ) {
                    Icon(
                        imageVector = if (serviceRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (serviceRunning) "Stop HUD" else "Start HUD",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (destinationName != null) "ACTIVE ROUTE" else "MODE",
                    style = MaterialTheme.typography.labelSmall,
                    color = themeColors.textMuted,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = destinationName ?: "Cruise Protection",
                    style = MaterialTheme.typography.titleMedium,
                    color = themeColors.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cockpit_header_status_pills_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusDotPill(
                    label = drivingMode.shortCode,
                    active = true,
                    activeColor = if (drivingMode == DrivingEnvironmentMode.HIGHWAY) themeColors.accent else SignalEmerald
                )
                StatusDotPill(
                    label = "NAV",
                    active = navStatus == NavSdkStatus.READY || navStatus == NavSdkStatus.NAVIGATING,
                    activeColor = themeColors.accent
                )
                val isDetectorActive = unidenState is UnidenConnectionState.Connected ||
                    detectorSessionMode == DetectorSessionMode.R8_ACTIVE
                val isScanningDetector = unidenState is UnidenConnectionState.Scanning ||
                    detectorSessionMode == DetectorSessionMode.SCANNING
                val connectedDeviceName = (unidenState as? UnidenConnectionState.Connected)?.deviceName
                val detectorPillLabel = when {
                    isDetectorActive -> if (detectorCapabilities.adapterType == com.example.state.AdapterType.V1_GEN2) {
                        "V1 Gen2"
                    } else {
                        UnidenDetectorModel.displayShortCode(
                            detectorCapabilities.shortName.ifBlank { "DET" },
                            connectedDeviceName
                        )
                    }
                    isScanningDetector -> stringResource(R.string.detector_scanning_pill)
                    else -> stringResource(R.string.detector_standalone_gps_pill)
                }
                StatusDotPill(
                    label = detectorPillLabel,
                    active = isDetectorActive || isScanningDetector,
                    activeColor = if (isDetectorActive) SignalEmerald else themeColors.accent,
                    modifier = Modifier.testTag("cockpit_detector_status_pill")
                )
                StatusDotPill(
                    label = "SABRE",
                    active = sabreStatus != SabreStatus.IDLE && sabreStatus != SabreStatus.ERROR,
                    activeColor = RadarAmber
                )
            }

            // Calm Standalone GPS status bar + manual "Scan for Detector" tap chip
            val showScanForDetectorChip = unidenState !is UnidenConnectionState.Connected &&
                unidenState !is UnidenConnectionState.Connecting &&
                detectorSessionMode == DetectorSessionMode.STANDALONE_GPS
            AnimatedVisibility(visible = showScanForDetectorChip) {
                val barShape = RoundedCornerShape(themeColors.cardCornerRadius)
                Surface(
                    shape = barShape,
                    color = themeColors.cardElevated.copy(alpha = 0.88f),
                    border = BorderStroke(themeColors.cardBorderWidth, themeColors.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(barShape)
                        .clickable(onClick = onScanForDetector)
                        .testTag("cockpit_scan_detector_chip")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.GpsFixed,
                                contentDescription = stringResource(R.string.detector_scan_chip_cd),
                                tint = themeColors.accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = disconnectedDetectorStatus,
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = themeColors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = themeColors.accentContainer,
                            border = BorderStroke(1.dp, themeColors.accent.copy(alpha = 0.55f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Radar,
                                    contentDescription = null,
                                    tint = themeColors.onAccentContainer,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = stringResource(R.string.detector_scan_chip_action),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = themeColors.onAccentContainer,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusDotPill(
    label: String,
    active: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier
) {
    val themeColors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(50),
        color = if (active) activeColor.copy(alpha = 0.18f) else themeColors.cardElevated.copy(alpha = 0.85f),
        border = BorderStroke(
            1.dp,
            if (active) activeColor.copy(alpha = 0.6f) else themeColors.outline
        ),
        modifier = modifier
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
                    .background(if (active) activeColor else themeColors.textMuted)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (active) activeColor else themeColors.textSecondary,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun CockpitQuickActionDock(
    isR8Connected: Boolean,
    hasActiveLockoutCandidate: Boolean,
    voiceState: VoiceListeningState,
    onMarkClick: () -> Unit,
    onReportTrap: () -> Unit,
    onVoiceClick: () -> Unit,
    supportsUserMark: Boolean = true
) {
    val isListening = voiceState is VoiceListeningState.Listening
    val markEnabled = hasActiveLockoutCandidate || supportsUserMark

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cockpit_quick_action_dock"),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DockActionTile(
                label = stringResource(R.string.cockpit_quick_mark),
                icon = Icons.Default.BookmarkAdd,
                tint = when {
                    hasActiveLockoutCandidate -> RadarAmber
                    isR8Connected && supportsUserMark -> SignalEmerald
                    else -> SignalEmerald.copy(alpha = 0.85f)
                },
                highlighted = hasActiveLockoutCandidate,
                enabled = markEnabled,
                onClick = onMarkClick,
                modifier = Modifier
                    .weight(1f)
                    .testTag("cockpit_mark_button")
            )
            DockActionTile(
                label = stringResource(R.string.cockpit_quick_trap),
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
                label = if (isListening) {
                    stringResource(R.string.cockpit_quick_voice_stop)
                } else {
                    stringResource(R.string.cockpit_quick_voice)
                },
                icon = if (isListening) Icons.Default.MicOff else Icons.Default.Mic,
                tint = if (isListening) LaserCrimson else SignalEmerald,
                highlighted = isListening,
                enabled = true,
                onClick = onVoiceClick,
                modifier = Modifier
                    .weight(1f)
                    .testTag("voice_command_button")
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
    val colors = RadarTheme.colors
    val activeTint = if (enabled) tint else colors.textMuted
    val bgColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.6f)
        highlighted -> tint.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val borderColor = when {
        !enabled -> MaterialTheme.colorScheme.outlineVariant
        highlighted -> tint.copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.outline
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(colors.cardBorderWidth, borderColor),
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
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else colors.textMuted,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun EnforcementRiskGaugeCard(
    risk: EnforcementRiskState,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val score = risk.score.coerceIn(0, 100)
    val (tierColor, badgeBg, badgeFg) = when {
        score >= 70 -> Triple(Color(0xFFEF4444), Color(0xFFEF4444), Color.White)
        score >= 40 -> Triple(Color(0xFFF59E0B), Color(0xFFF59E0B), Color(0xFF0F172A))
        else -> Triple(Color(0xFF10B981), Color(0xFF10B981), Color.White)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = tc.cardBorderWidth,
            color = when {
                score >= 70 -> tierColor
                tc.isBanditMode -> tc.outline
                else -> tierColor.copy(alpha = 0.48f)
            }
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("enforcement_risk_card")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = stringResource(R.string.risk_score_title),
                        tint = tierColor,
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = "ENFORCEMENT RISK",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.2.sp),
                        fontWeight = FontWeight.Bold,
                        color = if (tc.isBanditMode) tc.headerText else tc.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${risk.score}/100",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        color = tierColor,
                        maxLines = 1,
                        softWrap = false
                    )
                    SolidStatusBadge(
                        text = risk.tier.label,
                        containerColor = badgeBg,
                        contentColor = badgeFg
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(tc.cardElevated)
            ) {
                val fraction = (risk.score / 100f).coerceIn(0f, 1f)
                if (fraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(tierColor)
                    )
                }
            }

            val summaryText = if (risk.factors.isNotEmpty()) {
                risk.factors.joinToString(" • ")
            } else {
                "Corridor Clear • No active traps or orbiting air units nearby"
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodySmall,
                color = if (risk.factors.isNotEmpty()) MaterialTheme.colorScheme.onSurface else tc.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun AverageSpeedZoneBanner(
    zone: AverageSpeedZoneState,
    onStopSimulator: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (!zone.active) return
    val tc = RadarTheme.colors
    val accent = if (zone.isOverLimit) tc.dangerAccent else tc.successAccent
    Card(
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.14f)),
        border = BorderStroke(1.2.dp, accent.copy(alpha = 0.7f)),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("average_speed_zone_banner")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (zone.isSimulated) "AVG SPEED ZONE (SIMULATED)" else "AVERAGE SPEED ZONE",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                    Text(
                        text = "${zone.roadName} • Limit ${zone.speedLimitMph} mph",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (zone.isSimulated) {
                    OutlinedButton(
                        onClick = onStopSimulator,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("stop_avg_speed_sim_button")
                    ) {
                        Text("Stop", style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    SolidStatusBadge(
                        text = if (zone.isOverLimit) "OVER" else "PACE OK",
                        containerColor = if (zone.isOverLimit) tc.dangerBg else tc.successBg,
                        contentColor = if (zone.isOverLimit) tc.onDanger else tc.onSuccess
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = String.format(Locale.US, "Avg %.1f mph", zone.currentAverageMph),
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                    color = accent
                )
                Text(
                    text = String.format(Locale.US, "%.2f mi left", zone.distanceRemainingMiles),
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Exit <= ${(zone.recommendedExitSpeedMph ?: zone.speedLimitMph.toDouble()).toInt()} mph",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (zone.isOverLimit) tc.warningAccent else tc.successAccent
                )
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
    automationState: UnidenAutomationState = UnidenAutomationState(),
    activeMuteRemainingSec: Int = 0,
    detectorCapabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
    onMuteActiveAlert: () -> Unit = {},
    onCycleR8Mode: (UnidenSensitivityMode) -> Unit = {},
    onLockoutActive: () -> Unit = {},
    onOpenDevices: () -> Unit,
    onOpenDiagnostics: () -> Unit = {},
    diagnosticsUnlocked: Boolean = false
) {
    val tc = RadarTheme.colors
    val isConnected = connectionState is UnidenConnectionState.Connected
    val connectedDeviceName = (connectionState as? UnidenConnectionState.Connected)?.deviceName
    val modelName = UnidenDetectorModel.displayModelName(
        detectorCapabilities.modelName.ifBlank { "Radar Detector" },
        connectedDeviceName
    )
    val supportsArrows = detectorCapabilities.supportsArrows
    val targetAccent = when {
        activeAlert?.band == RadarBand.LASER -> tc.dangerAccent
        activeAlert != null -> tc.warningAccent
        isConnected -> tc.successAccent
        else -> tc.textMuted
    }
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(220),
        label = "unidenCardAccent"
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = if (activeAlert != null) 2.5.dp else tc.cardBorderWidth,
            color = if (activeAlert != null) accent else tc.outline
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
                            text = if (isConnected) "$modelName Receiver" else "Radar Receiver",
                            style = MaterialTheme.typography.titleMedium,
                            color = tc.headerText
                        )
                        val sub = when (connectionState) {
                            is UnidenConnectionState.Connected -> "${connectionState.deviceName} • ${if (isMuted) "MUTED" else "ARMED"}"
                            is UnidenConnectionState.Connecting -> "Connecting to ${connectionState.deviceName}..."
                            is UnidenConnectionState.PairingRequired -> "System Bluetooth pairing required"
                            is UnidenConnectionState.Scanning -> "Scanning for Radar Detector..."
                            is UnidenConnectionState.Error -> connectionState.message
                            UnidenConnectionState.Disconnected -> "Disconnected • Tap Pair / Link"
                        }
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tc.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (detectorCapabilities.adapterType == com.example.state.AdapterType.UNIDEN) {
                        val nextMode = when (automationState.activeMode) {
                            UnidenSensitivityMode.AUTO -> UnidenSensitivityMode.HIGHWAY
                            UnidenSensitivityMode.HIGHWAY -> UnidenSensitivityMode.CITY
                            UnidenSensitivityMode.CITY -> UnidenSensitivityMode.AUTO
                            UnidenSensitivityMode.ADVANCED -> UnidenSensitivityMode.AUTO
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = tc.accentContainer,
                            border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onCycleR8Mode(nextMode) }
                                .testTag("r8_sensitivity_mode_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = automationState.activeMode.shortCode,
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = tc.onAccentContainer
                                )
                                if (automationState.bsmFilteredCount > 0) {
                                    Text(
                                        text = "BSM-${automationState.bsmFilteredCount}",
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = tc.successAccent
                                    )
                                }
                            }
                        }
                    }
                    if (diagnosticsUnlocked) {
                        IconButton(
                            onClick = onOpenDiagnostics,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("cockpit_open_diagnostics_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Terminal,
                                contentDescription = "Open BLE Hex Diagnostics",
                                tint = tc.accent
                            )
                        }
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
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable(onClick = onMuteActiveAlert)
                            .testTag("cockpit_active_radar_panel")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(tc.cardElevated)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = alert.band.displayName.uppercase(),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = accent
                                    )
                                    if (isInstantOn) {
                                        SolidStatusBadge(
                                            text = "I/O!",
                                            containerColor = tc.dangerBg,
                                            contentColor = tc.onDanger
                                        )
                                    }
                                    if (bogeyCount > 1) {
                                        SolidStatusBadge(
                                            text = "x$bogeyCount BOGEY",
                                            containerColor = tc.infoBg,
                                            contentColor = tc.onInfo
                                        )
                                    }
                                    SolidStatusBadge(
                                        text = if (activeMuteRemainingSec > 0) "MUTED ${activeMuteRemainingSec}s" else "TAP TO MUTE",
                                        containerColor = if (activeMuteRemainingSec > 0) tc.dangerBg else tc.accentContainer,
                                        contentColor = if (activeMuteRemainingSec > 0) tc.onDanger else tc.onAccentContainer
                                    )
                                }
                                Text(
                                    text = alert.formattedFrequency(),
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 32.sp,
                                    lineHeight = 36.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (gunFamily != null) {
                                    Text(
                                        text = gunFamily,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tc.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (suppressionReason != null) {
                                    Text(
                                        text = suppressionReason,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tc.successAccent
                                    )
                                }
                            }
                            Column(
                                horizontalAlignment = Alignment.End,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (supportsArrows && alert.direction != RadarDirection.UNKNOWN) {
                                    DirectionBadge(direction = alert.direction, accent = accent, enlarged = true)
                                }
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
                            activeColor = accent,
                            enlarged = true
                        )
                    }
                } else {
                    SignalStrengthMeter(
                        bars = 0,
                        maxBars = 8,
                        activeColor = tc.successAccent,
                        enlarged = false
                    )
                }
            }
        }
    }
}

@Composable
private fun DirectionBadge(
    direction: RadarDirection,
    accent: Color,
    enlarged: Boolean = false
) {
    val icon = when (direction) {
        RadarDirection.FRONT -> Icons.Default.ArrowUpward
        RadarDirection.REAR -> Icons.Default.ArrowDownward
        RadarDirection.SIDE -> Icons.Default.SwapHoriz
        RadarDirection.UNKNOWN -> Icons.Default.GpsFixed
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = 0.20f),
        border = BorderStroke(if (enlarged) 1.5.dp else 1.dp, accent.copy(alpha = 0.65f))
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (enlarged) 14.dp else 12.dp,
                vertical = if (enlarged) 10.dp else 8.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                icon,
                contentDescription = direction.displayName,
                tint = accent,
                modifier = Modifier.size(if (enlarged) 24.dp else 18.dp)
            )
            Text(
                text = direction.shortLabel,
                style = if (enlarged) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accent
            )
        }
    }
}

@Composable
private fun SignalStrengthMeter(
    bars: Int,
    maxBars: Int,
    activeColor: Color,
    enlarged: Boolean = false
) {
    val inactiveColor = RadarTheme.colors.cardElevated
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (enlarged) 18.dp else 12.dp)
    ) {
        val gap = 6.dp.toPx()
        val totalGap = gap * (maxBars - 1)
        val barWidth = (size.width - totalGap) / maxBars
        for (i in 0 until maxBars) {
            val active = i < bars
            val barColor = when {
                !active -> inactiveColor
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
