package com.example.phone

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.service.VehicleProfileMonitor
import com.example.state.AaDisplayShapeClass
import com.example.state.AaDisplayShapeOverride
import com.example.state.AaRightControlsLayout
import com.example.state.AaSessionBarMode
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.EvEfficiencyUnit
import com.example.state.EvRangeEstimator
import com.example.state.EvVehicleConfig
import com.example.state.HomeGarageParkingOrientation
import com.example.state.MustangBodyStyle
import com.example.state.MysteryAnimationFrame
import com.example.state.PairedBtDevice
import com.example.state.RadarAppState
import com.example.state.ReactiveAvatarEffectsState
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.ui.theme.RadarTheme
import com.example.uniden.BinderSafeClipboard
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val FORGET_HOLD_DURATION_MS = 1_500L
private const val FORGET_TICK_MS = 20L
private const val EV_KM_PER_MILE = 1.609344
private const val EV_MIN_USABLE_KWH = 10.0
private const val EV_MAX_USABLE_KWH = 250.0
private val EvAmberAlertColor = Color(0xFFF59E0B)
private val EvRedAlertColor = Color(0xFFEF4444)

internal const val EDITOR_SECTION_COLOR_FINISH = "color_finish"
internal const val EDITOR_SECTION_STRIPES = "stripes"
internal const val EDITOR_SECTION_VEHICLE_MODEL = "vehicle_model"
internal const val EDITOR_SECTION_ROOF_TRIM_CABIN = "roof_trim_cabin"
internal const val EDITOR_SECTION_REACTIVE_EFFECTS = "reactive_effects"
internal const val EDITOR_SECTION_EV_TELEMETRY = "ev_telemetry"
internal const val EDITOR_SECTION_MAP_SCALE_STORAGE = "map_scale_storage"
internal const val EDITOR_SECTION_AA_DISPLAY_TRIMS = "aa_display_trims"
private const val AA_DRAFT_DEBOUNCE_MS = 400L

/**
 * High-contrast dark asphalt inner road backdrop used inside the theme-framed vehicle preview
 * medallion so white, silver, and blue cars as well as headlight beams remain crisp across all themes.
 */
private val PreviewInnerAsphaltBackdrop = Color(0xFF0A0E17)

/**
 * Formats a concise, readable vehicle-card detector line so narrow cover screens (< 400 dp)
 * display the bound detector name (e.g. `"Detector: Uniden R8w"`) without truncating on the prefix.
 */
internal fun formatGarageDetectorSummary(lastDetectorUsed: String?): String {
    val normalized = lastDetectorUsed?.trim()?.takeIf { it.isNotEmpty() }
    return if (normalized != null) {
        "Detector: $normalized"
    } else {
        "Detector: None"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GarageVehicleCard(
    profile: VehicleProfile,
    isExpanded: Boolean,
    isActiveVehicle: Boolean,
    isLiveConnected: Boolean,
    isFirstInSection: Boolean,
    isLastInSection: Boolean,
    editsLocked: Boolean = false,
    connectedIdentity: VehicleIdentity?,
    ambientWeather: AmbientWeatherSnapshot?,
    pairedDevices: List<PairedBtDevice>,
    hasBluetoothPermission: Boolean,
    onToggleExpand: () -> Unit,
    onSwitchActive: () -> Unit = {},
    onRequestPassengerUnlock: () -> Unit = {},
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onSaveProfile: (VehicleProfile) -> Unit,
    onSetGaragePin: (Boolean) -> Unit,
    onForgetVehicle: () -> Unit,
    onRefreshPairedDevices: () -> Unit,
    isSelectedInMasterPane: Boolean = false,
    allowInlineExpand: Boolean = true,
    useMetricUnits: Boolean = false,
    carHardwareIsElectric: Boolean? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val appearance = remember(profile) { profile.toAvatarAppearance() }
    val convertibleTopDown = appearance.isConvertibleTopDown(ambientWeather)
    val guestDaysLeft = remember(profile.isRentalGuest, profile.lastConnectedAtMs) {
        profile.guestDaysRemaining()
    }

    val miniAvatarRawBitmap = remember(appearance, convertibleTopDown) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 112,
            headlightsOn = true,
            model = appearance.model,
            paintColor = appearance.effectivePaintColor,
            stripeStyle = appearance.effectiveStripeStyle,
            isDeadReckoning = false,
            appearance = appearance,
            convertibleTopDown = convertibleTopDown,
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC,
            compactMode = true
        )
    }
    val miniAvatarBitmap = remember(miniAvatarRawBitmap) {
        miniAvatarRawBitmap.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    val isHighlighted = (allowInlineExpand && isExpanded) || isSelectedInMasterPane
    val cardBorderColor = when {
        isHighlighted -> colors.accent
        isLiveConnected -> colors.successAccent.copy(alpha = 0.7f)
        else -> colors.outline
    }
    val cardContainerColor = if (isSelectedInMasterPane) {
        colors.accentContainer.copy(alpha = 0.24f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = cardContainerColor,
        border = BorderStroke(
            width = if (colors.isBanditMode) colors.cardBorderWidth else if (isHighlighted) 1.5.dp else 1.dp,
            color = cardBorderColor
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("garage_vehicle_card_${profile.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Collapsed header row: body tap expands/collapses; trailing up/down buttons are isolated
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isCompactCardWidth = isCompactSlabCoverWidth(maxWidth.value.toInt() + 32)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val expandCd = if (allowInlineExpand && isExpanded) {
                        stringResource(R.string.garage_collapse_cd, profile.displayName)
                    } else {
                        stringResource(R.string.garage_expand_cd, profile.displayName)
                    }

                    // Tappable card body (separate from step buttons & Switch Active pill)
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) {
                                if (editsLocked && allowInlineExpand) {
                                    onRequestPassengerUnlock()
                                } else {
                                    onToggleExpand()
                                }
                            }
                            .semantics { contentDescription = expandCd }
                            .padding(vertical = 4.dp, horizontal = 2.dp)
                            .testTag("garage_vehicle_body_${profile.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isCompactCardWidth) 8.dp else 12.dp)
                    ) {
                    // Theme-aware compact mini-avatar medallion with high-contrast inner asphalt well
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isHighlighted) colors.accent.copy(alpha = 0.75f) else colors.outline
                        ),
                        modifier = Modifier.size(54.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(2.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(PreviewInnerAsphaltBackdrop),
                            contentAlignment = Alignment.Center
                        ) {
                            if (miniAvatarBitmap != null && !miniAvatarRawBitmap.isRecycled) {
                                Image(
                                    bitmap = miniAvatarBitmap,
                                    contentDescription = null,
                                    modifier = Modifier.size(48.dp)
                                )
                            }
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = profile.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary,
                                maxLines = 2,
                                softWrap = true,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("garage_vehicle_name_${profile.id}")
                            )
                            Icon(
                                imageVector = when {
                                    !allowInlineExpand -> Icons.Default.ChevronRight
                                    isExpanded -> Icons.Default.ExpandLess
                                    else -> Icons.Default.ExpandMore
                                },
                                contentDescription = null,
                                tint = if (isSelectedInMasterPane) colors.accent else colors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Garage/Guest badge + Live/Active + Guest days remaining
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val isGuest = profile.isRentalGuest
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (isGuest) {
                                    colors.accent.copy(alpha = 0.16f)
                                } else {
                                    colors.accentContainer
                                },
                                modifier = Modifier.testTag("garage_vehicle_badge_${profile.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isGuest) Icons.Default.Schedule else Icons.Default.PushPin,
                                        contentDescription = null,
                                        tint = if (isGuest) colors.accent else colors.onAccentContainer,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Text(
                                        text = stringResource(
                                            if (isGuest) R.string.garage_guest_badge_label else R.string.garage_badge_label
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isGuest) colors.accent else colors.onAccentContainer
                                    )
                                }
                            }

                            if (isGuest && guestDaysLeft != null) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.cardElevated
                                ) {
                                    Text(
                                        text = stringResource(R.string.garage_guest_days_left, guestDaysLeft),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            if (isLiveConnected || isActiveVehicle) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (isLiveConnected) {
                                        colors.successBg.copy(alpha = 0.28f)
                                    } else {
                                        colors.cardElevated
                                    }
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (isLiveConnected) R.string.garage_live_badge_label else R.string.garage_active_badge_label
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isLiveConnected) colors.successAccent else colors.textSecondary,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }

                        // Concise detector line + always-open profile switch button
                        val detectorSummaryText = formatGarageDetectorSummary(profile.lastDetectorUsed)
                        if (isCompactCardWidth) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Radar,
                                        contentDescription = null,
                                        tint = colors.textMuted,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = detectorSummaryText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("garage_vehicle_detector_${profile.id}")
                                    )
                                }

                                if (!isActiveVehicle) {
                                    val switchCd = stringResource(R.string.garage_switch_active_cd, profile.displayName)
                                    Surface(
                                        onClick = onSwitchActive,
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.accent.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = switchCd }
                                            .testTag("garage_switch_active_${profile.id}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.garage_switch_active_label),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = colors.accent,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Radar,
                                        contentDescription = null,
                                        tint = colors.textMuted,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = detectorSummaryText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("garage_vehicle_detector_${profile.id}")
                                    )
                                }

                                if (!isActiveVehicle) {
                                    val switchCd = stringResource(R.string.garage_switch_active_cd, profile.displayName)
                                    Surface(
                                        onClick = onSwitchActive,
                                        shape = RoundedCornerShape(10.dp),
                                        color = colors.accent.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = switchCd }
                                            .testTag("garage_switch_active_${profile.id}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.garage_switch_active_label),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = colors.accent,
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

                // Isolated Up / Down step reorder buttons (no drag-and-drop; separate 48dp targets)
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    val moveUpCd = stringResource(R.string.garage_move_up_cd, profile.displayName)
                    val moveDownCd = stringResource(R.string.garage_move_down_cd, profile.displayName)
                    val upDisabled = isFirstInSection || editsLocked
                    val downDisabled = isLastInSection || editsLocked
                    IconButton(
                        onClick = {
                            if (editsLocked) onRequestPassengerUnlock() else onMoveUp()
                        },
                        enabled = !upDisabled,
                        modifier = Modifier
                            .size(48.dp)
                            .alpha(if (upDisabled) 0.32f else 1f)
                            .semantics { contentDescription = moveUpCd }
                            .testTag("garage_move_up_${profile.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = null,
                            tint = if (upDisabled) colors.textMuted else colors.textPrimary
                        )
                    }
                    IconButton(
                        onClick = {
                            if (editsLocked) onRequestPassengerUnlock() else onMoveDown()
                        },
                        enabled = !downDisabled,
                        modifier = Modifier
                            .size(48.dp)
                            .alpha(if (downDisabled) 0.32f else 1f)
                            .semantics { contentDescription = moveDownCd }
                            .testTag("garage_move_down_${profile.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            tint = if (downDisabled) colors.textMuted else colors.textPrimary
                        )
                    }
                }
            }
            }

            // Single-car expanded editing studio (compact inline mode only; hidden while motion-locked)
            if (allowInlineExpand) {
                AnimatedVisibility(visible = isExpanded && !editsLocked) {
                    GarageVehicleExpandedEditor(
                        profile = profile,
                        appearance = appearance,
                        convertibleTopDown = convertibleTopDown,
                        isActiveVehicle = isActiveVehicle,
                        connectedIdentity = connectedIdentity,
                        ambientWeather = ambientWeather,
                        pairedDevices = pairedDevices,
                        hasBluetoothPermission = hasBluetoothPermission,
                        onSaveProfile = onSaveProfile,
                        onSetGaragePin = onSetGaragePin,
                        onForgetVehicle = onForgetVehicle,
                        onRefreshPairedDevices = onRefreshPairedDevices,
                        useMetricUnits = useMetricUnits,
                        carHardwareIsElectric = carHardwareIsElectric,
                        editsLocked = editsLocked
                    )
                }
            }
        }
    }
}

