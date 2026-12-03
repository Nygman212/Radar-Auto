package com.example

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.TopLeftCascadingTurnStackView
import com.example.service.NavigatorHolder
import com.example.service.SelfModeCorridorFixtures
import com.example.service.TbtStepWatchdog
import com.example.service.TelemetryGaugeTracker
import com.example.state.ActiveNavigationState
import com.example.state.ManeuverDirection
import com.example.state.OpenRouteStep
import com.example.state.RouteDestination
import com.example.state.TelemetryRenderDataHub
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HotfixNextTurnAndTelemetryTest {

    private val testDestination = RouteDestination(
        placeId = "dest_hotfix",
        name = "Central Park West",
        address = "200 Central Park West, New York, NY",
        lat = 40.7812,
        lng = -73.9722
    )

    private val sampleSteps = listOf(
        OpenRouteStep(
            instruction = "Turn right onto Columbus Ave",
            roadName = "Columbus Ave",
            maneuverLat = 40.7700,
            maneuverLng = -73.9810,
            distanceMeters = 320,
            durationSeconds = 40,
            maneuverDirection = ManeuverDirection.RIGHT,
            routeOffsetMeters = 320
        ),
        OpenRouteStep(
            instruction = "Turn left onto W 72nd St",
            roadName = "W 72nd St",
            maneuverLat = 40.7775,
            maneuverLng = -73.9785,
            distanceMeters = 450,
            durationSeconds = 55,
            maneuverDirection = ManeuverDirection.LEFT,
            routeOffsetMeters = 770
        ),
        OpenRouteStep(
            instruction = "Turn right onto Central Park West",
            roadName = "Central Park West",
            maneuverLat = 40.7763,
            maneuverLng = -73.9760,
            distanceMeters = 610,
            durationSeconds = 70,
            maneuverDirection = ManeuverDirection.RIGHT,
            routeOffsetMeters = 1380
        ),
        OpenRouteStep(
            instruction = "Arrive at destination",
            roadName = "Central Park West",
            maneuverLat = 40.7812,
            maneuverLng = -73.9722,
            distanceMeters = 280,
            durationSeconds = 30,
            maneuverDirection = ManeuverDirection.ARRIVE,
            routeOffsetMeters = 1660
        )
    )

    @Before
    fun setUp() {
        TelemetryRenderDataHub.clearLiveGForceMotion()
    }

    @After
    fun tearDown() {
        TelemetryRenderDataHub.clearLiveGForceMotion()
    }

    // ── 1. NEXT / THEN atomic indexing, deduplication, bounds, and orphan guard ──

    @Test
    fun `fromRoute derives primary next and then steps atomically with fixed leg distances`() {
        val state0 = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = sampleSteps,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 185,
            destinationRemainingMeters = 1500,
            destinationRemainingSeconds = 180
        )
        assertTrue(state0.isActive)
        assertEquals(0, state0.activeStepIndex)
        assertEquals("Columbus Ave", state0.primaryStep?.roadName)
        assertEquals("W 72nd St", state0.nextStep?.roadName)
        assertEquals("Central Park West", state0.thenStep?.roadName)
        assertEquals(450, state0.nextStepLegDistanceMeters)
        assertEquals(610, state0.thenStepLegDistanceMeters)

        val state1 = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = sampleSteps,
            requestedStepIndex = 1,
            remainingManeuverDistanceMeters = 240,
            destinationRemainingMeters = 1100,
            destinationRemainingSeconds = 130
        )
        assertEquals(1, state1.activeStepIndex)
        assertEquals("W 72nd St", state1.primaryStep?.roadName)
        assertEquals("Central Park West", state1.nextStep?.roadName)
        assertEquals(ManeuverDirection.ARRIVE, state1.thenStep?.maneuverDirection)
        assertEquals(610, state1.nextStepLegDistanceMeters)
        assertEquals(280, state1.thenStepLegDistanceMeters)
    }

    @Test
    fun `fromRoute deduplicates nextStep against primaryStep and enforces nextStep null implies thenStep null`() {
        val onlyDupNextSteps = listOf(
            sampleSteps[0],
            sampleSteps[0].copy(routeOffsetMeters = 640) // duplicates primaryStep with no distinct turn after
        )
        val dedupedState = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = onlyDupNextSteps,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 120
        )
        assertNotNull(dedupedState.primaryStep)
        assertNull("Duplicate next step with no distinct subsequent turn must be suppressed", dedupedState.nextStep)
        assertNull("nextStep == null must force thenStep == null (orphan guard)", dedupedState.thenStep)
        assertEquals(0, dedupedState.nextStepLegDistanceMeters)
        assertEquals(0, dedupedState.thenStepLegDistanceMeters)

        // When a distinct turn follows a duplicate step, global deduplication skips the duplicate and advances
        val dupNextWithFollowup = listOf(
            sampleSteps[0],
            sampleSteps[0].copy(routeOffsetMeters = 640), // duplicates primaryStep
            sampleSteps[2]
        )
        val advancedState = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = dupNextWithFollowup,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 120
        )
        assertEquals("Columbus Ave", advancedState.primaryStep?.roadName)
        assertEquals("Central Park West", advancedState.nextStep?.roadName)
        assertNull(advancedState.thenStep)
        assertEquals(0, advancedState.thenStepLegDistanceMeters)

        val dupThenSteps = listOf(
            sampleSteps[0],
            sampleSteps[1],
            sampleSteps[1].copy(routeOffsetMeters = 1220) // duplicates nextStep
        )
        val dedupedThenState = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = dupThenSteps,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 120
        )
        assertEquals("W 72nd St", dedupedThenState.nextStep?.roadName)
        assertNull("Duplicate then step must be suppressed", dedupedThenState.thenStep)
        assertEquals(0, dedupedThenState.thenStepLegDistanceMeters)
    }

    @Test
    fun `global consecutive turn label deduplication covers live routes arrival disambiguation and orphan guard`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val liveDest = RouteDestination(
            placeId = "live_dedup_dest",
            name = "W 84th St",
            address = "W 84th St, New York, NY",
            lat = 40.7850,
            lng = -73.9720
        )
        val liveSteps = listOf(
            OpenRouteStep("Turn left onto Broadway", "Broadway", 40.7810, -73.9800, 200, 25, ManeuverDirection.LEFT, routeOffsetMeters = 200),
            OpenRouteStep("Continue on Broadway", "Broadway", 40.7820, -73.9790, 150, 20, ManeuverDirection.STRAIGHT, routeOffsetMeters = 350),
            OpenRouteStep("Turn right onto W 84th St", "W 84th St", 40.7840, -73.9760, 260, 35, ManeuverDirection.RIGHT, routeOffsetMeters = 610),
            OpenRouteStep("Continue on W 84th St", "W 84th St", 40.7845, -73.9740, 140, 20, ManeuverDirection.STRAIGHT, routeOffsetMeters = 750),
            OpenRouteStep("Arrive at W 84th St", "W 84th St", 40.7850, -73.9720, 120, 18, ManeuverDirection.ARRIVE, routeOffsetMeters = 870)
        )

        val liveState = ActiveNavigationState.fromRoute(
            destination = liveDest,
            steps = liveSteps,
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 180
        )
        val stack = TopLeftCascadingTurnStackView(context)
        stack.bindActiveNavigationState(liveState, isNight = true)

        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals(View.VISIBLE, stack.thenPillView.visibility)
        assertEquals("Broadway", stack.primaryTurnView.roadText)
        assertEquals("W 84th St", stack.nextPillView.roadText)
        assertEquals("Destination", stack.thenPillView.roadText)
        assertNotEquals(stack.primaryTurnView.roadText, stack.nextPillView.roadText)
        assertNotEquals(stack.nextPillView.roadText, stack.thenPillView.roadText)

        // Updated Madison Ave replay fixture preserves distinct Primary/NEXT and hides THEN when null
        val replayPlan = SelfModeCorridorFixtures.corridorRoutePlan
        val replayStep2State = ActiveNavigationState.fromRoute(
            destination = replayPlan.destination,
            steps = replayPlan.steps,
            requestedStepIndex = 2,
            remainingManeuverDistanceMeters = 210
        )
        stack.bindActiveNavigationState(replayStep2State, isNight = true)
        assertEquals("E 84th St", stack.primaryTurnView.roadText)
        assertEquals(View.VISIBLE, stack.nextPillView.visibility)
        assertEquals("Madison Ave", stack.nextPillView.roadText)
        assertEquals(View.GONE, stack.thenPillView.visibility)

        // Hard orphan guard: when nextStep == null, THEN pill must remain View.GONE
        val terminalState = ActiveNavigationState.fromRoute(
            destination = liveDest,
            steps = liveSteps.take(2), // Primary = Broadway, step[1] = redundant Broadway -> nextStep == null
            requestedStepIndex = 0,
            remainingManeuverDistanceMeters = 90
        )
        assertNull(terminalState.nextStep)
        assertNull(terminalState.thenStep)
        stack.bindActiveNavigationState(terminalState, isNight = true)
        assertEquals(View.GONE, stack.nextPillView.visibility)
        assertEquals(View.GONE, stack.thenPillView.visibility)
    }

    @Test
    fun `fromRoute guards end-of-route and out-of-bounds step indices safely`() {
        val secondToLast = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = sampleSteps,
            requestedStepIndex = sampleSteps.lastIndex - 1,
            remainingManeuverDistanceMeters = 300
        )
        assertNotNull(secondToLast.primaryStep)
        assertEquals(ManeuverDirection.ARRIVE, secondToLast.nextStep?.maneuverDirection)
        assertNull(secondToLast.thenStep)
        assertEquals(0, secondToLast.thenStepLegDistanceMeters)

        val finalStep = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = sampleSteps,
            requestedStepIndex = sampleSteps.lastIndex,
            remainingManeuverDistanceMeters = 90
        )
        assertEquals(ManeuverDirection.ARRIVE, finalStep.primaryStep?.maneuverDirection)
        assertNull(finalStep.nextStep)
        assertNull(finalStep.thenStep)
        assertEquals(0, finalStep.nextStepLegDistanceMeters)
        assertEquals(0, finalStep.thenStepLegDistanceMeters)

        val outOfBounds = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = sampleSteps,
            requestedStepIndex = 99,
            remainingManeuverDistanceMeters = 50
        )
        assertEquals(sampleSteps.lastIndex, outOfBounds.activeStepIndex)
        assertNull(outOfBounds.nextStep)
        assertNull(outOfBounds.thenStep)

        val emptyRoute = ActiveNavigationState.fromRoute(
            destination = testDestination,
            steps = emptyList(),
            requestedStepIndex = 2,
            remainingManeuverDistanceMeters = 0
        )
        assertEquals(-1, emptyRoute.activeStepIndex)
        assertNull(emptyRoute.primaryStep)
        assertNull(emptyRoute.nextStep)
        assertNull(emptyRoute.thenStep)
    }

    // ── 2. Gravity subtraction / 9.80665f conversion and < 0.03G -> 0.00G idle clamp ──

    @Test
    fun `gravity vector is subtracted before dividing by 9_80665f`() {
        val tracker = TelemetryGaugeTracker()
        // Fallback path before gravity fix: stationary 9.80665 m/s^2 vertical gravity must yield 0.00G
        val (unleveledLatG, unleveledLongG) = tracker.projectGravityLeveledHorizontalG(
            axMps2 = 0.0,
            ayMps2 = TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2,
            azMps2 = 0.0,
            displayRotation = 0
        )
        assertEquals(0.0, unleveledLatG, 1e-4)
        assertEquals(0.0, unleveledLongG, 1e-4)

        // With gravity reference vector established along +Y, raw gravity leak along +Y + 0.50G lateral (+X)
        tracker.onGravityVectorSample(
            gxMps2 = 0.0,
            gyMps2 = TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2,
            gzMps2 = 0.0
        )
        val halfG = 0.5 * TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2_F
        val (latG, longG) = tracker.projectGravityLeveledHorizontalG(
            axMps2 = halfG,
            ayMps2 = TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2,
            azMps2 = 0.0,
            displayRotation = 0
        )
        assertEquals(0.5, latG, 1e-3)
        assertEquals(0.0, longG, 1e-3)
    }

    @Test
    fun `sub-deadband G noise below 0_03G clamps to 0_00G while real G above threshold passes through`() {
        val tracker = TelemetryGaugeTracker()
        tracker.onGravityVectorSample(0.0, TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2, 0.0)

        // Inject 0.025G (< 0.03G deadband) -> must clamp to 0.00G
        val jitterMps2 = 0.025 * TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2_F
        val idleState = tracker.onLinearAccelerationSample(
            axMps2 = jitterMps2,
            ayMps2 = 0.0,
            azMps2 = 0.0,
            nowMs = 1_000L,
            displayRotation = 0
        )
        assertEquals(0.0, idleState.currentLateralG, 1e-6)
        assertEquals(0.0, idleState.currentLongitudinalG, 1e-6)
        assertEquals(0.0, idleState.currentCombinedG, 1e-6)
        assertEquals(0f, TelemetryRenderDataHub.liveCombinedG, 1e-6f)
        assertEquals("0.00G", TelemetryRenderDataHub.formatClampedGForceText(0.029, 0.0, 0.029))
        // Gravity-leak values (> 2.5G) must also clamp safely to 0.00G
        assertEquals("0.00G", TelemetryRenderDataHub.formatClampedGForceText(9.78, 0.0, 9.78))

        // Inject 0.45G -> passes cleanly above 0.03G deadband and converges over 50 Hz low-pass samples
        val realLateralMps2 = 0.45 * TelemetryGaugeTracker.STANDARD_GRAVITY_MPS2_F
        var activeState = tracker.onLinearAccelerationSample(
            axMps2 = realLateralMps2,
            ayMps2 = 0.0,
            azMps2 = 0.0,
            nowMs = 1_200L,
            displayRotation = 0
        )
        assertTrue(activeState.currentLateralG > TelemetryGaugeTracker.G_NOISE_DEADBAND)
        for (tick in 1..25) {
            activeState = tracker.onLinearAccelerationSample(
                axMps2 = realLateralMps2,
                ayMps2 = 0.0,
                azMps2 = 0.0,
                nowMs = 1_200L + tick * 20L,
                displayRotation = 0
            )
        }
        assertEquals(0.45, activeState.currentLateralG, 1e-2)
        assertEquals(0.45, activeState.currentCombinedG, 1e-2)
        assertEquals("0.45G", TelemetryRenderDataHub.formatClampedGForceText(0.45, 0.0, 0.45))
    }

    // ── 3. Speed-limit parallel-road rejection (> 30° or > 25m) and 3-tick off-route hysteresis ──

    @Test
    fun `speed limit lock rejects parallel road exceeding 30deg bearing or 25m lateral distance`() {
        // Reject when bearing divergence > 30° even on surface road within 25m
        assertFalse(
            TbtStepWatchdog.isCandidateLockedToActiveRouteSegment(
                lateralDistanceMeters = 10.0,
                vehicleOrCandidateBearingDeg = 35.0,
                activeSegmentBearingDeg = 0.0,
                activeSegmentIsHighway = false,
                candidateIsHighway = false
            )
        )
        // Reject when lateral distance > 25m even with matching bearing & road class
        assertFalse(
            TbtStepWatchdog.isCandidateLockedToActiveRouteSegment(
                lateralDistanceMeters = 26.0,
                vehicleOrCandidateBearingDeg = 5.0,
                activeSegmentBearingDeg = 0.0,
                activeSegmentIsHighway = false,
                candidateIsHighway = false
            )
        )
        // Reject parallel limited-access highway speed limit (50 mph on NY-9A) while on 25 mph Columbus Ave
        val resolvedFromParallelHighway = NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
            candidateSpeedLimitMph = 50,
            candidateRoadName = "NY-9A / Henry Hudson Pkwy",
            activeStepRoadName = "Columbus Ave",
            activeSegmentIsHighway = false,
            lateralDistanceMeters = 18.0,
            activeSegmentBearingDeg = 15.0,
            candidateBearingDeg = 16.0,
            fallbackSurfaceLimitMph = 25
        )
        assertEquals(25, resolvedFromParallelHighway)

        // Accept valid speed limit locked within <= 25m and <= 30° on matching surface class
        val resolvedLockedSurface = NavigatorHolder.resolveActiveRouteSegmentLockedSpeedLimitMph(
            candidateSpeedLimitMph = 30,
            candidateRoadName = "Columbus Ave",
            activeStepRoadName = "Columbus Ave",
            activeSegmentIsHighway = false,
            lateralDistanceMeters = 8.0,
            activeSegmentBearingDeg = 15.0,
            candidateBearingDeg = 28.0,
            fallbackSurfaceLimitMph = 25
        )
        assertEquals(30, resolvedLockedSurface)
    }

    @Test
    fun `off-route hysteresis requires 3 consecutive ticks of greater than 35m and greater than 45deg divergence`() {
        val watchdog = TbtStepWatchdog()

        // Tick 1 & 2 off-route -> suppressed (false)
        assertFalse(
            watchdog.evaluateOffRouteHysteresis(
                crossTrackMeters = 42.0,
                vehicleBearingDeg = 90.0,
                currentLegBearingDeg = 15.0,
                nextLegBearingDeg = 15.0,
                distanceToCurrentStepVertexMeters = 140.0
            )
        )
        assertEquals(1, watchdog.consecutiveOffRouteTickCount())

        assertFalse(
            watchdog.evaluateOffRouteHysteresis(
                crossTrackMeters = 45.0,
                vehicleBearingDeg = 95.0,
                currentLegBearingDeg = 15.0,
                nextLegBearingDeg = 15.0,
                distanceToCurrentStepVertexMeters = 145.0
            )
        )
        assertEquals(2, watchdog.consecutiveOffRouteTickCount())

        // Recovering within <= 35m or <= 45° resets counter before 3rd strike
        assertFalse(
            watchdog.evaluateOffRouteHysteresis(
                crossTrackMeters = 32.0,
                vehicleBearingDeg = 95.0,
                currentLegBearingDeg = 15.0,
                nextLegBearingDeg = 15.0,
                distanceToCurrentStepVertexMeters = 145.0
            )
        )
        assertEquals(0, watchdog.consecutiveOffRouteTickCount())

        // 3 consecutive off-route ticks (> 35m AND > 45°) triggers true on 3rd tick
        assertFalse(watchdog.evaluateOffRouteHysteresis(40.0, 100.0, 15.0, 15.0, 150.0))
        assertFalse(watchdog.evaluateOffRouteHysteresis(44.0, 105.0, 15.0, 15.0, 155.0))
        assertTrue(watchdog.evaluateOffRouteHysteresis(48.0, 110.0, 15.0, 15.0, 160.0))
        assertEquals(3, watchdog.consecutiveOffRouteTickCount())
    }
}
