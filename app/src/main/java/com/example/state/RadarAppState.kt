package com.example.state

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.location.Location
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.example.service.RadarForegroundService
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * Shared singleton repository bridging the ForegroundService, Uniden BLE client,
 * SABRE ingestion/AheadFilter, Android Auto CarAppService screens, and Phone Compose UI.
 */
object RadarAppState {

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _navSdkStatus = MutableStateFlow(NavSdkStatus.READY)
    val navSdkStatus: StateFlow<NavSdkStatus> = _navSdkStatus.asStateFlow()

    private val _navSdkMessage = MutableStateFlow("OpenMaps (OSM + OSRM) Ready")
    val navSdkMessage: StateFlow<String> = _navSdkMessage.asStateFlow()

    private val _unidenConnectionState = MutableStateFlow<UnidenConnectionState>(UnidenConnectionState.Disconnected)
    val unidenConnectionState: StateFlow<UnidenConnectionState> = _unidenConnectionState.asStateFlow()

    private val _activeRadarAlert = MutableStateFlow<UnidenAlert?>(null)
    val activeRadarAlert: StateFlow<UnidenAlert?> = _activeRadarAlert.asStateFlow()

    private val _r8Muted = MutableStateFlow(false)
    val r8Muted: StateFlow<Boolean> = _r8Muted.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<PairedBtDevice>>(emptyList())
    val pairedDevices: StateFlow<List<PairedBtDevice>> = _pairedDevices.asStateFlow()

    private val _isScanningBle = MutableStateFlow(false)
    val isScanningBle: StateFlow<Boolean> = _isScanningBle.asStateFlow()

    private val _scannedBleDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val scannedBleDevices: StateFlow<List<ScannedBleDevice>> = _scannedBleDevices.asStateFlow()

    private val _telemetryStats = MutableStateFlow(TelemetryStats())
    val telemetryStats: StateFlow<TelemetryStats> = _telemetryStats.asStateFlow()

    private val _sabreStatus = MutableStateFlow(SabreStatus.IDLE)
    val sabreStatus: StateFlow<SabreStatus> = _sabreStatus.asStateFlow()

    private val _sabrePluginPackage = MutableStateFlow<String?>(null)
    val sabrePluginPackage: StateFlow<String?> = _sabrePluginPackage.asStateFlow()

    private val _sabreDiagnostic = MutableStateFlow<String?>(null)
    val sabreDiagnostic: StateFlow<String?> = _sabreDiagnostic.asStateFlow()

    private val _rawSabreAlerts = MutableStateFlow<List<RoadAlert>>(emptyList())
    val rawSabreAlerts: StateFlow<List<RoadAlert>> = _rawSabreAlerts.asStateFlow()

    private val _filteredSabreAlerts = MutableStateFlow<List<RoadAlert>>(emptyList())
    val filteredSabreAlerts: StateFlow<List<RoadAlert>> = _filteredSabreAlerts.asStateFlow()

    private val _filterMode = MutableStateFlow(FilterMode.NO_FIX)
    val filterMode: StateFlow<FilterMode> = _filterMode.asStateFlow()

    private val _currentLocation = MutableStateFlow<Location?>(null)
    val currentLocation: StateFlow<Location?> = _currentLocation.asStateFlow()

    private val _currentSpeedMph = MutableStateFlow(0.0)
    val currentSpeedMph: StateFlow<Double> = _currentSpeedMph.asStateFlow()

    private val _speedLimitMph = MutableStateFlow<Int?>(null)
    val speedLimitMph: StateFlow<Int?> = _speedLimitMph.asStateFlow()

    private val _activeDestination = MutableStateFlow<RouteDestination?>(null)
    val activeDestination: StateFlow<RouteDestination?> = _activeDestination.asStateFlow()

    private val _navStepPreview = MutableStateFlow<NavStepPreview?>(null)
    val navStepPreview: StateFlow<NavStepPreview?> = _navStepPreview.asStateFlow()

    private val _routePoints = MutableStateFlow<List<LatLngPoint>>(emptyList())
    val routePoints: StateFlow<List<LatLngPoint>> = _routePoints.asStateFlow()

    private val _settings = MutableStateFlow(RadarHudSettings())
    val settings: StateFlow<RadarHudSettings> = _settings.asStateFlow()

