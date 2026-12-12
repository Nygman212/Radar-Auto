package com.example

import android.app.Application
import android.content.Context
import android.location.Location
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.example.db.TrafficCameraDao
import com.example.db.TrafficCameraEntity
import com.example.phone.AboutScreen
import com.example.phone.NavigateScreen
import com.example.phone.PhoneNavigateMapAlertFilter
import com.example.phone.RadarHudViewModel
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.NavigatorHolder
import com.example.service.OverpassCameraClient
import com.example.service.OverpassRoadControlClient
import com.example.service.TrafficCameraRepository
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SettingsStore
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraDbStatus
import com.example.state.TrafficCameraType
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Step118IntegratedVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var appContext: Context

    private class FakeTrafficCameraDao(
        initial: List<TrafficCameraEntity> = emptyList()
    ) : TrafficCameraDao {
        private val items = LinkedHashMap<String, TrafficCameraEntity>().apply {
            initial.forEach { put(it.id, it) }
        }
        private val flow = MutableStateFlow(items.values.toList())
        var replaceOsmCallCount: Int = 0
            private set

        private fun publish() {
            flow.value = items.values.sortedByDescending { it.updatedAtMs }
        }

        override suspend fun getAllCameras(): List<TrafficCameraEntity> =
            items.values.sortedByDescending { it.updatedAtMs }

        override fun observeAllCameras(): Flow<List<TrafficCameraEntity>> = flow.asStateFlow()

        override suspend fun countAll(): Int = items.size

        override suspend fun upsertCameras(cameras: List<TrafficCameraEntity>) {
            cameras.forEach { items[it.id] = it }
            publish()
        }

        override suspend fun deleteOsmCameras() {
            items.entries.removeIf { it.value.source == "OSM" }
            publish()
        }

        override suspend fun replaceOsmCameras(cameras: List<TrafficCameraEntity>) {
            replaceOsmCallCount += 1
            deleteOsmCameras()
            if (cameras.isNotEmpty()) {
                upsertCameras(cameras)
            }
        }

        override suspend fun pruneOlderThan(cutoffMs: Long): Int {
            val before = items.size
            items.entries.removeIf { it.value.updatedAtMs < cutoffMs }
            publish()
            return before - items.size
        }

        override suspend fun deleteAll() {
            items.clear()
            publish()
        }
    }

    private class LocalStubOverpassServer(
        private val statusCode: Int,
        private val responseBody: String,
        private val responseDelayMs: Long = 0L
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val requestCount = AtomicInteger(0)
        val url: String = "http://127.0.0.1:${socket.localPort}/api/interpreter"

        private val worker = Thread {
            while (running.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                try {
                    client.soTimeout = 3000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                    reader.readLine()
                    var contentLength = 0
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                        val idx = header.indexOf(':')
                        if (idx > 0 && header.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                            contentLength = header.substring(idx + 1).trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val buf = CharArray(contentLength)
                        var readTotal = 0
                        while (readTotal < contentLength) {
                            val n = reader.read(buf, readTotal, contentLength - readTotal)
                            if (n <= 0) break
                            readTotal += n
                        }
                    }
                    requestCount.incrementAndGet()
                    if (responseDelayMs > 0L) {
                        runCatching { Thread.sleep(responseDelayMs) }
                    }
                    val bodyBytes = responseBody.toByteArray(StandardCharsets.UTF_8)
                    val reason = if (statusCode == 200) "OK" else "Error"
                    val headers = "HTTP/1.1 $statusCode $reason\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    val out = client.getOutputStream()
                    out.write(headers.toByteArray(StandardCharsets.UTF_8))
                    out.write(bodyBytes)
                    out.flush()
                } catch (_: Throwable) {
                    // ignore closed socket on teardown
                } finally {
                    runCatching { client.close() }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            runCatching { worker.join(500) }
        }
    }

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        val dataStoreDir = File(appContext.filesDir, "datastore")
        if (dataStoreDir.exists()) {
            dataStoreDir.deleteRecursively()
        }
        NavigatorHolder.cleanup()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.endActiveRouteEarly()
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
        RadarAppState.updateTrafficCameras(emptyList())
        RadarAppState.updateTrafficCameraDbStatus(TrafficCameraDbStatus())
        RadarAppState.updateWzSabreInstalled(false)
    }

    @After
    fun tearDown() {
        NavigatorHolder.cleanup()
        RadarAppState.endActiveRouteEarly()
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.NO_FIX)
        RadarAppState.updateWzSabreInstalled(false)
    }

    private fun testLocation(lat: Double = 37.7749, lng: Double = -122.4194, bearing: Float = 0f): Location =
        Location("test").apply {
            latitude = lat
            longitude = lng
            this.bearing = bearing
            speed = 18f
        }

    // =========================================================================
    // Fix 1 - Overpass Camera Failover & Status (Step 11.8a)
    // =========================================================================

    @Test
    fun fix1_overpassFailoverCovers429_5xx_timeout_networkError_andOverloadRemark_preservingCache() = runBlocking {
        val validJson = """
            {
              "elements": [
                {
                  "type": "node", "id": 8801, "lat": 37.7755, "lon": -122.4190,
                  "tags": { "highway": "speed_camera", "maxspeed": "45 mph" }
                }
              ]
            }
        """.trimIndent()

        val overloadRemarkJson = """
            {
              "version": 0.6,
              "remark": "runtime error: Query timed out in \"query\" at line 1 after 25 seconds.",
              "elements": []
            }
        """.trimIndent()

        val seededInitial = listOf(
            TrafficCameraEntity.fromModel(
                TrafficCamera(
                    id = "osm_cached_1",
                    type = TrafficCameraType.SPEED_CAMERA,
                    lat = 37.76,
                    lng = -122.41,
                    source = "OSM",
                    updatedAtMs = 123_456L
                )
            ),
            TrafficCameraEntity.fromModel(
                TrafficCamera(
                    id = "sabre_cached_1",
                    type = TrafficCameraType.RED_LIGHT_CAMERA,
                    lat = 37.77,
                    lng = -122.42,
                    source = "SABRE",
                    updatedAtMs = 123_457L
                )
            )
        )

        // 1a. Primary HTTP 429 -> Fallback OK + live progress + friendly message
        LocalStubOverpassServer(429, """{"error":"too many requests"}""").use { primary429 ->
            LocalStubOverpassServer(200, validJson).use { fallbackOk ->
                val dao = FakeTrafficCameraDao(seededInitial)
                val repo = TrafficCameraRepository(dao, mirrors = listOf(primary429.url, fallbackOk.url))
                val progressStages = mutableListOf<String>()
                val res = repo.refreshRegionalCamerasNow(
                    location = testLocation(),
                    radiusMiles = 50,
                    nowMs = 500_000L,
                    onMirrorAttempt = { label, isFallback ->
                        progressStages.add(OverpassCameraClient.formatLiveProgressMessage(label, isFallback))
                    }
                )
                assertTrue(res.success)
                assertEquals(OverpassCameraClient.FALLBACK_1_LABEL, res.mirrorLabel)
                assertTrue(res.usedFallback)
                assertEquals(2, progressStages.size)
                assertEquals("Downloading from Primary server…", progressStages[0])
                assertEquals("Primary server unavailable — trying Fallback 1 server…", progressStages[1])
                assertTrue(
                    res.formatUserStatusMessage(50, "GPS").contains("Fallback 1 server after Primary failed")
                )
            }
        }

        // 1b. Primary HTTP 502 (5xx) -> Fallback OK
        LocalStubOverpassServer(502, "Bad Gateway").use { primary502 ->
            LocalStubOverpassServer(200, validJson).use { fallbackOk ->
                val dao = FakeTrafficCameraDao(seededInitial)
                val repo = TrafficCameraRepository(dao, mirrors = listOf(primary502.url, fallbackOk.url))
                val res = repo.refreshRegionalCamerasNow(location = testLocation(), radiusMiles = 50, nowMs = 510_000L)
                assertTrue(res.success)
                assertEquals(OverpassCameraClient.FALLBACK_1_LABEL, res.mirrorLabel)
                assertTrue(res.formatTechnicalAttemptsSummary().contains("HTTP 502"))
            }
        }

        // 1c. Primary Timeout -> Fallback OK
        val fastClient = okhttp3.OkHttpClient.Builder()
            .connectTimeout(400L, TimeUnit.MILLISECONDS)
            .readTimeout(150L, TimeUnit.MILLISECONDS)
            .build()
        LocalStubOverpassServer(200, validJson, responseDelayMs = 450L).use { primarySlow ->
            LocalStubOverpassServer(200, validJson).use { fallbackOk ->
                val dao = FakeTrafficCameraDao(seededInitial)
                val repo = TrafficCameraRepository(
                    dao = dao,
                    mirrors = listOf(primarySlow.url, fallbackOk.url),
                    httpClient = fastClient
                )
                val res = repo.refreshRegionalCamerasNow(location = testLocation(), radiusMiles = 50, nowMs = 520_000L)
                assertTrue(res.success)
                assertEquals(OverpassCameraClient.FALLBACK_1_LABEL, res.mirrorLabel)
                assertTrue(res.formatTechnicalAttemptsSummary().contains("timeout", ignoreCase = true))
            }
        }

        // 1d. Primary Network Error (closed socket / connection refused) -> Fallback OK
        val closedSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val deadPrimaryUrl = "http://127.0.0.1:${closedSocket.localPort}/api/interpreter"
        closedSocket.close()
        LocalStubOverpassServer(200, validJson).use { fallbackOk ->
            val dao = FakeTrafficCameraDao(seededInitial)
            val repo = TrafficCameraRepository(
                dao = dao,
                mirrors = listOf(deadPrimaryUrl, fallbackOk.url),
                httpClient = fastClient
            )
            val res = repo.refreshRegionalCamerasNow(location = testLocation(), radiusMiles = 50, nowMs = 530_000L)
            assertTrue(res.success)
            assertEquals(OverpassCameraClient.FALLBACK_1_LABEL, res.mirrorLabel)
            assertTrue(res.usedFallback)
        }

        // 1e. Primary Overpass Overload Remark (200 OK with empty elements + runtime error remark) -> Fallback OK
        LocalStubOverpassServer(200, overloadRemarkJson).use { primaryOverload ->
            LocalStubOverpassServer(200, validJson).use { fallbackOk ->
                val dao = FakeTrafficCameraDao(seededInitial)
                val repo = TrafficCameraRepository(dao, mirrors = listOf(primaryOverload.url, fallbackOk.url))
                val res = repo.refreshRegionalCamerasNow(location = testLocation(), radiusMiles = 50, nowMs = 540_000L)
                assertTrue(res.success)
                assertEquals(OverpassCameraClient.FALLBACK_1_LABEL, res.mirrorLabel)
                assertTrue(res.usedFallback)
            }
        }

        // 1f. Both Primary & Fallback fail -> existing cached OSM + WzSabre cameras and lastUpdatedMs untouched
        val store = SettingsStore(appContext)
        store.saveTrafficCameraDbMetadata(
            speedCameraCount = 1,
            redLightCameraCount = 1,
            combinedCameraCount = 0,
            totalCameraCount = 2,
            lastUpdatedMs = 999_000L,
            lastMirrorLabel = OverpassCameraClient.PRIMARY_LABEL
        )
        LocalStubOverpassServer(429, "Rate Limited").use { primary429 ->
            LocalStubOverpassServer(503, "Unavailable").use { fallback503 ->
                val dao = FakeTrafficCameraDao(seededInitial)
                val repo = TrafficCameraRepository(dao, mirrors = listOf(primary429.url, fallback503.url))
                val failRes = repo.refreshRegionalCamerasNow(location = testLocation(), radiusMiles = 50, nowMs = 600_000L)
                assertFalse(failRes.success)
                assertEquals(0, dao.replaceOsmCallCount)
                assertEquals(2, failRes.cameras.size)
                assertTrue(failRes.cameras.any { it.id == "osm_cached_1" && it.source == "OSM" })
                assertTrue(failRes.cameras.any { it.id == "sabre_cached_1" && it.source == "SABRE" })
                assertEquals(0L, failRes.updatedAtMs)
                assertEquals("Primary and Fallback 1 servers failed — kept 2 cached camera(s).", failRes.formatUserStatusMessage(50, "GPS"))
            }
        }
        val persistedAfterFailure = store.getTrafficCameraDbStatus()
        assertEquals(999_000L, persistedAfterFailure.lastUpdatedMs)
        assertEquals(OverpassCameraClient.PRIMARY_LABEL, persistedAfterFailure.lastMirrorLabel)

        // 1g. Persisted Diagnostics Source (Primary / Fallback) uses shared friendly formatter
        val diagPrimary = buildDiagnosticsSystemSnapshot(
            context = appContext,
            trafficCameraDbStatus = persistedAfterFailure,
            nowMs = 1_000_000L
        )
        assertEquals("[OK]", diagPrimary.trafficCameraCacheItem.badgeText)
        assertTrue(diagPrimary.trafficCameraCacheItem.value.contains("Source: Primary"))

        val fallbackSaved = store.saveTrafficCameraDbMetadata(
            speedCameraCount = 4,
            redLightCameraCount = 2,
            combinedCameraCount = 0,
            totalCameraCount = 6,
            lastUpdatedMs = 1_100_000L,
            lastMirrorLabel = OverpassCameraClient.FALLBACK_LABEL
        )
        val diagFallback = buildDiagnosticsSystemSnapshot(
            context = appContext,
            trafficCameraDbStatus = fallbackSaved,
            nowMs = 1_105_000L
        )
        assertEquals("[FALLBACK]", diagFallback.trafficCameraCacheItem.badgeText)
        assertTrue(diagFallback.trafficCameraCacheItem.value.contains("Source: Fallback"))

        // 1h. Separate OSM stop-sign/traffic-light road-control client remains single-URL overpass-api.de
        val roadControlUrlField = OverpassRoadControlClient::class.java.getDeclaredField("OVERPASS_URL").apply {
            isAccessible = true
        }
        assertEquals("https://overpass-api.de/api/interpreter", roadControlUrlField.get(OverpassRoadControlClient))
    }

    // =========================================================================
    // Fix 2 - Phone NavigateScreen Route-Active Alert Gate & Filtering (Step 11.8b)
    // =========================================================================

    @Test
    fun fix2_phoneNavigateMapAlertFilter_gatesIdleMapAndFiltersStaleHeatmapUnderCarAndPassed() {
        val nowMs = 1_750_000_000_000L
        val nowSec = nowMs / 1_000L
        val carPoint = LatLngPoint(37.7749, -122.4194)
        val route = listOf(
            LatLngPoint(37.7700, -122.4194),
            carPoint,
            LatLngPoint(37.7850, -122.4194)
        )

        val validAheadPolice = RoadAlert(
            id = "wz_live_ahead",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police ahead",
            lat = 37.7790, // ~456m north (ahead)
            lng = -122.4194,
            distanceMiles = 0.28,
            timestampSec = nowSec - 120L,
            source = "waze"
        )
        val historicalAlert = validAheadPolice.copy(
            id = "HEATMAP_cluster_1",
            source = "HEATMAP",
            rawSubtype = "HISTORICAL_ZONE"
        )
        val staleExpiredAlert = validAheadPolice.copy(
            id = "wz_stale_45m",
            timestampSec = nowSec - (45L * 60L)
        )
        val zeroTimestampAlert = validAheadPolice.copy(
            id = "wz_zero_ts",
            timestampSec = 0L
        )
        val underCarAlert = validAheadPolice.copy(
            id = "wz_under_car",
            lat = 37.7750, // ~11m from carPoint (<= 35m)
            lng = -122.4194
        )
        val passedBehindAlert = validAheadPolice.copy(
            id = "wz_passed_behind",
            lat = 37.7735, // ~155m (~510 ft) south (behind car)
            lng = -122.4194
        )

        val mixedAlerts = listOf(
            validAheadPolice,
            historicalAlert,
            staleExpiredAlert,
            zeroTimestampAlert,
            underCarAlert,
            passedBehindAlert
        )

        // When no route is active: zero alerts pass
        val idleResult = PhoneNavigateMapAlertFilter.filterActiveRouteAlerts(
            isRouteInProgress = false,
            alerts = mixedAlerts,
            carPoint = carPoint,
            carHeadingDeg = 0.0,
            routePoints = emptyList(),
            nowEpochMs = nowMs
        )
        assertTrue("Expected zero alerts when no route is active", idleResult.isEmpty())

        // When route IS active: only genuinely active, non-expired ahead alert survives
        val activeResult = PhoneNavigateMapAlertFilter.filterActiveRouteAlerts(
            isRouteInProgress = true,
            alerts = mixedAlerts,
            carPoint = carPoint,
            carHeadingDeg = 0.0,
            routePoints = route,
            nowEpochMs = nowMs
        )
        assertEquals(listOf("wz_live_ahead"), activeResult.map { it.id })
    }

    @Test
    fun fix2AndFix3_phoneNavigateScreenIdleClean_noReportButton_noBanners() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = RadarHudViewModel(app)
        val loc = testLocation()
        RadarAppState.updateLocation(loc)
        RadarAppState.updateWzSabreInstalled(true)

        // Seed live + historical police alerts while NO route is active
        val nowSec = System.currentTimeMillis() / 1_000L
        val policeAlert = RoadAlert(
            id = "wz_idle_police",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police reported",
            lat = 37.7780,
            lng = -122.4194,
            distanceMiles = 0.21,
            timestampSec = nowSec,
            source = "waze"
        )
        RadarAppState.updateSabreAlerts(
            raw = listOf(policeAlert),
            filtered = listOf(policeAlert),
            mode = FilterMode.CRUISE_CONE
        )

        composeRule.setContent {
            RadarHudTheme {
                NavigateScreen(viewModel = viewModel, isExpandedWidth = false)
            }
        }
        composeRule.waitForIdle()

        // Core overview elements present
        composeRule.onNodeWithTag("navigate_screen_root").assertIsDisplayed()
        composeRule.onNodeWithTag("live_navigation_map").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_destination_search_bar").assertIsDisplayed()

        // Zero active alert banners & zero heatmap overlays on NavigateScreen when idle
        composeRule.onNodeWithTag("enlarged_map_radar_banner").assertDoesNotExist()
        composeRule.onNodeWithTag("heatmap_density_legend").assertDoesNotExist()
        composeRule.onNodeWithTag("hud_speed_radar_gauge").assertDoesNotExist()

        // Fix 3: REPORT button must NOT exist on phone NavigateScreen even when WzSabre is installed
        assertEquals(0, composeRule.onAllNodesWithText("REPORT", ignoreCase = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("quick_report_button").assertDoesNotExist()
    }

    @Test
    fun fix3_phoneNavigateScreenActiveRouteStillOmitsReportButton() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = RadarHudViewModel(app)
        val dest = RouteDestination(
            placeId = "dest_1",
            name = "Test Destination",
            address = "100 Main St",
            lat = 37.7850,
            lng = -122.4194
        )
        val plan = OpenRoutePlan(
            destination = dest,
            points = listOf(
                LatLngPoint(37.7749, -122.4194),
                LatLngPoint(37.7800, -122.4194),
                LatLngPoint(37.7850, -122.4194)
            ),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Head north",
                    roadName = "Market St",
                    maneuverLat = 37.7800,
                    maneuverLng = -122.4194,
                    distanceMeters = 1200,
                    durationSeconds = 90,
                    maneuverDirection = ManeuverDirection.STRAIGHT
                )
            ),
            totalDistanceMeters = 1200,
            totalDurationSeconds = 90
        )
        RadarAppState.updateLocation(testLocation())
        RadarAppState.updateWzSabreInstalled(true)
        RadarAppState.updateActiveDestination(dest)
        NavigatorHolder.seedAlternativePlansForTest(listOf(plan), selectedIndex = 0)

        composeRule.setContent {
            RadarHudTheme {
                NavigateScreen(viewModel = viewModel, isExpandedWidth = false)
            }
        }
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodesWithText("REPORT", ignoreCase = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("quick_report_button").assertDoesNotExist()
    }

    // =========================================================================
    // Fix 4 - Dynamic Version Display (AboutScreen & Diagnostics Snapshot)
    // =========================================================================

    @Test
    fun fix4_aboutScreenAndDiagnosticsSnapshotReadBuildConfigVersionDynamically() {
        assertTrue(BuildConfig.VERSION_CODE >= 75)
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        val expectedVersionText = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"

        composeRule.setContent {
            RadarHudTheme {
                AboutScreen(isExpandedWidth = false)
            }
        }
        composeRule.waitForIdle()

        assertTrue(
            "AboutScreen must display $expectedVersionText",
            composeRule.onAllNodesWithText(expectedVersionText, substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        )

        val snapshot = buildDiagnosticsSystemSnapshot(context = appContext)
        assertEquals(BuildConfig.VERSION_NAME, snapshot.versionName)
        assertEquals(BuildConfig.VERSION_CODE, snapshot.versionCode)
        val report = snapshot.formatFullSystemSnapshotReport()
        assertTrue(
            "Full System Snapshot must contain Build / Version: $expectedVersionText",
            report.contains("Build / Version: $expectedVersionText")
        )
    }
}
