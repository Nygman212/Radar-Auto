package com.example

import android.app.Application
import android.content.Context
import android.location.Location
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.db.TrafficCameraDao
import com.example.db.TrafficCameraEntity
import com.example.phone.RadarHudViewModel
import com.example.phone.SettingsScreen
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.MapsConfig
import com.example.service.OverpassCameraClient
import com.example.service.TrafficCameraRepository
import com.example.state.ActiveThreatUiState
import com.example.state.AppThemeMode
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.FilterMode
import com.example.state.MachEHeadlightMode
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraDbStatus
import com.example.state.TrafficCameraType
import com.example.state.UnidenConnectionState
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class Step117CameraAndSettingsTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var appContext: Context
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var viewModel: RadarHudViewModel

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

    private class LocalStubHttpServer(
        private val statusCode: Int,
        private val responseBody: String,
        private val responseDelayMs: Long = 0L
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val requestCount = AtomicInteger(0)
        val receivedUserAgents = CopyOnWriteArrayList<String>()
        val url: String = "http://127.0.0.1:${socket.localPort}/api/interpreter"

        private val worker = Thread {
            while (running.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                try {
                    client.soTimeout = 3000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                    reader.readLine() // request line
                    var contentLength = 0
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                        val idx = header.indexOf(':')
                        if (idx > 0) {
                            val name = header.substring(0, idx).trim()
                            val value = header.substring(idx + 1).trim()
                            if (name.equals("User-Agent", ignoreCase = true)) {
                                receivedUserAgents.add(value)
                            } else if (name.equals("Content-Length", ignoreCase = true)) {
                                contentLength = value.toIntOrNull() ?: 0
                            }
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
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.onCarDisconnected()
        RadarAppState.updateUnidenConnectionState(UnidenConnectionState.Disconnected)
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateDriverModeState(DriverModeProfilesState())
        RadarAppState.updateTrafficCameras(emptyList())
        RadarAppState.updateTrafficCameraDbStatus(TrafficCameraDbStatus())

        val baseline = RadarHudSettings(
            appThemeMode = AppThemeMode.NIGHT,
            bsmFilterEnabled = true,
            speedThresholdSuppressionEnabled = true,
            silentXBandAlerts = false,
            machEHeadlightMode = MachEHeadlightMode.SUNRISE_SUNSET,
            playCompliantAaLayoutEnabled = false
        )
        RadarAppState.updateSettings(baseline)
        val store = SettingsStore(appContext)
        runBlocking {
            store.switchDriverMode(DriverMode.ENTHUSIAST)
            store.saveSettings(baseline)
        }
        viewModelStore = ViewModelStore()
        viewModel = ViewModelProvider(
            viewModelStore,
            ViewModelProvider.AndroidViewModelFactory.getInstance(appContext as Application)
        )[RadarHudViewModel::class.java]
        viewModel.clearPassengerOverride()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        RadarAppState.stopNavigation(markTripEnded = false)
        RadarAppState.onCarDisconnected()
        RadarAppState.updateActiveThreatUiState(ActiveThreatUiState())
        RadarAppState.updateTrafficCameras(emptyList())
        RadarAppState.updateTrafficCameraDbStatus(TrafficCameraDbStatus())
    }

    private fun testLocation(lat: Double = 40.7580, lng: Double = -73.9855): Location =
        Location("test").apply {
            latitude = lat
            longitude = lng
        }

    @Test
    fun check1_overpassThreeSchemaQueryAndParsing_countsAndSiloDefaults() {
        // Radius normalization (25/50/100 mi, default 50)
        assertEquals(50, RadarHudSettings.DEFAULT_CAMERA_DOWNLOAD_RADIUS_MI)
        assertEquals(listOf(25, 50, 100), RadarHudSettings.ALLOWED_CAMERA_DOWNLOAD_RADII_MI)
        assertEquals(25, RadarHudSettings.normalizeCameraDownloadRadiusMi(10))
        assertEquals(50, RadarHudSettings.normalizeCameraDownloadRadiusMi(48))
        assertEquals(100, RadarHudSettings.normalizeCameraDownloadRadiusMi(120))

        // Query covers all 3 OSM schemas
        val query = OverpassCameraClient.buildOverpassQuery(lat = 40.758, lng = -73.9855, radiusMiles = 50)
        assertTrue(query.contains("""node["highway"="speed_camera"]"""))
        assertTrue(query.contains("""node["highway"="red_light_camera"]"""))
        assertTrue(query.contains("""relation["type"="enforcement"]["enforcement"~"^(maxspeed|traffic_signals|red_light)$"]"""))
        assertTrue(query.contains("out body center;>;out skel qt;"))

        // Parse JSON exercising all 3 schemas:
        // - node 101: standalone speed_camera (55 mph, camera:direction=90)
        // - node 102: standalone red_light_camera (direction=S)
        // - node 103: speed_camera device node merged with traffic_signals relation 202 -> COMBINED
        // - relation 201: maxspeed enforcement resolving device node 104 + from/to bearing + 80 kph -> ~50 mph
        // - relation 203: red_light enforcement using center fallback
        val sampleJson = """
            {
              "elements": [
                {
                  "type": "node", "id": 101, "lat": 40.7600, "lon": -73.9800,
                  "tags": { "highway": "speed_camera", "maxspeed": "55 mph", "camera:direction": "90", "name": "I-95 North" }
                },
                {
                  "type": "node", "id": 102, "lat": 40.7700, "lon": -73.9700,
                  "tags": { "highway": "red_light_camera", "direction": "S", "addr:street": "5th Ave" }
                },
                {
                  "type": "node", "id": 103, "lat": 40.7800, "lon": -73.9600,
                  "tags": { "highway": "speed_camera", "maxspeed": "35 mph" }
                },
                {
                  "type": "node", "id": 104, "lat": 40.7900, "lon": -73.9500
                },
                {
                  "type": "node", "id": 105, "lat": 40.7890, "lon": -73.9500
                },
                {
                  "type": "node", "id": 106, "lat": 40.7910, "lon": -73.9500
                },
                {
                  "type": "relation", "id": 201,
                  "tags": { "type": "enforcement", "enforcement": "maxspeed", "maxspeed": "80", "ref": "US-1" },
                  "members": [
                    { "type": "node", "ref": 104, "role": "device" },
                    { "type": "node", "ref": 105, "role": "from" },
                    { "type": "node", "ref": 106, "role": "to" }
                  ]
                },
                {
                  "type": "relation", "id": 202,
                  "tags": { "type": "enforcement", "enforcement": "traffic_signals", "direction": "270" },
                  "members": [
                    { "type": "node", "ref": 103, "role": "device" }
                  ]
                },
                {
                  "type": "relation", "id": 203,
                  "center": { "lat": 40.8000, "lon": -73.9400 },
                  "tags": { "type": "enforcement", "enforcement": "red_light", "name": "Main St" },
                  "members": []
                }
              ]
            }
        """.trimIndent()

        val parsed = OverpassCameraClient.parseOverpassJson(sampleJson, nowMs = 1_700_000_000_000L)
        assertEquals(5, parsed.size)

        val cam101 = parsed.first { it.id == "osm_101" }
        assertEquals(TrafficCameraType.SPEED_CAMERA, cam101.type)
        assertEquals(55, cam101.speedLimitMph)
        assertEquals(90.0, cam101.bearingDeg!!, 0.1)
        assertEquals("I-95 North", cam101.roadName)

        val cam102 = parsed.first { it.id == "osm_102" }
        assertEquals(TrafficCameraType.RED_LIGHT_CAMERA, cam102.type)
        assertEquals(180.0, cam102.bearingDeg!!, 0.1)

        val cam103 = parsed.first { it.id == "osm_103" }
        assertEquals(TrafficCameraType.COMBINED, cam103.type)
        assertEquals(35, cam103.speedLimitMph)
        assertEquals(270.0, cam103.bearingDeg!!, 0.1)

        val rel201 = parsed.first { it.id == "osm_rel_201" }
        assertEquals(TrafficCameraType.SPEED_CAMERA, rel201.type)
        assertEquals(40.7900, rel201.lat, 0.0001)
        assertEquals(50, rel201.speedLimitMph) // 80 kph -> 50 mph
        assertNotNull(rel201.bearingDeg)
        assertTrue(rel201.bearingDeg!! < 10.0 || rel201.bearingDeg!! > 350.0) // South -> North bearing ~0 deg

        val rel203 = parsed.first { it.id == "osm_rel_203" }
        assertEquals(TrafficCameraType.RED_LIGHT_CAMERA, rel203.type)
        assertEquals(40.8000, rel203.lat, 0.0001)

        val counts = TrafficCameraDbStatus.countsFromCameras(parsed)
        assertEquals(2, counts.speedCameraCount)
        assertEquals(2, counts.redLightCameraCount)
        assertEquals(1, counts.combinedCameraCount)
        assertEquals(5, counts.totalCameraCount)
        assertEquals(3, counts.effectiveSpeedCameraCount)
        assertEquals(3, counts.effectiveRedLightCameraCount)

        // DriverModeSilo preserves cameraDownloadRadiusMi & cameraWeeklyWifiAutoRefreshEnabled across snapshots
        val customSettings = RadarHudSettings(
            cameraDownloadRadiusMi = 100,
            cameraWeeklyWifiAutoRefreshEnabled = false
        )
        val encoded = DriverModeSilo.encodeProfileSnapshot(customSettings)
        val decoded = DriverModeSilo.decodeProfileSnapshot(encoded, RadarHudSettings())
        assertEquals(100, decoded.cameraDownloadRadiusMi)
        assertFalse(decoded.cameraWeeklyWifiAutoRefreshEnabled)
    }

    @Test
    fun check2_mirrorFallback_andRadarHudUserAgent() = runBlocking {
        val validJson = """
            {
              "elements": [
                {
                  "type": "node", "id": 501, "lat": 40.7580, "lon": -73.9855,
                  "tags": { "highway": "speed_camera", "maxspeed": "45 mph" }
                }
              ]
            }
        """.trimIndent()

        LocalStubHttpServer(statusCode = 500, responseBody = """{"error":"busy"}""").use { primary ->
            LocalStubHttpServer(statusCode = 200, responseBody = validJson).use { fallback ->
                val result = OverpassCameraClient.fetchRegionalCameras(
                    lat = 40.7580,
                    lng = -73.9855,
                    radiusMiles = 50,
                    nowMs = 1_700_000_000_000L,
                    mirrors = listOf(primary.url, fallback.url)
                )
                assertTrue("Expected fallback mirror to succeed", result.isSuccess)
                val (cameras, mirrorUsed) = result.getOrThrow()
                assertEquals(1, cameras.size)
                assertEquals(fallback.url, mirrorUsed)
                assertEquals(1, primary.requestCount.get())
                assertEquals(1, fallback.requestCount.get())
                assertTrue(primary.receivedUserAgents.any { it.contains("RadarHUD") && it == MapsConfig.USER_AGENT })
                assertTrue(fallback.receivedUserAgents.any { it.contains("RadarHUD") && it == MapsConfig.USER_AGENT })
            }
        }
    }

    @Test
    fun check3_transactionalReplaceOsm_preservesSabre_andRetainsCacheOnFailure() = runBlocking {
        val oldOsm = TrafficCameraEntity.fromModel(
            TrafficCamera(
                id = "osm_old_1",
                type = TrafficCameraType.SPEED_CAMERA,
                lat = 40.7000,
                lng = -73.9000,
                source = "OSM",
                updatedAtMs = 1_000L
            )
        )
        val liveSabre = TrafficCameraEntity.fromModel(
            TrafficCamera(
                id = "sabre_cam_live_1",
                type = TrafficCameraType.RED_LIGHT_CAMERA,
                lat = 40.7100,
                lng = -73.9100,
                roadName = "Broadway",
                source = "SABRE",
                updatedAtMs = 2_000L
            )
        )
        val fakeDao = FakeTrafficCameraDao(listOf(oldOsm, liveSabre))

        val freshJson = """
            {
              "elements": [
                {
                  "type": "node", "id": 9001, "lat": 40.7500, "lon": -73.9500,
                  "tags": { "highway": "speed_camera", "maxspeed": "65 mph" }
                },
                {
                  "type": "node", "id": 9002, "lat": 40.7600, "lon": -73.9600,
                  "tags": { "highway": "red_light_camera" }
                }
              ]
            }
        """.trimIndent()

        // 1. Successful pull atomically replaces OSM cameras while preserving live SABRE camera
        LocalStubHttpServer(statusCode = 200, responseBody = freshJson).use { okServer ->
            val repo = TrafficCameraRepository(dao = fakeDao, mirrors = listOf(okServer.url))
            val res = repo.refreshRegionalCamerasNow(
                location = testLocation(),
                radiusMiles = 50,
                nowMs = 50_000L
            )
            assertTrue(res.success)
            assertEquals(1, fakeDao.replaceOsmCallCount)
            assertEquals(3, res.cameras.size) // 2 new OSM + 1 preserved SABRE
            assertFalse(res.cameras.any { it.id == "osm_old_1" })
            assertTrue(res.cameras.any { it.id == "sabre_cam_live_1" && it.source == "SABRE" })
            assertEquals(1, res.counts.speedCameraCount)
            assertEquals(2, res.counts.redLightCameraCount)
            assertEquals(3, res.counts.totalCameraCount)
        }

        // 2. Failed pull NEVER touches Room cache (existing 2 OSM + 1 SABRE remain intact)
        LocalStubHttpServer(statusCode = 503, responseBody = "Rate limited").use { failingServer ->
            val repo = TrafficCameraRepository(dao = fakeDao, mirrors = listOf(failingServer.url))
            val failRes = repo.refreshRegionalCamerasNow(
                location = testLocation(),
                radiusMiles = 50,
                nowMs = 90_000L
            )
            assertFalse(failRes.success)
            assertEquals(1, fakeDao.replaceOsmCallCount) // untouched!
            assertEquals(3, failRes.cameras.size)
            assertTrue(failRes.cameras.any { it.id == "osm_9001" })
            assertTrue(failRes.cameras.any { it.id == "sabre_cam_live_1" })
        }
    }

    @Test
    fun check4_weeklyUnmeteredWifiGating_vsManualRefreshTimerReset() = runBlocking {
        val nowMs = 1_750_000_000_000L
        val sixDaysMs = 6L * 24L * 60L * 60L * 1_000L
        val sevenDaysMs = TrafficCameraRepository.WEEKLY_REFRESH_INTERVAL_MS

        // Pure gating matrix
        assertFalse(
            TrafficCameraRepository.shouldRunWeeklyAutoRefresh(
                weeklyWifiAutoRefreshEnabled = true,
                isOnUnmeteredWifi = false, // cellular/metered -> blocked
                lastUpdatedMs = 0L,
                cachedCameraCount = 0,
                hasValidLocation = true,
                nowMs = nowMs
            )
        )
        assertFalse(
            TrafficCameraRepository.shouldRunWeeklyAutoRefresh(
                weeklyWifiAutoRefreshEnabled = false,
                isOnUnmeteredWifi = true,
                lastUpdatedMs = 0L,
                cachedCameraCount = 0,
                hasValidLocation = true,
                nowMs = nowMs
            )
        )
        assertFalse(
            TrafficCameraRepository.shouldRunWeeklyAutoRefresh(
                weeklyWifiAutoRefreshEnabled = true,
                isOnUnmeteredWifi = true,
                lastUpdatedMs = nowMs - sixDaysMs,
                cachedCameraCount = 12,
                hasValidLocation = true,
                nowMs = nowMs
            )
        )
        assertTrue(
            TrafficCameraRepository.shouldRunWeeklyAutoRefresh(
                weeklyWifiAutoRefreshEnabled = true,
                isOnUnmeteredWifi = true,
                lastUpdatedMs = nowMs - sevenDaysMs,
                cachedCameraCount = 12,
                hasValidLocation = true,
                nowMs = nowMs
            )
        )

        val okJson = """
            {
              "elements": [
                { "type": "node", "id": 7001, "lat": 40.7580, "lon": -73.9855, "tags": { "highway": "speed_camera" } }
              ]
            }
        """.trimIndent()

        LocalStubHttpServer(statusCode = 200, responseBody = okJson).use { server ->
            val fakeDao = FakeTrafficCameraDao()
            // On metered/cellular: weekly auto-refresh skips (returns null, 0 HTTP calls),
            // whereas manual refreshRegionalCamerasNow succeeds and resets the 7-day timer.
            val cellularRepo = TrafficCameraRepository(
                dao = fakeDao,
                mirrors = listOf(server.url),
                isUnmeteredWifiProvider = { false }
            )
            val skipped = cellularRepo.maybeRefreshWeeklyOnWifi(
                context = appContext,
                location = testLocation(),
                radiusMiles = 50,
                weeklyWifiAutoRefreshEnabled = true,
                lastUpdatedMs = 0L,
                cachedCameraCount = 0,
                nowMs = nowMs
            )
            assertNull(skipped)
            assertEquals(0, server.requestCount.get())

            // Manual refresh on cellular succeeds and returns updatedAtMs = nowMs
            val manual = cellularRepo.refreshRegionalCamerasNow(
                location = testLocation(),
                radiusMiles = 50,
                nowMs = nowMs
            )
            assertTrue(manual.success)
            assertEquals(nowMs, manual.updatedAtMs)
            assertEquals(1, server.requestCount.get())

            // Timer reset: next day on unmetered Wi-Fi still skips
            val wifiRepo = TrafficCameraRepository(
                dao = fakeDao,
                mirrors = listOf(server.url),
                isUnmeteredWifiProvider = { true }
            )
            val skippedAfterManualReset = wifiRepo.maybeRefreshWeeklyOnWifi(
                context = appContext,
                location = testLocation(),
                radiusMiles = 50,
                weeklyWifiAutoRefreshEnabled = true,
                lastUpdatedMs = manual.updatedAtMs,
                cachedCameraCount = manual.counts.totalCameraCount,
                nowMs = nowMs + sixDaysMs
            )
            assertNull(skippedAfterManualReset)
            assertEquals(1, server.requestCount.get())

            // After full 7 days on unmetered Wi-Fi, weekly auto-refresh runs
            val weeklyRun = wifiRepo.maybeRefreshWeeklyOnWifi(
                context = appContext,
                location = testLocation(),
                radiusMiles = 50,
                weeklyWifiAutoRefreshEnabled = true,
                lastUpdatedMs = manual.updatedAtMs,
                cachedCameraCount = manual.counts.totalCameraCount,
                nowMs = nowMs + sevenDaysMs
            )
            assertNotNull(weeklyRun)
            assertTrue(weeklyRun!!.success)
            assertEquals(2, server.requestCount.get())
        }
    }

    @Test
    fun check5_settingsAccordions_collapsedByDefault_wideTwoColumn_andDeepLink() {
        val status = TrafficCameraDbStatus(
            speedCameraCount = 14,
            redLightCameraCount = 7,
            combinedCameraCount = 2,
            totalCameraCount = 23,
            lastUpdatedMs = System.currentTimeMillis() - 3_600_000L
        )
        runBlocking {
            SettingsStore(appContext).saveTrafficCameraDbMetadata(
                speedCameraCount = status.speedCameraCount,
                redLightCameraCount = status.redLightCameraCount,
                combinedCameraCount = status.combinedCameraCount,
                totalCameraCount = status.totalCameraCount,
                lastUpdatedMs = status.lastUpdatedMs
            )
        }
        RadarAppState.updateTrafficCameraDbStatus(status)

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                Box(modifier = Modifier.width(360.dp)) {
                    SettingsScreen(viewModel = viewModel, isExpandedWidth = false)
                }
            }
        }
        composeRule.waitForIdle()

        // All 6 accordions exist and start collapsed (their inner sections do not exist yet)
        listOf(
            "settings_accordion_general",
            "settings_accordion_radar",
            "settings_accordion_audio",
            "settings_accordion_map",
            "section_api_keys",
            "settings_accordion_trips_storage"
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        assertEquals(0, composeRule.onAllNodesWithTag("section_quiet_ride_group").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("section_audio_voice").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("section_traffic_camera_db").fetchSemanticsNodes().size)

        // Accordion 4 live summary includes SC / RLC counts
        composeRule.onNodeWithTag("settings_accordion_map_header")
            .performScrollTo()
            .assertTextContains("14 SC / 7 RLC", substring = true)

        // Co-Pilot deep-link auto-expands API Keys & Services
        viewModel.requestExpandApiKeysSection()
        composeRule.waitForIdle()
        assertFalse(viewModel.pendingExpandApiKeysSection.value)
        composeRule.onNodeWithTag("settings_system_api_health_row").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w840dp-h900dp-xhdpi")
    fun check6_settingsWideTwoColumn_andConditionalControlHiding() {
        val nowMs = System.currentTimeMillis()
        val sampleCams = listOf(
            TrafficCamera(
                id = "osm_ui_1",
                type = TrafficCameraType.SPEED_CAMERA,
                lat = 40.75,
                lng = -73.98,
                source = "OSM",
                updatedAtMs = nowMs
            )
        )
        val seededStatus = TrafficCameraDbStatus(
            speedCameraCount = 1,
            redLightCameraCount = 0,
            combinedCameraCount = 0,
            totalCameraCount = 1,
            lastUpdatedMs = nowMs
        )

        // Configure conditional-hide flags: BSM OFF, Speed-Limit Suppression OFF, Silent X-Band ON,
        // Headlight AUTO, Native AA Layout ON
        val conditionalSettings = RadarHudSettings(
            appThemeMode = AppThemeMode.NIGHT,
            bsmFilterEnabled = false,
            speedThresholdSuppressionEnabled = false,
            silentXBandAlerts = true,
            machEHeadlightMode = MachEHeadlightMode.AUTO_CAR_DARK_MODE,
            playCompliantAaLayoutEnabled = true
        )
        runBlocking {
            val store = SettingsStore(appContext)
            store.saveSettings(conditionalSettings)
            store.saveTrafficCameraDbMetadata(
                speedCameraCount = seededStatus.speedCameraCount,
                redLightCameraCount = seededStatus.redLightCameraCount,
                combinedCameraCount = seededStatus.combinedCameraCount,
                totalCameraCount = seededStatus.totalCameraCount,
                lastUpdatedMs = seededStatus.lastUpdatedMs
            )
        }
        RadarAppState.updateTrafficCameras(sampleCams)
        RadarAppState.updateTrafficCameraDbStatus(seededStatus)
        RadarAppState.updateSettings(conditionalSettings)

        composeRule.setContent {
            RadarHudTheme(appThemeMode = AppThemeMode.NIGHT) {
                Box(modifier = Modifier.width(840.dp)) {
                    SettingsScreen(viewModel = viewModel, isExpandedWidth = true)
                }
            }
        }
        composeRule.waitForIdle()

        // Wide layout renders side-by-side header row and two independent accordion columns
        composeRule.onNodeWithTag("settings_expanded_top_header_row").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_expanded_left_pane").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_expanded_right_pane").assertIsDisplayed()

        // Expand Accordion 2 (Radar & Quiet Ride): single-source Quiet Ride group present,
        // conditional sliders hidden (BSM drawer details, Speed Limit Margin, X-Band Threshold),
        // and no duplicate traffic camera DB card here.
        composeRule.onNodeWithTag("settings_accordion_radar_header").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("section_quiet_ride_group").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("quiet_ride_priority_note").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("slider_voice_speed_margin").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("bsm_crawl_boost_readout").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("slider_x_band_min_alert_bars").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("section_traffic_camera_db").fetchSemanticsNodes().size)

        // Expand Accordion 3 (Audio, Voice & Waze): Quiet Ride is NOT duplicated here
        composeRule.onNodeWithTag("settings_accordion_audio_header").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("section_audio_voice").performScrollTo().assertIsDisplayed()
        assertEquals(1, composeRule.onAllNodesWithTag("section_quiet_ride_group").fetchSemanticsNodes().size)

        // Expand Accordion 4 (Map, Cameras & Navigation):
        // - Traffic Camera DB card with 25/50/100 mi pills, Update button, Weekly Wi-Fi toggle,
        //   1.5s hold-to-clear button, and WzSabre merge note
        // - Sunrise/Sunset offset slider hidden in Auto mode
        // - Both Highway & City THEN sliders collapsed with Native AA notes when playCompliantAaLayoutEnabled == true
        composeRule.onNodeWithTag("settings_accordion_map_header").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("section_traffic_camera_db").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_radius_chip_25").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_radius_chip_50").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_radius_chip_100").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_refresh_osm_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_weekly_wifi_toggle").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_clear_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("camera_db_wzsabre_merge_note").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("mache_headlight_offset_slider").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("section_corridor_filters").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("slider_corridor_highway_compound_turn_gap").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("slider_corridor_city_compound_turn_gap").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("corridor_highway_then_native_aa_note").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("corridor_city_then_native_aa_note").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun check7_overpassFallbackOn429TimeoutAndStatusFeedback() = runBlocking {
        // Verify default mirror list includes Primary -> kumi.systems Fallback
        assertEquals(
            listOf(
                "https://overpass-api.de/api/interpreter",
                "https://overpass.kumi.systems/api/interpreter"
            ),
            OverpassCameraClient.OVERPASS_MIRRORS
        )
        assertEquals(
            OverpassCameraClient.PRIMARY_LABEL,
            OverpassCameraClient.friendlyLabelForMirror(OverpassCameraClient.PRIMARY_OVERPASS_URL, 0)
        )
        assertEquals(
            OverpassCameraClient.FALLBACK_LABEL,
            OverpassCameraClient.friendlyLabelForMirror(OverpassCameraClient.FALLBACK_OVERPASS_URL, 1)
        )

        val validJson = """
            {
              "elements": [
                {
                  "type": "node", "id": 7701, "lat": 40.7580, "lon": -73.9855,
                  "tags": { "highway": "speed_camera", "maxspeed": "50 mph" }
                }
              ]
            }
        """.trimIndent()

        val seededExisting = listOf(
            TrafficCameraEntity.fromModel(
                TrafficCamera(
                    id = "osm_seed_1",
                    type = TrafficCameraType.SPEED_CAMERA,
                    lat = 40.7200,
                    lng = -73.9200,
                    source = "OSM",
                    updatedAtMs = 10_000L
                )
            ),
            TrafficCameraEntity.fromModel(
                TrafficCamera(
                    id = "sabre_seed_1",
                    type = TrafficCameraType.RED_LIGHT_CAMERA,
                    lat = 40.7250,
                    lng = -73.9250,
                    source = "SABRE",
                    updatedAtMs = 11_000L
                )
            )
        )

        // 1. Primary returns HTTP 429 -> automatic failover to Fallback with live progress callbacks
        LocalStubHttpServer(statusCode = 429, responseBody = """{"error":"rate limited"}""").use { primary429 ->
            LocalStubHttpServer(statusCode = 200, responseBody = validJson).use { fallbackOk ->
                val dao = FakeTrafficCameraDao(seededExisting)
                val repo = TrafficCameraRepository(
                    dao = dao,
                    mirrors = listOf(primary429.url, fallbackOk.url)
                )
                val liveStages = mutableListOf<String>()
                val res = repo.refreshRegionalCamerasNow(
                    location = testLocation(),
                    radiusMiles = 50,
                    nowMs = 100_000L,
                    onMirrorAttempt = { label, isFallback ->
                        liveStages.add(OverpassCameraClient.formatLiveProgressMessage(label, isFallback))
                    }
                )
                assertTrue(res.success)
                assertEquals(OverpassCameraClient.FALLBACK_LABEL, res.mirrorLabel)
                assertTrue(res.usedFallback)
                assertEquals(2, liveStages.size)
                assertTrue(liveStages[0].contains("Primary server"))
                assertTrue(liveStages[1].contains("trying Fallback server"))
                val msg = res.formatUserStatusMessage(radiusMiles = 50, centerSourceLabel = "GPS")
                assertTrue("Expected friendly Fallback success label, got: $msg", msg.contains("Fallback server after Primary failed"))
                assertTrue(res.formatTechnicalAttemptsSummary().contains("HTTP 429"))
                assertTrue(res.formatTechnicalAttemptsSummary().contains("Fallback [OK]"))
            }
        }

        // 2. Primary times out -> automatic failover to Fallback succeeds
        val fastTimeoutClient = okhttp3.OkHttpClient.Builder()
            .connectTimeout(500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(200L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        LocalStubHttpServer(statusCode = 200, responseBody = validJson, responseDelayMs = 600L).use { primaryTimeout ->
            LocalStubHttpServer(statusCode = 200, responseBody = validJson).use { fallbackOk ->
                val dao = FakeTrafficCameraDao(seededExisting)
                val repo = TrafficCameraRepository(
                    dao = dao,
                    mirrors = listOf(primaryTimeout.url, fallbackOk.url),
                    httpClient = fastTimeoutClient
                )
                val res = repo.refreshRegionalCamerasNow(
                    location = testLocation(),
                    radiusMiles = 50,
                    nowMs = 120_000L
                )
                assertTrue("Expected timeout failover to succeed", res.success)
                assertEquals(OverpassCameraClient.FALLBACK_LABEL, res.mirrorLabel)
                assertTrue(res.usedFallback)
                assertTrue(res.formatTechnicalAttemptsSummary().contains("timeout"))
            }
        }

        // 3. Both Primary (429) and Fallback (503) fail -> existing OSM + SABRE cache preserved intact
        LocalStubHttpServer(statusCode = 429, responseBody = "Too Many Requests").use { primary429 ->
            LocalStubHttpServer(statusCode = 503, responseBody = "Service Unavailable").use { fallback503 ->
                val dao = FakeTrafficCameraDao(seededExisting)
                val repo = TrafficCameraRepository(
                    dao = dao,
                    mirrors = listOf(primary429.url, fallback503.url)
                )
                val failRes = repo.refreshRegionalCamerasNow(
                    location = testLocation(),
                    radiusMiles = 50,
                    nowMs = 140_000L
                )
                assertFalse(failRes.success)
                assertNull(failRes.mirrorLabel)
                assertEquals(0, dao.replaceOsmCallCount)
                assertEquals(2, failRes.cameras.size)
                assertTrue(failRes.cameras.any { it.id == "osm_seed_1" })
                assertTrue(failRes.cameras.any { it.id == "sabre_seed_1" })
                val failMsg = failRes.formatUserStatusMessage(radiusMiles = 50, centerSourceLabel = "GPS")
                assertEquals("Primary and Fallback servers failed — kept 2 cached camera(s).", failMsg)
            }
        }

        // 4. SettingsStore persists lastMirrorLabel and Diagnostics reflects Source: Fallback + [FALLBACK] badge
        val store = SettingsStore(appContext)
        val saved = store.saveTrafficCameraDbMetadata(
            speedCameraCount = 3,
            redLightCameraCount = 2,
            combinedCameraCount = 0,
            totalCameraCount = 5,
            lastUpdatedMs = 1_750_000_000_000L,
            lastMirrorLabel = OverpassCameraClient.FALLBACK_LABEL
        )
        assertEquals(OverpassCameraClient.FALLBACK_LABEL, saved.lastMirrorLabel)
        val reloaded = store.getTrafficCameraDbStatus()
        assertEquals(OverpassCameraClient.FALLBACK_LABEL, reloaded.lastMirrorLabel)

        val diagFallback = buildDiagnosticsSystemSnapshot(
            context = appContext,
            trafficCameraDbStatus = reloaded,
            nowMs = 1_750_000_060_000L
        )
        assertEquals("[FALLBACK]", diagFallback.trafficCameraCacheItem.badgeText)
        assertTrue(diagFallback.trafficCameraCacheItem.value.contains("Source: Fallback"))

        val diagLive = buildDiagnosticsSystemSnapshot(
            context = appContext,
            trafficCameraDbStatus = reloaded.copy(
                isRefreshing = true,
                lastRefreshMessage = OverpassCameraClient.formatLiveProgressMessage(
                    OverpassCameraClient.FALLBACK_LABEL,
                    isFallback = true
                )
            ),
            nowMs = 1_750_000_060_000L
        )
        assertEquals("[SYNC]", diagLive.trafficCameraCacheItem.badgeText)
        assertTrue(diagLive.trafficCameraCacheItem.value.contains("trying Fallback server"))
    }
}