    private val _activityLog = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val activityLog: StateFlow<List<ActivityLogEntry>> = _activityLog.asStateFlow()

    private val _lastSabrePollMs = MutableStateFlow<Long?>(null)
    val lastSabrePollMs: StateFlow<Long?> = _lastSabrePollMs.asStateFlow()

    private val _carDarkMode = MutableStateFlow(false)
    val carDarkMode: StateFlow<Boolean> = _carDarkMode.asStateFlow()

    private val _activeTrip = MutableStateFlow(ActiveTripTelemetry())
    val activeTrip: StateFlow<ActiveTripTelemetry> = _activeTrip.asStateFlow()

    private val _voiceState = MutableStateFlow<VoiceListeningState>(VoiceListeningState.Idle)
    val voiceState: StateFlow<VoiceListeningState> = _voiceState.asStateFlow()

    private val _recentR8Telemetry = MutableStateFlow<List<R8TelemetryRecord>>(emptyList())
    val recentR8Telemetry: StateFlow<List<R8TelemetryRecord>> = _recentR8Telemetry.asStateFlow()

    private val _r8ThreatSummaryState = MutableStateFlow<ThreatSummaryStatus>(ThreatSummaryStatus.Idle)
    val r8ThreatSummaryState: StateFlow<ThreatSummaryStatus> = _r8ThreatSummaryState.asStateFlow()

    private val _recentDestinations = MutableStateFlow<List<RouteDestination>>(emptyList())
    val recentDestinations: StateFlow<List<RouteDestination>> = _recentDestinations.asStateFlow()

    private val _carSessionActive = MutableStateFlow(false)
    val carSessionActive: StateFlow<Boolean> = _carSessionActive.asStateFlow()

    private val _carWasConnectedInSession = MutableStateFlow(false)
    val carWasConnectedInSession: StateFlow<Boolean> = _carWasConnectedInSession.asStateFlow()

    private val _tripCompleted = MutableStateFlow(false)
    val tripCompleted: StateFlow<Boolean> = _tripCompleted.asStateFlow()

    private val _shouldExitApp = MutableStateFlow(false)
    val shouldExitApp: StateFlow<Boolean> = _shouldExitApp.asStateFlow()

    private val _heatmapFilterMode = MutableStateFlow(HeatmapFilterMode.ALL)
    val heatmapFilterMode: StateFlow<HeatmapFilterMode> = _heatmapFilterMode.asStateFlow()

    private val _visibleHeatmapBands = MutableStateFlow(RadarBandFilterGroup.ALL_BANDS)
    val visibleHeatmapBands: StateFlow<Set<RadarBand>> = _visibleHeatmapBands.asStateFlow()

    private val _instantMuteUntilMs = MutableStateFlow<Long?>(null)
    val instantMuteUntilMs: StateFlow<Long?> = _instantMuteUntilMs.asStateFlow()

    private val _activeAlertSuppressionReason = MutableStateFlow<String?>(null)
    val activeAlertSuppressionReason: StateFlow<String?> = _activeAlertSuppressionReason.asStateFlow()

    private val _activeBogeyCount = MutableStateFlow(0)
    val activeBogeyCount: StateFlow<Int> = _activeBogeyCount.asStateFlow()

    private val _activeInstantOn = MutableStateFlow(false)
    val activeInstantOn: StateFlow<Boolean> = _activeInstantOn.asStateFlow()

    private val _aircraftTargets = MutableStateFlow<List<AircraftTarget>>(emptyList())
    val aircraftTargets: StateFlow<List<AircraftTarget>> = _aircraftTargets.asStateFlow()

    private val _upcomingHotspotWarning = MutableStateFlow<Pair<HeatMapCluster, Double>?>(null)
    val upcomingHotspotWarning: StateFlow<Pair<HeatMapCluster, Double>?> = _upcomingHotspotWarning.asStateFlow()

    private val _dismissedSabreIds = MutableStateFlow<Set<String>>(emptySet())
    val dismissedSabreIds: StateFlow<Set<String>> = _dismissedSabreIds.asStateFlow()

    private val _confirmedSabreDelta = MutableStateFlow<Map<String, Int>>(emptyMap())
    val confirmedSabreDelta: StateFlow<Map<String, Int>> = _confirmedSabreDelta.asStateFlow()

