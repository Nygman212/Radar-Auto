package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.ui.theme.CockpitCardElevated
import com.example.ui.theme.CockpitDivider
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.RadarTheme
import com.example.ui.theme.TextSecondary

/**
 * Compact filtering dropdown button + menu that lets users toggle individual radar band types
 * (Ka-Band, K-Band, Laser, MRCD / POP, X / Other) on the map interface to reduce visual clutter.
 */
@Composable
fun RadarBandFilterMenuButton(
    visibleBands: Set<RadarBand>,
    onToggleBandGroup: (RadarBandFilterGroup) -> Unit,
    onSetVisibleBands: (Set<RadarBand>) -> Unit,
    buttonTestTag: String = "map_band_filter_button",
    compactOverlay: Boolean = false,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val enabledGroupsCount = remember(visibleBands) {
        RadarBandFilterGroup.entries.count { group -> group.bands.any { it in visibleBands } }
    }
    val totalGroups = RadarBandFilterGroup.entries.size
    val isFiltered = enabledGroupsCount < totalGroups

    Box(modifier = modifier) {
        Surface(
            onClick = { expanded = true },
            shape = RoundedCornerShape(14.dp),
            color = when {
                isFiltered -> RadarTheme.colors.accentContainer
                compactOverlay -> MaterialTheme.colorScheme.surface.copy(alpha = 0.90f)
                else -> MaterialTheme.colorScheme.surfaceContainerHigh
            },
            border = BorderStroke(
                1.dp,
                if (isFiltered) ElectricCyan else CockpitOutline
            ),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(buttonTestTag)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.FilterList,
                    contentDescription = "Filter radar bands on map",
                    tint = if (isFiltered) ElectricCyan else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (isFiltered) "Bands $enabledGroupsCount/$totalGroups" else "Bands (All)",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isFiltered) ElectricCyan else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.testTag("${buttonTestTag}_menu")
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "MAP RADAR BANDS",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                Text(
                    text = "Toggle bands on heat map & hotspots",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            HorizontalDivider(color = CockpitDivider)

            RadarBandFilterGroup.entries.forEach { group ->
                val checked = group.bands.any { it in visibleBands }
                val bandDotColor = when (group) {
                    RadarBandFilterGroup.KA_BAND, RadarBandFilterGroup.LASER -> LaserCrimson
                    RadarBandFilterGroup.MRCD_POP -> RadarAmber
                    else -> ElectricCyan
                }
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .background(bandDotColor, CircleShape)
                            )
                            Text(
                                text = group.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    },
                    trailingIcon = {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(
                                checkedColor = bandDotColor,
                                uncheckedColor = TextSecondary
                            )
                        )
                    },
                    onClick = { onToggleBandGroup(group) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("band_filter_item_${group.name.lowercase()}")
                )
            }

            HorizontalDivider(color = CockpitDivider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(
                    onClick = {
                        onSetVisibleBands(RadarBandFilterGroup.ALL_BANDS)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("band_filter_preset_all")
                ) {
                    Text("Show All", color = ElectricCyan)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = RadarTheme.colors.dangerBg,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("band_filter_preset_threats")
                ) {
                    TextButton(
                        onClick = {
                            onSetVisibleBands(RadarBandFilterGroup.THREAT_BANDS)
                        }
                    ) {
                        Text("Ka / Laser Only", color = RadarTheme.colors.onDanger)
                    }
                }
            }
        }
    }
}
