package com.example.phone

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.RadarHudApplication
import com.example.ai.DriveThreatBrief
import com.example.audio.AlertAudioManager
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteZoneEntity
import com.example.db.RejectedSuggestionEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.AutoMuteSuggestion
import com.example.heatmap.ChartTimeWindow
import com.example.heatmap.HeatmapAlertGroup
import com.example.heatmap.HeatmapClusterSignature
import com.example.heatmap.HeatmapSpatialCluster
import com.example.heatmap.HomeWorkTileIntersection
import com.example.heatmap.ImportedIntelPackRecord
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackDocument
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelPackImportOptions
import com.example.heatmap.IntelPackImportResult
import com.example.heatmap.IntelPackPreviewSummary
import com.example.heatmap.IntelRoadFilter
import com.example.heatmap.IntelSharePrefs
import com.example.heatmap.IntelTileCountSummary
import com.example.heatmap.MergeBackupPlan
import com.example.heatmap.RadarFrequencySeries
import com.example.overlays.MapOverlaysRepository
import com.example.service.NavigatorHolder
import com.example.service.PlacesAutocompleteRepository
import com.example.service.RadarForegroundService
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.AlertEncounter
import com.example.state.CrowdVoteType
import com.example.state.DeadReckoningState
import com.example.state.FavoriteDestination
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.GeoLockoutRule
import com.example.state.HeatMapCluster
import com.example.state.HeatmapBandQuickFilter
import com.example.state.HeatmapFilterMode
import com.example.state.HeatmapTimeWindow
import com.example.state.HomeGarageParkingOrientation
import com.example.state.LatLngPoint
import com.example.state.ParkedVehiclePin
import com.example.state.PoiCategory
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarBandFilterGroup
import com.example.state.RadarCommand
import com.example.state.RadarHudSettings
import com.example.state.RecentDestinationsStore
import com.example.state.RouteDestination
import com.example.state.RoutePoi
import com.example.state.SabreAlertType
import com.example.state.SabreHeatZone
import com.example.state.SabreHistoricalAlert
import com.example.state.ActiveTelemetryGauge
import com.example.state.DetectorSessionMode
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.SettingsStore
import com.example.state.StandaloneLockoutCue
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.state.TripSummary
import com.example.state.UnidenSensitivityMode
import com.example.state.VehicleProfile
import com.example.state.VehicleStripeStyle
import com.example.trip.TripSummaryStore
import com.example.auto.CarHardwareChannel
import com.example.auto.CarHardwareChannelSnapshot
import com.example.auto.CarHardwareSnoopLogger
import com.example.uniden.BlePacketLogger
import com.example.uniden.UnidenR8BleManager
import com.example.service.ExternalRoadControlNode
import com.example.service.MapTileCacheManager
import com.example.service.OverpassRoadControlProvider
import com.example.service.RoadControlFetchRequest
import com.example.service.RoadControlLearningEngine
import com.example.service.TrafficCameraRepository
import com.example.service.sanitizeRoadControlRadiusMi
import com.example.state.RoadControlType
import com.example.state.TwistyDetourCap
import com.example.state.TwistyLevel
import com.example.state.buildRoadControlSyncStateFromResult
import com.example.state.sanitizeMapTileCacheMaxMb
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.service.MasterBackupManager
import com.example.service.MasterBackupSummary
import com.example.voice.VoiceCommandCoordinator
import com.example.voice.VoiceListeningState
import java.io.File
import java.io.IOException
import java.util.LinkedHashSet
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

data class ShareIntelUiState(
    val isShareIntelMode: Boolean = false,
    val selectedTileIds: Set<String> = emptySet(),
    val tileCounts: Map<String, IntelTileCountSummary> = emptyMap(),
    val prefs: IntelSharePrefs = IntelSharePrefs(
        contributorHandle = IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE,
        exportAnonymously = false
    ),
    val importedPacks: List<ImportedIntelPackRecord> = emptyList(),
    val roadFilter: IntelRoadFilter = IntelRoadFilter.ALL_ROADS,
    val homeWorkIntersection: HomeWorkTileIntersection = HomeWorkTileIntersection()
)

data class PermissionStatusSnapshot(
    val fineLocationGranted: Boolean,
    val bluetoothScanGranted: Boolean,
    val bluetoothConnectGranted: Boolean,
    val postNotificationsGranted: Boolean,
    val recordAudioGranted: Boolean,
    val carFuelGranted: Boolean = true,
    val carMileageGranted: Boolean = true
) {
    val allCarDataGranted: Boolean
        get() = carFuelGranted && carMileageGranted

    val allNonCarCoreGranted: Boolean
        get() = fineLocationGranted && bluetoothScanGranted && bluetoothConnectGranted &&
            postNotificationsGranted && recordAudioGranted

    val allCoreGranted: Boolean
        get() = allNonCarCoreGranted && carFuelGranted && carMileageGranted

    val canStartForegroundService: Boolean
        get() = fineLocationGranted || (bluetoothScanGranted && bluetoothConnectGranted)
}

/**
 * Pure-JVM builder returning the exact phone startup and first-run runtime permissions for [sdkInt].
 * Unconditionally includes [CarHardwareSnoopLogger.PERMISSION_CAR_FUEL] and
 * [CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE] while strictly excluding
 * [CarHardwareSnoopLogger.PERMISSION_CAR_SPEED] (Android 15+ Issue 392934344 SecurityException).
 */
internal fun buildRequiredPhoneStartupPermissions(sdkInt: Int): List<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    if (sdkInt >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
    add(Manifest.permission.RECORD_AUDIO)
    add(CarHardwareSnoopLogger.PERMISSION_CAR_FUEL)
    add(CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE)
}

