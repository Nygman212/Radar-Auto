package com.example

import android.content.Context
import android.location.Location
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoFasterRoutePromptView
import com.example.auto.CarNavigationTemplateHelper
import com.example.auto.HotspotCountdownAlertView
import com.example.auto.NyTrafficDelayLevel
import com.example.auto.RadarNavScreen
import com.example.auto.RiskCircleBadgeView
import com.example.auto.TrafficStatusBoxView
import com.example.auto.TurnManeuverHudView
import com.example.service.EtaStabilizer
import com.example.service.NavigatorHolder
import com.example.service.TomTomRoutingClient
import com.example.state.FasterRouteOffer
import com.example.state.HeatMapCluster
import com.example.state.LaneDirection
import com.example.state.LaneGuidanceOption
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RouteDestination
import com.example.state.UpcomingHotspotAlert
import com.example.trip.TripSessionTracker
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
class NavigationHudUpdateSpecTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        RadarAppState.dismissFasterRouteOffer()
        RadarAppState.updateActiveHotspotAlert(null)
        RadarAppState.stopNavigation(markTripEnded = false)
    }

    // ── 1.1 & 1.5 & 2.1: Turn Banner current road, End Trip quick action, and Highway Exit badge ──

    @Test
    fun `TurnManeuverHudView renders prominent current road below progress bar, highway exit badge, and End Trip button`() {
        val turnView = TurnManeuverHudView(context)
        val highwayExitStep = NavStepPreview(
            instruction = "Take exit 14B toward Southern State Pkwy",
            roadName = "Southern State Pkwy",
            distanceMeters = 1_200,
            remainingMeters = 18_500,
            remainingSeconds = 1_140,
            trafficDelaySeconds = 240,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            exitNumber = "14B",
            isHighwayRoad = true,
            stepInitialDistanceMeters = 2_400
        )

        turnView.updateManeuver(
            step = highwayExitStep,
            isNight = true,
            bearingDeg = 85.0,
            currentRoadName = "Meadowbrook State Pkwy"
        )

        // 1.1: Current road name is visible in larger, high-contrast typography inside Turn Banner
        assertTrue(turnView.isCurrentRoadVisible)
        assertEquals("Meadowbrook State Pkwy", turnView.currentRoadText)
        assertTrue(
            "Current road name should be >= 18sp for driving glanceability (actual=${turnView.currentRoadTextSizeSp})",
            turnView.currentRoadTextSizeSp >= 18f
        )

        // 2.1: Highway exit badge shown prominently on highway exit maneuver
        assertTrue(turnView.isExitBadgeVisible)
        assertEquals("EXIT 14B", turnView.exitBadgeText)
        val carCue = CarNavigationTemplateHelper.buildFormattedStepCue(highwayExitStep)
        assertTrue("Car cue should include Exit 14B, was: $carCue", carCue.startsWith("Exit 14B"))

        // 1.5: End Trip quick-action button is visible and hit-testable
        assertTrue(turnView.isEndTripButtonVisible)
        assertEquals("END TRIP", turnView.endTripButtonText)
        val wSpec = View.MeasureSpec.makeMeasureSpec(368, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.AT_MOST)
        turnView.measure(wSpec, hSpec)
        turnView.layout(0, 0, turnView.measuredWidth, turnView.measuredHeight)
        assertTrue(
            "Tapping right-bottom area of TurnManeuverHudView must hit END TRIP button",
            turnView.hitTestEndTripButtonLocal(
                localX = turnView.measuredWidth - 36f,
                localY = turnView.measuredHeight - 24f
            )
        )

        // 2.1: Non-highway turn gracefully omits exit badge
        val surfaceTurn = highwayExitStep.copy(
            instruction = "Turn left onto Main St",
            roadName = "Main St",
            maneuverDirection = ManeuverDirection.LEFT,
            exitNumber = null,
            isHighwayRoad = false
        )
        turnView.updateManeuver(surfaceTurn, isNight = false, currentRoadName = "Broadway")
        assertFalse("Exit badge must hide when no exit number applies", turnView.isExitBadgeVisible)
        assertEquals("", turnView.exitBadgeText)
        assertEquals("Broadway", turnView.currentRoadText)
    }

    // ── 1.2: Right-Align Top Status Boxes ──

    @Test
    fun `computeFlushRightMarginPx flush-aligns top boxes to right bezel without stableArea dead space`() {
        val density = 2f
        // Full-width visibleArea (no right-side dock) -> flush 8dp (16px) bezel margin, NOT ~96dp!
        assertEquals(
            16,
            RadarNavScreen.computeFlushRightMarginPx(
                surfaceWidth = 1280,
                visibleAreaRight = 1280,
                density = density
            )
        )
        // Before visibleArea callback (right == 0) -> flush 8dp (16px) bezel margin
        assertEquals(
            16,
            RadarNavScreen.computeFlushRightMarginPx(
                surfaceWidth = 1280,
                visibleAreaRight = 0,
                density = density
            )
        )
        // Right-hand-drive system dock occupying rightmost 80px -> respects dock + 8dp bezel pad
        assertEquals(
            96,
            RadarNavScreen.computeFlushRightMarginPx(
                surfaceWidth = 1280,
                visibleAreaRight = 1200,
                density = density
            )
        )
    }

    // ── 1.3: Circular Risk Indicator Badge with Dynamic Color Intensity ──

    @Test
    fun `RiskCircleBadgeView renders numeric score and ramps color intensity with risk level`() {
        val badge = RiskCircleBadgeView(context)
        badge.updateRisk(score = 12, isNight = true)
        val lowStyle = badge.activeStyle
        assertEquals(12, badge.displayedScore)

        badge.updateRisk(score = 52, isNight = true)
        val midStyle = badge.activeStyle
        assertEquals(52, badge.displayedScore)

        badge.updateRisk(score = 92, isNight = true)
        val highStyle = badge.activeStyle
        assertEquals(92, badge.displayedScore)

        assertEquals(255, lowStyle.fillAlpha)
        assertEquals(255, midStyle.fillAlpha)
        assertEquals(255, highStyle.fillAlpha)
        assertTrue(
            "Ring thickness must scale up with higher risk (${lowStyle.ringWidthDp} < ${midStyle.ringWidthDp} < ${highStyle.ringWidthDp})",
            lowStyle.ringWidthDp < midStyle.ringWidthDp && midStyle.ringWidthDp < highStyle.ringWidthDp
        )
        assertTrue("Fill hue/color must shift between low, mid, and critical risk", lowStyle.fillColor != midStyle.fillColor && midStyle.fillColor != highStyle.fillColor)
    }

    // ── 1.4: NY-Calibrated Traffic Status Box (0-3 Green, 4-10 Yellow, 11+ Red) ──

    @Test
    fun `TrafficStatusBoxView classifies NY traffic thresholds accurately and formats +X min`() {
        val box = TrafficStatusBoxView(context)

        // 0 to 3 minutes -> GREEN
        for (mins in 0..3) {
            box.updateTrafficDelay(delaySeconds = mins * 60, isNight = true)
            assertEquals("+$mins min", box.displayedDelayText)
            assertEquals("Expected GREEN for $mins min", NyTrafficDelayLevel.GREEN, box.currentLevel)
        }

        // 4 to 10 minutes -> YELLOW
        for (mins in 4..10) {
            box.updateTrafficDelay(delaySeconds = mins * 60, isNight = true)
            assertEquals("+$mins min", box.displayedDelayText)
            assertEquals("Expected YELLOW for $mins min", NyTrafficDelayLevel.YELLOW, box.currentLevel)
        }

        // 11+ minutes -> RED
        for (mins in listOf(11, 15, 32)) {
            box.updateTrafficDelay(delaySeconds = mins * 60, isNight = false)
            assertEquals("+$mins min", box.displayedDelayText)
            assertEquals("Expected RED for $mins min", NyTrafficDelayLevel.RED, box.currentLevel)
        }
    }

    // ── 1.5: End Trip Early Preserves Radar Monitoring & Active Session ──

    @Test
    fun `endActiveRouteEarly terminates route guidance without ending driving session or triggering exit`() {
        val dest = RouteDestination("dest_sidequest", "JFK Airport", "Queens, NY", 40.6413, -73.7781)
        RadarAppState.startNavigation(dest)
        assertNotNull(RadarAppState.activeDestination.value)

        RadarAppState.endActiveRouteEarly()

        assertNull("Active destination must clear immediately", RadarAppState.activeDestination.value)
        assertNull("Active turn preview must clear", RadarAppState.navStepPreview.value)
        assertNull("Faster route prompt must dismiss on early end", RadarAppState.fasterRouteOffer.value)
        assertFalse("Early End Trip must NOT mark app tripCompleted/exit", RadarAppState.tripCompleted.value)
    }

    // ── 2.2: Distance-Based Lane Guidance Thresholds (1.5 mi highway / 750 ft surface) ──

    @Test
    fun `lane guidance appears at 1_5 miles on highways and 750 feet on surface streets`() {
        val lanes = listOf(
            LaneGuidanceOption(listOf(LaneDirection.STRAIGHT), isRecommended = false),
            LaneGuidanceOption(listOf(LaneDirection.SLIGHT_RIGHT), isRecommended = true)
        )
        val turnView = TurnManeuverHudView(context)

        // Highway: 1.5 miles = 2,414 m -> visible at 2,414 m, hidden at 2,450 m
        val hwyVisible = NavStepPreview(
            instruction = "Take exit 14B",
            roadName = "I-495 E",
            distanceMeters = 2_414,
            remainingMeters = 10_000,
            remainingSeconds = 600,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT,
            laneGuidance = lanes,
            isHighwayRoad = true
        )
        turnView.updateManeuver(hwyVisible, isNight = true)
        assertTrue("Highway lanes must appear at 1.5 miles (2,414m)", turnView.isLaneGuidanceVisible)
        assertEquals(2, turnView.renderedLaneCount)

        turnView.updateManeuver(hwyVisible.copy(distanceMeters = 2_450), isNight = true)
        assertFalse("Highway lanes must stay hidden beyond 1.5 miles", turnView.isLaneGuidanceVisible)

        // Surface street: 750 ft = 229 m -> visible at 229 m, hidden at 240 m
        val surfaceStep = hwyVisible.copy(
            instruction = "Turn right onto Northern Blvd",
            roadName = "Northern Blvd",
            distanceMeters = 229,
            maneuverDirection = ManeuverDirection.RIGHT,
            isHighwayRoad = false
        )
        turnView.updateManeuver(surfaceStep, isNight = true)
        assertTrue("Surface street lanes must appear at 750 ft (229m)", turnView.isLaneGuidanceVisible)

        turnView.updateManeuver(surfaceStep.copy(distanceMeters = 240), isNight = true)
        assertFalse("Surface street lanes must stay hidden beyond 750 ft", turnView.isLaneGuidanceVisible)
    }

    // ── 3.1: Best-Practice ETA (Live + Historical Traffic) & TomTom URL + Parsing ──

    @Test
    fun `TomTom routing URL requests live plus historical traffic and parser extracts exit numbers, motorway sections, and separated traffic delay`() {
        val origin = LatLngPoint(40.7580, -73.9855)
        val dest = RouteDestination("dest_ny", "JFK", "Queens, NY", 40.6413, -73.7781)
        val url = TomTomRoutingClient.buildRoutingUrl(origin, dest, apiKey = "test_key")

        assertTrue(url.contains("traffic=true"))
        assertTrue(url.contains("departAt=now"))
        assertTrue(url.contains("computeTravelTimeFor=all"))
        assertTrue(url.contains("sectionType=lanes"))
        assertTrue(url.contains("sectionType=motorway"))
        assertTrue(url.contains("sectionType=traffic"))

        val json = """
            {
              "routes": [
                {
                  "summary": {
                    "lengthInMeters": 24000,
                    "travelTimeInSeconds": 2100,
                    "trafficDelayInSeconds": 540,
                    "noTrafficTravelTimeInSeconds": 1560,
                    "historicTrafficTravelTimeInSeconds": 1800,
                    "liveTrafficIncidentsTravelTimeInSeconds": 2100
                  },
                  "legs": [
                    {
                      "points": [
                        {"latitude": 40.7580, "longitude": -73.9855},
                        {"latitude": 40.7100, "longitude": -73.8500},
                        {"latitude": 40.6413, "longitude": -73.7781}
                      ]
                    }
                  ],
                  "sections": [
                    {"sectionType": "MOTORWAY", "startPointIndex": 0, "endPointIndex": 2},
                    {"sectionType": "TRAFFIC", "startPointIndex": 1, "endPointIndex": 2, "delayInSeconds": 540}
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "maneuver": "TAKE_EXIT",
                        "exitNumber": "14B",
                        "routeOffsetInMeters": 12000,
                        "travelTimeInSeconds": 900,
                        "street": "Van Wyck Expy",
                        "roadNumbers": ["I-678"],
                        "message": "Take exit 14B toward JFK Airport",
                        "point": {"latitude": 40.7100, "longitude": -73.8500}
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val plans = TomTomRoutingClient.parseTomTomRoutesJson(json, dest, origin)
        assertEquals(1, plans.size)
        val plan = plans.first()
        assertEquals(2100, plan.totalDurationSeconds)
        assertEquals(1560, plan.noTrafficDurationSeconds)
        assertEquals(1800, plan.historicDurationSeconds)
        assertEquals(2100, plan.liveTrafficIncidentsDurationSeconds)
        assertEquals(540, plan.trafficDelaySeconds)
        assertEquals(1, plan.motorwayPointRanges.size)
        assertEquals(1, plan.trafficSections.size)
        assertEquals("14B", plan.steps.first().exitNumber)
        assertTrue(plan.steps.first().isHighwayApproach)

        // Verify EtaStabilizer stays anchored to traffic-aware duration instead of instant speed drift
        val stabilizer = EtaStabilizer()
        val firstEta = stabilizer.stabilizeTrafficAwareSeconds(routedRemainingSeconds = 2100, remainingMeters = 24_000.0)
        assertEquals(2100, firstEta)
        // Brief standstill/slowdown shouldn't explode ETA when TomTom traffic-aware duration is 2040s
        val stabilized = stabilizer.stabilizeTrafficAwareSeconds(routedRemainingSeconds = 2040, remainingMeters = 23_500.0)
        assertTrue("Stabilized ETA should track TomTom traffic duration cleanly ($stabilized)", stabilized in 2040..2100)
    }

    // ── 3.2: 5-Minute Faster-Route Polling & Silent Prompt with 30s Auto-Dismiss ──

    @Test
    fun `faster route poll runs every 5 minutes, requires at least 3 min savings, renders silent lower-left prompt, and expires after 30s`() {
        assertEquals(300_000L, NavigatorHolder.TRAFFIC_REEVAL_INTERVAL_MS)
        assertEquals(180, NavigatorHolder.TRAFFIC_MIN_SAVINGS_SECONDS)
        assertEquals(30_000L, FasterRouteOffer.AUTO_DISMISS_MS)

        val candidatePlan = OpenRoutePlan(
            destination = RouteDestination("dest_1", "Brooklyn", "NY", 40.6782, -73.9442),
            points = listOf(LatLngPoint(40.75, -73.98), LatLngPoint(40.6782, -73.9442)),
            steps = emptyList(),
            totalDistanceMeters = 15_000,
            totalDurationSeconds = 1_200,
            trafficDelaySeconds = 60,
            noTrafficDurationSeconds = 1_140
        )

        val t0 = 1_750_000_000_000L
        val offer = FasterRouteOffer(
            id = "offer_1",
            candidatePlan = candidatePlan,
            alternatives = listOf(candidatePlan),
            savedSeconds = 360, // 6 minutes saved
            createdAtMs = t0,
            expiresAtMs = t0 + FasterRouteOffer.AUTO_DISMISS_MS
        )
        assertEquals(6, offer.savedMinutes)
        assertFalse(offer.isExpired(nowMs = t0 + 29_999L))
        assertTrue(offer.isExpired(nowMs = t0 + 30_000L))

        val promptView = AutoFasterRoutePromptView(context)
        promptView.updateOffer(offer, isNight = true)
        assertEquals("Faster route found - press to switch", promptView.promptText)
        assertEquals("(-6 min)", promptView.savingsText)

        // Tap dispatches immediate AcceptFasterRoute command on the typed command bus
        var acceptTriggered = false
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.AcceptFasterRoute) acceptTriggered = true
            }
        }
        try {
            RadarAppState.updateFasterRouteOffer(offer)
            assertNotNull(RadarAppState.fasterRouteOffer.value)

            RadarAppState.requestAcceptFasterRouteOffer()
            assertTrue("Tapping faster route box must dispatch AcceptFasterRoute command", acceptTriggered)
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    // ── 3.3: Average Speed Calculation Audit & Fix ──

    @Test
    fun `TripSessionTracker computes accurate total-trip average speed including stops while rejecting GPS outages, poor accuracy, and teleport glitches`() {
        val tracker = TripSessionTracker()
        val t0 = 1_750_000_000_000L
        tracker.startSession(nowMs = t0, destination = "Long Island")

        // Phase 1: Drive 1,609.344 m (~1.0 mile) north in 60 seconds (60 mph) using 10s fixes
        val degPerMileLat = 1609.344 / 111_132.0
        for (i in 0..6) {
            val loc = Location("gps").apply {
                latitude = 40.7000 + (i / 6.0) * degPerMileLat
                longitude = -73.9000
                accuracy = 6f
                speed = 26.82f // 60 mph
            }
            tracker.onLocationSample(loc, nowMs = t0 + i * 10_000L)
        }
        val afterMove = tracker.snapshot(nowMs = t0 + 60_000L)
        assertEquals(1.0, afterMove.distanceMiles, 0.05)
        assertEquals(60.0, afterMove.averageSpeedMph, 3.0)

        // Phase 2: Stopped at traffic light for 60 seconds (live GPS ticks every 10s with minor 1.5m jitter)
        // Total trip average INCLUDING stops should drop from ~60 mph to ~30 mph!
        val stopLat = 40.7000 + degPerMileLat
        for (i in 1..6) {
            val loc = Location("gps").apply {
                latitude = stopLat + (if (i % 2 == 0) 0.00001 else 0.0) // ~1.1m parked jitter
                longitude = -73.9000
                accuracy = 8f
                speed = 0f
            }
            tracker.onLocationSample(loc, nowMs = t0 + 60_000L + i * 10_000L)
        }
        val afterStop = tracker.snapshot(nowMs = t0 + 120_000L)
        assertEquals("Parked GPS jitter must not add phantom distance", afterMove.distanceMiles, afterStop.distanceMiles, 0.01)
        assertEquals("Total trip average including 60s stop must be ~30 mph", 30.0, afterStop.averageSpeedMph, 2.5)

        // Phase 3: Poor accuracy fix (> 50m) must be ignored completely
        val poorFix = Location("gps").apply {
            latitude = stopLat + 0.05
            longitude = -73.9000
            accuracy = 120f
            speed = 20f
        }
        tracker.onLocationSample(poorFix, nowMs = t0 + 125_000L)
        assertEquals(afterStop.distanceMiles, tracker.snapshot(nowMs = t0 + 125_000L).distanceMiles, 0.01)

        // Phase 4: Tunnel GPS outage (> 30s gap, e.g. 90s gap) must be excluded from both distance & active duration
        val postTunnelFix = Location("gps").apply {
            latitude = stopLat + 0.02
            longitude = -73.9000
            accuracy = 8f
            speed = 25f
        }
        val afterTunnel = tracker.onLocationSample(postTunnelFix, nowMs = t0 + 210_000L)
        assertEquals("GPS outage gap must not dilute average speed", 30.0, afterTunnel.averageSpeedMph, 2.5)
    }

    // ── 4.1: Silent Visual Flashing Hotspot Alert with Live Countdown in Feet ──

    @Test
    fun `HotspotCountdownAlertView displays flashing alert with live feet countdown and stops flashing when passed`() {
        val cluster = HeatMapCluster(
            id = "hot_1",
            centerLat = 40.7580,
            centerLng = -73.9855,
            roadName = "LIE Eastbound",
            encounterCount = 5,
            threatScore = 82.0,
            dominantBand = RadarBand.KA,
            dominantFrequencyGhz = 34.7,
            dominantTags = emptyList(),
            peakHoursSummary = "8 AM - 10 AM",
            latestAiExplanation = null,
            encounters = emptyList()
        )
        val view = HotspotCountdownAlertView(context)
        assertEquals(2_640, HotspotCountdownAlertView.APPROACH_THRESHOLD_FEET)

        view.visibility = View.VISIBLE
        view.updateAlert(
            UpcomingHotspotAlert(cluster = cluster, distanceMeters = 2_450.0 / 3.2808399),
            isNight = true
        )
        assertEquals("HOTSPOT AHEAD", view.headerText)
        assertEquals("0.5 mi", view.countdownText)
        assertTrue(view.subtitleText.contains("Ka"))
        assertTrue(view.subtitleText.contains("LIE Eastbound"))
        assertTrue("Flashing animation should run while visible", view.isFlashingActive)

        // Live GPS countdown shrinks smoothly as vehicle approaches
        view.updateAlert(
            UpcomingHotspotAlert(cluster = cluster, distanceMeters = 420.0 / 3.2808399),
            isNight = true
        )
        assertEquals("420 ft", view.countdownText)

        // Once passed, alert hides and stops flashing
        view.visibility = View.GONE
        assertFalse("Flashing animation must stop when hidden/passed", view.isFlashingActive)
    }
}
