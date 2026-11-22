package com.example.phone

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapClusterSignature
import com.example.heatmap.HeatmapSpatialCluster
import com.example.state.AlertEncounter
import com.example.state.RadarBand
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import com.example.uniden.RadarSignalIntelligence
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val SHEET_RADIUS_PRESETS = listOf(120.0, 250.0, 400.0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClusterSignatureBottomSheet(
    cluster: HeatmapSpatialCluster,
    onMuteSignature: (HeatmapClusterSignature, Double, Boolean) -> Unit,
    onUnmuteSignature: (HeatmapClusterSignature) -> Unit,
    onUpdateZoneHeading: (String, Boolean) -> Unit,
    onUpdateZoneRadius: (String, Double) -> Unit,
    onDeleteEvent: (String) -> Unit,
    onDeleteCluster: (HeatmapSpatialCluster) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = RadarTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.card,
        contentColor = colors.textPrimary
    ) {
        ClusterSignatureSheetContent(
            cluster = cluster,
            onMuteSignature = onMuteSignature,
            onUnmuteSignature = onUnmuteSignature,
            onUpdateZoneHeading = onUpdateZoneHeading,
            onUpdateZoneRadius = onUpdateZoneRadius,
            onDeleteEvent = onDeleteEvent,
            onDeleteCluster = onDeleteCluster,
            onDismiss = onDismiss,
            modifier = Modifier.navigationBarsPadding()
        )
    }
}