data class PlacePredictionItem(
    val placeId: String,
    val primaryText: String,
    val secondaryText: String,
    val distanceText: String? = null,
    val distanceMeters: Int? = null,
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

data class DiagnosticBundleExportUiState(
    val isExporting: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

enum class MasterBackupOperation {
    EXPORT,
    RESTORE
}

data class MasterBackupUiState(
    val isWorking: Boolean = false,
    val activeOperation: MasterBackupOperation? = null,
    val includeApiKeys: Boolean = true,
    val lastOperation: MasterBackupOperation? = null,
    val lastSummary: MasterBackupSummary? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)

data class CopilotExchange(
    val id: Long = System.nanoTime(),
    val question: String,
    val answer: String,
    val isError: Boolean = false
)

/**
 * Facade ViewModel bridging phone UI tabs with [RadarAppState], [RadarForegroundService],
 * and cohesive domain delegates ([HeatmapViewModelDelegate], [NavigationSearchDelegate], [AiCopilotDelegate]).
 */
class RadarHudViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        const val ACTION_MUTE_BOGEY = "com.aistudio.radarhud.v8k2n.action.MUTE_BOGEY"
        const val ACTION_LOCKOUT_SIGNAL = "com.aistudio.radarhud.v8k2n.action.LOCKOUT_SIGNAL"

        internal fun buildRequiredPhoneStartupPermissions(sdkInt: Int): List<String> =
            com.example.phone.buildRequiredPhoneStartupPermissions(sdkInt)
    }

    private val settingsStore = SettingsStore(application)
    private val tripSummaryStore = TripSummaryStore(application)
    private val recentDestinationsStore = RecentDestinationsStore(application)
    private val favoriteDestinationsStore = FavoriteDestinationsStore(application)
    private val alertDbRepository = AlertDatabaseRepository.getInstance(application)
    private val placesRepository = PlacesAutocompleteRepository(application)
    private val sabreClientLazy = lazy { com.example.sabre.SabreClient(application) }
    private val sabreClient: com.example.sabre.SabreClient get() = sabreClientLazy.value
    private val audioManagerLazy = lazy { AlertAudioManager(application) }
    private val audioManager: AlertAudioManager get() = audioManagerLazy.value
    private val fallbackVoiceCoordinatorLazy = lazy {
        VoiceCommandCoordinator(application, viewModelScope, audioManager)
    }
    private val fallbackVoiceCoordinator: VoiceCommandCoordinator get() = fallbackVoiceCoordinatorLazy.value

    internal fun isAudioManagerInitializedForTest(): Boolean = audioManagerLazy.isInitialized()

    @Volatile
    private var standaloneRoadControlSyncJob: Job? = null

    @Volatile
    private var mapTileCacheTrimJob: Job? = null

    private fun roadControlDiskCacheFile(): File = File(
        getApplication<Application>().filesDir,
        RoadControlLearningEngine.OSM_ROAD_CONTROLS_CACHE_FILENAME
    )

    private fun ignoredStopSignsFile(): File = File(
        getApplication<Application>().filesDir,
        RoadControlLearningEngine.IGNORED_STOP_SIGNS_FILENAME
    )

    val serviceRunning = RadarAppState.serviceRunning
    val userStoppedService = RadarAppState.userStoppedService
    val navSdkStatus = RadarAppState.navSdkStatus
    val navSdkMessage = RadarAppState.navSdkMessage
    val unidenConnectionState = RadarAppState.unidenConnectionState
    val detectorSessionMode = RadarAppState.detectorSessionMode
    val wasDetectorConnectedThisSession = RadarAppState.wasDetectorConnectedThisSession
    val vehicleProfiles = RadarAppState.vehicleProfiles
    val activeVehicleProfile = RadarAppState.activeVehicleProfile
    val parkedVehiclePin: StateFlow<ParkedVehiclePin?> = RadarAppState.parkedVehiclePin
    val homeGarageOrientationPromptVehicleId: StateFlow<String?> =
        RadarAppState.homeGarageOrientationPromptVehicleId
    val evTelemetryState = RadarAppState.evTelemetryState
    val carHardwareIsElectric = RadarAppState.carHardwareIsElectric
    val connectedVehicleIdentity = RadarAppState.connectedVehicleIdentity

    fun estimateRouteEvUsage(
        distanceMeters: Int,
        useMetricUnits: Boolean = settings.value.useMetricUnits
    ): com.example.state.EvRangeEstimator.RouteEvUsageEstimate? =
        RadarAppState.estimateRouteEvUsage(
            distanceMeters = distanceMeters,
            useMetricUnits = useMetricUnits
        )
    val passengerOverrideConfirmed = RadarAppState.passengerOverrideConfirmed
    val ambientWeather = RadarAppState.ambientWeather
    val activeRadarAlert = RadarAppState.activeRadarAlert
    val r8Muted = RadarAppState.r8Muted
    val pairedDevices = RadarAppState.pairedDevices
    val isScanningBle = RadarAppState.isScanningBle
    val scannedBleDevices = RadarAppState.scannedBleDevices
    val telemetryStats = RadarAppState.telemetryStats
    val sabreStatus = RadarAppState.sabreStatus
    val sabrePluginPackage = RadarAppState.sabrePluginPackage
    val isWzSabreInstalled: StateFlow<Boolean> = RadarAppState.isWzSabreInstalled
    val dismissedSabreAlertIds: StateFlow<Set<String>> = RadarAppState.dismissedSabreAlertIds
    val sabreDiagnostic = RadarAppState.sabreDiagnostic
    val sabreIpcDiagnostics = RadarAppState.sabreIpcDiagnostics
    val lastSabrePollMs = RadarAppState.lastSabrePollMs
    val tomTomApiHealth = RadarAppState.tomTomApiHealth
    val aiTriageHealth = RadarAppState.aiTriageHealth
    val aiModelOverrides: StateFlow<com.example.state.AiModelOverrides> = RadarAppState.aiModelOverrides
    val aiCopilotModelId: StateFlow<String> = RadarAppState.aiCopilotModelId
    val aiTaggingModelId: StateFlow<String> = RadarAppState.aiTaggingModelId
    val banditModePreferences: StateFlow<com.example.state.BanditModePreferences> = RadarAppState.banditModePreferences
    val banditModeEnabled: StateFlow<Boolean> = RadarAppState.banditModeEnabled
    val banditCarAvatarEnabled: StateFlow<Boolean> = RadarAppState.banditCarAvatarEnabled
    val banditAlertFlashesEnabled: StateFlow<Boolean> = RadarAppState.banditAlertFlashesEnabled
    val banditVoicePromptsEnabled: StateFlow<Boolean> = RadarAppState.banditVoicePromptsEnabled
    val banditRogerBeepEnabled: StateFlow<Boolean> = RadarAppState.banditRogerBeepEnabled
    val cockpitThemeState: StateFlow<com.example.theme.CockpitThemeState> = RadarAppState.cockpitThemeState
    val activeCockpitTheme: StateFlow<com.example.theme.CockpitThemeSpec> = RadarAppState.activeCockpitTheme
    val pitWallPreferences: StateFlow<com.example.theme.PitWallPreferences> = RadarAppState.pitWallPreferences
    val pitWallCarAvatarEnabled: StateFlow<Boolean> = RadarAppState.pitWallCarAvatarEnabled
    val pitWallRaceClass: StateFlow<com.example.theme.PitWallRaceClass> = RadarAppState.pitWallRaceClass
    val pitWallLiveryIndex: StateFlow<Int> = RadarAppState.pitWallLiveryIndex
    val pitWallCarNumber: StateFlow<String> = RadarAppState.pitWallCarNumber
    val topHudFontScale: StateFlow<Float> = RadarAppState.topHudFontScale
    val playCompliantAaLayoutEnabled: StateFlow<Boolean> = RadarAppState.playCompliantAaLayoutEnabled

    private val cockpitThemeRepository = com.example.theme.CockpitThemeRepository(application, settingsStore)
    private val cockpitThemePersistenceQueue =
        kotlinx.coroutines.channels.Channel<suspend () -> Unit>(
            kotlinx.coroutines.channels.Channel.UNLIMITED
        )

    private val _themeImportDialogResult = MutableStateFlow<com.example.theme.ThemeImportResult?>(null)
    val themeImportDialogResult: StateFlow<com.example.theme.ThemeImportResult?> = _themeImportDialogResult.asStateFlow()

    private val _isImportingTheme = MutableStateFlow(false)
    val isImportingTheme: StateFlow<Boolean> = _isImportingTheme.asStateFlow()

    val filteredSabreAlerts = RadarAppState.filteredSabreAlerts
    val rawSabreAlerts = RadarAppState.rawSabreAlerts
    val filterMode = RadarAppState.filterMode
    val currentSpeedMph = RadarAppState.currentSpeedMph
    val speedLimitMph = RadarAppState.speedLimitMph
    val currentLocation = RadarAppState.currentLocation
    val activeDestination = RadarAppState.activeDestination
    val navStepPreview = RadarAppState.navStepPreview
    val settings = RadarAppState.settings
    val driverMode = RadarAppState.driverMode
    val driverModeProfiles = RadarAppState.driverModeProfiles
    val activityLog = RadarAppState.activityLog
    val activeTrip = RadarAppState.activeTrip
    val carSessionActive = RadarAppState.carSessionActive
    val carWasConnectedInSession = RadarAppState.carWasConnectedInSession
    val aaViewportDiagnostics: StateFlow<AaViewportDiagnosticsSnapshot?> =
        RadarAppState.aaViewportDiagnostics
    val isPassengerMotionLocked: StateFlow<Boolean> = RadarAppState.isPassengerMotionLocked
    val tripCompleted = RadarAppState.tripCompleted

    val tripHistory: StateFlow<List<TripSummary>> = tripSummaryStore.tripHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val voiceState: StateFlow<VoiceListeningState> = RadarAppState.voiceState
    val recentR8Telemetry = RadarAppState.recentR8Telemetry
    val r8ThreatSummaryState = RadarAppState.r8ThreatSummaryState
    val routePoints = RadarAppState.routePoints
    val routeAlternatives = RadarAppState.routeAlternatives
    val selectedRouteIndex = RadarAppState.selectedRouteIndex
    val activeRoutePlan = RadarAppState.activeRoutePlan
    val activeRouteStepIndex = RadarAppState.activeRouteStepIndex
    val intersectionThumbnails = RadarAppState.intersectionThumbnails
    val routePois = RadarAppState.routePois
    val activePitStop = RadarAppState.activePitStop
    val trafficSavingsNotice = RadarAppState.trafficSavingsNotice
    val routingFallbackNotice = RadarAppState.routingFallbackNotice
    val currentRoadName = RadarAppState.currentRoadName
    val trafficIncidents = RadarAppState.trafficIncidents
    val favoriteEtas = RadarAppState.favoriteEtas
    val heatmapFilterMode = RadarAppState.heatmapFilterMode
    val visibleHeatmapBands = RadarAppState.visibleHeatmapBands
    val instantMuteUntilMs = RadarAppState.instantMuteUntilMs
    val activeBogeyCount = RadarAppState.activeBogeyCount
    val activeTrackedBogeys = RadarAppState.activeTrackedBogeys
    val activeNormalizedBogeys = RadarAppState.activeNormalizedBogeys
    val activeDetectorCapabilities = RadarAppState.activeDetectorCapabilities
    val detectorAdapterState = RadarAppState.detectorAdapterState
    val v1AnalyzerMode = RadarAppState.v1AnalyzerMode
    val activeInstantOn = RadarAppState.activeInstantOn
    val activeAlertSuppressionReason = RadarAppState.activeAlertSuppressionReason
    val aircraftTargets = RadarAppState.aircraftTargets
    val upcomingHotspotWarning = RadarAppState.upcomingHotspotWarning
    val isTaggingEncounters = RadarAppState.isTaggingEncounters
    val lastR8CommandFeedback = RadarAppState.lastR8CommandFeedback
    val enforcementRisk = RadarAppState.enforcementRisk
    val threatRouteSegments = RadarAppState.threatRouteSegments
    val unidenAutomation = RadarAppState.unidenAutomation
    val averageSpeedZone = RadarAppState.averageSpeedZone
    val pollingModeState = RadarAppState.pollingModeState
    val drivingEnvironmentMode = RadarAppState.drivingEnvironmentMode
    val mutedAlertDeadlines = RadarAppState.mutedAlertDeadlines
    val breadcrumbs7Day = RadarAppState.breadcrumbs7Day
    val breadcrumbSegmentCount = RadarAppState.breadcrumbSegmentCount
    val freeDriveLocationInfo = RadarAppState.freeDriveLocationInfo
    val trafficCameras = RadarAppState.trafficCameras
    val activeCameraAlert = RadarAppState.activeCameraAlert
    val trafficCameraDbStatus: StateFlow<com.example.state.TrafficCameraDbStatus> = RadarAppState.trafficCameraDbStatus
    val learnedRoadControls: StateFlow<List<com.example.state.LearnedRoadControl>> = RadarAppState.learnedRoadControls
    val upcomingRoadControls: StateFlow<List<com.example.state.UpcomingRoadControl>> = RadarAppState.upcomingRoadControls
    val roadControlCacheSyncState: StateFlow<com.example.state.RoadControlCacheSyncState> =
        RadarAppState.roadControlCacheSyncState
    val hasCompletedFirstInstallSetup: StateFlow<Boolean> = RadarAppState.hasCompletedFirstInstallSetup

    val gpsLossZones = RadarAppState.gpsLossZones
    val gpsLossMuteState = RadarAppState.gpsLossMuteState
    val activeStandaloneLockoutCue: StateFlow<StandaloneLockoutCue?> = RadarAppState.activeStandaloneLockoutCue
    val performanceSummary = RadarAppState.performanceSummary
    val speedSourceSnapshot = RadarAppState.speedSourceSnapshot
    val deadReckoningState = RadarAppState.deadReckoningState
    val telemetryGaugeState = RadarAppState.telemetryGaugeState
    val telemetryLogStorageStats = RadarAppState.telemetryLogStorageStats
    val activePersistentSabreBanner = RadarAppState.activePersistentSabreBanner
    val activeThreatUiState = RadarAppState.activeThreatUiState
    val isSimulationLoopActive = RadarAppState.isSimulationLoopActive
    val bleHexPackets = BlePacketLogger.entries
    val bleBufferUsedBytes = BlePacketLogger.bufferUsedBytes
    val bleHexPaused = BlePacketLogger.isPaused
    val bleTotalPacketsCaptured = BlePacketLogger.totalPacketsCaptured
    val bleVerboseRawDebug = BlePacketLogger.verboseRawBleDebugLogging
    val carHardwareSnoopEnabled: StateFlow<Boolean> = CarHardwareSnoopLogger.enabled
    val carHardwareSnoopBufferUsedBytes: StateFlow<Long> = CarHardwareSnoopLogger.bufferUsedBytes
    val carHardwareSnoopChannelStates: StateFlow<Map<CarHardwareChannel, CarHardwareChannelSnapshot>> =
        CarHardwareSnoopLogger.channelStates
    val apiKeyVaultState: StateFlow<com.example.service.ApiKeyVaultState> = com.example.service.ApiKeyVault.state
    val diagnosticExportSanitized: StateFlow<Boolean> = RadarAppState.diagnosticExportSanitized

    private val _diagnosticBundleExportState = MutableStateFlow(DiagnosticBundleExportUiState())
    val diagnosticBundleExportState: StateFlow<DiagnosticBundleExportUiState> =
        _diagnosticBundleExportState.asStateFlow()

    private val _masterBackupState = MutableStateFlow(MasterBackupUiState())
    val masterBackupState: StateFlow<MasterBackupUiState> = _masterBackupState.asStateFlow()

    private val _pendingExpandApiKeysSection = MutableStateFlow(false)
    val pendingExpandApiKeysSection: StateFlow<Boolean> = _pendingExpandApiKeysSection.asStateFlow()

    fun requestExpandApiKeysSection() {
        _pendingExpandApiKeysSection.value = true
    }

    fun consumeExpandApiKeysSection() {
        _pendingExpandApiKeysSection.value = false
    }

    private val _pendingExpandMapCamerasSection = MutableStateFlow(false)
    val pendingExpandMapCamerasSection: StateFlow<Boolean> = _pendingExpandMapCamerasSection.asStateFlow()

    fun requestExpandMapCamerasSection() {
        _pendingExpandMapCamerasSection.value = true
    }

    fun consumeExpandMapCamerasSection() {
        _pendingExpandMapCamerasSection.value = false
    }

    suspend fun validateAndSaveGeminiApiKey(rawKey: String): com.example.service.ApiKeyVerificationStatus =
        com.example.service.ApiKeyVault.validateAndSaveGeminiApiKey(rawKey)

    suspend fun validateActiveGeminiApiKey(): com.example.service.ApiKeyVerificationStatus =
        com.example.service.ApiKeyVault.validateGeminiKey()

    fun clearGeminiApiKey(): Boolean =
        com.example.service.ApiKeyVault.clearGeminiApiKey()

    suspend fun validateAndSaveTomTomApiKey(rawKey: String): com.example.service.ApiKeyVerificationStatus =
        com.example.service.ApiKeyVault.validateAndSaveTomTomApiKey(rawKey)

    suspend fun validateActiveTomTomApiKey(): com.example.service.ApiKeyVerificationStatus =
        com.example.service.ApiKeyVault.validateTomTomKey()

    fun clearTomTomApiKey(): Boolean =
        com.example.service.ApiKeyVault.clearTomTomApiKey()

    fun addCustomApiKey(name: String, key: String): Result<com.example.service.CustomApiKeyEntry> =
        com.example.service.ApiKeyVault.addCustomKey(name, key)

    fun updateCustomApiKey(id: String, name: String, key: String): Result<com.example.service.CustomApiKeyEntry> =
        com.example.service.ApiKeyVault.updateCustomKey(id, name, key)

    fun removeCustomApiKey(id: String): Boolean =
        com.example.service.ApiKeyVault.removeCustomKey(id)

    private val _sessionExportStorageStats = MutableStateFlow(
        com.example.service.SessionGeospatialExporter.SessionExportStorageStats()
    )
    val sessionExportStorageStats: StateFlow<com.example.service.SessionGeospatialExporter.SessionExportStorageStats> =
        _sessionExportStorageStats.asStateFlow()

    private val heatmapDelegate = HeatmapViewModelDelegate(
        scope = viewModelScope,
        alertDbRepository = alertDbRepository,
        settings = settings,
        saveSettings = ::saveSettings,
        appContext = application.applicationContext
    )

    private val navSearchDelegate = NavigationSearchDelegate(
        application = application,
        scope = viewModelScope,
        settingsStore = settingsStore,
        recentDestinationsStore = recentDestinationsStore,
        favoriteDestinationsStore = favoriteDestinationsStore,
        placesRepository = placesRepository
    )

    fun dismissPrimaryThreat(): String? {
        val primary = RadarAppState.activeThreatUiState.value.primaryThreat ?: return null
        return RadarAppState.dismissPrimaryThreatOnTap(primary)
    }

    private val aiDelegate = AiCopilotDelegate(
        application = application,
        scope = viewModelScope,
        alertDbRepository = alertDbRepository,
        alertEncountersProvider = { heatmapDelegate.alertEncounters.value }
    )

    // Delegated Heatmap & Lockout StateFlows
    val autoMuteZones: StateFlow<List<AutoMuteZoneEntity>> get() = heatmapDelegate.autoMuteZones
    val rejectedSuggestions: StateFlow<List<RejectedSuggestionEntity>> get() = heatmapDelegate.rejectedSuggestions
    val alertEncounters: StateFlow<List<AlertEncounter>> get() = heatmapDelegate.alertEncounters
    val activeRadarEncounters: StateFlow<List<AlertEncounter>> get() = heatmapDelegate.activeRadarEncounters
    val filteredHeatmapEncounters: StateFlow<List<AlertEncounter>> get() = heatmapDelegate.filteredHeatmapEncounters
    val heatmapClusters: StateFlow<List<HeatMapCluster>> get() = heatmapDelegate.heatmapClusters
    val sabreHistoricalAlerts: StateFlow<List<SabreHistoricalAlert>> get() = heatmapDelegate.sabreHistoricalAlerts
    val activeSabreHistory: StateFlow<List<SabreHistoricalAlert>> get() = heatmapDelegate.activeSabreHistory
    val sabreEnforcementOnly: StateFlow<Boolean> get() = heatmapDelegate.sabreEnforcementOnly
    val filteredSabreHistory: StateFlow<List<SabreHistoricalAlert>> get() = heatmapDelegate.filteredSabreHistory
    val sabreHeatZones: StateFlow<List<SabreHeatZone>> get() = heatmapDelegate.sabreHeatZones
    val heatmapTimeWindow: StateFlow<HeatmapTimeWindow> get() = heatmapDelegate.heatmapTimeWindow
    val heatmapBandQuickFilter: StateFlow<HeatmapBandQuickFilter> get() = heatmapDelegate.heatmapBandQuickFilter
    val showMutedHeatmapAlerts: StateFlow<Boolean> get() = heatmapDelegate.showMutedHeatmapAlerts
    val showHeatmapCountCircles: StateFlow<Boolean> get() = heatmapDelegate.showHeatmapCountCircles
    val showMuteZonesOverlay: StateFlow<Boolean> get() = heatmapDelegate.showMuteZonesOverlay
    val showRoadControlsOverlay: StateFlow<Boolean> get() = heatmapDelegate.showRoadControlsOverlay
    val heatmapRoadControlPins: StateFlow<List<com.example.state.HeatmapRoadControlPin>>
        get() = heatmapDelegate.heatmapRoadControlPins
    val verifiedManualRoadControlPins: StateFlow<List<com.example.state.HeatmapRoadControlPin>>
        get() = heatmapDelegate.verifiedManualRoadControlPins
    val filteredDisplayRadarEncounters: StateFlow<List<AlertEncounter>> get() = heatmapDelegate.filteredDisplayRadarEncounters
    val filteredDisplaySabreHistory: StateFlow<List<SabreHistoricalAlert>> get() = heatmapDelegate.filteredDisplaySabreHistory
    val spatialHeatmapClusters: StateFlow<List<HeatmapSpatialCluster>> get() = heatmapDelegate.spatialHeatmapClusters
    val heatmapAlertGroups: StateFlow<List<HeatmapAlertGroup>> get() = heatmapDelegate.heatmapAlertGroups
    val autoMuteSuggestions: StateFlow<List<AutoMuteSuggestion>> get() = heatmapDelegate.autoMuteSuggestions
    val total30DayAlertsCount: StateFlow<Int> get() = heatmapDelegate.total30DayAlertsCount
    val totalRetainedAlertsCount: StateFlow<Int> get() = heatmapDelegate.total30DayAlertsCount
    val chartTimeWindow: StateFlow<ChartTimeWindow> get() = heatmapDelegate.chartTimeWindow
    val radarFrequencySeries: StateFlow<RadarFrequencySeries> get() = heatmapDelegate.radarFrequencySeries
    val lockoutRules: StateFlow<List<GeoLockoutRule>> get() = heatmapDelegate.lockoutRules

    private val _isShareIntelMode = MutableStateFlow(false)
    val intelSharePrefs: StateFlow<IntelSharePrefs> get() = heatmapDelegate.intelSharePrefs
    val selectedIntelExportTileIds: StateFlow<Set<String>> get() = heatmapDelegate.selectedIntelExportTileIds
    val importedIntelPacks: StateFlow<List<ImportedIntelPackRecord>> get() = heatmapDelegate.importedIntelPacks
    val exportableIntelTileSummaries: StateFlow<List<IntelTileCountSummary>>
        get() = heatmapDelegate.exportableIntelTileSummaries
    val intelExportRoadFilter: StateFlow<IntelRoadFilter>
        get() = heatmapDelegate.intelExportRoadFilter
    val shareIntelUiState: StateFlow<ShareIntelUiState> =
        combine(
            combine(
                _isShareIntelMode,
                heatmapDelegate.selectedIntelExportTileIds,
                heatmapDelegate.exportableIntelTileSummaries,
                heatmapDelegate.intelSharePrefs,
                heatmapDelegate.importedIntelPacks
            ) { inMode, selectedIds, summaries, prefs, packs ->
                ShareIntelUiState(
                    isShareIntelMode = inMode,
                    selectedTileIds = selectedIds,
                    tileCounts = summaries.associateBy { it.tileId },
                    prefs = prefs,
                    importedPacks = packs
                )
            },
            heatmapDelegate.intelExportRoadFilter,
            favoriteDestinations
        ) { baseState, roadFilter, favorites ->
            baseState.copy(
                roadFilter = roadFilter,
                homeWorkIntersection = IntelPackCodec.computeHomeWorkTileIntersection(
                    selectedTileIds = baseState.selectedTileIds,
                    favorites = favorites
                )
            )
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), ShareIntelUiState())

    // Delegated Navigation & Search StateFlows
    val recentDestinations: StateFlow<List<RouteDestination>> get() = navSearchDelegate.recentDestinations
    val favoriteDestinations: StateFlow<List<FavoriteDestination>> get() = navSearchDelegate.favoriteDestinations
    val searchQuery: StateFlow<String> get() = navSearchDelegate.searchQuery
    val predictions: StateFlow<List<PlacePredictionItem>> get() = navSearchDelegate.predictions
    val searchMessage: StateFlow<String?> get() = navSearchDelegate.searchMessage
    val isSearching: StateFlow<Boolean> get() = navSearchDelegate.isSearching

    // Delegated AI & Co-Pilot StateFlows
    val aiBriefState: StateFlow<AiBriefUiState> get() = aiDelegate.aiBriefState
    val copilotState: StateFlow<CopilotUiState> get() = aiDelegate.copilotState
    val copilotHistory: StateFlow<List<CopilotExchange>> get() = aiDelegate.copilotHistory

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

    /**
     * Reactive per-alert remaining mute seconds map so leaf alert cards never read wall-clock
     * timers inline during composition.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val alertMuteRemainingSecMap: StateFlow<Map<String, Int>> =
        mutedAlertDeadlines.transformLatest { deadlines ->
            if (deadlines.isEmpty()) {
                emit(emptyMap())
            } else {
                while (true) {
                    val now = System.currentTimeMillis()
                    val remaining = buildMap {
                        deadlines.forEach { (id, untilMs) ->
                            val sec = ((untilMs - now + 999L) / 1_000L).toInt().coerceAtLeast(0)
                            if (sec > 0) put(id, sec)
                        }
                    }
                    emit(remaining)
                    if (remaining.isEmpty()) {
                        RadarAppState.enforceMuteExpirations(now)
                        break
                    }
                    delay(500L)
                }
            }
        }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyMap())

    private val _permissions = MutableStateFlow(readPermissionsSnapshot())
    val permissions: StateFlow<PermissionStatusSnapshot> = _permissions.asStateFlow()

    init {
        VoiceCommandCoordinator.onAiBriefUiRequested = { generateAiDriveBrief() }
        VoiceCommandCoordinator.onCopilotUiRequested = { question -> askCopilot(question) }
        viewModelScope.launch {
            settingsStore.vehicleProfilesFlow.collect { savedProfiles ->
                RadarAppState.updateVehicleProfiles(savedProfiles)
            }
        }
        // Strictly read-only hydration of persisted per-vehicle parked pins so standalone phone
        // launches display saved pins without ever auto-saving or clearing them.
        viewModelScope.launch {
            settingsStore.parkedVehiclePinsFlow.collect { /* hydrated in flow map */ }
        }
        viewModelScope.launch {
            settingsStore.settingsFlow.collect { saved ->
                val gpsPreserved = RadarAppState.preserveFresherInMemoryGpsFix(
                    loaded = saved,
                    currentInMemory = RadarAppState.settings.value
                )
                val effectiveProfile = RadarAppState.resolveEffectiveProfileForSettingsProjection()
                val merged = if (effectiveProfile != null) {
                    RadarAppState.projectProfileAppearanceOntoSettings(gpsPreserved, effectiveProfile)
                } else {
                    gpsPreserved
                }
                RadarAppState.updateSettings(merged)
            }
        }
        viewModelScope.launch {
            settingsStore.driverModeStateFlow.collect { modeState ->
                RadarAppState.updateDriverModeState(modeState)
            }
        }
        val aiModelVersionBeforeLoad = RadarAppState.currentAiModelMutationVersion()
        var isFirstAiModelEmission = true
        viewModelScope.launch {
            settingsStore.aiModelOverridesFlow.collect { overrides ->
                if (isFirstAiModelEmission) {
                    isFirstAiModelEmission = false
                    RadarAppState.hydrateAiModelOverridesIfUnchanged(aiModelVersionBeforeLoad, overrides)
                } else {
                    RadarAppState.updateAiModelOverrides(overrides)
                }
            }
        }
        val banditModeVersionBeforeLoad = RadarAppState.currentBanditModeMutationVersion()
        var isFirstBanditModeEmission = true
        viewModelScope.launch {
            settingsStore.banditModePreferencesFlow.collect { banditPrefs ->
                if (isFirstBanditModeEmission) {
                    isFirstBanditModeEmission = false
                    RadarAppState.hydrateBanditModePreferencesIfUnchanged(banditModeVersionBeforeLoad, banditPrefs)
                } else {
                    RadarAppState.updateBanditModePreferences(banditPrefs)
                }
            }
        }
        val cockpitThemeVersionBeforeLoad = RadarAppState.currentCockpitThemeMutationVersion()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                cockpitThemeRepository.hydrate(expectedMutationVersion = cockpitThemeVersionBeforeLoad)
            }
            for (task in cockpitThemePersistenceQueue) {
                runCatching { task() }
            }
        }
        val pitWallVersionBeforeLoad = RadarAppState.currentPitWallMutationVersion()
        var isFirstPitWallEmission = true
        viewModelScope.launch {
            settingsStore.pitWallPreferencesFlow.collect { pitPrefs ->
                if (isFirstPitWallEmission) {
                    isFirstPitWallEmission = false
                    RadarAppState.hydratePitWallPreferencesIfUnchanged(pitWallVersionBeforeLoad, pitPrefs)
                } else {
                    RadarAppState.updatePitWallPreferences(pitPrefs)
                }
            }
        }
        val topHudFontScaleVersionBeforeLoad = RadarAppState.currentTopHudFontScaleMutationVersion()
        var isFirstTopHudFontScaleEmission = true
        viewModelScope.launch {
            settingsStore.topHudFontScaleFlow.collect { scale ->
                if (isFirstTopHudFontScaleEmission) {
                    isFirstTopHudFontScaleEmission = false
                    RadarAppState.hydrateTopHudFontScaleIfUnchanged(topHudFontScaleVersionBeforeLoad, scale)
                } else {
                    RadarAppState.updateTopHudFontScale(scale)
                }
            }
        }
        val playCompliantVersionBeforeLoad = RadarAppState.currentPlayCompliantAaLayoutMutationVersion()
        var isFirstPlayCompliantEmission = true
        viewModelScope.launch {
            settingsStore.playCompliantAaLayoutEnabledFlow.collect { enabled ->
                if (isFirstPlayCompliantEmission) {
                    isFirstPlayCompliantEmission = false
                    RadarAppState.hydratePlayCompliantAaLayoutEnabledIfUnchanged(
                        playCompliantVersionBeforeLoad,
                        enabled
                    )
                } else {
                    RadarAppState.updatePlayCompliantAaLayoutEnabled(enabled)
                }
            }
        }
        val diagnosticExportSanitizedVersionBeforeLoad =
            RadarAppState.currentDiagnosticExportSanitizedMutationVersion()
        var isFirstDiagnosticExportSanitizedEmission = true
        viewModelScope.launch {
            settingsStore.diagnosticExportSanitizedFlow.collect { sanitized ->
                if (isFirstDiagnosticExportSanitizedEmission) {
                    isFirstDiagnosticExportSanitizedEmission = false
                    RadarAppState.hydrateDiagnosticExportSanitizedIfUnchanged(
                        diagnosticExportSanitizedVersionBeforeLoad,
                        sanitized
                    )
                } else {
                    RadarAppState.updateDiagnosticExportSanitized(sanitized)
                }
            }
        }
        viewModelScope.launch {
            favoriteDestinationsStore.favoriteDestinationsFlow.collect { saved ->
                RadarAppState.updateFavoriteDestinations(saved)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { alertDbRepository.ensureInitializedAndMigrated() }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val (trip1, trip2) = settingsStore.getPersistedTelemetryBuckets()
                RadarAppState.seedPersistedTelemetryBuckets(trip1 = trip1, trip2 = trip2)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val loaded = settingsStore.lastSeenAaViewportDiagnosticsFlow.firstOrNull()
                RadarAppState.hydrateLastSeenAaViewportDiagnosticsIfEmpty(loaded)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Fail closed if persisted AA viewport diagnostics cannot be read.
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (!RadarAppState.serviceRunning.value &&
                    RadarAppState.performanceSummary.value.allRuns.isEmpty()
                ) {
                    val runs = com.example.db.RadarAlertDatabase.getInstance(getApplication())
                        .performanceRunDao()
                        .getAllRuns()
                        .mapNotNull { it.toModel() }
                    if (runs.isNotEmpty()) {
                        val lastTripId = settingsStore.getLastPerformanceTripSessionId()
                        val engine = com.example.service.PerformanceTelemetryEngine().apply {
                            setUseMetricUnits(RadarAppState.settings.value.useMetricUnits)
                            seedPersistedRuns(
                                runs = runs,
                                lastTripSessionId = lastTripId,
                                holdAsLastTrip = true
                            )
                        }
                        RadarAppState.updatePerformanceSummary(engine.buildSummary())
                    }
                }
            }
        }
        viewModelScope.launch {
            settingsStore.trafficCameraDbStatusFlow.collect { status ->
                RadarAppState.updateTrafficCameraDbStatus(status)
            }
        }
        viewModelScope.launch {
            settingsStore.hasCompletedFirstInstallSetupFlow.collect { completed ->
                RadarAppState.updateHasCompletedFirstInstallSetup(completed)
            }
        }
        viewModelScope.launch {
            alertDbRepository.observeLearnedRoadControls().collect { entities ->
                val partition = RoadControlLearningEngine.partitionManualRoadControlOverrides(entities)
                val validOverrides = ArrayList<com.example.state.LearnedRoadControl>(
                    partition.activeOverrides.size + partition.tombstones.size
                )
                for (entity in partition.activeOverrides) {
                    validOverrides.add(RoadControlLearningEngine.toDomainModel(entity))
                }
                for (entity in partition.tombstones) {
                    validOverrides.add(RoadControlLearningEngine.toDomainModel(entity))
                }
                RadarAppState.updateLearnedRoadControls(validOverrides)
            }
        }
        viewModelScope.launch {
            serviceRunning.collect { running ->
                if (running) {
                    val activeJob = standaloneRoadControlSyncJob
                    standaloneRoadControlSyncJob = null
                    if (activeJob != null && activeJob.isActive) {
                        activeJob.cancel()
                        SettingsStore.updateRoadControlCacheSyncState { current ->
                            if (current.isSyncing) current.copy(isSyncing = false) else current
                        }
                    }
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!serviceRunning.value && RadarAppState.cachedOsmRoadControls.value.isEmpty()) {
                    val persistedLastSyncMs = try {
                        settingsStore.getRoadControlLastSyncEpochMs()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        0L
                    }
                    val diskNodes = RoadControlLearningEngine.loadPersistedExternalNodes(
                        roadControlDiskCacheFile()
                    )
                    if (!serviceRunning.value &&
                        diskNodes.isNotEmpty() &&
                        RadarAppState.cachedOsmRoadControls.value.isEmpty()
                    ) {
                        RadarAppState.updateCachedOsmRoadControls(
                            diskNodes.map { it.toCachedOsmRoadControl() }
                        )
                        var lightCount = 0
                        var stopCount = 0
                        for (i in diskNodes.indices) {
                            when (diskNodes[i].controlType) {
                                RoadControlType.TRAFFIC_LIGHT -> lightCount++
                                RoadControlType.STOP_SIGN -> stopCount++
                            }
                        }
                        SettingsStore.updateRoadControlCacheSyncState { current ->
                            if (current.isSyncing) {
                                current
                            } else {
                                current.copy(
                                    cachedTrafficLightCount = lightCount,
                                    cachedStopSignCount = stopCount,
                                    lastSyncEpochMs = maxOf(current.lastSyncEpochMs, persistedLastSyncMs)
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal startup disk hydration fallback.
            }
        }
        viewModelScope.launch {
            alertDbRepository.observeGpsLossMuteZones().collect { entities ->
                RadarAppState.updateGpsLossZones(entities.map { it.toModel() })
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.getHasCompletedFirstInstallSetup() }
            runCatching { settingsStore.ensureGarageInitializedOnce() }
            val persistedStatus = runCatching { settingsStore.getTrafficCameraDbStatus() }.getOrNull()
            runCatching {
                if (!RadarAppState.serviceRunning.value) {
                    val appCtx = getApplication<Application>()
                    val repo = com.example.service.TrafficCameraRepository(appCtx)
                    val cached = repo.loadCachedCameras()
                    if (RadarAppState.trafficCameras.value.isEmpty() && cached.isNotEmpty()) {
                        RadarAppState.updateTrafficCameras(cached)
                    }
                    val currentSettings = settingsStore.settingsFlow.first()
                    if (currentSettings.cameraWeeklyWifiAutoRefreshEnabled) {
                        val favorites = favoriteDestinationsStore.favoriteDestinationsFlow.first()
                        val center = com.example.service.CameraLocationResolver.resolveDownloadCenter(
                            currentLocation = RadarAppState.currentLocation.value,
                            favorites = favorites,
                            settings = currentSettings
                        )
                        if (center != null) {
                            val nowMs = System.currentTimeMillis()
                            val result = repo.maybeRefreshWeeklyOnWifi(
                                context = appCtx,
                                location = center.location,
                                radiusMiles = currentSettings.clampedCameraDownloadRadiusMi,
                                weeklyWifiAutoRefreshEnabled = true,
                                lastUpdatedMs = persistedStatus?.lastUpdatedMs ?: 0L,
                                cachedCameraCount = cached.size,
                                nowMs = nowMs,
                                replaceExisting = false
                            )
                            if (result != null && result.success) {
                                RadarAppState.updateTrafficCameras(result.cameras)
                                settingsStore.saveTrafficCameraDbMetadata(
                                    speedCameraCount = result.counts.speedCameraCount,
                                    redLightCameraCount = result.counts.redLightCameraCount,
                                    combinedCameraCount = result.counts.combinedCameraCount,
                                    totalCameraCount = result.counts.totalCameraCount,
                                    lastUpdatedMs = result.updatedAtMs,
                                    lastMirrorLabel = result.mirrorLabel
                                )
                                RadarAppState.updateTrafficCameraRefreshState(
                                    isRefreshing = false,
                                    message = result.formatUserStatusMessage(
                                        radiusMiles = currentSettings.clampedCameraDownloadRadiusMi,
                                        centerSourceLabel = center.sourceLabel,
                                        isWeeklyAutoRefresh = true
                                    ),
                                    isError = false,
                                    mirrorLabel = result.mirrorLabel
                                )
                                RadarAppState.appendLog(
                                    "CAMERAS",
                                    "Weekly Wi-Fi OSM refresh complete (${result.formatTechnicalAttemptsSummary()}): SC=${result.counts.speedCameraCount} RLC=${result.counts.redLightCameraCount} " +
                                        "Total=${result.counts.totalCameraCount} (${currentSettings.clampedCameraDownloadRadiusMi} mi via ${center.sourceLabel})"
                                )
                            }
                        }
                    }
                }
            }
        }
        refreshWzSabreInstalledStatus()
    }

    fun refreshPermissions() {
        val snap = readPermissionsSnapshot()
        _permissions.value = snap
        refreshPairedDevices()
        refreshWzSabreInstalledStatus()
        if (!serviceRunning.value && !RadarAppState.userStoppedService.value && snap.canStartForegroundService) {
            startHudService()
        }
    }

    fun refreshWzSabreInstalledStatus(): Boolean {
        val pkg = com.example.sabre.SabreClient.checkInstalledSabrePlugin(getApplication())
        return pkg != null
    }

    fun completeFirstInstallSetup() {
        RadarAppState.updateHasCompletedFirstInstallSetup(true)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.markFirstInstallSetupCompleted() }
        }
    }

    fun setShowRoadControlsEnabled(enabled: Boolean) {
        saveSettings(settings.value.copy(showRoadControlsEnabled = enabled))
        if (!enabled) {
            RadarAppState.updateUpcomingRoadControls(emptyList())
        }
    }

    fun setRoadControlLearningEnabled(enabled: Boolean) {
        saveSettings(settings.value.copy(roadControlLearningEnabled = enabled))
    }

    fun confirmRoadControl(id: String) {
        if (serviceRunning.value) {
            RadarAppState.requestConfirmRoadControl(id)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.updateRoadControlStatus(
                        id,
                        com.example.db.LearnedRoadControlEntity.STATUS_CONFIRMED
                    )
                }
            }
        }
    }

    fun dismissRoadControl(id: String) {
        if (serviceRunning.value) {
            RadarAppState.requestDismissRoadControl(id)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    alertDbRepository.updateRoadControlStatus(
                        id,
                        com.example.db.LearnedRoadControlEntity.STATUS_DISMISSED
                    )
                }
            }
        }
    }

    fun toggleRoadControlType(id: String) {
        if (serviceRunning.value) {
            RadarAppState.requestToggleRoadControlType(id)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val existing = alertDbRepository.getLearnedRoadControlsSnapshot()
                        .firstOrNull { it.id == id }
                    if (existing != null) {
                        val nextType = if (existing.controlType.equals(
                                com.example.db.LearnedRoadControlEntity.TYPE_STOP_SIGN,
                                ignoreCase = true
                            )
                        ) {
                            com.example.db.LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT
                        } else {
                            com.example.db.LearnedRoadControlEntity.TYPE_STOP_SIGN
                        }
                        alertDbRepository.updateRoadControlType(id, nextType)
                    }
                }
            }
        }
    }

    fun deleteRoadControl(id: String) {
        if (serviceRunning.value) {
            RadarAppState.requestDeleteRoadControl(id)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { alertDbRepository.deleteRoadControl(id) }
            }
        }
    }

    fun clearIgnoredStopSigns(): Boolean {
        if (isPassengerMotionLocked.value) return false
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cleared = RoadControlLearningEngine.clearIgnoredStopSigns(ignoredStopSignsFile())
                if (cleared) {
                    RadarAppState.appendLog(
                        "ROAD_CONTROL",
                        "Cleared auto-ignored stop signs (confirmed and pending passes) while parked"
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal file cleanup failure; state remains consistent.
            }
        }
        return true
    }

    fun clearLearnedRoadControls() {
        val clearIgnoredWhenParked = !isPassengerMotionLocked.value
        if (serviceRunning.value) {
            RadarAppState.requestClearLearnedRoadControls()
            if (clearIgnoredWhenParked) {
                viewModelScope.launch(Dispatchers.IO) {
                    try {
                        RoadControlLearningEngine.clearIgnoredStopSigns(ignoredStopSignsFile())
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Non-fatal file cleanup failure; state remains consistent.
                    }
                }
            }
        } else {
            RadarAppState.updateUpcomingRoadControls(emptyList())
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val remainingOsmLights = RadarAppState.cachedOsmRoadControls.value
                    val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
                        cachedCameras = RadarAppState.trafficCameras.value,
                        liveSabreAlerts = RadarAppState.rawSabreAlerts.value,
                        detectorGpsPois = RadarAppState.detectorGpsPois.value
                    )
                    val removedCount = alertDbRepository.clearAllLearnedRoadControls(
                        remainingOsmTrafficLights = remainingOsmLights,
                        mergedCameras = mergedCameras
                    )
                    if (clearIgnoredWhenParked) {
                        RoadControlLearningEngine.clearIgnoredStopSigns(ignoredStopSignsFile())
                    }
                    if (removedCount > 0) {
                        RadarAppState.appendLog(
                            "LOCKOUT",
                            "Cleaned up $removedCount orphaned RLC/MRCD lockout rule(s) after clearing road-control overrides"
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Non-fatal database reset error; state remains consistent.
                }
            }
        }
    }

    fun setRoadControlDownloadRadiusMi(radiusMi: Int) {
        val normalized = com.example.service.sanitizeRoadControlRadiusMi(radiusMi)
        val current = settings.value
        if (current.roadControlDownloadRadiusMi != normalized) {
            RadarAppState.updateSettings(current.copy(roadControlDownloadRadiusMi = normalized))
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.setRoadControlDownloadRadiusMi(normalized) }
        }
    }

    fun setRoadControlWeeklyWifiAutoRefreshEnabled(enabled: Boolean) {
        val current = settings.value
        if (current.roadControlWeeklyWifiAutoRefreshEnabled != enabled) {
            RadarAppState.updateSettings(
                current.copy(roadControlWeeklyWifiAutoRefreshEnabled = enabled)
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.setRoadControlWeeklyWifiAutoRefreshEnabled(enabled) }
        }
    }

    fun setShowWazeHeatmapEnabled(enabled: Boolean) {
        val current = settings.value
        if (current.showWazeHeatmapEnabled != enabled) {
            RadarAppState.updateSettings(current.copy(showWazeHeatmapEnabled = enabled))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setShowWazeHeatmapEnabled(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference write failure; in-memory value remains applied.
            }
        }
    }

    fun setGarageMuteAllowKa(enabled: Boolean) {
        val current = settings.value
        if (current.garageMuteAllowKa != enabled) {
            RadarAppState.updateSettings(current.copy(garageMuteAllowKa = enabled))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setGarageMuteAllowKa(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference write failure; in-memory value remains applied.
            }
        }
    }

    fun setGarageMuteAllowLaser(enabled: Boolean) {
        val current = settings.value
        if (current.garageMuteAllowLaser != enabled) {
            RadarAppState.updateSettings(current.copy(garageMuteAllowLaser = enabled))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setGarageMuteAllowLaser(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference write failure; in-memory value remains applied.
            }
        }
    }

    fun setGarageMuteAllowPop(enabled: Boolean) {
        val current = settings.value
        if (current.garageMuteAllowPop != enabled) {
            RadarAppState.updateSettings(current.copy(garageMuteAllowPop = enabled))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setGarageMuteAllowPop(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference write failure; in-memory value remains applied.
            }
        }
    }

    fun setGarageZonePriorityExempt(zoneId: String, exempt: Boolean) {
        val cleanZoneId = zoneId.trim()
        if (cleanZoneId.isEmpty()) return
        val current = settings.value
        val nextIds = if (exempt) {
            current.garagePriorityExemptZoneIds + cleanZoneId
        } else {
            current.garagePriorityExemptZoneIds - cleanZoneId
        }
        if (current.garagePriorityExemptZoneIds != nextIds) {
            RadarAppState.updateSettings(current.copy(garagePriorityExemptZoneIds = nextIds))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setGarageZonePriorityExempt(cleanZoneId, exempt)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference write failure; in-memory value remains applied.
            }
        }
    }

    fun syncOsmRoadControlsNow(forceRefresh: Boolean = true) {
        if (serviceRunning.value) {
            RadarAppState.requestSyncOsmRoadControlsNow(forceRefresh = forceRefresh)
            return
        }
        if (SettingsStore.roadControlCacheSyncState.value.isSyncing ||
            standaloneRoadControlSyncJob?.isActive == true
        ) {
            return
        }
        SettingsStore.updateRoadControlCacheSyncState { current ->
            current.copy(isSyncing = true, lastError = null)
        }
        val launchedJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val favorites = RadarAppState.favoriteDestinations.value.ifEmpty {
                    try {
                        favoriteDestinationsStore.favoriteDestinationsFlow.first()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                val currentSettings = settings.value
                val center = com.example.service.CameraLocationResolver.resolveDownloadCenter(
                    currentLocation = RadarAppState.currentLocation.value,
                    favorites = favorites,
                    settings = currentSettings
                )
                if (center == null) {
                    val missingFixMsg = "Location unavailable — existing cache preserved."
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        buildRoadControlSyncStateFromResult(
                            previous = current,
                            success = false,
                            providerName = null,
                            errorMessage = missingFixMsg,
                            effectiveNodes = emptyList(),
                            nowMs = System.currentTimeMillis(),
                            redactSecrets = com.example.service.ApiKeyVault::redactSecrets
                        )
                    }
                    RadarAppState.appendLog("ROAD CTRL", missingFixMsg, isWarning = true)
                    return@launch
                }

                val radiusMi = sanitizeRoadControlRadiusMi(currentSettings.roadControlDownloadRadiusMi)
                val customEndpoint = currentSettings.overpassEndpointUrl.takeIf { it.isNotBlank() }
                val apiKey = try {
                    com.example.service.ApiKeyVault.effectiveOverpassApiKey()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                val provider = OverpassRoadControlProvider()
                val result = provider.fetchRoadControls(
                    RoadControlFetchRequest(
                        centerLat = center.location.latitude,
                        centerLon = center.location.longitude,
                        radiusMiles = radiusMi,
                        customEndpointUrl = customEndpoint,
                        apiKey = apiKey
                    )
                )
                if (serviceRunning.value) return@launch

                val providerLabel = result.endpointLabel ?: provider.displayName
                val nowMs = result.fetchedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                if (result.success && result.nodes.isNotEmpty()) {
                    val cacheFile = roadControlDiskCacheFile()
                    val diskLoad = RoadControlLearningEngine.loadPersistedExternalNodesOrNull(cacheFile)
                    val inMemoryNodes = RadarAppState.cachedOsmRoadControls.value.map { cached ->
                        ExternalRoadControlNode(
                            id = cached.id,
                            controlType = cached.controlType,
                            latitude = cached.latitude,
                            longitude = cached.longitude,
                            roadName = cached.roadName
                        )
                    }
                    val existingNodes = when {
                        !diskLoad.isNullOrEmpty() && inMemoryNodes.isNotEmpty() ->
                            RoadControlLearningEngine.mergeExternalRoadControlNodes(
                                existing = diskLoad,
                                incoming = inMemoryNodes,
                                replaceExisting = false
                            )
                        !diskLoad.isNullOrEmpty() -> diskLoad
                        else -> inMemoryNodes
                    }
                    val mergedNodes = RoadControlLearningEngine.mergeExternalRoadControlNodes(
                        existing = existingNodes,
                        incoming = result.nodes,
                        replaceExisting = false
                    )
                    if (RoadControlLearningEngine.shouldPersistMergedExternalNodes(
                            diskLoad = diskLoad,
                            replaceExisting = false
                        )
                    ) {
                        RoadControlLearningEngine.savePersistedExternalNodes(cacheFile, mergedNodes)
                    }
                    RadarAppState.updateCachedOsmRoadControls(
                        mergedNodes.map { it.toCachedOsmRoadControl() }
                    )
                    settingsStore.setRoadControlLastSyncEpochMs(nowMs)
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        buildRoadControlSyncStateFromResult(
                            previous = current,
                            success = true,
                            providerName = providerLabel,
                            errorMessage = null,
                            effectiveNodes = mergedNodes,
                            nowMs = nowMs,
                            redactSecrets = com.example.service.ApiKeyVault::redactSecrets
                        )
                    }
                    val lightCount = mergedNodes.count { it.controlType == RoadControlType.TRAFFIC_LIGHT }
                    val stopCount = mergedNodes.count { it.controlType == RoadControlType.STOP_SIGN }
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "Synced $lightCount light(s) & $stopCount stop sign(s) (${radiusMi} mi via ${center.sourceLabel} • $providerLabel)"
                    )
                } else {
                    val safeErr = com.example.service.ApiKeyVault.redactSecrets(
                        result.errorMessage
                            ?: if (result.success) {
                                "Road-control sync returned no nodes"
                            } else {
                                "Overpass road-control sync failed"
                            }
                    )
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        buildRoadControlSyncStateFromResult(
                            previous = current,
                            success = false,
                            providerName = providerLabel,
                            errorMessage = safeErr,
                            effectiveNodes = emptyList(),
                            nowMs = nowMs,
                            redactSecrets = com.example.service.ApiKeyVault::redactSecrets
                        )
                    }
                    RadarAppState.appendLog(
                        "ROAD CTRL",
                        "Road-control sync failed ($safeErr) — keeping existing cache",
                        isWarning = true
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val safeErr = com.example.service.ApiKeyVault.redactSecrets(
                    err.localizedMessage ?: "Road-control sync error"
                )
                SettingsStore.updateRoadControlCacheSyncState { current ->
                    buildRoadControlSyncStateFromResult(
                        previous = current,
                        success = false,
                        providerName = null,
                        errorMessage = safeErr,
                        effectiveNodes = emptyList(),
                        nowMs = System.currentTimeMillis(),
                        redactSecrets = com.example.service.ApiKeyVault::redactSecrets
                    )
                }
                RadarAppState.appendLog(
                    "ROAD CTRL",
                    "Road-control sync failed ($safeErr) — keeping existing cache",
                    isWarning = true
                )
            } finally {
                val ownsJob = standaloneRoadControlSyncJob === coroutineContext[Job]
                if (ownsJob) {
                    standaloneRoadControlSyncJob = null
                }
                if (ownsJob || (!serviceRunning.value && standaloneRoadControlSyncJob == null)) {
                    SettingsStore.updateRoadControlCacheSyncState { current ->
                        if (current.isSyncing) current.copy(isSyncing = false) else current
                    }
                }
            }
        }
        standaloneRoadControlSyncJob = launchedJob
        launchedJob.start()
    }

    fun clearOsmRoadControlsCache() {
        if (serviceRunning.value) {
            RadarAppState.requestClearOsmRoadControlsCache()
            return
        }
        standaloneRoadControlSyncJob?.cancel()
        standaloneRoadControlSyncJob = null
        RadarAppState.updateCachedOsmRoadControls(emptyList())
        RadarAppState.updateUpcomingRoadControls(emptyList())
        SettingsStore.updateRoadControlCacheSyncState { current ->
            current.copy(
                isSyncing = false,
                cachedTrafficLightCount = 0,
                cachedStopSignCount = 0,
                lastSyncEpochMs = 0L,
                lastError = null
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                RoadControlLearningEngine.clearPersistedExternalNodes(roadControlDiskCacheFile())
                settingsStore.setRoadControlLastSyncEpochMs(0L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort parked cache cleanup.
            }
        }
        RadarAppState.appendLog(
            "ROAD CTRL",
            "Cleared cached OSM road controls (local overrides & lockouts preserved)"
        )
    }

    fun setCameraDownloadRadiusMi(radiusMi: Int) {
        val normalized = RadarHudSettings.normalizeCameraDownloadRadiusMi(radiusMi)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveCameraDownloadRadiusMi(normalized) }
        }
    }

    fun setCameraWeeklyWifiAutoRefreshEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveCameraWeeklyWifiAutoRefreshEnabled(enabled) }
        }
    }

    fun setOverpassEndpointUrl(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (!com.example.service.OverpassCameraClient.isValidCustomEndpointInput(trimmed)) {
            return Result.failure(
                IllegalArgumentException("Enter a valid http:// or https:// Overpass URL, or leave blank for default.")
            )
        }
        val normalized = com.example.service.OverpassCameraClient.normalizeCustomEndpointUrl(trimmed).orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveOverpassEndpointUrl(normalized) }
        }
        return Result.success(normalized)
    }

    fun resetOverpassEndpointUrl() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveOverpassEndpointUrl("") }
        }
    }

    fun setOverpassApiKey(rawKey: String?): Boolean =
        com.example.service.ApiKeyVault.setOverpassApiKey(rawKey)

    fun clearOverpassApiKey(): Boolean =
        com.example.service.ApiKeyVault.clearOverpassApiKey()

    fun refreshRegionalCamerasNow() {
        if (trafficCameraDbStatus.value.isRefreshing) return
        if (serviceRunning.value) {
            RadarAppState.requestRefreshRegionalCamerasNow()
            return
        }
        val initialLabel = if (
            com.example.service.OverpassCameraClient.normalizeCustomEndpointUrl(
                settings.value.overpassEndpointUrl
            ) != null
        ) {
            com.example.service.OverpassCameraClient.CUSTOM_LABEL
        } else {
            com.example.service.OverpassCameraClient.PRIMARY_LABEL
        }
        RadarAppState.updateTrafficCameraRefreshState(
            isRefreshing = true,
            message = com.example.service.OverpassCameraClient.formatLiveProgressMessage(
                label = initialLabel,
                isFallback = false
            )
        )
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val appCtx = getApplication<Application>()
                val favorites = RadarAppState.favoriteDestinations.value.ifEmpty {
                    try {
                        favoriteDestinationsStore.favoriteDestinationsFlow.first()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
                val currentSettings = settings.value
                val center = com.example.service.CameraLocationResolver.resolveDownloadCenter(
                    currentLocation = currentLocation.value,
                    favorites = favorites,
                    settings = currentSettings
                )
                if (center == null) {
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = "GPS fix or saved Home address required to download cameras.",
                        isError = true
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "GPS fix or saved Home address required to refresh regional Overpass cameras",
                        isWarning = true
                    )
                    return@launch
                }
                val radiusMi = currentSettings.clampedCameraDownloadRadiusMi
                val nowMs = System.currentTimeMillis()
                val repo = com.example.service.TrafficCameraRepository(appCtx)
                val result = repo.refreshRegionalCamerasNow(
                    location = center.location,
                    radiusMiles = radiusMi,
                    nowMs = nowMs,
                    centerSourceLabel = center.sourceLabel,
                    isWeeklyAutoRefresh = false,
                    replaceExisting = false,
                    onMirrorAttempt = { label, isFallback ->
                        RadarAppState.updateTrafficCameraRefreshState(
                            isRefreshing = true,
                            message = com.example.service.OverpassCameraClient.formatLiveProgressMessage(
                                label = label,
                                isFallback = isFallback
                            )
                        )
                    }
                )
                RadarAppState.updateTrafficCameras(result.cameras)
                if (result.success) {
                    settingsStore.saveTrafficCameraDbMetadata(
                        speedCameraCount = result.counts.speedCameraCount,
                        redLightCameraCount = result.counts.redLightCameraCount,
                        combinedCameraCount = result.counts.combinedCameraCount,
                        totalCameraCount = result.counts.totalCameraCount,
                        lastUpdatedMs = result.updatedAtMs,
                        lastMirrorLabel = result.mirrorLabel
                    )
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = result.formatUserStatusMessage(
                            radiusMiles = radiusMi,
                            centerSourceLabel = center.sourceLabel
                        ),
                        isError = false,
                        mirrorLabel = result.mirrorLabel,
                        clearFailureSummary = true
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "Regional OSM refresh complete (${result.formatTechnicalAttemptsSummary()}): SC=${result.counts.speedCameraCount} RLC=${result.counts.redLightCameraCount} " +
                            "Combo=${result.counts.combinedCameraCount} Total=${result.counts.totalCameraCount} (${radiusMi} mi via ${center.sourceLabel})"
                    )
                } else {
                    RadarAppState.updateTrafficCameraRefreshState(
                        isRefreshing = false,
                        message = result.formatUserStatusMessage(
                            radiusMiles = radiusMi,
                            centerSourceLabel = center.sourceLabel
                        ),
                        isError = true,
                        failureSummary = result.formatPerAttemptFailureSummary()
                    )
                    RadarAppState.appendLog(
                        "CAMERAS",
                        "Regional Overpass refresh failed (${result.formatTechnicalAttemptsSummary()}) — keeping ${result.counts.totalCameraCount} cached camera(s)",
                        isWarning = true
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val safeErr = com.example.service.ApiKeyVault.redactSecrets(err.localizedMessage ?: "Error")
                com.example.service.OsmCameraSyncLogger.logSyncFailure(
                    context = getApplication<Application>(),
                    cachedCount = trafficCameras.value.size,
                    failureSummary = safeErr
                )
                RadarAppState.updateTrafficCameraRefreshState(
                    isRefreshing = false,
                    message = "Primary and Fallback servers failed — existing cache preserved.",
                    isError = true,
                    failureSummary = safeErr
                )
                RadarAppState.appendLog(
                    "CAMERAS",
                    "Regional Overpass refresh failed ($safeErr) — keeping cached cameras",
                    isWarning = true
                )
            } finally {
                if (RadarAppState.trafficCameraDbStatus.value.isRefreshing) {
                    RadarAppState.updateTrafficCameraRefreshState(isRefreshing = false)
                }
            }
        }
    }

    val osmCameraSyncLogStats: StateFlow<com.example.service.OsmCameraSyncLogStats> =
        com.example.service.OsmCameraSyncLogger.stats

    fun refreshOsmCameraSyncLogStats() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.service.OsmCameraSyncLogger.refreshStats(getApplication<Application>())
            }
        }
    }

    fun shareOsmCameraSyncLog(
        activityContext: android.content.Context,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val stats = com.example.service.OsmCameraSyncLogger.refreshStats(appCtx)
                    val file = com.example.service.OsmCameraSyncLogger.exportLogFile(
                        context = appCtx,
                        dbStatus = trafficCameraDbStatus.value,
                        overpassEndpointUrl = settings.value.overpassEndpointUrl
                    )
                    val shareIntent = com.example.service.OsmCameraSyncLogger.buildShareLogIntent(
                        context = appCtx,
                        file = file
                    )
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        activityContext.startActivity(shareIntent)
                    }
                    val summary = "Exported OSM sync log: ${stats.formatCompactStatus()} (${file.name})"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun clearOsmCameraSyncLog(
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val cleared = com.example.service.OsmCameraSyncLogger.clearLog(appCtx)
                    val summary = "Sync log deleted (${cleared.formatCompactStatus()}). Cached cameras kept."
                    RadarAppState.appendLog("CAMERAS", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun clearCachedTrafficCameras() {
        if (trafficCameraDbStatus.value.isRefreshing) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val dao = com.example.db.RadarAlertDatabase.getInstance(getApplication()).trafficCameraDao()
                dao.deleteAll()
                RadarAppState.updateTrafficCameras(emptyList())
                settingsStore.saveTrafficCameraDbMetadata(
                    speedCameraCount = 0,
                    redLightCameraCount = 0,
                    combinedCameraCount = 0,
                    totalCameraCount = 0,
                    lastUpdatedMs = 0L,
                    lastMirrorLabel = null
                )
                RadarAppState.updateTrafficCameraRefreshState(
                    isRefreshing = false,
                    message = "Cached cameras cleared.",
                    isError = false,
                    clearMirrorLabel = true
                )
                RadarAppState.appendLog("CAMERAS", "Cleared cached regional traffic cameras")
            }.onFailure { err ->
                RadarAppState.updateTrafficCameraRefreshState(
                    isRefreshing = false,
                    message = "Failed to clear cached cameras.",
                    isError = true
                )
                RadarAppState.appendLog(
                    "CAMERAS",
                    "Failed to clear cached cameras: ${err.localizedMessage ?: "Error"}",
                    isWarning = true
                )
            }
        }
    }

    fun refreshPairedDevices() {
        UnidenR8BleManager.refreshPairedDevices(getApplication())
    }

    fun requiredRuntimePermissions(): Array<String> {
        val list = LinkedHashSet<String>()
        list.addAll(com.example.phone.buildRequiredPhoneStartupPermissions(Build.VERSION.SDK_INT))
        list.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        return list.toTypedArray()
    }

    fun initializeNavSdkWithTerms(activity: Activity) {
        NavigatorHolder.initializeWithActivity(activity)
    }

    fun startHudService() {
        RadarAppState.markServiceUserStopped(false)
        RadarForegroundService.start(getApplication())
    }

    fun stopHudService() {
        RadarAppState.markServiceUserStopped(true)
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

    fun muteAlertOnTap(alertId: String, isRadar: Boolean = false) {
        RadarAppState.muteAlertOnTap(alertId = alertId, isRadar = isRadar)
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

    /**
     * Context-aware Cockpit Mark action:
     * - When an active K-band or X-band bogey is present, drops a manual GPS + frequency lockout pin.
     * - Otherwise sends the Uniden R8 BLE User Mark command.
     */
    fun markActiveOrSendR8Mark() {
        val active = activeRadarAlert.value
        if (active != null && (active.band == RadarBand.K || active.band == RadarBand.X)) {
            lockoutActiveAlert()
        } else if (activeDetectorCapabilities.value.supportsUserMark) {
            sendUserMarkR8()
        }
    }

    fun pruneTrackedBogeys() {
        RadarAppState.pruneTrackedBogeys()
    }

    fun clearR8CommandFeedback() = RadarAppState.clearR8CommandFeedback()
    fun toggleBleHexPause() = BlePacketLogger.togglePaused()
    fun toggleBleVerboseRawDebug() = BlePacketLogger.toggleVerboseRawBleDebugLogging()
    fun clearBleHexPackets() = BlePacketLogger.clear()
    fun exportBleHexReport(): String =
        com.example.service.ApiKeyVault.redactSecrets(BlePacketLogger.exportTextReport())

    fun startBleScan() {
        val snap = readPermissionsSnapshot()
        _permissions.value = snap
        if (!UnidenR8BleManager.hasBluetoothPermissions(getApplication())) {
            RadarAppState.updateUnidenConnectionState(
                com.example.state.UnidenConnectionState.PairingRequired(
                    "Grant Bluetooth Scan & Connect permissions first."
                )
            )
            RadarAppState.appendLog(
                "R8 BLE",
                "Bluetooth Scan & Connect permissions required before BLE scan",
                isWarning = true
            )
            return
        }
        if (!serviceRunning.value) {
            startHudService()
            viewModelScope.launch {
                delay(250L)
                RadarAppState.startBleScan()
            }
        } else {
            RadarAppState.startBleScan()
        }
    }

    fun stopBleScan() = RadarAppState.stopBleScan()

    /**
     * Manual 6-second bounded BLE detector discovery triggered from the Cockpit Standalone GPS
     * "Scan for Detector" chip. Transitions silently back to Standalone GPS if nothing is found.
     */
    fun startSessionDetectorScan() {
        val snap = readPermissionsSnapshot()
        _permissions.value = snap
        if (!UnidenR8BleManager.hasBluetoothPermissions(getApplication())) {
            RadarAppState.updateDetectorSessionMode(DetectorSessionMode.STANDALONE_GPS)
            RadarAppState.appendLog(
                "R8 BLE",
                "Bluetooth permission required to scan for radar detector; remaining in Standalone GPS mode"
            )
            return
        }
        RadarAppState.updateDetectorSessionMode(DetectorSessionMode.SCANNING)
        if (!serviceRunning.value) {
            startHudService()
            viewModelScope.launch {
                delay(250L)
                RadarAppState.startSessionDetectorScan()
            }
        } else {
            RadarAppState.startSessionDetectorScan()
        }
    }

    private fun resolveKnownDeviceNameForAddress(
        address: String,
        explicitName: String? = null
    ): String? {
        explicitName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        scannedBleDevices.value.firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        pairedDevices.value.firstOrNull { it.address.equals(address, ignoreCase = true) }
            ?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        (RadarAppState.unidenConnectionState.value as? com.example.state.UnidenConnectionState.Connected)
            ?.takeIf { it.deviceAddress.equals(address, ignoreCase = true) }
            ?.deviceName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    private fun isV1DeviceName(name: String?): Boolean {
        val upper = name?.trim()?.uppercase(java.util.Locale.US).orEmpty()
        if (upper.isEmpty()) return false
        return upper.startsWith("V1") ||
            upper.contains("V1G2") ||
            upper.contains("V1C") ||
            upper.contains("VALENTINE")
    }

    private fun detectExplicitUnidenModelFromName(name: String?): com.example.state.UnidenDetectorModel? {
        val upper = name?.trim()?.uppercase(java.util.Locale.US).orEmpty()
        if (upper.isEmpty()) return null
        return when {
            Regex("""\bR4W?\b|^R4W?[@_\-\s]|UNIDEN\s*R4W?""").containsMatchIn(upper) ->
                com.example.state.UnidenDetectorModel.R4
            Regex("""\bR9W?\b|^R9W?[@_\-\s]|UNIDEN\s*R9W?""").containsMatchIn(upper) ->
                com.example.state.UnidenDetectorModel.R9
            Regex("""\bR8W?\b|^R8W?[@_\-\s]|UNIDEN\s*R8W?""").containsMatchIn(upper) ->
                com.example.state.UnidenDetectorModel.R8
            else -> null
        }
    }

    private fun isUnidenDeviceName(name: String?): Boolean {
        val upper = name?.trim()?.uppercase(java.util.Locale.US).orEmpty()
        if (upper.isEmpty()) return false
        return detectExplicitUnidenModelFromName(upper) != null ||
            upper.contains("UNIDEN") ||
            upper.contains("RD-")
    }

    fun connectR8ByAddress(address: String, deviceName: String? = null) {
        val targetAddress = address.trim()
        if (targetAddress.isBlank()) return
        val snap = readPermissionsSnapshot()
        _permissions.value = snap
        if (!UnidenR8BleManager.hasBluetoothPermissions(getApplication())) {
            RadarAppState.updateUnidenConnectionState(
                com.example.state.UnidenConnectionState.PairingRequired(
                    "Grant Bluetooth permissions to connect to radar detector."
                )
            )
            RadarAppState.appendLog(
                "R8 BLE",
                "Bluetooth permissions required to connect to $targetAddress",
                isWarning = true
            )
            return
        }

        val knownName = resolveKnownDeviceNameForAddress(targetAddress, deviceName)
        val isTargetV1 = isV1DeviceName(knownName)
        val explicitUnidenModel = if (isTargetV1) null else detectExplicitUnidenModelFromName(knownName)
        val isTargetUniden = !isTargetV1 && isUnidenDeviceName(knownName)

        // Strict 11.19.2a-1 adapter isolation blocks cross-family routing: align adapter family first.
        val currentAdapterType = RadarAppState.settings.value.adapterType
        val alignedAdapterType = when {
            isTargetV1 && currentAdapterType == com.example.state.AdapterType.UNIDEN -> {
                selectAdapterType(com.example.state.AdapterType.V1_GEN2)
                com.example.state.AdapterType.V1_GEN2
            }
            isTargetUniden && currentAdapterType == com.example.state.AdapterType.V1_GEN2 -> {
                selectAdapterType(com.example.state.AdapterType.UNIDEN)
                com.example.state.AdapterType.UNIDEN
            }
            else -> currentAdapterType
        }

        // Persist explicit target MAC immediately into settings before dispatching connect so
        // 11.19.2a-1's strict preferred-MAC priority honors the user's pick right away.
        val latestSettings = RadarAppState.settings.value
        val nextUnidenModel = if (isTargetUniden && explicitUnidenModel != null) {
            explicitUnidenModel
        } else {
            latestSettings.unidenDetectorModel
        }
        RadarAppState.updateSettings(
            latestSettings.copy(
                preferredR8Address = targetAddress,
                adapterType = alignedAdapterType,
                unidenDetectorModel = nextUnidenModel
            )
        )
        if (isTargetUniden && explicitUnidenModel != null) {
            RadarAppState.updateActiveDetectorCapabilities(explicitUnidenModel.capabilities)
        } else if (isTargetV1) {
            RadarAppState.updateActiveDetectorCapabilities(com.example.state.DetectorCapabilities.VALENTINE_V1_GEN2)
        }

        val wasServiceRunning = serviceRunning.value
        if (!wasServiceRunning) {
            startHudService()
        }
        viewModelScope.launch {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                settingsStore.savePreferredR8Address(
                    address = targetAddress,
                    serviceOrCharUuid = if (isTargetV1) {
                        com.example.uniden.V1Gen2Adapter.ESP_SERVICE_UUID.toString()
                    } else {
                        null
                    },
                    adapterType = alignedAdapterType
                )
                if (isTargetUniden && explicitUnidenModel != null) {
                    settingsStore.saveUnidenDetectorModel(explicitUnidenModel)
                }
            }
            if (!wasServiceRunning) {
                delay(250L)
            }
            RadarAppState.requestConnectR8Address(targetAddress)
        }
    }

    fun disconnectR8() {
        RadarAppState.requestDisconnectR8()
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
                val pkg = sabreClient.detectInstalledPlugin(forceRefresh = true)
                if (pkg != null) {
                    val ack = sabreClient.performHandshake(pkg)
                    RadarAppState.updateSabreDiagnostic(
                        if (ack) "Handshake OK ($pkg) — grant Location for live alert polling"
                        else "$pkg detected — tap Launch WZSabre and grant Location"
                    )
                }
            }
        }
    }

    fun refreshSabrePluginState() {
        val pkg = sabreClient.detectInstalledPlugin(forceRefresh = true)
        if (pkg != null) {
            val exportedReceivers = sabreClient.discoverExportedReceivers(pkg)
            val receiver = exportedReceivers.firstOrNull()
                ?: sabreClient.resolvePluginReceiverComponent(pkg)
            val cachedProfile = com.example.sabre.SabreClient.getCachedDiscoveryProfile(pkg)
            RadarAppState.updateSabreStatus(com.example.state.SabreStatus.PLUGIN_ACTIVE, pkg)
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = pkg,
                    pluginName = cachedProfile?.pluginName ?: it.pluginName,
                    pluginVersion = cachedProfile?.pluginVersion ?: it.pluginVersion,
                    resolvedReceiver = receiver.flattenToShortString(),
                    discoveredReceivers = if (exportedReceivers.isNotEmpty()) {
                        exportedReceivers.map { c -> c.flattenToShortString() }
                    } else {
                        it.discoveredReceivers
                    },
                    advertisedRequestAction = cachedProfile?.requestAction ?: it.advertisedRequestAction,
                    supportedSourcesSummary = cachedProfile?.formattedSourcesSummary() ?: it.supportedSourcesSummary,
                    lastSummary = if (it.handshakeConfirmed) {
                        it.lastSummary
                    } else {
                        "Detected $pkg (${receiver.shortClassName}) — tap Test WZSabre or Launch WZSabre"
                    }
                )
            }
            if (RadarAppState.sabreDiagnostic.value.isNullOrBlank()) {
                RadarAppState.updateSabreDiagnostic("$pkg detected — tap Launch WZSabre if background IPC sleeps")
            }
        } else {
            RadarAppState.updateSabreStatus(com.example.state.SabreStatus.IDLE, null)
            RadarAppState.updateSabreIpcDiagnostics {
                it.copy(
                    pluginPackage = null,
                    pluginName = null,
                    pluginVersion = null,
                    resolvedReceiver = null,
                    discoveredReceivers = emptyList(),
                    advertisedRequestAction = null,
                    supportedSourcesSummary = null,
                    handshakeConfirmed = false,
                    lastErrorMessage = null,
                    lastSummary = "No app.sabre.* plugin installed"
                )
            }
            RadarAppState.updateSabreDiagnostic("No WZSabre plugin installed")
        }
    }

    fun testSabreConnection() {
        if (sabreIpcDiagnostics.value.isTesting) return
        refreshSabrePluginState()
        viewModelScope.launch {
            RadarAppState.updateSabreIpcDiagnostics { it.copy(isTesting = true) }
            try {
                sabreClient.resetIpcCooldown()
                val pkg = sabreClient.detectInstalledPlugin(forceRefresh = true)
                if (pkg != null) {
                    val ack = sabreClient.performHandshake(pkg, forceRefresh = true)
                    val loc = currentLocation.value
                    if (loc == null || !com.example.sabre.SabreClient.isValidGpsCoordinates(loc.latitude, loc.longitude)) {
                        RadarAppState.appendSabreIpcTrace(
                            RadarAppState.SabreIpcDirection.WARN,
                            "Test FETCH skipped: awaiting valid non-zero live GPS fix"
                        )
                        RadarAppState.updateSabreStatus(com.example.state.SabreStatus.PLUGIN_ACTIVE, pkg)
                        RadarAppState.updateSabreDiagnostic(
                            if (ack) "WZSabre handshake OK ($pkg) • Waiting for live GPS fix before FETCH"
                            else "$pkg handshake failed • Waiting for live GPS fix"
                        )
                    } else {
                        val (status, alerts) = sabreClient.fetchAlerts(
                            location = loc,
                            lookaheadMiles = settings.value.lookaheadMiles.toDouble(),
                            forcePluginProbe = true
                        )
                        RadarAppState.updateSabreStatus(status, pkg)
                        if (alerts.isNotEmpty() && !RadarAppState.serviceRunning.value) {
                            val directional = com.example.sabre.AheadFilter.filterAlertsByDirection(
                                alerts = alerts,
                                routePoints = RadarAppState.routePoints.value,
                                vehicleBearingDeg = if (loc.hasBearing()) loc.bearing.toDouble() else null
                            )
                            RadarAppState.updateSabreAlerts(
                                directional,
                                directional,
                                com.example.state.FilterMode.CRUISE_CONE
                            )
                        }
                        if (status == com.example.state.SabreStatus.PLUGIN_ACTIVE && (alerts.isNotEmpty() || ack)) {
                            RadarAppState.updateSabreDiagnostic(
                                "WZSabre IPC OK ($pkg • handshake=${if (ack) "ACK" else "direct"} • ${alerts.size} alert(s))"
                            )
                        }
                    }
                } else {
                    pollSabreNow()
                }
            } finally {
                RadarAppState.updateSabreIpcDiagnostics { it.copy(isTesting = false) }
            }
        }
    }

    fun clearSabreIpcLog() = RadarAppState.clearSabreIpcTrace()

    fun formatSabreDiagnosticsReport(): String =
        com.example.service.ApiKeyVault.redactSecrets(
            sabreIpcDiagnostics.value.formatDiagnosticsReport(getApplication<Application>().packageName)
        )

    fun launchSabrePlugin(activityContext: android.content.Context) {
        ensureServiceStartedIfPermitted()
        sabreClient.launchSabrePlugin(activityContext)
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

    /**
     * One-tap on-demand wake for WZSabre's AltStartupActivity when FETCH repeatedly times out.
     * Deliberately leaves normal background polling cadence untouched.
     */
    fun wakeSabreAltStartup(activityContext: android.content.Context) {
        sabreClient.wakeSabreAltStartup(activityContext)
            .onSuccess { target ->
                RadarAppState.updateSabreDiagnostic("Woke WZSabre via $target — tap Test WZSabre to verify FETCH")
                RadarAppState.appendLog("SABRE", "Invoked AltStartupActivity ($target)")
            }
            .onFailure { err ->
                val message = err.localizedMessage ?: "Failed to wake WZSabre (Alt Startup)"
                RadarAppState.updateSabreDiagnostic(message)
                RadarAppState.appendLog("SABRE", message, isWarning = true)
            }
    }

    fun testAudioDucking() = audioManager.speakTestAlert()

    fun testCbAudio() {
        if (serviceRunning.value) {
            RadarAppState.requestTestCbAudio()
        } else {
            audioManager.speakTestCbAudio()
        }
    }

    /**
     * Plays a parked sample Pit Radio squelch pre-cue + Race Engineer TTS callout.
     * Guarded to parked state (`speedMph < 3f`).
     */
    fun testPitRadioSample() {
        if (RadarAppState.currentSpeedMph.value >= 3.0) return
        if (serviceRunning.value) {
            RadarAppState.requestTestPitRadioAudio()
        } else {
            audioManager.speakTestPitRadio()
        }
    }

    /**
     * Plays a parked sample of the active imported theme's preCue -> sample TTS -> postCue sequence.
     * Guarded to parked state (`speedMph < 3f`).
     */
    fun testThemeAudioSample() {
        if (RadarAppState.currentSpeedMph.value >= 3.0) return
        if (serviceRunning.value) {
            RadarAppState.requestTestThemeAudio()
        } else {
            audioManager.speakTestThemeAudio()
        }
    }

    fun previewBandTone(band: RadarBand, isInstantOn: Boolean = false) {
        if (serviceRunning.value) {
            RadarAppState.requestPreviewBandTone(band, isInstantOn)
        } else {
            audioManager.previewBandTone(band, isInstantOn)
        }
    }

    fun setManualR8SensitivityMode(mode: UnidenSensitivityMode) {
        if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
            RadarAppState.requestSetR8SensitivityMode(mode)
            startHudService()
            viewModelScope.launch {
                delay(250L)
                if (serviceRunning.value) {
                    RadarAppState.requestSetR8SensitivityMode(mode)
                }
            }
        } else {
            RadarAppState.requestSetR8SensitivityMode(mode)
        }
    }

    fun toggleAverageSpeedZoneSimulator() = RadarAppState.requestToggleAverageSpeedSimulator()

    fun saveSettings(updated: RadarHudSettings) {
        if (updated == settings.value) return
        RadarAppState.updateSettings(updated)
        viewModelScope.launch { settingsStore.saveSettings(updated) }
    }

    fun updateWazeAlertFilters(
        transform: (com.example.state.WazeAlertFilterConfig) -> com.example.state.WazeAlertFilterConfig
    ) {
        val current = settings.value
        val nextFilters = transform(current.wazeAlertFilters)
        if (nextFilters == current.wazeAlertFilters) return
        saveSettings(current.copy(wazeAlertFilters = nextFilters))
    }

    /**
     * Switches between [DriverMode.ENTHUSIAST] and [DriverMode.STANDARD] without wiping
     * the outgoing profile snapshot, restoring the incoming mode's stored settings immediately.
     */
    fun setDriverMode(targetMode: DriverMode) {
        if (RadarAppState.driverMode.value == targetMode &&
            RadarAppState.driverModeProfiles.value.activeMode == targetMode
        ) {
            return
        }
        RadarAppState.updateDriverMode(targetMode)
        viewModelScope.launch {
            settingsStore.switchDriverMode(targetMode)
        }
    }

    fun setUseMetricUnits(useMetric: Boolean) {
        saveSettings(settings.value.copy(useMetricUnits = useMetric))
    }

    fun setCockpitUpcomingStepsCount(count: Int) {
        val clamped = count.coerceIn(
            RadarHudSettings.MIN_COCKPIT_UPCOMING_STEPS_COUNT,
            RadarHudSettings.MAX_COCKPIT_UPCOMING_STEPS_COUNT
        )
        saveSettings(settings.value.copy(cockpitUpcomingStepsCount = clamped))
    }

    fun setDiagnosticsUnlocked(unlocked: Boolean) {
        CarHardwareSnoopLogger.syncDiagnosticsUnlocked(
            context = getApplication<Application>(),
            diagnosticsUnlocked = unlocked
        )
        saveSettings(settings.value.copy(diagnosticsUnlocked = unlocked))
    }

    fun setDiagnosticExportSanitized(sanitized: Boolean) {
        RadarAppState.updateDiagnosticExportSanitized(sanitized)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.setDiagnosticExportSanitized(sanitized)
        }
    }

    fun exportDiagnosticZipToSafUri(
        uri: Uri,
        mode: DiagnosticExportMode,
        systemSnapshotText: String
    ) {
        if (_diagnosticBundleExportState.value.isExporting) return
        _diagnosticBundleExportState.value = DiagnosticBundleExportUiState(
            isExporting = true,
            statusMessage = "Exporting ${mode.label} diagnostics (.zip)...",
            isError = false
        )
        viewModelScope.launch {
            try {
                val appCtx = getApplication<Application>()
                val summary = withContext(Dispatchers.IO) {
                    val extraLiterals = if (mode == DiagnosticExportMode.SANITIZED) {
                        collectExtraSensitiveLiteralsForDiagnosticExport()
                    } else {
                        emptyList()
                    }
                    val outStream = appCtx.contentResolver.openOutputStream(uri, "w")
                        ?: appCtx.contentResolver.openOutputStream(uri)
                        ?: throw IOException("Unable to open selected document for writing.")
                    outStream.use { output ->
                        DiagnosticBundleExporter.exportToOutputStream(
                            context = appCtx,
                            output = output,
                            mode = mode,
                            systemSnapshotText = systemSnapshotText,
                            extraSensitiveLiterals = extraLiterals
                        )
                    }
                }
                val sizeLabel = formatDiagnosticBundleSize(summary.totalUncompressedBytes)
                val msg = "Exported ${summary.entryCount} files ($sizeLabel • ${mode.label})"
                RadarAppState.appendLog("EXPORT", msg)
                _diagnosticBundleExportState.value = DiagnosticBundleExportUiState(
                    isExporting = false,
                    statusMessage = msg,
                    isError = false
                )
            } catch (ce: CancellationException) {
                _diagnosticBundleExportState.value = DiagnosticBundleExportUiState(
                    isExporting = false,
                    statusMessage = null,
                    isError = false
                )
                throw ce
            } catch (err: Throwable) {
                val reason = err.localizedMessage?.takeIf { it.isNotBlank() } ?: "unknown error"
                val errMsg = "Export failed: $reason"
                RadarAppState.appendLog("EXPORT", errMsg, isWarning = true)
                _diagnosticBundleExportState.value = DiagnosticBundleExportUiState(
                    isExporting = false,
                    statusMessage = errMsg,
                    isError = true
                )
            }
        }
    }

    private suspend fun collectExtraSensitiveLiteralsForDiagnosticExport(): List<String> {
        val literals = LinkedHashSet<String>()
        fun addIfUseful(raw: String?) {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.length >= DiagnosticBundleExporter.MIN_SENSITIVE_LITERAL_LENGTH) {
                literals.add(trimmed)
            }
        }

        val favorites = favoriteDestinations.value.ifEmpty {
            try {
                favoriteDestinationsStore.favoriteDestinationsFlow.first()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
        favorites.forEach { fav ->
            addIfUseful(fav.label)
            addIfUseful(fav.destination.name)
            addIfUseful(fav.destination.address)
            addIfUseful(fav.cleanPinZoneStreetOverride)
        }

        val recents = recentDestinations.value.ifEmpty {
            try {
                recentDestinationsStore.recentDestinationsFlow.first()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
        recents.forEach { dest ->
            addIfUseful(dest.name)
            addIfUseful(dest.address)
        }

        autoMuteZones.value.forEach { zone ->
            addIfUseful(zone.roadName)
        }
        gpsLossZones.value.forEach { zone ->
            addIfUseful(zone.label)
        }
        return literals.toList()
    }

    private fun formatDiagnosticBundleSize(bytes: Long): String {
        val safeBytes = bytes.coerceAtLeast(0L)
        return when {
            safeBytes < 1024L -> "$safeBytes B"
            safeBytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safeBytes / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", safeBytes / (1024.0 * 1024.0))
        }
    }

    fun setAiCopilotModelId(modelId: String) {
        val normalized = com.example.state.AiModelOverrides.normalizeModelId(
            modelId,
            com.example.state.AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID
        )
        RadarAppState.updateAiCopilotModelId(normalized)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveAiCopilotModelId(normalized)
        }
    }

    fun setAiTaggingModelId(modelId: String) {
        val normalized = com.example.state.AiModelOverrides.normalizeModelId(
            modelId,
            com.example.state.AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID
        )
        RadarAppState.updateAiTaggingModelId(normalized)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveAiTaggingModelId(normalized)
        }
    }

    fun resetAiModelOverridesToDefaults() {
        RadarAppState.resetAiModelOverridesToDefaults()
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.resetAiModelOverridesToDefaults()
        }
    }

    fun setBanditModeEnabled(enabled: Boolean) {
        RadarAppState.updateBanditModeEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveBanditModeEnabled(enabled)
        }
    }

    fun setBanditCarAvatarEnabled(enabled: Boolean) {
        RadarAppState.updateBanditCarAvatarEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveBanditCarAvatarEnabled(enabled)
        }
    }

    fun setBanditAlertFlashesEnabled(enabled: Boolean) {
        RadarAppState.updateBanditAlertFlashesEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveBanditAlertFlashesEnabled(enabled)
        }
    }

    fun setBanditVoicePromptsEnabled(enabled: Boolean) {
        RadarAppState.updateBanditVoicePromptsEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveBanditVoicePromptsEnabled(enabled)
        }
    }

    fun setBanditRogerBeepEnabled(enabled: Boolean) {
        RadarAppState.updateBanditRogerBeepEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveBanditRogerBeepEnabled(enabled)
        }
    }

    /**
     * Cleanly exits Bandit / Channel 19 mode while preserving its 4 saved sub-toggles in DataStore.
     */
    fun exitBanditMode() {
        if (RadarAppState.banditModeEnabled.value) {
            setBanditModeEnabled(false)
        }
    }

    /**
     * Selects a built-in or custom cockpit theme ephemerally (never mutates Garage VehicleProfiles)
     * and automatically exits Bandit Mode if active.
     */
    fun selectCockpitTheme(themeId: String) {
        if (RadarAppState.banditModeEnabled.value) {
            setBanditModeEnabled(false)
        }
        RadarAppState.updateCockpitThemeState(
            RadarAppState.cockpitThemeState.value.copy(activeThemeId = themeId)
        )
        val expectedVersion = RadarAppState.currentCockpitThemeMutationVersion()
        cockpitThemePersistenceQueue.trySend {
            cockpitThemeRepository.selectTheme(themeId, expectedMutationVersion = expectedVersion)
        }
    }

    fun selectCockpitThemeSwatch(themeId: String, swatchIndex: Int) {
        val current = RadarAppState.cockpitThemeState.value
        val theme = current.themeById(themeId)
        if (theme != null && theme.vehicle.colorSwatches.isNotEmpty()) {
            val nextSwatches = LinkedHashMap(current.selectedSwatchIndices)
            nextSwatches[themeId] = swatchIndex.coerceIn(0, theme.vehicle.colorSwatches.lastIndex)
            RadarAppState.updateCockpitThemeState(current.copy(selectedSwatchIndices = nextSwatches))
        }
        val expectedVersion = RadarAppState.currentCockpitThemeMutationVersion()
        cockpitThemePersistenceQueue.trySend {
            cockpitThemeRepository.selectThemeSwatch(
                themeId = themeId,
                swatchIndex = swatchIndex,
                expectedMutationVersion = expectedVersion
            )
        }
    }

    fun setThemeAudioCuesEnabled(enabled: Boolean) {
        RadarAppState.updateCockpitThemeState(
            RadarAppState.cockpitThemeState.value.copy(themeAudioCuesEnabled = enabled)
        )
        val expectedVersion = RadarAppState.currentCockpitThemeMutationVersion()
        cockpitThemePersistenceQueue.trySend {
            cockpitThemeRepository.setThemeAudioCuesEnabled(
                enabled = enabled,
                expectedMutationVersion = expectedVersion
            )
        }
    }

    fun setThemeCarAvatarEnabled(enabled: Boolean) {
        RadarAppState.updateCockpitThemeState(
            RadarAppState.cockpitThemeState.value.copy(themeCarAvatarEnabled = enabled)
        )
        val expectedVersion = RadarAppState.currentCockpitThemeMutationVersion()
        cockpitThemePersistenceQueue.trySend {
            cockpitThemeRepository.setThemeCarAvatarEnabled(
                enabled = enabled,
                expectedMutationVersion = expectedVersion
            )
        }
    }

    fun setThemeVoicePromptsEnabled(enabled: Boolean) {
        RadarAppState.updateCockpitThemeState(
            RadarAppState.cockpitThemeState.value.copy(themeVoicePromptsEnabled = enabled)
        )
        val expectedVersion = RadarAppState.currentCockpitThemeMutationVersion()
        cockpitThemePersistenceQueue.trySend {
            cockpitThemeRepository.setThemeVoicePromptsEnabled(
                enabled = enabled,
                expectedMutationVersion = expectedVersion
            )
        }
    }

    fun importCockpitThemeZip(uri: android.net.Uri) {
        if (_isImportingTheme.value) return
        _isImportingTheme.value = true
        cockpitThemePersistenceQueue.trySend {
            val result = runCatching { cockpitThemeRepository.importThemeZip(uri) }
                .getOrElse { err ->
                    com.example.theme.ThemeImportResult.Failure(
                        err.message ?: "Unexpected error while importing theme pack."
                    )
                }
            _themeImportDialogResult.value = result
            _isImportingTheme.value = false
        }
    }

    fun activateImportedCockpitTheme(themeId: String) {
        _themeImportDialogResult.value = null
        selectCockpitTheme(themeId)
    }

    fun dismissThemeImportResult() {
        _themeImportDialogResult.value = null
    }

    fun deleteCustomCockpitTheme(themeId: String) {
        cockpitThemePersistenceQueue.trySend {
            cockpitThemeRepository.deleteCustomTheme(themeId)
        }
    }

    fun setPitWallCarAvatarEnabled(enabled: Boolean) {
        RadarAppState.updatePitWallCarAvatarEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.savePitWallCarAvatarEnabled(enabled)
        }
    }

    fun setPitWallRaceClass(raceClass: com.example.theme.PitWallRaceClass) {
        RadarAppState.updatePitWallRaceClass(raceClass)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.savePitWallRaceClass(raceClass)
        }
    }

    fun setPitWallLiveryIndex(liveryIndex: Int) {
        RadarAppState.updatePitWallLiveryIndex(liveryIndex)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.savePitWallLiveryIndex(liveryIndex)
        }
    }

    fun setPitWallCarNumber(carNumber: String) {
        val sanitized = com.example.theme.PitWallPreferences.sanitizeCarNumber(carNumber)
        RadarAppState.updatePitWallCarNumber(sanitized)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.savePitWallCarNumber(sanitized)
        }
    }

    fun setTopHudFontScale(scale: Float) {
        val snapped = com.example.state.TopHudFontScale.snap(scale)
        RadarAppState.updateTopHudFontScale(snapped)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveTopHudFontScale(snapped)
        }
    }

    fun setPlayCompliantAaLayoutEnabled(enabled: Boolean) {
        RadarAppState.updatePlayCompliantAaLayoutEnabled(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.savePlayCompliantAaLayoutEnabled(enabled)
        }
    }

    fun setTelemetrySlotMode(mode: TelemetrySlotMode) {
        saveSettings(settings.value.copy(telemetrySlotMode = mode))
    }

    fun setShowTelemetryGaugeOnAuto(enabled: Boolean) {
        saveSettings(settings.value.copy(showTelemetryGaugeOnAuto = enabled))
    }

    fun swapActiveTelemetryGauge() {
        val next = RadarAppState.swapActiveTelemetryGaugeIfBoth() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveActiveTelemetryGauge(next) }
        }
    }

    fun setTelemetryTripMode(mode: TelemetryTripMode) {
        RadarAppState.setTelemetryTripMode(mode)
        saveSettings(settings.value.copy(telemetryTripMode = mode))
    }

    fun resetTelemetryTripBucket(mode: TelemetryTripMode) {
        if (!mode.supportsHoldReset) return
        RadarAppState.resetTelemetryTripBucket(mode)
        val latest = RadarAppState.telemetryGaugeState.value
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                settingsStore.savePersistedTelemetryBuckets(
                    trip1 = latest.trip1Bucket,
                    trip2 = latest.trip2Bucket
                )
            }
            runCatching {
                val repo = com.example.service.TelemetryLogRepository(getApplication<Application>())
                repo.saveTripPeakMetadataSync(
                    trip1 = com.example.service.TelemetryTripPeakMetadata.fromBucket(
                        TelemetryTripMode.TRIP_1,
                        latest.trip1Bucket
                    ),
                    trip2 = com.example.service.TelemetryTripPeakMetadata.fromBucket(
                        TelemetryTripMode.TRIP_2,
                        latest.trip2Bucket
                    )
                )
                RadarAppState.updateTelemetryLogStorageStats(repo.getCachedStats())
                repo.shutdown()
            }
        }
    }

    fun setGForceCometTailSeconds(seconds: Float) {
        val snapped = ((seconds * 2f).toInt() / 2f).coerceIn(
            com.example.state.TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
            com.example.state.TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
        )
        saveSettings(settings.value.copy(gForceCometTailSeconds = snapped))
    }

    fun calibrateGForceZero() {
        val speedMph = currentSpeedMph.value
        if (speedMph >= com.example.service.TelemetryGaugeTracker.PARKED_CALIBRATION_MAX_MPH) {
            val cur = RadarAppState.telemetryGaugeState.value
            RadarAppState.updateTelemetryGaugeState(
                cur.copy(calibrationFeedback = "Park vehicle (< 2 mph) before calibrating G-force")
            )
            return
        }
        if (serviceRunning.value) {
            RadarAppState.requestCalibrateGForceZero()
        } else {
            // Service offline fallback: zero stored offsets cleanly while parked
            val feedback = "Zeroed G-force resting offset (0.00g, 0.00g)"
            val updated = settings.value.copy(
                gForceCalibrationLatOffset = 0.0,
                gForceCalibrationLongOffset = 0.0
            )
            RadarAppState.applyGForceCalibrationFeedback(0.0, 0.0, feedback)
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { settingsStore.saveSettings(updated) }
            }
        }
    }

    /**
     * Persists vehicle-specific settings (name, avatar model/color/stripes, map icon scale,
     * Bluetooth binding, Garage/Guest pin, and cluster telemetry mode) into the per-vehicle
     * profile map.
     */
    fun saveVehicleProfile(profile: VehicleProfile) {
        val normalizedProfile = profile.withAaDisplayConfig(profile.toAaDisplayConfig())
        val normalizedAppearance = normalizedProfile.withAvatarAppearance(normalizedProfile.toAvatarAppearance())
        val fallbackDefaultName = VehicleProfile.defaultDisplayNameForModel(
            model = normalizedAppearance.avatarModel,
            mysteryVariant = normalizedAppearance.mysteryVehicleVariant
        )
        val trimmedName = normalizedAppearance.displayName.trim()
        val normalized = normalizedAppearance.copy(
            displayName = trimmedName.ifEmpty { fallbackDefaultName },
            hasCustomName = if (trimmedName.isEmpty()) false else normalizedAppearance.hasCustomName,
            mapIconScale = normalizedAppearance.effectiveMapIconScale()
        )
        val updatedMap = LinkedHashMap(RadarAppState.vehicleProfiles.value).apply {
            put(normalized.id, normalized)
        }
        RadarAppState.updateVehicleProfiles(updatedMap)
        if (RadarAppState.activeVehicleProfile.value.id == normalized.id) {
            RadarAppState.applyActiveVehicleProfile(normalized)
            syncActiveProfileExtendedAppearanceToSettings(normalized)
        }
        if (normalized.homeGarageOrientationPrompted &&
            RadarAppState.homeGarageOrientationPromptVehicleId.value == normalized.id
        ) {
            RadarAppState.dismissHomeGarageOrientationPrompt()
        }
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveVehicleProfile(normalized)
        }
    }

    /**
     * Manually saves the current valid GPS location (or explicit map coordinate override)
     * as the active vehicle's [ParkedVehiclePin] without requiring an Android Auto session.
     */
    fun setManualParkedPinHere(overrideLatLon: LatLngPoint? = null): ParkedVehiclePin? {
        val activeProfile = RadarAppState.activeVehicleProfile.value
        val vehicleId = activeProfile.id.trim()
        if (vehicleId.isEmpty()) return null

        val validatedOverride = overrideLatLon?.takeIf { pt ->
            pt.lat.isFinite() && pt.lng.isFinite() &&
                pt.lat in -90.0..90.0 && pt.lng in -180.0..180.0 &&
                (pt.lat != 0.0 || pt.lng != 0.0)
        }
        val favorites = RadarAppState.favoriteDestinations.value
        val fallbackHomePoint = favorites.firstOrNull { it.slotType == FavoriteSlotType.HOME }?.let { home ->
            if (home.hasEntrancePin) {
                LatLngPoint(home.entranceLat!!, home.entranceLon!!)
            } else {
                LatLngPoint(home.destination.lat, home.destination.lng)
            }
        }
        val targetPoint = validatedOverride
            ?: resolvePinHereCoordinates()
            ?: fallbackHomePoint
            ?: return null

        val liveLoc = RadarAppState.currentLocation.value
        val existingPin = RadarAppState.getParkedVehiclePin(vehicleId)
        val liveBearingDeg = liveLoc?.takeIf { loc ->
            loc.hasBearing() && loc.bearing.isFinite() &&
                (!loc.hasSpeed() || !loc.speed.isFinite() || loc.speed >= 0.5f)
        }?.let { loc ->
            val mod = loc.bearing % 360f
            if (mod < 0f) mod + 360f else mod
        }
        val entryBearingDeg = liveBearingDeg ?: existingPin?.entryBearingDeg

        val isAtHomeGarage = RadarForegroundService.isPinAtHomeGarage(
            pinLat = targetPoint.lat,
            pinLon = targetPoint.lng,
            favorites = favorites,
            savedGpsLossZones = RadarAppState.gpsLossZones.value
        )
        val gpsLossState = RadarAppState.gpsLossMuteState.value
        val isNoGpsParkingSpot = gpsLossState.isGpsLost ||
            gpsLossState.isMutedForGpsLoss ||
            gpsLossState.matchedZoneId != null ||
            !RadarForegroundService.isSolidGpsFixForParkedPin(liveLoc)
        val pin = ParkedVehiclePin(
            vehicleId = vehicleId,
            lat = targetPoint.lat,
            lon = targetPoint.lng,
            entryBearingDeg = entryBearingDeg,
            savedAtMs = System.currentTimeMillis(),
            isAtHomeGarage = isAtHomeGarage,
            isNoGpsParkingSpot = isNoGpsParkingSpot
        ).normalized()
        if (!pin.isValid()) return null

        RadarAppState.saveParkedVehiclePin(pin)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveParkedVehiclePin(pin) }
        }
        val homeSuffix = if (pin.isAtHomeGarage) " (Home Garage)" else ""
        val noGpsSuffix = if (pin.isNoGpsParkingSpot) " [No-GPS Spot]" else ""
        RadarAppState.appendLog(
            "PARKED PIN",
            "Manually pinned ${activeProfile.displayName}$homeSuffix$noGpsSuffix"
        )
        return pin
    }

    /**
     * Clears the active (or specified) vehicle's [ParkedVehiclePin] and exits cold-start
     * parked-pin hold/dead-reckoning state if currently active.
     */
    fun clearParkedPin(vehicleId: String = RadarAppState.activeVehicleProfile.value.id) {
        val cleanId = vehicleId.trim()
        if (cleanId.isEmpty()) return

        RadarAppState.clearParkedVehiclePin(cleanId)
        val drState = RadarAppState.deadReckoningState.value
        val isColdStartPinDrState = drState.speedSource == "Parked Pin Hold" ||
            drState.speedSource == "Backed-In Cap Hold" ||
            drState.speedSource == "CarHardware (Backed-In)"
        if (isColdStartPinDrState) {
            RadarAppState.updateDeadReckoningState(DeadReckoningState())
            RadarAppState.updateDeadReckoningPreviewPath(emptyList())
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.clearParkedVehiclePin(cleanId) }
        }
        RadarAppState.appendLog("PARKED PIN", "Cleared parked pin for $cleanId")
    }

    /**
     * Persists a vehicle's Home garage parking orientation (`NOSE_IN_FORWARD` or
     * `BACKED_IN_NOSE_OUT`), marks the one-time prompt as answered, and dismisses the prompt.
     */
    fun setHomeGarageOrientation(
        vehicleId: String,
        orientation: HomeGarageParkingOrientation
    ) {
        val cleanId = vehicleId.trim()
        if (cleanId.isEmpty()) return

        val existingMap = RadarAppState.vehicleProfiles.value
        val target = existingMap[cleanId]
            ?: RadarAppState.activeVehicleProfile.value.takeIf { it.id == cleanId }
        if (target != null) {
            val updated = target.copy(
                homeGarageParkingOrientation = orientation,
                homeGarageOrientationPrompted = true
            )
            val nextMap = LinkedHashMap(existingMap).apply {
                put(updated.id, updated)
            }
            RadarAppState.updateVehicleProfiles(nextMap)
            if (RadarAppState.activeVehicleProfile.value.id == updated.id) {
                RadarAppState.applyActiveVehicleProfile(updated)
            }
        }
        RadarAppState.dismissHomeGarageOrientationPrompt()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                settingsStore.saveVehicleHomeGarageOrientation(
                    profileId = cleanId,
                    orientation = orientation,
                    markPrompted = true
                )
            }
        }
        val label = if (orientation == HomeGarageParkingOrientation.BACKED_IN_NOSE_OUT) {
            "Backed In (Nose Out)"
        } else {
            "Pulled In Forward"
        }
        RadarAppState.appendLog("GARAGE", "Home garage orientation set to $label for $cleanId")
    }

    fun dismissHomeGarageOrientationPrompt() {
        RadarAppState.dismissHomeGarageOrientationPrompt()
    }

    private fun syncActiveProfileExtendedAppearanceToSettings(profile: VehicleProfile) {
        val appearance = profile.toAvatarAppearance()
        val cur = RadarAppState.settings.value
        val updated = cur.copy(
            customBodyColorHex = appearance.customBodyColorHex,
            customStripeColorHex = appearance.customStripeColorHex,
            paintFinish = appearance.paintFinish,
            reactiveBrakeLightsEnabled = appearance.reactiveBrakeLightsEnabled,
            reactiveAlertHaloMode = appearance.reactiveAlertHaloMode,
            reactiveSlipstreamEnabled = appearance.reactiveSlipstreamEnabled,
            reactiveSlipstreamMinMph = appearance.clampedReactiveSlipstreamMinMph
        )
        if (updated != cur) {
            RadarAppState.updateSettings(updated)
        }
    }

    /**
     * Shifts a vehicle one slot up (`directionDelta = -1`) or down (`directionDelta = +1`)
     * strictly within its current section (Garage or Guest).
     */
    fun moveVehicleProfile(profileId: String, directionDelta: Int) {
        val currentMap = RadarAppState.vehicleProfiles.value
        val reordered = com.example.state.VehicleProfileClassifier.moveProfileWithinSection(
            profiles = currentMap,
            profileId = profileId,
            directionDelta = directionDelta
        )
        if (reordered == currentMap) return
        RadarAppState.updateVehicleProfiles(reordered)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.replaceVehicleProfiles(reordered)
        }
    }

    /**
     * Moves a vehicle between Garage (pinned permanently) and Guest (45-day auto-prune).
     */
    fun setVehicleGaragePin(profileId: String, pinToGarage: Boolean) {
        val currentMap = RadarAppState.vehicleProfiles.value
        val updated = com.example.state.VehicleProfileClassifier.toggleGaragePin(
            profiles = currentMap,
            profileId = profileId,
            pinToGarage = pinToGarage
        )
        if (updated == currentMap) return
        RadarAppState.updateVehicleProfiles(updated)
        updated[profileId]?.let { toggled ->
            if (RadarAppState.activeVehicleProfile.value.id == profileId) {
                RadarAppState.applyActiveVehicleProfile(toggled)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.replaceVehicleProfiles(updated)
        }
    }

    fun confirmPassengerOverride() = RadarAppState.confirmPassengerOverride()

    fun clearPassengerOverride() = RadarAppState.clearPassengerOverride()

    /**
     * Manually switches the active vehicle profile immediately (remains open above 5 mph
     * without requiring passenger setup confirmation).
     */
    fun switchActiveVehicleProfile(profileId: String) {
        val target = RadarAppState.vehicleProfiles.value[profileId] ?: return
        RadarAppState.applyActiveVehicleProfile(target)
        syncActiveProfileExtendedAppearanceToSettings(target)
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveVehicleProfile(target)
        }
        RadarAppState.appendLog("VEHICLE", "Switched active vehicle to ${target.displayName}")
    }

    /**
     * Establishes or updates a Garage car entry from a selected Bluetooth connection,
     * whitelisting its MAC address for future auto-activation and associating any currently
     * connected radar detector with that vehicle.
     */
    fun establishVehicleFromBluetooth(deviceAddress: String, deviceName: String): VehicleProfile? {
        val cleanMac = deviceAddress.trim()
        if (cleanMac.isEmpty()) return null
        if (com.example.state.VehicleProfileClassifier.isWearableOrWatchName(deviceName)) {
            return null
        }
        val connState = RadarAppState.unidenConnectionState.value
        val connectedDetector = connState as? com.example.state.UnidenConnectionState.Connected
        val fallbackDetectorName = RadarAppState.activeDetectorCapabilities.value.modelName
        val detectorName = connectedDetector?.deviceName?.trim()?.ifEmpty { fallbackDetectorName }
        val detectorAddr = connectedDetector?.deviceAddress?.trim()?.takeIf { it.isNotEmpty() }

        val established = com.example.state.VehicleProfileClassifier.establishVehicleFromBluetooth(
            deviceAddress = cleanMac,
            deviceName = deviceName,
            profiles = RadarAppState.vehicleProfiles.value,
            connectedDetectorName = detectorName,
            connectedDetectorAddress = detectorAddr,
            nowMs = System.currentTimeMillis()
        )
        saveVehicleProfile(established)
        RadarAppState.applyActiveVehicleProfile(established)
        val detSuffix = if (detectorName != null) " • Associated detector: $detectorName" else ""
        RadarAppState.appendLog(
            "VEHICLE",
            "Whitelisted car Bluetooth ${established.displayName} (${established.bluetoothAddress})$detSuffix"
        )
        return established
    }

    /**
     * Persists the selected radar detector adapter family (`AUTO`, `UNIDEN`, `V1_GEN2`), updates
     * active capability preview cleanly, and switches the live coordinator session without
     * overwriting `AUTO` during auto-discovery.
     */
    fun selectAdapterType(adapterType: com.example.state.AdapterType) {
        val currentSettings = RadarAppState.settings.value
        val updatedSettings = currentSettings.copy(adapterType = adapterType)
        RadarAppState.updateSettings(updatedSettings)

        val previewCapabilities = when (adapterType) {
            com.example.state.AdapterType.V1_GEN2 ->
                com.example.state.DetectorCapabilities.VALENTINE_V1_GEN2
            com.example.state.AdapterType.UNIDEN ->
                currentSettings.unidenDetectorModel.capabilities
            com.example.state.AdapterType.AUTO -> {
                val isConnected =
                    RadarAppState.unidenConnectionState.value is com.example.state.UnidenConnectionState.Connected
                when {
                    isConnected -> RadarAppState.activeDetectorCapabilities.value
                    currentSettings.lastPairedBleUuid.equals(
                        com.example.uniden.V1Gen2Adapter.ESP_SERVICE_UUID.toString(),
                        ignoreCase = true
                    ) -> com.example.state.DetectorCapabilities.VALENTINE_V1_GEN2
                    else -> currentSettings.unidenDetectorModel.capabilities
                }
            }
        }
        RadarAppState.updateActiveDetectorCapabilities(previewCapabilities)
        RadarAppState.dispatch(RadarCommand.SetAdapterType(adapterType))
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.saveAdapterType(adapterType)
        }
    }

    /**
     * Dispatches a Valentine One Gen2 Analyzer Mode change (`ALL_BOGEYS`, `LOGIC`,
     * `ADVANCED_LOGIC`) over the canonical [DetectorCommand] bus and updates reactive mode state.
     */
    fun setV1AnalyzerMode(mode: com.example.state.V1AnalyzerModeOption) {
        RadarAppState.updateV1AnalyzerMode(mode)
        RadarAppState.dispatch(
            RadarCommand.SendDetectorCommand(
                com.example.state.DetectorCommand.SetV1AnalyzerMode(mode)
            )
        )
    }

    /**
     * Persists the selected Uniden detector model (or Auto-Detect) and reconfigures
     * the live [com.example.uniden.UnidenAdapter] capability contract.
     */
    fun selectUnidenDetectorModel(
        model: com.example.state.UnidenDetectorModel?,
        autoDetect: Boolean = (model == null)
    ) {
        val currentSettings = RadarAppState.settings.value
        val connectedDeviceName =
            (RadarAppState.unidenConnectionState.value as? com.example.state.UnidenConnectionState.Connected)?.deviceName
        val resolvedModel = when {
            model != null -> model
            !connectedDeviceName.isNullOrBlank() ->
                com.example.state.UnidenDetectorModel.detectFromAdvertisedName(
                    advertisedName = connectedDeviceName,
                    persistedModel = currentSettings.unidenDetectorModel
                )
            else -> currentSettings.unidenDetectorModel
        }
        val nextAdapterType = if (autoDetect) {
            com.example.state.AdapterType.AUTO
        } else {
            com.example.state.AdapterType.UNIDEN
        }
        val savedPreferred = currentSettings.preferredR8Address.trim()
        val shouldClearStalePreferred = if (!autoDetect && savedPreferred.isNotEmpty()) {
            val savedDeviceName = resolveKnownDeviceNameForAddress(savedPreferred)
            val savedIsV1 = isV1DeviceName(savedDeviceName) ||
                currentSettings.lastPairedBleUuid.equals(
                    com.example.uniden.V1Gen2Adapter.ESP_SERVICE_UUID.toString(),
                    ignoreCase = true
                )
            val savedExplicitModel = detectExplicitUnidenModelFromName(savedDeviceName)
            when {
                savedIsV1 -> true
                savedExplicitModel != null -> savedExplicitModel != resolvedModel
                else -> resolvedModel != currentSettings.unidenDetectorModel
            }
        } else {
            false
        }
        val nextPreferredAddress = if (shouldClearStalePreferred) "" else savedPreferred
        val nextLastPairedUuid = if (shouldClearStalePreferred &&
            currentSettings.lastPairedBleUuid.equals(
                com.example.uniden.V1Gen2Adapter.ESP_SERVICE_UUID.toString(),
                ignoreCase = true
            )
        ) {
            ""
        } else {
            currentSettings.lastPairedBleUuid
        }
        val updatedSettings = currentSettings.copy(
            adapterType = nextAdapterType,
            unidenDetectorModel = resolvedModel,
            preferredR8Address = nextPreferredAddress,
            lastPairedBleUuid = nextLastPairedUuid
        )
        RadarAppState.updateSettings(updatedSettings)
        if (!autoDetect || RadarAppState.activeDetectorCapabilities.value.adapterType != com.example.state.AdapterType.V1_GEN2) {
            RadarAppState.updateActiveDetectorCapabilities(resolvedModel.capabilities)
        }
        RadarAppState.dispatch(RadarCommand.SetAdapterType(nextAdapterType))
        RadarAppState.dispatch(
            RadarCommand.SetUnidenDetectorModel(
                model = resolvedModel,
                autoDetect = autoDetect
            )
        )
        viewModelScope.launch(Dispatchers.IO) {
            if (shouldClearStalePreferred) {
                settingsStore.savePreferredR8Address(
                    address = "",
                    adapterType = nextAdapterType
                )
            }
            settingsStore.saveAdapterType(nextAdapterType)
            settingsStore.saveUnidenDetectorModel(resolvedModel)
        }
    }

    /**
     * Creates a new custom Garage vehicle appended first-come-first-served and returns its ID.
     */
    fun addCustomGarageVehicle(): String {
        val currentMap = RadarAppState.vehicleProfiles.value
        val nextOrder = com.example.state.VehicleProfileClassifier.nextSortOrderForSection(
            profiles = currentMap.values,
            isGuestSection = false
        )
        val newId = "custom_vehicle_${System.currentTimeMillis()}"
        val defaultModel = com.example.state.VehicleAvatarModel.SEDAN
        val created = VehicleProfile(
            id = newId,
            displayName = VehicleProfile.defaultDisplayNameForModel(defaultModel),
            hasCustomName = false,
            avatarModel = defaultModel,
            paintColor = com.example.state.VehiclePaintColor.VELOCITY_BLUE,
            stripeStyle = com.example.state.VehicleStripeStyle.NONE,
            clusterTelemetryMode = com.example.state.ClusterTelemetryMode.CONTINUOUS_FULL_TRIP,
            isBuiltInPreset = false,
            isRentalGuest = false,
            mapIconScale = VehicleProfile.MAP_ICON_SCALE_STANDARD,
            sortOrder = nextOrder
        )
        saveVehicleProfile(created)
        return newId
    }

    /**
     * Adds one of the built-in featured vehicle preset templates (Mustang Mach-E, Ford Mustang,
     * 2018 Ford Flex, BMW E93, Lucid Air) on demand from the Garage "Add Vehicle" picker
     * without affecting other saved vehicles, and returns its ID.
     */
    fun addPresetGarageVehicle(presetId: String): String {
        val currentMap = RadarAppState.vehicleProfiles.value
        val template = VehicleProfile.createPresetById(presetId) ?: return addCustomGarageVehicle()
        val nextOrder = com.example.state.VehicleProfileClassifier.nextSortOrderForSection(
            profiles = currentMap.values,
            isGuestSection = false
        )
        val assignedId = if (currentMap.containsKey(template.id)) {
            "${template.id}_${System.currentTimeMillis()}"
        } else {
            template.id
        }
        val created = template.copy(
            id = assignedId,
            isBuiltInPreset = assignedId == template.id,
            isRentalGuest = false,
            sortOrder = nextOrder
        )
        saveVehicleProfile(created)
        return assignedId
    }

    /**
     * Forgets any non-active vehicle profile (including built-in presets).
     * Active vehicle is always protected from deletion.
     */
    fun deleteVehicleProfile(profileId: String) {
        val activeId = RadarAppState.activeVehicleProfile.value.id
        if (profileId == activeId) {
            return
        }
        val currentMap = RadarAppState.vehicleProfiles.value
        val deletedProfile = currentMap[profileId] ?: return

        val updatedMap = LinkedHashMap(currentMap).apply {
            remove(profileId)
        }
        viewModelScope.launch(Dispatchers.IO) {
            settingsStore.deleteVehicleProfile(profileId, activeProfileId = activeId)
            if (deletedProfile.isRentalGuest) {
                purgeVehiclePerformanceRuns(setOf(profileId))
            }
        }
        // Optimistically update in-memory state immediately for crisp UI response
        RadarAppState.updateVehicleProfiles(
            profiles = updatedMap,
            isGarageInitialized = true
        )
    }

    /**
     * Exports all saved Garage & Guest vehicle profiles into a versioned (`"schemaVersion": 1`)
     * JSON backup string and returns `(jsonPayload, vehicleCount)`.
     */
    fun exportGarageProfilesJson(): Pair<String, Int> {
        val profiles = RadarAppState.vehicleProfiles.value
        val activeId = RadarAppState.activeVehicleProfile.value.id
        return com.example.state.GarageBackupCodec.exportToJson(
            profiles = profiles,
            activeVehicleId = activeId
        )
    }

    /**
     * Validates and merges/upserts an imported Garage JSON payload (`"schemaVersion": 1`)
     * with backward-compatible defaults without wiping active trip/performance records or
     * mutating ephemeral Bandit/theme state.
     */
    fun importGarageProfilesJson(rawJson: String): com.example.state.GarageBackupCodec.ImportResult {
        val currentMap = RadarAppState.vehicleProfiles.value
        val result = com.example.state.GarageBackupCodec.importAndMergeFromJson(
            rawJson = rawJson,
            existingProfiles = currentMap
        )
        if (result is com.example.state.GarageBackupCodec.ImportResult.Success) {
            RadarAppState.updateVehicleProfiles(result.mergedProfiles)
            val currentActiveId = RadarAppState.activeVehicleProfile.value.id
            val updatedActive = result.mergedProfiles[currentActiveId]
                ?: result.activeVehicleIdHint?.let { result.mergedProfiles[it] }
                ?: result.mergedProfiles.values.firstOrNull()
            if (updatedActive != null) {
                RadarAppState.applyActiveVehicleProfile(updatedActive)
                syncActiveProfileExtendedAppearanceToSettings(updatedActive)
            }
            viewModelScope.launch(Dispatchers.IO) {
                settingsStore.replaceVehicleProfiles(result.mergedProfiles)
                if (updatedActive != null) {
                    settingsStore.saveVehicleProfile(updatedActive)
                }
            }
            RadarAppState.appendLog("VEHICLE", "Imported ${result.importedCount} Garage vehicle profiles from JSON backup")
        }
        return result
    }

    // Delegated Navigation & Search API
    fun updateSearchQuery(query: String) = navSearchDelegate.updateSearchQuery(query)
    fun submitSearchNow() = navSearchDelegate.submitSearchNow()
    fun selectPlaceAndNavigate(item: PlacePredictionItem) = navSearchDelegate.selectPlaceAndNavigate(item)
    fun selectRecentDestination(destination: RouteDestination) = navSearchDelegate.selectRecentDestination(destination)
    fun selectFavoriteDestination(favorite: FavoriteDestination) = navSearchDelegate.selectFavoriteDestination(favorite)
    fun saveFavoriteDestination(slotType: FavoriteSlotType, label: String, destination: RouteDestination) =
        navSearchDelegate.saveFavoriteDestination(slotType, label, destination)
    fun savePredictionAsFavorite(item: PlacePredictionItem, slotType: FavoriteSlotType, customLabel: String = "") =
        navSearchDelegate.savePredictionAsFavorite(item, slotType, customLabel)
    fun saveCurrentLocationAsFavorite(slotType: FavoriteSlotType, customLabel: String = ""): Boolean =
        navSearchDelegate.saveCurrentLocationAsFavorite(slotType, customLabel)
    fun updateFavoriteEntrancePin(
        id: String,
        entranceLat: Double?,
        entranceLon: Double?,
        pinZoneStreetOverride: String? = null,
        updateStreetOverride: Boolean = false
    ) = navSearchDelegate.updateFavoriteEntrancePin(
        id = id,
        entranceLat = entranceLat,
        entranceLon = entranceLon,
        pinZoneStreetOverride = pinZoneStreetOverride,
        updateStreetOverride = updateStreetOverride
    )
    fun updateFavoritePinZoneStreetOverride(id: String, streetOverride: String?) =
        navSearchDelegate.updateFavoritePinZoneStreetOverride(id, streetOverride)
    fun resolvePinHereCoordinates(): com.example.state.LatLngPoint? =
        navSearchDelegate.resolvePinHereCoordinates()
    fun removeFavoriteDestination(id: String) = navSearchDelegate.removeFavoriteDestination(id)
    fun stopNavigation() {
        if (RadarAppState.isSimulationLoopActive.value) return
        RadarAppState.stopNavigation()
    }
    fun clearActiveRouteOverview() {
        if (RadarAppState.isSimulationLoopActive.value) return
        RadarAppState.endActiveRouteEarly()
    }
    fun selectRouteAlternative(index: Int) {
        if (RadarAppState.isSimulationLoopActive.value) return
        if (serviceRunning.value) {
            RadarAppState.requestSelectRouteAlternative(index)
        } else {
            NavigatorHolder.selectRouteAlternative(index)
        }
    }
    fun togglePoiCategory(category: PoiCategory) = navSearchDelegate.togglePoiCategory(category)
    fun addPoiPitStop(poi: RoutePoi) {
        if (RadarAppState.isSimulationLoopActive.value) return
        NavigatorHolder.setPitStopWaypoint(poi)
    }
    fun clearPitStop() {
        if (RadarAppState.isSimulationLoopActive.value) return
        NavigatorHolder.clearPitStopWaypoint()
    }
    fun dismissTrafficSavingsNotice() = RadarAppState.updateTrafficSavingsNotice(null)
    fun toggleAvoidTolls() = navSearchDelegate.toggleAvoidTolls()
    fun toggleAvoidHighways() = navSearchDelegate.toggleAvoidHighways()
    fun refreshFavoriteEtas(force: Boolean = false) = navSearchDelegate.refreshFavoriteEtas(force)
    fun enrichSelectedEvPoiAvailability(poi: RoutePoi) = navSearchDelegate.enrichSelectedEvPoiAvailability(poi)

    fun endTripAndExit() {
        if (RadarAppState.isSimulationLoopActive.value) return
        saveCurrentTrip()
        RadarAppState.requestEndTripAndExit()
    }

    fun triggerAutoDriveSim() {
        if (RadarAppState.isSimulationLoopActive.value) return
        RadarAppState.requestAutoDriveSimulation()
    }

    // Delegated AI & Co-Pilot API
    fun generateAiDriveBrief() = aiDelegate.generateAiDriveBrief()
    fun speakAiBrief(speakableSummary: String) {
        if (speakableSummary.isNotBlank()) audioManager.speak(speakableSummary, queueFlush = true)
    }
    fun requestR8ThreatSummary(speakResult: Boolean = true) = aiDelegate.requestR8ThreatSummary(speakResult)
    fun askCopilot(question: String) = aiDelegate.askCopilot(question)
    fun tagEncountersWithAi() = aiDelegate.tagEncountersWithAi()

    fun startVoiceRecognition() {
        if (serviceRunning.value) {
            RadarAppState.startVoiceRecognition()
        } else {
            fallbackVoiceCoordinator.startListening()
        }
    }

    fun stopVoiceRecognition() {
        if (serviceRunning.value) {
            RadarAppState.stopVoiceRecognition()
        } else {
            fallbackVoiceCoordinator.stopListening()
        }
    }

    fun handleVoiceTranscript(transcript: String) {
        if (serviceRunning.value) {
            RadarAppState.dispatch(RadarCommand.ProcessVoiceTranscript(transcript))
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
                val activeProfile = RadarAppState.activeVehicleProfile.value
                val (vehicleId, vehicleName) = if (!activeProfile.isStandaloneDefault) {
                    com.example.state.PerformanceRunRecord.resolveTag(activeProfile.id, activeProfile.displayName)
                } else {
                    com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_ID to
                        com.example.state.PerformanceRunRecord.UNASSIGNED_VEHICLE_NAME
                }
                val liveBucket = RadarAppState.telemetryGaugeState.value.liveBucket
                val hasGForce = liveBucket.hasGForceData
                val hasAlt = liveBucket.hasAltimeterData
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
                            speedTrapsCount = snap.speedTrapsCount,
                            destinationName = snap.destinationName,
                            vehicleId = vehicleId,
                            vehicleName = vehicleName,
                            radarBandCounts = snap.radarBandCounts.filterValues { it > 0 },
                            peakCombinedG = if (hasGForce) liveBucket.peakCombinedG else null,
                            peakLateralG = if (hasGForce) liveBucket.peakLateralG else null,
                            peakAccelG = if (hasGForce) liveBucket.peakAccelG else null,
                            peakBrakeG = if (hasGForce) liveBucket.peakBrakeG else null,
                            elevationGainMeters = if (hasAlt) liveBucket.totalClimbMeters else null,
                            elevationLossMeters = if (hasAlt) liveBucket.totalDescentMeters else null
                        )
                    )
                }
            }
        }
    }

    fun deleteTrip(tripId: String) {
        viewModelScope.launch {
            tripSummaryStore.deleteTrip(tripId)
            RadarAppState.appendLog("TRIP", "Deleted saved trip")
        }
    }

    fun toggleTripPinned(tripId: String, onResult: (Result<Boolean>) -> Unit = {}) {
        viewModelScope.launch {
            val result = tripSummaryStore.toggleTripPinned(tripId)
            result.onSuccess { isPinned ->
                RadarAppState.appendLog(
                    "TRIP",
                    if (isPinned) "Pinned saved trip ($tripId)" else "Unpinned saved trip ($tripId)"
                )
            }
            onResult(result)
        }
    }

    fun clearTripHistory() {
        viewModelScope.launch { tripSummaryStore.clearHistory() }
    }

    // Delegated Heatmap & Auto-Mute API
    fun setHeatmapFilterMode(mode: HeatmapFilterMode) = heatmapDelegate.setHeatmapFilterMode(mode)
    fun toggleHeatmapBandGroup(group: RadarBandFilterGroup) = heatmapDelegate.toggleHeatmapBandGroup(group)
    fun setVisibleHeatmapBands(bands: Set<RadarBand>) = heatmapDelegate.setVisibleHeatmapBands(bands)
    fun setChartTimeWindow(window: ChartTimeWindow) = heatmapDelegate.setChartTimeWindow(window)
    fun setHeatmapTimeWindow(window: HeatmapTimeWindow) = heatmapDelegate.setHeatmapTimeWindow(window)
    fun setHeatmapBandQuickFilter(filter: HeatmapBandQuickFilter) = heatmapDelegate.setHeatmapBandQuickFilter(filter)
    fun setShowMutedHeatmapAlerts(show: Boolean) = heatmapDelegate.setShowMutedHeatmapAlerts(show)
    fun setShowHeatmapCountCircles(show: Boolean) = heatmapDelegate.setShowHeatmapCountCircles(show)
    fun setShowMuteZonesOverlay(show: Boolean) = heatmapDelegate.setShowMuteZonesOverlay(show)
    fun setHeatmapWeakSignalThreshold(thresholdTen: Int) = heatmapDelegate.setHeatmapWeakSignalThreshold(thresholdTen)
    fun lockoutCluster(cluster: HeatMapCluster) = heatmapDelegate.lockoutCluster(cluster)
    fun createAutoMuteZoneFromGroup(group: HeatmapAlertGroup, radiusMeters: Double = group.suggestedRadiusMeters): AutoMuteZoneEntity? =
        heatmapDelegate.createAutoMuteZoneFromGroup(group, radiusMeters)
    fun acceptAutoMuteSuggestion(suggestion: AutoMuteSuggestion): AutoMuteZoneEntity =
        heatmapDelegate.acceptAutoMuteSuggestion(suggestion)
    fun rejectAutoMuteSuggestion(suggestion: AutoMuteSuggestion) = heatmapDelegate.rejectAutoMuteSuggestion(suggestion)
    fun toggleAutoMuteZone(zoneId: String) = heatmapDelegate.toggleAutoMuteZone(zoneId)
    fun deleteAutoMuteZone(zoneId: String) = heatmapDelegate.deleteAutoMuteZone(zoneId)
    fun resetRejectedSuggestions() = heatmapDelegate.resetRejectedSuggestions()
    fun muteClusterSignature(
        cluster: HeatmapSpatialCluster,
        signature: HeatmapClusterSignature,
        radiusMeters: Double = 180.0,
        matchHeading: Boolean = (signature.band == RadarBand.MRCD && signature.avgBearingDeg != null),
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
    ): AutoMuteZoneEntity? = heatmapDelegate.muteClusterSignature(
        cluster, signature, radiusMeters, matchHeading, headingToleranceDeg
    )
    fun unmuteClusterSignature(signature: HeatmapClusterSignature) = heatmapDelegate.unmuteClusterSignature(signature)
    fun updateAutoMuteZoneHeadingMatch(
        zoneId: String,
        matchHeading: Boolean,
        headingToleranceDeg: Double = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG
    ) = heatmapDelegate.updateAutoMuteZoneHeadingMatch(zoneId, matchHeading, headingToleranceDeg)
    fun updateAutoMuteZoneRadius(zoneId: String, radiusMeters: Double) =
        heatmapDelegate.updateAutoMuteZoneRadius(zoneId, radiusMeters)
    fun deleteEncounterById(alertId: String) = heatmapDelegate.deleteEncounterById(alertId)
    fun deleteClusterEncounters(alertIds: List<String>) = heatmapDelegate.deleteClusterEncounters(alertIds)
    suspend fun exportHeatmapBackupJson(
        includeAutoLearnedAndCachedOsm: Boolean = false
    ): String = heatmapDelegate.exportHeatmapBackupJson(
        includeAutoLearnedAndCachedOsm = includeAutoLearnedAndCachedOsm
    )

    suspend fun importHeatmapBackupJson(rawJson: String): Result<MergeBackupPlan> =
        heatmapDelegate.importHeatmapBackupJson(rawJson).onSuccess { plan ->
            if (plan.trafficCamerasAdded > 0) {
                runCatching {
                    val status = RadarAppState.trafficCameraDbStatus.value
                    settingsStore.saveTrafficCameraDbMetadata(
                        speedCameraCount = status.speedCameraCount,
                        redLightCameraCount = status.redLightCameraCount,
                        combinedCameraCount = status.combinedCameraCount,
                        totalCameraCount = status.totalCameraCount,
                        lastUpdatedMs = System.currentTimeMillis(),
                        lastMirrorLabel = status.lastMirrorLabel
                    )
                }
            }
        }

    // Share Intel Mode pass-throughs
    fun enterShareIntelMode() {
        heatmapDelegate.refreshIntelShareState()
        _isShareIntelMode.value = true
    }

    fun exitShareIntelMode(clearSelection: Boolean = true) {
        _isShareIntelMode.value = false
        if (clearSelection) {
            heatmapDelegate.clearSelectedIntelExportTiles()
        }
    }

    fun refreshIntelShareState() = heatmapDelegate.refreshIntelShareState()
    fun toggleIntelExportTile(tileId: String): Boolean = heatmapDelegate.toggleIntelExportTile(tileId)
    fun setSelectedIntelExportTiles(tileIds: Collection<String>) =
        heatmapDelegate.setSelectedIntelExportTiles(tileIds)
    fun clearSelectedIntelExportTiles() = heatmapDelegate.clearSelectedIntelExportTiles()
    fun setIntelExportRoadFilter(filter: IntelRoadFilter) =
        heatmapDelegate.setIntelExportRoadFilter(filter)
    fun dropIntelExportTiles(tileIds: Set<String>) =
        heatmapDelegate.dropIntelExportTiles(tileIds)
    fun updateIntelContributorHandle(rawHandle: String): IntelSharePrefs =
        heatmapDelegate.updateIntelContributorHandle(rawHandle)
    fun regenerateIntelScoutHandle(): IntelSharePrefs =
        heatmapDelegate.regenerateIntelScoutHandle()
    fun setIntelExportAnonymously(anonymous: Boolean): IntelSharePrefs =
        heatmapDelegate.setIntelExportAnonymously(anonymous)

    suspend fun exportIntelPackJson(
        options: IntelPackExportOptions
    ): Result<Pair<IntelPackDocument, String>> =
        heatmapDelegate.exportIntelPackJson(options)

    fun previewIntelPackJson(
        rawJson: String
    ): Result<Pair<IntelPackDocument, IntelPackPreviewSummary>> =
        heatmapDelegate.previewIntelPackJson(rawJson)

    suspend fun importIntelPackJson(
        rawJson: String,
        options: IntelPackImportOptions = IntelPackImportOptions()
    ): Result<IntelPackImportResult> =
        heatmapDelegate.importIntelPackJson(rawJson = rawJson, options = options).onSuccess { result ->
            if (result.camerasImported > 0) {
                runCatching {
                    val status = RadarAppState.trafficCameraDbStatus.value
                    settingsStore.saveTrafficCameraDbMetadata(
                        speedCameraCount = status.speedCameraCount,
                        redLightCameraCount = status.redLightCameraCount,
                        combinedCameraCount = status.combinedCameraCount,
                        totalCameraCount = status.totalCameraCount,
                        lastUpdatedMs = System.currentTimeMillis(),
                        lastMirrorLabel = status.lastMirrorLabel
                    )
                }
            }
        }

    suspend fun removeImportedIntelPack(packId: String): Result<ImportedIntelPackRecord?> =
        heatmapDelegate.removeImportedIntelPack(packId = packId)

    fun pruneExpired30DayHistory() = heatmapDelegate.pruneExpired30DayHistory()
    fun clearAllAlertHistory() = heatmapDelegate.clearAllAlertHistory()
    fun toggleLockoutRule(ruleId: String) = heatmapDelegate.toggleAutoMuteZone(ruleId)
    fun deleteLockoutRule(ruleId: String) = heatmapDelegate.deleteAutoMuteZone(ruleId)
    fun clearAllLockoutRules() = heatmapDelegate.clearAllLockoutRules()
    fun clearEncounters() = heatmapDelegate.clearEncounters()
    fun toggleSabreEnforcementOnly() = heatmapDelegate.toggleSabreEnforcementOnly()
    fun setShowRoadControlsOverlay(show: Boolean) = heatmapDelegate.setShowRoadControlsOverlay(show)
    fun findActiveHeatmapRoadControlNear(
        latitude: Double,
        longitude: Double
    ): com.example.state.HeatmapRoadControlPin? =
        heatmapDelegate.findActiveHeatmapRoadControlNear(latitude = latitude, longitude = longitude)
    fun insertOrResolveHeatmapRoadControl(
        controlType: com.example.state.RoadControlType,
        latitude: Double,
        longitude: Double,
        roadName: String? = null,
        onResolvedPinId: (String) -> Unit = {}
    ) = heatmapDelegate.insertOrResolveHeatmapRoadControl(
        controlType = controlType,
        latitude = latitude,
        longitude = longitude,
        roadName = roadName,
        serviceRunning = serviceRunning.value,
        onResolvedPinId = onResolvedPinId
    )
    fun switchHeatmapRoadControlType(pin: com.example.state.HeatmapRoadControlPin) =
        heatmapDelegate.switchHeatmapRoadControlType(pin, serviceRunning.value)
    fun confirmHeatmapRoadControl(pin: com.example.state.HeatmapRoadControlPin) =
        heatmapDelegate.confirmHeatmapRoadControl(pin, serviceRunning.value)
    fun deleteAndIgnoreHeatmapRoadControl(pin: com.example.state.HeatmapRoadControlPin) =
        heatmapDelegate.deleteAndIgnoreHeatmapRoadControl(pin, serviceRunning.value)
    fun setTrafficLightRlcMrcdLockout(
        pin: com.example.state.HeatmapRoadControlPin,
        enabled: Boolean
    ) = heatmapDelegate.setTrafficLightRlcMrcdLockout(pin, enabled, serviceRunning.value)
    fun demoteHeatmapRoadControlFromRlc(pin: com.example.state.HeatmapRoadControlPin) =
        heatmapDelegate.demoteHeatmapRoadControlFromRlc(pin)
    fun restoreHeatmapRoadControlToRlc(pin: com.example.state.HeatmapRoadControlPin) =
        heatmapDelegate.restoreHeatmapRoadControlToRlc(pin)
    fun clearSabreHistory() = heatmapDelegate.clearSabreHistory()

    fun toggleInstantMute60s() {
        val nowMs = System.currentTimeMillis()
        val anyMuteActive = RadarAppState.isInstantMuteActive(nowMs) ||
            RadarAppState.r8Muted.value ||
            RadarAppState.isUnifiedHudMuted(nowMs)
        if (anyMuteActive) {
            RadarAppState.unmuteAllAndSyncHardware(nowMs)
        } else {
            if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
                startHudService()
            }
            audioManager.silenceRadarSpeech()
            RadarAppState.activateInstantMute(RadarAppState.INSTANT_MUTE_DURATION_MS)
        }
    }

    fun executeQuickBogeyMute(sourceTag: String = "QUICK") {
        if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
            startHudService()
        }
        audioManager.silenceRadarSpeech()
        RadarAppState.activateQuickBogeyMute(durationMs = RadarAppState.MAX_MUTE_DURATION_MS)
        val connected = RadarAppState.unidenConnectionState.value is com.example.state.UnidenConnectionState.Connected
        RadarAppState.publishR8CommandFeedback(
            RadarAppState.R8CommandFeedback(
                command = "MUTE",
                deliveredToHardware = connected,
                message = "MUTED 30s"
            )
        )
        audioManager.playMuteConfirmationChirp()
        RadarAppState.appendLog("MUTE", "Quick bogey mute triggered ($sourceTag)")
    }

    fun executeQuickLockoutSignal() {
        val active = RadarAppState.activeRadarAlert.value
        val loc = RadarAppState.currentLocation.value
        val feedback = when {
            active == null || loc == null -> "No lockable signal active"
            active.band == RadarBand.K || active.band == RadarBand.X || active.band == RadarBand.MRCD -> {
                if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
                    startHudService()
                    viewModelScope.launch {
                        delay(220L)
                        RadarAppState.requestLockoutActiveAlert()
                    }
                } else {
                    RadarAppState.requestLockoutActiveAlert()
                }
                "Signal locked out"
            }
            active.band == RadarBand.KA || active.band == RadarBand.LASER ->
                "Cannot lock out ${active.band.displayName}"
            else -> "No lockable signal active"
        }
        RadarAppState.publishR8CommandFeedback(
            RadarAppState.R8CommandFeedback(
                command = "LOCKOUT",
                deliveredToHardware = feedback == "Signal locked out",
                message = feedback
            )
        )
        audioManager.speakVoiceCommandFeedback(feedback)
    }

    fun handleQuickActionIntent(intent: Intent?): Boolean {
        return when (intent?.action) {
            ACTION_MUTE_BOGEY -> {
                executeQuickBogeyMute(sourceTag = "SHORTCUT")
                true
            }
            ACTION_LOCKOUT_SIGNAL -> {
                executeQuickLockoutSignal()
                true
            }
            else -> false
        }
    }

    fun shouldConsumeVolumeKeyForQuickMute(): Boolean {
        if (!RadarAppState.settings.value.volumeKeyQuickMuteEnabled) return false
        return RadarAppState.isUnmutedRadarAlertActiveNow()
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

    fun submitCrowdVote(alertId: String, vote: CrowdVoteType) = RadarAppState.submitCrowdVote(alertId, vote)
    fun reportPoliceTrap() {
        if (!serviceRunning.value && _permissions.value.canStartForegroundService) {
            startHudService()
            viewModelScope.launch {
                delay(220L)
                RadarAppState.reportCrowdTrap(SabreAlertType.POLICE)
            }
        } else {
            RadarAppState.reportCrowdTrap(SabreAlertType.POLICE)
        }
    }

    fun refreshAircraftOverlay() {
        if (serviceRunning.value) {
            RadarAppState.requestRefreshAircraft()
            return
        }
        val loc = currentLocation.value ?: return
        viewModelScope.launch {
            val targets = MapOverlaysRepository.fetchNearbyAircraft(loc)
            RadarAppState.updateAircraftTargets(targets)
        }
    }

    val mapTileCacheStats: StateFlow<com.example.service.MapTileCacheStats>
        get() = MapTileCacheManager.stats

    fun refreshMapTileCacheStats() {
        MapTileCacheManager.refreshStatsAsync(getApplication())
    }

    fun clearMapTileCache() {
        MapTileCacheManager.clearCacheAsync(getApplication())
    }

    fun setMapTileCacheMaxMb(mb: Int) {
        val cap = sanitizeMapTileCacheMaxMb(mb)
        val current = settings.value
        if (current.mapTileCacheMaxMb != cap) {
            RadarAppState.updateSettings(current.copy(mapTileCacheMaxMb = cap))
        }
        RadarHudApplication.mirrorMapTileCacheLimitMb(getApplication(), cap)
        MapTileCacheManager.applyCacheLimitMb(cap)
        mapTileCacheTrimJob?.cancel()
        mapTileCacheTrimJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setMapTileCacheMaxMb(cap)
                MapTileCacheManager.trimCacheToLimitOnIo(cap)
                MapTileCacheManager.refreshStatsAsync(getApplication())
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal map tile cache limit persistence/trim error; stats remain consistent.
            }
        }
    }

    fun setTwistyRouteEnabled(enabled: Boolean) {
        val current = settings.value
        if (current.twistyRouteEnabled != enabled) {
            RadarAppState.updateSettings(current.copy(twistyRouteEnabled = enabled))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setTwistyRouteEnabled(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference persistence failure; state remains consistent.
            }
        }
    }

    fun setTwistyWindingness(level: TwistyLevel) {
        val current = settings.value
        if (current.twistyWindingness != level) {
            RadarAppState.updateSettings(current.copy(twistyWindingness = level))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setTwistyWindingness(level)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference persistence failure; state remains consistent.
            }
        }
    }

    fun setTwistyHilliness(level: TwistyLevel) {
        val current = settings.value
        if (current.twistyHilliness != level) {
            RadarAppState.updateSettings(current.copy(twistyHilliness = level))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setTwistyHilliness(level)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference persistence failure; state remains consistent.
            }
        }
    }

    fun setTwistyMaxDetourCap(cap: TwistyDetourCap) {
        val current = settings.value
        if (current.twistyMaxDetourCap != cap) {
            RadarAppState.updateSettings(current.copy(twistyMaxDetourCap = cap))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setTwistyMaxDetourCap(cap)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference persistence failure; state remains consistent.
            }
        }
    }

    fun setShowBreadcrumbs7Day(enabled: Boolean) {
        saveSettings(settings.value.copy(showBreadcrumbs7Day = enabled))
    }

    fun clearBreadcrumbs7Day() {
        if (serviceRunning.value) {
            RadarAppState.dispatch(RadarCommand.ClearBreadcrumbs)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val dao = com.example.db.RadarAlertDatabase.getInstance(getApplication()).routeBreadcrumbDao()
                    dao.deleteAll()
                }
                RadarAppState.updateBreadcrumbs7Day(emptyList(), rawCount = 0)
            }
        }
    }

    fun setShowAltitudeInStatusPill(enabled: Boolean) {
        saveSettings(settings.value.copy(showAltitudeInStatusPill = enabled))
    }

    fun setThinNavEnabled(enabled: Boolean) {
        val current = settings.value
        if (current.thinNavEnabled != enabled) {
            RadarAppState.updateSettings(current.copy(thinNavEnabled = enabled))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setThinNavEnabled(enabled)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference persistence failure; state remains consistent.
            }
        }
    }

    fun setThinNavEtaDeadbandMinutes(minutes: Int) {
        val clamped = RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(minutes)
        val current = settings.value
        if (current.thinNavEtaDeadbandMinutes != clamped) {
            RadarAppState.updateSettings(current.copy(thinNavEtaDeadbandMinutes = clamped))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settingsStore.setThinNavEtaDeadbandMinutes(clamped)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal preference persistence failure; state remains consistent.
            }
        }
    }

    fun setSpeedCameraAlertsEnabled(enabled: Boolean) {
        saveSettings(settings.value.copy(speedCameraAlertsEnabled = enabled))
    }

    fun setRedLightCameraAlertsEnabled(enabled: Boolean) {
        saveSettings(settings.value.copy(redLightCameraAlertsEnabled = enabled))
    }

    fun confirmSaveGpsLossZone(label: String? = null) {
        RadarAppState.requestConfirmSaveGpsLossZone(label)
    }

    fun dismissGpsLossPrompt() {
        RadarAppState.requestDismissGpsLossPrompt()
    }

    fun toggleGpsLossZone(zoneId: String, enabled: Boolean) {
        if (serviceRunning.value) {
            RadarAppState.requestToggleGpsLossZone(zoneId, enabled)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    com.example.db.RadarAlertDatabase.getInstance(getApplication())
                        .gpsLossMuteZoneDao()
                        .setZoneEnabled(zoneId, enabled)
                }
                RadarAppState.updateGpsLossZones(
                    RadarAppState.gpsLossZones.value.map { z ->
                        if (z.id == zoneId) z.copy(enabled = enabled) else z
                    }
                )
            }
        }
    }

    fun deleteGpsLossZone(zoneId: String) {
        if (serviceRunning.value) {
            RadarAppState.requestDeleteGpsLossZone(zoneId)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    com.example.db.RadarAlertDatabase.getInstance(getApplication())
                        .gpsLossMuteZoneDao()
                        .deleteZone(zoneId)
                }
                RadarAppState.updateGpsLossZones(
                    RadarAppState.gpsLossZones.value.filterNot { it.id == zoneId }
                )
            }
        }
    }

    fun resetPerformanceTrip() {
        RadarAppState.requestResetPerformanceTrip()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { settingsStore.saveLastPerformanceTripSessionId("") }
        }
    }

    private suspend fun rebuildOfflinePerformanceSummaryFromRoom() {
        val runs = com.example.db.RadarAlertDatabase.getInstance(getApplication())
            .performanceRunDao()
            .getAllRuns()
            .mapNotNull { it.toModel() }
        val lastTripId = settingsStore.getLastPerformanceTripSessionId()
        val current = RadarAppState.performanceSummary.value
        val shouldHoldTrip = current.isHoldingLastTrip || current.tripBests.isNotEmpty()
        val engine = com.example.service.PerformanceTelemetryEngine().apply {
            setUseMetricUnits(RadarAppState.settings.value.useMetricUnits)
            seedPersistedRuns(
                runs = runs,
                lastTripSessionId = if (shouldHoldTrip) current.tripSessionId.ifBlank { lastTripId } else null,
                holdAsLastTrip = shouldHoldTrip
            )
        }
        RadarAppState.updatePerformanceSummary(engine.buildSummary())
    }

    private suspend fun purgeVehiclePerformanceRuns(vehicleIds: Set<String>) {
        if (vehicleIds.isEmpty()) return
        if (serviceRunning.value) {
            RadarAppState.requestDeleteVehiclePerformanceRuns(vehicleIds)
        } else {
            runCatching {
                com.example.db.RadarAlertDatabase.getInstance(getApplication())
                    .performanceRunDao()
                    .deleteByVehicleIds(vehicleIds.toList())
            }
            runCatching { rebuildOfflinePerformanceSummaryFromRoom() }
        }
    }

    fun resetPerformanceMetric(
        metricType: com.example.state.PerformanceMetricType,
        vehicleId: String? = null
    ) {
        if (serviceRunning.value) {
            RadarAppState.requestResetPerformanceMetric(metricType = metricType, vehicleId = vehicleId)
        } else {
            val persistedKeys = metricType.persistedKeys()
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val dao = com.example.db.RadarAlertDatabase.getInstance(getApplication())
                        .performanceRunDao()
                    if (vehicleId != null) {
                        dao.deleteByMetricTypesAndVehicle(persistedKeys, vehicleId)
                    } else {
                        dao.deleteByMetricTypes(persistedKeys)
                    }
                }
                runCatching { rebuildOfflinePerformanceSummaryFromRoom() }
            }
        }
    }

    fun clearPerformanceRecords(vehicleIds: Set<String>? = null) {
        if (serviceRunning.value) {
            RadarAppState.requestClearPerformanceRecords(vehicleIds = vehicleIds)
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val dao = com.example.db.RadarAlertDatabase.getInstance(getApplication())
                        .performanceRunDao()
                    if (vehicleIds != null) {
                        if (vehicleIds.isNotEmpty()) {
                            dao.deleteByVehicleIds(vehicleIds.toList())
                        }
                    } else {
                        dao.deleteAll()
                    }
                }
                if (vehicleIds == null) {
                    RadarAppState.updatePerformanceSummary(com.example.state.PerformanceSummaryState())
                } else {
                    runCatching { rebuildOfflinePerformanceSummaryFromRoom() }
                }
            }
        }
    }

    fun exportSessionGpx(
        activityContext: android.content.Context,
        onResult: (Result<String>) -> Unit = {}
    ) {
        exportSessionGeospatial(
            activityContext = activityContext,
            format = com.example.service.GeospatialExportFormat.GPX,
            onResult = onResult
        )
    }

    fun exportSessionGeoJson(
        activityContext: android.content.Context,
        onResult: (Result<String>) -> Unit = {}
    ) {
        exportSessionGeospatial(
            activityContext = activityContext,
            format = com.example.service.GeospatialExportFormat.GEOJSON,
            onResult = onResult
        )
    }

    private fun exportSessionGeospatial(
        activityContext: android.content.Context,
        format: com.example.service.GeospatialExportFormat,
        onResult: (Result<String>) -> Unit
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val nowMs = System.currentTimeMillis()
                    val cutoffMs = nowMs - com.example.service.SessionGeospatialExporter.DEFAULT_EXPORT_WINDOW_MS
                    val breadcrumbRepo = com.example.service.RouteBreadcrumbRepository(appCtx)
                    val breadcrumbs = breadcrumbRepo.getBreadcrumbsSince(cutoffMs)
                    val encounters = alertDbRepository.getRadarEncountersSince(cutoffMs)
                    val activeSabre = RadarAppState.filteredSabreAlerts.value
                        .ifEmpty { RadarAppState.rawSabreAlerts.value }

                    val payload = when (format) {
                        com.example.service.GeospatialExportFormat.GPX ->
                            com.example.service.SessionGeospatialExporter.buildGpx11Xml(
                                breadcrumbs = breadcrumbs,
                                encounters = encounters,
                                sabreAlerts = activeSabre,
                                generatedAtMs = nowMs
                            )
                        com.example.service.GeospatialExportFormat.GEOJSON ->
                            com.example.service.SessionGeospatialExporter.buildGeoJsonFeatureCollection(
                                breadcrumbs = breadcrumbs,
                                encounters = encounters,
                                sabreAlerts = activeSabre,
                                generatedAtMs = nowMs
                            )
                    }
                    val file = com.example.service.SessionGeospatialExporter.writeExportFile(
                        context = appCtx,
                        format = format,
                        content = payload,
                        nowMs = nowMs
                    )
                    _sessionExportStorageStats.value =
                        com.example.service.SessionGeospatialExporter.refreshStorageStats(appCtx, breadcrumbRepo)
                    val shareIntent = com.example.service.SessionGeospatialExporter.buildShareIntent(
                        context = appCtx,
                        file = file,
                        format = format
                    )
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        activityContext.startActivity(shareIntent)
                    }
                    val summary = "Exported ${format.label}: ${breadcrumbs.size} track segs, ${encounters.size} R8 hits, ${activeSabre.size} WzSabre"
                    RadarAppState.appendLog("EXPORT", "$summary (${file.name})")
                    summary
                }
            }
            onResult(result)
        }
    }

    fun refreshSessionExportStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val appCtx = getApplication<Application>()
                val stats = com.example.service.SessionGeospatialExporter.refreshStorageStats(appCtx)
                _sessionExportStorageStats.value = stats
            }
        }
    }

    fun clearSessionExportsAndBreadcrumbs(
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val breadcrumbRepo = com.example.service.RouteBreadcrumbRepository(appCtx)
                    val (prevCrumbCount, _) = breadcrumbRepo.estimateStorageFootprint()
                    val deletedExports = com.example.service.SessionGeospatialExporter.clearSessionExportFiles(appCtx)
                    breadcrumbRepo.clearAll()
                    if (serviceRunning.value) {
                        RadarAppState.dispatch(RadarCommand.ClearBreadcrumbs)
                    }
                    RadarAppState.updateBreadcrumbs7Day(emptyList(), rawCount = 0)
                    _sessionExportStorageStats.value =
                        com.example.service.SessionGeospatialExporter.refreshStorageStats(appCtx, breadcrumbRepo)
                    val summary = "Cleared $deletedExports export file(s) and $prevCrumbCount breadcrumb segment(s)"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun shareBleHexLog(
        activityContext: android.content.Context,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    BlePacketLogger.init(appCtx)
                    BlePacketLogger.flushToDiskNow()
                    val frameCount = BlePacketLogger.getExportableEntryCount(appCtx)
                    val file = BlePacketLogger.writeExportLogFile(context = appCtx)
                    val shareIntent = BlePacketLogger.buildShareLogIntent(context = appCtx, file = file)
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        activityContext.startActivity(shareIntent)
                    }
                    val summary = "Exported BLE Hex Log: $frameCount line(s) (${file.name})"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun setCarHardwareSnoopEnabled(enabled: Boolean) {
        val appCtx = getApplication<Application>()
        CarHardwareSnoopLogger.setUserEnabled(appCtx, enabled)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                CarHardwareSnoopLogger.init(appCtx)
                settingsStore.saveCarHardwareSnoopUserChoice(enabled)
            }
        }
    }

    fun toggleCarHardwareSnoopEnabled() {
        setCarHardwareSnoopEnabled(!CarHardwareSnoopLogger.isEnabled())
    }

    fun clearCarHardwareSnoopLog(
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    CarHardwareSnoopLogger.clearLog(
                        context = appCtx,
                        resetChannelAvailability = true
                    )
                    val summary = "Cleared CarHardware snoop log (0.0 MB / 10.0 MB)"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun shareCarHardwareSnoopLog(
        activityContext: android.content.Context,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    CarHardwareSnoopLogger.init(appCtx)
                    val file = CarHardwareSnoopLogger.streamExportToFile(context = appCtx)
                    val shareIntent = CarHardwareSnoopLogger.buildShareExportIntent(
                        context = appCtx,
                        file = file
                    )
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        activityContext.startActivity(shareIntent)
                    }
                    val sizeLabel = CarHardwareSnoopLogger.formatUsedSpace(file.length())
                    val summary = "Exported CarHardware Snoop Log ($sizeLabel, ${file.name})"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun refreshTelemetryLogStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val repo = com.example.service.TelemetryLogRepository(getApplication<Application>())
                val stats = repo.refreshStatsSync()
                RadarAppState.updateTelemetryLogStorageStats(stats)
                repo.shutdown()
            }
        }
    }

    /**
     * One-shot refresh for DiagnosticsScreen entry or manual refresh tap (zero background polling).
     */
    fun refreshDiagnosticsSnapshot() {
        val appCtx = getApplication<Application>()
        BlePacketLogger.init(appCtx)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { CarHardwareSnoopLogger.init(appCtx) }
        }
        refreshPermissions()
        refreshTelemetryLogStorageStats()
        refreshSessionExportStorageStats()
        refreshOsmCameraSyncLogStats()
        runCatching {
            com.example.service.MapTileCacheManager.refreshStatsAsync(appCtx)
        }
    }

    fun shareTelemetryLog(
        activityContext: android.content.Context,
        scope: com.example.service.TelemetryExportScope,
        format: com.example.service.TelemetryExportFormat,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val nowMs = System.currentTimeMillis()
                    val (payload, sampleCount) = buildTelemetryExportPayload(appCtx, scope, format, nowMs)
                    val file = com.example.service.TelemetryLogExporter.writeCacheExportFile(
                        context = appCtx,
                        scope = scope,
                        format = format,
                        content = payload,
                        nowMs = nowMs
                    )
                    val shareIntent = com.example.service.TelemetryLogExporter.buildShareIntent(
                        context = appCtx,
                        file = file,
                        scope = scope,
                        format = format
                    )
                    kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                        activityContext.startActivity(shareIntent)
                    }
                    val summary = "Shared ${format.label} (${scope.label}): $sampleCount samples (${file.name})"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun saveTelemetryLogToSafUri(
        uri: android.net.Uri,
        scope: com.example.service.TelemetryExportScope,
        format: com.example.service.TelemetryExportFormat,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val nowMs = System.currentTimeMillis()
                    val (payload, sampleCount) = buildTelemetryExportPayload(appCtx, scope, format, nowMs)
                    com.example.service.TelemetryLogExporter.writeToSafUri(
                        context = appCtx,
                        uri = uri,
                        content = payload
                    )
                    val summary = "Saved ${format.label} (${scope.label}): $sampleCount samples"
                    RadarAppState.appendLog("EXPORT", summary)
                    summary
                }
            }
            onResult(result)
        }
    }

    fun shareTripSummary(
        activityContext: android.content.Context,
        trip: TripSummary,
        format: com.example.service.TelemetryExportFormat,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val payload = com.example.service.TelemetryLogExporter.buildTripPayload(
                        trip = trip,
                        format = format
                    )
                    val file = com.example.service.TelemetryLogExporter.writeTripCacheExportFile(
                        context = appCtx,
                        trip = trip,
                        format = format,
                        content = payload
                    )
                    val shareIntent = com.example.service.TelemetryLogExporter.buildTripShareIntent(
                        context = appCtx,
                        file = file,
                        trip = trip,
                        format = format
                    )
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        activityContext.startActivity(shareIntent)
                    }
                    val msg = "Shared trip ${format.label} (${file.name})"
                    RadarAppState.appendLog("EXPORT", msg)
                    msg
                }
            }
            onResult(result)
        }
    }

    fun saveTripSummaryToSafUri(
        uri: android.net.Uri,
        trip: TripSummary,
        format: com.example.service.TelemetryExportFormat,
        onResult: (Result<String>) -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                runCatching {
                    val appCtx = getApplication<Application>()
                    val payload = com.example.service.TelemetryLogExporter.buildTripPayload(
                        trip = trip,
                        format = format
                    )
                    com.example.service.TelemetryLogExporter.writeToSafUri(
                        context = appCtx,
                        uri = uri,
                        content = payload
                    )
                    val msg = "Saved trip ${format.label}"
                    RadarAppState.appendLog("EXPORT", msg)
                    msg
                }
            }
            onResult(result)
        }
    }

    fun setMasterBackupIncludeApiKeys(include: Boolean) {
        _masterBackupState.value = _masterBackupState.value.copy(includeApiKeys = include)
    }

    fun clearMasterBackupStatus() {
        _masterBackupState.value = _masterBackupState.value.copy(
            lastOperation = null,
            lastSummary = null,
            statusMessage = null,
            isError = false
        )
    }

    fun defaultMasterBackupFileName(): String = MasterBackupManager.defaultBackupFileName()

    fun exportMasterBackupToUri(
        uri: Uri,
        includeApiKeys: Boolean = _masterBackupState.value.includeApiKeys,
        onResult: (Result<MasterBackupSummary>) -> Unit = {}
    ) {
        if (_masterBackupState.value.isWorking) return
        _masterBackupState.value = _masterBackupState.value.copy(
            isWorking = true,
            activeOperation = MasterBackupOperation.EXPORT,
            includeApiKeys = includeApiKeys,
            statusMessage = null,
            isError = false
        )
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val appCtx = getApplication<Application>()
                val rawStream = runCatching {
                    appCtx.contentResolver.openOutputStream(uri, "wt")
                }.getOrNull() ?: appCtx.contentResolver.openOutputStream(uri)
                if (rawStream == null) {
                    Result.failure(IOException("Unable to open selected destination for Master Backup (.zip)."))
                } else {
                    rawStream.use { out ->
                        MasterBackupManager.exportMasterBackup(
                            context = appCtx,
                            outputStream = out,
                            includeApiKeys = includeApiKeys
                        )
                    }
                }
            }
            result.fold(
                onSuccess = { summary ->
                    val keyNote = if (includeApiKeys) {
                        " • ${summary.apiKeysTransferredCount} API key(s)"
                    } else {
                        " • API keys omitted"
                    }
                    val message =
                        "Master Backup exported (${summary.vehiclesCount} vehicles, ${summary.alertHistoryCount} alerts, " +
                            "${summary.lockoutZonesCount} lockouts, ${summary.trafficCamerasCount} cameras$keyNote)"
                    _masterBackupState.value = _masterBackupState.value.copy(
                        isWorking = false,
                        activeOperation = null,
                        lastOperation = MasterBackupOperation.EXPORT,
                        lastSummary = summary,
                        statusMessage = message,
                        isError = false
                    )
                    RadarAppState.appendLog("BACKUP", message)
                },
                onFailure = { err ->
                    val errMsg = err.message?.takeIf { it.isNotBlank() } ?: "Master Backup export failed."
                    _masterBackupState.value = _masterBackupState.value.copy(
                        isWorking = false,
                        activeOperation = null,
                        lastOperation = MasterBackupOperation.EXPORT,
                        lastSummary = null,
                        statusMessage = errMsg,
                        isError = true
                    )
                    RadarAppState.appendLog("BACKUP", "Export error: $errMsg")
                }
            )
            onResult(result)
        }
    }

    fun restoreMasterBackupFromUri(
        uri: Uri,
        restoreApiKeysIfPresent: Boolean = _masterBackupState.value.includeApiKeys,
        markFirstInstallComplete: Boolean = false,
        onResult: (Result<MasterBackupSummary>) -> Unit = {}
    ) {
        if (_masterBackupState.value.isWorking) return
        _masterBackupState.value = _masterBackupState.value.copy(
            isWorking = true,
            activeOperation = MasterBackupOperation.RESTORE,
            includeApiKeys = restoreApiKeysIfPresent,
            statusMessage = null,
            isError = false
        )
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val appCtx = getApplication<Application>()
                val rawStream = appCtx.contentResolver.openInputStream(uri)
                if (rawStream == null) {
                    Result.failure(IOException("Unable to open selected Master Backup (.zip) file."))
                } else {
                    rawStream.use { input ->
                        MasterBackupManager.restoreMasterBackup(
                            context = appCtx,
                            inputStream = input,
                            restoreApiKeysIfPresent = restoreApiKeysIfPresent
                        )
                    }
                }
            }
            result.fold(
                onSuccess = { summary ->
                    if (markFirstInstallComplete && !RadarAppState.hasCompletedFirstInstallSetup.value) {
                        completeFirstInstallSetup()
                    }
                    refreshPermissions()
                    refreshTelemetryLogStorageStats()
                    refreshSessionExportStorageStats()
                    refreshOsmCameraSyncLogStats()
                    runCatching {
                        MapTileCacheManager.refreshStatsAsync(getApplication<Application>())
                    }
                    val crossPkgNote = if (summary.crossPackageRestore) {
                        " • Migrated from ${summary.manifest.sourceApplicationId}"
                    } else {
                        ""
                    }
                    val keyNote = if (summary.apiKeysTransferredCount > 0) {
                        " • ${summary.apiKeysTransferredCount} API key(s) restored"
                    } else {
                        ""
                    }
                    val message =
                        "Master Backup restored (${summary.vehiclesCount} vehicles, ${summary.alertHistoryCount} alerts, " +
                            "${summary.lockoutZonesCount} lockouts, ${summary.trafficCamerasCount} cameras$keyNote$crossPkgNote)"
                    _masterBackupState.value = _masterBackupState.value.copy(
                        isWorking = false,
                        activeOperation = null,
                        lastOperation = MasterBackupOperation.RESTORE,
                        lastSummary = summary,
                        statusMessage = message,
                        isError = false
                    )
                    RadarAppState.appendLog("RESTORE", message)
                },
                onFailure = { err ->
                    val errMsg = err.message?.takeIf { it.isNotBlank() } ?: "Master Backup restore failed."
                    _masterBackupState.value = _masterBackupState.value.copy(
                        isWorking = false,
                        activeOperation = null,
                        lastOperation = MasterBackupOperation.RESTORE,
                        lastSummary = null,
                        statusMessage = errMsg,
                        isError = true
                    )
                    RadarAppState.appendLog("RESTORE", "Restore error: $errMsg")
                }
            )
            onResult(result)
        }
    }

    private suspend fun buildTelemetryExportPayload(
        appCtx: android.content.Context,
        scope: com.example.service.TelemetryExportScope,
        format: com.example.service.TelemetryExportFormat,
        nowMs: Long
    ): Pair<String, Int> {
        val repo = com.example.service.TelemetryLogRepository(appCtx)
        return try {
            val samples = repo.readSamplesSync(scope)
            val (sidecarT1, sidecarT2) = repo.loadTripPeakMetadataSync()
            val (dsT1, dsT2) = runCatching { settingsStore.getPersistedTelemetryBuckets() }
                .getOrDefault(
                    com.example.state.TelemetryGaugeBucket() to com.example.state.TelemetryGaugeBucket()
                )
            val liveState = RadarAppState.telemetryGaugeState.value
            val mergedT1 = com.example.service.TelemetryGaugeTracker.mergePersistedBucketWithMetadata(
                dataStoreBucket = if (!liveState.trip1Bucket.isEmpty()) liveState.trip1Bucket else dsT1,
                sidecarMeta = sidecarT1
            )
            val mergedT2 = com.example.service.TelemetryGaugeTracker.mergePersistedBucketWithMetadata(
                dataStoreBucket = if (!liveState.trip2Bucket.isEmpty()) liveState.trip2Bucket else dsT2,
                sidecarMeta = sidecarT2
            )
            val metaT1 = com.example.service.TelemetryTripPeakMetadata.fromBucket(
                TelemetryTripMode.TRIP_1,
                mergedT1
            )
            val metaT2 = com.example.service.TelemetryTripPeakMetadata.fromBucket(
                TelemetryTripMode.TRIP_2,
                mergedT2
            )
            RadarAppState.updateTelemetryLogStorageStats(repo.refreshStatsSync())
            val payload = com.example.service.TelemetryLogExporter.buildPayload(
                format = format,
                samples = samples,
                trip1Meta = metaT1,
                trip2Meta = metaT2,
                scope = scope,
                generatedAtMs = nowMs
            )
            payload to samples.size
        } finally {
            repo.shutdown()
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
        val carFuel = ContextCompat.checkSelfPermission(
            ctx,
            CarHardwareSnoopLogger.PERMISSION_CAR_FUEL
        ) == PackageManager.PERMISSION_GRANTED
        val carMileage = ContextCompat.checkSelfPermission(
            ctx,
            CarHardwareSnoopLogger.PERMISSION_CAR_MILEAGE
        ) == PackageManager.PERMISSION_GRANTED

        return PermissionStatusSnapshot(
            fineLocationGranted = fine,
            bluetoothScanGranted = btScan,
            bluetoothConnectGranted = btConn,
            postNotificationsGranted = notif,
            recordAudioGranted = audio,
            carFuelGranted = carFuel,
            carMileageGranted = carMileage
        )
    }

    override fun onCleared() {
        standaloneRoadControlSyncJob?.cancel()
        standaloneRoadControlSyncJob = null
        VoiceCommandCoordinator.onAiBriefUiRequested = null
        VoiceCommandCoordinator.onCopilotUiRequested = null
        if (fallbackVoiceCoordinatorLazy.isInitialized()) {
            fallbackVoiceCoordinatorLazy.value.destroy()
        }
        if (audioManagerLazy.isInitialized()) {
            audioManagerLazy.value.shutdown()
        }
        super.onCleared()
    }
}