    private val _driverReportedAlerts = MutableStateFlow<List<RoadAlert>>(emptyList())
    val driverReportedAlerts: StateFlow<List<RoadAlert>> = _driverReportedAlerts.asStateFlow()

    private val _isTaggingEncounters = MutableStateFlow(false)
    val isTaggingEncounters: StateFlow<Boolean> = _isTaggingEncounters.asStateFlow()

    data class R8CommandFeedback(
        val id: Long = System.nanoTime(),
        val command: String,
        val deliveredToHardware: Boolean,
        val message: String,
        val timestampMs: Long = System.currentTimeMillis()
    )

    private val _lastR8CommandFeedback = MutableStateFlow<R8CommandFeedback?>(null)
    val lastR8CommandFeedback: StateFlow<R8CommandFeedback?> = _lastR8CommandFeedback.asStateFlow()

    // LiveData mirrors for Android Auto Car App Library Screens
    private val _navStepPreviewLiveData = MutableLiveData<NavStepPreview?>()
    val navStepPreviewLiveData: LiveData<NavStepPreview?> = _navStepPreviewLiveData

    private val _activeThreatEvent = MutableLiveData<ThreatBanner?>()
    val activeThreatEvent: LiveData<ThreatBanner?> = _activeThreatEvent

    private val _filteredSabreAlertsLiveData = MutableLiveData<List<RoadAlert>>(emptyList())
    val filteredSabreAlertsLiveData: LiveData<List<RoadAlert>> = _filteredSabreAlertsLiveData

    private val _carDarkModeLiveData = MutableLiveData(false)
    val carDarkModeLiveData: LiveData<Boolean> = _carDarkModeLiveData

    private val _mapStyleModeLiveData = MutableLiveData(MapStyleMode.AUTO)
    val mapStyleModeLiveData: LiveData<MapStyleMode> = _mapStyleModeLiveData

    private val _mapViewThemeLiveData = MutableLiveData(MapViewTheme.AUTO_ADAPTIVE)
    val mapViewThemeLiveData: LiveData<MapViewTheme> = _mapViewThemeLiveData

    private val _unidenConnectionStateLiveData = MutableLiveData<UnidenConnectionState>(UnidenConnectionState.Disconnected)
    val unidenConnectionStateLiveData: LiveData<UnidenConnectionState> = _unidenConnectionStateLiveData

    private val _activeRadarAlertLiveData = MutableLiveData<UnidenAlert?>(null)
    val activeRadarAlertLiveData: LiveData<UnidenAlert?> = _activeRadarAlertLiveData

    private val _currentSpeedMphLiveData = MutableLiveData(0.0)
    val currentSpeedMphLiveData: LiveData<Double> = _currentSpeedMphLiveData

    private val _speedLimitMphLiveData = MutableLiveData<Int?>(null)
    val speedLimitMphLiveData: LiveData<Int?> = _speedLimitMphLiveData

    private val _telemetryStatsLiveData = MutableLiveData(TelemetryStats())
    val telemetryStatsLiveData: LiveData<TelemetryStats> = _telemetryStatsLiveData

    private val _filterModeLiveData = MutableLiveData(FilterMode.NO_FIX)
    val filterModeLiveData: LiveData<FilterMode> = _filterModeLiveData

    private val _voiceStateLiveData = MutableLiveData<VoiceListeningState>(VoiceListeningState.Idle)
    val voiceStateLiveData: LiveData<VoiceListeningState> = _voiceStateLiveData

    private val _r8ThreatSummaryLiveData = MutableLiveData<ThreatSummaryStatus>(ThreatSummaryStatus.Idle)
    val r8ThreatSummaryLiveData: LiveData<ThreatSummaryStatus> = _r8ThreatSummaryLiveData

    private val _recentDestinationsLiveData = MutableLiveData<List<RouteDestination>>(emptyList())
    val recentDestinationsLiveData: LiveData<List<RouteDestination>> = _recentDestinationsLiveData

    private val _tripCompletedLiveData = MutableLiveData(false)
    val tripCompletedLiveData: LiveData<Boolean> = _tripCompletedLiveData

