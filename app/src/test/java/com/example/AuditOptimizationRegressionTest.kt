package com.example

import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.DrivingSessionPanelView
import com.example.auto.TurnManeuverHudView
import com.example.phone.RadarHudViewModel
import com.example.service.NavigatorHolder
import com.example.service.PlacesAutocompleteRepository
import com.example.service.SharedHttpClient
import com.example.service.SpeedLimitProvider
import com.example.state.ActiveTripTelemetry
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Method

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditOptimizationRegressionTest {

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateActiveDestination(null)
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateActiveDestination(null)
        NavigatorHolder.cleanup()
    }

    @Test
    fun `manual mute latch survives live unmuted R8w alert packets and syncs r8MutedLiveData`() {
        val nowMs = System.currentTimeMillis()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val muteCommands = mutableListOf<RadarCommand.MuteR8>()
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.MuteR8) muteCommands.add(cmd)
            }
        }
        RadarAppState.setServiceRunning(true)
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF")
        )
        try {
            val fb = RadarAppState.sendR8Mute()
            assertTrue(fb.deliveredToHardware)
            assertTrue(RadarAppState.r8Muted.value)
            assertEquals(true, RadarAppState.r8MutedLiveData.value)
            assertEquals(1, muteCommands.size)

            // Simulate incoming live R8w CSV packet reporting isMuted = false during active alert
            val livePacket = UnidenAlert(
                id = "r8w_ka_live",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                signalBars = 6,
                direction = RadarDirection.FRONT,
                isMuted = false,
                timestampMs = nowMs + 500L
            )
            RadarAppState.updateActiveRadarAlert(livePacket)

            // Critical regression assertion: manual mute must remain latched despite unmuted packet
            assertTrue("Manual mute latch must survive live unmuted alert packet", RadarAppState.r8Muted.value)
            assertEquals(true, RadarAppState.r8MutedLiveData.value)

            // Toggling mute again explicitly unmutes and propagates to LiveData
            val unmuteFb = RadarAppState.sendR8Mute()
            assertTrue(unmuteFb.deliveredToHardware)
            assertFalse(RadarAppState.r8Muted.value)
            assertEquals(false, RadarAppState.r8MutedLiveData.value)
            assertEquals(2, muteCommands.size)
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
            RadarAppState.setServiceRunning(false)
            RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        }
    }

    @Test
    fun `BLE TX queue clears in-flight latch on empty queue, ignores stale sequence tokens, and uses bounded exponential reconnect backoff`() {
        // Exponential backoff curve: 4s -> 8s -> 16s -> 30s -> 30s
        assertEquals(4_000L, UnidenR8BleManager.computeReconnectDelayMs(0))
        assertEquals(8_000L, UnidenR8BleManager.computeReconnectDelayMs(1))
        assertEquals(16_000L, UnidenR8BleManager.computeReconnectDelayMs(2))
        assertEquals(30_000L, UnidenR8BleManager.computeReconnectDelayMs(3))
        assertEquals(30_000L, UnidenR8BleManager.computeReconnectDelayMs(10))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val manager = UnidenR8BleManager(
                context = context,
                scope = scope,
                onAlertReceived = {},
                onMuteStateUpdated = {}
            )

            // Start TX #1 with empty queue -> txWriteInFlight becomes true
            val seq1 = manager.simulateStartInFlightTxForTest()
            assertTrue(manager.isTxWriteInFlightForTest())

            // Start TX #2 -> supersedes seq1
            val seq2 = manager.simulateStartInFlightTxForTest()
            assertTrue(manager.isTxWriteInFlightForTest())

            // Stale timer firing for seq1 MUST NOT clear txWriteInFlight for seq2
            assertFalse(manager.completeInFlightTxIfMatching(seq1))
            assertTrue(manager.isTxWriteInFlightForTest())

            // Matching timer firing for seq2 MUST clear txWriteInFlight even when pendingTxQueue is empty
            assertFalse(manager.completeInFlightTxIfMatching(seq2))
            assertFalse("txWriteInFlight must reset when matching sequence completes on empty queue", manager.isTxWriteInFlightForTest())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AlertAudioManager releases audio focus on utterance stop and prunes expired cooldown cache entries`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audio = AlertAudioManager(context)
        try {
            // Simulate utterance start & abrupt stop (QUEUE_FLUSH interruption)
            audio.simulateUtteranceStartedForTest("utt_1")
            assertEquals(1, audio.activeUtteranceCountForTest)
            assertTrue(audio.hasAudioFocusForTest)

            audio.simulateUtteranceStoppedForTest("utt_1")
            assertEquals(0, audio.activeUtteranceCountForTest)
            assertFalse("Audio focus must be abandoned when interrupted utterance stops", audio.hasAudioFocusForTest)

            // Fill SABRE cooldown map past prune threshold (64) with old timestamps, then add a fresh one
            val baseTime = 1_000_000L
            for (i in 0 until 75) {
                audio.shouldAnnounceSabre(
                    RoadAlert(
                        id = "sabre_old_$i",
                        type = SabreAlertType.POLICE,
                        label = "Police",
                        description = "Old trap",
                        lat = 34.0,
                        lng = -118.0,
                        timestampSec = 1_700_000_000L + i
                    ),
                    nowMs = baseTime + i * 10L
                )
            }
            assertEquals(75, audio.sabreCacheSizeForTest)

            // Advance well past 2x SABRE_COOLDOWN_MS (360s) -> expired entries pruned cleanly
            audio.shouldAnnounceSabre(
                RoadAlert(
                    id = "sabre_fresh",
                    type = SabreAlertType.POLICE,
                    label = "Police",
                    description = "Fresh trap",
                    lat = 34.1,
                    lng = -118.1,
                    timestampSec = 1_700_001_000L
                ),
                nowMs = baseTime + 600_000L
            )
            assertEquals(1, audio.sabreCacheSizeForTest)

            // Fill radar cooldown map past 64 distinct frequency keys, then expire them
            for (i in 0 until 70) {
                audio.shouldAnnounceRadar(
                    UnidenAlert(
                        id = "rad_$i",
                        band = RadarBand.KA,
                        frequencyGhz = 33.00 + i * 0.05,
                        signalBars = 4,
                        direction = RadarDirection.FRONT,
                        isMuted = false
                    ),
                    nowMs = baseTime + i * 10L
                )
            }
            assertEquals(70, audio.radarCacheSizeForTest)

            audio.shouldAnnounceRadar(
                UnidenAlert(
                    id = "rad_fresh",
                    band = RadarBand.KA,
                    frequencyGhz = 35.50,
                    signalBars = 5,
                    direction = RadarDirection.FRONT,
                    isMuted = false
                ),
                nowMs = baseTime + 120_000L
            )
            assertEquals(1, audio.radarCacheSizeForTest)
        } finally {
            audio.shutdown()
        }
    }

    @Test
    fun `NavigatorHolder restores step preview after recalculation failure, evaluates AABB polyline distance accurately, and prevents loop-ramp step skips`() {
        val dest = RouteDestination(
            placeId = "dest_1",
            name = "Supercharger",
            address = "100 Main St",
            lat = 34.10,
            lng = -118.20
        )
        RadarAppState.updateActiveDestination(dest)
        val originalStep = NavStepPreview(
            instruction = "Turn right onto Sunset Blvd",
            roadName = "Sunset Blvd",
            distanceMeters = 640,
            remainingMeters = 5_200,
            remainingSeconds = 360,
            maneuverDirection = ManeuverDirection.RIGHT,
            isRecalculating = false
        )
        RadarAppState.updateNavStepPreview(
            originalStep.copy(instruction = "Recalculating route...", isRecalculating = true)
        )

        // Restore after offline failure clears isRecalculating and restores original turn card
        NavigatorHolder.restorePreviewAfterRecalcFailure(originalStep, expectedDestinationPlaceId = dest.placeId)
        val restored = RadarAppState.navStepPreview.value
        assertNotNull(restored)
        assertFalse(restored!!.isRecalculating)
        assertEquals("Turn right onto Sunset Blvd", restored.instruction)
        assertEquals(640, restored.distanceMeters)

        // Bounding-box accelerated polyline distance matches exact cross-track math on large 5,000-pt route
        val longPolyline = List(5_000) { idx ->
            LatLngPoint(34.0 + idx * 0.001, -118.25)
        }
        val queryPt = LatLngPoint(34.5005, -118.2490) // ~92m east of midpoint
        val crossTrack = NavigatorHolder.computeDistanceToPolylineMeters(queryPt, longPolyline)
        assertTrue("Expected ~92m cross-track distance, got $crossTrack", crossTrack in 80.0..105.0)

        // Loop ramp protection: short 40m separation or car still 120m from next step should NOT skip
        assertFalse(NavigatorHolder.shouldSkipIntermediateStep(dStep = 140.0, dNext = 120.0, stepToNext = 200.0))
        assertFalse(NavigatorHolder.shouldSkipIntermediateStep(dStep = 60.0, dNext = 30.0, stepToNext = 40.0))
        // Clearly past step and within 90m of next maneuver -> allowed to advance
        assertTrue(NavigatorHolder.shouldSkipIntermediateStep(dStep = 180.0, dNext = 75.0, stepToNext = 220.0))
    }

    @Test
    fun `SpeedLimitProvider stationary guard avoids repeated TomTom Reverse Geocoding queries while parked with cached limit`() = runBlocking {
        val jsonBody = """
            {
              "addresses": [
                {
                  "address": {
                    "streetName": "Ventura Blvd",
                    "speedLimit": "45MPH"
                  }
                }
              ]
            }
        """.trimIndent()
        var callCount = 0
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                callCount++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonBody.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val provider = SpeedLimitProvider(mockClient)
        val parkedLoc = Location("gps").apply { latitude = 34.1500; longitude = -118.4000 }
        val first = provider.maybeFetchRoadLimit(parkedLoc, nowMs = 10_000L, apiKeyOverride = "demo_key").getOrThrow()
        assertEquals(45, first.limitMph)
        assertEquals("Ventura Blvd", first.roadName)
        assertEquals(1, callCount)

        // Still parked (<25m moved) 25 seconds later -> shouldQuery returns false (no redundant TomTom API traffic)
        val slightDriftLoc = Location("gps").apply { latitude = 34.15005; longitude = -118.4000 } // ~5.5m
        assertFalse(provider.shouldQuery(slightDriftLoc, nowMs = 35_000L))

        // After moving >25m (~55m) and >15s elapsed -> shouldQuery returns true
        val movedLoc = Location("gps").apply { latitude = 34.1505; longitude = -118.4000 }
        assertTrue(provider.shouldQuery(movedLoc, nowMs = 35_000L))
    }

    @Test
    fun `PlacesAutocompleteRepository parses TomTom Fuzzy Search responses accurately`() {
        val origin = LatLngPoint(34.05, -118.25)

        val tomTomJson = """
            {
              "results": [
                {
                  "id": "tt_union_1",
                  "poi": { "name": "Union Station" },
                  "address": {
                    "freeformAddress": "800 N Alameda St, Los Angeles, CA 90012"
                  },
                  "position": { "lat": 34.0522, "lon": -118.2437 }
                },
                {
                  "id": "tt_griffith_2",
                  "poi": { "name": "Griffith Observatory" },
                  "address": {
                    "freeformAddress": "2800 E Observatory Rd, Los Angeles, CA 90027"
                  },
                  "position": { "lat": 34.1184, "lon": -118.3004 }
                }
              ]
            }
        """.trimIndent()
        val hits = PlacesAutocompleteRepository.parseTomTomSearchResponse(tomTomJson, origin)
        assertEquals(2, hits.size)
        assertEquals("tt_tt_union_1", hits[0].placeId)
        assertEquals("Union Station", hits[0].primaryText)
        assertEquals("800 N Alameda St, Los Angeles, CA 90012", hits[0].secondaryText)
        assertNotNull(hits[0].distanceMeters)
        assertEquals("Griffith Observatory", hits[1].primaryText)
        assertNotNull(hits[1].distanceMeters)
    }

    @Test
    fun `Android Auto HUD views reuse cached backgrounds across steady-state updates and draw without errors`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. DrivingSessionPanelView reuses card background across 1-second ticks
        val sessionPanel = DrivingSessionPanelView(context)
        val initialSessionBg = sessionPanel.background
        val trip = ActiveTripTelemetry(
            isActive = true,
            startedAtMs = 10_000L,
            distanceMeters = 20_000.0,
            maxSpeedMph = 78.0,
            radarAlertsCount = 3,
            radarBandCounts = mapOf(
                RadarBand.KA to 2,
                RadarBand.K to 1
            )
        )
        sessionPanel.updateSession(trip, isNight = true, nowMs = 75_000L)
        sessionPanel.updateSession(trip, isNight = true, nowMs = 76_000L)
        assertSame(initialSessionBg, sessionPanel.background)
        assertEquals("01:06", sessionPanel.durationText)
        assertEquals("78 mph", sessionPanel.maxSpeedText)
        assertEquals("Ka 2", sessionPanel.kaBadgeText)

        // 2. TurnManeuverHudView reuses card background and renders arrow path cleanly
        val turnHud = TurnManeuverHudView(context)
        val initialTurnBg = turnHud.background
        val step = NavStepPreview(
            instruction = "Turn left onto Wilshire Blvd",
            roadName = "Wilshire Blvd",
            distanceMeters = 120,
            remainingMeters = 1_400,
            remainingSeconds = 110,
            maneuverDirection = ManeuverDirection.LEFT,
            isRecalculating = false
        )
        turnHud.updateManeuver(step, isNight = true)
        turnHud.updateManeuver(step.copy(distanceMeters = 90), isNight = true)
        assertSame(initialTurnBg, turnHud.background)
        assertEquals("300 ft", turnHud.distanceText)

        // Trigger arrow onDraw to verify pre-allocated Path rendering across directions
        turnHud.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(400, android.view.View.MeasureSpec.AT_MOST),
            android.view.View.MeasureSpec.makeMeasureSpec(120, android.view.View.MeasureSpec.AT_MOST)
        )
        turnHud.layout(0, 0, turnHud.measuredWidth, turnHud.measuredHeight)
        val bmp = Bitmap.createBitmap(
            turnHud.measuredWidth.coerceAtLeast(1),
            turnHud.measuredHeight.coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        turnHud.draw(Canvas(bmp))
        bmp.recycle()
    }

    @Test
    fun `RadarHudViewModel onCleared does not instantiate lazy AudioManager and SharedHttpClient shares one connection pool`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = RadarHudViewModel(app)
        assertFalse(vm.isAudioManagerInitializedForTest())

        val onClearedMethod: Method = RadarHudViewModel::class.java.getDeclaredMethod("onCleared")
        onClearedMethod.isAccessible = true
        onClearedMethod.invoke(vm)

        assertFalse(
            "onCleared() must not initialize lazy AlertAudioManager / TextToSpeech if never used",
            vm.isAudioManagerInitializedForTest()
        )

        val c1 = SharedHttpClient.clientWithTimeouts(5L, 8L)
        val c2 = SharedHttpClient.clientWithTimeouts(7L, 10L)
        assertSame(SharedHttpClient.sharedConnectionPoolForTest(), c1.connectionPool)
        assertSame(c1.connectionPool, c2.connectionPool)
    }
}
