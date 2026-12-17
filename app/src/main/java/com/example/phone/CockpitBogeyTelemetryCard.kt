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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.RadarBandMeterRenderer
import com.example.auto.TopRightAlertHudView
import com.example.state.AdapterType
import com.example.state.Bogey
import com.example.state.BogeyTelemetryStatus
import com.example.state.BsmManufacturer
import com.example.state.DetectorCapabilities
import com.example.state.DetectorSessionMode
import com.example.state.LaserJammerState
import com.example.state.PhoneAlertCardSize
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

private val LaserJammerActiveRed = Color(0xFFEF4444)
private val LaserJammerActiveRedBorder = Color(0xFFFECACA)
private val LaserJammerDisarmedAmber = Color(0xFFF59E0B)
private val LaserJammerDisarmedInk = Color(0xFF0F172A)
private val LaserJammerReceiveOnlySlate = Color(0xFF94A3B8)
private val LaserJammerReceiveOnlySlateLight = Color(0xFFCBD5E1)
private val LaserJammerReceiveOnlyDarkBg = Color(0xFF334155)
private val LaserJammerReceiveOnlyLightInk = Color(0xFF1E293B)
private val MutedAlertSlateDark = Color(0xFF94A3B8)
private val MutedAlertSlateLight = Color(0xFF64748B)
private val MutedAlertContainerDark = Color(0xFF334155)
private val MutedAlertContainerLight = Color(0xFFE2E8F0)
private val MutedAlertInkDark = Color(0xFFE2E8F0)
private val MutedAlertInkLight = Color(0xFF334155)
private val HARDWARE_LOCKOUT_MUTE_CODES: Set<Int> = setOf(3, 4, 5)

internal data class PhoneAlertCardTokens(
    val size: PhoneAlertCardSize,
    val bogeyListSpacing: Dp,
    val rowCornerRadius: Dp,
    val rowHorizontalPadding: Dp,
    val rowVerticalPadding: Dp,
    val sectionSpacing: Dp,
    val bandBadgeCornerRadius: Dp,
    val bandBadgeHorizontalPadding: Dp,
    val bandBadgeVerticalPadding: Dp,
    val bandLabelFontSize: TextUnit,
    val compactBandLabelFontSize: TextUnit,
    val frequencyFontSize: TextUnit,
    val mediumFrequencyFontSize: TextUnit,
    val compactFrequencyFontSize: TextUnit,
    val directionIconSize: Dp,
    val compactDirectionIconSize: Dp,
    val directionFontSize: TextUnit,
    val directionHorizontalPadding: Dp,
    val directionVerticalPadding: Dp,
    val signalReadoutFontSize: TextUnit,
    val signalMeterHeight: Dp,
    val signalMeterCornerRadius: Dp,
    val signalMeterGap: Dp,
    val compactSignalMeterWidth: Dp,
    val wideSignalMeterWidth: Dp,
    val detailCaptionFontSize: TextUnit,
    val laserStripHorizontalPadding: Dp,
    val laserStripVerticalPadding: Dp,
    val laserGunFontSize: TextUnit,
    val laserStatusFontSize: TextUnit,
    val liveBorderWidth: Dp,
    val jammingBorderWidth: Dp,
    val actionMinHeight: Dp
)

internal fun resolvePhoneAlertCardTokens(size: PhoneAlertCardSize): PhoneAlertCardTokens = when (size) {
    PhoneAlertCardSize.STANDARD -> PhoneAlertCardTokens(
        size = PhoneAlertCardSize.STANDARD,
        bogeyListSpacing = 10.dp,
        rowCornerRadius = 14.dp,
        rowHorizontalPadding = 12.dp,
        rowVerticalPadding = 10.dp,
        sectionSpacing = 8.dp,
        bandBadgeCornerRadius = 8.dp,
        bandBadgeHorizontalPadding = 8.dp,
        bandBadgeVerticalPadding = 3.dp,
        bandLabelFontSize = 12.sp,
        compactBandLabelFontSize = 12.sp,
        frequencyFontSize = 16.sp,
        mediumFrequencyFontSize = 16.sp,
        compactFrequencyFontSize = 16.sp,
        directionIconSize = 15.dp,
        compactDirectionIconSize = 15.dp,
        directionFontSize = 11.sp,
        directionHorizontalPadding = 8.dp,
        directionVerticalPadding = 4.dp,
        signalReadoutFontSize = 12.sp,
        signalMeterHeight = 10.dp,
        signalMeterCornerRadius = 3.dp,
        signalMeterGap = 4.dp,
        compactSignalMeterWidth = 64.dp,
        wideSignalMeterWidth = 84.dp,
        detailCaptionFontSize = 11.sp,
        laserStripHorizontalPadding = 10.dp,
        laserStripVerticalPadding = 8.dp,
        laserGunFontSize = 12.sp,
        laserStatusFontSize = 11.sp,
        liveBorderWidth = 1.5.dp,
        jammingBorderWidth = 2.dp,
        actionMinHeight = 48.dp
    )
    PhoneAlertCardSize.LARGE -> PhoneAlertCardTokens(
        size = PhoneAlertCardSize.LARGE,
        bogeyListSpacing = 12.dp,
        rowCornerRadius = 16.dp,
        rowHorizontalPadding = 14.dp,
        rowVerticalPadding = 13.dp,
        sectionSpacing = 10.dp,
        bandBadgeCornerRadius = 9.dp,
        bandBadgeHorizontalPadding = 10.dp,
        bandBadgeVerticalPadding = 4.dp,
        bandLabelFontSize = 15.sp,
        compactBandLabelFontSize = 14.sp,
        frequencyFontSize = 20.sp,
        mediumFrequencyFontSize = 19.sp,
        compactFrequencyFontSize = 18.sp,
        directionIconSize = 19.dp,
        compactDirectionIconSize = 17.dp,
        directionFontSize = 13.sp,
        directionHorizontalPadding = 10.dp,
        directionVerticalPadding = 5.dp,
        signalReadoutFontSize = 14.sp,
        signalMeterHeight = 14.dp,
        signalMeterCornerRadius = 4.dp,
        signalMeterGap = 3.dp,
        compactSignalMeterWidth = 64.dp,
        wideSignalMeterWidth = 86.dp,
        detailCaptionFontSize = 13.sp,
        laserStripHorizontalPadding = 12.dp,
        laserStripVerticalPadding = 10.dp,
        laserGunFontSize = 15.sp,
        laserStatusFontSize = 12.sp,
        liveBorderWidth = 2.dp,
        jammingBorderWidth = 2.5.dp,
        actionMinHeight = 48.dp
    )
    PhoneAlertCardSize.XL -> PhoneAlertCardTokens(
        size = PhoneAlertCardSize.XL,
        bogeyListSpacing = 14.dp,
        rowCornerRadius = 18.dp,
        rowHorizontalPadding = 14.dp,
        rowVerticalPadding = 15.dp,
        sectionSpacing = 12.dp,
        bandBadgeCornerRadius = 10.dp,
        bandBadgeHorizontalPadding = 10.dp,
        bandBadgeVerticalPadding = 5.dp,
        bandLabelFontSize = 18.sp,
        compactBandLabelFontSize = 15.sp,
        frequencyFontSize = 24.sp,
        mediumFrequencyFontSize = 22.sp,
        compactFrequencyFontSize = 20.sp,
        directionIconSize = 22.dp,
        compactDirectionIconSize = 18.dp,
        directionFontSize = 14.sp,
        directionHorizontalPadding = 10.dp,
        directionVerticalPadding = 6.dp,
        signalReadoutFontSize = 15.sp,
        signalMeterHeight = 18.dp,
        signalMeterCornerRadius = 5.dp,
        signalMeterGap = 2.5.dp,
        compactSignalMeterWidth = 64.dp,
        wideSignalMeterWidth = 88.dp,
        detailCaptionFontSize = 14.sp,
        laserStripHorizontalPadding = 12.dp,
        laserStripVerticalPadding = 10.dp,
        laserGunFontSize = 18.sp,
        laserStatusFontSize = 13.sp,
        liveBorderWidth = 2.5.dp,
        jammingBorderWidth = 3.dp,
        actionMinHeight = 48.dp
    )
}

