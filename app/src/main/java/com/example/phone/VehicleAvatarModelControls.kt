package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.ConvertibleSoftTopColor
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.LucidRoofArchTrim
import com.example.state.LucidRoofStyle
import com.example.state.MustangBodyStyle
import com.example.state.MysteryVehicleVariant
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

/**
 * Model-conditional configuration sections rendered inside [VehicleAvatarGalleryCard]:
 * - Mustang Body Style (Fastback vs. Convertible) + Soft-Top Roof Color (Convertible only)
 * - BMW E93 body-color retractable hardtop note (strictly no roof-color picker)
 * - Shared Convertible Controls (Mustang Convertible & BMW E93): Cabin Interior Color,
 *   Convertible Roof mode (Auto Weather / Top Down / Top Up), and 45°F–80°F Min Temp slider
 * - Lucid Air Controls: Roof Style (Glass Canopy vs. Solid Metal) + Roof Arch Trim
 *   (Platinum Chrome vs. Stealth Dark)
 * - Ford Flex Controls: Roof Finish (Body-Color Vista Roof vs. Gloss Black) + Roof Rails
 * - Racing Stripes (Mach-E & Mustang only): 6 colors + None & signature quick presets
 * - Mystery (?) static placeholder note (Phase 3B2 animation deferred)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleAvatarModelControls(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit
) {
    val colors = RadarTheme.colors
    val model = appearance.model

    // Mystery (?) 5-Option Novelty Sub-Selector + "Test Animations" Preview Toggle (Phase 3B2)
    AnimatedVisibility(visible = model == VehicleAvatarModel.MYSTERY) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_mystery_section"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_mystery_section_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MysteryVehicleVariant.entries.forEach { variant ->
                        val selected = appearance.mysteryVehicleVariant == variant
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(
                                    appearance.copy(mysteryVehicleVariant = variant)
                                )
                            },
                            label = {
                                Text(
                                    text = variant.shortLabel,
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
                                .testTag("avatar_mystery_${variant.name.lowercase()}")
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val testEnabled = appearance.mysteryTestAnimationsEnabled
                FilterChip(
                    selected = testEnabled,
                    onClick = {
                        onUpdateAppearance(
                            appearance.copy(mysteryTestAnimationsEnabled = !testEnabled)
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (testEnabled) Icons.Default.Bolt else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    label = {
                        Text(
                            text = if (testEnabled) {
                                stringResource(R.string.avatar_mystery_test_animations_active)
                            } else {
                                stringResource(R.string.avatar_mystery_test_animations_label)
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFF7F1D1D).copy(alpha = 0.32f),
                        selectedLabelColor = Color(0xFFFCA5A5),
                        selectedLeadingIconColor = Color(0xFFF87171)
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = testEnabled,
                        borderColor = colors.outline,
                        selectedBorderColor = Color(0xFFEF4444)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("avatar_mystery_test_animations_toggle")
                )
                Text(
                    text = stringResource(R.string.avatar_mystery_test_animations_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }

    // Mustang Body Style Toggle (Fastback vs. Convertible) + Soft-Top Roof Color (Convertible only)
    AnimatedVisibility(visible = model == VehicleAvatarModel.MUSTANG) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_mustang_section"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_mustang_body_style_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MustangBodyStyle.entries.forEach { bodyStyle ->
                        val selected = appearance.mustangBodyStyle == bodyStyle
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(mustangBodyStyle = bodyStyle))
                            },
                            label = { Text(bodyStyle.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_mustang_body_${bodyStyle.name.lowercase()}")
                        )
                    }
                }
            }

            // Soft-Top Roof Color strictly visible in Convertible mode only
            AnimatedVisibility(visible = appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vehicle_avatar_soft_top_section"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.avatar_soft_top_color_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ConvertibleSoftTopColor.entries.forEach { topColor ->
                            val selected = appearance.convertibleSoftTopColor == topColor
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    onUpdateAppearance(appearance.copy(convertibleSoftTopColor = topColor))
                                },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(Color(topColor.baseArgb))
                                            .border(1.dp, colors.outline, CircleShape)
                                    )
                                },
                                label = { Text(topColor.displayName) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                    selectedLabelColor = colors.accent
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("avatar_soft_top_${topColor.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        }
    }

    // BMW E93 Hardtop Note (closed roof ALWAYS matches exterior paint — NO roof-color picker)
    AnimatedVisibility(visible = model == VehicleAvatarModel.BMW_E93) {
        Text(
            text = stringResource(R.string.avatar_bmw_hardtop_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_bmw_hardtop_note")
        )
    }

    // Shared Convertible Interior & Weather-Triggered Top Automation (Mustang Convertible & BMW E93)
    AnimatedVisibility(visible = appearance.isConvertibleActive) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_convertible_controls"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Cabin Interior Color
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.avatar_convertible_interior_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = appearance.convertibleInteriorColor.displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ConvertibleInteriorColor.entries.forEach { interior ->
                        val selected = appearance.convertibleInteriorColor == interior
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(convertibleInteriorColor = interior))
                            },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(Color(interior.swatchArgb))
                                        .border(1.dp, colors.outline, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = if (interior.isLightLeather) Color(0xFF0F172A) else Color.White,
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                            },
                            label = { Text(interior.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("avatar_interior_${interior.name.lowercase()}")
                        )
                    }
                }
            }

            // Convertible Roof Mode (Auto (Weather) / Top Down / Top Up)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_convertible_roof_mode_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ConvertibleRoofMode.entries.forEach { roofMode ->
                        val selected = appearance.convertibleRoofMode == roofMode
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(convertibleRoofMode = roofMode))
                            },
                            label = { Text(roofMode.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("avatar_roof_mode_${roofMode.name.lowercase()}")
                        )
                    }
                }
            }

            // Top-Down Min Temp Slider (45°F–80°F, default 56°F)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("avatar_convertible_temp_section"),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.avatar_convertible_min_temp_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = stringResource(
                            R.string.avatar_convertible_min_temp_value,
                            appearance.clampedConvertibleMinTempF
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.accent,
                        modifier = Modifier.testTag("avatar_convertible_min_temp_readout")
                    )
                }
                Slider(
                    value = appearance.clampedConvertibleMinTempF.toFloat(),
                    onValueChange = { raw ->
                        val snapped = raw.roundToInt().coerceIn(
                            VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F,
                            VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F
                        )
                        if (snapped != appearance.convertibleMinTempF) {
                            onUpdateAppearance(appearance.copy(convertibleMinTempF = snapped))
                        }
                    },
                    valueRange = VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F.toFloat()..
                        VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F.toFloat(),
                    steps = VehicleAvatarAppearance.MAX_CONVERTIBLE_TEMP_F -
                        VehicleAvatarAppearance.MIN_CONVERTIBLE_TEMP_F - 1,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.accent,
                        activeTrackColor = colors.accent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("avatar_convertible_min_temp_slider")
                )
                Text(
                    text = stringResource(
                        R.string.avatar_convertible_auto_caption,
                        appearance.clampedConvertibleMinTempF
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }
    }

    // Lucid Air Controls: Roof Style + Roof Arch Trim
    AnimatedVisibility(visible = model == VehicleAvatarModel.LUCID_AIR) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_lucid_section"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_lucid_roof_style_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LucidRoofStyle.entries.forEach { roofStyle ->
                        val selected = appearance.lucidRoofStyle == roofStyle
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(lucidRoofStyle = roofStyle))
                            },
                            label = { Text(roofStyle.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("avatar_lucid_roof_${roofStyle.name.lowercase()}")
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_lucid_roof_arch_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LucidRoofArchTrim.entries.forEach { archTrim ->
                        val selected = appearance.lucidRoofArchTrim == archTrim
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(lucidRoofArchTrim = archTrim))
                            },
                            label = { Text(archTrim.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("avatar_lucid_arch_${archTrim.name.lowercase()}")
                        )
                    }
                }
            }
        }
    }

    // Ford Flex Controls: Roof Finish (Body-Color Vista Roof vs. Gloss Black) + Roof Rails
    AnimatedVisibility(visible = model == VehicleAvatarModel.FLEX) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_flex_section"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_flex_roof_finish_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FlexRoofFinish.entries.forEach { finish ->
                        val selected = appearance.flexRoofFinish == finish
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(flexRoofFinish = finish))
                            },
                            label = { Text(finish.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_flex_roof_${finish.name.lowercase()}")
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.avatar_flex_roof_finish_vista_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.avatar_flex_roof_rails_label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FlexRoofRails.entries.forEach { rails ->
                        val selected = appearance.flexRoofRails == rails
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(flexRoofRails = rails))
                            },
                            label = { Text(rails.displayName) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_flex_rails_${rails.name.lowercase()}")
                        )
                    }
                }
            }
        }
    }

    // Racing Stripes — Strictly restricted to Mach-E and Mustang (6 colors + None)
    AnimatedVisibility(visible = model.supportsStripes) {
        val effectiveStripe = appearance.effectiveStripeStyle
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
                            onUpdateAppearance(appearance.copy(stripeStyle = stripe))
                        },
                        leadingIcon = if (stripe.stripeArgb != null) {
                            {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(Color(stripe.stripeArgb))
                                        .border(1.dp, colors.outline, CircleShape)
                                )
                            }
                        } else {
                            null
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
                val isWhiteBlue = appearance.effectivePaintColor == VehiclePaintColor.OXFORD_WHITE &&
                    effectiveStripe == VehicleStripeStyle.BLUE
                val isBlackGold = appearance.effectivePaintColor == VehiclePaintColor.SHADOW_BLACK &&
                    effectiveStripe == VehicleStripeStyle.GOLD

                FilterChip(
                    selected = isWhiteBlue,
                    onClick = {
                        onUpdateAppearance(
                            appearance.copy(
                                paintColor = VehiclePaintColor.OXFORD_WHITE,
                                stripeStyle = VehicleStripeStyle.BLUE
                            )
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
                        onUpdateAppearance(
                            appearance.copy(
                                paintColor = VehiclePaintColor.SHADOW_BLACK,
                                stripeStyle = VehicleStripeStyle.GOLD
                            )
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
