package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.ConvertibleSoftTopColor
import com.example.state.CustomColorHexUtils
import com.example.state.FlexRoofFinish
import com.example.state.FlexRoofRails
import com.example.state.GenericRoofStyle
import com.example.state.HeadlightTemp
import com.example.state.LucidRoofArchTrim
import com.example.state.LucidRoofStyle
import com.example.state.MustangBodyStyle
import com.example.state.MysteryVehicleVariant
import com.example.state.PaintFinish
import com.example.state.PickupBedLength
import com.example.state.PickupCabStyle
import com.example.state.ReactiveAlertHaloMode
import com.example.state.RiderHelmetColor
import com.example.state.RoofCargoBoxStyle
import com.example.state.SunroofPanelType
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

internal enum class ModelPickerTab {
    CUSTOM_BODIES,
    FEATURED_MODELS
}

/**
 * Shared theme-aware collapsible section card used across the Multi-Open Garage Vehicle Editor.
 * Matches the `Reactive Effects` collapsible card style: single-line title, compact active-value
 * summary subtitle in `colors.accent`, expand/collapse chevron, and `Modifier.animateContentSize()`.
 */
@Composable
internal fun GarageCollapsibleEditorSection(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    sectionTestTag: String,
    headerTestTag: String,
    summaryTestTag: String,
    bodyTestTag: String,
    modifier: Modifier = Modifier,
    highlightBorderColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = RadarTheme.colors
    val borderColor = when {
        highlightBorderColor != null -> highlightBorderColor
        expanded -> colors.accent
        else -> colors.outline
    }
    val borderWidth = if (expanded || highlightBorderColor != null) 1.5.dp else 1.dp

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(width = borderWidth, color = borderColor),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag(sectionTestTag)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = onToggleExpanded)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag(headerTestTag),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag(summaryTestTag)
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    tint = colors.textSecondary
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 14.dp)
                        .testTag(bodyTestTag),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content
                )
            }
        }
    }
}

/**
 * Clean 2-tab Model Picker strip for Phone Garage Editor (`GarageVehicleCard`) and
 * Settings Vehicle Avatar Studio (`VehicleAvatarGalleryCard`):
 * - Tab 1: "Custom Bodies" (10 modular generic archetypes)
 * - Tab 2: "Featured Models" (Mach-E, Mustang, Ford Flex, BMW E93, Lucid Air)
 * - Trailing "?" (Mystery) button at the end of the tab strip.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleModelTwoTabPicker(
    selectedModel: VehicleAvatarModel,
    onSelectModel: (VehicleAvatarModel) -> Unit,
    modelChipTagPrefix: String,
    tabTagPrefix: String,
    showHeaderTitle: Boolean = true
) {
    val colors = RadarTheme.colors
    var activeTab by remember {
        mutableStateOf(
            if (selectedModel.isFeaturedModel) {
                ModelPickerTab.FEATURED_MODELS
            } else {
                ModelPickerTab.CUSTOM_BODIES
            }
        )
    }

    LaunchedEffect(selectedModel) {
        when {
            selectedModel.isFeaturedModel -> activeTab = ModelPickerTab.FEATURED_MODELS
            selectedModel.isGenericArchetype -> activeTab = ModelPickerTab.CUSTOM_BODIES
        }
    }

    val isMysterySelected = selectedModel == VehicleAvatarModel.MYSTERY
    val tabModels = remember(activeTab) {
        when (activeTab) {
            ModelPickerTab.CUSTOM_BODIES -> VehicleAvatarModel.genericArchetypeEntries
            ModelPickerTab.FEATURED_MODELS -> VehicleAvatarModel.featuredModels
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHeaderTitle) {
            Text(
                text = stringResource(R.string.vehicle_avatar_model_label),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
        }

        // Compact 2-Tab Strip + trailing "?" (Mystery) button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${tabTagPrefix}_strip"),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val isCustomTabSelected = activeTab == ModelPickerTab.CUSTOM_BODIES && !isMysterySelected
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isCustomTabSelected) {
                    colors.accent.copy(alpha = 0.20f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = BorderStroke(
                    width = if (isCustomTabSelected) 1.5.dp else 1.dp,
                    color = if (isCustomTabSelected) colors.accent else colors.outline
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Tab) {
                        activeTab = ModelPickerTab.CUSTOM_BODIES
                        if (isMysterySelected) {
                            onSelectModel(VehicleAvatarModel.genericArchetypeEntries.first())
                        }
                    }
                    .testTag("${tabTagPrefix}_custom_bodies")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "Custom Bodies",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isCustomTabSelected) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isCustomTabSelected) colors.accent else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val isFeaturedTabSelected = activeTab == ModelPickerTab.FEATURED_MODELS && !isMysterySelected
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isFeaturedTabSelected) {
                    colors.accent.copy(alpha = 0.20f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = BorderStroke(
                    width = if (isFeaturedTabSelected) 1.5.dp else 1.dp,
                    color = if (isFeaturedTabSelected) colors.accent else colors.outline
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Tab) {
                        activeTab = ModelPickerTab.FEATURED_MODELS
                        if (isMysterySelected) {
                            onSelectModel(VehicleAvatarModel.featuredModels.first())
                        }
                    }
                    .testTag("${tabTagPrefix}_featured_models")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "Featured Models",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isFeaturedTabSelected) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isFeaturedTabSelected) colors.accent else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Trailing "?" (Mystery) button at the end of the strip
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isMysterySelected) {
                    colors.accent.copy(alpha = 0.22f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = BorderStroke(
                    width = if (isMysterySelected) 1.5.dp else 1.dp,
                    color = if (isMysterySelected) colors.accent else colors.outline
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.RadioButton) {
                        onSelectModel(VehicleAvatarModel.MYSTERY)
                    }
                    .testTag("${modelChipTagPrefix}_mystery")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = VehicleAvatarModel.MYSTERY.shortName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isMysterySelected) colors.accent else colors.textPrimary
                    )
                }
            }
        }

        // Active Tab Model Chips
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabModels.forEach { model ->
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
                            onSelectModel(model)
                        }
                        .testTag("${modelChipTagPrefix}_${model.name.lowercase()}")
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
}

/**
 * Shared subtitle builder for the live Dark Cockpit Preview Stage across
 * `GarageVehicleCard` and `VehicleAvatarGalleryCard`.
 */
