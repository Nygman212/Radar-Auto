package com.example.phone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.DriverMode
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.theme.ResolvedRuntimeTheme
import com.example.theme.ThemeColorUtils
import com.example.theme.ThemeImportResult
import com.example.theme.ThemeVehicleOverlayCompositor
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val ThemePreviewAsphaltDark = Color(0xFF0A0D13)
private val ThemePreviewAsphaltMid = Color(0xFF141923)

/**
 * Collapsible Universal Theme Engine & Pit Wall Customizer slot placed at the very top of
 * [GarageVehiclesScreen] (above the saved Garage / Guest vehicle list) in both
 * [DriverMode.STANDARD] and [DriverMode.ENTHUSIAST] modes.
 *
 * Strict Ephemeral Isolation:
 * - Activating, tweaking, previewing, or deleting a theme NEVER mutates saved Garage
 *   [com.example.state.VehicleProfile] entries, `.zip` theme pack files, or Performance tab records.
 * - `Pit Wall` remains strictly Enthusiast-only: in [DriverMode.STANDARD], `Pit Wall` is omitted
 *   from the dropdown and falls back non-destructively to `Default` at runtime without erasing
 *   a saved `Pit Wall` selection.
 * - `Theme: <Active Theme Name> ▾` remains permanently visible and clickable across all states
 *   (`Default`, `Pit Wall` in Enthusiast, and imported `.zip` packs), with built-ins pinned above
 *   a divider and imported `.zip` packs sorted A–Z.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GarageCockpitThemeSection(
    viewModel: RadarHudViewModel,
    areSetupEditsLocked: Boolean,
    onRequestPassengerUnlock: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val driverMode by viewModel.driverMode.collectAsStateWithLifecycle()
    val themeState by viewModel.cockpitThemeState.collectAsStateWithLifecycle()
    val banditModeEnabled by viewModel.banditModeEnabled.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val importResult by viewModel.themeImportDialogResult.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImportingTheme.collectAsStateWithLifecycle()

    var dropdownExpanded by remember { mutableStateOf(false) }
    var pendingDeleteThemeId by rememberSaveable { mutableStateOf<String?>(null) }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            if (banditModeEnabled) {
                viewModel.exitBanditMode()
            }
            viewModel.importCockpitThemeZip(uri)
        }
    }

    // Resolve effective active theme for the current DriverMode:
    // Pit Wall falls back cleanly to Default in STANDARD mode without erasing the stored selection.
    val activeTheme = themeState.effectiveActiveThemeFor(driverMode)
    val customThemes = themeState.customThemes
    val isDefaultThemeActive = activeTheme.id == CockpitThemeSpec.DEFAULT_THEME_ID
    val isPitWallActive = activeTheme.isBuiltIn && activeTheme.id == CockpitThemeSpec.PIT_WALL_THEME_ID
    val isCustomThemeActive = !activeTheme.isBuiltIn

    // Guarantee dropdown never remains stuck across collapsed<->expanded, driver mode, Bandit, or >5 mph transitions.
    LaunchedEffect(areSetupEditsLocked) {
        if (areSetupEditsLocked) {
            dropdownExpanded = false
        }
    }
    LaunchedEffect(activeTheme.id, driverMode, banditModeEnabled) {
        dropdownExpanded = false
    }

    val onLaunchZipImport: () -> Unit = {
        if (areSetupEditsLocked) {
            onRequestPassengerUnlock()
        } else {
            zipPickerLauncher.launch(
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/octet-stream"
                )
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("garage_cockpit_theme_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Compact Bandit / Channel 19 override notice + Exit chip (visible in both Standard and Enthusiast mode)
        if (banditModeEnabled) {
            Surface(
                color = colors.accentContainer.copy(alpha = 0.72f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.2.dp, colors.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bandit_override_notice")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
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
                            imageVector = Icons.Default.Radio,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.theme_bandit_override_notice),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { viewModel.exitBanditMode() },
                        border = BorderStroke(1.dp, colors.accent),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("bandit_override_exit_button")
                    ) {
                        Text(
                            text = stringResource(R.string.theme_bandit_exit_button),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        if (isDefaultThemeActive || banditModeEnabled) {
            // Slim, single-row bar when effective active theme is Default (or while Bandit override banner is shown above)
            GarageCollapsedDefaultThemeBar(
                activeTheme = activeTheme,
                themeState = themeState,
                driverMode = driverMode,
                banditModeEnabled = banditModeEnabled,
                dropdownExpanded = dropdownExpanded,
                isImporting = isImporting,
                onExpandDropdown = {
                    if (areSetupEditsLocked) {
                        onRequestPassengerUnlock()
                    } else {
                        dropdownExpanded = !dropdownExpanded
                    }
                },
                onDismissDropdown = { dropdownExpanded = false },
                onSelectTheme = { themeId ->
                    dropdownExpanded = false
                    viewModel.selectCockpitTheme(themeId)
                },
                onImportZip = onLaunchZipImport
            )
        } else {
            // Inline expanded Theme card when Pit Wall (Enthusiast) or an imported .zip pack (Standard or Enthusiast) is active
            Card(
                colors = CardDefaults.cardColors(containerColor = colors.card),
                border = BorderStroke(1.dp, colors.outline),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("garage_expanded_theme_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Expanded Card Header Row 1: Full-width Active Theme dropdown trigger + anchored catalog menu
                    // Dedicated full-width row guarantees Delete + Import buttons can NEVER crush the switcher on compact/folded panes.
                    Box(modifier = Modifier.fillMaxWidth()) {
                        val headerTitle = stringResource(R.string.theme_header_format, activeTheme.name)
                        val dropdownCd = stringResource(R.string.theme_dropdown_cd)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.cardElevated.copy(alpha = 0.72f))
                                .border(1.dp, colors.outline, RoundedCornerShape(12.dp))
                                .clickable(role = Role.DropdownList) {
                                    if (areSetupEditsLocked) {
                                        onRequestPassengerUnlock()
                                    } else {
                                        dropdownExpanded = !dropdownExpanded
                                    }
                                }
                                .semantics { contentDescription = dropdownCd }
                                .testTag("appearance_theme_dropdown_trigger")
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Palette,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = headerTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("appearance_active_theme_header")
                                    )
                                    if (isCustomThemeActive) {
                                        Text(
                                            text = "${activeTheme.author} • v${activeTheme.version}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.testTag("garage_custom_theme_author_subtitle")
                                        )
                                    }
                                }
                            }
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = dropdownCd,
                                tint = colors.accent,
                                modifier = Modifier
                                    .size(22.dp)
                                    .testTag("appearance_theme_dropdown_chevron")
                            )
                        }

                        GarageThemeCatalogDropdownMenu(
                            expanded = dropdownExpanded,
                            themeState = themeState,
                            driverMode = driverMode,
                            activeTheme = activeTheme,
                            banditModeEnabled = banditModeEnabled,
                            onDismissRequest = { dropdownExpanded = false },
                            onSelectTheme = { themeId ->
                                dropdownExpanded = false
                                viewModel.selectCockpitTheme(themeId)
                            }
                        )
                    }

                    // Expanded Card Header Row 2: Dedicated action buttons (Import + conditional Delete for custom packs)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("garage_expanded_theme_actions_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onLaunchZipImport,
                            enabled = !isImporting,
                            border = BorderStroke(1.dp, colors.outline),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_theme_zip_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileUpload,
                                contentDescription = stringResource(R.string.theme_import_zip_cd),
                                tint = colors.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isImporting) {
                                    stringResource(R.string.theme_importing_label)
                                } else {
                                    "Import (${themeState.customSlotCount}/${themeState.customSlotLimit})"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = MonoFontFamily,
                                color = colors.textPrimary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("custom_themes_counter")
                            )
                        }

                        if (isCustomThemeActive) {
                            OutlinedButton(
                                onClick = {
                                    if (areSetupEditsLocked) {
                                        onRequestPassengerUnlock()
                                    } else {
                                        pendingDeleteThemeId = activeTheme.id
                                    }
                                },
                                border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.7f)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("delete_custom_theme_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = stringResource(R.string.theme_delete_cd),
                                    tint = colors.dangerAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.theme_delete_button),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.dangerAccent,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Built-in Pit Wall Race Package Customizer (Enthusiast only)
                    if (isPitWallActive) {
                        PitWallCustomizerCard(viewModel = viewModel)
                    }

                    // Imported .zip Pack Controls: Live Car Mini-Preview + Chips, Theme Car Avatar, Color Swatches, Voice Prompts & Audio Cues
                    if (isCustomThemeActive) {
                        val hasVehicleLayers = activeTheme.vehicle.layers.base != null ||
                            activeTheme.vehicle.colorSwatches.any { it.asset != null }

                        if (hasVehicleLayers) {
                            CustomThemeLiveMiniPreviewCard(
                                activeTheme = activeTheme,
                                themeState = themeState,
                                currentSpeedMph = currentSpeedMph,
                                onTestThemeAudio = { viewModel.testThemeAudioSample() }
                            )

                            // Persisted Theme Car Avatar On/Off Switch (replaces static EPHEMERAL badge row)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("custom_theme_car_avatar_row"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.theme_car_avatar_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = stringResource(R.string.theme_car_avatar_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary
                                    )
                                }
                                Switch(
                                    checked = themeState.themeCarAvatarEnabled,
                                    onCheckedChange = { enabled ->
                                        if (areSetupEditsLocked) {
                                            onRequestPassengerUnlock()
                                        } else {
                                            viewModel.setThemeCarAvatarEnabled(enabled)
                                        }
                                    },
                                    modifier = Modifier.testTag("theme_car_avatar_switch")
                                )
                            }
                        } else {
                            // Even for HUD/audio-only custom packs without vehicle layers, provide parked-only Test Theme Audio button
                            CustomThemeParkedTestAudioRow(
                                activeTheme = activeTheme,
                                currentSpeedMph = currentSpeedMph,
                                onTestThemeAudio = { viewModel.testThemeAudioSample() }
                            )
                        }

                        // Conditional Per-Swatch Color Picker (strictly hidden when colorSwatches is empty / locked artwork)
                        val swatches = activeTheme.vehicle.colorSwatches
                        if (swatches.isNotEmpty()) {
                            val activeSwatchIdx = themeState.selectedSwatchIndexFor(activeTheme.id)
                            val selectedSwatchName = swatches.getOrNull(activeSwatchIdx)?.name.orEmpty()
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alpha(if (themeState.themeCarAvatarEnabled) 1f else 0.55f)
                                    .testTag("theme_color_swatches_section")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(R.string.theme_swatches_label),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = selectedSwatchName,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    swatches.forEachIndexed { index, swatch ->
                                        val isSelected = index == activeSwatchIdx
                                        val swatchColor = Color(
                                            ThemeColorUtils.parseArgb(swatch.hex, 0xFF94A3B8.toInt())
                                        )
                                        val checkTint = if (swatchColor.luminance() > 0.55f) {
                                            Color(0xFF0F172A)
                                        } else {
                                            Color.White
                                        }
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .clickable(role = Role.RadioButton) {
                                                    if (areSetupEditsLocked) {
                                                        onRequestPassengerUnlock()
                                                    } else {
                                                        viewModel.selectCockpitThemeSwatch(
                                                            activeTheme.id,
                                                            index
                                                        )
                                                    }
                                                }
                                                .semantics { contentDescription = swatch.name }
                                                .testTag("theme_swatch_dot_$index")
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(CircleShape)
                                                    .background(swatchColor)
                                                    .border(
                                                        width = if (isSelected) 2.5.dp else 1.dp,
                                                        color = if (isSelected) colors.accent else colors.outline,
                                                        shape = CircleShape
                                                    )
                                            ) {
                                                if (isSelected) {
                                                    Icon(
                                                        imageVector = Icons.Default.Check,
                                                        contentDescription = null,
                                                        tint = checkTint,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Persisted Theme Voice Prompts On/Off Switch
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("custom_theme_voice_prompts_row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.theme_voice_prompts_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = stringResource(R.string.theme_voice_prompts_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                            Switch(
                                checked = themeState.themeVoicePromptsEnabled,
                                onCheckedChange = { enabled ->
                                    if (areSetupEditsLocked) {
                                        onRequestPassengerUnlock()
                                    } else {
                                        viewModel.setThemeVoicePromptsEnabled(enabled)
                                    }
                                },
                                modifier = Modifier.testTag("theme_voice_prompts_switch")
                            )
                        }

                        // Persisted Theme Audio Cues On/Off Switch
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("custom_theme_audio_cues_row"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.theme_audio_cues_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = stringResource(R.string.theme_audio_cues_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary
                                )
                            }
                            Switch(
                                checked = themeState.themeAudioCuesEnabled,
                                onCheckedChange = { enabled ->
                                    if (areSetupEditsLocked) {
                                        onRequestPassengerUnlock()
                                    } else {
                                        viewModel.setThemeAudioCuesEnabled(enabled)
                                    }
                                },
                                modifier = Modifier.testTag("theme_audio_cues_switch")
                            )
                        }
                    }
                }
            }
        }
    }

    // Delete Custom Theme Confirmation Dialog (never shown for built-in themes)
    val themeToDelete = pendingDeleteThemeId?.let { id ->
        customThemes.firstOrNull { it.id == id && !it.isBuiltIn }
    }
    if (themeToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteThemeId = null },
            title = {
                Text(
                    text = stringResource(R.string.theme_delete_dialog_title),
                    style = MaterialTheme.typography.titleMedium
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.theme_delete_dialog_message, themeToDelete.name),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val idToDelete = themeToDelete.id
                        pendingDeleteThemeId = null
                        viewModel.deleteCustomCockpitTheme(idToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.dangerBg,
                        contentColor = colors.onDanger
                    ),
                    modifier = Modifier.testTag("confirm_delete_custom_theme_button")
                ) {
                    Text(text = stringResource(R.string.theme_delete_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteThemeId = null }) {
                    Text(text = stringResource(R.string.theme_cancel_action))
                }
            },
            modifier = Modifier.testTag("delete_custom_theme_confirm_dialog")
        )
    }

    // Post-Import Result Dialog (Activate Now + non-blocking audio trim warnings OR Failure reason)
    when (val result = importResult) {
        is ThemeImportResult.Success -> {
            GarageThemeImportSuccessDialog(
                theme = result.theme,
                replacedExisting = result.replacedExisting,
                warnings = result.warnings,
                onActivateNow = { viewModel.activateImportedCockpitTheme(result.theme.id) },
                onDismiss = { viewModel.dismissThemeImportResult() }
            )
        }
        is ThemeImportResult.Failure -> {
            AlertDialog(
                onDismissRequest = { viewModel.dismissThemeImportResult() },
                title = {
                    Text(
                        text = stringResource(R.string.theme_import_failure_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                },
                text = {
                    Text(
                        text = result.reason,
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { viewModel.dismissThemeImportResult() },
                        modifier = Modifier.testTag("import_theme_error_ok_button")
                    ) {
                        Text(text = stringResource(R.string.theme_import_ok_action))
                    }
                },
                modifier = Modifier.testTag("import_theme_failure_dialog")
            )
        }
        null -> Unit
    }
}

/**
 * Compact dark-asphalt live car mini-preview card + ephemeral preview chips rendered inside
 * [GarageCockpitThemeSection] whenever an imported `.zip` theme with vehicle artwork is active.
 *
 * Ephemeral Preview Discipline:
 * - Starts in Daytime DRL (`Headlights OFF` — front beams off on the dark asphalt backdrop) and
 *   toggles the theme's `headlightTemp` (`cool_led`, `warm_halogen`, or `french_yellow`) beams.
 * - `Test Alert Flash` pulses `layers.alertFlash` at `alertFlashHz` (`1.5–3.5 Hz`) with
 *   `alertFlashesAllowed = true` strictly for this ephemeral preview.
 * - `Preview Open` is shown ONLY when `layers.roofDown` or `layers.sunroofOpen` exists.
 * - `Test Theme Audio` is enabled only while parked (`speedMph < 3f`).
 * - All preview toggles reset cleanly when switching themes or leaving Garage.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomThemeLiveMiniPreviewCard(
    activeTheme: CockpitThemeSpec,
    themeState: CockpitThemeState,
    currentSpeedMph: Double,
    onTestThemeAudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val colors = RadarTheme.colors
    val avatarEnabled = themeState.themeCarAvatarEnabled
    val isParkedForAudioTest = currentSpeedMph < 3.0

    val previewSizePx = remember(density) {
        with(density) { 88.dp.toPx().roundToInt().coerceIn(72, 256) }
    }

    val hasAlertFlashAsset = !activeTheme.vehicle.layers.alertFlash.isNullOrBlank()
    val hasOpenRoofAsset = !activeTheme.vehicle.layers.roofDown.isNullOrBlank() ||
        !activeTheme.vehicle.layers.sunroofOpen.isNullOrBlank()

    // Ephemeral preview toggles keyed to activeTheme.id so switching themes or leaving Garage resets cleanly.
    var previewHeadlightsOn by remember(activeTheme.id) { mutableStateOf(false) }
    var previewAlertFlashActive by remember(activeTheme.id) { mutableStateOf(false) }
    var previewFlashPhaseOn by remember(activeTheme.id) { mutableStateOf(false) }
    var previewOpenRoofActive by remember(activeTheme.id) { mutableStateOf(false) }

    DisposableEffect(activeTheme.id) {
        onDispose {
            previewHeadlightsOn = false
            previewAlertFlashActive = false
            previewFlashPhaseOn = false
            previewOpenRoofActive = false
        }
    }

    val activeSwatchIndex = themeState.selectedSwatchIndexFor(activeTheme.id)
    val activeSwatch = activeTheme.vehicle.colorSwatches.getOrNull(activeSwatchIndex)

    // Ensure the runtimeTheme passed to ThemeVehicleOverlayCompositor reflects activeTheme & selected swatch
    val effectivePreviewRuntimeTheme = remember(
        activeTheme,
        activeSwatchIndex,
        activeSwatch,
        themeState.themeAudioCuesEnabled,
        themeState.themeCarAvatarEnabled,
        themeState.themeVoicePromptsEnabled
    ) {
        ResolvedRuntimeTheme(
            isBanditOverride = false,
            isCustomOrNonDefaultActive = true,
            spec = activeTheme,
            activeSwatchIndex = activeSwatchIndex,
            activeSwatch = activeSwatch,
            themeAudioCuesEnabled = themeState.themeAudioCuesEnabled,
            themeCarAvatarEnabled = themeState.themeCarAvatarEnabled,
            themeVoicePromptsEnabled = themeState.themeVoicePromptsEnabled
        )
    }

    LaunchedEffect(
        activeTheme.id,
        previewAlertFlashActive,
        effectivePreviewRuntimeTheme.signature
    ) {
        if (!previewAlertFlashActive || !hasAlertFlashAsset) {
            previewFlashPhaseOn = false
        } else {
            val halfCycleMs = ThemeVehicleOverlayCompositor.alertFlashToggleIntervalMs(
                effectivePreviewRuntimeTheme
            )
            previewFlashPhaseOn = true
            while (previewAlertFlashActive) {
                delay(halfCycleMs)
                previewFlashPhaseOn = !previewFlashPhaseOn
            }
        }
    }

    val themeAccentColor = remember(activeTheme.id, activeTheme.ui.headerAccentColor) {
        Color(ThemeColorUtils.parseArgb(activeTheme.ui.headerAccentColor, 0xFF38BDF8.toInt()))
    }
    val themeBorderColor = remember(activeTheme.id, activeTheme.ui.borderColor, avatarEnabled) {
        val parsed = Color(ThemeColorUtils.parseArgb(activeTheme.ui.borderColor, 0xFF38BDF8.toInt()))
        if (avatarEnabled) parsed else parsed.copy(alpha = 0.45f)
    }
    val themeSurfaceDark = remember(activeTheme.id, activeTheme.ui.backgroundColor) {
        Color(ThemeColorUtils.parseArgb(activeTheme.ui.backgroundColor, 0xFF0A0D13.toInt()))
    }
    val themeSurfaceMid = remember(activeTheme.id, activeTheme.ui.cardSurfaceColor) {
        Color(ThemeColorUtils.parseArgb(activeTheme.ui.cardSurfaceColor, 0xFF141923.toInt()))
    }

    val previewDrawable = remember(
        effectivePreviewRuntimeTheme.signature,
        previewSizePx,
        previewHeadlightsOn,
        previewAlertFlashActive,
        previewFlashPhaseOn,
        previewOpenRoofActive,
        hasOpenRoofAsset
    ) {
        ThemeVehicleOverlayCompositor.resolveDrawable(
            context = context,
            runtimeTheme = effectivePreviewRuntimeTheme,
            pixelSizePx = previewSizePx,
            headlightsOn = previewHeadlightsOn,
            weather = null,
            hasLiveBogeyOrPoliceAlert = previewAlertFlashActive,
            alertFlashOn = previewFlashPhaseOn,
            alertFlashesAllowed = true,
            openRoofOverride = if (hasOpenRoofAsset) previewOpenRoofActive else null,
            ignoreCarAvatarToggle = true
        )
    }

    val previewRawBitmap = previewDrawable?.bitmap
    val previewImageBitmap = remember(previewRawBitmap) {
        previewRawBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
    }

    val headlightTempLabel = activeTheme.vehicle.headlightTemp.displayName

    Surface(
        color = ThemePreviewAsphaltDark,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.3.dp, themeBorderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("custom_theme_live_mini_preview")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                ThemePreviewAsphaltDark,
                                themeSurfaceMid.copy(alpha = 0.85f),
                                ThemePreviewAsphaltDark
                            )
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Dark-asphalt track lane box with theme-accented lane guides and top-down 256×256 composited car
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(88.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(themeSurfaceDark)
                        .border(
                            width = 1.dp,
                            color = themeAccentColor.copy(alpha = if (avatarEnabled) 0.68f else 0.28f),
                            shape = RoundedCornerShape(10.dp)
                        )
                ) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (avatarEnabled) 1f else 0.42f)
                            .testTag("custom_theme_live_mini_preview_canvas")
                    ) {
                        val kerbWidth = 3.5.dp.toPx()
                        val stripeCount = 6
                        val stripeHeight = size.height / stripeCount
                        for (i in 0 until stripeCount) {
                            val stripeColor = if (i % 2 == 0) {
                                themeAccentColor
                            } else {
                                Color(0xFF334155)
                            }
                            drawRect(
                                color = stripeColor.copy(alpha = 0.65f),
                                topLeft = Offset(0f, i * stripeHeight),
                                size = Size(kerbWidth, stripeHeight)
                            )
                            drawRect(
                                color = stripeColor.copy(alpha = 0.65f),
                                topLeft = Offset(size.width - kerbWidth, i * stripeHeight),
                                size = Size(kerbWidth, stripeHeight)
                            )
                        }
                        val dstSize = (size.minDimension * 0.90f).roundToInt().coerceAtLeast(36)
                        val offsetPx = ((size.minDimension - dstSize) * 0.5f).roundToInt()
                        if (previewImageBitmap != null && previewRawBitmap != null && !previewRawBitmap.isRecycled) {
                            drawImage(
                                image = previewImageBitmap,
                                dstOffset = IntOffset(offsetPx, offsetPx),
                                dstSize = IntSize(dstSize, dstSize)
                            )
                        }
                    }
                }

                // Active Custom Theme Vehicle Metadata & Ephemeral Preview Status Readout
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .alpha(if (avatarEnabled) 1f else 0.6f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            color = themeAccentColor.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, themeAccentColor.copy(alpha = 0.75f))
                        ) {
                            Text(
                                text = "256×256",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                color = themeAccentColor,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = activeTheme.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = if (activeSwatch != null) {
                            "${activeSwatch.name} • $headlightTempLabel"
                        } else {
                            "Locked Artwork • $headlightTempLabel"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFE2E8F0),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_theme_preview_swatch_subtitle")
                    )
                    Text(
                        text = buildString {
                            append(if (previewHeadlightsOn) "Night Beams ON" else "Daytime DRL")
                            if (previewAlertFlashActive && hasAlertFlashAsset) {
                                val hz = activeTheme.vehicle.alertFlashHz.coerceIn(1.5f, 3.5f)
                                append(" • Flash ${"%.1f".format(hz)} Hz")
                            }
                            if (previewOpenRoofActive && hasOpenRoofAsset) {
                                append(" • Open Roof")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = MonoFontFamily,
                        color = Color(0xFF94A3B8),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_theme_preview_state_caption")
                    )
                }
            }

            // Ephemeral Preview-Only Chips Row (Headlights, Test Alert Flash, conditional Preview Open, parked-only Test Theme Audio)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ThemePreviewAsphaltMid.copy(alpha = 0.72f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("custom_theme_preview_chips_row")
            ) {
                // 1. Night / Day Headlights Chip (starts in Daytime DRL / Headlights OFF)
                EphemeralPreviewToggleChip(
                    label = if (previewHeadlightsOn) {
                        stringResource(R.string.theme_preview_chip_headlights_night)
                    } else {
                        stringResource(R.string.theme_preview_chip_headlights_day)
                    },
                    icon = if (previewHeadlightsOn) Icons.Default.NightsStay else Icons.Default.LightMode,
                    isActive = previewHeadlightsOn,
                    accentColor = themeAccentColor,
                    onClick = { previewHeadlightsOn = !previewHeadlightsOn },
                    testTag = "custom_theme_preview_headlights_chip"
                )

                // 2. Test Alert Flash Chip (shown when layers.alertFlash is present)
                if (hasAlertFlashAsset) {
                    EphemeralPreviewToggleChip(
                        label = stringResource(R.string.theme_preview_chip_test_flash),
                        icon = Icons.Default.FlashOn,
                        isActive = previewAlertFlashActive,
                        accentColor = themeAccentColor,
                        onClick = { previewAlertFlashActive = !previewAlertFlashActive },
                        testTag = "custom_theme_preview_alert_flash_chip"
                    )
                }

                // 3. Preview Open Chip (conditional — shown ONLY if pack includes roofDown or sunroofOpen)
                if (hasOpenRoofAsset) {
                    EphemeralPreviewToggleChip(
                        label = stringResource(R.string.theme_preview_chip_preview_open),
                        icon = Icons.Default.WbSunny,
                        isActive = previewOpenRoofActive,
                        accentColor = themeAccentColor,
                        onClick = { previewOpenRoofActive = !previewOpenRoofActive },
                        testTag = "custom_theme_preview_open_roof_chip"
                    )
                }

                // 4. Test Theme Audio Button (parked-only, speedMph < 3f)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onTestThemeAudio,
                        enabled = isParkedForAudioTest,
                        border = BorderStroke(
                            1.dp,
                            if (isParkedForAudioTest) {
                                themeAccentColor.copy(alpha = 0.78f)
                            } else {
                                colors.outline.copy(alpha = 0.45f)
                            }
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("custom_theme_test_audio_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = if (isParkedForAudioTest) themeAccentColor else colors.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.theme_preview_chip_test_audio),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isParkedForAudioTest) themeAccentColor else colors.textMuted,
                            maxLines = 1
                        )
                    }

                    if (!isParkedForAudioTest) {
                        Text(
                            text = stringResource(R.string.theme_preview_park_hint),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = MonoFontFamily,
                            color = colors.warningAccent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("custom_theme_test_audio_park_hint")
                        )
                    }
                }
            }

            if (!avatarEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(themeAccentColor.copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("custom_theme_preview_garage_fallback_banner")
                ) {
                    Text(
                        text = stringResource(R.string.theme_preview_garage_active_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE2E8F0),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun EphemeralPreviewToggleChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isActive: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    testTag: String
) {
    val containerColor = if (isActive) {
        accentColor.copy(alpha = 0.22f)
    } else {
        Color(0xFF0F172A).copy(alpha = 0.78f)
    }
    val borderColor = if (isActive) {
        accentColor
    } else {
        Color(0xFF475569).copy(alpha = 0.72f)
    }
    val contentColor = if (isActive) {
        accentColor
    } else {
        Color(0xFFE2E8F0)
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(if (isActive) 1.4.dp else 1.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Checkbox, onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CustomThemeParkedTestAudioRow(
    activeTheme: CockpitThemeSpec,
    currentSpeedMph: Double,
    onTestThemeAudio: () -> Unit
) {
    val colors = RadarTheme.colors
    val isParkedForAudioTest = currentSpeedMph < 3.0
    val themeAccentColor = remember(activeTheme.id, activeTheme.ui.headerAccentColor) {
        Color(ThemeColorUtils.parseArgb(activeTheme.ui.headerAccentColor, 0xFF38BDF8.toInt()))
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedButton(
            onClick = onTestThemeAudio,
            enabled = isParkedForAudioTest,
            border = BorderStroke(
                1.dp,
                if (isParkedForAudioTest) themeAccentColor.copy(alpha = 0.78f) else colors.outline.copy(alpha = 0.45f)
            ),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("custom_theme_test_audio_button")
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = null,
                tint = if (isParkedForAudioTest) themeAccentColor else colors.textMuted,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.theme_preview_chip_test_audio),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isParkedForAudioTest) themeAccentColor else colors.textMuted,
                maxLines = 1
            )
        }

        if (!isParkedForAudioTest) {
            Text(
                text = stringResource(R.string.theme_preview_park_hint),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = MonoFontFamily,
                color = colors.warningAccent,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("custom_theme_test_audio_park_hint")
            )
        }
    }
}

/**
 * Formats the collapsed Garage theme bar's import button label cleanly across screen widths:
 * compact cover screens (< 400 dp) use a concise slot fraction (`10/10`) beside the upload icon
 * so the active `Theme: <Name>` picker never collapses to `"Theme: ..."`, while wider screens
 * display the full `"Import (10/10)"` label.
 */
