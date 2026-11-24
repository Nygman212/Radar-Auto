package com.example

import android.app.Application
import android.content.Context
import android.location.Location
import android.os.Looper
import androidx.car.app.model.CarColor
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.TravelEstimate
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.auto.CarNavigationTemplateHelper
import com.example.auto.DestinationSearchScreen
import com.example.auto.TopRightAlertHudView
import com.example.heatmap.AlertEncounterTracker
import com.example.overlays.MapOverlaysRepository
import com.example.overlays.VehicleArrowDrawable
import com.example.service.MapsConfig
import com.example.service.NavigatorHolder
import com.example.service.TomTomRoutingClient
import com.example.state.FavoriteDestinationsStore
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.NavStepPreview
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RouteDestination
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.util.MapTileIndex
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class V10DrivingFeaturesTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateFavoriteDestinations(emptyList())
    }

    @After
    fun tearDown() {
        NavigatorHolder.stopGuidance()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateFavoriteDestinations(emptyList())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `AlertEncounterTracker flags following patrol radar as moving follow source while keeping stationary pass-bys`() {
        val tracker = AlertEncounterTracker()

        // Scenario 1: Patrol car pacing behind user for ~1.6 km on the same Ka frequency (REAR only)
        val baseLat = 34.0500
        val lng = -118.2500
        val startMs = 1_710_000_000_000L
        for (i in 0..8) {
            val loc = Location("gps").apply {
                latitude = baseLat + i * 0.0018 // ~200m per step -> ~1,600m total
                longitude = lng
                speed = 29f // ~65 mph
                bearing = 0f
            }
            val alert = UnidenAlert(
                id = "pace_$i",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                signalBars = 5,
                direction = RadarDirection.REAR,
                isMuted = false
            )
            tracker.onAlertPacket(
                alert = alert,
                location = loc,
                speedMph = 65.0,
                speedLimitMph = 65,
                roadName = "I-5 North",
                sabreAlerts = emptyList(),
                nowMs = startMs + i * 4_000L
            )
        }
        val pacingEncounter = tracker.flushIfIdle(nowMs = startMs + 9 * 4_000L + 10_000L)
        assertNotNull(pacingEncounter)
        pacingEncounter!!
        assertTrue(
            "Patrol pacing behind vehicle for >800m with constant REAR direction must be marked as moving follow source",
            pacingEncounter.isMovingFollowSource
        )
        assertTrue(pacingEncounter.travelDistanceMeters >= 800.0)

        // Scenario 2: Stationary roadside radar pass-by (FRONT -> REAR flip within 200m)
        val passStartMs = startMs + 200_000L
        val locApproach = Location("gps").apply {
            latitude = 34.1000
            longitude = -118.2500
            speed = 25f
        }
        val locPass = Location("gps").apply {
            latitude = 34.1018 // ~200m later
            longitude = -118.2500
            speed = 25f
        }
        tracker.onAlertPacket(
            alert = UnidenAlert("pass_1", RadarBand.KA, 35.505, signalBars = 4, direction = RadarDirection.FRONT, isMuted = false),
            location = locApproach,
            speedMph = 55.0,
            speedLimitMph = 55,
            roadName = "I-5 North",
            sabreAlerts = emptyList(),
            nowMs = passStartMs
        )
        tracker.onAlertPacket(
            alert = UnidenAlert("pass_2", RadarBand.KA, 35.505, signalBars = 7, direction = RadarDirection.REAR, isMuted = false),
            location = locPass,
            speedMph = 55.0,
            speedLimitMph = 55,
            roadName = "I-5 North",
            sabreAlerts = emptyList(),
            nowMs = passStartMs + 5_000L
        )
        val passEncounter = tracker.flushIfIdle(nowMs = passStartMs + 25_000L)
        assertNotNull(passEncounter)
        assertFalse(
            "Stationary pass-by with FRONT->REAR transition must NOT be flagged as moving follow source",
            passEncounter!!.isMovingFollowSource
        )
    }

    @Test
    fun `AlertAudioManager pronounces K A with radar gun family and speaks only once per continuous encounter`() {
        val mphKa = UnidenAlert("mph", RadarBand.KA, 33.805, signalBars = 6, direction = RadarDirection.FRONT, isMuted = false)
        val stalkerKa = UnidenAlert("stalker", RadarBand.KA, 34.712, signalBars = 7, direction = RadarDirection.REAR, isMuted = false)
        val kustomKa = UnidenAlert("kustom", RadarBand.KA, 35.502, signalBars = 5, direction = RadarDirection.SIDE, isMuted = false)

        assertEquals("M P H Bee 3", RadarSignalIntelligence.spokenGunFamilyName(RadarBand.KA, 33.805))
        assertEquals("Stalker D S R", RadarSignalIntelligence.spokenGunFamilyName(RadarBand.KA, 34.712))
        assertEquals("Kustom or Decatur", RadarSignalIntelligence.spokenGunFamilyName(RadarBand.KA, 35.502))

        val mphSpeech = AlertAudioManager.formatRadarSpeech(mphKa)
        assertTrue(mphSpeech.startsWith("K A band"))
        assertTrue(mphSpeech.contains("M P H Bee 3"))
        assertTrue(mphSpeech.contains("ahead"))

        val stalkerSpeech = AlertAudioManager.formatRadarSpeech(stalkerKa)
        assertTrue(stalkerSpeech.startsWith("K A band"))
        assertTrue(stalkerSpeech.contains("Stalker D S R"))
        assertTrue(stalkerSpeech.contains("behind"))

        val kustomSpeech = AlertAudioManager.formatRadarSpeech(kustomKa)
        assertTrue(kustomSpeech.startsWith("K A band"))
        assertTrue(kustomSpeech.contains("Kustom or Decatur"))
        assertTrue(kustomSpeech.contains("to the side"))

        val manager = AlertAudioManager(context)
        try {
            // Continuous 20-second radar encounter (packets every 2s): MUST announce ONLY on first packet
            assertTrue(manager.shouldAnnounceRadar(stalkerKa, nowMs = 10_000L))
            for (step in 1..10) {
                assertFalse(
                    "Continuous encounter packet at +${step * 2}s must remain silent (visual updates only)",
                    manager.shouldAnnounceRadar(
                        stalkerKa.copy(signalBars = (step % 8) + 1),
                        nowMs = 10_000L + step * 2_000L
                    )
                )
            }
            // Signal disappears for >= 6 seconds -> next hit is a new encounter and announces again
            assertTrue(
                manager.shouldAnnounceRadar(
                    stalkerKa,
                    nowMs = 10_000L + 10 * 2_000L + AlertAudioManager.RADAR_CLEAR_REARM_MS + 500L
                )
            )
        } finally {
            manager.shutdown()
        }
    }

    @Test
    fun `NavigatorHolder keeps location tracking and preview alive silently without Recalculating route TTS`() {
        val spokenMessages = mutableListOf<String>()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val collectJob = collectorScope.launch {
            RadarAppState.commands.collect { cmd ->
                if (cmd is RadarCommand.SpeakTts) spokenMessages.add(cmd.message)
            }
        }
        try {
            NavigatorHolder.initializeInBackground(context.applicationContext as Application)
            val destination = RouteDestination("dest_1", "Downtown LA", "100 Main St", 34.0800, -118.2400)
            val startLoc = Location("gps").apply {
                latitude = 34.0500
                longitude = -118.2400
                speed = 20f
                bearing = 0f
            }
            RadarAppState.updateLocation(startLoc)
            RadarAppState.startNavigation(destination)
            NavigatorHolder.startRoute(destination, autoSimulate = false)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            // Deviate >120m off-route eastbound to trigger background off-route recalculation
            val offRouteLoc = Location("gps").apply {
                latitude = 34.0550
                longitude = -118.2360 // ~370m off meridian
                speed = 22f
                bearing = 45f
            }
            RadarAppState.updateLocation(offRouteLoc)
            NavigatorHolder.onLocationUpdated(offRouteLoc)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue(
                "Off-route recalculation must NEVER speak 'Recalculating route'",
                spokenMessages.none { it.contains("Recalculating", ignoreCase = true) }
            )
            val previewAfterDeviate = RadarAppState.navStepPreview.value
            assertNotNull("Turn preview must remain visible during background reroute", previewAfterDeviate)
            assertFalse(
                "Preview must not blank out to a recalculating placeholder state",
                previewAfterDeviate!!.isRecalculating
            )

            // Subsequent GPS movement while background reroute is in flight continues updating ETA/distance
            val continuedLoc = Location("gps").apply {
                latitude = 34.0650
                longitude = -118.2365
                speed = 22f
                bearing = 0f
            }
            val beforeRemaining = previewAfterDeviate.remainingMeters
            RadarAppState.updateLocation(continuedLoc)
            NavigatorHolder.onLocationUpdated(continuedLoc)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val afterContinue = RadarAppState.navStepPreview.value
            assertNotNull(afterContinue)
            assertTrue(
                "Location tracking must keep updating remaining distance while recalculating",
                afterContinue!!.remainingMeters < beforeRemaining
            )
        } finally {
            collectJob.cancel()
            collectorScope.cancel()
        }
    }

    @Test
    fun `VehicleArrowDrawable creates non-empty standalone directional arrowhead bitmap`() {
        val bmp = VehicleArrowDrawable.createBitmap(sizePx = 88)
        assertEquals(88, bmp.width)
        assertEquals(88, bmp.height)
        assertEquals(android.graphics.Bitmap.Config.ARGB_8888, bmp.config)
        assertFalse(bmp.isRecycled)

        // Verify size clamping boundaries (min 32px, max 256px)
        assertEquals(32, VehicleArrowDrawable.createBitmap(sizePx = 12).width)
        assertEquals(256, VehicleArrowDrawable.createBitmap(sizePx = 512).width)

        // Verify Drawable wrapper for MapView Marker
        val drawable = VehicleArrowDrawable.create(context, sizeDp = 44f)
        assertTrue(drawable is android.graphics.drawable.BitmapDrawable)
        assertTrue(drawable.intrinsicWidth >= 44)
        assertEquals(drawable.intrinsicWidth, drawable.intrinsicHeight)

        // Far corner outside arrowhead must always remain transparent
        val cornerAlpha = (bmp.getPixel(1, 1) ushr 24) and 0xFF
        assertEquals("Corner outside arrow must remain transparent", 0, cornerAlpha)
    }

    @Test
    fun `FavoriteDestinationsStore persists Home Work and Custom favorites and Android Auto DestinationSearchScreen prioritizes them`() =
        runBlocking {
            val store = FavoriteDestinationsStore(context)
            store.clear()

            val homeDest = RouteDestination("p_home", "123 Maple St", "Austin, TX", 30.26, -97.74)
            val workDest = RouteDestination("p_work", "500 Tech Pkwy", "Austin, TX", 30.35, -97.75)
            val gymDest = RouteDestination("p_gym", "Iron Gym", "900 Congress Ave", 30.27, -97.74)

            store.saveFavorite(FavoriteSlotType.CUSTOM, "Gym", gymDest, nowMs = 1_000L)
            store.saveFavorite(FavoriteSlotType.WORK, "Work", workDest, nowMs = 2_000L)
            store.saveFavorite(FavoriteSlotType.HOME, "Home", homeDest, nowMs = 3_000L)

            val saved = store.favoriteDestinationsFlow.first()
            assertEquals(3, saved.size)
            assertEquals(FavoriteSlotType.HOME, saved[0].slotType)
            assertEquals(FavoriteSlotType.WORK, saved[1].slotType)
            assertEquals(FavoriteSlotType.CUSTOM, saved[2].slotType)

            val roundTrip = FavoriteDestinationsStore.deserialize(FavoriteDestinationsStore.serialize(saved))
            assertEquals(saved, roundTrip)

            // Verify Android Auto DestinationSearchScreen shows Home, Work, Custom Favorites before non-duplicate Recents
            val recents = listOf(
                homeDest, // duplicate of Home -> must be deduplicated
                RouteDestination("p_recent_1", "Whole Foods", "525 N Lamar Blvd", 30.271, -97.753),
                RouteDestination("p_recent_2", "Airport", "3600 Presidential Blvd", 30.197, -97.666),
                RouteDestination("p_recent_3", "Lake Travis", "Austin, TX", 30.39, -97.92),
                RouteDestination("p_recent_4", "Domain", "Austin, TX", 30.40, -97.72)
            )
            val template = DestinationSearchScreen.buildSearchTemplate(
                context = context,
                currentQuery = "",
                isLoading = false,
                isListening = false,
                statusMessage = "Ready",
                favoriteDestinations = saved,
                recentDestinations = recents,
                suggestions = emptyList(),
                onVoiceClick = {},
                onSearchTextChanged = {},
                onSearchSubmitted = {},
                onFavoriteClick = {},
                onRecentClick = {},
                onSuggestionClick = {}
            )
            val items = template.itemList!!.items
            assertEquals("Android Auto list cap must be <= 6 rows", 6, items.size)
            val titles = items.map { (it as Row).title?.toString().orEmpty() }
            assertTrue("First row must be Home speed dial", titles[0].contains("Home"))
            assertTrue("Second row must be Work speed dial", titles[1].contains("Work"))
            assertTrue("Third row must be Custom favorite Gym", titles[2].contains("Gym"))
            assertEquals("Whole Foods", titles[3])

            store.clear()
        }

    @Test
    fun `TopRightAlertHudView renders enlarged radar card with signal bars direction pill and gun family`() {
        val view = TopRightAlertHudView(context)
        val banner = ThreatBanner(
            id = "ka_live",
            title = "Ka 34.712 GHz",
            subtitle = "Signal 7/8 • Stalker DSR • Front",
            isRadar = true,
            isCritical = true,
            isSilent = false,
            radarBand = RadarBand.KA,
            radarFrequencyGhz = 34.712,
            radarSignalBars = 7,
            radarMaxBars = 8,
            radarDirection = RadarDirection.FRONT,
            radarGunFamily = "Stalker DSR (34.7 GHz)"
        )
        view.updateBanner(banner, isNight = true)

        assertTrue("Radar banner must engage enlarged layout mode", view.isExpandedRadarLayout)
        assertEquals(7, view.renderedSignalBars)
        assertEquals("KA RADAR", view.badgeText)
        assertTrue(view.titleText.contains("34.712"))
        assertTrue(view.directionText.contains("FRONT"))
        assertTrue(view.subtitleText.contains("Stalker DSR"))
    }

    @Test
    fun `TomTomRoutingClient parses live traffic delay ETA maneuvers and overlays wire correctly`() {
        val destination = RouteDestination("dest_tt", "LAX Airport", "1 World Way", 33.9416, -118.4085)
        val origin = LatLngPoint(34.0522, -118.2437)
        val sampleTomTomJson = """
            {
              "routes": [
                {
                  "summary": {
                    "lengthInMeters": 28400,
                    "travelTimeInSeconds": 2160,
                    "trafficDelayInSeconds": 420
                  },
                  "legs": [
                    {
                      "points": [
                        {"latitude": 34.0522, "longitude": -118.2437},
                        {"latitude": 34.0100, "longitude": -118.3200},
                        {"latitude": 33.9416, "longitude": -118.4085}
                      ]
                    }
                  ],
                  "guidance": {
                    "instructions": [
                      {
                        "routeOffsetInMeters": 0,
                        "travelTimeInSeconds": 0,
                        "point": {"latitude": 34.0522, "longitude": -118.2437},
                        "maneuver": "DEPART",
                        "message": "Head south on I-110 S",
                        "street": "I-110 S"
                      },
                      {
                        "routeOffsetInMeters": 14200,
                        "travelTimeInSeconds": 1080,
                        "point": {"latitude": 34.0100, "longitude": -118.3200},
                        "maneuver": "TAKE_EXIT",
                        "message": "Take exit toward I-105 W",
                        "street": "I-105 W",
                        "signpostText": "LAX Airport"
                      },
                      {
                        "routeOffsetInMeters": 28400,
                        "travelTimeInSeconds": 2160,
                        "point": {"latitude": 33.9416, "longitude": -118.4085},
                        "maneuver": "ARRIVE",
                        "message": "Arrive at LAX Airport"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()

        val routes = TomTomRoutingClient.parseTomTomRoutesJson(sampleTomTomJson, destination, origin)
        assertEquals(1, routes.size)
        val plan = routes.first()
        assertEquals("TomTom Traffic", plan.routingProvider)
        assertEquals(420, plan.trafficDelaySeconds)
        assertEquals(2160, plan.totalDurationSeconds)
        assertEquals(28400, plan.totalDistanceMeters)
        assertEquals(3, plan.points.size)
        assertEquals(3, plan.steps.size)
        assertTrue(plan.steps[1].roadName.contains("I-105 W"))

        // Verify TomTom Orbis Traffic Flow v2 tile URL format
        val tileSource = MapOverlaysRepository.createTomTomTrafficTileSource("demo_tomtom_key", isDark = true)
        val tileUrl = tileSource.getTileURLString(MapTileIndex.getTileIndex(11, 350, 818))
        assertTrue(
            "Expected Orbis Traffic Flow v2 URL, got $tileUrl",
            tileUrl.contains("api.tomtom.com/maps/orbis/traffic/flow/raster/tile/11/350/818?apiVersion=2&key=demo_tomtom_key&style=dark")
        )

        // Verify MapsConfig placeholder sanitization
        assertNull(MapsConfig.sanitizeApiKey("YOUR_TOMTOM_API_KEY"))
        assertEquals("live_key_123", MapsConfig.sanitizeApiKey(" live_key_123 "))

        // Verify Android Auto NavigationTemplate TravelEstimate applies NY-calibrated thresholds (4-10m YELLOW, 11+m RED)
        val preview = NavStepPreview(
            instruction = "Take exit toward I-105 W",
            roadName = "I-105 W",
            distanceMeters = 900,
            remainingMeters = 14_200,
            remainingSeconds = 1_080,
            trafficDelaySeconds = 420,
            routingProvider = "TomTom Traffic"
        )
        val moderateEstimate: TravelEstimate = CarNavigationTemplateHelper.buildDestinationTravelEstimate(step = preview)
        assertEquals(CarColor.YELLOW, moderateEstimate.remainingTimeColor)
        assertEquals(1_080L, moderateEstimate.remainingTimeSeconds)

        val heavyEstimate: TravelEstimate = CarNavigationTemplateHelper.buildDestinationTravelEstimate(
            step = preview.copy(trafficDelaySeconds = 660)
        )
        assertEquals(CarColor.RED, heavyEstimate.remainingTimeColor)
    }
}