    // Action hooks bound by RadarForegroundService
    var onMuteR8Requested: (() -> Unit)? = null
    var onUserMarkR8Requested: (() -> Unit)? = null
    var onMuteR8WithResult: (() -> Boolean)? = null
    var onUserMarkR8WithResult: (() -> Boolean)? = null
    var onAutoConnectR8Requested: (() -> Unit)? = null
    var onStartBleScanRequested: (() -> Unit)? = null
    var onStopBleScanRequested: (() -> Unit)? = null
    var onConnectR8DeviceRequested: ((BluetoothDevice) -> Unit)? = null
    var onConnectR8AddressRequested: ((String) -> Unit)? = null
    var onDisconnectR8Requested: (() -> Unit)? = null
    var onNavigateToDestinationRequested: ((RouteDestination) -> Unit)? = null
    var onStopGuidanceRequested: (() -> Unit)? = null
    var onPollSabreNowRequested: (() -> Unit)? = null
    var onAutoDriveRequested: (() -> Unit)? = null
    var onSaveAndResetTripRequested: (() -> Unit)? = null
    var onStartVoiceRecognitionRequested: (() -> Unit)? = null
    var onStopVoiceRecognitionRequested: (() -> Unit)? = null
    var onProcessVoiceTranscriptRequested: ((String) -> Unit)? = null
    var onSpeakTtsRequested: ((String, Boolean) -> Unit)? = null
    var onDestinationSelectedSaveRequested: ((RouteDestination) -> Unit)? = null
    var onDisconnectAndExitRequested: (() -> Unit)? = null
    var onFinishCarAppRequested: (() -> Unit)? = null
    var onLockoutActiveAlertRequested: (() -> Unit)? = null
    var onCrowdVoteRequested: ((String, CrowdVoteType) -> Unit)? = null
    var onReportTrapRequested: ((SabreAlertType) -> Unit)? = null
    var onAiTagEncountersRequested: (() -> Unit)? = null
    var onRefreshAircraftRequested: (() -> Unit)? = null
    var onSilenceAudioRequested: (() -> Unit)? = null

    const val INSTANT_MUTE_DURATION_MS = 60_000L

    fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
    }

    fun updateNavSdkStatus(status: NavSdkStatus, message: String) {
        _navSdkStatus.value = status
        _navSdkMessage.value = message
    }

    fun updateUnidenConnectionState(state: UnidenConnectionState) {
        _unidenConnectionState.value = state
        _unidenConnectionStateLiveData.postValue(state)
        if (state is UnidenConnectionState.Connected) {
            _r8Muted.value = state.isMuted
        } else if (state is UnidenConnectionState.Disconnected) {
            _activeRadarAlert.value = null
            _activeRadarAlertLiveData.postValue(null)
            resetTelemetryStats()
        }
    }

    fun updateActiveRadarAlert(alert: UnidenAlert?) {
        _activeRadarAlert.value = alert
        _activeRadarAlertLiveData.postValue(alert)
        if (alert != null) {
            _r8Muted.value = alert.isMuted
            recordRecentR8Telemetry(alert, _currentSpeedMph.value)
        } else {
            _activeAlertSuppressionReason.value = null
            _activeInstantOn.value = false
        }
    }

    fun updateRfIntelligence(bogeys: Int, instantOn: Boolean, suppressionReason: String?) {
        _activeBogeyCount.value = bogeys
        _activeInstantOn.value = instantOn
        _activeAlertSuppressionReason.value = suppressionReason
    }

    fun updateHeatmapFilterMode(mode: HeatmapFilterMode) {
        _heatmapFilterMode.value = mode
    }

    fun setVisibleHeatmapBands(bands: Set<RadarBand>) {
        _visibleHeatmapBands.value = bands
    }

    fun toggleHeatmapBand(band: RadarBand) {
        _visibleHeatmapBands.update { current ->
            if (band in current) current - band else current + band
        }
    }

    fun toggleHeatmapBandGroup(group: RadarBandFilterGroup) {
        _visibleHeatmapBands.update { current ->
            val allPresent = group.bands.all { it in current }
            if (allPresent) current - group.bands else current + group.bands
        }
    }

    fun activateInstantMute(
        durationMs: Long = INSTANT_MUTE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val safeDuration = durationMs.coerceAtLeast(1_000L)
        val deadline = nowMs + safeDuration
        _instantMuteUntilMs.value = deadline
        onSilenceAudioRequested?.invoke()
        val connState = _unidenConnectionState.value
        if (connState is UnidenConnectionState.Connected && !connState.isMuted && !_r8Muted.value) {
            onMuteR8Requested?.invoke()
        }
        appendLog("MUTE", "Instant Mute engaged for ${safeDuration / 1000L}s")
        return deadline
    }

    fun cancelInstantMute() {
        val prev = _instantMuteUntilMs.getAndUpdate { null }
        if (prev != null) {
            appendLog("MUTE", "Instant Mute ended — radar audio restored")
        }
    }

    fun isInstantMuteActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val deadline = _instantMuteUntilMs.value ?: return false
        return if (nowMs < deadline) {
            true
        } else {
            _instantMuteUntilMs.compareAndSet(deadline, null)
            false
        }
    }

    fun remainingInstantMuteSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        val deadline = _instantMuteUntilMs.value ?: return 0
        val remainingMs = deadline - nowMs
        if (remainingMs <= 0L) {
            _instantMuteUntilMs.compareAndSet(deadline, null)
            return 0
        }
        return ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    fun updateAircraftTargets(targets: List<AircraftTarget>) {
        _aircraftTargets.value = targets
    }

    fun updateUpcomingHotspotWarning(warning: Pair<HeatMapCluster, Double>?) {
        _upcomingHotspotWarning.value = warning
    }

    fun setTaggingEncounters(tagging: Boolean) {
        _isTaggingEncounters.value = tagging
    }

    fun requestLockoutActiveAlert() {
        onLockoutActiveAlertRequested?.invoke()
    }

    fun requestAiTagEncounters() {
        onAiTagEncountersRequested?.invoke()
    }

    fun requestRefreshAircraft() {
        onRefreshAircraftRequested?.invoke()
    }

    fun submitCrowdVote(alertId: String, vote: CrowdVoteType) {
        when (vote) {
            CrowdVoteType.NOT_THERE -> {
                _dismissedSabreIds.update { it + alertId }
                _filteredSabreAlerts.update { list -> list.filterNot { it.id == alertId } }
                _filteredSabreAlertsLiveData.postValue(_filteredSabreAlerts.value)
            }
            CrowdVoteType.CONFIRM -> {
                _confirmedSabreDelta.update { map -> map + (alertId to ((map[alertId] ?: 0) + 1)) }
                _filteredSabreAlerts.update { list ->
                    list.map { if (it.id == alertId) it.copy(confidenceThumbs = it.confidenceThumbs + 1) else it }
                }
                _filteredSabreAlertsLiveData.postValue(_filteredSabreAlerts.value)
            }
        }
        onCrowdVoteRequested?.invoke(alertId, vote)
        appendLog("SABRE VOTE", "${vote.label} recorded for alert $alertId")
    }

    fun reportCrowdTrap(type: SabreAlertType) {
        onReportTrapRequested?.invoke(type)
    }

    fun addDriverReportedAlert(alert: RoadAlert) {
        _driverReportedAlerts.update { current -> (listOf(alert) + current).take(20) }
        _rawSabreAlerts.update { current -> listOf(alert) + current }
        _filteredSabreAlerts.update { current -> listOf(alert) + current }
        _filteredSabreAlertsLiveData.postValue(_filteredSabreAlerts.value)
    }

    @Synchronized
    fun recordRecentR8Telemetry(
        alert: UnidenAlert,
        speedMph: Double,
        nowMs: Long = alert.timestampMs
    ) {
        val cutoffMs = nowMs - 600_000L
        val pruned = _recentR8Telemetry.value.filter { it.recordedAtMs >= cutoffMs }.toMutableList()
        val last = pruned.lastOrNull()
        val sameBurst = last != null &&
            last.alert.band == alert.band &&
            last.alert.direction == alert.direction &&
            kotlin.math.abs((last.alert.frequencyGhz ?: 0.0) - (alert.frequencyGhz ?: 0.0)) < 0.005 &&
            (nowMs - last.recordedAtMs) <= 3_000L

        if (sameBurst && last != null) {
            val updatedAlert = alert.copy(signalBars = maxOf(last.alert.signalBars, alert.signalBars))
            pruned[pruned.lastIndex] = R8TelemetryRecord(
                alert = updatedAlert,
                speedMph = speedMph,
                recordedAtMs = nowMs
            )
        } else {
            pruned.add(R8TelemetryRecord(alert = alert, speedMph = speedMph, recordedAtMs = nowMs))
        }
        _recentR8Telemetry.value = pruned.takeLast(15)
    }

    fun clearRecentR8Telemetry() {
        _recentR8Telemetry.value = emptyList()
    }

    fun updateR8ThreatSummary(status: ThreatSummaryStatus) {
        _r8ThreatSummaryState.value = status
        _r8ThreatSummaryLiveData.postValue(status)
    }

    fun updatePairedDevices(devices: List<PairedBtDevice>) {
        _pairedDevices.value = devices
    }

    fun updateScanningBle(scanning: Boolean) {
        _isScanningBle.value = scanning
    }

    fun updateScannedBleDevices(devices: List<ScannedBleDevice>) {
        _scannedBleDevices.value = devices
    }

    fun recordTelemetryPacket(isAlert: Boolean) {
        val updated = _telemetryStats.value.let { current ->
            current.copy(
                packetsReceived = current.packetsReceived + 1L,
                alertsParsed = if (isAlert) current.alertsParsed + 1L else current.alertsParsed,
                lastPacketMs = System.currentTimeMillis()
            )
        }
        _telemetryStats.value = updated
        _telemetryStatsLiveData.postValue(updated)
    }

    fun updateTelemetryRssi(rssi: Int) {
        val updated = _telemetryStats.value.copy(rssiDbm = rssi)
        _telemetryStats.value = updated
        _telemetryStatsLiveData.postValue(updated)
    }

    fun resetTelemetryStats() {
        val reset = TelemetryStats()
        _telemetryStats.value = reset
        _telemetryStatsLiveData.postValue(reset)
    }

    fun updateSabreStatus(status: SabreStatus, pluginPackage: String? = _sabrePluginPackage.value) {
        _sabreStatus.value = status
        _sabrePluginPackage.value = pluginPackage
    }

    fun updateSabreDiagnostic(message: String?) {
        _sabreDiagnostic.value = message
    }

    fun updateSabreAlerts(raw: List<RoadAlert>, filtered: List<RoadAlert>, mode: FilterMode) {
        val dismissed = _dismissedSabreIds.value
        val deltas = _confirmedSabreDelta.value
        val driverExtras = _driverReportedAlerts.value
        val applyAdjustments: (List<RoadAlert>) -> List<RoadAlert> = { list ->
            (driverExtras + list)
                .distinctBy { it.id }
                .filterNot { it.id in dismissed }
                .map { a ->
                    val extra = deltas[a.id] ?: 0
                    if (extra > 0) a.copy(confidenceThumbs = a.confidenceThumbs + extra) else a
                }
        }
        val adjustedRaw = applyAdjustments(raw)
        val adjustedFiltered = applyAdjustments(filtered)
        _rawSabreAlerts.value = adjustedRaw
        _filteredSabreAlerts.value = adjustedFiltered
        _filteredSabreAlertsLiveData.postValue(adjustedFiltered)
        _filterMode.value = mode
        _filterModeLiveData.postValue(mode)
        _lastSabrePollMs.value = System.currentTimeMillis()
    }

    fun updateLocation(location: Location) {
        _currentLocation.value = location
        if (location.hasSpeed()) {
            val mph = location.speed * 2.23693629
            _currentSpeedMph.value = mph
            _currentSpeedMphLiveData.postValue(mph)
        }
    }

    fun updateSpeedLimitMph(limitMph: Int?) {
        val normalized = limitMph?.takeIf { it > 0 }
        if (_speedLimitMph.value != normalized) {
            _speedLimitMph.value = normalized
            _speedLimitMphLiveData.postValue(normalized)
        }
    }

    fun updateActiveDestination(destination: RouteDestination?) {
        _activeDestination.value = destination
    }

    fun updateRoutePoints(points: List<LatLngPoint>) {
        _routePoints.value = points
    }

    fun updateNavStepPreview(preview: NavStepPreview?) {
        _navStepPreview.value = preview
        _navStepPreviewLiveData.postValue(preview)
    }

    fun postThreatBanner(banner: ThreatBanner) {
        _activeThreatEvent.postValue(banner)
    }

    fun updateSettings(newSettings: RadarHudSettings) {
        _settings.value = newSettings
        _mapStyleModeLiveData.postValue(newSettings.mapStyleMode)
        _mapViewThemeLiveData.postValue(newSettings.mapViewTheme)
    }

    fun updateCarDarkMode(isDark: Boolean) {
        _carDarkMode.value = isDark
        _carDarkModeLiveData.postValue(isDark)
    }

    fun updateActiveTrip(trip: ActiveTripTelemetry) {
        _activeTrip.value = trip
    }

    fun setR8Muted(muted: Boolean) {
        if (_r8Muted.value != muted) {
            sendR8Mute()
        }
    }

    fun saveAndResetTrip() {
        onSaveAndResetTripRequested?.invoke()
    }

    fun updateVoiceState(state: VoiceListeningState) {
        _voiceState.value = state
        _voiceStateLiveData.postValue(state)
    }

    fun startVoiceRecognition() {
        onStartVoiceRecognitionRequested?.invoke()
    }

    fun stopVoiceRecognition() {
        onStopVoiceRecognitionRequested?.invoke()
    }

    fun submitVoiceTranscript(transcript: String) {
        onProcessVoiceTranscriptRequested?.invoke(transcript)
    }

    fun appendLog(tag: String, message: String, isWarning: Boolean = false) {
        _activityLog.update { current ->
            (listOf(ActivityLogEntry(tag = tag, message = message, isWarning = isWarning)) + current)
                .take(40)
        }
    }

    fun sendR8Mute(): R8CommandFeedback {
        val nextMuted = !_r8Muted.value
        _r8Muted.value = nextMuted
        if (nextMuted) {
            onSilenceAudioRequested?.invoke()
        }
        val conn = _unidenConnectionState.value
        if (conn is UnidenConnectionState.Connected) {
            _unidenConnectionState.value = conn.copy(isMuted = nextMuted)
            _unidenConnectionStateLiveData.postValue(_unidenConnectionState.value)
        }

        val hwResultHook = onMuteR8WithResult
        val legacyHook = onMuteR8Requested
        val hwSent = when {
            hwResultHook != null -> hwResultHook.invoke()
            legacyHook != null -> {
                legacyHook.invoke()
                conn is UnidenConnectionState.Connected
            }
            else -> false
        }
        val feedback = if (hwSent) {
            R8CommandFeedback(
                command = "MUTE",
                deliveredToHardware = true,
                message = if (nextMuted) "Mute sent to Uniden R8" else "Unmute sent to Uniden R8"
            )
        } else {
            if (conn !is UnidenConnectionState.Connected) {
                onAutoConnectR8Requested?.invoke()
            }
            val msg = if (conn is UnidenConnectionState.Connected) {
                "R8 GATT write failed — reconnect R8 in Devices"
            } else {
                "Audio ${if (nextMuted) "muted" else "unmuted"} locally • Linking R8 BLE..."
            }
            appendLog("R8 CMD", msg, isWarning = true)
            R8CommandFeedback(
                command = "MUTE",
                deliveredToHardware = false,
                message = msg
            )
        }
        _lastR8CommandFeedback.value = feedback
        return feedback
    }

    fun sendR8UserMark(): R8CommandFeedback {
        val conn = _unidenConnectionState.value
        val hwResultHook = onUserMarkR8WithResult
        val legacyHook = onUserMarkR8Requested
        val hwSent = when {
            hwResultHook != null -> hwResultHook.invoke()
            legacyHook != null -> {
                legacyHook.invoke()
                conn is UnidenConnectionState.Connected
            }
            else -> false
        }
        val feedback = if (hwSent) {
            R8CommandFeedback(
                command = "MARK",
                deliveredToHardware = true,
                message = "User Mark dropped on Uniden R8"
            )
        } else {
            if (conn !is UnidenConnectionState.Connected) {
                onAutoConnectR8Requested?.invoke()
            }
            val msg = if (conn is UnidenConnectionState.Connected) {
                "R8 User Mark GATT write rejected"
            } else {
                "R8 BLE not linked — open Devices to pair/connect"
            }
            appendLog("R8 CMD", msg, isWarning = true)
            R8CommandFeedback(
                command = "MARK",
                deliveredToHardware = false,
                message = msg
            )
        }
        _lastR8CommandFeedback.value = feedback
        return feedback
    }

    fun clearR8CommandFeedback() {
        _lastR8CommandFeedback.value = null
    }

    fun startBleScan() {
        onStartBleScanRequested?.invoke()
    }

    fun stopBleScan() {
        onStopBleScanRequested?.invoke()
    }

    fun updateRecentDestinations(list: List<RouteDestination>) {
        _recentDestinations.value = list
        _recentDestinationsLiveData.postValue(list)
    }

    fun sendDestinationToNavigation(context: Context, destination: RouteDestination) {
        if (!_serviceRunning.value) {
            RadarForegroundService.start(context.applicationContext)
        }
        startNavigation(destination)
    }

    fun startNavigation(destination: RouteDestination) {
        _tripCompleted.value = false
        _tripCompletedLiveData.postValue(false)
        _shouldExitApp.value = false
        _activeDestination.value = destination
        onDestinationSelectedSaveRequested?.invoke(destination)
        onNavigateToDestinationRequested?.invoke(destination)
    }

    fun stopNavigation(markTripEnded: Boolean = true) {
        val hadRoute = _activeDestination.value != null
        _activeDestination.value = null
        _routePoints.value = emptyList()
        _navStepPreview.value = null
        _navStepPreviewLiveData.postValue(null)
        onStopGuidanceRequested?.invoke()
        if (markTripEnded && hadRoute) {
            markTripCompleted("Navigation stopped")
        }
    }

    fun onCarConnected() {
        _carSessionActive.value = true
        _carWasConnectedInSession.value = true
        _shouldExitApp.value = false
    }

    fun onCarDisconnected() {
        _carSessionActive.value = false
        evaluateDisconnectAndExit()
    }

    fun markTripCompleted(reason: String = "Trip completed") {
        if (_tripCompleted.value && _activeDestination.value == null) {
            evaluateDisconnectAndExit()
            return
        }
        _tripCompleted.value = true
        _tripCompletedLiveData.postValue(true)
        _activeDestination.value = null
        _routePoints.value = emptyList()
        _navStepPreview.value = null
        _navStepPreviewLiveData.postValue(null)
        appendLog("TRIP", reason)
        onSaveAndResetTripRequested?.invoke()
        evaluateDisconnectAndExit()
    }

    fun requestEndTripAndExit() {
        _tripCompleted.value = true
        _tripCompletedLiveData.postValue(true)
        _activeDestination.value = null
        _routePoints.value = emptyList()
        _navStepPreview.value = null
        _navStepPreviewLiveData.postValue(null)
        onStopGuidanceRequested?.invoke()
        onFinishCarAppRequested?.invoke()
        triggerDisconnectAndExit()
    }

    private fun evaluateDisconnectAndExit() {
        val shouldExit = SessionExitPolicy.shouldDisconnectAndExit(
            carWasConnectedInSession = _carWasConnectedInSession.value,
            carSessionCurrentlyActive = _carSessionActive.value,
            tripCompleted = _tripCompleted.value,
            hasActiveDestination = _activeDestination.value != null
        )
        if (shouldExit) {
            triggerDisconnectAndExit()
        }
    }

    private fun triggerDisconnectAndExit() {
        _carWasConnectedInSession.value = false
        _shouldExitApp.value = true
        onDisconnectAndExitRequested?.invoke()
    }

    fun acknowledgeExitHandled() {
        _shouldExitApp.value = false
    }

    fun resetSessionLifecycleForTest() {
        _carSessionActive.value = false
        _carWasConnectedInSession.value = false
        _tripCompleted.value = false
        _tripCompletedLiveData.postValue(false)
        _shouldExitApp.value = false
        _activeDestination.value = null
        _instantMuteUntilMs.value = null
        _visibleHeatmapBands.value = RadarBandFilterGroup.ALL_BANDS
        _heatmapFilterMode.value = HeatmapFilterMode.ALL
    }

    fun triggerSabrePollNow() {
        onPollSabreNowRequested?.invoke()
    }
}
