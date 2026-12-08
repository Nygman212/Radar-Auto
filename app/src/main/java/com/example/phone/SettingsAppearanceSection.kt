package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.state.TopHudFontScale
import com.example.ui.theme.RadarTheme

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
    val activePreset = TopHudFontScale.fromScale(currentScale)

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
            TopHudFontScale.entries.forEach { preset ->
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
