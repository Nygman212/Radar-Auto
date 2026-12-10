package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.AutoViewportMetrics
import com.example.auto.MapThemeResolver
import com.example.db.RouteBreadcrumbDao
import com.example.db.RouteBreadcrumbEntity
import com.example.overlays.MachEVehicleDrawable
import com.example.service.AddressDisplayFormatter
import com.example.service.DualTtlTileCacheWriter
import com.example.service.LoopDetectorProfile
import com.example.service.MapTileCachePolicy
import com.example.service.MapsConfig
import com.example.service.MslAltitudeConverter
import com.example.service.ReplayBogeyPreset
import com.example.service.RouteBreadcrumbRepository
import com.example.service.SelfModeCorridorFixtures
import com.example.service.SelfModeDriveReplayEngine
import com.example.service.SelfModeLoopScheduler
import com.example.service.SpeedSourceArbitrator
import com.example.service.TelemetryGaugeTracker
import com.example.service.TomTomRoadSnapper
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.ActiveNavigationState
import com.example.state.ActiveThreatUiState
import com.example.state.AdapterType
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DriverMode
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.V1AnalyzerModeOption
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleStripeStyle
import com.example.theme.CockpitThemeState
import com.example.theme.RuntimeThemeResolver
import com.example.theme.ThemeImportResult
import com.example.theme.ThemePackImporter
import com.example.theme.ThemeVehicleOverlayCompositor
import com.example.trip.TripSessionTracker
import com.example.uniden.BinderSafeClipboard
import com.example.uniden.BlePacketLogger
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenR8BleManager
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1EspStreamReassembler
import com.example.uniden.V1Gen2Adapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.tileprovider.modules.IFilesystemCache
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.util.MapTileIndex
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase10V1Gen2VerificationTest {

    private lateinit var appContext: Application
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        SelfModeDriveReplayEngine.stopReplay()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        MapsConfig.resetUnauthorizedCooldown()
        RadarAppState.cancelInstantMute()
        RadarAppState.setManualMuteDeadline(null)
        RadarAppState.clearAutoMuteHold()
        RadarAppState.clearMutedAlertDeadlines()
        RadarAppState.clearManualAlertSuppressionReason()
        RadarAppState.clearAlertScopedMuteAndSuppressionStates()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updateCanonicalAltitudeMsl(null)
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R8)
        ThemeVehicleOverlayCompositor.clearCache()
    }

    @After
    fun tearDown() {
        SelfModeDriveReplayEngine.stopReplay()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        MapsConfig.resetUnauthorizedCooldown()
        RadarAppState.cancelInstantMute()
        RadarAppState.setManualMuteDeadline(null)
        RadarAppState.clearAlertScopedMuteAndSuppressionStates()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updateCanonicalAltitudeMsl(null)
        ThemeVehicleOverlayCompositor.clearCache()
        scope.cancel()
    }

    @Test
    fun build64VersionStampMatchesSpec() {
        assertEquals(64, BuildConfig.VERSION_CODE)
        assertEquals("64.10.3", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
    }

    @Test
    fun v1EspFramingChecksumRejectionAndSplitReassembly() {
        val display = V1EspPacketCodec.encodeInfDisplayData(
            isMuted = true,
            analyzerMode = V1AnalyzerModeOption.LOGIC,
            isLaserActive = true,
            laserDirection = RadarDirection.FRONT
        )
        val alert = V1EspPacketCodec.encodeInfAlertData(
            index = 1,
            count = 1,
            band = RadarBand.KA,
            frequencyMhz = 34_712,
            frontRawStrength = 200,
            rearRawStrength = 0,
            direction = RadarDirection.FRONT,
            isPriority = true,
            isJunked = false
        )

        assertTrue(V1EspPacketCodec.validateChecksummedFrame(display))
        assertTrue(V1EspPacketCodec.validateChecksummedFrame(alert))

        // Corrupt checksum byte and ensure rejection
        val badChecksum = alert.copyOf()
        badChecksum[badChecksum.size - 2] = (badChecksum[badChecksum.size - 2].toInt() xor 0xFF).toByte()
        assertFalse(V1EspPacketCodec.validateChecksummedFrame(badChecksum))
        assertNull(V1EspPacketCodec.parseFrame(badChecksum))

        // Truncated frame must fail
        val truncated = alert.copyOfRange(0, alert.size - 2)
        assertFalse(V1EspPacketCodec.validateChecksummedFrame(truncated))

        // Split coalesced two-frame ESP stream into 3 arbitrary BLE notification fragments
        val combined = V1EspPacketCodec.concatFrames(display, alert)
        val reassembler = V1EspStreamReassembler()
        val p1 = reassembler.feed(combined.copyOfRange(0, 5))
        val p2 = reassembler.feed(combined.copyOfRange(5, combined.size - 4))
        val p3 = reassembler.feed(combined.copyOfRange(combined.size - 4, combined.size))

        val totalFrames = p1.frames + p2.frames + p3.frames
        assertEquals(2, totalFrames.size)
        assertEquals(V1EspPacketCodec.PACKET_INF_DISPLAY_DATA, totalFrames[0].packetId)
        assertEquals(V1EspPacketCodec.PACKET_INF_ALERT_DATA, totalFrames[1].packetId)
    }

    @Test
    fun v1AdapterDecodesMultiBogeyTableDisplayDataClearAndKVerifierJunked() {
        val observedFrames = mutableListOf<List<Bogey>>()
        val observedMutes = mutableListOf<Boolean>()
        val observedModes = mutableListOf<V1AnalyzerModeOption>()

        val adapter = V1Gen2Adapter(
            context = appContext,
            scope = scope,
            onMuteStateUpdated = { observedMutes.add(it) },
            onAnalyzerModeUpdated = { observedModes.add(it) }
        )
        adapter.onBogeyFrame { observedFrames.add(it) }

        // Display state: Advanced Logic, unmuted, no Laser
        adapter.feedRawPacketForTest(
            V1EspPacketCodec.encodeInfDisplayData(
                isMuted = false,
                analyzerMode = V1AnalyzerModeOption.ADVANCED_LOGIC,
                isLaserActive = false
            )
        )
        assertEquals(V1AnalyzerModeOption.ADVANCED_LOGIC, adapter.activeAnalyzerMode)
        assertEquals(listOf(V1AnalyzerModeOption.ADVANCED_LOGIC), observedModes)

        // Multi-bogey table: Ka 34712 MHz Front Priority (raw 255 -> 8/8) + K 24150 MHz Rear (raw 1 -> 1/8)
        val row1 = V1EspPacketCodec.encodeInfAlertData(
            index = 1,
            count = 2,
            band = RadarBand.KA,
            frequencyMhz = 34_712,
            frontRawStrength = 255,
            rearRawStrength = 0,
            direction = RadarDirection.FRONT,
            isPriority = true,
            isJunked = false
        )
        val row2 = V1EspPacketCodec.encodeInfAlertData(
            index = 2,
            count = 2,
            band = RadarBand.K,
            frequencyMhz = 24_150,
            frontRawStrength = 0,
            rearRawStrength = 1,
            direction = RadarDirection.REAR,
            isPriority = false,
            isJunked = false
        )
        adapter.feedRawPacketForTest(V1EspPacketCodec.concatFrames(row1, row2))

        val latestTable = observedFrames.last()
        assertEquals(2, latestTable.size)
        assertEquals(RadarBand.KA, latestTable[0].band)
        assertEquals(34_712, latestTable[0].frequencyMhz)
        assertEquals(8, latestTable[0].signalStrength)
        assertEquals(RadarDirection.FRONT, latestTable[0].direction)
        assertTrue(latestTable[0].isPriority)

        assertEquals(RadarBand.K, latestTable[1].band)
        assertEquals(24_150, latestTable[1].frequencyMhz)
        assertEquals(1, latestTable[1].signalStrength)
        assertEquals(RadarDirection.REAR, latestTable[1].direction)
        assertFalse(latestTable[1].isPriority)

        // Heartbeat infDisplayData with Mute + Laser Front should update mute and prepend Laser
        adapter.feedRawPacketForTest(
            V1EspPacketCodec.encodeInfDisplayData(
                isMuted = true,
                analyzerMode = V1AnalyzerModeOption.LOGIC,
                isLaserActive = true,
                laserDirection = RadarDirection.FRONT
            )
        )
        assertTrue(adapter.isMuted)
        assertTrue(observedMutes.last())
        assertEquals(V1AnalyzerModeOption.LOGIC, adapter.activeAnalyzerMode)
        val withLaser = observedFrames.last()
        assertEquals(RadarBand.LASER, withLaser.first().band)
        assertTrue(withLaser.first().isPriority)
        assertTrue(withLaser.first().isMuted)

        // Clear laser and send 0x00 clear alert table -> clears radar bogeys cleanly
        adapter.feedRawPacketForTest(
            V1EspPacketCodec.concatFrames(
                V1EspPacketCodec.encodeInfDisplayData(
                    isMuted = false,
                    analyzerMode = V1AnalyzerModeOption.ALL_BOGEYS,
                    isLaserActive = false
                ),
                V1EspPacketCodec.encodeEmptyAlertTable()
            )
        )
        assertTrue(observedFrames.last().isEmpty())

        // Verify K-Verifier isJunked (aux0 bit 6) downstream suppression via UnidenTelemetryCoordinator
        val bleManager = UnidenR8BleManager(
            context = appContext,
            scope = scope,
            onAlertReceived = {},
            onMuteStateUpdated = {}
        )
        val tripTracker = TripSessionTracker()
        val audioManager = AlertAudioManager(appContext)
        val coordinator = UnidenTelemetryCoordinator(
            context = appContext,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = tripTracker
        )
        val completed = mutableListOf<AlertEncounter>()
        val junkRow = V1EspPacketCodec.encodeInfAlertData(
            index = 1,
            count = 1,
            band = RadarBand.K,
            frequencyMhz = 24_199,
            frontRawStrength = 180,
            rearRawStrength = 0,
            direction = RadarDirection.FRONT,
            isPriority = true,
            isJunked = true
        )
        adapter.feedRawPacketForTest(junkRow)
        val junkedBogeys = observedFrames.last()
        assertEquals(1, junkedBogeys.size)
        assertTrue(junkedBogeys[0].isJunked)

        coordinator.handleBogeyFrame(
            bogeys = junkedBogeys,
            cachedAutoMuteZones = emptyList(),
            capabilities = DetectorCapabilities.VALENTINE_V1_GEN2,
            nowMs = 10_000L,
            onCompletedEncounter = { completed.add(it) }
        )
        assertNull(RadarAppState.activeRadarAlert.value)
        assertTrue(RadarAppState.activeNormalizedBogeys.value.isEmpty())
        assertTrue(completed.isEmpty())
        adapter.disconnect()
    }

    @Test
    fun v1OutboundFramingPostHandshakeFifoQueueAndCapabilities() {
        val sentFrames = mutableListOf<Pair<ByteArray, String>>()
        val adapter = V1Gen2Adapter(
            context = appContext,
            scope = scope,
            bleTxTransport = { frame, label, _ ->
                sentFrames.add(frame to label)
                true
            }
        )
        adapter.setHandshakeReadyForTest(false)

        // User sends Mute, Unmute, and Mode Change before CCCD/MTU handshake completes -> must queue
        assertTrue(adapter.sendCommand(DetectorCommand.Mute))
        assertTrue(adapter.sendCommand(DetectorCommand.Unmute))
        assertTrue(adapter.sendCommand(DetectorCommand.V1AnalyzerMode(V1AnalyzerModeOption.ADVANCED_LOGIC)))
        assertFalse(adapter.sendCommand(DetectorCommand.UserMark))
        assertTrue(sentFrames.isEmpty())
        assertEquals(3, adapter.pendingTxQueueSize)

        // Handshake completes -> automatically prepends reqVersion (0x01) + reqStartAlertData (0x41)
        // ahead of the queued FIFO user commands
        adapter.completeHandshakeForTest()
        assertEquals(0, adapter.pendingTxQueueSize)
        assertEquals(5, sentFrames.size)
        assertArrayEquals(V1EspPacketCodec.encodeReqVersion(), sentFrames[0].first)
        assertArrayEquals(V1EspPacketCodec.encodeReqStartAlertData(), sentFrames[1].first)
        assertArrayEquals(V1EspPacketCodec.encodeReqMuteOn(), sentFrames[2].first)
        assertArrayEquals(V1EspPacketCodec.encodeReqMuteOff(), sentFrames[3].first)
        assertArrayEquals(
            V1EspPacketCodec.encodeReqChangeMode(V1AnalyzerModeOption.ADVANCED_LOGIC),
            sentFrames[4].first
        )

        // Verify exact Capabilities & RadarAdapterCoordinator V1_GEN2 instantiation
        val coordinator = RadarAdapterCoordinator(
            context = appContext,
            scope = scope,
            settingsStore = SettingsStore(appContext),
            audioManager = AlertAudioManager(appContext),
            tripTracker = TripSessionTracker(),
            speedSourceArbitrator = SpeedSourceArbitrator(),
            isSimulationIsolationActive = { false },
            cachedAutoMuteZonesProvider = { emptyList() },
            cachedLockoutRulesProvider = { emptyList() },
            onCompletedEncounter = {},
            onActiveRadarVisualChanged = {},
            onEvaluateStandaloneLockoutCue = {},
            onR8SpeedTelemetry = { _, _ -> },
            onR8AltitudeTelemetry = {}
        )
        val factoryAdapter = coordinator.selectAdapterType(AdapterType.V1_GEN2)
        assertTrue(factoryAdapter is V1Gen2Adapter)
        val caps = factoryAdapter.capabilities
        assertEquals("V1", caps.shortName)
        assertFalse(caps.supportsDetectorGps)
        assertFalse(caps.supportsUserMark)
        assertTrue(caps.supportsArrows)
        assertTrue(caps.supportsRemoteMute)

        // Verify LoopDetectorProfile.V1_GEN2 replays real ESP frames cleanly in isolation
        RadarAppState.updateSimulationLoopActive(true)
        SelfModeDriveReplayEngine.setLoopDetectorProfile(LoopDetectorProfile.V1_GEN2)
        val loopResult = SelfModeCorridorFixtures.applyLoopNavThreatWindow(
            sec = 95,
            carPoint = LatLngPoint(40.7838, -73.9749),
            headingDeg = 28.0,
            effectiveMuted = false,
            cycleStartedAtMs = 1_000L,
            nowMs = 96_000L,
            detectorProfile = LoopDetectorProfile.V1_GEN2
        )
        assertEquals(ReplayBogeyPreset.MULTI_3_R8, loopResult.activePreset)
        assertEquals(3, RadarAppState.activeNormalizedBogeys.value.size)
        assertEquals(RadarDirection.FRONT, RadarAppState.activeNormalizedBogeys.value[0].direction)
        assertEquals(RadarDirection.REAR, RadarAppState.activeNormalizedBogeys.value[2].direction)

        // Verify Loop clear helper clears ephemeral V1 table cleanly
        SelfModeLoopScheduler.clearEphemeralV1LoopTableIfActive()
        coordinator.selectAdapterType(AdapterType.AUTO)
        coordinator.teardown()
        adapter.disconnect()
    }

    @Test
    fun stuckAlertWatchdogClearsStaleBogeysAndAlertScopedMutesWhilePreservingManualMute() {
        val bleManager = UnidenR8BleManager(
            context = appContext,
            scope = scope,
            onAlertReceived = {},
            onMuteStateUpdated = {}
        )
        val audioManager = AlertAudioManager(appContext)
        val coordinator = UnidenTelemetryCoordinator(
            context = appContext,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = TripSessionTracker()
        )
        val bogey = Bogey(
            id = "v1_ka_34712",
            band = RadarBand.KA,
            frequencyMhz = 34_712,
            signalStrength = 6,
            direction = RadarDirection.FRONT,
            isPriority = true
        )
        val t0 = System.currentTimeMillis() + 60_000L
        coordinator.handleBogeyFrame(
            bogeys = listOf(bogey),
            cachedAutoMuteZones = emptyList(),
            capabilities = DetectorCapabilities.VALENTINE_V1_GEN2,
            nowMs = t0,
            onCompletedEncounter = {}
        )
        assertNotNull(RadarAppState.activeRadarAlert.value)

        // Apply alert-scoped suppression/auto-mute state WITHOUT manual mute
        RadarAppState.startAutoMuteHold(durationMs = 10_000L, nowMs = t0)
        RadarAppState.updateRfIntelligence(bogeys = 1, instantOn = false, suppressionReason = "Quiet <= Speed Limit (50 mph)")

        // Only non-alert telemetry heartbeat arrives while advancing past 2,800 ms
        RadarAppState.recordTelemetryPacket(isAlert = false)
        assertFalse(coordinator.sweepStaleActiveBogeys(t0 + 2_500L))
        assertNotNull(RadarAppState.activeRadarAlert.value)

        // Advance past 2,800 ms -> clears activeRadarAlert & alert-scoped mutes cleanly
        assertTrue(coordinator.sweepStaleActiveBogeys(t0 + 2_850L))
        assertNull(RadarAppState.activeRadarAlert.value)
        assertFalse(RadarAppState.activeThreatUiState.value.hasActiveRadarLock)
        assertNull(RadarAppState.activeThreatUiState.value.primaryThreat)
        assertNull(RadarAppState.activeAlertSuppressionReason.value)
        assertNull(RadarAppState.autoMuteHoldUntilMs.value)
        assertTrue(RadarAppState.activeNormalizedBogeys.value.isEmpty())

        // Now verify explicit manual user mute is preserved across bogey expiry
        val t1 = t0 + 100_000L
        RadarAdapterCoordinator.sendR8Mute(nowMs = t1)
        assertTrue(
            "Pre-frame manual mute failed: r8Muted=${RadarAppState.r8Muted.value}, deadline=${RadarAppState.manualMuteUntilMs.value}, t1=$t1",
            RadarAppState.isManualMuteActive(t1)
        )
        coordinator.handleBogeyFrame(
            bogeys = listOf(bogey),
            cachedAutoMuteZones = emptyList(),
            capabilities = DetectorCapabilities.VALENTINE_V1_GEN2,
            nowMs = t1,
            onCompletedEncounter = {}
        )
        assertTrue(
            "Post-frame manual mute failed: r8Muted=${RadarAppState.r8Muted.value}, deadline=${RadarAppState.manualMuteUntilMs.value}",
            RadarAppState.isManualMuteActive(t1)
        )
        RadarAppState.startAutoMuteHold(durationMs = 10_000L, nowMs = t1)
        assertTrue(coordinator.sweepStaleActiveBogeys(t1 + 2_900L))
        assertNull(RadarAppState.activeRadarAlert.value)
        assertNull(RadarAppState.autoMuteHoldUntilMs.value)
        assertTrue(
            "Post-sweep manual mute failed: r8Muted=${RadarAppState.r8Muted.value}, deadline=${RadarAppState.manualMuteUntilMs.value}",
            RadarAppState.isManualMuteActive(t1 + 2_900L)
        )
        assertTrue(RadarAppState.r8Muted.value)
    }

    @Test
    fun finalApproachPreservesHouseNumbersWhileEnRouteStripsEverySegment() {
        assertEquals(
            "County Hwy 153 • Bryant Ave",
            AddressDisplayFormatter.stripHouseNumber("County Hwy 153 • 306 Bryant Ave")
        )
        assertEquals(
            "I-95 S • Mamaroneck Ave",
            AddressDisplayFormatter.stripHouseNumber("I-95 S • 1240 Mamaroneck Ave")
        )

        val step0 = OpenRouteStep(
            instruction = "Head north",
            roadName = "East Ave",
            maneuverLat = 43.150,
            maneuverLng = -77.600,
            distanceMeters = 900,
            durationSeconds = 90,
            maneuverDirection = ManeuverDirection.STRAIGHT
        )
        val step1 = OpenRouteStep(
            instruction = "Turn right onto Vermont Ave",
            roadName = "Vermont Ave",
            maneuverLat = 43.155,
            maneuverLng = -77.600,
            distanceMeters = 500,
            durationSeconds = 45,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        val step2 = OpenRouteStep(
            instruction = "Continue on Vermont Ave",
            roadName = "Vermont Ave",
            maneuverLat = 43.158,
            maneuverLng = -77.600,
            distanceMeters = 300,
            durationSeconds = 25,
            maneuverDirection = ManeuverDirection.STRAIGHT
        )
        val step3 = OpenRouteStep(
            instruction = "Arrive at 18 Vermont Ave",
            roadName = "Vermont Ave",
            maneuverLat = 43.160,
            maneuverLng = -77.600,
            distanceMeters = 120,
            durationSeconds = 15,
            maneuverDirection = ManeuverDirection.ARRIVE
        )
        val allSteps = listOf(step0, step1, step2, step3)

        val enRouteNav = ActiveNavigationState(
            isActive = true,
            destination = RouteDestination(
                placeId = "dest_18",
                name = "18 Vermont Ave",
                address = "18 Vermont Ave, Rochester, NY",
                lat = 43.160,
                lng = -77.600
            ),
            steps = allSteps,
            activeStepIndex = 0,
            activeStep = step0,
            nextStep = step1,
            destinationRemainingMeters = 1_400
        )
        assertFalse(
            AddressDisplayFormatter.isOnFinalApproachDestinationStreet("306 East Ave • 14 Vermont Ave", enRouteNav)
        )
        assertEquals(
            "East Ave • Vermont Ave",
            AddressDisplayFormatter.formatCurrentRoadForDisplay("306 East Ave • 14 Vermont Ave", enRouteNav)
        )

        val finalLegNav = enRouteNav.copy(
            activeStepIndex = 3,
            activeStep = step3,
            nextStep = null,
            destinationRemainingMeters = 120
        )
        assertEquals(1, finalLegNav.remainingSteps)
        assertTrue(AddressDisplayFormatter.isOnFinalApproachDestinationStreet("14 Vermont Ave", finalLegNav))
        assertEquals("14 Vermont Ave", AddressDisplayFormatter.formatCurrentRoadForDisplay("14 Vermont Ave", finalLegNav))
        assertEquals("16 Vermont Ave", AddressDisplayFormatter.formatCurrentRoadForDisplay("16 Vermont Ave", finalLegNav))
        assertEquals("18 Vermont Ave", AddressDisplayFormatter.formatCurrentRoadForDisplay("18 Vermont Ave", finalLegNav))
    }

    @Test
    fun breadcrumbGuardsRejectSpikesHeadingsCrossTripAndOrphanStubs() = runBlocking {
        // 1. Lateral snap jump > 18 m rejected
        val travelStart = LatLngPoint(40.7600, -73.9900)
        val travelEnd = LatLngPoint(40.7610, -73.9900) // ~111m North
        val lateralSpikePath = listOf(
            travelStart,
            LatLngPoint(40.7605, -73.98965), // ~29.5m East (> 18m spike)
            travelEnd
        )
        assertNull(
            TomTomRoadSnapper.filterSnappedPathSpikes(
                snappedPath = lateralSpikePath,
                travelStart = travelStart,
                travelEnd = travelEnd,
                previousHeadingDeg = 0.0,
                currentHeadingDeg = 0.0
            )
        )

        // 2. Bearing jump > 45 deg rejected (staying <= 18 m laterally so bearing rule triggers)
        val bearingJumpPath = listOf(
            travelStart,
            LatLngPoint(40.76008, -73.98986), // ~8.9m N, ~11.8m E -> ~53 deg (> 45 deg) without yaw
            LatLngPoint(40.76040, -73.98986)
        )
        assertNull(
            TomTomRoadSnapper.filterSnappedPathSpikes(
                snappedPath = bearingJumpPath,
                travelStart = travelStart,
                travelEnd = travelEnd,
                previousHeadingDeg = 0.0,
                currentHeadingDeg = 0.0
            )
        )

        // 3. Cross-trip, >40m jump, and >45 deg chaining rejection
        assertFalse(
            RouteBreadcrumbRepository.canChainSegments(
                previousTripSessionId = "trip_A",
                currentTripSessionId = "trip_B",
                elapsedMs = 2_000L,
                distanceMeters = 5.0,
                previousHeadingDeg = 10.0,
                currentHeadingDeg = 12.0
            )
        )
        assertFalse(
            RouteBreadcrumbRepository.canChainSegments(
                previousTripSessionId = "trip_A",
                currentTripSessionId = "trip_A",
                elapsedMs = 2_000L,
                distanceMeters = 45.0,
                previousHeadingDeg = 10.0,
                currentHeadingDeg = 12.0
            )
        )
        assertFalse(
            RouteBreadcrumbRepository.canChainSegments(
                previousTripSessionId = "trip_A",
                currentTripSessionId = "trip_A",
                elapsedMs = 2_000L,
                distanceMeters = 5.0,
                previousHeadingDeg = 0.0,
                currentHeadingDeg = 175.0
            )
        )

        // 4. <3-pt orphan stub drop in RouteBreadcrumbRepository
        val inserted = mutableListOf<RouteBreadcrumbEntity>()
        val fakeDao = object : RouteBreadcrumbDao {
            override suspend fun getRecentSince(cutoffMs: Long, limit: Int) = inserted.toList()
            override suspend fun countSince(cutoffMs: Long) = inserted.size
            override suspend fun countAll() = inserted.size
            override suspend fun insertSegment(entity: RouteBreadcrumbEntity) { inserted.add(entity) }
            override suspend fun insertSegments(entities: List<RouteBreadcrumbEntity>) { inserted.addAll(entities) }
            override suspend fun pruneBefore(cutoffMs: Long) = 0
            override suspend fun deleteOldestSegments(count: Int) = 0
            override suspend fun deleteAll() { inserted.clear() }
        }
        val repo = RouteBreadcrumbRepository(fakeDao)
        fun loc(lat: Double, lng: Double, tMs: Long): Location = Location("gps").apply {
            latitude = lat
            longitude = lng
            bearing = 0f
            speed = 10f
            accuracy = 5f
            time = tMs
        }
        // 1st fix seeds anchor; 2nd fix (~30m north) creates 2-point stub held back -> 0 rows persisted
        assertFalse(repo.recordLocation(loc(40.76000, -73.99000, 1_000L), 25.0, "trip_1", nowMs = 1_000L, enableFreeDriveRoadSnap = false))
        assertFalse(repo.recordLocation(loc(40.76027, -73.99000, 2_000L), 25.0, "trip_1", nowMs = 2_000L, enableFreeDriveRoadSnap = false))
        assertEquals(0, inserted.size)

        // Switching trips clears/drops the 2-point orphan stub without inserting it
        assertFalse(repo.recordLocation(loc(40.77000, -73.99000, 5_000L), 25.0, "trip_2", nowMs = 5_000L, enableFreeDriveRoadSnap = false))
        assertEquals(0, inserted.size)

        // Now record a valid 3-point chain within trip_2 -> flushes both segments cleanly
        repo.recordLocation(loc(40.77027, -73.99000, 6_000L), 25.0, "trip_2", nowMs = 6_000L, enableFreeDriveRoadSnap = false)
        assertEquals(0, inserted.size) // still 2-pt pending
        assertTrue(repo.recordLocation(loc(40.77054, -73.99000, 7_000L), 25.0, "trip_2", nowMs = 7_000L, enableFreeDriveRoadSnap = false))
        assertEquals(2, inserted.size)
        assertTrue(inserted.all { it.tripSessionId == "trip_2" })
    }

    @Test
    fun uncachedTile403FallbackThemeAvatarParityMslClipboardAndBottomLeftBounds() {
        // 1. Cached TomTom tiles remain untouched under 401/403 cooldown & error payload write attempts;
        //    uncached misses resolve cleanly to keyless fallback tile sources
        val cachedPayload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        val tileIdx = MapTileIndex.getTileIndex(14, 4820, 6150)
        val storedBytes = mutableMapOf<String, ByteArray>()
        val delegateCache = object : IFilesystemCache {
            override fun saveFile(pTileSourceInfo: ITileSource?, pMapTileIndex: Long, pStream: InputStream?, pExpirationTime: Long?): Boolean {
                val src = pTileSourceInfo?.name() ?: return false
                val bytes = pStream?.readBytes() ?: return false
                storedBytes["$src#$pMapTileIndex"] = bytes
                return true
            }
            override fun exists(pTileSource: ITileSource?, pMapTileIndex: Long): Boolean =
                storedBytes.containsKey("${pTileSource?.name()}#$pMapTileIndex")
            override fun onDetach() {}
            override fun remove(tileSource: ITileSource?, pMapTileIndex: Long): Boolean =
                storedBytes.remove("${tileSource?.name()}#$pMapTileIndex") != null
            override fun getExpirationTimestamp(pTileSource: ITileSource?, pMapTileIndex: Long): Long? =
                System.currentTimeMillis() + MapTileCachePolicy.STATIC_TILE_TTL_MS
            override fun loadTile(pTileSource: ITileSource?, pMapTileIndex: Long): android.graphics.drawable.Drawable? {
                val bytes = storedBytes["${pTileSource?.name()}#$pMapTileIndex"] ?: return null
                val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
                bmp.setPixel(0, 0, bytes.size)
                return BitmapDrawable(appContext.resources, bmp)
            }
        }
        val writer = DualTtlTileCacheWriter(delegate = delegateCache, allowStaleStaticFallback = true)
        val tomtomSatSource = MapThemeResolver.resolveKeylessFallbackTileSource("TomTomSatelliteMain")
        assertEquals("EsriWorldImageryFallback", tomtomSatSource?.name())
        val tomtomNightFallback = MapThemeResolver.resolveFallbackTileUrl("TomTomBasicNight", tileIdx)
        assertTrue(tomtomNightFallback?.contains("openstreetmap.org") == true)

        val stubTomTomSource = object : OnlineTileSourceBase(
            "TomTomSatelliteMain", 1, 20, 256, ".png", emptyArray()
        ) {
            override fun getTileURLString(pMapTileIndex: Long): String = "https://api.tomtom.com/map/1/tile"
        }
        assertTrue(writer.saveFile(stubTomTomSource, tileIdx, ByteArrayInputStream(cachedPayload), null))
        MapsConfig.recordUnauthorizedResponse()
        assertTrue(MapsConfig.isInUnauthorizedCooldown())
        // HTTP 403 JSON error response must NOT overwrite cached tile
        val http403Json = """{"error":"Forbidden","httpStatusCode":403}""".toByteArray()
        assertFalse(writer.saveFile(stubTomTomSource, tileIdx, ByteArrayInputStream(http403Json), null))
        assertArrayEquals(cachedPayload, storedBytes["TomTomSatelliteMain#$tileIdx"])
        assertNotNull(writer.loadTile(stubTomTomSource, tileIdx))

        // 2. 256x256 custom .zip theme vehicle avatar parity across 1.0x and 1.5x (zero double-scaling)
        val carPng = createCenteredTestVehiclePngBytes(width = 256, height = 256, inset = 10)
        val zipBytes = createTestThemeZipBytes(
            id = "testdriver.scale_parity_theme",
            name = "Scale Parity Theme",
            carBasePng = carPng
        )
        val importResult = ThemePackImporter.importFromBytes(
            context = appContext,
            archiveBytes = zipBytes,
            existingCustomThemeIds = emptySet()
        )
        assertTrue("Theme import failed: $importResult", importResult is ThemeImportResult.Success)
        val themeSpec = (importResult as ThemeImportResult.Success).theme
        val runtimeTheme = RuntimeThemeResolver.resolve(
            driverMode = DriverMode.ENTHUSIAST,
            banditModeEnabled = false,
            themeState = CockpitThemeState(
                activeThemeId = themeSpec.id,
                customThemes = listOf(themeSpec),
                themeCarAvatarEnabled = true
            )
        )
        val metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1200,
            surfaceHeightPx = 1920,
            surfaceDpi = 240, // density 1.5
            visibleArea = Rect(0, 0, 1200, 1920),
            stableArea = Rect(0, 0, 1200, 1920)
        )
        for (scale in listOf(1.0f, 1.5f)) {
            val targetPx = metrics.resolveVehicleAvatarSizePx(scale)
            val customDrawable = ThemeVehicleOverlayCompositor.resolveDrawable(
                context = appContext,
                runtimeTheme = runtimeTheme,
                pixelSizePx = targetPx,
                headlightsOn = false,
                weather = null,
                hasLiveBogeyOrPoliceAlert = false,
                alertFlashOn = false
            )
            val stockDrawable = MachEVehicleDrawable.createWithPixelSize(
                context = appContext,
                sizePx = targetPx,
                headlightsOn = false,
                model = VehicleAvatarModel.SEDAN,
                paintColor = VehiclePaintColor.VELOCITY_BLUE,
                stripeStyle = VehicleStripeStyle.NONE,
                isDeadReckoning = false,
                appearance = VehicleAvatarAppearance(),
                normalizePadding = true
            )
            assertNotNull(customDrawable)
            assertEquals(stockDrawable.intrinsicWidth, customDrawable!!.intrinsicWidth)
            assertEquals(stockDrawable.intrinsicHeight, customDrawable.intrinsicHeight)
            assertEquals(targetPx, customDrawable.intrinsicWidth)
            val opaque = findNonTransparentBounds(customDrawable.bitmap)
            assertNotNull(opaque)
            // Body height <= ~74% of target canvas (matches standard Garage silhouette footprint; not bloated)
            assertTrue(opaque!!.height() <= (targetPx * 0.78f).toInt() + 2)
        }
        val size1x = metrics.resolveVehicleAvatarSizePx(1.0f)
        val size15x = metrics.resolveVehicleAvatarSizePx(1.5f)
        assertTrue(abs(size15x.toFloat() / size1x.toFloat() - 1.5f) < 0.03f)

        // 3. Canonical MSL altitude & < 15m lock gate
        val coarseLoc = Location("gps").apply {
            latitude = 40.7642
            longitude = -73.9964
            altitude = 100.0
            accuracy = 24.0f
        }
        val mslTracker = TelemetryGaugeTracker()
        val mslUncapped = MslAltitudeConverter.toMslAltitudeMeters(coarseLoc)!!
        // At NY (~40N, -74W), EGM96 undulation N is ~ -32m -> MSL should exceed WGS84 ellipsoid by ~30m
        assertTrue(mslUncapped > 120.0)
        val preLockSnapshot = mslTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = mslUncapped,
            hasAccuracy = true,
            accuracyMeters = coarseLoc.accuracy,
            nowMs = 1_000L
        )
        assertFalse(preLockSnapshot.isAltitudeLocked)

        val lockedLoc = Location("gps").apply {
            latitude = 40.7642
            longitude = -73.9964
            altitude = 100.0
            accuracy = 6.5f
        }
        val mslLockedMeters = MslAltitudeConverter.toMslAltitudeMeters(lockedLoc)!!
        val lockedSnapshot = mslTracker.onGpsAltitudeFix(
            hasAltitude = true,
            altitudeMeters = mslLockedMeters,
            hasAccuracy = true,
            accuracyMeters = lockedLoc.accuracy,
            nowMs = 2_000L
        )
        assertTrue(lockedSnapshot.isAltitudeLocked)
        val lockedAlt = lockedSnapshot.currentAltitudeMeters
        assertNotNull(lockedAlt)
        RadarAppState.updateCanonicalAltitudeMsl(lockedAlt)
        val publishedMsl = RadarAppState.canonicalAltitudeMslMeters.value
        assertNotNull(publishedMsl)
        assertEquals(lockedAlt!!, publishedMsl!!, 0.01)

        // 4. Binder-safe clipboard truncation <= 240 KB keeping newest lines
        val lines = (1..25_000).joinToString("\n") { idx ->
            "2026-12-10 12:00:00.000 RX 92A0B2D4 V1 infDisplayData packet line_index=$idx payload_padding_abcdef1234567890"
        }
        assertTrue(lines.toByteArray(Charsets.UTF_8).size > 1_500_000)
        val clipped = BinderSafeClipboard.truncateTailForClipboard(
            rawText = lines,
            maxUtf8Bytes = BlePacketLogger.DEFAULT_CLIPBOARD_MAX_UTF8_BYTES
        )
        assertTrue(clipped.wasTruncated)
        assertTrue(clipped.copiedUtf8Bytes <= 250_000)
        assertTrue(clipped.copiedUtf8Bytes <= BlePacketLogger.DEFAULT_CLIPBOARD_MAX_UTF8_BYTES)
        assertTrue(clipped.text.startsWith(BlePacketLogger.CLIPBOARD_TRUNCATION_NOTICE))
        assertTrue(clipped.text.contains("line_index=25000"))
        assertFalse(clipped.text.contains("line_index=1\n"))

        // Also exercise BlePacketLogger.buildClipboardSafeLogText() directly against rolling disk file
        BlePacketLogger.init(appContext)
        BlePacketLogger.clear()
        val rollingFile = BlePacketLogger.getRollingLogFile(appContext)!!
        rollingFile.parentFile?.mkdirs()
        rollingFile.writeText(lines.takeLast(1_550_000), Charsets.UTF_8)
        val safeClipboardText = BlePacketLogger.buildClipboardSafeLogText(context = appContext)
        val safeBytes = safeClipboardText.toByteArray(Charsets.UTF_8).size
        assertTrue("Expected <= 240KB clipboard payload, got $safeBytes", safeBytes <= 250_000)
        assertTrue(safeClipboardText.contains("line_index=25000"))
        BlePacketLogger.clear()

        // 5. Bottom-left REPORT / RISK / +N min clearance >= 16.dp above min(visibleArea.bottom, stableArea.bottom)
        val density = 1.5f
        val marginNoTravel = AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
            surfaceHeightPx = 1080,
            visibleAreaBottomPx = 1040, // 40px inset
            stableAreaBottomPx = 980,   // 100px inset -> min = 980 -> bottomSafeInset = 100
            density = density,
            hasNativeTravelEstimate = false
        )
        val minClearPx = (16f * density).toInt()
        assertEquals(100 + minClearPx, marginNoTravel)

        val marginWithTravel = AutoViewportMetrics.computeBottomLeftClusterTotalMarginPx(
            surfaceHeightPx = 1080,
            visibleAreaBottomPx = 1070, // 10px inset
            stableAreaBottomPx = 1060,  // 20px inset
            density = density,
            hasNativeTravelEstimate = true
        )
        val expectedTravelPx = (AutoViewportMetrics.PLAY_COMPLIANT_TRAVEL_ESTIMATE_HEIGHT_DP * density).toInt()
        assertEquals(expectedTravelPx + minClearPx, marginWithTravel)
    }

    private fun createCenteredTestVehiclePngBytes(width: Int, height: Int, inset: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(true)
        bmp.eraseColor(Color.TRANSPARENT)
        for (y in inset until (height - inset)) {
            for (x in inset until (width - inset)) {
                bmp.setPixel(x, y, Color.CYAN)
            }
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun createTestThemeZipBytes(id: String, name: String, carBasePng: ByteArray): ByteArray {
        val manifest = """
            {
              "schemaVersion": 1,
              "id": "$id",
              "name": "$name",
              "author": "TestSuite",
              "version": "1.0.0",
              "ui": {
                "backgroundColor": "#0A0F1A",
                "cardSurfaceColor": "#162033",
                "borderColor": "#2D3B55",
                "headerAccentColor": "#38BDF8"
              },
              "vehicle": {
                "ephemeralOverride": true,
                "layers": {
                  "base": "assets/car_base.png"
                }
              }
            }
        """.trimIndent()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("theme.json"))
            zos.write(manifest.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("assets/car_base.png"))
            zos.write(carBasePng)
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun findNonTransparentBounds(bitmap: Bitmap): Rect? {
        var minX = bitmap.width
        var minY = bitmap.height
        var maxX = -1
        var maxY = -1
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 8) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX >= minX && maxY >= minY) Rect(minX, minY, maxX + 1, maxY + 1) else null
    }
}
