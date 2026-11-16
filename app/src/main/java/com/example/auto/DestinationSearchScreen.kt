package com.example.auto

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.service.DestinationSuggestion
import com.example.service.PlacesAutocompleteRepository
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android Auto SearchTemplate screen backed by zero-API-key OpenStreetMap (Photon + Nominatim)
 * geocoding, location biasing, debounced search, and Recent Destinations fallback.
 */
class DestinationSearchScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val placesRepo = PlacesAutocompleteRepository(carContext)

    private var currentQuery: String = ""
    private var suggestions: List<DestinationSuggestion> = emptyList()
    private var recentDestinations: List<RouteDestination> = RadarAppState.recentDestinations.value
    private var statusMessage: String = "Speak or type a destination"
    private var isLoading: Boolean = false
    private var searchDebounceJob: Job? = null

    init {
        placesRepo.startNewSession()

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchDebounceJob?.cancel()
                screenScope.cancel()
            }
        })

        RadarAppState.recentDestinationsLiveData.observe(this) { recents ->
            recentDestinations = recents
            if (currentQuery.trim().length < 2) {
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
        val showingRecents = currentQuery.trim().length < 2

        if (showingRecents) {
            if (recentDestinations.isEmpty()) {
                listBuilder.setNoItemsMessage(statusMessage)
            } else {
                recentDestinations.take(6).forEach { dest ->
                    val detail = dest.address.ifBlank { "Recent destination" }
                    listBuilder.addItem(
                        Row.Builder()
                            .setTitle(dest.name)
                            .addText("Recent • $detail")
                            .setOnClickListener {
                                sendDestinationAndClose(dest)
                            }
                            .build()
                    )
                }
            }
        } else if (suggestions.isEmpty()) {
            listBuilder.setNoItemsMessage(statusMessage)
        } else {
            suggestions.take(6).forEach { suggestion ->
                val secondary = suggestion.formattedSecondaryLine().ifBlank { "Tap to start guidance" }
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(suggestion.primaryText)
                        .addText(secondary)
                        .setOnClickListener {
                            selectSuggestion(suggestion)
                        }
                        .build()
                )
            }
        }

        return SearchTemplate.Builder(
            object : SearchTemplate.SearchCallback {
                override fun onSearchTextChanged(searchText: String) {
                    handleSearchTextChanged(searchText)
                }

                override fun onSearchSubmitted(searchText: String) {
                    handleSearchSubmitted(searchText)
                }
            }
        )
            .setHeaderAction(Action.BACK)
            .setSearchHint("Search address, highway exit, or place")
            .setShowKeyboardByDefault(true)
            .setLoading(isLoading)
            .setItemList(listBuilder.build())
            .build()
    }

    private fun handleSearchTextChanged(searchText: String) {
        currentQuery = searchText
        searchDebounceJob?.cancel()

        val trimmed = searchText.trim()
        if (trimmed.length < 2) {
            suggestions = emptyList()
            isLoading = false
            statusMessage = "Speak or type a destination"
            invalidate()
            return
        }

        searchDebounceJob = screenScope.launch {
            delay(320L)
            executeAutocompleteQuery(trimmed)
        }
    }

    private fun handleSearchSubmitted(searchText: String) {
        currentQuery = searchText
        searchDebounceJob?.cancel()
        val trimmed = searchText.trim()
        if (trimmed.length >= 2) {
            searchDebounceJob = screenScope.launch {
                executeAutocompleteQuery(trimmed)
            }
        }
    }

    private suspend fun executeAutocompleteQuery(query: String) {
        isLoading = true
        invalidate()

        placesRepo.findAutocompleteSuggestions(
            query = query,
            originLocation = RadarAppState.currentLocation.value
        ).onSuccess { results ->
            isLoading = false
            suggestions = results
            if (results.isEmpty()) {
                statusMessage = "No matching places found for \"$query\""
            }
            invalidate()
        }.onFailure { err ->
            isLoading = false
            suggestions = emptyList()
            statusMessage = err.localizedMessage ?: "Places lookup failed"
            invalidate()
        }
    }

    private fun selectSuggestion(suggestion: DestinationSuggestion) {
        isLoading = true
        invalidate()

        screenScope.launch {
            placesRepo.resolvePlaceDestination(
                placeId = suggestion.placeId,
                fallbackName = suggestion.primaryText,
                fallbackAddress = suggestion.secondaryText,
                lat = suggestion.lat,
                lng = suggestion.lng
            ).onSuccess { dest ->
                isLoading = false
                sendDestinationAndClose(dest)
            }.onFailure { err ->
                isLoading = false
                val msg = err.localizedMessage ?: "Unable to resolve destination"
                statusMessage = msg
                CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                invalidate()
            }
        }
    }

    private fun sendDestinationAndClose(destination: RouteDestination) {
        RadarAppState.sendDestinationToNavigation(carContext, destination)
        CarToast.makeText(
            carContext,
            "Navigating to ${destination.name}",
            CarToast.LENGTH_SHORT
        ).show()
        screenManager.pop()
    }
}
