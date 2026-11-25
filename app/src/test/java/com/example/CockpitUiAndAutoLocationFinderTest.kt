package com.example

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoRightActionRailView
import com.example.auto.AutoRouteOverviewOverlayView
import com.example.auto.ClusterGatingInput
import com.example.auto.ClusterGatingStateMachine
import com.example.auto.DestinationSearchScreen
import com.example.auto.RadarNavScreen
import com.example.auto.RightRailAction
import com.example.auto.RouteOverviewAutoStartController
import com.example.auto.RouteOverviewOverlayHit
import com.example.auto.TripSummaryOverlayView
import com.example.service.DestinationSuggestion
import com.example.service.DrivingEnvironmentMode
import com.example.state.ActiveTripTelemetry
import com.example.state.ClusterTbtMode
import com.example.state.FavoriteDestination
import com.example.state.FavoriteEtaSummary
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.FilterMode
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.TripSummary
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
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CockpitUiAndAutoLocationFinderTest {

    private lateinit var appContext: Context

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        RadarAppState.dismissCompletedTripSummary()
        RadarAppState.cancelRouteOverviewPreview()
        RadarAppState.updateCarHardwareSpeedMps(null)
    }

    @After
    fun tearDown() {
        RadarAppState.dismissCompletedTripSummary()
        RadarAppState.cancelRouteOverviewPreview()
        RadarAppState.updateCarHardwareSpeedMps(null)
    }

    // ── 1. Unified End-of-Trip Summary Box & Single-Tap Dismissal ─────────────────────────

    @Test
    fun `unified TripSummaryOverlayView displays all trip stats and single-tap dismiss clears active trip state`() {
        val dest = RouteDestination(
            placeId = "dest_unified_summary",
            name = "Detroit Metro Airport",
            address = "11050 Rogell Dr, Detroit, MI",
            lat = 42.2162,
            lng = -83.3554
        )
        RadarAppState.startNavigation(dest)
        RadarAppState.updateRoutePoints(
            listOf(
                LatLngPoint(42.3223, -83.1763),
                LatLngPoint(42.2162, -83.3554)
            )
        )
        RadarAppState.updateActiveTrip(
            ActiveTripTelemetry(
                isActive = true,
                startedAtMs = System.currentTimeMillis() - 1_500_000L, // 25 min
                distanceMeters = 24_140.16, // 15.0 mi
                averageSpeedMph = 61.4,
                maxSpeedMph = 76.0,
                radarAlertsCount = 3,
                hazardAlertsCount = 4,
                speedTrapsCount = 2,
                destinationName = dest.name
            )
        )

        RadarAppState.markTripCompleted(
            reason = "Arrived at ${dest.name}",
            destinationName = dest.name,
            arrivedAtDestination = true
        )

        val summary = RadarAppState.completedTripSummary.value
        assertNotNull("Arrival must publish completedTripSummary", summary)
        summary!!

        val overlay = TripSummaryOverlayView(appContext)
        overlay.updateSummary(summary, isNight = true)
        assertEquals("Detroit Metro Airport", overlay.destinationText)
        assertEquals("15.0 mi", overlay.distanceText)
        assertEquals("61 mph", overlay.avgSpeedText)
        assertEquals("2", overlay.speedTrapsText) // speedTrapsCount = 2
        assertTrue(
            "Breakdown must include max speed and hazard count: ${overlay.breakdownText}",
            overlay.breakdownText.contains("Max 76 mph") &&
                overlay.breakdownText.contains("3 Radar") &&
                overlay.breakdownText.contains("2 Reported Traps") &&
                overlay.breakdownText.contains("4 Hazards")
        )
        assertEquals("Tap card to dismiss", overlay.dismissHintText)

        // Layout and verify hitTest covers the unified card
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.AT_MOST)
        )
        overlay.layout(100, 100, 740, 100 + overlay.measuredHeight)
        assertTrue("Tapping inside summary card must hit", overlay.hitTest(320f, 180f))
        assertFalse("Tapping far outside summary card must miss", overlay.hitTest(10f, 10f))

        // Single-tap dismissal cleanly ends all active trip and route state
        RadarAppState.dismissCompletedTripSummary()
        assertNull(RadarAppState.completedTripSummary.value)
        assertNull(RadarAppState.activeDestination.value)
        assertNull(RadarAppState.routeOverviewPendingDestination.value)
        assertTrue(RadarAppState.routePoints.value.isEmpty())
        assertTrue(RadarAppState.routeAlternatives.value.isEmpty())
        assertFalse(RadarAppState.tripCompleted.value)
    }

    @Test
    fun `RadarNavScreen onGetTemplate does not post duplicate MessageInfo Trip Summary card`() {
        val navScreenSource = findSourceFile("app/src/main/java/com/example/auto/RadarNavScreen.kt")
        assertTrue("RadarNavScreen.kt must exist", navScreenSource.exists())
        val content = navScreenSource.readText()
        assertFalse(
            "RadarNavScreen must NOT emit duplicate MessageInfo(\"Trip Summary\") overlay",
            content.contains("MessageInfo.Builder(\"Trip Summary\")")
        )
    }

    // ── 2. Remove Vestigial Settings Gear Icon & Clear Top HUD Overlap ────────────────────

    @Test
    fun `RadarNavScreen ActionStrip uses Voice Mic without vestigial gear icon and reserves right HUD clearance`() {
        val navScreenSource = findSourceFile("app/src/main/java/com/example/auto/RadarNavScreen.kt")
        assertTrue("RadarNavScreen.kt must exist", navScreenSource.exists())
        val content = navScreenSource.readText()

        // Extract onGetTemplate() body and confirm zero vestigial ic_settings_gear reference
        val templateStart = content.indexOf("override fun onGetTemplate(): Template")
        assertTrue("onGetTemplate must be present", templateStart > 0)
        val templateBody = content.substring(templateStart)
        assertFalse(
            "NavigationTemplate ActionStrip must NOT contain vestigial ic_settings_gear",
            templateBody.contains("ic_settings_gear")
        )
        assertFalse(
            "NavigationTemplate ActionStrip must NOT contain redundant top-right ic_voice_mic",
            templateBody.contains("ic_voice_mic")
        )
        assertTrue(
            "NavigationTemplate ActionStrip must expose Map Layers trigger",
            templateBody.contains("ic_map_layers")
        )

        // Top HUD bezel remains locked at 8dp while upper-right ActionStrip clearance reserves 68dp
        val lockedMargins = RadarNavScreen.computeLockedTopHudMarginsPx(density = 1f)
        assertEquals(8, lockedMargins.top)
        assertEquals(8, lockedMargins.left)
        assertEquals(68, RadarNavScreen.computeTopHudActionStripClearancePx(density = 1f))

        // Active Settings control remains intact in AutoRightActionRailView
        val rail = AutoRightActionRailView(appContext)
        rail.updateState(
            isNight = true,
            isNavigating = false
        )
        rail.measure(
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
        )
        rail.layout(0, 0, rail.measuredWidth, rail.measuredHeight)
        // Bottom button in the vertical stack is SETTINGS
        val bottomHit = rail.hitTest(
            screenX = rail.measuredWidth / 2f,
            screenY = (rail.measuredHeight - 20).toFloat()
        )
        assertEquals(RightRailAction.SETTINGS, bottomHit)
    }

    // ── 3. Extended Highway Dashboard Display Timer (3.0 mi / 120s hwy, 750 ft / 25s surface) ──

    @Test
    fun `ClusterGatingStateMachine uses 3_0 mi or 120s on highways and preserves 750 ft or 25s on surface streets`() {
        assertEquals(4_828.032, ClusterGatingStateMachine.HIGHWAY_TRIGGER_METERS, 0.01)
        assertEquals(120.0, ClusterGatingStateMachine.HIGHWAY_TRIGGER_SECONDS, 0.01)
        assertEquals(228.6, ClusterGatingStateMachine.SURFACE_TRIGGER_METERS, 0.01)
        assertEquals(25.0, ClusterGatingStateMachine.SURFACE_TRIGGER_SECONDS, 0.01)

        val highwayStep = NavStepPreview(
            instruction = "Take exit 12B toward I-75 North",
            roadName = "I-75 N",
            distanceMeters = 6_500, // ~4.04 mi
            remainingMeters = 30_000,
            remainingSeconds = 1_100,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "12B",
            isHighwayRoad = true
        )

        // Outside both 3.0 mi and 120s (6,500m at 30 m/s = 216.7s) -> OFF
        val smDist = ClusterGatingStateMachine()
        assertFalse(
            smDist.evaluate(
                ClusterGatingInput(
                    mode = ClusterTbtMode.SMART_HYBRID_GATED,
                    hasActiveDestination = true,
                    isTripCompleted = false,
                    step = highwayStep,
                    currentSpeedMps = 30.0,
                    drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
                )
            ).shouldBeActive
        )

        // Inside 3.0 mi (4,600m = 2.86 mi, 230s at 20 m/s) -> ON via highway_distance_3_0mi
        val hwyDistOn = smDist.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = highwayStep.copy(distanceMeters = 4_600),
                currentSpeedMps = 20.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertTrue(hwyDistOn.shouldBeActive)
        assertEquals("highway_distance_3_0mi", hwyDistOn.triggerReason)

        // Outside 3.0 mi (5,200m = 3.23 mi) but inside 120s at 45 m/s (115.6s) -> ON via highway_time_120s
        val smTime = ClusterGatingStateMachine()
        val hwyTimeOn = smTime.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = highwayStep.copy(distanceMeters = 5_200),
                currentSpeedMps = 45.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertTrue(hwyTimeOn.shouldBeActive)
        assertEquals("highway_time_120s", hwyTimeOn.triggerReason)

        // Hysteresis latch holds if highway speed drops while on the same maneuver
        val hwyLatched = smTime.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = highwayStep.copy(distanceMeters = 5_000),
                currentSpeedMps = 18.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.HIGHWAY
            )
        )
        assertTrue(hwyLatched.shouldBeActive)
        assertEquals("hysteresis_latched", hwyLatched.triggerReason)

        // Surface street remains strictly 750 ft (228.6m) or 25s
        val surfaceStep = NavStepPreview(
            instruction = "Turn right onto Woodward Ave",
            roadName = "Woodward Ave",
            distanceMeters = 400, // 1,312 ft > 750 ft
            remainingMeters = 3_200,
            remainingSeconds = 240,
            maneuverDirection = ManeuverDirection.RIGHT,
            isHighwayRoad = false
        )
        val smSurface = ClusterGatingStateMachine()
        assertFalse(
            smSurface.evaluate(
                ClusterGatingInput(
                    mode = ClusterTbtMode.SMART_HYBRID_GATED,
                    hasActiveDestination = true,
                    isTripCompleted = false,
                    step = surfaceStep,
                    currentSpeedMps = 12.0, // 33.3s > 25s
                    drivingEnvironmentMode = DrivingEnvironmentMode.CITY
                )
            ).shouldBeActive
        )
        val surfaceOn = smSurface.evaluate(
            ClusterGatingInput(
                mode = ClusterTbtMode.SMART_HYBRID_GATED,
                hasActiveDestination = true,
                isTripCompleted = false,
                step = surfaceStep.copy(distanceMeters = 225), // <= 750 ft
                currentSpeedMps = 8.0,
                drivingEnvironmentMode = DrivingEnvironmentMode.CITY
            )
        )
        assertTrue(surfaceOn.shouldBeActive)
        assertEquals("surface_distance_750ft", surfaceOn.triggerReason)
    }

    // ── 4. Android Auto Location Finder Parity & 30-Second Motion Auto-Start ──────────────

    @Test
    fun `DestinationSearchScreen enforces ConstraintManager row limit and CarUxRestrictions keyboard gating`() {
        val favorites = listOf(
            FavoriteDestination(
                id = "fav_home",
                label = "Home",
                slotType = FavoriteSlotType.HOME,
                destination = RouteDestination("p_home", "Home", "100 Main St", 42.33, -83.05)
            ),
            FavoriteDestination(
                id = "fav_work",
                label = "Work",
                slotType = FavoriteSlotType.WORK,
                destination = RouteDestination("p_work", "Work", "200 Oak Rd", 42.31, -83.21)
            )
        )
        val recents = (1..6).map { i ->
            RouteDestination("p_rec_$i", "Recent Place $i", "${i}00 Elm Ave", 42.3 + i * 0.01, -83.1)
        }
        val etas = mapOf(
            "fav_home" to FavoriteEtaSummary(
                favoriteId = "fav_home",
                travelTimeSeconds = 960,
                trafficDelaySeconds = 120,
                distanceMeters = 14_484,
                updatedAtMs = System.currentTimeMillis()
            )
        )

        // Parked: keyboard enabled, maxListItems=4 enforces ConstraintManager cap across favorites + recents
        val parkedTemplate = DestinationSearchScreen.buildSearchTemplate(
            context = appContext,
            currentQuery = "",
            isLoading = false,
            isListening = false,
            statusMessage = "Ready",
            recentDestinations = recents,
            suggestions = emptyList(),
            onVoiceClick = {},
            onSearchTextChanged = {},
            onSearchSubmitted = {},
            onRecentClick = {},
            onSuggestionClick = {},
            favoriteDestinations = favorites,
            favoriteEtas = etas,
            maxListItems = 4,
            isKeyboardRestricted = false
        )
        assertTrue("Parked mode should open keyboard by default", parkedTemplate.isShowKeyboardByDefault)
        assertEquals("Row list must obey ConstraintManager cap of 4", 4, parkedTemplate.itemList!!.items.size)
        assertEquals("Voice", parkedTemplate.actionStrip!!.actions.first().title.toString())

        // Driving (> 5 mph): keyboard suppressed by default, Voice remains available, live suggestions cap respected
        val suggestions = (1..8).map { i ->
            DestinationSuggestion(
                placeId = "sug_$i",
                primaryText = "Coffee Shop $i",
                secondaryText = "${i}01 Woodward Ave",
                lat = 42.34,
                lng = -83.05,
                distanceMeters = i * 500
            )
        }
        val drivingTemplate = DestinationSearchScreen.buildSearchTemplate(
            context = appContext,
            currentQuery = "coffee",
            isLoading = false,
            isListening = false,
            statusMessage = "Driving",
            recentDestinations = recents,
            suggestions = suggestions,
            onVoiceClick = {},
            onSearchTextChanged = {},
            onSearchSubmitted = {},
            onRecentClick = {},
            onSuggestionClick = {},
            maxListItems = 3,
            isKeyboardRestricted = true
        )
        assertFalse("Driving mode must suppress default keyboard", drivingTemplate.isShowKeyboardByDefault)
        assertEquals(3, drivingTemplate.itemList!!.items.size)
        assertEquals("Voice", drivingTemplate.actionStrip!!.actions.first().title.toString())

        // Speed threshold check for isKeyboardRestrictedNow
        assertFalse(DestinationSearchScreen.isKeyboardRestrictedNow(speedMph = 0.0))
        assertFalse(DestinationSearchScreen.isKeyboardRestrictedNow(speedMph = 5.0))
        assertTrue(DestinationSearchScreen.isKeyboardRestrictedNow(speedMph = 5.5))
    }

    @Test
    fun `RouteOverviewAutoStartController counts down 30s above 5 mph, resets on alt tap, and auto-starts`() {
        val controller = RouteOverviewAutoStartController()
        val t0 = 1_000_000L

        val initial = controller.enterOverview()
        assertTrue(initial.isOverviewActive)
        assertFalse(initial.isCountingDown)
        assertEquals("Go", initial.formatGoButtonLabel())

        // Parked or rolling <= 5 mph stays idle indefinitely
        val idle = controller.onTick(speedMph = 5.0, nowMs = t0 + 5_000L)
        assertFalse(idle.isCountingDown)
        assertFalse(idle.shouldAutoStartNow)
        assertEquals("Go", idle.formatGoButtonLabel())

        // Speed exceeds 5 mph -> countdown begins at 30s
        val started = controller.onTick(speedMph = 6.2, nowMs = t0 + 10_000L)
        assertTrue(started.isCountingDown)
        assertEquals(30, started.remainingSeconds)
        assertEquals("Go (30s)", started.formatGoButtonLabel())

        // 6 seconds later -> "Go (24s)"
        val tick6 = controller.onTick(speedMph = 18.0, nowMs = t0 + 16_000L)
        assertTrue(tick6.isCountingDown)
        assertEquals(24, tick6.remainingSeconds)
        assertEquals("Go (24s)", tick6.formatGoButtonLabel())

        // User taps an alternative route -> cancels/resets timer back to "Go"
        val resetSnap = controller.onUserInteractedWithAlternatives()
        assertTrue(resetSnap.isOverviewActive)
        assertFalse(resetSnap.isCountingDown)
        assertEquals("Go", resetSnap.formatGoButtonLabel())

        // Still moving > 5 mph on next tick -> starts fresh 30-second countdown
        val restarted = controller.onTick(speedMph = 20.0, nowMs = t0 + 17_000L)
        assertTrue(restarted.isCountingDown)
        assertEquals(30, restarted.remainingSeconds)
        assertEquals("Go (30s)", restarted.formatGoButtonLabel())

        // 29 seconds after restart -> still 1s left
        val tick29 = controller.onTick(speedMph = 22.0, nowMs = t0 + 46_000L)
        assertTrue(tick29.isCountingDown)
        assertEquals(1, tick29.remainingSeconds)
        assertEquals("Go (1s)", tick29.formatGoButtonLabel())
        assertFalse(tick29.shouldAutoStartNow)

        // 30 seconds after restart -> auto-starts navigation
        val fired = controller.onTick(speedMph = 22.0, nowMs = t0 + 47_000L)
        assertTrue(fired.shouldAutoStartNow)
        assertFalse(fired.isOverviewActive)
        assertFalse(fired.isCountingDown)
    }

    @Test
    fun `AutoRouteOverviewOverlayView renders delta chips, countdown Go button, and hit-tests cleanly`() {
        val dest = RouteDestination("dest_ann_arbor", "Ann Arbor", "100 State St, Ann Arbor, MI", 42.2808, -83.7430)
        val alt0 = OpenRoutePlan(
            destination = dest,
            points = listOf(LatLngPoint(42.32, -83.18), LatLngPoint(42.28, -83.74)),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Merge onto I-94 W",
                    roadName = "I-94 W",
                    maneuverLat = 42.32,
                    maneuverLng = -83.18,
                    distanceMeters = 45_000,
                    durationSeconds = 1_800,
                    maneuverDirection = ManeuverDirection.STRAIGHT
                )
            ),
            totalDistanceMeters = 45_000,
            totalDurationSeconds = 1_800, // 30 min
            routeSummary = "I-94 W"
        )
        val alt1 = alt0.copy(
            totalDistanceMeters = 48_280,
            totalDurationSeconds = 2_100, // 35 min (+5 min)
            routeSummary = "M-14 W"
        )

        val view = AutoRouteOverviewOverlayView(appContext)
        view.updateState(
            destination = dest,
            alternatives = listOf(alt0, alt1),
            selectedIndex = 0,
            autoStartSnapshot = RouteOverviewAutoStartController.Snapshot(
                isOverviewActive = true,
                isCountingDown = true,
                remainingSeconds = 24
            ),
            isNight = true
        )

        assertEquals("Ann Arbor", view.destinationText)
        assertEquals("Go (24s)", view.goButtonText)
        assertEquals(2, view.routeChipCount)
        assertTrue(view.subtitleText.contains("30 min"))

        view.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST)
        )
        view.layout(0, 0, 900, view.measuredHeight)

        // Rightmost corner hits Go
        val goHit = view.hitTest(screenX = 850f, screenY = view.measuredHeight / 2f)
        assertEquals(RouteOverviewOverlayHit.Go, goHit)
    }

    @Test
    fun `openRouteOverviewPreview preserves active WzSabre alerts and transitions cleanly on Go or Cancel`() {
        val livePolice = RoadAlert(
            id = "wz_police_overview_1",
            type = SabreAlertType.POLICE,
            label = "Police Reported",
            description = "Police on I-94 W",
            lat = 42.30,
            lng = -83.40,
            timestampSec = System.currentTimeMillis() / 1000L,
            distanceMiles = 0.75,
            roadName = "I-94 W"
        )
        RadarAppState.updateSabreAlerts(listOf(livePolice), listOf(livePolice), FilterMode.ROUTE_CORRIDOR)

        val dest = RouteDestination("dest_preview", "Downtown Detroit", "Campus Martius", 42.3314, -83.0458)
        RadarAppState.openRouteOverviewPreview(appContext, dest)

        assertEquals(dest.placeId, RadarAppState.routeOverviewPendingDestination.value?.placeId)
        assertEquals(dest.placeId, RadarAppState.activeDestination.value?.placeId)
        assertEquals(
            "Active WzSabre alerts must remain visible on Route Overview map",
            1,
            RadarAppState.filteredSabreAlerts.value.size
        )

        // Commit via Go -> clears pending preview while keeping activeDestination active
        RadarAppState.commitRouteOverviewToActiveNavigation()
        assertNull(RadarAppState.routeOverviewPendingDestination.value)
        assertEquals(dest.placeId, RadarAppState.activeDestination.value?.placeId)

        // Opening again and canceling clears both preview and activeDestination
        RadarAppState.openRouteOverviewPreview(appContext, dest)
        RadarAppState.cancelRouteOverviewPreview()
        assertNull(RadarAppState.routeOverviewPendingDestination.value)
        assertNull(RadarAppState.activeDestination.value)
    }

    private fun findSourceFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val parent = File("..", relativePath)
        if (parent.exists()) return parent
        return direct
    }
}
