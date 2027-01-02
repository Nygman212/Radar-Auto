package com.example.state

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.location.Location
import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.example.auto.QuickRerouteDeltaBadge
import com.example.auto.QuickRerouteDeltaFormatter
import com.example.heatmap.AutoMuteSuggestion
import com.example.service.DrivingEnvironmentMode
import com.example.service.RadarForegroundService
import com.example.service.TomTomRoadSnapper
import com.example.service.TrafficCameraRepository
import com.example.service.VoiceAlertPolicy
import com.example.trip.AverageSpeedZoneTracker
import com.example.uniden.RadarAdapterCoordinator
import com.example.voice.VoiceListeningState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** JSON-safe sentinel for Turn Preview Timing "Always" mode (`-1f`). */
const val TURN_PREVIEW_ALWAYS: Float = RadarHudSettings.TURN_PREVIEW_ALWAYS

/**
 * Timestamped Android Auto CarHardware location snapshot paired with [RadarAppState.carHardwareLocation].
 */
data class CarHardwareLocationSample(
    val location: Location,
    val updatedAtMs: Long = System.currentTimeMillis()
)

private fun DestinationTravelEstimateSnapshot?.hasSameSemanticEstimateAs(
    other: DestinationTravelEstimateSnapshot?
): Boolean {
    if (this === other) return true
    if (this == null || other == null) return false
    if (remainingMeters != other.remainingMeters ||
        remainingSeconds != other.remainingSeconds ||
        trafficDelaySeconds != other.trafficDelaySeconds ||
        historicDurationSeconds != other.historicDurationSeconds ||
        noTrafficDurationSeconds != other.noTrafficDurationSeconds
    ) {
        return false
    }
    val etaDelta = if (etaEpochMs >= other.etaEpochMs) {
        etaEpochMs - other.etaEpochMs
    } else {
        other.etaEpochMs - etaEpochMs
    }
    return etaDelta in 0L until 1_000L
}

// Semantic navigation equality across steps, lane guidance, road, distances, remaining seconds,
// and < 1,000 ms destinationEtaEpochMs delta while ignoring updatedAtEpochMs.
fun ActiveNavigationState.hasSameSemanticNavigationAs(other: ActiveNavigationState): Boolean {
    if (this === other) return true
    if (isActive != other.isActive ||
        isRerouting != other.isRerouting ||
        activeStepIndex != other.activeStepIndex ||
        remainingManeuverDistanceMeters != other.remainingManeuverDistanceMeters ||
        destinationRemainingMeters != other.destinationRemainingMeters ||
        destinationRemainingSeconds != other.destinationRemainingSeconds
    ) {
        return false
    }
    val etaDelta = if (destinationEtaEpochMs >= other.destinationEtaEpochMs) {
        destinationEtaEpochMs - other.destinationEtaEpochMs
    } else {
        other.destinationEtaEpochMs - destinationEtaEpochMs
    }
    if (etaDelta !in 0L until 1_000L) {
        return false
    }
    return currentRoad == other.currentRoad &&
        destination == other.destination &&
        activeStep == other.activeStep &&
        nextStep == other.nextStep &&
        thenStep == other.thenStep &&
        laneGuidance == other.laneGuidance &&
        destinationTravelEstimate.hasSameSemanticEstimateAs(other.destinationTravelEstimate) &&
        activeStepPreview == other.activeStepPreview &&
        steps == other.steps
}

internal fun BandIntensitySnapshot.hasSameDisplayMeterAs(other: BandIntensitySnapshot): Boolean =
    this.copy(updatedAtMs = 0L) == other.copy(updatedAtMs = 0L)

internal fun RadarBandDashboardState.hasSameDisplayMeterAs(
    other: RadarBandDashboardState
): Boolean {
    if (this === other) return true
    return laserActive == other.laserActive &&
        laserDirection == other.laserDirection &&
        bogeyCount == other.bogeyCount &&
        xBand.hasSameDisplayMeterAs(other.xBand) &&
        kBand.hasSameDisplayMeterAs(other.kBand) &&
        kaBand.hasSameDisplayMeterAs(other.kaBand)
}

/**
 * Pure-JVM state descriptor for a timed Heading-Up Car Position preview slide triggered from
 * the Garage vehicle card (`50% -> targetAnchorPct -> hold -> 50%`).
 */
data class CarVerticalAnchorPreviewState(
    val profileId: String,
    val targetAnchorPct: Int,
    val startedAtUptimeMs: Long,
    val slideDownDurationMs: Long = 750L,
    val holdDurationMs: Long = 1_400L,
    val floatBackDurationMs: Long = 900L
) {
    val totalDurationMs: Long
        get() = slideDownDurationMs.coerceAtLeast(0L) +
            holdDurationMs.coerceAtLeast(0L) +
            floatBackDurationMs.coerceAtLeast(0L)

    fun evaluatePreviewAnchorPct(
        nowUptimeMs: Long,
        restAnchorPct: Float = 50f
    ): Float? {
        val slideDown = slideDownDurationMs.coerceAtLeast(0L)
        val hold = holdDurationMs.coerceAtLeast(0L)
        val floatBack = floatBackDurationMs.coerceAtLeast(0L)
        val total = slideDown + hold + floatBack
        if (total <= 0L || nowUptimeMs < startedAtUptimeMs) return null
        val elapsedMs = nowUptimeMs - startedAtUptimeMs
        if (elapsedMs < 0L || elapsedMs >= total) return null

        val minPct = AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT.toFloat()
        val maxPct = AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT.toFloat()
        val safeRest = if (restAnchorPct.isFinite()) {
            restAnchorPct.coerceIn(minPct, maxPct)
        } else {
            minPct
        }
        val clampedTarget = targetAnchorPct
            .coerceIn(
                AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
                AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
            )
            .toFloat()

        return when {
            elapsedMs < slideDown -> {
                val t = elapsedMs.toFloat() / slideDown.toFloat()
                val eased = com.example.auto.AutoViewportMetrics.cubicEaseInOut(t)
                (safeRest + (clampedTarget - safeRest) * eased).coerceIn(minPct, maxPct)
            }
            elapsedMs < slideDown + hold -> clampedTarget
            else -> {
                val phaseElapsedMs = elapsedMs - (slideDown + hold)
                val t = phaseElapsedMs.toFloat() / floatBack.toFloat()
                val eased = com.example.auto.AutoViewportMetrics.cubicEaseInOut(t)
                (clampedTarget + (safeRest - clampedTarget) * eased).coerceIn(minPct, maxPct)
            }
        }
    }

    companion object {
        const val PREVIEW_CANCEL_SPEED_MPH: Double = 2.5

        fun shouldCancelImmediate(
            liveSpeedMph: Double,
            mapHeadingUp: Boolean,
            isFollowLocked: Boolean,
            isOverviewMode: Boolean,
            hasCompletedTripSummary: Boolean = false
        ): Boolean {
            val effectiveSpeedMph = if (liveSpeedMph.isFinite()) liveSpeedMph else 0.0
            return effectiveSpeedMph > PREVIEW_CANCEL_SPEED_MPH ||
                !mapHeadingUp ||
                !isFollowLocked ||
                isOverviewMode ||
                hasCompletedTripSummary
        }
    }
}

/**
 * Enforcement alert classifications retained in [RadarAppState]'s 24-entry / 5-minute recap ring.
 */
enum class AlertRecapKind {
    RADAR_BOGEY,
    MRCD_CORROBORATED_RLC,
    TRAFFIC_CAMERA,
    WAZE_POLICE,
    AERIAL_PATROL
}

/**
 * Immutable 5-minute recap descriptor for recent radar, corroborated red-light camera,
 * static traffic camera, Waze police, and aerial patrol alerts.
 */
data class AlertRecapEvent(
    val id: String,
    val kind: AlertRecapKind,
    val band: RadarBand? = null,
    val frequencyMhz: Int? = null,
    val cameraType: TrafficCameraType? = null,
    val roadName: String = "",
    val directionLabel: String = "",
    val timestampMs: Long,
    val isCorroboratedRlc: Boolean = false
)

/**
 * Shared singleton repository bridging the ForegroundService, Uniden BLE client,
 * SABRE ingestion/AheadFilter, Android Auto CarAppService screens, and Phone Compose UI.
 */
object RadarAppState {

    const val TURN_PREVIEW_ALWAYS: Float = RadarHudSettings.TURN_PREVIEW_ALWAYS
    const val DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES: Int = 1500
    const val ALERT_RECAP_RING_MAX_ENTRIES: Int = 24
    const val ALERT_RECAP_RETENTION_MS: Long = 300_000L
    private const val SYNTHETIC_CORROBORATED_RLC_ID: String = "mrcd_corroborated_rlc"

    @Volatile
    private var appContext: Context? = null

    fun bindAppContext(context: Context) {
        val resolved = runCatching { context.applicationContext }.getOrNull() ?: context
        appContext = resolved
        runCatching { resolved.filesDir }
            .getOrNull()
            ?.let { filesDir -> com.example.service.AppActivityLogger.bindFilesDir(filesDir) }
    }

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _userStoppedService = MutableStateFlow(false)
    val userStoppedService: StateFlow<Boolean> = _userStoppedService.asStateFlow()

    private val _navSdkStatus = MutableStateFlow(NavSdkStatus.READY)
    val navSdkStatus: StateFlow<NavSdkStatus> = _navSdkStatus.asStateFlow()

    private val _navSdkMessage = MutableStateFlow("TomTom Navigation Ready")
    val navSdkMessage: StateFlow<String> = _navSdkMessage.asStateFlow()

    private val _unidenConnectionState = MutableStateFlow<UnidenConnectionState>(UnidenConnectionState.Disconnected)
    val unidenConnectionState: StateFlow<UnidenConnectionState> = _unidenConnectionState.asStateFlow()

    private val _detectorSessionMode = MutableStateFlow(DetectorSessionMode.STANDALONE_GPS)
    val detectorSessionMode: StateFlow<DetectorSessionMode> = _detectorSessionMode.asStateFlow()

    private val _wasDetectorConnectedThisSession = MutableStateFlow(false)
    val wasDetectorConnectedThisSession: StateFlow<Boolean> = _wasDetectorConnectedThisSession.asStateFlow()

    private val _activeDetectorCapabilities = MutableStateFlow(DetectorCapabilities.UNIDEN_R8)
    val activeDetectorCapabilities: StateFlow<DetectorCapabilities> = _activeDetectorCapabilities.asStateFlow()
    private val _activeDetectorCapabilitiesLiveData = MutableLiveData(DetectorCapabilities.UNIDEN_R8)
    val activeDetectorCapabilitiesLiveData: LiveData<DetectorCapabilities> = _activeDetectorCapabilitiesLiveData

    private val _activeNormalizedBogeys = MutableStateFlow<List<Bogey>>(emptyList())
    val activeNormalizedBogeys: StateFlow<List<Bogey>> = _activeNormalizedBogeys.asStateFlow()
    private val _activeNormalizedBogeysLiveData = MutableLiveData<List<Bogey>>(emptyList())
    val activeNormalizedBogeysLiveData: LiveData<List<Bogey>> = _activeNormalizedBogeysLiveData

    private val _detectorAdapterState = MutableStateFlow(DetectorAdapterState.DISCONNECTED)
    val detectorAdapterState: StateFlow<DetectorAdapterState> = _detectorAdapterState.asStateFlow()
    private val _detectorAdapterStateLiveData = MutableLiveData(DetectorAdapterState.DISCONNECTED)
    val detectorAdapterStateLiveData: LiveData<DetectorAdapterState> = _detectorAdapterStateLiveData

    private val _v1AnalyzerMode = MutableStateFlow(V1AnalyzerModeOption.ALL_BOGEYS)
    val v1AnalyzerMode: StateFlow<V1AnalyzerModeOption> = _v1AnalyzerMode.asStateFlow()

    private val _vehicleProfiles = MutableStateFlow(
        VehicleProfileClassifier.freshInstallSeedProfiles()
    )
    val vehicleProfiles: StateFlow<Map<String, VehicleProfile>> = _vehicleProfiles.asStateFlow()

    private val _activeVehicleProfile = MutableStateFlow(VehicleProfile.presetMachE())
    val activeVehicleProfile: StateFlow<VehicleProfile> = _activeVehicleProfile.asStateFlow()

    @Volatile
    private var hasExplicitActiveVehicleProfile: Boolean = false

    private val _connectedVehicleIdentity = MutableStateFlow<VehicleIdentity?>(null)
    val connectedVehicleIdentity: StateFlow<VehicleIdentity?> = _connectedVehicleIdentity.asStateFlow()

    private val _carHardwareModelInfo = MutableStateFlow<VehicleIdentity?>(null)
    val carHardwareModelInfo: StateFlow<VehicleIdentity?> = _carHardwareModelInfo.asStateFlow()

    private val _ambientWeather = MutableStateFlow<AmbientWeatherSnapshot?>(null)
    val ambientWeather: StateFlow<AmbientWeatherSnapshot?> = _ambientWeather.asStateFlow()
    private val _ambientWeatherLiveData = MutableLiveData<AmbientWeatherSnapshot?>(null)
    val ambientWeatherLiveData: LiveData<AmbientWeatherSnapshot?> = _ambientWeatherLiveData

    private val _activeRadarAlert = MutableStateFlow<UnidenAlert?>(null)
    val activeRadarAlert: StateFlow<UnidenAlert?> = _activeRadarAlert.asStateFlow()

    private val bandDashboardLock = Any()

    @Volatile
    private var bandDashboardRecord: RadarBandDashboardState = RadarBandDashboardState()

    @Volatile
    private var lastBandDashboardPublishedAtMs: Long = 0L

    private val _bandDashboardState = MutableStateFlow(RadarBandDashboardState())
    val bandDashboardState: StateFlow<RadarBandDashboardState> = _bandDashboardState.asStateFlow()

    private val _r8Muted = MutableStateFlow(false)
    val r8Muted: StateFlow<Boolean> = _r8Muted.asStateFlow()

    private val _detectorHardwareMuteReason = MutableStateFlow<RadarMuteReason?>(null)
    val detectorHardwareMuteReason: StateFlow<RadarMuteReason?> = _detectorHardwareMuteReason.asStateFlow()

    private val _laserJammerState = MutableStateFlow(LaserJammerState.NONE)
    val laserJammerState: StateFlow<LaserJammerState> = _laserJammerState.asStateFlow()
    private val _laserJammerStateLiveData = MutableLiveData(LaserJammerState.NONE)
    val laserJammerStateLiveData: LiveData<LaserJammerState> = _laserJammerStateLiveData

    @Volatile
    private var laserJammerReceiveOnlyLatched: Boolean = false

    private val _detectorGpsLocked = MutableStateFlow<Boolean?>(null)
    val detectorGpsLocked: StateFlow<Boolean?> = _detectorGpsLocked.asStateFlow()

    private val _detectorGpsPois = MutableStateFlow<List<DetectorGpsPoi>>(emptyList())
    val detectorGpsPois: StateFlow<List<DetectorGpsPoi>> = _detectorGpsPois.asStateFlow()
    private val _detectorGpsPoisLiveData = MutableLiveData<List<DetectorGpsPoi>>(emptyList())
    val detectorGpsPoisLiveData: LiveData<List<DetectorGpsPoi>> = _detectorGpsPoisLiveData

    @Volatile
    private var lastLivePhoneGnssFixAtMs: Long = 0L

    @Volatile
    private var lastLivePhoneGnssAccuracyMeters: Float = Float.MAX_VALUE

    private val _pairedDevices = MutableStateFlow<List<PairedBtDevice>>(emptyList())
    val pairedDevices: StateFlow<List<PairedBtDevice>> = _pairedDevices.asStateFlow()

    private val _isScanningBle = MutableStateFlow(false)
    val isScanningBle: StateFlow<Boolean> = _isScanningBle.asStateFlow()

    private val _scannedBleDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val scannedBleDevices: StateFlow<List<ScannedBleDevice>> = _scannedBleDevices.asStateFlow()

    @Volatile
    private var lastTelemetryStatsLiveDataPublishedAtMs: Long = 0L

    private val _telemetryStats = MutableStateFlow(TelemetryStats())
    val telemetryStats: StateFlow<TelemetryStats> = _telemetryStats.asStateFlow()

    private val _sabreStatus = MutableStateFlow(SabreStatus.IDLE)
    val sabreStatus: StateFlow<SabreStatus> = _sabreStatus.asStateFlow()

    private val _sabrePluginPackage = MutableStateFlow<String?>(null)
    val sabrePluginPackage: StateFlow<String?> = _sabrePluginPackage.asStateFlow()

    private val _isWzSabreInstalled = MutableStateFlow(false)
    val isWzSabreInstalled: StateFlow<Boolean> = _isWzSabreInstalled.asStateFlow()

    enum class SabreIpcDirection(val tag: String) {
        TX("TX"),
        RX("RX"),
        WARN("WARN"),
        FALLBACK("FALLBACK")
    }

    data class SabreIpcLogEntry(
        val timestampMs: Long = System.currentTimeMillis(),
        val direction: SabreIpcDirection,
        val summary: String
    ) {
        fun formattedLine(): String {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = timestampMs }
            val ts = String.format(
                java.util.Locale.US,
                "%02d:%02d:%02d",
                cal.get(java.util.Calendar.HOUR_OF_DAY),
                cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND)
            )
            return "[$ts] ${direction.tag}: $summary"
        }
    }

    data class SabreIpcDiagnostics(
        val pluginPackage: String? = null,
        val pluginName: String? = null,
        val pluginVersion: String? = null,
        val resolvedReceiver: String? = null,
        val receiverResolutionStatus: String? = null,
        val discoveredReceivers: List<String> = emptyList(),
        val advertisedRequestAction: String? = null,
        val supportedSourcesSummary: String? = null,
        val handshakeConfirmed: Boolean = false,
        val lastErrorMessage: String? = null,
        val lastFetchTxDetails: String? = null,
        val consecutiveFetchTimeouts: Int = 0,
        val isTesting: Boolean = false,
        val lastRequestAtMs: Long? = null,
        val lastResponseAtMs: Long? = null,
        val lastAlertCount: Int = 0,
        val lastSummary: String = "Not tested yet",
        val traceLog: List<SabreIpcLogEntry> = emptyList()
    ) {
        fun formatDiagnosticsReport(hostPackage: String = ""): String = buildString {
            appendLine("=== RadarHUD SABRE v1.2 IPC Diagnostics ===")
            if (hostPackage.isNotBlank()) appendLine("Host Package: $hostPackage")
            appendLine("Plugin Package: ${pluginPackage ?: "None"}")
            if (!pluginName.isNullOrBlank() || !pluginVersion.isNullOrBlank()) {
                appendLine("Plugin Info: ${pluginName.orEmpty()} ${pluginVersion.orEmpty()}".trim())
            }
            appendLine(
                "Handshake: ${
                    when {
                        !lastErrorMessage.isNullOrBlank() && !handshakeConfirmed -> "PLUGIN ERROR"
                        handshakeConfirmed -> "OK"
                        else -> "AWAITING ACK"
                    }
                }"
            )
            appendLine("Primary Receiver: ${resolvedReceiver ?: "Unresolved"}")
            if (!receiverResolutionStatus.isNullOrBlank()) {
                appendLine("Receiver Resolution: $receiverResolutionStatus")
            }
            if (discoveredReceivers.isNotEmpty()) {
                appendLine("Exported Receivers: ${discoveredReceivers.joinToString(", ")}")
            }
            if (!advertisedRequestAction.isNullOrBlank()) {
                appendLine("Advertised request_action: $advertisedRequestAction")
            }
            if (!supportedSourcesSummary.isNullOrBlank()) {
                appendLine("Supported Sources: $supportedSourcesSummary")
            }
            appendLine("Consecutive FETCH Timeouts: $consecutiveFetchTimeouts")
            if (!lastErrorMessage.isNullOrBlank()) {
                appendLine("Plugin Error: $lastErrorMessage")
            }
            if (!lastFetchTxDetails.isNullOrBlank()) {
                appendLine("Last FETCH TX: $lastFetchTxDetails")
            }
            appendLine("Last Alert Count: $lastAlertCount")
            appendLine("Status: $lastSummary")
            if (traceLog.isNotEmpty()) {
                appendLine("--- Live IPC Trace (newest first) ---")
                traceLog.forEach { appendLine(it.formattedLine()) }
            }
        }.trimEnd()
    }

    private val _sabreDiagnostic = MutableStateFlow<String?>(null)
    val sabreDiagnostic: StateFlow<String?> = _sabreDiagnostic.asStateFlow()

    private val _sabreIpcDiagnostics = MutableStateFlow(SabreIpcDiagnostics())
    val sabreIpcDiagnostics: StateFlow<SabreIpcDiagnostics> = _sabreIpcDiagnostics.asStateFlow()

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

    private val _routeAlternatives = MutableStateFlow<List<OpenRoutePlan>>(emptyList())
    val routeAlternatives: StateFlow<List<OpenRoutePlan>> = _routeAlternatives.asStateFlow()

    private val _selectedRouteIndex = MutableStateFlow(0)
    val selectedRouteIndex: StateFlow<Int> = _selectedRouteIndex.asStateFlow()

    private val corridorSwapFenceLock = Any()
    private val _corridorSwapGeneration = MutableStateFlow(0L)
    val corridorSwapGeneration: StateFlow<Long> = _corridorSwapGeneration.asStateFlow()

    private val _silentAtomicSwapGeneration = MutableStateFlow(0L)
    val silentAtomicSwapGeneration: StateFlow<Long> = _silentAtomicSwapGeneration.asStateFlow()

    private val _lastRouteUpdateWasSilentAtomicSwap = MutableStateFlow(false)
    val lastRouteUpdateWasSilentAtomicSwap: StateFlow<Boolean> =
        _lastRouteUpdateWasSilentAtomicSwap.asStateFlow()

    private val _quickRerouteCandidateDelta = MutableStateFlow<QuickRerouteDeltaBadge?>(null)
    val quickRerouteCandidateDelta: StateFlow<QuickRerouteDeltaBadge?> =
        _quickRerouteCandidateDelta.asStateFlow()

    private val _quickRerouteCycleDeltaNotice = MutableStateFlow<QuickRerouteDeltaBadge?>(null)
    val quickRerouteCycleDeltaNotice: StateFlow<QuickRerouteDeltaBadge?> =
        _quickRerouteCycleDeltaNotice.asStateFlow()

    private val alertRecapRingLock = Any()
    private val alertRecapRing = ArrayList<AlertRecapEvent>(ALERT_RECAP_RING_MAX_ENTRIES)
    private val _alertRecapEvents = MutableStateFlow<List<AlertRecapEvent>>(emptyList())
    val alertRecapEvents: StateFlow<List<AlertRecapEvent>> = _alertRecapEvents.asStateFlow()

    private val _activeRoutePlan = MutableStateFlow<OpenRoutePlan?>(null)
    val activeRoutePlan: StateFlow<OpenRoutePlan?> = _activeRoutePlan.asStateFlow()

    private val _activeRouteStepIndex = MutableStateFlow(0)
    val activeRouteStepIndex: StateFlow<Int> = _activeRouteStepIndex.asStateFlow()

    private val _activeNavigationState = MutableStateFlow(ActiveNavigationState.INACTIVE)
    val activeNavigationState: StateFlow<ActiveNavigationState> = _activeNavigationState.asStateFlow()

    val intersectionThumbnails: StateFlow<com.example.phone.IntersectionThumbnailBatch?> =
        com.example.phone.IntersectionThumbnailRenderer.currentBatch

    private val _routeOverviewPendingDestination = MutableStateFlow<RouteDestination?>(null)
    val routeOverviewPendingDestination: StateFlow<RouteDestination?> = _routeOverviewPendingDestination.asStateFlow()

    private val settingsMutationVersion = AtomicLong(0L)
    private val _settings = MutableStateFlow(RadarHudSettings())
    val settings: StateFlow<RadarHudSettings> = _settings.asStateFlow()

    private val _driverMode = MutableStateFlow(DriverMode.DEFAULT_UPGRADE_MODE)
    val driverMode: StateFlow<DriverMode> = _driverMode.asStateFlow()

    private val _driverModeProfiles = MutableStateFlow(DriverModeProfilesState())
    val driverModeProfiles: StateFlow<DriverModeProfilesState> = _driverModeProfiles.asStateFlow()

    private val _driverModeLiveData = MutableLiveData(DriverMode.DEFAULT_UPGRADE_MODE)
    val driverModeLiveData: LiveData<DriverMode> = _driverModeLiveData

    private val _activityLog = MutableStateFlow<List<ActivityLogEntry>>(emptyList())
    val activityLog: StateFlow<List<ActivityLogEntry>> = _activityLog.asStateFlow()

    private val diagnosticActivityRingLock = Any()
    private val diagnosticActivityRing = ArrayDeque<ActivityLogEntry>(DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES)

    private val _lastSabrePollMs = MutableStateFlow<Long?>(null)
    val lastSabrePollMs: StateFlow<Long?> = _lastSabrePollMs.asStateFlow()

    private val _carDarkMode = MutableStateFlow(false)
    val carDarkMode: StateFlow<Boolean> = _carDarkMode.asStateFlow()

    private val _currentRoadName = MutableStateFlow<String?>(null)
    val currentRoadName: StateFlow<String?> = _currentRoadName.asStateFlow()

    private val _activeTrip = MutableStateFlow(ActiveTripTelemetry())
    val activeTrip: StateFlow<ActiveTripTelemetry> = _activeTrip.asStateFlow()

    private val _voiceState = MutableStateFlow<VoiceListeningState>(VoiceListeningState.Idle)
    val voiceState: StateFlow<VoiceListeningState> = _voiceState.asStateFlow()

    private val _recentR8Telemetry = MutableStateFlow<List<R8TelemetryRecord>>(emptyList())
    val recentR8Telemetry: StateFlow<List<R8TelemetryRecord>> = _recentR8Telemetry.asStateFlow()

    private val _r8ThreatSummaryState = MutableStateFlow<ThreatSummaryStatus>(ThreatSummaryStatus.Idle)
    val r8ThreatSummaryState: StateFlow<ThreatSummaryStatus> = _r8ThreatSummaryState.asStateFlow()

    private val _tomTomApiHealth = MutableStateFlow(TomTomApiHealthState())
    val tomTomApiHealth: StateFlow<TomTomApiHealthState> = _tomTomApiHealth.asStateFlow()

    private val _tomTomKeyRevision = MutableStateFlow(0L)
    val tomTomKeyRevision: StateFlow<Long> = _tomTomKeyRevision.asStateFlow()

    private val _aiTriageHealth = MutableStateFlow(AiTriageHealthState())
    val aiTriageHealth: StateFlow<AiTriageHealthState> = _aiTriageHealth.asStateFlow()

    @Volatile
    private var aiModelOverridesHydrated: Boolean = false
    private val aiModelMutationVersion = AtomicLong(0L)
    private val _aiModelOverrides = MutableStateFlow(AiModelOverrides())
    val aiModelOverrides: StateFlow<AiModelOverrides> = _aiModelOverrides.asStateFlow()

    private val _aiCopilotModelId = MutableStateFlow(AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID)
    val aiCopilotModelId: StateFlow<String> = _aiCopilotModelId.asStateFlow()

    private val _aiTaggingModelId = MutableStateFlow(AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID)
    val aiTaggingModelId: StateFlow<String> = _aiTaggingModelId.asStateFlow()

    @Volatile
    private var banditModePreferencesHydrated: Boolean = false
    private val banditModeMutationVersion = AtomicLong(0L)
    private val _banditModePreferences = MutableStateFlow(BanditModePreferences())
    val banditModePreferences: StateFlow<BanditModePreferences> = _banditModePreferences.asStateFlow()

    private val _banditModeEnabled = MutableStateFlow(BanditModePreferences.DEFAULT_BANDIT_MODE_ENABLED)
    val banditModeEnabled: StateFlow<Boolean> = _banditModeEnabled.asStateFlow()

    private val _banditCarAvatarEnabled = MutableStateFlow(BanditModePreferences.DEFAULT_BANDIT_CAR_AVATAR_ENABLED)
    val banditCarAvatarEnabled: StateFlow<Boolean> = _banditCarAvatarEnabled.asStateFlow()

    private val _banditAlertFlashesEnabled = MutableStateFlow(BanditModePreferences.DEFAULT_BANDIT_ALERT_FLASHES_ENABLED)
    val banditAlertFlashesEnabled: StateFlow<Boolean> = _banditAlertFlashesEnabled.asStateFlow()

    private val _banditVoicePromptsEnabled = MutableStateFlow(BanditModePreferences.DEFAULT_BANDIT_VOICE_PROMPTS_ENABLED)
    val banditVoicePromptsEnabled: StateFlow<Boolean> = _banditVoicePromptsEnabled.asStateFlow()

    private val _banditRogerBeepEnabled = MutableStateFlow(BanditModePreferences.DEFAULT_BANDIT_ROGER_BEEP_ENABLED)
    val banditRogerBeepEnabled: StateFlow<Boolean> = _banditRogerBeepEnabled.asStateFlow()

    @Volatile
    private var cockpitThemeStateHydrated: Boolean = false
    private val cockpitThemeMutationVersion = AtomicLong(0L)
    private val _cockpitThemeState = MutableStateFlow(com.example.theme.CockpitThemeState())
    val cockpitThemeState: StateFlow<com.example.theme.CockpitThemeState> = _cockpitThemeState.asStateFlow()

    private val _activeCockpitThemeId = MutableStateFlow(com.example.theme.CockpitThemeSpec.DEFAULT_THEME_ID)
    val activeCockpitThemeId: StateFlow<String> = _activeCockpitThemeId.asStateFlow()

    private val _activeCockpitTheme = MutableStateFlow(com.example.theme.CockpitThemeSpec.DEFAULT)
    val activeCockpitTheme: StateFlow<com.example.theme.CockpitThemeSpec> = _activeCockpitTheme.asStateFlow()

    private val _installedCustomThemes = MutableStateFlow<List<com.example.theme.CockpitThemeSpec>>(emptyList())
    val installedCustomThemes: StateFlow<List<com.example.theme.CockpitThemeSpec>> = _installedCustomThemes.asStateFlow()

    @Volatile
    private var pitWallPreferencesHydrated: Boolean = false
    private val pitWallMutationVersion = AtomicLong(0L)
    private val _pitWallPreferences = MutableStateFlow(com.example.theme.PitWallPreferences())
    val pitWallPreferences: StateFlow<com.example.theme.PitWallPreferences> = _pitWallPreferences.asStateFlow()

    private val _pitWallCarAvatarEnabled = MutableStateFlow(
        com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_CAR_AVATAR_ENABLED
    )
    val pitWallCarAvatarEnabled: StateFlow<Boolean> = _pitWallCarAvatarEnabled.asStateFlow()

    private val _pitWallRaceClass = MutableStateFlow(
        com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_RACE_CLASS
    )
    val pitWallRaceClass: StateFlow<com.example.theme.PitWallRaceClass> = _pitWallRaceClass.asStateFlow()

    private val _pitWallLiveryIndex = MutableStateFlow(
        com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_LIVERY_INDEX
    )
    val pitWallLiveryIndex: StateFlow<Int> = _pitWallLiveryIndex.asStateFlow()

    private val _pitWallCarNumber = MutableStateFlow(
        com.example.theme.PitWallPreferences.DEFAULT_PIT_WALL_CAR_NUMBER
    )
    val pitWallCarNumber: StateFlow<String> = _pitWallCarNumber.asStateFlow()

    @Volatile
    private var topHudFontScaleHydrated: Boolean = false
    private val topHudFontScaleMutationVersion = AtomicLong(0L)
    private val _topHudFontScale = MutableStateFlow(TopHudFontScale.DEFAULT_SCALE)
    val topHudFontScale: StateFlow<Float> = _topHudFontScale.asStateFlow()

    private val _topHudFontScaleLiveData = MutableLiveData(TopHudFontScale.DEFAULT_SCALE)
    val topHudFontScaleLiveData: LiveData<Float> = _topHudFontScaleLiveData

    @Volatile
    private var playCompliantAaLayoutEnabledHydrated: Boolean = false
    private val playCompliantAaLayoutMutationVersion = AtomicLong(0L)
    private val _playCompliantAaLayoutEnabled = MutableStateFlow(com.example.BuildConfig.IS_PLAY_STORE)
    val playCompliantAaLayoutEnabled: StateFlow<Boolean> = _playCompliantAaLayoutEnabled.asStateFlow()

    private val _playCompliantAaLayoutEnabledLiveData = MutableLiveData(com.example.BuildConfig.IS_PLAY_STORE)
    val playCompliantAaLayoutEnabledLiveData: LiveData<Boolean> = _playCompliantAaLayoutEnabledLiveData

    @Volatile
    private var diagnosticExportSanitizedHydrated: Boolean = false
    private val diagnosticExportSanitizedMutationVersion = AtomicLong(0L)
    private val _diagnosticExportSanitized = MutableStateFlow(true)
    val diagnosticExportSanitized: StateFlow<Boolean> = _diagnosticExportSanitized.asStateFlow()

    private val _recentDestinations = MutableStateFlow<List<RouteDestination>>(emptyList())
    val recentDestinations: StateFlow<List<RouteDestination>> = _recentDestinations.asStateFlow()

    private val _favoriteDestinations = MutableStateFlow<List<FavoriteDestination>>(emptyList())
    val favoriteDestinations: StateFlow<List<FavoriteDestination>> = _favoriteDestinations.asStateFlow()

    private val _favoriteEtas = MutableStateFlow<Map<String, FavoriteEtaSummary>>(emptyMap())
    val favoriteEtas: StateFlow<Map<String, FavoriteEtaSummary>> = _favoriteEtas.asStateFlow()

    private val _trafficIncidents = MutableStateFlow<List<TrafficIncident>>(emptyList())
    val trafficIncidents: StateFlow<List<TrafficIncident>> = _trafficIncidents.asStateFlow()

    private val _routePois = MutableStateFlow<List<RoutePoi>>(emptyList())
    val routePois: StateFlow<List<RoutePoi>> = _routePois.asStateFlow()

    private val _activePitStop = MutableStateFlow<RoutePoi?>(null)
    val activePitStop: StateFlow<RoutePoi?> = _activePitStop.asStateFlow()

    private val _trafficSavingsNotice = MutableStateFlow<String?>(null)
    val trafficSavingsNotice: StateFlow<String?> = _trafficSavingsNotice.asStateFlow()

    private val _fasterRouteOffer = MutableStateFlow<FasterRouteOffer?>(null)
    val fasterRouteOffer: StateFlow<FasterRouteOffer?> = _fasterRouteOffer.asStateFlow()

    private val routingFallbackEventSeq = AtomicLong(0L)
    private val _routingFallbackNotice = MutableStateFlow(RoutingFallbackNotice.INACTIVE)
    val routingFallbackNotice: StateFlow<RoutingFallbackNotice> = _routingFallbackNotice.asStateFlow()

    private val _carSessionActive = MutableStateFlow(false)
    val carSessionActive: StateFlow<Boolean> = _carSessionActive.asStateFlow()

    private val _carWasConnectedInSession = MutableStateFlow(false)
    val carWasConnectedInSession: StateFlow<Boolean> = _carWasConnectedInSession.asStateFlow()

    private val aaViewportDiagnosticsLock = Any()
    private val _aaViewportDiagnostics = MutableStateFlow<AaViewportDiagnosticsSnapshot?>(null)
    val aaViewportDiagnostics: StateFlow<AaViewportDiagnosticsSnapshot?> =
        _aaViewportDiagnostics.asStateFlow()

    private val _carVerticalAnchorPreview = MutableStateFlow<CarVerticalAnchorPreviewState?>(null)
    val carVerticalAnchorPreview: StateFlow<CarVerticalAnchorPreviewState?> =
        _carVerticalAnchorPreview.asStateFlow()

    fun triggerCarVerticalAnchorPreview(
        profileId: String,
        targetAnchorPct: Int,
        startedAtUptimeMs: Long
    ) {
        val clampedPct = targetAnchorPct.coerceIn(
            AaVehicleDisplayConfig.MIN_CAR_VERTICAL_ANCHOR_PCT,
            AaVehicleDisplayConfig.MAX_CAR_VERTICAL_ANCHOR_PCT
        )
        _carVerticalAnchorPreview.value = CarVerticalAnchorPreviewState(
            profileId = profileId,
            targetAnchorPct = clampedPct,
            startedAtUptimeMs = startedAtUptimeMs
        )
    }

    fun clearCarVerticalAnchorPreview() {
        _carVerticalAnchorPreview.value = null
    }

    /**
     * Publishes a live Android Auto viewport diagnostics snapshot, normalizing `isLiveSession = true`
     * and deduplicating strictly on [AaViewportDiagnosticsSnapshot.geometryKey] so repeated layout
     * callbacks with unchanged geometry (and only a newer timestamp) do not churn UI collectors.
     *
     * @return `true` if [aaViewportDiagnostics] transitioned to a new live geometry or from
     *   disconnected `[LAST SEEN]` to `[LIVE]`; `false` if invalid or deduplicated.
     */
    fun publishLiveAaViewportDiagnostics(snapshot: AaViewportDiagnosticsSnapshot): Boolean {
        if (!snapshot.hasValidSurface) return false
        val live = if (snapshot.isLiveSession) snapshot else snapshot.copy(isLiveSession = true)
        synchronized(aaViewportDiagnosticsLock) {
            val current = _aaViewportDiagnostics.value
            if (current?.isLiveSession == true && current.hasSameGeometryAs(live)) {
                return false
            }
            _aaViewportDiagnostics.value = live
            return true
        }
    }

    // Marks any active [LIVE] Android Auto viewport snapshot as disconnected [LAST SEEN]
    // and flushes pending debounced viewport persistence only when needed.
    fun markAaViewportDisconnected() {
        val transitionedFromLive = synchronized(aaViewportDiagnosticsLock) {
            val current = _aaViewportDiagnostics.value
            if (current?.isLiveSession == true) {
                _aaViewportDiagnostics.value = current.asDisconnectedLastSeen()
                true
            } else {
                false
            }
        }
        if (transitionedFromLive || SettingsStore.pendingLastSeenAaViewportForTest() != null) {
            appContext?.let { ctx ->
                SettingsStore.flushPendingLastSeenAaViewportAsync(ctx)
            }
        }
    }

    /**
     * Hydrates [aaViewportDiagnostics] from persisted DataStore state only when no snapshot has
     * been populated yet, strictly refusing invalid surfaces and never overwriting an active
     * `[LIVE]` session or an already-populated snapshot.
     */
    fun hydrateLastSeenAaViewportDiagnosticsIfEmpty(
        loaded: AaViewportDiagnosticsSnapshot?
    ): Boolean {
        if (loaded == null || !loaded.hasValidSurface) return false
        synchronized(aaViewportDiagnosticsLock) {
            val current = _aaViewportDiagnostics.value
            if (current?.isLiveSession == true) return false
            if (current == null) {
                _aaViewportDiagnostics.value = loaded.asDisconnectedLastSeen()
                return true
            }
            return false
        }
    }

    /**
     * Rehydrates [aaViewportDiagnostics] after a Master Backup restore, preserving an active
     * `[LIVE]` Android Auto projection session while replacing any stale pre-restore `[LAST SEEN]`
     * snapshot (or clearing to `null` when absent or invalid in the restored backup).
     */
    fun rehydrateRestoredLastSeenAaViewportDiagnostics(
        restored: AaViewportDiagnosticsSnapshot?
    ) {
        val sanitized = restored?.takeIf { it.hasValidSurface }?.asDisconnectedLastSeen()
        synchronized(aaViewportDiagnosticsLock) {
            val current = _aaViewportDiagnostics.value
            if (current?.isLiveSession == true) return
            _aaViewportDiagnostics.value = sanitized
        }
    }

    const val PASSENGER_MOTION_LOCK_SPEED_MPH: Double = 5.0
    const val PASSENGER_LOCK_RELEASE_SPEED_MPH: Double = 3.0
    const val PASSENGER_LOCK_LOW_SPEED_HOLD_MS: Long = 5_000L
    const val PASSENGER_MOTION_LOCK_MAX_GPS_ACCURACY_METERS: Float = 35f
    const val PASSENGER_MOTION_LOCK_MIN_CONSECUTIVE_TICKS: Int = 2
    const val PASSENGER_MOTION_LOCK_STALE_SPEED_MS: Long = 5_000L
    const val CAR_HARDWARE_SPEED_PRIORITY_WINDOW_MS: Long = 2_500L

    private val passengerMotionLockMonitor = Any()
    private var passengerMotionConsecutiveAboveTicks: Int = 0
    private var passengerMotionLastValidSpeedMph: Double = 0.0
    private var passengerMotionLastValidAccuracyMeters: Float? = null
    private var passengerMotionLastIsCarHardwareSpeed: Boolean = false
    private var passengerMotionLastValidSpeedMs: Long = 0L
    private var lastCarHardwareSpeedMs: Long = 0L
    private var lowSpeedHoldSinceMs: Long? = null

    private val _isPassengerMotionLocked = MutableStateFlow(false)
    val isPassengerMotionLocked: StateFlow<Boolean> = _isPassengerMotionLocked.asStateFlow()

    /**
     * Pure-JVM projection-only passenger motion lock evaluator with release hysteresis:
     * - Strictly unlocked (`false`) in `0 ms` whenever Android Auto projection is inactive
     *   (`carSessionActive == false`), bypassing any low-speed hold.
     * - **Engage (`currentlyLocked == false`):** Requires `>= 2` consecutive valid fresh ticks
     *   strictly `> 5.0 mph` backed by car hardware wheel speed (`isCarHardwareSpeed == true`)
     *   or crisp GNSS (`accuracyMeters <= 35f`).
     * - **Hold / Hysteresis (`currentlyLocked == true`):** Stays locked across fresh valid speeds
     *   `> 3.0 mph`; when speed drops `<= 3.0 mph` or goes stale, holds locked until low/stale
     *   speed persists continuously for `>= 5_000L ms`, then releases to `false`.
     * - Backward-compatible with existing 7-arg callers via default parameters.
     */
    fun evaluateProjectionMotionLock(
        carSessionActive: Boolean,
        speedMph: Double,
        accuracyMeters: Float?,
        isCarHardwareSpeed: Boolean,
        consecutiveAboveTicks: Int,
        lastValidSpeedMs: Long,
        nowMs: Long,
        currentlyLocked: Boolean = false,
        lowSpeedSinceMs: Long? = null
    ): Boolean {
        if (!carSessionActive) return false
        val isFresh = lastValidSpeedMs > 0L &&
            nowMs >= lastValidSpeedMs &&
            (nowMs - lastValidSpeedMs) <= PASSENGER_MOTION_LOCK_STALE_SPEED_MS
        val hasValidAccuracy = isCarHardwareSpeed || (
            accuracyMeters != null &&
                accuracyMeters.isFinite() &&
                accuracyMeters > 0f &&
                accuracyMeters <= PASSENGER_MOTION_LOCK_MAX_GPS_ACCURACY_METERS
            )
        if (!currentlyLocked) {
            if (!isFresh) return false
            if (!speedMph.isFinite() || speedMph <= PASSENGER_MOTION_LOCK_SPEED_MPH) return false
            if (!hasValidAccuracy) return false
            return consecutiveAboveTicks >= PASSENGER_MOTION_LOCK_MIN_CONSECUTIVE_TICKS
        }
        val isAboveReleaseSpeed = isFresh &&
            hasValidAccuracy &&
            speedMph.isFinite() &&
            speedMph > PASSENGER_LOCK_RELEASE_SPEED_MPH
        if (isAboveReleaseSpeed) return true
        val holdStartMs = lowSpeedSinceMs ?: return true
        if (nowMs < holdStartMs) return true
        return (nowMs - holdStartMs) < PASSENGER_LOCK_LOW_SPEED_HOLD_MS
    }

    fun updatePassengerMotionSpeedSample(
        speedMph: Double,
        accuracyMeters: Float?,
        isCarHardwareSpeed: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        return synchronized(passengerMotionLockMonitor) {
            if (!_carSessionActive.value) {
                if (!_isPassengerMotionLocked.value &&
                    passengerMotionLastValidSpeedMs == 0L &&
                    passengerMotionConsecutiveAboveTicks == 0
                ) {
                    return@synchronized false
                }
                clearPassengerMotionLockStateLocked(clearOverride = false)
                return@synchronized false
            }
            val validSpeed = speedMph.isFinite() && speedMph >= 0.0
            if (isCarHardwareSpeed) {
                if (validSpeed) {
                    lastCarHardwareSpeedMs = nowMs
                }
            } else {
                val carSpeedFresh = lastCarHardwareSpeedMs > 0L &&
                    nowMs >= lastCarHardwareSpeedMs &&
                    (nowMs - lastCarHardwareSpeedMs) <= CAR_HARDWARE_SPEED_PRIORITY_WINDOW_MS
                if (carSpeedFresh) {
                    return@synchronized _isPassengerMotionLocked.value
                }
            }

            val wasLocked = _isPassengerMotionLocked.value
            val validSource = isCarHardwareSpeed || (
                accuracyMeters != null &&
                    accuracyMeters.isFinite() &&
                    accuracyMeters > 0f &&
                    accuracyMeters <= PASSENGER_MOTION_LOCK_MAX_GPS_ACCURACY_METERS
                )
            if (validSource && validSpeed) {
                val priorSpeedWasStale = passengerMotionLastValidSpeedMs > 0L &&
                    nowMs >= passengerMotionLastValidSpeedMs &&
                    (nowMs - passengerMotionLastValidSpeedMs) > PASSENGER_MOTION_LOCK_STALE_SPEED_MS
                if (priorSpeedWasStale) {
                    passengerMotionConsecutiveAboveTicks = 0
                    if (wasLocked && lowSpeedHoldSinceMs == null) {
                        lowSpeedHoldSinceMs =
                            (passengerMotionLastValidSpeedMs + PASSENGER_MOTION_LOCK_STALE_SPEED_MS)
                                .coerceAtMost(nowMs)
                    }
                }
                passengerMotionLastValidSpeedMph = speedMph
                passengerMotionLastValidAccuracyMeters = accuracyMeters
                passengerMotionLastIsCarHardwareSpeed = isCarHardwareSpeed
                passengerMotionLastValidSpeedMs = nowMs
                when {
                    speedMph > PASSENGER_MOTION_LOCK_SPEED_MPH -> {
                        passengerMotionConsecutiveAboveTicks = (passengerMotionConsecutiveAboveTicks + 1)
                            .coerceAtMost(PASSENGER_MOTION_LOCK_MIN_CONSECUTIVE_TICKS)
                        lowSpeedHoldSinceMs = null
                    }
                    speedMph > PASSENGER_LOCK_RELEASE_SPEED_MPH -> {
                        passengerMotionConsecutiveAboveTicks = 0
                        if (wasLocked) {
                            lowSpeedHoldSinceMs = null
                        }
                    }
                    else -> {
                        passengerMotionConsecutiveAboveTicks = 0
                        if (wasLocked && lowSpeedHoldSinceMs == null) {
                            lowSpeedHoldSinceMs = nowMs
                        }
                    }
                }
            } else if (wasLocked) {
                val isStale = passengerMotionLastValidSpeedMs <= 0L ||
                    nowMs < passengerMotionLastValidSpeedMs ||
                    (nowMs - passengerMotionLastValidSpeedMs) > PASSENGER_MOTION_LOCK_STALE_SPEED_MS
                if (isStale && lowSpeedHoldSinceMs == null) {
                    lowSpeedHoldSinceMs = if (passengerMotionLastValidSpeedMs > 0L && nowMs >= passengerMotionLastValidSpeedMs) {
                        (passengerMotionLastValidSpeedMs + PASSENGER_MOTION_LOCK_STALE_SPEED_MS)
                            .coerceAtMost(nowMs)
                    } else {
                        nowMs
                    }
                }
            }

            val locked = evaluateProjectionMotionLock(
                carSessionActive = _carSessionActive.value,
                speedMph = passengerMotionLastValidSpeedMph,
                accuracyMeters = passengerMotionLastValidAccuracyMeters,
                isCarHardwareSpeed = passengerMotionLastIsCarHardwareSpeed,
                consecutiveAboveTicks = passengerMotionConsecutiveAboveTicks,
                lastValidSpeedMs = passengerMotionLastValidSpeedMs,
                nowMs = nowMs,
                currentlyLocked = wasLocked,
                lowSpeedSinceMs = lowSpeedHoldSinceMs
            )
            if (!locked) {
                lowSpeedHoldSinceMs = null
                if (passengerMotionLastValidSpeedMs > 0L &&
                    (nowMs - passengerMotionLastValidSpeedMs) > PASSENGER_MOTION_LOCK_STALE_SPEED_MS
                ) {
                    passengerMotionConsecutiveAboveTicks = 0
                }
            }
            if (locked != wasLocked) {
                _isPassengerMotionLocked.value = locked
            }
            locked
        }
    }

    fun evaluatePassengerMotionLockStaleness(nowMs: Long = System.currentTimeMillis()): Boolean {
        return synchronized(passengerMotionLockMonitor) {
            if (!_carSessionActive.value) {
                if (!_isPassengerMotionLocked.value &&
                    passengerMotionLastValidSpeedMs == 0L &&
                    passengerMotionConsecutiveAboveTicks == 0
                ) {
                    return@synchronized false
                }
                clearPassengerMotionLockStateLocked(clearOverride = false)
                return@synchronized false
            }
            val wasLocked = _isPassengerMotionLocked.value
            val isStale = passengerMotionLastValidSpeedMs <= 0L ||
                nowMs < passengerMotionLastValidSpeedMs ||
                (nowMs - passengerMotionLastValidSpeedMs) > PASSENGER_MOTION_LOCK_STALE_SPEED_MS
            val isLowOrStale = isStale ||
                !passengerMotionLastValidSpeedMph.isFinite() ||
                passengerMotionLastValidSpeedMph <= PASSENGER_LOCK_RELEASE_SPEED_MPH
            if (wasLocked && isLowOrStale && lowSpeedHoldSinceMs == null) {
                lowSpeedHoldSinceMs = if (isStale && passengerMotionLastValidSpeedMs > 0L && nowMs >= passengerMotionLastValidSpeedMs) {
                    (passengerMotionLastValidSpeedMs + PASSENGER_MOTION_LOCK_STALE_SPEED_MS)
                        .coerceAtMost(nowMs)
                } else {
                    nowMs
                }
            }
            val locked = evaluateProjectionMotionLock(
                carSessionActive = _carSessionActive.value,
                speedMph = passengerMotionLastValidSpeedMph,
                accuracyMeters = passengerMotionLastValidAccuracyMeters,
                isCarHardwareSpeed = passengerMotionLastIsCarHardwareSpeed,
                consecutiveAboveTicks = passengerMotionConsecutiveAboveTicks,
                lastValidSpeedMs = passengerMotionLastValidSpeedMs,
                nowMs = nowMs,
                currentlyLocked = wasLocked,
                lowSpeedSinceMs = lowSpeedHoldSinceMs
            )
            if (!locked) {
                passengerMotionConsecutiveAboveTicks = 0
                lowSpeedHoldSinceMs = null
            }
            if (locked != wasLocked) {
                _isPassengerMotionLocked.value = locked
            }
            locked
        }
    }

    private fun clearPassengerMotionLockStateLocked(clearOverride: Boolean) {
        passengerMotionConsecutiveAboveTicks = 0
        passengerMotionLastValidSpeedMph = 0.0
        passengerMotionLastValidAccuracyMeters = null
        passengerMotionLastIsCarHardwareSpeed = false
        passengerMotionLastValidSpeedMs = 0L
        lastCarHardwareSpeedMs = 0L
        lowSpeedHoldSinceMs = null
        _isPassengerMotionLocked.value = false
        if (clearOverride) {
            _passengerOverrideConfirmed.value = false
        }
    }

    private fun resetPassengerMotionLockState() {
        synchronized(passengerMotionLockMonitor) {
            clearPassengerMotionLockStateLocked(clearOverride = true)
        }
    }

    private val _tripCompleted = MutableStateFlow(false)
    val tripCompleted: StateFlow<Boolean> = _tripCompleted.asStateFlow()

    private val _completedTripSummary = MutableStateFlow<TripSummary?>(null)
    val completedTripSummary: StateFlow<TripSummary?> = _completedTripSummary.asStateFlow()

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

    private val _activeTrackedBogeys = MutableStateFlow<List<TrackedBogey>>(emptyList())
    val activeTrackedBogeys: StateFlow<List<TrackedBogey>> = _activeTrackedBogeys.asStateFlow()

    private val _activeInstantOn = MutableStateFlow(false)
    val activeInstantOn: StateFlow<Boolean> = _activeInstantOn.asStateFlow()

    private val _aircraftTargets = MutableStateFlow<List<AircraftTarget>>(emptyList())
    val aircraftTargets: StateFlow<List<AircraftTarget>> = _aircraftTargets.asStateFlow()

    private val _upcomingHotspotWarning = MutableStateFlow<Pair<HeatMapCluster, Double>?>(null)
    val upcomingHotspotWarning: StateFlow<Pair<HeatMapCluster, Double>?> = _upcomingHotspotWarning.asStateFlow()

    private val _activeHotspotAlert = MutableStateFlow<UpcomingHotspotAlert?>(null)
    val activeHotspotAlert: StateFlow<UpcomingHotspotAlert?> = _activeHotspotAlert.asStateFlow()

    private const val SABRE_DISMISS_GRID_CELL_DEGREES = 0.00045 // ~50 m lat/lng grid cell

    private val _dismissedSabreIds = MutableStateFlow<Set<String>>(emptySet())
    val dismissedSabreIds: StateFlow<Set<String>> = _dismissedSabreIds.asStateFlow()
    val dismissedSabreAlertIds: StateFlow<Set<String>> = dismissedSabreIds

    private val _dismissedSabreSignatures = MutableStateFlow<Set<String>>(emptySet())
    val dismissedSabreSignatures: StateFlow<Set<String>> = _dismissedSabreSignatures.asStateFlow()

    private val dismissedSabreLock = Any()
    private val dismissedSignatureByAlertId = HashMap<String, String>()

    private val _learnedRoadControls = MutableStateFlow<List<LearnedRoadControl>>(emptyList())
    val learnedRoadControls: StateFlow<List<LearnedRoadControl>> = _learnedRoadControls.asStateFlow()

    private val _cachedOsmRoadControls = MutableStateFlow<List<CachedOsmRoadControl>>(emptyList())
    val cachedOsmRoadControls: StateFlow<List<CachedOsmRoadControl>> = _cachedOsmRoadControls.asStateFlow()

    val roadControlCacheSyncState: StateFlow<RoadControlCacheSyncState> =
        SettingsStore.roadControlCacheSyncState

    private val _upcomingRoadControls = MutableStateFlow<List<UpcomingRoadControl>>(emptyList())
    val upcomingRoadControls: StateFlow<List<UpcomingRoadControl>> = _upcomingRoadControls.asStateFlow()

    private val _upcomingRoadControlsLiveData = MutableLiveData<List<UpcomingRoadControl>>(emptyList())
    val upcomingRoadControlsLiveData: LiveData<List<UpcomingRoadControl>> = _upcomingRoadControlsLiveData

    private val _trafficCameraDbStatus = MutableStateFlow(TrafficCameraDbStatus())
    val trafficCameraDbStatus: StateFlow<TrafficCameraDbStatus> = _trafficCameraDbStatus.asStateFlow()

    private val _hasCompletedFirstInstallSetup = MutableStateFlow(true)
    val hasCompletedFirstInstallSetup: StateFlow<Boolean> = _hasCompletedFirstInstallSetup.asStateFlow()

    private val _confirmedSabreDelta = MutableStateFlow<Map<String, Int>>(emptyMap())
    val confirmedSabreDelta: StateFlow<Map<String, Int>> = _confirmedSabreDelta.asStateFlow()

    private val _driverReportedAlerts = MutableStateFlow<List<RoadAlert>>(emptyList())
    val driverReportedAlerts: StateFlow<List<RoadAlert>> = _driverReportedAlerts.asStateFlow()

    private val _isTaggingEncounters = MutableStateFlow(false)
    val isTaggingEncounters: StateFlow<Boolean> = _isTaggingEncounters.asStateFlow()

    private val _enforcementRisk = MutableStateFlow(EnforcementRiskState())
    val enforcementRisk: StateFlow<EnforcementRiskState> = _enforcementRisk.asStateFlow()

    private val _threatRouteSegments = MutableStateFlow<List<ThreatRouteSegment>>(emptyList())
    val threatRouteSegments: StateFlow<List<ThreatRouteSegment>> = _threatRouteSegments.asStateFlow()

    private val _unidenAutomation = MutableStateFlow(UnidenAutomationState())
    val unidenAutomation: StateFlow<UnidenAutomationState> = _unidenAutomation.asStateFlow()

    private val _averageSpeedZone = MutableStateFlow(AverageSpeedZoneState())
    val averageSpeedZone: StateFlow<AverageSpeedZoneState> = _averageSpeedZone.asStateFlow()

    private val _pollingModeState = MutableStateFlow(PollingModeState())
    val pollingModeState: StateFlow<PollingModeState> = _pollingModeState.asStateFlow()

    private val _drivingEnvironmentMode = MutableStateFlow(DrivingEnvironmentMode.CITY)
    val drivingEnvironmentMode: StateFlow<DrivingEnvironmentMode> = _drivingEnvironmentMode.asStateFlow()

    private val _currentRoadUseTags = MutableStateFlow<List<String>>(emptyList())
    val currentRoadUseTags: StateFlow<List<String>> = _currentRoadUseTags.asStateFlow()

    private val _manualMuteUntilMs = MutableStateFlow<Long?>(null)
    val manualMuteUntilMs: StateFlow<Long?> = _manualMuteUntilMs.asStateFlow()

    private val _autoMuteHoldUntilMs = MutableStateFlow<Long?>(null)
    val autoMuteHoldUntilMs: StateFlow<Long?> = _autoMuteHoldUntilMs.asStateFlow()

    private val _mutedAlertDeadlines = MutableStateFlow<Map<String, Long>>(emptyMap())
    val mutedAlertDeadlines: StateFlow<Map<String, Long>> = _mutedAlertDeadlines.asStateFlow()

    private val _breadcrumbs7Day = MutableStateFlow<List<RenderedBreadcrumbSegment>>(emptyList())
    val breadcrumbs7Day: StateFlow<List<RenderedBreadcrumbSegment>> = _breadcrumbs7Day.asStateFlow()

    private val _breadcrumbSegmentCount = MutableStateFlow(0)
    val breadcrumbSegmentCount: StateFlow<Int> = _breadcrumbSegmentCount.asStateFlow()

    private val _freeDriveLocationInfo = MutableStateFlow(FreeDriveLocationInfo())
    val freeDriveLocationInfo: StateFlow<FreeDriveLocationInfo> = _freeDriveLocationInfo.asStateFlow()

    /** Single canonical fused MSL altitude (barometer + MSL-converted GPS/detector) shared by HUD & gauge. */
    private val _canonicalAltitudeMslMeters = MutableStateFlow<Double?>(null)
    val canonicalAltitudeMslMeters: StateFlow<Double?> = _canonicalAltitudeMslMeters.asStateFlow()

    private val _canonicalAltitudeMslFeet = MutableStateFlow<Int?>(null)
    val canonicalAltitudeMslFeet: StateFlow<Int?> = _canonicalAltitudeMslFeet.asStateFlow()

    @Volatile
    private var _baseTrafficCameras: List<TrafficCamera> = emptyList()
    private val _trafficCameras = MutableStateFlow<List<TrafficCamera>>(emptyList())
    val trafficCameras: StateFlow<List<TrafficCamera>> = _trafficCameras.asStateFlow()

    private val _activeCameraAlert = MutableStateFlow<ActiveCameraAlert?>(null)
    val activeCameraAlert: StateFlow<ActiveCameraAlert?> = _activeCameraAlert.asStateFlow()

    private val _promotedRlcCameras = MutableStateFlow<List<TrafficCamera>>(emptyList())
    val promotedRlcCameras: StateFlow<List<TrafficCamera>> = _promotedRlcCameras.asStateFlow()

    private val _demotedRlcPromotions = MutableStateFlow<List<DemotedRlcPromotionEntry>>(emptyList())
    val demotedRlcPromotions: StateFlow<List<DemotedRlcPromotionEntry>> = _demotedRlcPromotions.asStateFlow()

    private val _corroboratedRlcPillActive = MutableStateFlow(false)
    val corroboratedRlcPillActive: StateFlow<Boolean> = _corroboratedRlcPillActive.asStateFlow()

    private val _pendingMrcdCameraSuggestions = MutableStateFlow<List<AutoMuteSuggestion>>(emptyList())
    val pendingMrcdCameraSuggestions: StateFlow<List<AutoMuteSuggestion>> = _pendingMrcdCameraSuggestions.asStateFlow()

    private val _gpsLossZones = MutableStateFlow<List<GpsLossZone>>(emptyList())
    val gpsLossZones: StateFlow<List<GpsLossZone>> = _gpsLossZones.asStateFlow()

    private val _gpsLossMuteState = MutableStateFlow(GpsLossMuteState())
    val gpsLossMuteState: StateFlow<GpsLossMuteState> = _gpsLossMuteState.asStateFlow()

    private val _latchedMuteReason = MutableStateFlow<RadarMuteReason?>(null)
    val latchedMuteReason: StateFlow<RadarMuteReason?> = _latchedMuteReason.asStateFlow()

    private val _activeStandaloneLockoutCue = MutableStateFlow<StandaloneLockoutCue?>(null)
    val activeStandaloneLockoutCue: StateFlow<StandaloneLockoutCue?> = _activeStandaloneLockoutCue.asStateFlow()

    private val _performanceSummary = MutableStateFlow(PerformanceSummaryState())
    val performanceSummary: StateFlow<PerformanceSummaryState> = _performanceSummary.asStateFlow()

    private val _speedSourceSnapshot = MutableStateFlow(SpeedSourceSnapshot())
    val speedSourceSnapshot: StateFlow<SpeedSourceSnapshot> = _speedSourceSnapshot.asStateFlow()

    private val _deadReckoningState = MutableStateFlow(DeadReckoningState())
    val deadReckoningState: StateFlow<DeadReckoningState> = _deadReckoningState.asStateFlow()

    private val _passedPolylineIndex = MutableStateFlow(0)
    val passedPolylineIndex: StateFlow<Int> = _passedPolylineIndex.asStateFlow()

    private val _deadReckoningPreviewPath = MutableStateFlow<List<LatLngPoint>>(emptyList())
    val deadReckoningPreviewPath: StateFlow<List<LatLngPoint>> = _deadReckoningPreviewPath.asStateFlow()

    private val _carHardwareSpeedMps = MutableStateFlow<Double?>(null)
    val carHardwareSpeedMps: StateFlow<Double?> = _carHardwareSpeedMps.asStateFlow()

    private val _carHardwareSpeedSample = MutableStateFlow<CarHardwareSpeedSample?>(null)
    val carHardwareSpeedSample: StateFlow<CarHardwareSpeedSample?> = _carHardwareSpeedSample.asStateFlow()

    private val _carHardwareLocation = MutableStateFlow<Location?>(null)
    val carHardwareLocation: StateFlow<Location?> = _carHardwareLocation.asStateFlow()

    private val _carHardwareLocationSample = MutableStateFlow<CarHardwareLocationSample?>(null)
    val carHardwareLocationSample: StateFlow<CarHardwareLocationSample?> = _carHardwareLocationSample.asStateFlow()

    private val _carHardwareIsElectric = MutableStateFlow<Boolean?>(null)
    val carHardwareIsElectric: StateFlow<Boolean?> = _carHardwareIsElectric.asStateFlow()

    private val _evTelemetryState = MutableStateFlow(EvTelemetryState())
    val evTelemetryState: StateFlow<EvTelemetryState> = _evTelemetryState.asStateFlow()

    private const val EV_NAV_RECOMPUTE_MIN_DELTA_METERS: Int = 16
    private const val EV_TRIP_RECOMPUTE_MIN_DELTA_MILES: Double = 0.01

    private val carHardwareLocationLock = Any()
    private val evTelemetryLock = Any()
    @Volatile
    private var evLastRecomputedNavActive: Boolean = false
    @Volatile
    private var evLastRecomputedNavRemainingMeters: Int = 0
    private var evLastRecomputedSessionMiles: Double = 0.0
    private var rawCarBatteryPercent: Float? = null
    private var rawCarRangeRemainingMeters: Float? = null
    private var rawCarEnergyIsLow: Boolean? = null
    private var rawCarEnergyUpdatedAtMs: Long = 0L
    private var evTripStartBatteryPercent: Float? = null
    private var evTripStartDistanceMiles: Double = 0.0
    private var evSessionAccumulatedMiles: Double = 0.0
    private var evLastObservedTripMiles: Double = 0.0
    private var evLastBatteryPercent: Float? = null
    private var evLastTripStartedAtMs: Long = 0L
    private var evSmoothedArrivalPercent: Double? = null
    private var evSmoothedRecentWindowMiPerKwh: Double? = null
    private var pendingCompletedTripEvBatteryUsedPercent: Int? = null
    private var evRecentEfficiencySamples: List<EvRangeEstimator.EvEfficiencySample> = emptyList()
    private var evRecentEfficiencySamplesVersion: Long = 0L
    private var evLastEvaluatedRecentSamplesVersion: Long = -1L
    private val evCachedLastKnownSocByProfileId = LinkedHashMap<String, Float>()
    private val evCachedLastKnownSocUpdatedAtByProfileId = LinkedHashMap<String, Long>()
    private val evCachedRollingMiPerPctByProfileId = LinkedHashMap<String, Double>()

    private val parkedVehiclePinsLock = Any()
    @Volatile
    private var parkedVehiclePinsHydrated: Boolean = false
    private val parkedVehiclePinsByVehicleId = LinkedHashMap<String, ParkedVehiclePin>()
    private val _parkedVehiclePin = MutableStateFlow<ParkedVehiclePin?>(null)
    val parkedVehiclePin: StateFlow<ParkedVehiclePin?> = _parkedVehiclePin.asStateFlow()
    private val _parkedVehiclePinLiveData = MutableLiveData<ParkedVehiclePin?>(null)
    val parkedVehiclePinLiveData: LiveData<ParkedVehiclePin?> = _parkedVehiclePinLiveData

    private val _homeGarageOrientationPromptVehicleId = MutableStateFlow<String?>(null)
    val homeGarageOrientationPromptVehicleId: StateFlow<String?> =
        _homeGarageOrientationPromptVehicleId.asStateFlow()

    private val _clusterHandedOffToExternalNav = MutableStateFlow(false)
    val clusterHandedOffToExternalNav: StateFlow<Boolean> = _clusterHandedOffToExternalNav.asStateFlow()

    private val _routeTunnelPointRanges = MutableStateFlow<List<IntRange>>(emptyList())
    val routeTunnelPointRanges: StateFlow<List<IntRange>> = _routeTunnelPointRanges.asStateFlow()

    private val _activeSabreBannerQueue = MutableStateFlow<List<ThreatBanner>>(emptyList())
    val activeSabreBannerQueue: StateFlow<List<ThreatBanner>> = _activeSabreBannerQueue.asStateFlow()

    private val _activePersistentSabreBanner = MutableStateFlow<ThreatBanner?>(null)
    val activePersistentSabreBanner: StateFlow<ThreatBanner?> = _activePersistentSabreBanner.asStateFlow()

    private val _dismissedHotspotIds = MutableStateFlow<Set<String>>(emptySet())
    val dismissedHotspotIds: StateFlow<Set<String>> = _dismissedHotspotIds.asStateFlow()

    private val _activeThreatUiState = MutableStateFlow(ActiveThreatUiState())
    val activeThreatUiState: StateFlow<ActiveThreatUiState> = _activeThreatUiState.asStateFlow()

    private val _telemetryGaugeState = MutableStateFlow(TelemetryGaugeState())
    val telemetryGaugeState: StateFlow<TelemetryGaugeState> = _telemetryGaugeState.asStateFlow()

    private val _telemetryLogStorageStats = MutableStateFlow(com.example.service.TelemetryLogStorageStats())
    val telemetryLogStorageStats: StateFlow<com.example.service.TelemetryLogStorageStats> =
        _telemetryLogStorageStats.asStateFlow()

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

    private val _activeNavigationStateLiveData = MutableLiveData(ActiveNavigationState.INACTIVE)
    val activeNavigationStateLiveData: LiveData<ActiveNavigationState> = _activeNavigationStateLiveData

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

    private val _bandDashboardStateLiveData = MutableLiveData(RadarBandDashboardState())
    val bandDashboardStateLiveData: LiveData<RadarBandDashboardState> = _bandDashboardStateLiveData

    private val _currentSpeedMphLiveData = MutableLiveData(0.0)
    val currentSpeedMphLiveData: LiveData<Double> = _currentSpeedMphLiveData

    private val _speedLimitMphLiveData = MutableLiveData<Int?>(null)
    val speedLimitMphLiveData: LiveData<Int?> = _speedLimitMphLiveData

    private val _telemetryStatsLiveData = MutableLiveData(TelemetryStats())
    val telemetryStatsLiveData: LiveData<TelemetryStats> = _telemetryStatsLiveData

    private val _deadReckoningStateLiveData = MutableLiveData(DeadReckoningState())
    val deadReckoningStateLiveData: LiveData<DeadReckoningState> = _deadReckoningStateLiveData

    private val _deadReckoningPreviewPathLiveData = MutableLiveData<List<LatLngPoint>>(emptyList())
    val deadReckoningPreviewPathLiveData: LiveData<List<LatLngPoint>> = _deadReckoningPreviewPathLiveData

    private val _clusterHandedOffToExternalNavLiveData = MutableLiveData(false)
    val clusterHandedOffToExternalNavLiveData: LiveData<Boolean> = _clusterHandedOffToExternalNavLiveData

    private val _activePersistentSabreBannerLiveData = MutableLiveData<ThreatBanner?>(null)
    val activePersistentSabreBannerLiveData: LiveData<ThreatBanner?> = _activePersistentSabreBannerLiveData

    private val _activeThreatUiStateLiveData = MutableLiveData(ActiveThreatUiState())
    val activeThreatUiStateLiveData: LiveData<ActiveThreatUiState> = _activeThreatUiStateLiveData

    private val _routeOverviewPendingDestinationLiveData = MutableLiveData<RouteDestination?>(null)
    val routeOverviewPendingDestinationLiveData: LiveData<RouteDestination?> = _routeOverviewPendingDestinationLiveData

    private val _routeAlternativesLiveData = MutableLiveData<List<OpenRoutePlan>>(emptyList())
    val routeAlternativesLiveData: LiveData<List<OpenRoutePlan>> = _routeAlternativesLiveData

    private val _selectedRouteIndexLiveData = MutableLiveData(0)
    val selectedRouteIndexLiveData: LiveData<Int> = _selectedRouteIndexLiveData

    private val _corridorSwapGenerationLiveData = MutableLiveData(0L)
    val corridorSwapGenerationLiveData: LiveData<Long> = _corridorSwapGenerationLiveData

    private val _lastRouteUpdateWasSilentAtomicSwapLiveData = MutableLiveData(false)
    val lastRouteUpdateWasSilentAtomicSwapLiveData: LiveData<Boolean> =
        _lastRouteUpdateWasSilentAtomicSwapLiveData

    private val _quickRerouteCandidateDeltaLiveData = MutableLiveData<QuickRerouteDeltaBadge?>(null)
    val quickRerouteCandidateDeltaLiveData: LiveData<QuickRerouteDeltaBadge?> =
        _quickRerouteCandidateDeltaLiveData

    private val _quickRerouteCycleDeltaNoticeLiveData = MutableLiveData<QuickRerouteDeltaBadge?>(null)
    val quickRerouteCycleDeltaNoticeLiveData: LiveData<QuickRerouteDeltaBadge?> =
        _quickRerouteCycleDeltaNoticeLiveData

    private val _filterModeLiveData = MutableLiveData(FilterMode.NO_FIX)
    val filterModeLiveData: LiveData<FilterMode> = _filterModeLiveData

    private val _voiceStateLiveData = MutableLiveData<VoiceListeningState>(VoiceListeningState.Idle)
    val voiceStateLiveData: LiveData<VoiceListeningState> = _voiceStateLiveData

    private val _r8ThreatSummaryLiveData = MutableLiveData<ThreatSummaryStatus>(ThreatSummaryStatus.Idle)
    val r8ThreatSummaryLiveData: LiveData<ThreatSummaryStatus> = _r8ThreatSummaryLiveData

    private val _recentDestinationsLiveData = MutableLiveData<List<RouteDestination>>(emptyList())
    val recentDestinationsLiveData: LiveData<List<RouteDestination>> = _recentDestinationsLiveData

    private val _favoriteDestinationsLiveData = MutableLiveData<List<FavoriteDestination>>(emptyList())
    val favoriteDestinationsLiveData: LiveData<List<FavoriteDestination>> = _favoriteDestinationsLiveData

    private val _routePoisLiveData = MutableLiveData<List<RoutePoi>>(emptyList())
    val routePoisLiveData: LiveData<List<RoutePoi>> = _routePoisLiveData

    private val _activePitStopLiveData = MutableLiveData<RoutePoi?>(null)
    val activePitStopLiveData: LiveData<RoutePoi?> = _activePitStopLiveData

    private val _trafficSavingsNoticeLiveData = MutableLiveData<String?>(null)
    val trafficSavingsNoticeLiveData: LiveData<String?> = _trafficSavingsNoticeLiveData

    private val _fasterRouteOfferLiveData = MutableLiveData<FasterRouteOffer?>(null)
    val fasterRouteOfferLiveData: LiveData<FasterRouteOffer?> = _fasterRouteOfferLiveData

    private val _routingFallbackNoticeLiveData = MutableLiveData(RoutingFallbackNotice.INACTIVE)
    val routingFallbackNoticeLiveData: LiveData<RoutingFallbackNotice> = _routingFallbackNoticeLiveData

    private val _activeHotspotAlertLiveData = MutableLiveData<UpcomingHotspotAlert?>(null)
    val activeHotspotAlertLiveData: LiveData<UpcomingHotspotAlert?> = _activeHotspotAlertLiveData

    private val _currentRoadNameLiveData = MutableLiveData<String?>(null)
    val currentRoadNameLiveData: LiveData<String?> = _currentRoadNameLiveData

    private val _favoriteEtasLiveData = MutableLiveData<Map<String, FavoriteEtaSummary>>(emptyMap())
    val favoriteEtasLiveData: LiveData<Map<String, FavoriteEtaSummary>> = _favoriteEtasLiveData

    private val _trafficIncidentsLiveData = MutableLiveData<List<TrafficIncident>>(emptyList())
    val trafficIncidentsLiveData: LiveData<List<TrafficIncident>> = _trafficIncidentsLiveData

    private val _tripCompletedLiveData = MutableLiveData(false)
    val tripCompletedLiveData: LiveData<Boolean> = _tripCompletedLiveData

    private val _completedTripSummaryLiveData = MutableLiveData<TripSummary?>(null)
    val completedTripSummaryLiveData: LiveData<TripSummary?> = _completedTripSummaryLiveData

    private val _r8MutedLiveData = MutableLiveData(false)
    val r8MutedLiveData: LiveData<Boolean> = _r8MutedLiveData

    private val _instantMuteUntilMsLiveData = MutableLiveData<Long?>(null)
    val instantMuteUntilMsLiveData: LiveData<Long?> = _instantMuteUntilMsLiveData

    private val _enforcementRiskLiveData = MutableLiveData(EnforcementRiskState())
    val enforcementRiskLiveData: LiveData<EnforcementRiskState> = _enforcementRiskLiveData

    private val _threatRouteSegmentsLiveData = MutableLiveData<List<ThreatRouteSegment>>(emptyList())
    val threatRouteSegmentsLiveData: LiveData<List<ThreatRouteSegment>> = _threatRouteSegmentsLiveData

    private val _averageSpeedZoneLiveData = MutableLiveData(AverageSpeedZoneState())
    val averageSpeedZoneLiveData: LiveData<AverageSpeedZoneState> = _averageSpeedZoneLiveData

    private val _unidenAutomationLiveData = MutableLiveData(UnidenAutomationState())
    val unidenAutomationLiveData: LiveData<UnidenAutomationState> = _unidenAutomationLiveData

    private val _drivingEnvironmentModeLiveData = MutableLiveData(DrivingEnvironmentMode.CITY)
    val drivingEnvironmentModeLiveData: LiveData<DrivingEnvironmentMode> = _drivingEnvironmentModeLiveData

    private val _breadcrumbs7DayLiveData = MutableLiveData<List<RenderedBreadcrumbSegment>>(emptyList())
    val breadcrumbs7DayLiveData: LiveData<List<RenderedBreadcrumbSegment>> = _breadcrumbs7DayLiveData

    private val _freeDriveLocationInfoLiveData = MutableLiveData(FreeDriveLocationInfo())
    val freeDriveLocationInfoLiveData: LiveData<FreeDriveLocationInfo> = _freeDriveLocationInfoLiveData

    private val _canonicalAltitudeMslMetersLiveData = MutableLiveData<Double?>(null)
    val canonicalAltitudeMslMetersLiveData: LiveData<Double?> = _canonicalAltitudeMslMetersLiveData

    private val _canonicalAltitudeMslFeetLiveData = MutableLiveData<Int?>(null)
    val canonicalAltitudeMslFeetLiveData: LiveData<Int?> = _canonicalAltitudeMslFeetLiveData

    private val _trafficCamerasLiveData = MutableLiveData<List<TrafficCamera>>(emptyList())
    val trafficCamerasLiveData: LiveData<List<TrafficCamera>> = _trafficCamerasLiveData

    private val _activeCameraAlertLiveData = MutableLiveData<ActiveCameraAlert?>(null)
    val activeCameraAlertLiveData: LiveData<ActiveCameraAlert?> = _activeCameraAlertLiveData

    private val _promotedRlcCamerasLiveData = MutableLiveData<List<TrafficCamera>>(emptyList())
    val promotedRlcCamerasLiveData: LiveData<List<TrafficCamera>> = _promotedRlcCamerasLiveData

    private val _demotedRlcPromotionsLiveData = MutableLiveData<List<DemotedRlcPromotionEntry>>(emptyList())
    val demotedRlcPromotionsLiveData: LiveData<List<DemotedRlcPromotionEntry>> = _demotedRlcPromotionsLiveData

    private val _corroboratedRlcPillActiveLiveData = MutableLiveData(false)
    val corroboratedRlcPillActiveLiveData: LiveData<Boolean> = _corroboratedRlcPillActiveLiveData

    init {
        TrafficCameraRepository.promotedRlcCamerasProvider = { _promotedRlcCameras.value }
    }

    private val _gpsLossMuteStateLiveData = MutableLiveData(GpsLossMuteState())
    val gpsLossMuteStateLiveData: LiveData<GpsLossMuteState> = _gpsLossMuteStateLiveData

    private val _activeStandaloneLockoutCueLiveData = MutableLiveData<StandaloneLockoutCue?>(null)
    val activeStandaloneLockoutCueLiveData: LiveData<StandaloneLockoutCue?> = _activeStandaloneLockoutCueLiveData

    private val _telemetryGaugeStateLiveData = MutableLiveData(TelemetryGaugeState())
    val telemetryGaugeStateLiveData: LiveData<TelemetryGaugeState> = _telemetryGaugeStateLiveData

    private val _isSimulationLoopActive = MutableStateFlow(false)
    val isSimulationLoopActive: StateFlow<Boolean> = _isSimulationLoopActive.asStateFlow()
    private val _isSimulationLoopActiveLiveData = MutableLiveData(false)
    val isSimulationLoopActiveLiveData: LiveData<Boolean> = _isSimulationLoopActiveLiveData

    private val _ephemeralSimulationEncounters = MutableStateFlow<List<AlertEncounter>>(emptyList())
    val ephemeralSimulationEncounters: StateFlow<List<AlertEncounter>> = _ephemeralSimulationEncounters.asStateFlow()
    private val _ephemeralSimulationEncountersLiveData = MutableLiveData<List<AlertEncounter>>(emptyList())
    val ephemeralSimulationEncountersLiveData: LiveData<List<AlertEncounter>> = _ephemeralSimulationEncountersLiveData

    fun updateSimulationLoopActive(active: Boolean) {
        if (_isSimulationLoopActive.value != active) {
            _isSimulationLoopActive.value = active
            _isSimulationLoopActiveLiveData.setOrPost(active)
        }
        if (!active) {
            updateEphemeralSimulationEncounters(emptyList())
        }
    }

    fun updateEphemeralSimulationEncounters(encounters: List<AlertEncounter>) {
        if (_ephemeralSimulationEncounters.value == encounters) return
        _ephemeralSimulationEncounters.value = encounters
        _ephemeralSimulationEncountersLiveData.setOrPost(encounters)
    }

    fun clearDriverReportedAlerts() {
        _driverReportedAlerts.value = emptyList()
    }

    // Thread-safe typed command bus collected by RadarForegroundService & RadarCarAppService
    const val COMMAND_BUS_EXTRA_BUFFER_CAPACITY: Int = 128
    private val _commands = MutableSharedFlow<RadarCommand>(extraBufferCapacity = COMMAND_BUS_EXTRA_BUFFER_CAPACITY)
    val commands: SharedFlow<RadarCommand> = _commands.asSharedFlow()

    private const val MAX_COLD_START_COMMANDS: Int = 32
    private val pendingNavCommandLock = Any()
    @Volatile
    private var commandCollectorAttached: Boolean = false
    @Volatile
    private var consecutiveCrispGpsFixesForGarageRelease: Int = 0
    private val pendingColdStartCommands = ArrayDeque<RadarCommand>()

    fun setCommandCollectorAttached(attached: Boolean) {
        synchronized(pendingNavCommandLock) {
            commandCollectorAttached = attached
        }
    }

    fun drainPendingColdStartCommands(): List<RadarCommand> {
        return synchronized(pendingNavCommandLock) {
            if (pendingColdStartCommands.isEmpty()) {
                emptyList()
            } else {
                val drained = pendingColdStartCommands.toList()
                pendingColdStartCommands.clear()
                drained
            }
        }
    }

    fun drainPendingNavigationCommands(): List<RadarCommand> = drainPendingColdStartCommands()

    internal fun clearPendingNavigationDestination() {
        synchronized(pendingNavCommandLock) {
            pendingColdStartCommands.removeAll { it is RadarCommand.NavigateToDestination }
        }
    }

    fun dispatch(command: RadarCommand): Boolean {
        if (command === RadarCommand.FinishCarApp) {
            return _commands.tryEmit(command)
        }
        val queuedColdStart = synchronized(pendingNavCommandLock) {
            if (!_serviceRunning.value || !commandCollectorAttached) {
                when (command) {
                    is RadarCommand.SaveSelectedDestination -> {
                        pendingColdStartCommands.removeAll { it is RadarCommand.SaveSelectedDestination }
                        enqueueColdStartCommandLocked(command)
                    }
                    is RadarCommand.NavigateToDestination -> {
                        pendingColdStartCommands.removeAll { it is RadarCommand.NavigateToDestination }
                        enqueueColdStartCommandLocked(command)
                    }
                    RadarCommand.StopGuidance -> {
                        pendingColdStartCommands.removeAll { it is RadarCommand.NavigateToDestination }
                        if (pendingColdStartCommands.none { it === RadarCommand.StopGuidance }) {
                            enqueueColdStartCommandLocked(command)
                        }
                    }
                    RadarCommand.SilenceAudio,
                    RadarCommand.AutoConnectR8,
                    RadarCommand.PollSabreNow,
                    RadarCommand.NotifyTelemetryTripResumed -> {
                        if (pendingColdStartCommands.any { it === command }) {
                            return@synchronized true
                        }
                        enqueueColdStartCommandLocked(command)
                    }
                    else -> {
                        enqueueColdStartCommandLocked(command)
                    }
                }
                true
            } else {
                if (command === RadarCommand.StopGuidance) {
                    pendingColdStartCommands.removeAll { it is RadarCommand.NavigateToDestination }
                }
                false
            }
        }
        if (queuedColdStart) {
            if (command is RadarCommand.NavigateToDestination) {
                appendLog(
                    "NAV",
                    "Queued cold-start destination '${command.destination.name}' until service collector attaches"
                )
            }
            if (!_serviceRunning.value && !commandCollectorAttached && _commands.subscriptionCount.value > 0) {
                _commands.tryEmit(command)
            }
            return true
        }
        val emitted = _commands.tryEmit(command)
        if (!emitted) {
            val cmdName = command::class.simpleName ?: "UnknownCommand"
            runCatching { android.util.Log.w("RadarAppState", "Command bus buffer full; dropped $cmdName") }
            appendLog("CMD", "WARN: Command bus buffer full — dropped $cmdName")
        }
        return emitted
    }

    private fun enqueueColdStartCommandLocked(command: RadarCommand) {
        if (pendingColdStartCommands.size >= MAX_COLD_START_COMMANDS) {
            val evictIndex = pendingColdStartCommands.indexOfFirst {
                it !is RadarCommand.NavigateToDestination && it !is RadarCommand.SaveSelectedDestination
            }
            if (evictIndex >= 0) {
                pendingColdStartCommands.removeAt(evictIndex)
            } else {
                pendingColdStartCommands.removeFirst()
            }
        }
        pendingColdStartCommands.addLast(command)
    }

    fun requestSpeakTts(
        message: String,
        queueFlush: Boolean = false,
        isThreatAlert: Boolean = false
    ) {
        if (message.isNotBlank()) {
            dispatch(RadarCommand.SpeakTts(message, queueFlush, isThreatAlert))
        }
    }

    fun requestConnectR8Device(device: BluetoothDevice) {
        dispatch(RadarCommand.ConnectR8Device(device))
    }

    fun requestConnectR8Address(address: String) {
        if (address.isNotBlank()) {
            dispatch(RadarCommand.ConnectR8Address(address))
        }
    }

    fun requestDisconnectR8() {
        dispatch(RadarCommand.DisconnectR8)
    }

    fun dispatchDetectorCommand(command: DetectorCommand): Boolean {
        return dispatch(RadarCommand.SendDetectorCommand(command))
    }

    fun requestAutoDriveSimulation() {
        dispatch(RadarCommand.AutoDriveSimulation)
    }

    const val MAX_MUTE_DURATION_MS = VoiceAlertPolicy.MAX_MUTE_DURATION_MS
    const val INSTANT_MUTE_DURATION_MS = MAX_MUTE_DURATION_MS

    fun setServiceRunning(running: Boolean) {
        val wasRunning = _serviceRunning.getAndUpdate { running }
        if (running) {
            _userStoppedService.value = false
        } else {
            setCommandCollectorAttached(false)
            if (wasRunning) {
                clearPassengerOverride()
            }
        }
    }

    fun markServiceUserStopped(stopped: Boolean) {
        _userStoppedService.value = stopped
    }

    fun updateNavSdkStatus(status: NavSdkStatus, message: String) {
        _navSdkStatus.value = status
        _navSdkMessage.value = message
    }

    private fun <T> MutableLiveData<T>.setOrPost(newValue: T) {
        val isMainThread = try {
            Looper.myLooper() == Looper.getMainLooper()
        } catch (e: RuntimeException) {
            if (e.message?.contains("not mocked") == true) return
            throw e
        }
        if (isMainThread) {
            value = newValue
        } else {
            try {
                postValue(newValue)
            } catch (e: RuntimeException) {
                if (e.message?.contains("not mocked") == true) return
                throw e
            }
        }
    }

    fun updateRoutePois(pois: List<RoutePoi>) {
        if (_routePois.value != pois) {
            _routePois.value = pois
            _routePoisLiveData.setOrPost(pois)
        }
    }

    fun updateActivePitStop(pitStop: RoutePoi?) {
        if (_activePitStop.value != pitStop) {
            _activePitStop.value = pitStop
            _activePitStopLiveData.setOrPost(pitStop)
        }
    }

    fun updateTrafficSavingsNotice(notice: String?) {
        _trafficSavingsNotice.value = notice
        _trafficSavingsNoticeLiveData.setOrPost(notice)
    }

    fun updateFasterRouteOffer(offer: FasterRouteOffer?) {
        if (_fasterRouteOffer.value != offer) {
            _fasterRouteOffer.value = offer
            _fasterRouteOfferLiveData.setOrPost(offer)
        }
    }

    fun nextRoutingFallbackEventId(): Long = routingFallbackEventSeq.incrementAndGet()

    fun updateRoutingFallbackNotice(notice: RoutingFallbackNotice) {
        val normalized = if (notice.isZeroKeyOsrmFallback) {
            val resolvedEventId = if (notice.routeEventId > 0L) {
                notice.routeEventId
            } else {
                nextRoutingFallbackEventId()
            }
            notice.copy(
                hasLiveTraffic = false,
                fallbackReason = notice.fallbackReason ?: RoutingFallbackNotice.REASON_TOMTOM_UNAVAILABLE,
                routeEventId = resolvedEventId
            )
        } else {
            RoutingFallbackNotice.INACTIVE
        }
        if (_routingFallbackNotice.value != normalized) {
            _routingFallbackNotice.value = normalized
            _routingFallbackNoticeLiveData.setOrPost(normalized)
        }
    }

    fun updateRoutingFallbackNotice(
        isZeroKeyOsrmFallback: Boolean,
        avoidTolls: Boolean = _settings.value.avoidTolls,
        avoidHighways: Boolean = _settings.value.avoidHighways,
        fallbackReason: String? = null,
        routeEventId: Long? = null
    ) {
        if (!isZeroKeyOsrmFallback) {
            clearRoutingFallbackNotice()
            return
        }
        val resolvedEventId = routeEventId?.takeIf { it > 0L } ?: nextRoutingFallbackEventId()
        updateRoutingFallbackNotice(
            RoutingFallbackNotice.activeOsrmFallback(
                avoidTolls = avoidTolls,
                avoidHighways = avoidHighways,
                fallbackReason = fallbackReason,
                routeEventId = resolvedEventId
            )
        )
    }

    fun clearRoutingFallbackNotice() {
        if (_routingFallbackNotice.value != RoutingFallbackNotice.INACTIVE) {
            _routingFallbackNotice.value = RoutingFallbackNotice.INACTIVE
            _routingFallbackNoticeLiveData.setOrPost(RoutingFallbackNotice.INACTIVE)
        }
    }

    fun dismissFasterRouteOffer() {
        updateFasterRouteOffer(null)
    }

    fun requestAcceptFasterRouteOffer() {
        if (_isSimulationLoopActive.value) return
        val offer = _fasterRouteOffer.value ?: return
        updateFasterRouteOffer(null)
        dispatch(RadarCommand.AcceptFasterRoute(offer))
    }

    fun updateCurrentRoadName(roadName: String?) {
        val cleaned = roadName?.trim()?.takeIf { it.isNotBlank() }
        if (_currentRoadName.value != cleaned) {
            _currentRoadName.value = cleaned
            _currentRoadNameLiveData.setOrPost(cleaned)
            val currentNav = _activeNavigationState.value
            if (currentNav.isActive) {
                val normalized = ActiveNavigationState.normalizeRoadName(cleaned)
                    .ifBlank { currentNav.currentRoad }
                if (normalized != currentNav.currentRoad) {
                    val updated = currentNav.copy(currentRoad = normalized)
                    _activeNavigationState.value = updated
                    _activeNavigationStateLiveData.setOrPost(updated)
                }
            }
        }
    }

    fun updateTrafficIncidents(incidents: List<TrafficIncident>) {
        if (_trafficIncidents.value != incidents) {
            _trafficIncidents.value = incidents
            _trafficIncidentsLiveData.setOrPost(incidents)
        }
    }

    fun updateFavoriteEtas(etas: Map<String, FavoriteEtaSummary>) {
        if (_favoriteEtas.value != etas) {
            _favoriteEtas.value = etas
            _favoriteEtasLiveData.setOrPost(etas)
        }
    }

    fun updatePoiEvAvailability(poiId: String, availability: EvChargingAvailability) {
        val current = _routePois.value
        val updated = current.map { poi ->
            if (poi.id == poiId) poi.copy(evAvailability = availability) else poi
        }
        if (updated != current) {
            updateRoutePois(updated)
        }
        val activeStop = _activePitStop.value
        if (activeStop != null && activeStop.id == poiId) {
            updateActivePitStop(activeStop.copy(evAvailability = availability))
        }
    }

    fun updateEnforcementRisk(risk: EnforcementRiskState) {
        val prev = _enforcementRisk.value
        if (risk.copy(updatedAtMs = prev.updatedAtMs) != prev) {
            _enforcementRisk.value = risk
            _enforcementRiskLiveData.setOrPost(risk)
        }
    }

    fun updateThreatRouteSegments(segments: List<ThreatRouteSegment>) {
        if (_threatRouteSegments.value != segments) {
            _threatRouteSegments.value = segments
            _threatRouteSegmentsLiveData.setOrPost(segments)
        }
    }

    fun updateUnidenAutomation(state: UnidenAutomationState) {
        if (_unidenAutomation.value != state) {
            _unidenAutomation.value = state
            _unidenAutomationLiveData.setOrPost(state)
        }
    }

    fun updateAverageSpeedZone(zone: AverageSpeedZoneState) {
        if (_averageSpeedZone.value != zone) {
            _averageSpeedZone.value = zone
            _averageSpeedZoneLiveData.setOrPost(zone)
        }
    }

    fun updatePollingModeState(state: PollingModeState) {
        if (_pollingModeState.value != state) {
            _pollingModeState.value = state
        }
    }

    fun updateDrivingEnvironmentMode(mode: DrivingEnvironmentMode) {
        if (_drivingEnvironmentMode.value != mode) {
            _drivingEnvironmentMode.value = mode
            _drivingEnvironmentModeLiveData.setOrPost(mode)
        }
    }

    fun updateCurrentRoadUseTags(tags: List<String>) {
        if (_currentRoadUseTags.value != tags) {
            _currentRoadUseTags.value = tags
        }
    }

    val averageSpeedZoneTracker: AverageSpeedZoneTracker = AverageSpeedZoneTracker()

    fun publishR8CommandFeedback(feedback: R8CommandFeedback) {
        _lastR8CommandFeedback.value = feedback
    }

    fun requestSetR8SensitivityMode(mode: UnidenSensitivityMode): Boolean =
        RadarAdapterCoordinator.requestSetR8SensitivityMode(mode)

    fun requestToggleAverageSpeedSimulator() {
        if (_serviceRunning.value) {
            dispatch(RadarCommand.ToggleAverageSpeedSimulator)
            return
        }
        val zoneState = averageSpeedZoneTracker.toggleSimulator(
            location = _currentLocation.value,
            postedLimitMph = _speedLimitMph.value
        )
        updateAverageSpeedZone(zoneState)
        appendLog(
            "AVG ZONE",
            if (zoneState.active) {
                "Simulated Average Speed Zone started (Limit ${zoneState.speedLimitMph} mph, Avg ${zoneState.currentAverageMph.toInt()} mph)"
            } else {
                "Stopped simulated Average Speed Zone"
            }
        )
    }

    fun requestPreviewBandTone(band: RadarBand, isInstantOn: Boolean = false) {
        dispatch(RadarCommand.PreviewBandTone(band, isInstantOn))
    }

    fun requestTestCbAudio() {
        dispatch(RadarCommand.TestCbAudio)
    }

    fun requestTestPitRadioAudio() {
        dispatch(RadarCommand.TestPitRadioAudio)
    }

    fun requestTestThemeAudio() {
        dispatch(RadarCommand.TestThemeAudio)
    }

    private fun publishMutedLiveData(muted: Boolean) {
        _r8MutedLiveData.setOrPost(muted)
    }

    internal fun updateR8MutedValue(muted: Boolean) {
        if (_r8Muted.value != muted) {
            _r8Muted.value = muted
            publishMutedLiveData(muted)
        }
    }

    internal fun setManualMuteDeadline(deadlineMs: Long?) {
        _manualMuteUntilMs.value = deadlineMs
    }

    internal fun syncConnectedMuteFlag(muted: Boolean) {
        val conn = _unidenConnectionState.value
        if (conn is UnidenConnectionState.Connected && conn.isMuted != muted) {
            val updated = conn.copy(isMuted = muted)
            _unidenConnectionState.value = updated
            _unidenConnectionStateLiveData.setOrPost(updated)
        }
    }

    fun updateUnidenConnectionState(state: UnidenConnectionState) {
        val wasConnected = _unidenConnectionState.value is UnidenConnectionState.Connected
        _unidenConnectionState.value = state
        _unidenConnectionStateLiveData.setOrPost(state)
        if (state is UnidenConnectionState.Connected) {
            if (!wasConnected) {
                runCatching {
                    com.example.uniden.BlePacketLogger.markNewSessionBoundary(
                        reason = "GATT_CONNECTED (${state.deviceName})"
                    )
                }
                val currentStats = _telemetryStats.value
                if (currentStats.packetsReceived == 0L &&
                    currentStats.alertsParsed == 0L &&
                    (currentStats.lastSessionAlertsParsed > 0L || currentStats.lastSessionPacketsReceived > 0L)
                ) {
                    val freshSessionStats = currentStats.copy(
                        lastSessionAlertsParsed = 0L,
                        lastSessionPacketsReceived = 0L
                    )
                    lastTelemetryStatsLiveDataPublishedAtMs = 0L
                    _telemetryStats.value = freshSessionStats
                    _telemetryStatsLiveData.setOrPost(freshSessionStats)
                }
            }
            _wasDetectorConnectedThisSession.value = true
            _detectorSessionMode.value = DetectorSessionMode.R8_ACTIVE
            updateActiveStandaloneLockoutCue(null)
            if (!RadarAdapterCoordinator.isManualMuteLatched() || state.isMuted) {
                updateR8MutedValue(state.isMuted)
            }
        } else if (state is UnidenConnectionState.Scanning) {
            _detectorSessionMode.value = DetectorSessionMode.SCANNING
        } else if (state is UnidenConnectionState.Disconnected) {
            _activeRadarAlert.value = null
            _activeRadarAlertLiveData.setOrPost(null)
            updateActiveNormalizedBogeys(emptyList())
            resetLaserJammerStateForDisconnect()
            updateDetectorAdapterState(DetectorAdapterState.DISCONNECTED)
            resetBandDashboardState()
            preserveLastSessionAndResetLiveTelemetryStats()
            if (_detectorSessionMode.value != DetectorSessionMode.SCANNING) {
                _detectorSessionMode.value = DetectorSessionMode.STANDALONE_GPS
            }
        }
    }

    fun updateDetectorSessionMode(mode: DetectorSessionMode) {
        _detectorSessionMode.value = mode
    }

    fun setWasDetectorConnectedThisSession(connected: Boolean) {
        _wasDetectorConnectedThisSession.value = connected
    }

    fun updateActiveDetectorCapabilities(capabilities: DetectorCapabilities) {
        if (_activeDetectorCapabilities.value != capabilities) {
            _activeDetectorCapabilities.value = capabilities
            _activeDetectorCapabilitiesLiveData.setOrPost(capabilities)
        }
    }

    fun updateActiveNormalizedBogeys(bogeys: List<Bogey>) {
        if (_activeNormalizedBogeys.value != bogeys) {
            _activeNormalizedBogeys.value = bogeys
            _activeNormalizedBogeysLiveData.setOrPost(bogeys)
        }
    }

    fun updateDetectorAdapterState(state: DetectorAdapterState) {
        if (_detectorAdapterState.value != state) {
            _detectorAdapterState.value = state
            _detectorAdapterStateLiveData.setOrPost(state)
        }
        if (state == DetectorAdapterState.DISCONNECTED || state == DetectorAdapterState.STALE) {
            updateActiveNormalizedBogeys(emptyList())
            resetLaserJammerStateForDisconnect()
        }
        if (state == DetectorAdapterState.DISCONNECTED && _detectorSessionMode.value != DetectorSessionMode.SCANNING) {
            _detectorSessionMode.value = DetectorSessionMode.STANDALONE_GPS
        }
    }

    fun updateV1AnalyzerMode(mode: V1AnalyzerModeOption) {
        if (_v1AnalyzerMode.value != mode) {
            _v1AnalyzerMode.value = mode
        }
    }

    @Volatile
    private var forgottenVehiclePresetIds: Set<String> = emptySet()

    @Volatile
    private var garageInitialized: Boolean = false

    fun updateVehicleProfiles(
        profiles: Map<String, VehicleProfile>,
        forgottenPresets: Set<String>? = null,
        isGarageInitialized: Boolean? = null
    ) {
        val resolvedForgotten = forgottenPresets ?: forgottenVehiclePresetIds
        val resolvedGarageInit = isGarageInitialized ?: (garageInitialized || profiles.isNotEmpty())
        val currentProfiles = _vehicleProfiles.value
        val currentActive = _activeVehicleProfile.value
        if (hasExplicitActiveVehicleProfile &&
            profiles.isNotEmpty() &&
            profiles == currentProfiles &&
            resolvedForgotten == forgottenVehiclePresetIds &&
            resolvedGarageInit == garageInitialized &&
            currentProfiles[currentActive.id] == currentActive
        ) {
            return
        }
        forgottenVehiclePresetIds = resolvedForgotten
        garageInitialized = resolvedGarageInit
        val activeId = currentActive.id
        val ensured = VehicleProfileClassifier.ensureBaseProfiles(
            stored = profiles,
            forgottenPresetIds = forgottenVehiclePresetIds,
            activeProfileId = activeId,
            isGarageInitialized = garageInitialized
        )
        if (_vehicleProfiles.value != ensured) {
            _vehicleProfiles.value = ensured
        }
        val nextActive = ensured[activeId]
            ?: ensured[VehicleProfile.PRESET_MACH_E_ID]
            ?: ensured[VehicleProfile.DEFAULT_STANDALONE_ID]
            ?: ensured.values.firstOrNull()
        if (nextActive != null && (nextActive != _activeVehicleProfile.value || !hasExplicitActiveVehicleProfile)) {
            applyActiveVehicleProfileInternal(
                profile = nextActive,
                extraProfilesForEvCache = ensured.values
            )
        } else {
            synchronized(evTelemetryLock) {
                recordProfileEvCachesLocked(ensured.values)
                recomputeEvTelemetryLocked()
            }
            if (nextActive != null && projectProfileAppearanceOntoSettings(_settings.value, nextActive) != _settings.value) {
                applyInternalSettingsProjection { projectProfileAppearanceOntoSettings(it, nextActive) }
            }
        }
    }

    const val PASSENGER_LOCK_SPEED_THRESHOLD_MPH: Double = 5.0

    private val _passengerOverrideConfirmed = MutableStateFlow(false)
    val passengerOverrideConfirmed: StateFlow<Boolean> = _passengerOverrideConfirmed.asStateFlow()

    fun confirmPassengerOverride() {
        _passengerOverrideConfirmed.value = true
    }

    fun clearPassengerOverride() {
        _passengerOverrideConfirmed.value = false
    }

    fun updateConnectedVehicleIdentity(identity: VehicleIdentity?) {
        val clean = identity?.takeIf { it.hasVehicleSignal }
        if (_connectedVehicleIdentity.value != clean) {
            _connectedVehicleIdentity.value = clean
        }
    }

    fun updateCarHardwareModelInfo(make: String?, model: String?, year: Int?) {
        val cleanMake = make?.trim()?.takeIf { it.isNotEmpty() }
        val cleanModel = model?.trim()?.takeIf { it.isNotEmpty() }
        val cleanYear = year?.takeIf { it > 1990 }
        val info = if (cleanMake != null || cleanModel != null || cleanYear != null) {
            VehicleIdentity(
                carMake = cleanMake,
                carModel = cleanModel,
                carYear = cleanYear
            )
        } else {
            null
        }
        if (_carHardwareModelInfo.value != info) {
            _carHardwareModelInfo.value = info
        }
    }

    fun updateCarHardwareEnergyProfile(isElectric: Boolean?) {
        if (_isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        synchronized(evTelemetryLock) {
            if (_carHardwareIsElectric.value != isElectric) {
                _carHardwareIsElectric.value = isElectric
            }
            recomputeEvTelemetryLocked()
        }
    }

    /**
     * Pure monotonic EV session distance helper that carries accumulated miles forward whenever
     * `_activeTrip.distanceMiles` resets to a smaller value mid-drive (e.g., route cancel/restart).
     */
    fun advanceEvSessionMiles(
        accumulatedMiles: Double,
        lastObservedTripMiles: Double,
        currentTripMiles: Double
    ): Pair<Double, Double> {
        val cleanAccum = accumulatedMiles.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        val cleanLast = lastObservedTripMiles.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        val cleanCurrent = currentTripMiles.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: cleanLast
        return if (cleanCurrent >= cleanLast) {
            (cleanAccum + (cleanCurrent - cleanLast)) to cleanCurrent
        } else {
            (cleanAccum + cleanCurrent) to cleanCurrent
        }
    }

    /**
     * Pure policy helper determining whether an active EV driving session baseline should be
     * preserved across mid-drive Free Drive <-> Active Nav transitions and route restarts.
     */
    fun shouldPreserveEvBaselineAcrossRouteTransition(
        hasActiveTripBaseline: Boolean,
        sessionDrivenMiles: Double,
        activeBatteryPercent: Float?
    ): Boolean =
        hasActiveTripBaseline &&
            activeBatteryPercent != null &&
            activeBatteryPercent.isFinite() &&
            sessionDrivenMiles.isFinite() &&
            sessionDrivenMiles > 0.0

    private fun appendEvEfficiencySampleLocked(
        sessionDistanceMiles: Double,
        batteryPercent: Float?,
        timestampMs: Long,
        rangeRemainingMeters: Float?
    ) {
        val updated = EvRangeEstimator.appendEfficiencySample(
            samples = evRecentEfficiencySamples,
            tripDistanceMiles = sessionDistanceMiles,
            batteryPercent = batteryPercent,
            timestampMs = timestampMs,
            rangeRemainingMeters = rangeRemainingMeters
        )
        if (updated !== evRecentEfficiencySamples) {
            evRecentEfficiencySamples = updated
            evRecentEfficiencySamplesVersion += 1L
        }
    }

    private fun preserveOrResetEvBaselineForRouteTransition(reanchorIfNotPreserved: Boolean) {
        synchronized(evTelemetryLock) {
            val sessionDrivenMiles = if (evTripStartBatteryPercent != null) {
                (evSessionAccumulatedMiles - evTripStartDistanceMiles).coerceAtLeast(0.0)
            } else {
                0.0
            }
            if (shouldPreserveEvBaselineAcrossRouteTransition(
                    hasActiveTripBaseline = evTripStartBatteryPercent != null,
                    sessionDrivenMiles = sessionDrivenMiles,
                    activeBatteryPercent = rawCarBatteryPercent
                )
            ) {
                evLastObservedTripMiles = _activeTrip.value.distanceMiles.coerceAtLeast(0.0)
                evSmoothedArrivalPercent = null
                recomputeEvTelemetryLocked()
            } else {
                resetEvTripBaseline(
                    clearEnergyReadings = false,
                    reanchorFromCurrentBattery = reanchorIfNotPreserved
                )
            }
        }
    }

    fun updateCarHardwareEnergyLevel(
        batteryPercent: Float?,
        rangeRemainingMeters: Float?,
        isLow: Boolean?,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        if (_isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        synchronized(evTelemetryLock) {
            val cleanBatt = batteryPercent?.takeIf { it.isFinite() }?.coerceIn(0f, 100f)
            val cleanRangeMeters = rangeRemainingMeters?.takeIf { it.isFinite() && it >= 0f }
            rawCarBatteryPercent = cleanBatt
            rawCarRangeRemainingMeters = cleanRangeMeters
            rawCarEnergyIsLow = isLow
            rawCarEnergyUpdatedAtMs = updatedAtMs

            if (cleanBatt != null) {
                val activeProfileId = _activeVehicleProfile.value.id
                evCachedLastKnownSocByProfileId[activeProfileId] = cleanBatt
                val prevCachedAt = evCachedLastKnownSocUpdatedAtByProfileId[activeProfileId] ?: 0L
                evCachedLastKnownSocUpdatedAtByProfileId[activeProfileId] = maxOf(prevCachedAt, updatedAtMs)

                val trip = _activeTrip.value
                val tripMiles = trip.distanceMiles.coerceAtLeast(0.0)
                val (nextAccumMiles, nextObservedTripMiles) = advanceEvSessionMiles(
                    accumulatedMiles = evSessionAccumulatedMiles,
                    lastObservedTripMiles = evLastObservedTripMiles,
                    currentTripMiles = tripMiles
                )
                evSessionAccumulatedMiles = nextAccumMiles
                evLastObservedTripMiles = nextObservedTripMiles

                val stepRisePct = evLastBatteryPercent?.let { cleanBatt - it } ?: 0f
                val totalRisePct = evTripStartBatteryPercent?.let { cleanBatt - it } ?: 0f
                val chargingResetDetected = stepRisePct >= EvRangeEstimator.CHARGING_RESET_RISE_PCT ||
                    totalRisePct >= EvRangeEstimator.CHARGING_RESET_RISE_PCT

                if (chargingResetDetected) {
                    evTripStartBatteryPercent = cleanBatt
                    evSessionAccumulatedMiles = 0.0
                    evTripStartDistanceMiles = 0.0
                    evLastObservedTripMiles = tripMiles
                    evLastRecomputedSessionMiles = 0.0
                    evSmoothedArrivalPercent = null
                    evSmoothedRecentWindowMiPerKwh = null
                    evRecentEfficiencySamples = emptyList()
                    evRecentEfficiencySamplesVersion = 0L
                    evLastEvaluatedRecentSamplesVersion = -1L
                } else if (evTripStartBatteryPercent == null) {
                    evTripStartBatteryPercent = cleanBatt
                    evTripStartDistanceMiles = evSessionAccumulatedMiles
                }
                appendEvEfficiencySampleLocked(
                    sessionDistanceMiles = evSessionAccumulatedMiles,
                    batteryPercent = cleanBatt,
                    timestampMs = updatedAtMs,
                    rangeRemainingMeters = cleanRangeMeters
                )
                evLastBatteryPercent = cleanBatt
                if (trip.startedAtMs > 0L) {
                    evLastTripStartedAtMs = trip.startedAtMs
                }
            }
            recomputeEvTelemetryLocked(overrideUpdatedAtMs = updatedAtMs)
        }
    }

    fun resetEvTripBaseline(
        clearEnergyReadings: Boolean = false,
        reanchorFromCurrentBattery: Boolean = false
    ) {
        synchronized(evTelemetryLock) {
            if (clearEnergyReadings) {
                rawCarBatteryPercent = null
                rawCarRangeRemainingMeters = null
                rawCarEnergyIsLow = null
                rawCarEnergyUpdatedAtMs = 0L
            }
            evSmoothedArrivalPercent = null
            evSmoothedRecentWindowMiPerKwh = null
            evSessionAccumulatedMiles = 0.0
            evLastObservedTripMiles = 0.0
            evLastRecomputedSessionMiles = 0.0
            evRecentEfficiencySamples = emptyList()
            evRecentEfficiencySamplesVersion = 0L
            evLastEvaluatedRecentSamplesVersion = -1L
            if (!clearEnergyReadings && reanchorFromCurrentBattery && rawCarBatteryPercent != null) {
                val trip = _activeTrip.value
                val tripMiles = trip.distanceMiles.coerceAtLeast(0.0)
                evTripStartBatteryPercent = rawCarBatteryPercent
                evTripStartDistanceMiles = 0.0
                evLastObservedTripMiles = tripMiles
                evLastBatteryPercent = rawCarBatteryPercent
                evLastTripStartedAtMs = trip.startedAtMs
                appendEvEfficiencySampleLocked(
                    sessionDistanceMiles = 0.0,
                    batteryPercent = rawCarBatteryPercent,
                    timestampMs = rawCarEnergyUpdatedAtMs,
                    rangeRemainingMeters = rawCarRangeRemainingMeters
                )
            } else {
                evTripStartBatteryPercent = null
                evTripStartDistanceMiles = 0.0
                evLastBatteryPercent = null
                evLastTripStartedAtMs = 0L
            }
            recomputeEvTelemetryLocked()
        }
    }

    /**
     * Resolves the active vehicle's EV efficiency display unit for the active Imperial/Metric mode.
     */
    fun resolveActiveEvEfficiencyUnit(
        useMetricUnits: Boolean = _settings.value.useMetricUnits
    ): EvEfficiencyUnit = _activeVehicleProfile.value.resolvedEvEfficiencyUnit(useMetricUnits)

    fun isParkedVehiclePinsHydrated(): Boolean = parkedVehiclePinsHydrated

    /**
     * Read-only hydration of persisted [ParkedVehiclePin] entries from [SettingsStore].
     * Never writes or mutates pins and never triggers the Home garage prompt on standalone phone opens.
     */
    fun hydrateParkedVehiclePins(pins: Map<String, ParkedVehiclePin>) {
        synchronized(parkedVehiclePinsLock) {
            parkedVehiclePinsByVehicleId.clear()
            pins.values.forEach { raw ->
                val norm = raw.normalized()
                if (norm.isValid()) {
                    parkedVehiclePinsByVehicleId[norm.vehicleId] = norm
                }
            }
            parkedVehiclePinsHydrated = true
            publishActiveParkedVehiclePinLocked(_activeVehicleProfile.value.id)
        }
    }

    fun getParkedVehiclePin(vehicleId: String = _activeVehicleProfile.value.id): ParkedVehiclePin? {
        val cleanId = vehicleId.trim()
        if (cleanId.isEmpty()) return null
        return synchronized(parkedVehiclePinsLock) {
            parkedVehiclePinsByVehicleId[cleanId]
        }
    }

    /**
     * Records a vehicle's parked pin as the single source of truth for Phone UI and tracking controllers.
     * Triggers the one-time Home garage orientation prompt when parking at Home for a vehicle whose
     * [VehicleProfile.homeGarageOrientationPrompted] is still `false`.
     */
    fun saveParkedVehiclePin(pin: ParkedVehiclePin) {
        val normalized = pin.normalized()
        if (!normalized.isValid()) return
        synchronized(parkedVehiclePinsLock) {
            parkedVehiclePinsByVehicleId[normalized.vehicleId] = normalized
            parkedVehiclePinsHydrated = true
            publishActiveParkedVehiclePinLocked(_activeVehicleProfile.value.id)
        }
        if (normalized.isAtHomeGarage) {
            val profile = _vehicleProfiles.value[normalized.vehicleId]
                ?: _activeVehicleProfile.value.takeIf { it.id == normalized.vehicleId }
            if (profile?.homeGarageOrientationPrompted != true) {
                _homeGarageOrientationPromptVehicleId.value = normalized.vehicleId
            }
        }
    }

    fun clearParkedVehiclePin(vehicleId: String) {
        val cleanId = vehicleId.trim()
        if (cleanId.isEmpty()) return
        synchronized(parkedVehiclePinsLock) {
            parkedVehiclePinsByVehicleId.remove(cleanId)
            publishActiveParkedVehiclePinLocked(_activeVehicleProfile.value.id)
        }
        if (_homeGarageOrientationPromptVehicleId.value == cleanId) {
            _homeGarageOrientationPromptVehicleId.value = null
        }
    }

    fun dismissHomeGarageOrientationPrompt() {
        _homeGarageOrientationPromptVehicleId.value = null
    }

    private fun publishActiveParkedVehiclePinLocked(activeVehicleId: String) {
        val nextPin = parkedVehiclePinsByVehicleId[activeVehicleId]
        if (_parkedVehiclePin.value != nextPin) {
            _parkedVehiclePin.value = nextPin
            _parkedVehiclePinLiveData.setOrPost(nextPin)
        }
    }

    /**
     * Returns the current active trip's EV start-to-current battery `% used` (`round(startPct - endPct).coerceAtLeast(0)`),
     * or `null` if the active vehicle is not an EV or start/current SoC is unavailable.
     */
    fun computeCurrentTripEvBatteryUsedPercent(): Int? {
        synchronized(evTelemetryLock) {
            return computeCurrentTripEvBatteryUsedPercentLocked()
        }
    }

    private fun computeCurrentTripEvBatteryUsedPercentLocked(): Int? {
        val profile = _activeVehicleProfile.value
        if (!profile.isResolvedElectricVehicle(_carHardwareIsElectric.value)) return null
        val startPct = evTripStartBatteryPercent ?: return null
        val endPct = rawCarBatteryPercent ?: evLastBatteryPercent ?: return null
        return EvRangeEstimator.computeTripBatteryUsedPercent(startPct, endPct)
    }

    /**
     * Consumes the stashed EV `% used` value captured when `completeActiveTrip()` ran
     * (before `resetEvTripBaseline()` cleared the active baseline), falling back to live
     * trip EV `% used` when a trip is ended directly by `RadarForegroundService`.
     */
    fun consumeCompletedTripEvBatteryUsedPercent(): Int? {
        synchronized(evTelemetryLock) {
            val stashed = pendingCompletedTripEvBatteryUsedPercent
            pendingCompletedTripEvBatteryUsedPercent = null
            return stashed ?: computeCurrentTripEvBatteryUsedPercentLocked()
        }
    }

    /**
     * Single-source-of-truth per-route EV battery usage & arrival prediction for the active vehicle.
     * Uses live CarHardware SoC & efficiency when connected, falling back immediately and
     * consistently to the EV profile's persisted/cached `lastKnownEvBatteryPercent` and rolling
     * `evRollingMilesPerPercent` (or rated/250 mi baseline) without flickering to `null` while a
     * fresh `EnergyLevel` tick is pending.
     * Strictly returns `null` for non-EV (ICE/hybrid) vehicles or when no SoC has ever been recorded.
     */
    fun estimateRouteEvUsage(
        distanceMeters: Int,
        useMetricUnits: Boolean = _settings.value.useMetricUnits
    ): EvRangeEstimator.RouteEvUsageEstimate? {
        synchronized(evTelemetryLock) {
            val profile = _activeVehicleProfile.value
            val hwIsElectric = _carHardwareIsElectric.value
            if (!profile.isResolvedElectricVehicle(hwIsElectric)) return null
            val telemetry = _evTelemetryState.value
            val liveSoc = telemetry.batteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
                ?: rawCarBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
            val currentSoc = liveSoc
                ?: telemetry.lastKnownBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
                ?: resolvedCachedSocLocked(profile)
                ?: return null
            val resolvedEfficiency = resolveStableEffectiveMilesPerPercentLocked(
                profile = profile,
                telemetry = telemetry,
                liveSoc = liveSoc,
                hwIsElectric = hwIsElectric
            ) ?: return null
            return EvRangeEstimator.estimateRouteEvUsage(
                distanceMeters = distanceMeters,
                currentSocPct = currentSoc,
                milesPerPercent = resolvedEfficiency.first,
                useMetricUnits = useMetricUnits,
                isBaselineFallback = resolvedEfficiency.second
            )
        }
    }

    /**
     * Computes the signed EV battery-percent delta (`+/- X.X%`) between an alternative route and
     * the primary route for on-map pills using the same stable EV efficiency resolution as
     * [estimateRouteEvUsage]. Returns `null` for non-EV vehicles.
     */
    fun computeAlternativeRouteEvBatteryDelta(
        primaryDistanceMeters: Int,
        alternativeDistanceMeters: Int
    ): EvRangeEstimator.RouteEvBatteryDelta? {
        synchronized(evTelemetryLock) {
            val profile = _activeVehicleProfile.value
            val hwIsElectric = _carHardwareIsElectric.value
            if (!profile.isResolvedElectricVehicle(hwIsElectric)) return null
            val telemetry = _evTelemetryState.value
            val liveSoc = telemetry.batteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
                ?: rawCarBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
            val resolvedEfficiency = resolveStableEffectiveMilesPerPercentLocked(
                profile = profile,
                telemetry = telemetry,
                liveSoc = liveSoc,
                hwIsElectric = hwIsElectric
            ) ?: return null
            return EvRangeEstimator.computeRouteBatteryDelta(
                primaryDistanceMeters = primaryDistanceMeters,
                alternativeDistanceMeters = alternativeDistanceMeters,
                milesPerPercent = resolvedEfficiency.first
            )
        }
    }

    private fun recordProfileEvCachesLocked(profiles: Iterable<VehicleProfile>) {
        val rollingRange = EvRangeEstimator.MIN_PLAUSIBLE_MILES_PER_PERCENT..EvRangeEstimator.MAX_PLAUSIBLE_MILES_PER_PERCENT
        for (p in profiles) {
            p.lastKnownEvBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f }?.let { soc ->
                val prevAt = evCachedLastKnownSocUpdatedAtByProfileId[p.id] ?: 0L
                if (!evCachedLastKnownSocByProfileId.containsKey(p.id) || p.lastKnownEvBatteryUpdatedAtMs >= prevAt) {
                    evCachedLastKnownSocByProfileId[p.id] = soc
                    evCachedLastKnownSocUpdatedAtByProfileId[p.id] = p.lastKnownEvBatteryUpdatedAtMs
                }
            }
            p.evRollingMilesPerPercent?.takeIf { it.isFinite() && it in rollingRange }?.let { rolling ->
                evCachedRollingMiPerPctByProfileId[p.id] = rolling
            }
        }
    }

    private fun resolvedCachedSocLocked(profile: VehicleProfile): Float? {
        val profileSoc = profile.lastKnownEvBatteryPercent?.takeIf { it.isFinite() && it in 0f..100f }
        val storedSoc = _vehicleProfiles.value[profile.id]?.lastKnownEvBatteryPercent
            ?.takeIf { it.isFinite() && it in 0f..100f }
        val cachedSoc = evCachedLastKnownSocByProfileId[profile.id]
            ?.takeIf { it.isFinite() && it in 0f..100f }
        val cachedAtMs = evCachedLastKnownSocUpdatedAtByProfileId[profile.id] ?: 0L
        if (cachedSoc != null && cachedAtMs > profile.lastKnownEvBatteryUpdatedAtMs) {
            return cachedSoc
        }
        return profileSoc ?: storedSoc ?: cachedSoc
    }

    private fun resolvedCachedRollingMiPerPctLocked(profile: VehicleProfile): Double? {
        val rollingRange = EvRangeEstimator.MIN_PLAUSIBLE_MILES_PER_PERCENT..EvRangeEstimator.MAX_PLAUSIBLE_MILES_PER_PERCENT
        return profile.evRollingMilesPerPercent?.takeIf { it.isFinite() && it in rollingRange }
            ?: _vehicleProfiles.value[profile.id]?.evRollingMilesPerPercent?.takeIf { it.isFinite() && it in rollingRange }
            ?: evCachedRollingMiPerPctByProfileId[profile.id]?.takeIf { it.isFinite() && it in rollingRange }
    }

    private fun resolveStableEffectiveMilesPerPercentLocked(
        profile: VehicleProfile,
        telemetry: EvTelemetryState,
        liveSoc: Float?,
        hwIsElectric: Boolean?
    ): Pair<Double, Boolean>? {
        val liveRangeForEfficiency = if (liveSoc != null) telemetry.currentRangeMiles else null
        return EvRangeEstimator.resolveEffectiveMilesPerPercent(
            profile = profile,
            liveRangeMiles = liveRangeForEfficiency,
            liveBatteryPercent = liveSoc,
            carHardwareIsElectric = hwIsElectric,
            fallbackRollingMilesPerPercent = resolvedCachedRollingMiPerPctLocked(profile)
        )
    }

    private fun recomputeEvTelemetry() {
        synchronized(evTelemetryLock) {
            recomputeEvTelemetryLocked()
        }
    }

    private fun resolveActiveRemainingRouteMiles(): Double? {
        val nav = _activeNavigationState.value
        if (nav.isActive) {
            return nav.destinationRemainingMeters.coerceAtLeast(0).toDouble() /
                EvRangeEstimator.METERS_PER_MILE
        }
        val preview = _navStepPreview.value
        if (preview != null && _activeDestination.value != null) {
            return preview.remainingMeters.coerceAtLeast(0).toDouble() /
                EvRangeEstimator.METERS_PER_MILE
        }
        return null
    }

    private fun recomputeEvTelemetryLocked(overrideUpdatedAtMs: Long? = null) {
        val profile = _activeVehicleProfile.value
        val remainingRouteMiles = resolveActiveRemainingRouteMiles()
        if (remainingRouteMiles == null) {
            evSmoothedArrivalPercent = null
        }
        val drivenSinceBaselineMiles = if (evTripStartBatteryPercent != null) {
            (evSessionAccumulatedMiles - evTripStartDistanceMiles).coerceAtLeast(0.0)
        } else {
            0.0
        }
        val prevState = _evTelemetryState.value
        val timestampMs = overrideUpdatedAtMs
            ?: rawCarEnergyUpdatedAtMs.takeIf { it > 0L }
            ?: prevState.updatedAtMs
        val advanceRecentWindowEma =
            evRecentEfficiencySamplesVersion != evLastEvaluatedRecentSamplesVersion ||
                evSmoothedRecentWindowMiPerKwh == null
        val computed = EvRangeEstimator.computeWithSmoothing(
            batteryPercent = rawCarBatteryPercent,
            rangeRemainingMeters = rawCarRangeRemainingMeters,
            isLowEnergy = rawCarEnergyIsLow,
            evConfig = profile.toEvConfig(),
            avatarModel = profile.avatarModel,
            carHardwareIsElectric = _carHardwareIsElectric.value,
            remainingRouteMiles = remainingRouteMiles,
            tripDrivenMiles = drivenSinceBaselineMiles,
            tripStartBatteryPercent = evTripStartBatteryPercent,
            previousEstimatedArrivalPercent = if (remainingRouteMiles != null) {
                prevState.estimatedArrivalPercent
            } else {
                null
            },
            previousSmoothedArrivalPercent = evSmoothedArrivalPercent,
            updatedAtMs = timestampMs,
            persistedRollingMilesPerPercent = resolvedCachedRollingMiPerPctLocked(profile),
            persistedLastKnownBatteryPercent = resolvedCachedSocLocked(profile),
            recentEfficiencySamples = evRecentEfficiencySamples,
            previousRecentWindowMiPerKwh = evSmoothedRecentWindowMiPerKwh,
            advanceRecentWindowEma = advanceRecentWindowEma
        )
        val navSnapshot = _activeNavigationState.value
        evLastRecomputedNavActive = navSnapshot.isActive
        evLastRecomputedNavRemainingMeters = if (navSnapshot.isActive) {
            navSnapshot.destinationRemainingMeters.coerceAtLeast(0)
        } else {
            0
        }
        evLastRecomputedSessionMiles = evSessionAccumulatedMiles
        evLastEvaluatedRecentSamplesVersion = evRecentEfficiencySamplesVersion
        evSmoothedArrivalPercent = computed.smoothedArrivalPercent
        evSmoothedRecentWindowMiPerKwh = computed.state.recentWindowMiPerKwh
        if (shouldPublishEvTelemetry(prevState, computed.state)) {
            _evTelemetryState.value = computed.state
        }
    }

    internal fun shouldPublishEvTelemetry(
        published: EvTelemetryState,
        candidate: EvTelemetryState,
        heartbeatIntervalMs: Long = 60_000L
    ): Boolean {
        if (kotlin.math.abs(candidate.updatedAtMs - published.updatedAtMs) >= heartbeatIntervalMs) {
            return true
        }
        if (published.isElectricSourceActive != candidate.isElectricSourceActive ||
            published.freeDriveAlertTier != candidate.freeDriveAlertTier ||
            published.arrivalAlertTier != candidate.arrivalAlertTier ||
            published.estimatedArrivalPercent != candidate.estimatedArrivalPercent ||
            published.tripBatteryUsedPercent != candidate.tripBatteryUsedPercent
        ) {
            return true
        }
        fun socDiffers(a: Float?, b: Float?): Boolean {
            if (a == null && b == null) return false
            if (a == null || b == null) return true
            if (!a.isFinite() || !b.isFinite()) return a != b
            return kotlin.math.round(a) != kotlin.math.round(b) ||
                kotlin.math.abs(a - b) >= 0.25f
        }
        fun rangeMilesDiffers(a: Double?, b: Double?): Boolean {
            if (a == null && b == null) return false
            if (a == null || b == null) return true
            if (!a.isFinite() || !b.isFinite()) return a != b
            if (kotlin.math.round(a) != kotlin.math.round(b)) return true
            val aKm = kotlin.math.round(a * EvRangeEstimator.KM_PER_MILE)
            val bKm = kotlin.math.round(b * EvRangeEstimator.KM_PER_MILE)
            return aKm != bKm || kotlin.math.abs(a - b) >= 0.25
        }
        fun efficiencyDiffers(a: Double?, b: Double?): Boolean {
            if (a == null && b == null) return false
            if (a == null || b == null) return true
            if (!a.isFinite() || !b.isFinite()) return a != b
            return kotlin.math.round(a * 10.0) != kotlin.math.round(b * 10.0) ||
                kotlin.math.abs(a - b) >= 0.05
        }
        fun miPerPctDiffers(a: Double?, b: Double?): Boolean {
            if (a == null && b == null) return false
            if (a == null || b == null) return true
            if (!a.isFinite() || !b.isFinite()) return a != b
            return kotlin.math.abs(a - b) >= 0.05
        }
        return socDiffers(published.batteryPercent, candidate.batteryPercent) ||
            socDiffers(published.tripStartBatteryPercent, candidate.tripStartBatteryPercent) ||
            socDiffers(published.lastKnownBatteryPercent, candidate.lastKnownBatteryPercent) ||
            rangeMilesDiffers(published.currentRangeMiles, candidate.currentRangeMiles) ||
            rangeMilesDiffers(published.estimatedArrivalRangeMiles, candidate.estimatedArrivalRangeMiles) ||
            efficiencyDiffers(published.tripAvgMiPerKwh, candidate.tripAvgMiPerKwh) ||
            efficiencyDiffers(published.recentWindowMiPerKwh, candidate.recentWindowMiPerKwh) ||
            miPerPctDiffers(published.effectiveMilesPerPercent, candidate.effectiveMilesPerPercent)
    }

    fun updateAmbientWeather(snapshot: AmbientWeatherSnapshot?) {
        _ambientWeather.value = snapshot
        _ambientWeatherLiveData.setOrPost(snapshot)
    }

    fun applyActiveVehicleProfile(profile: VehicleProfile) {
        applyActiveVehicleProfileInternal(
            profile = profile,
            extraProfilesForEvCache = null
        )
    }

    private fun applyActiveVehicleProfileInternal(
        profile: VehicleProfile,
        extraProfilesForEvCache: Collection<VehicleProfile>?
    ) {
        val appearance = profile.toAvatarAppearance()
        val normalized = profile
            .withAvatarAppearance(appearance)
            .withEvConfig(profile.toEvConfig())
        var prevActive = _activeVehicleProfile.value
        var wasExplicit = false
        var profileChanged = false
        synchronized(evTelemetryLock) {
            prevActive = _activeVehicleProfile.value
            wasExplicit = hasExplicitActiveVehicleProfile
            profileChanged = prevActive.id != normalized.id
            _activeVehicleProfile.value = normalized
            hasExplicitActiveVehicleProfile = true
            if (profileChanged) {
                evTripStartBatteryPercent = null
                evTripStartDistanceMiles = 0.0
                evSessionAccumulatedMiles = 0.0
                evLastObservedTripMiles = 0.0
                evLastRecomputedSessionMiles = 0.0
                evLastBatteryPercent = null
                evSmoothedArrivalPercent = null
                evRecentEfficiencySamples = emptyList()
                evSmoothedRecentWindowMiPerKwh = null
                evRecentEfficiencySamplesVersion = 0L
                evLastEvaluatedRecentSamplesVersion = -1L
            }
            if (extraProfilesForEvCache != null) {
                recordProfileEvCachesLocked(extraProfilesForEvCache)
            }
            recordProfileEvCachesLocked(listOf(normalized))
            recomputeEvTelemetryLocked()
        }
        val skipPinsAndSettingsProjection = !profileChanged &&
            prevActive.clusterTelemetryMode == normalized.clusterTelemetryMode &&
            prevActive.toAvatarAppearance() == appearance
        if (!skipPinsAndSettingsProjection) {
            synchronized(parkedVehiclePinsLock) {
                publishActiveParkedVehiclePinLocked(normalized.id)
            }
        }
        if (normalized.homeGarageOrientationPrompted &&
            _homeGarageOrientationPromptVehicleId.value == normalized.id
        ) {
            _homeGarageOrientationPromptVehicleId.value = null
        }
        if (!skipPinsAndSettingsProjection ||
            (!wasExplicit && projectProfileAppearanceOntoSettings(_settings.value, normalized) != _settings.value)
        ) {
            applyInternalSettingsProjection { projectProfileAppearanceOntoSettings(it, normalized) }
        }
    }

    internal fun hasSameAlertDisplayTelemetry(a: UnidenAlert?, b: UnidenAlert?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return a.copy(timestampMs = b.timestampMs) == b
    }

    fun updateActiveRadarAlert(alert: UnidenAlert?) {
        if (!hasSameAlertDisplayTelemetry(_activeRadarAlert.value, alert)) {
            _activeRadarAlert.value = alert
            _activeRadarAlertLiveData.setOrPost(alert)
        }
        if (alert != null) {
            val resolvedHwReason = alert.hardwareMuteReason
                ?: com.example.uniden.UnidenPacketParser.decodeR8wField7MuteState(alert.hardwareMuteCode).second
            if (alert.isMuted && resolvedHwReason != null) {
                updateDetectorHardwareMuteReason(resolvedHwReason)
            } else if (!alert.isMuted && resolvedHwReason == null && !_r8Muted.value) {
                _detectorHardwareMuteReason.value = null
            }
            val hardwareCodeStillMuted = !(alert.band == RadarBand.LASER && alert.hardwareMuteCode == 6) &&
                RadarAdapterCoordinator.isHardwareReportedMutedCode(alert.hardwareMuteCode)
            if (alert.isMuted || !hardwareCodeStillMuted) {
                syncHardwareMuteState(alert.isMuted, nowMs = alert.timestampMs)
            }
            if (!alert.isGhostTail) {
                recordRecentR8Telemetry(alert, _currentSpeedMph.value)
            }
            if (alert.isInstantOnHit || alert.isGhostTail) {
                _activeInstantOn.value = true
            }
            updateBandDashboardForAlert(alert)
        } else {
            _activeAlertSuppressionReason.value = null
            _detectorHardwareMuteReason.value = null
            _activeInstantOn.value = false
            clearActiveBandDashboardSignals()
        }
    }

    /**
     * Synchronizes the `isMuted` bit on the currently displayed non-ghost radar alert without
     * re-entering [syncHardwareMuteState] or emitting outbound BLE commands.
     */
    internal fun syncActiveAlertMuteFlag(muted: Boolean) {
        val current = _activeRadarAlert.value ?: return
        if (current.isGhostTail || current.isMuted == muted) return
        val updated = current.copy(isMuted = muted)
        _activeRadarAlert.value = updated
        _activeRadarAlertLiveData.setOrPost(updated)
    }

    /**
     * Maps a reported [RadarBand] (and optional RF frequency in MHz or GHz) to the physical
     * dashboard meter band (`X`, `K`, `KA`, `LASER`, or `UNKNOWN`):
     * - `MRCD` and `GATSO` always map to `K`.
     * - `POP` maps to `KA` when its frequency falls inside the Ka police radar window
     *   (`KA_BAND_MIN_MHZ..KA_BAND_MAX_MHZ`), and to `K` for K-band or `null`/unknown frequencies.
     */
    fun resolveBandDashboardMeterBand(
        band: RadarBand,
        frequencyMhz: Int? = null,
        frequencyGhz: Double? = null
    ): RadarBand {
        return when (band) {
            RadarBand.MRCD, RadarBand.GATSO -> RadarBand.K
            RadarBand.POP -> {
                val resolvedMhz = frequencyMhz?.takeIf { it > 0 }
                    ?: frequencyGhz?.takeIf { it.isFinite() && it > 0.0 }?.let {
                        kotlin.math.round(it * 1_000.0).toInt()
                    }
                if (resolvedMhz != null && resolvedMhz in KA_BAND_MIN_MHZ..KA_BAND_MAX_MHZ) {
                    RadarBand.KA
                } else {
                    RadarBand.K
                }
            }
            else -> band
        }
    }

    internal fun computeNextBandDashboardState(
        current: RadarBandDashboardState,
        alert: UnidenAlert,
        nowMs: Long = alert.timestampMs,
        r8Muted: Boolean = false,
        activeBogeyCount: Int = 0
    ): RadarBandDashboardState {
        val staleWindowMs = 4_500L
        fun decayIfStale(snap: BandIntensitySnapshot): BandIntensitySnapshot {
            return if (snap.isActive && (nowMs - snap.updatedAtMs) > staleWindowMs) {
                snap.copy(signalBars = 0, isActive = false)
            } else {
                snap
            }
        }

        val normalizedBand = resolveBandDashboardMeterBand(
            band = alert.band,
            frequencyMhz = alert.frequencyMhz,
            frequencyGhz = alert.frequencyGhz
        )

        fun updateSnap(existing: BandIntensitySnapshot): BandIntensitySnapshot {
            val clampedBars = alert.signalBars.coerceIn(1, alert.maxBars.coerceAtLeast(1))
            return if (existing.band == normalizedBand) {
                existing.copy(
                    signalBars = clampedBars,
                    maxBars = alert.maxBars,
                    peakBars = maxOf(existing.peakBars, clampedBars),
                    frequencyGhz = alert.frequencyGhz ?: existing.frequencyGhz,
                    direction = alert.direction,
                    isMuted = alert.isMuted || r8Muted,
                    isActive = true,
                    updatedAtMs = nowMs
                )
            } else {
                decayIfStale(existing)
            }
        }

        val nextX = updateSnap(current.xBand)
        val nextK = updateSnap(current.kBand)
        val nextKa = updateSnap(current.kaBand)
        val laserNow = alert.band == RadarBand.LASER
        val activeCount = listOf(nextX.isActive, nextK.isActive, nextKa.isActive, laserNow).count { it }
        return RadarBandDashboardState(
            xBand = nextX,
            kBand = nextK,
            kaBand = nextKa,
            laserActive = laserNow,
            laserDirection = if (laserNow) alert.direction else current.laserDirection,
            bogeyCount = maxOf(activeBogeyCount, activeCount),
            updatedAtMs = nowMs
        )
    }

    internal fun shouldPublishBandDashboard(
        published: RadarBandDashboardState,
        next: RadarBandDashboardState,
        lastPublishedAtMs: Long,
        nowMs: Long,
        heartbeatIntervalMs: Long = 1_000L
    ): Boolean =
        !published.hasSameDisplayMeterAs(next) ||
            kotlin.math.abs(nowMs - lastPublishedAtMs) >= heartbeatIntervalMs

    private fun updateBandDashboardForAlert(alert: UnidenAlert, nowMs: Long = alert.timestampMs) {
        synchronized(bandDashboardLock) {
            val next = computeNextBandDashboardState(
                current = bandDashboardRecord,
                alert = alert,
                nowMs = nowMs,
                r8Muted = _r8Muted.value,
                activeBogeyCount = _activeBogeyCount.value
            )
            bandDashboardRecord = next
            val published = _bandDashboardState.value
            if (shouldPublishBandDashboard(
                    published = published,
                    next = next,
                    lastPublishedAtMs = lastBandDashboardPublishedAtMs,
                    nowMs = nowMs
                )
            ) {
                lastBandDashboardPublishedAtMs = nowMs
                _bandDashboardState.value = next
                _bandDashboardStateLiveData.setOrPost(next)
            }
        }
    }

    private fun clearActiveBandDashboardSignals() {
        synchronized(bandDashboardLock) {
            val current = bandDashboardRecord
            val published = _bandDashboardState.value
            if (!current.hasAnyActiveBand &&
                !published.hasAnyActiveBand &&
                current.bogeyCount == 0 &&
                published.bogeyCount == 0
            ) {
                return
            }
            val nowMs = System.currentTimeMillis()
            val cleared = current.copy(
                xBand = current.xBand.copy(signalBars = 0, isActive = false),
                kBand = current.kBand.copy(signalBars = 0, isActive = false),
                kaBand = current.kaBand.copy(signalBars = 0, isActive = false),
                laserActive = false,
                bogeyCount = 0,
                updatedAtMs = nowMs
            )
            bandDashboardRecord = cleared
            lastBandDashboardPublishedAtMs = nowMs
            _bandDashboardState.value = cleared
            _bandDashboardStateLiveData.setOrPost(cleared)
        }
    }

    fun resetBandDashboardState() {
        synchronized(bandDashboardLock) {
            val reset = RadarBandDashboardState()
            bandDashboardRecord = reset
            lastBandDashboardPublishedAtMs = 0L
            _bandDashboardState.value = reset
            _bandDashboardStateLiveData.setOrPost(reset)
        }
    }

    fun updateDetectorGpsPois(pois: List<DetectorGpsPoi>) {
        if (_detectorGpsPois.value == pois) return
        _detectorGpsPois.value = pois
        _detectorGpsPoisLiveData.setOrPost(pois)
        publishMergedTrafficCameras()
    }

    fun updateDetectorHardwareMuteReason(reason: RadarMuteReason?) {
        if (reason == null && RadarAdapterCoordinator.getPostMuteTxHoldoverExpectedMuted() == true) {
            return
        }
        if (_detectorHardwareMuteReason.value == reason) return
        _detectorHardwareMuteReason.value = reason
        val currentReason = _activeAlertSuppressionReason.value
        if (reason != null &&
            (_r8Muted.value || _activeRadarAlert.value?.isMuted == true) &&
            (currentReason.isNullOrBlank() || currentReason.equals("Detector Muted", ignoreCase = true))
        ) {
            _activeAlertSuppressionReason.value = formatDetectorHardwareMuteLabel(reason)
        }
    }

    fun updateDetectorGpsLocked(locked: Boolean?) {
        if (_detectorGpsLocked.value == locked) return
        _detectorGpsLocked.value = locked
    }

    fun updateLaserJammerState(state: LaserJammerState) {
        when (state) {
            LaserJammerState.RECEIVE_ONLY -> laserJammerReceiveOnlyLatched = true
            LaserJammerState.NONE,
            LaserJammerState.JAMMING -> laserJammerReceiveOnlyLatched = false
            LaserJammerState.DISARMED -> Unit
        }
        if (_laserJammerState.value == state) return
        _laserJammerState.value = state
        _laserJammerStateLiveData.setOrPost(state)
    }

    internal fun isLaserJammerReceiveOnlyLatched(): Boolean =
        laserJammerReceiveOnlyLatched || _laserJammerState.value == LaserJammerState.RECEIVE_ONLY

    /**
     * Clears transient per-alert `JAMMING` / `DISARMED` laser jammer states when a laser encounter
     * ends, while preserving `RECEIVE_ONLY` if the hardware was placed in Receive-Only mode.
     */
    internal fun clearTransientLaserJammerState() {
        val next = if (laserJammerReceiveOnlyLatched || _laserJammerState.value == LaserJammerState.RECEIVE_ONLY) {
            LaserJammerState.RECEIVE_ONLY
        } else {
            LaserJammerState.NONE
        }
        if (_laserJammerState.value != next) {
            _laserJammerState.value = next
            _laserJammerStateLiveData.setOrPost(next)
        }
    }

    private fun resetLaserJammerStateForDisconnect() {
        laserJammerReceiveOnlyLatched = false
        if (_laserJammerState.value != LaserJammerState.NONE) {
            _laserJammerState.value = LaserJammerState.NONE
            _laserJammerStateLiveData.setOrPost(LaserJammerState.NONE)
        }
    }

    private fun formatDetectorHardwareMuteLabel(reason: RadarMuteReason): String = when (reason) {
        RadarMuteReason.LOCKOUT -> "Detector Lockout"
        RadarMuteReason.AUTO_MUTE -> "Detector Auto-Mute"
        RadarMuteReason.LOW_SPEED -> "Detector Low Speed (Quiet Ride)"
        RadarMuteReason.DETECTOR_MUTED -> "Detector Muted"
        else -> reason.badgeLabel
    }

    fun recordLivePhoneGnssFix(
        location: Location,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (location.provider == com.example.service.TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING ||
            location.provider == com.example.service.SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY
        ) {
            return
        }
        val accuracy = if (location.hasAccuracy()) location.accuracy else 12f
        if (accuracy.isFinite() &&
            accuracy > 0f &&
            accuracy <= com.example.service.GpsSignalLossMonitor.DEGRADED_ACCURACY_METERS
        ) {
            lastLivePhoneGnssFixAtMs = nowMs
            lastLivePhoneGnssAccuracyMeters = accuracy
        }
    }

    fun hasLivePhoneGnssFix(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = com.example.service.GpsSignalLossMonitor.GPS_LOSS_TIMEOUT_MS,
        maxAccuracyMeters: Float = com.example.service.GpsSignalLossMonitor.DEGRADED_ACCURACY_METERS
    ): Boolean {
        val fixAt = lastLivePhoneGnssFixAtMs
        val acc = lastLivePhoneGnssAccuracyMeters
        return fixAt > 0L &&
            (nowMs - fixAt) in 0L until maxAgeMs &&
            acc.isFinite() &&
            acc > 0f &&
            acc <= maxAccuracyMeters
    }

    fun updateRfIntelligence(bogeys: Int, instantOn: Boolean, suppressionReason: String?) {
        _activeBogeyCount.value = bogeys
        _activeInstantOn.value = instantOn
        val hwReason = _detectorHardwareMuteReason.value
        val effectiveSuppressionReason = if (
            hwReason != null &&
            (_r8Muted.value || _activeRadarAlert.value?.isMuted == true) &&
            (suppressionReason == null || suppressionReason.equals("Detector Muted", ignoreCase = true))
        ) {
            formatDetectorHardwareMuteLabel(hwReason)
        } else {
            suppressionReason
        }
        _activeAlertSuppressionReason.value = effectiveSuppressionReason
        synchronized(bandDashboardLock) {
            bandDashboardRecord = bandDashboardRecord.copy(bogeyCount = bogeys)
            if (bogeys != _bandDashboardState.value.bogeyCount) {
                val updated = bandDashboardRecord
                _bandDashboardState.value = updated
                _bandDashboardStateLiveData.setOrPost(updated)
            }
        }
    }

    @Synchronized
    fun upsertTrackedBogey(
        bogey: TrackedBogey,
        nowMs: Long = bogey.lastSeenMs,
        ttlMs: Long = 6_000L
    ) {
        val cutoff = nowMs - ttlMs
        val resolvedBand = resolveBandForFrequencyGhz(bogey.band, bogey.frequencyGhz)
        val normalizedBogey = if (resolvedBand != bogey.band) {
            bogey.copy(band = resolvedBand, lastSeenMs = nowMs)
        } else {
            bogey.copy(lastSeenMs = nowMs)
        }
        val byKey = LinkedHashMap<String, TrackedBogey>()
        for (existing in _activeTrackedBogeys.value) {
            if (existing.lastSeenMs >= cutoff) {
                val updatedExisting = if (normalizedBogey.isPriority && existing.key != normalizedBogey.key && existing.isPriority) {
                    existing.copy(isPriority = false)
                } else {
                    existing
                }
                byKey[updatedExisting.key] = updatedExisting
            }
        }
        byKey[normalizedBogey.key] = normalizedBogey
        _activeTrackedBogeys.value = byKey.values
            .sortedWith(
                compareBy<TrackedBogey> { it.status.sortPriority }
                    .thenByDescending { it.isPriority }
                    .thenByDescending { trackedBogeyBandPriority(it.band) }
                    .thenByDescending { it.signalBars }
                    .thenByDescending { it.lastSeenMs }
            )
            .take(8)
    }

    private fun trackedBogeyBandPriority(band: RadarBand): Int = when (band) {
        RadarBand.LASER -> 6
        RadarBand.KA -> 5
        RadarBand.POP -> 4
        RadarBand.MRCD, RadarBand.GATSO -> 3
        RadarBand.K -> 2
        RadarBand.X -> 1
        RadarBand.UNKNOWN -> 0
    }

    @Synchronized
    fun reconcileTrackedBogeysForCompleteFrame(
        presentKeys: Set<String>,
        preserveGhostTailKey: String? = null
    ) {
        val current = _activeTrackedBogeys.value
        if (current.isEmpty()) return
        val remaining = current.filter { bogey ->
            bogey.key in presentKeys || (preserveGhostTailKey != null && bogey.key == preserveGhostTailKey)
        }
        if (remaining.size != current.size) {
            _activeTrackedBogeys.value = remaining
        }
    }

    @Synchronized
    fun pruneTrackedBogeys(
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = 6_000L
    ) {
        val current = _activeTrackedBogeys.value
        if (current.isEmpty()) return
        val cutoff = nowMs - ttlMs
        val remaining = current.filter { it.lastSeenMs >= cutoff }
        if (remaining.size != current.size) {
            _activeTrackedBogeys.value = remaining
        }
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
        val safeDuration = durationMs.coerceIn(1_000L, MAX_MUTE_DURATION_MS)
        val deadline = nowMs + safeDuration
        _instantMuteUntilMs.value = deadline
        _instantMuteUntilMsLiveData.setOrPost(deadline)
        dispatch(RadarCommand.SilenceAudio)
        val connState = _unidenConnectionState.value
        val caps = _activeDetectorCapabilities.value
        val alreadyHardwareMuted = RadarAdapterCoordinator.isHardwareDetectorMuted()
        if (connState is UnidenConnectionState.Connected &&
            caps.supportsRemoteMute &&
            !alreadyHardwareMuted
        ) {
            RadarAdapterCoordinator.openPostMuteTxSilenceHoldoverIfAlertActive(expectedMuted = true, nowMs = nowMs)
            dispatch(RadarCommand.MuteR8(targetMuted = true))
        }
        appendLog("MUTE", "Instant Mute engaged for ${safeDuration / 1000L}s (max 30s)")
        return deadline
    }

    /**
     * Quick hands-free bogey/alert mute hook (Voice / App Shortcut / Volume-key quick mute).
     * Immediately engages the 30s timed mute deadline (causing TopRightAlertHudView to render
     * "MUTED 30s"), silences active app alert audio, and dispatches BLE [DetectorCommand.Mute]
     * whenever a detector supporting remote mute is connected with an active alert/bogey and is
     * not already hardware-muted.
     */
    fun activateQuickBogeyMute(
        durationMs: Long = MAX_MUTE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val safeDuration = durationMs.coerceIn(1_000L, MAX_MUTE_DURATION_MS)
        val deadline = nowMs + safeDuration
        _instantMuteUntilMs.value = deadline
        _instantMuteUntilMsLiveData.setOrPost(deadline)
        dispatch(RadarCommand.SilenceAudio)

        val connState = _unidenConnectionState.value
        val caps = _activeDetectorCapabilities.value
        val activeAlert = _activeRadarAlert.value
        val hasActiveSignal = activeAlert != null ||
            _activeTrackedBogeys.value.isNotEmpty() ||
            _activeNormalizedBogeys.value.isNotEmpty()
        val alreadyHardwareMuted = RadarAdapterCoordinator.isHardwareDetectorMuted()
        if (connState is UnidenConnectionState.Connected &&
            caps.supportsRemoteMute &&
            hasActiveSignal &&
            !alreadyHardwareMuted
        ) {
            RadarAdapterCoordinator.openPostMuteTxSilenceHoldoverIfAlertActive(expectedMuted = true, nowMs = nowMs)
            dispatch(RadarCommand.SendDetectorCommand(DetectorCommand.Mute))
        }

        appendLog("MUTE", "Quick bogey mute engaged for ${safeDuration / 1000L}s (MUTED ${safeDuration / 1000L}s)")
        return deadline
    }

    /**
     * Atomically clears ALL internal mute flags (`isInstantMuteActive`, `manualMute`,
     * `autoMuteHold`, per-alert tap mutes, manual suppression reason, `r8Muted`,
     * `unifiedHudMuted`) and dispatches BLE [DetectorCommand.Unmute] with a hardware
     * telemetry unmute grace window.
     */
    fun unmuteAllAndSyncHardware(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback =
        RadarAdapterCoordinator.unmuteAllAndSyncHardware(nowMs)

    /**
     * Immediately clears active timed instant mute, manual mute latch, per-alert mute windows,
     * and dispatches BLE [DetectorCommand.Unmute] if a remote-mute capable detector is muted.
     */
    fun unmuteFromQuickHook(nowMs: Long = System.currentTimeMillis()) {
        RadarAdapterCoordinator.unmuteAllAndSyncHardware(nowMs)
        appendLog("MUTE", "Alerts unmuted via hands-free hook")
    }

    /**
     * Returns true when an unmuted, non-junked, non-suppressed radar alert is currently active
     * and audio alerts are enabled (used to safely gate optional volume-key quick mute).
     */
    fun isUnmutedRadarAlertActiveNow(nowMs: Long = System.currentTimeMillis()): Boolean {
        val alert = _activeRadarAlert.value ?: return false
        if (alert.isJunked || alert.isMuted) return false
        if (isInstantMuteActive(nowMs) || isManualMuteActive(nowMs) || isAlertMuted(alert.id, nowMs)) {
            return false
        }
        if (isGpsLossRadarMuteActive() || _activeStandaloneLockoutCue.value != null) {
            return false
        }
        val currentSettings = _settings.value
        if (com.example.audio.AlertAudioManager.shouldMuteAllAudioForSpeedLimit(
                settings = currentSettings,
                currentSpeedMph = _currentSpeedMph.value,
                speedLimitMph = _speedLimitMph.value
            )
        ) {
            return false
        }
        val suppressedByBand = (currentSettings.silentXBandAlerts && alert.band == RadarBand.X) ||
            (currentSettings.silentKBandAlerts && alert.band == RadarBand.K)
        if (suppressedByBand || !_activeAlertSuppressionReason.value.isNullOrBlank()) {
            return false
        }
        return currentSettings.alertTonesEnabled || currentSettings.ttsEnabled
    }

    fun cancelInstantMute() {
        val prev = _instantMuteUntilMs.getAndUpdate { null }
        if (prev != null) {
            _instantMuteUntilMsLiveData.setOrPost(null)
            appendLog("MUTE", "Instant Mute ended — radar audio restored")
        }
    }

    fun clearAutoMuteHold() {
        _autoMuteHoldUntilMs.value = null
    }

    fun clearMutedAlertDeadlines() {
        if (_mutedAlertDeadlines.value.isNotEmpty()) {
            _mutedAlertDeadlines.value = emptyMap()
        }
    }

    fun isManualAlertSuppressionReason(reason: String?): Boolean {
        val norm = reason?.trim()?.lowercase() ?: return false
        if (norm.isEmpty()) return false
        return norm.contains("manual") ||
            norm.contains("instant") ||
            norm.contains("tap") ||
            norm.contains("user") ||
            norm.contains("hud")
    }

    fun clearManualAlertSuppressionReason() {
        val current = _activeAlertSuppressionReason.value
        if (!current.isNullOrBlank()) {
            // Clear manual/instant/user/tap mute suppression reasons (never leave stale manual mute text)
            val norm = current.trim().lowercase()
            if (isManualAlertSuppressionReason(current) ||
                (norm.contains("mute") && !norm.contains("auto-mute") && !norm.contains("lockout") && !norm.contains("gps"))
            ) {
                _activeAlertSuppressionReason.value = null
            }
        }
    }

    /**
     * Clears all alert-scoped mute/suppression states (`<= LIMIT`, `LOCKOUT`, `AUTO-MUTE`,
     * `LOW SPEED`, `LOW BAR`, `BSM`, `DETECTOR`, tracked bogeys, bogey count) when all active
     * bogeys expire, while strictly preserving any explicit manual user mute (`30s` / manual toggle).
     */
    fun clearAlertScopedMuteAndSuppressionStates(nowMs: Long = System.currentTimeMillis()) {
        _autoMuteHoldUntilMs.value = null
        _activeAlertSuppressionReason.value = null
        _detectorHardwareMuteReason.value = null
        _latchedMuteReason.value = if (isGpsLossRadarMuteActive()) RadarMuteReason.GPS_LOSS else null
        _activeBogeyCount.value = 0
        _activeInstantOn.value = false
        clearMutedAlertDeadlines()
        RadarAdapterCoordinator.clearTransientHardwareMuteState()
        if (_activeTrackedBogeys.value.isNotEmpty()) {
            _activeTrackedBogeys.value = emptyList()
        }
        if (_activeNormalizedBogeys.value.isNotEmpty()) {
            _activeNormalizedBogeys.value = emptyList()
            _activeNormalizedBogeysLiveData.setOrPost(emptyList())
        }
        val explicitManualMuteActive = RadarAdapterCoordinator.isManualMuteLatched() ||
            isInstantMuteActive(nowMs) ||
            (_manualMuteUntilMs.value?.let { nowMs < it } == true)
        if (!explicitManualMuteActive && _r8Muted.value) {
            updateR8MutedValue(false)
            syncConnectedMuteFlag(false)
        }
        clearTransientLaserJammerState()
    }

    /**
     * Returns true when ANY unified, manual, instant, auto-mute hold, active per-alert mute,
     * manual suppression reason, or connected detector mute is currently active.
     */
    fun isUnifiedHudMuted(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (_r8Muted.value) return true
        if (isManualMuteActive(nowMs)) return true
        if (isInstantMuteActive(nowMs)) return true
        if (isAutoMuteHoldActive(nowMs)) return true
        if (_mutedAlertDeadlines.value.values.any { it > nowMs }) return true
        if (isManualAlertSuppressionReason(_activeAlertSuppressionReason.value)) return true
        val conn = _unidenConnectionState.value
        if (conn is UnidenConnectionState.Connected && conn.isMuted) return true
        return false
    }

    fun isInstantMuteActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val deadline = _instantMuteUntilMs.value ?: return false
        return if (nowMs < deadline) {
            true
        } else {
            if (_instantMuteUntilMs.compareAndSet(deadline, null)) {
                _instantMuteUntilMsLiveData.setOrPost(null)
            }
            false
        }
    }

    fun remainingInstantMuteSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        val deadline = _instantMuteUntilMs.value ?: return 0
        val remainingMs = deadline - nowMs
        if (remainingMs <= 0L) {
            if (_instantMuteUntilMs.compareAndSet(deadline, null)) {
                _instantMuteUntilMsLiveData.setOrPost(null)
            }
            return 0
        }
        return ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    fun startAutoMuteHold(
        durationMs: Long = MAX_MUTE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val clamped = durationMs.coerceIn(1_000L, MAX_MUTE_DURATION_MS)
        val deadline = nowMs + clamped
        _autoMuteHoldUntilMs.value = deadline
        return deadline
    }

    fun isAutoMuteHoldActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val deadline = _autoMuteHoldUntilMs.value ?: return false
        return if (nowMs < deadline) {
            true
        } else {
            _autoMuteHoldUntilMs.compareAndSet(deadline, null)
            false
        }
    }

    fun muteAlertOnTap(
        alertId: String,
        isRadar: Boolean,
        durationMs: Long = MAX_MUTE_DURATION_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val clamped = durationMs.coerceIn(1_000L, MAX_MUTE_DURATION_MS)
        val deadline = nowMs + clamped
        _mutedAlertDeadlines.update { current ->
            val pruned = current.filterValues { it > nowMs }
            pruned + (alertId to deadline)
        }
        dispatch(RadarCommand.SilenceAudio)
        if (isRadar) {
            activateInstantMute(durationMs = clamped, nowMs = nowMs)
        } else {
            appendLog("MUTE", "Muted road alert for ${clamped / 1000L}s (tap-to-mute)")
        }
        return deadline
    }

    fun isAlertMuted(alertId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val deadline = _mutedAlertDeadlines.value[alertId] ?: return false
        return if (nowMs < deadline) {
            true
        } else {
            _mutedAlertDeadlines.update { it - alertId }
            false
        }
    }

    fun remainingAlertMuteSeconds(alertId: String, nowMs: Long = System.currentTimeMillis()): Int {
        val deadline = _mutedAlertDeadlines.value[alertId] ?: return 0
        val rem = deadline - nowMs
        if (rem <= 0L) {
            _mutedAlertDeadlines.update { it - alertId }
            return 0
        }
        return ((rem + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    fun isManualMuteActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!_r8Muted.value) return false
        val deadline = _manualMuteUntilMs.value
        if (deadline != null && nowMs >= deadline) {
            expireManualMute(nowMs)
            return false
        }
        return _r8Muted.value
    }

    fun remainingManualMuteSeconds(nowMs: Long = System.currentTimeMillis()): Int {
        if (!_r8Muted.value) return 0
        val deadline = _manualMuteUntilMs.value ?: return 0
        val rem = deadline - nowMs
        if (rem <= 0L) {
            expireManualMute(nowMs)
            return 0
        }
        return ((rem + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    enum class TimedMuteExpiryDispatchAction {
        NONE,
        SUPPRESSED_BY_CALLER,
        DISPATCH_COORDINATOR_EVALUATION,
        FALLBACK_DIRECT_UNMUTE
    }

    /**
     * Pure-JVM decision helper for timed-mute expiry routing:
     * - Returns [TimedMuteExpiryDispatchAction.SUPPRESSED_BY_CALLER] when called with
     *   `dispatchFallbackUnmute = false` (e.g., from `UnidenTelemetryCoordinator.handleTimedMuteExpired`).
     * - Returns [TimedMuteExpiryDispatchAction.DISPATCH_COORDINATOR_EVALUATION] when the foreground
     *   service command collector is attached so mute-reason policy (Garage Mute, lockouts, speed
     *   quiet) is evaluated before emitting hardware unmute.
     * - Returns [TimedMuteExpiryDispatchAction.FALLBACK_DIRECT_UNMUTE] only when detached.
     */
    fun resolveTimedMuteExpiryDispatchAction(
        anyTimedMuteExpired: Boolean,
        hasLiveNonGhostAlert: Boolean,
        stillIndividuallyMuted: Boolean,
        dispatchFallbackUnmute: Boolean,
        serviceCollectorAttached: Boolean
    ): TimedMuteExpiryDispatchAction {
        if (!anyTimedMuteExpired || !hasLiveNonGhostAlert || stillIndividuallyMuted) {
            return TimedMuteExpiryDispatchAction.NONE
        }
        if (!dispatchFallbackUnmute) {
            return TimedMuteExpiryDispatchAction.SUPPRESSED_BY_CALLER
        }
        return if (serviceCollectorAttached) {
            TimedMuteExpiryDispatchAction.DISPATCH_COORDINATOR_EVALUATION
        } else {
            TimedMuteExpiryDispatchAction.FALLBACK_DIRECT_UNMUTE
        }
    }

    fun enforceMuteExpirations(
        nowMs: Long = System.currentTimeMillis(),
        dispatchFallbackUnmute: Boolean = true
    ): Boolean {
        val instantDeadline = _instantMuteUntilMs.value
        val instantExpired = instantDeadline != null && nowMs >= instantDeadline &&
            _instantMuteUntilMs.compareAndSet(instantDeadline, null)
        if (instantExpired) {
            _instantMuteUntilMsLiveData.setOrPost(null)
            appendLog("MUTE", "Instant Mute ended — radar audio restored")
        }
        isAutoMuteHoldActive(nowMs)
        val manualDeadline = _manualMuteUntilMs.value
        var manualExpired = false
        if (manualDeadline != null && nowMs >= manualDeadline) {
            expireManualMute(nowMs)
            manualExpired = true
        }
        val activeAlert = _activeRadarAlert.value
        val activeMap = _mutedAlertDeadlines.value
        var activeTapExpired = false
        if (activeMap.values.any { it <= nowMs }) {
            if (activeAlert != null) {
                val tapDeadline = activeMap[activeAlert.id]
                if (tapDeadline != null && tapDeadline <= nowMs) {
                    activeTapExpired = true
                }
            }
            _mutedAlertDeadlines.update { current -> current.filterValues { it > nowMs } }
        }
        val anyTimedMuteExpired = instantExpired || manualExpired || activeTapExpired
        val hasLiveNonGhostAlert = activeAlert != null && !activeAlert.isGhostTail
        val stillIndividuallyMuted = activeAlert != null && (
            isInstantMuteActive(nowMs) ||
                isManualMuteActive(nowMs) ||
                isAlertMuted(activeAlert.id, nowMs)
            )
        val action = resolveTimedMuteExpiryDispatchAction(
            anyTimedMuteExpired = anyTimedMuteExpired,
            hasLiveNonGhostAlert = hasLiveNonGhostAlert,
            stillIndividuallyMuted = stillIndividuallyMuted,
            dispatchFallbackUnmute = dispatchFallbackUnmute,
            serviceCollectorAttached = _serviceRunning.value && commandCollectorAttached
        )
        return when (action) {
            TimedMuteExpiryDispatchAction.NONE -> false
            TimedMuteExpiryDispatchAction.SUPPRESSED_BY_CALLER -> true
            TimedMuteExpiryDispatchAction.DISPATCH_COORDINATOR_EVALUATION -> {
                dispatch(RadarCommand.EvaluateTimedMuteExpiry(nowMs))
                true
            }
            TimedMuteExpiryDispatchAction.FALLBACK_DIRECT_UNMUTE -> {
                val alert = activeAlert ?: return false
                val heldByGarageMute = com.example.service.GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    state = _gpsLossMuteState.value,
                    band = alert.band,
                    settings = _settings.value
                )
                if (!heldByGarageMute) {
                    clearManualAlertSuppressionReason()
                    val conn = _unidenConnectionState.value
                    val caps = _activeDetectorCapabilities.value
                    if (conn is UnidenConnectionState.Connected && caps.supportsRemoteMute) {
                        RadarAdapterCoordinator.openUnmuteHardwareGraceWindow(nowMs)
                        RadarAdapterCoordinator.openPostMuteTxSilenceHoldoverIfAlertActive(expectedMuted = false, nowMs = nowMs)
                        dispatch(RadarCommand.SendDetectorCommand(DetectorCommand.Unmute))
                    }
                }
                true
            }
        }
    }

    private fun expireManualMute(nowMs: Long) {
        _manualMuteUntilMs.value = null
        RadarAdapterCoordinator.clearManualMuteLatch()
        val activeAlert = _activeRadarAlert.value
        val heldByGarageMute = if (activeAlert != null) {
            com.example.service.GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                state = _gpsLossMuteState.value,
                band = activeAlert.band,
                settings = _settings.value
            )
        } else {
            _gpsLossMuteState.value.isMutedForGpsLoss
        }
        if (_r8Muted.value && !heldByGarageMute) {
            updateR8MutedValue(false)
            syncConnectedMuteFlag(false)
            appendLog("MUTE", "30s mute window elapsed — audio restored")
        }
    }

    fun updateAircraftTargets(targets: List<AircraftTarget>) {
        _aircraftTargets.value = targets
    }

    fun updateUpcomingHotspotWarning(warning: Pair<HeatMapCluster, Double>?) {
        val nextAlert = warning?.let { (cluster, distMi) ->
            UpcomingHotspotAlert(cluster = cluster, distanceMeters = distMi * 1609.344)
        }
        val prev = _activeHotspotAlert.value
        if (prev?.cluster == nextAlert?.cluster && prev?.distanceFeet == nextAlert?.distanceFeet) {
            if (warning == null && _upcomingHotspotWarning.value != null) {
                _upcomingHotspotWarning.value = null
            }
            return
        }
        _upcomingHotspotWarning.value = warning
        _activeHotspotAlert.value = nextAlert
        _activeHotspotAlertLiveData.setOrPost(nextAlert)
    }

    fun updateActiveHotspotAlert(alert: UpcomingHotspotAlert?) {
        val prev = _activeHotspotAlert.value
        if (prev?.cluster == alert?.cluster && prev?.distanceFeet == alert?.distanceFeet) {
            if (alert == null && _upcomingHotspotWarning.value != null) {
                _upcomingHotspotWarning.value = null
            }
            return
        }
        _activeHotspotAlert.value = alert
        _activeHotspotAlertLiveData.setOrPost(alert)
        val pair = alert?.let { it.cluster to it.distanceMiles }
        if (_upcomingHotspotWarning.value != pair) {
            _upcomingHotspotWarning.value = pair
        }
    }

    fun setTaggingEncounters(tagging: Boolean) {
        _isTaggingEncounters.value = tagging
    }

    fun requestLockoutActiveAlert() {
        dispatch(RadarCommand.LockoutActiveAlert)
    }

    fun requestAiTagEncounters() {
        dispatch(RadarCommand.AiTagEncounters)
    }

    fun requestRefreshAircraft() {
        dispatch(RadarCommand.RefreshAircraft)
    }

    fun requestRefreshFavoriteEtas(force: Boolean = false) {
        dispatch(RadarCommand.RefreshFavoriteEtas(force))
    }

    fun submitCrowdVote(alertId: String, vote: CrowdVoteType) {
        when (vote) {
            CrowdVoteType.NOT_THERE -> {
                val knownAlert = findKnownSabreAlertById(alertId)
                synchronized(dismissedSabreLock) {
                    _dismissedSabreIds.update { it + alertId }
                    val sig = knownAlert?.let { sabreAlertSpatialSignature(it) }
                    if (sig != null) {
                        dismissedSignatureByAlertId[alertId] = sig
                        _dismissedSabreSignatures.update { it + sig }
                    }
                }
                _filteredSabreAlerts.update { list -> list.filterNot { it.id == alertId } }
                _filteredSabreAlertsLiveData.setOrPost(_filteredSabreAlerts.value)
            }
            CrowdVoteType.CONFIRM -> {
                _confirmedSabreDelta.update { map -> map + (alertId to ((map[alertId] ?: 0) + 1)) }
                _filteredSabreAlerts.update { list ->
                    list.map { if (it.id == alertId) it.copy(confidenceThumbs = it.confidenceThumbs + 1) else it }
                }
                _filteredSabreAlertsLiveData.setOrPost(_filteredSabreAlerts.value)
            }
        }
        dispatch(RadarCommand.CrowdVote(alertId, vote))
        appendLog("SABRE VOTE", "${vote.label} recorded for alert $alertId")
    }

    fun reportCrowdTrap(type: SabreAlertType) {
        dispatch(RadarCommand.ReportTrap(type))
    }

    fun addDriverReportedAlert(alert: RoadAlert) {
        val carPoint = _currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
        val syncedAlert = ActiveThreatResolver.synchronizeAlertDistance(alert, carPoint)
        _driverReportedAlerts.update { current -> (listOf(syncedAlert) + current).take(20) }
        _rawSabreAlerts.update { current ->
            ActiveThreatResolver.synchronizeAlerts(listOf(syncedAlert) + current, carPoint)
        }
        _filteredSabreAlerts.update { current ->
            ActiveThreatResolver.synchronizeAlerts(listOf(syncedAlert) + current, carPoint)
        }
        _filteredSabreAlertsLiveData.setOrPost(_filteredSabreAlerts.value)
    }

    @Synchronized
    fun recordRecentR8Telemetry(
        alert: UnidenAlert,
        speedMph: Double,
        nowMs: Long = alert.timestampMs
    ) {
        if (alert.isJunked) return
        val cutoffMs = nowMs - 600_000L
        val pruned = _recentR8Telemetry.value.filter { it.recordedAtMs >= cutoffMs }.toMutableList()
        val last = pruned.lastOrNull()
        val lastFreqMhz = last?.alert?.let { it.frequencyMhz ?: Bogey.normalizeGhzToMhz(it.frequencyGhz) }
        val currFreqMhz = alert.frequencyMhz ?: Bogey.normalizeGhzToMhz(alert.frequencyGhz)
        val isSameBurst = last != null &&
            last.alert.band == alert.band &&
            last.alert.direction == alert.direction &&
            com.example.uniden.RadarSignalIntelligence.frequenciesMatchMhz(lastFreqMhz, currFreqMhz, 5) &&
            (nowMs - last.recordedAtMs) <= 3_000L

        if (isSameBurst) {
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
        _r8ThreatSummaryLiveData.setOrPost(status)
    }

    fun recordTomTomApiResult(
        httpCode: Int? = null,
        latencyMs: Long? = null,
        missingKey: Boolean = false,
        networkError: Boolean = false,
        endpoint: String = "",
        nowMs: Long = System.currentTimeMillis(),
        isPrimaryEndpoint: Boolean = true
    ) {
        if (!isPrimaryEndpoint && (httpCode == 401 || httpCode == 403)) {
            // Secondary/optional endpoint entitlement error (e.g. Matrix v2 / Traffic v5) must
            // not poison global primary TomTom health when base tiles & routing are healthy.
            return
        }
        val status = when {
            missingKey || httpCode == 401 || httpCode == 403 -> TomTomHealthStatus.KEY_ERROR
            httpCode == 429 -> TomTomHealthStatus.RATE_LIMIT
            networkError || (httpCode != null && httpCode !in 200..299) -> TomTomHealthStatus.NETWORK_ERROR
            else -> TomTomHealthStatus.OK
        }
        _tomTomApiHealth.value = TomTomApiHealthState(
            status = status,
            lastHttpCode = httpCode,
            lastLatencyMs = latencyMs?.coerceAtLeast(0L),
            lastUpdatedAtMs = nowMs,
            lastEndpoint = endpoint
        )
    }

    /**
     * Emits a lightweight revision increment whenever the TomTom API key is saved, updated, or
     * cleared so active Phone and Android Auto map surfaces refresh live without clearing any
     * cached tiles or requiring an app restart.
     */
    fun bumpTomTomKeyRevision(): Long {
        val next = _tomTomKeyRevision.value + 1L
        _tomTomKeyRevision.value = next
        if (_tomTomApiHealth.value.status == TomTomHealthStatus.KEY_ERROR) {
            _tomTomApiHealth.value = TomTomApiHealthState(
                status = TomTomHealthStatus.UNCHECKED,
                lastUpdatedAtMs = System.currentTimeMillis()
            )
        }
        return next
    }

    fun recordAiTriageAnalyzing(analyzing: Boolean) {
        _aiTriageHealth.update { current ->
            current.copy(isAnalyzing = analyzing)
        }
    }

    fun recordAiTriageResult(
        latencyMs: Long,
        errorMessage: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val sanitizedError = errorMessage?.let { com.example.service.ApiKeyVault.redactSecrets(it) }
        _aiTriageHealth.update { current ->
            if (sanitizedError == null) {
                current.copy(
                    isAnalyzing = false,
                    lastLatencyMs = latencyMs.coerceAtLeast(0L),
                    lastError = null,
                    lastSuccessAtMs = nowMs
                )
            } else {
                current.copy(
                    isAnalyzing = false,
                    lastLatencyMs = latencyMs.coerceAtLeast(0L),
                    lastError = sanitizedError
                )
            }
        }
    }

    fun isAiModelOverridesHydrated(): Boolean = aiModelOverridesHydrated

    internal fun currentAiModelMutationVersion(): Long = aiModelMutationVersion.get()

    internal fun hydrateAiModelOverridesIfUnchanged(
        expectedVersion: Long,
        overrides: AiModelOverrides
    ): Boolean {
        val normalized = overrides.normalized()
        if (aiModelMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            _aiModelOverrides.value = normalized
            _aiCopilotModelId.value = normalized.aiCopilotModelId
            _aiTaggingModelId.value = normalized.aiTaggingModelId
            aiModelOverridesHydrated = true
            return true
        }
        return false
    }

    fun updateAiModelOverrides(overrides: AiModelOverrides) {
        val normalized = overrides.normalized()
        aiModelMutationVersion.incrementAndGet()
        _aiModelOverrides.value = normalized
        _aiCopilotModelId.value = normalized.aiCopilotModelId
        _aiTaggingModelId.value = normalized.aiTaggingModelId
        aiModelOverridesHydrated = true
    }

    fun updateAiCopilotModelId(modelId: String) {
        val normalizedId = AiModelOverrides.normalizeModelId(
            modelId,
            AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID
        )
        updateAiModelOverrides(_aiModelOverrides.value.copy(aiCopilotModelId = normalizedId))
    }

    fun updateAiTaggingModelId(modelId: String) {
        val normalizedId = AiModelOverrides.normalizeModelId(
            modelId,
            AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID
        )
        updateAiModelOverrides(_aiModelOverrides.value.copy(aiTaggingModelId = normalizedId))
    }

    fun resetAiModelOverridesToDefaults() {
        updateAiModelOverrides(AiModelOverrides())
    }

    fun isBanditModePreferencesHydrated(): Boolean = banditModePreferencesHydrated

    internal fun currentBanditModeMutationVersion(): Long = banditModeMutationVersion.get()

    internal fun hydrateBanditModePreferencesIfUnchanged(
        expectedVersion: Long,
        preferences: BanditModePreferences
    ): Boolean {
        if (banditModeMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            applyBanditModePreferencesInternal(preferences)
            banditModePreferencesHydrated = true
            return true
        }
        return false
    }

    private fun applyBanditModePreferencesInternal(preferences: BanditModePreferences) {
        _banditModePreferences.value = preferences
        _banditModeEnabled.value = preferences.banditModeEnabled
        _banditCarAvatarEnabled.value = preferences.banditCarAvatarEnabled
        _banditAlertFlashesEnabled.value = preferences.banditAlertFlashesEnabled
        _banditVoicePromptsEnabled.value = preferences.banditVoicePromptsEnabled
        _banditRogerBeepEnabled.value = preferences.banditRogerBeepEnabled
    }

    fun updateBanditModePreferences(preferences: BanditModePreferences) {
        banditModeMutationVersion.incrementAndGet()
        applyBanditModePreferencesInternal(preferences)
        banditModePreferencesHydrated = true
    }

    fun updateBanditModeEnabled(enabled: Boolean) {
        updateBanditModePreferences(_banditModePreferences.value.copy(banditModeEnabled = enabled))
    }

    fun updateBanditCarAvatarEnabled(enabled: Boolean) {
        updateBanditModePreferences(_banditModePreferences.value.copy(banditCarAvatarEnabled = enabled))
    }

    fun updateBanditAlertFlashesEnabled(enabled: Boolean) {
        updateBanditModePreferences(_banditModePreferences.value.copy(banditAlertFlashesEnabled = enabled))
    }

    fun updateBanditVoicePromptsEnabled(enabled: Boolean) {
        updateBanditModePreferences(_banditModePreferences.value.copy(banditVoicePromptsEnabled = enabled))
    }

    fun updateBanditRogerBeepEnabled(enabled: Boolean) {
        updateBanditModePreferences(_banditModePreferences.value.copy(banditRogerBeepEnabled = enabled))
    }

    fun isCockpitThemeStateHydrated(): Boolean = cockpitThemeStateHydrated

    internal fun currentCockpitThemeMutationVersion(): Long = cockpitThemeMutationVersion.get()

    internal fun hydrateCockpitThemeStateIfUnchanged(
        expectedVersion: Long,
        state: com.example.theme.CockpitThemeState
    ): Boolean {
        val normalized = state.normalized()
        if (cockpitThemeMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            applyCockpitThemeStateInternal(normalized)
            cockpitThemeStateHydrated = true
            return true
        }
        return false
    }

    private fun applyCockpitThemeStateInternal(state: com.example.theme.CockpitThemeState) {
        _cockpitThemeState.value = state
        _activeCockpitThemeId.value = state.activeThemeId
        _activeCockpitTheme.value = state.activeTheme
        _installedCustomThemes.value = state.customThemes
    }

    fun updateCockpitThemeState(state: com.example.theme.CockpitThemeState) {
        val normalized = state.normalized()
        cockpitThemeMutationVersion.incrementAndGet()
        applyCockpitThemeStateInternal(normalized)
        cockpitThemeStateHydrated = true
    }

    fun isPitWallPreferencesHydrated(): Boolean = pitWallPreferencesHydrated

    internal fun currentPitWallMutationVersion(): Long = pitWallMutationVersion.get()

    internal fun hydratePitWallPreferencesIfUnchanged(
        expectedVersion: Long,
        preferences: com.example.theme.PitWallPreferences
    ): Boolean {
        val normalized = preferences.normalized()
        if (pitWallMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            applyPitWallPreferencesInternal(normalized)
            pitWallPreferencesHydrated = true
            return true
        }
        return false
    }

    private fun applyPitWallPreferencesInternal(preferences: com.example.theme.PitWallPreferences) {
        val normalized = preferences.normalized()
        _pitWallPreferences.value = normalized
        _pitWallCarAvatarEnabled.value = normalized.pitWallCarAvatarEnabled
        _pitWallRaceClass.value = normalized.pitWallRaceClass
        _pitWallLiveryIndex.value = normalized.clampedLiveryIndex
        _pitWallCarNumber.value = normalized.sanitizedCustomCarNumber
    }

    fun updatePitWallPreferences(preferences: com.example.theme.PitWallPreferences) {
        val normalized = preferences.normalized()
        pitWallMutationVersion.incrementAndGet()
        applyPitWallPreferencesInternal(normalized)
        pitWallPreferencesHydrated = true
    }

    fun updatePitWallCarAvatarEnabled(enabled: Boolean) {
        updatePitWallPreferences(_pitWallPreferences.value.copy(pitWallCarAvatarEnabled = enabled))
    }

    fun updatePitWallRaceClass(raceClass: com.example.theme.PitWallRaceClass) {
        val current = _pitWallPreferences.value
        updatePitWallPreferences(
            current.copy(
                pitWallRaceClass = raceClass,
                pitWallLiveryIndex = raceClass.clampLiveryIndex(current.pitWallLiveryIndex)
            )
        )
    }

    fun updatePitWallLiveryIndex(liveryIndex: Int) {
        val current = _pitWallPreferences.value
        updatePitWallPreferences(
            current.copy(
                pitWallLiveryIndex = current.pitWallRaceClass.clampLiveryIndex(liveryIndex)
            )
        )
    }

    fun updatePitWallCarNumber(carNumber: String) {
        val sanitized = com.example.theme.PitWallPreferences.sanitizeCarNumber(carNumber)
        updatePitWallPreferences(_pitWallPreferences.value.copy(pitWallCarNumber = sanitized))
    }

    fun isTopHudFontScaleHydrated(): Boolean = topHudFontScaleHydrated

    internal fun currentTopHudFontScaleMutationVersion(): Long = topHudFontScaleMutationVersion.get()

    internal fun hydrateTopHudFontScaleIfUnchanged(
        expectedVersion: Long,
        scale: Float
    ): Boolean {
        val snapped = TopHudFontScale.snap(scale)
        if (topHudFontScaleMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            applyTopHudFontScaleInternal(snapped)
            topHudFontScaleHydrated = true
            return true
        }
        return false
    }

    private fun applyTopHudFontScaleInternal(scale: Float) {
        val snapped = TopHudFontScale.snap(scale)
        if (_topHudFontScale.value != snapped) {
            _topHudFontScale.value = snapped
            _topHudFontScaleLiveData.setOrPost(snapped)
        }
        val curSettings = _settings.value
        if (curSettings.topHudFontScale != snapped) {
            _settings.value = curSettings.copy(topHudFontScale = snapped)
        }
    }

    fun updateTopHudFontScale(scale: Float) {
        val snapped = TopHudFontScale.snap(scale)
        topHudFontScaleMutationVersion.incrementAndGet()
        applyTopHudFontScaleInternal(snapped)
        topHudFontScaleHydrated = true
    }

    fun isPlayCompliantAaLayoutEnabledHydrated(): Boolean = playCompliantAaLayoutEnabledHydrated

    internal fun currentPlayCompliantAaLayoutMutationVersion(): Long = playCompliantAaLayoutMutationVersion.get()

    internal fun hydratePlayCompliantAaLayoutEnabledIfUnchanged(
        expectedVersion: Long,
        enabled: Boolean
    ): Boolean {
        if (playCompliantAaLayoutMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            applyPlayCompliantAaLayoutEnabledInternal(enabled)
            playCompliantAaLayoutEnabledHydrated = true
            return true
        }
        return false
    }

    private fun applyPlayCompliantAaLayoutEnabledInternal(enabled: Boolean) {
        val effective = if (com.example.BuildConfig.IS_PLAY_STORE) true else enabled
        if (_playCompliantAaLayoutEnabled.value != effective) {
            _playCompliantAaLayoutEnabled.value = effective
            _playCompliantAaLayoutEnabledLiveData.setOrPost(effective)
        }
        val curSettings = _settings.value
        if (curSettings.playCompliantAaLayoutEnabled != effective) {
            _settings.value = curSettings.copy(playCompliantAaLayoutEnabled = effective)
        }
    }

    fun updatePlayCompliantAaLayoutEnabled(enabled: Boolean) {
        playCompliantAaLayoutMutationVersion.incrementAndGet()
        applyPlayCompliantAaLayoutEnabledInternal(enabled)
        playCompliantAaLayoutEnabledHydrated = true
    }

    fun isDiagnosticExportSanitizedHydrated(): Boolean = diagnosticExportSanitizedHydrated

    internal fun currentDiagnosticExportSanitizedMutationVersion(): Long =
        diagnosticExportSanitizedMutationVersion.get()

    internal fun hydrateDiagnosticExportSanitizedIfUnchanged(
        expectedVersion: Long,
        sanitized: Boolean
    ): Boolean {
        if (diagnosticExportSanitizedMutationVersion.compareAndSet(expectedVersion, expectedVersion + 1L)) {
            if (_diagnosticExportSanitized.value != sanitized) {
                _diagnosticExportSanitized.value = sanitized
            }
            diagnosticExportSanitizedHydrated = true
            return true
        }
        return false
    }

    fun updateDiagnosticExportSanitized(sanitized: Boolean) {
        diagnosticExportSanitizedMutationVersion.incrementAndGet()
        if (_diagnosticExportSanitized.value != sanitized) {
            _diagnosticExportSanitized.value = sanitized
        }
        diagnosticExportSanitizedHydrated = true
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

    internal fun shouldPublishTelemetryStatsLiveData(
        previousPacketsReceived: Long,
        lastPublishedAtMs: Long,
        nowMs: Long,
        publishIntervalMs: Long = 1_000L
    ): Boolean =
        previousPacketsReceived == 0L ||
            kotlin.math.abs(nowMs - lastPublishedAtMs) >= publishIntervalMs

    fun recordTelemetryPacket(
        isAlert: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val current = _telemetryStats.value
        val previousPackets = current.packetsReceived
        val updated = current.copy(
            packetsReceived = previousPackets + 1L,
            alertsParsed = if (isAlert) current.alertsParsed + 1L else current.alertsParsed,
            lastPacketMs = nowMs
        )
        _telemetryStats.value = updated
        if (shouldPublishTelemetryStatsLiveData(
                previousPacketsReceived = previousPackets,
                lastPublishedAtMs = lastTelemetryStatsLiveDataPublishedAtMs,
                nowMs = nowMs
            )
        ) {
            lastTelemetryStatsLiveDataPublishedAtMs = nowMs
            _telemetryStatsLiveData.setOrPost(updated)
        }
    }

    fun updateTelemetryRssi(rssi: Int) {
        val updated = _telemetryStats.value.copy(rssiDbm = rssi)
        _telemetryStats.value = updated
        _telemetryStatsLiveData.setOrPost(updated)
    }

    fun resetTelemetryStats() {
        val reset = TelemetryStats()
        lastTelemetryStatsLiveDataPublishedAtMs = 0L
        _telemetryStats.value = reset
        _telemetryStatsLiveData.setOrPost(reset)
    }

    /**
     * Zeroes live BLE telemetry counters (`packetsReceived`, `alertsParsed`, `rssiDbm`) on a
     * clean BLE disconnect while preserving `lastSessionAlertsParsed` and
     * `lastSessionPacketsReceived` for post-drive `system_snapshot.txt` diagnostics.
     */
    fun preserveLastSessionAndResetLiveTelemetryStats() {
        val current = _telemetryStats.value
        val preserved = TelemetryStats(
            packetsReceived = 0L,
            alertsParsed = 0L,
            lastPacketMs = current.lastPacketMs,
            rssiDbm = null,
            lastSessionAlertsParsed = if (current.alertsParsed > 0L) {
                current.alertsParsed
            } else {
                current.lastSessionAlertsParsed
            },
            lastSessionPacketsReceived = if (current.packetsReceived > 0L) {
                current.packetsReceived
            } else {
                current.lastSessionPacketsReceived
            }
        )
        lastTelemetryStatsLiveDataPublishedAtMs = 0L
        _telemetryStats.value = preserved
        _telemetryStatsLiveData.setOrPost(preserved)
    }

    fun updateSabreStatus(status: SabreStatus, pluginPackage: String? = _sabrePluginPackage.value) {
        _sabreStatus.value = status
        _sabrePluginPackage.value = pluginPackage
        if (!pluginPackage.isNullOrBlank()) {
            _isWzSabreInstalled.value = true
        }
    }

    fun updateWzSabreInstalled(
        installed: Boolean,
        pluginPackage: String? = if (installed) _sabrePluginPackage.value else null
    ) {
        _isWzSabreInstalled.value = installed
        if (installed && !pluginPackage.isNullOrBlank()) {
            _sabrePluginPackage.value = pluginPackage
        } else if (!installed) {
            _sabrePluginPackage.value = null
        }
    }

    fun updateSabreDiagnostic(message: String?) {
        _sabreDiagnostic.value = message
    }

    fun updateSabreIpcDiagnostics(transform: (SabreIpcDiagnostics) -> SabreIpcDiagnostics) {
        _sabreIpcDiagnostics.update(transform)
    }

    fun appendSabreIpcTrace(
        direction: SabreIpcDirection,
        summary: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val entry = SabreIpcLogEntry(timestampMs = nowMs, direction = direction, summary = summary)
        _sabreIpcDiagnostics.update { current ->
            current.copy(traceLog = (listOf(entry) + current.traceLog).take(40))
        }
    }

    fun clearSabreIpcTrace() {
        _sabreIpcDiagnostics.update { it.copy(traceLog = emptyList()) }
    }

    fun updateSabreAlerts(raw: List<RoadAlert>, filtered: List<RoadAlert>, mode: FilterMode) {
        val deltas = _confirmedSabreDelta.value
        val carPoint = _currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
        val driverExtras = ActiveThreatResolver.synchronizeAlerts(_driverReportedAlerts.value, carPoint)
        _driverReportedAlerts.value = driverExtras
        // Keep dismissed alerts in raw/filtered lists so their pinned map icons remain visible
        // until the vehicle passes them (> 150 ft) or they expire from the feed; banners & audio
        // stay suppressed via dismissedSabreAlertIds.
        val applyAdjustments: (List<RoadAlert>) -> List<RoadAlert> = { list ->
            val adjusted = (driverExtras + list)
                .distinctBy { it.id }
                .map { a ->
                    val extra = deltas[a.id] ?: 0
                    val withVotes = if (extra > 0) a.copy(confidenceThumbs = a.confidenceThumbs + extra) else a
                    ActiveThreatResolver.synchronizeAlertDistance(withVotes, carPoint)
                }
            adjusted.sortedBy { it.distanceMiles }
        }
        val adjustedRaw = applyAdjustments(raw)
        val adjustedFiltered = applyAdjustments(filtered)
        // Trip-scoped dismissal persistence: never prune _dismissedSabreIds on a single poll miss.
        // If WzSabre re-emits a dismissed hazard with a refreshed ID in the same ~50 m grid cell,
        // fold the refreshed ID into _dismissedSabreIds so banners, TTS, and grayed-out map pins
        // stay consistent until passed (> 150 ft) or explicit trip/session reset.
        synchronized(dismissedSabreLock) {
            val dismissedSigs = _dismissedSabreSignatures.value
            if (dismissedSigs.isNotEmpty()) {
                val currentDismissedIds = _dismissedSabreIds.value
                val newlyMatchedIds = LinkedHashSet<String>()
                for (alert in adjustedRaw) {
                    val sig = sabreAlertSpatialSignature(alert) ?: continue
                    if (sig in dismissedSigs) {
                        dismissedSignatureByAlertId[alert.id] = sig
                        if (alert.id !in currentDismissedIds) {
                            newlyMatchedIds.add(alert.id)
                        }
                    }
                }
                for (alert in adjustedFiltered) {
                    val sig = sabreAlertSpatialSignature(alert) ?: continue
                    if (sig in dismissedSigs) {
                        dismissedSignatureByAlertId[alert.id] = sig
                        if (alert.id !in currentDismissedIds) {
                            newlyMatchedIds.add(alert.id)
                        }
                    }
                }
                if (newlyMatchedIds.isNotEmpty()) {
                    _dismissedSabreIds.update { it + newlyMatchedIds }
                }
            }
        }
        _rawSabreAlerts.value = adjustedRaw
        _filteredSabreAlerts.value = adjustedFiltered
        _filteredSabreAlertsLiveData.setOrPost(adjustedFiltered)
        _filterMode.value = mode
        _filterModeLiveData.setOrPost(mode)
        _lastSabrePollMs.value = System.currentTimeMillis()
    }

    internal fun resolveRawLocationSpeedWrite(
        applyRawSpeed: Boolean,
        hasSpeed: Boolean,
        rawMph: Double,
        currentMph: Double
    ): Double? {
        return if (
            applyRawSpeed &&
            hasSpeed &&
            rawMph.isFinite() &&
            (!currentMph.isFinite() || kotlin.math.abs(currentMph - rawMph) > 1e-4)
        ) {
            rawMph
        } else {
            null
        }
    }

    fun updateLocation(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        applyRawSpeed: Boolean = true
    ) {
        val isSimActive = _isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        if (isSimActive && location.provider != com.example.service.SelfModeDriveReplayEngine.PROVIDER_SIMULATION_REPLAY) {
            return
        }
        if (!isSimActive) {
            recordLivePhoneGnssFix(location)
        }
        _currentLocation.value = location
        val hasLocSpeed = location.hasSpeed()
        val rawLocationMph = if (hasLocSpeed) location.speed * 2.23693629 else Double.NaN
        val speedToWrite = resolveRawLocationSpeedWrite(
            applyRawSpeed = applyRawSpeed,
            hasSpeed = hasLocSpeed,
            rawMph = rawLocationMph,
            currentMph = _currentSpeedMph.value
        )
        if (speedToWrite != null) {
            _currentSpeedMph.value = speedToWrite
            _currentSpeedMphLiveData.setOrPost(speedToWrite)
        }
        val resolvedSpeedMph = if (hasLocSpeed && rawLocationMph.isFinite()) {
            rawLocationMph
        } else {
            _currentSpeedMph.value
        }
        val currentLoss = _gpsLossMuteState.value
        val isDeadReckoning = location.provider == com.example.service.TunnelDeadReckoningEngine.PROVIDER_DEAD_RECKONING
        val fixAccuracyMeters: Float? = if (isDeadReckoning) {
            null
        } else if (location.hasAccuracy()) {
            location.accuracy
        } else {
            12f
        }
        val isCrispOutdoorFix = !isSimActive && com.example.service.GpsSignalLossMonitor.isCrispOutdoorGpsFix(
            accuracyMeters = fixAccuracyMeters,
            isDeadReckoning = isDeadReckoning
        )
        if (!isDeadReckoning && !isSimActive) {
            if (isCrispOutdoorFix) {
                consecutiveCrispGpsFixesForGarageRelease = (consecutiveCrispGpsFixesForGarageRelease + 1).coerceAtMost(
                    com.example.service.GpsSignalLossMonitor.GARAGE_CRISP_LOCK_RELEASE_CONSECUTIVE_FIXES
                )
            } else {
                consecutiveCrispGpsFixesForGarageRelease = 0
            }
        }
        val isLivePhoneRecoveryFix = !isSimActive &&
            !isDeadReckoning &&
            (!location.hasAccuracy() ||
                (location.accuracy.isFinite() &&
                    location.accuracy > 0f &&
                    location.accuracy <= com.example.service.GpsSignalLossMonitor.RECOVERY_ACCURACY_METERS))
        val freshWheelMph = freshCarHardwareSpeedMph(nowMs)
        val rawFixAccuracyMeters: Float? = if (!isDeadReckoning && location.hasAccuracy()) {
            location.accuracy
        } else {
            null
        }
        when {
            freshWheelMph != null -> updatePassengerMotionSpeedSample(
                speedMph = freshWheelMph,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                nowMs = nowMs
            )
            location.hasSpeed() -> updatePassengerMotionSpeedSample(
                speedMph = resolvedSpeedMph,
                accuracyMeters = rawFixAccuracyMeters,
                isCarHardwareSpeed = false,
                nowMs = nowMs
            )
            else -> evaluatePassengerMotionLockStaleness(nowMs)
        }
        val geofenceSpeedMph = listOfNotNull(
            freshWheelMph?.takeIf { it.isFinite() },
            resolvedSpeedMph.takeIf { it.isFinite() }
        ).maxOrNull()
        val hasRecoveryTrigger = isLivePhoneRecoveryFix ||
            com.example.service.GpsSignalLossMonitor.shouldAutoDismissGpsLoss(
                location = location,
                speedMph = resolvedSpeedMph,
                carHardwareSpeedMph = freshWheelMph
            )
        val isActiveSavedZoneMute = com.example.service.GpsSignalLossMonitor.isSavedGarageMuteActive(currentLoss)
        if (isActiveSavedZoneMute) {
            val crispLockAutoRelease = com.example.service.GpsSignalLossMonitor.shouldAutoReleaseGarageMuteForCrispLock(
                state = currentLoss,
                consecutiveCrispFixes = consecutiveCrispGpsFixesForGarageRelease
            )
            val isGpsDegradedOrLost = currentLoss.isGpsLost && !crispLockAutoRelease
            val advancedState = com.example.service.GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
                state = currentLoss,
                lat = location.latitude,
                lng = location.longitude,
                speedMph = geofenceSpeedMph,
                savedZones = _gpsLossZones.value,
                nowMs = nowMs,
                isGpsSignalDegradedOrLost = isGpsDegradedOrLost
            )
            if (advancedState != currentLoss) {
                updateGpsLossMuteState(advancedState)
            }
        } else if (
            (currentLoss.isGpsLost || currentLoss.shouldPromptSaveZone || currentLoss.isMutedForGpsLoss) &&
            hasRecoveryTrigger
        ) {
            updateGpsLossMuteState(GpsLossMuteState())
        }
    }

    fun updateSpeedLimitMph(limitMph: Int?) {
        val normalized = limitMph?.takeIf { it > 0 }
        if (_speedLimitMph.value != normalized) {
            _speedLimitMph.value = normalized
            _speedLimitMphLiveData.setOrPost(normalized)
        }
    }

    fun updateActiveDestination(destination: RouteDestination?) {
        _activeDestination.value = destination
        if (destination == null) {
            clearActiveNavigationState()
        } else {
            syncActiveNavigationSnapshot()
        }
    }

    fun updateRoutePoints(points: List<LatLngPoint>) {
        _routePoints.value = points
        _passedPolylineIndex.value = 0
    }

    fun updatePassedPolylineIndex(index: Int) {
        _passedPolylineIndex.value = index.coerceAtLeast(0)
    }

    fun updateRouteAlternatives(alternatives: List<OpenRoutePlan>, selectedIndex: Int) {
        val clamped = if (alternatives.isEmpty()) {
            0
        } else {
            selectedIndex.coerceIn(0, alternatives.lastIndex)
        }
        _routeAlternatives.value = alternatives
        _selectedRouteIndex.value = clamped
        _routeAlternativesLiveData.setOrPost(alternatives)
        _selectedRouteIndexLiveData.setOrPost(clamped)
        refreshQuickRerouteCandidateDeltaFromCurrentState()
    }

    /**
     * Increments [corridorSwapGeneration] and clears [lastRouteUpdateWasSilentAtomicSwap] to `false`
     * when a genuine primary corridor plan commit occurs (never on 1 Hz ticks or silent preserved
     * primary outdoor multi-route upgrades).
     */
    fun recordGenuineCorridorPlanCommit(): Long {
        val nextGeneration = synchronized(corridorSwapFenceLock) {
            if (_lastRouteUpdateWasSilentAtomicSwap.value) {
                _lastRouteUpdateWasSilentAtomicSwap.value = false
            }
            val next = _corridorSwapGeneration.value + 1L
            _corridorSwapGeneration.value = next
            next
        }
        _lastRouteUpdateWasSilentAtomicSwapLiveData.setOrPost(false)
        _corridorSwapGenerationLiveData.setOrPost(nextGeneration)
        return nextGeneration
    }

    /**
     * Marks a Build 108 preserved-primary outdoor multi-route upgrade (`shouldSwapPrimary == false`)
     * by setting [lastRouteUpdateWasSilentAtomicSwap] to `true` and atomically incrementing
     * [silentAtomicSwapGeneration] without incrementing [corridorSwapGeneration].
     */
    fun markSilentAtomicMultiRouteSwap(): Long {
        val nextGeneration = synchronized(corridorSwapFenceLock) {
            _lastRouteUpdateWasSilentAtomicSwap.value = true
            val next = _silentAtomicSwapGeneration.value + 1L
            _silentAtomicSwapGeneration.value = next
            next
        }
        _lastRouteUpdateWasSilentAtomicSwapLiveData.setOrPost(true)
        return nextGeneration
    }

    /**
     * Clears [lastRouteUpdateWasSilentAtomicSwap] to `false` on subsequent normal location and
     * step ticks while keeping [silentAtomicSwapGeneration] monotonic.
     */
    fun clearSilentAtomicMultiRouteSwap() {
        val wasLatched = synchronized(corridorSwapFenceLock) {
            if (!_lastRouteUpdateWasSilentAtomicSwap.value) {
                false
            } else {
                _lastRouteUpdateWasSilentAtomicSwap.value = false
                true
            }
        }
        if (wasLatched) {
            _lastRouteUpdateWasSilentAtomicSwapLiveData.setOrPost(false)
        }
    }

    private fun resetCorridorSwapFence(resetSilentSwapGeneration: Boolean = false) {
        synchronized(corridorSwapFenceLock) {
            _lastRouteUpdateWasSilentAtomicSwap.value = false
            _corridorSwapGeneration.value = 0L
            if (resetSilentSwapGeneration) {
                _silentAtomicSwapGeneration.value = 0L
            }
        }
        _lastRouteUpdateWasSilentAtomicSwapLiveData.setOrPost(false)
        _corridorSwapGenerationLiveData.setOrPost(0L)
    }

    fun updateQuickRerouteCandidateDelta(delta: QuickRerouteDeltaBadge?) {
        if (_quickRerouteCandidateDelta.value == delta) return
        _quickRerouteCandidateDelta.value = delta
        _quickRerouteCandidateDeltaLiveData.setOrPost(delta)
    }

    fun clearQuickRerouteCandidateDelta() {
        updateQuickRerouteCandidateDelta(null)
    }

    fun updateQuickRerouteCycleDeltaNotice(notice: QuickRerouteDeltaBadge?) {
        if (_quickRerouteCycleDeltaNotice.value == notice) return
        _quickRerouteCycleDeltaNotice.value = notice
        _quickRerouteCycleDeltaNoticeLiveData.setOrPost(notice)
    }

    fun clearQuickRerouteCycleDeltaNotice() {
        updateQuickRerouteCycleDeltaNotice(null)
    }

    internal fun refreshQuickRerouteCandidateDeltaFromCurrentState(
        deadbandMinutes: Int = _settings.value.clampedThinNavEtaDeadbandMinutes
    ) {
        val alternatives = _routeAlternatives.value
        if (alternatives.size <= 1) {
            clearQuickRerouteCandidateDelta()
            return
        }
        val activeIdx = _selectedRouteIndex.value.coerceIn(0, alternatives.lastIndex)
        val fallbackBaselineSec = _navStepPreview.value?.remainingSeconds?.takeIf { it > 0 }
            ?: _activeRoutePlan.value?.totalDurationSeconds?.takeIf { it > 0 }
            ?: 0
        val badge = com.example.service.NavigatorHolder.evaluateCandidateDeltaForAlternatives(
            alternatives = alternatives,
            activeIndex = activeIdx,
            fallbackBaselineSeconds = fallbackBaselineSec,
            deadbandMinutes = deadbandMinutes
        )
        updateQuickRerouteCandidateDelta(badge)
    }

    fun updateActiveNavigationState(state: ActiveNavigationState) {
        val normalizedState = if (state.isActive && !state.isRerouting) {
            val clampedSec = com.example.service.NavigatorHolder.clampDisplayedRemainingSeconds(
                remainingSeconds = state.destinationRemainingSeconds,
                remainingMeters = state.destinationRemainingMeters.toDouble()
            )
            if (clampedSec != state.destinationRemainingSeconds) {
                state.copy(destinationRemainingSeconds = clampedSec)
            } else {
                state
            }
        } else {
            state
        }
        val prev = _activeNavigationState.value
        if (prev.hasSameSemanticNavigationAs(normalizedState)) {
            return
        }
        _activeNavigationState.value = normalizedState
        _activeNavigationStateLiveData.setOrPost(normalizedState)
        val nextRemainingMeters = if (normalizedState.isActive) {
            normalizedState.destinationRemainingMeters.coerceAtLeast(0)
        } else {
            0
        }
        val deltaRemainingMeters = nextRemainingMeters - evLastRecomputedNavRemainingMeters
        if (normalizedState.isActive != evLastRecomputedNavActive ||
            kotlin.math.abs(deltaRemainingMeters) >= EV_NAV_RECOMPUTE_MIN_DELTA_METERS
        ) {
            recomputeEvTelemetry()
        }
    }

    fun clearActiveNavigationState() {
        resetCorridorSwapFence()
        clearQuickRerouteCycleDeltaNotice()
        if (_routeAlternatives.value.size <= 1) {
            clearQuickRerouteCandidateDelta()
        }
        val prev = _activeNavigationState.value
        if (prev != ActiveNavigationState.INACTIVE) {
            _activeNavigationState.value = ActiveNavigationState.INACTIVE
            _activeNavigationStateLiveData.setOrPost(ActiveNavigationState.INACTIVE)
        }
        if (prev.isActive || evLastRecomputedNavActive) {
            recomputeEvTelemetry()
        }
    }

    private fun syncActiveNavigationSnapshot() {
        val dest = _activeDestination.value
        if (dest == null) {
            clearActiveNavigationState()
            return
        }
        val snapshot = ActiveNavigationState.fromPreviewAndPlan(
            destination = dest,
            plan = _activeRoutePlan.value,
            stepIndex = _activeRouteStepIndex.value,
            preview = _navStepPreview.value,
            currentRoad = _currentRoadName.value
        )
        updateActiveNavigationState(snapshot)
    }

    fun updateNavStepPreview(preview: NavStepPreview?) {
        val normalizedPreview = if (preview != null && !preview.isRecalculating) {
            val clampedSec = com.example.service.NavigatorHolder.clampDisplayedRemainingSeconds(
                remainingSeconds = preview.remainingSeconds,
                remainingMeters = preview.remainingMeters.toDouble()
            )
            if (clampedSec != preview.remainingSeconds) {
                preview.copy(remainingSeconds = clampedSec)
            } else {
                preview
            }
        } else {
            preview
        }
        if (_navStepPreview.value == normalizedPreview) {
            if (_activeDestination.value == null &&
                normalizedPreview == null &&
                _activeNavigationState.value != ActiveNavigationState.INACTIVE
            ) {
                clearActiveNavigationState()
            }
            return
        }
        _navStepPreview.value = normalizedPreview
        _navStepPreviewLiveData.setOrPost(normalizedPreview)
        if (_activeDestination.value != null) {
            syncActiveNavigationSnapshot()
        } else if (normalizedPreview == null) {
            clearActiveNavigationState()
        }
    }

    fun resolveCurrentMapThemeDark(
        settingsSnapshot: RadarHudSettings = _settings.value,
        carHeadlightsDarkMode: Boolean = _carDarkMode.value
    ): Boolean {
        return com.example.auto.MapThemeResolver.resolve(
            mode = settingsSnapshot.mapStyleMode,
            carHeadlightsDarkMode = carHeadlightsDarkMode,
            viewTheme = settingsSnapshot.mapViewTheme,
            appThemeMode = settingsSnapshot.appThemeMode
        ).isDark
    }

    fun updateActiveRouteStepState(plan: OpenRoutePlan?, stepIndex: Int) {
        val safeIdx = if (plan == null || plan.steps.isEmpty()) {
            0
        } else {
            stepIndex.coerceIn(0, plan.steps.lastIndex)
        }
        if (_activeRoutePlan.value == plan && _activeRouteStepIndex.value == safeIdx) {
            if (plan == null &&
                _activeDestination.value == null &&
                _activeNavigationState.value != ActiveNavigationState.INACTIVE
            ) {
                clearActiveNavigationState()
            }
            return
        }
        _activeRoutePlan.value = plan
        _activeRouteStepIndex.value = safeIdx
        if (plan == null && _activeDestination.value == null) {
            clearActiveNavigationState()
        } else if (_activeDestination.value != null) {
            syncActiveNavigationSnapshot()
        }
        com.example.phone.IntersectionThumbnailRenderer.onNavigationOrThemeStateChanged(
            plan = plan,
            activeStepIndex = safeIdx,
            isDarkMapTheme = resolveCurrentMapThemeDark()
        )
    }

    private fun refreshIntersectionThumbnailsForThemeIfNeeded(
        prevDark: Boolean,
        nextDark: Boolean
    ) {
        if (prevDark == nextDark) return
        val plan = _activeRoutePlan.value ?: return
        com.example.phone.IntersectionThumbnailRenderer.onNavigationOrThemeStateChanged(
            plan = plan,
            activeStepIndex = _activeRouteStepIndex.value,
            isDarkMapTheme = nextDark
        )
    }

    fun postThreatBanner(banner: ThreatBanner) {
        if (banner.isSabreAlert && isSabreAlertDismissed(alertId = banner.id, type = banner.sabreAlertType)) {
            return
        }
        _activeThreatEvent.setOrPost(banner)
        autoRecordRecapFromThreatBanner(banner)
    }

    fun clearThreatBanner() {
        _activeThreatEvent.setOrPost(null)
    }

    private val recapOnRoadRegex = Regex("""\bon\s+([^•()]+)""", RegexOption.IGNORE_CASE)
    private val recapFreqGhzRegex = Regex("""(\d{1,2}\.\d{1,3})\s*GHz""", RegexOption.IGNORE_CASE)

    /**
     * Records or merges an [AlertRecapEvent] in the thread-safe 24-entry / 5-minute recap ring,
     * deduplicating by [AlertRecapEvent.id] and preserving corroborated MRCD RLC upgrades.
     */
    fun recordAlertRecapEvent(event: AlertRecapEvent) {
        recordAlertRecapEventInternal(
            event = event,
            preserveExistingTimestampOnDedupe = false
        )
    }

    private fun recordAlertRecapEventInternal(
        event: AlertRecapEvent,
        preserveExistingTimestampOnDedupe: Boolean
    ) {
        val cleanId = event.id.trim()
        if (cleanId.isEmpty()) return
        var snapshotToPublish: List<AlertRecapEvent>? = null
        synchronized(alertRecapRingLock) {
            if ((event.kind == AlertRecapKind.MRCD_CORROBORATED_RLC || event.isCorroboratedRlc) &&
                cleanId != SYNTHETIC_CORROBORATED_RLC_ID
            ) {
                alertRecapRing.removeAll { it.id == SYNTHETIC_CORROBORATED_RLC_ID }
            }
            val existingIdx = alertRecapRing.indexOfFirst { it.id == cleanId }
            if (existingIdx >= 0) {
                val existing = alertRecapRing[existingIdx]
                val keepCorroborated = existing.isCorroboratedRlc ||
                    existing.kind == AlertRecapKind.MRCD_CORROBORATED_RLC ||
                    event.isCorroboratedRlc ||
                    event.kind == AlertRecapKind.MRCD_CORROBORATED_RLC
                val mergedKind = if (keepCorroborated &&
                    (event.kind == AlertRecapKind.RADAR_BOGEY ||
                        existing.kind == AlertRecapKind.MRCD_CORROBORATED_RLC ||
                        event.kind == AlertRecapKind.MRCD_CORROBORATED_RLC)
                ) {
                    AlertRecapKind.MRCD_CORROBORATED_RLC
                } else {
                    event.kind
                }
                val mergedTimestamp = if (preserveExistingTimestampOnDedupe) {
                    existing.timestampMs
                } else {
                    maxOf(existing.timestampMs, event.timestampMs)
                }
                val merged = AlertRecapEvent(
                    id = cleanId,
                    kind = mergedKind,
                    band = event.band ?: existing.band,
                    frequencyMhz = event.frequencyMhz ?: existing.frequencyMhz,
                    cameraType = event.cameraType
                        ?: existing.cameraType
                        ?: if (mergedKind == AlertRecapKind.MRCD_CORROBORATED_RLC) {
                            TrafficCameraType.RED_LIGHT_CAMERA
                        } else {
                            null
                        },
                    roadName = event.roadName.trim().ifBlank { existing.roadName },
                    directionLabel = event.directionLabel.trim().ifBlank { existing.directionLabel },
                    timestampMs = mergedTimestamp,
                    isCorroboratedRlc = keepCorroborated
                )
                if (preserveExistingTimestampOnDedupe && merged == existing) {
                    return@synchronized
                }
                alertRecapRing.removeAt(existingIdx)
                if (preserveExistingTimestampOnDedupe) {
                    alertRecapRing.add(existingIdx.coerceIn(0, alertRecapRing.size), merged)
                } else {
                    alertRecapRing.add(0, merged)
                }
            } else {
                val corroborated = event.isCorroboratedRlc ||
                    event.kind == AlertRecapKind.MRCD_CORROBORATED_RLC
                val normalized = AlertRecapEvent(
                    id = cleanId,
                    kind = if (corroborated && event.kind == AlertRecapKind.RADAR_BOGEY) {
                        AlertRecapKind.MRCD_CORROBORATED_RLC
                    } else {
                        event.kind
                    },
                    band = event.band,
                    frequencyMhz = event.frequencyMhz,
                    cameraType = event.cameraType
                        ?: if (corroborated && event.kind == AlertRecapKind.MRCD_CORROBORATED_RLC) {
                            TrafficCameraType.RED_LIGHT_CAMERA
                        } else {
                            null
                        },
                    roadName = event.roadName.trim(),
                    directionLabel = event.directionLabel.trim(),
                    timestampMs = event.timestampMs,
                    isCorroboratedRlc = corroborated
                )
                alertRecapRing.add(0, normalized)
            }

            val referenceNowMs = alertRecapRing.maxOfOrNull { it.timestampMs } ?: event.timestampMs
            alertRecapRing.removeAll { entry ->
                referenceNowMs >= entry.timestampMs &&
                    (referenceNowMs - entry.timestampMs) > ALERT_RECAP_RETENTION_MS
            }
            alertRecapRing.sortByDescending { it.timestampMs }
            while (alertRecapRing.size > ALERT_RECAP_RING_MAX_ENTRIES) {
                alertRecapRing.removeAt(alertRecapRing.lastIndex)
            }
            snapshotToPublish = alertRecapRing.toList()
        }
        snapshotToPublish?.let { _alertRecapEvents.value = it }
    }

    /**
     * Returns an immutable newest-first (most recent timestamp first) snapshot of up to
     * [ALERT_RECAP_RING_MAX_ENTRIES] (24) alert recap events within the trailing 5-minute
     * ([ALERT_RECAP_RETENTION_MS]) window relative to [nowMs].
     */
    fun snapshotRecentAlertRecapEvents(
        nowMs: Long = System.currentTimeMillis()
    ): List<AlertRecapEvent> {
        var prunedSnapshot: List<AlertRecapEvent>? = null
        val result = synchronized(alertRecapRingLock) {
            if (alertRecapRing.isEmpty()) return@synchronized emptyList()
            val latestRecordedMs = alertRecapRing.maxOfOrNull { it.timestampMs } ?: nowMs
            if (nowMs >= latestRecordedMs) {
                val removed = alertRecapRing.removeAll { entry ->
                    (nowMs - entry.timestampMs) > ALERT_RECAP_RETENTION_MS
                }
                if (removed) {
                    prunedSnapshot = alertRecapRing.toList()
                }
            }
            alertRecapRing.filter { entry ->
                if (nowMs >= entry.timestampMs) {
                    (nowMs - entry.timestampMs) <= ALERT_RECAP_RETENTION_MS
                } else {
                    true
                }
            }
        }
        prunedSnapshot?.let { _alertRecapEvents.value = it }
        return result
    }

    fun clearAlertRecapEvents() {
        synchronized(alertRecapRingLock) {
            alertRecapRing.clear()
        }
        _alertRecapEvents.value = emptyList()
    }

    private fun extractRoadNameFromBanner(banner: ThreatBanner): String {
        for (source in listOf(banner.subtitle, banner.title)) {
            val match = recapOnRoadRegex.find(source) ?: continue
            val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (candidate.isNotBlank()) return candidate
        }
        return ""
    }

    private fun extractDirectionLabelFromBanner(banner: ThreatBanner): String {
        banner.radarDirection?.takeIf { it != RadarDirection.UNKNOWN }?.let { return it.displayName }
        val combined = "${banner.title} • ${banner.subtitle}"
        return when {
            Regex("""\bFront\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ->
                RadarDirection.FRONT.displayName
            Regex("""\bRear\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ->
                RadarDirection.REAR.displayName
            Regex("""\bSide\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) ->
                RadarDirection.SIDE.displayName
            Regex("""\bAhead\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> "Ahead"
            else -> ""
        }
    }

    private fun inferRadarBandFromTitle(title: String): RadarBand? {
        val norm = title.trim()
        return when {
            norm.startsWith("Ka", ignoreCase = true) ||
                Regex("""\bKa\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.KA
            norm.startsWith("MRCD", ignoreCase = true) ||
                Regex("""\bMRCD\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.MRCD
            norm.startsWith("Gatso", ignoreCase = true) ||
                Regex("""\bGatso\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.GATSO
            norm.startsWith("Laser", ignoreCase = true) ||
                Regex("""\bLaser\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.LASER
            norm.startsWith("POP", ignoreCase = true) ||
                Regex("""\bPOP\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.POP
            norm.startsWith("K ", ignoreCase = true) ||
                norm.startsWith("K•", ignoreCase = true) ||
                Regex("""\bK-Band\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.K
            norm.startsWith("X ", ignoreCase = true) ||
                norm.startsWith("X•", ignoreCase = true) ||
                Regex("""\bX-Band\b""", RegexOption.IGNORE_CASE).containsMatchIn(norm) -> RadarBand.X
            else -> null
        }
    }

    private fun parseFrequencyMhzFromTitle(title: String): Int? {
        val ghz = recapFreqGhzRegex.find(title)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        return Bogey.normalizeGhzToMhz(ghz)
    }

    private fun inferTrafficCameraType(title: String, subtitle: String): TrafficCameraType {
        val combined = "$title $subtitle"
        val hasSpeed = combined.contains("Speed", ignoreCase = true)
        val hasRedLight = combined.contains("Red-Light", ignoreCase = true) ||
            combined.contains("Red Light", ignoreCase = true) ||
            Regex("""\bRLC\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined)
        return when {
            hasSpeed && hasRedLight -> TrafficCameraType.COMBINED
            hasRedLight -> TrafficCameraType.RED_LIGHT_CAMERA
            else -> TrafficCameraType.SPEED_CAMERA
        }
    }

    private fun autoRecordRecapFromThreatBanner(banner: ThreatBanner) {
        val cleanId = banner.id.trim()
        if (cleanId.isEmpty()) return
        val currentRoad = _currentRoadName.value?.trim().orEmpty()

        if (banner.isRadar) {
            val activeMatch = _activeRadarAlert.value?.takeIf { it.id == cleanId }
            val resolvedBand = banner.radarBand
                ?: activeMatch?.band
                ?: inferRadarBandFromTitle(banner.title)
                ?: RadarBand.UNKNOWN
            val resolvedFreqMhz = Bogey.normalizeGhzToMhz(banner.radarFrequencyGhz)
                ?: activeMatch?.frequencyMhz
                ?: Bogey.normalizeGhzToMhz(activeMatch?.frequencyGhz)
                ?: parseFrequencyMhzFromTitle(banner.title)
            val isMrcdCorroborated = (resolvedBand == RadarBand.MRCD || resolvedBand == RadarBand.GATSO) &&
                _corroboratedRlcPillActive.value
            val activeCam = _activeCameraAlert.value?.camera
            val road = if (isMrcdCorroborated) {
                activeCam?.roadName?.trim()?.takeIf { it.isNotBlank() }
                    ?: currentRoad.ifBlank { extractRoadNameFromBanner(banner) }
            } else {
                currentRoad.ifBlank { extractRoadNameFromBanner(banner) }
            }
            val direction = banner.radarDirection
                ?.takeIf { it != RadarDirection.UNKNOWN }
                ?.displayName
                ?: activeMatch?.direction?.takeIf { it != RadarDirection.UNKNOWN }?.displayName
                ?: extractDirectionLabelFromBanner(banner)

            recordAlertRecapEventInternal(
                event = AlertRecapEvent(
                    id = cleanId,
                    kind = if (isMrcdCorroborated) {
                        AlertRecapKind.MRCD_CORROBORATED_RLC
                    } else {
                        AlertRecapKind.RADAR_BOGEY
                    },
                    band = resolvedBand,
                    frequencyMhz = resolvedFreqMhz,
                    cameraType = if (isMrcdCorroborated) {
                        activeCam?.type ?: TrafficCameraType.RED_LIGHT_CAMERA
                    } else {
                        null
                    },
                    roadName = road,
                    directionLabel = direction,
                    timestampMs = banner.createdAtMs,
                    isCorroboratedRlc = isMrcdCorroborated
                ),
                preserveExistingTimestampOnDedupe = banner.isGhostTail
            )
            return
        }

        val matchedCamera = _activeCameraAlert.value?.camera?.takeIf { it.id == cleanId }
            ?: _trafficCameras.value.firstOrNull { it.id == cleanId }
        val matchedSabre = _filteredSabreAlerts.value.firstOrNull { it.id == cleanId }
            ?: _rawSabreAlerts.value.firstOrNull { it.id == cleanId }

        val isCameraBanner = matchedCamera != null ||
            banner.sabreAlertType == SabreAlertType.CAMERA ||
            banner.title.contains("Speed Camera", ignoreCase = true) ||
            banner.title.contains("Red-Light Camera", ignoreCase = true) ||
            banner.title.contains("Red Light Camera", ignoreCase = true) ||
            banner.title.contains("Traffic Camera", ignoreCase = true) ||
            (banner.title.contains("Camera", ignoreCase = true) &&
                banner.subtitle.contains("Database", ignoreCase = true))

        if (isCameraBanner) {
            val camType = matchedCamera?.type ?: inferTrafficCameraType(banner.title, banner.subtitle)
            val road = matchedCamera?.roadName?.trim()?.takeIf { it.isNotBlank() }
                ?: matchedSabre?.roadName?.trim()?.takeIf { it.isNotBlank() }
                ?: extractRoadNameFromBanner(banner).ifBlank { currentRoad }
            recordAlertRecapEvent(
                AlertRecapEvent(
                    id = cleanId,
                    kind = AlertRecapKind.TRAFFIC_CAMERA,
                    cameraType = camType,
                    roadName = road,
                    directionLabel = extractDirectionLabelFromBanner(banner),
                    timestampMs = banner.createdAtMs,
                    isCorroboratedRlc = false
                )
            )
            return
        }

        val isAerialBanner = cleanId.startsWith("aerial", ignoreCase = true) ||
            cleanId.startsWith("adsb", ignoreCase = true) ||
            cleanId.startsWith("aircraft", ignoreCase = true) ||
            banner.title.contains("Aerial Patrol", ignoreCase = true) ||
            banner.title.contains("LE Aircraft", ignoreCase = true) ||
            banner.title.contains("Patrol Aircraft", ignoreCase = true) ||
            banner.title.contains("Police Aircraft", ignoreCase = true) ||
            banner.title.contains("Police Helicopter", ignoreCase = true) ||
            banner.title.contains("Patrol Orbit", ignoreCase = true)

        if (isAerialBanner) {
            val road = extractRoadNameFromBanner(banner).ifBlank { currentRoad }
            recordAlertRecapEvent(
                AlertRecapEvent(
                    id = cleanId,
                    kind = AlertRecapKind.AERIAL_PATROL,
                    roadName = road,
                    directionLabel = extractDirectionLabelFromBanner(banner),
                    timestampMs = banner.createdAtMs
                )
            )
            return
        }

        val isWazePoliceBanner = banner.sabreAlertType == SabreAlertType.POLICE ||
            banner.sabreAlertType == SabreAlertType.SPEED_TRAP ||
            ((!banner.isSabreAlert || banner.sabreAlertType == null) &&
                (banner.title.contains("Police", ignoreCase = true) ||
                    banner.title.contains("Speed Trap", ignoreCase = true) ||
                    banner.title.contains("State Trooper", ignoreCase = true) ||
                    banner.title.contains("Highway Patrol", ignoreCase = true)))

        if (isWazePoliceBanner) {
            val road = matchedSabre?.roadName?.trim()?.takeIf { it.isNotBlank() }
                ?: extractRoadNameFromBanner(banner).ifBlank { currentRoad }
            recordAlertRecapEvent(
                AlertRecapEvent(
                    id = cleanId,
                    kind = AlertRecapKind.WAZE_POLICE,
                    roadName = road,
                    directionLabel = extractDirectionLabelFromBanner(banner),
                    timestampMs = banner.createdAtMs
                )
            )
        }
    }

    private fun upgradeActiveMrcdRecapEventToCorroboratedRlc(
        nowMs: Long = System.currentTimeMillis()
    ) {
        val activeRadar = _activeRadarAlert.value?.takeIf {
            it.band == RadarBand.MRCD || it.band == RadarBand.GATSO
        }
        val activeCamAlert = _activeCameraAlert.value
        val activeCam = activeCamAlert?.camera
        val currentRoad = _currentRoadName.value?.trim().orEmpty()

        var snapshotToPublish: List<AlertRecapEvent>? = null
        synchronized(alertRecapRingLock) {
            val targetIdx = when {
                activeRadar != null -> alertRecapRing.indexOfFirst { it.id == activeRadar.id }
                    .takeIf { it >= 0 }
                    ?: alertRecapRing.indexOfFirst {
                        it.band == RadarBand.MRCD ||
                            it.band == RadarBand.GATSO ||
                            it.kind == AlertRecapKind.MRCD_CORROBORATED_RLC
                    }.takeIf { it >= 0 }
                else -> alertRecapRing.indexOfFirst {
                    it.band == RadarBand.MRCD ||
                        it.band == RadarBand.GATSO ||
                        it.kind == AlertRecapKind.MRCD_CORROBORATED_RLC
                }.takeIf { it >= 0 }
            }

            val duplicateCamEntry = activeCam?.let { cam ->
                alertRecapRing.firstOrNull {
                    it.id == cam.id && it.kind == AlertRecapKind.TRAFFIC_CAMERA
                }
            }

            if (targetIdx != null) {
                val existing = alertRecapRing[targetIdx]
                val resolvedId = if (existing.id == SYNTHETIC_CORROBORATED_RLC_ID && activeRadar != null) {
                    activeRadar.id
                } else {
                    existing.id
                }
                val upgraded = existing.copy(
                    id = resolvedId,
                    kind = AlertRecapKind.MRCD_CORROBORATED_RLC,
                    band = existing.band ?: activeRadar?.band ?: RadarBand.MRCD,
                    frequencyMhz = existing.frequencyMhz
                        ?: activeRadar?.frequencyMhz
                        ?: Bogey.normalizeGhzToMhz(activeRadar?.frequencyGhz),
                    cameraType = existing.cameraType
                        ?: duplicateCamEntry?.cameraType
                        ?: activeCam?.type
                        ?: TrafficCameraType.RED_LIGHT_CAMERA,
                    roadName = existing.roadName.ifBlank {
                        duplicateCamEntry?.roadName?.takeIf { it.isNotBlank() }
                            ?: activeCam?.roadName?.trim()?.takeIf { it.isNotBlank() }
                            ?: currentRoad
                    },
                    directionLabel = existing.directionLabel.ifBlank {
                        activeRadar?.direction
                            ?.takeIf { it != RadarDirection.UNKNOWN }
                            ?.displayName
                            .orEmpty()
                    },
                    isCorroboratedRlc = true
                )
                val hadDuplicateCam = duplicateCamEntry != null && duplicateCamEntry.id != resolvedId
                if (upgraded == existing && !hadDuplicateCam) {
                    return@synchronized
                }
                alertRecapRing[targetIdx] = upgraded
                if (hadDuplicateCam) {
                    alertRecapRing.removeAll {
                        it.id == duplicateCamEntry!!.id && it.kind == AlertRecapKind.TRAFFIC_CAMERA
                    }
                }
            } else {
                val targetId = activeRadar?.id
                    ?: activeCam?.id
                    ?: SYNTHETIC_CORROBORATED_RLC_ID
                if (duplicateCamEntry != null) {
                    alertRecapRing.removeAll {
                        it.id == duplicateCamEntry.id && it.kind == AlertRecapKind.TRAFFIC_CAMERA
                    }
                }
                val eventTimestamp = activeRadar?.timestampMs?.takeIf { it > 0L }
                    ?: duplicateCamEntry?.timestampMs
                    ?: activeCamAlert?.announcedAtMs?.takeIf { it > 0L }
                    ?: nowMs
                val created = AlertRecapEvent(
                    id = targetId,
                    kind = AlertRecapKind.MRCD_CORROBORATED_RLC,
                    band = activeRadar?.band ?: RadarBand.MRCD,
                    frequencyMhz = activeRadar?.frequencyMhz
                        ?: Bogey.normalizeGhzToMhz(activeRadar?.frequencyGhz),
                    cameraType = duplicateCamEntry?.cameraType
                        ?: activeCam?.type
                        ?: TrafficCameraType.RED_LIGHT_CAMERA,
                    roadName = duplicateCamEntry?.roadName?.takeIf { it.isNotBlank() }
                        ?: activeCam?.roadName?.trim()?.takeIf { it.isNotBlank() }
                        ?: currentRoad,
                    directionLabel = activeRadar?.direction
                        ?.takeIf { it != RadarDirection.UNKNOWN }
                        ?.displayName
                        .orEmpty(),
                    timestampMs = eventTimestamp,
                    isCorroboratedRlc = true
                )
                alertRecapRing.add(0, created)
                val referenceNowMs = alertRecapRing.maxOfOrNull { it.timestampMs } ?: eventTimestamp
                alertRecapRing.removeAll { entry ->
                    referenceNowMs >= entry.timestampMs &&
                        (referenceNowMs - entry.timestampMs) > ALERT_RECAP_RETENTION_MS
                }
                alertRecapRing.sortByDescending { it.timestampMs }
                while (alertRecapRing.size > ALERT_RECAP_RING_MAX_ENTRIES) {
                    alertRecapRing.removeAt(alertRecapRing.lastIndex)
                }
            }
            snapshotToPublish = alertRecapRing.toList()
        }
        snapshotToPublish?.let { _alertRecapEvents.value = it }
    }

    internal fun currentSettingsVersion(): Long = settingsMutationVersion.get()

    internal fun resolveEffectiveProfileForSettingsProjection(
        activeProfile: VehicleProfile = _activeVehicleProfile.value,
        connectedIdentity: VehicleIdentity? = _connectedVehicleIdentity.value,
        profiles: Map<String, VehicleProfile> = _vehicleProfiles.value
    ): VehicleProfile? {
        return if (connectedIdentity != null || !activeProfile.isStandaloneDefault) {
            activeProfile
        } else {
            profiles[VehicleProfile.DEFAULT_STANDALONE_ID]
                ?: profiles[VehicleProfile.PRESET_MACH_E_ID]
                ?: profiles.values.firstOrNull()
        }
    }

    internal fun projectProfileAppearanceOntoSettings(
        saved: RadarHudSettings,
        profile: VehicleProfile
    ): RadarHudSettings {
        val appearance = profile.toAvatarAppearance()
        return saved.copy(
            vehicleAvatarModel = appearance.model,
            vehiclePaintColor = appearance.paintColor,
            vehicleStripeStyle = appearance.effectiveStripeStyle,
            mustangBodyStyle = appearance.mustangBodyStyle,
            convertibleSoftTopColor = appearance.convertibleSoftTopColor,
            convertibleInteriorColor = appearance.convertibleInteriorColor,
            convertibleRoofMode = appearance.convertibleRoofMode,
            convertibleMinTempF = appearance.clampedConvertibleMinTempF,
            flexRoofFinish = appearance.flexRoofFinish,
            flexRoofRails = appearance.flexRoofRails,
            lucidRoofStyle = appearance.lucidRoofStyle,
            lucidRoofArchTrim = appearance.lucidRoofArchTrim,
            mysteryVehicleVariant = appearance.mysteryVehicleVariant,
            mysteryTestAnimationsEnabled = appearance.mysteryTestAnimationsEnabled,
            genericRoofStyle = appearance.genericRoofStyle,
            sunroofPanelType = appearance.sunroofPanelType,
            roofCargoBoxStyle = appearance.roofCargoBoxStyle,
            headlightTemp = appearance.headlightTemp,
            pickupCabStyle = appearance.pickupCabStyle,
            pickupBedLength = appearance.pickupBedLength,
            specialModEnabled = appearance.specialModEnabled,
            riderHelmetColor = appearance.riderHelmetColor,
            customBodyColorHex = appearance.customBodyColorHex,
            customStripeColorHex = appearance.customStripeColorHex,
            paintFinish = appearance.paintFinish,
            reactiveBrakeLightsEnabled = appearance.reactiveBrakeLightsEnabled,
            reactiveAlertHaloMode = appearance.reactiveAlertHaloMode,
            reactiveSlipstreamEnabled = appearance.reactiveSlipstreamEnabled,
            reactiveSlipstreamMinMph = appearance.clampedReactiveSlipstreamMinMph,
            clusterTelemetryMode = profile.clusterTelemetryMode
        )
    }

    internal fun preserveFresherInMemoryGpsFix(
        loaded: RadarHudSettings,
        currentInMemory: RadarHudSettings
    ): RadarHudSettings {
        val memLat = currentInMemory.lastValidGpsLat?.takeIf { it.isFinite() }
        val memLng = currentInMemory.lastValidGpsLng?.takeIf { it.isFinite() }
        if (memLat == null || memLng == null) return loaded
        if (loaded.lastValidGpsLat == memLat && loaded.lastValidGpsLng == memLng) return loaded
        return loaded.copy(
            lastValidGpsLat = memLat,
            lastValidGpsLng = memLng
        )
    }

    internal fun applyInternalSettingsProjection(
        transform: (RadarHudSettings) -> RadarHudSettings
    ): RadarHudSettings {
        var previous = _settings.value
        var applied = previous
        _settings.update { current ->
            previous = current
            transform(current).also { applied = it }
        }
        _driverModeProfiles.update { currentModeState ->
            DriverModeSilo.recordSettingsEdit(currentModeState, _settings.value)
        }
        if (previous.mapStyleMode != applied.mapStyleMode) {
            _mapStyleModeLiveData.setOrPost(applied.mapStyleMode)
        }
        if (previous.mapViewTheme != applied.mapViewTheme) {
            _mapViewThemeLiveData.setOrPost(applied.mapViewTheme)
        }
        val prevDark = resolveCurrentMapThemeDark(previous, _carDarkMode.value)
        val nextDark = resolveCurrentMapThemeDark(applied, _carDarkMode.value)
        refreshIntersectionThumbnailsForThemeIfNeeded(prevDark, nextDark)
        if (previous.clampedThinNavEtaDeadbandMinutes != applied.clampedThinNavEtaDeadbandMinutes) {
            refreshQuickRerouteCandidateDeltaFromCurrentState(applied.clampedThinNavEtaDeadbandMinutes)
        }
        return applied
    }

    internal fun updateLastValidGpsFixInMemory(lat: Double, lng: Double) {
        if (!lat.isFinite() || !lng.isFinite()) return
        val current = _settings.value
        if (current.lastValidGpsLat == lat && current.lastValidGpsLng == lng) return
        applyInternalSettingsProjection { settings ->
            if (settings.lastValidGpsLat == lat && settings.lastValidGpsLng == lng) {
                settings
            } else {
                settings.copy(lastValidGpsLat = lat, lastValidGpsLng = lng)
            }
        }
    }

    internal fun hydrateSettingsIfUnchanged(expectedVersion: Long, loaded: RadarHudSettings): Boolean {
        val targetVersion = expectedVersion + 1L
        if (!settingsMutationVersion.compareAndSet(expectedVersion, targetVersion)) {
            return false
        }
        val effectiveScale = if (topHudFontScaleHydrated) {
            TopHudFontScale.snap(_topHudFontScale.value)
        } else {
            TopHudFontScale.snap(loaded.topHudFontScale)
        }
        val effectivePlayCompliant = if (com.example.BuildConfig.IS_PLAY_STORE) {
            true
        } else if (playCompliantAaLayoutEnabledHydrated) {
            _playCompliantAaLayoutEnabled.value
        } else {
            loaded.playCompliantAaLayoutEnabled
        }
        val normalizedLoaded = loaded.copy(
            vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                model = loaded.vehicleAvatarModel,
                stripe = loaded.vehicleStripeStyle
            ),
            topHudFontScale = effectiveScale,
            playCompliantAaLayoutEnabled = effectivePlayCompliant
        )
        var previous = _settings.value
        var hydratedSnapshot: RadarHudSettings? = null
        _settings.update { current ->
            if (settingsMutationVersion.get() != targetVersion) {
                hydratedSnapshot = null
                return@update current
            }
            previous = current
            val withGps = preserveFresherInMemoryGpsFix(normalizedLoaded, current)
            val resolved = if (hasExplicitActiveVehicleProfile) {
                projectProfileAppearanceOntoSettings(withGps, _activeVehicleProfile.value)
            } else {
                withGps
            }
            hydratedSnapshot = resolved
            resolved
        }
        val applied = hydratedSnapshot
        if (applied == null || settingsMutationVersion.get() != targetVersion) {
            return false
        }
        if (!topHudFontScaleHydrated && _topHudFontScale.value != effectiveScale) {
            _topHudFontScale.value = effectiveScale
            _topHudFontScaleLiveData.setOrPost(effectiveScale)
        }
        if (!playCompliantAaLayoutEnabledHydrated && _playCompliantAaLayoutEnabled.value != effectivePlayCompliant) {
            _playCompliantAaLayoutEnabled.value = effectivePlayCompliant
            _playCompliantAaLayoutEnabledLiveData.setOrPost(effectivePlayCompliant)
        }
        _driverModeProfiles.update { currentModeState ->
            DriverModeSilo.recordSettingsEdit(currentModeState, _settings.value)
        }
        if (previous.mapStyleMode != applied.mapStyleMode) {
            _mapStyleModeLiveData.setOrPost(applied.mapStyleMode)
        }
        if (previous.mapViewTheme != applied.mapViewTheme) {
            _mapViewThemeLiveData.setOrPost(applied.mapViewTheme)
        }
        val prevDark = resolveCurrentMapThemeDark(previous, _carDarkMode.value)
        val nextDark = resolveCurrentMapThemeDark(applied, _carDarkMode.value)
        refreshIntersectionThumbnailsForThemeIfNeeded(prevDark, nextDark)
        if (previous.clampedThinNavEtaDeadbandMinutes != applied.clampedThinNavEtaDeadbandMinutes) {
            refreshQuickRerouteCandidateDeltaFromCurrentState(applied.clampedThinNavEtaDeadbandMinutes)
        }
        val curGauge = _telemetryGaugeState.value
        val syncedGauge = curGauge.copy(
            slotMode = applied.telemetrySlotMode,
            activeGauge = applied.activeTelemetryGauge,
            tripMode = applied.telemetryTripMode,
            showOnAndroidAuto = applied.showTelemetryGaugeOnAuto,
            cometTailSeconds = applied.gForceCometTailSeconds.coerceIn(
                TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
                TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
            ),
            calibrationLatOffsetG = applied.gForceCalibrationLatOffset,
            calibrationLongOffsetG = applied.gForceCalibrationLongOffset
        )
        if (syncedGauge != curGauge) {
            _telemetryGaugeState.value = syncedGauge
            _telemetryGaugeStateLiveData.setOrPost(syncedGauge)
            TelemetryRenderDataHub.notifyListeners()
        }
        return true
    }

    fun updateDriverModeState(state: DriverModeProfilesState) {
        _driverModeProfiles.value = state
        if (_driverMode.value != state.activeMode) {
            _driverMode.value = state.activeMode
            _driverModeLiveData.setOrPost(state.activeMode)
        }
    }

    fun updateDriverMode(mode: DriverMode) {
        if (_driverMode.value == mode && _driverModeProfiles.value.activeMode == mode) return
        val (nextState, nextSettings) = DriverModeSilo.applyModeSwitch(
            currentState = _driverModeProfiles.value,
            currentLiveSettings = _settings.value,
            targetMode = mode
        )
        updateDriverModeState(nextState)
        updateSettings(nextSettings)
    }

    fun updateSettings(newSettings: RadarHudSettings) {
        val prev = _settings.value
        val snappedTopScale = TopHudFontScale.snap(newSettings.topHudFontScale)
        val effectivePlayCompliant = if (com.example.BuildConfig.IS_PLAY_STORE) {
            true
        } else if (playCompliantAaLayoutEnabledHydrated &&
            newSettings.playCompliantAaLayoutEnabled == prev.playCompliantAaLayoutEnabled
        ) {
            _playCompliantAaLayoutEnabled.value
        } else {
            newSettings.playCompliantAaLayoutEnabled
        }
        val normalized = newSettings.copy(
            vehicleStripeStyle = VehicleStripeStyle.normalizeForModel(
                model = newSettings.vehicleAvatarModel,
                stripe = newSettings.vehicleStripeStyle
            ),
            topHudFontScale = snappedTopScale,
            playCompliantAaLayoutEnabled = effectivePlayCompliant
        )
        val clampedNormalized = normalized.copy(
            mapTileCacheMaxMb = normalized.clampedMapTileCacheMaxMb
        )
        val currentModeProfiles = _driverModeProfiles.value
        if (normalized == prev &&
            currentModeProfiles.enthusiastProfile == clampedNormalized &&
            currentModeProfiles.standardProfile == clampedNormalized
        ) {
            return
        }
        val prevDark = resolveCurrentMapThemeDark(prev, _carDarkMode.value)
        settingsMutationVersion.incrementAndGet()
        _settings.value = normalized
        if (_topHudFontScale.value != snappedTopScale) {
            _topHudFontScale.value = snappedTopScale
            _topHudFontScaleLiveData.setOrPost(snappedTopScale)
            topHudFontScaleHydrated = true
        }
        if (_playCompliantAaLayoutEnabled.value != effectivePlayCompliant) {
            _playCompliantAaLayoutEnabled.value = effectivePlayCompliant
            _playCompliantAaLayoutEnabledLiveData.setOrPost(effectivePlayCompliant)
            playCompliantAaLayoutEnabledHydrated = true
        }
        _driverModeProfiles.update { current ->
            DriverModeSilo.recordSettingsEdit(current, normalized)
        }
        if (prev.mapStyleMode != normalized.mapStyleMode) {
            _mapStyleModeLiveData.setOrPost(normalized.mapStyleMode)
        }
        if (prev.mapViewTheme != normalized.mapViewTheme) {
            _mapViewThemeLiveData.setOrPost(normalized.mapViewTheme)
        }
        val nextDark = resolveCurrentMapThemeDark(normalized, _carDarkMode.value)
        refreshIntersectionThumbnailsForThemeIfNeeded(prevDark, nextDark)
        if (prev.clampedThinNavEtaDeadbandMinutes != normalized.clampedThinNavEtaDeadbandMinutes) {
            refreshQuickRerouteCandidateDeltaFromCurrentState(normalized.clampedThinNavEtaDeadbandMinutes)
        }
        val curGauge = _telemetryGaugeState.value
        val syncedGauge = curGauge.copy(
            slotMode = normalized.telemetrySlotMode,
            activeGauge = normalized.activeTelemetryGauge,
            tripMode = normalized.telemetryTripMode,
            showOnAndroidAuto = normalized.showTelemetryGaugeOnAuto,
            cometTailSeconds = normalized.gForceCometTailSeconds.coerceIn(
                TelemetryGaugeState.MIN_COMET_TAIL_SECONDS,
                TelemetryGaugeState.MAX_COMET_TAIL_SECONDS
            ),
            calibrationLatOffsetG = normalized.gForceCalibrationLatOffset,
            calibrationLongOffsetG = normalized.gForceCalibrationLongOffset
        )
        if (syncedGauge != curGauge) {
            _telemetryGaugeState.value = syncedGauge
            _telemetryGaugeStateLiveData.setOrPost(syncedGauge)
            TelemetryRenderDataHub.notifyListeners()
        }
    }

    fun updateTelemetryGaugeState(state: TelemetryGaugeState) {
        if (state.isAltitudeLocked && state.currentAltitudeMeters != null) {
            updateCanonicalAltitudeMsl(state.currentAltitudeMeters)
        }
        if (_telemetryGaugeState.value == state) return
        _telemetryGaugeState.value = state
        _telemetryGaugeStateLiveData.setOrPost(state)
    }

    /**
     * Publishes the single fused Mean Sea Level (MSL) altitude source shared across the top-left
     * Free-Drive card, bottom-right altimeter gauge, and Phone HUD.
     */
    fun updateCanonicalAltitudeMsl(altitudeMeters: Double?) {
        val cleanMeters = altitudeMeters?.takeIf { it.isFinite() && it in -500.0..9_500.0 }
        val cleanFeet = cleanMeters?.let { kotlin.math.round(it * 3.2808399).toInt() }
        if (_canonicalAltitudeMslMeters.value != cleanMeters) {
            _canonicalAltitudeMslMeters.value = cleanMeters
            _canonicalAltitudeMslMetersLiveData.setOrPost(cleanMeters)
        }
        if (_canonicalAltitudeMslFeet.value != cleanFeet) {
            _canonicalAltitudeMslFeet.value = cleanFeet
            _canonicalAltitudeMslFeetLiveData.setOrPost(cleanFeet)
            val currentFreeDrive = _freeDriveLocationInfo.value
            if (currentFreeDrive.altitudeFeet != cleanFeet) {
                val synced = currentFreeDrive.copy(
                    altitudeFeet = cleanFeet,
                    updatedAtMs = System.currentTimeMillis()
                )
                _freeDriveLocationInfo.value = synced
                _freeDriveLocationInfoLiveData.setOrPost(synced)
            }
        }
    }

    fun updateTelemetryLogStorageStats(stats: com.example.service.TelemetryLogStorageStats) {
        if (_telemetryLogStorageStats.value == stats) return
        _telemetryLogStorageStats.value = stats
    }

    fun seedPersistedTelemetryBuckets(
        trip1: TelemetryGaugeBucket,
        trip2: TelemetryGaugeBucket
    ) {
        val cur = _telemetryGaugeState.value
        val next = cur.copy(
            trip1Bucket = if (cur.trip1Bucket.isEmpty()) trip1 else cur.trip1Bucket,
            trip2Bucket = if (cur.trip2Bucket.isEmpty()) trip2 else cur.trip2Bucket
        )
        TelemetryRenderDataHub.seedPersistedElevationProfiles(
            trip1Profile = next.trip1Bucket.elevationProfileMeters,
            trip2Profile = next.trip2Bucket.elevationProfileMeters
        )
        updateTelemetryGaugeState(next)
    }

    /**
     * Single-purpose swap between G-Force and Altimeter strictly when in [TelemetrySlotMode.BOTH].
     * Returns the newly active gauge face, or `null` (no-op) in single-gauge or `NONE` modes.
     */
    fun swapActiveTelemetryGaugeIfBoth(): ActiveTelemetryGauge? {
        val curSettings = _settings.value
        if (curSettings.telemetrySlotMode != TelemetrySlotMode.BOTH) return null
        val nextFace = curSettings.activeTelemetryGauge.toggled()
        updateSettings(curSettings.copy(activeTelemetryGauge = nextFace))
        return nextFace
    }

    fun setTelemetryTripMode(mode: TelemetryTripMode) {
        val curSettings = _settings.value
        if (curSettings.telemetryTripMode != mode) {
            updateSettings(curSettings.copy(telemetryTripMode = mode))
        }
    }

    fun resetTelemetryTripBucket(
        mode: TelemetryTripMode,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val cur = _telemetryGaugeState.value
        val cleared = TelemetryGaugeBucket()
        val next = when (mode) {
            TelemetryTripMode.LIVE -> cur.copy(
                liveBucket = cleared,
                liveAutoClearDeadlineMs = null,
                liveAutoClearReason = null,
                lastResetFeedback = "Live (L) gauge stats cleared",
                lastResetFeedbackMs = nowMs
            )
            TelemetryTripMode.TRIP_1 -> cur.copy(
                trip1Bucket = cleared,
                lastResetFeedback = "Trip 1 reset across G-Force & Altimeter",
                lastResetFeedbackMs = nowMs
            )
            TelemetryTripMode.TRIP_2 -> cur.copy(
                trip2Bucket = cleared,
                lastResetFeedback = "Trip 2 reset across G-Force & Altimeter",
                lastResetFeedbackMs = nowMs
            )
        }
        TelemetryRenderDataHub.clearElevationBucket(mode)
        updateTelemetryGaugeState(next)
        dispatch(RadarCommand.ResetTelemetryTripBucket(mode))
    }

    fun requestCalibrateGForceZero() {
        dispatch(RadarCommand.CalibrateGForceZero)
    }

    fun applyGForceCalibrationFeedback(
        latOffsetG: Double,
        longOffsetG: Double,
        feedback: String,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val curSettings = _settings.value
        updateSettings(
            curSettings.copy(
                gForceCalibrationLatOffset = latOffsetG,
                gForceCalibrationLongOffset = longOffsetG
            )
        )
        val cur = _telemetryGaugeState.value
        updateTelemetryGaugeState(
            cur.copy(
                calibrationLatOffsetG = latOffsetG,
                calibrationLongOffsetG = longOffsetG,
                lastCalibratedAtMs = nowMs,
                calibrationFeedback = feedback
            )
        )
    }

    fun notifyTelemetryTripEnded(
        reason: TelemetryTripEndReason,
        nowMs: Long = System.currentTimeMillis()
    ) {
        clearPassengerOverride()
        val cur = _telemetryGaugeState.value
        updateTelemetryGaugeState(
            cur.copy(
                liveAutoClearDeadlineMs = nowMs + TelemetryGaugeState.LIVE_AUTO_CLEAR_DELAY_MS,
                liveAutoClearReason = reason
            )
        )
        _performanceSummary.update { perf ->
            if (perf.tripBests.isNotEmpty() && !perf.isHoldingLastTrip) {
                perf.copy(isHoldingLastTrip = true)
            } else {
                perf
            }
        }
        dispatch(RadarCommand.NotifyTelemetryTripEnded(reason))
    }

    fun notifyTelemetryTripResumed() {
        val cur = _telemetryGaugeState.value
        if (cur.liveAutoClearDeadlineMs != null || cur.liveAutoClearReason != null) {
            updateTelemetryGaugeState(
                cur.copy(
                    liveAutoClearDeadlineMs = null,
                    liveAutoClearReason = null
                )
            )
        }
        dispatch(RadarCommand.NotifyTelemetryTripResumed)
    }

    fun updateDeadReckoningState(state: DeadReckoningState) {
        if (!state.isActive && _deadReckoningPreviewPath.value.isNotEmpty()) {
            updateDeadReckoningPreviewPath(emptyList())
        }
        if (_deadReckoningState.value == state) return
        _deadReckoningState.value = state
        _deadReckoningStateLiveData.setOrPost(state)
    }

    fun updateDeadReckoningPreviewPath(points: List<LatLngPoint>) {
        if (_deadReckoningPreviewPath.value == points) return
        _deadReckoningPreviewPath.value = points
        _deadReckoningPreviewPathLiveData.setOrPost(points)
    }

    fun updateCarHardwareSpeedMps(
        speedMps: Double?,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        if (_isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val clean = speedMps?.takeIf { it.isFinite() && it >= 0.0 }
        _carHardwareSpeedMps.value = clean
        _carHardwareSpeedSample.value = clean?.let {
            CarHardwareSpeedSample(speedMps = it, updatedAtMs = updatedAtMs)
        }
        if (clean != null) {
            updatePassengerMotionSpeedSample(
                speedMph = clean * 2.23693629,
                accuracyMeters = null,
                isCarHardwareSpeed = true,
                nowMs = updatedAtMs
            )
        } else {
            evaluatePassengerMotionLockStaleness(updatedAtMs)
        }
    }

    fun updateCarHardwareLocation(
        location: Location?,
        updatedAtMs: Long = System.currentTimeMillis()
    ) {
        if (_isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        val clean = location
            ?.takeIf { it.latitude.isFinite() && it.longitude.isFinite() }
            ?.let { Location(it) }
        synchronized(carHardwareLocationLock) {
            _carHardwareLocation.value = clean
            _carHardwareLocationSample.value = clean?.let {
                CarHardwareLocationSample(location = it, updatedAtMs = updatedAtMs)
            }
        }
    }

    /**
     * Computes a stable ~50 m spatial grid signature (`type + rounded lat/lng cell`) so a dismissed
     * WzSabre alert stays suppressed even if it momentarily drops out of a poll or returns with a
     * refreshed ID.
     */
    fun sabreAlertSpatialSignature(
        type: SabreAlertType?,
        lat: Double?,
        lng: Double?
    ): String? {
        if (type == null || lat == null || lng == null) return null
        if (!lat.isFinite() || !lng.isFinite()) return null
        if (lat == 0.0 && lng == 0.0) return null
        val cellLat = kotlin.math.round(lat / SABRE_DISMISS_GRID_CELL_DEGREES).toLong()
        val cellLng = kotlin.math.round(lng / SABRE_DISMISS_GRID_CELL_DEGREES).toLong()
        return "${type.name}:$cellLat:$cellLng"
    }

    fun sabreAlertSpatialSignature(alert: RoadAlert): String? =
        sabreAlertSpatialSignature(alert.type, alert.lat, alert.lng)

    private fun findKnownSabreAlertById(alertId: String): RoadAlert? {
        if (alertId.isBlank()) return null
        return _filteredSabreAlerts.value.firstOrNull { it.id == alertId }
            ?: _rawSabreAlerts.value.firstOrNull { it.id == alertId }
            ?: _driverReportedAlerts.value.firstOrNull { it.id == alertId }
    }

    fun isSabreAlertDismissed(alert: RoadAlert): Boolean {
        if (alert.id in _dismissedSabreIds.value) return true
        val sig = sabreAlertSpatialSignature(alert) ?: return false
        return sig in _dismissedSabreSignatures.value
    }

    fun isSabreAlertDismissed(
        alertId: String,
        type: SabreAlertType? = null,
        lat: Double? = null,
        lng: Double? = null
    ): Boolean {
        if (alertId.isNotBlank() && alertId in _dismissedSabreIds.value) return true
        val directSig = sabreAlertSpatialSignature(type, lat, lng)
        if (directSig != null && directSig in _dismissedSabreSignatures.value) return true
        val matchedAlert = findKnownSabreAlertById(alertId)
        if (matchedAlert != null) {
            val matchedSig = sabreAlertSpatialSignature(matchedAlert)
            if (matchedSig != null && matchedSig in _dismissedSabreSignatures.value) return true
        }
        return false
    }

    private fun clearDismissedSabreTracking() {
        synchronized(dismissedSabreLock) {
            dismissedSignatureByAlertId.clear()
            _dismissedSabreIds.value = emptySet()
            _dismissedSabreSignatures.value = emptySet()
        }
        _dismissedHotspotIds.value = emptySet()
    }

    fun updateActiveSabreBannerQueue(queue: List<ThreatBanner>) {
        val filtered = queue.filterNot { banner ->
            isSabreAlertDismissed(alertId = banner.id, type = banner.sabreAlertType)
        }
        _activeSabreBannerQueue.value = filtered
        val head = filtered.firstOrNull()
        if (_activePersistentSabreBanner.value != head) {
            _activePersistentSabreBanner.value = head
            _activePersistentSabreBannerLiveData.setOrPost(head)
        }
    }

    /**
     * Trip-scoped single-tap WzSabre dismissal: records both [alert.id] and its ~50 m spatial
     * signature, silences any active Waze TTS/chime without starting a 30s radar mute countdown,
     * removes the alert (and any co-located duplicate IDs) from the active Waze banner queue and
     * threat UI state, and preserves the underlying alert in [_rawSabreAlerts] / [_filteredSabreAlerts]
     * so `RadarNavSurfaceController` keeps rendering its map marker grayed out until passed (`> 150 ft`)
     * or expired.
     */
    fun dismissSabreAlert(
        alert: RoadAlert,
        nowMs: Long = System.currentTimeMillis()
    ): ThreatBanner? = dismissSabreAlert(
        alertId = alert.id,
        type = alert.type,
        lat = alert.lat,
        lng = alert.lng,
        nowMs = nowMs
    )

    fun dismissSabreAlert(
        alertId: String,
        type: SabreAlertType? = null,
        lat: Double? = null,
        lng: Double? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ThreatBanner? {
        val matchedAlert = findKnownSabreAlertById(alertId)
        val resolvedType = type ?: matchedAlert?.type
        val resolvedLat = lat ?: matchedAlert?.lat
        val resolvedLng = lng ?: matchedAlert?.lng
        val signature = sabreAlertSpatialSignature(resolvedType, resolvedLat, resolvedLng)

        val idsToDismiss = LinkedHashSet<String>()
        if (alertId.isNotBlank()) {
            idsToDismiss.add(alertId)
        }
        if (signature != null) {
            for (candidate in _rawSabreAlerts.value) {
                if (sabreAlertSpatialSignature(candidate) == signature) {
                    idsToDismiss.add(candidate.id)
                }
            }
            for (candidate in _filteredSabreAlerts.value) {
                if (sabreAlertSpatialSignature(candidate) == signature) {
                    idsToDismiss.add(candidate.id)
                }
            }
        }

        synchronized(dismissedSabreLock) {
            if (idsToDismiss.isNotEmpty()) {
                _dismissedSabreIds.update { it + idsToDismiss }
            }
            if (signature != null) {
                _dismissedSabreSignatures.update { it + signature }
                idsToDismiss.forEach { id -> dismissedSignatureByAlertId[id] = signature }
            }
        }

        // Never engage 30s timed mute countdown for Waze dismissal; clear any stale mute entry
        // and immediately cut off any active Waze TTS/chime.
        if (idsToDismiss.isNotEmpty()) {
            _mutedAlertDeadlines.update { it - idsToDismiss }
        }
        dispatch(RadarCommand.SilenceAudio)
        appendLog("DISMISS", "Waze hazard dismissed for trip ($alertId)")

        val rawRemaining = _activeSabreBannerQueue.value.filterNot { banner ->
            banner.id in idsToDismiss ||
                isSabreAlertDismissed(alertId = banner.id, type = banner.sabreAlertType)
        }
        val queuedCount = (rawRemaining.size - 1).coerceAtLeast(0)
        val remaining = rawRemaining.map { b -> b.copy(queuedAlertsCount = queuedCount) }
        _activeSabreBannerQueue.value = remaining
        val nextBanner = remaining.firstOrNull()
        _activePersistentSabreBanner.value = nextBanner
        _activePersistentSabreBannerLiveData.setOrPost(nextBanner)

        val currentBannerEvent = _activeThreatEvent.value
        if (currentBannerEvent != null &&
            currentBannerEvent.isSabreAlert &&
            (currentBannerEvent.id in idsToDismiss ||
                isSabreAlertDismissed(alertId = currentBannerEvent.id, type = currentBannerEvent.sabreAlertType))
        ) {
            _activeThreatEvent.setOrPost(nextBanner)
        }

        val currentThreatUi = _activeThreatUiState.value
        val remainingRanked = currentThreatUi.rankedThreats.filterNot { threat ->
            !threat.isRadar &&
                !threat.isHotspot &&
                (threat.id in idsToDismiss ||
                    isSabreAlertDismissed(alertId = threat.id, type = threat.sabreAlertType))
        }
        if (remainingRanked.size != currentThreatUi.rankedThreats.size) {
            val nextThreatUi = currentThreatUi.copy(
                primaryThreat = remainingRanked.firstOrNull(),
                rankedThreats = remainingRanked,
                additionalThreatsCount = (remainingRanked.size - 1).coerceAtLeast(0),
                updatedAtMs = nowMs
            )
            updateActiveThreatUiState(nextThreatUi)
        }
        return nextBanner
    }

    /**
     * Backwards-compatible entry point delegating single-tap WzSabre dismissal to [dismissSabreAlert].
     */
    fun dismissSabreAlertOnTap(
        alertId: String,
        nowMs: Long = System.currentTimeMillis()
    ): ThreatBanner? = dismissSabreAlert(alertId = alertId, nowMs = nowMs)

    /**
     * Clears alerts that the vehicle has passed (`bearing delta > 100°` & `distance > 150 ft`),
     * removing their pinned map markers, dismissed tracking IDs/spatial signatures, and active HUD banner.
     */
    fun markSabreAlertsPassed(passedIds: Set<String>) {
        if (passedIds.isEmpty()) return
        val signaturesForPassed = LinkedHashSet<String>()
        for (alert in _rawSabreAlerts.value) {
            if (alert.id in passedIds) {
                sabreAlertSpatialSignature(alert)?.let { signaturesForPassed.add(it) }
            }
        }
        for (alert in _filteredSabreAlerts.value) {
            if (alert.id in passedIds) {
                sabreAlertSpatialSignature(alert)?.let { signaturesForPassed.add(it) }
            }
        }

        _rawSabreAlerts.update { list -> list.filterNot { it.id in passedIds } }
        _filteredSabreAlerts.update { list -> list.filterNot { it.id in passedIds } }
        _filteredSabreAlertsLiveData.setOrPost(_filteredSabreAlerts.value)

        synchronized(dismissedSabreLock) {
            passedIds.forEach { id ->
                dismissedSignatureByAlertId.remove(id)?.let { signaturesForPassed.add(it) }
            }
            _dismissedSabreIds.update { it - passedIds }
            if (signaturesForPassed.isNotEmpty()) {
                val stillReferencedSigs = dismissedSignatureByAlertId.values.toHashSet()
                val sigsToClear = signaturesForPassed.filterTo(LinkedHashSet()) { it !in stillReferencedSigs }
                if (sigsToClear.isNotEmpty()) {
                    _dismissedSabreSignatures.update { it - sigsToClear }
                }
            }
        }

        val remaining = _activeSabreBannerQueue.value.filterNot { it.id in passedIds }
        _activeSabreBannerQueue.value = remaining
        val nextBanner = remaining.firstOrNull()
        if (_activePersistentSabreBanner.value != nextBanner) {
            _activePersistentSabreBanner.value = nextBanner
            _activePersistentSabreBannerLiveData.setOrPost(nextBanner)
        }
    }

    /**
     * Atomically publishes the unified [ActiveThreatUiState] and synchronizes the shared
     * [EnforcementRiskState] so the Priority Alert Card, Telemetry Footer, and RISK badge
     * always render from the exact same threat list and distance calculation.
     */
    fun updateActiveThreatUiState(state: ActiveThreatUiState) {
        val prev = _activeThreatUiState.value
        val sameThreatUi = state.copy(
            updatedAtMs = prev.updatedAtMs,
            enforcementRisk = state.enforcementRisk.copy(updatedAtMs = prev.enforcementRisk.updatedAtMs)
        ) == prev
        if (!sameThreatUi) {
            _activeThreatUiState.value = state
            _activeThreatUiStateLiveData.setOrPost(state)
        }
        val prevRisk = _enforcementRisk.value
        if (state.enforcementRisk.copy(updatedAtMs = prevRisk.updatedAtMs) != prevRisk) {
            _enforcementRisk.value = state.enforcementRisk
            _enforcementRiskLiveData.setOrPost(state.enforcementRisk)
        }
        val carPoint = _currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
        val rankedSabreMilesById = state.rankedThreats
            .filter { it.isSabreAlert && it.distanceMiles != null }
            .associate { it.id to it.distanceMiles!! }
        if (_filteredSabreAlerts.value.isNotEmpty()) {
            val syncedFiltered = _filteredSabreAlerts.value
                .map { alert ->
                    val rankedMiles = rankedSabreMilesById[alert.id]
                    if (rankedMiles != null) {
                        if (kotlin.math.abs(alert.distanceMiles - rankedMiles) < 1e-7) alert else alert.copy(distanceMiles = rankedMiles)
                    } else {
                        ActiveThreatResolver.synchronizeAlertDistance(alert, carPoint)
                    }
                }
                .sortedBy { it.distanceMiles }
            if (syncedFiltered != _filteredSabreAlerts.value) {
                _filteredSabreAlerts.value = syncedFiltered
                _filteredSabreAlertsLiveData.setOrPost(syncedFiltered)
            }
        }
        if (_driverReportedAlerts.value.isNotEmpty() && carPoint != null) {
            val syncedDriver = ActiveThreatResolver.synchronizeAlerts(_driverReportedAlerts.value, carPoint)
            if (syncedDriver != _driverReportedAlerts.value) {
                _driverReportedAlerts.value = syncedDriver
            }
        }
    }

    /**
     * Handles tapping the unified Priority Alert Card:
     * - Active Radar: mutes radar for the configured window without hiding the radar lock.
     * - Waze/SABRE Police or Road Hazard: mutes & dismisses the alert and promotes the next queued threat.
     * - Historical Hotspot: dismisses the hotspot for the current approach and promotes the next threat.
     * - TomTom Incident: dismisses the incident and promotes the next threat.
     */
    fun dismissPrimaryThreatOnTap(
        item: ActiveThreatItem,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val current = _activeThreatUiState.value
        if (item.isRadar) {
            val isAlreadyMuted = item.isSilent ||
                isAlertMuted(item.id, nowMs) ||
                isUnifiedHudMuted(nowMs) ||
                RadarAdapterCoordinator.isHardwareDetectorMuted() ||
                _activeRadarAlert.value?.let { !it.isGhostTail && it.isMuted } == true
            if (isAlreadyMuted) {
                unmuteAllAndSyncHardware(nowMs)
                val updatedRanked = current.rankedThreats.map { threat ->
                    if (threat.id == item.id) {
                        threat.copy(isSilent = false, mutedRemainingSeconds = 0)
                    } else {
                        threat
                    }
                }
                val nextState = current.copy(
                    primaryThreat = updatedRanked.firstOrNull(),
                    rankedThreats = updatedRanked,
                    additionalThreatsCount = (updatedRanked.size - 1).coerceAtLeast(0),
                    updatedAtMs = nowMs
                )
                updateActiveThreatUiState(nextState)
                return "Radar unmuted"
            }
            val deadline = muteAlertOnTap(alertId = item.id, isRadar = true, nowMs = nowMs)
            val mutedSecs = (((deadline - nowMs) + 999L) / 1000L).toInt().coerceIn(1, 30)
            val updatedRanked = current.rankedThreats.map { threat ->
                if (threat.id == item.id) {
                    threat.copy(isSilent = true, mutedRemainingSeconds = mutedSecs)
                } else {
                    threat
                }
            }
            val nextState = current.copy(
                primaryThreat = updatedRanked.firstOrNull(),
                rankedThreats = updatedRanked,
                additionalThreatsCount = (updatedRanked.size - 1).coerceAtLeast(0),
                updatedAtMs = nowMs
            )
            updateActiveThreatUiState(nextState)
            return "Radar muted for ${mutedSecs}s"
        }

        val toastMessage = when {
            item.isSabreAlert -> {
                dismissSabreAlert(alertId = item.id, type = item.sabreAlertType, nowMs = nowMs)
                "Hazard dismissed"
            }
            item.isHotspot -> {
                _dismissedHotspotIds.update { it + item.id }
                val activeSpot = _activeHotspotAlert.value
                if (activeSpot != null && "hotspot_${activeSpot.cluster.id}" == item.id) {
                    updateActiveHotspotAlert(null)
                }
                "Hotspot dismissed"
            }
            else -> {
                dismissSabreAlert(alertId = item.id, type = item.sabreAlertType, nowMs = nowMs)
                "Hazard dismissed"
            }
        }

        val remaining = current.rankedThreats.filterNot { it.id == item.id }
        val nextState = current.copy(
            primaryThreat = remaining.firstOrNull(),
            rankedThreats = remaining,
            additionalThreatsCount = (remaining.size - 1).coerceAtLeast(0),
            updatedAtMs = nowMs
        )
        updateActiveThreatUiState(nextState)
        return toastMessage
    }

    fun updateCarDarkMode(isDark: Boolean) {
        val prevDark = resolveCurrentMapThemeDark(_settings.value, _carDarkMode.value)
        _carDarkMode.value = isDark
        _carDarkModeLiveData.setOrPost(isDark)
        val nextDark = resolveCurrentMapThemeDark(_settings.value, isDark)
        refreshIntersectionThumbnailsForThemeIfNeeded(prevDark, nextDark)
    }

    fun updateActiveTrip(trip: ActiveTripTelemetry) {
        val prev = _activeTrip.value
        _activeTrip.value = trip
        if (_isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        if (trip.distanceMeters == prev.distanceMeters &&
            trip.isActive == prev.isActive &&
            trip.startedAtMs == prev.startedAtMs
        ) {
            return
        }
        val nonDistanceStateChanged =
            trip.isActive != prev.isActive || trip.startedAtMs != prev.startedAtMs
        synchronized(evTelemetryLock) {
            val tripMiles = trip.distanceMiles.coerceAtLeast(0.0)
            val (nextAccumMiles, nextObservedTripMiles) = advanceEvSessionMiles(
                accumulatedMiles = evSessionAccumulatedMiles,
                lastObservedTripMiles = evLastObservedTripMiles,
                currentTripMiles = tripMiles
            )
            evSessionAccumulatedMiles = nextAccumMiles
            evLastObservedTripMiles = nextObservedTripMiles

            var baselineAnchoredNow = false
            if (evTripStartBatteryPercent == null && rawCarBatteryPercent != null && trip.isActive) {
                evTripStartBatteryPercent = rawCarBatteryPercent
                evTripStartDistanceMiles = evSessionAccumulatedMiles
                evLastBatteryPercent = rawCarBatteryPercent
                baselineAnchoredNow = true
                if (evRecentEfficiencySamples.isEmpty()) {
                    appendEvEfficiencySampleLocked(
                        sessionDistanceMiles = evSessionAccumulatedMiles,
                        batteryPercent = rawCarBatteryPercent,
                        timestampMs = rawCarEnergyUpdatedAtMs,
                        rangeRemainingMeters = rawCarRangeRemainingMeters
                    )
                }
            }
            if (trip.startedAtMs > 0L) {
                evLastTripStartedAtMs = trip.startedAtMs
            }
            val milesSinceLastRecompute =
                kotlin.math.abs(evSessionAccumulatedMiles - evLastRecomputedSessionMiles)
            if (nonDistanceStateChanged ||
                baselineAnchoredNow ||
                (milesSinceLastRecompute + 1e-9) >= EV_TRIP_RECOMPUTE_MIN_DELTA_MILES
            ) {
                recomputeEvTelemetryLocked()
            }
        }
    }

    fun setR8Muted(muted: Boolean, dispatchHardwareCommand: Boolean = true) {
        val nowMs = System.currentTimeMillis()
        if (!muted) {
            val conn = _unidenConnectionState.value
            val wasMuted = _r8Muted.value ||
                RadarAdapterCoordinator.isManualMuteLatched() ||
                RadarAdapterCoordinator.isHardwareDetectorMuted() ||
                isInstantMuteActive(nowMs) ||
                isAutoMuteHoldActive(nowMs) ||
                _mutedAlertDeadlines.value.values.any { it > nowMs } ||
                (conn is UnidenConnectionState.Connected && conn.isMuted)
            _manualMuteUntilMs.value = null
            cancelInstantMute()
            clearAutoMuteHold()
            clearMutedAlertDeadlines()
            clearManualAlertSuppressionReason()
            _detectorHardwareMuteReason.value = null
            syncActiveAlertMuteFlag(false)
            if (dispatchHardwareCommand) {
                RadarAdapterCoordinator.openUnmuteHardwareGraceWindow(nowMs)
            } else {
                RadarAdapterCoordinator.clearManualMuteLatch()
            }
            updateR8MutedValue(false)
            syncConnectedMuteFlag(false)
            if (dispatchHardwareCommand && wasMuted) {
                val caps = _activeDetectorCapabilities.value
                if (conn is UnidenConnectionState.Connected && caps.supportsRemoteMute) {
                    RadarAdapterCoordinator.openPostMuteTxSilenceHoldoverIfAlertActive(expectedMuted = false, nowMs = nowMs)
                    dispatch(RadarCommand.SendDetectorCommand(DetectorCommand.Unmute))
                }
            }
        } else if (!_r8Muted.value) {
            if (dispatchHardwareCommand) {
                sendR8Mute(nowMs)
            } else {
                updateR8MutedValue(true)
                syncConnectedMuteFlag(true)
                syncActiveAlertMuteFlag(true)
            }
        }
    }

    fun saveAndResetTrip() {
        resetEvTripBaseline(clearEnergyReadings = false, reanchorFromCurrentBattery = false)
        dispatch(RadarCommand.SaveAndResetTrip)
    }

    fun updateVoiceState(state: VoiceListeningState) {
        _voiceState.value = state
        _voiceStateLiveData.setOrPost(state)
    }

    fun startVoiceRecognition() {
        dispatch(RadarCommand.StartVoiceRecognition)
    }

    fun stopVoiceRecognition() {
        dispatch(RadarCommand.StopVoiceRecognition)
    }

    fun submitVoiceTranscript(transcript: String) {
        dispatch(RadarCommand.ProcessVoiceTranscript(transcript))
    }

    fun formatDiagnosticActivityLogLine(entry: ActivityLogEntry): String {
        val tsFormatter = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val ts = tsFormatter.format(java.util.Date(entry.timestampMs))
        val level = if (entry.isWarning) "WARN" else "INFO"
        val cleanTag = entry.tag.replace('\r', ' ').replace('\n', ' ').trim()
        val safeMsg = runCatching {
            com.example.service.ApiKeyVault.redactSecrets(entry.message)
        }.getOrDefault(entry.message)
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
        return "[$ts] [$level] [$cleanTag] $safeMsg"
    }

    fun appendLog(tag: String, message: String, isWarning: Boolean = false) {
        val safeMessage = runCatching {
            com.example.service.ApiKeyVault.redactSecrets(message)
        }.getOrDefault(message)
        if (com.example.service.AppActivityLogger.isBanditCh19LogEntry(tag, safeMessage)) {
            return
        }
        val entry = ActivityLogEntry(tag = tag, message = safeMessage, isWarning = isWarning)
        val formattedLine = formatDiagnosticActivityLogLine(entry)
        synchronized(diagnosticActivityRingLock) {
            if (diagnosticActivityRing.size >= DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES) {
                diagnosticActivityRing.removeFirst()
            }
            diagnosticActivityRing.addLast(entry)
            com.example.service.AppActivityLogger.appendLineAsync(formattedLine)
        }
        _activityLog.update { current ->
            (listOf(entry) + current).take(40)
        }
    }

    /**
     * Returns an immutable chronological (oldest-to-newest) snapshot of up to
     * [DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES] (1500) captured activity log entries for
     * diagnostic bundle exports.
     */
    fun snapshotDiagnosticActivityLog(): List<ActivityLogEntry> =
        synchronized(diagnosticActivityRingLock) {
            diagnosticActivityRing.toList()
        }

    /**
     * Clears the in-memory 1500-entry diagnostic activity ring buffer (used by diagnostics/tests).
     */
    fun clearDiagnosticActivityLog() {
        synchronized(diagnosticActivityRingLock) {
            diagnosticActivityRing.clear()
        }
    }

    /**
     * Formats [entries] into a deterministic UTC plain-text diagnostic activity log report.
     */
    fun formatDiagnosticActivityLogText(
        entries: List<ActivityLogEntry> = snapshotDiagnosticActivityLog()
    ): String {
        val safeEntries = entries.filterNot {
            com.example.service.AppActivityLogger.isBanditCh19LogEntry(it.tag, it.message)
        }
        if (safeEntries.isEmpty()) {
            return "=== RadarHUD App Activity Log (0/$DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES) ===\nNo app activity log entries recorded."
        }
        return buildString {
            appendLine("=== RadarHUD App Activity Log (${safeEntries.size}/$DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES) ===")
            safeEntries.forEach { entry ->
                appendLine(formatDiagnosticActivityLogLine(entry))
            }
        }.trimEnd()
    }

    fun syncHardwareMuteState(hardwareMuted: Boolean, nowMs: Long = System.currentTimeMillis()) =
        RadarAdapterCoordinator.syncHardwareMuteState(hardwareMuted, nowMs)

    fun sendR8Mute(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback =
        RadarAdapterCoordinator.sendR8Mute(nowMs)

    fun disarmLaserJammer(): R8CommandFeedback =
        RadarAdapterCoordinator.sendLaserJammerDisarm()

    fun toggleUnifiedHudMute(nowMs: Long = System.currentTimeMillis()): R8CommandFeedback =
        RadarAdapterCoordinator.toggleUnifiedHudMute(nowMs)

    fun sendR8UserMark(): R8CommandFeedback =
        RadarAdapterCoordinator.sendR8UserMark()

    fun clearR8CommandFeedback() {
        _lastR8CommandFeedback.value = null
    }

    fun startBleScan() {
        dispatch(RadarCommand.StartBleScan)
    }

    fun startSessionDetectorScan() {
        dispatch(RadarCommand.StartSessionDetectorScan)
    }

    fun stopBleScan() {
        dispatch(RadarCommand.StopBleScan)
    }

    fun updateRecentDestinations(list: List<RouteDestination>) {
        _recentDestinations.value = list
        _recentDestinationsLiveData.setOrPost(list)
    }

    fun updateFavoriteDestinations(list: List<FavoriteDestination>) {
        val sorted = FavoriteDestinationsStore.sortFavorites(list)
        _favoriteDestinations.value = sorted
        _favoriteDestinationsLiveData.setOrPost(sorted)
    }

    fun sendDestinationToNavigation(context: Context, destination: RouteDestination) {
        bindAppContext(context)
        if (_isSimulationLoopActive.value) return
        if (!_serviceRunning.value) {
            RadarForegroundService.start(context.applicationContext)
        }
        startNavigation(destination)
    }

    /**
     * Opens a selected destination in Android Auto's zoomed-out Route Overview Preview mode,
     * calculating primary + alternative routes while deferring active turn-by-turn guidance
     * until the user taps "Go" or the 30-second motion auto-start countdown finishes.
     */
    fun openRouteOverviewPreview(context: Context, destination: RouteDestination) {
        bindAppContext(context)
        if (_isSimulationLoopActive.value) return
        if (!_serviceRunning.value) {
            RadarForegroundService.start(context.applicationContext)
        }
        val wasCompletedOrHolding = _tripCompleted.value || _performanceSummary.value.isHoldingLastTrip
        _tripCompleted.value = false
        _tripCompletedLiveData.setOrPost(false)
        _completedTripSummary.value = null
        _completedTripSummaryLiveData.setOrPost(null)
        if (wasCompletedOrHolding) {
            _performanceSummary.update { perf ->
                if (perf.isHoldingLastTrip || perf.tripBests.isNotEmpty() || perf.perVehicleTripBests.isNotEmpty()) {
                    perf.copy(
                        tripBests = emptyMap(),
                        perVehicleTripBests = emptyMap(),
                        isHoldingLastTrip = false
                    )
                } else {
                    perf
                }
            }
            _activeTrip.value = ActiveTripTelemetry(
                startedAtMs = System.currentTimeMillis(),
                destinationName = destination.name
            )
            preserveOrResetEvBaselineForRouteTransition(reanchorIfNotPreserved = true)
        }
        updateFasterRouteOffer(null)
        clearRoutingFallbackNotice()
        _shouldExitApp.value = false
        _routeOverviewPendingDestination.value = destination
        _routeOverviewPendingDestinationLiveData.setOrPost(destination)
        setClusterHandedOffToExternalNav(false)
        _activeDestination.value = destination
        dispatch(RadarCommand.SaveSelectedDestination(destination))
        dispatch(RadarCommand.NavigateToDestination(destination))
    }

    /**
     * Transitions the pending Route Overview Preview into full active turn-by-turn navigation
     * on the currently selected route alternative.
     */
    fun commitRouteOverviewToActiveNavigation() {
        if (_isSimulationLoopActive.value) return
        if (_routeOverviewPendingDestination.value == null) return
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        appendLog("NAV", "Started active navigation on route #${_selectedRouteIndex.value + 1}")
    }

    /**
     * Cancels an in-progress Android Auto Route Overview Preview without starting guidance.
     */
    fun cancelRouteOverviewPreview() {
        if (_isSimulationLoopActive.value) return
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        endActiveRouteEarly()
    }

    fun startNavigation(destination: RouteDestination) {
        if (_isSimulationLoopActive.value) return
        val wasCompletedOrHolding = _tripCompleted.value || _performanceSummary.value.isHoldingLastTrip
        _tripCompleted.value = false
        _tripCompletedLiveData.setOrPost(false)
        _completedTripSummary.value = null
        _completedTripSummaryLiveData.setOrPost(null)
        if (wasCompletedOrHolding) {
            _performanceSummary.update { perf ->
                if (perf.isHoldingLastTrip || perf.tripBests.isNotEmpty() || perf.perVehicleTripBests.isNotEmpty()) {
                    perf.copy(
                        tripBests = emptyMap(),
                        perVehicleTripBests = emptyMap(),
                        isHoldingLastTrip = false
                    )
                } else {
                    perf
                }
            }
            _activeTrip.value = ActiveTripTelemetry(
                startedAtMs = System.currentTimeMillis(),
                destinationName = destination.name
            )
        }
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        updateFasterRouteOffer(null)
        clearRoutingFallbackNotice()
        _shouldExitApp.value = false
        setClusterHandedOffToExternalNav(false)
        _activeDestination.value = destination
        preserveOrResetEvBaselineForRouteTransition(reanchorIfNotPreserved = true)
        notifyTelemetryTripResumed()
        dispatch(RadarCommand.SaveSelectedDestination(destination))
        dispatch(RadarCommand.NavigateToDestination(destination))
    }

    /**
     * Cleanly terminates the active route early (e.g. side-quest stop before destination)
     * without marking the driving session for app exit or disrupting Uniden R8 radar monitoring.
     */
    fun endActiveRouteEarly(allowDuringSimulationLoop: Boolean = false) {
        if (_isSimulationLoopActive.value && !allowDuringSimulationLoop) return
        setClusterHandedOffToExternalNav(false)
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        _activeDestination.value = null
        _activePitStop.value = null
        _activePitStopLiveData.setOrPost(null)
        _trafficSavingsNotice.value = null
        _trafficSavingsNoticeLiveData.setOrPost(null)
        updateFasterRouteOffer(null)
        clearRoutingFallbackNotice()
        _routePoints.value = emptyList()
        _routeTunnelPointRanges.value = emptyList()
        _routeAlternatives.value = emptyList()
        _routeAlternativesLiveData.setOrPost(emptyList())
        _selectedRouteIndex.value = 0
        _selectedRouteIndexLiveData.setOrPost(0)
        _navStepPreview.value = null
        _navStepPreviewLiveData.setOrPost(null)
        updateActiveRouteStepState(null, 0)
        clearActiveNavigationState()
        preserveOrResetEvBaselineForRouteTransition(reanchorIfNotPreserved = false)
        clearDismissedSabreTracking()
        dispatch(RadarCommand.StopGuidance)
        notifyTelemetryTripEnded(TelemetryTripEndReason.END_TRIP_ACTION)
        appendLog("NAV", "Ended active route early — radar monitoring active")
    }

    fun stopNavigation(markTripEnded: Boolean = true, allowDuringSimulationLoop: Boolean = false) {
        if (_isSimulationLoopActive.value && !allowDuringSimulationLoop) return
        val hadRoute = _activeDestination.value != null
        setClusterHandedOffToExternalNav(false)
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        _activeDestination.value = null
        _activePitStop.value = null
        _activePitStopLiveData.setOrPost(null)
        _trafficSavingsNotice.value = null
        _trafficSavingsNoticeLiveData.setOrPost(null)
        updateFasterRouteOffer(null)
        clearRoutingFallbackNotice()
        _routePoints.value = emptyList()
        _routeTunnelPointRanges.value = emptyList()
        _routeAlternatives.value = emptyList()
        _routeAlternativesLiveData.setOrPost(emptyList())
        _selectedRouteIndex.value = 0
        _selectedRouteIndexLiveData.setOrPost(0)
        _navStepPreview.value = null
        _navStepPreviewLiveData.setOrPost(null)
        updateActiveRouteStepState(null, 0)
        clearActiveNavigationState()
        val willMarkTripCompleted = markTripEnded && hadRoute
        if (!willMarkTripCompleted || _tripCompleted.value) {
            preserveOrResetEvBaselineForRouteTransition(reanchorIfNotPreserved = false)
        }
        clearDismissedSabreTracking()
        _performanceSummary.update { perf ->
            if (perf.tripBests.isNotEmpty() && !perf.isHoldingLastTrip) {
                perf.copy(isHoldingLastTrip = true)
            } else {
                perf
            }
        }
        dispatch(RadarCommand.StopGuidance)
        if (markTripEnded && hadRoute) {
            markTripCompleted(reason = "Navigation stopped", arrivedAtDestination = false)
        }
    }

    fun onCarConnected() {
        _carSessionActive.value = true
        _carWasConnectedInSession.value = true
        _shouldExitApp.value = false
        _userStoppedService.value = false
        resetPassengerMotionLockState()
        notifyTelemetryTripResumed()
    }

    fun onCarDisconnected() {
        val wasActive = _carSessionActive.value
        _carSessionActive.value = false
        markAaViewportDisconnected()
        resetPassengerMotionLockState()
        if (wasActive) {
            notifyTelemetryTripEnded(TelemetryTripEndReason.ANDROID_AUTO_DISCONNECT)
        }
        evaluateDisconnectAndExit()
    }

    fun publishCompletedTripSummary(summary: TripSummary) {
        _completedTripSummary.value = summary
        _completedTripSummaryLiveData.setOrPost(summary)
    }

    /**
     * Dismisses the unified Trip Summary overlay and guarantees any residual active trip/route
     * state is completely cleared with no secondary arrival cards remaining.
     */
    fun dismissCompletedTripSummary() {
        setClusterHandedOffToExternalNav(false)
        _completedTripSummary.value = null
        _completedTripSummaryLiveData.setOrPost(null)
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        _activeDestination.value = null
        _activePitStop.value = null
        _activePitStopLiveData.setOrPost(null)
        _trafficSavingsNotice.value = null
        _trafficSavingsNoticeLiveData.setOrPost(null)
        updateFasterRouteOffer(null)
        clearRoutingFallbackNotice()
        _routePoints.value = emptyList()
        _routeTunnelPointRanges.value = emptyList()
        _routeAlternatives.value = emptyList()
        _routeAlternativesLiveData.setOrPost(emptyList())
        _selectedRouteIndex.value = 0
        _selectedRouteIndexLiveData.setOrPost(0)
        _navStepPreview.value = null
        _navStepPreviewLiveData.setOrPost(null)
        updateActiveRouteStepState(null, 0)
        clearActiveNavigationState()
        _tripCompleted.value = false
        _tripCompletedLiveData.setOrPost(false)
        _corroboratedRlcPillActive.value = false
        _corroboratedRlcPillActiveLiveData.setOrPost(false)
        clearDismissedSabreTracking()
        dispatch(RadarCommand.StopGuidance)
    }

    fun markTripCompleted(
        reason: String = "Trip completed",
        destinationName: String? = null,
        arrivedAtDestination: Boolean = false
    ) {
        if (_tripCompleted.value && _activeDestination.value == null && !arrivedAtDestination) {
            evaluateDisconnectAndExit()
            return
        }
        val nowMs = System.currentTimeMillis()
        val tripSnapshot = _activeTrip.value
        val resolvedDestName = destinationName
            ?: _activeDestination.value?.name
            ?: tripSnapshot.destinationName

        val tripEvBatteryUsedPercent = synchronized(evTelemetryLock) {
            computeCurrentTripEvBatteryUsedPercentLocked().also { used ->
                pendingCompletedTripEvBatteryUsedPercent = used
            }
        }
        if (arrivedAtDestination && _settings.value.arrivalDebriefDurationSec > 0) {
            val rawCompletedRoute = if (tripSnapshot.completedRoutePoints.size >= 2) {
                tripSnapshot.completedRoutePoints
            } else {
                _routePoints.value
            }
            val cleanedCompletedRoute = if (rawCompletedRoute.size >= 4) {
                TomTomRoadSnapper.cleanPlannedRouteGeometry(rawCompletedRoute)
            } else {
                rawCompletedRoute
            }
            val originPt = cleanedCompletedRoute.firstOrNull()
            val destPt = _activeDestination.value?.let { LatLngPoint(it.lat, it.lng) }
                ?: _currentLocation.value?.let { LatLngPoint(it.latitude, it.longitude) }
                ?: cleanedCompletedRoute.lastOrNull()
            val arrivalSummary = TripSummary(
                id = UUID.randomUUID().toString(),
                startedAtMs = if (tripSnapshot.startedAtMs > 0L) tripSnapshot.startedAtMs else nowMs,
                endedAtMs = nowMs.coerceAtLeast(tripSnapshot.startedAtMs),
                distanceMiles = tripSnapshot.distanceMiles,
                averageSpeedMph = tripSnapshot.averageSpeedMph,
                maxSpeedMph = tripSnapshot.maxSpeedMph,
                radarAlertsCount = tripSnapshot.radarAlertsCount,
                hazardAlertsCount = tripSnapshot.hazardAlertsCount,
                speedTrapsCount = tripSnapshot.speedTrapsCount,
                destinationName = resolvedDestName,
                completedRoutePoints = cleanedCompletedRoute,
                encounterPins = tripSnapshot.encounterPins,
                originPoint = originPt,
                destinationPoint = destPt,
                evBatteryUsedPercent = tripEvBatteryUsedPercent
            )
            publishCompletedTripSummary(arrivalSummary)
        }

        _tripCompleted.value = true
        _tripCompletedLiveData.setOrPost(true)
        _activeDestination.value = null
        _routePoints.value = emptyList()
        _routeAlternatives.value = emptyList()
        _selectedRouteIndex.value = 0
        _navStepPreview.value = null
        _navStepPreviewLiveData.setOrPost(null)
        updateActiveRouteStepState(null, 0)
        clearActiveNavigationState()
        preserveOrResetEvBaselineForRouteTransition(reanchorIfNotPreserved = false)
        _trafficSavingsNotice.value = null
        _trafficSavingsNoticeLiveData.setOrPost(null)
        clearRoutingFallbackNotice()
        _corroboratedRlcPillActive.value = false
        _corroboratedRlcPillActiveLiveData.setOrPost(false)
        clearDismissedSabreTracking()
        appendLog("TRIP", reason)
        notifyTelemetryTripEnded(
            if (arrivedAtDestination) {
                TelemetryTripEndReason.DESTINATION_ARRIVAL
            } else {
                TelemetryTripEndReason.END_TRIP_ACTION
            }
        )
        dispatch(RadarCommand.SaveAndResetTrip)
        evaluateDisconnectAndExit()
    }

    fun requestEndTripAndExit() {
        if (_isSimulationLoopActive.value) return
        _tripCompleted.value = true
        _tripCompletedLiveData.setOrPost(true)
        _activeDestination.value = null
        _routePoints.value = emptyList()
        _routeAlternatives.value = emptyList()
        _selectedRouteIndex.value = 0
        _navStepPreview.value = null
        _navStepPreviewLiveData.setOrPost(null)
        updateActiveRouteStepState(null, 0)
        clearActiveNavigationState()
        _trafficSavingsNotice.value = null
        _trafficSavingsNoticeLiveData.setOrPost(null)
        clearRoutingFallbackNotice()
        _corroboratedRlcPillActive.value = false
        _corroboratedRlcPillActiveLiveData.setOrPost(false)
        clearDismissedSabreTracking()
        notifyTelemetryTripEnded(TelemetryTripEndReason.END_TRIP_ACTION)
        dispatch(RadarCommand.StopGuidance)
        dispatch(RadarCommand.FinishCarApp)
        triggerDisconnectAndExit()
    }

    private fun evaluateDisconnectAndExit() {
        if (_isSimulationLoopActive.value) return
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
        if (_isSimulationLoopActive.value) return
        _carWasConnectedInSession.value = false
        _shouldExitApp.value = true
        dispatch(RadarCommand.DisconnectAndExit)
    }

    fun acknowledgeExitHandled() {
        _shouldExitApp.value = false
    }

    fun requestDetourRoute() {
        if (_isSimulationLoopActive.value) return
        dispatch(RadarCommand.DetourRoute)
    }

    fun requestSelectRouteAlternative(index: Int) {
        if (_isSimulationLoopActive.value) return
        dispatch(RadarCommand.SelectRouteAlternative(index))
    }

    /**
     * Dispatches a local alternative-route cycle via [RadarCommand.SelectRouteAlternative] when
     * multiple [routeAlternatives] are available, honoring active rejected-corridor filtering.
     */
    fun cycleAlternativeRoute(): Boolean {
        if (_isSimulationLoopActive.value) return false
        val alternatives = _routeAlternatives.value
        if (alternatives.size <= 1) return false
        val nextIdx = com.example.service.NavigatorHolder.resolveNextAlternativeRouteIndex(
            alternatives = alternatives,
            activeIndex = _selectedRouteIndex.value
        ) ?: return false
        dispatch(RadarCommand.SelectRouteAlternative(nextIdx))
        return true
    }

    fun resetSessionLifecycleForTest() {
        hasExplicitActiveVehicleProfile = false
        _carSessionActive.value = false
        _carWasConnectedInSession.value = false
        synchronized(aaViewportDiagnosticsLock) {
            _aaViewportDiagnostics.value = null
        }
        clearCarVerticalAnchorPreview()
        resetCorridorSwapFence(resetSilentSwapGeneration = true)
        clearQuickRerouteCandidateDelta()
        clearQuickRerouteCycleDeltaNotice()
        clearAlertRecapEvents()
        appContext = null
        com.example.service.AppActivityLogger.unbindForTest()
        SettingsStore.resetLastSeenAaViewportPersisterForTest()
        resetPassengerMotionLockState()
        _tripCompleted.value = false
        _tripCompletedLiveData.setOrPost(false)
        _completedTripSummary.value = null
        _completedTripSummaryLiveData.setOrPost(null)
        _routeOverviewPendingDestination.value = null
        _routeOverviewPendingDestinationLiveData.setOrPost(null)
        _routeAlternatives.value = emptyList()
        _routeAlternativesLiveData.setOrPost(emptyList())
        _selectedRouteIndex.value = 0
        _selectedRouteIndexLiveData.setOrPost(0)
        _currentRoadName.value = null
        _currentRoadNameLiveData.setOrPost(null)
        _trafficIncidents.value = emptyList()
        _trafficIncidentsLiveData.setOrPost(emptyList())
        _favoriteEtas.value = emptyMap()
        _favoriteEtasLiveData.setOrPost(emptyMap())
        RadarAdapterCoordinator.resetMuteLatchForTest()
        _r8Muted.value = false
        publishMutedLiveData(false)
        _activeRadarAlert.value = null
        _activeRadarAlertLiveData.setOrPost(null)
        _activeThreatEvent.setOrPost(null)
        _activeAlertSuppressionReason.value = null
        _detectorHardwareMuteReason.value = null
        laserJammerReceiveOnlyLatched = false
        _laserJammerState.value = LaserJammerState.NONE
        _laserJammerStateLiveData.setOrPost(LaserJammerState.NONE)
        _activeBogeyCount.value = 0
        _activeTrackedBogeys.value = emptyList()
        _activeNormalizedBogeys.value = emptyList()
        _activeNormalizedBogeysLiveData.setOrPost(emptyList())
        _detectorAdapterState.value = DetectorAdapterState.DISCONNECTED
        _detectorAdapterStateLiveData.setOrPost(DetectorAdapterState.DISCONNECTED)
        _activeDetectorCapabilities.value = DetectorCapabilities.UNIDEN_R8
        _activeDetectorCapabilitiesLiveData.setOrPost(DetectorCapabilities.UNIDEN_R8)
        _activeInstantOn.value = false
        _lastR8CommandFeedback.value = null
        _shouldExitApp.value = false
        _activeDestination.value = null
        _activePitStop.value = null
        _activePitStopLiveData.setOrPost(null)
        _routePois.value = emptyList()
        _routePoisLiveData.setOrPost(emptyList())
        _trafficSavingsNotice.value = null
        _trafficSavingsNoticeLiveData.setOrPost(null)
        updateFasterRouteOffer(null)
        routingFallbackEventSeq.set(0L)
        clearRoutingFallbackNotice()
        updateActiveHotspotAlert(null)
        _instantMuteUntilMs.value = null
        _instantMuteUntilMsLiveData.setOrPost(null)
        _manualMuteUntilMs.value = null
        _autoMuteHoldUntilMs.value = null
        _mutedAlertDeadlines.value = emptyMap()
        _drivingEnvironmentMode.value = DrivingEnvironmentMode.CITY
        _drivingEnvironmentModeLiveData.setOrPost(DrivingEnvironmentMode.CITY)
        _currentRoadUseTags.value = emptyList()
        _visibleHeatmapBands.value = RadarBandFilterGroup.ALL_BANDS
        _heatmapFilterMode.value = HeatmapFilterMode.ALL
        _enforcementRisk.value = EnforcementRiskState()
        _enforcementRiskLiveData.setOrPost(EnforcementRiskState())
        _threatRouteSegments.value = emptyList()
        _threatRouteSegmentsLiveData.setOrPost(emptyList())
        _unidenAutomation.value = UnidenAutomationState()
        _unidenAutomationLiveData.setOrPost(UnidenAutomationState())
        _averageSpeedZone.value = AverageSpeedZoneState()
        _averageSpeedZoneLiveData.setOrPost(AverageSpeedZoneState())
        averageSpeedZoneTracker.clearZone()
        _pollingModeState.value = PollingModeState()
        _breadcrumbs7Day.value = emptyList()
        _breadcrumbs7DayLiveData.setOrPost(emptyList())
        _breadcrumbSegmentCount.value = 0
        _freeDriveLocationInfo.value = FreeDriveLocationInfo()
        _freeDriveLocationInfoLiveData.setOrPost(FreeDriveLocationInfo())
        _baseTrafficCameras = emptyList()
        _detectorGpsPois.value = emptyList()
        _detectorGpsPoisLiveData.setOrPost(emptyList())
        _trafficCameras.value = emptyList()
        _trafficCamerasLiveData.setOrPost(emptyList())
        _activeCameraAlert.value = null
        _activeCameraAlertLiveData.setOrPost(null)
        _corroboratedRlcPillActive.value = false
        _corroboratedRlcPillActiveLiveData.setOrPost(false)
        TrafficCameraRepository.promotedRlcCamerasProvider = { _promotedRlcCameras.value }
        _upcomingRoadControls.value = emptyList()
        _upcomingRoadControlsLiveData.setOrPost(emptyList())
        _gpsLossZones.value = emptyList()
        _gpsLossMuteState.value = GpsLossMuteState()
        _gpsLossMuteStateLiveData.setOrPost(GpsLossMuteState())
        _latchedMuteReason.value = null
        _activeStandaloneLockoutCue.value = null
        _activeStandaloneLockoutCueLiveData.setOrPost(null)
        _performanceSummary.value = PerformanceSummaryState()
        _speedSourceSnapshot.value = SpeedSourceSnapshot()
        _deadReckoningState.value = DeadReckoningState()
        _deadReckoningStateLiveData.setOrPost(DeadReckoningState())
        _deadReckoningPreviewPath.value = emptyList()
        _deadReckoningPreviewPathLiveData.setOrPost(emptyList())
        _carHardwareSpeedMps.value = null
        _carHardwareSpeedSample.value = null
        synchronized(carHardwareLocationLock) {
            _carHardwareLocation.value = null
            _carHardwareLocationSample.value = null
        }
        synchronized(evTelemetryLock) {
            _carHardwareIsElectric.value = null
            evLastRecomputedNavActive = false
            evLastRecomputedNavRemainingMeters = 0
            evLastRecomputedSessionMiles = 0.0
            pendingCompletedTripEvBatteryUsedPercent = null
            rawCarBatteryPercent = null
            rawCarRangeRemainingMeters = null
            rawCarEnergyIsLow = null
            rawCarEnergyUpdatedAtMs = 0L
            evTripStartBatteryPercent = null
            evTripStartDistanceMiles = 0.0
            evSessionAccumulatedMiles = 0.0
            evLastObservedTripMiles = 0.0
            evLastBatteryPercent = null
            evLastTripStartedAtMs = 0L
            evSmoothedArrivalPercent = null
            evSmoothedRecentWindowMiPerKwh = null
            evRecentEfficiencySamples = emptyList()
            evRecentEfficiencySamplesVersion = 0L
            evLastEvaluatedRecentSamplesVersion = -1L
            evCachedLastKnownSocByProfileId.clear()
            evCachedLastKnownSocUpdatedAtByProfileId.clear()
            evCachedRollingMiPerPctByProfileId.clear()
            _evTelemetryState.value = EvTelemetryState()
        }
        _activeTrip.value = ActiveTripTelemetry()
        _navStepPreview.value = null
        _navStepPreviewLiveData.setOrPost(null)
        _activeNavigationState.value = ActiveNavigationState.INACTIVE
        _activeNavigationStateLiveData.setOrPost(ActiveNavigationState.INACTIVE)
        synchronized(parkedVehiclePinsLock) {
            parkedVehiclePinsByVehicleId.clear()
            parkedVehiclePinsHydrated = false
            _parkedVehiclePin.value = null
            _parkedVehiclePinLiveData.setOrPost(null)
        }
        _homeGarageOrientationPromptVehicleId.value = null
        _clusterHandedOffToExternalNav.value = false
        _clusterHandedOffToExternalNavLiveData.setOrPost(false)
        _routeTunnelPointRanges.value = emptyList()
        _activeSabreBannerQueue.value = emptyList()
        _activePersistentSabreBanner.value = null
        _activePersistentSabreBannerLiveData.setOrPost(null)
        clearDismissedSabreTracking()
        consecutiveCrispGpsFixesForGarageRelease = 0
        _dismissedHotspotIds.value = emptySet()
        _activeThreatUiState.value = ActiveThreatUiState()
        _activeThreatUiStateLiveData.setOrPost(ActiveThreatUiState())
        _isSimulationLoopActive.value = false
        _isSimulationLoopActiveLiveData.setOrPost(false)
        _ephemeralSimulationEncounters.value = emptyList()
        _ephemeralSimulationEncountersLiveData.setOrPost(emptyList())
        synchronized(pendingNavCommandLock) {
            pendingColdStartCommands.clear()
        }
        lastTelemetryStatsLiveDataPublishedAtMs = 0L
        updateActiveRouteStepState(null, 0)
        resetBandDashboardState()
    }

    fun setClusterHandedOffToExternalNav(handedOff: Boolean) {
        if (_clusterHandedOffToExternalNav.value == handedOff) return
        _clusterHandedOffToExternalNav.value = handedOff
        _clusterHandedOffToExternalNavLiveData.setOrPost(handedOff)
    }

    fun updateRouteTunnelPointRanges(ranges: List<IntRange>) {
        _routeTunnelPointRanges.value = ranges
    }

    fun updateBreadcrumbs7Day(segments: List<RenderedBreadcrumbSegment>, rawCount: Int = segments.size) {
        _breadcrumbs7Day.value = segments
        _breadcrumbs7DayLiveData.setOrPost(segments)
        _breadcrumbSegmentCount.value = rawCount.coerceAtLeast(segments.size)
    }

    fun requestClearBreadcrumbs7Day() {
        dispatch(RadarCommand.ClearBreadcrumbs)
    }

    fun updateFreeDriveLocationInfo(info: FreeDriveLocationInfo) {
        if (_freeDriveLocationInfo.value == info) return
        _freeDriveLocationInfo.value = info
        _freeDriveLocationInfoLiveData.setOrPost(info)
    }

    private fun publishMergedTrafficCameras() {
        val merged = TrafficCameraRepository.mergedCachedAndLiveCameras(
            cachedCameras = _baseTrafficCameras,
            liveSabreAlerts = emptyList(),
            detectorGpsPois = _detectorGpsPois.value,
            promotedRlcCameras = _promotedRlcCameras.value
        )
        _trafficCameras.value = merged
        _trafficCamerasLiveData.setOrPost(merged)
    }

    fun cachedTrafficCameraCount(): Int = _baseTrafficCameras.size

    fun updateTrafficCameras(cameras: List<TrafficCamera>) {
        val persistent = cameras
            .filterNot {
                it.source.equals(TrafficCameraRepository.DETECTOR_GPS_SOURCE, ignoreCase = true) ||
                    it.id.startsWith("idea01_rlc_")
            }
            .map { cam ->
                if (cam.promotedFromRoadControlId != null) {
                    cam.copy(mrcdVerified = false, promotedFromRoadControlId = null)
                } else {
                    cam
                }
            }
        _baseTrafficCameras = persistent
        publishMergedTrafficCameras()
        val counts = TrafficCameraDbStatus.countsFromCameras(persistent)
        _trafficCameraDbStatus.update { current ->
            current.copy(
                speedCameraCount = counts.speedCameraCount,
                redLightCameraCount = counts.redLightCameraCount,
                combinedCameraCount = counts.combinedCameraCount,
                totalCameraCount = counts.totalCameraCount
            )
        }
    }

    fun updateLearnedRoadControls(controls: List<LearnedRoadControl>) {
        if (_learnedRoadControls.value == controls) return
        _learnedRoadControls.value = controls
    }

    fun updateCachedOsmRoadControls(controls: List<CachedOsmRoadControl>) {
        if (_cachedOsmRoadControls.value == controls) return
        _cachedOsmRoadControls.value = controls
    }

    fun updateUpcomingRoadControls(controls: List<UpcomingRoadControl>) {
        if (_upcomingRoadControls.value == controls) return
        _upcomingRoadControls.value = controls
        _upcomingRoadControlsLiveData.setOrPost(controls)
    }

    fun updateTrafficCameraDbStatus(status: TrafficCameraDbStatus) {
        val liveCameras = _baseTrafficCameras
        val current = _trafficCameraDbStatus.value
        val liveCounts = if (liveCameras.isNotEmpty()) {
            TrafficCameraDbStatus.countsFromCameras(liveCameras)
        } else {
            null
        }
        val merged = status.copy(
            speedCameraCount = liveCounts?.speedCameraCount ?: status.speedCameraCount,
            redLightCameraCount = liveCounts?.redLightCameraCount ?: status.redLightCameraCount,
            combinedCameraCount = liveCounts?.combinedCameraCount ?: status.combinedCameraCount,
            totalCameraCount = liveCounts?.totalCameraCount ?: status.totalCameraCount,
            cameraDownloadRadiusMi = RadarHudSettings.normalizeCameraDownloadRadiusMi(status.cameraDownloadRadiusMi),
            isRefreshing = current.isRefreshing,
            lastRefreshMessage = current.lastRefreshMessage,
            lastRefreshWasError = current.lastRefreshWasError,
            lastMirrorLabel = status.lastMirrorLabel
                ?: if (status.lastUpdatedMs > 0L) current.lastMirrorLabel else null,
            lastFailureSummary = status.lastFailureSummary ?: current.lastFailureSummary
        )
        if (current == merged) return
        _trafficCameraDbStatus.value = merged
    }

    fun updateTrafficCameraRefreshState(
        isRefreshing: Boolean,
        message: String? = null,
        isError: Boolean = false,
        mirrorLabel: String? = null,
        clearMirrorLabel: Boolean = false,
        failureSummary: String? = null,
        clearFailureSummary: Boolean = false
    ) {
        _trafficCameraDbStatus.update { current ->
            current.copy(
                isRefreshing = isRefreshing,
                lastRefreshMessage = message ?: if (isRefreshing) current.lastRefreshMessage else null,
                lastRefreshWasError = if (isRefreshing) false else isError,
                lastMirrorLabel = when {
                    clearMirrorLabel -> null
                    !mirrorLabel.isNullOrBlank() -> mirrorLabel
                    else -> current.lastMirrorLabel
                },
                lastFailureSummary = when {
                    clearFailureSummary || isRefreshing || !isError -> null
                    !failureSummary.isNullOrBlank() -> failureSummary
                    else -> current.lastFailureSummary
                }
            )
        }
    }

    fun updateHasCompletedFirstInstallSetup(completed: Boolean) {
        if (_hasCompletedFirstInstallSetup.value == completed) return
        _hasCompletedFirstInstallSetup.value = completed
    }

    fun requestConfirmRoadControl(
        controlId: String,
        controlType: RoadControlType? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        roadName: String? = null
    ) {
        dispatch(
            RadarCommand.ConfirmRoadControl(
                id = controlId,
                controlType = controlType,
                latitude = latitude,
                longitude = longitude,
                roadName = roadName
            )
        )
    }

    fun requestDismissRoadControl(controlId: String) {
        dispatch(RadarCommand.DismissRoadControl(controlId))
    }

    fun requestToggleRoadControlType(controlId: String) {
        dispatch(RadarCommand.ToggleRoadControlType(controlId))
    }

    fun requestSwitchRoadControlType(
        controlId: String,
        targetType: RoadControlType,
        latitude: Double? = null,
        longitude: Double? = null,
        roadName: String? = null
    ) {
        dispatch(
            RadarCommand.SwitchRoadControlType(
                id = controlId,
                targetType = targetType,
                latitude = latitude,
                longitude = longitude,
                roadName = roadName
            )
        )
    }

    fun requestTombstoneRoadControl(
        controlId: String,
        controlType: RoadControlType? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        roadName: String? = null
    ) {
        dispatch(
            RadarCommand.TombstoneRoadControl(
                id = controlId,
                controlType = controlType,
                latitude = latitude,
                longitude = longitude,
                roadName = roadName
            )
        )
    }

    fun requestDeleteRoadControl(controlId: String) {
        dispatch(RadarCommand.DeleteRoadControl(controlId))
    }

    fun requestClearLearnedRoadControls() {
        dispatch(RadarCommand.ClearLearnedRoadControls)
    }

    fun requestInsertManualRoadControl(
        controlType: RoadControlType,
        latitude: Double,
        longitude: Double,
        roadName: String? = null,
        headingDeg: Double? = null
    ) {
        dispatch(
            RadarCommand.InsertManualRoadControl(
                controlType = controlType,
                latitude = latitude,
                longitude = longitude,
                roadName = roadName,
                headingDeg = headingDeg
            )
        )
    }

    fun requestSyncOsmRoadControlsNow(forceRefresh: Boolean = true) {
        dispatch(RadarCommand.SyncOsmRoadControlsNow(forceRefresh = forceRefresh))
    }

    fun requestClearOsmRoadControlsCache() {
        dispatch(RadarCommand.ClearOsmRoadControlsCache)
    }

    fun requestSetTrafficLightRlcMrcdLockout(
        pin: HeatmapRoadControlPin,
        camera: TrafficCamera,
        enabled: Boolean,
        approachHeadingDeg: Double? = pin.headingDeg
    ) {
        dispatch(
            RadarCommand.SetTrafficLightRlcMrcdLockout(
                pin = pin,
                camera = camera,
                enabled = enabled,
                approachHeadingDeg = approachHeadingDeg
            )
        )
    }

    fun requestRefreshRegionalCamerasNow() {
        dispatch(RadarCommand.RefreshRegionalCamerasNow)
    }

    fun updateActiveCameraAlert(alert: ActiveCameraAlert?) {
        if (_activeCameraAlert.value == alert) return
        _activeCameraAlert.value = alert
        _activeCameraAlertLiveData.setOrPost(alert)
    }

    fun updatePromotedRlcCameras(cameras: List<TrafficCamera>) {
        if (_promotedRlcCameras.value == cameras) return
        _promotedRlcCameras.value = cameras
        _promotedRlcCamerasLiveData.setOrPost(cameras)
        publishMergedTrafficCameras()
    }

    fun updateDemotedRlcPromotions(entries: List<DemotedRlcPromotionEntry>) {
        if (_demotedRlcPromotions.value == entries) return
        _demotedRlcPromotions.value = entries
        _demotedRlcPromotionsLiveData.setOrPost(entries)
    }

    fun updateCorroboratedRlcPillActive(active: Boolean) {
        val changed = _corroboratedRlcPillActive.value != active
        if (changed) {
            _corroboratedRlcPillActive.value = active
            _corroboratedRlcPillActiveLiveData.setOrPost(active)
        }
        if (active) {
            upgradeActiveMrcdRecapEventToCorroboratedRlc()
        }
    }

    fun upsertPendingMrcdCameraSuggestion(suggestion: AutoMuteSuggestion) {
        _pendingMrcdCameraSuggestions.update { current ->
            val filtered = current.filterNot {
                it.id == suggestion.id ||
                    it.fingerprintKey == suggestion.fingerprintKey ||
                    (suggestion.linkedCameraId != null &&
                        it.linkedCameraId == suggestion.linkedCameraId &&
                        it.band == suggestion.band)
            }
            (listOf(suggestion) + filtered).take(20)
        }
    }

    fun removePendingMrcdCameraSuggestion(idOrFingerprint: String) {
        if (idOrFingerprint.isBlank()) return
        _pendingMrcdCameraSuggestions.update { current ->
            current.filterNot {
                it.id == idOrFingerprint ||
                    it.fingerprintKey == idOrFingerprint ||
                    it.linkedCameraId == idOrFingerprint
            }
        }
    }

    fun clearPendingMrcdCameraSuggestions() {
        _pendingMrcdCameraSuggestions.value = emptyList()
    }

    fun updateGpsLossZones(zones: List<GpsLossZone>) {
        if (_gpsLossZones.value == zones) return
        _gpsLossZones.value = zones
    }

    fun updateGpsLossMuteState(state: GpsLossMuteState) {
        val isSimActive = _isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        val gatedState = if (
            !isSimActive &&
            (state.shouldPromptSaveZone || (state.isGpsLost && !state.isMutedForGpsLoss)) &&
            hasLivePhoneGnssFix()
        ) {
            GpsLossMuteState()
        } else {
            state
        }
        val prevState = _gpsLossMuteState.value
        if (prevState == gatedState) return
        if (gatedState.isMutedForGpsLoss && !prevState.isMutedForGpsLoss) {
            consecutiveCrispGpsFixesForGarageRelease = 0
        }
        _gpsLossMuteState.value = gatedState
        _gpsLossMuteStateLiveData.setOrPost(gatedState)
    }

    fun updateActiveStandaloneLockoutCue(cue: StandaloneLockoutCue?) {
        if (_activeStandaloneLockoutCue.value == cue) return
        _activeStandaloneLockoutCue.value = cue
        _activeStandaloneLockoutCueLiveData.setOrPost(cue)
    }

    fun isGpsLossRadarMuteActive(): Boolean = _gpsLossMuteState.value.isMutedForGpsLoss

    fun updateLatchedMuteReason(reason: RadarMuteReason?) {
        if (_latchedMuteReason.value == reason) return
        _latchedMuteReason.value = reason
    }

    fun favoriteGarageMuteZoneId(favoriteId: String): String =
        "fav_garage_${favoriteId.trim()}"

    fun findGarageMuteZonesForFavorite(
        favorite: FavoriteDestination,
        zones: List<GpsLossZone> = _gpsLossZones.value
    ): List<GpsLossZone> {
        if (zones.isEmpty()) return emptyList()
        val deterministicId = favoriteGarageMuteZoneId(favorite.id)
        val anchor = favorite.toRoutingDestination()
        val anchorPt = LatLngPoint(anchor.lat, anchor.lng)
        val basePt = LatLngPoint(favorite.destination.lat, favorite.destination.lng)
        val checkBase = basePt.lat.isFinite() && basePt.lng.isFinite()
        val checkAnchor = anchorPt.lat.isFinite() && anchorPt.lng.isFinite()
        return zones.filter { zone ->
            if (zone.id == deterministicId) return@filter true
            if (!zone.entryLat.isFinite() || !zone.entryLng.isFinite()) return@filter false
            val radius = zone.radiusMeters.takeIf { it.isFinite() && it > 0.0 }
                ?: com.example.service.GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS
            val zonePt = LatLngPoint(zone.entryLat, zone.entryLng)
            (checkAnchor && com.example.sabre.AheadFilter.haversineMeters(anchorPt, zonePt) <= radius) ||
                (checkBase && com.example.sabre.AheadFilter.haversineMeters(basePt, zonePt) <= radius)
        }
    }

    fun hasEnabledGarageMuteZoneForFavorite(
        favorite: FavoriteDestination,
        zones: List<GpsLossZone> = _gpsLossZones.value
    ): Boolean = findGarageMuteZonesForFavorite(favorite, zones).any { it.enabled }

    fun hasEnabledGarageMuteZoneAt(
        lat: Double,
        lng: Double,
        zones: List<GpsLossZone> = _gpsLossZones.value
    ): Boolean {
        if (!lat.isFinite() || !lng.isFinite()) return false
        val pt = LatLngPoint(lat, lng)
        return zones.any { zone ->
            zone.enabled &&
                zone.entryLat.isFinite() &&
                zone.entryLng.isFinite() &&
                zone.radiusMeters.isFinite() &&
                zone.radiusMeters > 0.0 &&
                com.example.sabre.AheadFilter.haversineMeters(pt, LatLngPoint(zone.entryLat, zone.entryLng)) <= zone.radiusMeters
        }
    }

    fun requestConfirmSaveGpsLossZone(label: String? = null) {
        dispatch(RadarCommand.ConfirmSaveGpsLossZone(label))
    }

    fun requestDismissGpsLossPrompt() {
        dispatch(RadarCommand.DismissGpsLossPrompt)
    }

    fun requestToggleGpsLossZone(zoneId: String, enabled: Boolean) {
        dispatch(RadarCommand.ToggleGpsLossZone(zoneId, enabled))
    }

    fun requestDeleteGpsLossZone(zoneId: String) {
        dispatch(RadarCommand.DeleteGpsLossZone(zoneId))
    }

    fun requestToggleFavoriteGarageMuteZone(
        favorite: FavoriteDestination,
        enabled: Boolean,
        radiusMeters: Double = com.example.service.GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS
    ) {
        val anchor = favorite.toRoutingDestination()
        requestToggleFavoriteGarageMuteZone(
            favoriteId = favorite.id,
            label = favorite.label.ifBlank { favorite.slotType.displayLabel },
            lat = anchor.lat,
            lng = anchor.lng,
            enabled = enabled,
            radiusMeters = radiusMeters
        )
    }

    fun requestToggleFavoriteGarageMuteZone(
        favoriteId: String,
        label: String,
        lat: Double,
        lng: Double,
        enabled: Boolean,
        radiusMeters: Double = com.example.service.GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS
    ) {
        if (!lat.isFinite() || !lng.isFinite()) return
        val normalizedLabel = label.trim().ifEmpty { "Saved Favorite" }
        val safeRadius = radiusMeters.takeIf { it.isFinite() && it > 0.0 }
            ?: com.example.service.GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS
        dispatch(
            RadarCommand.ToggleFavoriteGarageMuteZone(
                favoriteId = favoriteId,
                label = normalizedLabel,
                lat = lat,
                lng = lng,
                enabled = enabled,
                radiusMeters = safeRadius
            )
        )
        // Optimistically mirror state if service collector is not yet attached so UI stays responsive
        if (!_serviceRunning.value) {
            val deterministicId = favoriteGarageMuteZoneId(favoriteId)
            val anchorPt = LatLngPoint(lat, lng)
            val currentZones = _gpsLossZones.value
            val updatedZones = if (enabled) {
                val existing = currentZones.firstOrNull { zone ->
                    zone.id == deterministicId ||
                        (zone.entryLat.isFinite() && zone.entryLng.isFinite() &&
                            com.example.sabre.AheadFilter.haversineMeters(
                                anchorPt,
                                LatLngPoint(zone.entryLat, zone.entryLng)
                            ) <= (zone.radiusMeters.takeIf { it.isFinite() && it > 0.0 } ?: safeRadius))
                }
                if (existing != null) {
                    currentZones.map { z -> if (z.id == existing.id) z.copy(enabled = true) else z }
                } else {
                    currentZones + GpsLossZone(
                        id = deterministicId,
                        label = "$normalizedLabel Garage Mute",
                        entryLat = lat,
                        entryLng = lng,
                        radiusMeters = safeRadius,
                        hitCount = 0,
                        enabled = true,
                        createdAtMs = System.currentTimeMillis(),
                        lastTriggeredAtMs = 0L
                    )
                }
            } else {
                currentZones.filterNot { zone ->
                    zone.id == deterministicId ||
                        (zone.entryLat.isFinite() && zone.entryLng.isFinite() &&
                            com.example.sabre.AheadFilter.haversineMeters(
                                anchorPt,
                                LatLngPoint(zone.entryLat, zone.entryLng)
                            ) <= (zone.radiusMeters.takeIf { it.isFinite() && it > 0.0 } ?: safeRadius))
                }
            }
            updateGpsLossZones(updatedZones)
        }
    }

    fun updatePerformanceSummary(summary: PerformanceSummaryState) {
        _performanceSummary.value = summary
    }

    fun requestResetPerformanceTrip() {
        _performanceSummary.update { perf ->
            if (perf.tripBests.isNotEmpty() || perf.perVehicleTripBests.isNotEmpty() || perf.isHoldingLastTrip) {
                perf.copy(
                    tripBests = emptyMap(),
                    perVehicleTripBests = emptyMap(),
                    tripSessionId = "",
                    isHoldingLastTrip = false
                )
            } else {
                perf
            }
        }
        dispatch(RadarCommand.ResetPerformanceTrip)
    }

    fun requestResetPerformanceMetric(
        metricType: PerformanceMetricType,
        vehicleId: String? = null
    ) {
        dispatch(RadarCommand.ResetPerformanceMetric(metricType = metricType, vehicleId = vehicleId))
    }

    fun requestClearPerformanceRecords(vehicleIds: Set<String>? = null) {
        dispatch(RadarCommand.ClearPerformanceRecords(vehicleIds = vehicleIds))
    }

    fun requestDeleteVehiclePerformanceRuns(vehicleIds: Set<String>) {
        if (vehicleIds.isEmpty()) return
        dispatch(RadarCommand.DeleteVehiclePerformanceRuns(vehicleIds = vehicleIds))
    }

    fun updateSpeedSourceSnapshot(snapshot: SpeedSourceSnapshot) {
        if (_speedSourceSnapshot.value == snapshot) return
        _speedSourceSnapshot.value = snapshot
    }

    fun updateResolvedSpeedAndLimit(
        speedMph: Double,
        speedLimitMph: Int?,
        snapshot: SpeedSourceSnapshot,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (_isSimulationLoopActive.value ||
            com.example.service.SelfModeDriveReplayEngine.isRunning.value ||
            com.example.service.SelfModeDriveReplayEngine.isSyntheticReplayActive()
        ) {
            return
        }
        if (speedMph.isFinite() &&
            (!_currentSpeedMph.value.isFinite() || kotlin.math.abs(_currentSpeedMph.value - speedMph) > 1e-4)
        ) {
            _currentSpeedMph.value = speedMph
            _currentSpeedMphLiveData.setOrPost(speedMph)
        }
        if (_speedLimitMph.value != speedLimitMph) {
            _speedLimitMph.value = speedLimitMph
            _speedLimitMphLiveData.setOrPost(speedLimitMph)
        }
        updateSpeedSourceSnapshot(snapshot)
        val currentLoss = _gpsLossMuteState.value
        val freshWheelMph = freshCarHardwareSpeedMph(nowMs)
        val currentLoc = _currentLocation.value
        val geofenceSpeedMph = listOfNotNull(
            freshWheelMph?.takeIf { it.isFinite() },
            speedMph.takeIf { it.isFinite() }
        ).maxOrNull()
        val hasRecoveryTrigger = com.example.service.GpsSignalLossMonitor.shouldAutoDismissGpsLoss(
            location = currentLoc,
            speedMph = speedMph,
            carHardwareSpeedMph = freshWheelMph
        )
        val isActiveSavedZoneMute = com.example.service.GpsSignalLossMonitor.isSavedGarageMuteActive(currentLoss)
        if (isActiveSavedZoneMute) {
            val crispLockAutoRelease = com.example.service.GpsSignalLossMonitor.shouldAutoReleaseGarageMuteForCrispLock(
                state = currentLoss,
                consecutiveCrispFixes = consecutiveCrispGpsFixesForGarageRelease
            )
            val isGpsDegradedOrLost = currentLoss.isGpsLost && !crispLockAutoRelease
            val advancedState = com.example.service.GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
                state = currentLoss,
                lat = currentLoc?.latitude,
                lng = currentLoc?.longitude,
                speedMph = geofenceSpeedMph,
                savedZones = _gpsLossZones.value,
                nowMs = nowMs,
                isGpsSignalDegradedOrLost = isGpsDegradedOrLost
            )
            if (advancedState != currentLoss) {
                updateGpsLossMuteState(advancedState)
            }
        } else if (
            (currentLoss.isGpsLost || currentLoss.shouldPromptSaveZone || currentLoss.isMutedForGpsLoss) &&
            hasRecoveryTrigger
        ) {
            updateGpsLossMuteState(GpsLossMuteState())
        }
    }

    private fun freshCarHardwareSpeedMph(nowMs: Long = System.currentTimeMillis()): Double? {
        val sample = _carHardwareSpeedSample.value ?: return null
        val ageMs = (nowMs - sample.updatedAtMs).coerceAtLeast(0L)
        if (ageMs > com.example.service.TunnelDeadReckoningEngine.CAR_SPEED_STALE_MS) return null
        return sample.speedMph.takeIf { it.isFinite() && it >= 0.0 }
    }

    fun triggerSabrePollNow() {
        dispatch(RadarCommand.PollSabreNow)
    }
}
