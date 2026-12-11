package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.BsmManufacturer
import com.example.state.RadarHudSettings
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.uniden.BsmFilterAndModeController
import kotlin.math.roundToInt

/**
 * Expandable Manufacturer-Aware K-Band BSM Filter Drawer.
 *
 * Replaces the single static BSM toggle with:
 * - Master enable switch and live threshold/OEM summary
 * - Level 1–8 Suppression Threshold slider with live +3 Stationary/Crawl Boost (< 5 mph) readout
 * - Unconditional Police K-Band Safeguard (24.125 & 24.150 GHz ±0.002) indicator
 * - 10-manufacturer checklist showing each automotive platform's GHz frequency window
 */
@Composable
internal fun SettingsBsmFilterDrawer(
    settings: RadarHudSettings,
    currentSpeedMph: Double,
    onSaveSettings: (RadarHudSettings) -> Unit
) {
    val colors = RadarTheme.colors
    var expanded by rememberSaveable { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "bsmDrawerChevron"
    )

    val baseThreshold = settings.bsmSuppressionThreshold.coerceIn(
        BsmFilterAndModeController.MIN_BSM_THRESHOLD,
        BsmFilterAndModeController.MAX_BSM_THRESHOLD
    )
    val crawlBoostActive = BsmFilterAndModeController.isCrawlBoostActive(currentSpeedMph)
    val effectiveThreshold = BsmFilterAndModeController.effectiveSuppressionThreshold(
        baseThreshold = baseThreshold,
        speedMph = currentSpeedMph
    )
    val crawlPreviewThreshold = (baseThreshold + BsmFilterAndModeController.CRAWL_BOOST_BARS)
        .coerceAtMost(BsmFilterAndModeController.MAX_BSM_THRESHOLD)
    val enabledCount = settings.enabledBsmManufacturers.size
    val totalCount = BsmManufacturer.entries.size

    val headerSubtitle = when {
        !settings.bsmFilterEnabled -> "Disabled • Enable to configure Level 1–8 & OEM windows"
        crawlBoostActive -> "Lvl $baseThreshold → $effectiveThreshold (+3 Crawl) • $enabledCount/$totalCount OEMs"
        else -> "Lvl $baseThreshold • $enabledCount/$totalCount OEMs enabled"
    }
    val drawerExpanded = expanded && settings.bsmFilterEnabled

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardElevated,
        border = BorderStroke(1.dp, colors.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("bsm_filter_drawer")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(enabled = settings.bsmFilterEnabled) { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("bsm_filter_drawer_header"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = if (settings.bsmFilterEnabled) colors.accent else colors.textMuted,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.bsm_filter_drawer_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary,
                        maxLines = 2
                    )
                    Text(
                        text = headerSubtitle,
                        fontFamily = if (settings.bsmFilterEnabled) MonoFontFamily else null,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (crawlBoostActive && settings.bsmFilterEnabled) colors.accent else colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = settings.bsmFilterEnabled,
                    onCheckedChange = { enabled ->
                        if (!enabled) {
                            expanded = false
                        }
                        onSaveSettings(settings.copy(bsmFilterEnabled = enabled))
                    },
                    modifier = Modifier.testTag("toggle_bsm_filter")
                )
                if (settings.bsmFilterEnabled) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = if (drawerExpanded) "Collapse BSM filter drawer" else "Expand BSM filter drawer",
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(24.dp)
                            .rotate(chevronRotation)
                    )
                }
            }

            AnimatedVisibility(
                visible = drawerExpanded,
                enter = expandVertically(animationSpec = tween(200)),
                exit = shrinkVertically(animationSpec = tween(180))
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    HorizontalDivider(thickness = 1.dp, color = colors.divider)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SliderSettingRow(
                            title = stringResource(R.string.bsm_threshold_slider_title),
                            value = baseThreshold.toFloat(),
                            valueRange = BsmFilterAndModeController.MIN_BSM_THRESHOLD.toFloat()..BsmFilterAndModeController.MAX_BSM_THRESHOLD.toFloat(),
                            steps = BsmFilterAndModeController.MAX_BSM_THRESHOLD - BsmFilterAndModeController.MIN_BSM_THRESHOLD - 1,
                            valueFormatter = { v ->
                                val lvl = v.roundToInt().coerceIn(
                                    BsmFilterAndModeController.MIN_BSM_THRESHOLD,
                                    BsmFilterAndModeController.MAX_BSM_THRESHOLD
                                )
                                if (crawlBoostActive) {
                                    val boosted = (lvl + BsmFilterAndModeController.CRAWL_BOOST_BARS)
                                        .coerceAtMost(BsmFilterAndModeController.MAX_BSM_THRESHOLD)
                                    "Lvl $lvl → $boosted (+3)"
                                } else {
                                    "Lvl $lvl / 8"
                                }
                            },
                            onValueCommitted = { v ->
                                val next = v.roundToInt().coerceIn(
                                    BsmFilterAndModeController.MIN_BSM_THRESHOLD,
                                    BsmFilterAndModeController.MAX_BSM_THRESHOLD
                                )
                                onSaveSettings(settings.copy(bsmSuppressionThreshold = next))
                            },
                            testTag = "slider_bsm_threshold"
                        )

                        // Live Stationary / Crawl Boost (+3 bars < 5 mph) status bar
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = colors.card,
                            border = BorderStroke(
                                1.dp,
                                if (crawlBoostActive) colors.accent else colors.divider
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("bsm_crawl_boost_readout")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (crawlBoostActive) {
                                            "Stationary / Crawl Boost Active (< 5 mph)"
                                        } else {
                                            "Stationary / Crawl Boost (< 5 mph)"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (crawlBoostActive) colors.accent else colors.textPrimary
                                    )
                                    Text(
                                        text = if (crawlBoostActive) {
                                            "Active threshold raised +3 bars to Lvl $effectiveThreshold / 8"
                                        } else {
                                            "Auto-boosts +3 bars → Lvl $crawlPreviewThreshold / 8 in stopped traffic"
                                        },
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textSecondary
                                    )
                                }
                                SolidStatusBadge(
                                    text = if (crawlBoostActive) "+3 ACTIVE" else "+3 STANDBY",
                                    containerColor = if (crawlBoostActive) colors.accentContainer else colors.cardElevated,
                                    contentColor = if (crawlBoostActive) colors.onAccentContainer else colors.textSecondary
                                )
                            }
                        }

                        // Police K-Band Safeguard callout
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.bsm_police_safeguard_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary
                            )
                        }

                        HorizontalDivider(thickness = 1.dp, color = colors.divider)

                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Manufacturer K-Band Windows",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.accent
                            )
                            Text(
                                text = "(24.050–24.250 GHz)",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary
                            )
                        }

                        // Quick profile chips (Top 5 Noisy / All 10 / None)
                        FlowWrapRow(
                            horizontalSpacing = 8.dp,
                            verticalSpacing = 6.dp
                        ) {
                            FilterChip(
                                selected = settings.enabledBsmManufacturers == BsmManufacturer.DEFAULT_ENABLED,
                                onClick = {
                                    onSaveSettings(settings.copy(enabledBsmManufacturers = BsmManufacturer.DEFAULT_ENABLED))
                                },
                                label = { Text("Top 5 Noisy") },
                                colors = settingsThemeFilterChipColors(),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bsm_preset_top5")
                            )
                            FilterChip(
                                selected = settings.enabledBsmManufacturers.size == totalCount,
                                onClick = {
                                    onSaveSettings(settings.copy(enabledBsmManufacturers = BsmManufacturer.entries.toSet()))
                                },
                                label = { Text("All 10") },
                                colors = settingsThemeFilterChipColors(),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bsm_preset_all")
                            )
                            FilterChip(
                                selected = settings.enabledBsmManufacturers.isEmpty(),
                                onClick = {
                                    onSaveSettings(settings.copy(enabledBsmManufacturers = emptySet()))
                                },
                                label = { Text("None") },
                                colors = settingsThemeFilterChipColors(),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("bsm_preset_none")
                            )
                        }

                        // 10-Manufacturer Checklist
                        BsmManufacturer.entries.forEachIndexed { idx, manufacturer ->
                            val isChecked = manufacturer in settings.enabledBsmManufacturers
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("bsm_mfr_${manufacturer.name.lowercase()}")
                                    .toggleable(
                                        value = isChecked,
                                        enabled = settings.bsmFilterEnabled,
                                        role = Role.Switch,
                                        onValueChange = { checked ->
                                            val updated = if (checked) {
                                                settings.enabledBsmManufacturers + manufacturer
                                            } else {
                                                settings.enabledBsmManufacturers - manufacturer
                                            }
                                            onSaveSettings(settings.copy(enabledBsmManufacturers = updated))
                                        }
                                    )
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = manufacturer.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = manufacturer.formattedWindow(),
                                        fontFamily = MonoFontFamily,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isChecked && settings.bsmFilterEnabled) colors.accent else colors.textMuted
                                    )
                                }
                                Switch(
                                    checked = isChecked,
                                    onCheckedChange = null,
                                    enabled = settings.bsmFilterEnabled
                                )
                            }
                            if (idx < BsmManufacturer.entries.lastIndex) {
                                HorizontalDivider(
                                    thickness = 1.dp,
                                    color = colors.divider.copy(alpha = 0.55f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
