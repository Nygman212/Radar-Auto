package com.example.phone

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.DriverMode
import com.example.theme.CockpitThemeSpec
import com.example.theme.ThemeColorUtils
import com.example.theme.ThemeImportResult
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

/**
 * Universal Theme Engine subsection rendered inside Settings → Appearance:
 * - Enthusiast-gated theme selector, SAF `.zip` importer (`Custom Themes (X/10)`), custom-pack
 *   deletion confirmation, conditional vehicle color swatches (hidden when locked artwork),
 *   and single Theme Audio Cues On/Off toggle.
 * - Bandit Mode auto-exit ("Secret to Enter, Easy to Exit"): shows a compact
 *   "Channel 19 override active" notice with an Exit button even in Standard mode, and hides
 *   theme customization controls while active. Bandit never appears in the theme dropdown.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsCockpitThemeSection(
    viewModel: RadarHudViewModel,
    driverMode: DriverMode,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val themeState by viewModel.cockpitThemeState.collectAsStateWithLifecycle()
    val banditModeEnabled by viewModel.banditModeEnabled.collectAsStateWithLifecycle()
    val importResult by viewModel.themeImportDialogResult.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImportingTheme.collectAsStateWithLifecycle()

    val isEnthusiast = driverMode == DriverMode.ENTHUSIAST

    // Standard mode suppresses theme selection/import, but NEVER strands a user in Bandit Mode.
    if (!isEnthusiast && !banditModeEnabled) {
        return
    }

    var dropdownExpanded by remember { mutableStateOf(false) }
    var pendingDeleteThemeId by rememberSaveable { mutableStateOf<String?>(null) }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importCockpitThemeZip(uri)
        }
    }

    val activeTheme = themeState.activeTheme
    val catalogThemes = themeState.catalogThemes
    val builtInThemes = themeState.builtInThemes
    val customThemes = themeState.customThemes
    val hasMultipleThemes = catalogThemes.size > 1

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("appearance_cockpit_theme_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        // Compact Bandit / Channel 19 override notice + Exit button (visible in both Enthusiast and Standard)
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

        if (!isEnthusiast) {
            return@Column
        }

        // Active Theme Header + Conditional Dropdown Chevron (▼)
        Box(modifier = Modifier.fillMaxWidth()) {
            val headerTitle = stringResource(R.string.theme_header_format, activeTheme.name)
            val dropdownCd = stringResource(R.string.theme_dropdown_cd)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.cardElevated.copy(alpha = 0.65f))
                    .border(1.dp, colors.outline, RoundedCornerShape(12.dp))
                    .then(
                        if (hasMultipleThemes) {
                            Modifier
                                .clickable(role = Role.DropdownList) { dropdownExpanded = true }
                                .semantics { contentDescription = dropdownCd }
                                .testTag("appearance_theme_dropdown_trigger")
                        } else {
                            Modifier.testTag("appearance_theme_static_header")
                        }
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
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
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("appearance_active_theme_header")
                        )
                        if (!activeTheme.isBuiltIn) {
                            Text(
                                text = "${activeTheme.author} • v${activeTheme.version}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (hasMultipleThemes) {
                    Icon(
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = dropdownCd,
                        tint = colors.accent,
                        modifier = Modifier
                            .size(24.dp)
                            .testTag("appearance_theme_dropdown_chevron")
                    )
                }
            }

            if (hasMultipleThemes) {
                DropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                    modifier = Modifier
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
                            onClick = {
                                dropdownExpanded = false
                                viewModel.selectCockpitTheme(theme.id)
                            },
                            modifier = Modifier.testTag("theme_option_${theme.id}")
                        )
                    }

                    if (customThemes.isNotEmpty()) {
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = colors.divider,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                        Text(
                            text = stringResource(R.string.theme_section_custom),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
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
                                onClick = {
                                    dropdownExpanded = false
                                    viewModel.selectCockpitTheme(theme.id)
                                },
                                modifier = Modifier.testTag("theme_option_${theme.id}")
                            )
                        }
                    }
                }
            }
        }

        // Theme customization controls are hidden while Bandit Mode override is active
        if (!banditModeEnabled) {
            // Built-in Pit Wall Race Package Customizer (strictly hidden on Default, custom .zip themes, or Standard mode)
            if (activeTheme.isBuiltIn && activeTheme.id == CockpitThemeSpec.PIT_WALL_THEME_ID) {
                PitWallCustomizerCard(viewModel = viewModel)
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
                            val swatchColor = Color(ThemeColorUtils.parseArgb(swatch.hex, 0xFF94A3B8.toInt()))
                            val checkTint = if (swatchColor.luminance() > 0.55f) Color(0xFF0F172A) else Color.White
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.RadioButton) {
                                        viewModel.selectCockpitThemeSwatch(activeTheme.id, index)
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

            // Single Theme Audio Cues On/Off Toggle (presets remain strictly theme-defined)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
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
                    onCheckedChange = { viewModel.setThemeAudioCuesEnabled(it) },
                    modifier = Modifier.testTag("theme_audio_cues_switch")
                )
            }
        }

        // Import Theme (.zip) + Quiet Custom Themes (X/10) Counter + Conditional Custom Delete
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(
                    R.string.theme_custom_counter_format,
                    themeState.customSlotCount,
                    themeState.customSlotLimit
                ),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = MonoFontFamily,
                color = colors.textMuted,
                modifier = Modifier.testTag("custom_themes_counter")
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (!banditModeEnabled && !activeTheme.isBuiltIn) {
                    OutlinedButton(
                        onClick = { pendingDeleteThemeId = activeTheme.id },
                        border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.7f)),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("delete_custom_theme_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = stringResource(R.string.theme_delete_cd),
                            tint = colors.dangerAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.theme_delete_button),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.dangerAccent
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        zipPickerLauncher.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/octet-stream"
                            )
                        )
                    },
                    enabled = !isImporting,
                    border = BorderStroke(1.dp, colors.outline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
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
                            stringResource(R.string.theme_import_zip_button)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textPrimary
                    )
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
            ThemeImportSuccessDialog(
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

@Composable
private fun ThemeImportSuccessDialog(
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

/**
 * 3-chip selector ("Top HUD Text Size": Standard 1.0x, Large 1.15x, XL 1.30x) rendered inside
 * Settings → Appearance across both Standard and Enthusiast driver modes.
 */
