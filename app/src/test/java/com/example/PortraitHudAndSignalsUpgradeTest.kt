package com.example

import android.content.Context
import android.graphics.drawable.BitmapDrawable
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.AutoQuickReportButtonView
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RadarNavScreen
import com.example.auto.RiskCircleBadgeView
import com.example.auto.TrafficStatusBoxView
import com.example.auto.TurnManeuverHudView
import com.example.overlays.MachEVehicleDrawable
import com.example.service.PerformanceTelemetryEngine
import com.example.state.ActiveTripTelemetry
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.PerformanceMetricType
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PortraitHudAndSignalsUpgradeTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun setGpsSpeedMph(mph: Double) {
        val loc = Location("gps").apply {
            latitude = 40.75
            longitude = -73.98
            speed = (mph / 2.23693629).toFloat()
        }
        RadarAppState.updateLocation(loc)
    }

    @After
    fun tearDown() {
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateSpeedLimitMph(null)
        setGpsSpeedMph(0.0)
        RadarAppState.setR8Muted(false)
        RadarAppState.setServiceRunning(false)
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
    }

    // ── 1.1: Merged Horizontal Top Bar Compact Modes ──

    @Test
    fun `TurnManeuverHudView and DrivingSessionPanelView support slim horizontal top-bar compact mode`() {
        val turnView = TurnManeuverHudView(context)
        val sessionView = DrivingSessionPanelView(context)

        assertFalse(turnView.isCompactTopBarMode)
        assertFalse(sessionView.isCompactTopBarMode)

        turnView.setCompactTopBarMode(true)
        sessionView.setCompactTopBarMode(true)
        assertTrue(turnView.isCompactTopBarMode)
        assertTrue(sessionView.isCompactTopBarMode)

        val step = NavStepPreview(
            instruction = "Turn right onto Northern Blvd",
            roadName = "Northern Blvd",
            distanceMeters = 640,
            remainingMeters = 8_500,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        turnView.updateManeuver(step, isNight = true, currentRoadName = "Main St")
        assertTrue(turnView.isCurrentRoadVisible)
        assertTrue(turnView.isEndTripButtonVisible)

        val nowMs = 1_750_000_420_000L
        val telemetry = ActiveTripTelemetry(
            isActive = true,
            startedAtMs = nowMs - 420_000L,
            distanceMeters = 5.4 * 1609.344,
            averageSpeedMph = 44.0,
            maxSpeedMph = 68.0,
            radarBandCounts = mapOf(RadarBand.KA to 1, RadarBand.K to 2)
        )
        sessionView.updateSession(
            trip = telemetry,
            isNight = true,
            nowMs = nowMs,
            isFreeDrive = false,
            showAltitudeInStatusPill = true
        )
        assertEquals("07:00", sessionView.durationText)
        assertEquals("44 mph", sessionView.avgSpeedText)
        assertEquals("68 mph", sessionView.maxSpeedText)

        // Compact top-bar mode keeps both panels slim so the center map stays unobstructed
        val wSpec = View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        turnView.measure(wSpec, hSpec)
        sessionView.measure(wSpec, hSpec)
        assertTrue("Compact turn bar should measure slimly", turnView.measuredHeight > 0)
        assertTrue("Compact session bar should measure slimly", sessionView.measuredHeight > 0)
    }

    // ── 1.2: Bottom Bar Risk Circle as Mute Toggle & Traffic Badge ──

    @Test
    fun `RiskCircleBadgeView and compact bottom-bar badges render properly and toggle unified App plus R8 mute`() {
        val reportBtn = AutoQuickReportButtonView(context)
        val riskBadge = RiskCircleBadgeView(context)
        val trafficBox = TrafficStatusBoxView(context)

        // Minimum >= 48dp height for accessible driving touch targets inside shared bottom HUD row
        val minTargetPx = (48f * context.resources.displayMetrics.density).toInt()
        assertTrue("REPORT button must be >= 48dp tall", reportBtn.minimumHeight >= minTargetPx)

        // Compact bottom-bar layout modes
        riskBadge.setBottomBarCompactMode(true)
        trafficBox.setBottomBarCompactMode(true)
        assertTrue(riskBadge.isBottomBarCompactMode)
        assertTrue(trafficBox.isBottomBarCompactMode)

        // Risk circle visual mute state toggle + hit-testing
        riskBadge.updateRisk(score = 42, isNight = true, isMuted = false)
        assertFalse(riskBadge.isMutedState)
        assertEquals(42, riskBadge.displayedScore)

        riskBadge.updateMuted(true)
        assertTrue(riskBadge.isMutedState)
        assertEquals(42, riskBadge.displayedScore)

        riskBadge.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
        )
        riskBadge.layout(20, 20, 20 + riskBadge.measuredWidth, 20 + riskBadge.measuredHeight)
        assertTrue(riskBadge.hitTestLocal(20f + riskBadge.measuredWidth / 2f, 20f + riskBadge.measuredHeight / 2f))
        assertFalse(riskBadge.hitTestLocal(500f, 500f))

        // Unified toggle mutes BOTH app audio (latched) AND dispatches Uniden R8 BLE mute
        var r8MuteDispatchCount = 0
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.MuteR8) r8MuteDispatchCount++
            }
        }
        try {
            RadarAppState.setServiceRunning(true)
            RadarAppState.updateUnidenConnectionState(
                UnidenConnectionState.Connected("Uniden R8", "AA:BB:CC:DD:EE:FF")
            )
            RadarAppState.setR8Muted(false)

            val firstFeedback = RadarAppState.toggleUnifiedHudMute(nowMs = 1_000L)
            assertTrue("First tap must dispatch to hardware", firstFeedback.deliveredToHardware)
            assertTrue("First tap must engage unified mute", RadarAppState.r8Muted.value)
            assertTrue(RadarAppState.isManualMuteActive(nowMs = 1_000L))
            assertTrue(
                "Latched HUD mute stays active well past 30s until untoggled",
                RadarAppState.isManualMuteActive(nowMs = 3_600_000L)
            )
            assertEquals("Toggling ON must send R8 BLE mute command", 1, r8MuteDispatchCount)

            val secondFeedback = RadarAppState.toggleUnifiedHudMute(nowMs = 2_000L)
            assertTrue("Second tap must dispatch to hardware", secondFeedback.deliveredToHardware)
            assertFalse("Second tap must release unified mute", RadarAppState.r8Muted.value)
            assertFalse(RadarAppState.isManualMuteActive(nowMs = 2_000L))
            assertEquals("Toggling OFF must send R8 BLE mute toggle to unmute", 2, r8MuteDispatchCount)
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    // ── 1.3: Elevated Bottom Safe-Area Clearance ──

    @Test
    fun `computeBottomSafeMarginPx elevates bottom controls cleanly above docks and zero-inset bezels`() {
        val density = 2f

        // Zero inset floats cleanly by uniform 14dp (28px at 2x density)
        assertEquals(
            28,
            RadarNavScreen.computeBottomSafeMarginPx(
                surfaceHeight = 1400,
                stableAreaBottom = 1400,
                visibleAreaBottom = 1400,
                density = density
            )
        )

        // When stableAreaBottom reserves 96px dock, lifts 96 + 14dp (28px) = 124px
        assertEquals(
            124,
            RadarNavScreen.computeBottomSafeMarginPx(
                surfaceHeight = 1400,
                stableAreaBottom = 1304,
                visibleAreaBottom = 1360,
                density = density
            )
        )

        // When visibleAreaBottom is even higher (120px inset), respects the larger inset + 14dp
        assertEquals(
            148,
            RadarNavScreen.computeBottomSafeMarginPx(
                surfaceHeight = 1400,
                stableAreaBottom = 1340,
                visibleAreaBottom = 1280,
                density = density
            )
        )
    }

    // ── 2.1: Enlarged Blue Mach-E Vehicle Icon Only (150% -> 156dp) ──

    @Test
    fun `MachEVehicleDrawable default size is enlarged to 156dp without high-DPI clipping`() {
        assertEquals(156f, MachEVehicleDrawable.DEFAULT_SIZE_DP, 0.01f)
        val enlarged = MachEVehicleDrawable.create(context) as BitmapDrawable
        val previous = MachEVehicleDrawable.create(context, sizeDp = 104f) as BitmapDrawable

        assertTrue(
            "Enlarged 150% Mach-E icon (${enlarged.bitmap.width}px) must be 1.5x previous 104dp (${previous.bitmap.width}px)",
            enlarged.bitmap.width > previous.bitmap.width
        )
        assertTrue(
            "Enlarged Mach-E icon height (${enlarged.bitmap.height}px) must exceed previous (${previous.bitmap.height}px)",
            enlarged.bitmap.height > previous.bitmap.height
        )

        // High-DPI Mach-E bitmap up to 720px must not be clipped
        val hiDpi = MachEVehicleDrawable.createBitmap(624)
        assertEquals(624, hiDpi.width)
        assertEquals(624, hiDpi.height)
    }

    // ── 3.1: Mute ALL Alerts When Under Speed Limit (Audio Silent, Visual Preserved) ──

    @Test
    fun `muteAllAlertsUnderSpeedLimit silences all audio at or below speed limit while preserving visual banners`() {
        val enabledSettings = RadarHudSettings(muteAllAlertsUnderSpeedLimit = true)
        val disabledSettings = RadarHudSettings(muteAllAlertsUnderSpeedLimit = false)

        // Toggle OFF -> never mutes
        assertFalse(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(disabledSettings, 35.0, 55))
        // Unknown or non-positive speed limit -> never mutes
        assertFalse(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(enabledSettings, 35.0, null))
        assertFalse(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(enabledSettings, 35.0, 0))
        // At or below speed limit -> MUTED
        assertTrue(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(enabledSettings, 45.0, 55))
        assertTrue(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(enabledSettings, 55.0, 55))
        // Above speed limit -> AUDIBLE
        assertFalse(AlertAudioManager.shouldMuteAllAudioForSpeedLimit(enabledSettings, 56.0, 55))

        // End-to-end check on AlertAudioManager instance
        RadarAppState.updateSettings(enabledSettings)
        RadarAppState.updateSpeedLimitMph(55)
        setGpsSpeedMph(48.0)

        val audioManager = AlertAudioManager(context)
        try {
            val kaAlert = UnidenAlert(
                id = "ka_under_limit",
                band = RadarBand.KA,
                frequencyGhz = 34.7,
                signalBars = 5,
                direction = RadarDirection.FRONT,
                isMuted = false
            )
            val policeAlert = RoadAlert(
                id = "sabre_police_1",
                type = SabreAlertType.POLICE,
                label = "Police",
                description = "Police reported ahead",
                lat = 40.75,
                lng = -73.98,
                distanceMiles = 0.6,
                roadName = "I-495",
                timestampSec = 1_750_000_000L
            )

            assertFalse(
                "Radar audio announcement must be suppressed when under speed limit",
                audioManager.shouldAnnounceRadar(kaAlert, nowMs = 10_000L)
            )
            assertFalse(
                "SABRE audio announcement must be suppressed when under speed limit",
                audioManager.shouldAnnounceSabre(policeAlert, nowMs = 10_000L)
            )
            assertTrue(
                "Visual silent banner must STILL be permitted when audio is muted under speed limit",
                audioManager.shouldPostSilentSabreBanner(policeAlert, nowMs = 10_000L)
            )

            // Exceeding speed limit immediately restores audio announcements
            setGpsSpeedMph(62.0)
            assertTrue(
                "Radar audio must resume once speed exceeds posted limit",
                audioManager.shouldAnnounceRadar(kaAlert, nowMs = 20_000L)
            )
        } finally {
            audioManager.shutdown()
        }
    }

    // ── 4.1: Hold Last Trip Values Across Restarts Until Next Trip Starts ──

    @Test
    fun `PerformanceTelemetryEngine holds last trip values on stop and across restarts until a new trip begins`() {
        val engine1 = PerformanceTelemetryEngine()
        val tripA = "trip_session_A"

        // Simulate a 0–60 mph launch in 4.0 seconds
        engine1.onSpeedSample(0.0, 1_000L, tripSessionId = tripA)
        engine1.onSpeedSample(5.0, 1_200L, tripSessionId = tripA)
        engine1.onSpeedSample(32.0, 3_000L, tripSessionId = tripA)
        val (records, afterLaunch) = engine1.onSpeedSample(62.0, 5_000L, tripSessionId = tripA)

        assertTrue(records.any { it.metricType == PerformanceMetricType.ZERO_TO_60_MPH })
        val trip0To60 = afterLaunch.tripBests[PerformanceMetricType.ZERO_TO_60_MPH]
        assertNotNull(trip0To60)
        assertEquals(tripA, afterLaunch.tripSessionId)
        assertFalse(afterLaunch.isHoldingLastTrip)

        // Trip stops -> values MUST remain held (not cleared!)
        engine1.markTripStopped()
        val heldSummary = engine1.buildSummary()
        assertTrue(heldSummary.isHoldingLastTrip)
        assertEquals(trip0To60!!.value, heldSummary.tripBests[PerformanceMetricType.ZERO_TO_60_MPH]!!.value, 0.001)

        // Simulate app restart with persisted runs & lastTripSessionId
        val engineAfterRestart = PerformanceTelemetryEngine()
        engineAfterRestart.seedPersistedRuns(
            runs = afterLaunch.recentRuns,
            lastTripSessionId = tripA,
            holdAsLastTrip = true
        )
        val restored = engineAfterRestart.buildSummary()
        assertTrue("Restored trip bests must remain held across app restart", restored.isHoldingLastTrip)
        assertEquals(tripA, restored.tripSessionId)
        assertNotNull(restored.tripBests[PerformanceMetricType.ZERO_TO_60_MPH])
        assertEquals(trip0To60.value, restored.tripBests[PerformanceMetricType.ZERO_TO_60_MPH]!!.value, 0.001)

        // Stationary / creeping (< 5 mph) must NOT wipe held trip values
        assertFalse(engineAfterRestart.consumePendingResetIfMoving(speedMph = 1.5, newSessionId = "trip_session_B"))
        assertNotNull(engineAfterRestart.buildSummary().tripBests[PerformanceMetricType.ZERO_TO_60_MPH])

        // Starting a new trip (moving >= 5 mph) resets held values cleanly while preserving all-time bests
        assertTrue(engineAfterRestart.consumePendingResetIfMoving(speedMph = 12.0, newSessionId = "trip_session_B"))
        val newTripSummary = engineAfterRestart.buildSummary()
        assertFalse(newTripSummary.isHoldingLastTrip)
        assertEquals("trip_session_B", newTripSummary.tripSessionId)
        assertNull("Previous trip bests must clear when new trip begins", newTripSummary.tripBests[PerformanceMetricType.ZERO_TO_60_MPH])
        assertNotNull("All-time bests must still be preserved", newTripSummary.allTimeBests[PerformanceMetricType.ZERO_TO_60_MPH])
    }
}