internal fun resolveNormalizedBogeyTelemetryStatus(
    isMuted: Boolean,
    hardwareMuteCode: Int?
): BogeyTelemetryStatus = when {
    isMuted && hardwareMuteCode in HARDWARE_LOCKOUT_MUTE_CODES -> BogeyTelemetryStatus.LOCKED_OUT
    isMuted -> BogeyTelemetryStatus.MUTED
    else -> BogeyTelemetryStatus.LIVE_THREAT
}

internal fun isUnidenPhoneDetectorCapabilities(
    capabilities: DetectorCapabilities
): Boolean = TopRightAlertHudView.isUnidenDetectorCapabilities(capabilities)

internal fun shouldSuppressPhoneUnidenLaserMeterAndArrows(
    capabilities: DetectorCapabilities,
    band: RadarBand
): Boolean = TopRightAlertHudView.shouldSuppressUnidenLaserMeterAndArrows(capabilities, band)

internal fun normalizePhoneLaserGunLabel(
    laserGunName: String?,
    laserGunIdCode: Int? = null
): String = TopRightAlertHudView.normalizeLaserGunDisplayLabel(laserGunName, laserGunIdCode)

internal fun resolvePhoneLaserJammerStatusLabel(state: LaserJammerState): String =
    TopRightAlertHudView.resolveLaserJammerStatusLabel(state, compact = false)

internal fun resolvePhoneLaserJammerActionLabel(
    laserJammerConnected: Boolean,
    state: LaserJammerState,
    isMuted: Boolean = false,
    hasActiveLaserAlert: Boolean = false
): String = TopRightAlertHudView.resolveLaserJammerActionLabel(
    laserJammerConnected = laserJammerConnected,
    state = state,
    isMuted = isMuted,
    hasActiveLaserAlert = hasActiveLaserAlert
)