@Composable
internal fun buildVehicleAvatarPreviewSubtitle(
    appearance: VehicleAvatarAppearance,
    convertibleTopDown: Boolean,
    previewHeadlightsOn: Boolean
): String {
    val selectedModel = appearance.model
    val resolvedSwatch = appearance.resolvedPaintSwatch
    val effectiveStripe = appearance.effectiveStripeStyle

    val paintWithFinishLabel = "${resolvedSwatch.displayName} (${appearance.paintFinish.shortLabel})"

    return when (selectedModel) {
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
            "$paintWithFinishLabel • ${appearance.lucidRoofStyle.shortLabel} • ${appearance.lucidRoofArchTrim.shortLabel}"
        VehicleAvatarModel.FLEX -> {
            val railsPart = if (appearance.flexRoofRails != FlexRoofRails.NONE) {
                " • ${appearance.flexRoofRails.shortLabel} Rails"
            } else {
                ""
            }
            "$paintWithFinishLabel • ${appearance.flexRoofFinish.shortLabel}$railsPart"
        }
        VehicleAvatarModel.BMW_E93 -> {
            val roofState = if (convertibleTopDown) {
                "Top Down (${appearance.convertibleInteriorColor.shortLabel})"
            } else {
                "Hardtop Up"
            }
            "$paintWithFinishLabel • $roofState"
        }
        VehicleAvatarModel.MUSTANG -> {
            val stripeSuffix = if (effectiveStripe != VehicleStripeStyle.NONE) {
                " • ${appearance.resolvedStripeDisplayName}"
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
            "$paintWithFinishLabel$stripeSuffix$convSuffix"
        }
        VehicleAvatarModel.CONVERTIBLE -> {
            val roofState = if (convertibleTopDown) {
                "Top Down (${appearance.convertibleInteriorColor.shortLabel})"
            } else {
                "${appearance.convertibleSoftTopColor.shortLabel} Top"
            }
            val stripeSuffix = if (effectiveStripe != VehicleStripeStyle.NONE) {
                " • ${appearance.resolvedStripeShortLabel} Stripes"
            } else {
                ""
            }
            "$paintWithFinishLabel • $roofState$stripeSuffix"
        }
        VehicleAvatarModel.PICKUP_TRUCK -> {
            val bedMode = if (appearance.specialModEnabled) "Tonneau Cover" else "Open Bed"
            val roofSuffix = when (appearance.effectiveGenericRoofStyle) {
                GenericRoofStyle.SUNROOF -> if (convertibleTopDown && !appearance.isRoofCargoBoxBlockingSunroof) {
                    " • ${appearance.sunroofPanelType.shortLabel} Sunroof Open (${appearance.convertibleInteriorColor.shortLabel})"
                } else {
                    " • ${appearance.sunroofPanelType.shortLabel} Sunroof"
                }
                GenericRoofStyle.GLOSS_BLACK -> " • Gloss Black Roof"
                else -> ""
            }
            val stripeSuffix = if (effectiveStripe != VehicleStripeStyle.NONE) {
                " • ${appearance.resolvedStripeDisplayName}"
            } else {
                ""
            }
            "$paintWithFinishLabel • ${appearance.pickupCabStyle.shortLabel} • ${appearance.pickupBedLength.shortLabel}$roofSuffix • $bedMode$stripeSuffix"
        }
        VehicleAvatarModel.MOTORCYCLE -> {
            val stripePart = if (effectiveStripe != VehicleStripeStyle.NONE) {
                " • ${appearance.resolvedStripeShortLabel} Accent"
            } else {
                ""
            }
            "$paintWithFinishLabel • ${appearance.riderHelmetColor.shortLabel} Helmet$stripePart"
        }
        else -> {
            val parts = mutableListOf(paintWithFinishLabel)
            if (selectedModel.supportsGenericRoofSelector) {
                when (val roofStyle = appearance.effectiveGenericRoofStyle) {
                    GenericRoofStyle.SUNROOF -> {
                        parts += if (convertibleTopDown && !appearance.isRoofCargoBoxBlockingSunroof) {
                            "${appearance.sunroofPanelType.shortLabel} Sunroof Open (${appearance.convertibleInteriorColor.shortLabel})"
                        } else {
                            "${appearance.sunroofPanelType.shortLabel} Sunroof"
                        }
                    }
                    else -> parts += "${roofStyle.shortLabel} Roof"
                }
            }
            if (selectedModel.supportsRoofCargoBox &&
                appearance.effectiveRoofCargoBoxStyle != RoofCargoBoxStyle.NONE
            ) {
                parts += "${appearance.effectiveRoofCargoBoxStyle.shortLabel} Cargo Box"
            } else if (selectedModel.supportsGenericRoofRails &&
                appearance.effectiveRoofRails != FlexRoofRails.NONE
            ) {
                parts += "${appearance.effectiveRoofRails.shortLabel} Rails"
            }
            val modLabel = selectedModel.specialModLabel
            if (modLabel != null && appearance.specialModEnabled) {
                parts += modLabel
            }
            if (selectedModel.supportsStripes && effectiveStripe != VehicleStripeStyle.NONE) {
                parts += appearance.resolvedStripeDisplayName
            }
            parts.joinToString(" • ")
        }
    }
}

/**
 * Per-Vehicle Paint Finish Selector (`GLOSS` | `MATTE` | `METALLIC`, default `GLOSS`).
 * Placed inside Section 1 (**Color & Finish**) directly above Factory Paint Color swatches.
 */
@Composable
internal fun VehiclePaintFinishSelector(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit
) {
    val colors = RadarTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vehicle_avatar_paint_finish_section"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Paint Finish",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Text(
                text = appearance.paintFinish.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("vehicle_avatar_selected_paint_finish")
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PaintFinish.entries.forEach { finish ->
                val selected = appearance.paintFinish == finish
                FilterChip(
                    selected = selected,
                    onClick = {
                        onUpdateAppearance(appearance.copy(paintFinish = finish))
                    },
                    label = {
                        Text(
                            text = finish.displayName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                        selectedLabelColor = colors.accent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("avatar_paint_finish_${finish.name.lowercase()}")
                )
            }
        }
    }
}

/**
 * Racing Stripes / Motorcycle Accent Stripe swatches, `+ Custom` HSV wheel/hex picker,
 * and Mustang / Mach-E quick presets (`White + Blue Stripes`, `Black + Gold Stripes`).
 * Placed inside Section 2 (**Stripes**).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleStripesSectionContent(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit
) {
    val colors = RadarTheme.colors
    val model = appearance.model
    val effectiveStripe = appearance.effectiveStripeStyle
    val isMotorcycle = model == VehicleAvatarModel.MOTORCYCLE
    val showClassicMustangMachEPresets =
        model == VehicleAvatarModel.MUSTANG || model == VehicleAvatarModel.MACH_E
    var showCustomStripeColorDialog by remember { mutableStateOf(false) }
    val isCustomStripeActive = appearance.isCustomStripeColorActive
    val customStripeHexDisplay = appearance.normalizedCustomStripeColorHex
        ?: CustomColorHexUtils.DEFAULT_CUSTOM_STRIPE_HEX

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vehicle_avatar_stripes_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isMotorcycle) {
                    "Accent Stripe"
                } else {
                    stringResource(R.string.vehicle_avatar_stripes_label)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Text(
                text = appearance.resolvedStripeDisplayName,
                style = MaterialTheme.typography.labelMedium,
                color = colors.accent,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("vehicle_avatar_selected_stripe_name")
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            VehicleStripeStyle.standardSwatches.forEach { stripe ->
                val isSelected = !isCustomStripeActive && stripe == effectiveStripe
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        onUpdateAppearance(
                            appearance.copy(
                                stripeStyle = stripe,
                                customStripeColorHex = null
                            )
                        )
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

            // "+ Custom" swatch tile in unified Racing Stripe row
            CustomColorSwatchTile(
                isSelected = isCustomStripeActive,
                activeHex = appearance.normalizedCustomStripeColorHex,
                label = if (isCustomStripeActive) {
                    "+ Custom ($customStripeHexDisplay)"
                } else {
                    "+ Custom"
                },
                contentDesc = "Custom racing stripe color picker",
                onClick = { showCustomStripeColorDialog = true },
                testTag = "avatar_stripe_custom"
            )
        }

        if (showClassicMustangMachEPresets) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val isWhiteBlue = !appearance.isCustomBodyColorActive &&
                    !isCustomStripeActive &&
                    appearance.effectivePaintColor == VehiclePaintColor.OXFORD_WHITE &&
                    effectiveStripe == VehicleStripeStyle.BLUE
                val isBlackGold = !appearance.isCustomBodyColorActive &&
                    !isCustomStripeActive &&
                    appearance.effectivePaintColor == VehiclePaintColor.SHADOW_BLACK &&
                    effectiveStripe == VehicleStripeStyle.GOLD

                FilterChip(
                    selected = isWhiteBlue,
                    onClick = {
                        onUpdateAppearance(
                            appearance.copy(
                                paintColor = VehiclePaintColor.OXFORD_WHITE,
                                customBodyColorHex = null,
                                stripeStyle = VehicleStripeStyle.BLUE,
                                customStripeColorHex = null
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
                                customBodyColorHex = null,
                                stripeStyle = VehicleStripeStyle.GOLD,
                                customStripeColorHex = null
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

    if (showCustomStripeColorDialog) {
        VehicleCustomColorPickerDialog(
            title = if (isMotorcycle) "Custom Accent Stripe Color" else "Custom Racing Stripe Color",
            initialHex = customStripeHexDisplay,
            isBodyPaintPreview = false,
            onDismiss = { showCustomStripeColorDialog = false },
            onApplyHex = { normalizedHex ->
                showCustomStripeColorDialog = false
                onUpdateAppearance(
                    appearance.copy(
                        stripeStyle = VehicleStripeStyle.CUSTOM,
                        customStripeColorHex = normalizedHex
                    )
                )
            },
            tagPrefix = "avatar_stripe_picker"
        )
    }
}

/**
 * Body-style and sub-variant selectors placed inside Section 3 (**Vehicle Model**) directly below
 * [VehicleModelTwoTabPicker]:
 * - Mustang Body Style (`Fastback` vs. `Convertible`)
 * - Pickup Truck Cab Style (`Crew Cab` / `Regular Cab`) & Bed Length (`Short Bed` / `Long Bed`)
 * - Mystery (`?`) 5-option novelty sub-selector + `Test Animations` preview toggle
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleModelBodyVariantSectionContent(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit,
    includeMustangSoftTopSelectorInline: Boolean = false
) {
    val colors = RadarTheme.colors
    val model = appearance.model

    // Mystery (?) 5-Option Novelty Sub-Selector + "Test Animations" Preview Toggle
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

    // Mustang Body Style Toggle (Fastback vs. Convertible)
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

            if (includeMustangSoftTopSelectorInline) {
                AnimatedVisibility(visible = appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) {
                    SoftTopColorSelectorSection(
                        appearance = appearance,
                        onUpdateAppearance = onUpdateAppearance
                    )
                }
            }
        }
    }

    // Pickup Truck Cab Style (Crew Cab / Regular Cab) & Bed Length (Short Bed / Long Bed)
    AnimatedVisibility(visible = model.supportsPickupCabAndBed) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_pickup_section"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Cab Style",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PickupCabStyle.entries.forEach { cab ->
                        val selected = appearance.pickupCabStyle == cab
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(pickupCabStyle = cab))
                            },
                            label = { Text(cab.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_pickup_cab_${cab.name.lowercase()}")
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Bed Length",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PickupBedLength.entries.forEach { bed ->
                        val selected = appearance.pickupBedLength == bed
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(pickupBedLength = bed))
                            },
                            label = { Text(bed.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("avatar_pickup_bed_${bed.name.lowercase()}")
                        )
                    }
                }
            }
        }
    }
}

/**
 * True when the active vehicle model / body style has at least one control belonging to
 * Section 4 (**Roof, Trim & Cabin**).
 */
internal fun hasRoofTrimCabinControls(appearance: VehicleAvatarAppearance): Boolean {
    val model = appearance.model
    if (model == VehicleAvatarModel.MYSTERY) return false
    return (model == VehicleAvatarModel.MUSTANG && appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) ||
        model == VehicleAvatarModel.CONVERTIBLE ||
        model == VehicleAvatarModel.BMW_E93 ||
        model == VehicleAvatarModel.LUCID_AIR ||
        model == VehicleAvatarModel.FLEX ||
        model.supportsGenericRoofSelector ||
        model.supportsGenericRoofRails ||
        model.supportsRoofCargoBox ||
        model.supportsSpecialMod ||
        model.supportsRiderHelmetColor ||
        appearance.isConvertibleActive
}

/**
 * Compact active-value summary subtitle for the **Roof, Trim & Cabin** collapsible section header.
 */
internal fun buildRoofTrimCabinSummary(
    appearance: VehicleAvatarAppearance,
    convertibleTopDown: Boolean
): String {
    val model = appearance.model
    val parts = mutableListOf<String>()

    when (model) {
        VehicleAvatarModel.MUSTANG -> {
            if (appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE) {
                parts += "${appearance.convertibleSoftTopColor.shortLabel} Top"
                parts += appearance.convertibleInteriorColor.shortLabel
                parts += if (convertibleTopDown) "Top Down" else appearance.convertibleRoofMode.labelFor(isSunroof = false)
            }
        }
        VehicleAvatarModel.CONVERTIBLE -> {
            parts += "${appearance.convertibleSoftTopColor.shortLabel} Top"
            parts += appearance.convertibleInteriorColor.shortLabel
            parts += if (convertibleTopDown) "Top Down" else appearance.convertibleRoofMode.labelFor(isSunroof = false)
        }
        VehicleAvatarModel.BMW_E93 -> {
            parts += if (convertibleTopDown) "Top Down" else "Hardtop Up"
            parts += appearance.convertibleInteriorColor.shortLabel
        }
        VehicleAvatarModel.LUCID_AIR -> {
            parts += appearance.lucidRoofStyle.shortLabel
            parts += appearance.lucidRoofArchTrim.shortLabel
        }
        VehicleAvatarModel.FLEX -> {
            parts += appearance.flexRoofFinish.shortLabel
            if (appearance.flexRoofRails != FlexRoofRails.NONE) {
                parts += "${appearance.flexRoofRails.shortLabel} Rails"
            }
        }
        VehicleAvatarModel.MOTORCYCLE -> {
            parts += "${appearance.riderHelmetColor.shortLabel} Helmet"
        }
        else -> {
            if (model.supportsGenericRoofSelector) {
                val roofStyle = appearance.effectiveGenericRoofStyle
                if (roofStyle == GenericRoofStyle.SUNROOF) {
                    parts += "${appearance.sunroofPanelType.shortLabel} Sunroof"
                    parts += appearance.convertibleInteriorColor.shortLabel
                } else {
                    parts += "${roofStyle.shortLabel} Roof"
                }
            }
            if (model.supportsRoofCargoBox && appearance.effectiveRoofCargoBoxStyle != RoofCargoBoxStyle.NONE) {
                parts += "${appearance.effectiveRoofCargoBoxStyle.shortLabel} Box"
            } else if (model.supportsGenericRoofRails && appearance.effectiveRoofRails != FlexRoofRails.NONE) {
                parts += "${appearance.effectiveRoofRails.shortLabel} Rails"
            }
            if (model == VehicleAvatarModel.PICKUP_TRUCK) {
                parts += if (appearance.specialModEnabled) "Tonneau Cover" else "Open Bed"
            } else if (model.supportsSpecialMod && appearance.specialModEnabled) {
                model.specialModLabel?.let { parts += it }
            }
        }
    }

    return if (parts.isEmpty()) "Standard" else parts.joinToString(" • ")
}

/**
 * Roof finish/color, sunroof, roof rails, cargo box, special exterior mod, motorcycle helmet,
 * cabin interior, weather-automated top slider, and `Preview Open` controls.
 * Placed inside Section 4 (**Roof, Trim & Cabin**).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleRoofTrimCabinSectionContent(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit,
    previewOpenRoof: Boolean = false,
    onTogglePreviewOpenRoof: ((Boolean) -> Unit)? = null,
    includeMustangSoftTopSelector: Boolean = true
) {
    val colors = RadarTheme.colors
    val model = appearance.model
    val resolvedSwatch = appearance.resolvedPaintSwatch

    // Mustang Convertible Soft-Top Roof Color
    if (includeMustangSoftTopSelector) {
        AnimatedVisibility(
            visible = model == VehicleAvatarModel.MUSTANG &&
                appearance.mustangBodyStyle == MustangBodyStyle.CONVERTIBLE
        ) {
            SoftTopColorSelectorSection(
                appearance = appearance,
                onUpdateAppearance = onUpdateAppearance
            )
        }
    }

    // Generic Convertible / Roadster Soft-Top Roof Color Selector
    AnimatedVisibility(visible = model == VehicleAvatarModel.CONVERTIBLE) {
        SoftTopColorSelectorSection(
            appearance = appearance,
            onUpdateAppearance = onUpdateAppearance
        )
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

    // Shared Convertible Interior & Weather-Triggered Top Automation (Mustang Convertible, BMW E93 & Convertible / Roadster)
    AnimatedVisibility(visible = appearance.isConvertibleActive) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_convertible_controls"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CabinInteriorAndWeatherControlsSection(
                appearance = appearance,
                onUpdateAppearance = onUpdateAppearance,
                isSunroof = false,
                showPreviewOpenChip = model == VehicleAvatarModel.CONVERTIBLE && onTogglePreviewOpenRoof != null,
                previewOpenRoof = previewOpenRoof,
                onTogglePreviewOpenRoof = onTogglePreviewOpenRoof
            )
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

    // Modular Generic Roof Style Selector (Solid / Gloss Black / Sunroof / Pano, filtered per body style)
    // + Weather-Automated Sunroof Controls when GenericRoofStyle.SUNROOF is selected
    AnimatedVisibility(visible = model.supportsGenericRoofSelector) {
        val supportedRoofs = model.supportedGenericRoofStyles
        val activeRoof = appearance.effectiveGenericRoofStyle
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_generic_roof_section"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Roof Style",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    supportedRoofs.forEach { roofStyle ->
                        val selected = activeRoof == roofStyle
                        FilterChip(
                            selected = selected,
                            onClick = {
                                onUpdateAppearance(appearance.copy(genericRoofStyle = roofStyle))
                            },
                            label = { Text(roofStyle.shortLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                selectedLabelColor = colors.accent
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("avatar_generic_roof_${roofStyle.name.lowercase()}")
                        )
                    }
                }
            }

            // Weather-Automated Sunroof Controls (Sunroof Panel Type, Cabin Interior, Preview Open & Weather Control)
            AnimatedVisibility(visible = appearance.isSunroofWeatherActive) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vehicle_avatar_sunroof_controls"),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Sunroof Panel",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SunroofPanelType.entries.forEach { panelType ->
                                val selected = appearance.sunroofPanelType == panelType
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onUpdateAppearance(appearance.copy(sunroofPanelType = panelType))
                                    },
                                    label = {
                                        Text(
                                            text = panelType.displayName,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                        selectedLabelColor = colors.accent
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("avatar_sunroof_panel_${panelType.name.lowercase()}")
                                )
                            }
                        }
                    }

                    CabinInteriorAndWeatherControlsSection(
                        appearance = appearance,
                        onUpdateAppearance = onUpdateAppearance,
                        isSunroof = true,
                        showPreviewOpenChip = onTogglePreviewOpenRoof != null,
                        previewOpenRoof = previewOpenRoof,
                        onTogglePreviewOpenRoof = onTogglePreviewOpenRoof
                    )
                }
            }
        }
    }

    // Modular Generic Roof Rails Selector
    AnimatedVisibility(visible = model.supportsGenericRoofRails) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_generic_rails_section"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Roof Rails",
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
                            .testTag("avatar_generic_rails_${rails.name.lowercase()}")
                    )
                }
            }
        }
    }

    // Modular Roof Cargo Box Selector
    AnimatedVisibility(visible = model.supportsRoofCargoBox) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_cargo_box_section"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Roof Cargo Box",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RoofCargoBoxStyle.entries.forEach { cargoStyle ->
                    val selected = appearance.roofCargoBoxStyle == cargoStyle
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateAppearance(appearance.copy(roofCargoBoxStyle = cargoStyle))
                        },
                        label = {
                            Text(
                                text = cargoStyle.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                            selectedLabelColor = colors.accent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("avatar_cargo_box_${cargoStyle.name.lowercase()}")
                    )
                }
            }
        }
    }

    // Archetype-Specific Special Mod Toggle (Hot Hatch, Sports Coupe, Muscle Car, SUV / 4x4, Pickup Truck)
    AnimatedVisibility(visible = model.supportsSpecialMod) {
        val modLabel = model.specialModLabel ?: "Special Mod"
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_special_mod_section"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (model == VehicleAvatarModel.PICKUP_TRUCK) {
                Text(
                    text = "Cargo Bed Cover",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = !appearance.specialModEnabled,
                        onClick = {
                            onUpdateAppearance(appearance.copy(specialModEnabled = false))
                        },
                        label = { Text("Open Bed", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                            selectedLabelColor = colors.accent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("avatar_pickup_bed_open")
                    )
                    FilterChip(
                        selected = appearance.specialModEnabled,
                        onClick = {
                            onUpdateAppearance(appearance.copy(specialModEnabled = true))
                        },
                        label = { Text("Tonneau Cover", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                            selectedLabelColor = colors.accent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("avatar_pickup_bed_tonneau")
                    )
                }
            } else {
                Text(
                    text = "Exterior Mod",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                FilterChip(
                    selected = appearance.specialModEnabled,
                    onClick = {
                        onUpdateAppearance(
                            appearance.copy(specialModEnabled = !appearance.specialModEnabled)
                        )
                    },
                    leadingIcon = if (appearance.specialModEnabled) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    } else {
                        null
                    },
                    label = {
                        Text(
                            text = modLabel,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                        selectedLabelColor = colors.accent
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("avatar_special_mod_toggle")
                )
            }
        }
    }

    // Motorcycle Rider Helmet Color Selector
    AnimatedVisibility(visible = model.supportsRiderHelmetColor) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_rider_helmet_section"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Rider Helmet Color",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = appearance.riderHelmetColor.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RiderHelmetColor.entries.forEach { helmetColor ->
                    val selected = appearance.riderHelmetColor == helmetColor
                    val dotArgb = helmetColor.resolveArgb(resolvedSwatch)
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateAppearance(appearance.copy(riderHelmetColor = helmetColor))
                        },
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(Color(dotArgb))
                                    .border(1.dp, colors.outline, CircleShape)
                            )
                        },
                        label = { Text(helmetColor.shortLabel) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                            selectedLabelColor = colors.accent
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("avatar_rider_helmet_${helmetColor.name.lowercase()}")
                    )
                }
            }
        }
    }
}

/**
 * Per-Vehicle 3-Way Headlight Beam Temperature Selector (`Cool LED` / `Warm Halogen` / `French Yellow`).
 * Placed inside Section 6 (**Map Scale & Storage**) in the Garage editor (and rendered in `VehicleAvatarModelControls`
 * for `VehicleAvatarGalleryCard`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleHeadlightBeamTempSectionContent(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit
) {
    val colors = RadarTheme.colors
    val model = appearance.model
    val supportsHeadlightBeam = model != VehicleAvatarModel.MYSTERY ||
        appearance.mysteryVehicleVariant.usesAutomotiveHeadlights

    AnimatedVisibility(visible = supportsHeadlightBeam) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vehicle_avatar_headlight_temp_section"),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Headlight Beam",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = appearance.headlightTemp.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HeadlightTemp.entries.forEach { temp ->
                    val selected = appearance.headlightTemp == temp
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateAppearance(appearance.copy(headlightTemp = temp))
                        },
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(Color(temp.beamMidArgb))
                                    .border(1.dp, colors.outline, CircleShape)
                            )
                        },
                        label = { Text(temp.shortLabel) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                            selectedLabelColor = colors.accent
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("avatar_headlight_temp_${temp.name.lowercase()}")
                    )
                }
            }
        }
    }
}

/**
 * Full model-conditional configuration sections rendered inside [VehicleAvatarGalleryCard]
 * (Settings Vehicle Map Avatar Studio).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleAvatarModelControls(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit,
    previewOpenRoof: Boolean = false,
    onTogglePreviewOpenRoof: ((Boolean) -> Unit)? = null,
    testReactiveEffectsActive: Boolean = false,
    onToggleTestReactiveEffects: ((Boolean) -> Unit)? = null,
    includeBodyVariantControls: Boolean = true
) {
    val model = appearance.model

    if (includeBodyVariantControls) {
        VehicleModelBodyVariantSectionContent(
            appearance = appearance,
            onUpdateAppearance = onUpdateAppearance,
            includeMustangSoftTopSelectorInline = false
        )
    }

    AnimatedVisibility(visible = model != VehicleAvatarModel.MYSTERY) {
        VehiclePaintFinishSelector(
            appearance = appearance,
            onUpdateAppearance = onUpdateAppearance
        )
    }

    AnimatedVisibility(visible = model.supportsStripes) {
        VehicleStripesSectionContent(
            appearance = appearance,
            onUpdateAppearance = onUpdateAppearance
        )
    }

    VehicleRoofTrimCabinSectionContent(
        appearance = appearance,
        onUpdateAppearance = onUpdateAppearance,
        previewOpenRoof = previewOpenRoof,
        onTogglePreviewOpenRoof = onTogglePreviewOpenRoof,
        includeMustangSoftTopSelector = true
    )

    VehicleHeadlightBeamTempSectionContent(
        appearance = appearance,
        onUpdateAppearance = onUpdateAppearance
    )

    AnimatedVisibility(visible = appearance.supportsReactiveEffects) {
        VehicleReactiveEffectsSection(
            appearance = appearance,
            onUpdateAppearance = onUpdateAppearance,
            testReactiveEffectsActive = testReactiveEffectsActive,
            onToggleTestReactiveEffects = onToggleTestReactiveEffects
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VehicleReactiveEffectsSection(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit,
    testReactiveEffectsActive: Boolean,
    onToggleTestReactiveEffects: ((Boolean) -> Unit)?,
    expandedOverride: Boolean? = null,
    onToggleExpandedOverride: (() -> Unit)? = null
) {
    val colors = RadarTheme.colors
    var internalExpanded by remember(appearance.model) { mutableStateOf(false) }
    val expanded = expandedOverride ?: internalExpanded
    val onToggleExpanded: () -> Unit = {
        if (onToggleExpandedOverride != null) {
            onToggleExpandedOverride()
        } else {
            internalExpanded = !internalExpanded
        }
    }

    val activeSummaryLabel = remember(
        appearance.reactiveBrakeLightsEnabled,
        appearance.reactiveAlertHaloMode,
        appearance.reactiveSlipstreamEnabled,
        appearance.clampedReactiveSlipstreamMinMph
    ) {
        val parts = mutableListOf<String>()
        if (appearance.reactiveBrakeLightsEnabled) parts += "Brake"
        if (appearance.reactiveAlertHaloMode != ReactiveAlertHaloMode.OFF) {
            parts += appearance.reactiveAlertHaloMode.shortLabel
        }
        if (appearance.reactiveSlipstreamEnabled) {
            parts += "Aero ${appearance.clampedReactiveSlipstreamMinMph}+ mph"
        }
        if (parts.isEmpty()) "All Off" else parts.joinToString(" • ")
    }

    GarageCollapsibleEditorSection(
        title = stringResource(R.string.avatar_reactive_effects_title),
        summary = activeSummaryLabel,
        expanded = expanded,
        onToggleExpanded = onToggleExpanded,
        sectionTestTag = "vehicle_avatar_reactive_effects_section",
        headerTestTag = "vehicle_avatar_reactive_effects_header",
        summaryTestTag = "vehicle_avatar_reactive_effects_summary",
        bodyTestTag = "vehicle_avatar_reactive_effects_body",
        highlightBorderColor = if (testReactiveEffectsActive) Color(0xFFEF4444) else null
    ) {
        // Temporary "Test Effects" chip (Phone Garage preview card ONLY; never mutates saved state)
        if (onToggleTestReactiveEffects != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = testReactiveEffectsActive,
                    onClick = {
                        onToggleTestReactiveEffects(!testReactiveEffectsActive)
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (testReactiveEffectsActive) {
                                Icons.Default.Bolt
                            } else {
                                Icons.Default.PlayArrow
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(
                                if (testReactiveEffectsActive) {
                                    R.string.avatar_reactive_test_effects_active
                                } else {
                                    R.string.avatar_reactive_test_effects_label
                                }
                            ),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Color(0xFF7F1D1D).copy(alpha = 0.32f),
                        selectedLabelColor = Color(0xFFFCA5A5),
                        selectedLeadingIconColor = Color(0xFFF87171)
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = testReactiveEffectsActive,
                        borderColor = colors.outline,
                        selectedBorderColor = Color(0xFFEF4444)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("avatar_reactive_test_effects_toggle")
                )
                Text(
                    text = "Simulates -0.32G braking, an active bogey alert, and 95 mph cruise in the preview card above without changing saved settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
        }

        // 1. Reactive Brake Lights + CHMSL (default true)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Switch) {
                    onUpdateAppearance(
                        appearance.copy(
                            reactiveBrakeLightsEnabled = !appearance.reactiveBrakeLightsEnabled
                        )
                    )
                }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Reactive Brake Lights + CHMSL",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Flares rear taillights & center third brake light at -0.15G decel (-0.08G release, > 3 mph gate).",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            Switch(
                checked = appearance.reactiveBrakeLightsEnabled,
                onCheckedChange = { enabled ->
                    onUpdateAppearance(
                        appearance.copy(reactiveBrakeLightsEnabled = enabled)
                    )
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.accent,
                    checkedTrackColor = colors.accent.copy(alpha = 0.28f)
                ),
                modifier = Modifier.testTag("avatar_reactive_brake_lights_switch")
            )
        }

        // 2. Alert Perimeter Halo (OFF | ALERT_PULSE | NIGHT_GLOW_AND_ALERT, default OFF)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Alert Perimeter Halo",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = appearance.reactiveAlertHaloMode.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ReactiveAlertHaloMode.entries.forEach { mode ->
                    val selected = appearance.reactiveAlertHaloMode == mode
                    FilterChip(
                        selected = selected,
                        onClick = {
                            onUpdateAppearance(
                                appearance.copy(reactiveAlertHaloMode = mode)
                            )
                        },
                        label = {
                            Text(
                                text = mode.displayName,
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
                            .testTag("avatar_reactive_halo_${mode.name.lowercase()}")
                    )
                }
            }
            Text(
                text = "Opt-in red/amber pulsing perimeter halo during active radar/laser bogeys or WzSabre alerts. Setting this to Off also suppresses vehicle alert flashes across all active themes.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }

        // 3. Aero Slipstream Streaks (default false) + Trigger Speed (55..90 mph, step 5, default 75)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Switch) {
                        onUpdateAppearance(
                            appearance.copy(
                                reactiveSlipstreamEnabled = !appearance.reactiveSlipstreamEnabled
                            )
                        )
                    }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Aero Slipstream Streaks",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "Renders faint animated aerodynamic wind streaks off front fenders and mirrors at highway speeds.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                Switch(
                    checked = appearance.reactiveSlipstreamEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateAppearance(
                            appearance.copy(reactiveSlipstreamEnabled = enabled)
                        )
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.accent,
                        checkedTrackColor = colors.accent.copy(alpha = 0.28f)
                    ),
                    modifier = Modifier.testTag("avatar_reactive_slipstream_switch")
                )
            }

            AnimatedVisibility(visible = appearance.reactiveSlipstreamEnabled) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("avatar_reactive_slipstream_speed_section"),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Slipstream Trigger Speed",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "${appearance.clampedReactiveSlipstreamMinMph} mph",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.accent,
                            modifier = Modifier.testTag("avatar_reactive_slipstream_mph_readout")
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VehicleAvatarAppearance.REACTIVE_SLIPSTREAM_MPH_OPTIONS.forEach { mph ->
                            val selected = appearance.clampedReactiveSlipstreamMinMph == mph
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    onUpdateAppearance(
                                        appearance.copy(reactiveSlipstreamMinMph = mph)
                                    )
                                },
                                label = {
                                    Text(
                                        text = "$mph mph",
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.accent.copy(alpha = 0.2f),
                                    selectedLabelColor = colors.accent
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("avatar_reactive_slipstream_mph_$mph")
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoftTopColorSelectorSection(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit
) {
    val colors = RadarTheme.colors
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CabinInteriorAndWeatherControlsSection(
    appearance: VehicleAvatarAppearance,
    onUpdateAppearance: (VehicleAvatarAppearance) -> Unit,
    isSunroof: Boolean,
    showPreviewOpenChip: Boolean,
    previewOpenRoof: Boolean,
    onTogglePreviewOpenRoof: ((Boolean) -> Unit)?
) {
    val colors = RadarTheme.colors
    val cargoBoxBlocking = isSunroof && appearance.isRoofCargoBoxBlockingSunroof
    val previewChipEnabled = !cargoBoxBlocking
    val isPreviewOpenActive = previewOpenRoof && previewChipEnabled

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Cabin Interior Color Swatches + temporary "Preview Open" toggle chip right beside them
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

                if (showPreviewOpenChip) {
                    FilterChip(
                        selected = isPreviewOpenActive,
                        enabled = previewChipEnabled,
                        onClick = {
                            if (previewChipEnabled) {
                                onTogglePreviewOpenRoof?.invoke(!previewOpenRoof)
                            }
                        },
                        leadingIcon = if (isPreviewOpenActive) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        } else {
                            null
                        },
                        label = {
                            Text(
                                text = "Preview Open",
                                fontWeight = if (isPreviewOpenActive) FontWeight.Bold else FontWeight.SemiBold
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF14532D).copy(alpha = 0.45f),
                            selectedLabelColor = Color(0xFF86EFAC),
                            selectedLeadingIconColor = Color(0xFF4ADE80)
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = previewChipEnabled,
                            selected = isPreviewOpenActive,
                            borderColor = colors.outline,
                            selectedBorderColor = Color(0xFF22C55E)
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("avatar_preview_open_toggle")
                    )
                }
            }
            if (cargoBoxBlocking) {
                Text(
                    text = "Sunroof stays closed while Roof Cargo Box is active.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.testTag("avatar_sunroof_cargo_box_guard_note")
                )
            }
        }

        // Shared Weather Control (Auto (Weather) / Open|Top Down / Closed|Top Up)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (isSunroof) {
                    "Sunroof Weather Control"
                } else {
                    stringResource(R.string.avatar_convertible_roof_mode_label)
                },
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
                        label = { Text(roofMode.labelFor(isSunroof = isSunroof)) },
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

        // Open-Roof Min Temp Slider (45°F–80°F, default 56°F)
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
                    text = if (isSunroof) {
                        "Auto-Open Min Temp"
                    } else {
                        stringResource(R.string.avatar_convertible_min_temp_label)
                    },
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
                text = if (isSunroof) {
                    "Auto (Weather) opens sunroof above ${appearance.clampedConvertibleMinTempF}°F with no active precipitation."
                } else {
                    stringResource(
                        R.string.avatar_convertible_auto_caption,
                        appearance.clampedConvertibleMinTempF
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
    }
}