@Composable
internal fun SettingsTopHudFontScaleSection(
    viewModel: RadarHudViewModel,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val currentScale by viewModel.topHudFontScale.collectAsStateWithLifecycle()
    val activePreset = com.example.state.TopHudFontScale.fromScale(currentScale)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("appearance_top_hud_font_scale_section"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalDivider(thickness = 1.dp, color = colors.divider)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "Top HUD Text Size",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary
                )
                Text(
                    text = "Enlarges top-left and top-right Android Auto boxes while keeping a safe center gap",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            SolidStatusBadge(
                text = activePreset.badge,
                containerColor = colors.accentContainer,
                contentColor = colors.onAccentContainer,
                modifier = Modifier.testTag("top_hud_font_scale_status_badge")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            com.example.state.TopHudFontScale.entries.forEach { preset ->
                val selected = activePreset == preset
                val chipTag = "top_hud_font_scale_${preset.name.lowercase()}"
                val chipLabel = "${preset.label} (${preset.badge})"
                if (selected) {
                    Button(
                        onClick = { viewModel.setTopHudFontScale(preset.scale) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(chipTag),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = if (colors.isDark) colors.canvas else colors.onDanger
                        )
                    ) {
                        Text(
                            text = chipLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = { viewModel.setTopHudFontScale(preset.scale) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(chipTag),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        border = BorderStroke(1.dp, colors.outline)
                    ) {
                        Text(
                            text = chipLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

