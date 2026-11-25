package com.example.auto

import android.Manifest
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.service.DestinationSuggestion
import com.example.service.PlacesAutocompleteRepository
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Android Auto SearchTemplate screen backed by TomTom Search v2 geocoding,
 * TomTom Matrix Routing v2 live traffic ETAs on Home/Work/Favorite speed dials,
 * Recent Destinations, and hands-free voice dictation.
 */
class DestinationSearchScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val placesRepo = PlacesAutocompleteRepository(carContext)

    private var currentQuery: String = ""
    private var suggestions: List<DestinationSuggestion> = emptyList()
    private var favoriteDestinations: List<FavoriteDestination> = RadarAppState.favoriteDestinations.value
    private var favoriteEtas: Map<String, FavoriteEtaSummary> = RadarAppState.favoriteEtas.value
    private var recentDestinations: List<RouteDestination> = RadarAppState.recentDestinations.value
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value
    private var statusMessage: String = "Type when parked or tap Voice to speak a destination"
    private var isLoading: Boolean = false
    private var searchDebounceJob: Job? = null
    private var searchRequestSeq: Long = 0L
    private var initialDestPlaceId: String? = RadarAppState.activeDestination.value?.placeId

    init {
        placesRepo.startNewSession()
        RadarAppState.requestRefreshFavoriteEtas(force = false)

        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                searchDebounceJob?.cancel()
                screenScope.cancel()
            }
        })

        RadarAppState.favoriteDestinationsLiveData.observe(this) { favs ->
            favoriteDestinations = favs
            if (currentQuery.trim().length < 2) {
                invalidate()
            }
        }

        RadarAppState.favoriteEtasLiveData.observe(this) { etas ->
            favoriteEtas = etas
            if (currentQuery.trim().length < 2) {
                invalidate()
            }
        }

        RadarAppState.recentDestinationsLiveData.observe(this) { recents ->
            recentDestinations = recents
            if (currentQuery.trim().length < 2) {
                invalidate()
            }
        }

        RadarAppState.voiceStateLiveData.observe(this) { state ->
            voiceState = state
            when (state) {
                is VoiceListeningState.Listening -> {
                    statusMessage = if (state.partialTranscript.isBlank()) {
                        "Listening... Say an address or place name"
                    } else {
                        "Heard: \"${state.partialTranscript}\""
                    }
                    invalidate()
                }
                is VoiceListeningState.Executed -> {
                    val activeDest = RadarAppState.activeDestination.value
                    val activeId = activeDest?.placeId
                    if (activeDest != null && activeId != initialDestPlaceId) {
                        RadarAppState.openRouteOverviewPreview(carContext, activeDest)
                        runCatching {
                            if (screenManager.stackSize > 1) {
                                screenManager.pop()
                            }
                        }
                    } else {
                        invalidate()
                    }
                }
                else -> invalidate()
            }
        }
    }

    private fun triggerVoiceDestinationSearch() {
        if (voiceState is VoiceListeningState.Listening) {
            RadarAppState.stopVoiceRecognition()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            RadarAppState.startVoiceRecognition()
            CarToast.makeText(carContext, "Say 'Navigate to ...'", CarToast.LENGTH_SHORT).show()
        } else {
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { approved, _ ->
                if (approved.contains(Manifest.permission.RECORD_AUDIO)) {
                    RadarAppState.startVoiceRecognition()
                } else {
                    CarToast.makeText(
                        carContext,
                        "Grant Microphone permission for voice destination entry",
                        CarToast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    companion object {
        private const val MAX_AUTO_LIST_ITEMS = 6
        private const val MIN_AUTO_LIST_ITEMS = 2

        /**
         * Queries Android Auto's [ConstraintManager] for the active head-unit list row limit
         * and clamps safely to `2..6` so templates never violate CarUxRestrictions row caps.
         */
        internal fun resolveListRowLimit(carContext: CarContext): Int {
            val hostLimit = runCatching {
                carContext.getCarService(ConstraintManager::class.java)
                    .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
            }.getOrNull()
            return if (hostLimit != null && hostLimit > 0) {
                hostLimit.coerceIn(MIN_AUTO_LIST_ITEMS, MAX_AUTO_LIST_ITEMS)
            } else {
                MAX_AUTO_LIST_ITEMS
            }
        }

        /**
         * Checks whether keyboard text entry is restricted by driving motion / CarUxRestrictions
         * (parked = keyboard enabled; driving > 5 mph = keep keyboard collapsed & highlight Voice).
         */
        internal fun isKeyboardRestrictedNow(speedMph: Double = RadarAppState.currentSpeedMph.value): Boolean {
            val hwMps = RadarAppState.carHardwareSpeedMps.value
            val effectiveMph = if (hwMps != null && hwMps.isFinite() && hwMps >= 0.0) {
                hwMps * 2.23693629
            } else {
                speedMph
            }
            return effectiveMph > RouteOverviewAutoStartController.MOTION_THRESHOLD_MPH
        }

        internal fun buildSearchTemplate(
            context: android.content.Context,
            currentQuery: String,
            isLoading: Boolean,
            isListening: Boolean,
            statusMessage: String,
            recentDestinations: List<RouteDestination>,
            suggestions: List<DestinationSuggestion>,
            onVoiceClick: () -> Unit,
            onSearchTextChanged: (String) -> Unit,
            onSearchSubmitted: (String) -> Unit,
            onRecentClick: (RouteDestination) -> Unit,
            onSuggestionClick: (DestinationSuggestion) -> Unit,
            favoriteDestinations: List<FavoriteDestination> = emptyList(),
            onFavoriteClick: (FavoriteDestination) -> Unit = { onRecentClick(it.destination) },
            favoriteEtas: Map<String, FavoriteEtaSummary> = emptyMap(),
            maxListItems: Int = MAX_AUTO_LIST_ITEMS,
            isKeyboardRestricted: Boolean = false
        ): SearchTemplate {
            val safeMaxRows = maxListItems.coerceIn(MIN_AUTO_LIST_ITEMS, MAX_AUTO_LIST_ITEMS)
            val micIcon = CarIcon.Builder(
                IconCompat.createWithResource(
                    context,
                    if (isListening) R.drawable.ic_voice_mic_active else R.drawable.ic_voice_mic
                )
            ).build()

            val actionStrip = ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setTitle(if (isListening) "Listening" else "Voice")
                        .setIcon(micIcon)
                        .setOnClickListener { onVoiceClick() }
                        .build()
                )
                .build()

            val searchHint = if (isKeyboardRestricted) {
                "Driving • Tap Voice or pick Favorite / Recent"
            } else {
                "Type when parked or tap Voice to speak"
            }

            val builder = SearchTemplate.Builder(
                object : SearchTemplate.SearchCallback {
                    override fun onSearchTextChanged(searchText: String) {
                        onSearchTextChanged(searchText)
                    }

                    override fun onSearchSubmitted(searchText: String) {
                        onSearchSubmitted(searchText)
                    }
                }
            )
                .setHeaderAction(Action.BACK)
                .setActionStrip(actionStrip)
                .setSearchHint(searchHint)
                .setShowKeyboardByDefault(!isKeyboardRestricted)
                .setLoading(isLoading)

            // Car App Library throws IllegalStateException if setItemList() is called while isLoading == true.
            if (!isLoading) {
                val listBuilder = ItemList.Builder()
                val showingSpeedDials = currentQuery.trim().length < 2

                if (showingSpeedDials) {
                    var addedCount = 0
                    val favoritePlaceIds = favoriteDestinations
                        .mapNotNull { it.destination.placeId.takeIf { pid -> pid.isNotBlank() } }
                        .toSet()

                    favoriteDestinations.take(safeMaxRows).forEach { fav ->
                        val eta = favoriteEtas[fav.id]
                        val baseTitle = when (fav.slotType) {
                            FavoriteSlotType.HOME -> "Home"
                            FavoriteSlotType.WORK -> "Work"
                            FavoriteSlotType.CUSTOM -> "★ ${fav.label.ifBlank { fav.destination.name }}"
                        }
                        val titleWithEta = if (eta != null) {
                            "$baseTitle • ${eta.formattedDuration()}"
                        } else {
                            baseTitle
                        }
                        val addrText = fav.destination.address.trim()
                            .ifBlank { fav.destination.name.trim() }
                            .ifBlank { "Tap for 1-tap guidance" }
                        val delayPrefix = eta?.formattedDelayTag()?.let { "$it • " }.orEmpty()
                        val sub = when (fav.slotType) {
                            FavoriteSlotType.HOME, FavoriteSlotType.WORK -> "$delayPrefix$addrText"
                            FavoriteSlotType.CUSTOM -> "${delayPrefix}Favorite • $addrText"
                        }
                        listBuilder.addItem(
                            Row.Builder()
                                .setTitle(titleWithEta)
                                .addText(sub)
                                .setOnClickListener { onFavoriteClick(fav) }
                                .build()
                        )
                        addedCount++
                    }

                    val remainingSlots = (safeMaxRows - addedCount).coerceAtLeast(0)
                    if (remainingSlots > 0) {
                        recentDestinations
                            .filterNot { rec ->
                                (rec.placeId.isNotBlank() && rec.placeId in favoritePlaceIds) ||
                                    favoriteDestinations.any { fav ->
                                        kotlin.math.abs(fav.destination.lat - rec.lat) < 0.0005 &&
                                            kotlin.math.abs(fav.destination.lng - rec.lng) < 0.0005
                                    }
                            }
                            .take(remainingSlots)
                            .forEach { dest ->
                                val title = dest.name.trim().ifBlank { "Saved Destination" }
                                val detail = dest.address.trim().ifBlank { "Recent destination" }
                                listBuilder.addItem(
                                    Row.Builder()
                                        .setTitle(title)
                                        .addText("Recent • $detail")
                                        .setOnClickListener { onRecentClick(dest) }
                                        .build()
                                )
                                addedCount++
                            }
                    }

                    if (addedCount == 0) {
                        listBuilder.setNoItemsMessage(statusMessage.ifBlank { "Type or dictate a destination" })
                    }
                } else if (suggestions.isEmpty()) {
                    listBuilder.setNoItemsMessage(statusMessage.ifBlank { "No matching places found" })
                } else {
                    suggestions.take(safeMaxRows).forEach { suggestion ->
                        val title = suggestion.primaryText.trim().ifBlank { "Destination" }
                        val secondary = suggestion.formattedSecondaryLine().trim().ifBlank { "Tap to preview routes" }
                        listBuilder.addItem(
                            Row.Builder()
                                .setTitle(title)
                                .addText(secondary)
                                .setOnClickListener { onSuggestionClick(suggestion) }
                                .build()
                        )
                    }
                }
                builder.setItemList(listBuilder.build())
            }

            return builder.build()
        }
    }

    override fun onGetTemplate(): Template {
        return buildSearchTemplate(
            context = carContext,
            currentQuery = currentQuery,
            isLoading = isLoading,
            isListening = voiceState is VoiceListeningState.Listening,
            statusMessage = statusMessage,
            recentDestinations = recentDestinations,
            suggestions = suggestions,
            onVoiceClick = { triggerVoiceDestinationSearch() },
            onSearchTextChanged = { handleSearchTextChanged(it) },
            onSearchSubmitted = { handleSearchSubmitted(it) },
            onRecentClick = { openRouteOverviewAndClose(it) },
            onSuggestionClick = { selectSuggestion(it) },
            favoriteDestinations = favoriteDestinations,
            onFavoriteClick = { openRouteOverviewAndClose(it.destination) },
            favoriteEtas = favoriteEtas,
            maxListItems = resolveListRowLimit(carContext),
            isKeyboardRestricted = isKeyboardRestrictedNow()
        )
    }

    private fun handleSearchTextChanged(searchText: String) {
        currentQuery = searchText
        searchDebounceJob?.cancel()
        val reqSeq = ++searchRequestSeq

        val trimmed = searchText.trim()
        if (trimmed.length < 2) {
            suggestions = emptyList()
            isLoading = false
            statusMessage = "Type when parked or tap Voice to speak a destination"
            invalidate()
            return
        }

        searchDebounceJob = screenScope.launch {
            delay(320L)
            executeAutocompleteQuery(trimmed, reqSeq)
        }
    }

    private fun handleSearchSubmitted(searchText: String) {
        currentQuery = searchText
        searchDebounceJob?.cancel()
        val reqSeq = ++searchRequestSeq
        val trimmed = searchText.trim()
        if (trimmed.length >= 2) {
            searchDebounceJob = screenScope.launch {
                executeAutocompleteQuery(trimmed, reqSeq)
            }
        }
    }

    private suspend fun executeAutocompleteQuery(query: String, requestSeq: Long) {
        if (requestSeq != searchRequestSeq) return
        isLoading = true
        invalidate()

        placesRepo.findAutocompleteSuggestions(
            query = query,
            originLocation = RadarAppState.currentLocation.value
        ).onSuccess { results ->
            if (requestSeq != searchRequestSeq) return@onSuccess
            isLoading = false
            suggestions = results
            if (results.isEmpty()) {
                statusMessage = "No matching places found for \"$query\""
            }
            invalidate()
        }.onFailure { err ->
            if (requestSeq != searchRequestSeq) return@onFailure
            isLoading = false
            suggestions = emptyList()
            statusMessage = err.localizedMessage ?: "Places lookup failed"
            invalidate()
        }
    }

    private fun selectSuggestion(suggestion: DestinationSuggestion) {
        searchDebounceJob?.cancel()
        val selectionSeq = ++searchRequestSeq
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
                if (selectionSeq != searchRequestSeq) return@onSuccess
                isLoading = false
                if (suggestion.isEvChargingStation) {
                    screenManager.push(
                        CarEvChargerDetailScreen.fromDestination(
                            carContext = carContext,
                            destination = dest,
                            distanceMeters = suggestion.distanceMeters
                        )
                    )
                } else {
                    openRouteOverviewAndClose(dest)
                }
            }.onFailure { err ->
                if (selectionSeq != searchRequestSeq) return@onFailure
                isLoading = false
                val msg = err.localizedMessage ?: "Unable to resolve destination"
                statusMessage = msg
                CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                invalidate()
            }
        }
    }

    private fun openRouteOverviewAndClose(destination: RouteDestination) {
        RadarAppState.openRouteOverviewPreview(carContext, destination)
        CarToast.makeText(
            carContext,
            "Previewing routes to ${destination.name.ifBlank { "Destination" }}",
            CarToast.LENGTH_SHORT
        ).show()
        runCatching {
            if (screenManager.stackSize > 1) {
                screenManager.pop()
            }
        }
    }
}
