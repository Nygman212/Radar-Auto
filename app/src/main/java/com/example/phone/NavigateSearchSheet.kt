package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.VehicleProfile
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme

internal data class PhoneRouteEvBadgeModel(
    val fullLabel: String,
    val compactLabel: String,
    val alertTier: EvRangeAlertTier,
    val isLiveCarHardwareSoc: Boolean
)

internal fun resolvePhoneRouteEvBadge(
    distanceMeters: Int?,
    activeProfile: VehicleProfile,
    evTelemetry: EvTelemetryState,
    carHardwareIsElectric: Boolean?,
    carSessionActive: Boolean,
    useMetricUnits: Boolean
): PhoneRouteEvBadgeModel? {
    if (distanceMeters == null || distanceMeters <= 0) return null
    if (!activeProfile.isResolvedElectricVehicle(carHardwareIsElectric)) return null
    val estimate = RadarAppState.estimateRouteEvUsage(
        distanceMeters = distanceMeters,
        useMetricUnits = useMetricUnits
    ) ?: return null

    val isLiveCarHardwareSoc =
        carSessionActive && evTelemetry.batteryPercent != null && evTelemetry.isElectricSourceActive
    val tilde = if (isLiveCarHardwareSoc) "" else "~"
    val fullLabel = "⚡ $tilde${estimate.estimatedUsedPercent}% used • " +
        "${estimate.estimatedArrivalPercent}% arrival ($tilde${estimate.estimatedArrivalRangeDisplay})"
    val compactLabel = "⚡ $tilde${estimate.estimatedUsedPercent}% used • " +
        "${estimate.estimatedArrivalPercent}%"

    val normEv = activeProfile.toEvConfig().normalized()
    val alertTier = EvRangeEstimator.classifyRangeTier(
        rangeMiles = estimate.estimatedArrivalRangeMiles,
        amberMiles = normEv.evAmberRangeMiles,
        redMiles = normEv.evRedRangeMiles
    )

    return PhoneRouteEvBadgeModel(
        fullLabel = fullLabel,
        compactLabel = compactLabel,
        alertTier = alertTier,
        isLiveCarHardwareSoc = isLiveCarHardwareSoc
    )
}

@Composable
internal fun PhoneEvRouteEstimateBadge(
    badge: PhoneRouteEvBadgeModel,
    compact: Boolean,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val tint = when (badge.alertTier) {
        EvRangeAlertTier.RED -> tc.dangerAccent
        EvRangeAlertTier.AMBER -> tc.warningAccent
        EvRangeAlertTier.NORMAL -> tc.successAccent
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = if (badge.alertTier == EvRangeAlertTier.NORMAL) 0.13f else 0.17f),
        border = BorderStroke(
            width = 1.dp,
            color = tint.copy(alpha = if (badge.alertTier == EvRangeAlertTier.NORMAL) 0.45f else 0.65f)
        ),
        modifier = modifier
    ) {
        Text(
            text = if (compact) badge.compactLabel else badge.fullLabel,
            fontFamily = MonoFontFamily,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
internal fun DestinationSearchBar(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit
) {
    val tc = RadarTheme.colors
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("destination_search_input"),
        label = { Text("Destination (TomTom Search)") },
        placeholder = { Text(stringResource(R.string.search_destination_hint)) },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = {
            if (isSearching) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = tc.accent,
                    modifier = Modifier.size(20.dp)
                )
            } else if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Clear")
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
        singleLine = true,
        shape = RoundedCornerShape(16.dp)
    )
}

@Composable
internal fun PlacePredictionCard(
    item: PlacePredictionItem,
    onSelect: () -> Unit,
    onStar: () -> Unit,
    evBadge: PhoneRouteEvBadgeModel? = null,
    isCompactEvBadge: Boolean = false
) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(tc.cardBorderWidth, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onSelect)
            .testTag("place_prediction_${item.placeId}")
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tc.accentContainer,
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.LocationOn, contentDescription = null, tint = tc.onAccentContainer)
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = item.primaryText,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val detailLine = listOfNotNull(
                    item.distanceText,
                    item.secondaryText.takeIf { it.isNotBlank() }
                ).joinToString(" • ")
                Text(
                    text = detailLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (evBadge != null) {
                    PhoneEvRouteEstimateBadge(
                        badge = evBadge,
                        compact = isCompactEvBadge,
                        modifier = Modifier.testTag("prediction_ev_badge_${item.placeId}")
                    )
                }
            }
            IconButton(
                onClick = onStar,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("star_prediction_${item.placeId}")
            ) {
                Icon(
                    imageVector = Icons.Default.StarBorder,
                    contentDescription = "Save ${item.primaryText} as favorite",
                    tint = tc.warningAccent
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send to navigation",
                tint = tc.accent
            )
        }
    }
}

@Composable
internal fun RecentDestinationCard(
    dest: RouteDestination,
    onSelect: () -> Unit,
    onStar: () -> Unit,
    evBadge: PhoneRouteEvBadgeModel? = null,
    isCompactEvBadge: Boolean = false
) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(tc.cardBorderWidth, tc.outline),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onSelect)
            .testTag("recent_destination_${dest.name}")
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = tc.successAccent.copy(alpha = 0.14f),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.History, contentDescription = null, tint = tc.successAccent)
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = dest.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (dest.address.isNotBlank()) {
                    Text(
                        text = dest.address,
                        style = MaterialTheme.typography.bodyMedium,
                        color = tc.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (evBadge != null) {
                    PhoneEvRouteEstimateBadge(
                        badge = evBadge,
                        compact = isCompactEvBadge,
                        modifier = Modifier.testTag("recent_ev_badge_${dest.name}")
                    )
                }
            }
            IconButton(
                onClick = onStar,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("star_recent_${dest.name}")
            ) {
                Icon(
                    imageVector = Icons.Default.StarBorder,
                    contentDescription = "Save ${dest.name} as favorite",
                    tint = tc.warningAccent
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = "Send to navigation",
                tint = tc.successAccent
            )
        }
    }
}

@Composable
internal fun NavigateReadyEmptyCard() {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(tc.cardBorderWidth, tc.outline),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = tc.accentContainer,
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Explore, contentDescription = null, tint = tc.onAccentContainer)
                }
            }
            Text(
                text = "Ready for TomTom Traffic & Corridor Filtering",
                style = MaterialTheme.typography.titleMedium,
                color = tc.headerText,
                textAlign = TextAlign.Center
            )
            Text(
                text = "Enter an address, highway exit, or POI above. Routes optimize for live TomTom traffic and sync to Android Auto.",
                style = MaterialTheme.typography.bodyMedium,
                color = tc.textSecondary,
                textAlign = TextAlign.Center
            )
        }
    }
}
