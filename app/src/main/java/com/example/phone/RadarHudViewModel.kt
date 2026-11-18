package com.example.phone

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.DriveThreatBrief
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.ChartTimeWindow
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.RadarFrequencyChartEngine
import com.example.heatmap.RadarFrequencySeries
import com.example.heatmap.SabreAlertHistoryStore
import com.example.lockout.LockoutEngine
import com.example.lockout.LockoutStore
import com.example.overlays.MapOverlaysRepository
import com.example.service.NavigatorHolder
import com.example.service.PlacesAutocompleteRepository
import com.example.service.RadarForegroundService
import com.example.service.UnidenThreatSummaryService
import com.example.state.AlertEncounter
import com.example.state.CrowdVoteType
import com.example.state.GeoLockoutRule
import com.example.state.HeatMapCluster
import com.example.state.HeatmapFilterMode
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RadarHudSettings
import com.example.state.RecentDestinationsStore
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.SettingsStore
import com.example.state.TripSummary
import com.example.trip.TripSummaryStore
import com.example.uniden.BlePacketLogger
import com.example.uniden.UnidenR8BleManager
import com.example.voice.VoiceCommandCoordinator
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

data class PermissionStatusSnapshot(
    val fineLocationGranted: Boolean,
    val bluetoothScanGranted: Boolean,
    val bluetoothConnectGranted: Boolean,
    val postNotificationsGranted: Boolean,
    val recordAudioGranted: Boolean
) {
    val allCoreGranted: Boolean
        get() = fineLocationGranted && bluetoothScanGranted && bluetoothConnectGranted &&
            postNotificationsGranted && recordAudioGranted

    val canStartForegroundService: Boolean
        get() = fineLocationGranted || (bluetoothScanGranted && bluetoothConnectGranted)
}

data class PlacePredictionItem(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val distanceText: String? = null,
    val lat: Double? = null,
    val lng: Double? = null
)

sealed interface AiBriefUiState {
    data object Idle : AiBriefUiState
    data object Loading : AiBriefUiState
    data class Success(val brief: DriveThreatBrief) : AiBriefUiState
    data class Error(val message: String) : AiBriefUiState
}

sealed interface CopilotUiState {
    data object Idle : CopilotUiState
    data object Loading : CopilotUiState
    data class Streaming(val text: String) : CopilotUiState
    data class Success(val text: String) : CopilotUiState
    data class Error(val message: String) : CopilotUiState
}

data class CopilotExchange(
    val id: Long = System.nanoTime(),
    val question: String,
    val answer: String,
    val isError: Boolean = false
)

private const val AI_TAG = "RadarHudAiVM"

class RadarHudViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsStore = SettingsStore(application)
    private val tripSummaryStore = TripSummaryStore(application)
    private val recentDestinationsStore = RecentDestinationsStore(application)
    private val encounterStore = AlertEncounterStore(application)
    private val sabreHistoryStore = SabreAlertHistoryStore(application)
    private val lockoutStore = LockoutStore(application)
    private val placesRepository = PlacesAutocompleteRepository(application)
    private val audioManager by lazy { AlertAudioManager(application) }
    private val fallbackVoiceCoordinator: VoiceCommandCoordinator by lazy {
        VoiceCommandCoordinator(application, viewModelScope, audioManager)
    }

    private var searchDebounceJob: Job? = null

    val serviceRunning = RadarAppState.serviceRunning
    val navSdkStatus = RadarAppState.navSdkStatus
    val navSdkMessage = RadarAppState.navSdkMessage
    val unidenConnectionState = RadarAppState.unidenConnectionState
    val activeRadarAlert = RadarAppState.activeRadarAlert
    val r8Muted = RadarAppState.r8Muted
    val pairedDevices = RadarAppState.pairedDevices
    val isScanningBle = RadarAppState.isScanningBle
    val scannedBleDevices = RadarAppState.scannedBleDevices
    val telemetryStats = RadarAppState.telemetryStats
    val sabreStatus = RadarAppState.sabreStatus
    val sabrePluginPackage = RadarAppState.sabrePluginPackage
    val sabreDiagnostic = RadarAppState.sabreDiagnostic
    val filteredSabreAlerts = RadarAppState.filteredSabreAlerts
    val rawSabreAlerts = RadarAppState.rawSabreAlerts
    val filterMode = RadarAppState.filterMode
    val currentSpeedMph = RadarAppState.currentSpeedMph
    val speedLimitMph = RadarAppState.speedLimitMph
    val currentLocation = RadarAppState.currentLocation
    val activeDestination = RadarAppState.activeDestination
    val navStepPreview = RadarAppState.navStepPreview
    val settings = RadarAppState.settings
    val activityLog = RadarAppState.activityLog
    val activeTrip = RadarAppState.activeTrip
    val carSessionActive = RadarAppState.carSessionActive
    val tripCompleted = RadarAppState.tripCompleted

    val tripHistory: StateFlow<List<TripSummary>> = tripSummaryStore.tripHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val recentDestinations: StateFlow<List<RouteDestination>> = recentDestinationsStore.recentDestinationsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val voiceState: StateFlow<VoiceListeningState> = RadarAppState.voiceState
    val recentR8Telemetry = RadarAppState.recentR8Telemetry
    val r8ThreatSummaryState = RadarAppState.r8ThreatSummaryState
    val routePoints = RadarAppState.routePoints
    val heatmapFilterMode = RadarAppState.heatmapFilterMode
    val visibleHeatmapBands = RadarAppState.visibleHeatmapBands
    val instantMuteUntilMs = RadarAppState.instantMuteUntilMs
    val activeBogeyCount = RadarAppState.activeBogeyCount
    val activeInstantOn = RadarAppState.activeInstantOn
    val activeAlertSuppressionReason = RadarAppState.activeAlertSuppressionReason
    val aircraftTargets = RadarAppState.aircraftTargets
    val upcomingHotspotWarning = RadarAppState.upcomingHotspotWarning
    val isTaggingEncounters = RadarAppState.isTaggingEncounters
    val lastR8CommandFeedback = RadarAppState.lastR8CommandFeedback
    val bleHexPackets = BlePacketLogger.entries
    val bleHexPaused = BlePacketLogger.isPaused
    val bleTotalPacketsCaptured = BlePacketLogger.totalPacketsCaptured

    val alertEncounters: StateFlow<List<AlertEncounter>> = encounterStore.encountersFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val filteredHeatmapEncounters: StateFlow<List<AlertEncounter>> =
        combine(alertEncounters, heatmapFilterMode, visibleHeatmapBands) { list, mode, bands ->
            HeatmapClusterEngine.filterEncounters(list, mode, bands)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val heatmapClusters: StateFlow<List<HeatMapCluster>> =
        filteredHeatmapEncounters
            .map { filtered -> HeatmapClusterEngine.buildClusters(filtered) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val sabreHistoricalAlerts: StateFlow<List<SabreHistoricalAlert>> = sabreHistoryStore.historyFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _sabreEnforcementOnly = MutableStateFlow(false)
    val sabreEnforcementOnly: StateFlow<Boolean> = _sabreEnforcementOnly.asStateFlow()

    val filteredSabreHistory: StateFlow<List<SabreHistoricalAlert>> =
        combine(sabreHistoricalAlerts, _sabreEnforcementOnly) { list, enforcementOnly ->
            HeatmapClusterEngine.filterSabreHistory(list, enforcementOnly)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val sabreHeatZones: StateFlow<List<SabreHeatZone>> =
        filteredSabreHistory
            .map { filtered -> HeatmapClusterEngine.buildSabreZones(filtered) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _chartTimeWindow = MutableStateFlow(ChartTimeWindow.LAST_24H)
    val chartTimeWindow: StateFlow<ChartTimeWindow> = _chartTimeWindow.asStateFlow()

    val radarFrequencySeries: StateFlow<RadarFrequencySeries> =
        combine(
            alertEncounters,
            recentR8Telemetry,
            _chartTimeWindow,
            visibleHeatmapBands
        ) { encounters, telemetry, window, bands ->
            RadarFrequencyChartEngine.buildSeries(
                encounters = encounters,
                recentTelemetry = telemetry,
                window = window,
                visibleBands = bands
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000L),
                RadarFrequencyChartEngine.buildSeries(emptyList(), emptyList(), ChartTimeWindow.LAST_24H)
            )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val instantMuteRemainingSec: StateFlow<Int> =
        instantMuteUntilMs.transformLatest { deadlineMs ->
            if (deadlineMs == null) {
                emit(0)
            } else {
                while (true) {
                    val remaining = RadarAppState.remainingInstantMuteSeconds()
                    emit(remaining)
                    if (remaining <= 0) {
                        RadarAppState.cancelInstantMute()
                        break
                    }
                    val msUntilNextSec = ((deadlineMs - System.currentTimeMillis()) % 1_000L)
                        .let { rem -> if (rem <= 20L) 250L else rem.coerceAtMost(500L) }
                    delay(msUntilNextSec)
                }
            }
        }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    val lockoutRules: StateFlow<List<GeoLockoutRule>> = lockoutStore.lockoutsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _permissions = MutableStateFlow(readPermissionsSnapshot())
    val permissions: StateFlow<PermissionStatusSnapshot> = _permissions.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _predictions = MutableStateFlow<List<PlacePredictionItem>>(emptyList())
    val predictions: StateFlow<List<PlacePredictionItem>> = _predictions.asStateFlow()

    private val _searchMessage = MutableStateFlow<String?>(null)
    val searchMessage: StateFlow<String?> = _searchMessage.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _aiBriefState = MutableStateFlow<AiBriefUiState>(AiBriefUiState.Idle)
    val aiBriefState: StateFlow<AiBriefUiState> = _aiBriefState.asStateFlow()

    private val _copilotState = MutableStateFlow<CopilotUiState>(CopilotUiState.Idle)
    val copilotState: StateFlow<CopilotUiState> = _copilotState.asStateFlow()

    private val _copilotHistory = MutableStateFlow<List<CopilotExchange>>(emptyList())
    val copilotHistory: StateFlow<List<CopilotExchange>> = _copilotHistory.asStateFlow()

    init {
        VoiceCommandCoordinator.onAiBriefUiRequested = { generateAiDriveBrief() }
        VoiceCommandCoordinator.onCopilotUiRequested = { question -> askCopilot(question) }
        viewModelScope.launch {
            settingsStore.settingsFlow.collect { saved ->
                RadarAppState.updateSettings(saved)
            }
        }
    }

    fun refreshPermissions() {
        val snap = readPermissionsSnapshot()
        _permissions.value = snap
        refreshPairedDevices()
        if (!serviceRunning.value && snap.canStartForegroundService) {
            startHudService()
        }
    }

    fun refreshPairedDevices() {
        UnidenR8BleManager.refreshPairedDevices(getApplication())
    }

    fun requiredRuntimePermissions(): Array<String> {
        val list = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    fun initializeNavSdkWithTerms(activity: Activity) {
        NavigatorHolder.initializeWithActivity(activity)
    }

    fun startHudService() {
        RadarForegroundService.start(getApplication())
    }

    fun stopHudService() {
        RadarForegroundService.stop(getApplication())
    }

    fun toggleMuteR8() {
        if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
            startHudService()
            viewModelScope.launch {
                delay(220L)
                RadarAppState.sendR8Mute()
            }
        } else {
            RadarAppState.sendR8Mute()
        }
    }

    fun sendUserMarkR8() {
        if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
            startHudService()
            viewModelScope.launch {
                delay(220L)
                RadarAppState.sendR8UserMark()
            }
        } else {
            RadarAppState.sendR8UserMark()
        }
    }

    fun clearR8CommandFeedback() {
        RadarAppState.clearR8CommandFeedback()
    }

    fun toggleBleHexPause() {
        BlePacketLogger.togglePaused()
    }

    fun clearBleHexPackets() {
        BlePacketLogger.clear()
    }

    fun exportBleHexReport(): String = BlePacketLogger.exportTextReport()

    fun startBleScan() {
        if (!serviceRunning.value) {
            startHudService()
            viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                RadarAppState.startBleScan()
            }
        } else {
            RadarAppState.startBleScan()
        }
    }

    fun stopBleScan() {
        RadarAppState.stopBleScan()
    }

    fun connectR8ByAddress(address: String) {
        if (!serviceRunning.value) {
            startHudService()
            viewModelScope.launch {
                kotlinx.coroutines.delay(250L)
                RadarAppState.onConnectR8AddressRequested?.invoke(address)
            }
        } else {
            RadarAppState.onConnectR8AddressRequested?.invoke(address)
        }
    }

    fun disconnectR8() {
        RadarAppState.onDisconnectR8Requested?.invoke()
    }

    private fun ensureServiceStartedIfPermitted(): Boolean {
        if (serviceRunning.value) return true
        if (_permissions.value.canStartForegroundService) {
            startHudService()
            return true
        }
        return false
    }

    fun pollSabreNow() {
        val wasRunning = serviceRunning.value
        val active = ensureServiceStartedIfPermitted()
        if (active) {
            if (wasRunning) {
                RadarAppState.triggerSabrePollNow()
            } else {
                viewModelScope.launch {
                    delay(250L)
                    RadarAppState.triggerSabrePollNow()
                }
            }
        } else {
            refreshSabrePluginState()
            viewModelScope.launch {
                val client = com.example.sabre.SabreClient(getApplication())
                val pkg = client.detectInstalledPlugin(forceRefresh = true)
                if (pkg != null) {
                    val ack = client.performHandshake(pkg)
                    RadarAppState.updateSabreDiagnostic(
                        if (ack) {
                            "Handshake OK ($pkg) — grant Location for live alert polling"
                        } else {
                            "$pkg detected — tap Launch WZSabre and grant Location"
                        }
                    )
                }
            }
        }
    }

    fun refreshSabrePluginState() {
        val client = com.example.sabre.SabreClient(getApplication())
        val pkg = client.detectInstalledPlugin(forceRefresh = true)
        if (pkg != null) {
            RadarAppState.updateSabreStatus(com.example.state.SabreStatus.PLUGIN_ACTIVE, pkg)
            if (RadarAppState.sabreDiagnostic.value.isNullOrBlank()) {
                RadarAppState.updateSabreDiagnostic("$pkg detected — tap Launch WZSabre if background IPC sleeps")
            }
        } else {
            RadarAppState.updateSabreStatus(com.example.state.SabreStatus.STANDALONE_ACTIVE, null)
            RadarAppState.updateSabreDiagnostic("Standalone Direct Feed Ready")
        }
    }

    fun launchSabrePlugin(activityContext: android.content.Context) {
        ensureServiceStartedIfPermitted()
        val client = com.example.sabre.SabreClient(getApplication())
        client.launchSabrePlugin(activityContext)
            .onSuccess { pkg ->
                RadarAppState.updateSabreStatus(com.example.state.SabreStatus.PLUGIN_ACTIVE, pkg)
                RadarAppState.updateSabreDiagnostic("Launched $pkg — awaiting SABRE IPC sync")
                viewModelScope.launch {
                    delay(1_500L)
                    RadarAppState.triggerSabrePollNow()
                }
            }
            .onFailure { err ->
                RadarAppState.updateSabreDiagnostic(err.localizedMessage ?: "WZSabre not installed")
                RadarAppState.appendLog("SABRE", err.localizedMessage ?: "WZSabre not installed", isWarning = true)
            }
    }

    fun testAudioDucking() {
        audioManager.speakTestAlert()
    }

    fun saveSettings(updated: RadarHudSettings) {
        if (updated == settings.value) return
        viewModelScope.launch {
            settingsStore.saveSettings(updated)
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        searchDebounceJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _predictions.value = emptyList()
            _searchMessage.value = null
            _isSearching.value = false
            return
        }
        searchDebounceJob = viewModelScope.launch {
            delay(280L)
            searchPlaces(trimmed)
        }
    }

    fun submitSearchNow() {
        searchDebounceJob?.cancel()
        val trimmed = _searchQuery.value.trim()
        if (trimmed.length >= 2) {
            searchDebounceJob = viewModelScope.launch {
                searchPlaces(trimmed)
            }
        }
    }

    private suspend fun searchPlaces(query: String) {
        _isSearching.value = true
        _searchMessage.value = null

        placesRepository.findAutocompleteSuggestions(
            query = query,
            originLocation = currentLocation.value
        ).onSuccess { suggestions ->
            _isSearching.value = false
            _predictions.value = suggestions.map { sug ->
                PlacePredictionItem(
                    placeId = sug.placeId,
                    primaryText = sug.primaryText,
                    secondaryText = sug.secondaryText,
                    distanceText = sug.formattedDistanceMiles(),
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
            _searchMessage.value = err.localizedMessage ?: "OpenMaps search failed"
        }
    }

    fun selectPlaceAndNavigate(item: PlacePredictionItem) {
        _isSearching.value = true
        _searchMessage.value = null
        viewModelScope.launch {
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
        sendDestinationToNavService(destination)
    }

    private fun sendDestinationToNavService(destination: RouteDestination) {
        viewModelScope.launch {
            recentDestinationsStore.saveDestination(destination)
        }
        RadarAppState.sendDestinationToNavigation(getApplication(), destination)
        _predictions.value = emptyList()
        _searchQuery.value = destination.name
        _searchMessage.value = null
    }

    fun stopNavigation() {
        RadarAppState.stopNavigation()
    }

    fun endTripAndExit() {
        saveCurrentTrip()
        RadarAppState.requestEndTripAndExit()
    }

    fun triggerAutoDriveSim() {
        RadarAppState.onAutoDriveRequested?.invoke()
    }

    fun generateAiDriveBrief() {
        viewModelScope.launch {
            _aiBriefState.value = AiBriefUiState.Loading
            try {
                val brief = withTimeout(60_000L) {
                    RadarAiRepository.generateDriveBrief(
                        speedMph = currentSpeedMph.value,
                        destination = activeDestination.value,
                        filterMode = filterMode.value,
                        unidenState = unidenConnectionState.value,
                        activeRadar = activeRadarAlert.value,
                        alertsAhead = filteredSabreAlerts.value
                    )
                }
                _aiBriefState.value = AiBriefUiState.Success(brief)
            } catch (e: TimeoutCancellationException) {
                Log.e(AI_TAG, "AI drive brief timed out", e)
                _aiBriefState.value = AiBriefUiState.Error(
                    "Drive briefing timed out after 60 seconds. Please try again."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(AI_TAG, "Firebase AI drive brief failed", e)
                _aiBriefState.value = AiBriefUiState.Error(
                    e.localizedMessage ?: "Unable to generate drive briefing."
                )
            }
        }
    }

    fun speakAiBrief(speakableSummary: String) {
        if (speakableSummary.isNotBlank()) {
            audioManager.speak(speakableSummary, queueFlush = true)
        }
    }

    fun requestR8ThreatSummary(speakResult: Boolean = true) {
        UnidenThreatSummaryService.requestSummary(
            context = getApplication(),
            speakResult = speakResult,
            autoTriggered = false
        )
    }

    fun askCopilot(question: String) {
        val trimmed = question.trim()
        if (trimmed.isBlank()) return

        viewModelScope.launch {
            _copilotState.value = CopilotUiState.Loading
            val accumulated = StringBuilder()
            try {
                withTimeout(60_000L) {
                    RadarAiRepository.streamCopilotAnswer(
                        userQuestion = trimmed,
                        speedMph = currentSpeedMph.value,
                        destination = activeDestination.value,
                        filterMode = filterMode.value,
                        unidenState = unidenConnectionState.value,
                        activeRadar = activeRadarAlert.value,
                        alertsAhead = filteredSabreAlerts.value
                    ).collect { chunk ->
                        accumulated.append(chunk)
                        _copilotState.value = CopilotUiState.Streaming(accumulated.toString())
                    }
                }
                val finalAnswer = accumulated.toString().trim()
                if (finalAnswer.isNotEmpty()) {
                    _copilotState.value = CopilotUiState.Success(finalAnswer)
                    _copilotHistory.value = listOf(
                        CopilotExchange(question = trimmed, answer = finalAnswer)
                    ) + _copilotHistory.value.take(11)
                } else {
                    _copilotState.value = CopilotUiState.Error("Gemini returned an empty response.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(AI_TAG, "Co-Pilot streaming timed out", e)
                _copilotState.value = CopilotUiState.Error(
                    "Co-Pilot timed out after 60 seconds. Please try again."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(AI_TAG, "Co-Pilot streaming failed", e)
                _copilotState.value = CopilotUiState.Error(
                    e.localizedMessage ?: "Co-Pilot request failed."
                )
            }
        }
    }

    fun startVoiceRecognition() {
        val hook = RadarAppState.onStartVoiceRecognitionRequested
        if (hook != null) {
            hook.invoke()
        } else {
            fallbackVoiceCoordinator.startListening()
        }
    }

    fun stopVoiceRecognition() {
        val hook = RadarAppState.onStopVoiceRecognitionRequested
        if (hook != null) {
            hook.invoke()
        } else {
            fallbackVoiceCoordinator.stopListening()
        }
    }

    fun handleVoiceTranscript(transcript: String) {
        val hook = RadarAppState.onProcessVoiceTranscriptRequested
        if (hook != null) {
            hook.invoke(transcript)
        } else {
            fallbackVoiceCoordinator.handleTranscript(transcript)
        }
    }

    fun saveCurrentTrip() {
        if (serviceRunning.value) {
            RadarAppState.saveAndResetTrip()
        } else {
            val snap = activeTrip.value
            if (snap.isActive) {
                viewModelScope.launch {
                    tripSummaryStore.saveTrip(
                        TripSummary(
                            id = java.util.UUID.randomUUID().toString(),
                            startedAtMs = snap.startedAtMs,
                            endedAtMs = System.currentTimeMillis(),
                            distanceMiles = snap.distanceMiles,
                            averageSpeedMph = snap.averageSpeedMph,
                            maxSpeedMph = snap.maxSpeedMph,
                            radarAlertsCount = snap.radarAlertsCount,
                            hazardAlertsCount = snap.hazardAlertsCount,
                            destinationName = snap.destinationName
                        )
                    )
                }
            }
        }
    }

    fun clearTripHistory() {
        viewModelScope.launch {
            tripSummaryStore.clearHistory()
        }
    }

    fun setHeatmapFilterMode(mode: HeatmapFilterMode) {
        RadarAppState.updateHeatmapFilterMode(mode)
    }

    fun toggleHeatmapBandGroup(group: RadarBandFilterGroup) {
        RadarAppState.toggleHeatmapBandGroup(group)
    }

    fun setVisibleHeatmapBands(bands: Set<RadarBand>) {
        RadarAppState.setVisibleHeatmapBands(bands)
    }

    fun setChartTimeWindow(window: ChartTimeWindow) {
        _chartTimeWindow.value = window
    }

    fun toggleInstantMute60s() {
        if (RadarAppState.isInstantMuteActive()) {
            RadarAppState.cancelInstantMute()
        } else {
            if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
                startHudService()
            }
            audioManager.silenceRadarSpeech()
            RadarAppState.activateInstantMute(RadarAppState.INSTANT_MUTE_DURATION_MS)
        }
    }

    fun tagEncountersWithAi() {
        if (serviceRunning.value && RadarAppState.onAiTagEncountersRequested != null) {
            RadarAppState.requestAiTagEncounters()
            return
        }
        val all = alertEncounters.value
        val targets = all.filter { !it.aiTagged }.ifEmpty { all.take(8) }
        if (targets.isEmpty()) return
        viewModelScope.launch {
            RadarAppState.setTaggingEncounters(true)
            try {
                val results = withTimeout(45_000L) {
                    RadarAiRepository.classifyAlertEncounters(targets, all)
                }
                val map = results.associateBy { it.encounterId }
                val updated = targets.mapNotNull { enc ->
                    val r = map[enc.id] ?: return@mapNotNull null
                    enc.copy(
                        tags = r.tags,
                        aiConfidence = r.confidence,
                        aiExplanation = r.explanation,
                        aiTagged = true
                    )
                }
                if (updated.isNotEmpty()) {
                    encounterStore.updateEncounters(updated)
                    RadarAppState.appendLog("AI TAG", "Tagged ${updated.size} encounter(s) with Gemini")
                }
            } catch (e: Exception) {
                RadarAppState.appendLog("AI TAG", e.localizedMessage ?: "AI class tagging failed", isWarning = true)
            } finally {
                RadarAppState.setTaggingEncounters(false)
            }
        }
    }

    fun lockoutCluster(cluster: HeatMapCluster) {
        if (!LockoutEngine.isEligibleForAutoLockout(cluster.dominantBand)) {
            RadarAppState.appendLog("LOCKOUT", "Ka/Laser hotspots cannot be locked out for safety", isWarning = true)
            return
        }
        val clusterPt = com.example.state.LatLngPoint(cluster.centerLat, cluster.centerLng)
        val duplicate = lockoutRules.value.any { existing ->
            existing.band == cluster.dominantBand &&
                com.example.sabre.AheadFilter.haversineMeters(
                    clusterPt,
                    com.example.state.LatLngPoint(existing.lat, existing.lng)
                ) <= existing.radiusMeters &&
                (existing.frequencyGhz == null || cluster.dominantFrequencyGhz == null ||
                    com.example.uniden.RadarSignalIntelligence.frequenciesMatch(
                        existing.frequencyGhz,
                        cluster.dominantFrequencyGhz,
                        existing.frequencyToleranceGhz
                    ))
        }
        if (duplicate) {
            RadarAppState.appendLog("LOCKOUT", "Hotspot at ${cluster.roadName.ifBlank { "spot" }} is already locked out")
            return
        }
        viewModelScope.launch {
            lockoutStore.saveRule(
                GeoLockoutRule(
                    id = java.util.UUID.randomUUID().toString(),
                    lat = cluster.centerLat,
                    lng = cluster.centerLng,
                    band = cluster.dominantBand,
                    frequencyGhz = cluster.dominantFrequencyGhz,
                    roadName = cluster.roadName,
                    isAutoLearned = false,
                    passCount = cluster.encounterCount,
                    enabled = true
                )
            )
            RadarAppState.appendLog("LOCKOUT", "Locked out ${cluster.dominantBand.displayName} at ${cluster.roadName}")
        }
    }

    fun lockoutActiveAlert() {
        if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
            startHudService()
            viewModelScope.launch {
                delay(220L)
                RadarAppState.requestLockoutActiveAlert()
            }
        } else {
            RadarAppState.requestLockoutActiveAlert()
        }
    }

    fun toggleLockoutRule(ruleId: String) {
        viewModelScope.launch {
            lockoutStore.toggleRuleEnabled(ruleId)
        }
    }

    fun deleteLockoutRule(ruleId: String) {
        viewModelScope.launch {
            lockoutStore.deleteRule(ruleId)
        }
    }

    fun clearAllLockoutRules() {
        viewModelScope.launch {
            lockoutStore.clearAll()
            RadarAppState.appendLog("LOCKOUT", "Cleared all GPS lockout rules")
        }
    }

    fun clearEncounters() {
        viewModelScope.launch {
            encounterStore.clearAll()
        }
    }

    fun toggleSabreEnforcementOnly() {
        _sabreEnforcementOnly.value = !_sabreEnforcementOnly.value
    }

    fun clearSabreHistory() {
        viewModelScope.launch {
            sabreHistoryStore.clearAll()
            RadarAppState.appendLog("SABRE HEAT", "Cleared historical SABRE alert zones")
        }
    }

    fun submitCrowdVote(alertId: String, vote: CrowdVoteType) {
        RadarAppState.submitCrowdVote(alertId, vote)
    }

    fun reportPoliceTrap() {
        RadarAppState.reportCrowdTrap(SabreAlertType.POLICE)
    }

    fun refreshAircraftOverlay() {
        if (serviceRunning.value && RadarAppState.onRefreshAircraftRequested != null) {
            RadarAppState.requestRefreshAircraft()
            return
        }
        val loc = currentLocation.value ?: return
        viewModelScope.launch {
            val targets = MapOverlaysRepository.fetchNearbyAircraft(loc)
            RadarAppState.updateAircraftTargets(targets)
        }
    }

    private fun readPermissionsSnapshot(): PermissionStatusSnapshot {
        val ctx = getApplication<Application>()
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val btScan = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val btConn = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true
        val audio = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        return PermissionStatusSnapshot(
            fineLocationGranted = fine,
            bluetoothScanGranted = btScan,
            bluetoothConnectGranted = btConn,
            postNotificationsGranted = notif,
            recordAudioGranted = audio
        )
    }

    override fun onCleared() {
        VoiceCommandCoordinator.onAiBriefUiRequested = null
        VoiceCommandCoordinator.onCopilotUiRequested = null
        fallbackVoiceCoordinator.destroy()
        audioManager.shutdown()
        super.onCleared()
    }
}
