package com.example.phone

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auto.RouteShieldDrawableFactory
import com.example.sabre.AheadFilter
import com.example.service.UniversalRoadFormatter
import com.example.state.EvRangeAlertTier
import com.example.state.EvRangeEstimator
import com.example.state.EvTelemetryState
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.HomeGarageParkingOrientation
import com.example.state.LatLngPoint
import com.example.state.MapStyleMode
import com.example.state.OpenRoutePlan
import com.example.state.ParkedVehiclePin
import com.example.state.RadarAppState
import com.example.state.RoutingFallbackNotice
import com.example.state.VehicleProfile
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.RadarTheme
import java.util.Locale
import kotlin.math.roundToInt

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
    val context = LocalContext.current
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
    val passengerOverrideConfirmed by viewModel.passengerOverrideConfirmed.collectAsStateWithLifecycle()
    val routingFallbackNotice by viewModel.routingFallbackNotice.collectAsStateWithLifecycle()
    val activeVehicleProfile by viewModel.activeVehicleProfile.collectAsStateWithLifecycle()
    val vehicleProfiles by viewModel.vehicleProfiles.collectAsStateWithLifecycle()
    val parkedVehiclePin by viewModel.parkedVehiclePin.collectAsStateWithLifecycle()
    val breadcrumbs7Day by viewModel.breadcrumbs7Day.collectAsStateWithLifecycle()
    val homeGarageOrientationPromptVehicleId by viewModel.homeGarageOrientationPromptVehicleId.collectAsStateWithLifecycle()
    val evTelemetryState by viewModel.evTelemetryState.collectAsStateWithLifecycle()
    val carHardwareIsElectric by viewModel.carHardwareIsElectric.collectAsStateWithLifecycle()
    val activeVehicleParkedPin = remember(parkedVehiclePin, activeVehicleProfile.id) {
        parkedVehiclePin?.takeIf { it.isValid() && it.vehicleId == activeVehicleProfile.id }
    }
    val homeFavorite = remember(favorites) {
        favorites.firstOrNull { it.slotType == FavoriteSlotType.HOME }
    }
    val homeCoordinate = remember(homeFavorite) {
        homeFavorite?.destination?.let { LatLngPoint(it.lat, it.lng) }
    }
    val homeEntranceCoordinate = remember(homeFavorite) {
        val lat = homeFavorite?.entranceLat
        val lon = homeFavorite?.entranceLon
        if (homeFavorite?.hasEntrancePin == true && lat != null && lon != null) {
            LatLngPoint(lat, lon)
        } else {
            null
        }
    }
    val isSavedPinSuppressedAtHome = remember(
        activeVehicleParkedPin,
        homeCoordinate,
        homeEntranceCoordinate
    ) {
        activeVehicleParkedPin != null && isPointWithinPhoneHomeSuppressRadius(
            lat = activeVehicleParkedPin.lat,
            lon = activeVehicleParkedPin.lon,
            homeCoordinate = homeCoordinate,
            homeEntranceCoordinate = homeEntranceCoordinate
        )
    }
    val isCurrentLocationNearHome = remember(
        currentLocation?.latitude,
        currentLocation?.longitude,
        homeCoordinate,
        homeEntranceCoordinate
    ) {
        val loc = currentLocation ?: return@remember false
        isPointWithinPhoneHomeSuppressRadius(
            lat = loc.latitude,
            lon = loc.longitude,
            homeCoordinate = homeCoordinate,
            homeEntranceCoordinate = homeEntranceCoordinate
        )
    }
    val visiblePhoneParkedPin = remember(activeVehicleParkedPin, isSavedPinSuppressedAtHome) {
        if (isSavedPinSuppressedAtHome) null else activeVehicleParkedPin
    }
    val showPhoneParkedPinControl = remember(
        visiblePhoneParkedPin,
        isCurrentLocationNearHome,
        currentLocation,
        isSavedPinSuppressedAtHome
    ) {
        visiblePhoneParkedPin != null ||
            !(isCurrentLocationNearHome || (currentLocation == null && isSavedPinSuppressedAtHome))
    }
    val homeGaragePromptVehicle = remember(
        homeGarageOrientationPromptVehicleId,
        vehicleProfiles,
        activeVehicleProfile
    ) {
        val targetId = homeGarageOrientationPromptVehicleId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@remember null
        vehicleProfiles[targetId] ?: activeVehicleProfile.takeIf { it.id == targetId }
    }
    val isRouteInProgress = !tripCompleted && (
        activeDest != null || routeAlternatives.isNotEmpty() || routePoints.size >= 2
    )
    val mapSabreAlerts = remember(isRouteInProgress, filteredSabreAlerts) {
        if (isRouteInProgress) filteredSabreAlerts else emptyList()
    }
    val evBadgeForDistance = remember(
        activeVehicleProfile,
        evTelemetryState,
        carHardwareIsElectric,
        carSessionActive,
        settings.useMetricUnits
    ) {
        { distanceMeters: Int? ->
            resolvePhoneRouteEvBadge(
                distanceMeters = distanceMeters,
                activeProfile = activeVehicleProfile,
                evTelemetry = evTelemetryState,
                carHardwareIsElectric = carHardwareIsElectric,
                carSessionActive = carSessionActive,
                useMetricUnits = settings.useMetricUnits
            )
        }
    }
    val routeEvArrivalForDistance = remember(
        activeVehicleProfile,
        evTelemetryState,
        carHardwareIsElectric,
        carSessionActive,
        settings.useMetricUnits
    ) {
        { distanceMeters: Int? ->
            resolvePhoneRouteEvArrivalModel(
                distanceMeters = distanceMeters,
                activeProfile = activeVehicleProfile,
                evTelemetry = evTelemetryState,
                carHardwareIsElectric = carHardwareIsElectric,
                carSessionActive = carSessionActive,
                useMetricUnits = settings.useMetricUnits
            )
        }
    }

    var showSearchSheet by remember { mutableStateOf(false) }
    var assignCandidate by remember { mutableStateOf<FavoriteCandidate?>(null) }
    var assignInitialSlot by remember { mutableStateOf(FavoriteSlotType.HOME) }
    var editingPinFavorite by remember { mutableStateOf<FavoriteDestination?>(null) }
    var pendingPinFavoriteAfterPassengerConfirm by remember { mutableStateOf<FavoriteDestination?>(null) }
    var showPassengerConfirmForPin by remember { mutableStateOf(false) }
    var focusParkedPinTrigger by remember { mutableIntStateOf(0) }
    var isMapUserPanned by remember { mutableStateOf(false) }
    var recenterMapTrigger by remember { mutableIntStateOf(0) }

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

    val hasRouteStripVisible = isRouteInProgress && routeAlternatives.isNotEmpty() && !isSimulationLoopActive
    val hasGaragePromptVisible = !isSimulationLoopActive && homeGaragePromptVehicle != null
    val floatingBottomClearance = when {
        hasRouteStripVisible && hasGaragePromptVisible -> 266.dp
        hasGaragePromptVisible -> 168.dp
        hasRouteStripVisible -> 116.dp
        else -> 18.dp
    }
    val handleSetParkedPinHere: () -> Unit = {
        val saved = viewModel.setManualParkedPinHere()
        if (saved != null) {
            focusParkedPinTrigger++
            Toast.makeText(context, "Parked pin saved", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Waiting for GPS fix", Toast.LENGTH_SHORT).show()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("navigate_screen_root")
    ) {
        val isCompactCoverWidth = isCompactSlabCoverWidth(maxWidth.value.toInt())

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
            parkedVehiclePin = visiblePhoneParkedPin,
            focusParkedPinTrigger = focusParkedPinTrigger,
            recenterBottomPadding = floatingBottomClearance,
            breadcrumbs7Day = breadcrumbs7Day,
            homeCoordinate = homeCoordinate,
            homeEntranceCoordinate = homeEntranceCoordinate,
            externalRecenterTrigger = recenterMapTrigger,
            onUserPannedChanged = { isMapUserPanned = it },
            showBuiltInRecenterButton = false,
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

        // 2a) Unified zero-overlap bottom control stack (leaves top = 74.dp clear for Street | Satellite / Hybrid):
        //     7-day Breadcrumbs pill aligned above a single aligned bottom Row hosting ParkedPin & Recenter.
        if (!isSimulationLoopActive) {
            val parkedPinDistanceMeters = remember(visiblePhoneParkedPin, currentLocation) {
                val pin = visiblePhoneParkedPin ?: return@remember null
                val loc = currentLocation ?: return@remember null
                if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) return@remember null
                AheadFilter.haversineMeters(
                    LatLngPoint(loc.latitude, loc.longitude),
                    LatLngPoint(pin.lat, pin.lon)
                ).takeIf { it.isFinite() && it >= 10.0 }
            }
            val showRecenterButton = isMapUserPanned && (isRouteInProgress || currentLocation != null)

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(
                        start = if (isExpandedWidth) 24.dp else 14.dp,
                        end = if (isExpandedWidth) 24.dp else 14.dp,
                        bottom = floatingBottomClearance
                    )
                    .testTag("phone_map_bottom_controls_container"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.End
            ) {
                BreadcrumbsTogglePill(
                    enabled = settings.showBreadcrumbs7Day,
                    onToggle = { viewModel.setShowBreadcrumbs7Day(!settings.showBreadcrumbs7Day) }
                )

                if (showPhoneParkedPinControl || showRecenterButton) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("phone_map_bottom_action_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (showPhoneParkedPinControl) {
                                ParkedPinTopStartControl(
                                    savedPin = visiblePhoneParkedPin,
                                    vehicleName = activeVehicleProfile.displayName,
                                    distanceMeters = parkedPinDistanceMeters,
                                    useMetricUnits = settings.useMetricUnits,
                                    isCompactWidth = isCompactCoverWidth,
                                    onSetPinHere = handleSetParkedPinHere,
                                    onFocusPin = { focusParkedPinTrigger++ },
                                    onClearPin = { viewModel.clearParkedPin(activeVehicleProfile.id) }
                                )
                            }
                        }

                        AnimatedVisibility(
                            visible = showRecenterButton,
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            PhoneMapRecenterButton(
                                hasActiveRoute = isRouteInProgress,
                                isCompactWidth = isCompactCoverWidth,
                                onClick = { recenterMapTrigger++ }
                            )
                        }
                    }
                }
            }
        }

        // 2b) Zero-key OSRM fallback / unmet avoidance status chip (clears immediately on TomTom or route end)
        if (isRouteInProgress && routingFallbackNotice.isZeroKeyOsrmFallback) {
            RoutingFallbackStatusChip(
                notice = routingFallbackNotice,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(
                        top = 130.dp,
                        start = if (isExpandedWidth) 24.dp else 14.dp,
                        end = if (isExpandedWidth) 24.dp else 14.dp
                    )
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
            )
        }

        // 2c) Selectable Phone route option cards with ETA, distance, per-route EV arrival, and via-road
        if (isRouteInProgress && routeAlternatives.isNotEmpty() && !isSimulationLoopActive) {
            PhoneRouteAlternativesStrip(
                routes = routeAlternatives,
                selectedIndex = selectedRouteIndex,
                useMetricUnits = settings.useMetricUnits,
                isExpandedWidth = isExpandedWidth,
                evArrivalForDistance = routeEvArrivalForDistance,
                onSelectRoute = { idx -> viewModel.selectRouteAlternative(idx) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(
                        horizontal = if (isExpandedWidth) 24.dp else 12.dp,
                        vertical = 12.dp
                    )
                    .widthIn(max = 680.dp)
                    .fillMaxWidth()
            )
        }

        // 2d) One-time dismissible floating prompt asking how this vehicle parks in the Home garage
        AnimatedVisibility(
            visible = !isSimulationLoopActive && homeGaragePromptVehicle != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(
                    start = if (isExpandedWidth) 24.dp else 14.dp,
                    end = if (isExpandedWidth) 24.dp else 14.dp,
                    bottom = if (isRouteInProgress && routeAlternatives.isNotEmpty()) 114.dp else 16.dp
                )
                .widthIn(max = 560.dp)
                .fillMaxWidth()
        ) {
            homeGaragePromptVehicle?.let { targetVehicle ->
                HomeGarageOrientationPromptCard(
                    vehicle = targetVehicle,
                    onSelectOrientation = { orientation ->
                        viewModel.setHomeGarageOrientation(targetVehicle.id, orientation)
                    },
                    onDismiss = { viewModel.dismissHomeGarageOrientationPrompt() }
                )
            }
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
                            val predDistMeters = item.distanceMeters?.takeIf { it > 0 } ?: run {
                                val loc = currentLocation
                                val lat = item.lat
                                val lng = item.lng
                                if (loc != null && lat != null && lng != null) {
                                    AheadFilter.haversineMeters(
                                        LatLngPoint(loc.latitude, loc.longitude),
                                        LatLngPoint(lat, lng)
                                    ).roundToInt().takeIf { it > 0 }
                                } else {
                                    null
                                }
                            }
                            PlacePredictionCard(
                                item = item,
                                evBadge = evBadgeForDistance(predDistMeters),
                                isCompactEvBadge = !isExpandedWidth,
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
                                evBadgeResolver = { fav, eta ->
                                    val distMeters = eta?.distanceMeters?.takeIf { it > 0 } ?: run {
                                        val loc = currentLocation
                                        if (loc != null) {
                                            val targetLat = if (fav.hasEntrancePin) fav.entranceLat!! else fav.destination.lat
                                            val targetLng = if (fav.hasEntrancePin) fav.entranceLon!! else fav.destination.lng
                                            AheadFilter.haversineMeters(
                                                LatLngPoint(loc.latitude, loc.longitude),
                                                LatLngPoint(targetLat, targetLng)
                                            ).roundToInt().takeIf { it > 0 }
                                        } else {
                                            null
                                        }
                                    }
                                    evBadgeForDistance(distMeters)
                                },
                                isCompactEvBadge = !isExpandedWidth,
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
                                        viewModel.currentSpeedMph.value > RadarAppState.PASSENGER_LOCK_SPEED_THRESHOLD_MPH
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
                            val recentDistMeters = currentLocation?.let { loc ->
                                AheadFilter.haversineMeters(
                                    LatLngPoint(loc.latitude, loc.longitude),
                                    LatLngPoint(dest.lat, dest.lng)
                                ).roundToInt().takeIf { it > 0 }
                            }
                            RecentDestinationCard(
                                dest = dest,
                                evBadge = evBadgeForDistance(recentDistMeters),
                                isCompactEvBadge = !isExpandedWidth,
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
            },
            onSaveStreetOverride = { streetOverride ->
                viewModel.updateFavoritePinZoneStreetOverride(latestFav.id, streetOverride)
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

internal data class PhoneRouteEvArrivalModel(
    val label: String,
    val alertTier: EvRangeAlertTier,
    val isLiveCarHardwareSoc: Boolean
)

internal fun formatPhoneRouteEvArrivalLabel(
    estimate: EvRangeEstimator.RouteEvUsageEstimate,
    useMetricUnits: Boolean,
    isLiveCarHardwareSoc: Boolean
): String {
    val tilde = if (isLiveCarHardwareSoc) "" else "~"
    val arrivalPctPart = estimate.estimatedArrivalPercent
        .takeIf { it in 0..100 }
        ?.let { "$it%" }
    val cleanDisplay = estimate.estimatedArrivalRangeDisplay.trim()
    val expectedSuffix = if (useMetricUnits) "km" else "mi"
    val rangePart = when {
        cleanDisplay.isNotEmpty() && cleanDisplay.endsWith(expectedSuffix, ignoreCase = true) ->
            cleanDisplay
        estimate.estimatedArrivalRangeMiles.isFinite() && estimate.estimatedArrivalRangeMiles >= 0.0 -> {
            if (useMetricUnits) {
                val km = (estimate.estimatedArrivalRangeMiles * EvRangeEstimator.KM_PER_MILE)
                    .roundToInt()
                    .coerceAtLeast(0)
                "$km km"
            } else {
                val mi = estimate.estimatedArrivalRangeMiles.roundToInt().coerceAtLeast(0)
                "$mi mi"
            }
        }
        cleanDisplay.isNotEmpty() -> cleanDisplay
        else -> null
    }
    val body = listOfNotNull(arrivalPctPart, rangePart).joinToString(" • ")
    return if (body.isEmpty()) "" else "⚡ $tilde$body"
}

internal fun resolvePhoneRouteEvArrivalModel(
    distanceMeters: Int?,
    activeProfile: VehicleProfile,
    evTelemetry: EvTelemetryState,
    carHardwareIsElectric: Boolean?,
    carSessionActive: Boolean,
    useMetricUnits: Boolean
): PhoneRouteEvArrivalModel? {
    if (distanceMeters == null || distanceMeters <= 0) return null
    if (!activeProfile.isResolvedElectricVehicle(carHardwareIsElectric)) return null
    val estimate = RadarAppState.estimateRouteEvUsage(
        distanceMeters = distanceMeters,
        useMetricUnits = useMetricUnits
    ) ?: return null

    val isLiveCarHardwareSoc =
        carSessionActive && evTelemetry.batteryPercent != null && evTelemetry.isElectricSourceActive
    val label = formatPhoneRouteEvArrivalLabel(
        estimate = estimate,
        useMetricUnits = useMetricUnits,
        isLiveCarHardwareSoc = isLiveCarHardwareSoc
    )
    if (label.isEmpty()) return null

    val normEv = activeProfile.toEvConfig().normalized()
    val alertTier = EvRangeEstimator.classifyRangeTier(
        rangeMiles = estimate.estimatedArrivalRangeMiles,
        amberMiles = normEv.evAmberRangeMiles,
        redMiles = normEv.evRedRangeMiles
    )

    return PhoneRouteEvArrivalModel(
        label = label,
        alertTier = alertTier,
        isLiveCarHardwareSoc = isLiveCarHardwareSoc
    )
}

@Composable
private fun PhoneRouteEvArrivalChip(
    model: PhoneRouteEvArrivalModel,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val tint = when (model.alertTier) {
        EvRangeAlertTier.RED -> tc.dangerAccent
        EvRangeAlertTier.AMBER -> tc.warningAccent
        EvRangeAlertTier.NORMAL -> tc.successAccent
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = if (model.alertTier == EvRangeAlertTier.NORMAL) 0.13f else 0.17f),
        border = BorderStroke(
            width = 1.dp,
            color = tint.copy(alpha = if (model.alertTier == EvRangeAlertTier.NORMAL) 0.45f else 0.65f)
        ),
        modifier = modifier
    ) {
        Text(
            text = model.label,
            fontFamily = MonoFontFamily,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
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
private fun PhoneRouteAlternativesStrip(
    routes: List<OpenRoutePlan>,
    selectedIndex: Int,
    useMetricUnits: Boolean,
    isExpandedWidth: Boolean,
    evArrivalForDistance: (Int?) -> PhoneRouteEvArrivalModel?,
    onSelectRoute: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val fastestDurationSec = remember(routes) {
        routes.minOfOrNull { it.totalDurationSeconds } ?: 0
    }
    if (routes.size == 1) {
        PhoneRouteOptionCard(
            plan = routes[0],
            index = 0,
            isSelected = true,
            fastestDurationSec = fastestDurationSec,
            showDeltaChip = false,
            useMetricUnits = useMetricUnits,
            evArrival = evArrivalForDistance(routes[0].totalDistanceMeters),
            onClick = { onSelectRoute(0) },
            modifier = modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
        )
    } else {
        LazyRow(
            modifier = modifier.testTag("phone_route_alternatives_strip"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 2.dp)
        ) {
            itemsIndexed(
                routes,
                key = { idx, plan -> "${idx}_${plan.totalDistanceMeters}_${plan.totalDurationSeconds}_${plan.isDriversRoute}" }
            ) { idx, plan ->
                PhoneRouteOptionCard(
                    plan = plan,
                    index = idx,
                    isSelected = idx == selectedIndex,
                    fastestDurationSec = fastestDurationSec,
                    showDeltaChip = true,
                    useMetricUnits = useMetricUnits,
                    evArrival = evArrivalForDistance(plan.totalDistanceMeters),
                    onClick = { onSelectRoute(idx) },
                    modifier = Modifier.widthIn(
                        min = if (isExpandedWidth) 260.dp else 210.dp,
                        max = if (isExpandedWidth) 360.dp else 280.dp
                    )
                )
            }
        }
    }
}

internal const val PHONE_DRIVERS_ROUTE_BADGE_LABEL: String = "Driver's Route"

@Composable
private fun SteeringWheelBadgeIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(13.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val strokeW = (size.minDimension * 0.14f).coerceAtLeast(1.5f)
        val rimRadius = (size.minDimension / 2f) - (strokeW / 2f)
        val hubRadius = rimRadius * 0.25f

        drawCircle(
            color = tint,
            radius = rimRadius,
            center = center,
            style = Stroke(width = strokeW)
        )
        drawCircle(
            color = tint,
            radius = hubRadius,
            center = center
        )
        val spokeStroke = (strokeW * 0.92f).coerceAtLeast(1.3f)
        // Left spoke (9 o'clock, slightly angled)
        drawLine(
            color = tint,
            start = Offset(center.x - hubRadius * 0.7f, center.y),
            end = Offset(center.x - rimRadius * 0.92f, center.y - rimRadius * 0.12f),
            strokeWidth = spokeStroke,
            cap = StrokeCap.Round
        )
        // Right spoke (3 o'clock, slightly angled)
        drawLine(
            color = tint,
            start = Offset(center.x + hubRadius * 0.7f, center.y),
            end = Offset(center.x + rimRadius * 0.92f, center.y - rimRadius * 0.12f),
            strokeWidth = spokeStroke,
            cap = StrokeCap.Round
        )
        // Bottom spoke (6 o'clock)
        drawLine(
            color = tint,
            start = Offset(center.x, center.y + hubRadius * 0.7f),
            end = Offset(center.x, center.y + rimRadius * 0.92f),
            strokeWidth = spokeStroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun PhoneDriversRouteBadge(
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val tint = tc.accent
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.15f),
        border = BorderStroke(width = 1.dp, color = tint.copy(alpha = 0.58f)),
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = PHONE_DRIVERS_ROUTE_BADGE_LABEL
        }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            SteeringWheelBadgeIcon(tint = tint)
            Text(
                text = PHONE_DRIVERS_ROUTE_BADGE_LABEL,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PhoneRouteOptionCard(
    plan: OpenRoutePlan,
    index: Int,
    isSelected: Boolean,
    fastestDurationSec: Int,
    showDeltaChip: Boolean,
    useMetricUnits: Boolean,
    evArrival: PhoneRouteEvArrivalModel?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val etaLabel = formatRouteDurationCompact(plan.totalDurationSeconds)
    val distLabel = formatRouteDistanceCompact(plan.totalDistanceMeters, useMetricUnits)
    val deltaMinutes = ((plan.totalDurationSeconds - fastestDurationSec) + 30) / 60
    val deltaText = when {
        !showDeltaChip -> null
        deltaMinutes <= 0 -> stringResource(R.string.overview_route_fastest)
        else -> "+$deltaMinutes min"
    }
    val rawSummary = plan.routeSummary.trim()
    val fallbackViaLabel = stringResource(R.string.overview_route_option_label, index + 1)
    val formattedSummary = remember(rawSummary) {
        if (rawSummary.isNotEmpty()) {
            UniversalRoadFormatter.formatRoad(
                raw = rawSummary,
                supportsRouteShields = true,
                preserveHouseNumber = false
            )
        } else {
            null
        }
    }
    val (viaAnnotated, viaInlineContent) = remember(formattedSummary, fallbackViaLabel) {
        if (formattedSummary != null && formattedSummary.plainText.isNotEmpty()) {
            if (formattedSummary.badges.isNotEmpty()) {
                val (summaryAnnotated, inlineMap) = RouteShieldDrawableFactory.buildComposeInlineText(
                    display = formattedSummary,
                    isSatelliteHalo = false,
                    badgeSizeSp = 12.sp
                )
                buildAnnotatedString {
                    append("via ")
                    append(summaryAnnotated)
                } to inlineMap
            } else {
                AnnotatedString("via ${formattedSummary.plainText}") to emptyMap()
            }
        } else {
            AnnotatedString(fallbackViaLabel) to emptyMap()
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.93f)
        },
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) tc.accent else tc.outline
        ),
        shadowElevation = if (isSelected) 6.dp else 3.dp,
        modifier = modifier
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .testTag("phone_route_option_card_$index")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "$etaLabel • $distLabel",
                    fontFamily = MonoFontFamily,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isSelected) MaterialTheme.colorScheme.onSurface else tc.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (deltaText != null) {
                    val isFastest = deltaMinutes <= 0
                    val chipColor = if (isFastest) tc.successAccent else tc.textSecondary
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = chipColor.copy(alpha = if (isFastest) 0.16f else 0.12f),
                        border = BorderStroke(1.dp, chipColor.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = deltaText,
                            fontFamily = MonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = chipColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            if (plan.isDriversRoute || evArrival != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (plan.isDriversRoute) {
                        PhoneDriversRouteBadge(
                            modifier = Modifier.testTag("phone_route_option_drivers_badge_$index")
                        )
                    }
                    if (evArrival != null) {
                        PhoneRouteEvArrivalChip(
                            model = evArrival,
                            modifier = Modifier.testTag("phone_route_option_ev_badge_$index")
                        )
                    }
                }
            }
            Text(
                text = viaAnnotated,
                inlineContent = viaInlineContent,
                style = MaterialTheme.typography.bodySmall,
                color = tc.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun formatRouteDurationCompact(durationSeconds: Int): String {
    val totalMins = ((durationSeconds.coerceAtLeast(0) + 30) / 60).coerceAtLeast(1)
    return if (totalMins >= 60) {
        val h = totalMins / 60
        val m = totalMins % 60
        if (m == 0) "${h}h" else "${h}h ${m}m"
    } else {
        "$totalMins min"
    }
}

private fun formatRouteDistanceCompact(distanceMeters: Int, useMetricUnits: Boolean): String {
    val safeMeters = distanceMeters.coerceAtLeast(0)
    return if (useMetricUnits) {
        val km = safeMeters / 1000.0
        if (km < 10.0) String.format(Locale.US, "%.1f km", km)
        else String.format(Locale.US, "%.0f km", km)
    } else {
        val miles = safeMeters / 1609.344
        if (miles < 10.0) String.format(Locale.US, "%.1f mi", miles)
        else String.format(Locale.US, "%.0f mi", miles)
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

@Composable
private fun ParkedPinTopStartControl(
    savedPin: ParkedVehiclePin?,
    vehicleName: String,
    distanceMeters: Double?,
    useMetricUnits: Boolean,
    onSetPinHere: () -> Unit,
    onFocusPin: () -> Unit,
    onClearPin: () -> Unit,
    modifier: Modifier = Modifier,
    isCompactWidth: Boolean = false
) {
    val tc = RadarTheme.colors
    val hasSavedPin = savedPin != null
    val isHomeGaragePin = savedPin?.isAtHomeGarage == true
    val pinAccent = if (isHomeGaragePin) tc.successAccent else tc.accent
    val distanceSuffix = remember(distanceMeters, useMetricUnits) {
        val meters = distanceMeters ?: return@remember null
        if (useMetricUnits) {
            if (meters < 1000.0) "${meters.roundToInt()} m"
            else String.format(Locale.US, "%.1f km", meters / 1000.0)
        } else {
            val feet = meters * 3.2808399
            if (feet < 1000.0) "${feet.roundToInt()} ft"
            else String.format(Locale.US, "%.1f mi", meters / 1609.344)
        }
    }

    if (!hasSavedPin) {
        Surface(
            onClick = onSetPinHere,
            shape = RoundedCornerShape(18.dp),
            color = tc.cardElevated.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, tc.outline),
            shadowElevation = 4.dp,
            modifier = modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = "Pin car location for $vehicleName" }
                .testTag("parked_pin_set_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PushPin,
                    contentDescription = null,
                    tint = tc.accent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Pin Car",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = tc.textPrimary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        return
    }

    val statusTitle = if (isHomeGaragePin) "Home Pin" else "Parked Pin"
    val statusLine = if (distanceSuffix != null) "$statusTitle · $distanceSuffix" else statusTitle
    val compactStatusLabel = if (isHomeGaragePin) "Home" else "Parked"

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = tc.cardElevated.copy(alpha = 0.95f),
        border = BorderStroke(1.dp, pinAccent.copy(alpha = 0.65f)),
        shadowElevation = 4.dp,
        modifier = modifier.widthIn(max = if (isCompactWidth) 232.dp else 264.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Tapping the saved badge pans/zooms the map directly onto the saved parked pin
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp))
                    .clickable(role = Role.Button, onClick = onFocusPin)
                    .semantics {
                        contentDescription = "$statusLine saved for $vehicleName. Tap to locate on map"
                    }
                    .padding(
                        start = if (isCompactWidth) 8.dp else 10.dp,
                        end = if (isCompactWidth) 6.dp else 8.dp,
                        top = 6.dp,
                        bottom = 6.dp
                    )
                    .testTag("parked_pin_saved_badge"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isCompactWidth) 6.dp else 7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(pinAccent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isHomeGaragePin) Icons.Default.Garage else Icons.Default.DirectionsCar,
                        contentDescription = null,
                        tint = pinAccent,
                        modifier = Modifier.size(14.dp)
                    )
                }
                if (isCompactWidth) {
                    Text(
                        text = compactStatusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = pinAccent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Column(
                        modifier = Modifier.widthIn(max = 112.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            text = statusLine,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = pinAccent,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Tap to locate",
                            style = MaterialTheme.typography.labelSmall,
                            color = tc.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(24.dp)
                    .background(tc.outline.copy(alpha = 0.65f))
            )

            IconButton(
                onClick = onSetPinHere,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "Re-pin parked car here for $vehicleName" }
                    .testTag("parked_pin_set_button")
            ) {
                Icon(
                    imageVector = Icons.Default.PushPin,
                    contentDescription = "Re-pin Car",
                    tint = pinAccent,
                    modifier = Modifier.size(18.dp)
                )
            }

            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(24.dp)
                    .background(tc.outline.copy(alpha = 0.65f))
            )

            IconButton(
                onClick = onClearPin,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = "Clear parked pin for $vehicleName" }
                    .testTag("parked_pin_clear_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Clear Pin",
                    tint = tc.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun BreadcrumbsTogglePill(
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    val tint = if (enabled) tc.accent else tc.textSecondary
    val label = if (enabled) "Breadcrumbs ON" else "Breadcrumbs OFF"
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(18.dp),
        color = tc.cardElevated.copy(alpha = if (enabled) 0.95f else 0.90f),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) tc.accent.copy(alpha = 0.72f) else tc.outline
        ),
        shadowElevation = 4.dp,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics {
                contentDescription = if (enabled) "7-day breadcrumbs on. Tap to turn off" else "7-day breadcrumbs off. Tap to turn on"
            }
            .testTag("map_breadcrumbs_toggle_button")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Timeline,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (enabled) FontWeight.Bold else FontWeight.Medium,
                color = tint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PhoneMapRecenterButton(
    hasActiveRoute: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCompactWidth: Boolean = false
) {
    val tc = RadarTheme.colors
    val actionLabel = stringResource(
        if (hasActiveRoute) R.string.overview_fit_route else R.string.overview_recenter
    )
    val iconVector = if (hasActiveRoute) Icons.Default.CenterFocusStrong else Icons.Default.MyLocation

    if (isCompactWidth) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            contentColor = tc.accent,
            border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.55f)),
            shadowElevation = 6.dp,
            modifier = modifier
                .size(48.dp)
                .semantics { contentDescription = actionLabel }
                .testTag("map_recenter_button")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = iconVector,
                    contentDescription = actionLabel,
                    tint = tc.accent,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        return
    }

    Button(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
            contentColor = tc.accent
        ),
        border = BorderStroke(1.dp, tc.accent.copy(alpha = 0.55f)),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag("map_recenter_button")
    ) {
        Icon(
            imageVector = iconVector,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = actionLabel,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
private fun HomeGarageOrientationPromptCard(
    vehicle: VehicleProfile,
    onSelectOrientation: (HomeGarageParkingOrientation) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tc = RadarTheme.colors
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.5.dp, tc.accent.copy(alpha = 0.72f)),
        shadowElevation = 8.dp,
        modifier = modifier.testTag("home_garage_orientation_prompt_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(tc.accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Garage,
                        contentDescription = null,
                        tint = tc.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Home Garage • ${vehicle.displayName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = tc.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "How does this car park in your Home garage?",
                        style = MaterialTheme.typography.bodySmall,
                        color = tc.textSecondary,
                        maxLines = 2
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "Dismiss Home garage parking prompt" }
                        .testTag("home_garage_prompt_dismiss_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss",
                        tint = tc.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { onSelectOrientation(HomeGarageParkingOrientation.NOSE_IN_FORWARD) },
                    shape = RoundedCornerShape(12.dp),
                    color = tc.accent.copy(alpha = 0.16f),
                    border = BorderStroke(1.2.dp, tc.accent.copy(alpha = 0.75f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Pulled In Forward default for ${vehicle.displayName}" }
                        .testTag("home_garage_prompt_nose_in_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = null,
                            tint = tc.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(horizontalAlignment = Alignment.Start) {
                            Text(
                                text = "Pulled In Forward",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = tc.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Default · Hold pin",
                                style = MaterialTheme.typography.labelSmall,
                                color = tc.textSecondary,
                                maxLines = 1
                            )
                        }
                    }
                }

                Surface(
                    onClick = { onSelectOrientation(HomeGarageParkingOrientation.BACKED_IN_NOSE_OUT) },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, tc.outline),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = "Backed In Nose Out for ${vehicle.displayName}" }
                        .testTag("home_garage_prompt_backed_in_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowDownward,
                            contentDescription = null,
                            tint = tc.textPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Column(horizontalAlignment = Alignment.Start) {
                            Text(
                                text = "Backed In",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = tc.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Nose Out · Exit DR",
                                style = MaterialTheme.typography.labelSmall,
                                color = tc.textSecondary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
