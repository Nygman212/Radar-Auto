package com.example

import com.example.auto.EtaDeltaColorBand
import com.example.auto.QuickRerouteDeltaFormatter
import com.example.auto.RadarCarAppService
import com.example.auto.ThinNavEtaDeadbandMinutes
import com.example.auto.ThinNavHudState
import com.example.auto.ThinNavMemory
import com.example.auto.ThinNavStateMachine
import com.example.phone.HELP_GUIDE_TOPICS
import com.example.phone.HeatmapSourceFilter
import com.example.phone.VOICE_COMMANDS_HELP_BULLETS
import com.example.phone.resolveEffectiveHeatmapSourceFilter
import com.example.phone.resolveVisibleHeatmapSourceFilters
import com.example.service.AdaptivePollingPolicy
import com.example.service.DrivingEnvironmentMode
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.state.ActiveCameraAlert
import com.example.state.ActiveNavigationState
import com.example.state.AlertRecapEvent
import com.example.state.AlertRecapKind
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.PollingTier
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.TripSummary
import com.example.state.VehicleIdentity
import com.example.theme.CockpitThemeSpec
import com.example.theme.CockpitThemeState
import com.example.voice.AlertRecapFormatter
import com.example.voice.VoiceCommandCoordinator
import com.example.voice.VoiceCommandParser
import com.example.voice.VoiceIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor

/**
 * Pure-JVM JUnit 4 verification suite for Step 122.11.21.12 Final
 * (Build 122 Stage 4 Verification & Pure-JVM Regression Gate).
 *
 * Strictly zero Robolectric and zero Android framework static-initializer dependencies
 * (`Overlay.<clinit>`, `android.graphics.Rect`, `android.net.Uri.parse`).
 */
class Step112112VerificationTest {

    private companion object {
        const val METERS_PER_MILE = 1609.344

        val SPOILER_TOKENS = listOf(
            "bandit",
            "channel 19",
            "smokey",
            "roger beep",
            "7-tap"
        )
    }

    private fun milesToMeters(miles: Double): Int =
        floor(miles * METERS_PER_MILE).toInt()

    private fun sampleDestination(
        placeId: String = "dest_white_plains",
        name: String = "White Plains Station"
    ): RouteDestination = RouteDestination(
        placeId = placeId,
        name = name,
        address = "11 Ferris Ave, White Plains, NY",
        lat = 41.0339,
        lng = -73.7745
    )

    private fun sampleActiveNav(
        distanceMiles: Double,
        stepIndex: Int = 0,
        roadName: String = "Main St",
        maneuverDirection: ManeuverDirection = ManeuverDirection.LEFT,
        maneuverLat: Double = 41.0310,
        maneuverLng: Double = -73.7720,
        isActive: Boolean = true
    ): ActiveNavigationState {
        val distanceMeters = milesToMeters(distanceMiles)
        val step = OpenRouteStep(
            instruction = "Turn left onto $roadName",
            roadName = roadName,
            maneuverLat = maneuverLat,
            maneuverLng = maneuverLng,
            distanceMeters = distanceMeters,
            durationSeconds = 90,
            maneuverDirection = maneuverDirection
        )
        return ActiveNavigationState(
            isActive = isActive,
            destination = sampleDestination(),
            steps = listOf(step),
            activeStepIndex = stepIndex,
            activeStep = step,
            remainingManeuverDistanceMeters = distanceMeters,
            destinationRemainingMeters = distanceMeters + 800,
            destinationRemainingSeconds = 240,
            currentRoad = "Post Rd"
        )
    }

    private fun sampleRoutePlan(
        totalDurationSeconds: Int,
        summary: String = "I-287 W"
    ): OpenRoutePlan = OpenRoutePlan(
        destination = sampleDestination(),
        points = listOf(
            LatLngPoint(41.0200, -73.7700),
            LatLngPoint(41.0339, -73.7745)
        ),
        steps = emptyList(),
        totalDistanceMeters = 12_000,
        totalDurationSeconds = totalDurationSeconds,
        routeSummary = summary
    )

    // =========================================================================
    // 1. City & Highway Wake Hysteresis + Out-of-Range Highway Lookahead Clamping
    // =========================================================================

    @Test
    fun cityAndHighwayWakeHysteresis_preventsBoundaryChatter() {
        // City wake = 0.50 mi, sleep = 0.65 mi (+0.15 mi hysteresis)
        val cityCruise = ThinNavStateMachine.evaluate(
            previous = ThinNavMemory(
                lastState = ThinNavHudState.COLLAPSED_THIN_PILL,
                activeStepSemanticKey = "step_city_1",
                lastThinNavEnabled = true
            ),
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 0.80),
            activeStepSemanticKey = "step_city_1",
            environmentMode = DrivingEnvironmentMode.CITY,
            nowElapsedMs = 10_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, cityCruise.state)
        assertFalse(cityCruise.renderFullTurnCard)
        assertEquals(0.50, cityCruise.wakeThresholdMiles, 1e-6)
        assertEquals(0.65, cityCruise.sleepThresholdMiles, 1e-6)

