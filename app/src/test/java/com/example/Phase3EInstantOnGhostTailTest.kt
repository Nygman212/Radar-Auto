package com.example

import android.content.Context
import android.location.Location
import android.view.View
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.auto.TopRightAlertHudView
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.phone.UnifiedPriorityThreatCard
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.ActiveThreatResolver
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.MysteryAnimationFrame
import com.example.state.MysteryVehicleVariant
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.UnidenAlert
import com.example.state.VehicleAvatarAppearance
import com.example.state.VehicleAvatarModel
import com.example.trip.TripSessionTracker
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.RadarSessionState
import com.example.uniden.SessionManager
import com.example.uniden.UnidenR8BleManager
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase3EInstantOnGhostTailTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.setR8Muted(false)
        RadarAppState.updateSettings(
            RadarHudSettings(
                lowSpeedQuietMph = 0,
                silentLowLevelAlerts = false,
                bsmFilterEnabled = false,
                autoAiR8ThreatSummary = false,
                alertTonesEnabled = true,
                ttsEnabled = true
            )
        )
    }

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.setR8Muted(false)
    }

    @Test
    fun `1 - SessionManager retains 1500ms debounce for K, X, and weak off-center Ka noise (33_750 GHz)`() {
        val manager = SessionManager()

        // Weak off-center Ka noise at 33.750 GHz (strength 2/10) must NOT bypass 1,500ms debounce
        val weakOffCenterKa = UnidenAlert(
            id = "ka_noise",
            band = RadarBand.KA,
            frequencyGhz = 33.750,
            signalBars = 2,
            maxBars = 10,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        assertFalse("33.750 GHz must not match ±0.050 GHz US police Ka fast-path", SessionManager.isNearStandardPoliceKa(33.750))
        assertFalse("Weak 2/10 off-center Ka must not fast-path", SessionManager.isInstantOnKaFastPath(weakOffCenterKa))

        val t0 = 100_000L
        val u0 = manager.onPacket(weakOffCenterKa, nowMs = t0)
        assertEquals(RadarSessionState.DEBOUNCING, u0.state)
        assertNull(u0.displayAlert)

        val u1 = manager.onPacket(weakOffCenterKa, nowMs = t0 + 1_000L)
        assertEquals(RadarSessionState.DEBOUNCING, u1.state)
        assertNull(u1.displayAlert)

        // Drops before 1,500ms -> rejected cleanly to IDLE
        val dropped = manager.onPacket(null, nowMs = t0 + 1_200L)
        assertEquals(RadarSessionState.IDLE, dropped.state)
        assertNull(dropped.displayAlert)

        // K-band and X-band also require 1,500ms continuous persistence before promoting
        val kAlert = UnidenAlert("k_1", RadarBand.K, 24.150, signalBars = 4, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false)
        assertEquals(RadarSessionState.DEBOUNCING, manager.onPacket(kAlert, nowMs = t0 + 5_000L).state)
        assertEquals(RadarSessionState.DEBOUNCING, manager.onPacket(kAlert, nowMs = t0 + 5_750L).state)
        assertEquals(RadarSessionState.DEBOUNCING, manager.onPacket(kAlert, nowMs = t0 + 6_499L).state)
        val kPromoted = manager.onPacket(kAlert, nowMs = t0 + 6_500L)
        assertEquals(RadarSessionState.ACTIVE, kPromoted.state)
        assertNotNull(kPromoted.displayAlert)
        assertFalse(kPromoted.bypassDebounceTriggered)

        manager.reset()
        val xAlert = UnidenAlert("x_1", RadarBand.X, 10.525, signalBars = 5, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false)
        assertEquals(RadarSessionState.DEBOUNCING, manager.onPacket(xAlert, nowMs = t0 + 10_000L).state)
        assertEquals(RadarSessionState.DEBOUNCING, manager.onPacket(xAlert, nowMs = t0 + 10_800L).state)
        val xPromoted = manager.onPacket(xAlert, nowMs = t0 + 11_500L)
        assertEquals(RadarSessionState.ACTIVE, xPromoted.state)
        assertNotNull(xPromoted.displayAlert)
    }

    @Test
    fun `2 - SessionManager bypasses debounce in 0ms for police Ka bands (33_8, 34_7, 35_5) and any Ka strength ge 3 of 10`() {
        val manager = SessionManager()
        val policeFreqs = listOf(33.800, 33.840, 34.700, 34.702, 35.500, 35.460)
        for ((idx, freq) in policeFreqs.withIndex()) {
            manager.reset()
            val weakPoliceKa = UnidenAlert(
                id = "ka_police_$idx",
                band = RadarBand.KA,
                frequencyGhz = freq,
                signalBars = 1,
                maxBars = 10,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            val update = manager.onPacket(weakPoliceKa, nowMs = 200_000L + idx * 10_000L)
            assertEquals("Police Ka $freq GHz must promote immediately at 0ms", RadarSessionState.ACTIVE, update.state)
            assertTrue(update.bypassDebounceTriggered)
            assertNotNull(update.displayAlert)
        }

        // Off-center Ka at 33.750 GHz with signal strength >= 3/10 MUST also bypass debounce in 0ms
        manager.reset()
        val strongOffCenterKa = UnidenAlert(
            id = "ka_strong_off_center",
            band = RadarBand.KA,
            frequencyGhz = 33.750,
            signalBars = 3,
            maxBars = 10,
            direction = RadarDirection.REAR,
            isMuted = false
        )
        assertTrue(SessionManager.isInstantOnKaFastPath(strongOffCenterKa))
        val strongUpdate = manager.onPacket(strongOffCenterKa, nowMs = 300_000L)
        assertEquals(RadarSessionState.ACTIVE, strongUpdate.state)
        assertTrue(strongUpdate.bypassDebounceTriggered)
    }

    @Test
    fun `3 - Short Ka burst under 3000ms enters 6s GHOST_TAIL preserving peak strength, frequency, direction, and re-triggers without duplicate TTS`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val coordinator = UnidenTelemetryCoordinator(context, scope, bleManager, audioManager, TripSessionTracker())
        var tonePlayCount = 0
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone ->
            tonePlayCount++
            onDone()
        }
        try {
            val baseT = 50_000_000L
            val loc = Location("gps").apply {
                latitude = 34.0522
                longitude = -118.2437
                speed = 30f
            }
            RadarAppState.updateLocation(loc)

            // Instant-On Ka 34.702 GHz bursts for 1.4s (< 3,000ms), peaking at 6/8 FRONT then dropping to 3/8
            val pkt1 = UnidenAlert("io_1", RadarBand.KA, 34.702, signalBars = 4, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false, timestampMs = baseT)
            val pkt2 = UnidenAlert("io_2", RadarBand.KA, 34.702, signalBars = 6, maxBars = 8, direction = RadarDirection.SIDE, isMuted = false, timestampMs = baseT + 700L)
            val pkt3 = UnidenAlert("io_3", RadarBand.KA, 34.702, signalBars = 3, maxBars = 8, direction = RadarDirection.REAR, isMuted = false, timestampMs = baseT + 1_400L)

            coordinator.handleAlert(pkt1, emptyList(), emptyList(), nowMs = baseT) {}
            assertEquals(RadarSessionState.ACTIVE, coordinator.currentSessionState)
            assertEquals("Initial IO Ka hit must fire primary alert tone once", 1, tonePlayCount)

            coordinator.handleAlert(pkt2, emptyList(), emptyList(), nowMs = baseT + 700L) {}
            coordinator.handleAlert(pkt3, emptyList(), emptyList(), nowMs = baseT + 1_400L) {}

            // RF drops at t = 1,600ms (< 3,000ms active RF) -> transitions to GHOST_TAIL for 6,000ms
            val ghostStartT = baseT + 1_600L
            coordinator.handleAlert(null, emptyList(), emptyList(), nowMs = ghostStartT) {}
            assertEquals(RadarSessionState.GHOST_TAIL, coordinator.currentSessionState)

            val ghostAlert = RadarAppState.activeRadarAlert.value
            assertNotNull("Active radar alert must stay populated during GHOST_TAIL", ghostAlert)
            assertTrue(ghostAlert!!.isInstantOnHit)
            assertTrue(ghostAlert.isGhostTail)
            assertEquals(6, ghostAlert.ghostTailRemainingSec)
            assertEquals("Peak signal strength must be preserved", 6, ghostAlert.signalBars)
            assertEquals("Exact frequency must be preserved", 34.702, ghostAlert.frequencyGhz!!, 0.0001)
            assertEquals("Last direction arrow must be preserved", RadarDirection.REAR, ghostAlert.direction)

            val tonesAtGhostEntry = tonePlayCount
            // Tick down across 5s..1s — audio must stay silent during visual hold
            val tick1 = coordinator.tickGhostTail(nowMs = ghostStartT + 1_100L)
            assertEquals(RadarSessionState.GHOST_TAIL, tick1.state)
            assertEquals(5, tick1.ghostTailRemainingSec)
            assertEquals("Ghost Tail must remain visually silent without firing audio", tonesAtGhostEntry, tonePlayCount)

            // Re-trigger same Ka frequency at ghostStartT + 5_000ms (which is > 6,000ms after baseT!)
            val retriggerT = ghostStartT + 5_000L
            val retriggerPkt = UnidenAlert("io_4", RadarBand.KA, 34.704, signalBars = 5, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false, timestampMs = retriggerT)
            val tonesBeforeRetrigger = tonePlayCount
            coordinator.handleAlert(retriggerPkt, emptyList(), emptyList(), nowMs = retriggerT) {}

            assertEquals("Re-trigger must seamlessly promote back to ACTIVE", RadarSessionState.ACTIVE, coordinator.currentSessionState)
            assertFalse("Promoted live alert must exit GHOST_TAIL", RadarAppState.activeRadarAlert.value!!.isGhostTail)
            assertTrue("Promoted live alert retains isInstantOnHit", RadarAppState.activeRadarAlert.value!!.isInstantOnHit)
            // Only a Geiger tick (or silent cooldown) is permitted; primary TTS must NEVER re-fire!
            assertFalse(
                "shouldAnnounceRadar must remain suppressed right after ghost-tail re-trigger",
                audioManager.shouldAnnounceRadar(retriggerPkt, nowMs = retriggerT + 100L)
            )
            assertTrue(tonePlayCount <= tonesBeforeRetrigger + 1)

            // Drop RF again and allow the full 6,000ms ghost window to expire cleanly to IDLE
            val drop2T = retriggerT + 800L
            coordinator.handleAlert(null, emptyList(), emptyList(), nowMs = drop2T) {}
            assertEquals(RadarSessionState.GHOST_TAIL, coordinator.currentSessionState)

            val expired = coordinator.tickGhostTail(nowMs = drop2T + 6_000L)
            assertEquals(RadarSessionState.IDLE, expired.state)
            assertTrue(expired.expiredGhostTail)
            assertNull("Expired ghost tail must clear activeRadarAlert", RadarAppState.activeRadarAlert.value)
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    fun `4 - Constant-on Ka lasting 3000ms or longer clears immediately without GHOST_TAIL`() {
        val manager = SessionManager()
        val t0 = 500_000L
        val ka = UnidenAlert("ka_co", RadarBand.KA, 34.700, signalBars = 5, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false)
        assertEquals(RadarSessionState.ACTIVE, manager.onPacket(ka, nowMs = t0).state)
        assertEquals(RadarSessionState.ACTIVE, manager.onPacket(ka, nowMs = t0 + 3_200L).state)
        val cleared = manager.onPacket(null, nowMs = t0 + 3_400L)
        assertEquals("Constant-on Ka >= 3000ms must clear directly to IDLE", RadarSessionState.IDLE, cleared.state)
        assertFalse(cleared.isGhostTail)
        assertNull(cleared.displayAlert)
    }

    @Test
    fun `5 - Instant-On Ka hits and GHOST_TAIL sessions are strictly excluded from AutoMuteCandidates`() {
        val tracker = AlertEncounterTracker(initialTripSessionId = "trip_io_1")
        val loc = Location("gps").apply {
            latitude = 34.0522
            longitude = -118.2437
            speed = 28f
        }
        val t0 = 700_000L
        val shortKa1 = UnidenAlert("ka_s1", RadarBand.KA, 34.702, signalBars = 2, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false, timestampMs = t0)
        val shortKa2 = UnidenAlert("ka_s2", RadarBand.KA, 34.702, signalBars = 2, maxBars = 8, direction = RadarDirection.FRONT, isMuted = false, timestampMs = t0 + 1_100L)
        tracker.onAlertPacket(shortKa1, loc, 62.0, 65, "I-405", emptyList(), nowMs = t0)
        tracker.onAlertPacket(shortKa2, loc, 62.0, 65, "I-405", emptyList(), nowMs = t0 + 1_100L)
        val completed = tracker.forceFlush()

        assertNotNull(completed)
        assertTrue("Short Ka RF encounter (< 3,000ms) must be marked isInstantOn = true", completed!!.isInstantOn)
        assertTrue("Short Ka encounter must include INSTANT_ON_TRAP tag", AlertClassTag.INSTANT_ON_TRAP in completed.tags)
        assertFalse(
            "Instant-On Ka encounter must be excluded from AutoMuteCandidates",
            AutoMuteIntelligenceEngine.isEligibleAutoMuteCandidate(completed, isGhostTailSession = false)
        )

        // Even if a K-band encounter somehow carried isInstantOn = true or isGhostTailSession = true, it MUST be excluded
        val syntheticIoK = AlertEncounter(
            id = "k_io_1",
            lat = 34.0522,
            lng = -118.2437,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 2,
            maxBars = 8,
            isInstantOn = true,
            tripSessionId = "trip_a"
        )
        assertFalse(AutoMuteIntelligenceEngine.isEligibleAutoMuteCandidate(syntheticIoK, isGhostTailSession = false))
        assertFalse(AutoMuteIntelligenceEngine.isEligibleAutoMuteCandidate(syntheticIoK.copy(isInstantOn = false), isGhostTailSession = true))

        val repeatedIoEncounters = listOf(
            completed.copy(id = "e1", tripSessionId = "t1"),
            completed.copy(id = "e2", tripSessionId = "t2"),
            completed.copy(id = "e3", tripSessionId = "t3"),
            syntheticIoK.copy(id = "k1", tripSessionId = "t1"),
            syntheticIoK.copy(id = "k2", tripSessionId = "t2"),
            syntheticIoK.copy(id = "k3", tripSessionId = "t3")
        )
        val suggestions = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = repeatedIoEncounters,
            activeZones = emptyList(),
            rejectedSuggestions = emptyList()
        )
        assertTrue("No AutoMuteCandidates may ever be suggested for isInstantOnHit / GHOST_TAIL hits", suggestions.isEmpty())
    }

    @Test
    fun `6 - Phone and Android Auto Surface threat banners render IO HIT badge, live countdown, direction, frequency, peak bars, and dashed border`() {
        val ghostAlert = UnidenAlert(
            id = "ka_io_banner",
            band = RadarBand.KA,
            frequencyGhz = 34.702,
            signalBars = 7,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            isInstantOnHit = true,
            isGhostTail = true,
            ghostTailRemainingSec = 5
        )
        val threatState = ActiveThreatResolver.resolve(
            carPoint = null,
            carHeadingDeg = null,
            activeRadar = ghostAlert,
            aheadAlerts = emptyList(),
            dismissedAlertIds = emptySet(),
            dismissedHotspotIds = emptySet(),
            trafficIncidents = emptyList(),
            upcomingHotspot = null,
            clusters = emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = emptyList(),
            speedMph = 65.0,
            speedLimitMph = 65,
            alertThresholdMiles = 1.5,
            settings = RadarHudSettings()
        )

        // 1. Android Auto Surface TopRightAlertHudView
        val autoHudView = TopRightAlertHudView(context)
        autoHudView.updateThreat(threatState, isNight = true)
        assertTrue("Android Auto card must be in Ghost Tail state", autoHudView.isShowingGhostTail)
        assertTrue("Android Auto card must render dashed crimson-amber border", autoHudView.isShowingDashedGhostBorder)
        assertTrue("Android Auto card must display IO countdown badge", autoHudView.isShowingIoHitBadge)
        assertEquals("IO HIT", autoHudView.badgeText)
        assertEquals("IO • 5s", autoHudView.ioHitBadgeText)
        assertEquals("Ka 34.702 GHz", autoHudView.titleText)
        assertEquals("▲ FRONT", autoHudView.directionText)
        assertEquals("Peak signal bars must be preserved on Android Auto", 7, autoHudView.renderedSignalBars)

        autoHudView.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
        )
        assertTrue("Android Auto card height must stay <= 84dp cap", autoHudView.measuredHeight <= autoHudView.maxCardHeightPx)

        // 2. Phone Compose UnifiedPriorityThreatCard
        composeRule.setContent {
            RadarHudTheme {
                UnifiedPriorityThreatCard(
                    state = threatState,
                    onTapPrimaryThreat = {}
                )
            }
        }
        composeRule.onNodeWithTag("unified_priority_threat_card").assertIsDisplayed()
        composeRule.onNodeWithTag("priority_threat_category_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("IO HIT", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("io_ghost_tail_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("IO • 5s", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("▲ FRONT", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Ka 34.702 GHz", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("priority_threat_signal_bars", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `7 - Mystery avatar animations treat GHOST_TAIL as an active road alert across Classic Cruiser, Retro Hero, and UFO`() {
        val ghostAlert = UnidenAlert(
            id = "ka_io_mystery",
            band = RadarBand.KA,
            frequencyGhz = 34.702,
            signalBars = 6,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            isInstantOnHit = true,
            isGhostTail = true,
            ghostTailRemainingSec = 4
        )
        val ghostState = ActiveThreatResolver.resolve(
            carPoint = null,
            carHeadingDeg = null,
            activeRadar = ghostAlert,
            aheadAlerts = emptyList(),
            dismissedAlertIds = emptySet(),
            dismissedHotspotIds = emptySet(),
            trafficIncidents = emptyList(),
            upcomingHotspot = null,
            clusters = emptyList(),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            routePoints = emptyList(),
            speedMph = 45.0,
            speedLimitMph = 55,
            alertThresholdMiles = 1.5,
            settings = RadarHudSettings()
        )

        val alertActiveDuringGhost = MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
            activeRadarAlert = ghostAlert,
            bandDashboard = null,
            sabreAlerts = emptyList(),
            activeThreatUiState = ghostState
        )
        assertTrue("GHOST_TAIL must be treated as an active road alert for Mystery avatars", alertActiveDuringGhost)

        // Even if activeRadarAlert is null and only ActiveThreatUiState carries GHOST_TAIL, alert sync stays active
        assertTrue(
            MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
                activeRadarAlert = null,
                bandDashboard = null,
                sabreAlerts = emptyList(),
                activeThreatUiState = ghostState
            )
        )

        // Classic Cruiser (Bluesmobile) roof strobe stays active throughout GHOST_TAIL
        val bluesmobile = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BLUESMOBILE
        )
        assertTrue(
            MysteryAnimationFrame.needsAnimationTicker(
                appearance = bluesmobile,
                speedMph = 35.0,
                hasLiveBogeyOrPoliceAlert = alertActiveDuringGhost,
                headlightsOn = false,
                isPreviewCard = false
            )
        )
        val bluesFrame = MysteryAnimationFrame.resolve(
            appearance = bluesmobile,
            speedMph = 35.0,
            hasLiveBogeyOrPoliceAlert = alertActiveDuringGhost,
            headlightsOn = false,
            rawPhaseTick = 2
        )
        assertTrue(bluesFrame.alertActive)
        assertTrue(bluesFrame.isBeaconFlashOn)

        // Retro Hero (Batmobile) hood Bat-Beacon stays active at <= 50 mph during GHOST_TAIL
        val batmobile = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.BATMOBILE
        )
        assertTrue(
            MysteryAnimationFrame.needsAnimationTicker(
                appearance = batmobile,
                speedMph = 35.0,
                hasLiveBogeyOrPoliceAlert = alertActiveDuringGhost,
                headlightsOn = false,
                isPreviewCard = false
            )
        )
        val batFrame = MysteryAnimationFrame.resolve(
            appearance = batmobile,
            speedMph = 35.0,
            hasLiveBogeyOrPoliceAlert = alertActiveDuringGhost,
            headlightsOn = false,
            rawPhaseTick = 4
        )
        assertTrue(batFrame.alertActive)
        assertTrue(batFrame.isBeaconFlashOn)

        // UFO dome pulse remains in active alert wave during GHOST_TAIL
        val ufo = VehicleAvatarAppearance(
            model = VehicleAvatarModel.MYSTERY,
            mysteryVehicleVariant = MysteryVehicleVariant.UFO
        )
        assertTrue(
            MysteryAnimationFrame.needsAnimationTicker(
                appearance = ufo,
                speedMph = 35.0,
                hasLiveBogeyOrPoliceAlert = alertActiveDuringGhost,
                headlightsOn = true,
                isPreviewCard = false
            )
        )
        val ufoFrame = MysteryAnimationFrame.resolve(
            appearance = ufo,
            speedMph = 35.0,
            hasLiveBogeyOrPoliceAlert = alertActiveDuringGhost,
            headlightsOn = true,
            rawPhaseTick = 3
        )
        assertTrue(ufoFrame.alertActive)
        assertEquals(3, ufoFrame.phaseStep)

        // Once GHOST_TAIL expires, alert sync returns false
        assertFalse(
            MysteryAnimationFrame.hasActiveBogeyOrPoliceAlert(
                activeRadarAlert = null,
                bandDashboard = null,
                sabreAlerts = emptyList(),
                activeThreatUiState = null
            )
        )
    }
}
