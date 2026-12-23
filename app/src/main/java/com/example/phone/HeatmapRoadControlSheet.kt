package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.HeatmapRoadControlPin
import com.example.state.RoadControlSource
import com.example.state.RoadControlType
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Compact Material 3 inspector sheet opened when tapping a Stop Sign or Traffic Light pin
 * on the Heatmap's opt-in Road Controls layer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeatmapRoadControlBottomSheet(
    pin: HeatmapRoadControlPin,
    onSwitchType: (HeatmapRoadControlPin) -> Unit,
    onConfirm: (HeatmapRoadControlPin) -> Unit,
    onDeleteAndIgnore: (HeatmapRoadControlPin) -> Unit,
    onDismiss: () -> Unit,
    onToggleRlcMrcdMute: (HeatmapRoadControlPin, Boolean) -> Unit = { _, _ -> },
    isPassengerMotionLocked: Boolean = false,
    onGuardPassengerEdit: ((() -> Unit) -> Unit)? = null,
    onDemoteRlcPromotion: (HeatmapRoadControlPin) -> Unit = {},
    onRestoreRlcPromotion: (HeatmapRoadControlPin) -> Unit = {}
) {
    val colors = RadarTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary
    ) {
        HeatmapRoadControlSheetContent(
            pin = pin,
            onSwitchType = onSwitchType,
            onConfirm = onConfirm,
            onDeleteAndIgnore = onDeleteAndIgnore,
            onDismiss = onDismiss,
            onToggleRlcMrcdMute = onToggleRlcMrcdMute,
            isPassengerMotionLocked = isPassengerMotionLocked,
            onGuardPassengerEdit = onGuardPassengerEdit,
            onDemoteRlcPromotion = onDemoteRlcPromotion,
            onRestoreRlcPromotion = onRestoreRlcPromotion,
            modifier = Modifier.navigationBarsPadding()
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HeatmapRoadControlSheetContent(
    pin: HeatmapRoadControlPin,
    onSwitchType: (HeatmapRoadControlPin) -> Unit,
    onConfirm: (HeatmapRoadControlPin) -> Unit,
    onDeleteAndIgnore: (HeatmapRoadControlPin) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onToggleRlcMrcdMute: (HeatmapRoadControlPin, Boolean) -> Unit = { _, _ -> },
    isPassengerMotionLocked: Boolean = false,
    onGuardPassengerEdit: ((() -> Unit) -> Unit)? = null,
    onDemoteRlcPromotion: (HeatmapRoadControlPin) -> Unit = {},
    onRestoreRlcPromotion: (HeatmapRoadControlPin) -> Unit = {}
) {
    val colors = RadarTheme.colors
    var showDeleteConfirmDialog by remember(pin.id) { mutableStateOf(false) }
    val mutationsEnabled = !(isPassengerMotionLocked && onGuardPassengerEdit == null)
    fun runGuardedMutation(action: () -> Unit) {
        if (!mutationsEnabled) return
        val guard = onGuardPassengerEdit
        if (guard != null) {
            guard(action)
        } else {
            action()
        }
    }
    val isStopSign = pin.controlType == RoadControlType.STOP_SIGN
    val switchLabel = if (isStopSign) {
        stringResource(R.string.road_control_switch_to_traffic_light)
    } else {
        stringResource(R.string.road_control_switch_to_stop_sign)
    }
    val coordLabel = String.format(Locale.US, "%.5f, %.5f", pin.latitude, pin.longitude)
    val displayTitle = pin.roadName.ifBlank { pin.controlType.label }
    val sourceColor = when (pin.source) {
        RoadControlSource.USER_LOCKED -> colors.successAccent
        RoadControlSource.LEARNED -> colors.accent
        RoadControlSource.OSM -> colors.textSecondary
    }
    val sourceBadgeLabel = when (pin.source) {
        RoadControlSource.USER_LOCKED -> "Manual / Locked"
        RoadControlSource.LEARNED -> "Verified"
        RoadControlSource.OSM -> "OSM / API"
    }
    val sourceStatusSummary = when {
        pin.userLocked -> "Local manual override • locked across OSM/API syncs"
        pin.source == RoadControlSource.OSM ->
            "Regional OSM / API map node • tap Confirm or Switch Type to save a local override"
        else -> "Verified local road control"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 18.dp)
            .testTag("road_control_inspector_sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header with crisp Stop Sign / Traffic Light glyph, road title, and close button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            RoadControlIconPreview(
                controlType = pin.controlType,
                modifier = Modifier.size(44.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (isStopSign) colors.dangerBg else colors.accentContainer
                    ) {
                        Text(
                            text = pin.controlType.label,
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isStopSign) colors.onDanger else colors.onAccentContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = sourceColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, sourceColor.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (pin.userLocked) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = sourceColor,
                                    modifier = Modifier.size(11.dp)
                                )
                            }
                            Text(
                                text = sourceBadgeLabel,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.labelSmall,
                                color = sourceColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("road_control_sheet_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close road control inspector",
                    tint = colors.textSecondary
                )
            }
        }

        // Compact metadata card: lock/source status & coordinates
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.cardElevated,
            border = BorderStroke(1.dp, colors.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = sourceStatusSummary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    modifier = Modifier.testTag("road_control_source_status_text")
                )
                Text(
                    text = coordLabel,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }

        // Motion lock safety notice when vehicle is moving > 5 mph
        if (isPassengerMotionLocked) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.warningAccent.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.65f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("road_control_motion_lock_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = colors.warningAccent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (onGuardPassengerEdit != null) {
                            "Driving > 5 mph • Passenger confirmation required to edit"
                        } else {
                            "Driving > 5 mph • Editing locked while moving"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary
                    )
                }
            }
        }

        // MRCD-Promoted Red-Light Camera verification card + 1-tap "Not a Camera" demote control
        if (pin.isMrcdPromotedRlc) {
            val confirmedPasses = pin.mrcdPassCount.coerceAtLeast(1)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.warningAccent.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("road_control_mrcd_promoted_rlc_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CameraAlt,
                            contentDescription = null,
                            tint = colors.warningAccent,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "MRCD Verified Red-Light Camera",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "$confirmedPasses confirmed MRCD pass(es)",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.warningAccent
                            )
                            Text(
                                text = "Auto-promoted from repeated MRCD alerts at this intersection.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { runGuardedMutation { onDemoteRlcPromotion(pin) } },
                        enabled = mutationsEnabled,
                        border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.75f)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("road_control_not_a_camera_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = null,
                            tint = colors.warningAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Not a Camera",
                            color = colors.warningAccent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Demoted RLC suppression card + 1-tap "Restore Camera" control
        if (pin.isDemotedFromRlc) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.cardElevated,
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("road_control_demoted_rlc_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = null,
                            tint = colors.textSecondary,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "Camera Promotion Suppressed",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary
                            )
                            Text(
                                text = "Kept as a standard Traffic Light and excluded from MRCD camera promotion.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { runGuardedMutation { onRestoreRlcPromotion(pin) } },
                        enabled = mutationsEnabled,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.75f)),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("road_control_restore_camera_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Restore,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Restore Camera",
                            color = colors.accent,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Co-located RLC + MRCD Lockout Toggle (shown only for TRAFFIC_LIGHT pins with an RLC <= 75 m)
        if (pin.hasCoLocatedRlcCamera) {
            val activeAccent = colors.accent
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (pin.isRlcMrcdMuted) {
                    activeAccent.copy(alpha = 0.12f)
                } else {
                    colors.cardElevated
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (pin.isRlcMrcdMuted) {
                        activeAccent.copy(alpha = 0.55f)
                    } else {
                        colors.outline
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("road_control_rlc_mrcd_card")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.VolumeOff,
                        contentDescription = null,
                        tint = if (pin.isRlcMrcdMuted) activeAccent else colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.road_control_mute_rlc_mrcd),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.textPrimary,
                                modifier = Modifier.align(Alignment.CenterVertically)
                            )
                            AnimatedVisibility(
                                visible = pin.isRlcMrcdMuted,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier.align(Alignment.CenterVertically)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = colors.successAccent.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, colors.successAccent.copy(alpha = 0.5f)),
                                    modifier = Modifier.testTag("road_control_mrcd_confirmed_badge")
                                ) {
                                    Text(
                                        text = stringResource(R.string.road_control_mrcd_confirmed_badge),
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.successAccent,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        val camLabel = pin.coLocatedCameraType?.label ?: "Red-Light Camera"
                        Text(
                            text = "$camLabel (≤75 m) • ${stringResource(R.string.road_control_mute_rlc_mrcd_subtitle)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    Switch(
                        checked = pin.isRlcMrcdMuted,
                        enabled = mutationsEnabled,
                        onCheckedChange = { checked ->
                            runGuardedMutation { onToggleRlcMrcdMute(pin, checked) }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onAccentContainer,
                            checkedTrackColor = activeAccent,
                            uncheckedThumbColor = colors.textSecondary,
                            uncheckedTrackColor = colors.card
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("road_control_mute_rlc_mrcd_switch")
                    )
                }
            }
        }

        HorizontalDivider(color = colors.divider)

        // Action 1: Switch Type (Stop Sign <-> Traffic Light) -> persists userLocked = true
        Button(
            onClick = { runGuardedMutation { onSwitchType(pin) } },
            enabled = mutationsEnabled,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer
            ),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("road_control_switch_type_button")
        ) {
            Icon(
                imageVector = Icons.Default.SwapHoriz,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = switchLabel,
                fontWeight = FontWeight.Bold
            )
        }

        // Action 2: Confirm -> locks current determination (userLocked = true)
        OutlinedButton(
            onClick = { runGuardedMutation { onConfirm(pin) } },
            enabled = mutationsEnabled,
            border = BorderStroke(1.dp, colors.successAccent.copy(alpha = 0.7f)),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("road_control_confirm_button")
        ) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                tint = colors.successAccent,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (pin.userLocked) {
                    "${stringResource(R.string.road_control_confirm_lock)} (Locked)"
                } else {
                    stringResource(R.string.road_control_confirm_lock)
                },
                color = colors.successAccent,
                fontWeight = FontWeight.Bold
            )
        }

        // Action 3: Delete & Ignore Spot -> guarded behind confirmation dialog (userDeleted = true tombstone ~25m)
        OutlinedButton(
            onClick = { runGuardedMutation { showDeleteConfirmDialog = true } },
            enabled = mutationsEnabled,
            border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.75f)),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("road_control_delete_ignore_button")
        ) {
            Icon(
                imageVector = Icons.Default.DeleteForever,
                contentDescription = null,
                tint = colors.dangerAccent,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.road_control_delete_ignore),
                color = colors.dangerAccent,
                fontWeight = FontWeight.Bold
            )
        }
    }

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = {
                Text(
                    text = "Delete & Ignore Spot?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "This spot will be hidden with a local tombstone (~25 m) so it stays suppressed across future OSM/API syncs, and any linked RLC/MRCD lockout here will be removed.",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmDialog = false
                        onDeleteAndIgnore(pin)
                    },
                    enabled = mutationsEnabled,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.dangerBg,
                        contentColor = colors.onDanger
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("road_control_delete_confirm_button")
                ) {
                    Text(
                        text = "Delete & Ignore",
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirmDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("road_control_delete_cancel_button")
                ) {
                    Text(
                        text = "Cancel",
                        color = colors.textSecondary
                    )
                }
            },
            modifier = Modifier.testTag("road_control_delete_confirm_dialog")
        )
    }
}

