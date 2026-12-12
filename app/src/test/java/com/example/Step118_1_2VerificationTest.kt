package com.example

import android.content.Context
import android.location.Location
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.db.TrafficCameraDao
import com.example.db.TrafficCameraEntity
import com.example.phone.DiagnosticsOsmCameraCacheCard
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.ApiKeyVault
import com.example.service.OverpassCameraClient
import com.example.service.TrafficCameraRepository
import com.example.state.PaintFinish
import com.example.state.RadarAppState
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.TrafficCameraDbStatus
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileClassifier
import com.example.state.VehicleStripeStyle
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Step118_1_2VerificationTest {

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

    private class HeaderCapturingOverpassServer(
        private val statusCode: Int = 200,
        private val responseBody: String = VALID_OVERPASS_JSON
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val requestCount = AtomicInteger(0)
        val capturedAuthorizationHeaders = CopyOnWriteArrayList<String?>()
        val capturedRequestPaths = CopyOnWriteArrayList<String>()
        val url: String = "http://127.0.0.1:${socket.localPort}/api/interpreter"

        private val worker = Thread {
            while (running.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                try {
                    client.soTimeout = 3000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))
                    val requestLine = reader.readLine().orEmpty()
                    val parts = requestLine.split(' ')
                    if (parts.size >= 2) {
                        capturedRequestPaths.add(parts[1])
                    }
                    var contentLength = 0
                    var authHeader: String? = null
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                        val idx = header.indexOf(':')
                        if (idx > 0) {
                            val name = header.substring(0, idx).trim()
                            val value = header.substring(idx + 1).trim()
                            if (name.equals("Authorization", ignoreCase = true)) {
                                authHeader = value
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
                    capturedAuthorizationHeaders.add(authHeader)
                    requestCount.incrementAndGet()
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
        ApiKeyVault.resetForTesting()
        ApiKeyVault.init(appContext)
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateTrafficCameras(emptyList())
        RadarAppState.updateTrafficCameraDbStatus(TrafficCameraDbStatus())
        RadarAppState.updateVehicleProfiles(emptyMap(), emptySet(), isGarageInitialized = false)
        RadarAppState.applyActiveVehicleProfile(VehicleProfile.presetMachE())
    }

    @After
    fun tearDown() {
        ApiKeyVault.resetForTesting()
        RadarAppState.resetSessionLifecycleForTest()
    }

    private fun testLocation(lat: Double = 37.7749, lng: Double = -122.4194): Location =
        Location("test").apply {
            latitude = lat
            longitude = lng
            bearing = 0f
            speed = 15f
        }

    // =========================================================================
    // 11.8-1: Overpass Optional API Key, Custom URL Override & Snapshot Masking
    // =========================================================================

    @Test
    fun osmOverpassClient_attachesBearerOnlyWhenKeySet_omitsWhenBlank_andHonorsCustomUrlOverride() = runBlocking {
        val rawApiKey = "osm_private_secret_987654"

        // 1. Direct client: attaches Authorization: Bearer <key> when non-blank, omits when null/blank
        HeaderCapturingOverpassServer().use { server ->
            val withKeyOutcome = OverpassCameraClient.fetchRegionalCamerasDetailed(
                lat = 37.7749,
                lng = -122.4194,
                radiusMiles = 50,
                nowMs = 1_000_000L,
                mirrors = listOf(server.url),
                apiKey = rawApiKey
            )
            assertTrue(withKeyOutcome.success)

            val blankKeyOutcome = OverpassCameraClient.fetchRegionalCamerasDetailed(
                lat = 37.7749,
                lng = -122.4194,
                radiusMiles = 50,
                nowMs = 1_001_000L,
                mirrors = listOf(server.url),
                apiKey = "   "
            )
            assertTrue(blankKeyOutcome.success)

            val nullKeyOutcome = OverpassCameraClient.fetchRegionalCamerasDetailed(
                lat = 37.7749,
                lng = -122.4194,
                radiusMiles = 50,
                nowMs = 1_002_000L,
                mirrors = listOf(server.url),
                apiKey = null
            )
            assertTrue(nullKeyOutcome.success)

            assertEquals(3, server.requestCount.get())
            assertEquals("Bearer $rawApiKey", server.capturedAuthorizationHeaders[0])
            assertNull("Blank API key must omit Authorization header", server.capturedAuthorizationHeaders[1])
            assertNull("Null API key must omit Authorization header", server.capturedAuthorizationHeaders[2])
        }

        // 2. Repository + SettingsStore custom URL override + ApiKeyVault integration
        HeaderCapturingOverpassServer().use { defaultMirror ->
            HeaderCapturingOverpassServer().use { customMirror ->
                val store = SettingsStore(appContext)
                val savedUrl = store.saveOverpassEndpointUrl("  ${customMirror.url}  ")
                assertEquals(customMirror.url, savedUrl)
                assertTrue(ApiKeyVault.setOverpassApiKey(rawApiKey))

                val dao = FakeTrafficCameraDao()
                val repo = TrafficCameraRepository(
                    dao = dao,
                    mirrors = listOf(defaultMirror.url),
                    customEndpointProvider = {
                        OverpassCameraClient.normalizeCustomEndpointUrl(
                            RadarAppState.settings.value.overpassEndpointUrl
                        )
                    },
                    apiKeyProvider = { ApiKeyVault.effectiveOverpassApiKey() }
                )

                val customRes = repo.refreshRegionalCamerasNow(
                    location = testLocation(),
                    radiusMiles = 50,
                    nowMs = 2_000_000L
                )
                assertTrue(customRes.success)
                assertEquals(customMirror.url, customRes.mirrorUsed)
                assertEquals(OverpassCameraClient.CUSTOM_LABEL, customRes.mirrorLabel)
                assertFalse(customRes.usedFallback)
                assertEquals(1, customMirror.requestCount.get())
                assertEquals(0, defaultMirror.requestCount.get())
                assertEquals("Bearer $rawApiKey", customMirror.capturedAuthorizationHeaders.single())

                // Clear custom URL & API key -> falls back to default mirror without Authorization header
                assertEquals("", store.saveOverpassEndpointUrl(""))
                assertTrue(ApiKeyVault.clearOverpassApiKey())

                val defaultRes = repo.refreshRegionalCamerasNow(
                    location = testLocation(),
                    radiusMiles = 50,
                    nowMs = 2_010_000L
                )
                assertTrue(defaultRes.success)
                assertEquals(defaultMirror.url, defaultRes.mirrorUsed)
                assertEquals(1, defaultMirror.requestCount.get())
                assertNull(defaultMirror.capturedAuthorizationHeaders.single())
            }
        }
    }

    @Test
    fun osmDiagnosticsCardAndFullSystemSnapshot_maskOverpassApiKey_andRelocateControls() {
        val rawSecret = "overpass_live_token_XYZ789"
        assertTrue(ApiKeyVault.setOverpassApiKey(rawSecret))
        val expectedMask = ApiKeyVault.maskApiKey(rawSecret)
        assertEquals("••••••••••••XYZ789", expectedMask)
        assertEquals(expectedMask, ApiKeyVault.state.value.overpassKeyMasked)
        assertTrue(ApiKeyVault.state.value.hasInAppOverpassKey)

        // DiagnosticsOsmCameraCacheCard displays masked key only (never plaintext)
        composeRule.setContent {
            RadarHudTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    DiagnosticsOsmCameraCacheCard(
                        trafficCameraDbStatus = TrafficCameraDbStatus(
                            speedCameraCount = 4,
                            redLightCameraCount = 2,
                            totalCameraCount = 6,
                            lastUpdatedMs = 1_750_000_000_000L,
                            lastMirrorLabel = OverpassCameraClient.CUSTOM_LABEL
                        ),
                        cachedCameraCount = 6,
                        cameraDownloadRadiusMi = 50,
                        cameraWeeklyWifiAutoRefreshEnabled = true,
                        overpassEndpointUrl = "https://custom.overpass.example/api/interpreter",
                        hasOverpassApiKey = true,
                        overpassApiKeyMasked = expectedMask,
                        statusBadgeText = "[OK]",
                        statusIsOk = true,
                        onSelectRadiusMi = {},
                        onToggleWeeklyWifi = {},
                        onSyncNow = {},
                        onClearCache = {},
                        onSaveOverpassEndpointUrl = { Result.success(it) },
                        onResetOverpassEndpointUrl = {},
                        onSaveOverpassApiKey = { true },
                        onClearOverpassApiKey = { true }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("diagnostics_osm_camera_cache_card").assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_osm_api_key_status_value")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(expectedMask, substring = true)
        composeRule.onNodeWithTag("diagnostics_overpass_url_input").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("diagnostics_overpass_api_key_input").performScrollTo().assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText(rawSecret, substring = true).fetchSemanticsNodes().size)

        // Copy Full System Snapshot masks/redacts the Overpass key even if leaked in failure/status text
        val snapshot = buildDiagnosticsSystemSnapshot(
            context = appContext,
            settings = RadarHudSettings(overpassEndpointUrl = "https://custom.overpass.example/api/interpreter"),
            trafficCameraDbStatus = TrafficCameraDbStatus(
                speedCameraCount = 4,
                redLightCameraCount = 2,
                totalCameraCount = 6,
                lastUpdatedMs = 1_750_000_000_000L,
                lastMirrorLabel = OverpassCameraClient.CUSTOM_LABEL,
                lastRefreshWasError = true,
                lastFailureSummary = "Authorization: Bearer $rawSecret failed",
                lastRefreshMessage = "Authorization: Bearer $rawSecret failed"
            ),
            nowMs = 1_750_000_050_000L
        )
        val report = snapshot.formatFullSystemSnapshotReport()
        assertFalse("Copy Full System Snapshot must NEVER expose raw API key", report.contains(rawSecret))
        assertTrue(report.contains("Endpoint: Custom (custom.overpass.example)"))
        assertTrue(report.contains("API Key: [SET]"))
        assertTrue(report.contains("[REDACTED]"))

        // Clearing key switches snapshot status to API Key: [NONE]
        assertTrue(ApiKeyVault.clearOverpassApiKey())
        val clearedSnapshot = buildDiagnosticsSystemSnapshot(
            context = appContext,
            settings = RadarHudSettings(),
            trafficCameraDbStatus = TrafficCameraDbStatus(),
            nowMs = 1_750_000_060_000L
        )
        val clearedReport = clearedSnapshot.formatFullSystemSnapshotReport()
        assertTrue(clearedReport.contains("Endpoint: Default (overpass-api.de)"))
        assertTrue(clearedReport.contains("API Key: [NONE]"))
    }

    // =========================================================================
    // 11.8-2: Fresh-Install Single Vapor Blue Mach-E Seed & Existing Garage Preservation
    // =========================================================================

    @Test
    fun freshInstallGarageInitialization_seedsSingleVaporBlueMachEAsActiveCar() = runBlocking {
        val store = SettingsStore(appContext)
        val seeded = store.ensureGarageInitializedOnce()

        assertEquals("Fresh install must seed exactly 1 car", 1, seeded.size)
        val onlyCar = seeded.values.single()
        assertEquals(VehicleProfile.PRESET_MACH_E_ID, onlyCar.id)
        assertEquals(VehicleAvatarModel.MACH_E, onlyCar.avatarModel)
        assertEquals(VehiclePaintColor.VAPOR_BLUE, onlyCar.effectivePaintColor)
        assertEquals(PaintFinish.METALLIC, onlyCar.paintFinish)
        assertEquals(VehicleStripeStyle.NONE, onlyCar.effectiveStripeStyle)

        val active = RadarAppState.activeVehicleProfile.value
        assertEquals(VehicleProfile.PRESET_MACH_E_ID, active.id)
        assertEquals(VehicleAvatarModel.MACH_E, active.avatarModel)
        assertEquals(VehiclePaintColor.VAPOR_BLUE, active.effectivePaintColor)
        assertEquals(1, RadarAppState.vehicleProfiles.value.size)
        assertEquals(listOf(VehicleProfile.PRESET_MACH_E_ID), RadarAppState.vehicleProfiles.value.keys.toList())

        // Re-running initialization must NOT inject extra built-in presets
        val secondPass = store.ensureGarageInitializedOnce()
        assertEquals(1, secondPass.size)
        assertEquals(listOf(VehicleProfile.PRESET_MACH_E_ID), secondPass.keys.toList())
    }

    @Test
    fun existingNonEmptyGarage_isPreservedUntouchedWithoutInjectingOrRemovingCars() = runBlocking {
        val customFlex = VehicleProfile.presetFordFlex().copy(
            id = "user_custom_flex",
            displayName = "Family Flex",
            paintColor = VehiclePaintColor.OXFORD_WHITE,
            sortOrder = 0
        )
        val customSedan = VehicleProfile(
            id = "user_custom_sedan",
            displayName = "Track Sedan",
            avatarModel = VehicleAvatarModel.SEDAN,
            paintColor = VehiclePaintColor.RAPID_RED,
            stripeStyle = VehicleStripeStyle.NONE,
            isBuiltInPreset = false,
            hasCustomName = true,
            sortOrder = 1
        )
        val existingGarage = linkedMapOf(
            customFlex.id to customFlex,
            customSedan.id to customSedan
        )

        // Persist existing non-empty garage without Mach-E
        val store = SettingsStore(appContext)
        store.replaceVehicleProfiles(existingGarage)
        RadarAppState.applyActiveVehicleProfile(customFlex)

        val afterInit = store.ensureGarageInitializedOnce()

        assertEquals("Existing non-empty garage count must stay 2", 2, afterInit.size)
        assertFalse("Must NOT inject Vapor Blue Mach-E into existing garage", afterInit.containsKey(VehicleProfile.PRESET_MACH_E_ID))
        assertTrue(afterInit.containsKey("user_custom_flex"))
        assertTrue(afterInit.containsKey("user_custom_sedan"))
        assertEquals("Family Flex", afterInit["user_custom_flex"]?.displayName)
        assertEquals(VehiclePaintColor.OXFORD_WHITE, afterInit["user_custom_flex"]?.effectivePaintColor)
        assertEquals("Track Sedan", afterInit["user_custom_sedan"]?.displayName)
        assertEquals(VehiclePaintColor.RAPID_RED, afterInit["user_custom_sedan"]?.effectivePaintColor)
        assertEquals("user_custom_flex", RadarAppState.activeVehicleProfile.value.id)

        // Pure classifier guard preserves existing non-empty garage untouched even if isGarageInitialized = false
        val classifierPreserved = VehicleProfileClassifier.ensureBaseProfiles(
            stored = existingGarage,
            activeProfileId = "user_custom_flex",
            isGarageInitialized = false
        )
        assertEquals(2, classifierPreserved.size)
        assertEquals(listOf("user_custom_flex", "user_custom_sedan"), classifierPreserved.keys.toList())
    }

    companion object {
        private val VALID_OVERPASS_JSON = """
            {
              "elements": [
                {
                  "type": "node", "id": 9901, "lat": 37.7755, "lon": -122.4190,
                  "tags": { "highway": "speed_camera", "maxspeed": "45 mph" }
                }
              ]
            }
        """.trimIndent()
    }
}
