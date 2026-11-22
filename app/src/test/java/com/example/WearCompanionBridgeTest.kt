package com.example

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.example.phone.RadarHudViewModel
import com.example.phone.WatchCompanionCard
import com.example.service.ServiceNotificationHelper
import com.example.state.AppThemeMode
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.ui.theme.RadarHudTheme
import com.example.wear.PhoneWearListenerService
import com.example.wear.WearAlertSeverity
import com.example.wear.WearHudContract
import com.example.wear.WearHudSnapshot
import com.example.wear.WearNodeStatus
import com.example.wear.WearTelemetryBridge
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WearCompanionBridgeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        RadarAppState.updateWearNodeStatus(WearNodeStatus())
        RadarAppState.updateLatestWearSnapshot(WearHudSnapshot())
        RadarAppState.clearThreatBanner()
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.cancelInstantMute()
    }

    @After
    fun tearDown() {
        RadarAppState.clearThreatBanner()
        RadarAppState.updateNavStepPreview(null)
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.cancelInstantMute()
    }

    @Test
    fun `WearHudSnapshot JSON round-trip preserves speed, turn arrow, radar severity, and mute countdown`() {
        val radar = UnidenAlert(
            id = "ka_34700",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            signalBars = 7,
            maxBars = 8,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = 1_700_000_000_000L
        )
        val nav = NavStepPreview(
            instruction = "Turn right onto Main St",
            roadName = "Main St",
            distanceMeters = 320,
            remainingMeters = 5_000,
            remainingSeconds = 300,
            maneuverDirection = ManeuverDirection.RIGHT
        )

        val snapshot = WearHudContract.buildSnapshot(
            speedMph = 67.6,
            speedLimitMph = 55,
            navStep = nav,
            activeRadar = radar,
            activeBanner = null,
            imminentSabre = null,
            isMuted = false,
            muteRemainingSec = 0,
            serviceRunning = true,
            nowMs = 1_700_000_000_000L
        )

        assertEquals(68, snapshot.speedMph)
        assertEquals(55, snapshot.speedLimitMph)
        assertTrue(snapshot.isOverSpeedLimit)
        assertTrue(snapshot.isNavigating)
        assertEquals(ManeuverDirection.RIGHT.name, snapshot.maneuverDirection)
        assertEquals(WearAlertSeverity.CRITICAL_KA_LASER, snapshot.alertSeverity)
        assertTrue(snapshot.hasUnmutedActiveAlert)

        val decoded = WearHudSnapshot.fromJsonString(snapshot.toJsonString())
        assertNotNull(decoded)
        assertEquals(snapshot, decoded)
    }

    @Test
    fun `severity mapping distinguishes Ka-Laser critical, K-Police warning, and Camera-Hazard info`() {
        assertEquals(WearAlertSeverity.CRITICAL_KA_LASER, WearHudContract.severityForRadarBand(RadarBand.KA))
        assertEquals(WearAlertSeverity.CRITICAL_KA_LASER, WearHudContract.severityForRadarBand(RadarBand.LASER))
        assertEquals(WearAlertSeverity.WARNING_K_POLICE, WearHudContract.severityForRadarBand(RadarBand.K))
        assertEquals(WearAlertSeverity.WARNING_K_POLICE, WearHudContract.severityForRadarBand(RadarBand.MRCD))
        assertEquals(WearAlertSeverity.WARNING_K_POLICE, WearHudContract.severityForSabreType(SabreAlertType.POLICE))
        assertEquals(WearAlertSeverity.INFO_CAMERA_HAZARD, WearHudContract.severityForSabreType(SabreAlertType.CAMERA))
        assertEquals(WearAlertSeverity.INFO_CAMERA_HAZARD, WearHudContract.severityForSabreType(SabreAlertType.HAZARD))

        val sabreCamera = RoadAlert(
            id = "cam_1",
            type = SabreAlertType.CAMERA,
            label = "Red Light Camera",
            description = "Red light enforcement camera",
            lat = 37.4,
            lng = -122.1,
            timestampSec = 10L,
            distanceMiles = 0.4,
            roadName = "US-101"
        )
        val snap = WearHudContract.buildSnapshot(
            speedMph = 45.0,
            speedLimitMph = 50,
            navStep = null,
            activeRadar = null,
            activeBanner = null,
            imminentSabre = sabreCamera,
            isMuted = false,
            muteRemainingSec = 0,
            serviceRunning = true,
            nowMs = 10_000L
        )
        assertEquals(WearAlertSeverity.INFO_CAMERA_HAZARD, snap.alertSeverity)
        assertFalse(snap.isOverSpeedLimit)
    }

    @Test
    fun `WearTelemetryBridge throttles routine speed updates but dispatches alert onset and turn changes immediately`() {
        val base = WearHudSnapshot(
            speedMph = 60,
            isNavigating = true,
            maneuverDirection = ManeuverDirection.STRAIGHT.name,
            turnDistanceMeters = 500,
            turnRoadName = "I-280",
            serviceRunning = true,
            timestampMs = 1_000L
        )

        // Small speed change within 750ms throttle window should be deferred
        val minorSpeed = base.copy(speedMph = 61, timestampMs = 1_300L)
        val throttled = WearTelemetryBridge.decideSyncAction(base, minorSpeed, lastPushAtMs = 1_000L, nowMs = 1_300L)
        assertFalse(throttled.shouldPushDataItem)
        assertFalse(throttled.shouldSendUrgentPulse)

        // After 750ms throttle window, speed change pushes DataItem without urgent pulse
        val routineReady = WearTelemetryBridge.decideSyncAction(base, minorSpeed, lastPushAtMs = 1_000L, nowMs = 1_800L)
        assertTrue(routineReady.shouldPushDataItem)
        assertFalse(routineReady.shouldSendUrgentPulse)

        // Urgent Ka alert bypasses throttle immediately and sends MessageClient burst
        val kaAlert = base.copy(
            alertActive = true,
            alertId = "ka_now",
            alertSeverity = WearAlertSeverity.CRITICAL_KA_LASER,
            alertTitle = "KA FRONT",
            timestampMs = 1_100L
        )
        val urgent = WearTelemetryBridge.decideSyncAction(base, kaAlert, lastPushAtMs = 1_000L, nowMs = 1_100L)
        assertTrue(urgent.shouldPushDataItem)
        assertTrue(urgent.shouldSendUrgentPulse)

        // Maneuver direction change pushes immediately without alert pulse
        val turnChange = base.copy(maneuverDirection = ManeuverDirection.RIGHT.name, timestampMs = 1_150L)
        val maneuverDecision = WearTelemetryBridge.decideSyncAction(base, turnChange, lastPushAtMs = 1_000L, nowMs = 1_150L)
        assertTrue(maneuverDecision.shouldPushDataItem)
        assertFalse(maneuverDecision.shouldSendUrgentPulse)
    }

    @Test
    fun `bridged watch notification is suppressed while watch HUD app is foregrounded and armed when closed`() {
        val activeKa = WearHudSnapshot(
            alertActive = true,
            alertId = "ka_99",
            alertSeverity = WearAlertSeverity.CRITICAL_KA_LASER,
            alertTitle = "KA FRONT",
            isMuted = false
        )

        assertTrue(
            WearTelemetryBridge.shouldPostBridgedWatchNotification(
                bridgedAlertsEnabled = true,
                watchAppForeground = false,
                snapshot = activeKa
            )
        )
        assertFalse(
            WearTelemetryBridge.shouldPostBridgedWatchNotification(
                bridgedAlertsEnabled = true,
                watchAppForeground = true,
                snapshot = activeKa
            )
        )
        assertFalse(
            WearTelemetryBridge.shouldPostBridgedWatchNotification(
                bridgedAlertsEnabled = false,
                watchAppForeground = false,
                snapshot = activeKa
            )
        )
        assertFalse(
            WearTelemetryBridge.shouldPostBridgedWatchNotification(
                bridgedAlertsEnabled = true,
                watchAppForeground = false,
                snapshot = activeKa.copy(isMuted = true)
            )
        )
    }

    @Test
    fun `PhoneWearListenerService handles 30s mute command and watch foreground presence`() {
        val nowMs = 200_000L
        var bridgedCanceled = false

        val mutePayload = WearHudContract.buildMuteCommandPayload(alertId = "ka_watch_1", isRadar = true)
        PhoneWearListenerService.handleMuteCommandPayload(
            payload = mutePayload,
            nowMs = nowMs,
            onCancelBridgedAlert = { bridgedCanceled = true }
        )

        assertTrue(bridgedCanceled)
        assertTrue(RadarAppState.isAlertMuted("ka_watch_1", nowMs + 1_000L))
        assertEquals(30, RadarAppState.remainingAlertMuteSeconds("ka_watch_1", nowMs))

        PhoneWearListenerService.handleWatchPresencePayload(
            WearHudContract.buildWatchPresencePayload(isForeground = true)
        )
        assertTrue(RadarAppState.wearNodeStatus.value.watchAppForeground)
        assertTrue(RadarAppState.wearNodeStatus.value.watchAppInstalled)

        PhoneWearListenerService.handleWatchPresencePayload(
            WearHudContract.buildWatchPresencePayload(isForeground = false)
        )
        assertFalse(RadarAppState.wearNodeStatus.value.watchAppForeground)
    }

    @Test
    fun `ServiceNotificationHelper builds high-priority Wear-extended bridged alert with Mute 30s action`() {
        val helper = ServiceNotificationHelper(app)
        val snap = WearHudSnapshot(
            speedMph = 72,
            alertActive = true,
            alertId = "ka_bridge_7",
            alertIsRadar = true,
            alertSeverity = WearAlertSeverity.CRITICAL_KA_LASER,
            alertTitle = "KA FRONT",
            alertSubtitle = "34.700 GHz"
        )

        val notification = helper.buildWearBridgedAlertNotification(snap)
        assertEquals(NotificationCompat.CATEGORY_ALARM, notification.category)
        assertTrue((notification.actions?.size ?: 0) >= 1)
        assertTrue(notification.actions.any { it.title.toString().contains("Mute 30s", ignoreCase = true) })
    }

    @Test
    fun `WatchCompanionCard live circular preview supports Test Ka Flash, tap-to-mute 30s, Test Turn, and Ambient toggle`() {
        val viewModel = RadarHudViewModel(app)
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                WatchCompanionCard(viewModel = viewModel)
            }
        }
        composeRule.mainClock.advanceTimeBy(100L)

        composeRule.onNodeWithTag("watch_companion_card").assertIsDisplayed()
        composeRule.onNodeWithTag("watch_live_preview_circle").assertIsDisplayed()

        // Tap Test Ka Flash -> watch preview enters flashing takeover with Tap to Mute 30s
        composeRule.onNodeWithTag("watch_test_ka_button").performClick()
        composeRule.mainClock.advanceTimeBy(120L)
        composeRule.onNodeWithText("TAP TO MUTE 30s").assertIsDisplayed()

        // Tap flashing watch circle -> mutes alert for 30s
        composeRule.onNodeWithTag("watch_live_preview_circle").performClick()
        composeRule.mainClock.advanceTimeBy(120L)
        assertTrue(viewModel.latestWearSnapshot.value.isMuted)
        assertEquals(30, viewModel.latestWearSnapshot.value.muteRemainingSec)

        // Tap Test Turn -> preview displays next turn countdown
        composeRule.onNodeWithTag("watch_test_turn_button").performClick()
        composeRule.mainClock.advanceTimeBy(120L)
        assertTrue(viewModel.latestWearSnapshot.value.isNavigating)

        // Toggle Ambient OLED preview
        composeRule.onNodeWithTag("watch_ambient_preview_chip").performClick()
        composeRule.mainClock.advanceTimeBy(120L)
        composeRule.onNodeWithText("MUTED 30s").assertIsDisplayed()
    }
}