internal fun formatCockpitLastHitSummary(
    record: R8TelemetryRecord,
    nowMs: Long,
    supportsArrows: Boolean,
    detectorCapabilities: DetectorCapabilities
): String {
    val hit = record.alert
    val ageSec = ((nowMs - record.recordedAtMs).coerceAtLeast(0L) / 1_000L).toInt()
    val ageLabel = when {
        ageSec < 60 -> "${ageSec}s ago"
        ageSec < 3600 -> "${ageSec / 60}m ago"
        else -> "${ageSec / 3600}h ago"
    }
    if (hit.band == RadarBand.LASER) {
        val gunLabel = normalizePhoneLaserGunLabel(
            laserGunName = hit.laserGunName,
            laserGunIdCode = hit.laserGunIdCode
        )
        val detail = gunLabel.ifBlank { "904 nm" }
        val suppressDir = shouldSuppressPhoneUnidenLaserMeterAndArrows(detectorCapabilities, hit.band)
        val dirSegment = if (supportsArrows && !suppressDir && hit.direction != RadarDirection.UNKNOWN) {
            " • ${hit.direction.displayName}"
        } else {
            ""
        }
        return "${hit.band.displayName} • $detail$dirSegment • $ageLabel"
    }
    val freqText = when {
        hit.frequencyGhz != null && hit.frequencyGhz > 0.0 ->
            String.format(Locale.US, "%.3f GHz", hit.frequencyGhz)
        else -> hit.band.displayName
    }
    val dirSegment = if (supportsArrows && hit.direction != RadarDirection.UNKNOWN) {
        " • ${hit.direction.displayName}"
    } else {
        ""
    }
    return "${hit.band.displayName} $freqText$dirSegment • ${hit.signalBars}/${hit.maxBars} • $ageLabel"
}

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
    laserJammerState: LaserJammerState? = null,
    onDisarmLaserJammer: () -> Unit = { RadarAppState.disarmLaserJammer() },
    onUnmuteLaserAlert: () -> Unit = { RadarAppState.unmuteAllAndSyncHardware() },
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val isConnected = connectionState is UnidenConnectionState.Connected
    val connectedDeviceName = (connectionState as? UnidenConnectionState.Connected)?.deviceName
    val isUnidenDetector = isUnidenPhoneDetectorCapabilities(detectorCapabilities)
    val supportsArrows = detectorCapabilities.supportsArrows
    val supportsFrequency = detectorCapabilities.supportsFrequency
    val observedActiveRadarAlert by RadarAppState.activeRadarAlert.collectAsStateWithLifecycle()
    val resolvedActiveRadarAlert = activeRadarAlert ?: observedActiveRadarAlert
    val observedLaserJammerState by RadarAppState.laserJammerState.collectAsStateWithLifecycle()
    val appJammerState = laserJammerState ?: observedLaserJammerState
    val cleanNormalizedBogeys = remember(normalizedBogeys) { normalizedBogeys.filterNot { it.isJunked } }
    val cleanActiveAlert = resolvedActiveRadarAlert?.takeIf { !it.isJunked }
    val laserNormalizedBogey = remember(cleanNormalizedBogeys) {
        cleanNormalizedBogeys.firstOrNull { norm ->
            com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == RadarBand.LASER
        } ?: cleanNormalizedBogeys.firstOrNull { norm ->
            norm.laserJammerConnected ||
                norm.laserJammerState != LaserJammerState.NONE ||
                !norm.laserGunName.isNullOrBlank() ||
                norm.laserGunIdCode != null
        }
    }
    val resolvedJammerState = when {
        appJammerState != LaserJammerState.NONE -> appJammerState
        cleanActiveAlert != null && cleanActiveAlert.laserJammerState != LaserJammerState.NONE ->
            cleanActiveAlert.laserJammerState
        laserNormalizedBogey != null && laserNormalizedBogey.laserJammerState != LaserJammerState.NONE ->
            laserNormalizedBogey.laserJammerState
        else -> LaserJammerState.NONE
    }
    val resolvedJammerConnected = cleanActiveAlert?.laserJammerConnected == true ||
        laserNormalizedBogey?.laserJammerConnected == true ||
        resolvedJammerState != LaserJammerState.NONE
    val resolvedLaserGunLabel = normalizePhoneLaserGunLabel(
        laserGunName = cleanActiveAlert?.laserGunName?.takeIf { it.isNotBlank() }
            ?: laserNormalizedBogey?.laserGunName?.takeIf { it.isNotBlank() },
        laserGunIdCode = cleanActiveAlert?.laserGunIdCode ?: laserNormalizedBogey?.laserGunIdCode
    )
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

    val alertCardTokens = remember(settings.phoneAlertCardSize) {
        resolvePhoneAlertCardTokens(settings.phoneAlertCardSize)
    }

    val prioritySortedBogeys = remember(
        trackedBogeys,
        cleanNormalizedBogeys,
        cleanActiveAlert,
        isUnidenDetector,
        supportsArrows,
        supportsFrequency,
        activeGhostAlert
    ) {
        val cleanTracked = trackedBogeys.filterNot { it.isJunked }
        val cleanNormalized = cleanNormalizedBogeys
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
                } ?: if (resolvedBand == RadarBand.LASER) {
                    cleanNormalized.firstOrNull { norm ->
                        com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == RadarBand.LASER
                    }
                } else {
                    null
                }
                val matchingActiveAlert = cleanActiveAlert?.takeIf { active ->
                    val activeBand = com.example.state.resolveBandForFrequencyGhz(active.band, active.frequencyGhz)
                    if (activeBand != resolvedBand) return@takeIf false
                    val activeMhz = active.frequencyMhz ?: Bogey.normalizeGhzToMhz(active.frequencyGhz)
                    active.id == bogey.alertId ||
                        active.id == bogey.key ||
                        resolvedBand == RadarBand.LASER ||
                        (activeMhz != null && bogeyMhz != null && kotlin.math.abs(activeMhz - bogeyMhz) <= 10) ||
                        cleanTracked.size == 1
                }
                val resolvedStatus = when {
                    bogey.status != BogeyTelemetryStatus.LIVE_THREAT -> bogey.status
                    matchingNorm?.isMuted == true -> resolveNormalizedBogeyTelemetryStatus(
                        isMuted = true,
                        hardwareMuteCode = matchingNorm.hardwareMuteCode
                    )
                    matchingActiveAlert?.isMuted == true -> resolveNormalizedBogeyTelemetryStatus(
                        isMuted = true,
                        hardwareMuteCode = matchingActiveAlert.hardwareMuteCode
                    )
                    else -> bogey.status
                }
                val candidateFreqGhz = matchingNorm?.frequencyMhz?.let { Bogey.mhzToGhz(it) } ?: bogey.frequencyGhz
                val sanitizedFreqGhz = if (supportsFrequency && resolvedBand != RadarBand.LASER) {
                    com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, candidateFreqGhz)
                        ?: com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, bogey.frequencyGhz)
                } else {
                    null
                }
                val suppressUnidenLaserDir = isUnidenDetector && resolvedBand == RadarBand.LASER
                val effectiveDir = if (supportsArrows && !suppressUnidenLaserDir) {
                    matchingNorm?.direction?.takeIf { it != RadarDirection.UNKNOWN } ?: bogey.direction
                } else {
                    RadarDirection.UNKNOWN
                }
                bogey.copy(
                    band = resolvedBand,
                    frequencyGhz = sanitizedFreqGhz,
                    direction = effectiveDir,
                    signalBars = if (resolvedBand == RadarBand.LASER) 0 else bogey.signalBars,
                    status = resolvedStatus,
                    isPriority = matchingNorm?.isPriority ?: bogey.isPriority
                )
            }
            cleanNormalized.isNotEmpty() -> cleanNormalized.map { norm ->
                val resolvedBand = com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz)
                val suppressUnidenLaserDir = isUnidenDetector && resolvedBand == RadarBand.LASER
                TrackedBogey(
                    key = norm.id,
                    alertId = norm.id,
                    band = resolvedBand,
                    frequencyGhz = if (supportsFrequency && resolvedBand != RadarBand.LASER) {
                        com.example.state.sanitizeFrequencyGhzForBand(resolvedBand, Bogey.mhzToGhz(norm.frequencyMhz))
                    } else {
                        null
                    },
                    direction = if (supportsArrows && !suppressUnidenLaserDir) norm.direction else RadarDirection.UNKNOWN,
                    signalBars = if (resolvedBand == RadarBand.LASER) 0 else norm.signalStrength.coerceIn(1, 8),
                    maxBars = 8,
                    status = resolveNormalizedBogeyTelemetryStatus(
                        isMuted = norm.isMuted,
                        hardwareMuteCode = norm.hardwareMuteCode
                    ),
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
            val suppressGhostUnidenLaserDir = isUnidenDetector && ghostBand == RadarBand.LASER
            val ghostDir = if (supportsArrows && !suppressGhostUnidenLaserDir) {
                activeGhostAlert.direction
            } else {
                RadarDirection.UNKNOWN
            }
            val ghostMaxBars = activeGhostAlert.maxBars.coerceAtLeast(1)
            val ghostPeakBars = activeGhostAlert.signalBars.coerceIn(1, ghostMaxBars)
            val matchedIndex = baseBogeys.indexOfFirst { matchesGhostTailAlert(it, activeGhostAlert) }
            if (matchedIndex >= 0) {
                baseBogeys.mapIndexed { idx, existing ->
                    if (idx == matchedIndex) {
                        existing.copy(
                            band = ghostBand,
                            frequencyGhz = ghostFreqGhz ?: existing.frequencyGhz,
                            direction = if (supportsArrows && !suppressGhostUnidenLaserDir) {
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
    var optimisticDisarmedAlertKey by remember { mutableStateOf<String?>(null) }
    val activeLaserAlertKey = prioritySortedBogeys.firstOrNull { it.band == RadarBand.LASER }?.key
        ?: cleanActiveAlert?.takeIf { it.band == RadarBand.LASER }?.id
        ?: "laser_jammer_session"
    LaunchedEffect(resolvedJammerState, activeLaserAlertKey) {
        if (resolvedJammerState != LaserJammerState.JAMMING) {
            optimisticDisarmedAlertKey = null
        }
    }
    val isOptimisticallyDisarmed = resolvedJammerConnected &&
        resolvedJammerState == LaserJammerState.JAMMING &&
        optimisticDisarmedAlertKey == activeLaserAlertKey
    val displayedJammerState = if (isOptimisticallyDisarmed) {
        LaserJammerState.DISARMED
    } else {
        resolvedJammerState
    }
    val isJammerActivelyJamming = resolvedJammerConnected && displayedJammerState == LaserJammerState.JAMMING
    val handleDisarmLaserJammer: () -> Unit = {
        if (resolvedJammerConnected && displayedJammerState == LaserJammerState.JAMMING) {
            optimisticDisarmedAlertKey = activeLaserAlertKey
            onDisarmLaserJammer()
        }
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

    val hasMutedOnlyBogeys = prioritySortedBogeys.isNotEmpty() &&
        !hasLiveThreat &&
        prioritySortedBogeys.all { it.status == BogeyTelemetryStatus.MUTED }
    val mutedCardAccent = if (tc.isDark) MutedAlertSlateDark else MutedAlertSlateLight
    val targetAccent = when {
        isJammerActivelyJamming -> LaserJammerActiveRed
        hasLaserThreat -> tc.dangerAccent
        hasLiveThreat -> tc.warningAccent
        hasMutedOnlyBogeys -> mutedCardAccent
        prioritySortedBogeys.isNotEmpty() -> tc.accent
        isConnected && resolvedJammerConnected && displayedJammerState == LaserJammerState.DISARMED ->
            LaserJammerDisarmedAmber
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
            width = if (hasLiveThreat || isJammerActivelyJamming) 2.5.dp else tc.cardBorderWidth,
            color = if (hasLiveThreat || isJammerActivelyJamming) accent else tc.outline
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
                    hasMutedOnlyBogeys -> if (tc.isDark) {
                        MutedAlertContainerDark to MutedAlertInkDark
                    } else {
                        MutedAlertContainerLight to MutedAlertInkLight
                    }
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
                    val hasLaserBogeyRow = prioritySortedBogeys.any { it.band == RadarBand.LASER }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(alertCardTokens.bogeyListSpacing),
                        modifier = Modifier.testTag("cockpit_active_bogeys_list")
                    ) {
                        if (!hasLaserBogeyRow &&
                            resolvedJammerConnected &&
                            displayedJammerState != LaserJammerState.NONE
                        ) {
                            LaserJammerControlStrip(
                                laserJammerConnected = true,
                                laserJammerState = displayedJammerState,
                                laserGunLabel = resolvedLaserGunLabel,
                                isDisarmFeedbackPending = isOptimisticallyDisarmed,
                                showMuteAction = displayedJammerState == LaserJammerState.DISARMED ||
                                    displayedJammerState == LaserJammerState.RECEIVE_ONLY,
                                isAlertMuted = isMuted || activeMuteRemainingSec > 0,
                                tokens = alertCardTokens,
                                onDisarmLaserJammer = handleDisarmLaserJammer,
                                onMuteAction = { RadarAppState.sendR8Mute() },
                                onUnmuteAction = onUnmuteLaserAlert,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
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
                            val isLaserRow = bogey.band == RadarBand.LASER
                            val suppressUnidenLaserChrome = shouldSuppressPhoneUnidenLaserMeterAndArrows(
                                capabilities = detectorCapabilities,
                                band = bogey.band
                            )
                            val rowNormLaser = if (isLaserRow) {
                                cleanNormalizedBogeys.firstOrNull { norm ->
                                    com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == RadarBand.LASER &&
                                        (norm.id == bogey.key || norm.id == bogey.alertId)
                                } ?: cleanNormalizedBogeys.firstOrNull { norm ->
                                    com.example.state.resolveBandForFrequencyMhz(norm.band, norm.frequencyMhz) == RadarBand.LASER
                                } ?: laserNormalizedBogey
                            } else {
                                null
                            }
                            val activeLaserAlert = if (isLaserRow) {
                                cleanActiveAlert?.takeIf { alert ->
                                    com.example.state.resolveBandForFrequencyGhz(alert.band, alert.frequencyGhz) == RadarBand.LASER ||
                                        alert.laserJammerConnected ||
                                        alert.laserJammerState != LaserJammerState.NONE ||
                                        !alert.laserGunName.isNullOrBlank() ||
                                        alert.laserGunIdCode != null
                                }
                            } else {
                                null
                            }
                            val rowLaserGunLabel = if (isLaserRow) {
                                normalizePhoneLaserGunLabel(
                                    laserGunName = rowNormLaser?.laserGunName?.takeIf { it.isNotBlank() }
                                        ?: laserNormalizedBogey?.laserGunName?.takeIf { it.isNotBlank() }
                                        ?: activeLaserAlert?.laserGunName?.takeIf { it.isNotBlank() }
                                        ?: resolvedLaserGunLabel.takeIf { it.isNotBlank() },
                                    laserGunIdCode = rowNormLaser?.laserGunIdCode
                                        ?: laserNormalizedBogey?.laserGunIdCode
                                        ?: activeLaserAlert?.laserGunIdCode
                                )
                            } else {
                                ""
                            }
                            val rowJammerState = if (isLaserRow) {
                                when {
                                    displayedJammerState != LaserJammerState.NONE -> displayedJammerState
                                    rowNormLaser != null && rowNormLaser.laserJammerState != LaserJammerState.NONE ->
                                        rowNormLaser.laserJammerState
                                    laserNormalizedBogey != null && laserNormalizedBogey.laserJammerState != LaserJammerState.NONE ->
                                        laserNormalizedBogey.laserJammerState
                                    activeLaserAlert != null && activeLaserAlert.laserJammerState != LaserJammerState.NONE ->
                                        activeLaserAlert.laserJammerState
                                    else -> LaserJammerState.NONE
                                }
                            } else {
                                LaserJammerState.NONE
                            }
                            val rowJammerConnected = isLaserRow && (
                                resolvedJammerConnected ||
                                    rowNormLaser?.laserJammerConnected == true ||
                                    laserNormalizedBogey?.laserJammerConnected == true ||
                                    activeLaserAlert?.laserJammerConnected == true ||
                                    rowJammerState != LaserJammerState.NONE
                            )
                            val rowIsMuted = bogey.status == BogeyTelemetryStatus.MUTED ||
                                bogey.status == BogeyTelemetryStatus.LOCKED_OUT ||
                                isMuted ||
                                activeMuteRemainingSec > 0 ||
                                (isLaserRow && (
                                    rowNormLaser?.isMuted == true ||
                                        laserNormalizedBogey?.isMuted == true ||
                                        activeLaserAlert?.isMuted == true
                                    ))
                            TrackedBogeyRow(
                                bogey = bogey,
                                tokens = alertCardTokens,
                                supportsArrows = supportsArrows && !suppressUnidenLaserChrome,
                                showSignalMeter = !isLaserRow && !suppressUnidenLaserChrome,
                                activeMuteRemainingSec = if (
                                    bogey.status == BogeyTelemetryStatus.LIVE_THREAT &&
                                    rowGhostRemainingSec <= 0
                                ) {
                                    activeMuteRemainingSec
                                } else {
                                    0
                                },
                                isAlertMuted = rowIsMuted,
                                ghostTailRemainingSec = rowGhostRemainingSec,
                                suppressStaleIoBadge = suppressStaleGhostIo,
                                laserJammerConnected = rowJammerConnected,
                                laserJammerState = rowJammerState,
                                laserGunLabel = rowLaserGunLabel,
                                isDisarmFeedbackPending = isLaserRow && isOptimisticallyDisarmed,
                                onTapBogey = { onMuteBogey(bogey) },
                                onUnmuteAlert = onUnmuteLaserAlert,
                                onDisarmLaserJammer = handleDisarmLaserJammer,
                                onLockoutActive = onLockoutActive
                            )
                        }
                    }
                } else {
                    ClearTelemetryStandbyPanel(
                        isConnected = isConnected,
                        supportsArrows = supportsArrows,
                        detectorCapabilities = detectorCapabilities,
                        isMuted = isMuted || activeMuteRemainingSec > 0,
                        settings = settings,
                        automationState = automationState,
                        currentSpeedMph = currentSpeedMph,
                        lastHitRecord = lastHitRecord,
                        nowMs = nowMs,
                        laserJammerConnected = resolvedJammerConnected,
                        laserJammerState = displayedJammerState,
                        laserGunLabel = resolvedLaserGunLabel,
                        isDisarmFeedbackPending = isOptimisticallyDisarmed,
                        onDisarmLaserJammer = handleDisarmLaserJammer,
                        onMuteStandby = { RadarAppState.sendR8Mute() },
                        onUnmuteStandby = onUnmuteLaserAlert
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
    detectorCapabilities: DetectorCapabilities = RadarAppState.activeDetectorCapabilities.value,
    isMuted: Boolean = false,
    settings: RadarHudSettings,
    automationState: UnidenAutomationState,
    currentSpeedMph: Double,
    lastHitRecord: R8TelemetryRecord?,
    nowMs: Long,
    laserJammerConnected: Boolean = false,
    laserJammerState: LaserJammerState = LaserJammerState.NONE,
    laserGunLabel: String = "",
    isDisarmFeedbackPending: Boolean = false,
    onDisarmLaserJammer: () -> Unit = {},
    onMuteStandby: () -> Unit = {},
    onUnmuteStandby: () -> Unit = { RadarAppState.unmuteAllAndSyncHardware() }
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
        if (laserJammerConnected && laserJammerState != LaserJammerState.NONE) {
            LaserJammerControlStrip(
                laserJammerConnected = true,
                laserJammerState = laserJammerState,
                laserGunLabel = laserGunLabel,
                isDisarmFeedbackPending = isDisarmFeedbackPending,
                showMuteAction = laserJammerState == LaserJammerState.DISARMED ||
                    laserJammerState == LaserJammerState.RECEIVE_ONLY,
                isAlertMuted = isMuted,
                onDisarmLaserJammer = onDisarmLaserJammer,
                onMuteAction = onMuteStandby,
                onUnmuteAction = onUnmuteStandby,
                modifier = Modifier.fillMaxWidth()
            )
        }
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
                        val lastHitText = formatCockpitLastHitSummary(
                            record = lastHitRecord,
                            nowMs = nowMs,
                            supportsArrows = supportsArrows,
                            detectorCapabilities = detectorCapabilities
                        )
                        Text(
                            text = lastHitText,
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
    tokens: PhoneAlertCardTokens = resolvePhoneAlertCardTokens(PhoneAlertCardSize.STANDARD),
    supportsArrows: Boolean,
    showSignalMeter: Boolean = true,
    activeMuteRemainingSec: Int,
    isAlertMuted: Boolean = false,
    ghostTailRemainingSec: Int = 0,
    suppressStaleIoBadge: Boolean = false,
    laserJammerConnected: Boolean = false,
    laserJammerState: LaserJammerState = LaserJammerState.NONE,
    laserGunLabel: String = "",
    isDisarmFeedbackPending: Boolean = false,
    onTapBogey: () -> Unit,
    onUnmuteAlert: () -> Unit = { RadarAppState.unmuteAllAndSyncHardware() },
    onDisarmLaserJammer: () -> Unit = {},
    onLockoutActive: () -> Unit
) {
    val tc = RadarTheme.colors
    val isLive = bogey.status == BogeyTelemetryStatus.LIVE_THREAT
    val isMutedStatus = bogey.status == BogeyTelemetryStatus.MUTED
    val activeGhostSec = ghostTailRemainingSec.coerceIn(0, 10)
    val isGhostTailRow = activeGhostSec > 0
    val isLaserRow = bogey.band == RadarBand.LASER
    val effectiveShowSignalMeter = showSignalMeter && !isLaserRow
    val isLaserJamming = isLaserRow && laserJammerConnected && laserJammerState == LaserJammerState.JAMMING
    val isLaserDisarmed = isLaserRow && laserJammerConnected && laserJammerState == LaserJammerState.DISARMED
    val isLaserReceiveOnly = isLaserRow && laserJammerConnected && laserJammerState == LaserJammerState.RECEIVE_ONLY
    val showLaserContextStrip = isLaserRow
    val mutedSlate = if (tc.isDark) MutedAlertSlateDark else MutedAlertSlateLight
    val rowAccent = when {
        isLaserJamming -> LaserJammerActiveRed
        isLaserDisarmed -> LaserJammerDisarmedAmber
        isLaserReceiveOnly -> LaserJammerReceiveOnlySlate
        bogey.status == BogeyTelemetryStatus.LIVE_THREAT ->
            if (bogey.band == RadarBand.LASER || bogey.band == RadarBand.KA) {
                tc.dangerAccent
            } else {
                tc.warningAccent
            }
        bogey.status == BogeyTelemetryStatus.MUTED -> mutedSlate
        bogey.status == BogeyTelemetryStatus.LOCKED_OUT -> tc.accent
        else -> tc.successAccent
    }
    val (statusBg, statusFg) = when (bogey.status) {
        BogeyTelemetryStatus.LIVE_THREAT -> tc.dangerBg to tc.onDanger
        BogeyTelemetryStatus.MUTED -> if (tc.isDark) {
            MutedAlertContainerDark to MutedAlertInkDark
        } else {
            MutedAlertContainerLight to MutedAlertInkLight
        }
        BogeyTelemetryStatus.LOCKED_OUT -> tc.infoBg to tc.onInfo
        BogeyTelemetryStatus.BSM -> tc.card to tc.textSecondary
    }
    val canLockOut = isLive && !isGhostTailRow && (bogey.band == RadarBand.K || bogey.band == RadarBand.X)
    val rowContainerColor = when {
        isLaserJamming -> LaserJammerActiveRed.copy(alpha = if (tc.isDark) 0.14f else 0.08f)
        isLaserDisarmed -> LaserJammerDisarmedAmber.copy(alpha = if (tc.isDark) 0.10f else 0.08f)
        isMutedStatus -> if (tc.isDark) {
            MutedAlertContainerDark.copy(alpha = 0.42f)
        } else {
            MutedAlertContainerLight.copy(alpha = 0.65f)
        }
        else -> tc.cardElevated
    }
    val rowBorderWidth = when {
        isLaserJamming -> tokens.jammingBorderWidth
        isLive || isLaserDisarmed -> tokens.liveBorderWidth
        else -> 1.dp
    }
    val rowBorderColor = when {
        isLaserJamming -> LaserJammerActiveRed
        isLaserDisarmed -> LaserJammerDisarmedAmber
        isLaserReceiveOnly -> LaserJammerReceiveOnlySlate
        isMutedStatus -> mutedSlate.copy(alpha = 0.7f)
        isLive -> rowAccent.copy(alpha = 0.8f)
        else -> tc.outline
    }
    val showDirectionPill = supportsArrows && bogey.direction != RadarDirection.UNKNOWN
    val detailCaption = bogey.detailLabel?.takeIf {
        it.isNotBlank() && !it.equals(laserGunLabel, ignoreCase = true)
    }

    Surface(
        shape = RoundedCornerShape(tokens.rowCornerRadius),
        color = rowContainerColor,
        border = BorderStroke(width = rowBorderWidth, color = rowBorderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(tokens.rowCornerRadius))
            .clickable(enabled = isLive || isMutedStatus || isLaserJamming || (isLaserRow && isAlertMuted)) {
                when {
                    isLaserJamming -> onDisarmLaserJammer()
                    isMutedStatus || (isLaserRow && isAlertMuted) -> onUnmuteAlert()
                    else -> onTapBogey()
                }
            }
            .testTag("tracked_bogey_row_${bogey.key}")
    ) {
        if (tokens.size == PhoneAlertCardSize.STANDARD) {
            // Standard preset: preserve 100% pixel-identical layout structure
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

                if (showLaserContextStrip) {
                    LaserJammerControlStrip(
                        laserJammerConnected = laserJammerConnected,
                        laserJammerState = laserJammerState,
                        laserGunLabel = laserGunLabel,
                        isDisarmFeedbackPending = isDisarmFeedbackPending,
                        showMuteAction = !isLaserJamming,
                        isAlertMuted = isAlertMuted,
                        tokens = tokens,
                        onDisarmLaserJammer = onDisarmLaserJammer,
                        onMuteAction = onTapBogey,
                        onUnmuteAction = onUnmuteAlert,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Middle row: Front/Side/Rear direction arrow + signal bar readout (omitted on Laser) + badges + Lock Out
                val showMiddleBadges = bogey.isCorrelatedThreat ||
                    isGhostTailRow ||
                    (bogey.isInstantOn && !suppressStaleIoBadge) ||
                    activeMuteRemainingSec > 0
                if (showDirectionPill || effectiveShowSignalMeter || showMiddleBadges || canLockOut) {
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
                            if (showDirectionPill) {
                                BogeyDirectionPill(
                                    direction = bogey.direction,
                                    accent = rowAccent,
                                    tokens = tokens
                                )
                            }
                            if (effectiveShowSignalMeter) {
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
                            }
                            if (bogey.isCorrelatedThreat) {
                                SolidStatusBadge(
                                    text = stringResource(R.string.cockpit_confirmed_badge),
                                    containerColor = tc.dangerBg,
                                    contentColor = tc.onDanger,
                                    modifier = Modifier.testTag("cockpit_confirmed_threat_badge")
                                )
                            }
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
                }

                // Segmented signal bar meter (omitted cleanly on ALL LASER rows; preserved on all radar bands)
                if (effectiveShowSignalMeter) {
                    BogeySignalMeter(
                        bars = bogey.signalBars,
                        maxBars = bogey.maxBars,
                        activeColor = rowAccent,
                        isSuppressed = !isLive,
                        meterHeight = tokens.signalMeterHeight,
                        cornerRadius = tokens.signalMeterCornerRadius,
                        barGap = tokens.signalMeterGap
                    )
                }

                if (detailCaption != null) {
                    Text(
                        text = detailCaption,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isLive) tc.accent else tc.textMuted,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        } else {
            // Large & XL presets: discrete token scaling with responsive 2-row stacked banner on XL & tight widths
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = tokens.rowHorizontalPadding, vertical = tokens.rowVerticalPadding)
            ) {
                val useTwoRowStackedLayout = tokens.size == PhoneAlertCardSize.XL || maxWidth < 400.dp
                val isCompactWidth = maxWidth < 305.dp
                val isMediumWidth = maxWidth < 360.dp

                if (useTwoRowStackedLayout) {
                    val resolvedBandFontSize = if (isCompactWidth) {
                        tokens.compactBandLabelFontSize
                    } else {
                        tokens.bandLabelFontSize
                    }
                    val resolvedFreqFontSize = when {
                        isCompactWidth -> tokens.compactFrequencyFontSize
                        isMediumWidth -> tokens.mediumFrequencyFontSize
                        else -> tokens.frequencyFontSize
                    }
                    val resolvedArrowIconSize = if (isCompactWidth) {
                        tokens.compactDirectionIconSize
                    } else {
                        tokens.directionIconSize
                    }
                    val resolvedMeterWidth = if (isCompactWidth) {
                        tokens.compactSignalMeterWidth
                    } else {
                        tokens.wideSignalMeterWidth
                    }
                    val primaryReadoutText = if (isLaserRow) {
                        laserGunLabel.ifBlank { "904 nm" }
                    } else {
                        bogey.formattedFrequency()
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(tokens.sectionSpacing)
                    ) {
                        // Row 1 (Primary Threat): Bold Band + Full GHz frequency (or LASER + Gun ID) + Arrow + right-aligned taller meter (radar only)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 6.dp else 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 6.dp else 8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(tokens.bandBadgeCornerRadius),
                                    color = rowAccent.copy(alpha = 0.22f),
                                    border = BorderStroke(1.dp, rowAccent.copy(alpha = 0.7f))
                                ) {
                                    Text(
                                        text = bogey.band.displayName.uppercase(Locale.US),
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = resolvedBandFontSize,
                                        color = rowAccent,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(
                                            horizontal = if (isCompactWidth) 7.dp else tokens.bandBadgeHorizontalPadding,
                                            vertical = tokens.bandBadgeVerticalPadding
                                        )
                                    )
                                }
                                Text(
                                    text = primaryReadoutText,
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = resolvedFreqFontSize,
                                    color = when {
                                        isLaserJamming -> if (tc.isDark) Color.White else LaserJammerDisarmedInk
                                        isLive -> tc.textPrimary
                                        else -> tc.textSecondary
                                    },
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = if (isLaserRow && laserGunLabel.isNotBlank()) {
                                        TextOverflow.Ellipsis
                                    } else {
                                        TextOverflow.Visible
                                    },
                                    modifier = Modifier
                                        .then(
                                            if (isLaserRow) {
                                                Modifier
                                                    .weight(1f, fill = false)
                                                    .testTag(
                                                        if (laserGunLabel.isNotBlank()) {
                                                            "cockpit_laser_gun_id_label"
                                                        } else {
                                                            "cockpit_laser_jammer_title_label"
                                                        }
                                                    )
                                            } else {
                                                Modifier
                                            }
                                        )
                                )
                                if (showDirectionPill) {
                                    CompactBogeyDirectionArrow(
                                        direction = bogey.direction,
                                        accent = rowAccent,
                                        iconSize = resolvedArrowIconSize
                                    )
                                }
                            }

                            if (effectiveShowSignalMeter) {
                                Column(
                                    modifier = Modifier.width(resolvedMeterWidth),
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    BogeySignalMeter(
                                        bars = bogey.signalBars,
                                        maxBars = bogey.maxBars,
                                        activeColor = rowAccent,
                                        isSuppressed = !isLive,
                                        meterHeight = tokens.signalMeterHeight,
                                        cornerRadius = tokens.signalMeterCornerRadius,
                                        barGap = tokens.signalMeterGap
                                    )
                                    Text(
                                        text = "${bogey.signalBars}/${bogey.maxBars}",
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = if (isLive) tc.textPrimary else tc.textMuted,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        // Row 2 (Status & Action Strip): compact metadata badges on left + anchored action chip(s) on right
                        val jammerStatusText = when {
                            isLaserJamming -> stringResource(R.string.cockpit_laser_jammer_status_jamming)
                            isLaserDisarmed -> stringResource(R.string.cockpit_laser_jammer_status_disarmed)
                            isLaserReceiveOnly -> stringResource(R.string.cockpit_laser_jammer_status_receive_only)
                            else -> ""
                        }
                        val (jammerBadgeBg, jammerBadgeBorder, jammerBadgeFg) = when {
                            isLaserJamming -> Triple(LaserJammerActiveRed, LaserJammerActiveRedBorder, Color.White)
                            isLaserDisarmed -> Triple(LaserJammerDisarmedAmber, LaserJammerDisarmedAmber, LaserJammerDisarmedInk)
                            isLaserReceiveOnly -> if (tc.isDark) {
                                Triple(LaserJammerReceiveOnlyDarkBg, LaserJammerReceiveOnlySlate, LaserJammerReceiveOnlySlateLight)
                            } else {
                                Triple(LaserJammerReceiveOnlySlateLight, LaserJammerReceiveOnlySlate, LaserJammerReceiveOnlyLightInk)
                            }
                            else -> Triple(tc.cardElevated, tc.outline, tc.textSecondary)
                        }
                        val compactStatusLabel = when (bogey.status) {
                            BogeyTelemetryStatus.LIVE_THREAT -> "LIVE"
                            BogeyTelemetryStatus.MUTED -> "MUTED"
                            BogeyTelemetryStatus.LOCKED_OUT -> "LOCKOUT"
                            BogeyTelemetryStatus.BSM -> "BSM"
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isLaserRow) {
                                        Modifier.testTag("cockpit_laser_jammer_strip")
                                    } else {
                                        Modifier
                                    }
                                ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FlowWrapRow(
                                modifier = Modifier.weight(1f),
                                horizontalSpacing = 6.dp,
                                verticalSpacing = 6.dp
                            ) {
                                if (jammerStatusText.isNotEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = jammerBadgeBg,
                                        border = BorderStroke(1.dp, jammerBadgeBorder),
                                        modifier = Modifier.testTag("cockpit_laser_jammer_status_badge")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Shield,
                                                contentDescription = null,
                                                tint = jammerBadgeFg,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = jammerStatusText,
                                                fontFamily = MonoFontFamily,
                                                fontSize = tokens.laserStatusFontSize,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = jammerBadgeFg,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (!isLaserJamming) {
                                    SolidStatusBadge(
                                        text = compactStatusLabel,
                                        containerColor = statusBg,
                                        contentColor = statusFg
                                    )
                                }
                                if (bogey.isCorrelatedThreat) {
                                    SolidStatusBadge(
                                        text = stringResource(R.string.cockpit_confirmed_badge),
                                        containerColor = tc.dangerBg,
                                        contentColor = tc.onDanger,
                                        modifier = Modifier.testTag("cockpit_confirmed_threat_badge")
                                    )
                                }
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
                                if (activeMuteRemainingSec > 0 && !isMutedStatus) {
                                    SolidStatusBadge(
                                        text = "MUTED ${activeMuteRemainingSec}s",
                                        containerColor = tc.warningBg,
                                        contentColor = tc.onWarning
                                    )
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (canLockOut) {
                                    OutlinedButton(
                                        onClick = onLockoutActive,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = tokens.actionMinHeight)
                                            .testTag("lockout_active_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "Lockout",
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }

                                if (isLaserJamming) {
                                    Button(
                                        onClick = onDisarmLaserJammer,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = LaserJammerActiveRed,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = tokens.actionMinHeight)
                                            .testTag("cockpit_laser_jammer_disarm_button")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.cockpit_laser_jammer_action_disarm),
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                } else {
                                    val actionBorderColor = when {
                                        isAlertMuted -> tc.accent
                                        isLaserDisarmed -> LaserJammerDisarmedAmber
                                        isLaserReceiveOnly -> LaserJammerReceiveOnlySlate
                                        else -> tc.outline
                                    }
                                    val actionIconTint = when {
                                        isAlertMuted -> tc.accent
                                        isLaserDisarmed -> LaserJammerDisarmedAmber
                                        isLaserReceiveOnly -> LaserJammerReceiveOnlySlate
                                        else -> tc.textSecondary
                                    }
                                    OutlinedButton(
                                        onClick = if (isAlertMuted) onUnmuteAlert else onTapBogey,
                                        border = BorderStroke(1.dp, actionBorderColor),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = tokens.actionMinHeight)
                                            .testTag(
                                                if (isLaserRow) {
                                                    if (isAlertMuted) {
                                                        "cockpit_laser_jammer_unmute_button"
                                                    } else {
                                                        "cockpit_laser_jammer_mute_button"
                                                    }
                                                } else {
                                                    if (isAlertMuted) {
                                                        "cockpit_bogey_unmute_button"
                                                    } else {
                                                        "cockpit_bogey_mute_button"
                                                    }
                                                }
                                            )
                                    ) {
                                        Icon(
                                            imageVector = if (isAlertMuted) {
                                                Icons.AutoMirrored.Filled.VolumeUp
                                            } else {
                                                Icons.AutoMirrored.Filled.VolumeOff
                                            },
                                            contentDescription = if (isAlertMuted) {
                                                "Unmute alert"
                                            } else {
                                                stringResource(R.string.cockpit_laser_jammer_mute_cd)
                                            },
                                            tint = actionIconTint,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = if (isAlertMuted) {
                                                "UNMUTE"
                                            } else {
                                                stringResource(R.string.cockpit_laser_jammer_action_mute)
                                            },
                                            fontFamily = MonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (tc.isDark) Color.White else tc.textPrimary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }

                        if (isLaserRow && isDisarmFeedbackPending) {
                            Text(
                                text = stringResource(R.string.cockpit_laser_jammer_disarming_feedback),
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = LaserJammerDisarmedAmber,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("cockpit_laser_jammer_disarm_feedback")
                            )
                        }

                        if (detailCaption != null) {
                            Text(
                                text = detailCaption,
                                fontSize = tokens.detailCaptionFontSize,
                                fontWeight = FontWeight.Medium,
                                color = if (isLive) tc.accent else tc.textMuted,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    // Wide LARGE preset (>= 400dp inner width): spacious scaled single-column layout
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(tokens.sectionSpacing)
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
                                    shape = RoundedCornerShape(tokens.bandBadgeCornerRadius),
                                    color = rowAccent.copy(alpha = 0.2f),
                                    border = BorderStroke(1.dp, rowAccent.copy(alpha = 0.65f))
                                ) {
                                    Text(
                                        text = bogey.band.displayName.uppercase(Locale.US),
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = tokens.bandLabelFontSize,
                                        color = rowAccent,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(
                                            horizontal = tokens.bandBadgeHorizontalPadding,
                                            vertical = tokens.bandBadgeVerticalPadding
                                        )
                                    )
                                }
                                Text(
                                    text = bogey.formattedFrequency(),
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = tokens.frequencyFontSize,
                                    color = if (isLive) tc.textPrimary else tc.textSecondary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            SolidStatusBadge(
                                text = bogey.status.label,
                                containerColor = statusBg,
                                contentColor = statusFg
                            )
                        }

                        if (showLaserContextStrip) {
                            LaserJammerControlStrip(
                                laserJammerConnected = laserJammerConnected,
                                laserJammerState = laserJammerState,
                                laserGunLabel = laserGunLabel,
                                isDisarmFeedbackPending = isDisarmFeedbackPending,
                                showMuteAction = !isLaserJamming,
                                isAlertMuted = isAlertMuted,
                                tokens = tokens,
                                onDisarmLaserJammer = onDisarmLaserJammer,
                                onMuteAction = onTapBogey,
                                onUnmuteAction = onUnmuteAlert,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        val showMiddleBadges = bogey.isCorrelatedThreat ||
                            isGhostTailRow ||
                            (bogey.isInstantOn && !suppressStaleIoBadge) ||
                            activeMuteRemainingSec > 0
                        if (showDirectionPill || effectiveShowSignalMeter || showMiddleBadges || canLockOut) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                FlowWrapRow(
                                    modifier = Modifier.weight(1f),
                                    horizontalSpacing = 8.dp,
                                    verticalSpacing = 6.dp
                                ) {
                                    if (showDirectionPill) {
                                        BogeyDirectionPill(
                                            direction = bogey.direction,
                                            accent = rowAccent,
                                            tokens = tokens
                                        )
                                    }
                                    if (effectiveShowSignalMeter) {
                                        Text(
                                            text = "${bogey.signalBars}/${bogey.maxBars} BARS",
                                            fontFamily = MonoFontFamily,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = tokens.signalReadoutFontSize,
                                            color = if (isLive) tc.textPrimary else tc.textMuted,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(vertical = 3.dp)
                                        )
                                    }
                                    if (bogey.isCorrelatedThreat) {
                                        SolidStatusBadge(
                                            text = stringResource(R.string.cockpit_confirmed_badge),
                                            containerColor = tc.dangerBg,
                                            contentColor = tc.onDanger,
                                            modifier = Modifier.testTag("cockpit_confirmed_threat_badge")
                                        )
                                    }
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
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = tokens.actionMinHeight)
                                            .testTag("lockout_active_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Lock Out",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }

                        if (effectiveShowSignalMeter) {
                            BogeySignalMeter(
                                bars = bogey.signalBars,
                                maxBars = bogey.maxBars,
                                activeColor = rowAccent,
                                isSuppressed = !isLive,
                                meterHeight = tokens.signalMeterHeight,
                                cornerRadius = tokens.signalMeterCornerRadius,
                                barGap = tokens.signalMeterGap
                            )
                        }

                        if (detailCaption != null) {
                            Text(
                                text = detailCaption,
                                fontSize = tokens.detailCaptionFontSize,
                                fontWeight = FontWeight.Medium,
                                color = if (isLive) tc.accent else tc.textMuted,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactBogeyDirectionArrow(
    direction: RadarDirection,
    accent: Color,
    iconSize: Dp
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
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.testTag("bogey_direction_pill_${direction.name.lowercase(Locale.US)}")
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = direction.displayName,
                tint = accent,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

@Composable
private fun LaserJammerControlStrip(
    laserJammerConnected: Boolean,
    laserJammerState: LaserJammerState,
    laserGunLabel: String,
    isDisarmFeedbackPending: Boolean,
    showMuteAction: Boolean,
    isAlertMuted: Boolean = false,
    tokens: PhoneAlertCardTokens = resolvePhoneAlertCardTokens(PhoneAlertCardSize.STANDARD),
    onDisarmLaserJammer: () -> Unit,
    onMuteAction: () -> Unit,
    onUnmuteAction: () -> Unit = { RadarAppState.unmuteAllAndSyncHardware() },
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val isJamming = laserJammerConnected && laserJammerState == LaserJammerState.JAMMING
    val isDisarmed = laserJammerConnected && laserJammerState == LaserJammerState.DISARMED
    val isReceiveOnly = laserJammerConnected && laserJammerState == LaserJammerState.RECEIVE_ONLY

    val statusText = when {
        isJamming -> stringResource(R.string.cockpit_laser_jammer_status_jamming)
        isDisarmed -> stringResource(R.string.cockpit_laser_jammer_status_disarmed)
        isReceiveOnly -> stringResource(R.string.cockpit_laser_jammer_status_receive_only)
        else -> ""
    }
    val (stripBg, stripBorder) = when {
        isJamming -> LaserJammerActiveRed.copy(alpha = if (tc.isDark) 0.18f else 0.12f) to LaserJammerActiveRed
        isDisarmed -> LaserJammerDisarmedAmber.copy(alpha = if (tc.isDark) 0.15f else 0.12f) to LaserJammerDisarmedAmber
        isReceiveOnly -> (if (tc.isDark) LaserJammerReceiveOnlyDarkBg.copy(alpha = 0.55f) else LaserJammerReceiveOnlySlateLight.copy(alpha = 0.55f)) to LaserJammerReceiveOnlySlate
        else -> tc.card to tc.outline
    }
    val (badgeBg, badgeBorder, badgeFg) = when {
        isJamming -> Triple(LaserJammerActiveRed, LaserJammerActiveRedBorder, Color.White)
        isDisarmed -> Triple(LaserJammerDisarmedAmber, LaserJammerDisarmedAmber, LaserJammerDisarmedInk)
        isReceiveOnly -> if (tc.isDark) {
            Triple(LaserJammerReceiveOnlyDarkBg, LaserJammerReceiveOnlySlate, LaserJammerReceiveOnlySlateLight)
        } else {
            Triple(LaserJammerReceiveOnlySlateLight, LaserJammerReceiveOnlySlate, LaserJammerReceiveOnlyLightInk)
        }
        else -> Triple(tc.cardElevated, tc.outline, tc.textSecondary)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = stripBg,
        border = BorderStroke(width = if (isJamming) 1.5.dp else 1.dp, color = stripBorder),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = isJamming || (showMuteAction && isAlertMuted)) {
                if (isJamming) {
                    onDisarmLaserJammer()
                } else if (isAlertMuted) {
                    onUnmuteAction()
                }
            }
            .testTag("cockpit_laser_jammer_strip")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.laserStripHorizontalPadding, vertical = tokens.laserStripVerticalPadding),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (statusText.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = badgeBg,
                        border = BorderStroke(1.dp, badgeBorder),
                        modifier = Modifier.testTag("cockpit_laser_jammer_status_badge")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = badgeFg,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = statusText,
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = tokens.laserStatusFontSize),
                                fontWeight = FontWeight.ExtraBold,
                                color = badgeFg,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                val centerLabel = laserGunLabel.ifBlank {
                    when {
                        statusText.isNotEmpty() -> stringResource(R.string.cockpit_laser_jammer_label)
                        isAlertMuted -> "Alert Muted"
                        else -> "LIDAR Alert"
                    }
                }
                if (centerLabel.isNotEmpty()) {
                    Text(
                        text = centerLabel,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = tokens.laserGunFontSize),
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isJamming -> if (tc.isDark) Color.White else LaserJammerDisarmedInk
                            isReceiveOnly -> if (tc.isDark) LaserJammerReceiveOnlySlateLight else LaserJammerReceiveOnlyLightInk
                            else -> tc.textPrimary
                        },
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag(
                                if (laserGunLabel.isNotBlank()) {
                                    "cockpit_laser_gun_id_label"
                                } else {
                                    "cockpit_laser_jammer_title_label"
                                }
                            )
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }

                if (isJamming) {
                    Button(
                        onClick = onDisarmLaserJammer,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LaserJammerActiveRed,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = tokens.actionMinHeight)
                            .testTag("cockpit_laser_jammer_disarm_button")
                    ) {
                        Text(
                            text = stringResource(R.string.cockpit_laser_jammer_action_disarm),
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else if (showMuteAction) {
                    val actionButtonBorderColor = when {
                        isAlertMuted -> tc.accent
                        isDisarmed -> LaserJammerDisarmedAmber
                        isReceiveOnly -> LaserJammerReceiveOnlySlate
                        else -> tc.outline
                    }
                    val actionIconTint = when {
                        isAlertMuted -> tc.accent
                        isDisarmed -> LaserJammerDisarmedAmber
                        isReceiveOnly -> LaserJammerReceiveOnlySlate
                        else -> tc.textSecondary
                    }
                    OutlinedButton(
                        onClick = if (isAlertMuted) onUnmuteAction else onMuteAction,
                        border = BorderStroke(
                            width = 1.dp,
                            color = actionButtonBorderColor
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = tokens.actionMinHeight)
                            .testTag(
                                if (isAlertMuted) {
                                    "cockpit_laser_jammer_unmute_button"
                                } else {
                                    "cockpit_laser_jammer_mute_button"
                                }
                            )
                    ) {
                        Icon(
                            imageVector = if (isAlertMuted) {
                                Icons.AutoMirrored.Filled.VolumeUp
                            } else {
                                Icons.AutoMirrored.Filled.VolumeOff
                            },
                            contentDescription = if (isAlertMuted) {
                                "Unmute laser alert"
                            } else {
                                stringResource(R.string.cockpit_laser_jammer_mute_cd)
                            },
                            tint = actionIconTint,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = if (isAlertMuted) {
                                "UNMUTE"
                            } else {
                                stringResource(R.string.cockpit_laser_jammer_action_mute)
                            },
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (tc.isDark) Color.White else tc.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            if (isDisarmFeedbackPending) {
                Text(
                    text = stringResource(R.string.cockpit_laser_jammer_disarming_feedback),
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = LaserJammerDisarmedAmber,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("cockpit_laser_jammer_disarm_feedback")
                )
            }
        }
    }
}

@Composable
private fun BogeyDirectionPill(
    direction: RadarDirection,
    accent: Color,
    tokens: PhoneAlertCardTokens = resolvePhoneAlertCardTokens(PhoneAlertCardSize.STANDARD)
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
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.testTag("bogey_direction_pill_${direction.name.lowercase(Locale.US)}")
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = tokens.directionHorizontalPadding,
                vertical = tokens.directionVerticalPadding
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = direction.displayName,
                tint = accent,
                modifier = Modifier.size(tokens.directionIconSize)
            )
            Text(
                text = direction.displayName.uppercase(Locale.US),
                fontFamily = MonoFontFamily,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = tokens.directionFontSize),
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
    isSuppressed: Boolean,
    meterHeight: Dp = 10.dp,
    cornerRadius: Dp = 3.dp,
    barGap: Dp = 4.dp
) {
    val inactiveColor = RadarTheme.colors.card
    val safeMax = maxBars.coerceAtLeast(1)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(meterHeight)
    ) {
        val gap = barGap.toPx()
        val totalGap = gap * (safeMax - 1)
        val barWidth = ((size.width - totalGap) / safeMax).coerceAtLeast(2f)
        val radiusPx = cornerRadius.toPx()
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
                cornerRadius = CornerRadius(radiusPx, radiusPx)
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
