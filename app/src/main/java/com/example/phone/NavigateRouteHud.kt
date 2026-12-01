package com.example.phone

import android.location.Location
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Traffic
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.service.DirectionProgressFormatter
import com.example.service.EtaStabilizer
import com.example.service.MapsConfig
import com.example.state.RouteDestination
import com.example.state.MapViewTheme
import com.example.state.NavStepPreview
import com.example.state.RoutePoi
import com.example.state.TrafficIncident
import com.example.state.TrafficIncidentCategory
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale

@Composable
internal fun NavigateHeaderBar(
    mapViewTheme: MapViewTheme,
    carSessionActive: Boolean
) {
    val tc = RadarTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "TomTom Navigation",
                style = MaterialTheme.typography.headlineMedium,
                color = tc.textPrimary
            )
            val hasTomTom = MapsConfig.hasConfiguredTomTomKey()
            val mapEngineTag = if (hasTomTom) {
                "TomTom Maps & Orbis Traffic"
            } else {
                "Dark Cockpit Grid (Add TOMTOM_API_KEY)"
            }
            val normalizedTheme = mapViewTheme.normalizedForTomTom()
            Text(
                text = "${normalizedTheme.shortLabel} • $mapEngineTag synced with Android Auto.",
                style = MaterialTheme.typography.bodyMedium,
                color = tc.textSecondary
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (carSessionActive) tc.successAccent.copy(alpha = 0.18f) else tc.card,
            border = BorderStroke(
                1.dp,
                if (carSessionActive) tc.successAccent else tc.outline
            )
        ) {
            Text(
                text = if (carSessionActive) "AUTO LINKED" else "TOMTOM",
                style = MaterialTheme.typography.labelSmall,
                color = if (carSessionActive) tc.successAccent else tc.accent,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
internal fun TrafficSavingsNoticeBanner(
    notice: String,
    onDismiss: () -> Unit
) {
    val tc = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = tc.successAccent.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, tc.successAccent.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("traffic_savings_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Bolt,
                    contentDescription = null,
                    tint = tc.successAccent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = notice,
                    style = MaterialTheme.typography.titleSmall,
                    color = tc.successAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss traffic route notice",
                    tint = tc.successAccent
                )
            }
        }
    }
}