internal fun formatGarageThemeImportButtonLabel(
    slotCount: Int,
    slotLimit: Int,
    isImporting: Boolean,
    isCompactWidth: Boolean,
    importingLabel: String = "Importing…"
): String = when {
    isImporting && isCompactWidth -> "…"
    isImporting -> importingLabel
    isCompactWidth -> "$slotCount/$slotLimit"
    else -> "Import ($slotCount/$slotLimit)"
}

/**
 * Slim, single-row bar rendered at the top of Garage when the effective active theme is `Default`
 * (or while Bandit override is active) so saved Garage vehicles remain front and center, while
 * keeping `Theme: Default ▾` and `Import (X/10)` always accessible in both Standard and Enthusiast modes.
 */
@Composable
private fun GarageCollapsedDefaultThemeBar(
    activeTheme: CockpitThemeSpec,
    themeState: CockpitThemeState,
    driverMode: DriverMode,
    banditModeEnabled: Boolean,
    dropdownExpanded: Boolean,
    isImporting: Boolean,
    onExpandDropdown: () -> Unit,
    onDismissDropdown: () -> Unit,
    onSelectTheme: (String) -> Unit,
    onImportZip: () -> Unit
) {
    val colors = RadarTheme.colors
    val headerTitle = stringResource(R.string.theme_header_format, activeTheme.name)
    val dropdownCd = stringResource(R.string.theme_dropdown_cd)
    val importingLabel = stringResource(R.string.theme_importing_label)
    val importZipCd = stringResource(R.string.theme_import_zip_cd)

    Surface(
        color = colors.card.copy(alpha = 0.88f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("garage_collapsed_default_theme_bar")
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            // LazyColumn applies 16.dp horizontal padding on each side (32.dp total), so a < 400 dp
            // cover screen or narrow master pane yields maxWidth < 368.dp.
            val isCompactContainer = isCompactSlabCoverWidth(maxWidth.value.toInt() + 32)
            val importButtonCd = if (isImporting) {
                importingLabel
            } else {
                "$importZipCd (${themeState.customSlotCount}/${themeState.customSlotLimit})"
            }
            val importLabel = formatGarageThemeImportButtonLabel(
                slotCount = themeState.customSlotCount,
                slotLimit = themeState.customSlotLimit,
                isImporting = isImporting,
                isCompactWidth = isCompactContainer,
                importingLabel = importingLabel
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (isCompactContainer) 8.dp else 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(if (isCompactContainer) 6.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.DropdownList, onClick = onExpandDropdown)
                            .semantics { contentDescription = dropdownCd }
                            .testTag("appearance_theme_dropdown_trigger")
                            .padding(horizontal = if (isCompactContainer) 6.dp else 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isCompactContainer) 6.dp else 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Palette,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = headerTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("appearance_active_theme_header")
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = dropdownCd,
                            tint = colors.accent,
                            modifier = Modifier
                                .size(22.dp)
                                .testTag("appearance_theme_dropdown_chevron")
                        )
                    }

                    GarageThemeCatalogDropdownMenu(
                        expanded = dropdownExpanded,
                        themeState = themeState,
                        driverMode = driverMode,
                        activeTheme = activeTheme,
                        banditModeEnabled = banditModeEnabled,
                        onDismissRequest = onDismissDropdown,
                        onSelectTheme = onSelectTheme
                    )
                }

                OutlinedButton(
                    onClick = onImportZip,
                    enabled = !isImporting,
                    border = BorderStroke(1.dp, colors.outline),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = importButtonCd }
                        .testTag("import_theme_zip_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.FileUpload,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = importLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = MonoFontFamily,
                        color = colors.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag("custom_themes_counter")
                    )
                }
            }
        }
    }
}