/**
 * Multi-open collapsible vehicle customization editor used both inline on folded (`< 600dp`)
 * screens and inside the right-hand master-detail pane on unfolded (`>= 600dp`) screens.
 *
 * When [scrollableSectionsState] is provided (unfolded right pane), the theme-aware Live Car
 * Preview card stays pinned at the top of the editor column while the collapsible customization
 * sections scroll smoothly beneath it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GarageVehicleExpandedEditor(
    profile: VehicleProfile,
    appearance: VehicleAvatarAppearance,
    convertibleTopDown: Boolean,
    isActiveVehicle: Boolean,
    connectedIdentity: VehicleIdentity?,
    ambientWeather: AmbientWeatherSnapshot?,
    pairedDevices: List<PairedBtDevice>,
    hasBluetoothPermission: Boolean,
    onSaveProfile: (VehicleProfile) -> Unit,
    onSetGaragePin: (Boolean) -> Unit,
    onForgetVehicle: () -> Unit,
    onRefreshPairedDevices: () -> Unit,
    showTopDivider: Boolean = true,
    scrollableSectionsState: ScrollState? = null,
    useMetricUnits: Boolean = false,
    carHardwareIsElectric: Boolean? = null,
    editsLocked: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val context = LocalContext.current
    val aaViewportSnapshot by RadarAppState.aaViewportDiagnostics.collectAsState()
    val vehicleProfilesMap by RadarAppState.vehicleProfiles.collectAsState()
    val latestProfile by rememberUpdatedState(profile)
    val latestOnSaveProfile by rememberUpdatedState(onSaveProfile)
    val profileForCurrentIdState = remember(profile.id) { mutableStateOf(profile) }.apply {
        value = profile
    }

    val incomingAaConfig = remember(
        profile.id,
        profile.aaDisplayShapeOverride,
        profile.aaSessionBarMode,
        profile.aaRightControlsLayout,
        profile.aaTopTrimDp,
        profile.aaLeftTrimDp,
        profile.aaRightTrimDp,
        profile.aaBottomTrimDp,
        profile.aaDialogOffsetXDp,
        profile.aaDialogOffsetYDp,
        profile.aaAutoWingConfirmed,
        profile.aaCarVerticalAnchorPct
    ) {
        profile.toAaDisplayConfig()
    }
    var aaDraft by remember(profile.id) { mutableStateOf(profile.toAaDisplayConfig()) }
    var hasPendingAaDraftCommit by remember(profile.id) { mutableStateOf(false) }

    val flushPendingAaConfigImmediate: () -> Unit = {
        if (hasPendingAaDraftCommit) {
            hasPendingAaDraftCommit = false
            latestOnSaveProfile(profileForCurrentIdState.value.withAaDisplayConfig(aaDraft))
        }
    }

    LaunchedEffect(profile.id, incomingAaConfig) {
        if (!hasPendingAaDraftCommit && aaDraft != incomingAaConfig) {
            aaDraft = incomingAaConfig
        }
    }

    LaunchedEffect(profile.id, aaDraft, hasPendingAaDraftCommit) {
        if (hasPendingAaDraftCommit) {
            delay(AA_DRAFT_DEBOUNCE_MS)
            flushPendingAaConfigImmediate()
        }
    }

    LaunchedEffect(editsLocked) {
        if (editsLocked) {
            flushPendingAaConfigImmediate()
        }
    }

    DisposableEffect(profile.id) {
        onDispose {
            flushPendingAaConfigImmediate()
        }
    }

    val commitAaConfigImmediately: (AaVehicleDisplayConfig) -> Unit = { rawNext ->
        val next = rawNext.normalized()
        hasPendingAaDraftCommit = false
        aaDraft = next
        latestOnSaveProfile(profileForCurrentIdState.value.withAaDisplayConfig(next))
    }

    val stageDebouncedAaConfig: (AaVehicleDisplayConfig) -> Unit = { rawNext ->
        aaDraft = rawNext.normalized()
        hasPendingAaDraftCommit = true
    }

    var previewHeadlightsOn by remember(profile.id) { mutableStateOf(true) }
    var previewOpenRoof by remember(
        profile.id,
        appearance.model,
        appearance.effectiveGenericRoofStyle
    ) {
        mutableStateOf(false)
    }
    var testReactiveEffectsActive by remember(profile.id, appearance.model) {
        mutableStateOf(false)
    }
    var mysteryPhaseTick by remember(profile.id) { mutableIntStateOf(0) }
    var nameDraft by remember(profile.id) { mutableStateOf(profile.displayName) }

    // Multi-open collapsible section state: Color & Finish is expanded by default
    // (or Vehicle Model if the profile is currently set to Mystery '?').
    var expandedSections by remember(profile.id) {
        mutableStateOf(
            if (appearance.model == VehicleAvatarModel.MYSTERY) {
                setOf(EDITOR_SECTION_COLOR_FINISH, EDITOR_SECTION_VEHICLE_MODEL)
            } else {
                setOf(EDITOR_SECTION_COLOR_FINISH)
            }
        )
    }

    val toggleSection: (String) -> Unit = { sectionKey ->
        expandedSections = if (sectionKey in expandedSections) {
            expandedSections - sectionKey
        } else {
            expandedSections + sectionKey
        }
    }

    LaunchedEffect(
        profile.id,
        appearance.model,
        appearance.effectiveGenericRoofStyle,
        appearance.supportsPreviewOpenToggle,
        appearance.isRoofCargoBoxBlockingSunroof,
        appearance.supportsReactiveEffects
    ) {
        if (!appearance.supportsPreviewOpenToggle || appearance.isRoofCargoBoxBlockingSunroof) {
            previewOpenRoof = false
        }
        if (!appearance.supportsReactiveEffects) {
            testReactiveEffectsActive = false
        }
    }

    LaunchedEffect(profile.id, profile.displayName, profile.avatarModel, profile.mysteryVehicleVariant) {
        if (profile.displayName != nameDraft && nameDraft.trim() != profile.displayName) {
            nameDraft = profile.displayName
        }
    }

    val selectedModel = appearance.model
    val resolvedSwatch = appearance.resolvedPaintSwatch
    val effectivePreviewTopDown = appearance.isRoofEffectivelyOpen(
        convertibleTopDown || (
            previewOpenRoof &&
                appearance.supportsPreviewOpenToggle &&
                !appearance.isRoofCargoBoxBlockingSunroof
            )
    )

    val needsMysteryPreviewTicker = remember(appearance, previewHeadlightsOn, testReactiveEffectsActive) {
        MysteryAnimationFrame.needsAnimationTicker(
            appearance = appearance,
            speedMph = 0.0,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = previewHeadlightsOn,
            isPreviewCard = true
        ) || ReactiveAvatarEffectsState.needsAnimationTicker(
            appearance = appearance,
            speedMph = 0.0,
            hasLiveBogeyOrPoliceAlert = false,
            testEffectsOverride = testReactiveEffectsActive
        )
    }

    LaunchedEffect(needsMysteryPreviewTicker) {
        if (!needsMysteryPreviewTicker) {
            mysteryPhaseTick = 0
            return@LaunchedEffect
        }
        while (true) {
            delay(MysteryAnimationFrame.TICK_INTERVAL_MS)
            mysteryPhaseTick = (mysteryPhaseTick + 1) % MysteryAnimationFrame.PHASE_STEP_COUNT
        }
    }

    val previewMysteryFrame = remember(appearance, previewHeadlightsOn, mysteryPhaseTick) {
        MysteryAnimationFrame.resolve(
            appearance = appearance,
            speedMph = 0.0,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = previewHeadlightsOn,
            rawPhaseTick = mysteryPhaseTick,
            isPreviewCard = true
        )
    }

    val previewReactiveEffects = remember(
        appearance,
        previewHeadlightsOn,
        mysteryPhaseTick,
        testReactiveEffectsActive
    ) {
        ReactiveAvatarEffectsState.resolve(
            appearance = appearance,
            speedMph = 0.0,
            longitudinalG = 0f,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = previewHeadlightsOn,
            rawPhaseTick = mysteryPhaseTick,
            testEffectsOverride = testReactiveEffectsActive
        )
    }

    val previewRawBitmap = remember(
        appearance,
        effectivePreviewTopDown,
        previewHeadlightsOn,
        previewMysteryFrame,
        previewReactiveEffects
    ) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 220,
            headlightsOn = previewHeadlightsOn,
            model = appearance.model,
            paintColor = appearance.effectivePaintColor,
            stripeStyle = appearance.effectiveStripeStyle,
            isDeadReckoning = false,
            appearance = appearance,
            convertibleTopDown = effectivePreviewTopDown,
            mysteryAnimationFrame = previewMysteryFrame,
            reactiveEffects = previewReactiveEffects
        )
    }
    val previewBitmap = remember(previewRawBitmap) {
        previewRawBitmap.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    val saveAppearanceMutation: (VehicleAvatarAppearance) -> Unit = { rawNext ->
        val normalized = rawNext.normalized()
        onSaveProfile(profile.withAvatarAppearance(normalized))
    }

    val previewTitle = when {
        selectedModel == VehicleAvatarModel.MYSTERY ->
            appearance.mysteryVehicleVariant.displayName
        selectedModel == VehicleAvatarModel.MUSTANG && appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE ->
            "Ford Mustang Convertible"
        selectedModel == VehicleAvatarModel.MUSTANG ->
            "Ford Mustang Fastback"
        else -> selectedModel.displayName
    }

    val previewSubtitle = buildVehicleAvatarPreviewSubtitle(
        appearance = appearance,
        convertibleTopDown = effectivePreviewTopDown,
        previewHeadlightsOn = previewHeadlightsOn
    )

    val currentScale = profile.effectiveMapIconScale()
    val defaultScale = VehicleProfile.defaultMapIconScaleForModel(profile.avatarModel)
    val currentHazardScale = profile.effectiveHazardIconScale()
    var hazardSliderPosition by remember(profile.id, currentHazardScale) {
        mutableFloatStateOf(currentHazardScale)
    }
    val formattedHazardScale = VehicleProfile.formatHazardIconScale(hazardSliderPosition)

    val renderCollapsibleSections: @Composable () -> Unit = {
        // OPUS-01: One-Tap Detected Right-Wing Opt-In Banner Chip
        if (shouldShowAaWingOptInBanner(
                editsLocked = editsLocked,
                isActiveVehicle = isActiveVehicle,
                savedVehicleCount = vehicleProfilesMap.size,
                snapshot = aaViewportSnapshot,
                draft = aaDraft
            )
        ) {
            Surface(
                onClick = {
                    if (!editsLocked) {
                        commitAaConfigImmediately(aaDraft.copy(autoWingConfirmed = true))
                    }
                },
                enabled = !editsLocked,
                shape = RoundedCornerShape(14.dp),
                color = colors.accent.copy(alpha = 0.16f),
                border = BorderStroke(1.5.dp, colors.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("garage_aa_wing_opt_in_${profile.id}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Detected right-wing display — Tap to use wing for Speed & controls",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 1. Car Model / Body Selector (Custom Bodies / Featured Models / ? + model body sub-controls)
        val modelSectionSummary = when {
            selectedModel == VehicleAvatarModel.MYSTERY ->
                "Mystery • ${appearance.mysteryVehicleVariant.shortLabel}"
            selectedModel == VehicleAvatarModel.MUSTANG ->
                "Ford Mustang • ${appearance.mustangBodyStyle.displayName}"
            selectedModel == VehicleAvatarModel.PICKUP_TRUCK ->
                "${selectedModel.displayName} • ${appearance.pickupCabStyle.shortLabel} • ${appearance.pickupBedLength.shortLabel}"
            else -> selectedModel.displayName
        }
        GarageCollapsibleEditorSection(
            title = "Vehicle Model",
            summary = modelSectionSummary,
            expanded = EDITOR_SECTION_VEHICLE_MODEL in expandedSections,
            onToggleExpanded = { toggleSection(EDITOR_SECTION_VEHICLE_MODEL) },
            sectionTestTag = "garage_section_vehicle_model_${profile.id}",
            headerTestTag = "garage_section_vehicle_model_header_${profile.id}",
            summaryTestTag = "garage_section_vehicle_model_summary_${profile.id}",
            bodyTestTag = "garage_section_vehicle_model_body_${profile.id}"
        ) {
            VehicleModelTwoTabPicker(
                selectedModel = selectedModel,
                onSelectModel = { model ->
                    previewOpenRoof = false
                    testReactiveEffectsActive = false
                    val nextInterior = when {
                        model == VehicleAvatarModel.BMW_E93 && selectedModel != VehicleAvatarModel.BMW_E93 ->
                            ConvertibleInteriorColor.CORAL_CARMINE_RED
                        model == VehicleAvatarModel.MUSTANG && selectedModel != VehicleAvatarModel.MUSTANG ->
                            ConvertibleInteriorColor.BLACK
                        else -> appearance.convertibleInteriorColor
                    }
                    saveAppearanceMutation(
                        appearance.copy(
                            model = model,
                            convertibleInteriorColor = nextInterior
                        )
                    )
                },
                modelChipTagPrefix = "garage_model_${profile.id}",
                tabTagPrefix = "garage_model_tab_${profile.id}",
                showHeaderTitle = false
            )
            VehicleModelBodyVariantSectionContent(
                appearance = appearance,
                onUpdateAppearance = saveAppearanceMutation,
                includeMustangSoftTopSelectorInline = false
            )
        }

        // 2. Exterior Paint Color & Finish (Expanded by default; hidden for Mystery '?')
        AnimatedVisibility(visible = selectedModel != VehicleAvatarModel.MYSTERY) {
            GarageCollapsibleEditorSection(
                title = "Color & Finish",
                summary = "${resolvedSwatch.displayName} • ${appearance.paintFinish.displayName}",
                expanded = EDITOR_SECTION_COLOR_FINISH in expandedSections,
                onToggleExpanded = { toggleSection(EDITOR_SECTION_COLOR_FINISH) },
                sectionTestTag = "garage_section_color_finish_${profile.id}",
                headerTestTag = "garage_section_color_finish_header_${profile.id}",
                summaryTestTag = "garage_section_color_finish_summary_${profile.id}",
                bodyTestTag = "garage_section_color_finish_body_${profile.id}"
            ) {
                BodyPaintPaletteSection(
                    appearance = appearance,
                    onUpdateAppearance = saveAppearanceMutation,
                    swatchTagPrefix = "garage_color_${profile.id}",
                    sectionTitle = stringResource(R.string.vehicle_avatar_paint_label)
                )
                VehiclePaintFinishSelector(
                    appearance = appearance,
                    onUpdateAppearance = saveAppearanceMutation
                )
            }
        }

        // 3. Racing Stripes (Rendered immediately below Paint Color & Finish when active model supports stripes)
        AnimatedVisibility(visible = selectedModel.supportsStripes) {
            GarageCollapsibleEditorSection(
                title = "Stripes",
                summary = appearance.resolvedStripeDisplayName,
                expanded = EDITOR_SECTION_STRIPES in expandedSections,
                onToggleExpanded = { toggleSection(EDITOR_SECTION_STRIPES) },
                sectionTestTag = "garage_section_stripes_${profile.id}",
                headerTestTag = "garage_section_stripes_header_${profile.id}",
                summaryTestTag = "garage_section_stripes_summary_${profile.id}",
                bodyTestTag = "garage_section_stripes_body_${profile.id}"
            ) {
                VehicleStripesSectionContent(
                    appearance = appearance,
                    onUpdateAppearance = saveAppearanceMutation
                )
            }
        }

        // 4. Roof, Trim & Cabin (Collapsed by default; shown only when applicable)
        val showRoofTrimCabinSection = hasRoofTrimCabinControls(appearance)
        AnimatedVisibility(visible = showRoofTrimCabinSection) {
            GarageCollapsibleEditorSection(
                title = "Roof, Trim & Cabin",
                summary = buildRoofTrimCabinSummary(
                    appearance = appearance,
                    convertibleTopDown = effectivePreviewTopDown
                ),
                expanded = EDITOR_SECTION_ROOF_TRIM_CABIN in expandedSections,
                onToggleExpanded = { toggleSection(EDITOR_SECTION_ROOF_TRIM_CABIN) },
                sectionTestTag = "garage_section_roof_trim_cabin_${profile.id}",
                headerTestTag = "garage_section_roof_trim_cabin_header_${profile.id}",
                summaryTestTag = "garage_section_roof_trim_cabin_summary_${profile.id}",
                bodyTestTag = "garage_section_roof_trim_cabin_body_${profile.id}"
            ) {
                VehicleRoofTrimCabinSectionContent(
                    appearance = appearance,
                    onUpdateAppearance = saveAppearanceMutation,
                    previewOpenRoof = previewOpenRoof,
                    onTogglePreviewOpenRoof = { previewOpenRoof = it },
                    includeMustangSoftTopSelector = true
                )
            }
        }

        // 5. Reactive Effects (Existing collapsible card, collapsed by default)
        AnimatedVisibility(visible = appearance.supportsReactiveEffects) {
            VehicleReactiveEffectsSection(
                appearance = appearance,
                onUpdateAppearance = saveAppearanceMutation,
                testReactiveEffectsActive = testReactiveEffectsActive,
                onToggleTestReactiveEffects = { testReactiveEffectsActive = it },
                expandedOverride = EDITOR_SECTION_REACTIVE_EFFECTS in expandedSections,
                onToggleExpandedOverride = { toggleSection(EDITOR_SECTION_REACTIVE_EFFECTS) }
            )
        }

        // 5b. EV Telemetry & Range (Collapsed by default; strictly shown only for resolved EV profiles)
        val isResolvedEvProfile = profile.isResolvedElectricVehicle(
            carHardwareIsElectric = if (isActiveVehicle) carHardwareIsElectric else null
        )
        AnimatedVisibility(visible = isResolvedEvProfile) {
            val evConfig = profile.toEvConfig()
            val evSummary = buildGarageEvSummary(
                profile = profile,
                evConfig = evConfig,
                useMetricUnits = useMetricUnits
            )
            GarageCollapsibleEditorSection(
                title = "EV Telemetry & Range",
                summary = evSummary,
                expanded = EDITOR_SECTION_EV_TELEMETRY in expandedSections,
                onToggleExpanded = { toggleSection(EDITOR_SECTION_EV_TELEMETRY) },
                sectionTestTag = "garage_section_ev_telemetry_${profile.id}",
                headerTestTag = "garage_section_ev_telemetry_header_${profile.id}",
                summaryTestTag = "garage_section_ev_telemetry_summary_${profile.id}",
                bodyTestTag = "garage_section_ev_telemetry_body_${profile.id}"
            ) {
                GarageEvTelemetrySectionContent(
                    profile = profile,
                    evConfig = evConfig,
                    useMetricUnits = useMetricUnits,
                    editsLocked = editsLocked,
                    onSaveEvConfig = { nextConfig ->
                        onSaveProfile(profile.withEvConfig(nextConfig))
                    },
                    onSaveEfficiencyUnit = { nextUnit ->
                        onSaveProfile(profile.copy(evEfficiencyUnit = nextUnit))
                    },
                    onSaveEvConfigAndUnit = { nextConfig, nextUnit ->
                        onSaveProfile(profile.withEvConfig(nextConfig).copy(evEfficiencyUnit = nextUnit))
                    }
                )
            }
        }

        // 6. Map Scale & Storage (Collapsed by default)
        val storageBadgeSummary = stringResource(
            if (profile.isRentalGuest) R.string.garage_guest_badge_label else R.string.garage_badge_label
        )
        val scaleSummary = VehicleProfile.formatMapIconScale(currentScale, profile.avatarModel)
        GarageCollapsibleEditorSection(
            title = "Map Scale & Storage",
            summary = "$scaleSummary • $storageBadgeSummary • ${appearance.headlightTemp.shortLabel}",
            expanded = EDITOR_SECTION_MAP_SCALE_STORAGE in expandedSections,
            onToggleExpanded = { toggleSection(EDITOR_SECTION_MAP_SCALE_STORAGE) },
            sectionTestTag = "garage_section_map_scale_storage_${profile.id}",
            headerTestTag = "garage_section_map_scale_storage_header_${profile.id}",
            summaryTestTag = "garage_section_map_scale_storage_summary_${profile.id}",
            bodyTestTag = "garage_section_map_scale_storage_body_${profile.id}"
        ) {
            // 6a. Per-Vehicle Map Icon Scale [1.0x / 1.25x / 1.5x / 2.0x / 2.5x]
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.garage_map_scale_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VehicleProfile.MAP_ICON_SCALE_OPTIONS.forEach { option ->
                        val selected = kotlin.math.abs(currentScale - option) < 0.01f
                        val isDefaultOption = kotlin.math.abs(defaultScale - option) < 0.01f
                        val label = VehicleProfile.formatMapIconScale(option, profile.avatarModel)
                        val scaleTag = label.replace(".", "_")
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) colors.accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) colors.accent else colors.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.RadioButton) {
                                    onSaveProfile(profile.copy(mapIconScale = option))
                                }
                                .testTag("garage_scale_${profile.id}_$scaleTag")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) colors.accent else colors.textPrimary,
                                    maxLines = 1
                                )
                                if (isDefaultOption) {
                                    Text(
                                        text = stringResource(R.string.garage_map_scale_default_hint),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontSize = 10.sp,
                                        color = if (selected) colors.accent else colors.textMuted,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 6b. Per-Vehicle Hazard & Police Icon Scale Slider (1.0x – 4.0x, step 0.25x, default 2.0x)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("garage_hazard_scale_container_${profile.id}")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Hazard & Police Icon Scale",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.65f))
                        ) {
                            Text(
                                text = formattedHazardScale,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.accent,
                                modifier = Modifier
                                    .padding(horizontal = 10.dp, vertical = 3.dp)
                                    .testTag("garage_hazard_scale_value_${profile.id}")
                            )
                        }
                    }
                    Slider(
                        value = hazardSliderPosition,
                        onValueChange = { raw ->
                            val snapped = VehicleProfile.normalizeHazardIconScale(raw)
                            hazardSliderPosition = snapped
                            if (kotlin.math.abs(snapped - currentHazardScale) >= 0.01f) {
                                onSaveProfile(profile.copy(hazardIconScale = snapped))
                            }
                        },
                        onValueChangeFinished = {
                            val snapped = VehicleProfile.normalizeHazardIconScale(hazardSliderPosition)
                            hazardSliderPosition = snapped
                            onSaveProfile(profile.copy(hazardIconScale = snapped))
                        },
                        valueRange = VehicleProfile.MIN_HAZARD_ICON_SCALE..VehicleProfile.MAX_HAZARD_ICON_SCALE,
                        steps = 11,
                        colors = SliderDefaults.colors(
                            thumbColor = colors.accent,
                            activeTrackColor = colors.accent,
                            inactiveTrackColor = colors.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = "Hazard & Police Icon Scale $formattedHazardScale"
                            }
                            .testTag("garage_hazard_scale_slider_${profile.id}")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "1.0x (22dp)",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.textMuted
                        )
                        Text(
                            text = "2.0x Default",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = if (kotlin.math.abs(hazardSliderPosition - VehicleProfile.DEFAULT_HAZARD_ICON_SCALE) < 0.01f) {
                                colors.accent
                            } else {
                                colors.textMuted
                            }
                        )
                        Text(
                            text = "4.0x (88dp)",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.textMuted
                        )
                    }
                }
            }

            // 6c. Headlight Beam Temp (Cool LED / Warm Halogen / French Yellow)
            VehicleHeadlightBeamTempSectionContent(
                appearance = appearance,
                onUpdateAppearance = saveAppearanceMutation
            )

            // 6d. Storage Slot (Garage / Guest)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.garage_pin_section_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val pinnedGarage = !profile.isRentalGuest
                    GaragePinOptionPill(
                        label = stringResource(R.string.garage_pin_garage_option),
                        icon = Icons.Default.Garage,
                        selected = pinnedGarage,
                        onClick = { onSetGaragePin(true) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("garage_pin_garage_${profile.id}")
                    )
                    GaragePinOptionPill(
                        label = stringResource(R.string.garage_pin_guest_option),
                        icon = Icons.Default.Schedule,
                        selected = !pinnedGarage,
                        onClick = { onSetGaragePin(false) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("garage_pin_guest_${profile.id}")
                    )
                }
                Text(
                    text = stringResource(
                        if (profile.isRentalGuest) {
                            R.string.garage_pin_guest_caption
                        } else {
                            R.string.garage_pin_garage_caption
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            // 6d-ii. Per-Vehicle Home Garage Orientation (Pulled In Forward vs. Backed In Nose Out)
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (editsLocked) 0.5f else 1f)
                    .testTag("garage_home_orientation_section_${profile.id}")
            ) {
                Text(
                    text = "Home Garage Orientation",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val isBackedIn =
                        profile.homeGarageParkingOrientation == HomeGarageParkingOrientation.BACKED_IN_NOSE_OUT
                    GarageHomeGarageOrientationOptionPill(
                        label = "Pulled In Forward",
                        icon = Icons.Default.ArrowUpward,
                        selected = !isBackedIn,
                        enabled = !editsLocked,
                        onClick = {
                            if (!editsLocked &&
                                (profile.homeGarageParkingOrientation != HomeGarageParkingOrientation.NOSE_IN_FORWARD ||
                                    !profile.homeGarageOrientationPrompted)
                            ) {
                                onSaveProfile(
                                    profile.copy(
                                        homeGarageParkingOrientation = HomeGarageParkingOrientation.NOSE_IN_FORWARD,
                                        homeGarageOrientationPrompted = true
                                    )
                                )
                            }
                        },
                        contentDesc = "Home garage orientation Pulled In Forward for ${profile.displayName}",
                        modifier = Modifier
                            .weight(1f)
                            .testTag("garage_home_orientation_nose_in_${profile.id}")
                    )
                    GarageHomeGarageOrientationOptionPill(
                        label = "Backed In (Nose Out)",
                        icon = Icons.Default.ArrowDownward,
                        selected = isBackedIn,
                        enabled = !editsLocked,
                        onClick = {
                            if (!editsLocked &&
                                (profile.homeGarageParkingOrientation != HomeGarageParkingOrientation.BACKED_IN_NOSE_OUT ||
                                    !profile.homeGarageOrientationPrompted)
                            ) {
                                onSaveProfile(
                                    profile.copy(
                                        homeGarageParkingOrientation = HomeGarageParkingOrientation.BACKED_IN_NOSE_OUT,
                                        homeGarageOrientationPrompted = true
                                    )
                                )
                            }
                        },
                        contentDesc = "Home garage orientation Backed In Nose Out for ${profile.displayName}",
                        modifier = Modifier
                            .weight(1f)
                            .testTag("garage_home_orientation_backed_in_${profile.id}")
                    )
                }
                Text(
                    text = "Backed In reverses the driveway approach heading for forward cold-start dead reckoning; Pulled In Forward holds on the pin until GPS locks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            // 6e. Vehicle Display Name
            OutlinedTextField(
                value = nameDraft,
                onValueChange = { updated ->
                    nameDraft = updated
                    val edited = profile.withEditedDisplayName(updated)
                    if (edited.displayName != profile.displayName || edited.hasCustomName != profile.hasCustomName) {
                        onSaveProfile(edited)
                    }
                },
                label = { Text(stringResource(R.string.garage_field_name_label)) },
                placeholder = { Text(stringResource(R.string.garage_field_name_placeholder)) },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.outline,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary,
                    focusedLabelColor = colors.accent,
                    unfocusedLabelColor = colors.textSecondary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("garage_name_input_${profile.id}")
            )

            // 6f. Bluetooth Binding Selector
            GarageBluetoothBindingSelector(
                profile = profile,
                connectedIdentity = connectedIdentity,
                pairedDevices = pairedDevices,
                hasBluetoothPermission = hasBluetoothPermission,
                onSelectBinding = { address, name ->
                    onSaveProfile(
                        profile.copy(
                            bluetoothAddress = address,
                            bluetoothName = name
                        )
                    )
                },
                onRefreshPairedDevices = onRefreshPairedDevices
            )

            // 6g. 1.5-Second Hold-to-Confirm "Forget Vehicle" Button
            HoldToForgetVehicleButton(
                vehicleName = profile.displayName,
                canForget = !isActiveVehicle,
                onConfirmedForget = onForgetVehicle,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("garage_forget_button_${profile.id}")
            )
        }

        // 7. Advanced AA HUD & Dialog Trims (Collapsed by default)
        GarageCollapsibleEditorSection(
            title = "Advanced AA HUD & Dialog Trims",
            summary = aaDraft.formatCompactSummary(),
            expanded = EDITOR_SECTION_AA_DISPLAY_TRIMS in expandedSections,
            onToggleExpanded = { toggleSection(EDITOR_SECTION_AA_DISPLAY_TRIMS) },
            sectionTestTag = "garage_section_aa_display_trims_${profile.id}",
            headerTestTag = "garage_section_aa_display_trims_header_${profile.id}",
            summaryTestTag = "garage_section_aa_display_trims_summary_${profile.id}",
            bodyTestTag = "garage_section_aa_display_trims_body_${profile.id}"
        ) {
            GarageAaDisplayTrimsSectionContent(
                profile = latestProfile,
                aaDraft = aaDraft,
                aaViewportSnapshot = aaViewportSnapshot,
                editsLocked = editsLocked,
                context = context,
                onCommitImmediate = commitAaConfigImmediately,
                onStageDebounced = stageDebouncedAaConfig,
                onFlushPendingDraft = flushPendingAaConfigImmediate,
                onApplyFullProfileImmediate = { updatedProfile ->
                    val nextConfig = updatedProfile.toAaDisplayConfig()
                    hasPendingAaDraftCommit = false
                    aaDraft = nextConfig
                    latestOnSaveProfile(updatedProfile)
                }
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(bottom = if (scrollableSectionsState == null) 16.dp else 0.dp)
            .testTag("garage_vehicle_editor_${profile.id}"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showTopDivider) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
        }

        // Pinned / Top Theme-Aware Live Vehicle Preview Stage
        GarageThemeAwareVehiclePreviewCard(
            profileId = profile.id,
            previewTitle = previewTitle,
            previewSubtitle = previewSubtitle,
            resolvedSwatchDisplayName = resolvedSwatch.displayName,
            previewRawBitmap = previewRawBitmap,
            previewBitmap = previewBitmap,
            previewHeadlightsOn = previewHeadlightsOn,
            onTogglePreviewHeadlights = { previewHeadlightsOn = !previewHeadlightsOn },
            appearance = appearance,
            convertibleTopDown = convertibleTopDown,
            ambientWeather = ambientWeather,
            testReactiveEffectsActive = testReactiveEffectsActive
        )

        if (scrollableSectionsState != null) {
            // Unfolded Master-Detail Right Pane: preview stays pinned at the top while sections scroll below
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(scrollableSectionsState)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                renderCollapsibleSections()
            }
        } else {
            // Folded Inline Accordion: preview sits directly above Color & Finish (expanded by default)
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                renderCollapsibleSections()
            }
        }
    }
}

/**
 * Theme-aware live vehicle preview stage card rendered at the top of [GarageVehicleExpandedEditor].
 *
 * Uses the active theme's surface (`MaterialTheme.colorScheme.surface` / `cardSurfaceColor`),
 * border (`colors.outline` / `colors.accent`), and accent tokens (`headerAccentColor`) for the card
 * container, border, and `Night Headlights` / `Daytime DRL` button, while keeping the inner car
 * road well dark enough (`PreviewInnerAsphaltBackdrop`) for white/silver/blue cars and headlight
 * beams to remain crisp across Default, Pit Wall, Bandit, and imported `.zip` themes.
 */
