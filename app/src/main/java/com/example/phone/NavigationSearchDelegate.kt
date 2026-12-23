package com.example.phone

import android.app.Application
import com.example.service.NavigatorHolder
import com.example.service.PlacesAutocompleteRepository
import com.example.service.TomTomPoiRepository
import com.example.service.TomTomTrafficAndRoadRepository
import com.example.state.FavoriteDestination
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RecentDestinationsStore
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import com.example.state.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Cohesive delegate owning Places autocomplete search, favorite & recent destinations,
 * route POI layers, EV availability enrichment, and favorite ETAs for [RadarHudViewModel].
 */
internal class NavigationSearchDelegate(
    private val application: Application,
    private val scope: CoroutineScope,
    private val settingsStore: SettingsStore,
    private val recentDestinationsStore: RecentDestinationsStore,
    private val favoriteDestinationsStore: FavoriteDestinationsStore,
    private val placesRepository: PlacesAutocompleteRepository
) {
    private var searchDebounceJob: Job? = null
    private val favoritePinUpdateMutex = Mutex()

    val recentDestinations: StateFlow<List<RouteDestination>> =
        recentDestinationsStore.recentDestinationsFlow
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val favoriteDestinations: StateFlow<List<FavoriteDestination>> =
        favoriteDestinationsStore.favoriteDestinationsFlow
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), RadarAppState.favoriteDestinations.value)

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _predictions = MutableStateFlow<List<PlacePredictionItem>>(emptyList())
    val predictions: StateFlow<List<PlacePredictionItem>> = _predictions.asStateFlow()

    private val _searchMessage = MutableStateFlow<String?>(null)
    val searchMessage: StateFlow<String?> = _searchMessage.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    fun updateSearchQuery(query: String) {
        if (RadarAppState.isSimulationLoopActive.value) {
            searchDebounceJob?.cancel()
            _predictions.value = emptyList()
            _isSearching.value = false
            _searchMessage.value = "Route search locked during Open Headunit Loop (stop in Diagnostics)"
            return
        }
        _searchQuery.value = query
        searchDebounceJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _predictions.value = emptyList()
            _searchMessage.value = null
            _isSearching.value = false
            return
        }
        searchDebounceJob = scope.launch {
            delay(280L)
            searchPlaces(trimmed)
        }
    }

    fun submitSearchNow() {
        if (RadarAppState.isSimulationLoopActive.value) {
            searchDebounceJob?.cancel()
            _predictions.value = emptyList()
            _isSearching.value = false
            _searchMessage.value = "Route search locked during Open Headunit Loop (stop in Diagnostics)"
            return
        }
        searchDebounceJob?.cancel()
        val trimmed = _searchQuery.value.trim()
        if (trimmed.length >= 2) {
            searchDebounceJob = scope.launch { searchPlaces(trimmed) }
        }
    }

    private suspend fun searchPlaces(query: String) {
        if (RadarAppState.isSimulationLoopActive.value) return
        _isSearching.value = true
        _searchMessage.value = null

        placesRepository.findAutocompleteSuggestions(
            query = query,
            originLocation = RadarAppState.currentLocation.value
        ).onSuccess { suggestions ->
            _isSearching.value = false
            _predictions.value = suggestions.map { sug ->
                PlacePredictionItem(
                    placeId = sug.placeId,
                    primaryText = sug.primaryText,
                    secondaryText = sug.secondaryText,
                    distanceText = sug.formattedDistanceMiles(),
                    distanceMeters = sug.distanceMeters,
                    lat = sug.lat,
                    lng = sug.lng
                )
            }
            if (_predictions.value.isEmpty()) {
                _searchMessage.value = "No destinations matched \"$query\""
            }
        }.onFailure { err ->
            _isSearching.value = false
            _predictions.value = emptyList()
            _searchMessage.value = err.localizedMessage ?: "Destination search failed"
        }
    }

    fun selectPlaceAndNavigate(item: PlacePredictionItem) {
        if (RadarAppState.isSimulationLoopActive.value) {
            _isSearching.value = false
            _searchMessage.value = "Route changes locked during Open Headunit Loop (stop in Diagnostics)"
            return
        }
        _isSearching.value = true
        _searchMessage.value = null
        scope.launch {
            placesRepository.resolvePlaceDestination(
                placeId = item.placeId,
                fallbackName = item.primaryText,
                fallbackAddress = item.secondaryText,
                lat = item.lat,
                lng = item.lng
            ).onSuccess { dest ->
                _isSearching.value = false
                sendDestinationToNavService(dest)
            }.onFailure { err ->
                _isSearching.value = false
                _searchMessage.value = err.localizedMessage ?: "Could not resolve place coordinates"
            }
        }
    }

    fun selectRecentDestination(destination: RouteDestination) {
        if (RadarAppState.isSimulationLoopActive.value) return
        sendDestinationToNavService(destination)
    }

    fun selectFavoriteDestination(favorite: FavoriteDestination) {
        if (RadarAppState.isSimulationLoopActive.value) return
        val effectiveDest = favorite.toRoutingDestination()
        if (favorite.hasEntrancePin) {
            RadarAppState.appendLog(
                "FAVORITES",
                "Routing ${favorite.label} via Entrance Pin (${String.format(java.util.Locale.US, "%.5f, %.5f", effectiveDest.lat, effectiveDest.lng)})"
            )
        }
        sendDestinationToNavService(effectiveDest)
    }

    fun saveFavoriteDestination(
        slotType: FavoriteSlotType,
        label: String,
        destination: RouteDestination
    ) {
        scope.launch {
            val saved = favoriteDestinationsStore.saveFavorite(
                slotType = slotType,
                label = label,
                destination = destination
            )
            val resolvedLabel = saved.firstOrNull {
                it.slotType == slotType &&
                    (slotType != FavoriteSlotType.CUSTOM || it.destination.name == destination.name)
            }?.label ?: label.ifBlank { destination.name }
            RadarAppState.appendLog("FAVORITES", "Saved $resolvedLabel (${slotType.name.lowercase()})")
        }
    }

    fun savePredictionAsFavorite(
        item: PlacePredictionItem,
        slotType: FavoriteSlotType,
        customLabel: String = ""
    ) {
        _isSearching.value = true
        _searchMessage.value = null
        scope.launch {
            placesRepository.resolvePlaceDestination(
                placeId = item.placeId,
                fallbackName = item.primaryText,
                fallbackAddress = item.secondaryText,
                lat = item.lat,
                lng = item.lng
            ).onSuccess { dest ->
                _isSearching.value = false
                val label = when (slotType) {
                    FavoriteSlotType.HOME -> "Home"
                    FavoriteSlotType.WORK -> "Work"
                    FavoriteSlotType.CUSTOM -> customLabel.trim().ifBlank { dest.name }
                }
                favoriteDestinationsStore.saveFavorite(
                    slotType = slotType,
                    label = label,
                    destination = dest
                )
                RadarAppState.appendLog("FAVORITES", "Saved $label -> ${dest.name}")
            }.onFailure { err ->
                _isSearching.value = false
                _searchMessage.value = err.localizedMessage ?: "Could not save favorite coordinates"
            }
        }
    }

    fun saveCurrentLocationAsFavorite(
        slotType: FavoriteSlotType,
        customLabel: String = ""
    ): Boolean {
        val loc = RadarAppState.currentLocation.value ?: run {
            _searchMessage.value = "Waiting for GPS fix before saving current location"
            return false
        }
        val label = when (slotType) {
            FavoriteSlotType.HOME -> "Home"
            FavoriteSlotType.WORK -> "Work"
            FavoriteSlotType.CUSTOM -> customLabel.trim().ifBlank { "Saved Spot" }
        }
        val dest = RouteDestination(
            placeId = "gps_${System.currentTimeMillis()}",
            name = label,
            address = String.format(java.util.Locale.US, "%.4f, %.4f", loc.latitude, loc.longitude),
            lat = loc.latitude,
            lng = loc.longitude
        )
        saveFavoriteDestination(slotType = slotType, label = label, destination = dest)
        return true
    }

    fun updateFavoriteEntrancePin(
        id: String,
        entranceLat: Double?,
        entranceLon: Double?,
        pinZoneStreetOverride: String? = null,
        updateStreetOverride: Boolean = false
    ) {
        scope.launch {
            favoritePinUpdateMutex.withLock {
                val updated = if (updateStreetOverride) {
                    favoriteDestinationsStore.updateEntrancePinAndStreetOverride(
                        id = id,
                        entranceLat = entranceLat,
                        entranceLon = entranceLon,
                        pinZoneStreetOverride = pinZoneStreetOverride
                    )
                } else {
                    favoriteDestinationsStore.updateEntrancePin(
                        id = id,
                        entranceLat = entranceLat,
                        entranceLon = entranceLon,
                        pinZoneStreetOverride = null,
                        preserveExistingStreetOverride = true
                    )
                }
                val target = updated.firstOrNull { it.id == id }
                if (target != null) {
                    val streetSuffix = target.cleanPinZoneStreetOverride?.let { " | street='$it'" }.orEmpty()
                    if (target.hasEntrancePin) {
                        RadarAppState.appendLog(
                            "FAVORITES",
                            "Set Entrance Pin for ${target.label}: ${String.format(java.util.Locale.US, "%.5f, %.5f", target.entranceLat, target.entranceLon)}$streetSuffix"
                        )
                    } else if (updateStreetOverride && target.cleanPinZoneStreetOverride != null) {
                        RadarAppState.appendLog(
                            "FAVORITES",
                            "Updated Pin Zone Street Override for ${target.label}: '${target.cleanPinZoneStreetOverride}'"
                        )
                    } else {
                        RadarAppState.appendLog("FAVORITES", "Cleared Entrance Pin for ${target.label}$streetSuffix")
                    }
                }
            }
            refreshFavoriteEtas(force = true)
        }
    }

    fun updateFavoritePinZoneStreetOverride(
        id: String,
        streetOverride: String?
    ) {
        scope.launch {
            favoritePinUpdateMutex.withLock {
                val current = RadarAppState.favoriteDestinations.value.firstOrNull { it.id == id }
                    ?: favoriteDestinations.value.firstOrNull { it.id == id }
                val updated = favoriteDestinationsStore.updateEntrancePinAndStreetOverride(
                    id = id,
                    entranceLat = current?.entranceLat,
                    entranceLon = current?.entranceLon,
                    pinZoneStreetOverride = streetOverride
                )
                val target = updated.firstOrNull { it.id == id }
                if (target != null) {
                    val clean = target.cleanPinZoneStreetOverride
                    if (clean != null) {
                        RadarAppState.appendLog(
                            "FAVORITES",
                            "Set Pin Zone Street Override for ${target.label}: '$clean'"
                        )
                    } else {
                        RadarAppState.appendLog(
                            "FAVORITES",
                            "Cleared Pin Zone Street Override for ${target.label}"
                        )
                    }
                }
            }
        }
    }

    fun resolvePinHereCoordinates(): LatLngPoint? {
        val live = RadarAppState.currentLocation.value
        if (live != null &&
            live.latitude.isFinite() &&
            live.longitude.isFinite() &&
            live.latitude in -90.0..90.0 &&
            live.longitude in -180.0..180.0 &&
            (live.latitude != 0.0 || live.longitude != 0.0)
        ) {
            return LatLngPoint(live.latitude, live.longitude)
        }
        val settings = RadarAppState.settings.value
        val persistedLat = settings.lastValidGpsLat
        val persistedLng = settings.lastValidGpsLng
        if (FavoriteDestinationsStore.isValidEntrancePin(persistedLat, persistedLng)) {
            return LatLngPoint(persistedLat!!, persistedLng!!)
        }
        return null
    }

    fun removeFavoriteDestination(id: String) {
        scope.launch {
            favoriteDestinationsStore.removeFavorite(id)
            RadarAppState.appendLog("FAVORITES", "Removed saved favorite destination")
        }
    }

    private fun sendDestinationToNavService(destination: RouteDestination) {
        if (RadarAppState.isSimulationLoopActive.value) return
        scope.launch { recentDestinationsStore.saveDestination(destination) }
        RadarAppState.sendDestinationToNavigation(application, destination)
        _predictions.value = emptyList()
        _searchQuery.value = destination.name
        _searchMessage.value = null
    }

    fun togglePoiCategory(category: PoiCategory) {
        val current = RadarAppState.settings.value
        val nextSet = if (category in current.enabledPoiCategories) {
            current.enabledPoiCategories - category
        } else {
            current.enabledPoiCategories + category
        }
        val updated = current.copy(enabledPoiCategories = nextSet)
        RadarAppState.updateSettings(updated)
        scope.launch { settingsStore.saveSettings(updated) }
        if (nextSet.isEmpty()) {
            RadarAppState.updateRoutePois(emptyList())
        } else if (!RadarAppState.serviceRunning.value) {
            val loc = RadarAppState.currentLocation.value ?: return
            val pts = RadarAppState.routePoints.value
            scope.launch(Dispatchers.IO) {
                val pois = if (pts.size >= 2) {
                    TomTomPoiRepository.fetchPoisAlongRoute(pts, loc, nextSet)
                } else {
                    TomTomPoiRepository.fetchNearbyPois(loc, nextSet)
                }
                if (RadarAppState.settings.value.enabledPoiCategories == nextSet) {
                    RadarAppState.updateRoutePois(pois)
                }
            }
        }
    }

    fun toggleAvoidTolls() {
        val updated = RadarAppState.settings.value.copy(avoidTolls = !RadarAppState.settings.value.avoidTolls)
        RadarAppState.updateSettings(updated)
        scope.launch { settingsStore.saveSettings(updated) }
        NavigatorHolder.recalculateForRoutePreferences()
        refreshFavoriteEtas(force = true)
    }

    fun toggleAvoidHighways() {
        val updated = RadarAppState.settings.value.copy(avoidHighways = !RadarAppState.settings.value.avoidHighways)
        RadarAppState.updateSettings(updated)
        scope.launch { settingsStore.saveSettings(updated) }
        NavigatorHolder.recalculateForRoutePreferences()
        refreshFavoriteEtas(force = true)
    }

    fun refreshFavoriteEtas(force: Boolean = false) {
        if (RadarAppState.serviceRunning.value) {
            RadarAppState.requestRefreshFavoriteEtas(force)
            return
        }
        val loc = RadarAppState.currentLocation.value ?: return
        val favs = favoriteDestinations.value
        if (favs.isEmpty()) {
            RadarAppState.updateFavoriteEtas(emptyMap())
            return
        }
        val currentSettings = RadarAppState.settings.value
        scope.launch(Dispatchers.IO) {
            val etas = TomTomTrafficAndRoadRepository.fetchFavoriteEtas(
                origin = LatLngPoint(loc.latitude, loc.longitude),
                favorites = favs,
                avoidTolls = currentSettings.avoidTolls,
                avoidHighways = currentSettings.avoidHighways
            )
            if (etas.isNotEmpty()) {
                RadarAppState.updateFavoriteEtas(etas)
            }
        }
    }

    fun enrichSelectedEvPoiAvailability(poi: RoutePoi) {
        if (poi.category != PoiCategory.EV_CHARGING) return
        val availId = poi.chargingAvailabilityId?.takeIf { it.isNotBlank() } ?: return
        if (poi.evAvailability != null) return
        scope.launch(Dispatchers.IO) {
            val availability = TomTomPoiRepository.fetchEvChargingAvailability(availId) ?: return@launch
            RadarAppState.updatePoiEvAvailability(poi.id, availability)
        }
    }
}