/**
 * Compact Material 3 dialog opened when long-pressing the zoomed-in Heatmap (>= 16.5x)
 * with no active road control within 25 m, letting the driver add a Stop Sign or Traffic Light
 * override with an optional offline-safe label.
 */
@Composable
fun HeatmapManualRoadControlInsertDialog(
    latitude: Double,
    longitude: Double,
    onConfirmInsert: (controlType: RoadControlType, roadName: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    var selectedType by remember { mutableStateOf(RoadControlType.STOP_SIGN) }
    var roadLabelInput by remember { mutableStateOf("") }
    val coordLabel = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.card,
        titleContentColor = colors.textPrimary,
        textContentColor = colors.textSecondary,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Add Road Control",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                Text(
                    text = coordLabel,
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    listOf(
                        RoadControlType.STOP_SIGN to "manual_road_control_type_stop_sign",
                        RoadControlType.TRAFFIC_LIGHT to "manual_road_control_type_traffic_light"
                    ).forEach { (type, tag) ->
                        val isSelected = selectedType == type
                        val accent = if (type == RoadControlType.STOP_SIGN) colors.dangerAccent else colors.accent
                        Surface(
                            onClick = { selectedType = type },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) accent.copy(alpha = 0.16f) else colors.cardElevated,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) accent else colors.outline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 72.dp)
                                .testTag(tag)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                RoadControlIconPreview(
                                    controlType = type,
                                    modifier = Modifier.size(30.dp)
                                )
                                Text(
                                    text = type.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = roadLabelInput,
                    onValueChange = { raw -> roadLabelInput = raw.take(64) },
                    singleLine = true,
                    label = {
                        Text(
                            text = "Road / Intersection (optional)",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    placeholder = {
                        Text(
                            text = "e.g., Main St & 5th Ave",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_road_control_road_name_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirmInsert(
                        selectedType,
                        roadLabelInput.trim().takeIf { it.isNotEmpty() }
                    )
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentContainer,
                    contentColor = colors.onAccentContainer
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("manual_road_control_save_button")
            ) {
                Text(
                    text = "Add ${selectedType.label}",
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("manual_road_control_cancel_button")
            ) {
                Text(
                    text = "Cancel",
                    color = colors.textSecondary
                )
            }
        },
        modifier = Modifier.testTag("manual_road_control_insert_dialog")
    )
}

@Composable
private fun RoadControlIconPreview(
    controlType: RoadControlType,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val s = size.minDimension
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        when (controlType) {
            RoadControlType.STOP_SIGN -> {
                fun octagon(radius: Float): Path = Path().apply {
                    for (i in 0 until 8) {
                        val rad = Math.toRadians(22.5 + i * 45.0)
                        val x = cx + (radius * cos(rad)).toFloat()
                        val y = cy + (radius * sin(rad)).toFloat()
                        if (i == 0) moveTo(x, y) else lineTo(x, y)
                    }
                    close()
                }
                drawPath(octagon(s * 0.46f), color = Color(0xF20F172A))
                drawPath(octagon(s * 0.405f), color = Color(0xFCF8FAFC))
                drawPath(octagon(s * 0.345f), color = Color(0xFFDC2626))
            }

            RoadControlType.TRAFFIC_LIGHT -> {
                drawRoundRect(
                    color = Color(0xF20A0F1C),
                    topLeft = Offset(cx - s * 0.29f, cy - s * 0.44f),
                    size = Size(s * 0.58f, s * 0.88f),
                    cornerRadius = CornerRadius(s * 0.19f, s * 0.19f)
                )
                drawRoundRect(
                    color = Color(0xEBE2E8F0),
                    topLeft = Offset(cx - s * 0.25f, cy - s * 0.40f),
                    size = Size(s * 0.50f, s * 0.80f),
                    cornerRadius = CornerRadius(s * 0.15f, s * 0.15f),
                    style = Stroke(width = (s * 0.045f).coerceAtLeast(1.2f))
                )
                drawRoundRect(
                    color = Color(0xFF18212F),
                    topLeft = Offset(cx - s * 0.22f, cy - s * 0.37f),
                    size = Size(s * 0.44f, s * 0.74f),
                    cornerRadius = CornerRadius(s * 0.12f, s * 0.12f)
                )
                val lensR = s * 0.095f
                val lampYs = listOf(cy - s * 0.225f, cy, cy + s * 0.225f)
                val lampColors = listOf(Color(0xFFEF4444), Color(0xFFF59E0B), Color(0xFF10B981))
                lampYs.forEachIndexed { idx, ly ->
                    drawCircle(color = Color(0xFF090D16), radius = lensR * 1.18f, center = Offset(cx, ly))
                    drawCircle(color = lampColors[idx], radius = lensR, center = Offset(cx, ly))
                }
            }
        }
    }
}
