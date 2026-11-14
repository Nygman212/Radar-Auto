package com.example.phone

import android.annotation.SuppressLint
import android.app.Activity
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.toArgb
import com.example.R
import java.util.Locale
import com.example.auto.MapThemeResolver
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.MapOverlaysRepository
import com.example.service.NavigatorHolder
import com.example.state.AircraftTarget
import com.example.state.AlertEncounter
import com.example.state.HeatMapCluster
import com.example.state.NavSdkStatus
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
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
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.Circle
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.TileOverlay
import com.google.android.gms.maps.model.TileOverlayOptions
import com.google.android.libraries.navigation.NavigationView
import com.google.android.libraries.navigation.RouteSegment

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
    val navStatus by viewModel.navSdkStatus.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val rawAlerts by viewModel.rawSabreAlerts.collectAsStateWithLifecycle()
    val routeSegments by viewModel.routeSegments.collectAsStateWithLifecycle()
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
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val hasMapsKey = remember(context) { NavigatorHolder.hasValidMapsApiKey(context) }
    val useDarkMap = MapThemeResolver.resolve(
        mode = settings.mapStyleMode,
        carHeadlightsDarkMode = carDarkMode
    ).isDark
    var selectedClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedCluster = remember(heatmapClusters, selectedClusterId) {
        heatmapClusters.firstOrNull { it.id == selectedClusterId }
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
                        text = "Companion Routing",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "Search Places Autocomplete to push Turn-by-Turn guidance directly to Android Auto.",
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
                        text = if (carSessionActive) "AUTO LINKED" else "PHONE MODE",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (carSessionActive) SignalEmerald else TextSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        if (navStatus != NavSdkStatus.READY && navStatus != NavSdkStatus.NAVIGATING) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitCard),
                    border = BorderStroke(1.dp, RadarAmber.copy(alpha = 0.6f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Map, contentDescription = null, tint = RadarAmber)
                            Text(
                                text = if (navStatus == NavSdkStatus.API_KEY_REQUIRED) {
                                    "Google Maps & Navigation API Setup"
                                } else {
                                    "Navigation SDK Terms Required"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = RadarAmber
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (navStatus == NavSdkStatus.API_KEY_REQUIRED) {
                                    "Add MAPS_API_KEY in the Secrets panel in AI Studio (enable Maps SDK for Android, Navigation SDK for Android, and Places API (New)) to unlock live map rendering and search."
                                } else {
                                    "Google Navigation SDK Terms must be accepted before routing."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            if (navStatus != NavSdkStatus.API_KEY_REQUIRED) {
                                Spacer(modifier = Modifier.width(10.dp))
                                Button(
                                    onClick = {
                                        (context as? Activity)?.let { viewModel.initializeNavSdkWithTerms(it) }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Accept")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (hasMapsKey && (navStatus == NavSdkStatus.READY || navStatus == NavSdkStatus.NAVIGATING)) {
            item {
                LiveNavigationMapCard(
                    alertsAhead = filteredAlerts,
                    rawAlerts = rawAlerts,
                    routeSegments = routeSegments,
                    heatmapEncounters = filteredHeatmapEncounters,
                    heatmapClusters = heatmapClusters,
                    selectedCluster = selectedCluster,
                    aircraftTargets = aircraftTargets,
                    visibleBands = visibleHeatmapBands,
                    showHeatmap = settings.showHeatmapLayer,
                    showWeatherRadar = settings.showWeatherRadarLayer,
                    showAircraft = settings.showAircraftLayer,
                    hasLocationPermission = permissions.fineLocationGranted,
                    useDarkMap = useDarkMap,
                    speedMph = speedMph,
                    speedLimitMph = speedLimitMph,
                    activeRadar = activeAlert,
                    unidenState = unidenState,
                    isMuted = r8Muted,
                    onClusterSelected = { cluster ->
                        selectedClusterId = cluster.id
                    },
                    onToggleBandGroup = { group -> viewModel.toggleHeatmapBandGroup(group) },
                    onSetVisibleBands = { bands -> viewModel.setVisibleHeatmapBands(bands) }
                )
            }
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
                    selectedClusterId = if (selectedClusterId == cluster.id) null else cluster.id
                },
                visibleBands = visibleHeatmapBands,
                onToggleBandGroup = { group -> viewModel.toggleHeatmapBandGroup(group) },
                onSetVisibleBands = { bands -> viewModel.setVisibleHeatmapBands(bands) }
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
                label = { Text("Destination") },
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
                            text = "Ready for Turn-by-Turn Corridor Filtering",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Enter an address, highway exit, or POI above. Selected routes sync automatically to your Android Auto head unit.",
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
                                text = "ACTIVE ANDROID AUTO ROUTE",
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

@SuppressLint("MissingPermission")
@Composable
private fun LiveNavigationMapCard(
    alertsAhead: List<RoadAlert>,
    rawAlerts: List<RoadAlert>,
    routeSegments: List<RouteSegment>,
    heatmapEncounters: List<AlertEncounter>,
    heatmapClusters: List<HeatMapCluster>,
    selectedCluster: HeatMapCluster?,
    aircraftTargets: List<AircraftTarget>,
    visibleBands: Set<RadarBand>,
    showHeatmap: Boolean,
    showWeatherRadar: Boolean,
    showAircraft: Boolean,
    hasLocationPermission: Boolean,
    useDarkMap: Boolean,
    speedMph: Double,
    speedLimitMph: Int?,
    activeRadar: UnidenAlert?,
    unidenState: UnidenConnectionState,
    isMuted: Boolean,
    onClusterSelected: (HeatMapCluster) -> Unit,
    onToggleBandGroup: (RadarBandFilterGroup) -> Unit,
    onSetVisibleBands: (Set<RadarBand>) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navView = remember {
        NavigationView(context).apply {
            onCreate(null)
        }
    }
    var mapInstance by remember { mutableStateOf<GoogleMap?>(null) }
    var isMapExpanded by rememberSaveable { mutableStateOf(false) }
    var isFocusedOnCluster by rememberSaveable { mutableStateOf(false) }
    val mapHeight by animateDpAsState(
        targetValue = if (isMapExpanded) 410.dp else 270.dp,
        animationSpec = tween(250),
        label = "mapCardHeight"
    )
    val markers = remember { mutableListOf<Marker>() }
    val aircraftMarkers = remember { mutableListOf<Marker>() }
    val clusterCircles = remember { mutableListOf<Circle>() }
    var corridorPolyline by remember { mutableStateOf<Polyline?>(null) }
    val heatmapProvider = remember { RadarHeatmapTileProvider() }
    var heatmapOverlay by remember { mutableStateOf<TileOverlay?>(null) }
    val weatherProvider = remember { MapOverlaysRepository.createNexradTileProvider() }
    var weatherOverlay by remember { mutableStateOf<TileOverlay?>(null) }
    var latestClusters by remember { mutableStateOf(heatmapClusters) }
    latestClusters = heatmapClusters

    val renderCache = remember {
        object {
            var routeSegments: List<RouteSegment>? = null
            var alertsAhead: List<RoadAlert>? = null
            var rawAlerts: List<RoadAlert>? = null
            var heatmapEncounters: List<AlertEncounter>? = null
            var clusters: List<HeatMapCluster>? = null
            var showHeatmap: Boolean? = null
            var selectedClusterId: String? = null
            var aircraftTargets: List<AircraftTarget>? = null
            var showAircraft: Boolean? = null
        }
    }
    val bottomMapPaddingPx = with(LocalDensity.current) { 96.dp.roundToPx() }

    LaunchedEffect(mapInstance, useDarkMap) {
        val map = mapInstance ?: return@LaunchedEffect
        runCatching {
            map.setMapStyle(if (useDarkMap) MapThemeResolver.darkMapStyleOptions() else null)
        }
    }

    LaunchedEffect(mapInstance, selectedCluster?.id) {
        val map = mapInstance ?: return@LaunchedEffect
        val target = selectedCluster
        if (target != null) {
            isFocusedOnCluster = true
            runCatching {
                map.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(target.centerLat, target.centerLng),
                        13.8f
                    )
                )
            }
        } else {
            isFocusedOnCluster = false
        }
    }

    DisposableEffect(lifecycleOwner, navView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> runCatching { navView.onStart() }
                Lifecycle.Event.ON_RESUME -> runCatching { navView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { navView.onPause() }
                Lifecycle.Event.ON_STOP -> runCatching { navView.onStop() }
                Lifecycle.Event.ON_DESTROY -> runCatching { navView.onDestroy() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching {
                heatmapOverlay?.remove()
                weatherOverlay?.remove()
                corridorPolyline?.remove()
                navView.onPause()
                navView.onStop()
                navView.onDestroy()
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
                    navView.apply {
                        getMapAsync { map ->
                            mapInstance = map.apply {
                                isTrafficEnabled = true
                                setPadding(0, 0, 0, bottomMapPaddingPx)
                                runCatching {
                                    setMapStyle(if (useDarkMap) MapThemeResolver.darkMapStyleOptions() else null)
                                }
                                setOnCircleClickListener { circle ->
                                    val cid = circle.tag as? String ?: return@setOnCircleClickListener
                                    latestClusters.firstOrNull { it.id == cid }?.let(onClusterSelected)
                                }
                                if (hasLocationPermission) {
                                    runCatching {
                                        isMyLocationEnabled = true
                                        followMyLocation(GoogleMap.CameraPerspective.TILTED)
                                    }
                                }
                            }
                        }
                    }
                },
                update = {
                    val map = mapInstance ?: return@AndroidView

                    // 1. Pre-filtered Route Corridor Ribbon (O(1) reference check before equality)
                    if (renderCache.routeSegments !== routeSegments && renderCache.routeSegments != routeSegments) {
                        renderCache.routeSegments = routeSegments
                        corridorPolyline?.remove()
                        corridorPolyline = null
                        val routePoints = routeSegments.flatMap { it.latLngs }
                        if (routePoints.size >= 2) {
                            corridorPolyline = map.addPolyline(
                                PolylineOptions()
                                    .addAll(routePoints)
                                    .width(14f)
                                    .color(ElectricCyan.copy(alpha = 0.38f).toArgb())
                                    .geodesic(true)
                                    .zIndex(2f)
                            )
                        }
                    }

                    // 2. SABRE Markers (only when ahead or raw alert lists change)
                    val alertsChanged = (renderCache.alertsAhead !== alertsAhead && renderCache.alertsAhead != alertsAhead) ||
                        (renderCache.rawAlerts !== rawAlerts && renderCache.rawAlerts != rawAlerts)
                    if (alertsChanged) {
                        renderCache.alertsAhead = alertsAhead
                        renderCache.rawAlerts = rawAlerts
                        markers.forEach { it.remove() }
                        markers.clear()
                        val aheadIds = alertsAhead.map { it.id }.toSet()
                        alertsAhead.forEach { alert ->
                            val hue = when (alert.type) {
                                SabreAlertType.POLICE, SabreAlertType.SPEED_TRAP -> BitmapDescriptorFactory.HUE_AZURE
                                SabreAlertType.ACCIDENT -> BitmapDescriptorFactory.HUE_RED
                                SabreAlertType.CAMERA -> BitmapDescriptorFactory.HUE_VIOLET
                                else -> BitmapDescriptorFactory.HUE_ORANGE
                            }
                            map.addMarker(
                                MarkerOptions()
                                    .position(LatLng(alert.lat, alert.lng))
                                    .title(alert.label)
                                    .snippet("${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi ahead • +${alert.confidenceThumbs}")
                                    .icon(BitmapDescriptorFactory.defaultMarker(hue))
                                    .alpha(1.0f)
                                    .zIndex(3f)
                            )?.let { markers.add(it) }
                        }
                        rawAlerts.filterNot { it.id in aheadIds }.forEach { alert ->
                            map.addMarker(
                                MarkerOptions()
                                    .position(LatLng(alert.lat, alert.lng))
                                    .title("${alert.label} (Off Corridor)")
                                    .snippet("${String.format(Locale.US, "%.1f", alert.distanceMiles)} mi away • filtered")
                                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_BLUE))
                                    .alpha(0.36f)
                                    .zIndex(1f)
                            )?.let { markers.add(it) }
                        }
                    }

                    // 3. Radar Alert Heat Map TileOverlay & Clickable Hotspot Circles
                    if (showHeatmap && heatmapEncounters.isNotEmpty()) {
                        val listChanged = renderCache.heatmapEncounters !== heatmapEncounters &&
                            renderCache.heatmapEncounters != heatmapEncounters
                        if (listChanged || heatmapOverlay == null) {
                            val datasetUpdated = heatmapProvider.updateEncounters(heatmapEncounters)
                            renderCache.heatmapEncounters = heatmapEncounters
                            if (heatmapOverlay == null) {
                                heatmapOverlay = map.addTileOverlay(
                                    TileOverlayOptions()
                                        .tileProvider(heatmapProvider)
                                        .zIndex(1.5f)
                                )
                            } else if (datasetUpdated) {
                                heatmapOverlay?.clearTileCache()
                            }
                        }
                    } else if (heatmapOverlay != null) {
                        heatmapOverlay?.remove()
                        heatmapOverlay = null
                        renderCache.heatmapEncounters = null
                    }

                    val selectedId = selectedCluster?.id
                    val clustersChanged = renderCache.showHeatmap != showHeatmap ||
                        renderCache.selectedClusterId != selectedId ||
                        (renderCache.clusters !== heatmapClusters && renderCache.clusters != heatmapClusters)
                    if (clustersChanged) {
                        renderCache.showHeatmap = showHeatmap
                        renderCache.clusters = heatmapClusters
                        renderCache.selectedClusterId = selectedId
                        clusterCircles.forEach { it.remove() }
                        clusterCircles.clear()
                        if (showHeatmap) {
                            heatmapClusters.take(20).forEach { cluster ->
                                val isSelected = cluster.id == selectedId
                                val ringColor = when (cluster.dominantBand) {
                                    RadarBand.LASER, RadarBand.KA -> LaserCrimson
                                    RadarBand.MRCD, RadarBand.POP -> RadarAmber
                                    else -> ElectricCyan
                                }
                                map.addCircle(
                                    CircleOptions()
                                        .center(LatLng(cluster.centerLat, cluster.centerLng))
                                        .radius(if (isSelected) 310.0 else 260.0)
                                        .strokeWidth(if (isSelected) 5.5f else 3f)
                                        .strokeColor(ringColor.copy(alpha = if (isSelected) 0.96f else 0.72f).toArgb())
                                        .fillColor(ringColor.copy(alpha = if (isSelected) 0.24f else 0.14f).toArgb())
                                        .clickable(true)
                                        .zIndex(if (isSelected) 2.6f else 2.2f)
                                )?.also { circle ->
                                    circle.tag = cluster.id
                                    clusterCircles.add(circle)
                                }
                            }
                        }
                    }

                    // 4. NWS NEXRAD Precipitation Weather Radar Overlay
                    if (showWeatherRadar) {
                        if (weatherOverlay == null) {
                            weatherOverlay = map.addTileOverlay(
                                TileOverlayOptions()
                                    .tileProvider(weatherProvider)
                                    .transparency(0.45f)
                                    .zIndex(1.0f)
                            )
                        }
                    } else if (weatherOverlay != null) {
                        weatherOverlay?.remove()
                        weatherOverlay = null
                    }

                    // 5. OpenSky ADS-B Aircraft Markers (only when visibility or targets change)
                    val aircraftChanged = renderCache.showAircraft != showAircraft ||
                        (renderCache.aircraftTargets !== aircraftTargets && renderCache.aircraftTargets != aircraftTargets)
                    if (aircraftChanged) {
                        renderCache.showAircraft = showAircraft
                        renderCache.aircraftTargets = aircraftTargets
                        aircraftMarkers.forEach { it.remove() }
                        aircraftMarkers.clear()
                        if (showAircraft) {
                            aircraftTargets.forEach { target ->
                                val hue = if (target.isLikelyLawEnforcementOrbit) {
                                    BitmapDescriptorFactory.HUE_YELLOW
                                } else {
                                    BitmapDescriptorFactory.HUE_CYAN
                                }
                                val title = if (target.isLikelyLawEnforcementOrbit) {
                                    "✈ ${target.callsign} (ORBIT)"
                                } else {
                                    "✈ ${target.callsign}"
                                }
                                val snippet = "${target.altitudeFeet} ft • ${target.speedKnots} kts" +
                                    if (target.isLikelyLawEnforcementOrbit) " • Low-Alt Orbit" else ""
                                map.addMarker(
                                    MarkerOptions()
                                        .position(LatLng(target.lat, target.lng))
                                        .title(title)
                                        .snippet(snippet)
                                        .rotation(target.headingDeg.toFloat())
                                        .flat(true)
                                        .icon(BitmapDescriptorFactory.defaultMarker(hue))
                                        .zIndex(4f)
                                )?.let { aircraftMarkers.add(it) }
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (showHeatmap && heatmapEncounters.isNotEmpty()) {
                HeatmapDensityLegendPill(
                    clusterCount = heatmapClusters.size,
                    encounterCount = heatmapEncounters.size,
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
                RadarBandFilterMenuButton(
                    visibleBands = visibleBands,
                    onToggleBandGroup = onToggleBandGroup,
                    onSetVisibleBands = onSetVisibleBands,
                    buttonTestTag = "map_band_filter_button",
                    compactOverlay = true
                )

                if (isFocusedOnCluster && hasLocationPermission) {
                    Surface(
                        shape = CircleShape,
                        color = CockpitObsidian.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, CockpitOutline),
                        modifier = Modifier.size(48.dp)
                    ) {
                        IconButton(
                            onClick = {
                                isFocusedOnCluster = false
                                runCatching {
                                    mapInstance?.followMyLocation(GoogleMap.CameraPerspective.TILTED)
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
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp)
            )
        }
    }
}

@Composable
fun HeatmapDensityLegendPill(
    clusterCount: Int,
    encounterCount: Int,
    modifier: Modifier = Modifier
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
                Text(
                    text = "$clusterCount zones • $encounterCount hits",
                    fontFamily = MonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelSmall,
                    color = ElectricCyan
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
