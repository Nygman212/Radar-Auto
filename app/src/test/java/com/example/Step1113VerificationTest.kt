package com.example

import android.bluetooth.BluetoothDevice
import android.content.Context
import android.location.Location
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.auto.RadarNavScreen
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.service.GeospatialExportFormat
import com.example.service.GpsSignalLossMonitor
import com.example.service.RadarForegroundService
import com.example.service.RadarHudFileProvider
import com.example.service.SessionGeospatialExporter
import com.example.service.SpeedSourceArbitrator
import com.example.service.SpeedSourceArbitrator.Companion.MPS_TO_MPH
import com.example.service.TunnelDeadReckoningEngine
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatResolver
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.GeoLockoutRule
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SettingsStore
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.trip.TripSessionTracker
import com.example.uniden.AdapterType
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1Gen2Adapter
import com.example.state.V1AnalyzerModeOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1113VerificationTest {

    private lateinit var context: Context
    private val baseNowMs: Long = 1_890_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(
                deviceName = "R8w",
                deviceAddress = "AA:BB:CC:DD:EE:FF",
                isMuted = false
            )
        )
    }

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        AlertToneSynthesizer.stopActiveTone()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.resetSessionLifecycleForTest()
    }

    private fun createCoordinator(
        scope: CoroutineScope,
        lockoutRulesProvider: () -> List<GeoLockoutRule> = { emptyList() }
    ): RadarAdapterCoordinator {
        return RadarAdapterCoordinator(
            context = context,
            scope = scope,
            settingsStore = SettingsStore(context),
            audioManager = AlertAudioManager(context),
            tripTracker = TripSessionTracker(),
            speedSourceArbitrator = SpeedSourceArbitrator(),
            isSimulationIsolationActive = { false },
            cachedAutoMuteZonesProvider = { emptyList() },
            cachedLockoutRulesProvider = lockoutRulesProvider,
            onCompletedEncounter = {},
            onActiveRadarVisualChanged = {},
            onEvaluateStandaloneLockoutCue = {},
            onR8SpeedTelemetry = { _, _ -> },
            onR8AltitudeTelemetry = {}
        )
    }

    // ── 1. V1 Connectability & CCCD / Handshake TX Sequencing ───────────────────────────────

    @Test
    fun `v1 connectability filters non-connectable adverts, allows unbonded V1G2, and sequences handshake TX FIFO`() {
        assertFalse(
            "Non-connectable V1G2 advertisement must be dropped",
            V1Gen2Adapter.matchesConnectableAdvertisement(
                deviceName = "V1G29981",
                serviceUuids = listOf(V1Gen2Adapter.ESP_SERVICE_UUID),
                isConnectable = false
            )
        )
        assertTrue(
            "Connectable V1G2 advertisement must match without OS bonding",
            V1Gen2Adapter.matchesConnectableAdvertisement(
                deviceName = "V1G29981",
                serviceUuids = emptyList(),
                isConnectable = true
            )
        )
        assertTrue(
            "Connectable unnamed ESP UUID advertisement must match",
            V1Gen2Adapter.matchesConnectableAdvertisement(
                deviceName = null,
                serviceUuids = listOf(V1Gen2Adapter.ESP_SERVICE_UUID),
                isConnectable = true
            )
        )
        assertTrue(UnidenR8BleManager.isLikelyDetectorName("V1G29981"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val adapter = V1Gen2Adapter(context = context, scope = scope)
        try {
            adapter.setHandshakeReadyForTest(false)
            assertTrue(adapter.sendCommand(DetectorCommand.V1AnalyzerMode(V1AnalyzerModeOption.LOGIC)))
            assertEquals("User TX must wait queued before CCCD/MTU handshake completes", 0, adapter.transmittedFramesHistory.size)
            assertEquals(1, adapter.pendingTxQueueSize)

            adapter.completeHandshakeForTest()
            assertEquals(3, adapter.transmittedFramesHistory.size)
            assertEquals(
                "REQ_VERSION (0x01) must precede post-handshake stream",
                V1EspPacketCodec.PACKET_REQ_VERSION,
                V1EspPacketCodec.parseFrame(adapter.transmittedFramesHistory[0])?.packetId
            )
            assertEquals(
                "REQ_START_ALERT_DATA (0x41) must follow REQ_VERSION ahead of queued user TX",
                V1EspPacketCodec.PACKET_REQ_START_ALERT_DATA,
                V1EspPacketCodec.parseFrame(adapter.transmittedFramesHistory[1])?.packetId
            )
            assertEquals(
                "Queued user mode frame must flush after startup ESP commands",
                V1EspPacketCodec.PACKET_REQ_CHANGE_MODE,
                V1EspPacketCodec.parseFrame(adapter.transmittedFramesHistory[2])?.packetId
            )
        } finally {
            adapter.clearListeners()
            scope.cancel()
        }
    }

    // ── 2. Visual-Only W Formatting ──────────────────────────────────────────────────────────

    @Test
    fun `visual-only W suffix formats display labels while keeping hardware capabilities and prefs identical`() {
        assertTrue(UnidenDetectorModel.hasWirelessSuffix("R4W@01"))
        assertTrue(UnidenDetectorModel.hasWirelessSuffix("R8w"))
        assertTrue(UnidenDetectorModel.hasWirelessSuffix("Uniden R9W"))
        assertFalse(UnidenDetectorModel.hasWirelessSuffix("R8@9A1F"))

        assertEquals("Uniden R4W", UnidenDetectorModel.displayModelName("Uniden R4", "R4w"))
        assertEquals("Uniden R8W", UnidenDetectorModel.displayModelName("Uniden R8", "R8W@71"))
        assertEquals("Uniden R9W", UnidenDetectorModel.displayModelName("Uniden R9", "Uniden R9w"))
        assertEquals("Uniden R8", UnidenDetectorModel.displayModelName("Uniden R8", "R8@9A1F"))

        assertEquals("R4W", UnidenDetectorModel.displayShortCode("R4", "R4w"))
        assertEquals("R8W", UnidenDetectorModel.displayShortCode("R8", "R8w"))
        assertEquals("R9W", UnidenDetectorModel.displayShortCode("R9", "R9W"))
        assertEquals("R8", UnidenDetectorModel.displayShortCode("R8", "R8@12"))

        // Strict visual-only invariant: model enum & capabilities remain standard R4/R8/R9
        assertEquals(UnidenDetectorModel.R4, UnidenDetectorModel.detectFromAdvertisedName("R4w"))
        assertEquals(UnidenDetectorModel.R8, UnidenDetectorModel.detectFromAdvertisedName("R8w"))
        assertEquals(UnidenDetectorModel.R9, UnidenDetectorModel.detectFromAdvertisedName("R9W@05"))
        assertEquals(DetectorCapabilities.UNIDEN_R8, UnidenDetectorModel.detectFromAdvertisedName("R8w").capabilities)
    }

    // ── 3. F-06 Mute Re-Latch & Stale Bogey Cleanup ─────────────────────────────────────────

    @Test
    fun `F-06 unmute grace blocks stale re-latch and stale bogey sweep clears alert mute while preserving manual mute`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val coordinator = createCoordinator(scope)
        try {
            // 1. Timed manual mute expiry -> unmutes active alert and opens anti-relatch grace window
            RadarAppState.updateSettings(
                RadarHudSettings(
                    lowSpeedQuietMph = 0,
                    muteAllAlertsUnderSpeedLimit = false,
                    speedThresholdSuppressionEnabled = false
                )
            )
            RadarAppState.updateLocation(
                Location("gps").apply {
                    latitude = 40.9420
                    longitude = -73.8350
                    speed = (45.0 / MPS_TO_MPH).toFloat()
                    accuracy = 5f
                    time = baseNowMs
                }
            )
            val alert = UnidenAlert(
                id = "r8_ka_mute_1",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                signalBars = 5,
                direction = RadarDirection.FRONT,
                isMuted = false,
                timestampMs = baseNowMs
            )
            RadarAppState.updateActiveRadarAlert(alert)
            RadarAdapterCoordinator.sendR8Mute(nowMs = baseNowMs)
            RadarAppState.setManualMuteDeadline(baseNowMs + 5_000L)
            assertTrue(RadarAppState.isManualMuteActive(baseNowMs + 1_000L))

            coordinator.telemetryCoordinator.handleTimedMuteExpired(
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                nowMs = baseNowMs + 6_000L
            )
            assertFalse("Expired timed mute must clear r8Muted", RadarAppState.r8Muted.value)
            assertTrue(
                "Unmute grace window must activate to absorb delayed hardware echo",
                RadarAdapterCoordinator.isUnmuteGraceWindowActive(baseNowMs + 6_200L)
            )

            // Delayed hardware mute echo during grace window must NOT re-latch r8Muted
            RadarAdapterCoordinator.syncHardwareMuteState(true, nowMs = baseNowMs + 6_500L)
            assertFalse(RadarAppState.r8Muted.value)

            // Hardware unmute confirmation re-arms normal sync
            RadarAdapterCoordinator.syncHardwareMuteState(false, nowMs = baseNowMs + 8_000L)
            assertFalse(RadarAdapterCoordinator.isHardwareDetectorMuted())

            // 2. Stale bogey expiry clears alert-scoped suppression, while explicit manual mute persists
            val kBogey = Bogey(
                id = "r8_k_24150_FRONT",
                band = RadarBand.K,
                frequencyMhz = 24_150,
                signalStrength = 4,
                direction = RadarDirection.FRONT,
                isPriority = true,
                isMuted = false
            )
            coordinator.telemetryCoordinator.handleBogeyFrame(
                bogeys = listOf(kBogey),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = baseNowMs + 10_000L,
                onCompletedEncounter = {}
            )
            coordinator.telemetryCoordinator.handleBogeyFrame(
                bogeys = listOf(kBogey),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                capabilities = DetectorCapabilities.UNIDEN_R8,
                nowMs = baseNowMs + 11_600L,
                onCompletedEncounter = {}
            )
            assertNotNull(RadarAppState.activeRadarAlert.value)
            assertTrue(
                "Sweeping stale bogey >2800ms clears active radar alert and alert-scoped states",
                coordinator.telemetryCoordinator.sweepStaleActiveBogeys(nowMs = baseNowMs + 15_000L)
            )
            assertNull(RadarAppState.activeRadarAlert.value)
            assertNull(RadarAppState.activeAlertSuppressionReason.value)

            // Explicit manual mute must remain preserved across stale bogey cleanup
            RadarAdapterCoordinator.sendR8Mute(nowMs = baseNowMs + 15_000L)
            RadarAppState.clearAlertScopedMuteAndSuppressionStates(nowMs = baseNowMs + 15_500L)
            assertTrue(
                "Explicit manual user mute must remain intact after alert-scoped cleanup",
                RadarAppState.r8Muted.value && RadarAdapterCoordinator.isManualMuteLatched()
            )
        } finally {
            coordinator.teardown()
            scope.cancel()
        }
    }

    // ── 4. 36m–85m Pocket GNSS & Moving False-Garage Guard ──────────────────────────────────

    @Test
    fun `pocket GNSS 36m-85m keeps nav continuity without breadcrumbs and moving false-garage guard prevents GPS lost prompt`() {
        val drEngine = TunnelDeadReckoningEngine()
        val initialFix = Location("gps").apply {
            latitude = 40.7500
            longitude = -73.9900
            speed = 12f
            bearing = 0f
            accuracy = 10f
            time = baseNowMs
        }
        drEngine.onLiveGnssFix(initialFix, nowMs = baseNowMs)

        val severeFix = Location(initialFix).apply { accuracy = 120f; time = baseNowMs + 500L }
        assertTrue(
            "Fix > 85m relative to <= 35m anchor must remain classified as degraded accuracy",
            drEngine.isDegradedAccuracyFix(severeFix, nowMs = baseNowMs + 500L)
        )

        val pocketFix = Location("gps").apply {
            latitude = 40.7503
            longitude = -73.9900
            speed = 12f // ~26.8 mph
            bearing = 0f
            accuracy = 60f // Inside 36m..85m pocket GNSS band
            time = baseNowMs + 2_000L
        }
        assertFalse(
            "Moving 60m pocket GNSS fix must bypass degraded hold and preserve continuity",
            drEngine.isDegradedAccuracyFix(pocketFix, nowMs = baseNowMs + 2_000L)
        )
        val drState = drEngine.onLiveGnssFix(pocketFix, nowMs = baseNowMs + 2_000L)
        assertFalse(drState.isActive)
        assertFalse(drState.isHoldingGracePeriod)
        assertTrue(RadarForegroundService.shouldForwardUrbanGnssToNavigator(pocketFix))
        assertFalse(
            "60m pocket GNSS fix must NOT persist into 7-day breadcrumbs (> 35m gate)",
            RadarForegroundService.isAccurateEnoughForBreadcrumbRecording(pocketFix)
        )

        // False-garage guard at >= 5 mph suppresses GPS SIGNAL LOST prompts unless inside an explicit tunnel
        val monitor = GpsSignalLossMonitor()
        monitor.onLocationUpdate(
            location = initialFix,
            roadName = "5th Ave",
            savedZones = emptyList(),
            nowMs = baseNowMs,
            speedMph = 26.8,
            carHardwareSpeedMph = 26.8
        )
        val (guardedState, _) = monitor.onWatchdogTick(
            savedZones = emptyList(),
            nowMs = baseNowMs + 8_000L,
            liveGnssSpeedMph = null,
            carHardwareSpeedMph = 18.0,
            inExplicitTunnel = false
        )
        assertFalse("Moving CarHardware >= 5 mph must suppress false garage banner", guardedState.isGpsLost)
        assertFalse(guardedState.shouldPromptSaveZone)

        // Record pocket GNSS fix on RadarAppState and verify false-garage gate dismisses unmuted prompt
        val liveClockNowMs = System.currentTimeMillis()
        RadarAppState.recordLivePhoneGnssFix(pocketFix, nowMs = liveClockNowMs)
        assertTrue(RadarAppState.hasLivePhoneGnssFix(nowMs = liveClockNowMs + 500L))
        RadarAppState.updateGpsLossMuteState(
            GpsLossMuteState(isGpsLost = true, shouldPromptSaveZone = true, isMutedForGpsLoss = false)
        )
        assertFalse(
            "Live pocket GNSS <= 85m must suppress unmuted GPS loss prompt",
            RadarAppState.gpsLossMuteState.value.shouldPromptSaveZone
        )

        // Explicit tunnel must still allow watchdog trigger even with wheel speed
        val savedTunnelZone = GpsLossZone(
            id = "tunnel_1",
            label = "Lincoln Tunnel",
            entryLat = 40.7500,
            entryLng = -73.9900,
            radiusMeters = 200.0
        )
        val (tunnelState, matched) = monitor.onWatchdogTick(
            savedZones = listOf(savedTunnelZone),
            nowMs = baseNowMs + 8_000L,
            liveGnssSpeedMph = null,
            carHardwareSpeedMph = 30.0,
            inExplicitTunnel = true
        )
        assertTrue(tunnelState.isGpsLost)
        assertTrue(tunnelState.isMutedForGpsLoss)
        assertEquals("tunnel_1", matched?.id)
    }

    // ── 5. Speed-Limit Auto-Mute Recovery ────────────────────────────────────────────────────

    @Test
    fun `speed-limit auto-mute clears immediately on overspeed while lockout and manual mute retain precedence`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatchedCommands = CopyOnWriteArrayList<RadarCommand>()
        val commandJob = scope.launch {
            RadarAppState.commands.collect { dispatchedCommands.add(it) }
        }
        val coordinator = createCoordinator(scope)
        try {
            RadarAppState.updateSettings(
                RadarHudSettings(
                    muteAllAlertsUnderSpeedLimit = true,
                    lowSpeedQuietMph = 0,
                    speedThresholdSuppressionEnabled = false,
                    autoLockoutsEnabled = true
                )
            )
            RadarAppState.updateLocation(
                Location("gps").apply {
                    latitude = 40.9420
                    longitude = -73.8350
                    speed = (28.0 / MPS_TO_MPH).toFloat()
                    accuracy = 5f
                    time = baseNowMs
                }
            )
            RadarAppState.updateSpeedLimitMph(30)
            RadarAppState.updateResolvedSpeedAndLimit(
                speedMph = 28.0,
                speedLimitMph = 30,
                snapshot = SpeedSourceArbitrator().resolve(r8Connected = false, nowMs = baseNowMs).snapshot
            )

            // Step 1: 28 mph in a 30 mph limit -> suppressed as <= Speed Limit
            val kAlert = UnidenAlert(
                id = "k_speed_recover_1",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                signalBars = 4,
                direction = RadarDirection.FRONT,
                isMuted = false,
                timestampMs = baseNowMs
            )
            coordinator.telemetryCoordinator.handleAlert(
                alert = kAlert,
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                nowMs = baseNowMs
            ) {}
            coordinator.telemetryCoordinator.handleAlert(
                alert = kAlert.copy(timestampMs = baseNowMs + 1_600L),
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                nowMs = baseNowMs + 1_600L
            ) {}
            assertTrue(RadarAppState.activeThreatEvent.value!!.isSilent)
            assertTrue(
                RadarAppState.activeAlertSuppressionReason.value?.contains("Speed Limit") == true
            )

            // Step 2: Speed rises to 34 mph (> 30 mph limit) -> releases suppression, unmutes, posts audible threat
            dispatchedCommands.clear()
            RadarAppState.updateResolvedSpeedAndLimit(
                speedMph = 34.0,
                speedLimitMph = 30,
                snapshot = SpeedSourceArbitrator().resolve(r8Connected = false, nowMs = baseNowMs + 3_600L).snapshot
            )
            coordinator.telemetryCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
                speedMph = 34.0,
                speedLimitMph = 30,
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = emptyList(),
                nowMs = baseNowMs + 3_600L
            )

            assertNull(
                "Exceeding speed limit must clear <= Speed Limit suppression reason",
                RadarAppState.activeAlertSuppressionReason.value
            )
            assertFalse(
                "Threat banner must flip audible on overspeed recovery",
                RadarAppState.activeThreatEvent.value!!.isSilent
            )
            assertTrue(
                "DetectorCommand.Unmute must dispatch to active adapter when releasing hardware speed quiet mute",
                coordinator.bleManager.unidenAdapter.commandHistory.contains(DetectorCommand.Unmute)
            )

            val uiState = ActiveThreatResolver.resolve(
                carPoint = LatLngPoint(40.9420, -73.8350),
                carHeadingDeg = 0.0,
                activeRadar = RadarAppState.activeRadarAlert.value,
                aheadAlerts = emptyList(),
                dismissedAlertIds = emptySet(),
                dismissedHotspotIds = emptySet(),
                trafficIncidents = emptyList(),
                upcomingHotspot = null,
                clusters = emptyList(),
                recentR8Telemetry = emptyList(),
                aircraftTargets = emptyList(),
                routePoints = emptyList(),
                speedMph = 34.0,
                speedLimitMph = 30,
                alertThresholdMiles = 2.0,
                settings = RadarAppState.settings.value,
                rfSuppressionReason = RadarAppState.activeAlertSuppressionReason.value,
                mutedRemainingProvider = { _, _ -> 0 },
                nowMs = baseNowMs + 2_000L
            )
            val radarTile = uiState.rankedThreats.firstOrNull { it.category == ActiveThreatCategory.RADAR }
            assertNotNull(radarTile)
            assertFalse(radarTile!!.isMuted)
            assertNull(radarTile.muteReason)

            // Step 3: Active LOCKOUT still overrides overspeed recovery
            val kLockout = GeoLockoutRule(
                id = "lock_k_24150",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                lat = 40.9420,
                lng = -73.8350,
                radiusMeters = 200.0,
                roadName = "Post Rd"
            )
            coordinator.telemetryCoordinator.reevaluateActiveAlertForSpeedOrLimitChange(
                speedMph = 45.0,
                speedLimitMph = 30,
                cachedAutoMuteZones = emptyList(),
                cachedLockoutRules = listOf(kLockout),
                nowMs = baseNowMs + 3_000L
            )
            assertTrue(RadarAppState.activeThreatEvent.value!!.isSilent)
            assertTrue(
                RadarAppState.activeAlertSuppressionReason.value?.contains("Lockout") == true
            )
        } finally {
            commandJob.cancel()
            coordinator.teardown()
            scope.cancel()
        }
    }

    // ── 6. F-05 / F-07 / F-08 / F-09 Architecture Hardening ──────────────────────────────────

    @Test
    fun `hardening verifies cold-start queue drain, K-band 3-bar correlation gate, audio focus watchdog, and BLE TX token`() {
        // Cold-start command queue (F-05 / startup nav race)
        val dest1 = RouteDestination("d1", "First Stop", "Addr 1", 40.71, -74.00)
        val dest2 = RouteDestination("d2", "Final Stop", "Addr 2", 40.72, -73.99)
        RadarAppState.setServiceRunning(false)
        RadarAppState.setCommandCollectorAttached(false)
        assertTrue(RadarAppState.dispatch(RadarCommand.NavigateToDestination(dest1)))
        assertTrue(RadarAppState.dispatch(RadarCommand.NavigateToDestination(dest2)))
        val drained = RadarAppState.drainPendingColdStartCommands()
        assertEquals(1, drained.size)
        assertEquals(dest2, (drained[0] as RadarCommand.NavigateToDestination).destination)
        assertTrue(RadarAppState.drainPendingColdStartCommands().isEmpty())

        // K-band 3-bar Sabre correlation gate
        val carLoc = Location("gps").apply {
            latitude = 40.7000
            longitude = -73.9000
            bearing = 0f
            speed = 25f
            accuracy = 8f
        }
        val aheadPolice = RoadAlert(
            id = "sabre_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Shoulder",
            lat = 40.7040,
            lng = -73.9000,
            timestampSec = baseNowMs / 1_000L
        )
        val twoBarK = UnidenAlert("k2", RadarBand.K, 24.150, signalBars = 2, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false)
        val threeBarK = twoBarK.copy(id = "k3", signalBars = 3)
        assertFalse(RadarSignalIntelligence.correlateWithSabrePolice(twoBarK, false, carLoc, listOf(aheadPolice)).isCorrelated)
        assertTrue(RadarSignalIntelligence.correlateWithSabrePolice(threeBarK, false, carLoc, listOf(aheadPolice)).isCorrelated)

        // BLE TX generation token & unexpected disconnect guard
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val ble = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        try {
            val seq = ble.simulateStartInFlightTxForTest()
            assertFalse("Stale sequence token must NOT clear newer in-flight TX", ble.completeInFlightTxIfMatching(seq - 1L))
            assertTrue(ble.isTxWriteInFlightForTest())
            ble.completeInFlightTxIfMatching(seq)
            assertFalse(ble.isTxWriteInFlightForTest())

            // Mid-drive disconnect guard: no reconnect alert when session never connected a detector
            ble.markSessionConnectedForTest(false)
            assertFalse(ble.handleUnexpectedDisconnectPolicy(status = 8))
            assertFalse(ble.isReconnectScheduledForTest())
        } finally {
            ble.disconnect(clearAdapterListenersOnTeardown = true)
            scope.cancel()
        }

        // Audio focus lease & silenceRadarSpeech cleanup
        val audioManager = AlertAudioManager(context)
        try {
            val method = AlertAudioManager::class.java.getDeclaredMethod("beginCueLease", Boolean::class.javaPrimitiveType)
            method.isAccessible = true
            method.invoke(audioManager, true)
            audioManager.simulateUtteranceStartedForTest("step1113_utt_1")
            assertEquals(1, audioManager.activeUtteranceCountForTest)
            audioManager.silenceRadarSpeech()
            assertFalse(audioManager.hasAudioFocusForTest)
            assertEquals(0, audioManager.activeUtteranceCountForTest)
        } finally {
            audioManager.shutdown()
        }
    }

    // ── 7. GPX .txt Export & FileProvider MIME Type ──────────────────────────────────────────

    @Test
    fun `GPX exports as txt extension with text-plain MIME type, FIFO cap, and FileProvider lookup`() {
        assertEquals("txt", GeospatialExportFormat.GPX.extension)
        assertEquals("text/plain", GeospatialExportFormat.GPX.mimeType)
        assertEquals("Export GPX (.txt)", context.getString(R.string.diagnostics_export_gpx))

        val gpxXml = SessionGeospatialExporter.buildGpx11Xml(
            breadcrumbs = emptyList(),
            encounters = emptyList(),
            sabreAlerts = emptyList(),
            generatedAtMs = baseNowMs
        )
        val file = SessionGeospatialExporter.writeExportFile(
            context = context,
            format = GeospatialExportFormat.GPX,
            content = gpxXml,
            nowMs = baseNowMs
        )
        try {
            assertTrue(file.exists())
            assertTrue(file.name.endsWith("_gpx.txt"))

            val provider = RadarHudFileProvider()
            val mime = provider.getType(Uri.fromFile(file))
            assertEquals("text/plain", mime)

            // Verify FIFO eviction & clear recognize _gpx.txt
            val second = File(file.parentFile, "radarhud_session_20260101_000001_gpx.txt").apply {
                writeText("old export")
                setLastModified(1_000L)
            }
            val (retainedCount, _) = SessionGeospatialExporter.enforceExportFilesFifoCap(
                dir = file.parentFile!!,
                maxBytes = file.length()
            )
            assertEquals(1, retainedCount)
            assertFalse(second.exists())
            assertTrue(file.exists())
            assertEquals(1, SessionGeospatialExporter.clearSessionExportFiles(context))
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }

    // ── 8. Strict Guardrails Regression Check ────────────────────────────────────────────────

    @Test
    fun `strict guardrails remain intact across app identity, Ka Laser POP protection, and 68dp ActionStrip`() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.KA))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.LASER))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.POP))
        assertFalse(LockoutEngine.isEligibleForAutoLockout(RadarBand.KA))
        assertFalse(LockoutEngine.isEligibleForAutoLockout(RadarBand.LASER))
        assertFalse(LockoutEngine.isEligibleForAutoLockout(RadarBand.POP))
        assertEquals(68, RadarNavScreen.computeTopHudActionStripClearancePx(1f))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val coordinator = createCoordinator(scope)
        try {
            assertFalse(coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.KA, 34.712, "guard"))
            assertFalse(coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.LASER, null, "guard"))
            assertFalse(coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.POP, 33.800, "guard"))
        } finally {
            coordinator.teardown()
            scope.cancel()
        }
    }
}
