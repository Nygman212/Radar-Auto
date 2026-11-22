package com.example.wear

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WearHudAppTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun tearDown() {
        WearHudRepository.resetForTesting()
    }

    @Test
    fun `WearHudUiState parses phone snapshot JSON, detects staleness after 60s, and formats turn distances`() {
        val rawJson = """
            {
              "speedMph": 71,
              "speedLimitMph": 65,
              "isNavigating": true,
              "maneuverDirection": "RIGHT",
              "turnDistanceMeters": 400,
              "turnRoadName": "Oak Ave",
              "alertActive": true,
              "alertId": "ka_42",
              "alertIsRadar": true,
              "alertSeverity": "CRITICAL_KA_LASER",
              "alertTitle": "KA FRONT",
              "alertSubtitle": "34.700 GHz",
              "signalBars": 6,
              "maxBars": 8,
              "isMuted": false,
              "muteRemainingSec": 0,
              "serviceRunning": true,
              "timestampMs": 100000
            }
        """.trimIndent()

        val parsed = WearHudUiState.fromJsonString(rawJson)
        assertNotNull(parsed)
        parsed!!
        assertEquals(71, parsed.speedMph)
        assertEquals(65, parsed.speedLimitMph)
        assertTrue(parsed.isOverSpeedLimit)
        assertTrue(parsed.isNavigating)
        assertEquals(WearTurnDirection.RIGHT, parsed.maneuverDirection)
        assertEquals(WearAlertSeverity.CRITICAL_KA_LASER, parsed.alertSeverity)
        assertTrue(parsed.hasUnmutedActiveAlert)

        assertFalse(parsed.isStale(nowMs = 150_000L))
        assertTrue(parsed.isStale(nowMs = 165_000L))

        assertEquals("Now", WearHudUiState.formatCountdownDistance(0))
        assertEquals("500 ft", WearHudUiState.formatCountdownDistance(152))
        assertEquals("0.5 mi", WearHudUiState.formatCountdownDistance(805))
    }

    @Test
    fun `WearHapticAndWakeController returns distinct non-empty vibration waveforms per alert severity`() {
        val ka = WearHapticAndWakeController.vibrationPatternFor(WearAlertSeverity.CRITICAL_KA_LASER)
        val k = WearHapticAndWakeController.vibrationPatternFor(WearAlertSeverity.WARNING_K_POLICE)
        val cam = WearHapticAndWakeController.vibrationPatternFor(WearAlertSeverity.INFO_CAMERA_HAZARD)
        val none = WearHapticAndWakeController.vibrationPatternFor(WearAlertSeverity.NONE)

        assertTrue(ka.size > k.size)
        assertTrue(k.size > cam.size)
        assertTrue(cam.isNotEmpty())
        assertTrue(none.isEmpty())
        assertNotEquals(ka.toList(), k.toList())
    }

    @Test
    fun `WearHudRepository optimistic 30s mute survives stale remote unmuted frames until expiry`() {
        val base = WearHudUiState(
            speedMph = 64,
            alertActive = true,
            alertId = "ka_live",
            alertSeverity = WearAlertSeverity.CRITICAL_KA_LASER,
            alertTitle = "KA FRONT",
            isMuted = false,
            timestampMs = 10_000L
        )
        WearHudRepository.updateFromRemote(base, nowMs = 10_000L)
        WearHudRepository.applyOptimisticMute30Seconds(nowMs = 10_000L)

        assertTrue(WearHudRepository.uiState.value.isMuted)
        assertEquals(30, WearHudRepository.uiState.value.muteRemainingSec)

        // Incoming unmuted frame 2 seconds later must remain locally muted while 30s window is active
        WearHudRepository.updateFromRemote(base.copy(timestampMs = 12_000L), nowMs = 12_000L)
        assertTrue(WearHudRepository.uiState.value.isMuted)
        assertEquals(28, WearHudRepository.uiState.value.muteRemainingSec)
    }

    @Test
    fun `WearHudContent renders active speed, next turn arrow, and clear status while cruising`() {
        val cruising = WearHudUiState(
            speedMph = 64,
            speedLimitMph = 65,
            isNavigating = true,
            maneuverDirection = WearTurnDirection.RIGHT,
            turnDistanceMeters = 152,
            turnRoadName = "Main St",
            serviceRunning = true,
            phoneConnected = true,
            timestampMs = 50_000L
        )

        composeRule.setContent {
            WearHudContent(
                state = cruising,
                isAmbient = false,
                onTapToMute30s = {},
                nowMs = 55_000L
            )
        }

        composeRule.onNodeWithTag("wear_active_hud").assertIsDisplayed()
        composeRule.onNodeWithTag("wear_turn_row").assertIsDisplayed()
        composeRule.onNodeWithText("500 ft").assertIsDisplayed()
        composeRule.onNodeWithText("64").assertIsDisplayed()
        composeRule.onNodeWithText("LIM 65").assertIsDisplayed()
        composeRule.onNodeWithText("CLEAR").assertIsDisplayed()
    }

    @Test
    fun `WearHudContent shows flashing Ka alert takeover and invokes tap-to-mute 30s callback`() {
        var muteTapped = false
        val alertState = WearHudUiState(
            speedMph = 74,
            alertActive = true,
            alertId = "ka_alert_1",
            alertIsRadar = true,
            alertSeverity = WearAlertSeverity.CRITICAL_KA_LASER,
            alertTitle = "KA FRONT",
            alertSubtitle = "34.700 GHz",
            signalBars = 7,
            maxBars = 8,
            isMuted = false,
            serviceRunning = true,
            phoneConnected = true,
            timestampMs = 60_000L
        )

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            WearHudContent(
                state = alertState,
                isAmbient = false,
                onTapToMute30s = { muteTapped = true },
                nowMs = 61_000L
            )
        }
        composeRule.mainClock.advanceTimeBy(100L)

        composeRule.onNodeWithTag("wear_flashing_alert_surface").assertIsDisplayed()
        composeRule.onNodeWithText("KA FRONT").assertIsDisplayed()
        composeRule.onNodeWithText("TAP TO MUTE 30s").assertIsDisplayed()

        composeRule.onNodeWithTag("wear_flashing_alert_surface").performClick()
        assertTrue(muteTapped)
    }

    @Test
    fun `WearHudContent renders OLED ambient mode and displays dashes when telemetry is stale`() {
        val staleState = WearHudUiState(
            speedMph = 58,
            speedLimitMph = 55,
            isNavigating = true,
            maneuverDirection = WearTurnDirection.LEFT,
            turnDistanceMeters = 300,
            serviceRunning = true,
            timestampMs = 10_000L
        )

        composeRule.setContent {
            WearHudContent(
                state = staleState,
                isAmbient = true,
                onTapToMute30s = {},
                nowMs = 90_000L // > 60s stale
            )
        }

        composeRule.onNodeWithTag("wear_ambient_hud").assertIsDisplayed()
        composeRule.onNodeWithText("--").assertIsDisplayed()
        composeRule.onNodeWithText("OLED DIM").assertIsDisplayed()
    }
}
