package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.ai.RadarAiRepository
import com.example.audio.AlertAudioManager
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.SabreAlertHistoryStore
import com.example.lockout.LockoutEngine
import com.example.lockout.LockoutStore
import com.example.overlays.MapOverlaysRepository
import com.example.sabre.AheadFilter
import com.example.sabre.SabreClient
import com.example.state.AlertEncounter
import com.example.state.CrowdVoteType
import com.example.state.FilterMode
import com.example.state.GeoLockoutRule
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.SabreStatus
import com.example.state.SettingsStore
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import com.example.state.RecentDestinationsStore
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.UnidenR8BleManager
import com.example.voice.VoiceCommandCoordinator
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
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
import kotlinx.coroutines.isActive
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

        fun start(context: Context) {
            val intent = Intent(context, RadarForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, RadarForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var bleManager: UnidenR8BleManager
    private lateinit var sabreClient: SabreClient
    private lateinit var audioManager: AlertAudioManager
    private lateinit var settingsStore: SettingsStore
    private lateinit var tripSummaryStore: TripSummaryStore
    private lateinit var recentDestinationsStore: RecentDestinationsStore
    private lateinit var encounterStore: AlertEncounterStore
    private lateinit var sabreHistoryStore: SabreAlertHistoryStore
    private lateinit var lockoutStore: LockoutStore
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var voiceCoordinator: VoiceCommandCoordinator
    private val tripTracker = TripSessionTracker()
    private val encounterTracker = AlertEncounterTracker()
    private val speedLimitProvider = SpeedLimitProvider()

    private val lockoutCandidates = mutableListOf<LockoutEngine.LockoutCandidate>()
    @Volatile private var cachedLockoutRules: List<GeoLockoutRule> = emptyList()
    @Volatile private var cachedEncounters: List<AlertEncounter> = emptyList()
    @Volatile private var cachedClusters: List<HeatMapCluster> = emptyList()
    private val recentBogeyWindow = ArrayDeque<UnidenAlert>()
    private var lastAutoLockoutMuteAtMs: Long = 0L
    private var lastHotspotAnnouncedId: String? = null
    private var lastHotspotAnnouncedAtMs: Long = 0L
    private var lastSpatialEvalAtMs: Long = 0L

    private var sabrePollingJob: Job? = null
    private var aircraftPollingJob: Job? = null
    private var speedLimitJob: Job? = null
    private var aiTaggingJob: Job? = null
    private var encounterFlushJob: Job? = null
    private var instantMuteTimerJob: Job? = null
    private var lastAutoThreatSummaryMs: Long = 0L
    private var lastLoggedSpeedLimitMph: Int? = null
    private var lastSabreHistorySig: Int = 0
    private var lastSabreHistoryRecordMs: Long = 0L
    private var locationManager: LocationManager? = null
    private var lastSpeedSampleLocation: Location? = null
    private var locationTrackingStarted = false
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

    private val fusedLocationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { handleLocationUpdate(it) }
        }
    }

    private val systemLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocationUpdate(location)
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        settingsStore = SettingsStore(this)
        tripSummaryStore = TripSummaryStore(this)
        recentDestinationsStore = RecentDestinationsStore(this)
        encounterStore = AlertEncounterStore(this)
        sabreHistoryStore = SabreAlertHistoryStore(this)
        lockoutStore = LockoutStore(this)
        sabreClient = SabreClient(this)
        audioManager = AlertAudioManager(this)
        voiceCoordinator = VoiceCommandCoordinator(this, serviceScope, audioManager)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager

        serviceScope.launch {
            lockoutStore.lockoutsFlow.collect { rules ->
                cachedLockoutRules = rules
            }
        }
        serviceScope.launch {
            encounterStore.encountersFlow
                .map { encounters -> encounters to HeatmapClusterEngine.buildClusters(encounters) }
                .flowOn(Dispatchers.Default)
                .collect { (encounters, clusters) ->
                    cachedEncounters = encounters
                    cachedClusters = clusters
                }
        }

        tripTracker.startSession(destination = RadarAppState.activeDestination.value?.name)
        RadarAppState.updateActiveTrip(tripTracker.snapshot())

        bleManager = UnidenR8BleManager(
            context = this,
            scope = serviceScope,
            onAlertReceived = { alert -> handleUnidenAlert(alert) },
            onMuteStateUpdated = { muted ->
                val current = RadarAppState.unidenConnectionState.value
                if (current is UnidenConnectionState.Connected && current.isMuted != muted) {
                    RadarAppState.updateUnidenConnectionState(current.copy(isMuted = muted))
                }
            }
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
        startLocationTracking()
        NavigatorHolder.initializeInBackground(application)
        startSabrePollingLoop()
        startAircraftPollingLoop()
        runCatching {
            carConnection = CarConnection(this).also { conn ->
                conn.type.observeForever(carConnectionObserver)
            }
        }
        startInstantMuteExpiryWatcher()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE_R8 -> {
                RadarAppState.sendR8Mute()
            }
        }

        promoteToForeground()
        startLocationTracking()

        // Auto-connect to preferred/paired/nearby Uniden R8 if Bluetooth permissions are granted
        val connState = RadarAppState.unidenConnectionState.value
        if ((connState is UnidenConnectionState.Disconnected || connState is UnidenConnectionState.PairingRequired) &&
            bleManager.hasBluetoothPermissions()
        ) {
            bleManager.autoConnectPreferredOrR8(RadarAppState.settings.value.preferredR8Address, scanIfUnpaired = true)
        }

        return START_STICKY
    }

    private fun promoteToForeground() {
        var fgsType = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (hasLocationPermission()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            if (bleManager.hasBluetoothPermissions()) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (fgsType == 0) {
                fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification("Monitoring route, R8 telemetry & SABRE"),
            fgsType
        )
    }

    private fun bindStateActionHooks() {
        RadarAppState.onMuteR8Requested = {
            bleManager.sendMuteCommand()
        }
        RadarAppState.onUserMarkR8Requested = {
            bleManager.sendUserMarkCommand()
        }
        RadarAppState.onMuteR8WithResult = {
            bleManager.sendMuteCommand()
        }
        RadarAppState.onUserMarkR8WithResult = {
            bleManager.sendUserMarkCommand()
        }
        RadarAppState.onAutoConnectR8Requested = {
            bleManager.autoConnectPreferredOrR8(RadarAppState.settings.value.preferredR8Address, scanIfUnpaired = true)
        }
        RadarAppState.onStartBleScanRequested = {
            bleManager.startBleScan()
        }
        RadarAppState.onStopBleScanRequested = {
            bleManager.stopBleScan()
        }
        RadarAppState.onConnectR8DeviceRequested = { device ->
            serviceScope.launch {
                settingsStore.savePreferredR8Address(device.address)
            }
            bleManager.connectPairedR8(device)
        }
        RadarAppState.onConnectR8AddressRequested = { address ->
            serviceScope.launch {
                settingsStore.savePreferredR8Address(address)
            }
            bleManager.connectByAddress(address)
        }
        RadarAppState.onDisconnectR8Requested = {
            bleManager.disconnect()
        }
        RadarAppState.onNavigateToDestinationRequested = { dest ->
            tripTracker.updateDestination(dest.name)
            RadarAppState.updateActiveTrip(tripTracker.snapshot())
            NavigatorHolder.startRoute(dest)
        }
        RadarAppState.onStopGuidanceRequested = {
            NavigatorHolder.stopGuidance()
        }
        RadarAppState.onPollSabreNowRequested = {
            serviceScope.launch { pollSabreOnce() }
        }
        RadarAppState.onAutoDriveRequested = {
            NavigatorHolder.enableAutoDriveSimulation()
        }
        RadarAppState.onSaveAndResetTripRequested = {
            saveCurrentTripAndRestart(forceSave = true)
        }
        RadarAppState.onStartVoiceRecognitionRequested = {
            voiceCoordinator.startListening()
        }
        RadarAppState.onStopVoiceRecognitionRequested = {
            voiceCoordinator.stopListening()
        }
        RadarAppState.onProcessVoiceTranscriptRequested = { transcript ->
            voiceCoordinator.handleTranscript(transcript)
        }
        RadarAppState.onSpeakTtsRequested = { message, flush ->
            audioManager.speak(message, queueFlush = flush)
        }
        RadarAppState.onDestinationSelectedSaveRequested = { dest ->
            serviceScope.launch(Dispatchers.IO) {
                runCatching { recentDestinationsStore.saveDestination(dest) }
            }
        }
        RadarAppState.onDisconnectAndExitRequested = {
            disconnectAndExitService()
        }
        RadarAppState.onLockoutActiveAlertRequested = {
            lockoutCurrentAlertManually()
        }
        RadarAppState.onCrowdVoteRequested = { alertId, vote ->
            sabreClient.submitAlertFeedback(alertId, vote)
        }
        RadarAppState.onReportTrapRequested = { alertType ->
            val loc = RadarAppState.currentLocation.value
            if (loc != null) {
                val roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty()
                val reported = sabreClient.reportNewAlert(alertType, loc, roadName)
                RadarAppState.addDriverReportedAlert(reported)
                serviceScope.launch(Dispatchers.IO) {
                    runCatching { sabreHistoryStore.recordAlerts(listOf(reported)) }
                }
                RadarAppState.appendLog("REPORT", "Logged ${reported.label} at current position")
            } else {
                RadarAppState.appendLog("REPORT", "GPS fix required to report hazard", isWarning = true)
            }
        }
        RadarAppState.onAiTagEncountersRequested = {
            triggerAiEncounterTagging(forceAll = true)
        }
        RadarAppState.onRefreshAircraftRequested = {
            serviceScope.launch { refreshAircraftOnce() }
        }
        RadarAppState.onSilenceAudioRequested = {
            audioManager.silenceRadarSpeech()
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
        RadarAppState.appendLog("SERVICE", "Trip complete & Android Auto disconnected — disconnecting and exiting")
        runCatching { voiceCoordinator.stopListening() }
        runCatching { NavigatorHolder.stopGuidance() }
        runCatching { bleManager.stopBleScan() }
        runCatching { bleManager.disconnect() }
        stopSelf()
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun startLocationTracking() {
        if (!hasLocationPermission() || locationTrackingStarted) return

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_500L)
            .setMinUpdateIntervalMillis(1_000L)
            .build()

        runCatching {
            locationTrackingStarted = true
            fusedLocationClient.lastLocation.addOnSuccessListener { lastLoc ->
                if (lastLoc != null) {
                    handleLocationUpdate(lastLoc)
                }
            }
            fusedLocationClient.requestLocationUpdates(
                request,
                fusedLocationCallback,
                Looper.getMainLooper()
            )
            locationManager?.let { lm ->
                if (runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        1_000L,
                        1f,
                        systemLocationListener,
                        Looper.getMainLooper()
                    )
                } else if (runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
                    lm.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        2_000L,
                        5f,
                        systemLocationListener,
                        Looper.getMainLooper()
                    )
                }
            }
        }.onFailure {
            locationTrackingStarted = false
        }
    }

    private fun handleLocationUpdate(location: Location, fromSimulation: Boolean = false) {
        val enrichedLocation = enrichLocationSpeed(location)
        if (!fromSimulation) {
            RadarAppState.updateLocation(enrichedLocation)
            NavigatorHolder.onLocationUpdated(enrichedLocation)
        }
        RadarAppState.updateActiveTrip(tripTracker.onLocationSample(enrichedLocation))
        refreshSpeedLimitIfNeeded(enrichedLocation)

        val nowMs = System.currentTimeMillis()
        if (nowMs - lastSpatialEvalAtMs >= 1_200L) {
            lastSpatialEvalAtMs = nowMs
            val raw = RadarAppState.rawSabreAlerts.value
            if (raw.isNotEmpty()) {
                applyAheadFilterAndCheckAlerts(enrichedLocation, raw)
            }
            evaluatePredictiveHotspots(enrichedLocation)
            encounterTracker.flushIfIdle(nowMs)?.let { completed ->
                handleCompletedEncounter(completed)
            }
        }
    }

    internal fun enrichLocationSpeed(incoming: Location): Location {
        val copy = Location(incoming)
        val prev = lastSpeedSampleLocation
        lastSpeedSampleLocation = Location(incoming)
        if (!copy.hasSpeed() && prev != null) {
            val dtSec = (incoming.time - prev.time) / 1000.0
            val accuracyOk = !incoming.hasAccuracy() || incoming.accuracy <= 45f
            if (dtSec in 0.5..10.0 && accuracyOk) {
                val distMeters = prev.distanceTo(incoming)
                val derivedMps = (distMeters / dtSec).toFloat()
                if (derivedMps in 0f..90f) {
                    copy.speed = if (derivedMps < 0.45f) 0f else derivedMps
                }
            }
        }
        return copy
    }

    private fun refreshSpeedLimitIfNeeded(location: Location) {
        if (!speedLimitProvider.shouldQuery(location)) return
        if (speedLimitJob?.isActive == true) return
        speedLimitJob = serviceScope.launch {
            speedLimitProvider.maybeFetchRoadLimit(location)
                .onSuccess { resolved ->
                    RadarAppState.updateSpeedLimitMph(resolved.limitMph)
                    if (resolved.limitMph != null && resolved.limitMph != lastLoggedSpeedLimitMph) {
                        lastLoggedSpeedLimitMph = resolved.limitMph
                        val roadSuffix = resolved.roadName?.let { " on $it" }.orEmpty()
                        RadarAppState.appendLog(
                            "LIMIT",
                            "Posted/Road limit ${resolved.limitMph} mph$roadSuffix (${resolved.source})"
                        )
                    }
                }
                .onFailure { err ->
                    RadarAppState.appendLog(
                        "LIMIT",
                        "Speed limit lookup error: ${err.localizedMessage ?: "network timeout"}",
                        isWarning = true
                    )
                }
        }
    }

    private fun startSabrePollingLoop() {
        sabrePollingJob?.cancel()
        sabrePollingJob = serviceScope.launch {
            while (isActive) {
                pollSabreOnce()
                val intervalSec = RadarAppState.settings.value.sabrePollingIntervalSec.coerceIn(10, 120)
                delay(intervalSec * 1_000L)
            }
        }
    }

    private suspend fun pollSabreOnce() {
        val detected = sabreClient.detectInstalledPlugin(forceRefresh = true)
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
            allowStandaloneFallback = settings.useStandaloneSabreFallback
        )
        RadarAppState.updateSabreStatus(status, sabreClient.detectInstalledPlugin())
        recordSabreHistoryThrottled(rawAlerts)
        applyAheadFilterAndCheckAlerts(loc, rawAlerts)
    }

    private fun recordSabreHistoryThrottled(rawAlerts: List<RoadAlert>) {
        if (rawAlerts.isEmpty()) return
        val sig = rawAlerts.fold(rawAlerts.size) { acc, a ->
            31 * acc + a.id.hashCode() + a.type.ordinal
        }
        val nowMs = System.currentTimeMillis()
        if (sig == lastSabreHistorySig && (nowMs - lastSabreHistoryRecordMs) < 300_000L) {
            return
        }
        lastSabreHistorySig = sig
        lastSabreHistoryRecordMs = nowMs
        serviceScope.launch(Dispatchers.IO) {
            runCatching { sabreHistoryStore.recordAlerts(rawAlerts, nowMs) }
        }
    }

    private fun applyAheadFilterAndCheckAlerts(location: Location, rawAlerts: List<RoadAlert>) {
        val settings = RadarAppState.settings.value
        val routePts = RadarAppState.routePoints.value
        val speedMps = if (location.hasSpeed()) location.speed.toDouble() else 0.0
        val bearingDeg = if (location.hasBearing()) location.bearing.toDouble() else null

        val result = AheadFilter.filterAheadPoints(
            carPoint = LatLngPoint(location.latitude, location.longitude),
            bearingDeg = bearingDeg,
            speedMps = speedMps,
            routePoints = routePts,
            rawAlerts = rawAlerts,
            corridorWidthMeters = settings.corridorWidthMeters.toDouble(),
            lookaheadMiles = settings.lookaheadMiles.toDouble()
        )
        RadarAppState.updateSabreAlerts(rawAlerts, result.alerts, result.mode)

        // Check proximity threshold for Android Auto heads-up banner & TTS
        val imminent = result.alerts.firstOrNull {
            it.distanceMiles <= settings.alertThresholdMiles
        }
        if (imminent != null) {
            RadarAppState.updateActiveTrip(tripTracker.onSabreAlert(imminent.id))
            if (audioManager.shouldAnnounceSabre(imminent)) {
                val distText = String.format(Locale.US, "%.1f mi ahead", imminent.distanceMiles)
                val roadText = if (imminent.roadName.isNotBlank()) " on ${imminent.roadName}" else ""
                RadarAppState.postThreatBanner(
                    ThreatBanner(
                        id = imminent.id,
                        title = "${imminent.label} • $distText",
                        subtitle = "${imminent.description}$roadText",
                        isRadar = false,
                        isCritical = imminent.distanceMiles <= 0.6
                    )
                )
                audioManager.speakSabreAlert(imminent)
                RadarAppState.appendLog("ALERT", "${imminent.label} $distText$roadText", isWarning = true)
            }
        }
    }

    private fun handleUnidenAlert(alert: UnidenAlert?) {
        val loc = RadarAppState.currentLocation.value
        val speedMph = RadarAppState.currentSpeedMph.value
        val speedLimit = RadarAppState.speedLimitMph.value
        val roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty()
        val settings = RadarAppState.settings.value

        encounterTracker.onAlertPacket(
            alert = alert,
            location = loc,
            speedMph = speedMph,
            speedLimitMph = speedLimit,
            roadName = roadName,
            sabreAlerts = RadarAppState.rawSabreAlerts.value
        )?.let { completed ->
            handleCompletedEncounter(completed)
        }

        if (alert == null) {
            if (encounterFlushJob?.isActive != true) {
                encounterFlushJob = serviceScope.launch {
                    delay(2_500L)
                    encounterTracker.flushIfIdle()?.let { completed ->
                        handleCompletedEncounter(completed)
                    }
                }
            }
        } else {
            encounterFlushJob?.cancel()
            encounterFlushJob = null
        }

        RadarAppState.updateActiveRadarAlert(alert)
        if (alert == null) return

        val nowMs = System.currentTimeMillis()
        val prevAlert = recentBogeyWindow.lastOrNull()
        val isIoJump = prevAlert != null &&
            prevAlert.band == alert.band &&
            RadarSignalIntelligence.isInstantOnJump(prevAlert.signalBars, alert.signalBars, nowMs - prevAlert.timestampMs)
        recentBogeyWindow.addLast(alert)
        while (recentBogeyWindow.size > 24 || (recentBogeyWindow.isNotEmpty() && nowMs - recentBogeyWindow.first().timestampMs > 8_000L)) {
            recentBogeyWindow.removeFirst()
        }
        val bogeyCount = RadarSignalIntelligence.countActiveBogeys(recentBogeyWindow.toList(), nowMs)

        val instantMuteActive = RadarAppState.isInstantMuteActive(nowMs)
        val suppression = LockoutEngine.evaluateSuppression(
            alert = alert,
            location = loc,
            speedMph = speedMph,
            speedLimitMph = speedLimit,
            settings = settings,
            lockouts = cachedLockoutRules
        )
        val effectiveSuppressionReason = if (instantMuteActive) {
            "Instant Mute (${RadarAppState.remainingInstantMuteSeconds(nowMs)}s)"
        } else {
            suppression.reason
        }
        val muteAudio = instantMuteActive || suppression.shouldMuteAudio

        RadarAppState.updateRfIntelligence(
            bogeys = bogeyCount,
            instantOn = isIoJump || alert.band == RadarBand.POP,
            suppressionReason = effectiveSuppressionReason
        )

        if (suppression.matchedLockout != null && !alert.isMuted && (nowMs - lastAutoLockoutMuteAtMs) > 15_000L) {
            lastAutoLockoutMuteAtMs = nowMs
            bleManager.sendMuteCommand()
            RadarAppState.appendLog("LOCKOUT", "Auto-muted via ${suppression.reason}")
        }

        RadarAppState.updateActiveTrip(tripTracker.onRadarAlert(alert.id))

        val barsText = "${alert.signalBars}/${alert.maxBars}"
        val gunHint = RadarSignalIntelligence.identifyGunFamilyHint(alert.band, alert.frequencyGhz)
        val title = "${alert.band.displayName} ${alert.formattedFrequency()} • ${alert.direction.displayName}"
        val subtitle = buildString {
            append("Signal $barsText")
            if (gunHint != null) append(" • $gunHint")
            if (effectiveSuppressionReason != null) {
                append(" • $effectiveSuppressionReason")
            } else {
                append(if (alert.isMuted) " • Muted" else " • Active Threat")
            }
        }

        if (!muteAudio) {
            RadarAppState.postThreatBanner(
                ThreatBanner(
                    id = alert.id,
                    title = title,
                    subtitle = subtitle,
                    isRadar = true,
                    isCritical = alert.signalBars >= 5 || alert.band.name == "LASER" || isIoJump
                )
            )
            if (audioManager.shouldAnnounceRadar(alert, nowMs)) {
                audioManager.speakRadarAlert(alert)
                RadarAppState.appendLog("R8 HIT", "$title ($barsText)", isWarning = true)
            }
        }

        if (!muteAudio &&
            UnidenThreatSummaryService.shouldAutoTrigger(
                alert = alert,
                nowMs = nowMs,
                lastAutoTriggerMs = lastAutoThreatSummaryMs,
                settings = settings
            )
        ) {
            lastAutoThreatSummaryMs = nowMs
            UnidenThreatSummaryService.requestSummary(
                context = this,
                speakResult = true,
                autoTriggered = true
            )
        }
    }

    private fun handleCompletedEncounter(encounter: AlertEncounter) {
        serviceScope.launch(Dispatchers.IO) {
            encounterStore.saveEncounter(encounter)
            val updatedAll = (listOf(encounter) + cachedEncounters).distinctBy { it.id }

            // Auto-learn stationary K/X false lockouts after 3 consistent passes
            val learnedRule = LockoutEngine.recordCandidatePass(
                candidates = lockoutCandidates,
                lat = encounter.lat,
                lng = encounter.lng,
                band = encounter.band,
                frequencyGhz = encounter.frequencyGhz,
                bearingDeg = encounter.bearingDeg,
                roadName = encounter.roadName,
                sabreCorroborated = encounter.sabreCorroborated,
                existingRules = cachedLockoutRules
            )
            if (learnedRule != null) {
                lockoutStore.saveRule(learnedRule)
                RadarAppState.appendLog(
                    "LOCKOUT",
                    "Auto-learned stationary ${learnedRule.band.displayName} lockout (${learnedRule.passCount} passes)"
                )
            }

            // Trigger Gemini AI class tagging for newly stored untagged encounters
            if (updatedAll.any { !it.aiTagged }) {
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
            runCatching { encounterStore.encountersFlow.first() }.getOrDefault(emptyList())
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
                encounterStore.updateEncounters(updated)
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
        if (!LockoutEngine.isEligibleForAutoLockout(alert.band)) {
            RadarAppState.appendLog("LOCKOUT", "Ka/Laser alerts cannot be locked out for safety", isWarning = true)
            return
        }
        val alreadyLocked = LockoutEngine.findMatchingLockout(alert, loc, cachedLockoutRules) != null
        if (alreadyLocked) {
            if (!alert.isMuted) bleManager.sendMuteCommand()
            RadarAppState.appendLog("LOCKOUT", "${alert.band.displayName} ${alert.formattedFrequency()} is already locked out here")
            return
        }
        val rule = GeoLockoutRule(
            id = java.util.UUID.randomUUID().toString(),
            lat = loc.latitude,
            lng = loc.longitude,
            band = alert.band,
            frequencyGhz = alert.frequencyGhz,
            bearingDeg = loc.takeIf { it.hasBearing() }?.bearing?.toDouble(),
            roadName = RadarAppState.navStepPreview.value?.roadName.orEmpty(),
            isAutoLearned = false,
            passCount = 1,
            enabled = true
        )
        serviceScope.launch(Dispatchers.IO) {
            lockoutStore.saveRule(rule)
            RadarAppState.appendLog("LOCKOUT", "Saved manual GPS lockout for ${alert.band.displayName} ${alert.formattedFrequency()}")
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
        val upcoming = HeatmapClusterEngine.findUpcomingThreatClusters(
            carLocation = LatLngPoint(location.latitude, location.longitude),
            routePoints = routePoints,
            clusters = clusters
        ).firstOrNull()

        RadarAppState.updateUpcomingHotspotWarning(upcoming)
        val nowMs = System.currentTimeMillis()
        if (upcoming != null &&
            upcoming.second <= 1.2 &&
            (upcoming.first.id != lastHotspotAnnouncedId || (nowMs - lastHotspotAnnouncedAtMs) > 300_000L)
        ) {
            lastHotspotAnnouncedId = upcoming.first.id
            lastHotspotAnnouncedAtMs = nowMs
            val c = upcoming.first
            val freqHint = c.dominantFrequencyGhz?.let { String.format(java.util.Locale.US, " %.1f", it) }.orEmpty()
            val msg = "Approaching ${c.dominantBand.displayName}$freqHint hotspot on ${c.roadName}, ${c.encounterCount} prior alerts logged."
            audioManager.speak(msg, queueFlush = false)
            RadarAppState.appendLog("HEATMAP", msg, isWarning = true)
        }
    }

    private fun startAircraftPollingLoop() {
        aircraftPollingJob?.cancel()
        aircraftPollingJob = serviceScope.launch {
            while (isActive) {
                if (RadarAppState.settings.value.showAircraftLayer) {
                    refreshAircraftOnce()
                } else if (RadarAppState.aircraftTargets.value.isNotEmpty()) {
                    RadarAppState.updateAircraftTargets(emptyList())
                }
                delay(35_000L)
            }
        }
    }

    private suspend fun refreshAircraftOnce() {
        val loc = RadarAppState.currentLocation.value ?: return
        val targets = MapOverlaysRepository.fetchNearbyAircraft(loc)
        RadarAppState.updateAircraftTargets(targets)
        val orbiting = targets.firstOrNull { it.isLikelyLawEnforcementOrbit }
        if (orbiting != null) {
            RadarAppState.appendLog(
                "ADS-B",
                "Low-altitude aircraft ${orbiting.callsign} (${orbiting.altitudeFeet} ft, ${orbiting.speedKnots} kt)",
                isWarning = true
            )
        }
    }

    private fun saveCurrentTripAndRestart(forceSave: Boolean) {
        val summary = tripTracker.finishSession(forceSave = forceSave)
        tripTracker.startSession(destination = RadarAppState.activeDestination.value?.name)
        RadarAppState.updateActiveTrip(tripTracker.snapshot())
        if (summary != null) {
            serviceScope.launch(Dispatchers.IO) {
                tripSummaryStore.saveTrip(summary)
                RadarAppState.appendLog(
                    "TRIP",
                    "Saved trip: ${String.format(Locale.US, "%.1f mi", summary.distanceMiles)}, avg ${summary.averageSpeedMph.toInt()} mph, ${summary.totalAlerts} alerts"
                )
            }
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "RadarHUD Telemetry",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps Uniden R8 BLE, SABRE alerts, and Android Auto navigation active"
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val muteIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RadarForegroundService::class.java).apply { action = ACTION_MUTE_R8 },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, RadarForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("RadarHUD Active")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Mute R8", muteIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        encounterTracker.forceFlush()?.let { pending ->
            CoroutineScope(NonCancellable + Dispatchers.IO).launch {
                runCatching { encounterStore.saveEncounter(pending) }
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
        RadarAppState.setServiceRunning(false)
        speedLimitJob?.cancel()
        sabrePollingJob?.cancel()
        aircraftPollingJob?.cancel()
        aiTaggingJob?.cancel()
        encounterFlushJob?.cancel()
        instantMuteTimerJob?.cancel()
        NavigatorHolder.onSimulatedLocationListener = null
        locationTrackingStarted = false
        lastSpeedSampleLocation = null
        runCatching { fusedLocationClient.removeLocationUpdates(fusedLocationCallback) }
        runCatching { locationManager?.removeUpdates(systemLocationListener) }
        runCatching { carConnection?.type?.removeObserver(carConnectionObserver) }
        carConnection = null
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
        voiceCoordinator.destroy()
        bleManager.stopBleScan()
        bleManager.disconnect()
        audioManager.shutdown()
        NavigatorHolder.cleanup()
        serviceScope.cancel()
        super.onDestroy()
    }
}
