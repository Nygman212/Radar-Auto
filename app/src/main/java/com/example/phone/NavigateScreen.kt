package com.example.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.MapStyleMode
import com.example.state.RadarAppState
import com.example.state.RoutingFallbackNotice
import com.example.ui.theme.RadarTheme

/**
 * Clean, high-level phone route overview and alternative-route switcher screen.
 *
 * All live driving HUD widgets (speedometer, turn banner, radar alerts, risk circle, traffic cards,
 * active trip summary cards, and mute/report controls) are intentionally omitted from the phone map
 * canvas while remaining fully intact on the Android Auto head-unit HUD.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NavigateScreen(
    viewModel: RadarHudViewModel,
    isExpandedWidth: Boolean,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val keyboardController = LocalSoftwareKeyboardController.current

    val query by viewModel.searchQuery.collectAsStateWithLifecycle()
    val predictions by viewModel.predictions.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val searchMessage by viewModel.searchMessage.collectAsStateWithLifecycle()
    val recents by viewModel.recentDestinations.collectAsStateWithLifecycle()
    val favorites by viewModel.favoriteDestinations.collectAsStateWithLifecycle()
    val favoriteEtas by viewModel.favoriteEtas.collectAsStateWithLifecycle()
    val activeDest by viewModel.activeDestination.collectAsStateWithLifecycle()
    val currentLocation by viewModel.currentLocation.collectAsStateWithLifecycle()
    val routePoints by viewModel.routePoints.collectAsStateWithLifecycle()
    val routeAlternatives by viewModel.routeAlternatives.collectAsStateWithLifecycle()
    val selectedRouteIndex by viewModel.selectedRouteIndex.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val carSessionActive by viewModel.carSessionActive.collectAsStateWithLifecycle()
    val deadReckoningState by viewModel.deadReckoningState.collectAsStateWithLifecycle()
    val filteredSabreAlerts by viewModel.filteredSabreAlerts.collectAsStateWithLifecycle()
    val tripCompleted by viewModel.tripCompleted.collectAsStateWithLifecycle()
    val isSimulationLoopActive by viewModel.isSimulationLoopActive.collectAsStateWithLifecycle()
    val currentSpeedMph by viewModel.currentSpeedMph.collectAsStateWithLifecycle()
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val routingFallbackNotice by viewModel.routingFallbackNotice.collectAsStateWithLifecycle()
    val isRouteInProgress = !tripCompleted && (
        activeDest != null || routeAlternatives.isNotEmpty() || routePoints.size >= 2
    )
    val mapSabreAlerts = remember(isRouteInProgress, filteredSabreAlerts) {
        if (isRouteInProgress) filteredSabreAlerts else emptyList()
    }

    var showSearchSheet by remember { mutableStateOf(false) }
    var assignCandidate by remember { mutableStateOf<FavoriteCandidate?>(null) }
    var assignInitialSlot by remember { mutableStateOf(FavoriteSlotType.HOME) }
    var editingPinFavorite by remember { mutableStateOf<FavoriteDestination?>(null) }
    var pendingPinFavoriteAfterPassengerConfirm by remember { mutableStateOf<FavoriteDestination?>(null) }
    var showPassengerConfirmForPin by remember { mutableStateOf(false) }

    val useDarkMap = when (settings.mapStyleMode) {
        MapStyleMode.DARK -> true
        MapStyleMode.LIGHT -> false
        MapStyleMode.AUTO -> tc.isDark
    }

    LaunchedEffect(isSimulationLoopActive) {
        if (isSimulationLoopActive) {
            showSearchSheet = false
        }
    }

    LaunchedEffect(showSearchSheet, favorites.size) {
        if (showSearchSheet && favorites.isNotEmpty()) {
            viewModel.refreshFavoriteEtas(force = false)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("navigate_screen_root")
    ) {
        // 1) Full-bleed high-level route overview map
        RouteOverviewMapCanvas(
            currentLocation = currentLocation,
            activeDestination = activeDest,
            routePoints = routePoints,
            routeAlternatives = routeAlternatives,
            selectedRouteIndex = selectedRouteIndex,
            useDarkMap = useDarkMap,
            viewTheme = settings.mapViewTheme,
            carSessionActive = carSessionActive,
            isMapTabActive = true,
            settings = settings,
            deadReckoningState = deadReckoningState,
            sabreAlerts = mapSabreAlerts,
            tripCompleted = tripCompleted,
            onMapViewThemeChange = { theme ->
                if (!isSimulationLoopActive) {
                    viewModel.saveSettings(settings.copy(mapViewTheme = theme))
                }
            },
            onSelectAlternativeRoute = { idx ->
                if (!isSimulationLoopActive) {
                    viewModel.selectRouteAlternative(idx)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2) Floating minimalist top search bar
        FloatingOverviewSearchBar(
            activeDestinationName = activeDest?.name,
            query = query,
            routeCount = routeAlternatives.size,
            isSimulationLoopActive = isSimulationLoopActive,
            onOpenSearch = {
                if (!isSimulationLoopActive) {
                    showSearchSheet = true
                }
            },
            onClear = {
                if (!isSimulationLoopActive) {
                    viewModel.updateSearchQuery("")
                    if (activeDest != null) {
                        viewModel.clearActiveRouteOverview()
                    }
                }
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = if (isExpandedWidth) 24.dp else 14.dp, vertical = 12.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
        )

        // 2b) Zero-key OSRM fallback / unmet avoidance status chip (clears immediately on TomTom or route end)
        if (isRouteInProgress && routingFallbackNotice.isZeroKeyOsrmFallback) {
            RoutingFallbackStatusChip(
                notice = routingFallbackNotice,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(
                        top = 122.dp,
                        start = if (isExpandedWidth) 24.dp else 14.dp,
                        end = if (isExpandedWidth) 24.dp else 14.dp
                    )
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
            )
        }
    }

    // 3) Expandable Material 3 Bottom Sheet for Destination Search, Favorites & Recents
    if (showSearchSheet && !isSimulationLoopActive) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                keyboardController?.hide()
                showSearchSheet = false
            },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier.testTag("destination_search_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.overview_search_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                DestinationSearchBar(
                    query = query,
                    isSearching = isSearching,
                    onQueryChange = viewModel::updateSearchQuery,
                    onSubmitSearch = {
                        keyboardController?.hide()
                        viewModel.submitSearchNow()
                    }
                )

                searchMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = tc.textSecondary,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (predictions.isNotEmpty()) {
                        items(predictions, key = { it.placeId }) { item ->
                            PlacePredictionCard(
                                item = item,
                                onSelect = {
                                    keyboardController?.hide()
                                    viewModel.selectPlaceAndNavigate(item)
                                    showSearchSheet = false
                                },
                                onStar = {
                                    assignInitialSlot = FavoriteSlotType.CUSTOM
                                    assignCandidate = FavoriteCandidate.FromPrediction(item)
                                }
                            )
                        }
                    }

                    if (query.trim().length < 2) {
                        item(key = "sheet_speed_dials") {
                            FavoriteSpeedDialsSection(
                                favorites = favorites,
                                favoriteEtas = favoriteEtas,
                                hasCurrentLocation = currentLocation != null,
                                onSelectFavorite = { fav ->
                                    keyboardController?.hide()
                                    viewModel.selectFavoriteDestination(fav)
                                    showSearchSheet = false
                                },
                                onRemoveFavorite = viewModel::removeFavoriteDestination,
                                onRequestAssignSlot = { slot ->
                                    assignInitialSlot = slot
                                    assignCandidate = FavoriteCandidate.FromCurrentGps
                                },
                                onEditEntrancePin = { fav ->
                                    val isMovingAboveLockSpeed =
                                        currentSpeedMph > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH
                                    if (isMovingAboveLockSpeed && !passengerOverrideConfirmed) {
                                        pendingPinFavoriteAfterPassengerConfirm = fav
                                        showPassengerConfirmForPin = true
                                    } else {
                                        editingPinFavorite = fav
                                    }
                                }
                            )
                        }
                    }

                    if (recents.isNotEmpty() && query.trim().length < 2) {
                        item(key = "sheet_recents_header") {
                            Text(
                                text = "Recent Destinations",
                                style = MaterialTheme.typography.titleSmall,
                                color = tc.textSecondary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        items(recents, key = { "${it.name}_${it.lat}_${it.lng}" }) { dest ->
                            RecentDestinationCard(
                                dest = dest,
                                onSelect = {
                                    keyboardController?.hide()
                                    viewModel.selectRecentDestination(dest)
                                    showSearchSheet = false
                                },
                                onStar = {
                                    assignInitialSlot = FavoriteSlotType.CUSTOM
                                    assignCandidate = FavoriteCandidate.FromDestination(dest)
                                }
                            )
                        }
                    }

                    if (predictions.isEmpty() && recents.isEmpty() && favorites.isEmpty() && query.trim().length < 2) {
                        item(key = "sheet_empty_hint") {
                            NavigateReadyEmptyCard()
                        }
                    }
                }
            }
        }
    }

    // 4) Favorite assignment dialog
    assignCandidate?.let { candidate ->
        AssignFavoriteDialog(
            candidate = candidate,
            initialSlot = assignInitialSlot,
            onDismiss = { assignCandidate = null },
            onConfirm = { slot, label ->
                when (candidate) {
                    is FavoriteCandidate.FromPrediction ->
                        viewModel.savePredictionAsFavorite(candidate.item, slot, label)
                    is FavoriteCandidate.FromDestination ->
                        viewModel.saveFavoriteDestination(slot, label, candidate.destination)
                    FavoriteCandidate.FromCurrentGps ->
                        viewModel.saveCurrentLocationAsFavorite(slot, label)
                }
                assignCandidate = null
            }
        )
    }

    // 5) Passenger safeguard before editing Entrance Pin while moving > 5 mph
    if (showPassengerConfirmForPin) {
        GaragePassengerConfirmDialog(
            onConfirmPassenger = {
                viewModel.confirmPassengerOverride()
                showPassengerConfirmForPin = false
                editingPinFavorite = pendingPinFavoriteAfterPassengerConfirm
                pendingPinFavoriteAfterPassengerConfirm = null
            },
            onDismiss = {
                showPassengerConfirmForPin = false
                pendingPinFavoriteAfterPassengerConfirm = null
            }
        )
    }

    // 6) Favorite Entrance Pin coordinate override editor
    editingPinFavorite?.let { selectedFav ->
        val latestFav = favorites.firstOrNull { it.id == selectedFav.id } ?: selectedFav
        EntrancePinEditorDialog(
            favorite = latestFav,
            pinHereCoordinates = viewModel.resolvePinHereCoordinates(),
            onDismiss = { editingPinFavorite = null },
            onSavePin = { lat, lon ->
                viewModel.updateFavoriteEntrancePin(latestFav.id, lat, lon)
                editingPinFavorite = null
            },
            onClearPin = {
                viewModel.updateFavoriteEntrancePin(latestFav.id, null, null)
                editingPinFavorite = null
            }
        )
    }
}

@Composable
private fun FloatingOverviewSearchBar(
    activeDestinationName: String?,
    query: String,
    routeCount: Int,
    onOpenSearch: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    isSimulationLoopActive: Boolean = false
) {
    val tc = RadarTheme.colors
    val hasActiveDest = !activeDestinationName.isNullOrBlank()
    val displayText = when {
        hasActiveDest -> activeDestinationName.orEmpty()
        query.isNotBlank() -> query
        else -> stringResource(R.string.overview_search_placeholder)
    }
    val showClear = !isSimulationLoopActive && (hasActiveDest || query.isNotBlank())

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        border = BorderStroke(
            width = 1.dp,
            color = if (hasActiveDest) tc.accent.copy(alpha = 0.55f) else tc.outline
        ),
        shadowElevation = 6.dp,
        modifier = modifier
            .heightIn(min = 52.dp)
            .clickable(enabled = !isSimulationLoopActive, onClick = onOpenSearch)
            .testTag("floating_destination_search_bar")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = if (showClear) 4.dp else 16.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (hasActiveDest) Icons.Default.Navigation else Icons.Default.Search,
                contentDescription = null,
                tint = if (hasActiveDest) tc.accent else tc.textSecondary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = displayText,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (hasActiveDest) FontWeight.SemiBold else FontWeight.Normal,
                color = if (hasActiveDest || query.isNotBlank()) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    tc.textSecondary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (routeCount > 1) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tc.accent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.4f)),
                    modifier = Modifier.testTag("overview_route_count_chip")
                ) {
                    Text(
                        text = stringResource(R.string.overview_routes_count_format, routeCount),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = tc.accent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            if (showClear) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("clear_route_or_search_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.overview_clear_route_cd),
                        tint = tc.textSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun RoutingFallbackStatusChip(
    notice: RoutingFallbackNotice,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val isWarning = notice.hasUnmetAvoidance
    val message = when {
        notice.avoidTollsUnmet && notice.avoidHighwaysUnmet ->
            stringResource(R.string.routing_fallback_chip_tolls_and_highways)
        notice.avoidTollsUnmet ->
            stringResource(R.string.routing_fallback_chip_tolls)
        notice.avoidHighwaysUnmet ->
            stringResource(R.string.routing_fallback_chip_highways)
        else ->
            stringResource(R.string.routing_fallback_chip_traffic_only)
    }
    val borderColor = if (isWarning) tc.warningAccent.copy(alpha = 0.72f) else tc.outline
    val accentColor = if (isWarning) tc.warningAccent else tc.textSecondary

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isWarning) 0.94f else 0.90f),
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 4.dp,
        modifier = modifier.testTag("routing_fallback_status_chip")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isWarning) Icons.Default.Warning else Icons.Default.Info,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isWarning) FontWeight.SemiBold else FontWeight.Medium,
                color = accentColor,
                softWrap = true,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
