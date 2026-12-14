package com.example.phone

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.RadarBandMeterRenderer
import com.example.state.AdapterType
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.BsmManufacturer
import com.example.state.DetectorCapabilities
import com.example.state.DetectorSessionMode
import com.example.state.R8TelemetryRecord
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenAutomationState
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.UnidenSensitivityMode
import com.example.state.V1AnalyzerModeOption
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.uniden.BsmFilterAndModeController
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Live passenger co-pilot telemetry card consolidating radar receiver controls,
 * band segmentation, dynamic BSM filter status, last-hit summary, and real-time
 * multi-bogey frequency/arrow/meter/status rows.
 */
@Composable
internal fun ActiveBandBogeyTelemetryCard(
    connectionState: UnidenConnectionState,
    isMuted: Boolean,
    trackedBogeys: List<TrackedBogey>,
    lastHitRecord: R8TelemetryRecord?,
    automationState: UnidenAutomationState,
    settings: RadarHudSettings,
    currentSpeedMph: Double,
    activeMuteRemainingSec: Int,
    onPruneStaleBogeys: () -> Unit,
    onMuteBogey: (TrackedBogey) -> Unit,
    onLockoutActive: () -> Unit,
    onCycleR8Mode: (UnidenSensitivityMode) -> Unit,
    onOpenDevices: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    detectorSessionMode: DetectorSessionMode = DetectorSessionMode.STANDALONE_GPS,
    detectorCapabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
    v1AnalyzerMode: V1AnalyzerModeOption = RadarAppState.v1AnalyzerMode.value,
    onSelectV1AnalyzerMode: (V1AnalyzerModeOption) -> Unit = {},
    normalizedBogeys: List<Bogey> = emptyList(),
    activeRadarAlert: UnidenAlert? = null,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val isConnected = connectionState is UnidenConnectionState.Connected
    val connectedDeviceName = (connectionState as? UnidenConnectionState.Connected)?.deviceName
    val supportsArrows = detectorCapabilities.supportsArrows
    val supportsFrequency = detectorCapabilities.supportsFrequency
    val observedActiveRadarAlert by RadarAppState.activeRadarAlert.collectAsStateWithLifecycle()
    val resolvedActiveRadarAlert = activeRadarAlert ?: observedActiveRadarAlert
    val configuredGhostTailDurationSec = settings.ioKaGhostTailDurationSec.coerceIn(0, 10)
    val activeGhostAlert = resolvedActiveRadarAlert?.takeIf { alert ->
        !alert.isJunked &&
            alert.isGhostTail &&
            alert.ghostTailRemainingSec > 0 &&
            configuredGhostTailDurationSec > 0
    }
    val activeGhostRemainingSec = activeGhostAlert?.ghostTailRemainingSec?.coerceIn(1, 10) ?: 0
    val isExpiredOrDisabledGhostTail = resolvedActiveRadarAlert != null &&
        resolvedActiveRadarAlert.isGhostTail &&
        activeGhostAlert == null
    val modelName = UnidenDetectorModel.displayModelName(
        detectorCapabilities.modelName.ifBlank { "Radar Detector" },
        connectedDeviceName
    )
    val shortName = if (detectorCapabilities.adapterType == AdapterType.V1_GEN2) {
        "V1 Gen2"
    } else {
        UnidenDetectorModel.displayShortCode(
            detectorCapabilities.shortName.ifBlank { "DET" },
            connectedDeviceName
        )
    }

    val prioritySortedBogeys = remember(
        trackedBogeys,
        normalizedBogeys,
        supportsArrows,
        supportsFrequency,
        activeGhostAlert
    ) {
        val cleanTracked = trackedBogeys.filterNot { it.isJunked }
        val cleanNormalized = normalizedBogeys.filterNot { it.isJunked }
        val baseBogeys: List<TrackedBogey> = when {
            cleanTracked.isNotEmpty() -> cleanTracked.map { bogey ->
                val resolvedBand = com.example.state.resolveBandForFrequencyGhz(bogey.band, bogey.frequencyGhz)
                val bogeyMhz = Bogey.normalizeGhzToMhz(bogey.frequencyGhz)
                val matchingNorm = cleanNormalized.firstOrNull { norm ->
                    com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == resolvedBand && (
                        norm.id == bogey.key ||
                            norm.id == bogey.alertId ||
                            (norm.frequencyMhz != null && bogeyMhz != null &&
                                kotlin.math.abs(norm.frequencyMhz - bogeyMhz) <= 10)
                        )
                }
                val candidateFreqGhz = matchingNorm?.frequencyMhz?.let { Bogey.mhzToGhz(it) } ?: bogey.frequencyGhz
                val sanitizedFreqGhz = if (supportsFrequency && resolvedBand != RadarBand.LASER) {
                    com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, candidateFreqGhz)
                        ?: com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, bogey.frequencyGhz)
                } else {
                    null
                }
                val effectiveDir = if (supportsArrows) {
                    matchingNorm?.direction?.takeIf { it != RadarDirection.UNKNOWN } ?: bogey.direction
                } else {
                    RadarDirection.UNKNOWN
                }
                bogey.copy(
                    band = resolvedBand,
                    frequencyGhz = sanitizedFreqGhz,
                    direction = effectiveDir,
                    isPriority = matchingNorm?.isPriority ?: bogey.isPriority
                )
            }
            cleanNormalized.isNotEmpty() -> cleanNormalized.map { norm ->
                val resolvedBand = com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz)
                TrackedBogey(
                    key = norm.id,
                    alertId = norm.id,
                    band = resolvedBand,
                    frequencyGhz = if (supportsFrequency && resolvedBand != RadarBand.LASER) {
                        com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, Bogey.mhzToGhz(norm.frequencyMhz))
                    } else {
                        null
                    },
                    direction = if (supportsArrows) norm.direction else RadarDirection.UNKNOWN,
                    signalBars = norm.signalStrength.coerceIn(1, 8),
                    maxBars = 8,
                    status = if (norm.isMuted) BogeyTelemetryStatus.LOCKED_OUT else BogeyTelemetryStatus.LIVE_THREAT,
                    isPriority = norm.isPriority
                )
            }
            else -> emptyList()
        }

        val withGhostTail: List<TrackedBogey> = if (activeGhostAlert != null) {
            val ghostBand = com.example.state.resolveBandForFrequencyGhz(
                activeGhostAlert.band,
                activeGhostAlert.frequencyGhz
            )
            val ghostFreqGhz = if (supportsFrequency && ghostBand != RadarBand.LASER) {
                com.example.state.sanitizeFrequencyGhzForBand(ghostBand, activeGhostAlert.frequencyGhz)
            } else {
                null
            }
            val ghostDir = if (supportsArrows) activeGhostAlert.direction else RadarDirection.UNKNOWN
            val ghostMaxBars = activeGhostAlert.maxBars.coerceAtLeast(1)
            val ghostPeakBars = activeGhostAlert.signalBars.coerceIn(1, ghostMaxBars)
            val matchedIndex = baseBogeys.indexOfFirst { matchesGhostTailAlert(it, activeGhostAlert) }
            if (matchedIndex >= 0) {
                baseBogeys.mapIndexed { idx, existing ->
                    if (idx == matchedIndex) {
                        existing.copy(
                            band = ghostBand,
                            frequencyGhz = ghostFreqGhz ?: existing.frequencyGhz,
                            direction = if (supportsArrows) {
                                ghostDir.takeIf { it != RadarDirection.UNKNOWN } ?: existing.direction
                            } else {
                                RadarDirection.UNKNOWN
                            },
                            signalBars = maxOf(existing.signalBars, ghostPeakBars),
                            maxBars = maxOf(existing.maxBars, ghostMaxBars),
                            status = BogeyTelemetryStatus.LIVE_THREAT,
                            isInstantOn = true,
                            isCorrelatedThreat = existing.isCorrelatedThreat || activeGhostAlert.isCorrelatedThreat,
                            isPriority = true
                        )
                    } else {
                        existing
                    }
                }
            } else {
                baseBogeys + TrackedBogey(
                    key = "ghost_${activeGhostAlert.id}",
                    alertId = activeGhostAlert.id,
                    band = ghostBand,
                    frequencyGhz = ghostFreqGhz,
                    direction = ghostDir,
                    signalBars = ghostPeakBars,
                    maxBars = ghostMaxBars,
                    status = BogeyTelemetryStatus.LIVE_THREAT,
                    isInstantOn = true,
                    isCorrelatedThreat = activeGhostAlert.isCorrelatedThreat,
                    isPriority = true
                )
            }
        } else {
            baseBogeys
        }
        RadarBandMeterRenderer.sortBogeysByPriority(withGhostTail)
    }

    val hasLiveThreat = prioritySortedBogeys.any { it.status == BogeyTelemetryStatus.LIVE_THREAT }
    val hasLaserThreat = prioritySortedBogeys.any {
        it.status == BogeyTelemetryStatus.LIVE_THREAT && it.band == RadarBand.LASER
    }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(prioritySortedBogeys.isNotEmpty(), lastHitRecord != null) {
        while (prioritySortedBogeys.isNotEmpty() || lastHitRecord != null) {
            delay(if (prioritySortedBogeys.isNotEmpty()) 1_500L else 10_000L)
            nowMs = System.currentTimeMillis()
            if (prioritySortedBogeys.isNotEmpty()) {
                onPruneStaleBogeys()
            }
        }
    }

    val targetAccent = when {
        hasLaserThreat -> tc.dangerAccent
        hasLiveThreat -> tc.warningAccent
        prioritySortedBogeys.isNotEmpty() -> tc.accent
        isConnected -> tc.successAccent
        else -> tc.textMuted
    }
    val accent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(220),
        label = "bogeyCardAccent"
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(
            width = if (hasLiveThreat) 2.5.dp else tc.cardBorderWidth,
            color = if (hasLiveThreat) accent else tc.outline
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("cockpit_active_band_bogey_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header row: clean non-truncated title + active bogey / status pill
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
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Radar,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = stringResource(R.string.cockpit_band_bogey_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = tc.headerText
                        )
                        val receiverStatus = when (connectionState) {
                            is UnidenConnectionState.Connected ->
                                "$modelName • ${if (isMuted) "Muted" else "Armed"}"
                            is UnidenConnectionState.Connecting ->
                                "Radar Detector • Connecting…"
                            is UnidenConnectionState.PairingRequired ->
                                "Radar Detector • Pairing Required"
                            is UnidenConnectionState.Scanning ->
                                "Radar Detector • Scanning…"
                            is UnidenConnectionState.Error ->
                                "Radar Detector • ${connectionState.message}"
                            UnidenConnectionState.Disconnected ->
                                if (detectorSessionMode == DetectorSessionMode.STANDALONE_GPS) {
                                    "No Detector • GPS Only"
                                } else {
                                    "RADAR • Standby"
                                }
                        }
                        Text(
                            text = receiverStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isConnected) tc.successAccent else tc.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                val headerBadge = when {
                    prioritySortedBogeys.isNotEmpty() ->
                        if (prioritySortedBogeys.size == 1) "1 BOGEY" else "${prioritySortedBogeys.size} BOGEYS"
                    isConnected && isMuted -> "MUTED"
                    isConnected -> "CLEAR"
                    connectionState is UnidenConnectionState.Scanning -> "SCANNING"
                    detectorSessionMode == DetectorSessionMode.STANDALONE_GPS -> "GPS ONLY"
                    else -> "STANDBY"
                }
                val (badgeBg, badgeFg) = when {
                    hasLiveThreat -> tc.dangerBg to tc.onDanger
                    prioritySortedBogeys.isNotEmpty() -> tc.accentContainer to tc.onAccentContainer
                    isConnected && isMuted -> tc.warningBg to tc.onWarning
                    isConnected -> tc.successBg to tc.onSuccess
                    else -> tc.cardElevated to tc.textSecondary
                }
                SolidStatusBadge(
                    text = headerBadge,
                    containerColor = badgeBg,
                    contentColor = badgeFg
                )
            }

            // Consolidated detector quick controls row (no truncation, >= 48dp touch targets)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val nextMode = when (automationState.activeMode) {
                    UnidenSensitivityMode.AUTO -> UnidenSensitivityMode.HIGHWAY
                    UnidenSensitivityMode.HIGHWAY -> UnidenSensitivityMode.CITY
                    UnidenSensitivityMode.CITY -> UnidenSensitivityMode.AUTO
                    UnidenSensitivityMode.ADVANCED -> UnidenSensitivityMode.AUTO
                }
                if (detectorCapabilities.adapterType == AdapterType.UNIDEN) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tc.accentContainer,
                        border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onCycleR8Mode(nextMode) }
                            .testTag("r8_sensitivity_mode_chip")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${if (isConnected) shortName else "RADAR"} ${automationState.activeMode.shortCode}",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = tc.onAccentContainer,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                if (!isConnected) {
                    OutlinedButton(
                        onClick = onOpenDevices,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("setup_r8_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BluetoothConnected,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Pair / Link",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (settings.diagnosticsUnlocked) {
                    Spacer(modifier = Modifier.weight(1f))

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
            }

            if (detectorCapabilities.adapterType == AdapterType.V1_GEN2) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cockpit_v1_analyzer_mode_row"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    V1AnalyzerModeOption.entries.forEach { mode ->
                        val selected = v1AnalyzerMode == mode
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tc.accentContainer else tc.cardElevated,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) tc.accent else tc.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectV1AnalyzerMode(mode) }
                                .testTag("cockpit_v1_mode_chip_${mode.name.lowercase()}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) tc.onAccentContainer else tc.textSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = tc.divider)

            AnimatedContent(
                targetState = prioritySortedBogeys.isNotEmpty(),
                label = "bogeyTelemetryBodyTransition"
            ) { hasActiveBogeys ->
                if (hasActiveBogeys) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.testTag("cockpit_active_bogeys_list")
                    ) {
                        prioritySortedBogeys.forEach { bogey ->
                            val rowGhostRemainingSec = if (
                                activeGhostAlert != null &&
                                matchesGhostTailAlert(bogey, activeGhostAlert)
                            ) {
                                activeGhostRemainingSec
                            } else {
                                0
                            }
                            val suppressStaleGhostIo = isExpiredOrDisabledGhostTail &&
                                resolvedActiveRadarAlert != null &&
                                matchesGhostTailAlert(bogey, resolvedActiveRadarAlert)
                            TrackedBogeyRow(
                                bogey = bogey,
                                supportsArrows = supportsArrows,
                                activeMuteRemainingSec = if (
                                    bogey.status == BogeyTelemetryStatus.LIVE_THREAT &&
                                    rowGhostRemainingSec <= 0
                                ) {
                                    activeMuteRemainingSec
                                } else {
                                    0
                                },
                                ghostTailRemainingSec = rowGhostRemainingSec,
                                suppressStaleIoBadge = suppressStaleGhostIo,
                                onTapBogey = { onMuteBogey(bogey) },
                                onLockoutActive = onLockoutActive
                            )
                        }
                    }
                } else {
                    ClearTelemetryStandbyPanel(
                        isConnected = isConnected,
                        supportsArrows = supportsArrows,
                        settings = settings,
                        automationState = automationState,
                        currentSpeedMph = currentSpeedMph,
                        lastHitRecord = lastHitRecord,
                        nowMs = nowMs
                    )
                }
            }
        }
    }
}

