package com.example.phone

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.Whatshot
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Place
import androidx.compose.ui.graphics.Color
import com.example.lockout.LockoutEngine
import com.example.service.MapsConfig
import com.example.state.AircraftTarget
import com.example.state.HeatMapCluster
import com.example.state.HeatmapFilterMode
import com.example.state.MapViewTheme
import com.example.state.PoiCategory
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RadarHudSettings
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.LaserCrimsonDim
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarAmberDim
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextSecondary
import com.example.uniden.RadarSignalIntelligence
import java.util.Locale

@Composable
fun MapViewThemePickerButton(
    selectedTheme: MapViewTheme,
    onSelectTheme: (MapViewTheme) -> Unit,
    modifier: Modifier = Modifier,
    buttonTestTag: String = "map_theme_picker_button"
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Surface(
            shape = CircleShape,
            color = CockpitObsidian.copy(alpha = 0.85f),
            border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.6f)),
            modifier = Modifier.size(48.dp)
        ) {
            IconButton(
                onClick = { expanded = true },
                modifier = Modifier.testTag(buttonTestTag)
            ) {
                Icon(
                    imageVector = Icons.Default.Map,
                    contentDescription = "Switch map view theme (${selectedTheme.label})",
                    tint = ElectricCyan
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = CockpitCardElevated
        ) {
            val normalizedSelected = selectedTheme.normalizedForTomTom()
            MapViewTheme.PRIMARY_THEMES.forEach { theme ->
                val isSelected = theme == normalizedSelected
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                text = theme.label,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) ElectricCyan else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = theme.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Selected",
                                tint = ElectricCyan
                            )
                        }
                    } else null,
                    onClick = {
                        onSelectTheme(theme)
                        expanded = false
                    },
                    modifier = Modifier.testTag("map_theme_menu_${theme.name.lowercase()}")
                )
            }
        }
    }
}

