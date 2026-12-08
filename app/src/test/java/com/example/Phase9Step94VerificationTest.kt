package com.example

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.db.AutoMuteZoneEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapSpatialClusterEngine
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.lockout.LockoutEngine
import com.example.phone.DIAGNOSTICS_AI_MODEL_OPTIONS
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.LoopDetectorProfile
import com.example.service.SelfModeCorridorFixtures
import com.example.service.SelfModeDriveReplayEngine
import com.example.service.SelfModeLoopScheduler
import com.example.service.SpeedSourceArbitrator
import com.example.state.AdapterType
import com.example.state.AiModelOverrides
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.GeoLockoutRule
import com.example.state.HeatmapTimeWindow
import com.example.state.LatLngPoint
import com.example.state.PerformanceMetricType
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.SpeedLimitSource
import com.example.state.TelemetrySpeedSource
import com.example.state.TrackedBogey
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.V1AnalyzerModeOption
import com.example.trip.TripSessionTracker
import com.example.uniden.BleDetectorServiceMatcher
import com.example.uniden.DetectorBleUuidRegistry
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.RadarDetectorAdapter
import com.example.uniden.SessionManager
import com.example.uniden.UnidenAdapter
import com.example.auto.RadarBandMeterRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.util.UUID

/**
 * Phase 9 Step 9.4 Scoped Verification Unit Suite covering:
 * - Step 9.2a: RadarAdapterCoordinator factory + clean BLE teardown + zero leaked listeners
 * - Step 9.2b & 9.3b-2b: Accel-Brake breakdown formatting + generic "Radar" disconnected labels
 * - Step 9.3a-1/2: Boundaries A (isJunked), B (integer MHz), C (V1AnalyzerMode & capability gating),
 *   E (DetectorBleUuidRegistry & isPriority sorting)
 * - Step 9.3a-3: Boundary F (LoopDetectorProfile selector in Open Headunit Loop)
 * - Step 9.3b-1/2a/2b: Firebase/AppCheck snapshot consistency, global AI model overrides outside
 *   DriverModeSilo, Diagnostics preset/snapshot reporting, and v56.0 release bump invariants.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase9Step94VerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.GENERIC_DETECTOR)
        RadarAppState.setServiceRunning(false)
        RadarAppState.updateR8MutedValue(false)
        RadarAppState.clearRecentR8Telemetry()
        RadarAppState.resetAiModelOverridesToDefaults()
        SelfModeDriveReplayEngine.resetOnProcessStart()
        DetectorBleUuidRegistry.unregisterMatchers(AdapterType.V1_GEN2)
    }

    @After
    fun tearDown() {
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.GENERIC_DETECTOR)
        RadarAppState.setServiceRunning(false)
        RadarAppState.updateR8MutedValue(false)
        RadarAppState.clearRecentR8Telemetry()
        RadarAppState.resetAiModelOverridesToDefaults()
        SelfModeDriveReplayEngine.resetOnProcessStart()
        DetectorBleUuidRegistry.unregisterMatchers(AdapterType.V1_GEN2)
    }

    // =========================================================================
    // Step 9.2a: RadarAdapterCoordinator Factory & Clean BLE Teardown
    // =========================================================================

    @Test
    fun step92a_coordinatorAdapterFactoryAndCleanTeardownZeroLeakedListeners() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val settingsStore = SettingsStore(context)
        val audioManager = AlertAudioManager(context)
        val tripTracker = TripSessionTracker()
        val speedArbitrator = SpeedSourceArbitrator()

        val coordinator = RadarAdapterCoordinator(
            context = context,
            scope = scope,
            settingsStore = settingsStore,
            audioManager = audioManager,
            tripTracker = tripTracker,
            speedSourceArbitrator = speedArbitrator,
            isSimulationIsolationActive = { false },
            cachedAutoMuteZonesProvider = { emptyList() },
            cachedLockoutRulesProvider = { emptyList() },
            onCompletedEncounter = {},
            onActiveRadarVisualChanged = {},
            onEvaluateStandaloneLockoutCue = {},
            onR8SpeedTelemetry = { _, _ -> },
            onR8AltitudeTelemetry = {}
        )

        val autoAdapter = coordinator.selectAdapterType(AdapterType.AUTO)
        assertTrue(autoAdapter is UnidenAdapter)
        assertEquals(AdapterType.AUTO, coordinator.getSelectedAdapterType())

        val unidenAdapter = coordinator.selectAdapterType(AdapterType.UNIDEN)
        assertTrue(unidenAdapter is UnidenAdapter)
        assertEquals(AdapterType.UNIDEN, coordinator.getSelectedAdapterType())

        // Phase 9 safe fallback: V1_GEN2 falls back to UnidenAdapter until Phase 10 V1Gen2Adapter
        val v1FallbackAdapter = coordinator.selectAdapterType(AdapterType.V1_GEN2)
        assertTrue(v1FallbackAdapter is UnidenAdapter)
        assertEquals(AdapterType.V1_GEN2, coordinator.getSelectedAdapterType())

        // Register extra duplicate listener directly to confirm teardown clears all adapter listeners
        v1FallbackAdapter.onBogeyFrame { }
        v1FallbackAdapter.onStateChange { }
        assertTrue(v1FallbackAdapter.bogeyListenerCount() >= 1)
        assertTrue(v1FallbackAdapter.stateListenerCount() >= 1)

        // Verify mid-session disconnectDetector(teardownListeners = false) cleanly rebinds canonical listeners
        coordinator.disconnectDetector(teardownListeners = false)
        assertTrue(v1FallbackAdapter.bogeyListenerCount() >= 1)
        assertTrue(v1FallbackAdapter.stateListenerCount() >= 1)

        // Verify teardown clears all active adapter listeners and cancels coroutines with zero leaks
        coordinator.teardown()
        assertEquals(0, v1FallbackAdapter.bogeyListenerCount())
        assertEquals(0, v1FallbackAdapter.stateListenerCount())

        // Restore default AUTO pref & clean up test resources
        coordinator.selectAdapterType(AdapterType.AUTO)
        coordinator.teardown()
        scope.cancel()
        audioManager.shutdown()
    }

    // =========================================================================
    // Step 9.2b & 9.3b-2b: Accel-Brake Breakdown & Generic "Radar" Disconnected Labels
    // =========================================================================

    @Test
    fun step92b_accelBrakeBreakdownLabelsAndDisconnectedGenericRadarCopy() {
        assertEquals("0–100 launch • 100–0 stop", PerformanceMetricType.ZERO_TO_100_TO_0_KMH.accelBrakePhaseBreakdownLabel())
        assertEquals("0–130 launch • 130–0 stop", PerformanceMetricType.ZERO_TO_130_TO_0_KMH.accelBrakePhaseBreakdownLabel())
        assertEquals("0–160 launch • 160–0 stop", PerformanceMetricType.ZERO_TO_160_TO_0_KMH.accelBrakePhaseBreakdownLabel())
        assertEquals("0–60 launch • 60–0 stop", PerformanceMetricType.ZERO_TO_60_TO_0_MPH.accelBrakePhaseBreakdownLabel())
        assertEquals("0–80 launch • 80–0 stop", PerformanceMetricType.ZERO_TO_80_TO_0_MPH.accelBrakePhaseBreakdownLabel())
        assertEquals("", PerformanceMetricType.ZERO_TO_60_MPH.accelBrakePhaseBreakdownLabel())

        // Disconnected state must emit generic "Radar" label (no static "R8" / "Uniden R8" leaks)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.GENERIC_DETECTOR)
        val disconnectedMute = RadarAdapterCoordinator.sendR8Mute(nowMs = 1_000L)
        assertFalse(disconnectedMute.deliveredToHardware)
        assertTrue(disconnectedMute.message.contains("Radar BLE"))
        assertFalse(disconnectedMute.message.contains("R8"))

        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R4)
        val disconnectedMark = RadarAdapterCoordinator.sendR8UserMark()
        assertFalse(disconnectedMark.deliveredToHardware)
        assertTrue(disconnectedMark.message.contains("Radar BLE"))
        assertFalse(disconnectedMark.message.contains("Uniden R8"))

        // Connected R4 uses dynamic active model shortName/modelName
        RadarAppState.setServiceRunning(true)
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(deviceName = "R4@1234", deviceAddress = "AA:BB:CC:DD:EE:FF")
        )
        RadarAppState.updateR8MutedValue(false)
        val connectedR4Mute = RadarAdapterCoordinator.sendR8Mute(nowMs = 5_000L)
        assertTrue(connectedR4Mute.deliveredToHardware)
        assertTrue(connectedR4Mute.message.contains("R4"))
    }

    // =========================================================================
    // Step 9.3a-1/2: Boundary A (isJunked Exclusion End-to-End)
    // =========================================================================

    @Test
    fun boundaryA_isJunkedExcludedAcrossSessionAudioLockoutHeatmapAndTelemetry() {
        val junkAlert = UnidenAlert(
            id = "junk_ka_1",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            frequencyMhz = 34_700,
            signalBars = 7,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = 10_000L,
            isJunked = true
        )

        // SessionManager rejects junked bogey (stays IDLE, never bypasses debounce or enters ACTIVE)
        val sessionManager = SessionManager()
        val update = sessionManager.onPacket(junkAlert, nowMs = 10_000L)
        assertEquals(null, update.displayAlert)
        assertFalse(SessionManager.shouldBypassDebounce(junkAlert))

        // RadarAppState.recordRecentR8Telemetry drops isJunked alerts
        RadarAppState.recordRecentR8Telemetry(junkAlert, speedMph = 55.0, nowMs = 10_000L)
        assertTrue(RadarAppState.recentR8Telemetry.value.isEmpty())

        // AlertAudioManager refuses to announce isJunked alerts
        val audioManager = AlertAudioManager(context)
        assertFalse(audioManager.shouldAnnounceRadar(junkAlert, nowMs = 10_000L))
        audioManager.shutdown()

        // LockoutEngine excludes isJunked bogeys & alerts
        val loc = Location("gps").apply {
            latitude = 40.7610
            longitude = -73.9810
            bearing = 0f
        }
        val kRule = GeoLockoutRule(
            id = "rule_k_1",
            lat = 40.7610,
            lng = -73.9810,
            radiusMeters = 200.0,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            frequencyMhz = 24_150,
            bearingDeg = 0.0,
            enabled = true
        )
        val junkKBogey = Bogey(
            id = "junk_k",
            band = RadarBand.K,
            frequencyMhz = 24_150,
            signalStrength = 5,
            direction = RadarDirection.FRONT,
            isJunked = true
        )
        assertNull(
            LockoutEngine.findMatchingLockout(
                bogey = junkKBogey,
                location = loc,
                lockouts = listOf(kRule),
                capabilities = DetectorCapabilities.UNIDEN_R8
            )
        )

        // HeatmapSpatialClusterEngine + AutoMuteIntelligenceEngine + RadarHeatmapTileProvider drop isJunked encounters
        val junkEncounter = AlertEncounter(
            id = "enc_junk",
            lat = 40.7610,
            lng = -73.9810,
            band = RadarBand.K,
            frequencyMhz = 24_150,
            peakBars = 4,
            tripSessionId = "t1",
            isJunked = true
        )
        val cleanEncounter = AlertEncounter(
            id = "enc_clean",
            lat = 40.7610,
            lng = -73.9810,
            band = RadarBand.K,
            frequencyMhz = 24_150,
            peakBars = 6,
            tripSessionId = "t2",
            isJunked = false
        )
        val displayFiltered = HeatmapSpatialClusterEngine.filterHeatmapDisplayEncounters(
            encounters = listOf(junkEncounter, cleanEncounter),
            zones = emptyList(),
            visibleBands = RadarBand.entries.toSet(),
            timeWindow = HeatmapTimeWindow.ALL,
            weakSignalThresholdTen = 1,
            showMuted = true
        )
        assertEquals(listOf("enc_clean"), displayFiltered.map { it.id })

        val clusters = HeatmapSpatialClusterEngine.buildSpatialClusters(
            encounters = listOf(junkEncounter),
            zones = emptyList()
        )
        assertTrue(clusters.isEmpty())
        assertFalse(AutoMuteIntelligenceEngine.isEligibleAutoMuteCandidate(junkEncounter))

        val tileProvider = RadarHeatmapTileProvider(initialEncounters = listOf(junkEncounter))
        assertEquals(0, tileProvider.pointCount)
    }

    // =========================================================================
    // Step 9.3a-1/2: Boundary B (Integer frequencyMhz ±5 MHz End-to-End)
    // =========================================================================

    @Test
    fun boundaryB_integerFrequencyMhzFiveMhzToleranceAcrossEngines() {
        assertTrue(SessionManager.matchesSameSourceMhz(RadarBand.KA, 34_712, RadarBand.KA, 34_717))
        assertFalse(SessionManager.matchesSameSourceMhz(RadarBand.KA, 34_712, RadarBand.KA, 34_718))
        assertTrue(SessionManager.isSameKaFrequencyMhz(34_700, 34_705))
        assertFalse(SessionManager.isSameKaFrequencyMhz(34_700, 34_706))

        // HeatmapSpatialClusterEngine groups two encounters 4 MHz apart into one signature, splits 8 MHz apart
        val enc1 = AlertEncounter(
            id = "e1",
            lat = 40.7500,
            lng = -73.9900,
            band = RadarBand.K,
            frequencyMhz = 24_150,
            peakBars = 5,
            tripSessionId = "trip_1",
            startedAtMs = 1_000L,
            endedAtMs = 5_000L
        )
        val enc2Within5Mhz = enc1.copy(
            id = "e2",
            frequencyGhz = 24.154,
            frequencyMhz = 24_154,
            tripSessionId = "trip_2"
        )
        val enc3Outside5Mhz = enc1.copy(
            id = "e3",
            frequencyGhz = 24.158,
            frequencyMhz = 24_158,
            tripSessionId = "trip_3"
        )
        val clusters = HeatmapSpatialClusterEngine.buildSpatialClusters(
            encounters = listOf(enc1, enc2Within5Mhz, enc3Outside5Mhz),
            zones = emptyList()
        )
        assertEquals(1, clusters.size)
        assertEquals(2, clusters.single().signatures.size)

        // AutoMuteIntelligenceEngine merges e1 & e2 (±4 MHz) into a 2-pass suggestion, excludes e3 (+8 MHz)
        val weakE1 = enc1.copy(peakBars = 2)
        val weakE2 = enc2Within5Mhz.copy(peakBars = 2)
        val weakE3 = enc3Outside5Mhz.copy(peakBars = 2)
        val suggestions = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = listOf(weakE1, weakE2, weakE3),
            activeZones = emptyList(),
            rejectedSuggestions = emptyList(),
            nowMs = 10_000L
        )
        assertEquals(1, suggestions.size)
        assertEquals(2, suggestions.single().hitCount)
    }

    // =========================================================================
    // Step 9.3a-1/2: Boundary C (V1AnalyzerMode & Capability Gating)
    // =========================================================================

    @Test
    fun boundaryC_v1AnalyzerModeAndUserMarkAndDetectorGpsCapabilityGating() {
        val adapter = UnidenAdapter(initialModel = UnidenDetectorModel.R8)
        // UnidenAdapter ignores V1AnalyzerMode cleanly
        assertFalse(adapter.sendCommand(DetectorCommand.V1AnalyzerMode(V1AnalyzerModeOption.ALL_BOGEYS)))
        assertFalse(adapter.sendCommand(DetectorCommand.V1AnalyzerMode(V1AnalyzerModeOption.LOGIC)))
        assertFalse(adapter.sendCommand(DetectorCommand.V1AnalyzerMode(V1AnalyzerModeOption.ADVANCED_LOGIC)))

        // Override capabilities to supportsUserMark = false (like Valentine V1 Gen2)
        adapter.overrideCapabilitiesForTest(DetectorCapabilities.VALENTINE_V1_GEN2)
        assertFalse(adapter.sendCommand(DetectorCommand.UserMark))
        val markFeedback = RadarAdapterCoordinator.sendR8UserMark()
        assertFalse(markFeedback.deliveredToHardware)
        assertTrue(markFeedback.message.contains("User Mark not supported"))

        // SpeedSourceArbitrator stays locked to phone/TomTom GPS when supportsDetectorGps == false
        val arbitrator = SpeedSourceArbitrator()
        arbitrator.onGpsSpeed(68.0)
        arbitrator.onTomTomSpeedLimit(55)
        arbitrator.onR8Telemetry(
            speedMph = 72.0,
            speedLimitMph = 65,
            nowMs = 1_000L,
            supportsDetectorGps = false
        )
        val resolved = arbitrator.resolve(
            r8Connected = true,
            nowMs = 1_200L,
            supportsDetectorGps = false
        )
        assertEquals(TelemetrySpeedSource.TOMTOM_GPS, resolved.snapshot.speedSource)
        assertEquals(68.0, resolved.speedMph, 0.01)
        assertEquals(SpeedLimitSource.TOMTOM, resolved.snapshot.speedLimitSource)
        assertEquals(55, resolved.speedLimitMph)
    }

    // =========================================================================
    // Step 9.3a-1/2: Boundary E (BLE UUID Registry & isPriority Sorting)
    // =========================================================================

    @Test
    fun boundaryE_bleUuidRegistryHookAndIsPrioritySorting() {
        val v1ServiceUuid = UUID.fromString("92A0AFF4-9E05-11E2-AA59-F23C91AEC05E")
        assertFalse(DetectorBleUuidRegistry.matchesAdapterType(AdapterType.V1_GEN2, "V1C-LE", listOf(v1ServiceUuid)))

        val v1Matcher = BleDetectorServiceMatcher { name, uuids ->
            (name?.contains("V1C", ignoreCase = true) == true) || uuids.contains(v1ServiceUuid)
        }
        DetectorBleUuidRegistry.registerMatcher(AdapterType.V1_GEN2, v1Matcher)
        assertTrue(DetectorBleUuidRegistry.matchesAdapterType(AdapterType.V1_GEN2, "V1C-LE", listOf(v1ServiceUuid)))
        assertTrue(DetectorBleUuidRegistry.matchesAnyRegisteredDetector(null, listOf(v1ServiceUuid)))

        DetectorBleUuidRegistry.unregisterMatchers(AdapterType.V1_GEN2)
        assertFalse(DetectorBleUuidRegistry.matchesAdapterType(AdapterType.V1_GEN2, "V1C-LE", listOf(v1ServiceUuid)))

        // TrackedBogey & normalized Bogey sort isPriority == true first even over higher band/bars
        val laserNonPriority = TrackedBogey(
            key = "laser_np",
            alertId = "1",
            band = RadarBand.LASER,
            frequencyGhz = null,
            direction = RadarDirection.FRONT,
            signalBars = 8,
            isPriority = false
        )
        val kPriority = TrackedBogey(
            key = "k_prio",
            alertId = "2",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            direction = RadarDirection.SIDE,
            signalBars = 3,
            isPriority = true
        )
        val sortedTracked = RadarBandMeterRenderer.sortBogeysByPriority(listOf(laserNonPriority, kPriority))
        assertEquals("k_prio", sortedTracked.first().key)

        val normLaser = Bogey("l1", RadarBand.LASER, null, 8, RadarDirection.FRONT, isPriority = false)
        val normKPrio = Bogey("k1", RadarBand.K, 24_150, 3, RadarDirection.SIDE, isPriority = true)
        val sortedNorm = RadarBandMeterRenderer.sortNormalizedBogeysByPriority(listOf(normLaser, normKPrio))
        assertEquals("k1", sortedNorm.first().id)
    }

    // =========================================================================
    // Step 9.3a-3: Boundary F (LoopDetectorProfile Open Headunit Loop Switch)
    // =========================================================================

    @Test
    fun boundaryF_openHeadunitLoopDetectorProfileRoutesEphemeralFrames() {
        assertEquals(LoopDetectorProfile.R8, SelfModeDriveReplayEngine.state.value.detectorProfile)

        // Switching to R4 normalizes directional arrows to UNKNOWN via ephemeralLoopAdapter.feedRawPacketForTest
        SelfModeDriveReplayEngine.setLoopDetectorProfile(LoopDetectorProfile.R4)
        assertEquals(LoopDetectorProfile.R4, SelfModeDriveReplayEngine.state.value.detectorProfile)

        val r4Window = SelfModeCorridorFixtures.applyLoopNavThreatWindow(
            sec = 72,
            carPoint = LatLngPoint(40.768, -73.989),
            headingDeg = 12.0,
            effectiveMuted = false,
            cycleStartedAtMs = 1_000L,
            nowMs = 73_000L,
            detectorProfile = LoopDetectorProfile.R4
        )
        assertNotNull(r4Window.activeRadar)
        assertEquals(RadarDirection.UNKNOWN, r4Window.activeRadar?.direction)

        // Switching to STANDALONE_GPS produces zero radar alerts and leaves detector disconnected
        SelfModeDriveReplayEngine.setLoopDetectorProfile(LoopDetectorProfile.STANDALONE_GPS)
        val gpsWindow = SelfModeCorridorFixtures.applyLoopNavThreatWindow(
            sec = 72,
            carPoint = LatLngPoint(40.768, -73.989),
            headingDeg = 12.0,
            effectiveMuted = false,
            cycleStartedAtMs = 1_000L,
            nowMs = 73_000L,
            detectorProfile = LoopDetectorProfile.STANDALONE_GPS
        )
        assertNull(gpsWindow.activeRadar)
        assertEquals(UnidenConnectionState.Disconnected, RadarAppState.unidenConnectionState.value)

        SelfModeLoopScheduler.resetEphemeralLoopAdapter()
    }

    // =========================================================================
    // Step 9.3b & Release Bump (v56.0, AI Runtime Models, Diagnostics Snapshot)
    // =========================================================================

    @Test
    fun step93b_aiModelsGlobalPersistenceDiagnosticsPresetsAndV56ReleaseBump() {
        // Release metadata & v61.9.9.3 invariants
        assertEquals(61, BuildConfig.VERSION_CODE)
        assertEquals("61.9.9.3", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)

        // Default AI model overrides
        val defaults = AiModelOverrides()
        assertEquals("gemini-3.8-flash", defaults.normalizedCopilotModelId)
        assertEquals("gemini-3.5-flash-lite", defaults.normalizedTaggingModelId)
        assertEquals("gemini-3.8-flash", RadarAppState.aiModelOverrides.value.normalizedCopilotModelId)
        assertEquals("gemini-3.5-flash-lite", RadarAppState.aiModelOverrides.value.normalizedTaggingModelId)

        // All 4 presets exist with exact UI labels
        assertEquals(
            listOf("3.8 Flash", "3.5 Flash-Lite", "4 Hydrogen", "4 Argon"),
            DIAGNOSTICS_AI_MODEL_OPTIONS.map { it.shortLabel }
        )

        // Mode switches in DriverModeSilo leave global AI overrides untouched
        val customOverrides = AiModelOverrides(
            aiCopilotModelId = "gemini-4-hydrogen",
            aiTaggingModelId = "gemini-4-argon"
        )
        RadarAppState.updateAiModelOverrides(customOverrides)
        val baseSettings = RadarHudSettings(diagnosticsUnlocked = true)
        val initialModes = DriverModeProfilesState(
            activeMode = DriverMode.ENTHUSIAST,
            enthusiastProfile = baseSettings,
            standardProfile = DriverModeSilo.createDefaultStandardProfile(baseSettings)
        )
        val (toStandard, _) = DriverModeSilo.applyModeSwitch(initialModes, baseSettings, DriverMode.STANDARD)
        DriverModeSilo.applyModeSwitch(toStandard, toStandard.standardProfile, DriverMode.ENTHUSIAST)
        assertEquals("gemini-4-hydrogen", RadarAppState.aiModelOverrides.value.normalizedCopilotModelId)
        assertEquals("gemini-4-argon", RadarAppState.aiModelOverrides.value.normalizedTaggingModelId)

        // Diagnostics snapshot includes AI Models footer + consistent App Check Inactive / Unavailable when uninit
        val snapshot = buildDiagnosticsSystemSnapshot(
            context = context,
            aiCopilotModelId = "gemini-4-hydrogen",
            aiTaggingModelId = "gemini-4-argon"
        )
        val report = snapshot.formatFullSystemSnapshotReport()
        assertTrue(report.endsWith("AI Models: Co-Pilot=gemini-4-hydrogen | Tagging=gemini-4-argon"))

        val firebaseHealthItem = snapshot.apiAndTileCacheItems.first { it.label == "Firebase & App Check" }
        if (firebaseHealthItem.value.contains("Not Initialized")) {
            assertTrue(firebaseHealthItem.value.contains("App Check Inactive"))
            assertTrue(firebaseHealthItem.value.contains("AI Co-Pilot Unavailable (BYOK)"))
            assertFalse(firebaseHealthItem.value.contains("AI Co-Pilot Ready"))
        }
    }
}
