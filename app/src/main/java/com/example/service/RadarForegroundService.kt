package com.example.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import androidx.car.app.connection.CarConnection
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.EnforcementRiskEngine
import com.example.heatmap.HeatmapClusterEngine
import com.example.lockout.LockoutEngine
import com.example.sabre.AheadFilter
import com.example.sabre.SabreClient
import com.example.state.AlertEncounter
import com.example.state.EnforcementRiskState
import com.example.state.GeoLockoutRule
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.LowLevelAlertPolicy
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RecentDestinationsStore
import com.example.state.RoadAlert
import com.example.state.SabreStatus
import com.example.state.SettingsStore
import com.example.state.ThreatBanner
import com.example.state.UnidenConnectionState
import com.example.trip.AverageSpeedZoneTracker
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.uniden.UnidenR8BleManager
import com.example.voice.VoiceCommandCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Long-lived ForegroundService keeping Uniden R8 BLE GATT, SABRE polling,
 * road-snapped / fused GPS tracking, and Navigation TTS alerts alive while
 * the Galaxy Fold is folded or connected to Android Auto.
 */
class RadarForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "radar_hud_telemetry"
        const val NOTIFICATION_ID = 4208
        const val ACTION_START = "com.example.service.ACTION_START"
        const val ACTION_STOP = "com.example.service.ACTION_STOP"
        const val ACTION_MUTE_R8 = "com.example.service.ACTION_MUTE_R8"
        const val ACTION_MUTE_WEAR_ALERT = "com.example.service.ACTION_MUTE_WEAR_ALERT"
        const val EXTRA_WEAR_ALERT_ID = "extra_wear_alert_id"
        const val EXTRA_WEAR_ALERT_IS_RADAR = "extra_wear_alert_is_radar"

        fun hasAnyForegroundPermission(context: Context): Boolean {
            val hasLoc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            val hasBt = UnidenR8BleManager.hasBluetoothPermissions(context)
            return hasLoc || hasBt
        }

        fun isCarConnectionProviderAvailable(context: Context): Boolean {
            return runCatching {
                context.packageManager.resolveContentProvider("androidx.car.app.connection", 0) != null
            }.getOrDefault(false)
        }

        fun start(context: Context): Boolean {
            RadarAppState.markServiceUserStopped(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                !hasAnyForegroundPermission(context)
            ) {
                RadarAppState.appendLog(
                    "SERVICE",
                    "Waiting for Location or Bluetooth permission before starting Foreground Service",
                    isWarning = true
                )
                return false
            }
            val intent = Intent(context, RadarForegroundService::class.java).apply {
                action = ACTION_START
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.onFailure { err ->
                RadarAppState.appendLog(
                    "SERVICE",
                    "Deferred foreground service start: ${err.javaClass.simpleName}",
                    isWarning = true
                )
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            RadarAppState.markServiceUserStopped(true)
            val intent = Intent(context, RadarForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
        }

        internal fun computeThreatSegmentsSignature(
            routePoints: List<LatLngPoint>,
            aheadAlerts: List<RoadAlert>,
            incidents: List<com.example.state.TrafficIncident>,
            clusters: List<HeatMapCluster>
        ): Int {
            var sig = if (routePoints.isEmpty()) 0 else {
                val first = routePoints.first()
                val last = routePoints.last()
                31 * (31 * routePoints.size + (first.lat * 1000).toInt()) + (last.lat * 1000).toInt() + (last.lng * 1000).toInt()
            }
            aheadAlerts.forEach { a ->
                sig = 31 * sig + a.id.hashCode()
                sig = 31 * sig + a.type.ordinal
                sig = 31 * sig + (a.lat * 1000).toInt()
                sig = 31 * sig + (a.lng * 1000).toInt()
            }
            incidents.forEach { i ->
                sig = 31 * sig + i.id.hashCode()
                sig = 31 * sig + i.category.ordinal
                sig = 31 * sig + (i.lat * 1000).toInt()
                sig = 31 * sig + (i.lng * 1000).toInt()
            }
            clusters.forEach { c ->
                sig = 31 * sig + c.id.hashCode()
                sig = 31 * sig + c.encounterCount
                sig = 31 * sig + c.dominantBand.ordinal
            }
            return sig
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var bleManager: UnidenR8BleManager
    private lateinit var sabreClient: SabreClient
    private lateinit var audioManager: AlertAudioManager
    private lateinit var settingsStore: SettingsStore
    private lateinit var tripSummaryStore: TripSummaryStore
    private lateinit var recentDestinationsStore: RecentDestinationsStore
    private lateinit var alertDbRepository: AlertDatabaseRepository
    private lateinit var voiceCoordinator: VoiceCommandCoordinator
    private lateinit var unidenCoordinator: UnidenTelemetryCoordinator
    private lateinit var notificationHelper: ServiceNotificationHelper
    private lateinit var locationController: LocationTrackingController
    private lateinit var pollingCoordinator: BackgroundPollingCoordinator
    private lateinit var wearBridge: com.example.wear.WearTelemetryBridge

    private val speedEnricher = LocationSpeedEnricher()
    private val tripTracker = TripSessionTracker()
    private val speedLimitProvider = SpeedLimitProvider()
    private val pollingPolicy = AdaptivePollingPolicy()
    private val locationDrivingModeClassifier = LocationDrivingModeClassifier()
    private val passedAlertTracker = PassedAlertTracker()
    private val avgSpeedTracker: AverageSpeedZoneTracker get() = RadarAppState.averageSpeedZoneTracker

    @Volatile private var currentPollingState = PollingModeState()
    @Volatile private var currentDrivingProfile: DrivingEnvironmentProfile =
        LocationDrivingModeClassifier.profileFor(DrivingEnvironmentMode.CITY, "City road")
    private var lastSettingsSnapshot: com.example.state.RadarHudSettings = RadarAppState.settings.value

    @Volatile private var cachedAutoMuteZones: List<AutoMuteZoneEntity> = emptyList()
    @Volatile private var cachedLockoutRules: List<GeoLockoutRule> = emptyList()
    @Volatile private var cachedEncounters: List<AlertEncounter> = emptyList()
    @Volatile private var cachedClusters: List<HeatMapCluster> = emptyList()
    private var lastHotspotAnnouncedId: String? = null
    private var lastHotspotAnnouncedAtMs: Long = 0L
    private var lastSpatialEvalAtMs: Long = 0L
    private var lastThreatSegmentsSig: Int = 0
    private var lastAvgSpeedWarningZoneId: String? = null
    private var lastSabreHistorySig: Int = 0
    private var lastSabreHistoryRecordMs: Long = 0L

    private var aiTaggingJob: Job? = null
    private var instantMuteTimerJob: Job? = null
    private var isShuttingDown = false
    private var carConnection: CarConnection? = null
    private val carConnectionObserver = Observer<Int> { connType ->
        when (connType) {
            CarConnection.CONNECTION_TYPE_NATIVE,
            CarConnection.CONNECTION_TYPE_PROJECTION -> {
                RadarAppState.onCarConnected()
            }
            CarConnection.CONNECTION_TYPE_NOT_CONNECTED -> {
                if (RadarAppState.carWasConnectedInSession.value) {
                    RadarAppState.onCarDisconnected()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        notificationHelper = ServiceNotificationHelper(this)
        notificationHelper.createNotificationChannel()
        settingsStore = SettingsStore(this)
        tripSummaryStore = TripSummaryStore(this)
        recentDestinationsStore = RecentDestinationsStore(this)
        alertDbRepository = AlertDatabaseRepository.getInstance(this)
        sabreClient = SabreClient(this)
        audioManager = AlertAudioManager(this)
        voiceCoordinator = VoiceCommandCoordinator(this, serviceScope, audioManager)
        locationController = LocationTrackingController(
            context = this,
            scope = serviceScope,
            onLocationSample = { loc -> handleLocationUpdate(loc) },
            speedEnricher = speedEnricher
        )
        pollingCoordinator = BackgroundPollingCoordinator(
            scope = serviceScope,
            pollingPolicy = pollingPolicy,
            speedLimitProvider = speedLimitProvider,
            currentPollingStateProvider = { currentPollingState },
            onPollSabreOnce = { forceRefresh -> pollSabreOnce(forcePluginRefresh = forceRefresh) },
            onRefreshEnforcementRisk = { refreshEnforcementRiskState() },
            onRefreshThreatSegments = { refreshThreatSegmentsIfNeeded() }
        )
        wearBridge = com.example.wear.WearTelemetryBridge(
            context = this,
            scope = serviceScope,
            notificationHelper = notificationHelper
        )

        serviceScope.launch(Dispatchers.IO) {
            runCatching { alertDbRepository.ensureInitializedAndMigrated() }
        }
        serviceScope.launch {
            alertDbRepository.autoMuteZonesFlow.collect { zones ->
                cachedAutoMuteZones = zones
                cachedLockoutRules = zones.mapNotNull { it.toGeoLockoutRule() }
            }
        }
        serviceScope.launch {
            alertDbRepository.allRadarEncountersFlow
                .map { encounters ->
                    val weakThreshold = RadarAppState.settings.value.heatmapWeakSignalThresholdTen
                    val clean = encounters.filter {
                        !it.isBsmFlagged && !it.isMovingFollowSource && it.peakStrengthTen > weakThreshold
                    }
                    val unmuted = AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(
                        clean,
                        cachedAutoMuteZones
                    )
                    clean to HeatmapClusterEngine.buildClusters(unmuted)
                }
                .flowOn(Dispatchers.Default)
                .collect { (encounters, clusters) ->
                    cachedEncounters = encounters
                    cachedClusters = clusters
                    refreshEnforcementRiskState()
                    refreshThreatSegmentsIfNeeded()
                }
        }

        tripTracker.startSession(destination = RadarAppState.activeDestination.value?.name)
        RadarAppState.updateActiveTrip(tripTracker.snapshot())

        bleManager = UnidenR8BleManager(
            context = this,
            scope = serviceScope,
            onAlertReceived = { alert ->
                unidenCoordinator.handleAlert(
                    alert = alert,
                    cachedAutoMuteZones = cachedAutoMuteZones,
                    cachedLockoutRules = cachedLockoutRules
                ) { completed ->
                    handleCompletedEncounter(completed)
                }
            },
            onMuteStateUpdated = { muted ->
                RadarAppState.syncHardwareMuteState(muted)
            }
        )
        unidenCoordinator = UnidenTelemetryCoordinator(
            context = this,
            scope = serviceScope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = tripTracker
        )

        bindStateActionHooks()
        RadarAppState.setServiceRunning(true)
        RadarAppState.appendLog("SERVICE", "RadarForegroundService started")

        // Check installed SABRE plugin availability on startup
        val detectedPkg = sabreClient.detectInstalledPlugin(forceRefresh = true)
        if (detectedPkg != null) {
            RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, detectedPkg)
            RadarAppState.appendLog("SABRE", "Detected plugin: $detectedPkg (initializing handshake)")
            serviceScope.launch {
                val ack = sabreClient.performHandshake(detectedPkg)
                RadarAppState.updateSabreDiagnostic(
                    if (ack) "Plugin IPC ready ($detectedPkg)"
                    else "$detectedPkg detected — tap Launch WZSabre if background IPC sleeps"
                )
            }
        } else {
            RadarAppState.updateSabreStatus(SabreStatus.STANDALONE_ACTIVE, null)
            RadarAppState.updateSabreDiagnostic("Standalone Direct Feed Ready")
            RadarAppState.appendLog("SABRE", "No external SABRE plugin installed; Standalone direct feed ready")
        }

        bleManager.refreshPairedDevices()
        NavigatorHolder.onSimulatedLocationListener = { simLoc ->
            serviceScope.launch { handleLocationUpdate(simLoc, fromSimulation = true) }
        }
        locationController.start()
        NavigatorHolder.initializeInBackground(application)
        pollingCoordinator.startAllLoops()
        if (isCarConnectionProviderAvailable(this)) {
            runCatching {
                carConnection = CarConnection(this).also { conn ->
                    conn.type.observeForever(carConnectionObserver)
                }
            }
        }
        startInstantMuteExpiryWatcher()
        observeSharedStateFlows()
        wearBridge.start()
    }

    private fun observeSharedStateFlows() {
        serviceScope.launch {
            RadarAppState.navStepPreview.collect { step ->
                notificationHelper.updateNavigationNotification(step)
            }
        }
        serviceScope.launch {
            RadarAppState.settings.collect { settings ->
                val prev = lastSettingsSnapshot
                lastSettingsSnapshot = settings
                pollingCoordinator.onSettingsChanged(settings.enabledPoiCategories)
                if (settings.riskScoreEnabled != prev.riskScoreEnabled) {
                    refreshEnforcementRiskState()
                    refreshThreatSegmentsIfNeeded()
                }
                if (settings.averageSpeedZonesEnabled != prev.averageSpeedZonesEnabled && !settings.averageSpeedZonesEnabled) {
                    avgSpeedTracker.clearZone()
                    lastAvgSpeedWarningZoneId = null
                    RadarAppState.updateAverageSpeedZone(com.example.state.AverageSpeedZoneState(active = false))
                }
                if (settings.autoR8ModeEnabled != prev.autoR8ModeEnabled) {
                    unidenCoordinator.syncAutomationState()
                }
                if (settings.adaptivePollingEnabled != prev.adaptivePollingEnabled ||
                    settings.sabrePollingIntervalSec != prev.sabrePollingIntervalSec
                ) {
                    val refreshed = pollingPolicy.onSpeedSample(
                        speedMph = RadarAppState.currentSpeedMph.value,
                        settings = settings
                    )
                    currentPollingState = refreshed
                    RadarAppState.updatePollingModeState(refreshed)
                    pollingCoordinator.wakeLoops()
                }
                if ((settings.showAircraftLayer && !prev.showAircraftLayer) ||
                    (settings.showTrafficLayer && !prev.showTrafficLayer)
                ) {
                    pollingCoordinator.wakeLoops()
                }
            }
        }
        serviceScope.launch {
            RadarAppState.routePoints.collect { points ->
                pollingCoordinator.onRoutePointsChanged(points)
                refreshThreatSegmentsIfNeeded()
                refreshEnforcementRiskState()
            }
        }
        serviceScope.launch {
            RadarAppState.favoriteDestinations.collect { favs ->
                val sig = favs.fold(favs.size) { acc, f -> 31 * acc + f.id.hashCode() }
                pollingCoordinator.onFavoritesChanged(sig)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                RadarAppState.markServiceUserStopped(true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE_R8 -> {
                RadarAppState.sendR8Mute()
            }
            ACTION_MUTE_WEAR_ALERT -> {
                val alertId = intent.getStringExtra(EXTRA_WEAR_ALERT_ID)
                val isRadar = intent.getBooleanExtra(EXTRA_WEAR_ALERT_IS_RADAR, false)
                if (!alertId.isNullOrBlank()) {
                    RadarAppState.muteAlertOnTap(alertId, isRadar, RadarAppState.MAX_MUTE_DURATION_MS)
                } else {
                    RadarAppState.activateInstantMute(RadarAppState.MAX_MUTE_DURATION_MS)
                }
                notificationHelper.cancelWearBridgedAlert()
            }
        }

        if (!promoteToForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        locationController.start()

        // Auto-connect to preferred/paired/nearby Uniden R8 if Bluetooth permissions are granted
        val connState = RadarAppState.unidenConnectionState.value
        if ((connState is UnidenConnectionState.Disconnected || connState is UnidenConnectionState.PairingRequired) &&
            bleManager.hasBluetoothPermissions()
        ) {
            bleManager.autoConnectPreferredOrR8(RadarAppState.settings.value.preferredR8Address, scanIfUnpaired = true)
        }

        return START_NOT_STICKY
    }

    private fun promoteToForeground(): Boolean {
        var fgsType = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (locationController.hasLocationPermission()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (bleManager.hasBluetoothPermissions()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (fgsType == 0) {
                RadarAppState.appendLog(
                    "SERVICE",
                    "Cannot promote Foreground Service without Location or Bluetooth permission on Android 14+",
                    isWarning = true
                )
                return false
            }
        }
        return runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notificationHelper.buildNotification("Monitoring route, R8 telemetry & SABRE"),
                fgsType
            )
            true
        }.onFailure { err ->
            RadarAppState.appendLog(
                "SERVICE",
                "Foreground promotion blocked: ${err.javaClass.simpleName}",
                isWarning = true
            )
        }.getOrDefault(false)
    }

    private fun bindStateActionHooks() {
        RadarAppState.onMuteR8Requested = { bleManager.sendMuteCommand() }
        RadarAppState.onUserMarkR8Requested = { bleManager.sendUserMarkCommand() }
        RadarAppState.onMuteR8WithResult = { bleManager.sendMuteCommand() }
        RadarAppState.onUserMarkR8WithResult = { bleManager.sendUserMarkCommand() }
        RadarAppState.onAutoConnectR8Requested = {
            bleManager.autoConnectPreferredOrR8(RadarAppState.settings.value.preferredR8Address, scanIfUnpaired = true)
        }
        RadarAppState.onStartBleScanRequested = { bleManager.startBleScan() }
        RadarAppState.onStopBleScanRequested = { bleManager.stopBleScan() }
        RadarAppState.onRefreshWearNodesRequested = { wearBridge.refreshConnectedWatchNodes() }
        RadarAppState.onPushWearTestAlertRequested = { wearBridge.triggerTestKaAlert() }
        RadarAppState.onConnectR8DeviceRequested = { device ->
            serviceScope.launch { settingsStore.savePreferredR8Address(device.address) }
            bleManager.connectPairedR8(device)
        }
        RadarAppState.onConnectR8AddressRequested = { address ->
            serviceScope.launch { settingsStore.savePreferredR8Address(address) }
            bleManager.connectByAddress(address)
        }
        RadarAppState.onDisconnectR8Requested = { bleManager.disconnect() }
        RadarAppState.onNavigateToDestinationRequested = { dest ->
            tripTracker.updateDestination(dest.name)
            RadarAppState.updateActiveTrip(tripTracker.snapshot())
            NavigatorHolder.startRoute(dest)
        }
        RadarAppState.onStopGuidanceRequested = { NavigatorHolder.stopGuidance() }
        RadarAppState.onDetourRouteRequested = { NavigatorHolder.requestDetourRoute() }
        RadarAppState.onPollSabreNowRequested = {
            serviceScope.launch { pollSabreOnce(forcePluginRefresh = true) }
        }
        RadarAppState.onAutoDriveRequested = { NavigatorHolder.enableAutoDriveSimulation() }
        RadarAppState.onSaveAndResetTripRequested = { saveCurrentTripAndRestart(forceSave = true) }
        RadarAppState.onStartVoiceRecognitionRequested = { voiceCoordinator.startListening() }
        RadarAppState.onStopVoiceRecognitionRequested = { voiceCoordinator.stopListening() }
        RadarAppState.onProcessVoiceTranscriptRequested = { transcript -> voiceCoordinator.handleTranscript(transcript) }
        RadarAppState.onSpeakTtsRequested = { message, flush -> audioManager.speak(message, queueFlush = flush) }
        RadarAppState.onDestinationSelectedSaveRequested = { dest ->
            serviceScope.launch(Dispatchers.IO) { runCatching { recentDestinationsStore.saveDestination(dest) } }
        }
        RadarAppState.onDisconnectAndExitRequested = { disconnectAndExitService() }
        RadarAppState.onLockoutActiveAlertRequested = { lockoutCurrentAlertManually() }
        RadarAppState.onCrowdVoteRequested = { alertId, vote -> sabreClient.submitAlertFeedback(alertId, vote) }
        RadarAppState.onReportTrapRequested = { alertType ->
            val loc = RadarAppState.currentLocation.value
            if (loc != null) {
                val roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty()
                val reported = sabreClient.reportNewAlert(alertType, loc, roadName)
                RadarAppState.addDriverReportedAlert(reported)
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { alertDbRepository.recordSabreAlerts(listOf(reported)) }
                }
                RadarAppState.appendLog("REPORT", "Logged ${reported.label} at current position")
            } else {
                RadarAppState.appendLog("REPORT", "GPS fix required to report hazard", isWarning = true)
            }
        }
        RadarAppState.onAiTagEncountersRequested = { triggerAiEncounterTagging(forceAll = true) }
        RadarAppState.onRefreshAircraftRequested = {
            serviceScope.launch { pollingCoordinator.refreshAircraftOnce() }
        }
        RadarAppState.onSilenceAudioRequested = { audioManager.silenceRadarSpeech() }
        RadarAppState.onRefreshFavoriteEtasRequested = { force ->
            pollingCoordinator.refreshFavoriteEtasIfNeeded(force = force)
        }
        RadarAppState.onSetR8SensitivityModeRequested = { mode ->
            unidenCoordinator.setManualSensitivityMode(mode)
        }
        RadarAppState.onToggleAverageSpeedSimulatorRequested = {
            val zoneState = avgSpeedTracker.toggleSimulator(
                location = RadarAppState.currentLocation.value,
                postedLimitMph = RadarAppState.speedLimitMph.value
            )
            RadarAppState.updateAverageSpeedZone(zoneState)
            RadarAppState.appendLog(
                "AVG ZONE",
                if (zoneState.active) {
                    "Simulated Average Speed Zone started (Limit ${zoneState.speedLimitMph} mph, Avg ${zoneState.currentAverageMph.toInt()} mph)"
                } else {
                    "Stopped simulated Average Speed Zone"
                }
            )
        }
        RadarAppState.onPreviewBandToneRequested = { band, isInstantOn ->
            audioManager.previewBandTone(band, isInstantOn)
        }
    }

    private fun startInstantMuteExpiryWatcher() {
        instantMuteTimerJob?.cancel()
        instantMuteTimerJob = serviceScope.launch {
            RadarAppState.instantMuteUntilMs.collect { deadlineMs ->
                if (deadlineMs != null) {
                    val waitMs = deadlineMs - System.currentTimeMillis()
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                    if (RadarAppState.instantMuteUntilMs.value == deadlineMs) {
                        RadarAppState.cancelInstantMute()
                    }
                }
            }
        }
    }

    private fun disconnectAndExitService() {
        if (isShuttingDown) return
        isShuttingDown = true
        RadarAppState.markServiceUserStopped(true)
        RadarAppState.appendLog("SERVICE", "Trip complete & Android Auto disconnected — disconnecting and exiting")
        runCatching { voiceCoordinator.stopListening() }
        runCatching { NavigatorHolder.stopGuidance() }
        runCatching { bleManager.stopBleScan() }
        runCatching { bleManager.disconnect() }
        stopSelf()
    }

    private fun handleLocationUpdate(location: Location, fromSimulation: Boolean = false) {
        val enrichedLocation = enrichLocationSpeed(location)
        if (!fromSimulation) {
            RadarAppState.updateLocation(enrichedLocation)
            NavigatorHolder.onLocationUpdated(enrichedLocation)
        }
        RadarAppState.updateActiveTrip(tripTracker.onLocationSample(enrichedLocation))

        val nowMs = System.currentTimeMillis()
        RadarAppState.enforceMuteExpirations(nowMs)
        val settings = RadarAppState.settings.value
        val speedMph = if (enrichedLocation.hasSpeed()) {
            enrichedLocation.speed * 2.23693629
        } else {
            RadarAppState.currentSpeedMph.value
        }

        locationController.updateMotionState(
            speedMph = speedMph,
            isNavigating = RadarAppState.activeDestination.value != null,
            nowMs = nowMs
        )

        // Location-based Highway vs City mode classification
        val prevEnvMode = currentDrivingProfile.mode
        val roadNameForMode = RadarAppState.currentRoadName.value
            ?: RadarAppState.navStepPreview.value?.roadName
        val envProfile = locationDrivingModeClassifier.evaluate(
            roadName = roadNameForMode,
            roadUseTags = RadarAppState.currentRoadUseTags.value,
            speedLimitMph = RadarAppState.speedLimitMph.value,
            speedMph = speedMph,
            nowMs = nowMs
        )
        currentDrivingProfile = envProfile
        RadarAppState.updateDrivingEnvironmentMode(envProfile.mode)
        if (envProfile.mode != prevEnvMode) {
            RadarAppState.appendLog(
                "DRIVE MODE",
                "Switched to ${envProfile.mode.displayName} (${envProfile.reason})"
            )
            pollingCoordinator.wakeLoops()
        }

        val prevPolling = currentPollingState
        val effectivePollingSpeed = if (envProfile.mode == DrivingEnvironmentMode.HIGHWAY) {
            maxOf(speedMph, 56.0)
        } else {
            speedMph
        }
        val nextPolling = pollingPolicy.onSpeedSample(effectivePollingSpeed, settings, nowMs)
        currentPollingState = nextPolling
        RadarAppState.updatePollingModeState(nextPolling)
        if (nextPolling.tier != prevPolling.tier &&
            (nextPolling.sabreIntervalSec < prevPolling.sabreIntervalSec ||
                nextPolling.trafficIntervalSec != prevPolling.trafficIntervalSec)
        ) {
            pollingCoordinator.wakeLoops()
        }

        val r8Connected = RadarAppState.unidenConnectionState.value is UnidenConnectionState.Connected
        unidenCoordinator.evaluateSpeedMode(
            location = enrichedLocation,
            isConnected = r8Connected,
            settings = settings,
            nowMs = nowMs,
            drivingMode = envProfile.mode
        )

        pollingCoordinator.refreshSpeedLimitIfNeeded(enrichedLocation, nextPolling.speedLimitIntervalSec)

        if (nowMs - lastSpatialEvalAtMs >= 1_200L) {
            lastSpatialEvalAtMs = nowMs
            val raw = RadarAppState.rawSabreAlerts.value
            if (raw.isNotEmpty()) {
                applyAheadFilterAndCheckAlerts(enrichedLocation, raw)
            }
            evaluatePredictiveHotspots(enrichedLocation)
            val zoneState = avgSpeedTracker.onLocationAndAlerts(
                location = enrichedLocation,
                speedMph = speedMph,
                postedLimitMph = RadarAppState.speedLimitMph.value,
                alertsAhead = RadarAppState.filteredSabreAlerts.value,
                enabled = settings.averageSpeedZonesEnabled,
                nowMs = nowMs
            )
            RadarAppState.updateAverageSpeedZone(zoneState)
            if (zoneState.active && zoneState.isOverLimit && zoneState.zoneId != lastAvgSpeedWarningZoneId) {
                lastAvgSpeedWarningZoneId = zoneState.zoneId
                val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                    currentSpeedMph = speedMph,
                    speedLimitMph = RadarAppState.speedLimitMph.value,
                    settings = settings
                )
                if (!speedQuiet && !RadarAppState.isManualMuteActive(nowMs) && !RadarAppState.isInstantMuteActive(nowMs)) {
                    val recMph = (zoneState.recommendedExitSpeedMph ?: zoneState.speedLimitMph.toDouble()).toInt()
                    audioManager.speak(
                        "Average speed zone, cruise at $recMph miles per hour.",
                        queueFlush = false
                    )
                }
            } else if (!zoneState.active) {
                lastAvgSpeedWarningZoneId = null
            }

            refreshEnforcementRiskState()
            refreshThreatSegmentsIfNeeded()

            unidenCoordinator.flushIfIdle(nowMs) { completed ->
                handleCompletedEncounter(completed)
            }
            pollingCoordinator.refreshRoutePoisIfNeeded(force = false)
            pollingCoordinator.refreshFavoriteEtasIfNeeded(force = false)
        }
    }

    internal fun enrichLocationSpeed(incoming: Location): Location =
        speedEnricher.enrich(incoming)

    private suspend fun pollSabreOnce(forcePluginRefresh: Boolean = false) {
        if (forcePluginRefresh) {
            sabreClient.resetIpcCooldown()
        }
        val detected = sabreClient.detectInstalledPlugin(forceRefresh = forcePluginRefresh)
        val loc = RadarAppState.currentLocation.value
        if (loc == null) {
            if (detected != null) {
                val ack = sabreClient.performHandshake(detected)
                RadarAppState.updateSabreStatus(SabreStatus.PLUGIN_ACTIVE, detected)
                RadarAppState.updateSabreDiagnostic(
                    if (ack) "$detected IPC connected • Waiting for GPS fix"
                    else "$detected detected — tap Launch WZSabre & grant GPS for corridor alerts"
                )
            } else {
                RadarAppState.updateSabreDiagnostic("Waiting for GPS fix for SABRE corridor alerts")
            }
            return
        }
        val settings = RadarAppState.settings.value
        val (status, rawAlerts) = sabreClient.fetchAlerts(
            location = loc,
            lookaheadMiles = settings.lookaheadMiles.toDouble(),
            allowStandaloneFallback = settings.useStandaloneSabreFallback,
            forcePluginProbe = forcePluginRefresh
        )
        RadarAppState.updateSabreStatus(status, sabreClient.detectInstalledPlugin())
        recordSabreHistoryThrottled(rawAlerts)
        applyAheadFilterAndCheckAlerts(loc, rawAlerts)
    }

    private fun recordSabreHistoryThrottled(rawAlerts: List<RoadAlert>) {
        if (rawAlerts.isEmpty()) return
        val unmutedAlerts = AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(rawAlerts, cachedAutoMuteZones)
        if (unmutedAlerts.isEmpty()) return
        val sig = unmutedAlerts.fold(unmutedAlerts.size) { acc, a ->
            31 * acc + a.id.hashCode() + a.type.ordinal
        }
        val nowMs = System.currentTimeMillis()
        if (sig == lastSabreHistorySig && (nowMs - lastSabreHistoryRecordMs) < 300_000L) {
            return
        }
        lastSabreHistorySig = sig
        lastSabreHistoryRecordMs = nowMs
        serviceScope.launch(Dispatchers.IO) {
            runCatching { alertDbRepository.recordSabreAlerts(unmutedAlerts, nowMs) }
        }
    }

    private fun applyAheadFilterAndCheckAlerts(location: Location, rawAlerts: List<RoadAlert>) {
        val nowMs = System.currentTimeMillis()
        RadarAppState.enforceMuteExpirations(nowMs)
        val settings = RadarAppState.settings.value
        val routePts = RadarAppState.routePoints.value
        val speedMps = if (location.hasSpeed()) location.speed.toDouble() else 0.0
        val speedMph = speedMps * 2.23693629
        val bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null
        val envProfile = currentDrivingProfile

        val effectiveLookaheadMiles = if (settings.adaptivePollingEnabled) {
            minOf(settings.lookaheadMiles.toDouble(), envProfile.recommendedLookaheadMiles)
                .coerceAtLeast(if (envProfile.mode == DrivingEnvironmentMode.HIGHWAY) settings.lookaheadMiles.toDouble() else 2.0)
        } else {
            settings.lookaheadMiles.toDouble()
        }
        val effectiveCorridorMeters = if (settings.adaptivePollingEnabled && envProfile.mode == DrivingEnvironmentMode.CITY) {
            minOf(settings.corridorWidthMeters.toDouble(), envProfile.recommendedCorridorWidthMeters)
        } else {
            settings.corridorWidthMeters.toDouble()
        }
        val effectiveAlertThresholdMiles = if (settings.adaptivePollingEnabled && envProfile.mode == DrivingEnvironmentMode.CITY) {
            minOf(settings.alertThresholdMiles.toDouble(), envProfile.recommendedAlertThresholdMiles)
        } else {
            settings.alertThresholdMiles.toDouble()
        }

        val activeRawAlerts = AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(rawAlerts, cachedAutoMuteZones)

        val result = AheadFilter.filterAheadPoints(
            carPoint = LatLngPoint(location.latitude, location.longitude),
            bearingDeg = bearingDeg,
            speedMps = speedMps,
            routePoints = routePts,
            rawAlerts = activeRawAlerts,
            corridorWidthMeters = effectiveCorridorMeters,
            lookaheadMiles = effectiveLookaheadMiles
        )
        val aheadIds = result.alerts.map { it.id }.toHashSet()
        activeRawAlerts.forEach { rawAlert ->
            val distMeters = AheadFilter.haversineMeters(
                LatLngPoint(location.latitude, location.longitude),
                LatLngPoint(rawAlert.lat, rawAlert.lng)
            )
            val isAhead = rawAlert.id in aheadIds &&
                (bearingDeg == null || routePts.size >= 2 || VoiceAlertPolicy.isPointAheadOfVehicle(
                    carLat = location.latitude,
                    carLng = location.longitude,
                    bearingDeg = bearingDeg,
                    targetLat = rawAlert.lat,
                    targetLng = rawAlert.lng
                ))
            passedAlertTracker.updateAndCheckPassed(rawAlert.id, distMeters, isAhead, nowMs)
        }

        val unpassedAhead = result.alerts.filterNot { passedAlertTracker.isMarkedPassed(it.id, nowMs) }
        RadarAppState.updateSabreAlerts(activeRawAlerts, unpassedAhead, result.mode)

        val imminentAlerts = unpassedAhead.filter { it.distanceMiles <= effectiveAlertThresholdMiles }
        val imminent = imminentAlerts.firstOrNull()
        if (imminentAlerts.isNotEmpty()) {
            var latestSnap = tripTracker.snapshot()
            imminentAlerts.forEach { alert ->
                latestSnap = tripTracker.onSabreAlert(alert.id, alert.type)
            }
            RadarAppState.updateActiveTrip(latestSnap)
        }
        if (imminent != null) {
            val lowLevelSilentReason = LowLevelAlertPolicy.silentReasonForSabre(imminent, settings)
            val speedLimitMph = RadarAppState.speedLimitMph.value
            val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(speedMph, speedLimitMph, settings)
            val tapMuted = RadarAppState.isAlertMuted(imminent.id, nowMs)
            val suppressVoiceReason = when {
                tapMuted -> "Muted (${RadarAppState.remainingAlertMuteSeconds(imminent.id, nowMs)}s)"
                lowLevelSilentReason != null -> lowLevelSilentReason
                speedQuiet -> VoiceAlertPolicy.formatSpeedSuppressionReason(speedLimitMph, settings.speedThresholdMarginPercent)
                else -> null
            }
            val isSilentAlert = suppressVoiceReason != null
            if (audioManager.shouldAnnounceSabre(imminent, nowMs)) {
                val distText = String.format(Locale.US, "%.1f mi ahead", imminent.distanceMiles)
                val roadText = if (imminent.roadName.isNotBlank()) " on ${imminent.roadName}" else ""
                val silentSuffix = if (suppressVoiceReason != null) " • $suppressVoiceReason" else ""
                RadarAppState.postThreatBanner(
                    ThreatBanner(
                        id = imminent.id,
                        title = "${imminent.label} • $distText",
                        subtitle = "${imminent.description}$roadText$silentSuffix",
                        isRadar = false,
                        isCritical = !isSilentAlert && imminent.distanceMiles <= 0.6,
                        isSilent = isSilentAlert
                    )
                )
                if (!isSilentAlert) {
                    audioManager.speakSabreAlert(imminent)
                }
                RadarAppState.appendLog(
                    if (isSilentAlert) "SILENT ALERT" else "ALERT",
                    "${imminent.label} $distText$roadText$silentSuffix",
                    isWarning = !isSilentAlert
                )
            }
        }
    }

    private fun refreshEnforcementRiskState() {
        val settings = RadarAppState.settings.value
        if (!settings.riskScoreEnabled) {
            RadarAppState.updateEnforcementRisk(EnforcementRiskState())
            return
        }
        val loc = RadarAppState.currentLocation.value
        val carPt = loc?.let { LatLngPoint(it.latitude, it.longitude) }
        val risk = EnforcementRiskEngine.computeRiskState(
            carPoint = carPt,
            clusters = cachedClusters,
            aheadAlerts = RadarAppState.filteredSabreAlerts.value,
            activeRadar = RadarAppState.activeRadarAlert.value,
            recentR8Telemetry = RadarAppState.recentR8Telemetry.value,
            aircraftTargets = RadarAppState.aircraftTargets.value
        )
        RadarAppState.updateEnforcementRisk(risk)
    }

    private fun refreshThreatSegmentsIfNeeded() {
        val routePts = RadarAppState.routePoints.value
        if (routePts.size < 2 || !RadarAppState.settings.value.riskScoreEnabled) {
            if (RadarAppState.threatRouteSegments.value.isNotEmpty()) {
                RadarAppState.updateThreatRouteSegments(emptyList())
            }
            lastThreatSegmentsSig = 0
            return
        }
        val ahead = RadarAppState.filteredSabreAlerts.value
        val incidents = RadarAppState.trafficIncidents.value
        val clusters = cachedClusters
        val sig = computeThreatSegmentsSignature(routePts, ahead, incidents, clusters)
        if (sig == lastThreatSegmentsSig && RadarAppState.threatRouteSegments.value.isNotEmpty()) {
            return
        }
        lastThreatSegmentsSig = sig
        val segments = EnforcementRiskEngine.segmentRouteByRisk(
            routePoints = routePts,
            clusters = clusters,
            alertsAhead = ahead,
            trafficIncidents = incidents
        )
        RadarAppState.updateThreatRouteSegments(segments)
    }

    private fun handleCompletedEncounter(encounter: AlertEncounter) {
        if (encounter.isBsmFlagged || encounter.isMovingFollowSource) {
            val miles = encounter.travelDistanceMeters / 1609.344
            val tag = if (encounter.isBsmFlagged) "BSM FILTER" else "PACE FILTER"
            RadarAppState.appendLog(
                tag,
                "Dropped moving/BSM ${encounter.band.displayName} session (${String.format(Locale.US, "%.2f", miles)} mi)"
            )
            return
        }
        val matchedZone = AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(encounter, cachedAutoMuteZones)
        if (matchedZone != null) {
            serviceScope.launch(Dispatchers.IO) {
                runCatching { alertDbRepository.touchAutoMuteZoneMatched(matchedZone.id) }
            }
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            alertDbRepository.recordRadarEncounter(encounter)
            if (!encounter.aiTagged && !encounter.excludedWeakSignal) {
                triggerAiEncounterTagging(forceAll = false)
            }
        }
    }

    private fun triggerAiEncounterTagging(forceAll: Boolean) {
        if (aiTaggingJob?.isActive == true) return
        aiTaggingJob = serviceScope.launch {
            classifyUntaggedEncountersWithAi(forceAll = forceAll)
        }
    }

    private suspend fun classifyUntaggedEncountersWithAi(forceAll: Boolean) {
        val current = cachedEncounters.ifEmpty {
            runCatching { alertDbRepository.rollingRadarEncountersFlow.first() }.getOrDefault(emptyList())
        }
        val targets = if (forceAll) {
            current.filter { !it.aiTagged }.ifEmpty { current.take(8) }
        } else {
            current.filter { !it.aiTagged }.take(6)
        }
        if (targets.isEmpty()) return

        RadarAppState.setTaggingEncounters(true)
        try {
            val results = RadarAiRepository.classifyAlertEncounters(targets, current)
            val resultMap = results.associateBy { it.encounterId }
            val updated = targets.mapNotNull { enc ->
                val res = resultMap[enc.id] ?: return@mapNotNull null
                enc.copy(
                    tags = res.tags,
                    aiConfidence = res.confidence,
                    aiExplanation = res.explanation,
                    aiTagged = true
                )
            }
            if (updated.isNotEmpty()) {
                alertDbRepository.updateRadarEncounters(updated)
                RadarAppState.appendLog("AI TAG", "Tagged ${updated.size} radar encounter(s) on heat map")
            }
        } catch (err: Exception) {
            RadarAppState.appendLog("AI TAG", "AI class tagging skipped: ${err.localizedMessage ?: "offline"}")
        } finally {
            RadarAppState.setTaggingEncounters(false)
        }
    }

    private fun lockoutCurrentAlertManually() {
        val alert = RadarAppState.activeRadarAlert.value
        val loc = RadarAppState.currentLocation.value
        if (alert == null || loc == null) {
            RadarAppState.appendLog("LOCKOUT", "Active alert + GPS fix required for manual lockout", isWarning = true)
            return
        }
        if (!LockoutEngine.isEligibleForGeofenceMute(alert.band)) {
            RadarAppState.appendLog("LOCKOUT", "Ka/Laser alerts cannot be locked out for safety", isWarning = true)
            return
        }
        val alreadyLocked = LockoutEngine.findMatchingLockout(alert, loc, cachedLockoutRules) != null
        if (alreadyLocked) {
            if (!alert.isMuted) bleManager.sendMuteCommand()
            RadarAppState.appendLog("LOCKOUT", "${alert.band.displayName} ${alert.formattedFrequency()} is already locked out here")
            return
        }
        val bearing = loc.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val isMrcd = alert.band == RadarBand.MRCD
        val rule = GeoLockoutRule(
            id = java.util.UUID.randomUUID().toString(),
            lat = loc.latitude,
            lng = loc.longitude,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            frequencyToleranceGhz = if (isMrcd) AutoMuteIntelligenceEngine.MRCD_FREQ_TOLERANCE_GHZ else 0.008,
            bearingDeg = bearing,
            headingToleranceDeg = AutoMuteIntelligenceEngine.DEFAULT_HEADING_TOLERANCE_DEG,
            matchHeading = isMrcd && bearing != null,
            roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty(),
            isAutoLearned = false,
            passCount = 1,
            enabled = true
        )
        serviceScope.launch(Dispatchers.IO) {
            alertDbRepository.saveGeoLockoutRule(rule, AutoMuteOrigin.LIVE_LOCKOUT)
            RadarAppState.appendLog("LOCKOUT", "Saved manual geofence mute for ${alert.band.displayName} ${alert.formattedFrequency()}")
        }
        if (!alert.isMuted) {
            bleManager.sendMuteCommand()
        }
    }

    private fun evaluatePredictiveHotspots(location: Location) {
        val clusters = cachedClusters
        if (clusters.isEmpty()) {
            RadarAppState.updateUpcomingHotspotWarning(null)
            return
        }
        val routePoints = RadarAppState.routePoints.value
        val bearingDeg = location.takeIf { it.hasBearing() }?.bearing?.toDouble()
        val nowMs = System.currentTimeMillis()
        val upcoming = HeatmapClusterEngine.findUpcomingThreatClusters(
            carLocation = LatLngPoint(location.latitude, location.longitude),
            routePoints = routePoints,
            clusters = clusters,
            bearingDeg = bearingDeg
        ).firstOrNull { (cluster, distMi) ->
            !passedAlertTracker.updateAndCheckPassed(
                alertId = "hotspot_${cluster.id}",
                distanceMeters = distMi * 1609.344,
                isAhead = true,
                nowMs = nowMs
            )
        }

        RadarAppState.updateUpcomingHotspotWarning(upcoming)
        if (upcoming != null &&
            upcoming.second <= 1.2 &&
            (upcoming.first.id != lastHotspotAnnouncedId || (nowMs - lastHotspotAnnouncedAtMs) > 300_000L)
        ) {
            lastHotspotAnnouncedId = upcoming.first.id
            lastHotspotAnnouncedAtMs = nowMs
            val c = upcoming.first
            val freqHint = c.dominantFrequencyGhz?.let { String.format(Locale.US, " %.1f", it) }.orEmpty()
            val msg = "Approaching ${c.dominantBand.displayName}$freqHint hotspot on ${c.roadName}, ${c.encounterCount} prior alerts logged."
            val settings = RadarAppState.settings.value
            val speedMph = if (location.hasSpeed()) location.speed * 2.23693629 else RadarAppState.currentSpeedMph.value
            val speedQuiet = VoiceAlertPolicy.shouldSuppressVoiceForSpeed(
                currentSpeedMph = speedMph,
                speedLimitMph = RadarAppState.speedLimitMph.value,
                settings = settings
            )
            if (!speedQuiet &&
                !RadarAppState.isManualMuteActive(nowMs) &&
                !RadarAppState.isInstantMuteActive(nowMs) &&
                !RadarAppState.isAlertMuted("hotspot_${c.id}", nowMs)
            ) {
                audioManager.speak(msg, queueFlush = false)
            }
            RadarAppState.appendLog("HEATMAP", msg, isWarning = true)
        }
    }

    private fun saveCurrentTripAndRestart(forceSave: Boolean) {
        val summary = tripTracker.finishSession(forceSave = forceSave)
        tripTracker.startSession(destination = RadarAppState.activeDestination.value?.name)
        unidenCoordinator.startNewTripSession()
        RadarAppState.updateActiveTrip(tripTracker.snapshot())
        if (summary != null) {
            val activeOverlay = RadarAppState.completedTripSummary.value
            if (activeOverlay != null) {
                RadarAppState.publishCompletedTripSummary(
                    summary.copy(
                        destinationName = summary.destinationName ?: activeOverlay.destinationName
                    )
                )
            }
            serviceScope.launch(Dispatchers.IO) {
                tripSummaryStore.saveTrip(summary)
                RadarAppState.appendLog(
                    "TRIP",
                    "Saved trip: ${String.format(Locale.US, "%.1f mi", summary.distanceMiles)}, avg ${summary.averageSpeedMph.toInt()} mph, ${summary.alertedSpeedTrapsEncountered} speed traps"
                )
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unidenCoordinator.forceFlush()?.let { pending ->
            if (AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(pending, cachedAutoMuteZones) == null) {
                CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                    runCatching { alertDbRepository.recordRadarEncounter(pending) }
                }
            }
        }
        val summary = tripTracker.finishSession(forceSave = false)
        if (summary != null) {
            CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                runCatching { tripSummaryStore.saveTrip(summary) }
            }
        }
        RadarAppState.updateActiveTrip(com.example.state.ActiveTripTelemetry())
        RadarAppState.updateSpeedLimitMph(null)
        RadarAppState.updateCurrentRoadName(null)
        RadarAppState.setServiceRunning(false)
        if (::wearBridge.isInitialized) {
            wearBridge.stop()
        }
        pollingCoordinator.cancelAll()
        aiTaggingJob?.cancel()
        unidenCoordinator.cancelJobs()
        instantMuteTimerJob?.cancel()
        NavigatorHolder.onSimulatedLocationListener = null
        locationController.stop()
        runCatching { carConnection?.type?.removeObserver(carConnectionObserver) }
        carConnection = null
        clearStateActionHooks()
        voiceCoordinator.destroy()
        bleManager.stopBleScan()
        bleManager.disconnect()
        audioManager.shutdown()
        NavigatorHolder.cleanup()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun clearStateActionHooks() {
        RadarAppState.onMuteR8Requested = null
        RadarAppState.onUserMarkR8Requested = null
        RadarAppState.onMuteR8WithResult = null
        RadarAppState.onUserMarkR8WithResult = null
        RadarAppState.onAutoConnectR8Requested = null
        RadarAppState.onStartBleScanRequested = null
        RadarAppState.onStopBleScanRequested = null
        RadarAppState.onConnectR8DeviceRequested = null
        RadarAppState.onConnectR8AddressRequested = null
        RadarAppState.onDisconnectR8Requested = null
        RadarAppState.onNavigateToDestinationRequested = null
        RadarAppState.onStopGuidanceRequested = null
        RadarAppState.onDetourRouteRequested = null
        RadarAppState.onPollSabreNowRequested = null
        RadarAppState.onAutoDriveRequested = null
        RadarAppState.onSaveAndResetTripRequested = null
        RadarAppState.onStartVoiceRecognitionRequested = null
        RadarAppState.onStopVoiceRecognitionRequested = null
        RadarAppState.onProcessVoiceTranscriptRequested = null
        RadarAppState.onSpeakTtsRequested = null
        RadarAppState.onDestinationSelectedSaveRequested = null
        RadarAppState.onDisconnectAndExitRequested = null
        RadarAppState.onLockoutActiveAlertRequested = null
        RadarAppState.onCrowdVoteRequested = null
        RadarAppState.onReportTrapRequested = null
        RadarAppState.onAiTagEncountersRequested = null
        RadarAppState.onRefreshAircraftRequested = null
        RadarAppState.onSilenceAudioRequested = null
        RadarAppState.onRefreshFavoriteEtasRequested = null
        RadarAppState.onSetR8SensitivityModeRequested = null
        RadarAppState.onToggleAverageSpeedSimulatorRequested = null
        RadarAppState.onPreviewBandToneRequested = null
        RadarAppState.onRefreshWearNodesRequested = null
        RadarAppState.onPushWearTestAlertRequested = null
    }
}
