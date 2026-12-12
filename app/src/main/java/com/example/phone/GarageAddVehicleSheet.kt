package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.state.MysteryAnimationFrame
import com.example.state.VehicleProfile
import com.example.ui.theme.RadarTheme

private val AddSheetPreviewBackdrop = Color(0xFF0A0E17)

/**
 * Modal bottom sheet launched from the Garage "Add Car" button so users can either:
 * 1. Create a blank Custom Vehicle (with all 10 Custom Bodies, Featured Models, Mystery, and color pickers), or
 * 2. Pick from the built-in Featured Vehicle Presets (Mustang Mach-E, Ford Mustang, 2018 Ford Flex,
 *    BMW E93, Lucid Air) on demand without pre-populating fresh installs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GarageAddVehicleSheet(
    existingProfiles: Map<String, VehicleProfile>,
    onAddCustomVehicle: () -> Unit,
    onAddPresetVehicle: (presetId: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val templates = remember { VehicleProfile.ADD_VEHICLE_PRESET_TEMPLATES }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary,
        modifier = Modifier.testTag("garage_add_vehicle_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.garage_add_sheet_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.garage_add_sheet_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("garage_add_sheet_close")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.garage_add_sheet_close_cd),
                        tint = colors.textSecondary
                    )
                }
            }

            // Custom Vehicle Action Row
            val customVehicleCd = stringResource(R.string.garage_add_custom_vehicle_cd)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.accent.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = onAddCustomVehicle)
                    .semantics { contentDescription = customVehicleCd }
                    .testTag("garage_add_custom_vehicle_option")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.accent.copy(alpha = 0.20f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.garage_add_custom_vehicle_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.garage_add_custom_vehicle_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.divider)

            Text(
                text = stringResource(R.string.garage_add_presets_section_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textSecondary
            )

            // Featured Vehicle Presets
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                templates.forEach { template ->
                    val alreadyInGarage = existingProfiles.containsKey(template.presetId)
                    GarageAddPresetTemplateRow(
                        template = template,
                        alreadyInGarage = alreadyInGarage,
                        onClick = { onAddPresetVehicle(template.presetId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun GarageAddPresetTemplateRow(
    template: VehicleProfile.PresetTemplate,
    alreadyInGarage: Boolean,
    onClick: () -> Unit
) {
    val colors = RadarTheme.colors
    val previewProfile = remember(template.presetId) { template.factory() }
    val appearance = remember(previewProfile) { previewProfile.toAvatarAppearance() }
    val rawBitmap = remember(appearance) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 96,
            headlightsOn = true,
            model = appearance.model,
            paintColor = appearance.effectivePaintColor,
            stripeStyle = appearance.effectiveStripeStyle,
            isDeadReckoning = false,
            appearance = appearance,
            convertibleTopDown = false,
            mysteryAnimationFrame = MysteryAnimationFrame.STATIC,
            compactMode = true
        )
    }
    val imageBitmap = remember(rawBitmap) {
        rawBitmap.takeIf { !it.isRecycled }?.asImageBitmap()
    }
    val rowCd = stringResource(R.string.garage_add_preset_row_cd, template.title)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = rowCd }
            .testTag("garage_add_preset_${template.presetId}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AddSheetPreviewBackdrop)
                    .border(1.dp, colors.outline, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (imageBitmap != null && !rawBitmap.isRecycled) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = null,
                        modifier = Modifier.size(42.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = template.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (alreadyInGarage) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = colors.cardElevated,
                            border = BorderStroke(1.dp, colors.outline)
                        ) {
                            Text(
                                text = stringResource(R.string.garage_add_preset_in_garage_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = template.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