@Composable
private fun ClearTelemetryStandbyPanel(
    isConnected: Boolean,
    supportsArrows: Boolean,
    settings: RadarHudSettings,
    automationState: UnidenAutomationState,
    currentSpeedMph: Double,
    lastHitRecord: R8TelemetryRecord?,
    nowMs: Long
) {
    val tc = RadarTheme.colors
    val baseThreshold = settings.bsmSuppressionThreshold.coerceIn(1, 8)
    val crawlBoostActive = BsmFilterAndModeController.isCrawlBoostActive(currentSpeedMph)
    val effectiveThreshold = BsmFilterAndModeController.effectiveSuppressionThreshold(
        baseThreshold = baseThreshold,
        speedMph = currentSpeedMph
    )
    val enabledOems = settings.enabledBsmManufacturers.size
    val totalOems = BsmManufacturer.entries.size

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag("cockpit_clear_telemetry_panel")
    ) {
        // 1. Active Band Segmentation
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.cockpit_band_seg_label),
                style = MaterialTheme.typography.labelSmall,
                color = tc.textMuted
            )
            val bands = listOf(
                Triple("X", !settings.bsmFilterEnabled || automationState.activeMode != UnidenSensitivityMode.CITY, "X-Band"),
                Triple("K", true, "K-Band"),
                Triple("Ka", true, "Ka-Band"),
                Triple("LSR", true, "Laser"),
                Triple("MRCD", true, "MRCD"),
                Triple("POP", true, "POP")
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                bands.forEach { (shortLabel, segmentArmed, _) ->
                    val armed = isConnected && segmentArmed
                    val pillAccent = when {
                        !isConnected -> tc.textMuted
                        shortLabel == "Ka" || shortLabel == "LSR" -> tc.accent
                        armed -> tc.successAccent
                        else -> tc.textMuted
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (armed) pillAccent.copy(alpha = 0.14f) else tc.cardElevated,
                        border = BorderStroke(
                            1.dp,
                            if (armed) pillAccent.copy(alpha = 0.55f) else tc.outline
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(if (armed) pillAccent else tc.textMuted.copy(alpha = 0.5f))
                            )
                            Text(
                                text = shortLabel,
                                fontFamily = MonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (armed) tc.textPrimary else tc.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // 2. BSM Filter Status
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = tc.cardElevated,
            border = BorderStroke(1.dp, tc.outline.copy(alpha = 0.8f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cockpit_bsm_status_strip")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FilterAlt,
                        contentDescription = null,
                        tint = if (settings.bsmFilterEnabled) tc.accent else tc.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.cockpit_bsm_status_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = tc.textMuted
                        )
                        val bsmSummary = if (!settings.bsmFilterEnabled) {
                            "Disabled • Raw K-band passthrough"
                        } else if (crawlBoostActive && effectiveThreshold > baseThreshold) {
                            "Lvl $baseThreshold→$effectiveThreshold (+3 Crawl) • $enabledOems/$totalOems OEMs"
                        } else {
                            "Lvl $baseThreshold/8 • $enabledOems/$totalOems OEMs"
                        }
                        Text(
                            text = bsmSummary,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (settings.bsmFilterEnabled) tc.textPrimary else tc.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                SolidStatusBadge(
                    text = if (!settings.bsmFilterEnabled) {
                        "OFF"
                    } else if (automationState.bsmFilteredCount > 0) {
                        "${automationState.bsmFilteredCount} FLT"
                    } else {
                        "ACTIVE"
                    },
                    containerColor = if (settings.bsmFilterEnabled) tc.successBg else tc.card,
                    contentColor = if (settings.bsmFilterEnabled) tc.onSuccess else tc.textMuted
                )
            }
        }

        // 3. Last-Hit Summary
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = tc.cardElevated,
            border = BorderStroke(1.dp, tc.outline.copy(alpha = 0.8f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cockpit_last_hit_strip")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = null,
                    tint = if (lastHitRecord != null) tc.warningAccent else tc.textMuted,
                    modifier = Modifier.size(18.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.cockpit_last_hit_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = tc.textMuted
                    )
                    if (lastHitRecord != null) {
                        val hit = lastHitRecord.alert
                        val freqText = when {
                            hit.band == RadarBand.LASER -> "904 nm"
                            hit.frequencyGhz != null && hit.frequencyGhz > 0.0 ->
                                String.format(Locale.US, "%.3f GHz", hit.frequencyGhz)
                            else -> hit.band.displayName
                        }
                        val ageSec = ((nowMs - lastHitRecord.recordedAtMs).coerceAtLeast(0L) / 1_000L).toInt()
                        val ageLabel = when {
                            ageSec < 60 -> "${ageSec}s ago"
                            ageSec < 3600 -> "${ageSec / 60}m ago"
                            else -> "${ageSec / 3600}h ago"
                        }
                        val dirSegment = if (supportsArrows && hit.direction != RadarDirection.UNKNOWN) {
                            " • ${hit.direction.displayName}"
                        } else {
                            ""
                        }
                        Text(
                            text = "${hit.band.displayName} $freqText$dirSegment • ${hit.signalBars}/${hit.maxBars} • $ageLabel",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            color = tc.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.cockpit_no_recent_hit),
                            style = MaterialTheme.typography.bodySmall,
                            color = tc.textSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackedBogeyRow(
    bogey: TrackedBogey,
    supportsArrows: Boolean,
    activeMuteRemainingSec: Int,
    ghostTailRemainingSec: Int = 0,
    suppressStaleIoBadge: Boolean = false,
    onTapBogey: () -> Unit,
    onLockoutActive: () -> Unit
) {
    val tc = RadarTheme.colors
    val isLive = bogey.status == BogeyTelemetryStatus.LIVE_THREAT
    val activeGhostSec = ghostTailRemainingSec.coerceIn(0, 10)
    val isGhostTailRow = activeGhostSec > 0
    val rowAccent = when (bogey.status) {
        BogeyTelemetryStatus.LIVE_THREAT -> if (bogey.band == RadarBand.LASER || bogey.band == RadarBand.KA) {
            tc.dangerAccent
        } else {
            tc.warningAccent
        }
        BogeyTelemetryStatus.LOCKED_OUT -> tc.accent
        BogeyTelemetryStatus.BSM -> tc.successAccent
    }
    val (statusBg, statusFg) = when (bogey.status) {
        BogeyTelemetryStatus.LIVE_THREAT -> tc.dangerBg to tc.onDanger
        BogeyTelemetryStatus.LOCKED_OUT -> tc.infoBg to tc.onInfo
        BogeyTelemetryStatus.BSM -> tc.card to tc.textSecondary
    }
    val canLockOut = isLive && !isGhostTailRow && (bogey.band == RadarBand.K || bogey.band == RadarBand.X)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = tc.cardElevated,
        border = BorderStroke(
            width = if (isLive) 1.5.dp else 1.dp,
            color = if (isLive) rowAccent.copy(alpha = 0.8f) else tc.outline
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = isLive, onClick = onTapBogey)
            .testTag("tracked_bogey_row_${bogey.key}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top row: Band + exact GHz frequency + Status Badge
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
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = rowAccent.copy(alpha = 0.2f),
                        border = BorderStroke(1.dp, rowAccent.copy(alpha = 0.65f))
                    ) {
                        Text(
                            text = bogey.band.displayName.uppercase(Locale.US),
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.ExtraBold,
                            style = MaterialTheme.typography.labelMedium,
                            color = rowAccent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Text(
                        text = bogey.formattedFrequency(),
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 16.sp,
                        color = if (isLive) tc.textPrimary else tc.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                SolidStatusBadge(
                    text = bogey.status.label,
                    containerColor = statusBg,
                    contentColor = statusFg
                )
            }

            // Middle row: Front/Side/Rear direction arrow (when supportsArrows) + signal bar readout + optional I/O or Lock Out
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowWrapRow(
                    modifier = Modifier.weight(1f),
                    horizontalSpacing = 6.dp,
                    verticalSpacing = 6.dp
                ) {
                    if (supportsArrows && bogey.direction != RadarDirection.UNKNOWN) {
                        BogeyDirectionPill(direction = bogey.direction, accent = rowAccent)
                    }
                    Text(
                        text = "${bogey.signalBars}/${bogey.maxBars} BARS",
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isLive) tc.textPrimary else tc.textMuted,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(vertical = 3.dp)
                    )
                    if (isGhostTailRow) {
                        SolidStatusBadge(
                            text = "IO HIT • ${activeGhostSec}s",
                            containerColor = tc.dangerBg,
                            contentColor = tc.onDanger,
                            modifier = Modifier.testTag("cockpit_io_hit_ghost_tail_badge")
                        )
                    } else if (bogey.isInstantOn && !suppressStaleIoBadge) {
                        SolidStatusBadge(
                            text = "I/O",
                            containerColor = tc.dangerBg,
                            contentColor = tc.onDanger,
                            modifier = Modifier.testTag("cockpit_io_hit_badge")
                        )
                    }
                    if (activeMuteRemainingSec > 0) {
                        SolidStatusBadge(
                            text = "MUTED ${activeMuteRemainingSec}s",
                            containerColor = tc.warningBg,
                            contentColor = tc.onWarning
                        )
                    }
                }

                if (canLockOut) {
                    OutlinedButton(
                        onClick = onLockoutActive,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("lockout_active_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Lock Out",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Segmented signal bar meter
            BogeySignalMeter(
                bars = bogey.signalBars,
                maxBars = bogey.maxBars,
                activeColor = rowAccent,
                isSuppressed = !isLive
            )

            // Optional detail caption (gun family, BSM OEM, or lockout zone)
            if (!bogey.detailLabel.isNullOrBlank()) {
                Text(
                    text = bogey.detailLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isLive) tc.accent else tc.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BogeyDirectionPill(
    direction: RadarDirection,
    accent: Color
) {
    val icon = when (direction) {
        RadarDirection.FRONT -> Icons.Default.ArrowUpward
        RadarDirection.REAR -> Icons.Default.ArrowDownward
        RadarDirection.SIDE -> Icons.Default.SwapHoriz
        RadarDirection.UNKNOWN -> Icons.Default.GpsFixed
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = accent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = direction.displayName,
                tint = accent,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = direction.displayName.uppercase(Locale.US),
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun BogeySignalMeter(
    bars: Int,
    maxBars: Int,
    activeColor: Color,
    isSuppressed: Boolean
) {
    val inactiveColor = RadarTheme.colors.card
    val safeMax = maxBars.coerceAtLeast(1)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
    ) {
        val gap = 4.dp.toPx()
        val totalGap = gap * (safeMax - 1)
        val barWidth = ((size.width - totalGap) / safeMax).coerceAtLeast(2f)
        for (i in 0 until safeMax) {
            val active = i < bars
            val barColor = when {
                !active -> inactiveColor
                isSuppressed -> activeColor.copy(alpha = 0.65f)
                i >= safeMax - 2 -> LaserCrimson
                i >= safeMax / 2 -> RadarAmber
                else -> activeColor
            }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x = i * (barWidth + gap), y = 0f),
                size = Size(width = barWidth, height = size.height),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )
        }
    }
}

private fun matchesGhostTailAlert(bogey: TrackedBogey, ghost: UnidenAlert): Boolean {
    val ghostBand = com.example.state.resolveBandForFrequencyGhz(ghost.band, ghost.frequencyGhz)
    val bogeyBand = com.example.state.resolveBandForFrequencyGhz(bogey.band, bogey.frequencyGhz)
    if (bogeyBand != ghostBand) return false
    if (bogey.alertId == ghost.id || bogey.key == ghost.id || bogey.key == "ghost_${ghost.id}") {
        return true
    }
    val bogeyMhz = Bogey.normalizeGhzToMhz(bogey.frequencyGhz)
    val ghostMhz = ghost.frequencyMhz ?: Bogey.normalizeGhzToMhz(ghost.frequencyGhz)
    return bogeyMhz != null && ghostMhz != null && kotlin.math.abs(bogeyMhz - ghostMhz) <= 10
}
