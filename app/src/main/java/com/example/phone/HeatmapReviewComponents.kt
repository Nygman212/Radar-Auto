package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteSuggestion
import com.example.heatmap.HeatmapAlertGroup
import com.example.state.RadarBand
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.uniden.RadarSignalIntelligence
import java.util.Locale

private val RADIUS_PRESETS_METERS = listOf(120.0, 250.0, 400.0)

@Composable
fun HeatmapGroupInspectorCard(
    group: HeatmapAlertGroup,
    onAutoMuteGroup: (HeatmapAlertGroup, Double) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    var selectedRadius by remember(group.id) {
        mutableDoubleStateOf(
            RADIUS_PRESETS_METERS.minByOrNull { kotlin.math.abs(it - group.suggestedRadiusMeters) } ?: 250.0
        )
    }

    val accent = when {
        group.isProtectedKaOrLaser -> colors.dangerAccent
        group.source == AlertSource.SABRE -> colors.warningAccent
        else -> colors.accent
    }
    val gunHint = if (group.source == AlertSource.RADAR && group.radarBand != null) {
        RadarSignalIntelligence.identifyGunFamilyHint(group.radarBand, group.frequencyGhz)
    } else null

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.5.dp, accent.copy(alpha = 0.75f)),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("heatmap_group_inspector_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = accent.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
                        ) {
                            Text(
                                text = "${group.source.label.uppercase()} • ${group.primaryLabel}",
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = colors.cardElevated
                        ) {
                            Text(
                                text = "${group.hitCount}× in 30d",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textPrimary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Text(
                        text = group.roadName.ifBlank { "Alert Group" },
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    val detailLine = buildString {
                        if (group.source == AlertSource.RADAR) {
                            append(String.format(Locale.US, "Avg %.1f/8 bars • Peak %d/8", group.avgPeakBars, group.maxPeakBars))
                            if (gunHint != null) append(" • $gunHint")
                        } else {
                            append("${group.sabreType?.label ?: "Road Alert"} • ${group.hitCount} sighting(s)")
                        }
                    }
                    Text(
                        text = detailLine,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("close_group_inspector_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close group inspector",
                        tint = colors.textSecondary
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = null,
                    tint = colors.warningAccent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Peak Window: ${group.peakHoursSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warningAccent
                )
            }

            if (!group.aiInsight.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.accentContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = group.aiInsight,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (group.canAutoMute) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Auto-Mute Zone Radius",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        RADIUS_PRESETS_METERS.forEach { radius ->
                            val isSelected = selectedRadius == radius
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedRadius = radius },
                                label = {
                                    Text(
                                        text = "${radius.toInt()} m",
                                        fontFamily = MonoFontFamily
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.accentContainer,
                                    selectedLabelColor = colors.onAccentContainer
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("zone_radius_${radius.toInt()}")
                            )
                        }
                    }
                }

                Button(
                    onClick = { onAutoMuteGroup(group, selectedRadius) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.warningBg,
                        contentColor = colors.onWarning
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("auto_mute_group_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Auto-Mute This Zone (${selectedRadius.toInt()} m)",
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.dangerBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("protected_ka_laser_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = colors.onDanger,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = "Ka / Laser Protected — Always Active",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = colors.onDanger
                            )
                            Text(
                                text = "Enforcement radar bands can never be muted or hidden by an auto-mute zone.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onDanger.copy(alpha = 0.9f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AutoMuteSuggestionCard(
    suggestion: AutoMuteSuggestion,
    onFocusOnMap: (AutoMuteSuggestion) -> Unit,
    onAccept: (AutoMuteSuggestion) -> Unit,
    onReject: (AutoMuteSuggestion) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val freqText = suggestion.frequencyGhz?.let { String.format(Locale.US, "%.3f GHz", it) }
        ?: "${suggestion.band.displayName}-Band"

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(1.dp, colors.warningAccent.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clickable { onFocusOnMap(suggestion) }
            .testTag("suggestion_card_${suggestion.fingerprintKey}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoFixHigh,
                            contentDescription = null,
                            tint = colors.warningAccent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "${suggestion.band.displayName} • $freqText",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.warningAccent
                        )
                    }
                    Text(
                        text = suggestion.roadName,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.accentContainer,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = "${suggestion.confidencePercent}% static",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onAccentContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = suggestion.reasonSummary,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { onAccept(suggestion) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.successBg,
                        contentColor = colors.onSuccess
                    ),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("accept_suggestion_${suggestion.fingerprintKey}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Accept Mute", fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = { onReject(suggestion) },
                    border = BorderStroke(1.dp, colors.outline),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reject_suggestion_${suggestion.fingerprintKey}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Reject", color = colors.textPrimary)
                }
            }
        }
    }
}

@Composable
fun SavedAutoMuteZoneCard(
    zone: AutoMuteZoneEntity,
    onFocusOnMap: (AutoMuteZoneEntity) -> Unit,
    onToggleEnabled: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val source = zone.alertSource()
    val badgeLabel = when (source) {
        AlertSource.RADAR -> {
            val band = zone.resolvedRadarBand()?.displayName ?: "K"
            val freq = zone.frequencyGhz?.let { String.format(Locale.US, " %.3f", it) }.orEmpty()
            "$band$freq"
        }
        AlertSource.SABRE -> zone.resolvedSabreType()?.label ?: "SABRE"
    }
    val badgeColor = if (zone.enabled) {
        if (source == AlertSource.RADAR) colors.accent else colors.warningAccent
    } else {
        colors.textMuted
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.card),
        border = BorderStroke(
            1.dp,
            if (zone.enabled) colors.outline else colors.divider
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("saved_zone_card_${zone.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = badgeColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.DoNotDisturbOn,
                            contentDescription = null,
                            tint = badgeColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = zone.roadName.ifBlank { "Saved Auto-Mute Zone" },
                        style = MaterialTheme.typography.titleSmall,
                        color = if (zone.enabled) colors.textPrimary else colors.textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val headingSuffix = if (source == AlertSource.RADAR) {
                        if (zone.matchHeading && zone.bearingDeg != null) {
                            " • ${com.example.heatmap.AutoMuteIntelligenceEngine.formatCardinalHeading(zone.bearingDeg)} ±${zone.headingToleranceDeg.toInt()}°"
                        } else {
                            " • Any dir"
                        }
                    } else {
                        ""
                    }
                    Text(
                        text = "$badgeLabel • ${zone.radiusMeters.toInt()} m$headingSuffix • ${zone.resolvedOrigin().label}",
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Switch(
                    checked = zone.enabled,
                    onCheckedChange = { onToggleEnabled(zone.id) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.onSuccess,
                        checkedTrackColor = colors.successBg
                    ),
                    modifier = Modifier.testTag("toggle_zone_${zone.id}")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { onFocusOnMap(zone) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("locate_zone_${zone.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.MyLocation,
                        contentDescription = "Locate zone on map",
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Locate",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                TextButton(
                    onClick = { onDelete(zone.id) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("delete_zone_${zone.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Delete auto-mute zone",
                        tint = colors.dangerAccent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Remove",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.dangerAccent,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}