@Composable
fun MapLayersControlCard(
    settings: RadarHudSettings,
    heatmapFilterMode: HeatmapFilterMode,
    totalEncounters: Int,
    filteredEncountersCount: Int,
    clusters: List<HeatMapCluster>,
    aircraftTargets: List<AircraftTarget>,
    selectedClusterId: String?,
    isTaggingEncounters: Boolean,
    onToggleHeatmap: () -> Unit,
    onToggleWeatherRadar: () -> Unit,
    onToggleAircraft: () -> Unit,
    onSelectHeatmapFilter: (HeatmapFilterMode) -> Unit,
    onAiTagEncounters: () -> Unit,
    onSelectCluster: (HeatMapCluster) -> Unit,
    visibleBands: Set<RadarBand> = RadarBandFilterGroup.ALL_BANDS,
    onToggleBandGroup: (RadarBandFilterGroup) -> Unit = {},
    onSetVisibleBands: (Set<RadarBand>) -> Unit = {},
    onSelectViewTheme: (MapViewTheme) -> Unit = {},
    sabreHistoryCount: Int = 0,
    sabreZones: List<SabreHeatZone> = emptyList(),
    sabreEnforcementOnly: Boolean = false,
    selectedSabreZoneId: String? = null,
    onToggleSabreHeatmap: () -> Unit = {},
    onToggleSabreEnforcementOnly: () -> Unit = {},
    onClearSabreHistory: () -> Unit = {},
    onSelectSabreZone: (SabreHeatZone) -> Unit = {},
    onToggleTraffic: () -> Unit = {},
    routePoisCount: Int = 0,
    onTogglePoiCategory: (PoiCategory) -> Unit = {},
    onToggleAvoidTolls: () -> Unit = {},
    onToggleAvoidHighways: () -> Unit = {}
) {
    val orbitCount = remember(aircraftTargets) {
        aircraftTargets.count { it.isLikelyLawEnforcementOrbit }
    }
    val topClusters = remember(clusters) { clusters.take(4) }
    val topSabreZones = remember(sabreZones) { sabreZones.take(4) }

    val colors = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(colors.cardBorderWidth, colors.outline),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Layers, contentDescription = null, tint = colors.accent)
                    Text(
                        text = "Map View & Tactical Overlays",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.headerText
                    )
                }
                Text(
                    text = "$filteredEncountersCount/$totalEncounters hits",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val normalizedTheme = settings.mapViewTheme.normalizedForTomTom()
                Text(
                    text = "TomTom Map Style: ${normalizedTheme.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                FlowWrapRow(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp
                ) {
                    MapViewTheme.PRIMARY_THEMES.forEach { theme ->
                        val selected = normalizedTheme == theme
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectViewTheme(theme) },
                            label = { Text(theme.shortLabel) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyanDim,
                                selectedLabelColor = ElectricCyan
                            ),
                            modifier = Modifier.testTag("map_theme_chip_${theme.name.lowercase()}")
                        )
                    }
                    FilterChip(
                        selected = settings.avoidTolls,
                        onClick = onToggleAvoidTolls,
                        label = { Text("Avoid Tolls") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RadarAmberDim,
                            selectedLabelColor = RadarAmber
                        ),
                        modifier = Modifier.testTag("toggle_avoid_tolls_chip")
                    )
                    FilterChip(
                        selected = settings.avoidHighways,
                        onClick = onToggleAvoidHighways,
                        label = { Text("Avoid Highways") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RadarAmberDim,
                            selectedLabelColor = RadarAmber
                        ),
                        modifier = Modifier.testTag("toggle_avoid_highways_chip")
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val enabledCount = settings.enabledPoiCategories.size
                val poiHeader = when {
                    enabledCount > 0 && routePoisCount > 0 -> "Route POIs ($routePoisCount along route • tap map pin to add stop)"
                    enabledCount > 0 && !MapsConfig.hasConfiguredTomTomKey() -> "Route POIs ($enabledCount active • add TomTom key in Settings → API Keys & Integrations)"
                    enabledCount > 0 -> "Route POIs ($enabledCount categories active)"
                    else -> "Route POIs (select stops to highlight while driving)"
                }
                Text(
                    text = poiHeader,
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalEmerald
                )
                FlowWrapRow(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp
                ) {
                    PoiCategory.entries.forEach { category ->
                        val selected = category in settings.enabledPoiCategories
                        val accent = Color(category.markerColorArgb)
                        FilterChip(
                            selected = selected,
                            onClick = { onTogglePoiCategory(category) },
                            label = { Text(category.shortLabel) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Place,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = accent.copy(alpha = 0.22f),
                                selectedLabelColor = accent,
                                selectedLeadingIconColor = accent
                            ),
                            modifier = Modifier.testTag("poi_category_chip_${category.name.lowercase()}")
                        )
                    }
                }
            }

            FlowWrapRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp
            ) {
                FilterChip(
                    selected = settings.showHeatmapLayer,
                    onClick = onToggleHeatmap,
                    label = { Text("Heat Map") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Whatshot,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RadarTheme.colors.dangerBg,
                        selectedLabelColor = RadarTheme.colors.onDanger,
                        selectedLeadingIconColor = RadarTheme.colors.onDanger
                    ),
                    modifier = Modifier.testTag("toggle_heatmap_layer")
                )

                FilterChip(
                    selected = settings.showSabreHeatmapLayer,
                    onClick = onToggleSabreHeatmap,
                    label = { Text("SABRE Heatmap") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Shield,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = RadarAmberDim,
                        selectedLabelColor = RadarAmber,
                        selectedLeadingIconColor = RadarAmber
                    ),
                    modifier = Modifier.testTag("toggle_sabre_heatmap_layer")
                )

                val hasTomTomKey = MapsConfig.hasConfiguredTomTomKey()
                FilterChip(
                    selected = settings.showTrafficLayer && hasTomTomKey,
                    onClick = onToggleTraffic,
                    label = { Text(if (hasTomTomKey) "Orbis Traffic" else "Traffic (Add Key)") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Traffic,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = SignalEmerald.copy(alpha = 0.20f),
                        selectedLabelColor = SignalEmerald,
                        selectedLeadingIconColor = SignalEmerald
                    ),
                    modifier = Modifier.testTag("toggle_traffic_layer")
                )

                FilterChip(
                    selected = settings.showWeatherRadarLayer,
                    onClick = onToggleWeatherRadar,
                    label = { Text("NEXRAD") },
                    leadingIcon = {
                        Icon(
                            Icons.Default.WaterDrop,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ElectricCyanDim,
                        selectedLabelColor = ElectricCyan,
                        selectedLeadingIconColor = ElectricCyan
                    ),
                    modifier = Modifier.testTag("toggle_nexrad_layer")
                )

                FilterChip(
                    selected = settings.showAircraftLayer,
                    onClick = onToggleAircraft,
                    label = {
                        val suffix = when {
                            orbitCount > 0 -> " (${orbitCount}!)"
                            aircraftTargets.isNotEmpty() -> " (${aircraftTargets.size})"
                            else -> ""
                        }
                        Text("ADS-B$suffix")
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Flight,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = if (orbitCount > 0) RadarAmberDim else ElectricCyanDim,
                        selectedLabelColor = if (orbitCount > 0) RadarAmber else ElectricCyan,
                        selectedLeadingIconColor = if (orbitCount > 0) RadarAmber else ElectricCyan
                    ),
                    modifier = Modifier.testTag("toggle_aircraft_layer")
                )

                OutlinedButton(
                    onClick = onAiTagEncounters,
                    enabled = !isTaggingEncounters && totalEncounters > 0,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ai_tag_encounters_button"),
                    border = BorderStroke(
                        1.dp,
                        if (totalEncounters > 0) ElectricCyan.copy(alpha = 0.6f) else CockpitOutline
                    )
                ) {
                    if (isTaggingEncounters) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = ElectricCyan,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isTaggingEncounters) "Tagging..." else "AI Tag Hits")
                }
            }

            if (settings.showHeatmapLayer) {
                FlowWrapRow(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp
                ) {
                    RadarBandFilterMenuButton(
                        visibleBands = visibleBands,
                        onToggleBandGroup = onToggleBandGroup,
                        onSetVisibleBands = onSetVisibleBands,
                        buttonTestTag = "layers_band_filter_button"
                    )
                    HeatmapFilterMode.entries.forEach { mode ->
                        val selected = heatmapFilterMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectHeatmapFilter(mode) },
                            label = { Text(mode.label) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ElectricCyanDim,
                                selectedLabelColor = ElectricCyan
                            ),
                            modifier = Modifier.testTag("heatmap_filter_${mode.name.lowercase()}")
                        )
                    }
                }

                if (clusters.isEmpty()) {
                    Text(
                        text = if (totalEncounters == 0) {
                            "No geo-stamped R8 encounters yet. Hits auto-log as you drive to build your heat map."
                        } else {
                            "No clusters match '${heatmapFilterMode.label}'. Try switching filter to All Hits."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                } else {
                    Text(
                        text = "Top Alert Hotspots (tap to inspect or lock out):",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                    FlowWrapRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 6.dp
                    ) {
                        topClusters.forEach { cluster ->
                            val isSelected = cluster.id == selectedClusterId
                            val tint = when (cluster.dominantBand) {
                                RadarBand.LASER, RadarBand.KA -> LaserCrimson
                                RadarBand.MRCD, RadarBand.POP -> RadarAmber
                                else -> ElectricCyan
                            }
                            Surface(
                                onClick = { onSelectCluster(cluster) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) tint.copy(alpha = 0.22f) else CockpitCardElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) tint else CockpitOutline
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("hotspot_chip_${cluster.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "${cluster.dominantBand.displayName} x${cluster.encounterCount}",
                                        fontFamily = MonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tint
                                    )
                                    Text(
                                        text = cluster.roadName.ifBlank { "Corridor" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (settings.showSabreHeatmapLayer) {
                HorizontalDivider(thickness = 1.dp, color = CockpitDivider)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Historical SABRE Trap Zones ($sabreHistoryCount spots • ${sabreZones.size} zones)",
                        style = MaterialTheme.typography.labelSmall,
                        color = RadarAmber
                    )
                    if (sabreHistoryCount > 0) {
                        TextButton(
                            onClick = onClearSabreHistory,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clear_sabre_history_button")
                        ) {
                            Text("Clear", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                FlowWrapRow(
                    horizontalSpacing = 8.dp,
                    verticalSpacing = 6.dp
                ) {
                    FilterChip(
                        selected = sabreEnforcementOnly,
                        onClick = onToggleSabreEnforcementOnly,
                        label = { Text("Traps & Police Only") },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = RadarAmberDim,
                            selectedLabelColor = RadarAmber
                        ),
                        modifier = Modifier.testTag("toggle_sabre_traps_only")
                    )

                    topSabreZones.forEach { zone ->
                        val isSelected = zone.id == selectedSabreZoneId
                        val tint = when (zone.dominantType) {
                            SabreAlertType.SPEED_TRAP, SabreAlertType.POLICE -> LaserCrimson
                            SabreAlertType.CAMERA -> RadarAmber
                            else -> ElectricCyan
                        }
                        Surface(
                            onClick = { onSelectSabreZone(zone) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (isSelected) tint.copy(alpha = 0.22f) else CockpitCardElevated,
                            border = BorderStroke(1.dp, if (isSelected) tint else CockpitOutline),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("sabre_zone_chip_${zone.id}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "${zone.dominantType.label} x${zone.totalReports}",
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = tint
                                )
                                Text(
                                    text = zone.roadName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                if (sabreZones.isEmpty()) {
                    Text(
                        text = "No historical SABRE alerts recorded yet. Police, trap, and hazard feeds auto-accumulate here as you drive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
fun ClusterInspectorCard(
    cluster: HeatMapCluster,
    isTaggingEncounters: Boolean,
    onAiTag: () -> Unit,
    onLockoutCluster: (HeatMapCluster) -> Unit,
    onDismiss: () -> Unit
) {
    val canLockout = LockoutEngine.isEligibleForAutoLockout(cluster.dominantBand)
    val gunHint = RadarSignalIntelligence.identifyGunFamilyHint(
        cluster.dominantBand,
        cluster.dominantFrequencyGhz
    )
    val freqLabel = cluster.dominantFrequencyGhz?.let { String.format(Locale.US, "%.3f GHz", it) }
        ?: cluster.dominantBand.displayName
    val accent = when (cluster.dominantBand) {
        RadarBand.LASER, RadarBand.KA -> LaserCrimson
        RadarBand.MRCD, RadarBand.POP -> RadarAmber
        else -> ElectricCyan
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.2.dp, accent.copy(alpha = 0.7f)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cluster_inspector_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "HOTSPOT CLUSTER INSPECTOR",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent
                    )
                    Text(
                        text = cluster.roadName.ifBlank { "Corridor Hotspot" },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val gunDetail = if (gunHint != null) " • $gunHint" else ""
                    Text(
                        text = "${cluster.dominantBand.displayName} ($freqLabel)$gunDetail • ${cluster.encounterCount} hit(s) • Score ${String.format(Locale.US, "%.1f", cluster.threatScore)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close hotspot inspector")
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Default.Schedule,
                    contentDescription = null,
                    tint = RadarAmber,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Peak Window: ${cluster.peakHoursSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = RadarAmber
                )
            }

            if (cluster.dominantTags.isNotEmpty()) {
                FlowWrapRow(horizontalSpacing = 8.dp, verticalSpacing = 6.dp) {
                    cluster.dominantTags.forEach { tag ->
                        val tagColor = if (tag.isThreat) LaserCrimson else SignalEmerald
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = tagColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, tagColor.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = tag.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = tagColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            val aiNote = cluster.latestAiExplanation
            if (!aiNote.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ElectricCyanDim.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "AI Insight: $aiNote",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onAiTag,
                    enabled = !isTaggingEncounters,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ElectricCyan)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isTaggingEncounters) "Tagging..." else "AI Classify")
                }

                if (canLockout) {
                    OutlinedButton(
                        onClick = { onLockoutCluster(cluster) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RadarAmber),
                        border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("lockout_cluster_button")
                    ) {
                        Icon(Icons.Default.DoNotDisturbOn, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Lock Out Spot")
                    }
                } else {
                    val tc = RadarTheme.colors
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tc.dangerBg,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Ka/Laser Always On",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = tc.onDanger
                            )
                        }
                    }
                }
            }
        }
    }
}
