package com.example

import android.app.Application
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import android.location.LocationManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiApiResult
import com.example.ai.RadarAiRepository
import com.example.ai.ensureFirebaseInitialized
import com.example.ai.isAppCheckProviderInstalled
import com.example.auto.MapThemeResolver
import com.example.db.AlertDatabaseRepository
import com.example.db.LearnedRoadControlEntity
import com.example.db.RadarAlertDatabase
import com.example.phone.CopilotScreen
import com.example.phone.DiagnosticsContent
import com.example.phone.RadarHudViewModel
import com.example.phone.VersionTapTracker
import com.example.service.ApiKeySource
import com.example.service.ApiKeyVault
import com.example.service.DualTtlTileCacheWriter
import com.example.service.MapProviderRegistry
import com.example.service.MapTileCacheManager
import com.example.service.MapTileCachePolicy
import com.example.service.MapsConfig
import com.example.service.OverpassRoadControlClient
import com.example.service.PhotonSearchPlaceProvider
import com.example.service.RoadControlLearningEngine
import com.example.service.TomTomEndpointFamily
import com.example.service.TomTomRoutingClient
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.MapViewTheme
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.TelemetryStats
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.tileprovider.modules.IFilesystemCache
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Targeted Phase 11 (Steps 11.1 - 11.4) verification suite covering:
 * - Step 11.1: Zero-key OSM/OSRM/Photon fallback, custom User-Agent, cache namespacing, 401/403 non-poisoning
 * - Step 11.2: BYOK Keystore encryption & masking/redaction, direct Gemini REST & Co-Pilot gating
 * - Step 11.3: Map view gating, 0.5-mi road-control lookahead, personal stop/signal learning & MIGRATION_4_5
 * - Step 11.4: Two-flavor parity (`enthusiast` / `playStore`), Diagnostics trim & Build 66 (`66.11.4`) stamp
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase11VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Application

    private class MemoryTileCache : IFilesystemCache {
        val payloads = HashMap<String, ByteArray>()
        val expirations = HashMap<String, Long>()

        private fun k(src: ITileSource, idx: Long): String = "${src.name()}:$idx"

        override fun saveFile(
            pTileSourceInfo: ITileSource?,
            pMapTileIndex: Long,
            pStream: InputStream?,
            pExpirationTime: Long?
        ): Boolean {
            if (pTileSourceInfo == null || pStream == null) return false
            val key = k(pTileSourceInfo, pMapTileIndex)
            payloads[key] = pStream.readBytes()
            if (pExpirationTime != null) expirations[key] = pExpirationTime
            return true
        }

        override fun exists(pTileSource: ITileSource?, pMapTileIndex: Long): Boolean {
            if (pTileSource == null) return false
            return payloads.containsKey(k(pTileSource, pMapTileIndex))
        }

        override fun onDetach() {}

        override fun remove(tileSource: ITileSource?, pMapTileIndex: Long): Boolean {
            if (tileSource == null) return false
            val key = k(tileSource, pMapTileIndex)
            expirations.remove(key)
            return payloads.remove(key) != null
        }

        override fun getExpirationTimestamp(pTileSource: ITileSource?, pMapTileIndex: Long): Long? {
            if (pTileSource == null) return null
            return expirations[k(pTileSource, pMapTileIndex)]
        }

        override fun loadTile(pTileSource: ITileSource?, pMapTileIndex: Long): Drawable? {
            if (pTileSource == null) return null
            return if (payloads.containsKey(k(pTileSource, pMapTileIndex))) {
                ColorDrawable(0xFF0A121E.toInt())
            } else {
                null
            }
        }
    }

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        MapsConfig.resetUnauthorizedCooldown()
        ApiKeyVault.resetForTesting()
    }

    @After
    fun tearDown() {
        MapsConfig.resetUnauthorizedCooldown()
        ApiKeyVault.resetForTesting()
    }

    // -------------------------------------------------------------------------
    // 1. Zero-Key OSM/OSRM/Photon, Cache Namespacing & Non-Destructive Fallback
    // -------------------------------------------------------------------------

    @Test
    fun `zero-key OSRM routing, Photon search, custom User-Agent, cache namespacing, and cooldown isolation work cleanly`() {
        assertEquals(
            "RadarHUD/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})",
            MapsConfig.USER_AGENT
        )

        // Keyless mode selects zero-key OSRM provider label without touching TomTom network
        ApiKeyVault.setBuildConfigKeysForTesting(geminiKey = null, tomTomKey = null)
        assertFalse(MapsConfig.hasConfiguredTomTomKey())
        assertFalse(MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.ROUTING))
        assertEquals(TomTomRoutingClient.OSRM_FALLBACK_PROVIDER_LABEL, MapProviderRegistry.activeRoutingProviderLabel())

        // Endpoint cooldown isolation: TRAFFIC 401/403 must NOT block ROUTING or SEARCH
        val now = 1_750_000_000_000L
        ApiKeyVault.setBuildConfigKeysForTesting(geminiKey = null, tomTomKey = "tt_test_key_123456")
        MapsConfig.recordUnauthorizedResponse(TomTomEndpointFamily.TRAFFIC, now)
        assertFalse(MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.TRAFFIC, now + 1_000L))
        assertTrue(MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.ROUTING, now + 1_000L))
        assertTrue(MapsConfig.canAttemptTomTomNetwork(TomTomEndpointFamily.SEARCH, now + 1_000L))

        // Namespaced tile cache source keys
        assertEquals("osm_standard_day", MapTileCachePolicy.buildNamespacedSourceName("osm", "standard", "day"))
        assertEquals("osm_standard_night", MapTileCachePolicy.buildNamespacedSourceName("osm", "standard", "night"))
        assertEquals(
            "esri_world_imagery_satellite",
            MapTileCachePolicy.buildNamespacedSourceName("esri", "world_imagery", "satellite")
        )

        // OSRM route parser produces valid OpenRoutePlan with steps & polyline
        val osrmJson = """
            {
              "code": "Ok",
              "routes": [
                {
                  "distance": 3218.0,
                  "duration": 240.0,
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[-73.9850, 40.7500], [-73.9800, 40.7560], [-73.9720, 40.7640]]
                  },
                  "legs": [
                    {
                      "summary": "Bronx River Pkwy",
                      "steps": [
                        {
                          "distance": 1200.0,
                          "duration": 90.0,
                          "name": "Main St",
                          "maneuver": { "type": "depart", "modifier": "straight", "location": [-73.9850, 40.7500] }
                        },
                        {
                          "distance": 2018.0,
                          "duration": 150.0,
                          "name": "Bronx River Pkwy",
                          "maneuver": { "type": "turn", "modifier": "right", "location": [-73.9800, 40.7560] }
                        },
                        {
                          "distance": 0.0,
                          "duration": 0.0,
                          "name": "",
                          "maneuver": { "type": "arrive", "location": [-73.9720, 40.7640] }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val dest = RouteDestination("dest_1", "Target", "Bronx, NY", 40.7640, -73.9720)
        val routes = TomTomRoutingClient.parseOsrmRoutesJson(
            rawJson = osrmJson,
            destination = dest,
            origin = LatLngPoint(40.7500, -73.9850)
        )
        assertEquals(1, routes.size)
        assertEquals(TomTomRoutingClient.OSRM_FALLBACK_PROVIDER_LABEL, routes.first().routingProvider)
        assertEquals(3, routes.first().points.size)
        assertEquals(ManeuverDirection.RIGHT, routes.first().steps[1].maneuverDirection)

        // Photon search GeoJSON parser handles address + EV station amenity tag
        val photonJson = """
            {
              "features": [
                {
                  "geometry": { "type": "Point", "coordinates": [-73.9855, 40.7580] },
                  "properties": {
                    "osm_type": "N",
                    "osm_id": 98765,
                    "osm_key": "amenity",
                    "osm_value": "charging_station",
                    "name": "Supercharger Station",
                    "housenumber": "100",
                    "street": "Main St",
                    "city": "White Plains",
                    "state": "NY",
                    "postcode": "10601"
                  }
                }
              ]
            }
        """.trimIndent()
        val suggestions = PhotonSearchPlaceProvider.parsePhotonSearchResponse(photonJson, LatLngPoint(40.7500, -73.9850))
        assertEquals(1, suggestions.size)
        assertEquals("Supercharger Station", suggestions.first().primaryText)
        assertTrue(suggestions.first().isEvChargingStation)

        // MapThemeResolver keyless fallback + DualTtlTileCacheWriter 401/403 non-poisoning
        val keylessStack = MapThemeResolver.resolveTileStack(
            isDark = true,
            viewTheme = MapViewTheme.AUTO_ADAPTIVE,
            tomTomApiKeyOverride = null,
            preferCachedTilesWhenKeyMissing = true
        )
        assertTrue(keylessStack.requiresTomTomKey)
        assertEquals("osm_standard_night", keylessStack.baseTileSource.name())

        val delegate = MemoryTileCache()
        val writer = DualTtlTileCacheWriter(delegate = delegate, clockMs = { now }, allowDetachDelegate = false)
        val src = XYTileSource("TomTomBasicNight", 1, 19, 256, ".png", arrayOf("https://example.invalid/"))
        val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        assertTrue(writer.saveFile(src, 42L, ByteArrayInputStream(validPng), null))
        val errorJson = """{"detailedError":{"code":"403","message":"Developer Inactive / Unauthorized"}}""".toByteArray()
        assertFalse(writer.saveFile(src, 42L, ByteArrayInputStream(errorJson), null))
        assertTrue(delegate.payloads["TomTomBasicNight:42"]!!.contentEquals(validPng))
    }

    // -------------------------------------------------------------------------
    // 2. BYOK Vault, Direct Gemini REST & Co-Pilot Key Gating
    // -------------------------------------------------------------------------

    @Test
    fun `byok vault masks and redacts keys, avoids Firebase or AppCheck, and gates Co-Pilot when unset`() = runBlocking {
        ApiKeyVault.init(appContext)
        ApiKeyVault.setBuildConfigKeysForTesting(geminiKey = null, tomTomKey = null)

        assertFalse(ensureFirebaseInitialized(appContext))
        assertFalse(isAppCheckProviderInstalled())

        assertTrue(ApiKeyVault.setGeminiApiKey("AIzaSyTestSecretKey_123456"))
        assertEquals("••••••••••••123456", ApiKeyVault.maskApiKey(ApiKeyVault.effectiveGeminiApiKey()))
        val redacted = ApiKeyVault.redactSecrets("POST x-goog-api-key: AIzaSyTestSecretKey_123456")
        assertFalse(redacted.contains("AIzaSyTestSecretKey_123456"))

        // Clear key -> RadarAiRepository returns MissingKey without Firebase/App Check calls
        ApiKeyVault.clearGeminiApiKey()
        assertEquals(ApiKeySource.NONE, ApiKeyVault.geminiKeySource())
        val missingRes = RadarAiRepository.generateDriveBriefResult(
            speedMph = 45.0,
            destination = null,
            filterMode = FilterMode.CRUISE_CONE,
            unidenState = UnidenConnectionState.Disconnected,
            activeRadar = null,
            alertsAhead = emptyList(),
            context = appContext
        )
        assertTrue(missingRes is GeminiApiResult.MissingKey)

        // Co-Pilot UI cleanly gates input and deep-links to Settings -> API Keys when unset
        var clickedConfigure = false
        val vm = RadarHudViewModel(appContext)
        composeRule.setContent {
            RadarHudTheme {
                CopilotScreen(
                    viewModel = vm,
                    onOpenApiKeysSettings = { clickedConfigure = true }
                )
            }
        }
        composeRule.onNodeWithTag("copilot_missing_key_card").assertIsDisplayed()
        composeRule.onNodeWithTag("copilot_prompt_input").assertIsNotEnabled()
        composeRule.onNodeWithTag("copilot_send_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("copilot_configure_api_key_button").performClick()
        assertTrue(clickedConfigure)
    }

    // -------------------------------------------------------------------------
    // 3. Road-Control Learning Engine, 0.5-Mile Lookahead & MIGRATION_4_5
    // -------------------------------------------------------------------------

    @Test
    fun `road control learning handles stop signs, BRP traffic lights, exclusions, 0_5mi lookahead, and MIGRATION_4_5`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(appContext, RadarAlertDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = AlertDatabaseRepository(db, appContext)
            val engine = RoadControlLearningEngine(appContext, repo)
            engine.clearPendingStops()

            val settings = RadarHudSettings(
                showRoadControlsEnabled = true,
                roadControlLearningEnabled = true
            )

            suspend fun simulateStop(
                lat: Double,
                lng: Double,
                durationMs: Long,
                tripId: String,
                roadName: String,
                baseNowMs: Long,
                bearing: Float = 0f,
                accuracy: Float = 5f,
                speedLimitMph: Int? = 35,
                favorites: List<FavoriteDestination> = emptyList()
            ) {
                fun loc(la: Double, ln: Double, spdMps: Float) = Location(LocationManager.GPS_PROVIDER).apply {
                    latitude = la
                    longitude = ln
                    this.accuracy = accuracy
                    this.bearing = bearing
                    speed = spdMps
                }
                engine.processLocationTick(
                    location = loc(lat, lng, 0.2f),
                    speedMph = 0.5,
                    tripSessionId = tripId,
                    settings = settings,
                    roadName = roadName,
                    roadUseTags = emptyList(),
                    speedLimitMph = speedLimitMph,
                    favorites = favorites,
                    gpsLossZones = emptyList(),
                    routePoints = emptyList(),
                    corridorWidthMeters = 120.0,
                    nowMs = baseNowMs
                )
                engine.processLocationTick(
                    location = loc(lat, lng, 6.0f),
                    speedMph = 15.0,
                    tripSessionId = tripId,
                    settings = settings,
                    roadName = roadName,
                    roadUseTags = emptyList(),
                    speedLimitMph = speedLimitMph,
                    favorites = favorites,
                    gpsLossZones = emptyList(),
                    routePoints = emptyList(),
                    corridorWidthMeters = 120.0,
                    nowMs = baseNowMs + durationMs
                )
                engine.updateCachedLearnedControls(repo.getLearnedRoadControlsSnapshot())
            }

            // 1. Degraded GPS (> 20m) & interstate & Favorite 60m exclusion are rejected
            simulateStop(40.7000, -73.9000, 3_000L, "t_bad_gps", "Elm St", 1_000_000L, accuracy = 35f)
            simulateStop(40.7000, -73.9000, 3_000L, "t_bad_gps_2", "Elm St", 2_000_000L, accuracy = 35f)
            simulateStop(40.7100, -73.9100, 20_000L, "t_hwy_1", "I-95 North", 3_000_000L, speedLimitMph = 65)
            simulateStop(40.7100, -73.9100, 20_000L, "t_hwy_2", "I-95 North", 4_000_000L, speedLimitMph = 65)
            val homeFav = FavoriteDestination(
                id = "home",
                slotType = FavoriteSlotType.HOME,
                label = "Home",
                destination = RouteDestination("h", "Home", "1 Home", 40.7200, -73.9200)
            )
            simulateStop(40.7200, -73.9200, 4_000L, "t_fav_1", "Driveway", 5_000_000L, favorites = listOf(homeFav))
            simulateStop(40.7200, -73.9200, 4_000L, "t_fav_2", "Driveway", 6_000_000L, favorites = listOf(homeFav))
            assertTrue(repo.getLearnedRoadControlsSnapshot().isEmpty())

            // 2. Non-highway stop sign promotes CANDIDATE at 2 trips -> CONFIRMED at 3 trips
            simulateStop(40.7300, -73.9300, 3_000L, "trip_a", "Maple Ave", 10_000_000L)
            assertTrue(repo.getLearnedRoadControlsSnapshot().isEmpty()) // Pending 1st trip
            simulateStop(40.7300, -73.9300, 3_200L, "trip_b", "Maple Ave", 20_000_000L)
            val afterTwo = repo.getLearnedRoadControlsSnapshot()
            assertEquals(1, afterTwo.size)
            assertEquals(LearnedRoadControlEntity.TYPE_STOP_SIGN, afterTwo.first().controlType)
            assertEquals(LearnedRoadControlEntity.STATUS_CANDIDATE, afterTwo.first().status)

            simulateStop(40.7300, -73.9300, 2_800L, "trip_c", "Maple Ave", 30_000_000L)
            val afterThree = repo.getLearnedRoadControlsSnapshot()
            assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, afterThree.first().status)

            // 3. Signalized parkway (Bronx River Pkwy) supports TRAFFIC_LIGHT learning
            simulateStop(40.9000, -73.8300, 18_000L, "brp_1", "Bronx River Pkwy", 40_000_000L, speedLimitMph = 45)
            simulateStop(40.9000, -73.8300, 22_000L, "brp_2", "BRP North", 50_000_000L, speedLimitMph = 45)
            val brpNode = repo.getLearnedRoadControlsSnapshot().firstOrNull {
                it.roadName?.contains("Bronx", ignoreCase = true) == true ||
                    it.roadName?.contains("BRP", ignoreCase = true) == true
            }
            assertNotNull(brpNode)
            assertEquals(LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT, brpNode!!.controlType)

            // Confirm BRP node, then verify 0.5-mi lookahead returns CONFIRMED learned controls within 804m
            repo.updateRoadControlStatus(brpNode.id, LearnedRoadControlEntity.STATUS_CONFIRMED)
            engine.updateCachedLearnedControls(repo.getLearnedRoadControlsSnapshot())

            val carApprox300mSouth = Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 40.7273 // ~300 m south of 40.7300
                longitude = -73.9300
                bearing = 0f
                speed = 12f
                accuracy = 5f
            }
            val upcoming = engine.evaluateUpcomingRoadControls(
                location = carApprox300mSouth,
                routePoints = emptyList(),
                corridorWidthMeters = 120.0
            )
            assertTrue(
                upcoming.any {
                    it.source == RoadControlSource.LEARNED &&
                        it.controlType == RoadControlType.STOP_SIGN &&
                        it.status == RoadControlStatus.CONFIRMED &&
                        it.distanceMeters in 200..400
                }
            )

            // Verify Overpass JSON parser
            val osmParsed = OverpassRoadControlClient.parseOverpassJson(
                """{"elements":[{"id":555,"lat":40.731,"lon":-73.930,"tags":{"highway":"traffic_signals","name":"Main St"}}]}"""
            )
            assertEquals(1, osmParsed.size)
            assertEquals(RoadControlType.TRAFFIC_LIGHT, osmParsed.first().controlType)
        } finally {
            db.close()
        }

        // Verify Room MIGRATION_4_5 creates learned_road_controls & imported_traffic_cameras cleanly
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(appContext)
                .name(null) // in-memory SQLite DB
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        // Empty v4 baseline to run MIGRATION_4_5 directly
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        try {
            val rawDb = helper.writableDatabase
            RadarAlertDatabase.MIGRATION_4_5.migrate(rawDb)
            rawDb.query("SELECT name FROM sqlite_master WHERE type='table'").use { cursor ->
                val tables = HashSet<String>()
                while (cursor.moveToNext()) tables.add(cursor.getString(0))
                assertTrue(tables.contains("learned_road_controls"))
                assertTrue(tables.contains("imported_traffic_cameras"))
            }
        } finally {
            helper.close()
        }
    }

    // -------------------------------------------------------------------------
    // 4. Two-Flavor Parity, Diagnostics Trim, 7-Tap Unlock & Build 66 Stamp
    // -------------------------------------------------------------------------

    @Test
    fun `build 66 identity, flavor AA compliance lock, 7-tap unlock, and Diagnostics Play Store trim behave cleanly`() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(66, BuildConfig.VERSION_CODE)
        assertEquals("66.11.4", BuildConfig.VERSION_NAME)

        // Play Store flavor locks playCompliantAaLayoutEnabled = true; enthusiast allows toggling
        val prevAa = RadarAppState.playCompliantAaLayoutEnabled.value
        try {
            RadarAppState.updatePlayCompliantAaLayoutEnabled(false)
            if (BuildConfig.IS_PLAY_STORE) {
                assertTrue(RadarAppState.playCompliantAaLayoutEnabled.value)
            } else {
                assertFalse(RadarAppState.playCompliantAaLayoutEnabled.value)
            }
        } finally {
            RadarAppState.updatePlayCompliantAaLayoutEnabled(prevAa)
        }

        // 7-tap unlock state machine on VersionTapTracker
        val tracker = VersionTapTracker()
        for (i in 1..6) {
            val res = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = 1_000L + i * 100L)
            assertFalse(res.unlockedNow)
        }
        val seventh = tracker.registerTap(isDiagnosticsAlreadyUnlocked = false, nowMs = 2_000L)
        assertTrue(seventh.unlockedNow)

        // DiagnosticsContent Play Store trim vs Enthusiast controls
        composeRule.setContent {
            RadarHudTheme {
                DiagnosticsContent(
                    entries = emptyList(),
                    totalCaptured = 0L,
                    isPaused = false,
                    unidenState = UnidenConnectionState.Disconnected,
                    telemetryStats = TelemetryStats(),
                    isScanningBle = false,
                    r8Muted = false,
                    onNavigateBack = {},
                    onTogglePause = {},
                    onClear = {},
                    onExportText = { "" },
                    onSendMuteTx = {},
                    onSendMarkTx = {},
                    onToggleScanBle = {}
                )
            }
        }

        composeRule.waitForIdle()
        val listNode = composeRule.onNodeWithTag("diagnostics_hex_stream_list")
        listNode.performScrollToNode(hasTestTag("diagnostics_copy_full_snapshot_button"))
        composeRule.onNodeWithTag("diagnostics_copy_full_snapshot_button").assertExists()

        listNode.performScrollToNode(hasTestTag("diagnostics_scan_ble_button"))
        composeRule.onNodeWithTag("diagnostics_scan_ble_button").assertExists()

        if (BuildConfig.IS_PLAY_STORE) {
            composeRule.onNodeWithTag("diagnostics_tx_mute_button").assertDoesNotExist()
            listNode.performScrollToNode(hasTestTag("diagnostics_menu_active_toggle"))
            composeRule.onNodeWithTag("diagnostics_bandit_mode_toggle").assertDoesNotExist()
            composeRule.onNodeWithTag("diagnostics_play_compliant_aa_card").assertDoesNotExist()
            assertTrue(composeRule.onAllNodesWithTag("diagnostics_self_mode_replay_card").fetchSemanticsNodes().isEmpty())
        } else {
            composeRule.onNodeWithTag("diagnostics_tx_mute_button").assertExists()
            listNode.performScrollToNode(hasTestTag("diagnostics_bandit_mode_toggle"))
            composeRule.onNodeWithTag("diagnostics_bandit_mode_toggle").assertExists()
            listNode.performScrollToNode(hasTestTag("diagnostics_play_compliant_aa_card"))
            composeRule.onNodeWithTag("diagnostics_play_compliant_aa_card").assertExists()
            listNode.performScrollToNode(hasTestTag("diagnostics_self_mode_replay_card"))
            composeRule.onNodeWithTag("diagnostics_self_mode_replay_card").assertExists()
        }
    }
}