@Composable
fun ClusterSignatureSheetContent(
    cluster: HeatmapSpatialCluster,
    onMuteSignature: (HeatmapClusterSignature, Double, Boolean) -> Unit,
    onUnmuteSignature: (HeatmapClusterSignature) -> Unit,
    onUpdateZoneHeading: (String, Boolean) -> Unit,
    onUpdateZoneRadius: (String, Double) -> Unit,
    onDeleteEvent: (String) -> Unit,
    onDeleteCluster: (HeatmapSpatialCluster) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    var confirmDeleteCluster by remember(cluster.id) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 18.dp)
            .testTag("cluster_signature_sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Sheet header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = cluster.roadName.ifBlank { "Alert Cluster" },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = colors.accentContainer
                    ) {
                        Text(
                            text = "${cluster.totalSessionCount} session${if (cluster.totalSessionCount == 1) "" else "s"}",
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onAccentContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = colors.cardElevated
                    ) {
                        Text(
                            text = "${cluster.signatures.size} signature${if (cluster.signatures.size == 1) "" else "s"}",
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                    if (cluster.mutedSessionCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = colors.warningAccent.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "${cluster.mutedSessionCount} muted",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warningAccent,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Peak Window: ${cluster.peakHoursSummary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("close_cluster_sheet_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close cluster details",
                    tint = colors.textSecondary
                )
            }
        }

        Text(
            text = "Mute individual Band + Frequency signatures below. Ka and Laser remain permanently protected.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .testTag("cluster_signature_list"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 2.dp)
        ) {
            items(
                items = cluster.signatures,
                key = { it.id }
            ) { signature ->
                ClusterSignatureCard(
                    signature = signature,
                    onMuteSignature = onMuteSignature,
                    onUnmuteSignature = onUnmuteSignature,
                    onUpdateZoneHeading = onUpdateZoneHeading,
                    onUpdateZoneRadius = onUpdateZoneRadius,
                    onDeleteEvent = onDeleteEvent
                )
            }

            item(key = "delete_cluster_footer") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(color = colors.divider)

                    // Data hygiene: Delete Cluster is strictly separate from Mute
                    if (!confirmDeleteCluster) {
                        OutlinedButton(
                            onClick = { confirmDeleteCluster = true },
                            border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.65f)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("delete_cluster_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteForever,
                                contentDescription = null,
                                tint = colors.dangerAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${stringResource(R.string.heatmap_delete_cluster)} (${cluster.totalSessionCount} events — does not mute)",
                                color = colors.dangerAccent,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.dangerBg.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, colors.dangerAccent.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Permanently delete all ${cluster.totalSessionCount} logged session(s) in this cluster? No mute zone will be created.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            confirmDeleteCluster = false
                                            onDeleteCluster(cluster)
                                        },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = colors.dangerBg,
                                            contentColor = colors.onDanger
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("confirm_delete_cluster_button")
                                    ) {
                                        Text("Confirm Delete", fontWeight = FontWeight.Bold)
                                    }
                                    OutlinedButton(
                                        onClick = { confirmDeleteCluster = false },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("cancel_delete_cluster_button")
                                    ) {
                                        Text("Cancel", color = colors.textPrimary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClusterSignatureCard(
    signature: HeatmapClusterSignature,
    onMuteSignature: (HeatmapClusterSignature, Double, Boolean) -> Unit,
    onUnmuteSignature: (HeatmapClusterSignature) -> Unit,
    onUpdateZoneHeading: (String, Boolean) -> Unit,
    onUpdateZoneRadius: (String, Double) -> Unit,
    onDeleteEvent: (String) -> Unit
) {
    val colors = RadarTheme.colors
    val bandKey = signature.band.name.lowercase(Locale.US)
    var selectedRadius by remember(signature.id, signature.matchedZone?.radiusMeters) {
        val initR = signature.matchedZone?.radiusMeters ?: 250.0
        mutableDoubleStateOf(
            SHEET_RADIUS_PRESETS.minByOrNull { kotlin.math.abs(it - initR) } ?: 250.0
        )
    }
    var matchHeading by remember(signature.id, signature.matchedZone?.matchHeading) {
        mutableStateOf(
            signature.matchedZone?.matchHeading
                ?: (signature.band == RadarBand.MRCD && signature.avgBearingDeg != null)
        )
    }
    var eventsExpanded by remember(signature.id) { mutableStateOf(false) }

    val accent = when {
        signature.isProtected -> colors.dangerAccent
        signature.band == RadarBand.MRCD -> colors.warningAccent
        else -> colors.accent
    }
    val gunHint = remember(signature.band, signature.frequencyGhz) {
        RadarSignalIntelligence.identifyGunFamilyHint(signature.band, signature.frequencyGhz)
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (signature.isMuted) colors.cardElevated.copy(alpha = 0.72f) else colors.cardElevated
        ),
        border = BorderStroke(
            width = if (signature.isMuted) 1.5.dp else 1.dp,
            color = when {
                signature.isMuted -> colors.warningAccent.copy(alpha = 0.7f)
                signature.isProtected -> colors.dangerAccent.copy(alpha = 0.65f)
                else -> colors.outline
            }
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("signature_card_$bandKey")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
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
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = signature.displayLabel,
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }

                        // Visual Muted / Active / Protected badge
                        val (statusText, statusBg, statusFg) = when {
                            signature.isProtected -> Triple("PROTECTED", colors.dangerBg, colors.onDanger)
                            signature.isMuted -> Triple("MUTED", colors.warningBg, colors.onWarning)
                            else -> Triple("ACTIVE", colors.successBg.copy(alpha = 0.2f), colors.successAccent)
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = statusBg,
                            modifier = Modifier.testTag("signature_status_$bandKey")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                if (signature.isMuted) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                                        contentDescription = null,
                                        tint = statusFg,
                                        modifier = Modifier.size(12.dp)
                                    )
                                } else if (signature.isProtected) {
                                    Icon(
                                        imageVector = Icons.Default.Shield,
                                        contentDescription = null,
                                        tint = statusFg,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                                Text(
                                    text = statusText,
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusFg
                                )
                            }
                        }
                    }

                    val metricsLine = buildString {
                        append("${signature.sessionCount}×")
                        append(String.format(Locale.US, " • Peak %d/10 (avg %.1f)", signature.maxPeakStrengthTen, signature.avgPeakStrengthTen))
                        if (signature.avgBearingDeg != null) {
                            append(" • ${AutoMuteIntelligenceEngine.formatCardinalHeading(signature.avgBearingDeg)}")
                        }
                        if (gunHint != null) append(" • $gunHint")
                    }
                    Text(
                        text = metricsLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (signature.canGeofenceMute) {
                    Switch(
                        checked = signature.isMuted,
                        onCheckedChange = { shouldMute ->
                            if (shouldMute) {
                                onMuteSignature(signature, selectedRadius, matchHeading)
                            } else {
                                onUnmuteSignature(signature)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = colors.onWarning,
                            checkedTrackColor = colors.warningBg
                        ),
                        modifier = Modifier.testTag("signature_mute_switch_$bandKey")
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = stringResource(R.string.heatmap_protected_band),
                        tint = colors.dangerAccent,
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("signature_protected_lock_$bandKey")
                    )
                }
            }

            if (signature.isProtected) {
                Text(
                    text = "${signature.band.displayName} is protected and can never be muted from the heatmap.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.dangerAccent,
                    modifier = Modifier.testTag("signature_protected_notice_$bandKey")
                )
            } else if (signature.canGeofenceMute) {
                FlowWrapRow(horizontalSpacing = 6.dp, verticalSpacing = 4.dp) {
                    SHEET_RADIUS_PRESETS.forEach { radius ->
                        FilterChip(
                            selected = selectedRadius == radius,
                            onClick = {
                                selectedRadius = radius
                                signature.matchedZone?.let { zone ->
                                    onUpdateZoneRadius(zone.id, radius)
                                }
                            },
                            label = {
                                Text(
                                    text = "${radius.toInt()} m",
                                    fontFamily = MonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.accentContainer,
                                selectedLabelColor = colors.onAccentContainer
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("sig_radius_${bandKey}_${radius.toInt()}")
                        )
                    }

                    // Directional heading match toggle (defaults ON for MRCD, toggleable to Any Direction)
                    val headingLabel = if (matchHeading && signature.avgBearingDeg != null) {
                        "Heading ${AutoMuteIntelligenceEngine.formatCardinalHeading(signature.avgBearingDeg)} ±45°"
                    } else {
                        stringResource(R.string.heatmap_any_direction)
                    }
                    FilterChip(
                        selected = matchHeading && signature.avgBearingDeg != null,
                        enabled = signature.avgBearingDeg != null,
                        onClick = {
                            val next = !matchHeading
                            matchHeading = next
                            signature.matchedZone?.let { zone ->
                                onUpdateZoneHeading(zone.id, next)
                            }
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Explore,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = {
                            Text(
                                text = headingLabel,
                                style = MaterialTheme.typography.labelSmall
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.warningAccent.copy(alpha = 0.2f),
                            selectedLabelColor = colors.warningAccent,
                            selectedLeadingIconColor = colors.warningAccent
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("signature_heading_toggle_$bandKey")
                    )
                }

                if (signature.band == RadarBand.MRCD) {
                    Text(
                        text = if (matchHeading && signature.avgBearingDeg != null) {
                            "MRCD geofence mutes only when traveling ${AutoMuteIntelligenceEngine.formatCardinalHeading(signature.avgBearingDeg)} (±45°). Global MRCD stays ON."
                        } else {
                            "MRCD geofence mutes this location in any direction. Global MRCD stays ON."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
            }

            // Expandable per-event list with Delete Event (separate from Mute)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = { eventsExpanded = !eventsExpanded },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("toggle_events_$bandKey")
                ) {
                    Text(
                        text = if (eventsExpanded) {
                            "Hide ${signature.encounters.size} event(s)"
                        } else {
                            "Manage ${signature.encounters.size} event(s)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.accent
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (eventsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = eventsExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    signature.encounters.forEach { enc ->
                        EncounterEventDeleteRow(
                            encounter = enc,
                            onDeleteEvent = onDeleteEvent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EncounterEventDeleteRow(
    encounter: AlertEncounter,
    onDeleteEvent: (String) -> Unit
) {
    val colors = RadarTheme.colors
    val timeText = remember(encounter.endedAtMs, encounter.startedAtMs) {
        val ts = encounter.endedAtMs.takeIf { it > 0L } ?: encounter.startedAtMs
        SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(ts))
    }
    val headingPart = encounter.bearingDeg?.let {
        " • ${AutoMuteIntelligenceEngine.formatCardinalHeading(it)}"
    }.orEmpty()

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.card,
        border = BorderStroke(1.dp, colors.divider),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textPrimary
                )
                Text(
                    text = "Peak ${encounter.peakStrengthTen}/10$headingPart",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
            }
            IconButton(
                onClick = { onDeleteEvent(encounter.id) },
                modifier = Modifier
                    .size(48.dp)
                    .testTag("delete_event_${encounter.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = stringResource(R.string.heatmap_delete_event),
                    tint = colors.dangerAccent
                )
            }
        }
    }
}