@Composable
private fun GarageThemeAwareVehiclePreviewCard(
    profileId: String,
    previewTitle: String,
    previewSubtitle: String,
    resolvedSwatchDisplayName: String,
    previewRawBitmap: android.graphics.Bitmap,
    previewBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    previewHeadlightsOn: Boolean,
    onTogglePreviewHeadlights: () -> Unit,
    appearance: VehicleAvatarAppearance,
    convertibleTopDown: Boolean,
    ambientWeather: AmbientWeatherSnapshot?,
    testReactiveEffectsActive: Boolean
) {
    val colors = RadarTheme.colors

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = if (colors.isBanditMode) colors.cardBorderWidth else 1.2.dp,
            color = colors.accent.copy(alpha = 0.65f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("garage_preview_stage_$profileId")
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            val isNarrow = maxWidth < 300.dp
            val boxSize = if (isNarrow) 80.dp else 94.dp
            val imgSize = if (isNarrow) 76.dp else 90.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isNarrow) 10.dp else 12.dp)
            ) {
                // High-contrast dark asphalt road well framed by active theme border token
                Box(
                    modifier = Modifier
                        .size(boxSize)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PreviewInnerAsphaltBackdrop)
                        .border(1.dp, colors.outline, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (previewBitmap != null && !previewRawBitmap.isRecycled) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = "$previewTitle in $resolvedSwatchDisplayName",
                            modifier = Modifier.size(imgSize)
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = previewTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 2,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = previewSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 3,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (testReactiveEffectsActive && appearance.supportsReactiveEffects) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF7F1D1D).copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, Color(0xFFEF4444)),
                            modifier = Modifier.testTag("garage_reactive_test_active_badge_$profileId")
                        ) {
                            Text(
                                text = stringResource(R.string.avatar_reactive_test_effects_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFFECACA),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (appearance.isOpenRoofWeatherApplicable &&
                        appearance.convertibleRoofMode == ConvertibleRoofMode.AUTO_WEATHER
                    ) {
                        val isSunroofMode = appearance.isSunroofWeatherActive
                        val weatherBadgeText = when {
                            appearance.isRoofCargoBoxBlockingSunroof ->
                                "Cargo Box Active • Sunroof Closed"
                            ambientWeather == null ->
                                stringResource(R.string.avatar_weather_pending_badge)
                            ambientWeather.isPrecipitating ->
                                if (isSunroofMode) {
                                    "${ambientWeather.temperatureF.roundToInt()}°F • Rain (Sunroof Closed)"
                                } else {
                                    stringResource(
                                        R.string.avatar_weather_rain_top_up_badge,
                                        ambientWeather.temperatureF.roundToInt()
                                    )
                                }
                            convertibleTopDown ->
                                if (isSunroofMode) {
                                    "${ambientWeather.temperatureF.roundToInt()}°F • Clear (Sunroof Open)"
                                } else {
                                    stringResource(
                                        R.string.avatar_weather_top_down_badge,
                                        ambientWeather.temperatureF.roundToInt()
                                    )
                                }
                            else ->
                                if (isSunroofMode) {
                                    "${ambientWeather.temperatureF.roundToInt()}°F • Cool (Sunroof Closed)"
                                } else {
                                    stringResource(
                                        R.string.avatar_weather_cool_top_up_badge,
                                        ambientWeather.temperatureF.roundToInt()
                                    )
                                }
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (convertibleTopDown) {
                                colors.successBg.copy(alpha = 0.32f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = BorderStroke(
                                1.dp,
                                if (convertibleTopDown) colors.successAccent else colors.outline
                            )
                        ) {
                            Text(
                                text = weatherBadgeText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (convertibleTopDown) colors.successAccent else colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    FilterChip(
                        selected = previewHeadlightsOn,
                        onClick = onTogglePreviewHeadlights,
                        label = {
                            Text(
                                text = stringResource(
                                    if (previewHeadlightsOn) {
                                        R.string.vehicle_avatar_preview_night
                                    } else {
                                        R.string.vehicle_avatar_preview_day
                                    }
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (previewHeadlightsOn) {
                                    Icons.Default.NightlightRound
                                } else {
                                    Icons.Default.LightMode
                                },
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            labelColor = colors.textPrimary,
                            iconColor = colors.accent,
                            selectedContainerColor = colors.accent.copy(alpha = 0.20f),
                            selectedLabelColor = colors.accent,
                            selectedLeadingIconColor = colors.accent
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = previewHeadlightsOn,
                            borderColor = colors.outline,
                            selectedBorderColor = colors.accent
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("garage_headlight_toggle_$profileId")
                    )
                }
            }
        }
    }
}

@Composable
private fun GaragePinOptionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.accent else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GarageHomeGarageOrientationOptionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    enabled: Boolean,
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = contentDesc }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.accent else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GarageBluetoothBindingSelector(
    profile: VehicleProfile,
    connectedIdentity: VehicleIdentity?,
    pairedDevices: List<PairedBtDevice>,
    hasBluetoothPermission: Boolean,
    onSelectBinding: (address: String?, name: String?) -> Unit,
    onRefreshPairedDevices: () -> Unit
) {
    val colors = RadarTheme.colors
    var dropdownExpanded by remember(profile.id) { mutableStateOf(false) }

    val carBluetoothCandidates = remember(pairedDevices, connectedIdentity) {
        val list = mutableListOf<Pair<String, String>>()
        val seenMacs = HashSet<String>()
        val connMac = connectedIdentity?.bluetoothAddress?.trim()?.takeIf { it.isNotEmpty() }
        val connName = connectedIdentity?.bluetoothName?.trim()?.takeIf {
            it.isNotEmpty() &&
                !VehicleProfileMonitor.isIgnoredDetectorName(it) &&
                !com.example.state.VehicleProfileClassifier.isWearableOrWatchName(it)
        }
        if (connMac != null && connName != null) {
            seenMacs.add(connMac.uppercase())
            list.add(connMac to connName)
        }
        pairedDevices
            .filterNot {
                it.likelyUnidenR8 ||
                    it.isWearable ||
                    VehicleProfileMonitor.isIgnoredDetectorName(it.name) ||
                    com.example.state.VehicleProfileClassifier.isWearableDevice(it.majorDeviceClass, it.name)
            }
            .forEach { dev ->
                val cleanAddr = dev.address.trim()
                if (cleanAddr.isNotEmpty() && seenMacs.add(cleanAddr.uppercase())) {
                    list.add(cleanAddr to dev.name.ifBlank { cleanAddr })
                }
            }
        list
    }

    val currentBindingLabel = when {
        !profile.bluetoothName.isNullOrBlank() && !profile.bluetoothAddress.isNullOrBlank() ->
            "${profile.bluetoothName} (${profile.bluetoothAddress})"
        !profile.bluetoothName.isNullOrBlank() -> profile.bluetoothName
        !profile.bluetoothAddress.isNullOrBlank() -> profile.bluetoothAddress
        else -> stringResource(R.string.garage_bt_unbound)
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.garage_bt_binding_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            IconButton(
                onClick = onRefreshPairedDevices,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("garage_bt_refresh_${profile.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.garage_bt_refresh_cd),
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.DropdownList) { dropdownExpanded = true }
                    .testTag("garage_bt_dropdown_${profile.id}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Bluetooth,
                        contentDescription = null,
                        tint = if (profile.bluetoothAddress != null || profile.bluetoothName != null) {
                            colors.accent
                        } else {
                            colors.textMuted
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = currentBindingLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (dropdownExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = dropdownExpanded,
                onDismissRequest = { dropdownExpanded = false },
                modifier = Modifier.background(colors.card)
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.garage_bt_unbound),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                    },
                    onClick = {
                        dropdownExpanded = false
                        onSelectBinding(null, null)
                    }
                )
                carBluetoothCandidates.forEach { (mac, name) ->
                    val isCurrentlyConnected = connectedIdentity?.bluetoothAddress
                        ?.equals(mac, ignoreCase = true) == true
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(
                                    text = if (isCurrentlyConnected) {
                                        stringResource(R.string.garage_bt_bind_connected, name)
                                    } else {
                                        name
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (profile.bluetoothAddress.equals(mac, ignoreCase = true)) {
                                        FontWeight.Bold
                                    } else {
                                        FontWeight.Normal
                                    },
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = mac,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted
                                )
                            }
                        },
                        onClick = {
                            dropdownExpanded = false
                            onSelectBinding(mac, name)
                        }
                    )
                }
            }
        }

        if (!hasBluetoothPermission && carBluetoothCandidates.isEmpty()) {
            Text(
                text = stringResource(R.string.garage_bt_permission_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
    }
}

@Composable
private fun HoldToForgetVehicleButton(
    vehicleName: String,
    canForget: Boolean,
    onConfirmedForget: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var holdProgress by remember(vehicleName, canForget) { mutableFloatStateOf(0f) }
    var isHolding by remember(vehicleName, canForget) { mutableStateOf(false) }

    val errorColor = MaterialTheme.colorScheme.error
    val buttonCd = if (canForget) {
        stringResource(R.string.garage_forget_button_cd, vehicleName)
    } else {
        stringResource(R.string.garage_forget_active_locked)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (canForget) errorColor.copy(alpha = 0.08f) else colors.cardElevated,
        border = BorderStroke(
            width = 1.dp,
            color = if (canForget) errorColor.copy(alpha = 0.65f) else colors.outline
        ),
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(12.dp))
            .semantics { contentDescription = buttonCd }
            .pointerInput(canForget, vehicleName) {
                if (!canForget) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    isHolding = true
                    holdProgress = 0f
                    var confirmed = false
                    val progressJob: Job = scope.launch {
                        val startTimeMs = System.currentTimeMillis()
                        while (true) {
                            val elapsed = System.currentTimeMillis() - startTimeMs
                            val fraction = (elapsed.toFloat() / FORGET_HOLD_DURATION_MS).coerceIn(0f, 1f)
                            holdProgress = fraction
                            if (fraction >= 1f) {
                                confirmed = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onConfirmedForget()
                                break
                            }
                            delay(FORGET_TICK_MS)
                        }
                    }
                    waitForUpOrCancellation()
                    progressJob.cancel()
                    isHolding = false
                    if (!confirmed) {
                        holdProgress = 0f
                    }
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // Smooth 1.5s hold fill sweep
            if (holdProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(holdProgress)
                        .fillMaxHeight()
                        .background(errorColor.copy(alpha = 0.30f))
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteForever,
                    contentDescription = null,
                    tint = if (canForget) errorColor else colors.textMuted,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = when {
                        !canForget -> stringResource(R.string.garage_forget_active_locked)
                        isHolding -> stringResource(R.string.garage_forget_holding_label)
                        else -> stringResource(R.string.garage_forget_button_label)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (canForget) errorColor else colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun formatEvCompactDecimal(value: Double): String {
    val roundedInt = value.roundToInt()
    return if (abs(value - roundedInt) < 0.05) {
        roundedInt.toString()
    } else {
        String.format(Locale.US, "%.1f", value)
    }
}

private fun formatEvThresholdDisplay(miles: Int, useMetricUnits: Boolean): String {
    return if (useMetricUnits) {
        "${(miles * EV_KM_PER_MILE).roundToInt()} km"
    } else {
        "$miles mi"
    }
}

private fun buildGarageEvSummary(
    profile: VehicleProfile,
    evConfig: EvVehicleConfig,
    useMetricUnits: Boolean
): String {
    val resolvedKwh = profile.resolvedEvUsableBatteryKwh()
    val kwhLabel = resolvedKwh?.let { "${formatEvCompactDecimal(it)} kWh" } ?: "Auto kWh"
    val efficiencyUnit = profile.resolvedEvEfficiencyUnit(useMetricUnits)
    val effLabel = "${EvRangeEstimator.formatEfficiencyOneDecimal(evConfig.evBaselineMiPerKwh, efficiencyUnit)} ${efficiencyUnit.label}"
    val rangeUnit = if (useMetricUnits) "km" else "mi"
    val amberDisplay = if (useMetricUnits) {
        (evConfig.evAmberRangeMiles * EV_KM_PER_MILE).roundToInt()
    } else {
        evConfig.evAmberRangeMiles
    }
    val redDisplay = if (useMetricUnits) {
        (evConfig.evRedRangeMiles * EV_KM_PER_MILE).roundToInt()
    } else {
        evConfig.evRedRangeMiles
    }
    return "$kwhLabel • $effLabel • $amberDisplay/$redDisplay $rangeUnit"
}

@Composable
private fun GarageEvTelemetrySectionContent(
    profile: VehicleProfile,
    evConfig: EvVehicleConfig,
    useMetricUnits: Boolean,
    editsLocked: Boolean,
    onSaveEvConfig: (EvVehicleConfig) -> Unit,
    onSaveEfficiencyUnit: (EvEfficiencyUnit) -> Unit,
    onSaveEvConfigAndUnit: (EvVehicleConfig, EvEfficiencyUnit) -> Unit
) {
    val colors = RadarTheme.colors
    val modelDefaultKwh = EvVehicleConfig.defaultUsableBatteryKwhForModel(profile.avatarModel)
    val resolvedPackKwh = profile.resolvedEvUsableBatteryKwh()
    val effectiveMathKwh = resolvedPackKwh ?: EvVehicleConfig.DEFAULT_CROSSOVER_EV_USABLE_KWH

    val distanceUnit = if (useMetricUnits) "km" else "mi"
    val selectedUnit = profile.resolvedEvEfficiencyUnit(useMetricUnits)
    val availableUnits = EvEfficiencyUnit.optionsForMetric(useMetricUnits)
    val (minDisplayBound, maxDisplayBound) = EvRangeEstimator.displayEfficiencyBounds(selectedUnit)

    val formatNominalForUnits: (Double, Double) -> String = { packKwh, baselineMiPerKwh ->
        val nominalMi = packKwh * baselineMiPerKwh
        val nominalOut = if (useMetricUnits) nominalMi * EV_KM_PER_MILE else nominalMi
        nominalOut.roundToInt().coerceAtLeast(1).toString()
    }
    val formatEfficiencyForUnits: (Double, EvEfficiencyUnit) -> String = { baselineMiPerKwh, unit ->
        EvRangeEstimator.formatEfficiencyOneDecimal(baselineMiPerKwh, unit)
    }

    var batteryKwhDraft by remember(profile.id) {
        mutableStateOf(resolvedPackKwh?.let { formatEvCompactDecimal(it) }.orEmpty())
    }
    var nominalRangeDraft by remember(profile.id, useMetricUnits) {
        mutableStateOf(formatNominalForUnits(effectiveMathKwh, evConfig.evBaselineMiPerKwh))
    }
    var efficiencyDraft by remember(profile.id, useMetricUnits) {
        mutableStateOf(formatEfficiencyForUnits(evConfig.evBaselineMiPerKwh, selectedUnit))
    }
    var amberMilesSlider by remember(profile.id, evConfig.evAmberRangeMiles) {
        mutableFloatStateOf(evConfig.evAmberRangeMiles.toFloat())
    }
    var redMilesSlider by remember(profile.id, evConfig.evRedRangeMiles) {
        mutableFloatStateOf(evConfig.evRedRangeMiles.toFloat())
    }

    // Re-sync drafts if profile EV fields change externally (e.g., reset defaults, model switch, or unit toggle)
    LaunchedEffect(
        profile.id,
        profile.avatarModel,
        evConfig.evUsableBatteryKwh,
        evConfig.evBaselineMiPerKwh,
        useMetricUnits,
        selectedUnit
    ) {
        val currentDraftKwh = batteryKwhDraft.trim().toDoubleOrNull()
        val expectedKwh = profile.resolvedEvUsableBatteryKwh()
        if (expectedKwh != null && (currentDraftKwh == null || abs(currentDraftKwh - expectedKwh) > 0.15)) {
            batteryKwhDraft = formatEvCompactDecimal(expectedKwh)
        } else if (expectedKwh == null && batteryKwhDraft.isNotBlank() && currentDraftKwh != null) {
            batteryKwhDraft = ""
        }

        val currentDraftEff = efficiencyDraft.trim().toDoubleOrNull()
        val expectedDisplayEff = EvRangeEstimator.fromMiPerKwh(evConfig.evBaselineMiPerKwh, selectedUnit)
        val effTolerance = if (selectedUnit == EvEfficiencyUnit.WH_PER_MI || selectedUnit == EvEfficiencyUnit.WH_PER_KM) {
            1.5
        } else {
            0.15
        }
        if (currentDraftEff == null || (expectedDisplayEff.isFinite() && abs(currentDraftEff - expectedDisplayEff) > effTolerance)) {
            efficiencyDraft = formatEfficiencyForUnits(evConfig.evBaselineMiPerKwh, selectedUnit)
        }

        val currentDraftNom = nominalRangeDraft.trim().toDoubleOrNull()
        val expectedNominal = (expectedKwh ?: EvVehicleConfig.DEFAULT_CROSSOVER_EV_USABLE_KWH) *
            evConfig.evBaselineMiPerKwh * (if (useMetricUnits) EV_KM_PER_MILE else 1.0)
        if (currentDraftNom == null || abs(currentDraftNom - expectedNominal) > 2.5) {
            nominalRangeDraft = expectedNominal.roundToInt().coerceAtLeast(1).toString()
        }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.accent,
        unfocusedBorderColor = colors.outline,
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        focusedLabelColor = colors.accent,
        unfocusedLabelColor = colors.textSecondary
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Battery Capacity (kWh) & Nominal Range (mi or km) side-by-side
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = batteryKwhDraft,
                enabled = !editsLocked,
                onValueChange = { raw ->
                    if (editsLocked) return@OutlinedTextField
                    batteryKwhDraft = raw
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) {
                        onSaveEvConfig(evConfig.copy(evUsableBatteryKwh = null))
                        val fallbackKwh = modelDefaultKwh ?: EvVehicleConfig.DEFAULT_CROSSOVER_EV_USABLE_KWH
                        nominalRangeDraft = formatNominalForUnits(fallbackKwh, evConfig.evBaselineMiPerKwh)
                    } else {
                        val parsed = trimmed.toDoubleOrNull()
                        if (parsed != null && parsed.isFinite() && parsed in EV_MIN_USABLE_KWH..EV_MAX_USABLE_KWH) {
                            onSaveEvConfig(evConfig.copy(evUsableBatteryKwh = parsed))
                            nominalRangeDraft = formatNominalForUnits(parsed, evConfig.evBaselineMiPerKwh)
                        }
                    }
                },
                label = { Text("Battery (kWh)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                placeholder = {
                    Text(
                        text = modelDefaultKwh?.let { formatEvCompactDecimal(it) } ?: "Auto",
                        color = colors.textMuted
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = fieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("garage_ev_battery_kwh_${profile.id}")
            )

            OutlinedTextField(
                value = nominalRangeDraft,
                enabled = !editsLocked,
                onValueChange = { raw ->
                    if (editsLocked) return@OutlinedTextField
                    nominalRangeDraft = raw
                    val parsed = raw.trim().toDoubleOrNull()
                    if (parsed != null && parsed.isFinite() && parsed > 0.0) {
                        val nominalMiles = if (useMetricUnits) parsed / EV_KM_PER_MILE else parsed
                        val packKwh = profile.resolvedEvUsableBatteryKwh()
                            ?: EvVehicleConfig.DEFAULT_CROSSOVER_EV_USABLE_KWH
                        val derivedBaselineMiPerKwh = (nominalMiles / packKwh).coerceIn(
                            EvVehicleConfig.MIN_BASELINE_MI_PER_KWH,
                            EvVehicleConfig.MAX_BASELINE_MI_PER_KWH
                        )
                        val persistedKwh = if (profile.resolvedEvUsableBatteryKwh() == null) {
                            packKwh
                        } else {
                            evConfig.evUsableBatteryKwh
                        }
                        onSaveEvConfig(
                            evConfig.copy(
                                evUsableBatteryKwh = persistedKwh,
                                evBaselineMiPerKwh = derivedBaselineMiPerKwh
                            )
                        )
                        efficiencyDraft = formatEfficiencyForUnits(derivedBaselineMiPerKwh, selectedUnit)
                    }
                },
                label = { Text("Nominal Range ($distanceUnit)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = fieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("garage_ev_nominal_range_${profile.id}")
            )
        }

        // Per-Car Efficiency Unit Selector scoped to global Imperial vs Metric system
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("garage_ev_efficiency_unit_section_${profile.id}"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Efficiency Unit",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                availableUnits.forEach { unit ->
                    val selected = unit == selectedUnit
                    val subHint = when (unit) {
                        EvEfficiencyUnit.MI_PER_KWH -> "Standard"
                        EvEfficiencyUnit.WH_PER_MI -> "Tesla"
                        EvEfficiencyUnit.KWH_PER_100KM -> "Default"
                        EvEfficiencyUnit.WH_PER_KM -> "Tesla"
                        EvEfficiencyUnit.KM_PER_KWH -> null
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) colors.accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) colors.accent else colors.outline
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .alpha(if (editsLocked) 0.5f else 1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                enabled = !editsLocked,
                                role = Role.RadioButton
                            ) {
                                efficiencyDraft = formatEfficiencyForUnits(evConfig.evBaselineMiPerKwh, unit)
                                onSaveEfficiencyUnit(unit)
                            }
                            .testTag("garage_ev_efficiency_unit_${profile.id}_${unit.name}")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = unit.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontSize = if (availableUnits.size >= 3) 11.sp else 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (subHint != null) {
                                Text(
                                    text = subHint,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    color = if (selected) colors.accent else colors.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }

        // Trip / Baseline Efficiency (display converted in selectedUnit, saved as canonical mi/kWh)
        OutlinedTextField(
            value = efficiencyDraft,
            enabled = !editsLocked,
            onValueChange = { raw ->
                if (editsLocked) return@OutlinedTextField
                efficiencyDraft = raw
                val parsed = raw.trim().toDoubleOrNull()
                if (parsed != null && parsed.isFinite() && parsed in minDisplayBound..maxDisplayBound) {
                    val clampedDisplay = parsed.coerceIn(minDisplayBound, maxDisplayBound)
                    val canonicalMiPerKwh = EvRangeEstimator.toMiPerKwh(clampedDisplay, selectedUnit)
                    if (canonicalMiPerKwh.isFinite() && canonicalMiPerKwh > 0.0) {
                        val boundedCanonical = canonicalMiPerKwh.coerceIn(
                            EvVehicleConfig.MIN_BASELINE_MI_PER_KWH,
                            EvVehicleConfig.MAX_BASELINE_MI_PER_KWH
                        )
                        onSaveEvConfigAndUnit(
                            evConfig.copy(evBaselineMiPerKwh = boundedCanonical),
                            selectedUnit
                        )
                        nominalRangeDraft = formatNominalForUnits(effectiveMathKwh, boundedCanonical)
                    }
                }
            },
            label = {
                Text(
                    text = "Trip / Baseline Efficiency (${selectedUnit.label})",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            supportingText = {
                val minEff = String.format(Locale.US, "%.1f", minDisplayBound)
                val maxEff = String.format(Locale.US, "%.1f", maxDisplayBound)
                val defaultHint = modelDefaultKwh?.let {
                    "Default pack ${formatEvCompactDecimal(it)} kWh • "
                }.orEmpty()
                Text(
                    text = "${defaultHint}Valid $minEff–$maxEff ${selectedUnit.label}; blends with live trip burn.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = fieldColors,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("garage_ev_efficiency_${profile.id}")
        )

        // Low-Range Alert Thresholds (Amber & Red)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("garage_ev_thresholds_card_${profile.id}")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Low-Range Alert Thresholds",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                    }

                    val isDefaultEvConfig = evConfig.evUsableBatteryKwh == null &&
                        abs(evConfig.evBaselineMiPerKwh - EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH) < 0.05 &&
                        evConfig.evAmberRangeMiles == EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES &&
                        evConfig.evRedRangeMiles == EvVehicleConfig.DEFAULT_RED_RANGE_MILES

                    if (!isDefaultEvConfig) {
                        Surface(
                            enabled = !editsLocked,
                            onClick = {
                                if (editsLocked) return@Surface
                                val reset = evConfig.copy(
                                    evUsableBatteryKwh = null,
                                    evBaselineMiPerKwh = EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH,
                                    evAmberRangeMiles = EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES,
                                    evRedRangeMiles = EvVehicleConfig.DEFAULT_RED_RANGE_MILES
                                )
                                onSaveEvConfig(reset)
                                amberMilesSlider = EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES.toFloat()
                                redMilesSlider = EvVehicleConfig.DEFAULT_RED_RANGE_MILES.toFloat()
                                val defaultKwh = modelDefaultKwh
                                batteryKwhDraft = defaultKwh?.let { formatEvCompactDecimal(it) }.orEmpty()
                                efficiencyDraft = formatEfficiencyForUnits(
                                    EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH,
                                    selectedUnit
                                )
                                nominalRangeDraft = formatNominalForUnits(
                                    defaultKwh ?: EvVehicleConfig.DEFAULT_CROSSOVER_EV_USABLE_KWH,
                                    EvVehicleConfig.DEFAULT_BASELINE_MI_PER_KWH
                                )
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = colors.accent.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .alpha(if (editsLocked) 0.5f else 1f)
                                .testTag("garage_ev_reset_defaults_${profile.id}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "Reset",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.accent
                                )
                            }
                        }
                    }
                }

                // Amber Threshold Slider (default 50 mi / 80 km)
                val snappedAmberMi = (((amberMilesSlider + 2.5f) / 5f).toInt() * 5).coerceIn(
                    EvVehicleConfig.MIN_AMBER_RANGE_MILES,
                    EvVehicleConfig.MAX_AMBER_RANGE_MILES
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Amber Warning",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = EvAmberAlertColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, EvAmberAlertColor.copy(alpha = 0.7f))
                        ) {
                            Text(
                                text = formatEvThresholdDisplay(snappedAmberMi, useMetricUnits),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = EvAmberAlertColor,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                    .testTag("garage_ev_amber_value_${profile.id}")
                            )
                        }
                    }
                    Slider(
                        value = amberMilesSlider,
                        enabled = !editsLocked,
                        onValueChange = { raw ->
                            if (editsLocked) return@Slider
                            val nextAmber = (((raw + 2.5f) / 5f).toInt() * 5).coerceIn(
                                EvVehicleConfig.MIN_AMBER_RANGE_MILES,
                                EvVehicleConfig.MAX_AMBER_RANGE_MILES
                            )
                            amberMilesSlider = nextAmber.toFloat()
                            val nextRed = minOf(redMilesSlider.roundToInt(), nextAmber - 1)
                                .coerceIn(EvVehicleConfig.MIN_RED_RANGE_MILES, EvVehicleConfig.MAX_RED_RANGE_MILES)
                            if (nextRed.toFloat() != redMilesSlider) {
                                redMilesSlider = nextRed.toFloat()
                            }
                            if (nextAmber != evConfig.evAmberRangeMiles || nextRed != evConfig.evRedRangeMiles) {
                                onSaveEvConfig(
                                    evConfig.copy(
                                        evAmberRangeMiles = nextAmber,
                                        evRedRangeMiles = nextRed
                                    )
                                )
                            }
                        },
                        valueRange = EvVehicleConfig.MIN_AMBER_RANGE_MILES.toFloat()..EvVehicleConfig.MAX_AMBER_RANGE_MILES.toFloat(),
                        steps = 26,
                        colors = SliderDefaults.colors(
                            thumbColor = EvAmberAlertColor,
                            activeTrackColor = EvAmberAlertColor,
                            inactiveTrackColor = colors.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = "Amber low-range threshold ${formatEvThresholdDisplay(snappedAmberMi, useMetricUnits)}"
                            }
                            .testTag("garage_ev_amber_slider_${profile.id}")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatEvThresholdDisplay(EvVehicleConfig.MIN_AMBER_RANGE_MILES, useMetricUnits),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.textMuted
                        )
                        Text(
                            text = "${formatEvThresholdDisplay(EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES, useMetricUnits)} Default",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = if (snappedAmberMi == EvVehicleConfig.DEFAULT_AMBER_RANGE_MILES) {
                                EvAmberAlertColor
                            } else {
                                colors.textMuted
                            }
                        )
                        Text(
                            text = formatEvThresholdDisplay(EvVehicleConfig.MAX_AMBER_RANGE_MILES, useMetricUnits),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.textMuted
                        )
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = colors.divider)

                // Red Critical Threshold Slider (default 20 mi / 32 km; strictly < Amber)
                val maxAllowedRedMi = minOf(EvVehicleConfig.MAX_RED_RANGE_MILES, snappedAmberMi - 1)
                    .coerceAtLeast(EvVehicleConfig.MIN_RED_RANGE_MILES)
                val snappedRedMi = (((redMilesSlider + 2.5f) / 5f).toInt() * 5).coerceIn(
                    EvVehicleConfig.MIN_RED_RANGE_MILES,
                    maxAllowedRedMi
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Red Critical",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = EvRedAlertColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, EvRedAlertColor.copy(alpha = 0.7f))
                        ) {
                            Text(
                                text = formatEvThresholdDisplay(snappedRedMi, useMetricUnits),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = EvRedAlertColor,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                                    .testTag("garage_ev_red_value_${profile.id}")
                            )
                        }
                    }
                    Slider(
                        value = redMilesSlider.coerceIn(
                            EvVehicleConfig.MIN_RED_RANGE_MILES.toFloat(),
                            EvVehicleConfig.MAX_RED_RANGE_MILES.toFloat()
                        ),
                        enabled = !editsLocked,
                        onValueChange = { raw ->
                            if (editsLocked) return@Slider
                            val rawSnap = (((raw + 2.5f) / 5f).toInt() * 5).coerceIn(
                                EvVehicleConfig.MIN_RED_RANGE_MILES,
                                EvVehicleConfig.MAX_RED_RANGE_MILES
                            )
                            val clampedRed = minOf(rawSnap, snappedAmberMi - 1)
                                .coerceAtLeast(EvVehicleConfig.MIN_RED_RANGE_MILES)
                            redMilesSlider = clampedRed.toFloat()
                            if (clampedRed != evConfig.evRedRangeMiles) {
                                onSaveEvConfig(
                                    evConfig.copy(
                                        evAmberRangeMiles = snappedAmberMi,
                                        evRedRangeMiles = clampedRed
                                    )
                                )
                            }
                        },
                        valueRange = EvVehicleConfig.MIN_RED_RANGE_MILES.toFloat()..EvVehicleConfig.MAX_RED_RANGE_MILES.toFloat(),
                        steps = 18,
                        colors = SliderDefaults.colors(
                            thumbColor = EvRedAlertColor,
                            activeTrackColor = EvRedAlertColor,
                            inactiveTrackColor = colors.outline
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = "Red critical low-range threshold ${formatEvThresholdDisplay(snappedRedMi, useMetricUnits)}"
                            }
                            .testTag("garage_ev_red_slider_${profile.id}")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatEvThresholdDisplay(EvVehicleConfig.MIN_RED_RANGE_MILES, useMetricUnits),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.textMuted
                        )
                        Text(
                            text = "${formatEvThresholdDisplay(EvVehicleConfig.DEFAULT_RED_RANGE_MILES, useMetricUnits)} Default",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = if (snappedRedMi == EvVehicleConfig.DEFAULT_RED_RANGE_MILES) {
                                EvRedAlertColor
                            } else {
                                colors.textMuted
                            }
                        )
                        Text(
                            text = formatEvThresholdDisplay(EvVehicleConfig.MAX_RED_RANGE_MILES, useMetricUnits),
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = colors.textMuted
                        )
                    }
                }
            }
        }
    }
}

internal fun shouldShowAaWingOptInBanner(
    editsLocked: Boolean,
    isActiveVehicle: Boolean,
    savedVehicleCount: Int,
    snapshot: AaViewportDiagnosticsSnapshot?,
    draft: AaVehicleDisplayConfig
): Boolean {
    if (editsLocked) return false
    if (!isActiveVehicle && savedVehicleCount > 1) return false
    return snapshot?.detectedShape == AaDisplayShapeClass.RIGHT_WING_TEARDROP &&
        !draft.autoWingConfirmed &&
        draft.shapeOverride == AaDisplayShapeOverride.AUTO
}

internal fun formatAaViewportGeometryHint(
    snapshot: AaViewportDiagnosticsSnapshot?
): String? {
    val snap = snapshot?.takeIf { it.hasValidSurface } ?: return null
    return "${snap.sourceBadge} ${snap.surfaceWidthPx}×${snap.surfaceHeightPx} @ ${snap.surfaceDpi}dpi • ${snap.detectedShape.displayLabel}"
}

internal fun formatSignedTrimDp(valueDp: Int): String =
    String.format(Locale.US, "%+d dp", valueDp)

internal data class AaPresetPasteOutcome(
    val appliedProfile: VehicleProfile?,
    val statusMessage: String,
    val isError: Boolean
)

internal fun applyPastedAaTrimPreset(
    profile: VehicleProfile,
    rawClipboardText: String?
): AaPresetPasteOutcome {
    if (rawClipboardText.isNullOrBlank()) {
        return AaPresetPasteOutcome(
            appliedProfile = null,
            statusMessage = "Clipboard is empty — copy an AA trim preset JSON first.",
            isError = true
        )
    }
    return when (val decoded = AaVehicleDisplayConfig.PresetJsonCodec.decode(rawClipboardText)) {
        is AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Success -> {
            val updatedProfile = profile.withAaDisplayConfig(decoded.config)
            val hintSuffix = decoded.modelHint?.let { " ($it)" }.orEmpty()
            AaPresetPasteOutcome(
                appliedProfile = updatedProfile,
                statusMessage = "Applied AA trim preset$hintSuffix.",
                isError = false
            )
        }
        is AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Error -> {
            AaPresetPasteOutcome(
                appliedProfile = null,
                statusMessage = "Invalid trim preset: ${decoded.reason}",
                isError = true
            )
        }
    }
}

private fun readClipboardPresetTextSafely(context: Context): Result<String?> = runCatching {
    val mgr = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return@runCatching null
    if (!mgr.hasPrimaryClip()) return@runCatching null
    val item = mgr.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        ?: return@runCatching null
    val rawCharSeq = item.text ?: item.coerceToText(context)
    rawCharSeq?.let { seq ->
        val cap = AaVehicleDisplayConfig.PresetJsonCodec.MAX_CLIPBOARD_CHARS + 64
        if (seq.length > cap) {
            seq.subSequence(0, cap).toString()
        } else {
            seq.toString()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GarageAaDisplayTrimsSectionContent(
    profile: VehicleProfile,
    aaDraft: AaVehicleDisplayConfig,
    aaViewportSnapshot: AaViewportDiagnosticsSnapshot?,
    editsLocked: Boolean,
    context: Context,
    onCommitImmediate: (AaVehicleDisplayConfig) -> Unit,
    onStageDebounced: (AaVehicleDisplayConfig) -> Unit,
    onFlushPendingDraft: () -> Unit,
    onApplyFullProfileImmediate: (VehicleProfile) -> Unit
) {
    val colors = RadarTheme.colors
    var presetFeedbackMessage by remember(profile.id) { mutableStateOf<String?>(null) }
    var presetFeedbackIsError by remember(profile.id) { mutableStateOf(false) }
    val flushForProfileState = remember(profile.id) { mutableStateOf(onFlushPendingDraft) }.apply {
        value = onFlushPendingDraft
    }

    DisposableEffect(profile.id) {
        onDispose {
            flushForProfileState.value()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (editsLocked) 0.5f else 1f),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Live / Last-Seen geometry hint line when aaViewportSnapshot?.hasValidSurface == true
        val geometryHint = formatAaViewportGeometryHint(aaViewportSnapshot)
        if (geometryHint != null) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = geometryHint,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("garage_aa_geometry_hint_${profile.id}")
                )
            }
        }

        // 2a. AA Display Shape
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "AA Display Shape",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AaDisplayShapeOverride.entries.forEach { option ->
                    GarageAaModeOptionPill(
                        label = option.displayLabel,
                        selected = aaDraft.shapeOverride == option,
                        enabled = !editsLocked,
                        contentDesc = "AA Display Shape ${option.displayLabel}",
                        onClick = {
                            if (!editsLocked) {
                                onCommitImmediate(aaDraft.copy(shapeOverride = option))
                            }
                        },
                        modifier = Modifier.testTag("garage_aa_shape_${profile.id}_${option.name}")
                    )
                }
            }
        }

        // 2b. Auto-Detect Right-Wing Overhang confirmation toggle
        if (aaDraft.shapeOverride == AaDisplayShapeOverride.AUTO) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(
                            value = aaDraft.autoWingConfirmed,
                            enabled = !editsLocked,
                            role = Role.Switch,
                            onValueChange = { checked ->
                                if (!editsLocked) {
                                    onCommitImmediate(aaDraft.copy(autoWingConfirmed = checked))
                                }
                            }
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("garage_aa_auto_wing_toggle_${profile.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Use Right-Wing Overhang (Auto-Detect)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                    )
                    Switch(
                        checked = aaDraft.autoWingConfirmed,
                        onCheckedChange = null,
                        enabled = !editsLocked
                    )
                }
            }
        }

        // 2c. Session Bar
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Session Bar",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AaSessionBarMode.entries.forEach { option ->
                    GarageAaModeOptionPill(
                        label = option.displayLabel,
                        selected = aaDraft.sessionBarMode == option,
                        enabled = !editsLocked,
                        contentDesc = "Session Bar ${option.displayLabel}",
                        onClick = {
                            if (!editsLocked) {
                                onCommitImmediate(aaDraft.copy(sessionBarMode = option))
                            }
                        },
                        modifier = Modifier.testTag("garage_aa_session_bar_${profile.id}_${option.name}")
                    )
                }
            }
        }

        // 2d. Right Controls
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Right Controls",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AaRightControlsLayout.entries.forEach { option ->
                    GarageAaModeOptionPill(
                        label = option.displayLabel,
                        selected = aaDraft.rightControlsLayout == option,
                        enabled = !editsLocked,
                        contentDesc = "Right Controls ${option.displayLabel}",
                        onClick = {
                            if (!editsLocked) {
                                onCommitImmediate(aaDraft.copy(rightControlsLayout = option))
                            }
                        },
                        modifier = Modifier.testTag("garage_aa_right_controls_${profile.id}_${option.name}")
                    )
                }
            }
        }

        // 2e. Heading-Up Car Position (50f..80f, default 68) — hidden behind passenger gate (!editsLocked)
        if (!editsLocked) {
            GarageAaCarVerticalAnchorSliderCard(
                profileId = profile.id,
                aaDraft = aaDraft,
                editsLocked = editsLocked,
                onStageDebounced = onStageDebounced,
                onFlushPendingDraft = onFlushPendingDraft
            )
        }

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // 3. Compact -4 / -1 / +1 / +4 dp stepper rows
        GarageAaTrimStepperRow(
            profileId = profile.id,
            tagKey = "top_trim",
            title = "Top Hood / Bezel Trim",
            valueDp = aaDraft.topTrimDp,
            valueRange = AaVehicleDisplayConfig.TOP_TRIM_DP_RANGE,
            editsLocked = editsLocked,
            onStepTo = { next -> onStageDebounced(aaDraft.copy(topTrimDp = next)) }
        )
        GarageAaTrimStepperRow(
            profileId = profile.id,
            tagKey = "left_trim",
            title = "Left Edge Trim",
            valueDp = aaDraft.leftTrimDp,
            valueRange = AaVehicleDisplayConfig.LEFT_TRIM_DP_RANGE,
            editsLocked = editsLocked,
            onStepTo = { next -> onStageDebounced(aaDraft.copy(leftTrimDp = next)) }
        )
        GarageAaTrimStepperRow(
            profileId = profile.id,
            tagKey = "right_trim",
            title = "Right Edge / Wing Trim",
            valueDp = aaDraft.rightTrimDp,
            valueRange = AaVehicleDisplayConfig.RIGHT_TRIM_DP_RANGE,
            editsLocked = editsLocked,
            onStepTo = { next -> onStageDebounced(aaDraft.copy(rightTrimDp = next)) }
        )
        GarageAaTrimStepperRow(
            profileId = profile.id,
            tagKey = "bottom_trim",
            title = "Bottom Floor Trim",
            valueDp = aaDraft.bottomTrimDp,
            valueRange = AaVehicleDisplayConfig.BOTTOM_TRIM_DP_RANGE,
            editsLocked = editsLocked,
            onStepTo = { next -> onStageDebounced(aaDraft.copy(bottomTrimDp = next)) }
        )
        GarageAaTrimStepperRow(
            profileId = profile.id,
            tagKey = "dialog_offset_x",
            title = "Alert & Prompt Offset X",
            valueDp = aaDraft.dialogOffsetXDp,
            valueRange = AaVehicleDisplayConfig.DIALOG_OFFSET_X_DP_RANGE,
            editsLocked = editsLocked,
            onStepTo = { next -> onStageDebounced(aaDraft.copy(dialogOffsetXDp = next)) }
        )
        GarageAaTrimStepperRow(
            profileId = profile.id,
            tagKey = "dialog_offset_y",
            title = "Alert & Prompt Offset Y",
            valueDp = aaDraft.dialogOffsetYDp,
            valueRange = AaVehicleDisplayConfig.DIALOG_OFFSET_Y_DP_RANGE,
            editsLocked = editsLocked,
            onStepTo = { next -> onStageDebounced(aaDraft.copy(dialogOffsetYDp = next)) }
        )

        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // 4. Action row: Reset Trims (0 dp), Copy Trim Preset, Paste Trim Preset
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    if (!editsLocked) {
                        val reset = aaDraft.resetTrimsAndOffsetsToZero(keepModeOverrides = true)
                        onCommitImmediate(reset)
                        presetFeedbackMessage = "Reset all trims and dialog offsets to 0 dp."
                        presetFeedbackIsError = false
                    }
                },
                enabled = !editsLocked,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.outline),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("garage_aa_reset_trims_${profile.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.RestartAlt,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Reset Trims (0 dp)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    softWrap = false
                )
            }

            OutlinedButton(
                onClick = {
                    if (!editsLocked) {
                        val encoded = AaVehicleDisplayConfig.PresetJsonCodec.encode(
                            config = aaDraft,
                            modelHint = profile.avatarModel.name
                        )
                        val copyResult = BinderSafeClipboard.copyTextSafely(
                            context = context,
                            rawText = encoded,
                            label = "RadarHUD AA Trim Preset"
                        )
                        if (copyResult.copied) {
                            presetFeedbackMessage = "Copied AA trim preset JSON to clipboard."
                            presetFeedbackIsError = false
                        } else {
                            presetFeedbackMessage = "Unable to copy AA trim preset to clipboard."
                            presetFeedbackIsError = true
                        }
                    }
                },
                enabled = !editsLocked,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("garage_aa_copy_preset_${profile.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Copy Trim Preset",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false
                )
            }

            OutlinedButton(
                onClick = {
                    if (!editsLocked) {
                        readClipboardPresetTextSafely(context).fold(
                            onSuccess = { rawClipboardText ->
                                val outcome = applyPastedAaTrimPreset(profile, rawClipboardText)
                                if (outcome.appliedProfile != null) {
                                    onApplyFullProfileImmediate(outcome.appliedProfile)
                                }
                                presetFeedbackMessage = outcome.statusMessage
                                presetFeedbackIsError = outcome.isError
                            },
                            onFailure = {
                                presetFeedbackMessage = "Unable to read clipboard preset."
                                presetFeedbackIsError = true
                            }
                        )
                    }
                },
                enabled = !editsLocked,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("garage_aa_paste_preset_${profile.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.FileDownload,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Paste Trim Preset",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        val statusMsg = presetFeedbackMessage
        if (statusMsg != null) {
            Text(
                text = statusMsg,
                style = MaterialTheme.typography.bodySmall,
                color = if (presetFeedbackIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    colors.successAccent
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("garage_aa_preset_status_${profile.id}")
            )
        }
    }
}

@Composable
private fun GarageAaModeOptionPill(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) colors.accent else colors.outline
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = contentDesc }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.accent else colors.textPrimary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun GarageAaCarVerticalAnchorSliderCard(
    profileId: String,
    aaDraft: AaVehicleDisplayConfig,
    editsLocked: Boolean = false,
    onStageDebounced: (AaVehicleDisplayConfig) -> Unit,
    onFlushPendingDraft: () -> Unit
) {
    val colors = RadarTheme.colors
    val minPctFloat = AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT.toFloat()
    val maxPctFloat = AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT.toFloat()
    val sliderSteps =
        AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT -
            AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT - 1

    val initialPct = aaDraft.carVerticalAnchorPct.coerceIn(
        AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
        AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
    )
    var sliderDraftFloat by remember(profileId) {
        mutableFloatStateOf(initialPct.toFloat())
    }
    val snappedPct = sliderDraftFloat.roundToInt().coerceIn(
        AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
        AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
    )
    val isNonDefault = snappedPct != AaVehicleDisplayConfig.DEFAULT_CAR_VERTICAL_ANCHOR_PCT
    val formattedPct = "${snappedPct}%"

    val activePreview by RadarAppState.carVerticalAnchorPreview.collectAsState()
    val previewForProfile = activePreview?.takeIf { it.profileId == profileId }
    var isPreviewRunning by remember(profileId) { mutableStateOf(false) }

    LaunchedEffect(previewForProfile) {
        if (previewForProfile == null) {
            isPreviewRunning = false
        } else {
            val nowMs = SystemClock.uptimeMillis()
            val elapsedMs = (nowMs - previewForProfile.startedAtUptimeMs).coerceAtLeast(0L)
            val remainingMs = previewForProfile.totalDurationMs - elapsedMs
            if (remainingMs <= 0L) {
                isPreviewRunning = false
                if (RadarAppState.carVerticalAnchorPreview.value == previewForProfile) {
                    RadarAppState.clearCarVerticalAnchorPreview()
                }
            } else {
                isPreviewRunning = true
                delay(remainingMs)
                isPreviewRunning = false
                if (RadarAppState.carVerticalAnchorPreview.value == previewForProfile) {
                    RadarAppState.clearCarVerticalAnchorPreview()
                }
            }
        }
    }

    val aaDraftForProfileState = remember(profileId) { mutableStateOf(aaDraft) }.apply {
        value = aaDraft
    }
    val stageForProfileState = remember(profileId) { mutableStateOf(onStageDebounced) }.apply {
        value = onStageDebounced
    }
    val flushForProfileState = remember(profileId) { mutableStateOf(onFlushPendingDraft) }.apply {
        value = onFlushPendingDraft
    }

    LaunchedEffect(profileId, aaDraft.carVerticalAnchorPct) {
        val targetPct = aaDraft.carVerticalAnchorPct.coerceIn(
            AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
            AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
        )
        if (sliderDraftFloat.roundToInt() != targetPct) {
            sliderDraftFloat = targetPct.toFloat()
        }
    }

    DisposableEffect(profileId) {
        onDispose {
            val finalPct = sliderDraftFloat.roundToInt().coerceIn(
                AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
                AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
            )
            val currentDraft = aaDraftForProfileState.value
            if (finalPct != currentDraft.carVerticalAnchorPct) {
                stageForProfileState.value(currentDraft.copy(carVerticalAnchorPct = finalPct))
            }
            flushForProfileState.value()
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("garage_aa_car_anchor_container_$profileId")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Heading-Up Car Position",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isNonDefault) {
                        colors.accent.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isNonDefault) colors.accent.copy(alpha = 0.65f) else colors.outline
                    )
                ) {
                    Text(
                        text = formattedPct,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isNonDefault) colors.accent else colors.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("garage_aa_car_anchor_value_$profileId")
                    )
                }
            }

            Slider(
                value = sliderDraftFloat,
                onValueChange = { raw ->
                    val clamped = raw.coerceIn(minPctFloat, maxPctFloat)
                    sliderDraftFloat = clamped
                    val nextPct = clamped.roundToInt().coerceIn(
                        AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
                        AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
                    )
                    val currentDraft = aaDraftForProfileState.value
                    if (nextPct != currentDraft.carVerticalAnchorPct) {
                        stageForProfileState.value(currentDraft.copy(carVerticalAnchorPct = nextPct))
                    }
                },
                onValueChangeFinished = {
                    val nextPct = sliderDraftFloat.roundToInt().coerceIn(
                        AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
                        AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
                    )
                    sliderDraftFloat = nextPct.toFloat()
                    val currentDraft = aaDraftForProfileState.value
                    if (nextPct != currentDraft.carVerticalAnchorPct) {
                        stageForProfileState.value(currentDraft.copy(carVerticalAnchorPct = nextPct))
                    }
                },
                valueRange = minPctFloat..maxPctFloat,
                steps = sliderSteps,
                colors = SliderDefaults.colors(
                    thumbColor = colors.accent,
                    activeTrackColor = colors.accent,
                    inactiveTrackColor = colors.outline
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = "Heading-Up Car Position $formattedPct"
                    }
                    .testTag("garage_aa_car_anchor_slider_$profileId")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "50% (Centered)",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = colors.textMuted
                )
                Text(
                    text = "68% Default",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = if (!isNonDefault) colors.accent else colors.textMuted
                )
                Text(
                    text = "80% (Look-Ahead)",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = colors.textMuted
                )
            }

            val showPreviewActive = isPreviewRunning && previewForProfile != null
            val previewButtonLabel = if (isPreviewRunning && previewForProfile != null) {
                "Previewing ${previewForProfile.targetAnchorPct}%..."
            } else {
                "Preview Slide"
            }
            Spacer(modifier = Modifier.height(2.dp))
            OutlinedButton(
                onClick = {
                    if (!editsLocked) {
                        val currentDraft = aaDraftForProfileState.value
                        if (snappedPct != currentDraft.carVerticalAnchorPct) {
                            stageForProfileState.value(
                                currentDraft.copy(carVerticalAnchorPct = snappedPct)
                            )
                        }
                        flushForProfileState.value()
                        RadarAppState.triggerCarVerticalAnchorPreview(
                            profileId = profileId,
                            targetAnchorPct = snappedPct,
                            startedAtUptimeMs = SystemClock.uptimeMillis()
                        )
                    }
                },
                enabled = !editsLocked,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(
                    width = if (showPreviewActive) 1.5.dp else 1.dp,
                    color = if (showPreviewActive) {
                        colors.accent
                    } else {
                        colors.accent.copy(alpha = 0.6f)
                    }
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics {
                        contentDescription = "Heading-Up Car Position $previewButtonLabel"
                    }
                    .testTag("garage_aa_car_anchor_preview_$profileId")
            ) {
                Text(
                    text = previewButtonLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun GarageAaTrimStepperRow(
    profileId: String,
    tagKey: String,
    title: String,
    valueDp: Int,
    valueRange: IntRange,
    editsLocked: Boolean,
    onStepTo: (Int) -> Unit
) {
    val colors = RadarTheme.colors
    val formattedValue = formatSignedTrimDp(valueDp)
    val steps = listOf(
        -4 to "minus4",
        -1 to "minus1",
        1 to "plus1",
        4 to "plus4"
    )

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("garage_aa_stepper_${tagKey}_$profileId")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (valueDp != 0) {
                        colors.accent.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (valueDp != 0) colors.accent.copy(alpha = 0.65f) else colors.outline
                    )
                ) {
                    Text(
                        text = formattedValue,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (valueDp != 0) colors.accent else colors.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("garage_aa_stepper_${tagKey}_value_$profileId")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                steps.forEach { (delta, deltaTag) ->
                    val canStep = !editsLocked && (
                        if (delta < 0) valueDp > valueRange.first else valueDp < valueRange.last
                        )
                    val buttonLabel = if (delta > 0) "+$delta" else "$delta"
                    val buttonCd = "$title $buttonLabel dp"
                    Surface(
                        onClick = {
                            if (canStep) {
                                onStepTo((valueDp + delta).coerceIn(valueRange.first, valueRange.last))
                            }
                        },
                        enabled = canStep,
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (canStep) colors.accent.copy(alpha = 0.55f) else colors.outline
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .alpha(if (canStep) 1f else 0.45f)
                            .semantics { contentDescription = buttonCd }
                            .testTag("garage_aa_stepper_${tagKey}_${deltaTag}_$profileId")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = buttonLabel,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (canStep) colors.accent else colors.textMuted,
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
