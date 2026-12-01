package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.service.VehicleProfileMonitor
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ClusterTelemetryMode
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.ModelPaintCatalog
import com.example.state.MustangBodyStyle
import com.example.state.MysteryAnimationFrame
import com.example.state.MysteryVehicleVariant
import com.example.state.PairedBtDevice
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.RadarTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private const val FORGET_HOLD_DURATION_MS = 1_500L
private const val FORGET_TICK_MS = 20L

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
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val appearance = remember(profile) { profile.toAvatarAppearance() }
    val convertibleTopDown = appearance.isConvertibleTopDown(ambientWeather)
    val guestDaysLeft = remember(profile.isRentalGuest, profile.lastConnectedAtMs) {
        profile.guestDaysRemaining()
    }

    val miniAvatarBitmap = remember(appearance, convertibleTopDown) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 112,
            headlightsOn = true,
            model = appearance.model,
            paintColor = appearance.effectivePaintColor,
            stripeStyle = appearance.effectiveStripeStyle,
            isDeadReckoning = false,
            appearance = appearance,
            convertibleTopDown = convertibleTopDown,
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC
        ).asImageBitmap()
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
        border = BorderStroke(width = if (isHighlighted) 1.5.dp else 1.dp, color = cardBorderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("garage_vehicle_card_${profile.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Collapsed header row: body tap expands/collapses; trailing up/down buttons are isolated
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
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Compact live mini-avatar in dark cockpit medallion
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF0F172A))
                            .border(1.dp, Color(0xFF334155), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = miniAvatarBitmap,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp)
                        )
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

                        // Last detector used line + always-open profile switch button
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
                                    text = profile.lastDetectorUsed?.takeIf { it.isNotBlank() }?.let { det ->
                                        stringResource(R.string.garage_last_detector_format, det)
                                    } ?: stringResource(R.string.garage_last_detector_none),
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
                        onRefreshPairedDevices = onRefreshPairedDevices
                    )
                }
            }
        }
    }
}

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
    showTopDivider: Boolean = true
) {
    val colors = RadarTheme.colors
    var previewHeadlightsOn by remember(profile.id) { mutableStateOf(true) }
    var mysteryPhaseTick by remember(profile.id) { mutableIntStateOf(0) }
    var nameDraft by remember(profile.id) { mutableStateOf(profile.displayName) }

    LaunchedEffect(profile.id, profile.displayName) {
        if (profile.displayName != nameDraft && nameDraft.trim() != profile.displayName) {
            nameDraft = profile.displayName
        }
    }

    val selectedModel = appearance.model
    val resolvedSwatch = appearance.resolvedPaintSwatch
    val effectiveStripe = appearance.effectiveStripeStyle

    val needsMysteryPreviewTicker = remember(appearance, previewHeadlightsOn) {
        MysteryAnimationFrame.needsAnimationTicker(
            appearance = appearance,
            speedMph = 0.0,
            hasLiveBogeyOrPoliceAlert = false,
            headlightsOn = previewHeadlightsOn,
            isPreviewCard = true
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

    val previewBitmap = remember(appearance, convertibleTopDown, previewHeadlightsOn, previewMysteryFrame) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 220,
            headlightsOn = previewHeadlightsOn,
            model = appearance.model,
            paintColor = appearance.effectivePaintColor,
            stripeStyle = appearance.effectiveStripeStyle,
            isDeadReckoning = false,
            appearance = appearance,
            convertibleTopDown = convertibleTopDown,
            mysteryAnimationFrame = previewMysteryFrame
        ).asImageBitmap()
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

    val previewSubtitle = when (selectedModel) {
        VehicleAvatarModel.MYSTERY -> when (appearance.mysteryVehicleVariant) {
            MysteryVehicleVariant.UFO -> when {
                !previewHeadlightsOn -> stringResource(R.string.avatar_mystery_ufo_day_subtitle)
                appearance.mysteryTestAnimationsEnabled -> stringResource(R.string.avatar_mystery_ufo_alert_subtitle)
                else -> stringResource(R.string.avatar_mystery_ufo_night_subtitle)
            }
            MysteryVehicleVariant.BATMOBILE -> if (appearance.mysteryTestAnimationsEnabled) {
                "Stage 3 Shock-Diamond Afterburner • Bat-Beacon"
            } else {
                "1966 Barris Silhouette • Pilot Nozzle Glow"
            }
            MysteryVehicleVariant.BLUESMOBILE -> if (appearance.mysteryTestAnimationsEnabled) {
                "Roof PA Loudspeaker • 3 Hz Red Beacon Active"
            } else {
                "Black & White Cruiser • Roof PA Loudspeaker"
            }
            MysteryVehicleVariant.WIENERMOBILE -> "Oscar Mayer Silhouette • Road Headlights & Taillights"
            MysteryVehicleVariant.TIME_MACHINE -> if (appearance.mysteryTestAnimationsEnabled) {
                "Brushed Stainless • Cyan Flux Surge (> 74 mph)"
            } else {
                "Brushed Stainless • Rear Vents & Cyan Flux Bands"
            }
        }
        VehicleAvatarModel.LUCID_AIR ->
            "${resolvedSwatch.displayName} • ${appearance.lucidRoofStyle.shortLabel} • ${appearance.lucidRoofArchTrim.shortLabel}"
        VehicleAvatarModel.FLEX -> {
            val railsPart = if (appearance.flexRoofRails.name != "NONE") {
                " • ${appearance.flexRoofRails.shortLabel} Rails"
            } else {
                ""
            }
            "${resolvedSwatch.displayName} • ${appearance.flexRoofFinish.shortLabel}$railsPart"
        }
        VehicleAvatarModel.BMW_E93 -> {
            val roofState = if (convertibleTopDown) {
                "Top Down (${appearance.convertibleInteriorColor.shortLabel})"
            } else {
                "Hardtop Up"
            }
            "${resolvedSwatch.displayName} • $roofState"
        }
        VehicleAvatarModel.MUSTANG -> {
            val stripeSuffix = if (effectiveStripe != VehicleStripeStyle.NONE) {
                " • ${effectiveStripe.displayName}"
            } else {
                ""
            }
            val convSuffix = if (appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) {
                if (convertibleTopDown) {
                    " • Top Down (${appearance.convertibleInteriorColor.shortLabel})"
                } else {
                    " • ${appearance.convertibleSoftTopColor.shortLabel} Top"
                }
            } else {
                ""
            }
            "${resolvedSwatch.displayName}$stripeSuffix$convSuffix"
        }
        else -> {
            val stripeSuffix = if (effectiveStripe != VehicleStripeStyle.NONE) {
                " • ${effectiveStripe.displayName}"
            } else {
                ""
            }
            "${resolvedSwatch.displayName}$stripeSuffix"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .padding(bottom = 16.dp)
            .testTag("garage_vehicle_editor_${profile.id}"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (showTopDivider) {
            HorizontalDivider(thickness = 1.dp, color = colors.divider)
        }

        // 1. Live Dark Cockpit Preview Stage
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF0F172A),
            border = BorderStroke(1.dp, Color(0xFF334155)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("garage_preview_stage_${profile.id}")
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
                    Box(
                        modifier = Modifier.size(boxSize),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = "$previewTitle in ${resolvedSwatch.displayName}",
                            modifier = Modifier.size(imgSize)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = previewTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFF8FAFC),
                            maxLines = 2,
                            softWrap = true,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = previewSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1),
                            maxLines = 3,
                            softWrap = true,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (appearance.isConvertibleActive &&
                            appearance.convertibleRoofMode == ConvertibleRoofMode.AUTO_WEATHER
                        ) {
                            val weatherBadgeText = when {
                                ambientWeather == null ->
                                    stringResource(R.string.avatar_weather_pending_badge)
                                ambientWeather.isPrecipitating ->
                                    stringResource(
                                        R.string.avatar_weather_rain_top_up_badge,
                                        ambientWeather.temperatureF.roundToInt()
                                    )
                                convertibleTopDown ->
                                    stringResource(
                                        R.string.avatar_weather_top_down_badge,
                                        ambientWeather.temperatureF.roundToInt()
                                    )
                                else ->
                                    stringResource(
                                        R.string.avatar_weather_cool_top_up_badge,
                                        ambientWeather.temperatureF.roundToInt()
                                    )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (convertibleTopDown) Color(0xFF14532D) else Color(0xFF1E293B),
                                border = BorderStroke(
                                    1.dp,
                                    if (convertibleTopDown) Color(0xFF22C55E) else Color(0xFF475569)
                                )
                            ) {
                                Text(
                                    text = weatherBadgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (convertibleTopDown) Color(0xFFDCFCE7) else Color(0xFFCBD5E1),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        FilterChip(
                            selected = previewHeadlightsOn,
                            onClick = { previewHeadlightsOn = !previewHeadlightsOn },
                            label = {
                                Text(
                                    text = stringResource(
                                        if (previewHeadlightsOn) {
                                            R.string.vehicle_avatar_preview_night
                                        } else {
                                            R.string.vehicle_avatar_preview_day
                                        }
                                    ),
                                    style = MaterialTheme.typography.labelSmall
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
                                containerColor = Color(0xFF1E293B),
                                labelColor = Color(0xFFE2E8F0),
                                iconColor = Color(0xFFFBBF24),
                                selectedContainerColor = Color(0xFF1E3A5F),
                                selectedLabelColor = Color(0xFFE0F2FE),
                                selectedLeadingIconColor = Color(0xFF38BDF8)
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = previewHeadlightsOn,
                                borderColor = Color(0xFF475569),
                                selectedBorderColor = Color(0xFF38BDF8)
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("garage_headlight_toggle_${profile.id}")
                        )
                    }
                }
            }
        }

        // 2. Vehicle Display Name
        OutlinedTextField(
            value = nameDraft,
            onValueChange = { updated ->
                nameDraft = updated
                val trimmed = updated.trim()
                if (trimmed.isNotEmpty() && trimmed != profile.displayName) {
                    onSaveProfile(profile.copy(displayName = trimmed))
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

        // 3. Avatar Model Picker
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.vehicle_avatar_model_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                VehicleAvatarModel.primarySelectorEntries.forEach { model ->
                    val selected = model == selectedModel
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) {
                            colors.accent.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        border = BorderStroke(
                            width = if (selected) 1.5.dp else 1.dp,
                            color = if (selected) colors.accent else colors.outline
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.RadioButton) {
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
                            }
                            .testTag("garage_model_${profile.id}_${model.name.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = model.shortName,
                                style = MaterialTheme.typography.labelMedium,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 4. Model-Filtered Factory Paint Swatches (Hidden for Mystery)
        AnimatedVisibility(visible = selectedModel != VehicleAvatarModel.MYSTERY) {
            val modelSwatches = remember(selectedModel) {
                ModelPaintCatalog.swatchesFor(selectedModel)
            }
            val columnsPerRow = if (modelSwatches.size == 8) 4 else 5
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.vehicle_avatar_paint_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = resolvedSwatch.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                modelSwatches.chunked(columnsPerRow).forEach { rowSwatches ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        rowSwatches.forEach { swatch ->
                            val isSelected = swatch.paintColor == appearance.effectivePaintColor
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics { contentDescription = swatch.displayName }
                                    .clip(CircleShape)
                                    .clickable(role = Role.RadioButton) {
                                        saveAppearanceMutation(
                                            appearance.copy(paintColor = swatch.paintColor)
                                        )
                                    }
                                    .testTag("garage_color_${profile.id}_${swatch.paintColor.name.lowercase()}"),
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
            }
        }

        // 5. Racing Stripes & Model-Specific Phase 3 Controls
        VehicleAvatarModelControls(
            appearance = appearance,
            onUpdateAppearance = saveAppearanceMutation
        )

        // 6. Per-Vehicle Map Icon Scale [1.0x / 1.25x / 1.5x] & Hazard & Police Icon Scale [1.0x – 4.0x]
        val currentScale = profile.effectiveMapIconScale()
        val defaultScale = VehicleProfile.defaultMapIconScaleForModel(profile.avatarModel)
        val currentHazardScale = profile.effectiveHazardIconScale()
        var hazardSliderPosition by remember(profile.id, currentHazardScale) {
            mutableFloatStateOf(currentHazardScale)
        }
        val formattedHazardScale = VehicleProfile.formatHazardIconScale(hazardSliderPosition)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.garage_map_scale_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VehicleProfile.MAP_ICON_SCALE_OPTIONS.forEach { option ->
                        val selected = kotlin.math.abs(currentScale - option) < 0.01f
                        val isDefaultOption = kotlin.math.abs(defaultScale - option) < 0.01f
                        val label = when {
                            option == VehicleProfile.MAP_ICON_SCALE_STANDARD -> "1.0x"
                            option == VehicleProfile.MAP_ICON_SCALE_MEDIUM -> "1.25x"
                            else -> "1.5x"
                        }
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
                color = MaterialTheme.colorScheme.surfaceContainer,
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
        }

        // 7. Per-Vehicle Instrument Cluster Telemetry Mode (Auto / Gated / Full-Trip)
        val resolvedClusterCaption = VehicleProfileClassifier.describeResolution(
            telemetryMode = profile.clusterTelemetryMode,
            profile = profile,
            identity = if (isActiveVehicle) connectedIdentity else null
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Navigation,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.cluster_telemetry_mode_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                }
                SolidStatusBadge(
                    text = profile.clusterTelemetryMode.shortLabel,
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("garage_cluster_mode_row_${profile.id}"),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ClusterTelemetryMode.entries.forEach { mode ->
                    val selected = profile.clusterTelemetryMode == mode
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
                                onSaveProfile(profile.copy(clusterTelemetryMode = mode))
                            }
                            .testTag("garage_cluster_mode_${profile.id}_${mode.name.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = mode.shortLabel,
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
            }
            Text(
                text = resolvedClusterCaption,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.testTag("garage_cluster_mode_caption_${profile.id}")
            )
        }

        // 8. Garage / Guest Pin Toggle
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

        // 8. Bluetooth Binding Selector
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

        // 9. 1.5-Second Hold-to-Confirm "Forget Vehicle" Button
        HoldToForgetVehicleButton(
            vehicleName = profile.displayName,
            canForget = !isActiveVehicle,
            onConfirmedForget = onForgetVehicle,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("garage_forget_button_${profile.id}")
        )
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