@Composable
internal fun LiveTrafficIncidentsBanner(incidents: List<TrafficIncident>) {
    val tc = RadarTheme.colors
    val leadIncident = incidents.firstOrNull() ?: return
    val incidentAccent = when (leadIncident.category) {
        TrafficIncidentCategory.ACCIDENT,
        TrafficIncidentCategory.ROAD_CLOSED -> tc.dangerAccent
        else -> tc.warningAccent
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = incidentAccent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, incidentAccent.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("live_traffic_incidents_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = null,
                tint = incidentAccent,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                val headerSuffix = if (incidents.size > 1) {
                    " (+${incidents.size - 1} more)"
                } else {
                    ""
                }
                Text(
                    text = "TOMTOM TRAFFIC INCIDENT AHEAD$headerSuffix",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = incidentAccent
                )
                Text(
                    text = leadIncident.shortBanner(),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (leadIncident.description.isNotBlank()) {
                    Text(
                        text = leadIncident.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = tc.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun SelectedPoiPitStopCard(
    poi: RoutePoi,
    activeDest: RouteDestination?,
    activePitStop: RoutePoi?,
    onAddPitStop: (RoutePoi) -> Unit,
    onRemovePitStop: () -> Unit,
    onDismiss: () -> Unit
) {
    val tc = RadarTheme.colors
    val accent = Color(poi.category.markerColorArgb)
    val isCurrentPitStop = activePitStop?.id == poi.id
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.2.dp, accent.copy(alpha = 0.75f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("poi_pitstop_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${poi.category.label.uppercase(Locale.US)} • ${poi.formattedDetourLabel()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = accent
                    )
                    Text(
                        text = poi.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (poi.evAvailability != null) {
                        val ev = poi.evAvailability
                        val evColor = if (ev.availableStalls > 0) tc.successAccent else tc.dangerAccent
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = evColor.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, evColor.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .testTag("poi_ev_availability_badge")
                        ) {
                            Text(
                                text = "LIVE STALLS: ${ev.formattedSummary()}",
                                fontFamily = MonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = evColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    if (poi.address.isNotBlank()) {
                        Text(
                            text = poi.address,
                            style = MaterialTheme.typography.bodySmall,
                            color = tc.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Dismiss POI preview")
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isCurrentPitStop) {
                    OutlinedButton(
                        onClick = onRemovePitStop,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("remove_selected_pitstop_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Remove Pit-Stop")
                    }
                } else {
                    FilledTonalButton(
                        onClick = { onAddPitStop(poi) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("add_poi_pitstop_button")
                    ) {
                        Icon(Icons.Default.AddLocationAlt, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (activeDest != null) "Add Pit-Stop" else "Route Here")
                    }
                }
            }
        }
    }
}

@Composable
internal fun StopsAlongRouteCard(
    routePois: List<RoutePoi>,
    activeDest: RouteDestination?,
    activePitStop: RoutePoi?,
    onSelectPoi: (RoutePoi) -> Unit,
    onAddPitStop: (RoutePoi) -> Unit,
    onClearPitStop: () -> Unit
) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, tc.successAccent.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("route_pois_list_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Stops Along Route (${routePois.size})",
                style = MaterialTheme.typography.titleMedium,
                color = tc.successAccent
            )
            routePois.take(6).forEach { poi ->
                val accent = Color(poi.category.markerColorArgb)
                val isStop = activePitStop?.id == poi.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectPoi(poi) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = accent.copy(alpha = 0.2f),
                        border = BorderStroke(1.dp, accent),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = if (isStop) "★" else poi.category.badgeGlyph,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = accent
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = poi.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${poi.category.shortLabel} • ${poi.formattedDetourLabel()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = tc.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            if (isStop) onClearPitStop()
                            else onAddPitStop(poi)
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("poi_list_action_${poi.id}")
                    ) {
                        Text(if (isStop) "Skip" else if (activeDest != null) "+ Stop" else "Go")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ActiveRouteGuidanceCard(
    activeDest: RouteDestination,
    navStep: NavStepPreview?,
    currentLocation: Location?,
    currentRoadName: String?,
    activePitStop: RoutePoi?,
    onClearPitStop: () -> Unit,
    onStopNavigation: () -> Unit,
    onSimulateDrive: () -> Unit
) {
    val tc = RadarTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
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
                    Icon(Icons.Default.Navigation, contentDescription = null, tint = tc.accent)
                    Text(
                        text = "TOMTOM LIVE TRAFFIC ROUTE",
                        style = MaterialTheme.typography.labelSmall,
                        color = tc.accent
                    )
                }
                val delaySec = navStep?.trafficDelaySeconds ?: 0
                val delayMin = ((delaySec + 30) / 60).coerceAtLeast(0)
                val badgeColor = when {
                    delayMin >= 5 -> tc.dangerAccent
                    delayMin >= 1 -> tc.warningAccent
                    else -> tc.successAccent
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.6f)),
                    modifier = Modifier.testTag("active_route_traffic_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Traffic,
                            contentDescription = null,
                            tint = badgeColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (delayMin >= 1) "+${delayMin}m traffic" else "Traffic Clear",
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor
                        )
                    }
                }
            }
            Text(
                text = activeDest.name,
                style = MaterialTheme.typography.titleLarge
            )
            if (activeDest.address.isNotBlank()) {
                Text(
                    text = activeDest.address,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.textSecondary
                )
            }
            val liveVsHistoric = navStep?.formattedLiveVsHistoricLabel()
            if (!liveVsHistoric.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = tc.accentContainer,
                    border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.5f)),
                    modifier = Modifier.testTag("live_vs_historic_eta_badge")
                ) {
                    Text(
                        text = liveVsHistoric,
                        fontFamily = MonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = tc.onAccentContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            navStep?.let { step ->
                val nowTravelingLabel = DirectionProgressFormatter.formatNowTraveling(
                    bearingDeg = currentLocation?.takeIf { it.hasBearing() }?.bearing?.toDouble(),
                    roadName = currentRoadName ?: step.roadName
                )
                val context = androidx.compose.ui.platform.LocalContext.current
                val arrivalClockText = EtaStabilizer.formatArrivalClockTime(
                    remainingSeconds = step.remainingSeconds,
                    remainingMeters = step.remainingMeters,
                    is24Hour = android.text.format.DateFormat.is24HourFormat(context)
                )
                val stabilizedEtaText = EtaStabilizer.formatRemainingMinutes(
                    remainingSeconds = step.remainingSeconds,
                    remainingMeters = step.remainingMeters
                )
                val remainingMilesText = com.example.auto.TurnManeuverHudView.formatRemainingTripDistance(
                    step.remainingMeters
                )
                val combinedEtaLabel = buildString {
                    append(arrivalClockText)
                    append(" • ")
                    append(stabilizedEtaText)
                    if (remainingMilesText.isNotBlank()) {
                        append(" • ")
                        append(remainingMilesText)
                    }
                }
                val stepProgress = DirectionProgressFormatter.computeStepProgress(
                    remainingMeters = step.distanceMeters,
                    initialStepMeters = step.stepInitialDistanceMeters
                )
                val progressColor = if (step.distanceMeters <= 153) tc.warningAccent else tc.accent
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = nowTravelingLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = tc.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("now_traveling_indicator")
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = tc.successAccent.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, tc.successAccent.copy(alpha = 0.55f)),
                        modifier = Modifier.testTag("stabilized_eta_badge")
                    ) {
                        Text(
                            text = combinedEtaLabel,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = tc.successAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                LinearProgressIndicator(
                    progress = { stepProgress },
                    color = progressColor,
                    trackColor = tc.outline.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .testTag("direction_progress_bar")
                )
                Text(
                    text = "Next: ${step.instruction} (${formatMetersShort(step.distanceMeters)})",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.successAccent
                )
            }
            activePitStop?.let { stop ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tc.warningAccent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, tc.warningAccent.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("active_pitstop_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Place,
                                contentDescription = null,
                                tint = tc.warningAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = "PIT-STOP (${stop.category.shortLabel.uppercase(Locale.US)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = tc.warningAccent
                                )
                                Text(
                                    text = stop.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        val isLoopActive by com.example.state.RadarAppState.isSimulationLoopActive.collectAsStateWithLifecycle()
                        OutlinedButton(
                            onClick = { if (!isLoopActive) onClearPitStop() },
                            enabled = !isLoopActive,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("skip_pitstop_button")
                        ) {
                            Text("Skip Stop")
                        }
                    }
                }
            }
            val isLoopActive by com.example.state.RadarAppState.isSimulationLoopActive.collectAsStateWithLifecycle()
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { if (!isLoopActive) onStopNavigation() },
                    enabled = !isLoopActive,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("navigate_stop_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.stop_guidance))
                }
                FilledTonalButton(
                    onClick = { if (!isLoopActive) onSimulateDrive() },
                    enabled = !isLoopActive,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("simulate_drive_button")
                ) {
                    Icon(Icons.Default.DirectionsCar, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Simulate Drive")
                }
            }
        }
    }
}

@Composable
internal fun TripCompletedCard(
    carSessionActive: Boolean,
    onEndTripAndExit: () -> Unit
) {
    val tc = RadarTheme.colors
    val isLoopActive by com.example.state.RadarAppState.isSimulationLoopActive.collectAsStateWithLifecycle()
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, tc.successAccent.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Trip Finished",
                    style = MaterialTheme.typography.titleMedium,
                    color = tc.successAccent
                )
                Text(
                    text = if (carSessionActive) {
                        "Disconnects R8 and exits automatically when Android Auto unplugs."
                    } else {
                        "Session ended cleanly."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = tc.textSecondary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = { if (!isLoopActive) onEndTripAndExit() },
                enabled = !isLoopActive,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("end_trip_exit_button")
            ) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Exit")
            }
        }
    }
}
