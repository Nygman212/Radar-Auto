package com.example

import android.content.Context
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.car.app.model.SearchTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.test.core.app.ApplicationProvider
import com.example.auto.CarDrivingFiltersScreen
import com.example.auto.CarNavigationTemplateHelper
import com.example.auto.DestinationSearchScreen
import com.example.auto.TopRightAlertHudView
import com.example.service.DestinationSuggestion
import com.example.service.TomTomRoutingClient
import com.example.state.LatLngPoint
import com.example.state.LowLevelAlertPolicy
import com.example.state.ManeuverDirection
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class V9AndroidAutoFeaturesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateActiveDestination(null)
        RadarAppState.updateNavStepPreview(null)
    }

    @Test
    fun `DestinationSearchScreen builds SearchTemplate cleanly when loading is true and false without crashing`() {
        // Non-loading state builds cleanly with ItemList (including blank-title safety)
        val idleTemplate: SearchTemplate = DestinationSearchScreen.buildSearchTemplate(
            context = context,
            currentQuery = "Palisades",
            isLoading = false,
            isListening = false,
            statusMessage = "Ready",
            recentDestinations = emptyList(),
            suggestions = listOf(
                DestinationSuggestion(
                    placeId = "p1",
                    primaryText = "Palisades Center",
                    secondaryText = "West Nyack, NY",
                    distanceMeters = 4_200,
                    lat = 41.096,
                    lng = -73.956
                ),
                DestinationSuggestion(
                    placeId = "p2",
                    primaryText = "",
                    secondaryText = "",
                    distanceMeters = null,
                    lat = 41.10,
                    lng = -73.95
                )
            ),
            onVoiceClick = {},
            onSearchTextChanged = {},
            onSearchSubmitted = {},
            onRecentClick = {},
            onSuggestionClick = {}
        )
        assertFalse(idleTemplate.isLoading)
        assertNotNull(idleTemplate.itemList)
        assertEquals(2, idleTemplate.itemList!!.items.size)

        // Critical crash regression: loading == true MUST omit itemList so Car App Library does not throw
        val loadingTemplate: SearchTemplate = DestinationSearchScreen.buildSearchTemplate(
            context = context,
            currentQuery = "Palisades",
            isLoading = true,
            isListening = false,
            statusMessage = "Searching...",
            recentDestinations = emptyList(),
            suggestions = emptyList(),
            onVoiceClick = {},
            onSearchTextChanged = {},
            onSearchSubmitted = {},
            onRecentClick = {},
            onSuggestionClick = {}
        )
        assertTrue(loadingTemplate.isLoading)
        assertNull("SearchTemplate MUST NOT attach ItemList while loading=true", loadingTemplate.itemList)
    }

    @Test
    fun `TomTomRoutingClient parses highway ramp exits and CarNavigationTemplateHelper formats bold step cue`() {
        val dest = RouteDestination("dest_mall", "Palisades Center", "1000 Palisades Center Dr", 41.096, -73.956)
        val origin = LatLngPoint(41.090, -73.970)
        val rampJson = """
            {
              "routes": [{
                "summary": {
                  "lengthInMeters": 4500,
                  "travelTimeInSeconds": 260,
                  "trafficDelayInSeconds": 30,
                  "historicTrafficTravelTimeInSeconds": 240,
                  "noTrafficTravelTimeInSeconds": 210
                },
                "legs": [{
                  "points": [
                    {"latitude": 41.090, "longitude": -73.970},
                    {"latitude": 41.094, "longitude": -73.960},
                    {"latitude": 41.096, "longitude": -73.956}
                  ]
                }],
                "guidance": {
                  "instructions": [
                    {
                      "routeOffsetInMeters": 0,
                      "travelTimeInSeconds": 0,
                      "point": {"latitude": 41.090, "longitude": -73.970},
                      "maneuver": "DEPART",
                      "message": "Head east on I-287 E",
                      "street": "I-287 E"
                    },
                    {
                      "routeOffsetInMeters": 2000,
                      "travelTimeInSeconds": 100,
                      "point": {"latitude": 41.093, "longitude": -73.962},
                      "maneuver": "TAKE_EXIT",
                      "message": "Take exit 12 toward Palisades Ctr Dr",
                      "street": "Exit 12 • Palisades Ctr Dr"
                    },
                    {
                      "routeOffsetInMeters": 4500,
                      "travelTimeInSeconds": 260,
                      "point": {"latitude": 41.096, "longitude": -73.956},
                      "maneuver": "ARRIVE",
                      "message": "Arrive at Palisades Center"
                    }
                  ]
                }
              }]
            }
        """.trimIndent()
        val plan = TomTomRoutingClient.parseTomTomRoutesJson(rampJson, dest, origin).firstOrNull()
        assertNotNull(plan)
        val rampStep = plan!!.steps[1]
        assertEquals("Exit 12 • Palisades Ctr Dr", rampStep.roadName)

        // Native top-left card step cue starts with bold road name directly under miles-to-turn
        val preview = NavStepPreview(
            instruction = rampStep.instruction,
            roadName = rampStep.roadName,
            distanceMeters = 480,
            remainingMeters = 3_200,
            remainingSeconds = 210,
            maneuverDirection = ManeuverDirection.RAMP_RIGHT
        )
        val cue = CarNavigationTemplateHelper.buildFormattedStepCue(preview)
        assertTrue("Cue must start with target road/exit name", cue.toString().startsWith("Exit 12 • Palisades Ctr Dr"))
        assertTrue("Cue must be Spanned with BOLD StyleSpan", cue is Spanned)
        val boldSpans = (cue as Spanned).getSpans(0, rampStep.roadName.length, StyleSpan::class.java)
        assertTrue("Road name must have Typeface.BOLD span", boldSpans.any { it.style == Typeface.BOLD })

        val carStep = CarNavigationTemplateHelper.buildCarStep(preview)
        val routingInfo = RoutingInfo.Builder()
            .setCurrentStep(carStep, CarNavigationTemplateHelper.toCountdownCarDistance(preview.distanceMeters))
            .build()
        assertEquals("Exit 12 • Palisades Ctr Dr", routingInfo.currentStep?.road?.toString())
        assertTrue(
            routingInfo.currentStep?.cue?.toString().orEmpty().startsWith("Exit 12 • Palisades Ctr Dr")
        )
    }

    @Test
    fun `LowLevelAlertPolicy silences 1-2 bar radar and non-police hazards plus optional X or K bands while keeping high threats audible`() {
        val baseSilent = RadarHudSettings(silentLowLevelAlerts = true)
        val withXOnly = baseSilent.copy(silentXBandAlerts = true, silentKBandAlerts = false)
        val withKOnly = baseSilent.copy(silentXBandAlerts = false, silentKBandAlerts = true)
        val withBoth = baseSilent.copy(silentXBandAlerts = true, silentKBandAlerts = true)

        val weakKa = UnidenAlert("ka2", RadarBand.KA, 34.71, signalBars = 2, direction = RadarDirection.FRONT, isMuted = false)
        val strongKa = UnidenAlert("ka5", RadarBand.KA, 34.71, signalBars = 5, direction = RadarDirection.FRONT, isMuted = false)
        val laser1 = UnidenAlert("las1", RadarBand.LASER, null, signalBars = 1, direction = RadarDirection.FRONT, isMuted = false)
        val strongX = UnidenAlert("x6", RadarBand.X, 10.525, signalBars = 6, direction = RadarDirection.FRONT, isMuted = false)
        val strongK = UnidenAlert("k6", RadarBand.K, 24.15, signalBars = 6, direction = RadarDirection.FRONT, isMuted = false)

        assertFalse(LowLevelAlertPolicy.isSilentRadarAlert(weakKa, RadarHudSettings()))
        assertTrue(LowLevelAlertPolicy.isSilentRadarAlert(weakKa, baseSilent))
        assertFalse(LowLevelAlertPolicy.isSilentRadarAlert(strongKa, baseSilent))
        assertFalse("Laser must NEVER be silenced", LowLevelAlertPolicy.isSilentRadarAlert(laser1, withBoth))
        assertFalse("Instant-On jump must NEVER be silenced", LowLevelAlertPolicy.isSilentRadarAlert(weakKa, withBoth, isInstantOn = true))

        assertFalse(LowLevelAlertPolicy.isSilentRadarAlert(strongX, baseSilent))
        assertFalse(LowLevelAlertPolicy.isSilentRadarAlert(strongK, baseSilent))
        assertTrue(LowLevelAlertPolicy.isSilentRadarAlert(strongX, withXOnly))
        assertFalse(LowLevelAlertPolicy.isSilentRadarAlert(strongK, withXOnly))
        assertFalse(LowLevelAlertPolicy.isSilentRadarAlert(strongX, withKOnly))
        assertTrue(LowLevelAlertPolicy.isSilentRadarAlert(strongK, withKOnly))
        assertTrue(LowLevelAlertPolicy.isSilentRadarAlert(strongX, withBoth))
        assertTrue(LowLevelAlertPolicy.isSilentRadarAlert(strongK, withBoth))

        val hazard = RoadAlert("h1", SabreAlertType.HAZARD, "Road Hazard", "Debris", 34.0, -118.0, 1_700_000_000L)
        val construction = RoadAlert("c1", SabreAlertType.CONSTRUCTION, "Construction", "Lane closed", 34.0, -118.0, 1_700_000_000L)
        val police = RoadAlert("p1", SabreAlertType.POLICE, "Police", "Hidden patrol", 34.0, -118.0, 1_700_000_000L)
        val speedTrap = RoadAlert("s1", SabreAlertType.SPEED_TRAP, "Speed Trap", "Laser", 34.0, -118.0, 1_700_000_000L)

        assertTrue(LowLevelAlertPolicy.isSilentSabreAlert(hazard, baseSilent))
        assertTrue(LowLevelAlertPolicy.isSilentSabreAlert(construction, baseSilent))
        assertFalse(LowLevelAlertPolicy.isSilentSabreAlert(police, baseSilent))
        assertFalse(LowLevelAlertPolicy.isSilentSabreAlert(speedTrap, baseSilent))
    }

    @Test
    fun `TopRightAlertHudView renders silent and critical alerts cleanly while reusing background drawables`() {
        val view = TopRightAlertHudView(context)
        val initialBg = view.background

        val silentBanner = ThreatBanner(
            id = "silent_1",
            title = "K 24.150 GHz • Front",
            subtitle = "Signal 2/8 • Silent K-Band",
            isRadar = true,
            isCritical = false,
            isSilent = true
        )
        view.updateBanner(silentBanner, isNight = false)
        assertEquals("SILENT", view.badgeText)
        assertEquals("K 24.150 GHz • Front", view.titleText)
        assertTrue(view.isShowingSilent)
        assertSame(initialBg, view.background)

        val criticalBanner = ThreatBanner(
            id = "crit_1",
            title = "Ka 34.712 GHz • Front",
            subtitle = "Signal 7/8 • Active Threat",
            isRadar = true,
            isCritical = true,
            isSilent = false
        )
        view.updateBanner(criticalBanner, isNight = true)
        assertEquals("RADAR", view.badgeText)
        assertFalse(view.isShowingSilent)
        assertSame(initialBg, view.background)
    }

    @Test
    fun `CarDrivingFiltersScreen cycles Silent X and K band modes and stays within Android Auto 6-row cap`() {
        assertEquals(true to false, CarDrivingFiltersScreen.nextSilentBandMode(false, false))
        assertEquals(false to true, CarDrivingFiltersScreen.nextSilentBandMode(true, false))
        assertEquals(true to true, CarDrivingFiltersScreen.nextSilentBandMode(false, true))
        assertEquals(false to false, CarDrivingFiltersScreen.nextSilentBandMode(true, true))

        val template = CarDrivingFiltersScreen.buildFiltersTemplate(
            current = RadarHudSettings(
                silentLowLevelAlerts = true,
                silentXBandAlerts = true,
                silentKBandAlerts = true
            ),
            onToggleSilentLowLevel = {},
            onCycleSilentBandMode = {},
            onToggleAutoLockout = {},
            onToggleQuietBelowLimit = {},
            onCycleLowSpeedQuiet = {},
            onOpenQuickActions = {},
            onMuteClick = {}
        )
        assertEquals(6, template.singleList?.items?.size)
    }
}
