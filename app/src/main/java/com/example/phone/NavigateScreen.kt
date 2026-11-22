package com.example.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auto.MapThemeResolver
import com.example.state.FavoriteSlotType
import com.example.state.RadarAppState
import com.example.ui.theme.RadarTheme

/**
 * Slim TomTom Navigation coordinator screen.
 * Delegates map canvas, route HUD, and destination search components to
 * [NavigateMapCanvas.kt], [NavigateRouteHud.kt], and [NavigateSearchSheet.kt].
 *
 * Adapts to a side-by-side 2-column workspace on Expanded widths (>= 600dp) so the live map
 * and active route guidance remain visible while searching destinations or toggling layers.
 */
@Composable
fun NavigateScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = RadarTheme.colors
    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val predictions by viewModel.predictions.collectAsStateWithLifecycle()
    val searchMessage by viewModel.searchMessage.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val navStep by viewModel.navStepPreview.collectAsStateWithLifecycle()
    val filteredAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val rawAlerts by viewModel.rawSabreAlerts.collectAsStateWithLifecycle()
    val routePoints by viewModel.routePoints.collectAsStateWithLifecycle()
    val threatRouteSegments by viewModel.threatRouteSegments.collectAsStateWithLifecycle()
    val routePois by viewModel.routePois.collectAsStateWithLifecycle()
    val activePitStop by viewModel.activePitStop.collectAsStateWithLifecycle()
    val trafficSavingsNotice by viewModel.trafficSavingsNotice.collectAsStateWithLifecycle()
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
    val favoriteDestinations by viewModel.favoriteDestinations.collectAsStateWithLifecycle()
    val favoriteEtas by viewModel.favoriteEtas.collectAsStateWithLifecycle()
    val currentRoadName by viewModel.currentRoadName.collectAsStateWithLifecycle()
    val trafficIncidents by viewModel.trafficIncidents.collectAsStateWithLifecycle()
    val carSessionActive by viewModel.carSessionActive.collectAsStateWithLifecycle()
    val tripCompleted by viewModel.tripCompleted.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val carDarkMode by RadarAppState.carDarkMode.collectAsStateWithLifecycle()
    val allSabreHistory by viewModel.sabreHistoricalAlerts.collectAsStateWithLifecycle()
    val filteredSabreHistory by viewModel.filteredSabreHistory.collectAsStateWithLifecycle()
    val sabreHeatZones by viewModel.sabreHeatZones.collectAsStateWithLifecycle()
    val sabreEnforcementOnly by viewModel.sabreEnforcementOnly.collectAsStateWithLifecycle()
    val useDarkMap = MapThemeResolver.resolve(
        mode = settings.mapStyleMode,
        carHeadlightsDarkMode = carDarkMode,
        viewTheme = settings.mapViewTheme,
        appThemeMode = settings.appThemeMode
    ).isDark

    LaunchedEffect(favoriteDestinations.size, currentLocation != null) {
        if (favoriteDestinations.isNotEmpty() && currentLocation != null) {
            viewModel.refreshFavoriteEtas(force = false)
        }
    }

    var selectedClusterId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSabreZoneId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPoiId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingFavoriteCandidate by remember { mutableStateOf<FavoriteCandidate?>(null) }
    var pendingFavoriteSlot by remember { mutableStateOf(FavoriteSlotType.CUSTOM) }

    val selectedCluster = remember(heatmapClusters, selectedClusterId) {
        heatmapClusters.firstOrNull { it.id == selectedClusterId }
    }
    val selectedSabreZone = remember(sabreHeatZones, selectedSabreZoneId) {
        sabreHeatZones.firstOrNull { it.id == selectedSabreZoneId }
    }
    val selectedPoi = remember(routePois, selectedPoiId) {
        routePois.firstOrNull { it.id == selectedPoiId }
    }

    pendingFavoriteCandidate?.let { candidate ->
        AssignFavoriteDialog(
            candidate = candidate,
            initialSlot = pendingFavoriteSlot,
            onDismiss = { pendingFavoriteCandidate = null },
            onConfirm = { slot, label ->
                when (candidate) {
                    is FavoriteCandidate.FromPrediction ->
                        viewModel.savePredictionAsFavorite(candidate.item, slot, label)
                    is FavoriteCandidate.FromDestination ->
                        viewModel.saveFavoriteDestination(slot, label, candidate.destination)
                    FavoriteCandidate.FromCurrentGps ->
                        viewModel.saveCurrentLocationAsFavorite(slot, label)
                }
                pendingFavoriteCandidate = null
            }
        )
    }

    val mapBlock: @Composable () -> Unit = {
        LiveTomTomMapCard(
            currentLocation = currentLocation,
            currentRoadName = currentRoadName,
            alertsAhead = filteredAlerts,
            rawAlerts = rawAlerts,
            trafficIncidents = trafficIncidents,
            routePoints = routePoints,
            threatRouteSegments = threatRouteSegments,
            routePois = routePois,
            activePitStop = activePitStop,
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
            showTraffic = settings.showTrafficLayer,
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
                selectedPoiId = null
            },
            onSabreZoneSelected = { zone ->
                selectedSabreZoneId = zone.id
                selectedClusterId = null
                selectedPoiId = null
            },
            onPoiSelected = { poi ->
                selectedPoiId = poi.id
                selectedClusterId = null
                selectedSabreZoneId = null
                viewModel.enrichSelectedEvPoiAvailability(poi)
            },
            onToggleBandGroup = { group -> viewModel.toggleHeatmapBandGroup(group) },
            onSetVisibleBands = { bands -> viewModel.setVisibleHeatmapBands(bands) },
            onSelectViewTheme = { theme ->
                viewModel.saveSettings(settings.copy(mapViewTheme = theme))
            },
            onRadarGaugeClick = { viewModel.toggleMuteR8() },
            onMuteActiveAlert = {
                activeAlert?.let { alert ->
                    viewModel.muteAlertOnTap("radar_${alert.band.name}", isRadar = true)
                } ?: viewModel.toggleMuteR8()
            },
            speedAutoZoomEnabled = settings.speedAutoZoomEnabled,
            distanceToNextTurnMeters = navStep?.distanceMeters,
            defaultExpandedHeight = isExpandedWidth
        )
    }

    val routeStatusBlock: LazyListScope.() -> Unit = {
        if (activeDest != null) {
            item(key = "active_route_card", contentType = "active_route") {
                ActiveRouteGuidanceCard(
                    activeDest = activeDest!!,
                    navStep = navStep,
                    currentLocation = currentLocation,
                    currentRoadName = currentRoadName,
                    activePitStop = activePitStop,
                    onClearPitStop = { viewModel.clearPitStop() },
                    onStopNavigation = { viewModel.stopNavigation() },
                    onSimulateDrive = { viewModel.triggerAutoDriveSim() }
                )
            }
        } else if (tripCompleted) {
            item(key = "trip_completed_card", contentType = "trip_completed") {
                TripCompletedCard(
                    carSessionActive = carSessionActive,
                    onEndTripAndExit = { viewModel.endTripAndExit() }
                )
            }
        }
    }

    val controlsAndSearchBlock: LazyListScope.() -> Unit = {
        if (trafficIncidents.isNotEmpty()) {
            item(key = "traffic_incidents_banner", contentType = "incidents") {
                LiveTrafficIncidentsBanner(incidents = trafficIncidents)
            }
        }

        if (selectedPoi != null) {
            item(key = "selected_poi_card", contentType = "poi_detail") {
                SelectedPoiPitStopCard(
                    poi = selectedPoi,
                    activeDest = activeDest,
                    activePitStop = activePitStop,
                    onAddPitStop = { poi ->
                        viewModel.addPoiPitStop(poi)
                        selectedPoiId = null
                    },
                    onRemovePitStop = {
                        viewModel.clearPitStop()
                        selectedPoiId = null
                    },
                    onDismiss = { selectedPoiId = null }
                )
            }
        }

        item(key = "map_layers_card", contentType = "map_layers") {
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
                onSelectHeatmapFilter = { mode -> viewModel.setHeatmapFilterMode(mode) },
                onAiTagEncounters = { viewModel.tagEncountersWithAi() },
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
                onToggleSabreEnforcementOnly = { viewModel.toggleSabreEnforcementOnly() },
                onClearSabreHistory = {
                    selectedSabreZoneId = null
                    viewModel.clearSabreHistory()
                },
                onSelectSabreZone = { zone ->
                    selectedClusterId = null
                    selectedSabreZoneId = if (selectedSabreZoneId == zone.id) null else zone.id
                },
                onToggleTraffic = {
                    viewModel.saveSettings(settings.copy(showTrafficLayer = !settings.showTrafficLayer))
                },
                routePoisCount = routePois.size,
                onTogglePoiCategory = { category -> viewModel.togglePoiCategory(category) },
                onToggleAvoidTolls = { viewModel.toggleAvoidTolls() },
                onToggleAvoidHighways = { viewModel.toggleAvoidHighways() }
            )
        }

        if (routePois.isNotEmpty()) {
            item(key = "route_pois_list", contentType = "route_pois") {
                StopsAlongRouteCard(
                    routePois = routePois,
                    activeDest = activeDest,
                    activePitStop = activePitStop,
                    onSelectPoi = { poi ->
                        selectedPoiId = poi.id
                        viewModel.enrichSelectedEvPoiAvailability(poi)
                    },
                    onAddPitStop = { poi -> viewModel.addPoiPitStop(poi) },
                    onClearPitStop = { viewModel.clearPitStop() }
                )
            }
        }

        item(key = "radar_frequency_chart", contentType = "chart") {
            RadarFrequencyChartCard(
                series = radarFrequencySeries,
                selectedWindow = chartTimeWindow,
                onSelectWindow = { window -> viewModel.setChartTimeWindow(window) }
            )
        }

        if (selectedCluster != null) {
            item(key = "cluster_inspector", contentType = "cluster_inspector") {
                ClusterInspectorCard(
                    cluster = selectedCluster,
                    isTaggingEncounters = isTaggingEncounters,
                    onAiTag = { viewModel.tagEncountersWithAi() },
                    onLockoutCluster = { cluster -> viewModel.lockoutCluster(cluster) },
                    onDismiss = { selectedClusterId = null }
                )
            }
        }

        item(key = "destination_search_bar", contentType = "search") {
            DestinationSearchBar(
                query = query,
                isSearching = isSearching,
                onQueryChange = { viewModel.updateSearchQuery(it) },
                onSubmitSearch = { viewModel.submitSearchNow() }
            )
        }

        item(key = "favorites_section", contentType = "favorites") {
            FavoriteSpeedDialsSection(
                favorites = favoriteDestinations,
                hasCurrentLocation = currentLocation != null,
                onSelectFavorite = { fav -> viewModel.selectFavoriteDestination(fav) },
                onRemoveFavorite = { id -> viewModel.removeFavoriteDestination(id) },
                onRequestAssignSlot = { slot ->
                    pendingFavoriteSlot = slot
                    val firstPrediction = predictions.firstOrNull()
                    pendingFavoriteCandidate = when {
                        firstPrediction != null -> FavoriteCandidate.FromPrediction(firstPrediction)
                        activeDest != null -> FavoriteCandidate.FromDestination(activeDest!!)
                        currentLocation != null -> FavoriteCandidate.FromCurrentGps
                        recentDestinations.isNotEmpty() -> FavoriteCandidate.FromDestination(recentDestinations.first())
                        else -> null
                    }
                    if (pendingFavoriteCandidate == null) {
                        viewModel.updateSearchQuery("")
                    }
                },
                favoriteEtas = favoriteEtas
            )
        }

        if (searchMessage != null) {
            item(key = "search_message", contentType = "message") {
                Text(
                    text = searchMessage ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.warningAccent
                )
            }
        }

        items(
            items = predictions,
            key = { it.placeId },
            contentType = { "prediction" }
        ) { item ->
            PlacePredictionCard(
                item = item,
                onSelect = { viewModel.selectPlaceAndNavigate(item) },
                onStar = {
                    pendingFavoriteSlot = FavoriteSlotType.CUSTOM
                    pendingFavoriteCandidate = FavoriteCandidate.FromPrediction(item)
                }
            )
        }

        if (query.trim().length < 2 && recentDestinations.isNotEmpty()) {
            item(key = "recent_dest_header", contentType = "subheader") {
                Text(
                    text = "Recent Destinations",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textSecondary
                )
            }
            items(
                items = recentDestinations,
                key = { "${it.placeId}_${it.name}" },
                contentType = { "recent_destination" }
            ) { dest ->
                RecentDestinationCard(
                    dest = dest,
                    onSelect = { viewModel.selectRecentDestination(dest) },
                    onStar = {
                        pendingFavoriteSlot = FavoriteSlotType.CUSTOM
                        pendingFavoriteCandidate = FavoriteCandidate.FromDestination(dest)
                    }
                )
            }
        } else if (query.trim().length < 2 && predictions.isEmpty() && activeDest == null && !tripCompleted) {
            item(key = "navigate_ready_empty", contentType = "empty") {
                NavigateReadyEmptyCard()
            }
        }
    }

    if (isExpandedWidth) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("navigate_expanded_layout"),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LazyColumn(
                modifier = Modifier
                    .weight(1.15f)
                    .fillMaxHeight()
                    .testTag("navigate_expanded_map_pane"),
                contentPadding = PaddingValues(bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "nav_header", contentType = "header") {
                    NavigateHeaderBar(
                        mapViewTheme = settings.mapViewTheme,
                        carSessionActive = carSessionActive
                    )
                }
                if (!trafficSavingsNotice.isNullOrBlank()) {
                    item(key = "traffic_savings_banner", contentType = "notice") {
                        TrafficSavingsNoticeBanner(
                            notice = trafficSavingsNotice ?: "",
                            onDismiss = { viewModel.dismissTrafficSavingsNotice() }
                        )
                    }
                }
                item(key = "live_map_card", contentType = "map") { mapBlock() }
                routeStatusBlock()
            }
            LazyColumn(
                modifier = Modifier
                    .weight(0.85f)
                    .fillMaxHeight()
                    .testTag("navigate_expanded_controls_pane"),
                contentPadding = PaddingValues(bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = controlsAndSearchBlock
            )
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "nav_header", contentType = "header") {
                NavigateHeaderBar(
                    mapViewTheme = settings.mapViewTheme,
                    carSessionActive = carSessionActive
                )
            }
            if (!trafficSavingsNotice.isNullOrBlank()) {
                item(key = "traffic_savings_banner", contentType = "notice") {
                    TrafficSavingsNoticeBanner(
                        notice = trafficSavingsNotice ?: "",
                        onDismiss = { viewModel.dismissTrafficSavingsNotice() }
                    )
                }
            }
            item(key = "live_map_card", contentType = "map") { mapBlock() }
            controlsAndSearchBlock()
            routeStatusBlock()
            item(key = "nav_bottom_spacer", contentType = "spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}
