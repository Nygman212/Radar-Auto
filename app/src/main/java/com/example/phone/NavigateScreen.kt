package com.example.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.MapThemeResolver
import com.example.auto.OpenMapsTileProvider
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.HeatmapOsmdroidOverlay
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.MapOverlaysRepository
import com.example.service.MapsConfig
import com.example.state.AircraftTarget
import com.example.state.AlertEncounter
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.ui.theme.CockpitCard
import com.example.ui.theme.CockpitObsidian
import com.example.ui.theme.CockpitOutline
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.LaserCrimson
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarAmber
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TextSecondary
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import java.util.Locale

@Composable
fun NavigateScreen(
    viewModel: RadarHudViewModel,
    modifier: Modifier = Modifier
) {
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val predictions by viewModel.predictions.collectAsStateWithLifecycle()
    val searchMessage by viewModel.searchMessage.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val rawAlerts by viewModel.rawSabreAlerts.collectAsStateWithLifecycle()
    val routePoints by viewModel.routePoints.collectAsStateWithLifecycle()
    val currentLocation by viewModel.currentLocation.collectAsStateWithLifecycle()
    val allEncounters by viewModel.alertEncounters.collectAsStateWithLifecycle()
    val filteredHeatmapEncounters by viewModel.filteredHeatmapEncounters.collectAsStateWithLifecycle()
    val heatmapClusters by viewModel.heatmapClusters.collectAsStateWithLifecycle()
    val heatmapFilterMode by viewModel.heatmapFilterMode.collectAsStateWithLifecycle()
    val visibleHeatmapBands by viewModel.visibleHeatmapBands.collectAsStateWithLifecycle()
    val chartTimeWindow by viewModel.chartTimeWindow.collectAsStateWithLifecycle()
    val radarFrequencySeries by viewModel.radarFrequencySeries.collectAsStateWithLifecycle()
    val aircraftTargets by viewModel.aircraftTargets.collectAsStateWithLifecycle()
    val isTaggingEncounters by viewModel.isTaggingEncounters.collectAsStateWithLifecycle()
    val speedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val speedLimitMph by viewModel.speedLimitMph.collectAsStateWithLifecycle()
    val activeAlert by viewModel.activeRadarAlert.collectAsStateWithLifecycle()
    val unidenState by viewModel.unidenConnectionState.collectAsStateWithLifecycle()
    val r8Muted by viewModel.r8Muted.collectAsStateWithLifecycle()
    val recentDestinations by viewModel.recentDestinations.collectAsStateWithLifecycle()
    val carSessionActive by viewModel.carSessionActive.collectAsStateWithLifecycle()
    val tripCompleted by viewModel.tripCompleted.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    val activeTileProvider by MapThemeResolver.activeTileProvider.collectAsStateWithLifecycle()
    val allSabreHistory by viewModel.sabreHistoricalAlerts.collectAsStateWithLifecycle()
    val filteredSabreHistory by viewModel.filteredSabreHistory.collectAsStateWithLifecycle()
    val sabreHeatZones by viewModel.sabreHeatZones.collectAsStateWithLifecycle()
    val sabreEnforcementOnly by viewModel.sabreEnforcementOnly.collectAsStateWithLifecycle()
    val useDarkMap = MapThemeResolver.resolve(
        mode = settings.mapStyleMode,
        carHeadlightsDarkMode = carDarkMode,
        viewTheme = settings.mapViewTheme
    ).isDark
    var selectedClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSabreZoneId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedCluster = remember(heatmapClusters, selectedClusterId) {
        heatmapClusters.firstOrNull { it.id == selectedClusterId }
    }
    val selectedSabreZone = remember(sabreHeatZones, selectedSabreZoneId) {
        sabreHeatZones.firstOrNull { it.id == selectedSabreZoneId }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "OpenMaps Routing",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    val mapEngineTag = if (MapsConfig.hasConfiguredOpenMapsKey()) {
                        "${activeTileProvider.label} (OPEN_MAPS_KEY active)"
                    } else {
                        "${activeTileProvider.label} (Public OSM)"
                    }
                    Text(
                        text = "${settings.mapViewTheme.shortLabel} • $mapEngineTag • OSRM turn-by-turn synced with Android Auto.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (carSessionActive) SignalEmerald.copy(alpha = 0.18f) else CockpitCard,
                    border = BorderStroke(
                        1.dp,
                        if (carSessionActive) SignalEmerald else CockpitOutline
                    )
                ) {
                    Text(
                        text = if (carSessionActive) "AUTO LINKED" else "OPENMAPS",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (carSessionActive) SignalEmerald else ElectricCyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        item {
            LiveOpenMapCard(
                currentLocation = currentLocation,
                alertsAhead = filteredAlerts,
                rawAlerts = rawAlerts,
                routePoints = routePoints,
                heatmapEncounters = filteredHeatmapEncounters,
                heatmapClusters = heatmapClusters,
                selectedCluster = selectedCluster,
                sabreHistory = filteredSabreHistory,
                sabreZones = sabreHeatZones,
                selectedSabreZone = selectedSabreZone,
                aircraftTargets = aircraftTargets,
                visibleBands = visibleHeatmapBands,
                showHeatmap = settings.showHeatmapLayer,
                showSabreHeatmap = settings.showSabreHeatmapLayer,
                showWeatherRadar = settings.showWeatherRadarLayer,
                showAircraft = settings.showAircraftLayer,
                useDarkMap = useDarkMap,
                viewTheme = settings.mapViewTheme,
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                activeRadar = activeAlert,
                unidenState = unidenState,
                isMuted = r8Muted,
                onClusterSelected = { cluster ->
                    selectedClusterId = cluster.id
                    selectedSabreZoneId = null
                },
                onSabreZoneSelected = { zone ->
                    selectedSabreZoneId = zone.id
                    selectedClusterId = null
                },
                onToggleBandGroup = { group -> viewModel.toggleHeatmapBandGroup(group) },
                onSetVisibleBands = { bands -> viewModel.setVisibleHeatmapBands(bands) },
                onSelectViewTheme = { theme ->
                    viewModel.saveSettings(settings.copy(mapViewTheme = theme))
                },
                onRadarGaugeClick = { viewModel.toggleMuteR8() }
            )
        }

        item {
            MapLayersControlCard(
                settings = settings,
                heatmapFilterMode = heatmapFilterMode,
                totalEncounters = allEncounters.size,
                filteredEncountersCount = filteredHeatmapEncounters.size,
                clusters = heatmapClusters,
                aircraftTargets = aircraftTargets,
                selectedClusterId = selectedClusterId,
                isTaggingEncounters = isTaggingEncounters,
                onToggleHeatmap = {
                    viewModel.saveSettings(settings.copy(showHeatmapLayer = !settings.showHeatmapLayer))
                },
                onToggleWeatherRadar = {
                    viewModel.saveSettings(settings.copy(showWeatherRadarLayer = !settings.showWeatherRadarLayer))
                },
                onToggleAircraft = {
                    val enable = !settings.showAircraftLayer
                    viewModel.saveSettings(settings.copy(showAircraftLayer = enable))
                    if (enable) viewModel.refreshAircraftOverlay()
                },
                onSelectHeatmapFilter = { mode ->
                    viewModel.setHeatmapFilterMode(mode)
                },
                onAiTagEncounters = {
                    viewModel.tagEncountersWithAi()
                },
                onSelectCluster = { cluster ->
                    selectedSabreZoneId = null
                    selectedClusterId = if (selectedClusterId == cluster.id) null else cluster.id
                },
                visibleBands = visibleHeatmapBands,
                onToggleBandGroup = { group -> viewModel.toggleHeatmapBandGroup(group) },
                onSetVisibleBands = { bands -> viewModel.setVisibleHeatmapBands(bands) },
                onSelectViewTheme = { theme ->
                    viewModel.saveSettings(settings.copy(mapViewTheme = theme))
                },
                sabreHistoryCount = allSabreHistory.size,
                sabreZones = sabreHeatZones,
                sabreEnforcementOnly = sabreEnforcementOnly,
                selectedSabreZoneId = selectedSabreZoneId,
                onToggleSabreHeatmap = {
                    viewModel.saveSettings(settings.copy(showSabreHeatmapLayer = !settings.showSabreHeatmapLayer))
                },
                onToggleSabreEnforcementOnly = {
                    viewModel.toggleSabreEnforcementOnly()
                },
                onClearSabreHistory = {
                    selectedSabreZoneId = null
                    viewModel.clearSabreHistory()
                },
                onSelectSabreZone = { zone ->
                    selectedClusterId = null
                    selectedSabreZoneId = if (selectedSabreZoneId == zone.id) null else zone.id
                }
            )
        }

        item {
            RadarFrequencyChartCard(
                series = radarFrequencySeries,
                selectedWindow = chartTimeWindow,
                onSelectWindow = { window -> viewModel.setChartTimeWindow(window) }
            )
        }

        if (selectedCluster != null) {
            item {
                ClusterInspectorCard(
                    cluster = selectedCluster,
                    isTaggingEncounters = isTaggingEncounters,
                    onAiTag = { viewModel.tagEncountersWithAi() },
                    onLockoutCluster = { cluster -> viewModel.lockoutCluster(cluster) },
                    onDismiss = { selectedClusterId = null }
                )
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { viewModel.updateSearchQuery(it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("destination_search_input"),
                label = { Text("Destination (OpenStreetMap)") },
                placeholder = { Text(stringResource(R.string.search_destination_hint)) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (isSearching) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = ElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    } else if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.updateSearchQuery("") },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Clear")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.submitSearchNow() }),
                singleLine = true,
                shape = RoundedCornerShape(16.dp)
            )
        }

        if (searchMessage != null) {
            item {
                Text(
                    text = searchMessage ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = RadarAmber
                )
            }
        }

        items(predictions, key = { it.placeId }) { item ->
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitCard),
                border = BorderStroke(1.dp, CockpitOutline),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable { viewModel.selectPlaceAndNavigate(item) }
                    .testTag("place_prediction_${item.placeId}")
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ElectricCyanDim,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.LocationOn, contentDescription = null, tint = ElectricCyan)
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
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
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send to navigation",
                        tint = ElectricCyan
                    )
                }
            }
        }

        if (query.trim().length < 2 && recentDestinations.isNotEmpty()) {
            item {
                Text(
                    text = "Recent Destinations",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextSecondary
                )
            }
            items(recentDestinations, key = { "${it.placeId}_${it.name}" }) { dest ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, CockpitOutline),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable { viewModel.selectRecentDestination(dest) }
                        .testTag("recent_destination_${dest.name}")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SignalEmerald.copy(alpha = 0.14f),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.History, contentDescription = null, tint = SignalEmerald)
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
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
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send to navigation",
                            tint = SignalEmerald
                        )
                    }
                }
            }
        } else if (query.trim().length < 2 && predictions.isEmpty() && activeDest == null && !tripCompleted) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, CockpitOutline),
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
                            color = ElectricCyanDim,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Explore, contentDescription = null, tint = ElectricCyan)
                            }
                        }
                        Text(
                            text = "Ready for OpenMaps Corridor Filtering",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Enter an address, highway exit, or POI above. Selected routes calculate via OSRM and sync to Android Auto.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        if (activeDest != null) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Navigation, contentDescription = null, tint = ElectricCyan)
                            Text(
                                text = "ACTIVE OSRM ROUTE",
                                style = MaterialTheme.typography.labelSmall,
                                color = ElectricCyan
                            )
                        }
                        Text(
                            text = activeDest?.name ?: "",
                            style = MaterialTheme.typography.titleLarge
                        )
                        if (!activeDest?.address.isNullOrBlank()) {
                            Text(
                                text = activeDest?.address ?: "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                        navStep?.let { step ->
                            Text(
                                text = "Next: ${step.instruction} (${formatMetersShort(step.distanceMeters)})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SignalEmerald
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = { viewModel.stopNavigation() },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("navigate_stop_button")
                            ) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.stop_guidance))
                            }
                            FilledTonalButton(
                                onClick = { viewModel.triggerAutoDriveSim() },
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
        } else if (tripCompleted) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, SignalEmerald.copy(alpha = 0.6f)),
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
                                color = SignalEmerald
                            )
                            Text(
                                text = if (carSessionActive) {
                                    "Disconnects R8 and exits automatically when Android Auto unplugs."
                                } else {
                                    "Session ended cleanly."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { viewModel.endTripAndExit() },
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
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun LiveOpenMapCard(
    currentLocation: Location?,
    alertsAhead: List<RoadAlert>,
    rawAlerts: List<RoadAlert>,
    routePoints: List<LatLngPoint>,
    heatmapEncounters: List<AlertEncounter>,
    heatmapClusters: List<HeatMapCluster>,
    selectedCluster: HeatMapCluster?,
    sabreHistory: List<SabreHistoricalAlert>,
    sabreZones: List<SabreHeatZone>,
    selectedSabreZone: SabreHeatZone?,
    aircraftTargets: List<AircraftTarget>,
    visibleBands: Set<RadarBand>,
    showHeatmap: Boolean,
    showSabreHeatmap: Boolean,
    showWeatherRadar: Boolean,
    showAircraft: Boolean,
    useDarkMap: Boolean,
    viewTheme: MapViewTheme,
    speedMph: Double,
    speedLimitMph: Int?,
    activeRadar: UnidenAlert?,
    unidenState: UnidenConnectionState,
    isMuted: Boolean,
    onClusterSelected: (HeatMapCluster) -> Unit,
    onSabreZoneSelected: (SabreHeatZone) -> Unit,
    onToggleBandGroup: (RadarBandFilterGroup) -> Unit,
    onSetVisibleBands: (Set<RadarBand>) -> Unit,
    onSelectViewTheme: (MapViewTheme) -> Unit,
    onRadarGaugeClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activeTileProvider by MapThemeResolver.activeTileProvider.collectAsStateWithLifecycle()
    val mapView = remember {
        MapView(context).apply {
            setUseDataConnection(true)
            isHorizontalMapRepetitionEnabled = true
            isVerticalMapRepetitionEnabled = false
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
            maxZoomLevel = 19.0
            controller.setZoom(14.0)
            val initGeo = currentLocation?.let { GeoPoint(it.latitude, it.longitude) }
                ?: GeoPoint(34.0522, -118.2437)
            controller.setCenter(initGeo)
            setTileSource(MapThemeResolver.osmTileSource(useDarkMap, viewTheme))
            overlayManager.tilesOverlay.setColorFilter(
                if (MapThemeResolver.shouldInvertColorsInDarkMode(activeTileProvider, useDarkMap, viewTheme)) {
                    TilesOverlay.INVERT_COLORS
                } else {
                    null
                }
            )
            onResume()
        }
    }
    LaunchedEffect(Unit) {
        MapThemeResolver.probeAndSelectBestTileProviderAsync()
    }
    var isMapExpanded by rememberSaveable { mutableStateOf(false) }
    var isFocusedOnCluster by rememberSaveable { mutableStateOf(false) }
    val mapHeight by animateDpAsState(
        targetValue = if (isMapExpanded) 410.dp else 270.dp,
        animationSpec = tween(250),
        label = "mapCardHeight"
    )

    val heatmapProvider = remember { RadarHeatmapTileProvider() }
    val heatmapOverlay = remember { HeatmapOsmdroidOverlay(heatmapProvider) }
    val sabreHeatmapProvider = remember {
        RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
    }
    val sabreHeatmapOverlay = remember { HeatmapOsmdroidOverlay(sabreHeatmapProvider) }
    val weatherOverlay = remember { MapOverlaysRepository.createNexradOsmdroidOverlay(context) }
    var labelsTileOverlay by remember { mutableStateOf<TilesOverlay?>(null) }
    val sabreMarkers = remember { mutableListOf<Marker>() }
    val aircraftMarkers = remember { mutableListOf<Marker>() }
    val clusterPolygons = remember { mutableListOf<Polygon>() }
    val sabreZonePolygons = remember { mutableListOf<Polygon>() }
    var corridorPolyline by remember { mutableStateOf<Polyline?>(null) }
    var carMarker by remember { mutableStateOf<Marker?>(null) }
    var initialCentered by remember { mutableStateOf(false) }

    val renderCache = remember {
        object {
            var useDarkMap: Boolean? = null
            var viewTheme: MapViewTheme? = null
            var tileProvider: OpenMapsTileProvider? = null
            var routePoints: List<LatLngPoint>? = null
            var alertsAhead: List<RoadAlert>? = null
            var rawAlerts: List<RoadAlert>? = null
            var heatmapEncounters: List<AlertEncounter>? = null
            var clusters: List<HeatMapCluster>? = null
            var showHeatmap: Boolean? = null
            var sabreHistory: List<SabreHistoricalAlert>? = null
            var sabreZones: List<SabreHeatZone>? = null
            var showSabreHeatmap: Boolean? = null
            var selectedSabreZoneId: String? = null
            var showWeatherRadar: Boolean? = null
            var selectedClusterId: String? = null
            var aircraftTargets: List<AircraftTarget>? = null
            var showAircraft: Boolean? = null
        }
    }

    LaunchedEffect(mapView, selectedCluster?.id, selectedSabreZone?.id) {
        when {
            selectedCluster != null -> {
                isFocusedOnCluster = true
                mapView.controller.animateTo(
                    GeoPoint(selectedCluster.centerLat, selectedCluster.centerLng),
                    14.2,
                    400L
                )
            }
            selectedSabreZone != null -> {
                isFocusedOnCluster = true
                mapView.controller.animateTo(
                    GeoPoint(selectedSabreZone.centerLat, selectedSabreZone.centerLng),
                    14.2,
                    400L
                )
            }
            else -> {
                isFocusedOnCluster = false
            }
        }
    }

    LaunchedEffect(mapView, currentLocation, isFocusedOnCluster) {
        val loc = currentLocation ?: return@LaunchedEffect
        val geo = GeoPoint(loc.latitude, loc.longitude)
        val marker = carMarker ?: Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = "Vehicle"
            icon = createCircleBadgeDrawable(context, SignalEmerald.toArgb(), android.graphics.Color.WHITE, 26)
            carMarker = this
        }
        marker.position = geo
        if (loc.hasBearing()) {
            marker.rotation = -loc.bearing
        }
        if (!mapView.overlays.contains(marker)) {
            mapView.overlays.add(marker)
        }
        if (!isFocusedOnCluster) {
            if (!initialCentered) {
                initialCentered = true
                mapView.controller.setZoom(14.0)
                mapView.controller.setCenter(geo)
            } else {
                mapView.controller.animateTo(geo)
            }
        }
        mapView.invalidate()
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> runCatching { mapView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { mapView.onPause() }
                Lifecycle.Event.ON_DESTROY -> runCatching { mapView.onDetach() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching {
                mapView.onPause()
                mapView.onDetach()
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = CockpitCard),
        border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(18.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(mapHeight)
                .testTag("live_navigation_map")
        ) {
            AndroidView(
                factory = {
                    val stack = MapThemeResolver.resolveTileStack(useDarkMap, viewTheme)
                    mapView.apply {
                        setTileSource(stack.baseTileSource)
                        overlayManager.tilesOverlay.setColorFilter(
                            if (stack.invertBaseColors) TilesOverlay.INVERT_COLORS else null
                        )
                        syncLabelTileOverlay(this, context, stack.overlayTileSource, labelsTileOverlay) { updated ->
                            labelsTileOverlay = updated
                        }
                        renderCache.useDarkMap = useDarkMap
                        renderCache.viewTheme = viewTheme
                        renderCache.tileProvider = activeTileProvider
                    }
                },
                update = { view ->
                    var needsInvalidate = false

                    if (renderCache.useDarkMap != useDarkMap ||
                        renderCache.viewTheme != viewTheme ||
                        renderCache.tileProvider != activeTileProvider
                    ) {
                        renderCache.useDarkMap = useDarkMap
                        renderCache.viewTheme = viewTheme
                        renderCache.tileProvider = activeTileProvider
                        val stack = MapThemeResolver.resolveTileStack(useDarkMap, viewTheme)
                        view.setTileSource(stack.baseTileSource)
                        view.overlayManager.tilesOverlay.setColorFilter(
                            if (stack.invertBaseColors) TilesOverlay.INVERT_COLORS else null
                        )
                        syncLabelTileOverlay(view, context, stack.overlayTileSource, labelsTileOverlay) { updated ->
                            labelsTileOverlay = updated
                        }
                        needsInvalidate = true
                    }

                    // 1. NWS NEXRAD Precipitation Layer
                    if (renderCache.showWeatherRadar != showWeatherRadar) {
                        renderCache.showWeatherRadar = showWeatherRadar
                        if (showWeatherRadar && !view.overlays.contains(weatherOverlay)) {
                            view.overlays.add(0, weatherOverlay)
                        } else if (!showWeatherRadar) {
                            view.overlays.remove(weatherOverlay)
                        }
                        needsInvalidate = true
                    }

                    // 2. Heatmap Tile Overlay
                    if (showHeatmap && heatmapEncounters.isNotEmpty()) {
                        val listChanged = renderCache.heatmapEncounters !== heatmapEncounters &&
                            renderCache.heatmapEncounters != heatmapEncounters
                        if (listChanged || !view.overlays.contains(heatmapOverlay)) {
                            val datasetUpdated = heatmapProvider.updateEncounters(heatmapEncounters)
                            renderCache.heatmapEncounters = heatmapEncounters
                            heatmapOverlay.isEnabled = true
                            if (!view.overlays.contains(heatmapOverlay)) {
                                view.overlays.add(heatmapOverlay)
                            }
                            if (datasetUpdated) {
                                heatmapOverlay.invalidateTiles(view)
                            }
                            needsInvalidate = true
                        }
                    } else if (view.overlays.contains(heatmapOverlay)) {
                        heatmapOverlay.isEnabled = false
                        view.overlays.remove(heatmapOverlay)
                        renderCache.heatmapEncounters = null
                        needsInvalidate = true
                    }

                    // 2b. Historical SABRE Alert Heatmap Tile Overlay
                    if (showSabreHeatmap && sabreHistory.isNotEmpty()) {
                        val sabreChanged = renderCache.sabreHistory !== sabreHistory &&
                            renderCache.sabreHistory != sabreHistory
                        if (sabreChanged || !view.overlays.contains(sabreHeatmapOverlay)) {
                            val datasetUpdated = sabreHeatmapProvider.updateSabreAlerts(sabreHistory)
                            renderCache.sabreHistory = sabreHistory
                            sabreHeatmapOverlay.isEnabled = true
                            if (!view.overlays.contains(sabreHeatmapOverlay)) {
                                view.overlays.add(sabreHeatmapOverlay)
                            }
                            if (datasetUpdated) {
                                sabreHeatmapOverlay.invalidateTiles(view)
                            }
                            needsInvalidate = true
                        }
                    } else if (view.overlays.contains(sabreHeatmapOverlay)) {
                        sabreHeatmapOverlay.isEnabled = false
                        view.overlays.remove(sabreHeatmapOverlay)
                        renderCache.sabreHistory = null
                        needsInvalidate = true
                    }

                    // 3. Hotspot Rings (R8 + Historical SABRE Zones)
                    val selectedId = selectedCluster?.id
                    val clustersChanged = renderCache.showHeatmap != showHeatmap ||
                        renderCache.selectedClusterId != selectedId ||
                        (renderCache.clusters !== heatmapClusters && renderCache.clusters != heatmapClusters)
                    if (clustersChanged) {
                        renderCache.showHeatmap = showHeatmap
                        renderCache.clusters = heatmapClusters
                        renderCache.selectedClusterId = selectedId
                        view.overlays.removeAll(clusterPolygons)
                        clusterPolygons.clear()
                        if (showHeatmap) {
                            heatmapClusters.take(20).forEach { cluster ->
                                val isSelected = cluster.id == selectedId
                                val ringColor = when (cluster.dominantBand) {
                                    RadarBand.LASER, RadarBand.KA -> LaserCrimson
                                    RadarBand.MRCD, RadarBand.POP -> RadarAmber
                                    else -> ElectricCyan
                                }
                                val circle = Polygon(view).apply {
                                    points = Polygon.pointsAsCircle(
                                        GeoPoint(cluster.centerLat, cluster.centerLng),
                                        if (isSelected) 310.0 else 260.0
                                    )
                                    outlinePaint.color = ringColor.copy(alpha = if (isSelected) 0.96f else 0.72f).toArgb()
                                    outlinePaint.strokeWidth = if (isSelected) 5.5f else 3f
                                    fillPaint.color = ringColor.copy(alpha = if (isSelected) 0.24f else 0.14f).toArgb()
                                    setOnClickListener { _, _, _ ->
                                        onClusterSelected(cluster)
                                        true
                                    }
                                }
                                clusterPolygons.add(circle)
                                view.overlays.add(circle)
                            }
                        }
                        needsInvalidate = true
                    }

                    val selectedSabreId = selectedSabreZone?.id
                    val sabreZonesChanged = renderCache.showSabreHeatmap != showSabreHeatmap ||
                        renderCache.selectedSabreZoneId != selectedSabreId ||
                        (renderCache.sabreZones !== sabreZones && renderCache.sabreZones != sabreZones)
                    if (sabreZonesChanged) {
                        renderCache.showSabreHeatmap = showSabreHeatmap
                        renderCache.sabreZones = sabreZones
                        renderCache.selectedSabreZoneId = selectedSabreId
                        view.overlays.removeAll(sabreZonePolygons)
                        sabreZonePolygons.clear()
                        if (showSabreHeatmap) {
                            sabreZones.take(20).forEach { zone ->
                                val isSelected = zone.id == selectedSabreId
                                val ringColor = when (zone.dominantType) {
                                    SabreAlertType.SPEED_TRAP, SabreAlertType.POLICE -> LaserCrimson
                                    SabreAlertType.CAMERA -> RadarAmber
                                    else -> ElectricCyan
                                }
                                val circle = Polygon(view).apply {
                                    points = Polygon.pointsAsCircle(
                                        GeoPoint(zone.centerLat, zone.centerLng),
                                        if (isSelected) 340.0 else 290.0
                                    )
                                    outlinePaint.color = ringColor.copy(alpha = if (isSelected) 0.95f else 0.65f).toArgb()
                                    outlinePaint.strokeWidth = if (isSelected) 5.5f else 3f
                                    fillPaint.color = ringColor.copy(alpha = if (isSelected) 0.22f else 0.11f).toArgb()
                                    setOnClickListener { _, _, _ ->
                                        onSabreZoneSelected(zone)
                                        true
                                    }
                                }
                                sabreZonePolygons.add(circle)
                                view.overlays.add(circle)
                            }
                        }
                        needsInvalidate = true
                    }

                    // 4. Route Corridor Polyline
                    if (renderCache.routePoints !== routePoints && renderCache.routePoints != routePoints) {
                        renderCache.routePoints = routePoints
                        corridorPolyline?.let { view.overlays.remove(it) }
                        corridorPolyline = null
                        if (routePoints.size >= 2) {
                            val poly = Polyline(view).apply {
                                setPoints(routePoints.map { GeoPoint(it.lat, it.lng) })
                                outlinePaint.color = ElectricCyan.copy(alpha = 0.78f).toArgb()
                                outlinePaint.strokeWidth = 10f
                                outlinePaint.strokeCap = Paint.Cap.ROUND
                            }
                            corridorPolyline = poly
                            view.overlays.add(poly)
                        }
                        needsInvalidate = true
                    }

                    // 5. SABRE Markers
                    val alertsChanged = (renderCache.alertsAhead !== alertsAhead && renderCache.alertsAhead != alertsAhead) ||
                        (renderCache.rawAlerts !== rawAlerts && renderCache.rawAlerts != rawAlerts)
                    if (alertsChanged) {
                        renderCache.alertsAhead = alertsAhead
                        renderCache.rawAlerts = rawAlerts
                        view.overlays.removeAll(sabreMarkers)
                        sabreMarkers.clear()
                        val aheadIds = alertsAhead.map { it.id }.toSet()
                        alertsAhead.forEach { alert ->
                            val markerColor = when (alert.type) {
                                SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> ElectricCyan.toArgb()
                                SabreAlertType.ACCIDENT -> LaserCrimson.toArgb()
                                SabreAlertType.CAMERA -> android.graphics.Color.rgb(168, 85, 247)
                                else -> RadarAmber.toArgb()
                            }
                            val m = Marker(view).apply {
                                position = GeoPoint(alert.lat, alert.lng)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = alert.label
                                snippet = "${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi ahead • +${alert.confidenceThumbs}"
                                icon = createCircleBadgeDrawable(context, markerColor, android.graphics.Color.BLACK, 24)
                            }
                            sabreMarkers.add(m)
                            view.overlays.add(m)
                        }
                        rawAlerts.filterNot { it.id in aheadIds }.forEach { alert ->
                            val m = Marker(view).apply {
                                position = GeoPoint(alert.lat, alert.lng)
                                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                title = "${alert.label} (Off Corridor)"
                                snippet = "${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi away • filtered"
                                alpha = 0.42f
                                icon = createCircleBadgeDrawable(context, ElectricCyan.toArgb(), android.graphics.Color.DKGRAY, 18)
                            }
                            sabreMarkers.add(m)
                            view.overlays.add(m)
                        }
                        needsInvalidate = true
                    }

                    // 6. ADS-B Aircraft Markers
                    val aircraftChanged = renderCache.showAircraft != showAircraft ||
                        (renderCache.aircraftTargets !== aircraftTargets && renderCache.aircraftTargets != aircraftTargets)
                    if (aircraftChanged) {
                        renderCache.showAircraft = showAircraft
                        renderCache.aircraftTargets = aircraftTargets
                        view.overlays.removeAll(aircraftMarkers)
                        aircraftMarkers.clear()
                        if (showAircraft) {
                            aircraftTargets.forEach { target ->
                                val tint = if (target.isLikelyLawEnforcementOrbit) {
                                    RadarAmber.toArgb()
                                } else {
                                    ElectricCyan.toArgb()
                                }
                                val m = Marker(view).apply {
                                    position = GeoPoint(target.lat, target.lng)
                                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                    title = if (target.isLikelyLawEnforcementOrbit) {
                                        "✈ ${target.callsign} (ORBIT)"
                                    } else {
                                        "✈ ${target.callsign}"
                                    }
                                    snippet = "${target.altitudeFeet} ft • ${target.speedKnots} kts" +
                                        if (target.isLikelyLawEnforcementOrbit) " • Low-Alt Orbit" else ""
                                    rotation = -target.headingDeg.toFloat()
                                    icon = createCircleBadgeDrawable(context, tint, android.graphics.Color.WHITE, 20)
                                }
                                aircraftMarkers.add(m)
                                view.overlays.add(m)
                            }
                        }
                        needsInvalidate = true
                    }

                    if (needsInvalidate) {
                        view.invalidate()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            val hasR8Points = showHeatmap && heatmapEncounters.isNotEmpty()
            val hasSabrePoints = showSabreHeatmap && sabreHistory.isNotEmpty()
            if (hasR8Points || hasSabrePoints) {
                HeatmapDensityLegendPill(
                    clusterCount = if (hasR8Points) heatmapClusters.size else 0,
                    encounterCount = if (hasR8Points) heatmapEncounters.size else 0,
                    sabreZoneCount = if (hasSabrePoints) sabreZones.size else 0,
                    sabreReportCount = if (hasSabrePoints) sabreHistory.size else 0,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MapViewThemePickerButton(
                    selectedTheme = viewTheme,
                    onSelectTheme = onSelectViewTheme,
                    buttonTestTag = "map_theme_picker_button"
                )

                RadarBandFilterMenuButton(
                    visibleBands = visibleBands,
                    onToggleBandGroup = onToggleBandGroup,
                    onSetVisibleBands = onSetVisibleBands,
                    buttonTestTag = "map_band_filter_button",
                    compactOverlay = true
                )

                if (isFocusedOnCluster && currentLocation != null) {
                    Surface(
                        shape = CircleShape,
                        color = CockpitObsidian.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, CockpitOutline),
                        modifier = Modifier.size(48.dp)
                    ) {
                        IconButton(
                            onClick = {
                                isFocusedOnCluster = false
                                currentLocation?.let { loc ->
                                    mapView.controller.animateTo(GeoPoint(loc.latitude, loc.longitude), 14.0, 400L)
                                }
                            },
                            modifier = Modifier.testTag("map_recenter_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MyLocation,
                                contentDescription = "Recenter map on vehicle",
                                tint = SignalEmerald
                            )
                        }
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = CockpitObsidian.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, CockpitOutline),
                    modifier = Modifier.size(48.dp)
                ) {
                    IconButton(
                        onClick = { isMapExpanded = !isMapExpanded },
                        modifier = Modifier.testTag("toggle_map_expand_button")
                    ) {
                        Icon(
                            imageVector = if (isMapExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            contentDescription = if (isMapExpanded) "Collapse map" else "Expand map",
                            tint = ElectricCyan
                        )
                    }
                }
            }

            HudSpeedRadarGaugeOverlay(
                speedMph = speedMph,
                speedLimitMph = speedLimitMph,
                activeRadar = activeRadar,
                unidenState = unidenState,
                isMuted = isMuted,
                compact = true,
                onRadarGaugeClick = onRadarGaugeClick,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
            )
        }
    }
}

private fun createCircleBadgeDrawable(
    context: Context,
    fillArgb: Int,
    strokeArgb: Int,
    sizePx: Int
): Drawable {
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val radius = sizePx * 0.42f
    val center = sizePx * 0.5f
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillArgb
        style = Paint.Style.FILL
    }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = strokeArgb
        style = Paint.Style.STROKE
        strokeWidth = sizePx * 0.14f
    }
    canvas.drawCircle(center, center, radius, fillPaint)
    canvas.drawCircle(center, center, radius, strokePaint)
    return BitmapDrawable(context.resources, bmp)
}

private fun syncLabelTileOverlay(
    mapView: MapView,
    context: Context,
    labelSource: org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase?,
    existingOverlay: TilesOverlay?,
    onUpdated: (TilesOverlay?) -> Unit
) {
    existingOverlay?.let { mapView.overlays.remove(it) }
    if (labelSource == null) {
        onUpdated(null)
        return
    }
    val provider = org.osmdroid.tileprovider.MapTileProviderBasic(context.applicationContext, labelSource).apply {
        setUseDataConnection(true)
    }
    val overlay = TilesOverlay(provider, context).apply {
        loadingBackgroundColor = android.graphics.Color.TRANSPARENT
        loadingLineColor = android.graphics.Color.TRANSPARENT
    }
    mapView.overlays.add(0, overlay)
    onUpdated(overlay)
}

@Composable
fun HeatmapDensityLegendPill(
    clusterCount: Int,
    encounterCount: Int,
    modifier: Modifier = Modifier,
    sabreZoneCount: Int = 0,
    sabreReportCount: Int = 0
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CockpitObsidian.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, CockpitOutline),
        modifier = modifier.testTag("heatmap_density_legend")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "TRAP DENSITY",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                val summaryText = when {
                    encounterCount > 0 && sabreReportCount > 0 ->
                        "$clusterCount zones • $encounterCount hits + $sabreReportCount SABRE"
                    sabreReportCount > 0 ->
                        "$sabreZoneCount SABRE zones • $sabreReportCount spots"
                    else ->
                        "$clusterCount zones • $encounterCount hits"
                }
                Text(
                    text = summaryText,
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sabreReportCount > 0 && encounterCount == 0) RadarAmber else ElectricCyan
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Low",
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
                )
                Box(
                    modifier = Modifier
                        .width(72.dp)
                        .height(6.dp)
                        .background(
                            brush = Brush.horizontalGradient(
                                colors = listOf(ElectricCyan, RadarAmber, LaserCrimson)
                            ),
                            shape = RoundedCornerShape(3.dp)
                        )
                )
                Text(
                    text = "Trap",
                    style = MaterialTheme.typography.labelSmall,
                    color = LaserCrimson
                )
            }
        }
    }
}
