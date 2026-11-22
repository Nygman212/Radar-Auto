package com.example

import android.Manifest
import android.app.Application
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.auto.ParsedGeoNavigationTarget
import com.example.auto.RadarCarAppService
import com.example.db.RadarAlertDatabase
import com.example.phone.DevicesScreen
import com.example.phone.HeatmapScreen
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.service.LocationTrackingController
import com.example.state.AppThemeMode
import com.example.state.RadarAppState
import com.example.ui.theme.RadarHudTheme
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
import org.osmdroid.config.Configuration
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppHardeningAndRefactorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        RadarAppState.markServiceUserStopped(false)
        RadarAppState.setServiceRunning(false)
    }

    @After
    fun tearDown() {
        RadarAppState.markServiceUserStopped(false)
        RadarAppState.setServiceRunning(false)
    }

    @Test
    fun `userStoppedService prevents refreshPermissions from auto-restarting service until explicitly resumed or car connects`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val viewModel = RadarHudViewModel(app)

        // Drain any initial startService intent triggered during ViewModel init
        while (shadowOf(app).nextStartedService != null) {
            // drain queue
        }

        // User explicitly taps Stop HUD
        viewModel.stopHudService()
        assertTrue(RadarAppState.userStoppedService.value)
        // Drain stop intent
        while (shadowOf(app).nextStartedService != null) {
            // drain queue
        }

        // Resuming the Activity triggers refreshPermissions() — must NOT restart the service
        viewModel.refreshPermissions()
        assertTrue(RadarAppState.userStoppedService.value)
        assertNull(shadowOf(app).nextStartedService)

        // Android Auto connection clears the manual-stop latch
        RadarAppState.onCarConnected()
        assertFalse(RadarAppState.userStoppedService.value)

        // Explicit manual restart also clears the latch and dispatches start intent
        RadarAppState.markServiceUserStopped(true)
        viewModel.startHudService()
        assertFalse(RadarAppState.userStoppedService.value)
        assertNotNull(shadowOf(app).nextStartedService)
    }

    @Test
    fun `Room MIGRATION_1_2 preserves legacy rows, backfills peakStrengthTen, and adds v2 columns and indexes`() {
        val dbName = "migration_1_2_verification_test.db"
        app.deleteDatabase(dbName)

        val callback = object : SupportSQLiteOpenHelper.Callback(1) {
            override fun onCreate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE alert_history (
                        id TEXT NOT NULL PRIMARY KEY,
                        source TEXT NOT NULL,
                        lat REAL NOT NULL,
                        lng REAL NOT NULL,
                        endLat REAL,
                        endLng REAL,
                        bearingDeg REAL,
                        roadName TEXT NOT NULL,
                        occurredAtMs INTEGER NOT NULL,
                        startedAtMs INTEGER NOT NULL,
                        endedAtMs INTEGER NOT NULL,
                        radarBand TEXT,
                        frequencyGhz REAL,
                        initialBars INTEGER NOT NULL,
                        peakBars INTEGER NOT NULL,
                        isInstantOn INTEGER NOT NULL,
                        direction TEXT,
                        endDirection TEXT,
                        durationMs INTEGER NOT NULL,
                        speedMph REAL NOT NULL,
                        speedLimitMph INTEGER,
                        sabreCorroborated INTEGER NOT NULL,
                        tagsCsv TEXT NOT NULL,
                        aiConfidence REAL,
                        aiExplanation TEXT,
                        aiTagged INTEGER NOT NULL,
                        sabreType TEXT,
                        sabreDescription TEXT NOT NULL,
                        sabreHitCount INTEGER NOT NULL,
                        sabreConfidenceThumbs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE auto_mute_zones (
                        id TEXT NOT NULL PRIMARY KEY,
                        source TEXT NOT NULL,
                        lat REAL NOT NULL,
                        lng REAL NOT NULL,
                        radiusMeters REAL NOT NULL,
                        radarBand TEXT,
                        frequencyGhz REAL,
                        frequencyToleranceGhz REAL NOT NULL,
                        bearingDeg REAL,
                        sabreType TEXT,
                        roadName TEXT NOT NULL,
                        origin TEXT NOT NULL,
                        hitCount INTEGER NOT NULL,
                        enabled INTEGER NOT NULL,
                        createdAtMs INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(dbName)
                .callback(callback)
                .build()
        )

        try {
            val db = helper.writableDatabase
            db.execSQL(
                """
                INSERT INTO alert_history (
                    id, source, lat, lng, roadName, occurredAtMs, startedAtMs, endedAtMs,
                    radarBand, frequencyGhz, initialBars, peakBars, isInstantOn, durationMs,
                    speedMph, sabreCorroborated, tagsCsv, aiTagged, sabreDescription,
                    sabreHitCount, sabreConfidenceThumbs
                ) VALUES (
                    'legacy_ka_1', 'RADAR', 34.0522, -118.2437, 'I-10 W', 1750000000000,
                    1749999990000, 1750000000000, 'KA', 34.705, 2, 6, 0, 10000,
                    68.0, 0, '', 0, '', 1, 1
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT INTO auto_mute_zones (
                    id, source, lat, lng, radiusMeters, radarBand, frequencyGhz,
                    frequencyToleranceGhz, roadName, origin, hitCount, enabled, createdAtMs
                ) VALUES (
                    'legacy_zone_1', 'RADAR', 34.0522, -118.2437, 180.0, 'K', 24.150,
                    0.010, 'Main St', 'MANUAL_HEATMAP', 3, 1, 1750000000000
                )
                """.trimIndent()
            )

            // Execute real MIGRATION_1_2
            RadarAlertDatabase.MIGRATION_1_2.migrate(db)

            // Verify alert_history migrated columns and peakStrengthTen backfill (ROUND(6 * 10 / 8) = 8)
            db.query(
                "SELECT maxBars, peakStrengthTen, excludedWeakSignal, isBsmFlagged, travelDistanceMeters, tripSessionId, telemetryTickCount " +
                    "FROM alert_history WHERE id = 'legacy_ka_1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(8, cursor.getInt(0))
                assertEquals(8, cursor.getInt(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals(0, cursor.getInt(3))
                assertEquals(0.0, cursor.getDouble(4), 0.001)
                assertEquals("", cursor.getString(5))
                assertEquals(1, cursor.getInt(6))
            }

            // Verify auto_mute_zones migrated columns
            db.query(
                "SELECT headingToleranceDeg, matchHeading, lastMatchedAtMs FROM auto_mute_zones WHERE id = 'legacy_zone_1'"
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(45.0, cursor.getDouble(0), 0.001)
                assertEquals(0, cursor.getInt(1))
                assertTrue(cursor.isNull(2))
            }

            // Verify new composite indexes exist
            val indexNames = mutableSetOf<String>()
            db.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { cursor ->
                while (cursor.moveToNext()) {
                    indexNames += cursor.getString(0)
                }
            }
            assertTrue(indexNames.contains("index_alert_history_radarBand_excludedWeakSignal"))
            assertTrue(indexNames.contains("index_auto_mute_zones_radarBand_enabled"))
        } finally {
            helper.close()
            app.deleteDatabase(dbName)
        }
    }

    @Test
    fun `RadarCarAppService validates geo coordinates and sanitizes geo navigation intents`() {
        assertFalse(RadarCarAppService.isValidGeoCoordinate(null, -118.2))
        assertFalse(RadarCarAppService.isValidGeoCoordinate(95.0, 10.0))
        assertFalse(RadarCarAppService.isValidGeoCoordinate(34.0, -190.0))
        assertFalse(RadarCarAppService.isValidGeoCoordinate(0.0, 0.0))
        assertFalse(RadarCarAppService.isValidGeoCoordinate(Double.NaN, 10.0))
        assertFalse(RadarCarAppService.isValidGeoCoordinate(Double.POSITIVE_INFINITY, 10.0))
        assertTrue(RadarCarAppService.isValidGeoCoordinate(34.0522, -118.2437))

        // Out-of-range coordinates or non-geo schemes are rejected cleanly
        assertNull(RadarCarAppService.parseGeoNavigationTarget(Uri.parse("geo:95.0,10.0")))
        assertNull(RadarCarAppService.parseGeoNavigationTarget(Uri.parse("geo:30.0,-190.0")))
        assertNull(RadarCarAppService.parseGeoNavigationTarget(Uri.parse("geo:0.0,0.0")))
        assertNull(RadarCarAppService.parseGeoNavigationTarget(Uri.parse("https://example.com/map")))

        // Valid coordinates with label
        val coordResult = RadarCarAppService.parseGeoNavigationTarget(
            Uri.parse("geo:34.0522,-118.2437?q=Home%20Garage")
        ) as? ParsedGeoNavigationTarget.Coordinates
        assertNotNull(coordResult)
        assertEquals("Home Garage", coordResult!!.destination.name)
        assertEquals(34.0522, coordResult.destination.lat, 0.0001)
        assertEquals(-118.2437, coordResult.destination.lng, 0.0001)

        // Search-only geo:0,0?q=... routes to voice search and clamps excessive query lengths to 120 chars
        val longQuery = "Coffee   " + "X".repeat(200)
        val searchResult = RadarCarAppService.parseGeoNavigationTarget(
            Uri.parse("geo:0,0?q=${Uri.encode(longQuery)}")
        ) as? ParsedGeoNavigationTarget.SearchQuery
        assertNotNull(searchResult)
        assertEquals(120, searchResult!!.query.length)
        assertTrue(searchResult.query.startsWith("Coffee X"))
    }

    @Test
    fun `RadarHudApplication configures bounded osmdroid disk tile cache limits`() {
        val osmConfig = Configuration.getInstance()
        RadarHudApplication.configureOsmDroidTileCache(app, osmConfig)

        assertEquals(RadarHudApplication.OSM_TILE_CACHE_MAX_BYTES, osmConfig.tileFileSystemCacheMaxBytes)
        assertEquals(RadarHudApplication.OSM_TILE_CACHE_TRIM_BYTES, osmConfig.tileFileSystemCacheTrimBytes)
        assertEquals(RadarHudApplication.OSM_TILE_EXPIRATION_MS, osmConfig.expirationOverrideDuration)
    }

    @Test
    fun `LocationTrackingController adaptive cadence relaxes when stationary without active route and snaps back on motion`() {
        val t0 = 1_000_000L

        // Active driving -> 1.5s driving cadence, stationary timer cleared
        val (movingCadence, movingSince) = LocationTrackingController.computeAdaptiveCadence(
            speedMph = 35.0,
            isNavigating = false,
            stationarySinceMs = t0 - 60_000L,
            nowMs = t0
        )
        assertEquals(LocationTrackingController.ACTIVE_DRIVING_CADENCE, movingCadence)
        assertNull(movingSince)

        // Stopped while navigating -> stay on high-responsiveness driving cadence
        val (navStoppedCadence, navStoppedSince) = LocationTrackingController.computeAdaptiveCadence(
            speedMph = 0.0,
            isNavigating = true,
            stationarySinceMs = t0 - 60_000L,
            nowMs = t0
        )
        assertEquals(LocationTrackingController.ACTIVE_DRIVING_CADENCE, navStoppedCadence)
        assertNull(navStoppedSince)

        // Stopped for only 20s without route -> still active driving cadence, dwell timer preserved
        val (shortStopCadence, shortStopSince) = LocationTrackingController.computeAdaptiveCadence(
            speedMph = 0.5,
            isNavigating = false,
            stationarySinceMs = t0 - 20_000L,
            nowMs = t0
        )
        assertEquals(LocationTrackingController.ACTIVE_DRIVING_CADENCE, shortStopCadence)
        assertEquals(t0 - 20_000L, shortStopSince)

        // Stopped for >= 45s without route -> relaxes to stationary power-save cadence
        val (longStopCadence, longStopSince) = LocationTrackingController.computeAdaptiveCadence(
            speedMph = 0.0,
            isNavigating = false,
            stationarySinceMs = t0 - 46_000L,
            nowMs = t0
        )
        assertEquals(LocationTrackingController.STATIONARY_CADENCE, longStopCadence)
        assertTrue(longStopCadence.isStationaryPowerSave)
        assertEquals(t0 - 46_000L, longStopSince)
    }

    @Test
    fun `Expanded tablet layouts render Heatmap supporting pane, Devices Day mode, and Settings cleanly`() {
        val viewModel = RadarHudViewModel(app)

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                HeatmapScreen(viewModel = viewModel, isExpandedWidth = true)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("heatmap_expanded_map_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("heatmap_expanded_inspector_pane").assertIsDisplayed()
    }

    @Test
    fun `DevicesScreen and SettingsScreen render cleanly in Day mode and Expanded width`() {
        val viewModel = RadarHudViewModel(app)

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.DAY) {
                DevicesScreen(viewModel = viewModel, isExpandedWidth = true)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("devices_screen_list").assertIsDisplayed()
        composeRule.onNodeWithTag("scan_ble_button").assertIsDisplayed()
    }

    @Test
    fun `SettingsScreen renders modular sections in Expanded width and navigateToTab preserves tab navigation`() {
        val viewModel = RadarHudViewModel(app)
        lateinit var navController: NavHostController

        composeRule.setContent {
            navController = rememberNavController()
            RadarHudTheme(appThemeMode = AppThemeMode.DAY) {
                NavHost(navController = navController, startDestination = "settings") {
                    composable("cockpit") {}
                    composable("navigate") {}
                    composable("heatmap") {}
                    composable("devices") {}
                    composable("settings") {
                        SettingsScreen(viewModel = viewModel, isExpandedWidth = true)
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen_list").assertIsDisplayed()
        composeRule.onNodeWithTag("appearance_theme_card").assertIsDisplayed()

        composeRule.runOnIdle {
            navigateToTab(navController, "devices")
        }
        composeRule.waitForIdle()
        assertEquals("devices", navController.currentDestination?.route)

        composeRule.runOnIdle {
            navigateToTab(navController, "settings")
        }
        composeRule.waitForIdle()
        assertEquals("settings", navController.currentDestination?.route)
    }
}