@Composable
private fun GarageThemeCatalogDropdownMenu(
    expanded: Boolean,
    themeState: CockpitThemeState,
    driverMode: DriverMode,
    activeTheme: CockpitThemeSpec,
    banditModeEnabled: Boolean,
    onDismissRequest: () -> Unit,
    onSelectTheme: (String) -> Unit
) {
    val colors = RadarTheme.colors
    // In STANDARD mode, builtInThemesFor(DriverMode.STANDARD) pins only Default (omitting Pit Wall).
    // In ENTHUSIAST mode, builtInThemesFor(DriverMode.ENTHUSIAST) pins Default and Pit Wall.
    val builtInThemes = themeState.builtInThemesFor(driverMode)
    val customThemes = themeState.customThemes

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier
            .widthIn(min = 220.dp)
            .background(colors.cardElevated)
            .testTag("appearance_theme_dropdown_menu")
    ) {
        Text(
            text = stringResource(R.string.theme_section_built_in),
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
        )
        builtInThemes.forEach { theme ->
            val isSelected = !banditModeEnabled && theme.id == activeTheme.id
            DropdownMenuItem(
                text = {
                    Text(
                        text = theme.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isSelected) colors.accent else colors.textPrimary,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    )
                },
                trailingIcon = if (isSelected) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else {
                    null
                },
                onClick = { onSelectTheme(theme.id) },
                modifier = Modifier.testTag("theme_option_${theme.id}")
            )
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = colors.divider,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        Text(
            text = stringResource(
                R.string.theme_custom_counter_format,
                themeState.customSlotCount,
                themeState.customSlotLimit
            ),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = MonoFontFamily,
            color = colors.textMuted,
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 4.dp)
                .testTag("dropdown_custom_themes_slot_indicator")
        )

        customThemes.forEach { theme ->
            val isSelected = !banditModeEnabled && theme.id == activeTheme.id
            DropdownMenuItem(
                text = {
                    Column {
                        Text(
                            text = theme.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isSelected) colors.accent else colors.textPrimary,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = theme.author,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                trailingIcon = if (isSelected) {
                    {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else {
                    null
                },
                onClick = { onSelectTheme(theme.id) },
                modifier = Modifier.testTag("theme_option_${theme.id}")
            )
        }
    }
}

@Composable
private fun GarageThemeImportSuccessDialog(
    theme: CockpitThemeSpec,
    replacedExisting: Boolean,
    warnings: List<String>,
    onActivateNow: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (replacedExisting) {
                    stringResource(R.string.theme_import_updated_title)
                } else {
                    stringResource(R.string.theme_import_success_title)
                },
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(
                        R.string.theme_import_success_body,
                        theme.name,
                        theme.author,
                        theme.version
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
                if (warnings.isNotEmpty()) {
                    Surface(
                        color = colors.warningBg.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_theme_warnings_box")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WarningAmber,
                                    contentDescription = null,
                                    tint = colors.warningAccent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = stringResource(R.string.theme_import_warnings_header),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.warningAccent
                                )
                            }
                            warnings.forEach { warning ->
                                Text(
                                    text = "• $warning",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onActivateNow,
                modifier = Modifier.testTag("import_theme_activate_now_button")
            ) {
                Text(text = stringResource(R.string.theme_import_activate_now))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("import_theme_keep_current_button")
            ) {
                Text(text = stringResource(R.string.theme_import_keep_current))
            }
        },
        modifier = Modifier.testTag("import_theme_success_dialog")
    )
}
