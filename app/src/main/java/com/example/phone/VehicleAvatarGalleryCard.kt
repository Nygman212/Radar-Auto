package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.overlays.MachEVehicleDrawable
import com.example.state.RadarHudSettings
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.RadarTheme

/**
 * Phone-only Vehicle & Color/Stripe Avatar Gallery inside Settings.
 * Completely hidden/inaccessible from Android Auto screens.
 *
 * Supports per-vehicle profiles (Default / Standalone, Mustang Mach-E, 2018 Ford Flex, plus
 * auto-discovered Bluetooth HFP / CarInfo vehicles) editable offline or live in-car.
 * Allows selecting from Mach-E, Mustang, Explorer, Bronco, and Ford Flex, 10 factory Ford paint
 * colors, and dual racing stripes (strictly restricted to Mustang Mach-E and Mustang).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleAvatarGalleryCard(
    settings: RadarHudSettings,
    onSaveSettings: (RadarHudSettings) -> Unit,
    editingProfile: VehicleProfile? = null,
    allProfiles: List<VehicleProfile> = emptyList(),
    activeProfileId: String? = null,
    connectedIdentity: VehicleIdentity? = null,
    onSelectProfileToEdit: ((String) -> Unit)? = null,
    onSaveVehicleProfile: ((VehicleProfile) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    var previewHeadlightsOn by remember { mutableStateOf(true) }

    val selectedModel = editingProfile?.avatarModel ?: settings.vehicleAvatarModel
    val selectedColor = editingProfile?.paintColor ?: settings.vehiclePaintColor
    val effectiveStripe = editingProfile?.effectiveStripeStyle ?: settings.effectiveVehicleStripeStyle

    val saveAvatarMutation: (VehicleAvatarModel, VehiclePaintColor, VehicleStripeStyle) -> Unit =
        { nextModel, nextColor, nextStripe ->
            val normalizedStripe = VehicleStripeStyle.normalizeForModel(nextModel, nextStripe)
            if (editingProfile != null && onSaveVehicleProfile != null) {
                onSaveVehicleProfile(
                    editingProfile.copy(
                        avatarModel = nextModel,
                        paintColor = nextColor,
                        stripeStyle = normalizedStripe
                    )
                )
            } else {
                onSaveSettings(
                    settings.copy(
                        vehicleAvatarModel = nextModel,
                        vehiclePaintColor = nextColor,
                        vehicleStripeStyle = normalizedStripe
                    )
                )
            }
        }

    val previewBitmap = remember(selectedModel, selectedColor, effectiveStripe, previewHeadlightsOn) {
        MachEVehicleDrawable.createBitmap(
            sizePx = 220,
            headlightsOn = previewHeadlightsOn,
            model = selectedModel,
            paintColor = selectedColor,
            stripeStyle = effectiveStripe,
            isDeadReckoning = false
        ).asImageBitmap()
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outline),
        modifier = modifier
            .fillMaxWidth()
            .testTag("vehicle_avatar_gallery_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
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
                        imageVector = Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.vehicle_avatar_gallery_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = if (editingProfile != null) {
                                stringResource(R.string.vehicle_profile_editing_caption, editingProfile.displayName)
                            } else {
                                stringResource(R.string.vehicle_avatar_gallery_subtitle)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                }
            }

            // Offline-editable saved vehicle profile selector strip
            if (allProfiles.isNotEmpty() && onSelectProfileToEdit != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.vehicle_profile_selector_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.testTag("vehicle_profile_selector_row")
                    ) {
                        allProfiles.forEach { profile ->
                            val isSelected = profile.id == editingProfile?.id
                            val isLiveConnected = connectedIdentity != null && profile.id == activeProfileId
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectProfileToEdit(profile.id) },
                                label = {
                                    Text(
                                        text = if (isLiveConnected) {
                                            "${profile.displayName} • Live"
                                        } else {
                                            profile.displayName
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                    selectedLabelColor = colors.accent
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("vehicle_profile_chip_${profile.id}")
                            )
                        }
                    }
                }
            }

            // Live Top-Down Vehicle Preview Stage — always dark cockpit surface (#0F172A)
            // across both Night / Headlights and Daytime DRL modes
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF0F172A),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vehicle_avatar_preview_stage")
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
                            .size(100.dp)
                            .testTag("vehicle_avatar_preview_image"),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = "${selectedModel.displayName} in ${selectedColor.displayName}",
                            modifier = Modifier.size(96.dp)
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = selectedModel.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFF8FAFC),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val stripeSuffix = if (effectiveStripe != VehicleStripeStyle.NONE) {
                            " • ${effectiveStripe.displayName}"
                        } else {
                            ""
                        }
                        Text(
                            text = "${selectedColor.displayName}$stripeSuffix",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1)
                        )
                        FilterChip(
                            selected = previewHeadlightsOn,
                            onClick = { previewHeadlightsOn = !previewHeadlightsOn },
                            label = {
                                Text(
                                    text = if (previewHeadlightsOn) {
                                        stringResource(R.string.vehicle_avatar_preview_night)
                                    } else {
                                        stringResource(R.string.vehicle_avatar_preview_day)
                                    },
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (previewHeadlightsOn) Icons.Default.NightlightRound else Icons.Default.LightMode,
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
                                .testTag("vehicle_avatar_headlight_preview_toggle")
                        )
                    }
                }
            }

            // 1. Model Picker (5 Models including Ford Flex)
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
                    VehicleAvatarModel.entries.forEach { model ->
                        val selected = model == selectedModel
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) colors.accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) colors.accent else colors.outline
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.RadioButton) {
                                    saveAvatarMutation(model, selectedColor, effectiveStripe)
                                }
                                .testTag("avatar_model_${model.name.lowercase()}")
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

            // 2. Factory Paint Swatches (10 Colors: 2 rows of 5)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        text = selectedColor.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                VehiclePaintColor.entries.chunked(5).forEach { rowColors ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        rowColors.forEach { paint ->
                            val isSelected = paint == selectedColor
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics { contentDescription = paint.displayName }
                                    .clip(CircleShape)
                                    .clickable(role = Role.RadioButton) {
                                        saveAvatarMutation(selectedModel, paint, effectiveStripe)
                                    }
                                    .testTag("avatar_color_${paint.name.lowercase()}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(if (isSelected) 38.dp else 32.dp)
                                        .clip(CircleShape)
                                        .background(Color(paint.baseArgb))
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
                                            tint = if (paint.isLightPaint) Color(0xFF0F172A) else Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Racing Stripes — Strictly restricted to Mustang Mach-E and Mustang
            AnimatedVisibility(visible = selectedModel.supportsStripes) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vehicle_avatar_stripes_section"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.vehicle_avatar_stripes_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VehicleStripeStyle.entries.forEach { stripe ->
                            val isSelected = stripe == effectiveStripe
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    saveAvatarMutation(selectedModel, selectedColor, stripe)
                                },
                                label = { Text(stripe.shortLabel) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                    selectedLabelColor = colors.accent
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("avatar_stripe_${stripe.name.lowercase()}")
                            )
                        }
                    }

                    // One-tap signature Mustang racing stripe combos
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isWhiteBlue = selectedColor == VehiclePaintColor.OXFORD_WHITE &&
                            effectiveStripe == VehicleStripeStyle.BLUE
                        val isBlackGold = selectedColor == VehiclePaintColor.SHADOW_BLACK &&
                            effectiveStripe == VehicleStripeStyle.GOLD

                        FilterChip(
                            selected = isWhiteBlue,
                            onClick = {
                                saveAvatarMutation(
                                    selectedModel,
                                    VehiclePaintColor.OXFORD_WHITE,
                                    VehicleStripeStyle.BLUE
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.vehicle_avatar_preset_white_blue),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_preset_white_blue")
                        )
                        FilterChip(
                            selected = isBlackGold,
                            onClick = {
                                saveAvatarMutation(
                                    selectedModel,
                                    VehiclePaintColor.SHADOW_BLACK,
                                    VehicleStripeStyle.GOLD
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.vehicle_avatar_preset_black_gold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_preset_black_gold")
                        )
                    }
                }
            }
        }
    }
}
