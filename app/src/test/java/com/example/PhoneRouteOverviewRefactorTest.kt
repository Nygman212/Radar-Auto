package com.example

import android.app.Application
import android.graphics.Color
import android.location.Location
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.phone.NavigateScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.RouteOverviewGeometry
import com.example.phone.RouteOverviewMarkerDrawables
import com.example.service.NavigatorHolder
import com.example.service.TomTomRoutingClient
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RouteDestination
import com.example.state.RouteTrafficSection
import com.example.ui.theme.RadarHudTheme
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
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneRouteOverviewRefactorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val destination = RouteDestination(
        placeId = "dest_sf_airport",
        name = "SFO International Airport",
        address = "San Francisco, CA",
        lat = 37.6213,
        lng = -122.3790
    )

    @Before
    fun setUp() {
        NavigatorHolder.cleanup()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.endActiveRouteEarly()
    }

    @After
    fun tearDown() {
        NavigatorHolder.cleanup()
        RadarAppState.endActiveRouteEarly()
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun tomTomRoutingUrlRequestsThreeAlternativesAndParsesAllRoutes() {
        val origin = LatLngPoint(37.7749, -122.4194)
        val url = TomTomRoutingClient.buildRoutingUrl(
            origin = origin,
            destination = destination,
            apiKey = "test_key"
        )
        assertTrue("Expected maxAlternatives=3 in URL: $url", url.contains("maxAlternatives=3"))

        val json = """
            {
              "routes": [
                {
                  "summary": {"lengthInMeters": 22000, "travelTimeInSeconds": 1680, "trafficDelayInSeconds": 120},
                  "legs": [{"points": [{"latitude": 37.7749, "longitude": -122.4194}, {"latitude": 37.7000, "longitude": -122.4000}, {"latitude": 37.6213, "longitude": -122.3790}]}]
                },
                {
                  "summary": {"lengthInMeters": 24500, "travelTimeInSeconds": 1920, "trafficDelayInSeconds": 240},
                  "legs": [{"points": [{"latitude": 37.7749, "longitude": -122.4194}, {"latitude": 37.7100, "longitude": -122.4500}, {"latitude": 37.6213, "longitude": -122.3790}]}]
                },
                {
                  "summary": {"lengthInMeters": 23000, "travelTimeInSeconds": 1680, "trafficDelayInSeconds": 60},
                  "legs": [{"points": [{"latitude": 37.7749, "longitude": -122.4194}, {"latitude": 37.6900, "longitude": -122.3500}, {"latitude": 37.6213, "longitude": -122.3790}]}]
                },
                {
                  "summary": {"lengthInMeters": 26000, "travelTimeInSeconds": 2100, "trafficDelayInSeconds": 300},
                  "legs": [{"points": [{"latitude": 37.7749, "longitude": -122.4194}, {"latitude": 37.7200, "longitude": -122.4700}, {"latitude": 37.6213, "longitude": -122.3790}]}]
                }
              ]
            }
        """.trimIndent()

        val plans = TomTomRoutingClient.parseTomTomRoutesJson(json, destination, origin)
        assertEquals(4, plans.size)
        assertEquals(1680, plans[0].totalDurationSeconds)
        assertEquals(1680, plans[1].totalDurationSeconds)
        assertEquals(1920, plans[2].totalDurationSeconds)
        assertEquals(2100, plans[3].totalDurationSeconds)
    }

    @Test
    fun formatAlternativeDeltaPillHandlesSlowerSameAndFaster() {
        val slower = RouteOverviewGeometry.formatAlternativeDeltaPill(
            altDurationSeconds = 32 * 60,
            activeDurationSeconds = 28 * 60
        )
        assertEquals("+4 min", slower.text)
        assertFalse(slower.text.contains("("))
        assertFalse(slower.isFaster)
        assertFalse(slower.isSameEta)

        val same = RouteOverviewGeometry.formatAlternativeDeltaPill(
            altDurationSeconds = 28 * 60,
            activeDurationSeconds = 28 * 60
        )
        assertEquals("Same", same.text)
        assertFalse(same.text.contains("("))
        assertTrue(same.isSameEta)
        assertFalse(same.isFaster)

        val faster = RouteOverviewGeometry.formatAlternativeDeltaPill(
            altDurationSeconds = 25 * 60,
            activeDurationSeconds = 28 * 60
        )
        assertEquals("-3 min", faster.text)
        assertFalse(faster.text.contains("("))
        assertTrue(faster.isFaster)
        assertFalse(faster.isSameEta)
    }

    @Test
    fun findDivergentCalloutPointPicksMaximallySeparatedInteriorCoordinate() {
        val active = listOf(
            LatLngPoint(37.77, -122.42),
            LatLngPoint(37.74, -122.41),
            LatLngPoint(37.70, -122.40),
            LatLngPoint(37.66, -122.39),
            LatLngPoint(37.62, -122.38)
        )
        val alt = listOf(
            LatLngPoint(37.77, -122.42),
            LatLngPoint(37.74, -122.43),
            LatLngPoint(37.70, -122.48), // Most divergent interior point
            LatLngPoint(37.66, -122.42),
            LatLngPoint(37.62, -122.38)
        )
        val anchor = RouteOverviewGeometry.findDivergentCalloutPoint(
            alternativePoints = alt,
            activePoints = active
        )
        assertNotNull(anchor)
        assertEquals(37.70, anchor!!.lat, 1e-4)
        assertEquals(-122.48, anchor.lng, 1e-4)
    }

    @Test
    fun computeCombinedBoundsSpansAllAlternativesOriginAndDestination() {
        val routeA = buildSamplePlan(
            summary = "US-101 S",
            durationSec = 1680,
            midLat = 37.70,
            midLng = -122.39
        )
        val routeB = buildSamplePlan(
            summary = "I-280 S",
            durationSec = 1920,
            midLat = 37.71,
            midLng = -122.49
        )
        val origin = LatLngPoint(37.7800, -122.4100)
        val bounds = RouteOverviewGeometry.computeCombinedBounds(
            routes = listOf(routeA, routeB),
            fallbackRoutePoints = emptyList(),
            origin = origin,
            destination = destination
        )
        assertNotNull(bounds)
        assertTrue(bounds!!.north >= 37.7800)
        assertTrue(bounds.south <= destination.lat)
        assertTrue(bounds.west <= -122.49)
        assertTrue(bounds.east >= destination.lng)
    }

    @Test
    fun selectRouteAlternativeImmediatelyPromotesRouteAndSyncsSharedStateForAndroidAuto() {
        val routeA = buildSamplePlan(
            summary = "US-101 S",
            durationSec = 1680,
            midLat = 37.70,
            midLng = -122.39,
            firstInstruction = "Merge onto US-101 South"
        )
        val routeB = buildSamplePlan(
            summary = "I-280 S",
            durationSec = 1920,
            midLat = 37.71,
            midLng = -122.49,
            firstInstruction = "Take I-280 South toward Daly City"
        )
        RadarAppState.updateActiveDestination(destination)
        NavigatorHolder.seedAlternativePlansForTest(listOf(routeA, routeB), selectedIndex = 0)

        assertEquals(0, RadarAppState.selectedRouteIndex.value)
        assertEquals(2, RadarAppState.routeAlternatives.value.size)
        assertEquals(routeA.points, RadarAppState.routePoints.value)
        assertEquals("Merge onto US-101 South", RadarAppState.navStepPreview.value?.instruction)

        // Tap alternative #1 -> immediately becomes primary and updates shared Android Auto state
        val switched = NavigatorHolder.selectRouteAlternative(1)
        assertTrue(switched)
        assertEquals(1, RadarAppState.selectedRouteIndex.value)
        assertEquals(routeB.points, RadarAppState.routePoints.value)
        assertEquals("Take I-280 South toward Daly City", RadarAppState.navStepPreview.value?.instruction)

        // Clearing active route early wipes alternatives without marking trip completed
        RadarAppState.endActiveRouteEarly()
        assertTrue(RadarAppState.routeAlternatives.value.isEmpty())
        assertEquals(0, RadarAppState.selectedRouteIndex.value)
        assertFalse(RadarAppState.tripCompleted.value)
    }

    @Test
    fun overviewMarkerDrawablesRenderNonEmptyStartDestinationAndDeltaPills() {
        val startBmp = RouteOverviewMarkerDrawables.createStartPinBitmap(density = 2f)
        assertTrue(startBmp.width >= 48 && startBmp.height >= 48)
        assertTrue(hasNonTransparentPixel(startBmp))

        val destBmp = RouteOverviewMarkerDrawables.createDestinationPinBitmap(density = 2f)
        assertTrue(destBmp.width >= 48 && destBmp.height >= 64)
        assertTrue(hasNonTransparentPixel(destBmp))

        val slowerPill = RouteOverviewGeometry.formatAlternativeDeltaPill(32 * 60, 28 * 60)
        val fasterPill = RouteOverviewGeometry.formatAlternativeDeltaPill(25 * 60, 28 * 60)
        val darkBmp = RouteOverviewMarkerDrawables.createDeltaCalloutPillBitmap(slowerPill, isDarkMap = true, density = 2f)
        val lightBmp = RouteOverviewMarkerDrawables.createDeltaCalloutPillBitmap(fasterPill, isDarkMap = false, density = 2f)
        assertTrue("Callout pill must provide >=48dp touch height", darkBmp.height >= 96)
        assertTrue(hasNonTransparentPixel(darkBmp))
        assertTrue(hasNonTransparentPixel(lightBmp))
    }

    @Test
    fun navigateScreenRendersCleanOverviewWithFloatingSearchAndZeroDrivingHudOverlays() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = RadarHudViewModel(app)
        val loc = Location("test").apply {
            latitude = 37.7749
            longitude = -122.4194
            speed = 12f
        }
        RadarAppState.updateLocation(loc)
        RadarAppState.updateActiveDestination(destination)

        val routeA = buildSamplePlan("US-101 S", 1680, 37.70, -122.39)
        val routeB = buildSamplePlan("I-280 S", 1920, 37.71, -122.49)
        NavigatorHolder.seedAlternativePlansForTest(listOf(routeA, routeB), selectedIndex = 0)

        composeRule.setContent {
            RadarHudTheme {
                NavigateScreen(viewModel = viewModel, isExpandedWidth = false)
            }
        }
        composeRule.waitForIdle()

        // Clean overview canvas & floating search bar are present
        composeRule.onNodeWithTag("live_navigation_map").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_destination_search_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("overview_route_count_chip", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("clear_route_or_search_button").assertIsDisplayed()

        // All driving HUD overlays and active trip cards are completely stripped from the phone map
        composeRule.onNodeWithTag("hud_speed_radar_gauge").assertDoesNotExist()
        composeRule.onNodeWithTag("enlarged_map_radar_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("map_current_road_pill").assertDoesNotExist()
        composeRule.onNodeWithTag("active_route_traffic_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("navigate_stop_button").assertDoesNotExist()
        composeRule.onNodeWithTag("instant_mute_fab").assertDoesNotExist()
        composeRule.onNodeWithTag("heatmap_density_legend").assertDoesNotExist()

        // Tapping floating search bar opens the expandable Material 3 search bottom sheet
        composeRule.onNodeWithTag("floating_destination_search_bar").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("destination_search_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("destination_search_input").assertIsDisplayed()
    }

    private fun buildSamplePlan(
        summary: String,
        durationSec: Int,
        midLat: Double,
        midLng: Double,
        firstInstruction: String = "Continue on $summary"
    ): OpenRoutePlan {
        val pts = listOf(
            LatLngPoint(37.7749, -122.4194),
            LatLngPoint(midLat, midLng),
            LatLngPoint(destination.lat, destination.lng)
        )
        return OpenRoutePlan(
            destination = destination,
            points = pts,
            steps = listOf(
                OpenRouteStep(
                    instruction = firstInstruction,
                    roadName = summary,
                    maneuverLat = midLat,
                    maneuverLng = midLng,
                    distanceMeters = 9000,
                    durationSeconds = durationSec / 2,
                    maneuverDirection = ManeuverDirection.STRAIGHT
                )
            ),
            totalDistanceMeters = 22_000,
            totalDurationSeconds = durationSec,
            trafficDelaySeconds = 120,
            trafficSections = listOf(
                RouteTrafficSection(startPointIndex = 0, endPointIndex = 1, delaySeconds = 120)
            ),
            routeSummary = summary
        )
    }

    private fun hasNonTransparentPixel(bmp: android.graphics.Bitmap): Boolean {
        for (y in 0 until bmp.height step 2) {
            for (x in 0 until bmp.width step 2) {
                if (Color.alpha(bmp.getPixel(x, y)) > 20) return true
            }
        }
        return false
    }
}
