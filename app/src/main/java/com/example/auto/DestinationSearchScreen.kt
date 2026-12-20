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
import com.example.service.AddressDisplayFormatter
import com.example.service.DestinationSuggestion
import com.example.service.PlacesAutocompleteRepository
import com.example.service.RadarForegroundService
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
 *
 * Keyboard Stability Guarantees (Stationary Typing):
 * - Suppresses `invalidate()` and `setLoading(true)` while typing fewer than 3 characters so
 *   Android Auto / SYNC 4A never dismisses the IME keyboard or resets input focus.
 * - Debounces live autocomplete queries by 350ms once 3+ characters are typed and updates the
 *   `ItemList` silently (`isLoading = false`) so continuous street-number & address entry works.
 * - Suppresses background LiveData refreshes (Favorite ETAs, Recents, idle Voice updates) while
 *   actively typing so asynchronous network responses cannot collapse the open keyboard.
 */
class DestinationSearchScreen(carContext: CarContext) : Screen(carContext) {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val placesRepo = PlacesAutocompleteRepository(carContext)
    private val typingGuard = SearchTypingSessionGuard()

    private var currentQuery: String = ""
    private var suggestions: List<DestinationSuggestion> = emptyList()
    private var favoriteDestinations: List<FavoriteDestination> = RadarAppState.favoriteDestinations.value
    private var favoriteEtas: Map<String, FavoriteEtaSummary> = RadarAppState.favoriteEtas.value
    private var recentDestinations: List<RouteDestination> = RadarAppState.recentDestinations.value
    private var voiceState: VoiceListeningState = RadarAppState.voiceState.value
    private var statusMessage: String = DEFAULT_STATUS_MESSAGE
    private var isLoading: Boolean = false
    private var searchDebounceJob: Job? = null
    private var searchRequestSeq: Long = 0L
    private var selectionRequestSeq: Long = 0L
    private var activeSelectionSeq: Long = 0L
    private var initialDestPlaceId: String? = RadarAppState.activeDestination.value?.placeId
    private var latchedKeyboardRestricted: Boolean = isKeyboardRestrictedNow()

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
            val changed = favs != favoriteDestinations
            favoriteDestinations = favs
            if (changed && activeSelectionSeq == 0L && typingGuard.shouldAllowBackgroundInvalidation()) {
                invalidate()
            }
        }

        RadarAppState.favoriteEtasLiveData.observe(this) { etas ->
            val changed = etas != favoriteEtas
            favoriteEtas = etas
            if (changed && activeSelectionSeq == 0L && typingGuard.shouldAllowBackgroundInvalidation()) {
                invalidate()
            }
        }

        RadarAppState.recentDestinationsLiveData.observe(this) { recents ->
            val changed = recents != recentDestinations
            recentDestinations = recents
            if (changed && activeSelectionSeq == 0L && typingGuard.shouldAllowBackgroundInvalidation()) {
                invalidate()
            }
        }

        RadarAppState.voiceStateLiveData.observe(this) { state ->
            val prevState = voiceState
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
                                screenManager.popToRoot()
                            }
                        }
                    } else if (activeSelectionSeq == 0L && typingGuard.shouldAllowBackgroundInvalidation()) {
                        invalidate()
                    }
                }
                else -> {
                    // Never dismiss the stationary IME keyboard on redundant Idle voice callbacks
                    if (prevState != state && activeSelectionSeq == 0L && typingGuard.shouldAllowBackgroundInvalidation()) {
                        invalidate()
                    }
                }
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
            if (!RadarAppState.serviceRunning.value) {
                runCatching { RadarForegroundService.start(carContext.applicationContext) }
            }
            RadarAppState.startVoiceRecognition()
            CarToast.makeText(carContext, "Say 'Mute', 'Lockout', or 'Navigate to ...'", CarToast.LENGTH_SHORT).show()
        } else {
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { approved, _ ->
                if (approved.contains(Manifest.permission.RECORD_AUDIO)) {
                    if (!RadarAppState.serviceRunning.value) {
                        runCatching { RadarForegroundService.start(carContext.applicationContext) }
                    }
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
        internal const val MIN_LIVE_AUTOCOMPLETE_CHARS = 3
        internal const val MIN_SUBMIT_QUERY_CHARS = 2
        internal const val AUTOCOMPLETE_DEBOUNCE_MS = 350L
        private const val DEFAULT_STATUS_MESSAGE = "Type when parked or tap Voice to speak a destination"

        internal data class TextChangeDecision(
            val trimmedQuery: String,
            val shouldScheduleAutocomplete: Boolean,
            val debounceDelayMs: Long,
            val shouldInvalidateNow: Boolean,
            val shouldClearSuggestions: Boolean,
            val shouldShowLoadingSpinner: Boolean = false
        )

        /**
         * Pure state-machine guard governing Android Auto `SearchTemplate` invalidations during
         * stationary keyboard entry so typing 1–2 characters or receiving background LiveData
         * emissions never dismisses the IME keyboard or drops input focus.
         */
        internal class SearchTypingSessionGuard {
            var currentQuery: String = ""
                private set
            var isActivelyTyping: Boolean = false
                private set
            var hasDisplayedSearchResults: Boolean = false
                private set
            private var lastResultsSignature: Int? = null

            fun onSearchTextChanged(searchText: String): TextChangeDecision {
                currentQuery = searchText
                val trimmed = searchText.trim()
                isActivelyTyping = trimmed.isNotEmpty()

                if (trimmed.length < MIN_LIVE_AUTOCOMPLETE_CHARS) {
                    val shouldRestoreSpeedDials = trimmed.isEmpty() && hasDisplayedSearchResults
                    if (shouldRestoreSpeedDials) {
                        hasDisplayedSearchResults = false
                        lastResultsSignature = null
                    }
                    return TextChangeDecision(
                        trimmedQuery = trimmed,
                        shouldScheduleAutocomplete = false,
                        debounceDelayMs = 0L,
                        shouldInvalidateNow = shouldRestoreSpeedDials,
                        shouldClearSuggestions = true,
                        shouldShowLoadingSpinner = false
                    )
                }

                return TextChangeDecision(
                    trimmedQuery = trimmed,
                    shouldScheduleAutocomplete = true,
                    debounceDelayMs = AUTOCOMPLETE_DEBOUNCE_MS,
                    shouldInvalidateNow = false,
                    shouldClearSuggestions = false,
                    shouldShowLoadingSpinner = false
                )
            }

            fun onSearchSubmitted(searchText: String): Boolean {
                currentQuery = searchText
                val trimmed = searchText.trim()
                isActivelyTyping = false
                return trimmed.length >= MIN_SUBMIT_QUERY_CHARS
            }

            /**
             * Evaluates whether silent autocomplete results actually changed visible list rows
             * and should trigger a non-loading `invalidate()` (`isLoading = false`).
             */
            fun onAutocompleteResults(
                results: List<DestinationSuggestion>,
                statusMessage: String
            ): Boolean {
                val sig = computeResultsSignature(results, statusMessage)
                hasDisplayedSearchResults = true
                if (sig == lastResultsSignature) {
                    return false
                }
                lastResultsSignature = sig
                return true
            }

            fun shouldAllowBackgroundInvalidation(): Boolean {
                return !isActivelyTyping && currentQuery.trim().isEmpty()
            }

            private fun computeResultsSignature(
                results: List<DestinationSuggestion>,
                statusMessage: String
            ): Int {
                var h = results.size
                results.forEach { s ->
                    h = 31 * h + s.placeId.hashCode()
                    h = 31 * h + s.primaryText.hashCode()
                    h = 31 * h + s.secondaryText.hashCode()
                    h = 31 * h + (s.distanceMeters ?: -1)
                }
                if (results.isEmpty()) {
                    h = 31 * h + statusMessage.hashCode()
                }
                return h
            }
        }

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

        /**
         * Resolves the routing [RouteDestination] for a saved [FavoriteDestination], routing to
         * `(entranceLat, entranceLon)` whenever an Entrance Pin is configured while keeping the
         * Favorite display title/subtitle intact.
         */
        fun resolveFavoriteRoutingDestination(favorite: FavoriteDestination): RouteDestination =
            favorite.toRoutingDestination()

        /**
         * Returns `true` when [candidate] matches [favorite] by `placeId`, rooftop coordinate,
         * or Entrance Pin coordinate (when [FavoriteDestination.hasEntrancePin] is true).
         */
        fun matchesFavoriteDestination(
            candidate: RouteDestination,
            favorite: FavoriteDestination
        ): Boolean = StartupDestinationChipSelector.isSameDestinationAsFavorite(candidate, favorite)

        /**
         * Returns `true` when `(currentLat, currentLng)` is within [radiusMeters] of EITHER
         * [favorite]'s rooftop coordinate OR its Entrance Pin coordinate (when present).
         */
        fun isAtFavoriteDestination(
            currentLat: Double?,
            currentLng: Double?,
            favorite: FavoriteDestination,
            radiusMeters: Double = StartupDestinationChipSelector.GEOFENCE_SUPPRESSION_RADIUS_METERS
        ): Boolean = StartupDestinationChipSelector.isWithinFavoriteGeofence(
            currentLat = currentLat,
            currentLng = currentLng,
            favorite = favorite,
            radiusMeters = radiusMeters
        )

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
            onFavoriteClick: (FavoriteDestination) -> Unit = {
                onRecentClick(resolveFavoriteRoutingDestination(it))
            },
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
                val showingSpeedDials = currentQuery.trim().length < MIN_LIVE_AUTOCOMPLETE_CHARS &&
                    suggestions.isEmpty()

                if (showingSpeedDials) {
                    var addedCount = 0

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
                        val addrText = AddressDisplayFormatter.normalizeFreeformString(
                            fav.destination.address.trim()
                                .ifBlank { fav.destination.name.trim() }
                        ).ifBlank { "Tap for 1-tap guidance" }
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
                                favoriteDestinations.any { fav ->
                                    matchesFavoriteDestination(rec, fav)
                                }
                            }
                            .take(remainingSlots)
                            .forEach { dest ->
                                val title = AddressDisplayFormatter.normalizeFreeformString(
                                    dest.name.trim()
                                ).ifBlank { "Saved Destination" }
                                val detail = AddressDisplayFormatter.normalizeFreeformString(
                                    dest.address.trim()
                                ).ifBlank { "Recent destination" }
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
                        val title = AddressDisplayFormatter.normalizeFreeformString(
                            suggestion.primaryText.trim()
                        ).ifBlank { "Destination" }
                        val secondary = AddressDisplayFormatter.normalizeFreeformString(
                            suggestion.formattedSecondaryLine().trim()
                        ).ifBlank { "Tap to preview routes" }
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
        // Only update the keyboard motion restriction when NOT actively typing so minor parked GPS
        // jitter can never toggle setShowKeyboardByDefault and dismiss the IME mid-entry.
        if (!typingGuard.isActivelyTyping) {
            latchedKeyboardRestricted = isKeyboardRestrictedNow()
        }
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
            onFavoriteClick = { openRouteOverviewAndClose(resolveFavoriteRoutingDestination(it)) },
            favoriteEtas = favoriteEtas,
            maxListItems = resolveListRowLimit(carContext),
            isKeyboardRestricted = latchedKeyboardRestricted
        )
    }

    private fun handleSearchTextChanged(searchText: String) {
        if (activeSelectionSeq != 0L) return
        currentQuery = searchText
        searchDebounceJob?.cancel()
        val reqSeq = ++searchRequestSeq

        val decision = typingGuard.onSearchTextChanged(searchText)
        if (decision.shouldClearSuggestions) {
            suggestions = emptyList()
            isLoading = false
            statusMessage = DEFAULT_STATUS_MESSAGE
        }
        if (decision.shouldInvalidateNow) {
            invalidate()
        }
        if (!decision.shouldScheduleAutocomplete) {
            return
        }

        // Silent 350ms debounced autocomplete after 3+ chars: NEVER toggle isLoading=true
        // during live typing so Android Auto keeps the IME keyboard open and focused.
        searchDebounceJob = screenScope.launch {
            delay(decision.debounceDelayMs)
            executeAutocompleteQuery(
                query = decision.trimmedQuery,
                requestSeq = reqSeq,
                showLoadingSpinner = false
            )
        }
    }

    private fun handleSearchSubmitted(searchText: String) {
        if (activeSelectionSeq != 0L) return
        currentQuery = searchText
        searchDebounceJob?.cancel()
        val reqSeq = ++searchRequestSeq
        if (typingGuard.onSearchSubmitted(searchText)) {
            val trimmed = searchText.trim()
            searchDebounceJob = screenScope.launch {
                executeAutocompleteQuery(
                    query = trimmed,
                    requestSeq = reqSeq,
                    showLoadingSpinner = false
                )
            }
        }
    }

    private suspend fun executeAutocompleteQuery(
        query: String,
        requestSeq: Long,
        showLoadingSpinner: Boolean = false
    ) {
        if (requestSeq != searchRequestSeq || activeSelectionSeq != 0L) return
        if (showLoadingSpinner) {
            isLoading = true
            invalidate()
        }

        placesRepo.findAutocompleteSuggestions(
            query = query,
            originLocation = RadarAppState.currentLocation.value
        ).onSuccess { results ->
            if (requestSeq != searchRequestSeq || activeSelectionSeq != 0L) return@onSuccess
            isLoading = false
            suggestions = results
            statusMessage = if (results.isEmpty()) {
                "No matching places found for \"$query\""
            } else {
                DEFAULT_STATUS_MESSAGE
            }
            if (typingGuard.onAutocompleteResults(results, statusMessage) || showLoadingSpinner) {
                invalidate()
            }
        }.onFailure { err ->
            if (requestSeq != searchRequestSeq || activeSelectionSeq != 0L) return@onFailure
            isLoading = false
            suggestions = emptyList()
            statusMessage = err.localizedMessage ?: "Places lookup failed"
            if (typingGuard.onAutocompleteResults(emptyList(), statusMessage) || showLoadingSpinner) {
                invalidate()
            }
        }
    }

    private fun selectSuggestion(suggestion: DestinationSuggestion) {
        if (RadarAppState.isSimulationLoopActive.value) {
            CarToast.makeText(
                carContext,
                "Route search locked during simulation loop",
                CarToast.LENGTH_SHORT
            ).show()
            return
        }
        searchDebounceJob?.cancel()
        searchRequestSeq++
        val selectionSeq = ++selectionRequestSeq
        activeSelectionSeq = selectionSeq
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
                if (selectionSeq != activeSelectionSeq) return@onSuccess
                activeSelectionSeq = 0L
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
                if (selectionSeq != activeSelectionSeq) return@onFailure
                activeSelectionSeq = 0L
                isLoading = false
                val msg = err.localizedMessage ?: "Unable to resolve destination"
                statusMessage = msg
                CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                invalidate()
            }
        }
    }

    private fun openRouteOverviewAndClose(destination: RouteDestination) {
        if (RadarAppState.isSimulationLoopActive.value) {
            CarToast.makeText(
                carContext,
                "Route search locked during simulation loop",
                CarToast.LENGTH_SHORT
            ).show()
            return
        }
        RadarAppState.openRouteOverviewPreview(carContext, destination)
        CarToast.makeText(
            carContext,
            "Previewing routes to ${destination.name.ifBlank { "Destination" }}",
            CarToast.LENGTH_SHORT
        ).show()
        runCatching {
            if (screenManager.stackSize > 1) {
                screenManager.popToRoot()
            }
        }
    }
}
