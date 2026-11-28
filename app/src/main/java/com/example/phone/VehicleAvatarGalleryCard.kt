package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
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
import com.example.state.AmbientWeatherSnapshot
import com.example.state.ConvertibleInteriorColor
import com.example.state.ConvertibleRoofMode
import com.example.state.ModelPaintCatalog
import com.example.state.MustangBodyStyle
import com.example.state.MysteryAnimationFrame
import com.example.state.MysteryVehicleVariant
import com.example.state.RadarHudSettings
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import com.example.state.VehicleStripeStyle
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt

/**
 * Phone-only Vehicle Map Avatar Studio inside Settings (completely hidden from Android Auto).
 *
 * Bound directly to the Phase 3A per-vehicle profile map:
 * - Supports 5 family vehicles (Mach-E, Mustang Fastback/Convertible, Ford Flex, BMW E93,
 *   Lucid Air), 3 generic rental styles (Generic Sedan, Generic SUV, Generic Pickup Truck),
 *   and the `?` Mystery placeholder slot (Phase 3B2 animation deferred).
 * - Model-filtered paint palettes (Lucid Air 8 factory colors, BMW E93 10 factory labels,
 *   standard 10-color palette for other models).
 * - Dark cockpit preview stage (`#0F172A`) preserved across both Daytime DRL (headlight beams
 *   OFF, taillights ON) and Night (headlight beams ON, taillights ON) modes.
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
    ambientWeather: AmbientWeatherSnapshot? = null,
    onSelectProfileToEdit: ((String) -> Unit)? = null,
    onSaveVehicleProfile: ((VehicleProfile) -> Unit)? = null,
    onDeleteVehicleProfile: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    var previewHeadlightsOn by remember { mutableStateOf(true) }
    var mysteryPhaseTick by remember { mutableIntStateOf(0) }

    val appearance = remember(editingProfile, settings) {
        editingProfile?.toAvatarAppearance() ?: settings.toVehicleAvatarAppearance()
    }
    val selectedModel = appearance.model
    val resolvedSwatch = appearance.resolvedPaintSwatch
    val effectiveStripe = appearance.effectiveStripeStyle
    val convertibleTopDown = appearance.isConvertibleTopDown(ambientWeather)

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

    val saveAppearanceMutation: (VehicleAvatarAppearance) -> Unit = { rawNext ->
        val normalized = rawNext.normalized()
        if (editingProfile != null && onSaveVehicleProfile != null) {
            onSaveVehicleProfile(editingProfile.withAvatarAppearance(normalized))
        } else {
            onSaveSettings(
                settings.copy(
                    vehicleAvatarModel = normalized.model,
                    vehiclePaintColor = normalized.paintColor,
                    vehicleStripeStyle = normalized.effectiveStripeStyle,
                    mustangBodyStyle = normalized.mustangBodyStyle,
                    convertibleSoftTopColor = normalized.convertibleSoftTopColor,
                    convertibleInteriorColor = normalized.convertibleInteriorColor,
                    convertibleRoofMode = normalized.convertibleRoofMode,
                    convertibleMinTempF = normalized.clampedConvertibleMinTempF,
                    flexRoofFinish = normalized.flexRoofFinish,
                    flexRoofRails = normalized.flexRoofRails,
                    lucidRoofStyle = normalized.lucidRoofStyle,
                    lucidRoofArchTrim = normalized.lucidRoofArchTrim,
                    mysteryVehicleVariant = normalized.mysteryVehicleVariant,
                    mysteryTestAnimationsEnabled = normalized.mysteryTestAnimationsEnabled
                )
            )
        }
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

            // Offline-editable saved vehicle profile selector strip (Phase 3A profile map)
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
                            val rentalTag = if (profile.isRentalGuest) {
                                " • ${stringResource(R.string.vehicle_profile_rental_guest_badge)}"
                            } else {
                                ""
                            }
                            val liveTag = if (isLiveConnected) " • Live" else ""
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectProfileToEdit(profile.id) },
                                label = {
                                    Text(
                                        text = "${profile.displayName}$rentalTag$liveTag",
                                        maxLines = 2,
                                        softWrap = true,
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

                    // Rental / Guest profile indicator badge & one-tap delete action
                    if (editingProfile != null && editingProfile.isRentalGuest) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.cardElevated,
                            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("vehicle_profile_rental_banner")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = colors.accent.copy(alpha = 0.18f),
                                        modifier = Modifier.testTag("vehicle_profile_rental_badge")
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vehicle_profile_rental_guest_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.accent,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.vehicle_profile_rental_guest_caption),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (onDeleteVehicleProfile != null && !editingProfile.isBuiltInPreset) {
                                    val deleteCd = stringResource(
                                        R.string.vehicle_profile_delete_rental_cd,
                                        editingProfile.displayName
                                    )
                                    OutlinedButton(
                                        onClick = { onDeleteVehicleProfile(editingProfile.id) },
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.7f)),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = deleteCd }
                                            .testTag("vehicle_profile_delete_rental_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.vehicle_profile_delete_rental_label),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(start = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Live Top-Down Vehicle Preview Stage — ALWAYS dark cockpit surface (#0F172A)
            // in both Night (beams ON) and Daytime DRL (beams OFF, taillights ON) modes
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF0F172A),
                border = BorderStroke(1.dp, Color(0xFF334155)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vehicle_avatar_preview_stage")
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    val isNarrowStage = maxWidth < 300.dp
                    val stageBoxSize = if (isNarrowStage) 82.dp else 96.dp
                    val stageImgSize = if (isNarrowStage) 78.dp else 92.dp
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isNarrowStage) 10.dp else 12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(stageBoxSize)
                                .testTag("vehicle_avatar_preview_image"),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = previewBitmap,
                                contentDescription = "$previewTitle in ${resolvedSwatch.displayName}",
                                modifier = Modifier.size(stageImgSize)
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
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("vehicle_avatar_preview_title")
                            )
                            Text(
                                text = previewSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFCBD5E1),
                                maxLines = 3,
                                softWrap = true,
                                overflow = TextOverflow.Ellipsis
                            )

                        // Mystery "Test Animations" active preview badge
                        if (selectedModel == VehicleAvatarModel.MYSTERY && appearance.mysteryTestAnimationsEnabled) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF7F1D1D).copy(alpha = 0.65f),
                                border = BorderStroke(1.dp, Color(0xFFEF4444)),
                                modifier = Modifier.testTag("avatar_mystery_test_active_badge")
                            ) {
                                Text(
                                    text = stringResource(R.string.avatar_mystery_test_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFECACA),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }

                        // Weather-triggered convertible status pill when Auto (Weather) is active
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
                                ),
                                modifier = Modifier.testTag("avatar_convertible_weather_badge")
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
                                    .testTag("vehicle_avatar_headlight_preview_toggle")
                            )
                        }
                    }
                }
            }

            // 1. Primary Model Picker (5 Family + 3 Generic Rental + ? Mystery slot)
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

            // 2. Model-Filtered Factory Paint Swatches (Hidden for Mystery ? slot)
            AnimatedVisibility(visible = selectedModel != VehicleAvatarModel.MYSTERY) {
                val modelSwatches = remember(selectedModel) {
                    ModelPaintCatalog.swatchesFor(selectedModel)
                }
                val columnsPerRow = if (modelSwatches.size == 8) 4 else 5
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vehicle_avatar_paint_section"),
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
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("vehicle_avatar_selected_paint_name")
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
                                        .testTag("avatar_color_${swatch.paintColor.name.lowercase()}"),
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

            // 3. Model-Specific Controls (Mustang Body/Soft-Top, BMW E93 Hardtop, Shared Convertible
            //    Interior & Weather Automation, Lucid Roof/Arch, Flex Roof/Rails, Clipped Stripes)
            VehicleAvatarModelControls(
                appearance = appearance,
                onUpdateAppearance = saveAppearanceMutation
            )
        }
    }
}
