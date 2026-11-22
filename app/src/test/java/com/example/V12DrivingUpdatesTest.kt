package com.example

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.DrivingSessionPanelView
import com.example.auto.TopRightAlertHudView
import com.example.auto.TurnManeuverHudView
import com.example.heatmap.HeatmapClusterEngine
import com.example.sabre.AheadFilter
import com.example.service.DirectionProgressFormatter
import com.example.service.DrivingEnvironmentMode
import com.example.service.EtaStabilizer
import com.example.service.LocationDrivingModeClassifier
import com.example.service.PassedAlertTracker
import com.example.service.SpeedAutoZoomController
import com.example.service.VoiceAlertPolicy
import com.example.state.ActiveTripTelemetry
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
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

/**
 * Comprehensive verification suite for all 10 v12 App Update Tasks:
 * 1. Top-right vertical stack (TurnManeuverHudView stacked above DrivingSessionPanelView)
 * 2. "Now traveling <Cardinal> on <Road>" direction progress indicator + bar
 * 3. Speed-based auto-zoom (zoom in slower, zoom out faster, pause on manual zoom, resume on recenter)
 * 4. Stabilized ETA logic (never "0 min" outside 500 ft / 152.4 m)
 * 5. Location-based Highway vs City auto-switching
 * 6. Voice alert filtering for behind/passed road alerts while keeping Rear R8 Ka/Laser voice active
 * 7. Voice speed threshold suppression (speed limit + margin%, default +3%, unknown limit = 30 mph)
 * 8. Tap-to-mute directly on active alerts
 * 9. 30-second maximum mute duration cap across manual, instant, tap-to-mute, and auto-mute
 * 10. TTS "KA" pronunciation split ("K" + 120 ms pause + "A")
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class V12DrivingUpdatesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.cancelInstantMute()
        RadarAppState.enforceMuteExpirations(nowMs = Long.MAX_VALUE / 2)
        RadarAppState.updateSettings(RadarHudSettings())
    }

    @After
    fun tearDown() {
        RadarAppState.cancelInstantMute()
        RadarAppState.enforceMuteExpirations(nowMs = Long.MAX_VALUE / 2)
    }

    @Test
    fun `1 - TurnManeuverHudView stacks vertically above DrivingSessionPanelView with zero overlap`() {
        val stack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val turnView = TurnManeuverHudView(context)
        val sessionView = DrivingSessionPanelView(context)

        val step = NavStepPreview(
            instruction = "Take exit 42 toward Main St",
            distanceMeters = 900,
            stepInitialDistanceMeters = 1800,
            remainingMeters = 6400,
            remainingSeconds = 420,
            roadName = "I-5 North",
            maneuverDirection = ManeuverDirection.RAMP_RIGHT
        )
        assertTrue(TurnManeuverHudView.shouldShowForActiveRoute(step))
        turnView.updateManeuver(step, isNight = true, bearingDeg = 0.0, currentRoadName = "I-5 North")
        sessionView.updateSession(
            trip = ActiveTripTelemetry(),
            isNight = true,
            drivingMode = DrivingEnvironmentMode.HIGHWAY
        )

        stack.addView(turnView)
        stack.addView(sessionView)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.AT_MOST)
        stack.measure(widthSpec, heightSpec)
        stack.layout(0, 0, stack.measuredWidth, stack.measuredHeight)

        assertTrue("Turn box height must be positive", turnView.height > 0)
        assertTrue("Session box height must be positive", sessionView.height > 0)
        assertTrue(
            "Turn box must sit strictly above Session box with zero vertical overlap",
            turnView.bottom <= sessionView.top
        )
        assertEquals("HWY", sessionView.drivingModeText)
    }

    @Test
    fun `2 - Direction progress indicator formats Now traveling and updates progress bar fraction`() {
        assertEquals(
            "Now traveling N on I-5",
            DirectionProgressFormatter.formatNowTraveling(bearingDeg = 4.0, roadName = "I-5")
        )
        assertEquals(
            "Now traveling SW on Sunset Blvd",
            DirectionProgressFormatter.formatNowTraveling(bearingDeg = 224.0, roadName = "Sunset Blvd")
        )
        assertEquals(
            "Now traveling on Highway 101",
            DirectionProgressFormatter.formatNowTraveling(bearingDeg = null, roadName = "Highway 101")
        )
        assertEquals(
            "Now traveling E",
            DirectionProgressFormatter.formatNowTraveling(bearingDeg = 92.0, roadName = "")
        )

        val farProgress = DirectionProgressFormatter.computeStepProgress(remainingMeters = 1600, initialStepMeters = 2000)
        val closeProgress = DirectionProgressFormatter.computeStepProgress(remainingMeters = 200, initialStepMeters = 2000)
        assertTrue("Progress must increase as turn approaches ($farProgress -> $closeProgress)", closeProgress > farProgress)
        assertEquals(1.0f, DirectionProgressFormatter.computeStepProgress(0, 1000), 0.001f)

        val turnView = TurnManeuverHudView(context)
        val step = NavStepPreview(
            instruction = "Turn right onto Market St",
            distanceMeters = 400,
            stepInitialDistanceMeters = 1600,
            remainingMeters = 1200,
            remainingSeconds = 110,
            roadName = "Market St",
            maneuverDirection = ManeuverDirection.RIGHT
        )
        turnView.updateManeuver(step, isNight = true, bearingDeg = 90.0, currentRoadName = "Mission St")
        assertEquals("Now traveling E on Mission St", turnView.nowTravelingText)
        assertEquals(0.75f, turnView.progressFraction, 0.02f)
    }

    @Test
    fun `3 - SpeedAutoZoomController zooms in slower, zooms out faster, and pauses on manual zoom`() {
        val slowZoom = SpeedAutoZoomController.targetZoomForSpeed(speedMph = 15.0)
        val urbanZoom = SpeedAutoZoomController.targetZoomForSpeed(speedMph = 35.0)
        val highwayZoom = SpeedAutoZoomController.targetZoomForSpeed(speedMph = 75.0)
        assertTrue("Slow speed ($slowZoom) must zoom in closer than urban ($urbanZoom)", slowZoom > urbanZoom)
        assertTrue("Urban speed ($urbanZoom) must zoom in closer than highway ($highwayZoom)", urbanZoom > highwayZoom)

        val turnBoostZoom = SpeedAutoZoomController.targetZoomForSpeed(speedMph = 55.0, distanceToNextTurnMeters = 120)
        val cruiseZoom = SpeedAutoZoomController.targetZoomForSpeed(speedMph = 55.0, distanceToNextTurnMeters = 2000)
        assertTrue("Imminent turn must zoom in closer ($turnBoostZoom > $cruiseZoom)", turnBoostZoom > cruiseZoom)

        val controller = SpeedAutoZoomController()
        val z1 = controller.computeNextZoom(rawSpeedMph = 20.0, enabled = true, nowMs = 1_000L, force = true)
        assertNotNull(z1)
        assertFalse(controller.isPausedByUser)

        // Manual zoom pauses auto-zoom immediately
        controller.pauseForManualZoom()
        assertTrue(controller.isPausedByUser)
        assertNull(controller.computeNextZoom(rawSpeedMph = 75.0, enabled = true, nowMs = 5_000L))

        // Recenter resumes auto-zoom
        controller.resumeAutoZoom()
        assertFalse(controller.isPausedByUser)
        val z2 = controller.computeNextZoom(rawSpeedMph = 75.0, enabled = true, nowMs = 10_000L, force = true)
        assertNotNull(z2)
        assertTrue("Resumed highway zoom ($z2) must be zoomed out vs slow zoom ($z1)", z2!! < z1!!)
    }

    @Test
    fun `4 - EtaStabilizer never displays 0 min until within 500 feet of destination`() {
        // 200 meters (~656 ft) is outside 500 ft: even with 0s raw ETA, must clamp to >= 60s ("1 min")
        assertEquals(60, EtaStabilizer.clampRemainingSeconds(remainingSeconds = 0, remainingMeters = 200.0))
        assertEquals("1 min", EtaStabilizer.formatRemainingMinutes(remainingSeconds = 5, remainingMeters = 200))
        assertEquals("1 min", EtaStabilizer.formatRemainingMinutes(remainingSeconds = 0, remainingMeters = 153))

        // Within 500 ft (152.4 m): "0 min" is allowed
        assertEquals(0, EtaStabilizer.clampRemainingSeconds(remainingSeconds = 0, remainingMeters = 100.0))
        assertEquals("0 min", EtaStabilizer.formatRemainingMinutes(remainingSeconds = 12, remainingMeters = 120))

        // Stabilizer prevents erratic oscillation when speed spikes or vehicle stops at a red light
        val stabilizer = EtaStabilizer()
        val t1 = stabilizer.estimateRemainingSeconds(
            remainingMeters = 8000.0,
            totalRouteDistanceMeters = 10000,
            totalRouteDurationSeconds = 600,
            instantaneousSpeedMps = 20.0
        )
        // Red light stop (0 m/s) should NOT blow up ETA erratically
        val t2 = stabilizer.estimateRemainingSeconds(
            remainingMeters = 7990.0,
            totalRouteDistanceMeters = 10000,
            totalRouteDurationSeconds = 600,
            instantaneousSpeedMps = 0.0
        )
        assertTrue("Red light stop should keep ETA steady (t1=$t1, t2=$t2)", kotlin.math.abs(t2 - t1) <= 45)

        // 200m left with fast speed spike must still stay >= 60s
        val tNear = stabilizer.estimateRemainingSeconds(
            remainingMeters = 200.0,
            totalRouteDistanceMeters = 10000,
            totalRouteDurationSeconds = 600,
            instantaneousSpeedMps = 40.0
        )
        assertTrue("Outside 500ft must stay >= 60s, was $tNear", tNear >= 60)
    }

    @Test
    fun `5 - LocationDrivingModeClassifier auto-switches Highway Mode and City Mode by location`() {
        val classifier = LocationDrivingModeClassifier(initialMode = DrivingEnvironmentMode.CITY)
        val t0 = 10_000L

        // Entering a limited-access interstate immediately switches to HIGHWAY
        val hwy = classifier.evaluate(
            roadName = "I-10 East",
            roadUseTags = listOf("LimitedAccess"),
            speedLimitMph = 65,
            speedMph = 68.0,
            nowMs = t0
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, hwy.mode)
        assertEquals(6.0, hwy.recommendedLookaheadMiles, 0.01)

        // Brief slowdown in highway traffic on LimitedAccess stays HIGHWAY
        val hwySlow = classifier.evaluate(
            roadName = "I-10 East",
            roadUseTags = listOf("LimitedAccess"),
            speedLimitMph = 65,
            speedMph = 20.0,
            nowMs = t0 + 4_000L
        )
        assertEquals(DrivingEnvironmentMode.HIGHWAY, hwySlow.mode)

        // Exiting onto a local city street transitions to CITY after short dwell
        classifier.evaluate(
            roadName = "Oak St",
            roadUseTags = listOf("LocalStreet"),
            speedLimitMph = 30,
            speedMph = 25.0,
            nowMs = t0 + 5_000L
        )
        val city = classifier.evaluate(
            roadName = "Oak St",
            roadUseTags = listOf("LocalStreet"),
            speedLimitMph = 30,
            speedMph = 25.0,
            nowMs = t0 + 8_000L
        )
        assertEquals(DrivingEnvironmentMode.CITY, city.mode)
        assertEquals(2.5, city.recommendedLookaheadMiles, 0.01)
    }

    @Test
    fun `6 - Behind and passed road alerts are filtered while Rear R8 Ka and Laser voice stay active`() {
        // Vehicle heading North (0 deg) at (34.0500, -118.2500)
        val carPoint = LatLngPoint(34.0500, -118.2500)
        val headingNorth = 0.0

        val alertAhead = RoadAlert(
            id = "police_ahead",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police ahead",
            lat = 34.0560, // ~667 m north (ahead)
            lng = -118.2500,
            timestampSec = 1000L
        )
        val alertBehind = RoadAlert(
            id = "police_behind",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police behind",
            lat = 34.0440, // ~667 m south (behind)
            lng = -118.2500,
            timestampSec = 1000L
        )

        val route = listOf(
            LatLngPoint(34.0400, -118.2500),
            LatLngPoint(34.0500, -118.2500),
            LatLngPoint(34.0600, -118.2500)
        )
        val filtered = AheadFilter.filterAheadPoints(
            carPoint = carPoint,
            bearingDeg = headingNorth,
            speedMps = 25.0,
            routePoints = route,
            rawAlerts = listOf(alertAhead, alertBehind)
        )
        assertEquals(1, filtered.alerts.size)
        assertEquals("police_ahead", filtered.alerts.first().id)

        // Heatmap upcoming threat clusters exclude clusters behind heading
        val clusterAhead = HeatMapCluster(
            id = "c_ahead",
            centerLat = 34.0550,
            centerLng = -118.2500,
            roadName = "I-5",
            encounterCount = 5,
            threatScore = 9.0,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.7,
            dominantTags = emptyList(),
            peakHoursSummary = "Evening",
            latestAiExplanation = "Frequent Ka trap",
            encounters = emptyList()
        )
        val clusterBehind = HeatMapCluster(
            id = "c_behind",
            centerLat = 34.0450,
            centerLng = -118.2500,
            roadName = "I-5",
            encounterCount = 5,
            threatScore = 9.0,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.7,
            dominantTags = emptyList(),
            peakHoursSummary = "Evening",
            latestAiExplanation = "Frequent Ka trap",
            encounters = emptyList()
        )
        val upcoming = HeatmapClusterEngine.findUpcomingThreatClusters(
            carLocation = carPoint,
            routePoints = emptyList(),
            clusters = listOf(clusterAhead, clusterBehind),
            lookaheadMiles = 2.0,
            bearingDeg = headingNorth
        )
        assertEquals(1, upcoming.size)
        assertEquals("c_ahead", upcoming.first().first.id)

        // PassedAlertTracker latches an alert once passed/receding
        val tracker = PassedAlertTracker()
        assertFalse(tracker.updateAndCheckPassed("trap_1", distanceMeters = 300.0, isAhead = true, nowMs = 1_000L))
        assertFalse(tracker.updateAndCheckPassed("trap_1", distanceMeters = 45.0, isAhead = true, nowMs = 2_000L))
        assertTrue(tracker.updateAndCheckPassed("trap_1", distanceMeters = 80.0, isAhead = true, nowMs = 3_000L))
        assertTrue(tracker.isMarkedPassed("trap_1", nowMs = 4_000L))

        // Uniden R8 Rear Ka & Laser stay voiced; Rear K & X are suppressed
        val rearKa = UnidenAlert(id = "r_ka", band = RadarBand.KA, frequencyGhz = 34.702, signalBars = 5, direction = RadarDirection.REAR, isMuted = false)
        val rearLaser = UnidenAlert(id = "r_las", band = RadarBand.LASER, frequencyGhz = null, signalBars = 8, direction = RadarDirection.REAR, isMuted = false)
        val rearK = UnidenAlert(id = "r_k", band = RadarBand.K, frequencyGhz = 24.150, signalBars = 4, direction = RadarDirection.REAR, isMuted = false)
        val rearX = UnidenAlert(id = "r_x", band = RadarBand.X, frequencyGhz = 10.525, signalBars = 3, direction = RadarDirection.REAR, isMuted = false)
        assertFalse(VoiceAlertPolicy.shouldSuppressRearRadarVoice(rearKa))
        assertFalse(VoiceAlertPolicy.shouldSuppressRearRadarVoice(rearLaser))
        assertTrue(VoiceAlertPolicy.shouldSuppressRearRadarVoice(rearK))
        assertTrue(VoiceAlertPolicy.shouldSuppressRearRadarVoice(rearX))
    }

    @Test
    fun `7 - Voice speed threshold suppresses at or below speed limit plus margin with 30 mph default`() {
        val defaultSettings = RadarHudSettings() // enabled = true, margin = +3%
        assertEquals(3, defaultSettings.speedThresholdMarginPercent)
        assertTrue(defaultSettings.speedThresholdSuppressionEnabled)

        // Unknown speed limit defaults to 30 mph + 3% = 30.9 mph
        assertEquals(30.9, VoiceAlertPolicy.effectiveVoiceThresholdMph(null, 3), 0.01)
        assertTrue(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(30.5, null, defaultSettings))
        assertFalse(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(32.0, null, defaultSettings))

        // Known 65 mph speed limit + 3% = 66.95 mph
        assertEquals(66.95, VoiceAlertPolicy.effectiveVoiceThresholdMph(65, 3), 0.01)
        assertTrue(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(66.5, 65, defaultSettings))
        assertFalse(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(68.0, 65, defaultSettings))

        // Negative margin (-10% on 60 mph = 54.0 mph) allows adjustment below speed limit
        val belowSettings = defaultSettings.copy(speedThresholdMarginPercent = -10)
        assertEquals(54.0, VoiceAlertPolicy.effectiveVoiceThresholdMph(60, -10), 0.01)
        assertTrue(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(53.0, 60, belowSettings))
        assertFalse(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(56.0, 60, belowSettings))

        // Disabled toggle never suppresses
        val disabled = defaultSettings.copy(speedThresholdSuppressionEnabled = false)
        assertFalse(VoiceAlertPolicy.shouldSuppressVoiceForSpeed(10.0, 65, disabled))
    }

    @Test
    fun `8 & 9 - Tap-to-mute and all mute paths enforce a 30-second maximum cap`() {
        val t0 = 2_000_000L

        // Instant Mute clamps >30s down to 30s
        val instantDeadline = RadarAppState.activateInstantMute(durationMs = 90_000L, nowMs = t0)
        assertEquals(t0 + 30_000L, instantDeadline)
        assertEquals(30, RadarAppState.remainingInstantMuteSeconds(t0))
        assertFalse(RadarAppState.isInstantMuteActive(t0 + 30_000L))

        // Auto-mute hold clamps >30s down to 30s and auto-expires
        val autoDeadline = RadarAppState.startAutoMuteHold(durationMs = 120_000L, nowMs = t0)
        assertEquals(t0 + 30_000L, autoDeadline)
        assertTrue(RadarAppState.isAutoMuteHoldActive(t0 + 29_000L))
        assertFalse(RadarAppState.isAutoMuteHoldActive(t0 + 30_000L))

        // Manual R8 mute auto-expires at 30s
        RadarAppState.sendR8Mute(nowMs = t0)
        assertTrue(RadarAppState.isManualMuteActive(t0 + 15_000L))
        assertEquals(15, RadarAppState.remainingManualMuteSeconds(t0 + 15_000L))
        assertFalse(RadarAppState.isManualMuteActive(t0 + 30_000L))
        assertFalse(RadarAppState.r8Muted.value)

        // Tap-to-mute on a specific road alert mutes it for max 30s and reflects in TopRightAlertHudView
        val alertDeadline = RadarAppState.muteAlertOnTap(
            alertId = "sabre_123",
            isRadar = false,
            durationMs = 60_000L,
            nowMs = t0
        )
        assertEquals(t0 + 30_000L, alertDeadline)
        assertTrue(RadarAppState.isAlertMuted("sabre_123", t0 + 10_000L))
        assertEquals(20, RadarAppState.remainingAlertMuteSeconds("sabre_123", t0 + 10_000L))
        assertFalse(RadarAppState.isAlertMuted("sabre_123", t0 + 30_000L))

        val alertView = TopRightAlertHudView(context)
        val banner = ThreatBanner(
            id = "sabre_123",
            title = "Police Ahead",
            subtitle = "0.5 mi on I-5",
            isCritical = false,
            isRadar = false
        )
        alertView.updateBanner(banner, isNight = true, mutedRemainingSeconds = 0)
        assertEquals("TAP TO MUTE", alertView.muteHintText)
        alertView.updateBanner(banner, isNight = true, mutedRemainingSeconds = 24)
        assertEquals("MUTED 24s", alertView.muteHintText)
    }

    @Test
    fun `10 - TTS KA pronunciation splits K, 120ms pause, then A so it is never spoken as car`() {
        val chunksKa = AlertAudioManager.buildSpeechChunksForKaPronunciation("KA band ahead")
        assertEquals(
            listOf(
                AlertAudioManager.Companion.TtsSpeechChunk.Speak("K"),
                AlertAudioManager.Companion.TtsSpeechChunk.Pause(AlertAudioManager.KA_LETTER_PAUSE_MS),
                AlertAudioManager.Companion.TtsSpeechChunk.Speak("A band ahead")
            ),
            chunksKa
        )

        val chunksSpaced = AlertAudioManager.buildSpeechChunksForKaPronunciation("K A, 34.7, ahead")
        assertEquals(
            listOf(
                AlertAudioManager.Companion.TtsSpeechChunk.Speak("K"),
                AlertAudioManager.Companion.TtsSpeechChunk.Pause(AlertAudioManager.KA_LETTER_PAUSE_MS),
                AlertAudioManager.Companion.TtsSpeechChunk.Speak("A, 34.7, ahead")
            ),
            chunksSpaced
        )

        val chunksHyphen = AlertAudioManager.buildSpeechChunksForKaPronunciation("Alert K-A 35.5 behind")
        assertEquals(
            listOf(
                AlertAudioManager.Companion.TtsSpeechChunk.Speak("Alert K"),
                AlertAudioManager.Companion.TtsSpeechChunk.Pause(AlertAudioManager.KA_LETTER_PAUSE_MS),
                AlertAudioManager.Companion.TtsSpeechChunk.Speak("A 35.5 behind")
            ),
            chunksHyphen
        )

        // Words like "park" or "karate" must NOT be falsely split
        val nonKa = AlertAudioManager.buildSpeechChunksForKaPronunciation("Laser alert near Park Ave")
        assertEquals(
            listOf(AlertAudioManager.Companion.TtsSpeechChunk.Speak("Laser alert near Park Ave")),
            nonKa
        )
    }
}
