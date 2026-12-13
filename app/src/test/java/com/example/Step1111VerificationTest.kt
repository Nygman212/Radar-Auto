package com.example

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.AutoViewportMetrics
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RadarNavScreen
import com.example.auto.RadarNavSurfaceController
import com.example.auto.TurnManeuverHudView
import com.example.db.RadarAlertDatabase
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.lockout.LockoutEngine
import com.example.service.DrivingEnvironmentMode
import com.example.service.NavigatorHolder
import com.example.service.OverpassCameraClient
import com.example.service.RadarForegroundService
import com.example.service.RouteBreadcrumbRepository
import com.example.service.SpeedSourceArbitrator
import com.example.service.TrafficCameraAlertEngine
import com.example.service.TrafficCameraRepository
import com.example.state.ActiveTripTelemetry
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.DetectorCommand
import com.example.state.DetectorGpsPoi
import com.example.state.DetectorGpsPoiType
import com.example.state.DriverMode
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.FreeDriveLocationInfo
import com.example.state.GpsLossMuteState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.RenderedBreadcrumbSegment
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.trip.TripSessionTracker
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.state.UnidenSensitivityMode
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
import org.osmdroid.config.Configuration
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1111VerificationTest {

    private lateinit var context: Context
    private lateinit var db: RadarAlertDatabase
    private var nowMs: Long = 1_860_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Configuration.getInstance().apply {
            userAgentValue = "RadarHUD-Step1111Test/1.0"
            osmdroidBasePath = File(context.cacheDir, "osmdroid-test")
            osmdroidTileCache = File(context.cacheDir, "osmdroid-tiles-test")
        }
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateFavoriteDestinations(emptyList())
        RadarAppState.updateDetectorGpsPois(emptyList())
        RadarAppState.updateDetectorGpsLocked(null)
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAdapterCoordinator.resetMuteLatchForTest()
        NavigatorHolder.initializeInBackground(context as Application)
        NavigatorHolder.stopGuidance()
        db = RadarAlertDatabase.createInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        NavigatorHolder.stopGuidance()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateFavoriteDestinations(emptyList())
        RadarAppState.resetSessionLifecycleForTest()
        db.close()
    }

    private fun makeLocation(
        lat: Double,
        lng: Double,
        speedMph: Double = 35.0,
        bearingDeg: Float = 90f,
        accuracyMeters: Float = 8f,
        timeMs: Long = nowMs,
        provider: String = "gps"
    ): Location = Location(provider).apply {
        latitude = lat
        longitude = lng
        speed = (speedMph / 2.23693629).toFloat()
        bearing = bearingDeg
        accuracy = accuracyMeters
        time = timeMs
    }

    private fun encodeFloat32Be(value: Float): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putFloat(value).array()

    private fun encodeUint16Be(value: Int): ByteArray =
        ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(value.toShort()).array()

    // -------------------------------------------------------------------------
    // Group 1: R8w Protocol, Two-Way Mute, 15005991 TLV & Cold-Lock
    // -------------------------------------------------------------------------

    @Test
    fun `R8w UTF-8 mute and mute memory frames omit CRLF, suppress legacy TX, and block Ka Laser POP`() {
        val muteBytes = UnidenPacketParser.buildR8wMuteCommand()
        val unmuteBytes = UnidenPacketParser.buildR8wUnmuteCommand()
        val mmemBytes = UnidenPacketParser.buildR8wAddMuteMemoryCommand(24.115)

        assertNotNull(mmemBytes)
        assertArrayEquals("BTreqMUTE:1".toByteArray(StandardCharsets.UTF_8), muteBytes)
        assertArrayEquals("BTreqMUTE:0".toByteArray(StandardCharsets.UTF_8), unmuteBytes)
        assertArrayEquals("BTreqMMEM:1,24115".toByteArray(StandardCharsets.UTF_8), mmemBytes)
        assertFalse(String(muteBytes, StandardCharsets.UTF_8).contains("\r") || String(muteBytes, StandardCharsets.UTF_8).contains("\n"))
        assertFalse(String(unmuteBytes, StandardCharsets.UTF_8).contains("\r") || String(unmuteBytes, StandardCharsets.UTF_8).contains("\n"))
        assertFalse(String(mmemBytes!!, StandardCharsets.UTF_8).contains("\r") || String(mmemBytes, StandardCharsets.UTF_8).contains("\n"))

        val r8wProfile = "Uniden R8w Native (6EB675AB)"
        val modeCmds = UnidenPacketParser.buildModeCommandsForProfile(r8wProfile, UnidenSensitivityMode.CITY)
        val userMarkCmds = UnidenPacketParser.buildUserMarkCommandsForProfile(r8wProfile)
        val profileMuteCmds = UnidenPacketParser.buildMuteCommandsForProfile(r8wProfile)
        val profileUnmuteCmds = UnidenPacketParser.buildUnmuteCommandsForProfile(r8wProfile)
        assertTrue("SetMode TX must be suppressed on R8w", modeCmds.isEmpty())
        assertTrue("UserMark legacy TX must be suppressed on R8w", userMarkCmds.isEmpty())
        assertEquals(1, profileMuteCmds.size)
        assertEquals("BTreqMUTE:1", String(profileMuteCmds.single(), StandardCharsets.UTF_8))
        assertEquals(1, profileUnmuteCmds.size)
        assertEquals("BTreqMUTE:0", String(profileUnmuteCmds.single(), StandardCharsets.UTF_8))

        val sentPayloads = CopyOnWriteArrayList<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val r8wAdapter = UnidenAdapter(
                context = context,
                scope = scope,
                initialModel = UnidenDetectorModel.R8,
                initialAdvertisedName = "R8w",
                activeProfileLabel = r8wProfile,
                bleCommandTransport = { frames, _ ->
                    frames.forEach { sentPayloads.add(String(it, StandardCharsets.UTF_8)) }
                    true
                }
            )
            assertFalse("SetSensitivityMode must not TX on R8w", r8wAdapter.sendCommand(DetectorCommand.SetSensitivityMode(UnidenSensitivityMode.CITY)))
            assertFalse("UserMark must not TX legacy command on R8w", r8wAdapter.sendCommand(DetectorCommand.UserMark))
            assertTrue("No dead legacy TX payloads on R8w", sentPayloads.isEmpty())

            assertTrue(r8wAdapter.sendCommand(DetectorCommand.Mute))
            assertTrue(r8wAdapter.sendCommand(DetectorCommand.Unmute))
            assertTrue(r8wAdapter.sendCommand(DetectorCommand.AddMuteMemory(24.115)))
            assertEquals(listOf("BTreqMUTE:1", "BTreqMUTE:0", "BTreqMMEM:1,24115"), sentPayloads.toList())

            val coordinator = RadarAdapterCoordinator(
                context = context,
                scope = scope,
                settingsStore = SettingsStore(context),
                audioManager = AlertAudioManager(context),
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
            try {
                coordinator.bleManager.unidenAdapter.setGattProfileLabel(r8wProfile)
                assertFalse("Ka must NEVER dispatch BTreqMMEM", coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.KA, 34.712, "test"))
                assertFalse("Laser must NEVER dispatch BTreqMMEM", coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.LASER, null, "test"))
                assertFalse("POP must NEVER dispatch BTreqMMEM", coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.POP, 33.800, "test"))
                assertTrue(
                    "Protected bands must never enqueue AddMuteMemory on active adapter",
                    coordinator.bleManager.unidenAdapter.commandHistory.none { it is DetectorCommand.AddMuteMemory }
                )

                // K-band 24.115 GHz lockout is eligible for BTreqMMEM and dispatches to the active adapter
                coordinator.dispatchHardwareMuteMemoryIfEligible(RadarBand.K, 24.115, "test")
                val dispatchedMmem = coordinator.bleManager.unidenAdapter.commandHistory
                    .filterIsInstance<DetectorCommand.AddMuteMemory>()
                assertEquals(1, dispatchedMmem.size)
                assertEquals(24.115, dispatchedMmem.single().frequencyGhz, 1e-4)
            } finally {
                coordinator.teardown()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `6EB675AB field7 1-6 decodes cleanly without TX echo loops, ignores 0-bar bogeys, clamps 6C290D2E cold lock, and gates GPS LOST on phone GNSS`() {
        val expectedField7 = mapOf(
            1 to (false to null),
            2 to (true to RadarMuteReason.DETECTOR_MUTED),
            3 to (true to RadarMuteReason.LOCKOUT),
            4 to (true to RadarMuteReason.AUTO_MUTE),
            5 to (true to RadarMuteReason.LOCKOUT),
            6 to (true to RadarMuteReason.LOW_SPEED)
        )
        expectedField7.forEach { (code, expected) ->
            assertEquals(expected, UnidenPacketParser.decodeR8wField7MuteState(code))
            val csv = "1,00,K,5,78,24.1150,F,$code".toByteArray(StandardCharsets.US_ASCII)
            val parsed = UnidenPacketParser.parseAlertPacket(csv)
            assertTrue("Expected Alert for field[7]=$code", parsed is UnidenPacketParser.ParsedR8Packet.Alert)
            val alert = parsed as UnidenPacketParser.ParsedR8Packet.Alert
            assertEquals(expected.first, alert.alert.isMuted)
            assertEquals(expected.second, alert.hardwareMuteReason)
        }

        // Decaying 0-bar entry must NOT be emitted as an active alert or reset mute state
        val decayingZeroBarCsv = "1,00,K,0,42,24.1980,R,1".toByteArray(StandardCharsets.US_ASCII)
        val decayingParsed = UnidenPacketParser.parseAlertPacket(decayingZeroBarCsv)
        assertTrue(decayingParsed is UnidenPacketParser.ParsedR8Packet.Heartbeat)
        assertTrue((decayingParsed as UnidenPacketParser.ParsedR8Packet.Heartbeat).isDecayingZeroBar)

        val outboundWrites = CopyOnWriteArrayList<String>()
        val emittedBogeyFrames = CopyOnWriteArrayList<List<Bogey>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val coordinator = RadarAdapterCoordinator(
                context = context,
                scope = scope,
                settingsStore = SettingsStore(context),
                audioManager = AlertAudioManager(context),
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
            val unidenAdapter = UnidenAdapter(
                context = context,
                scope = scope,
                initialModel = UnidenDetectorModel.R8,
                initialAdvertisedName = "R8w",
                activeProfileLabel = "Uniden R8w Native (6EB675AB)",
                bleCommandTransport = { frames, _ ->
                    frames.forEach { outboundWrites.add(String(it, StandardCharsets.UTF_8)) }
                    true
                },
                onMuteStateUpdated = { muted ->
                    RadarAdapterCoordinator.syncHardwareMuteState(muted, nowMs = nowMs + 100L)
                    coordinator.telemetryCoordinator.handleHardwareMuteTransition(muted, nowMs = nowMs + 100L)
                }
            )
            unidenAdapter.onBogeyFrame { bogeys -> emittedBogeyFrames.add(bogeys) }
            try {
                // Seed manual mute, then feed 0-bar decaying frame: adapter ignores it cleanly & keeps mute
                RadarAdapterCoordinator.syncHardwareMuteState(true, nowMs = nowMs)
                unidenAdapter.onBleNotification(
                    characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                    bytes = decayingZeroBarCsv,
                    nowMs = nowMs
                )
                assertTrue("0-bar decaying frame must NOT emit bogey frame", emittedBogeyFrames.isEmpty())
                assertTrue(RadarAdapterCoordinator.isHardwareDetectorMuted())

                // Incoming hardware mute sync (field[7]=2 -> 1) reconciles state without BLE TX echo loops
                outboundWrites.clear()
                unidenAdapter.onBleNotification(
                    characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                    bytes = "1,00,K,5,78,24.1150,F,2".toByteArray(StandardCharsets.US_ASCII),
                    nowMs = nowMs + 100L
                )
                assertTrue(RadarAppState.r8Muted.value)
                assertEquals(RadarMuteReason.DETECTOR_MUTED, unidenAdapter.lastHardwareMuteReason)

                unidenAdapter.onBleNotification(
                    characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                    bytes = "1,00,K,5,78,24.1150,F,1".toByteArray(StandardCharsets.US_ASCII),
                    nowMs = nowMs + 2_000L
                )
                assertFalse(RadarAppState.r8Muted.value)
                assertNull(unidenAdapter.lastHardwareMuteReason)
                assertTrue("Two-way mute sync must never echo BTreqMUTE TX writes", outboundWrites.isEmpty())
                assertTrue(unidenAdapter.transmittedFramesHistory.isEmpty())
            } finally {
                unidenAdapter.clearListeners()
                coordinator.teardown()
            }
        } finally {
            scope.cancel()
        }

        // 6C290D2E D -> C cold-lock filter clamps single-frame speed/altitude spikes for 2s
        val coldLockFilter = UnidenPacketParser.R8wGpsColdLockFilter()
        val lostHb = UnidenPacketParser.parseR8wTelemetryHeartbeat("12.7&0&0,0,0,D&0&1&N&D".toByteArray(StandardCharsets.US_ASCII))!!
        assertFalse(lostHb.isGpsLocked!!)
        assertNull(coldLockFilter.filter(lostHb, nowMs = 10_000L).heartbeat.speedMph)

        val relockSpikeHb = UnidenPacketParser.parseR8wTelemetryHeartbeat("12.7&0&NE,148,-450,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII))!!
        val filteredSpike = coldLockFilter.filter(relockSpikeHb, nowMs = 10_500L)
        assertTrue(filteredSpike.relockTransitionDetected)
        assertTrue(filteredSpike.speedClamped)
        assertTrue(filteredSpike.altitudeClamped)
        assertNull(filteredSpike.heartbeat.speedMph)
        assertNull(filteredSpike.heartbeat.altitudeFeet)

        // Normal altitude & speed baseline at +1.5s, then 700ft single-frame spike within 2s window clamped
        val baselineHb = UnidenPacketParser.parseR8wTelemetryHeartbeat("12.7&0&NE,42,150,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII))!!
        val baselineFiltered = coldLockFilter.filter(baselineHb, nowMs = 11_500L)
        assertEquals(42.0, baselineFiltered.heartbeat.speedMph!!, 0.01)
        assertEquals(150.0, baselineFiltered.heartbeat.altitudeFeet!!, 0.01)

        val altJumpHb = UnidenPacketParser.parseR8wTelemetryHeartbeat("12.7&0&NE,44,850,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII))!!
        val altJumpFiltered = coldLockFilter.filter(altJumpHb, nowMs = 12_200L)
        assertTrue(altJumpFiltered.altitudeClamped)
        assertNull(altJumpFiltered.heartbeat.altitudeFeet)

        // DrivingSessionPanelView GPS LOST banner gates strictly on phone GNSS loss, NOT detector GPS loss
        val panel = DrivingSessionPanelView(context)
        RadarAppState.updateDetectorGpsLocked(false)
        panel.updateSession(
            trip = ActiveTripTelemetry(),
            isNight = true,
            nowMs = nowMs,
            drivingMode = DrivingEnvironmentMode.CITY,
            isFreeDrive = true,
            freeDriveLocation = FreeDriveLocationInfo(),
            gpsLossMuteState = GpsLossMuteState(isGpsLost = false, shouldPromptSaveZone = false, isMutedForGpsLoss = false),
            driverMode = DriverMode.ENTHUSIAST
        )
        assertFalse("Detector GPS loss alone must NEVER show GPS LOST banner", panel.isGpsLossBannerVisible)

        panel.updateSession(
            trip = ActiveTripTelemetry(),
            isNight = true,
            nowMs = nowMs + 1_000L,
            drivingMode = DrivingEnvironmentMode.CITY,
            isFreeDrive = true,
            freeDriveLocation = FreeDriveLocationInfo(),
            gpsLossMuteState = GpsLossMuteState(isGpsLost = true, shouldPromptSaveZone = true, isMutedForGpsLoss = false),
            driverMode = DriverMode.ENTHUSIAST
        )
        assertTrue("Phone GNSS loss must show GPS LOST banner", panel.isGpsLossBannerVisible)
        assertTrue(panel.gpsLossBannerText.contains("GPS LOST"))
    }

    @Test
    fun `15005991 TLV decodes 0x01 0x02 0x03, merges cameras with 40m dedup excluding 0x03, suppresses phone TTS when BLE connected, and uses private coffee mirror`() = runBlocking {
        val baseLat = 40.9420f
        val baseLng = -73.8350f
        val speedCamTlv = byteArrayOf(0x01, 0x0B) + encodeFloat32Be(baseLat) + encodeFloat32Be(baseLng) + encodeUint16Be(180) + byteArrayOf(45)
        val rlcTlv = byteArrayOf(0x02, 0x0A) + encodeFloat32Be(baseLat + 0.005f) + encodeFloat32Be(baseLng) + encodeUint16Be(90)
        val userMarkTlv = byteArrayOf(0x03, 0x08) + encodeFloat32Be(baseLat + 0.010f) + encodeFloat32Be(baseLng)

        val pois = UnidenPacketParser.parseDetectorGpsPois(speedCamTlv + rlcTlv + userMarkTlv)
        assertEquals(3, pois.size)
        assertEquals(DetectorGpsPoiType.SPEED_CAMERA, pois[0].type)
        assertEquals(180, pois[0].headingDeg)
        assertEquals(45, pois[0].speedLimit)
        assertEquals(DetectorGpsPoiType.RED_LIGHT_CAMERA, pois[1].type)
        assertEquals(90, pois[1].headingDeg)
        assertEquals(DetectorGpsPoiType.USER_MARK, pois[2].type)
        assertNull(pois[2].headingDeg)
        assertNull(pois[2].speedLimit)

        // Existing OSM Speed Camera ~13m away (< 40m dedup) preserves subtype and only backfills metadata;
        // User Mark 0x03 is strictly excluded from camera repository and never writes to LockoutEngine.
        assertNull(TrafficCameraRepository.classifyDetectorGpsPoi(pois[2], nowMs))
        val existingOsmCam = TrafficCamera(
            id = "osm_1",
            type = TrafficCameraType.SPEED_CAMERA,
            lat = baseLat.toDouble() + 0.00012,
            lng = baseLng.toDouble(),
            bearingDeg = null,
            speedLimitMph = null,
            roadName = "Main St",
            source = "OSM"
        )
        val merged = TrafficCameraRepository.mergeDetectorGpsCameras(
            baseCameras = listOf(existingOsmCam),
            detectorGpsPois = pois,
            nowMs = nowMs
        )
        assertEquals("0x01 deduped into osm_1 + 0x02 appended; 0x03 excluded", 2, merged.size)
        val mergedOsm = merged.first { it.id == "osm_1" }
        assertEquals("OSM", mergedOsm.source)
        assertEquals(180.0, mergedOsm.bearingDeg!!, 0.1)
        assertEquals(45, mergedOsm.speedLimitMph)
        val detectorRlc = merged.first { it.source == TrafficCameraRepository.DETECTOR_GPS_SOURCE }
        assertEquals(TrafficCameraType.RED_LIGHT_CAMERA, detectorRlc.type)
        assertTrue(db.autoMuteZoneDao().getAllZones().isEmpty())
        val userMarkProbeAlert = UnidenAlert(
            id = "probe_k",
            band = RadarBand.K,
            frequencyGhz = 24.115,
            signalBars = 4,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = nowMs
        )
        assertNull(
            LockoutEngine.findMatchingLockout(
                alert = userMarkProbeAlert,
                location = makeLocation(pois[2].latitude, pois[2].longitude),
                lockouts = emptyList()
            )
        )

        // DETECTOR_GPS audio suppression when R8 BLE connected, while OSM audio stays active
        assertTrue(TrafficCameraAlertEngine.shouldSuppressCameraAudioForDetectorLink(detectorRlc, isR8BleConnected = true))
        assertFalse(TrafficCameraAlertEngine.shouldSuppressCameraAudioForDetectorLink(detectorRlc, isR8BleConnected = false))
        assertFalse(TrafficCameraAlertEngine.shouldSuppressCameraAudioForDetectorLink(mergedOsm, isR8BleConnected = true))

        assertEquals(
            "https://overpass.private.coffee/api/interpreter",
            OverpassCameraClient.PRIMARY_OVERPASS_URL
        )
    }

    // -------------------------------------------------------------------------
    // Group 2: Navigation Routing, Off-Course & Arrival Guard
    // -------------------------------------------------------------------------

    @Test
    fun `resolveStrictLiveOrigin uses up to 100m GNSS, rejects stale fallback, and reroute unhangs in try-finally`() {
        // Save Home favorite + persisted lastValidGps to prove resolveStrictLiveOrigin NEVER falls back to them
        RadarAppState.updateFavoriteDestinations(
            listOf(
                FavoriteDestination(
                    id = "fav_home",
                    slotType = FavoriteSlotType.HOME,
                    label = "Home",
                    destination = RouteDestination("home_1", "Home", "1 Home St", 41.0000, -73.9000)
                )
            )
        )
        RadarAppState.updateSettings(
            RadarHudSettings(
                lastValidGpsLat = 41.0500,
                lastValidGpsLng = -73.9500
            )
        )
        // Accuracy > 100m (and initial null location before any fix) must never fall back to Home or lastValidGps
        if (RadarAppState.currentLocation.value == null) {
            assertNull("Strict live origin must return null rather than Home/persisted GPS", NavigatorHolder.resolveStrictLiveOrigin(nowMs = nowMs))
        }
        RadarAppState.updateLocation(makeLocation(40.9100, -73.8400, accuracyMeters = 180f))
        assertNull("Over-100m fix must return null rather than Home/persisted GPS", NavigatorHolder.resolveStrictLiveOrigin(nowMs = nowMs))

        // Live fix with 88m accuracy (<= 100m) is accepted
        val liveFix = makeLocation(40.9100, -73.8400, accuracyMeters = 88f)
        RadarAppState.updateLocation(liveFix)
        val strict = NavigatorHolder.resolveStrictLiveOrigin(nowMs = nowMs)
        assertNotNull(strict)
        assertEquals(40.9100, strict!!.lat, 1e-6)
        assertEquals(-73.8400, strict.lng, 1e-6)

        // Active destination + manual reroute cleans up rerouteInFlight / isRecalculating via try/finally
        val dest = RouteDestination("dest_1", "Target", "White Plains, NY", 41.0339, -73.7629)
        RadarAppState.updateActiveDestination(dest)
        RadarAppState.updateNavStepPreview(
            NavStepPreview(
                instruction = "Continue on I-287",
                roadName = "I-287 E",
                distanceMeters = 800,
                remainingMeters = 5000,
                remainingSeconds = 300,
                maneuverDirection = ManeuverDirection.STRAIGHT,
                isRecalculating = false
            )
        )
        NavigatorHolder.reroute(bypassDetour = true)
        val deadlineMs = System.currentTimeMillis() + 12_000L
        while (NavigatorHolder.isRerouteInFlight() && System.currentTimeMillis() < deadlineMs) {
            Thread.sleep(25L)
        }
        assertFalse("rerouteInFlight must always clear in try/finally", NavigatorHolder.isRerouteInFlight())
        assertFalse("isRecalculating UI flag must clear after reroute finishes/fails", RadarAppState.navStepPreview.value?.isRecalculating == true)
    }

    @Test
    fun `vehicleHeading omits below 10 mph or sharp turns, detached polyline over 100m triggers retry, urban GNSS 85m forwards, 2-tick off-course & 60m arrival guard work`() {
        // Heading sanitization: < 10 mph omitted
        val slowLoc = makeLocation(40.9100, -73.8400, speedMph = 8.5, bearingDeg = 45f, timeMs = nowMs)
        assertNull(NavigatorHolder.resolveSanitizedVehicleHeadingDeg(slowLoc, speedMph = 8.5, recentMultipathJump = false, nowMs = nowMs))

        // >= 10 mph steady heading emits angle, then > 25 deg consecutive turn omits it
        val realNow = System.currentTimeMillis()
        val fastLoc1 = makeLocation(40.9100, -73.8400, speedMph = 25.0, bearingDeg = 90f, timeMs = realNow - 1_000L)
        val fastLoc2 = makeLocation(40.9100, -73.83986, speedMph = 26.0, bearingDeg = 94f, timeMs = realNow)
        NavigatorHolder.onLocationUpdated(fastLoc1)
        NavigatorHolder.onLocationUpdated(fastLoc2)
        assertEquals(94, NavigatorHolder.resolveSanitizedVehicleHeadingDeg(fastLoc2, speedMph = 26.0, recentMultipathJump = false, nowMs = realNow))

        val sharpTurnLoc = makeLocation(40.9101, -73.83975, speedMph = 24.0, bearingDeg = 130f, timeMs = realNow + 500L)
        assertNull("36 deg turn (> 25 deg) must omit vehicleHeading", NavigatorHolder.resolveSanitizedVehicleHeadingDeg(sharpTurnLoc, speedMph = 24.0, recentMultipathJump = false, nowMs = realNow + 500L))

        // Detached polyline check (> 100m from origin)
        val origin = LatLngPoint(40.9100, -73.8400)
        val dest = RouteDestination("d2", "Dest", "NY", 40.9300, -73.8200)
        val attachedRoute = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.9101, -73.8400), LatLngPoint(40.9300, -73.8200)),
            totalDistanceMeters = 3000,
            totalDurationSeconds = 200,
            steps = emptyList()
        )
        val detachedRoute = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(40.9120, -73.8400), LatLngPoint(40.9300, -73.8200)), // ~222m north
            totalDistanceMeters = 3000,
            totalDurationSeconds = 200,
            steps = emptyList()
        )
        assertFalse(NavigatorHolder.isRouteDetachedFromOrigin(attachedRoute, origin))
        assertTrue(NavigatorHolder.isRouteDetachedFromOrigin(detachedRoute, origin))
        assertEquals(listOf(attachedRoute), NavigatorHolder.filterAttachedRoutes(listOf(detachedRoute, attachedRoute), origin))
        assertEquals(10_000L, NavigatorHolder.ROUTE_REQUEST_TIMEOUT_MS)

        // Urban GNSS <= 85m forwards to Navigator while breadcrumbs remain gated at <= 45m
        val urban65m = makeLocation(40.9100, -73.8400, accuracyMeters = 65f)
        val noisy95m = makeLocation(40.9100, -73.8400, accuracyMeters = 95f)
        assertTrue(RadarForegroundService.shouldForwardUrbanGnssToNavigator(urban65m))
        assertFalse(RadarForegroundService.isAccurateEnoughForBreadcrumbRecording(urban65m))
        assertFalse(RadarForegroundService.shouldForwardUrbanGnssToNavigator(noisy95m))

        // 2-tick fast off-course detection
        assertTrue("Cross-track > 45m @ >= 5 mph triggers fast off-course", NavigatorHolder.isFastOffCourseFix(48.0, 6.0, 90.0, 90.0))
        assertTrue("Heading divergence >= 50 deg + cross-track > 25m @ >= 10 mph triggers fast off-course", NavigatorHolder.isFastOffCourseFix(28.0, 12.0, 145.0, 90.0))
        assertFalse("Small drift <= 25m must not false-trigger", NavigatorHolder.isFastOffCourseFix(20.0, 12.0, 145.0, 90.0))

        // 60m destination-entrance guard latches <= 60m and suppresses detour loops until > 120m for > 15s
        NavigatorHolder.resetDestinationEntranceGuard()
        assertFalse(NavigatorHolder.evaluateDestinationEntranceGuard(90.0, nowMs))
        assertTrue("Entering <= 60m must latch destination entrance guard", NavigatorHolder.evaluateDestinationEntranceGuard(55.0, nowMs + 1_000L))
        assertTrue("Parking maneuver at 95m remains guarded", NavigatorHolder.evaluateDestinationEntranceGuard(95.0, nowMs + 2_000L))
        assertTrue("Brief excursion > 120m (< 15s) remains guarded", NavigatorHolder.evaluateDestinationEntranceGuard(135.0, nowMs + 10_000L))
        assertFalse("Sustained > 120m for > 15s clears guard", NavigatorHolder.evaluateDestinationEntranceGuard(135.0, nowMs + 26_000L))
    }

    // -------------------------------------------------------------------------
    // Group 3: Breadcrumbs, Map Overlays, AA HUD Clearances & Map Panning
    // -------------------------------------------------------------------------

    @Test
    fun `breadcrumbs record 2_5 to 27 mph continuously, keep under 120s stop in one trkseg, and continue into arrival until 15s stationary`() = runBlocking {
        val repo = RouteBreadcrumbRepository(db.routeBreadcrumbDao())
        val tripId = "trip_1111"
        val t0 = nowMs
        // Speeds from 3 mph crawl up to 27 mph must all record continuously
        val points = listOf(
            Triple(40.91000, -73.84000, 3.0),
            Triple(40.91030, -73.84000, 12.0), // ~33m
            Triple(40.91065, -73.84000, 27.0), // ~39m
            Triple(40.91100, -73.84000, 18.0)  // ~39m
        )
        var t = t0
        for ((lat, lng, mph) in points) {
            repo.recordLocation(
                location = makeLocation(lat, lng, speedMph = mph, bearingDeg = 0f, accuracyMeters = 6f, timeMs = t),
                speedMph = mph,
                tripSessionId = tripId,
                nowMs = t,
                enableFreeDriveRoadSnap = false
            )
            t += 3_000L
        }
        val recordedBeforeStop = db.routeBreadcrumbDao().getRecentSince(0L)
        assertTrue("Breadcrumbs must record across 3..27 mph", recordedBeforeStop.size >= 2)

        // < 120s stop stays in one continuous trkseg
        assertTrue(
            RouteBreadcrumbRepository.shouldConnectGap(
                previousTripSessionId = tripId,
                currentTripSessionId = tripId,
                elapsedMs = 95_000L,
                distanceMeters = 35.0,
                horizontalAccuracyMeters = 8f
            )
        )
        assertFalse(
            RouteBreadcrumbRepository.shouldConnectGap(
                previousTripSessionId = tripId,
                currentTripSessionId = tripId,
                elapsedMs = 125_000L,
                distanceMeters = 35.0,
                horizontalAccuracyMeters = 8f
            )
        )

        // Post-arrival continuation keeps recording at 8 mph and holds until < 2 mph for 15 continuous seconds
        repo.markDestinationApproached(t)
        assertTrue(repo.isAwaitingArrivalCutoff())
        val recordedRollingArrival = repo.recordLocation(
            location = makeLocation(40.91135, -73.84000, speedMph = 8.0, bearingDeg = 0f, accuracyMeters = 6f, timeMs = t + 2_000L),
            speedMph = 8.0,
            tripSessionId = tripId,
            nowMs = t + 2_000L,
            enableFreeDriveRoadSnap = false
        )
        assertTrue("Rolling into destination at 8 mph must continue recording breadcrumbs", recordedRollingArrival)
        assertFalse(repo.evaluateArrivalCutoff(speedMph = 1.0, nowMs = t + 3_000L))
        assertFalse(repo.evaluateArrivalCutoff(speedMph = 1.2, nowMs = t + 12_000L))
        assertTrue("Stationary < 2 mph for 15s finalizes post-arrival recording", repo.evaluateArrivalCutoff(speedMph = 0.5, nowMs = t + 18_500L))
        assertFalse(repo.isAwaitingArrivalCutoff())
    }

    @Test
    fun `electric cyan breadcrumbs anchor within 150m, heatmap renders z16-18, 0x03 pins plot cleanly, HUD clips progress bar 8dp left of END TRIP, right rail clears 68dp strip, and pan delta preserves natural drag`() {
        // High-contrast #22D3EE breadcrumbs
        val tier1Color = CarMapOverlayRenderer.breadcrumbColorForTier(tripCount = 1, isSatelliteOrHybrid = false)
        assertEquals(Color.argb(209, 34, 211, 238), tier1Color)

        val map = MapView(context)
        map.layout(0, 0, 1024, 600)
        map.controller.setZoom(17.0)
        map.controller.setCenter(GeoPoint(40.9100, -73.8400))

        val renderer = CarMapOverlayRenderer()
        val segEnd = LatLngPoint(40.9105, -73.8400)
        val liveCarNear = LatLngPoint(40.9110, -73.8400) // ~55m away (<= 150m)
        val seg = RenderedBreadcrumbSegment(40.9100, -73.8400, segEnd.lat, segEnd.lng, tripCount = 1, lastRecordedAtMs = nowMs)
        renderer.recordLiveTailSample(40.9106, -73.8400, 0f)
        renderer.recordLiveTailSample(40.9108, -73.8400, 0f)
        assertTrue(
            renderer.updateLiveBreadcrumbTail(
                map = map,
                showBreadcrumbs = true,
                liveAvatarPoint = liveCarNear,
                segments = listOf(seg),
                density = 1.5f
            )
        )
        val tailOverlay = renderer.breadcrumbOverlayList().lastOrNull() as? Polyline
        assertNotNull(tailOverlay)
        assertEquals(tier1Color, tailOverlay!!.outlinePaint.color)
        assertEquals(150.0, CarMapOverlayRenderer.LIVE_TAIL_MAX_AVATAR_GAP_METERS, 0.01)

        // Heatmap visible at z16..18+
        val heatProvider = RadarHeatmapTileProvider()
        heatProvider.updateEncounters(
            listOf(
                AlertEncounter(
                    id = "enc_z17",
                    lat = 40.9100,
                    lng = -73.8400,
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    peakStrengthTen = 8,
                    startedAtMs = nowMs - 10_000L,
                    durationMs = 5_000L,
                    direction = RadarDirection.FRONT
                )
            )
        )
        for (zoom in listOf(16, 17, 18)) {
            val n = 1 shl zoom
            val tx = (((-73.8400 + 180.0) / 360.0) * n).toInt()
            val latRad = Math.toRadians(40.9100)
            val ty = ((1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n).toInt()
            val bmp = heatProvider.getTileBitmap(tx, ty, zoom)
            assertNotNull("Heatmap tile bitmap must stay visible at z$zoom", bmp)
            bmp?.recycle()
        }

        // 15005991 0x03 User Mark pins render cleanly and distinctly
        assertTrue(
            renderer.renderDetectorUserMarks(
                map = map,
                detectorGpsPois = listOf(
                    DetectorGpsPoi(DetectorGpsPoiType.USER_MARK, 40.9104, -73.8402, headingDeg = null),
                    DetectorGpsPoi(DetectorGpsPoiType.SPEED_CAMERA, 40.9108, -73.8405, headingDeg = 0, speedLimit = 45)
                ),
                carPoint = liveCarNear
            )
        )
        val renderedMarks = map.overlays.filterIsInstance<Marker>().filter { it.subDescription == CarMapOverlayRenderer.USER_MARK_MARKER_TAG }
        assertEquals("Only 0x03 User Marks should render in user-mark layer", 1, renderedMarks.size)

        // TurnManeuverHudView clips progress bar >= 8dp left of END TRIP and renders Arrived / 0 min
        val turnHud = TurnManeuverHudView(context)
        val activeStep = NavStepPreview(
            instruction = "Turn right onto Main St",
            roadName = "Main St",
            distanceMeters = 320,
            remainingMeters = 1200,
            remainingSeconds = 180,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        turnHud.updateManeuver(activeStep, isNight = true)
        turnHud.measure(
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST)
        )
        turnHud.layout(0, 0, turnHud.measuredWidth, turnHud.measuredHeight)
        assertTrue("Progress bar must clip >= 8dp left of END TRIP", turnHud.isProgressBarLeftOfEndTrip())

        val arrivedStep = NavStepPreview(
            instruction = "You have arrived at Destination",
            roadName = "Destination",
            distanceMeters = 25,
            remainingMeters = 25,
            remainingSeconds = 10,
            maneuverDirection = ManeuverDirection.ARRIVE
        )
        assertTrue(TurnManeuverHudView.isArrivalBadgeState(arrivedStep))
        turnHud.updateManeuver(arrivedStep, isNight = true)
        assertEquals("Arrived", turnHud.etaClockText)
        assertEquals("0 min", turnHud.etaRemainingDistanceText)

        // Right-rail gap 8..12dp clearing 68dp MapActionStrip
        assertTrue(AutoViewportMetrics.RIGHT_ALERT_RAIL_GAP_DP in 8f..12f)
        val metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            surfaceDpi = 240,
            visibleArea = Rect(60, 40, 1280, 720),
            stableArea = Rect(60, 40, 1280, 720),
            playCompliantModeEnabled = true
        )
        val expectedMinMarginPx = kotlin.math.round((68f + AutoViewportMetrics.RIGHT_ALERT_RAIL_GAP_DP) * 1.5f).toInt()
        assertTrue(metrics.rightAlertRightMarginPx >= expectedMinMarginPx)

        // Pan scroll direction math + real OSMDroid MapView verification in North-Up (0f) and rotated Heading-Up (-90f)
        val panClass = RadarNavSurfaceController::class.java
        val computeMethod = panClass.declaredMethods.first {
            it.name == "computeRotatedPanScrollDelta" || it.name.startsWith("computeRotatedPanScrollDelta$")
        }.apply { isAccessible = true }
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        val controllerInstance = unsafe.allocateInstance(panClass) as RadarNavSurfaceController

        @Suppress("UNCHECKED_CAST")
        fun invokeCompute(dx: Float, dy: Float, orientDeg: Float): Pair<Float, Float> =
            computeMethod.invoke(controllerInstance, dx, dy, orientDeg) as Pair<Float, Float>

        // 1. North-Up (0f): dragging finger RIGHT (distanceX = -120) -> scrollBy(-120, 0) -> center shifts WEST (lng decreases)
        val (nuDx, nuDy) = invokeCompute(-120f, 0f, 0f)
        assertEquals(-120f, nuDx, 0.01f)
        assertEquals(0f, nuDy, 0.01f)
        val startLng = map.mapCenter.longitude
        map.setMapOrientation(0f)
        map.scrollBy(nuDx.roundToInt(), nuDy.roundToInt())
        assertTrue("North-Up finger drag right (dx=-120) must pan map West so features follow finger right", map.mapCenter.longitude < startLng)

        // 2. Heading-Up East (-90f): East is UP (-Y), West is DOWN (+Y), North is LEFT (-X), South is RIGHT (+X).
        // Dragging finger UP on screen => distanceX = 0f, distanceY = +120f -> inverse-rotated delta = (-120, 0)
        // Map scrolls West (lng decreases) as ahead terrain moves up under finger!
        map.controller.setCenter(GeoPoint(40.9100, -73.8400))
        map.setMapOrientation(-90f)
        val rotOrigin = map.mapCenter
        val (upDx, upDy) = invokeCompute(0f, 120f, -90f)
        assertEquals(-120f, upDx, 0.05f)
        assertEquals(0f, upDy, 0.05f)
        map.scrollBy(upDx.roundToInt(), upDy.roundToInt())
        assertTrue(
            "When Heading-Up East (-90 deg), dragging finger UP (distanceY=+120) pulls map UP and reveals West behind you (lng decreases)",
            map.mapCenter.longitude < rotOrigin.longitude
        )

        // Dragging finger RIGHT on screen => distanceX = -120f, distanceY = 0f -> inverse-rotated delta = (0, -120)
        // Map scrolls North (lat increases) as North terrain on the left slides right under finger!
        map.controller.setCenter(GeoPoint(40.9100, -73.8400))
        val rotOriginRight = map.mapCenter
        val (rightDx, rightDy) = invokeCompute(-120f, 0f, -90f)
        assertEquals(0f, rightDx, 0.05f)
        assertEquals(-120f, rightDy, 0.05f)
        map.scrollBy(rightDx.roundToInt(), rightDy.roundToInt())
        assertTrue(
            "When Heading-Up East (-90 deg), dragging finger RIGHT (distanceX=-120) pulls North from left into center (lat increases)",
            map.mapCenter.latitude > rotOriginRight.latitude
        )

        // Verify empty-map onClick wake-up path remains intact on RadarNavScreen & RadarNavSurfaceController
        assertNotNull(RadarNavScreen::class.java.getDeclaredMethod("onClick", Float::class.javaPrimitiveType, Float::class.javaPrimitiveType))
        assertTrue(panClass.declaredMethods.any { it.name == "isEmptyMapTap" || it.name.startsWith("isEmptyMapTap$") })
        assertTrue(panClass.declaredMethods.any { it.name == "wakeMapControlsOnEmptyTap" || it.name.startsWith("wakeMapControlsOnEmptyTap$") })

        map.onDetach()
    }
}