        val cityWakeAt050 = ThinNavStateMachine.evaluate(
            previous = cityCruise.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 0.50),
            activeStepSemanticKey = "step_city_1",
            environmentMode = DrivingEnvironmentMode.CITY,
            nowElapsedMs = 11_000L
        )
        assertEquals(ThinNavHudState.APPROACH_AWAKE, cityWakeAt050.state)
        assertTrue(cityWakeAt050.renderFullTurnCard)
        assertTrue(cityWakeAt050.nextMemory.isApproachLatched)

        val cityHoldAt064 = ThinNavStateMachine.evaluate(
            previous = cityWakeAt050.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 0.64),
            activeStepSemanticKey = "step_city_1",
            environmentMode = DrivingEnvironmentMode.CITY,
            nowElapsedMs = 12_000L
        )
        assertEquals(ThinNavHudState.APPROACH_AWAKE, cityHoldAt064.state)
        assertTrue(cityHoldAt064.renderFullTurnCard)
        assertTrue(cityHoldAt064.nextMemory.isApproachLatched)

        val cityCollapseAt066 = ThinNavStateMachine.evaluate(
            previous = cityHoldAt064.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 0.66),
            activeStepSemanticKey = "step_city_1",
            environmentMode = DrivingEnvironmentMode.CITY,
            nowElapsedMs = 13_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, cityCollapseAt066.state)
        assertFalse(cityCollapseAt066.renderFullTurnCard)
        assertFalse(cityCollapseAt066.nextMemory.isApproachLatched)

        // Remains collapsed inside (0.50, 0.65] once unlatched
        val cityStayCollapsedAt058 = ThinNavStateMachine.evaluate(
            previous = cityCollapseAt066.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 0.58),
            activeStepSemanticKey = "step_city_1",
            environmentMode = DrivingEnvironmentMode.CITY,
            nowElapsedMs = 14_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, cityStayCollapsedAt058.state)

        // Highway (1.75f): wake = 1.75 mi, sleep = 2.10 mi (+0.35 mi hysteresis)
        val hwyCruise = ThinNavStateMachine.evaluate(
            previous = ThinNavMemory(
                lastState = ThinNavHudState.COLLAPSED_THIN_PILL,
                activeStepSemanticKey = "step_hwy_1",
                lastThinNavEnabled = true
            ),
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 2.40),
            activeStepSemanticKey = "step_hwy_1",
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = 1.75f,
            nowElapsedMs = 20_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, hwyCruise.state)
        assertEquals(1.75, hwyCruise.wakeThresholdMiles, 1e-6)
        assertEquals(2.10, hwyCruise.sleepThresholdMiles, 1e-6)

        val hwyWakeAt175 = ThinNavStateMachine.evaluate(
            previous = hwyCruise.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.75),
            activeStepSemanticKey = "step_hwy_1",
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = 1.75f,
            nowElapsedMs = 21_000L
        )
        assertEquals(ThinNavHudState.APPROACH_AWAKE, hwyWakeAt175.state)
        assertTrue(hwyWakeAt175.renderFullTurnCard)

        val hwyHoldAt209 = ThinNavStateMachine.evaluate(
            previous = hwyWakeAt175.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 2.09),
            activeStepSemanticKey = "step_hwy_1",
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = 1.75f,
            nowElapsedMs = 22_000L
        )
        assertEquals(ThinNavHudState.APPROACH_AWAKE, hwyHoldAt209.state)
        assertTrue(hwyHoldAt209.renderFullTurnCard)

        val hwyCollapseAt211 = ThinNavStateMachine.evaluate(
            previous = hwyHoldAt209.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 2.11),
            activeStepSemanticKey = "step_hwy_1",
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = 1.75f,
            nowElapsedMs = 23_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, hwyCollapseAt211.state)
        assertFalse(hwyCollapseAt211.renderFullTurnCard)

        // Clamps out-of-range highway lookaheads to 1.50..2.00 mi
        val clampedLow = ThinNavStateMachine.resolveWakeAndSleepThresholdsMiles(
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = 0.75f
        )
        assertEquals(1.50, clampedLow.first, 1e-6)
        assertEquals(1.85, clampedLow.second, 1e-6)

        val clampedHigh = ThinNavStateMachine.resolveWakeAndSleepThresholdsMiles(
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = 4.25f
        )
        assertEquals(2.00, clampedHigh.first, 1e-6)
        assertEquals(2.35, clampedHigh.second, 1e-6)

        val clampedNaN = ThinNavStateMachine.resolveWakeAndSleepThresholdsMiles(
            environmentMode = DrivingEnvironmentMode.HIGHWAY,
            configuredHighwayWakeMiles = Float.NaN
        )
        assertEquals(1.50, clampedNaN.first, 1e-6)
        assertEquals(1.85, clampedNaN.second, 1e-6)
    }

    // =========================================================================
    // 2. Stationary Status-Badge 5.0 mph Gate, 0 ms Toggle & 5s Auto Leg Hold
    // =========================================================================

    @Test
    fun statusBadgeTap_gatedAt5Mph_toggles0Ms_andAutoLegHoldSurvives1HzAndAtomicRouteSwap() {
        // Speed gate: null above 5.0 mph or inactive/completed; !current at <= 5.0 mph
        assertNull(
            ThinNavStateMachine.resolveStatusBadgeToggleTarget(
                currentThinNavEnabled = false,
                navActive = true,
                tripCompleted = false,
                liveSpeedMph = 5.1
            )
        )
        assertNull(
            ThinNavStateMachine.resolveStatusBadgeToggleTarget(
                currentThinNavEnabled = false,
                navActive = false,
                tripCompleted = false,
                liveSpeedMph = 0.0
            )
        )
        assertNull(
            ThinNavStateMachine.resolveStatusBadgeToggleTarget(
                currentThinNavEnabled = true,
                navActive = true,
                tripCompleted = true,
                liveSpeedMph = 0.0
            )
        )
        assertEquals(
            true,
            ThinNavStateMachine.resolveStatusBadgeToggleTarget(
                currentThinNavEnabled = false,
                navActive = true,
                tripCompleted = false,
                liveSpeedMph = 5.0
            )
        )
        assertEquals(
            false,
            ThinNavStateMachine.resolveStatusBadgeToggleTarget(
                currentThinNavEnabled = true,
                navActive = true,
                tripCompleted = false,
                liveSpeedMph = 0.0
            )
        )

        // 0 ms false -> true toggle does NOT arm NEW_LEG_HOLD_5S when far from maneuver
        val offEval = ThinNavStateMachine.evaluate(
            previous = ThinNavMemory(),
            thinNavEnabled = false,
            navState = sampleActiveNav(distanceMiles = 1.40),
            activeStepSemanticKey = "step_1",
            nowElapsedMs = 5_000L
        )
        assertEquals(ThinNavHudState.OFF_FULL_CARD, offEval.state)
        assertFalse(offEval.nextMemory.lastThinNavEnabled)

        val toggledOnEval = ThinNavStateMachine.evaluate(
            previous = offEval.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.40),
            activeStepSemanticKey = "step_1",
            nowElapsedMs = 5_050L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, toggledOnEval.state)
        assertFalse(toggledOnEval.renderFullTurnCard)
        assertEquals(0L, toggledOnEval.nextMemory.newLegHoldUntilElapsedMs)

        // Route start when Thin Nav is already ON arms NEW_LEG_HOLD_5S (5,000 ms)
        val preRouteThinNavOnMemory = ThinNavMemory(
            lastState = ThinNavHudState.OFF_FULL_CARD,
            activeStepSemanticKey = null,
            lastThinNavEnabled = true,
            lastCorridorSwapGeneration = 1L
        )
        val routeStartHold = ThinNavStateMachine.evaluate(
            previous = preRouteThinNavOnMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.40, roadName = "Hamilton Ave"),
            corridorSwapGeneration = 1L,
            nowElapsedMs = 10_000L
        )
        assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, routeStartHold.state)
        assertTrue(routeStartHold.renderFullTurnCard)
        assertEquals(15_000L, routeStartHold.nextMemory.newLegHoldUntilElapsedMs)

        // Survives 1 Hz countdown ticks AND atomic multi-route upgrade swap without re-arming or dropping early
        val tick1Hz = ThinNavStateMachine.evaluate(
            previous = routeStartHold.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.35, roadName = "Hamilton Ave"),
            corridorSwapGeneration = 1L,
            nowElapsedMs = 11_000L
        )
        assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, tick1Hz.state)
        assertEquals(15_000L, tick1Hz.nextMemory.newLegHoldUntilElapsedMs)

        val atomicSwapTick = ThinNavStateMachine.evaluate(
            previous = tick1Hz.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.30, roadName = "Hamilton Ave Ext"),
            corridorSwapGeneration = 2L,
            isAtomicMultiRouteSwapTick = true,
            nowElapsedMs = 12_500L
        )
        assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, atomicSwapTick.state)
        assertEquals(15_000L, atomicSwapTick.nextMemory.newLegHoldUntilElapsedMs)

        val holdExpiredAt15000 = ThinNavStateMachine.evaluate(
            previous = atomicSwapTick.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.22, roadName = "Hamilton Ave Ext"),
            corridorSwapGeneration = 2L,
            nowElapsedMs = 15_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, holdExpiredAt15000.state)
        assertFalse(holdExpiredAt15000.renderFullTurnCard)
        assertEquals(0L, holdExpiredAt15000.nextMemory.newLegHoldUntilElapsedMs)

        // Manual Quick Reroute cycle arms NEW_LEG_HOLD_5S for 5,000 ms
        val manualCycleHold = ThinNavStateMachine.evaluate(
            previous = holdExpiredAt15000.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.20, roadName = "Hamilton Ave Ext"),
            corridorSwapGeneration = 2L,
            isManualQuickRerouteCycleTick = true,
            nowElapsedMs = 20_000L
        )
        assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, manualCycleHold.state)
        assertEquals(25_000L, manualCycleHold.nextMemory.newLegHoldUntilElapsedMs)

        val postManualCollapse = ThinNavStateMachine.evaluate(
            previous = manualCycleHold.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.10, roadName = "Hamilton Ave Ext"),
            corridorSwapGeneration = 2L,
            nowElapsedMs = 25_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, postManualCollapse.state)

        // Genuine corridorSwapGeneration / step advance outside wake threshold arms NEW_LEG_HOLD_5S
        val corridorAdvanceHold = ThinNavStateMachine.evaluate(
            previous = postManualCollapse.nextMemory,
            thinNavEnabled = true,
            navState = sampleActiveNav(distanceMiles = 1.10, roadName = "Bloomingdale Rd"),
            corridorSwapGeneration = 3L,
            isAtomicMultiRouteSwapTick = false,
            nowElapsedMs = 30_000L
        )
        assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, corridorAdvanceHold.state)
        assertTrue(corridorAdvanceHold.renderFullTurnCard)
        assertEquals(35_000L, corridorAdvanceHold.nextMemory.newLegHoldUntilElapsedMs)
    }

    // =========================================================================
    // 3. 0 ms Bypass on Setting Toggle, Inactive Nav, Arrival & End Trip
    // =========================================================================

    @Test
    fun zeroMsBypass_onEndTripArrivalAndSettingToggle() {
        val latchedMemory = ThinNavMemory(
            lastState = ThinNavHudState.APPROACH_AWAKE,
            activeStepSemanticKey = "LEFT|main street||410310,-737720",
            isApproachLatched = true,
            newLegHoldUntilElapsedMs = 99_000L,
            lastThinNavEnabled = true,
            lastCorridorSwapGeneration = 7L
        )
        val activeNav = sampleActiveNav(distanceMiles = 1.25)
        val sampleSummary = TripSummary(
            id = "trip_122",
            startedAtMs = 1_000L,
            endedAtMs = 601_000L,
            distanceMiles = 8.4,
            averageSpeedMph = 34.0,
            maxSpeedMph = 58.0,
            radarAlertsCount = 1,
            hazardAlertsCount = 0
        )

        val cases = listOf(
            ThinNavStateMachine.evaluate(
                previous = latchedMemory,
                thinNavEnabled = false,
                navState = activeNav,
                nowElapsedMs = 50_000L
            ),
            ThinNavStateMachine.evaluate(
                previous = latchedMemory,
                thinNavEnabled = true,
                navState = activeNav.copy(isActive = false),
                nowElapsedMs = 50_000L
            ),
            ThinNavStateMachine.evaluate(
                previous = latchedMemory,
                thinNavEnabled = true,
                navState = activeNav,
                completedTripSummary = sampleSummary,
                nowElapsedMs = 50_000L
            ),
            ThinNavStateMachine.evaluate(
                previous = latchedMemory,
                thinNavEnabled = true,
                navState = activeNav,
                tripCompleted = true,
                nowElapsedMs = 50_000L
            ),
            ThinNavStateMachine.evaluate(
                previous = latchedMemory,
                thinNavEnabled = true,
                navState = activeNav,
                endTripRequested = true,
                nowElapsedMs = 50_000L
            )
        )

        cases.forEach { eval ->
            assertEquals(ThinNavHudState.OFF_FULL_CARD, eval.state)
            assertTrue(eval.renderFullTurnCard)
            assertNull(eval.nextMemory.activeStepSemanticKey)
            assertFalse(eval.nextMemory.isApproachLatched)
            assertEquals(0L, eval.nextMemory.newLegHoldUntilElapsedMs)
        }
    }

    // =========================================================================
    // 4. High-Priority Alert Pause & Build 113 RF-Wins Camera Deduplication
    // =========================================================================

    @Test
    fun highPriorityAlertPause_expandsFullTurnCard_andHonorsBuild113DeduplicatedStream() {
        val cruiseMemory = ThinNavMemory(
            lastState = ThinNavHudState.COLLAPSED_THIN_PILL,
            activeStepSemanticKey = "step_cruise",
            lastThinNavEnabled = true
        )
        val cruiseNav = sampleActiveNav(distanceMiles = 1.50)
        val rlcCamera = TrafficCamera(
            id = "cam_rlc_1",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = 41.0320,
            lng = -73.7730,
            roadName = "Main St"
        )

        // 1. Live threat RF expands full turn card
        val rfPause = ThinNavStateMachine.evaluate(
            previous = cruiseMemory,
            thinNavEnabled = true,
            navState = cruiseNav,
            activeStepSemanticKey = "step_cruise",
            hasActiveHighPriorityRfAlert = true,
            nowElapsedMs = 10_000L
        )
        assertEquals(ThinNavHudState.PAUSED_HIGH_PRIORITY_ALERT, rfPause.state)
        assertTrue(rfPause.renderFullTurnCard)

        // 2. Unsuppressed static RLC expands full turn card
        val activeStaticRlc = ActiveCameraAlert(
            camera = rlcCamera,
            distanceMeters = 220,
            isSuppressedByLockout = false,
            suppressedByLiveMrcdRf = false
        )
        val staticCameraPause = ThinNavStateMachine.evaluate(
            previous = cruiseMemory,
            thinNavEnabled = true,
            navState = cruiseNav,
            activeStepSemanticKey = "step_cruise",
            activeCameraAlert = activeStaticRlc,
            nowElapsedMs = 11_000L
        )
        assertEquals(ThinNavHudState.PAUSED_HIGH_PRIORITY_ALERT, staticCameraPause.state)
        assertTrue(staticCameraPause.renderFullTurnCard)

        // 3. Seamless static RLC -> live MRCD RF handoff (suppressedByLiveMrcdRf = true + corroboratedRlcPillActive = true)
        val corroboratedHandoffCamera = activeStaticRlc.copy(suppressedByLiveMrcdRf = true)
        assertTrue(
            ThinNavStateMachine.isHighPriorityAlertActive(
                hasActiveHighPriorityRfAlert = false,
                corroboratedRlcPillActive = true,
                activeCameraAlert = corroboratedHandoffCamera
            )
        )
        val handoffPause = ThinNavStateMachine.evaluate(
            previous = staticCameraPause.nextMemory,
            thinNavEnabled = true,
            navState = cruiseNav,
            activeStepSemanticKey = "step_cruise",
            corroboratedRlcPillActive = true,
            activeCameraAlert = corroboratedHandoffCamera,
            nowElapsedMs = 12_000L
        )
        assertEquals(ThinNavHudState.PAUSED_HIGH_PRIORITY_ALERT, handoffPause.state)
        assertTrue(handoffPause.renderFullTurnCard)

        // 4. Deduplicated static camera after MRCD clear (suppressedByLiveMrcdRf = true alone) collapses cleanly
        val deduplicatedAfterMrcd = ThinNavStateMachine.evaluate(
            previous = handoffPause.nextMemory,
            thinNavEnabled = true,
            navState = cruiseNav,
            activeStepSemanticKey = "step_cruise",
            hasActiveHighPriorityRfAlert = false,
            corroboratedRlcPillActive = false,
            activeCameraAlert = corroboratedHandoffCamera,
            nowElapsedMs = 13_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, deduplicatedAfterMrcd.state)
        assertFalse(deduplicatedAfterMrcd.renderFullTurnCard)

        // 5. Locked-out or dismissed static camera alone stays COLLAPSED_THIN_PILL
        val lockedOutEval = ThinNavStateMachine.evaluate(
            previous = cruiseMemory,
            thinNavEnabled = true,
            navState = cruiseNav,
            activeStepSemanticKey = "step_cruise",
            activeCameraAlert = activeStaticRlc.copy(isSuppressedByLockout = true),
            nowElapsedMs = 14_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, lockedOutEval.state)
        assertFalse(lockedOutEval.renderFullTurnCard)

        val dismissedEval = ThinNavStateMachine.evaluate(
            previous = cruiseMemory,
            thinNavEnabled = true,
            navState = cruiseNav,
            activeStepSemanticKey = "step_cruise",
            activeCameraAlert = activeStaticRlc,
            staticCameraDismissed = true,
            nowElapsedMs = 15_000L
        )
        assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, dismissedEval.state)
        assertFalse(dismissedEval.renderFullTurnCard)
    }

    // =========================================================================
    // 5. Quick Reroute ETA Delta Formatter Across 2 | 3 | 5 Min Deadbands
    // =========================================================================

    @Test
    fun quickRerouteDelta_preTapAndCycle_appliesDeadbandChipsAndPreservesNeutralColor() {
        assertEquals(0xFF2EE59D.toInt(), QuickRerouteDeltaFormatter.FASTER_GREEN_ARGB)
        assertEquals(0xFFFFB74D.toInt(), QuickRerouteDeltaFormatter.SLOWER_AMBER_ARGB)

        // 2-minute deadband (120s)
        val faster2 = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = -120, deadbandMinutes = 2)
        assertEquals(EtaDeltaColorBand.FASTER_GREEN, faster2.colorBand)
        assertEquals("-2 min", faster2.label)
        assertEquals(0xFF2EE59D.toInt(), faster2.overrideTextColorArgb)

        val slower2 = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = 180, deadbandMinutes = 2)
        assertEquals(EtaDeltaColorBand.SLOWER_AMBER, slower2.colorBand)
        assertEquals("+3 min", slower2.label)
        assertEquals(0xFFFFB74D.toInt(), slower2.overrideTextColorArgb)

        val neutralZero = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = 15, deadbandMinutes = 2)
        assertEquals(EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND, neutralZero.colorBand)
        assertEquals("Same ETA", neutralZero.label)
        assertNull(neutralZero.overrideTextColorArgb)

        val neutralPlus1 = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = 65, deadbandMinutes = 3)
        assertEquals(EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND, neutralPlus1.colorBand)
        assertEquals("+1 min", neutralPlus1.label)
        assertNull(neutralPlus1.overrideTextColorArgb)

        val neutralMinus1 = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = -65, deadbandMinutes = 3)
        assertEquals(EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND, neutralMinus1.colorBand)
        assertEquals("-1 min", neutralMinus1.label)
        assertNull(neutralMinus1.overrideTextColorArgb)

        // +240s (+4 min) is SLOWER_AMBER under 3-min deadband, but NEUTRAL under 5-min deadband
        val plus4At3Min = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = 240, deadbandMinutes = 3)
        assertEquals(EtaDeltaColorBand.SLOWER_AMBER, plus4At3Min.colorBand)
        assertEquals("+4 min", plus4At3Min.label)
        assertEquals(0xFFFFB74D.toInt(), plus4At3Min.overrideTextColorArgb)

        val plus4At5Min = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = 240, deadbandMinutes = 5)
        assertEquals(EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND, plus4At5Min.colorBand)
        assertEquals("+4 min", plus4At5Min.label)
        assertNull(plus4At5Min.overrideTextColorArgb)

        val minus5At5Min = QuickRerouteDeltaFormatter.formatDelta(signedDeltaSeconds = -300, deadbandMinutes = 5)
        assertEquals(EtaDeltaColorBand.FASTER_GREEN, minus5At5Min.colorBand)
        assertEquals("-5 min", minus5At5Min.label)
        assertEquals(0xFF2EE59D.toInt(), minus5At5Min.overrideTextColorArgb)

        // Pre-tap evaluateNextCandidateDelta & post-tap evaluateCycleDelta across route alternatives
        val alternatives = listOf(
            sampleRoutePlan(totalDurationSeconds = 1_200, summary = "Route A"),
            sampleRoutePlan(totalDurationSeconds = 960, summary = "Route B (-4m)"),
            sampleRoutePlan(totalDurationSeconds = 1_440, summary = "Route C (+4m)")
        )

        val preTapFaster = QuickRerouteDeltaFormatter.evaluateNextCandidateDelta(
            alternatives = alternatives,
            activeIndex = 0,
            deadbandMinutes = 3
        )
        assertNotNull(preTapFaster)
        assertEquals(EtaDeltaColorBand.FASTER_GREEN, preTapFaster!!.colorBand)
        assertEquals("-4 min", preTapFaster.label)
        assertEquals(0xFF2EE59D.toInt(), preTapFaster.overrideTextColorArgb)

        // Eligibility filter skips index 1 and evaluates index 2 (+240s -> neutral under 5m deadband)
        val preTapFiltered = QuickRerouteDeltaFormatter.evaluateNextCandidateDelta(
            alternatives = alternatives,
            activeIndex = 0,
            deadbandMinutes = 5,
            isCandidateEligible = { idx, _ -> idx != 1 }
        )
        assertNotNull(preTapFiltered)
        assertEquals(EtaDeltaColorBand.NEUTRAL_WITHIN_DEADBAND, preTapFiltered!!.colorBand)
        assertEquals("+4 min", preTapFiltered.label)
        assertNull(preTapFiltered.overrideTextColorArgb)

        val cycleToSlower = QuickRerouteDeltaFormatter.evaluateCycleDelta(
            alternatives = alternatives,
            previousActiveIndex = 0,
            selectedIndex = 2,
            deadbandMinutes = 3
        )
        assertNotNull(cycleToSlower)
        assertEquals(EtaDeltaColorBand.SLOWER_AMBER, cycleToSlower!!.colorBand)
        assertEquals("+4 min", cycleToSlower.label)
        assertEquals(0xFFFFB74D.toInt(), cycleToSlower.overrideTextColorArgb)

        assertNull(
            QuickRerouteDeltaFormatter.evaluateCycleDelta(
                alternatives = alternatives,
                previousActiveIndex = 1,
                selectedIndex = 1,
                deadbandMinutes = 3
            )
        )
    }

    // =========================================================================
    // 6. DriverModeSilo Preservation of Thin Nav & Deadband Across Mode Switches
    // =========================================================================

    @Test
    fun driverModeSilo_preservesThinNavAndDeadbandAcrossModeSwitches() {
        // Discrete deadband sanitization (2 | 3 | 5)
        assertEquals(2, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(-5))
        assertEquals(2, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(1))
        assertEquals(2, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(2))
        assertEquals(3, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(3))
        assertEquals(3, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(4))
        assertEquals(5, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(5))
        assertEquals(5, RadarHudSettings.sanitizeThinNavEtaDeadbandMinutes(12))
        assertEquals(ThinNavEtaDeadbandMinutes.TWO, ThinNavEtaDeadbandMinutes.fromMinutes(2))
        assertEquals(ThinNavEtaDeadbandMinutes.THREE, ThinNavEtaDeadbandMinutes.fromMinutes(4))
        assertEquals(ThinNavEtaDeadbandMinutes.FIVE, ThinNavEtaDeadbandMinutes.fromMinutes(9))

        // 1. recordSettingsEdit & applyModeSwitch ENTHUSIAST <-> STANDARD
        val initialState = DriverModeProfilesState(activeMode = DriverMode.ENTHUSIAST)
        val editedEnthusiast = RadarHudSettings(
            thinNavEnabled = true,
            thinNavEtaDeadbandMinutes = 5
        )
        val afterEdit = DriverModeSilo.recordSettingsEdit(
            currentState = initialState,
            updatedSettings = editedEnthusiast
        )
        assertTrue(afterEdit.enthusiastProfile.thinNavEnabled)
        assertTrue(afterEdit.standardProfile.thinNavEnabled)
        assertEquals(5, afterEdit.enthusiastProfile.thinNavEtaDeadbandMinutes)
        assertEquals(5, afterEdit.standardProfile.thinNavEtaDeadbandMinutes)

        val (switchedToStandard, standardSettings) = DriverModeSilo.applyModeSwitch(
            currentState = afterEdit,
            currentLiveSettings = afterEdit.unifiedSettings,
            targetMode = DriverMode.STANDARD
        )
        assertEquals(DriverMode.STANDARD, switchedToStandard.activeMode)
        assertTrue(standardSettings.thinNavEnabled)
        assertEquals(5, standardSettings.thinNavEtaDeadbandMinutes)

        // Edit deadband to 2 min in STANDARD and switch back to ENTHUSIAST
        val editedInStandard = DriverModeSilo.recordSettingsEdit(
            currentState = switchedToStandard,
            updatedSettings = standardSettings.copy(thinNavEtaDeadbandMinutes = 1) // clamps to 2
        )
        val (switchedBackToEnthusiast, enthusiastSettings) = DriverModeSilo.applyModeSwitch(
            currentState = editedInStandard,
            currentLiveSettings = editedInStandard.unifiedSettings,
            targetMode = DriverMode.ENTHUSIAST
        )
        assertEquals(DriverMode.ENTHUSIAST, switchedBackToEnthusiast.activeMode)
        assertTrue(enthusiastSettings.thinNavEnabled)
        assertEquals(2, enthusiastSettings.thinNavEtaDeadbandMinutes)

        // 2. mergeProfileOntoGlobalState preserves global Thin Nav & clamped deadband
        val merged = DriverModeSilo.mergeProfileOntoGlobalState(
            profileSnapshot = RadarHudSettings(thinNavEnabled = false, thinNavEtaDeadbandMinutes = 3),
            currentGlobal = RadarHudSettings(thinNavEnabled = true, thinNavEtaDeadbandMinutes = 9)
        )
        assertTrue(merged.thinNavEnabled)
        assertEquals(5, merged.thinNavEtaDeadbandMinutes)

        // 3. migrateToUnifiedSettings preserves Enthusiast customizations when migrating from STANDARD defaults
        val migrated = DriverModeSilo.migrateToUnifiedSettings(
            activeMode = DriverMode.STANDARD,
            liveSettings = RadarHudSettings(thinNavEnabled = false, thinNavEtaDeadbandMinutes = 3),
            enthusiastProfile = RadarHudSettings(thinNavEnabled = true, thinNavEtaDeadbandMinutes = 5)
        )
        assertTrue(migrated.thinNavEnabled)
        assertEquals(5, migrated.thinNavEtaDeadbandMinutes)
    }

    // =========================================================================
    // 7. 5-Minute Alert Recap (< 8 s) Deduplication & Spoiler-Free Voice Help
    // =========================================================================

    @Test
    fun alertRecap_deduplicatesLast3Within5MinUnder8Seconds_andSpoilerFreeVoiceHelp() {
        val nowMs = 1_000_000L

        // Verify RadarAppState 5-min recap ring retains passed camera within 300_000L ms & drops > 5 min
        try {
            RadarAppState.clearAlertRecapEvents()
            RadarAppState.recordAlertRecapEvent(
                AlertRecapEvent(
                    id = "cam_expired_6m",
                    kind = AlertRecapKind.TRAFFIC_CAMERA,
                    cameraType = TrafficCameraType.SPEED_CAMERA,
                    roadName = "Old Post Rd",
                    timestampMs = nowMs - 360_000L
                )
            )
            RadarAppState.recordAlertRecapEvent(
                AlertRecapEvent(
                    id = "cam_passed_4m",
                    kind = AlertRecapKind.TRAFFIC_CAMERA,
                    cameraType = TrafficCameraType.SPEED_CAMERA,
                    roadName = "Central Park Ave",
                    timestampMs = nowMs - 240_000L
                )
            )
            val ringSnapshot = RadarAppState.snapshotRecentAlertRecapEvents(nowMs)
            assertEquals(listOf("cam_passed_4m"), ringSnapshot.map { it.id })
        } finally {
            RadarAppState.clearAlertRecapEvents()
        }

        // Build mixed event stream testing:
        // - > 5 min drop (nowMs - 300_001L)
        // - passed camera retained within 300_000L (nowMs - 295_000L)
        // - corroborated MRCD + RLC merge into single item
        // - ±15 MHz same-band Ka deduplication (34,710 & 34,722 MHz = 12 MHz apart -> 1 item)
        // - distinct Ka band > 15 MHz (35,500 MHz) & Waze Police
        // - cap at 3 newest distinct items, phonetic "K A", <= 22 words, <= 140 chars
        val events = listOf(
            AlertRecapEvent(
                id = "expired_laser",
                kind = AlertRecapKind.RADAR_BOGEY,
                band = RadarBand.LASER,
                roadName = "Hutchinson River Pkwy",
                timestampMs = nowMs - 300_001L
            ),
            AlertRecapEvent(
                id = "passed_speed_cam_within_5m",
                kind = AlertRecapKind.TRAFFIC_CAMERA,
                cameraType = TrafficCameraType.SPEED_CAMERA,
                roadName = "Central Park Avenue Northbound",
                timestampMs = nowMs - 295_000L
            ),
            AlertRecapEvent(
                id = "waze_police_older",
                kind = AlertRecapKind.WAZE_POLICE,
                roadName = "Interstate 287 Westbound",
                timestampMs = nowMs - 200_000L
            ),
            AlertRecapEvent(
                id = "rlc_static_main",
                kind = AlertRecapKind.TRAFFIC_CAMERA,
                cameraType = TrafficCameraType.RED_LIGHT_CAMERA,
                roadName = "Main St",
                timestampMs = nowMs - 125_000L
            ),
            AlertRecapEvent(
                id = "mrcd_raw_main",
                kind = AlertRecapKind.RADAR_BOGEY,
                band = RadarBand.MRCD,
                frequencyMhz = 24_100,
                roadName = "Main Street",
                timestampMs = nowMs - 120_000L
            ),
            AlertRecapEvent(
                id = "ka_bogey_older_12mhz",
                kind = AlertRecapKind.RADAR_BOGEY,
                band = RadarBand.KA,
                frequencyMhz = 34_710,
                roadName = "Tarrytown Road",
                timestampMs = nowMs - 65_000L
            ),
            AlertRecapEvent(
                id = "ka_bogey_newer_12mhz",
                kind = AlertRecapKind.RADAR_BOGEY,
                band = RadarBand.KA,
                frequencyMhz = 34_722,
                roadName = "Tarrytown Road",
                timestampMs = nowMs - 55_000L
            ),
            AlertRecapEvent(
                id = "ka_bogey_355",
                kind = AlertRecapKind.RADAR_BOGEY,
                band = RadarBand.KA,
                frequencyMhz = 35_500,
                roadName = "Sprain Brook Parkway",
                timestampMs = nowMs - 15_000L
            )
        )

        val recap = AlertRecapFormatter.buildRecap(events = events, nowMs = nowMs)
        assertTrue("Expected phonetic 'K A' spacing in: $recap", recap.contains("K A 35.5"))
        assertTrue("Expected second distinct Ka bogey in: $recap", recap.contains("K A 34.7"))
        assertTrue("Expected merged MRCD red light camera in: $recap", recap.contains("MRCD red light camera"))
        assertFalse("Must not leak unspaced 'Ka ' token in: $recap", Regex("\\bKa\\b").containsMatchIn(recap))
        // Capped at 3 newest items -> older Waze police, passed speed cam, and expired laser omitted
        assertFalse(recap.contains("Waze police", ignoreCase = true))
        assertFalse(recap.contains("Speed camera", ignoreCase = true))
        assertFalse(recap.contains("Laser", ignoreCase = true))
        assertTrue(
            "Word count ${AlertRecapFormatter.countWords(recap)} exceeds 22: $recap",
            AlertRecapFormatter.countWords(recap) <= AlertRecapFormatter.MAX_RECAP_WORDS
        )
        assertTrue(
            "Char count ${recap.length} exceeds 140: $recap",
            recap.length <= AlertRecapFormatter.MAX_RECAP_CHARS
        )

        // Passed camera alone within 300_000L ms is retained; > 300_000L ms drops to empty message
        val passedCamRecap = AlertRecapFormatter.buildRecap(
            events = listOf(events[1]),
            nowMs = nowMs
        )
        assertTrue(passedCamRecap.contains("Speed camera", ignoreCase = true))
        assertTrue(AlertRecapFormatter.countWords(passedCamRecap) <= 22)
        assertTrue(passedCamRecap.length <= 140)

        val expiredOnlyRecap = AlertRecapFormatter.buildRecap(
            events = listOf(events[0]),
            nowMs = nowMs
        )
        assertEquals("No alerts in the last 5 minutes.", expiredOnlyRecap)

        // Voice help prompts & About screen help topics / standalone voice cheat sheet are 100% spoiler-free
        val enthusiastHelp = AlertRecapFormatter.buildVoiceHelpPrompt(DriverMode.ENTHUSIAST)
        val standardHelp = AlertRecapFormatter.buildVoiceHelpPrompt(DriverMode.STANDARD)
        assertTrue(AlertRecapFormatter.countWords(enthusiastHelp) <= 22)
        assertTrue(AlertRecapFormatter.countWords(standardHelp) <= 22)
        assertTrue(enthusiastHelp.contains("Pit Wall"))
        assertFalse(standardHelp.contains("Pit Wall", ignoreCase = true))

        assertEquals(7, HELP_GUIDE_TOPICS.size)
        assertTrue(VOICE_COMMANDS_HELP_BULLETS.isNotEmpty())

        val auditedTexts = buildList {
            add(recap)
            add(enthusiastHelp)
            add(standardHelp)
            VOICE_COMMANDS_HELP_BULLETS.forEach { (heading, body) ->
                add(heading)
                add(body)
            }
            HELP_GUIDE_TOPICS.forEach { topic ->
                add(topic.badgeText)
                topic.compactSubtitle?.let(::add)
                topic.bullets.forEach { (heading, body) ->
                    add(heading)
                    add(body)
                }
            }
        }
        auditedTexts.forEach { text ->
            SPOILER_TOKENS.forEach { forbidden ->
                assertFalse(
                    "Forbidden spoiler '$forbidden' found in: $text",
                    text.contains(forbidden, ignoreCase = true)
                )
            }
        }
    }

    // =========================================================================
    // 8. VoiceCommandParser, Spoiler-Free Catalog Theme Resolver & Geo Transcript
    // =========================================================================

    @Test
    fun voiceParser_themeResolver_andGeoSearchTranscript_routeCleanly() {
        // VoiceCommandParser new intents
        assertEquals(VoiceIntent.AlertRecap, VoiceCommandParser.parse("What did I miss?"))
        assertEquals(VoiceIntent.AlertRecap, VoiceCommandParser.parse("Alert recap"))
        assertEquals(VoiceIntent.AlertRecap, VoiceCommandParser.parse("Recent alerts"))

        assertEquals(VoiceIntent.VoiceCommandsHelp, VoiceCommandParser.parse("What can I say?"))
        assertEquals(VoiceIntent.VoiceCommandsHelp, VoiceCommandParser.parse("Voice commands"))
        assertEquals(VoiceIntent.VoiceCommandsHelp, VoiceCommandParser.parse("Voice help"))

        assertEquals(
            VoiceIntent.SwitchCockpitTheme("Pit Wall"),
            VoiceCommandParser.parse("Switch theme to Pit Wall")
        )
        assertEquals(
            VoiceIntent.SwitchCockpitTheme("Default"),
            VoiceCommandParser.parse("Please change theme to Default theme!")
        )
        assertEquals(
            VoiceIntent.SwitchCockpitTheme("Night Runner"),
            VoiceCommandParser.parse("Activate Night Runner theme")
        )

        // Preserves "nearest" / "closest" -> FindNearest and direct "Navigate to ..." -> NavigateToDestination
        assertEquals(
            VoiceIntent.FindNearest("gas station"),
            VoiceCommandParser.parse("Navigate to the nearest gas station")
        )
        assertEquals(
            VoiceIntent.FindNearest("EV charger"),
            VoiceCommandParser.parse("Find closest EV charger")
        )
        assertEquals(
            VoiceIntent.NavigateToDestination("123 Main Street"),
            VoiceCommandParser.parse("Navigate to 123 Main Street")
        )

        // VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme: Pit Wall Enthusiast-only & zero spoilers
        val customTheme = CockpitThemeSpec(
            id = "driver01.night_runner",
            name = "Night Runner",
            isBuiltIn = false
        )
        val themeState = CockpitThemeState(customThemes = listOf(customTheme))

        val pitWallEnthusiast = VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme(
            query = "Pit Wall",
            driverMode = DriverMode.ENTHUSIAST,
            themeState = themeState
        )
        assertNotNull(pitWallEnthusiast)
        assertEquals(CockpitThemeSpec.PIT_WALL_THEME_ID, pitWallEnthusiast?.id)

        val pitWallStandard = VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme(
            query = "Pit Wall",
            driverMode = DriverMode.STANDARD,
            themeState = themeState
        )
        assertNull(pitWallStandard)

        assertEquals(
            CockpitThemeSpec.DEFAULT_THEME_ID,
            VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme(
                query = "Default",
                driverMode = DriverMode.STANDARD,
                themeState = themeState
            )?.id
        )
        assertEquals(
            "driver01.night_runner",
            VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme(
                query = "night runner",
                driverMode = DriverMode.STANDARD,
                themeState = themeState
            )?.id
        )

        // Hidden / spoiler themes never resolve in any mode
        listOf("Bandit", "Channel 19", "Smokey").forEach { hiddenQuery ->
            assertNull(
                VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme(
                    query = hiddenQuery,
                    driverMode = DriverMode.ENTHUSIAST,
                    themeState = themeState
                )
            )
            assertNull(
                VoiceCommandCoordinator.resolveSpoilerFreeCatalogTheme(
                    query = hiddenQuery,
                    driverMode = DriverMode.STANDARD,
                    themeState = themeState
                )
            )
        }

        // RadarCarAppService.formatGeoSearchVoiceTranscript end-to-end routing into VoiceCommandParser
        assertEquals("", RadarCarAppService.formatGeoSearchVoiceTranscript("   "))

        val directTranscript = RadarCarAppService.formatGeoSearchVoiceTranscript("White Plains Hospital")
        assertEquals("Navigate to White Plains Hospital", directTranscript)
        assertEquals(
            VoiceIntent.NavigateToDestination("White Plains Hospital"),
            VoiceCommandParser.parse(directTranscript)
        )

        val nearestTranscript = RadarCarAppService.formatGeoSearchVoiceTranscript("nearest coffee shop")
        assertEquals("Find nearest coffee shop", nearestTranscript)
        assertEquals(
            VoiceIntent.FindNearest("coffee shop"),
            VoiceCommandParser.parse(nearestTranscript)
        )

        val searchForTranscript = RadarCarAppService.formatGeoSearchVoiceTranscript("search for parking garage")
        assertEquals("Find nearest parking garage", searchForTranscript)
        assertEquals(
            VoiceIntent.FindNearest("parking garage"),
            VoiceCommandParser.parse(searchForTranscript)
        )

        val findTranscript = RadarCarAppService.formatGeoSearchVoiceTranscript("find supercharger")
        assertEquals("Find supercharger", findTranscript)
        assertEquals(
            VoiceIntent.FindNearest("supercharger"),
            VoiceCommandParser.parse(findTranscript)
        )
    }

    // =========================================================================
    // 9. Pocket-Walk Reroute Freeze, Watchdog Dedupe & Campus Auto-End (BT-Only Safe)
    // =========================================================================

    @Test
    fun pocketWalkRerouteFreeze_watchdogDedupe_andCampusAutoEnd_protectBtOnlyDrives() {
        // 1. Auto-reroute speed threshold: 3.5 mph post-disconnect vs 3.0 mph connected
        assertEquals(
            3.5,
            NavigatorHolder.resolveEffectiveAutoRerouteMinSpeedMph(
                isDisconnectedAfterVehicleSession = true
            ),
            1e-6
        )
        assertEquals(
            3.0,
            NavigatorHolder.resolveEffectiveAutoRerouteMinSpeedMph(
                isDisconnectedAfterVehicleSession = false
            ),
            1e-6
        )

        // 2. Single-emit per placeId:stepIdx for [TBT-WATCHDOG] cleared final step log
        val (emitFirst, key1) = NavigatorHolder.shouldEmitClearedFinalStepWatchdogLog(
            destinationPlaceId = "place_office",
            stepIndex = 11,
            lastLoggedKey = null
        )
        assertTrue(emitFirst)
        assertEquals("place_office:11", key1)

        val (emitDuplicate, key2) = NavigatorHolder.shouldEmitClearedFinalStepWatchdogLog(
            destinationPlaceId = "place_office",
            stepIndex = 11,
            lastLoggedKey = key1
        )
        assertFalse(emitDuplicate)
        assertEquals("place_office:11", key2)

        val (emitNextStep, key3) = NavigatorHolder.shouldEmitClearedFinalStepWatchdogLog(
            destinationPlaceId = "place_office",
            stepIndex = 12,
            lastLoggedKey = key2
        )
        assertTrue(emitNextStep)
        assertEquals("place_office:12", key3)

        // 3. isPostVehicleSessionDisconnected: false whenever AA OR trusted vehicle BT is active
        val trustedVehicleBt = VehicleIdentity(
            bluetoothAddress = "AA:BB:CC:11:22:33",
            bluetoothName = "Mustang Mach-E"
        )
        assertFalse(
            RadarForegroundService.isPostVehicleSessionDisconnected(
                hadVehicleTransportInRoute = true,
                carSessionActive = true,
                connectedIdentity = null
            )
        )
        // BT-only phone-HUD drive (AA off, trusted vehicle BT connected) -> NEVER disconnected
        assertFalse(
            RadarForegroundService.isPostVehicleSessionDisconnected(
                hadVehicleTransportInRoute = true,
                carSessionActive = false,
                connectedIdentity = trustedVehicleBt
            )
        )
        // Standalone phone route with no prior vehicle session -> NEVER disconnected
        assertFalse(
            RadarForegroundService.isPostVehicleSessionDisconnected(
                hadVehicleTransportInRoute = false,
                carSessionActive = false,
                connectedIdentity = null
            )
        )
        // Post-park walk away (had vehicle transport, now both AA and trusted BT disconnected) -> true
        assertTrue(
            RadarForegroundService.isPostVehicleSessionDisconnected(
                hadVehicleTransportInRoute = true,
                carSessionActive = false,
                connectedIdentity = VehicleIdentity(bluetoothAddress = null, bluetoothName = null)
            )
        )

        // 4. shouldAutoEndDisconnectedCampusGuidance: >= 180_000L ms within <= 1,609.34 m, non-simulated
        val disconnectedAtMs = 100_000L
        assertTrue(
            RadarForegroundService.shouldAutoEndDisconnectedCampusGuidance(
                isDisconnectedAfterVehicleSession = true,
                disconnectedSinceMs = disconnectedAtMs,
                nowMs = disconnectedAtMs + 180_000L,
                distanceToDestinationMeters = 1_609.34,
                isSimulationActive = false
            )
        )
        // False when simulated
        assertFalse(
            RadarForegroundService.shouldAutoEndDisconnectedCampusGuidance(
                isDisconnectedAfterVehicleSession = true,
                disconnectedSinceMs = disconnectedAtMs,
                nowMs = disconnectedAtMs + 240_000L,
                distanceToDestinationMeters = 300.0,
                isSimulationActive = true
            )
        )
        // False when < 3 minutes (179,999 ms)
        assertFalse(
            RadarForegroundService.shouldAutoEndDisconnectedCampusGuidance(
                isDisconnectedAfterVehicleSession = true,
                disconnectedSinceMs = disconnectedAtMs,
                nowMs = disconnectedAtMs + 179_999L,
                distanceToDestinationMeters = 300.0,
                isSimulationActive = false
            )
        )
        // False when > 1.0 mile (> 1,609.34 m)
        assertFalse(
            RadarForegroundService.shouldAutoEndDisconnectedCampusGuidance(
                isDisconnectedAfterVehicleSession = true,
                disconnectedSinceMs = disconnectedAtMs,
                nowMs = disconnectedAtMs + 240_000L,
                distanceToDestinationMeters = 1_609.35,
                isSimulationActive = false
            )
        )
        // False when BT-only drive is still connected
        assertFalse(
            RadarForegroundService.shouldAutoEndDisconnectedCampusGuidance(
                isDisconnectedAfterVehicleSession = false,
                disconnectedSinceMs = disconnectedAtMs,
                nowMs = disconnectedAtMs + 240_000L,
                distanceToDestinationMeters = 200.0,
                isSimulationActive = false
            )
        )
    }

    // =========================================================================
    // 10. Adaptive Polling Hysteresis (57/53 & 22/18 mph) & Heatmap Source Filter
    // =========================================================================

    @Test
    fun adaptivePollingHysteresis_andHeatmapSourceFilter_preventBoundaryChatterAndDropR8Chip() {
        // Highway 57 / 53 mph hysteresis
        assertEquals(
            PollingTier.SUBURBAN,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 56.9,
                previousTier = PollingTier.SUBURBAN
            )
        )
        assertEquals(
            PollingTier.HIGHWAY,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 57.0,
                previousTier = PollingTier.SUBURBAN
            )
        )
        assertEquals(
            PollingTier.HIGHWAY,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 53.0,
                previousTier = PollingTier.HIGHWAY
            )
        )
        assertEquals(
            PollingTier.SUBURBAN,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 52.9,
                previousTier = PollingTier.HIGHWAY
            )
        )

        // Suburban 22 / 18 mph hysteresis
        assertEquals(
            PollingTier.CONGESTED,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 21.9,
                previousTier = PollingTier.CONGESTED
            )
        )
        assertEquals(
            PollingTier.SUBURBAN,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 22.0,
                previousTier = PollingTier.CONGESTED
            )
        )
        assertEquals(
            PollingTier.SUBURBAN,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 18.0,
                previousTier = PollingTier.SUBURBAN
            )
        )
        assertEquals(
            PollingTier.CONGESTED,
            AdaptivePollingPolicy.resolveMovingSpeedTier(
                speedMph = 17.9,
                previousTier = PollingTier.SUBURBAN
            )
        )

        // Stateless previousTier == null backward compatibility (> 55.0 HIGHWAY, >= 20.0 SUBURBAN)
        assertEquals(
            PollingTier.HIGHWAY,
            AdaptivePollingPolicy.resolveMovingSpeedTier(speedMph = 55.1, previousTier = null)
        )
        assertEquals(
            PollingTier.SUBURBAN,
            AdaptivePollingPolicy.resolveMovingSpeedTier(speedMph = 55.0, previousTier = null)
        )
        assertEquals(
            PollingTier.SUBURBAN,
            AdaptivePollingPolicy.resolveMovingSpeedTier(speedMph = 20.0, previousTier = null)
        )
        assertEquals(
            PollingTier.CONGESTED,
            AdaptivePollingPolicy.resolveMovingSpeedTier(speedMph = 19.9, previousTier = null)
        )

        // Heatmap source filter chip visibility & effective filter resolution (zero "Radar (R8)" chip)
        assertTrue(resolveVisibleHeatmapSourceFilters(showWazeHeatmap = false).isEmpty())
        assertEquals(
            listOf(HeatmapSourceFilter.ALL, HeatmapSourceFilter.SABRE),
            resolveVisibleHeatmapSourceFilters(showWazeHeatmap = true)
        )
        assertEquals(
            HeatmapSourceFilter.RADAR,
            resolveEffectiveHeatmapSourceFilter(
                showWazeHeatmap = false,
                selectedFilter = HeatmapSourceFilter.ALL
            )
        )
        assertEquals(
            HeatmapSourceFilter.ALL,
            resolveEffectiveHeatmapSourceFilter(
                showWazeHeatmap = true,
                selectedFilter = HeatmapSourceFilter.RADAR
            )
        )
        assertEquals(
            HeatmapSourceFilter.SABRE,
            resolveEffectiveHeatmapSourceFilter(
                showWazeHeatmap = true,
                selectedFilter = HeatmapSourceFilter.SABRE
            )
        )
        assertTrue(
            HeatmapSourceFilter.entries.none {
                it.label.equals("Radar (R8)", ignoreCase = true) ||
                    it.label.contains("(R8)", ignoreCase = true)
            }
        )
    }

    // =========================================================================
    // 11. State-Backed Stage 4B Silent Atomic Swap Generation & Next-Leg Unlatch
    // =========================================================================

    @Test
    fun silentAtomicSwapGeneration_stateBackedFourPhaseLifecycle_preservesSilentUpgradeAndUnlatchesNextGenuineTurn() {
        RadarAppState.resetSessionLifecycleForTest()
        try {
            assertEquals(0L, RadarAppState.corridorSwapGeneration.value)
            assertEquals(0L, RadarAppState.silentAtomicSwapGeneration.value)
            assertFalse(RadarAppState.lastRouteUpdateWasSilentAtomicSwap.value)

            fun evaluateFromAppState(
                previous: ThinNavMemory,
                navState: ActiveNavigationState,
                nowElapsedMs: Long
            ) = ThinNavStateMachine.evaluate(
                previous = previous,
                thinNavEnabled = true,
                navState = navState,
                environmentMode = DrivingEnvironmentMode.CITY,
                corridorSwapGeneration = RadarAppState.corridorSwapGeneration.value,
                silentAtomicSwapGeneration = RadarAppState.silentAtomicSwapGeneration.value,
                nowElapsedMs = nowElapsedMs
            )

            // Prior collapsed cruise memory on coordinate-less step index 1 before new corridor plan commit
            val preCommitLegNav = sampleActiveNav(
                distanceMiles = 1.20,
                stepIndex = 1,
                roadName = "Hamilton Ave",
                maneuverDirection = ManeuverDirection.LEFT,
                maneuverLat = 0.0,
                maneuverLng = 0.0
            )
            val initialMemory = ThinNavMemory(
                lastState = ThinNavHudState.COLLAPSED_THIN_PILL,
                activeStepSemanticKey = ThinNavStateMachine.resolveStepSemanticKey(preCommitLegNav),
                isApproachLatched = false,
                newLegHoldUntilElapsedMs = 0L,
                lastThinNavEnabled = true,
                lastCorridorSwapGeneration = RadarAppState.corridorSwapGeneration.value,
                lastSilentAtomicSwapGeneration = RadarAppState.silentAtomicSwapGeneration.value
            )

            // Phase 1: Genuine corridor plan commit arms NEW_LEG_HOLD_5S, then collapses after 5,001 ms outside wake
            val committedGen = RadarAppState.recordGenuineCorridorPlanCommit()
            assertEquals(1L, committedGen)
            assertEquals(1L, RadarAppState.corridorSwapGeneration.value)
            assertEquals(0L, RadarAppState.silentAtomicSwapGeneration.value)
            assertFalse(RadarAppState.lastRouteUpdateWasSilentAtomicSwap.value)

            val phase1Hold = evaluateFromAppState(
                previous = initialMemory,
                navState = preCommitLegNav,
                nowElapsedMs = 10_000L
            )
            assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, phase1Hold.state)
            assertTrue(phase1Hold.renderFullTurnCard)
            assertEquals(15_000L, phase1Hold.nextMemory.newLegHoldUntilElapsedMs)
            assertEquals(1L, phase1Hold.nextMemory.lastCorridorSwapGeneration)
            assertEquals(0L, phase1Hold.nextMemory.lastSilentAtomicSwapGeneration)

            val phase1Collapsed = evaluateFromAppState(
                previous = phase1Hold.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 1.10,
                    stepIndex = 1,
                    roadName = "Hamilton Ave",
                    maneuverDirection = ManeuverDirection.LEFT,
                    maneuverLat = 0.0,
                    maneuverLng = 0.0
                ),
                nowElapsedMs = 10_000L + 5_001L
            )
            assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, phase1Collapsed.state)
            assertFalse(phase1Collapsed.renderFullTurnCard)
            assertFalse(phase1Collapsed.nextMemory.isApproachLatched)
            assertEquals(0L, phase1Collapsed.nextMemory.newLegHoldUntilElapsedMs)

            // Phase 2: Build 108 silent upgrade marks silent atomic swap with re-indexed step key on same leg
            val silentGen1 = RadarAppState.markSilentAtomicMultiRouteSwap()
            assertEquals(1L, silentGen1)
            assertEquals(1L, RadarAppState.silentAtomicSwapGeneration.value)
            assertEquals(1L, RadarAppState.corridorSwapGeneration.value)
            assertTrue(RadarAppState.lastRouteUpdateWasSilentAtomicSwap.value)

            val reindexedSameLegNav = sampleActiveNav(
                distanceMiles = 1.05,
                stepIndex = 0,
                roadName = "Hamilton Ave",
                maneuverDirection = ManeuverDirection.LEFT,
                maneuverLat = 0.0,
                maneuverLng = 0.0
            )
            assertFalse(
                phase1Collapsed.nextMemory.activeStepSemanticKey ==
                    ThinNavStateMachine.resolveStepSemanticKey(reindexedSameLegNav)
            )

            val phase2SilentSwap = evaluateFromAppState(
                previous = phase1Collapsed.nextMemory,
                navState = reindexedSameLegNav,
                nowElapsedMs = 16_000L
            )
            assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, phase2SilentSwap.state)
            assertFalse(phase2SilentSwap.renderFullTurnCard)
            assertFalse(phase2SilentSwap.nextMemory.isApproachLatched)
            assertEquals(0L, phase2SilentSwap.nextMemory.newLegHoldUntilElapsedMs)
            assertEquals(1L, phase2SilentSwap.nextMemory.lastSilentAtomicSwapGeneration)

            // Phase 3: Subsequent 1 Hz guidance tick clears boolean flag while keeping generation monotonic
            RadarAppState.clearSilentAtomicMultiRouteSwap()
            assertFalse(RadarAppState.lastRouteUpdateWasSilentAtomicSwap.value)
            assertEquals(1L, RadarAppState.silentAtomicSwapGeneration.value)
            assertEquals(1L, RadarAppState.corridorSwapGeneration.value)

            val phase3Tick = evaluateFromAppState(
                previous = phase2SilentSwap.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 1.00,
                    stepIndex = 0,
                    roadName = "Hamilton Ave",
                    maneuverDirection = ManeuverDirection.LEFT,
                    maneuverLat = 0.0,
                    maneuverLng = 0.0
                ),
                nowElapsedMs = 17_000L
            )
            assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, phase3Tick.state)
            assertFalse(phase3Tick.renderFullTurnCard)
            assertFalse(phase3Tick.nextMemory.isApproachLatched)
            assertEquals(1L, phase3Tick.nextMemory.lastSilentAtomicSwapGeneration)

            // Phase 4A: Next genuine turn / step advance outside wake distance arms NEW_LEG_HOLD_5S
            val phase4FromCollapsed = evaluateFromAppState(
                previous = phase3Tick.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 1.15,
                    stepIndex = 1,
                    roadName = "Bloomingdale Rd",
                    maneuverDirection = ManeuverDirection.RIGHT,
                    maneuverLat = 41.0360,
                    maneuverLng = -73.7650
                ),
                nowElapsedMs = 18_000L
            )
            assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, phase4FromCollapsed.state)
            assertTrue(phase4FromCollapsed.renderFullTurnCard)
            assertFalse(phase4FromCollapsed.nextMemory.isApproachLatched)
            assertEquals(23_000L, phase4FromCollapsed.nextMemory.newLegHoldUntilElapsedMs)

            // Phase 4B: Prior leg latched inside (wakeThresholdMiles, sleepThresholdMiles] = (0.50, 0.65]
            // preserves isApproachLatched across a silent swap + 1 Hz clear, then resets isApproachLatched = false
            // and arms NEW_LEG_HOLD_5S when advancing to the next genuine leg at 0.58 mi (> 0.50 wake, <= 0.65 sleep)
            val latchedAtWake = evaluateFromAppState(
                previous = phase3Tick.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 0.45,
                    stepIndex = 0,
                    roadName = "Hamilton Ave",
                    maneuverDirection = ManeuverDirection.LEFT,
                    maneuverLat = 0.0,
                    maneuverLng = 0.0
                ),
                nowElapsedMs = 24_000L
            )
            assertEquals(ThinNavHudState.APPROACH_AWAKE, latchedAtWake.state)
            assertTrue(latchedAtWake.nextMemory.isApproachLatched)

            val silentGen2 = RadarAppState.markSilentAtomicMultiRouteSwap()
            assertEquals(2L, silentGen2)
            assertTrue(RadarAppState.lastRouteUpdateWasSilentAtomicSwap.value)

            val latchedSilentSwapInHysteresis = evaluateFromAppState(
                previous = latchedAtWake.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 0.58,
                    stepIndex = 0,
                    roadName = "Hamilton Ave",
                    maneuverDirection = ManeuverDirection.LEFT,
                    maneuverLat = 41.0310,
                    maneuverLng = -73.7720
                ),
                nowElapsedMs = 25_000L
            )
            assertEquals(ThinNavHudState.APPROACH_AWAKE, latchedSilentSwapInHysteresis.state)
            assertTrue(latchedSilentSwapInHysteresis.nextMemory.isApproachLatched)
            assertEquals(0L, latchedSilentSwapInHysteresis.nextMemory.newLegHoldUntilElapsedMs)

            RadarAppState.clearSilentAtomicMultiRouteSwap()
            assertFalse(RadarAppState.lastRouteUpdateWasSilentAtomicSwap.value)
            assertEquals(2L, RadarAppState.silentAtomicSwapGeneration.value)

            val latched1HzInHysteresis = evaluateFromAppState(
                previous = latchedSilentSwapInHysteresis.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 0.58,
                    stepIndex = 0,
                    roadName = "Hamilton Ave",
                    maneuverDirection = ManeuverDirection.LEFT,
                    maneuverLat = 41.0310,
                    maneuverLng = -73.7720
                ),
                nowElapsedMs = 26_000L
            )
            assertEquals(ThinNavHudState.APPROACH_AWAKE, latched1HzInHysteresis.state)
            assertTrue(latched1HzInHysteresis.nextMemory.isApproachLatched)

            val phase4UnlatchedNewLeg = evaluateFromAppState(
                previous = latched1HzInHysteresis.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 0.58,
                    stepIndex = 1,
                    roadName = "Mamaroneck Ave",
                    maneuverDirection = ManeuverDirection.RIGHT,
                    maneuverLat = 41.0290,
                    maneuverLng = -73.7680
                ),
                nowElapsedMs = 27_000L
            )
            assertEquals(ThinNavHudState.NEW_LEG_HOLD_5S, phase4UnlatchedNewLeg.state)
            assertTrue(phase4UnlatchedNewLeg.renderFullTurnCard)
            assertFalse(phase4UnlatchedNewLeg.nextMemory.isApproachLatched)
            assertEquals(32_000L, phase4UnlatchedNewLeg.nextMemory.newLegHoldUntilElapsedMs)
            assertEquals(2L, phase4UnlatchedNewLeg.nextMemory.lastSilentAtomicSwapGeneration)

            val phase4PostHoldCollapse = evaluateFromAppState(
                previous = phase4UnlatchedNewLeg.nextMemory,
                navState = sampleActiveNav(
                    distanceMiles = 0.58,
                    stepIndex = 1,
                    roadName = "Mamaroneck Ave",
                    maneuverDirection = ManeuverDirection.RIGHT,
                    maneuverLat = 41.0290,
                    maneuverLng = -73.7680
                ),
                nowElapsedMs = 27_000L + 5_001L
            )
            assertEquals(ThinNavHudState.COLLAPSED_THIN_PILL, phase4PostHoldCollapse.state)
            assertFalse(phase4PostHoldCollapse.renderFullTurnCard)
            assertFalse(phase4PostHoldCollapse.nextMemory.isApproachLatched)
        } finally {
            RadarAppState.resetSessionLifecycleForTest()
        }
    }
}
