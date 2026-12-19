package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.location.Location
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.db.AlertDatabaseRepository
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.RadarAlertDatabase
import com.example.db.TrafficCameraEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.phone.HeatmapViewModelDelegate
import com.example.service.ApiKeyVault
import com.example.service.OsmCameraSyncLogger
import com.example.service.OverpassCameraClient
import com.example.service.RoadControlLearningEngine
import com.example.service.TrafficCameraAlertEngine
import com.example.service.TrafficCameraRepository
import com.example.state.AlertEncounter
import com.example.state.CachedOsmRoadControl
import com.example.state.FilterMode
import com.example.state.HeatmapRoadControlPin
import com.example.state.LatLngPoint
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.SabreAlertType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraDbStatus
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1110cScopedVerificationTest {

    private lateinit var context: Context
    private lateinit var db: RadarAlertDatabase
    private lateinit var repository: AlertDatabaseRepository
    private var fakeNowMs: Long = 1_850_000_000_000L

    private val baseLat = 40.9420
    private val baseLng = -73.8350

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("radarhud_road_control_pending_v1", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        OsmCameraSyncLogger.clearLog(context)
        ApiKeyVault.resetForTesting()
        ApiKeyVault.init(context)
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.updateTrafficCameras(emptyList())
        RadarAppState.updateTrafficCameraDbStatus(TrafficCameraDbStatus())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateCachedOsmRoadControls(emptyList())
        RadarAppState.updateLearnedRoadControls(emptyList())
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)

        db = RadarAlertDatabase.createInMemoryForTest(context)
        repository = AlertDatabaseRepository(
            database = db,
            appContext = context,
            clock = { fakeNowMs }
        )
    }

    @After
    fun tearDown() {
        OsmCameraSyncLogger.clearLog(context)
        ApiKeyVault.resetForTesting()
        RadarAppState.updateTrafficCameras(emptyList())
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateCachedOsmRoadControls(emptyList())
        RadarAppState.updateLearnedRoadControls(emptyList())
        RadarAppState.updateUpcomingRoadControls(emptyList())
        RadarAppState.updateActiveCameraAlert(null)
        RadarAppState.resetSessionLifecycleForTest()
        db.close()
    }

    private fun makeGpsLocation(
        lat: Double,
        lng: Double,
        bearingDeg: Float = 0f,
        speedMph: Double = 35.0,
        accuracyMeters: Float = 5f
    ): Location = Location("gps").apply {
        latitude = lat
        longitude = lng
        bearing = bearingDeg
        speed = (speedMph / 2.23693629).toFloat()
        accuracy = accuracyMeters
        time = fakeNowMs
    }

    private fun offsetLatNorthMeters(lat: Double, meters: Double): Double =
        lat + (meters / 111_132.0)

    private fun validSingleCameraJson(
        id: Long = 91001L,
        lat: Double = baseLat + 0.002,
        lng: Double = baseLng,
        typeTag: String = "red_light_camera",
        roadName: String = "Bronx River Pkwy"
    ): String = """
        {
          "version": 0.6,
          "elements": [
            {
              "type": "node",
              "id": $id,
              "lat": $lat,
              "lon": $lng,
              "tags": {
                "highway": "$typeTag",
                "name": "$roadName",
                "direction": "0"
              }
            }
          ]
        }
    """.trimIndent()

    // =========================================================================
    // 1. OSM radius clamping, custom URL normalization, 3-mirror failover & Sync Logger
    // =========================================================================

    @Test
    fun osmRadiusClamping_customUrlNormalization_3MirrorFailover_andLoggerRedaction() = runBlocking {
        // 1a. Radius clamping: allowed 10 / 15 / 25, 50 / 100 -> 25
        assertEquals(listOf(10, 15, 25), RadarHudSettings.ALLOWED_CAMERA_DOWNLOAD_RADII_MI)
        assertEquals(10, RadarHudSettings.normalizeCameraDownloadRadiusMi(10))
        assertEquals(15, RadarHudSettings.normalizeCameraDownloadRadiusMi(15))
        assertEquals(25, RadarHudSettings.normalizeCameraDownloadRadiusMi(25))
        assertEquals(25, RadarHudSettings.normalizeCameraDownloadRadiusMi(50))
        assertEquals(25, RadarHudSettings.normalizeCameraDownloadRadiusMi(100))
        assertEquals(25, RadarHudSettings.normalizeCameraDownloadRadiusMi(0))
        assertEquals(25, RadarHudSettings.normalizeCameraDownloadRadiusMi(-10))

        // 1b. Custom URL normalization: Https://, whitespace, bare host -> /api/interpreter, no duplicate /interpreter
        assertEquals(
            "https://overpass.example.org/api/interpreter",
            OverpassCameraClient.normalizeCustomEndpointUrl("   Https://overpass.example.org   ")
        )
        assertEquals(
            "http://overpass.example.org/api/interpreter",
            OverpassCameraClient.normalizeCustomEndpointUrl("http://overpass.example.org/")
        )
        assertEquals(
            "https://overpass.example.org/api/interpreter",
            OverpassCameraClient.normalizeCustomEndpointUrl("  HTTPS://overpass.example.org/api ")
        )
        assertEquals(
            "https://overpass.example.org/api/interpreter",
            OverpassCameraClient.normalizeCustomEndpointUrl("https://overpass.example.org/api/interpreter")
        )
        assertEquals(
            "https://overpass.example.org/api/interpreter",
            OverpassCameraClient.normalizeCustomEndpointUrl("https://overpass.example.org/api/interpreter/interpreter")
        )
        assertEquals(
            "https://overpass.example.org/custom/interpreter",
            OverpassCameraClient.normalizeCustomEndpointUrl("https://overpass.example.org/custom/interpreter/")
        )

        // 1c. 3-mirror failover sequence (Primary 429 -> Fallback 1 504 -> Fallback 2 200)
        assertEquals(
            listOf(
                OverpassCameraClient.PRIMARY_OVERPASS_URL,
                OverpassCameraClient.FALLBACK_1_OVERPASS_URL,
                OverpassCameraClient.FALLBACK_2_OVERPASS_URL
            ),
            OverpassCameraClient.OVERPASS_MIRRORS
        )
        val requestedUrls = CopyOnWriteArrayList<String>()
        val authHeadersSeen = CopyOnWriteArrayList<String>()
        val secretOverpassKey = "ovp_live_secret_987654321"
        assertTrue(ApiKeyVault.setOverpassApiKey(secretOverpassKey))

        val failoverClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                requestedUrls.add(url)
                req.header("Authorization")?.let { authHeadersSeen.add(it) }
                when {
                    url.startsWith(OverpassCameraClient.PRIMARY_OVERPASS_URL) -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(429)
                        .message("Too Many Requests")
                        .body("rate limited".toResponseBody("text/plain".toMediaType()))
                        .build()
                    url.startsWith(OverpassCameraClient.FALLBACK_1_OVERPASS_URL) -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(504)
                        .message("Gateway Timeout")
                        .body("gateway timeout".toResponseBody("text/plain".toMediaType()))
                        .build()
                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(validSingleCameraJson().toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val dao = db.trafficCameraDao()
        val repo = TrafficCameraRepository(
            dao = dao,
            mirrors = OverpassCameraClient.OVERPASS_MIRRORS,
            httpClient = failoverClient,
            customEndpointProvider = { null },
            apiKeyProvider = { ApiKeyVault.effectiveOverpassApiKey() },
            appContext = context
        )

        val attemptCallbacks = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val result = repo.refreshRegionalCamerasNow(
            location = makeGpsLocation(baseLat, baseLng),
            radiusMiles = 100, // should clamp to 25 mi
            nowMs = fakeNowMs,
            centerSourceLabel = "GPS",
            onMirrorAttempt = { label, isFallback -> attemptCallbacks.add(label to isFallback) }
        )

        assertTrue(result.success)
        assertTrue(result.usedFallback)
        assertEquals(OverpassCameraClient.FALLBACK_2_LABEL, result.mirrorLabel)
        assertEquals(OverpassCameraClient.FALLBACK_2_OVERPASS_URL, result.mirrorUsed)
        assertEquals(OverpassCameraClient.OVERPASS_MIRRORS, requestedUrls.toList())
        assertEquals(
            listOf(
                OverpassCameraClient.PRIMARY_LABEL to false,
                OverpassCameraClient.FALLBACK_1_LABEL to true,
                OverpassCameraClient.FALLBACK_2_LABEL to true
            ),
            attemptCallbacks.toList()
        )
        assertEquals(3, result.attempts.size)
        assertEquals(429, result.attempts[0].httpStatusCode)
        assertEquals(504, result.attempts[1].httpStatusCode)
        assertEquals(200, result.attempts[2].httpStatusCode)
        assertEquals(1, result.counts.totalCameraCount)
        assertEquals(1, dao.countAll())
        assertTrue(authHeadersSeen.all { it == "Bearer $secretOverpassKey" })

        // 1d. Sync logger secret redaction (userinfo, bearer tokens, query secrets, vault keys)
        val redactedUserinfo = OsmCameraSyncLogger.redactUrl(
            "https://alice:hunter2@custom.overpass.org/api/interpreter?api_key=rawSecretKey&token=tok999"
        )
        assertFalse(redactedUserinfo.contains("alice"))
        assertFalse(redactedUserinfo.contains("hunter2"))
        assertFalse(redactedUserinfo.contains("rawSecretKey"))
        assertFalse(redactedUserinfo.contains("tok999"))
        assertFalse(redactedUserinfo.contains("%5BREDACTED%5D"))
        assertTrue(redactedUserinfo.contains("https://[REDACTED]@"))
        assertTrue(redactedUserinfo.contains("api_key=[REDACTED]"))
        assertTrue(redactedUserinfo.contains("token=[REDACTED]"))

        OsmCameraSyncLogger.logServerAttempt(
            context = context,
            label = "Custom",
            url = "https://bob:topsecret@custom.overpass.org/api/interpreter?key=$secretOverpassKey",
            latencyMs = 42L,
            httpStatusCode = 401,
            failureReason = "Unauthorized Authorization: Bearer $secretOverpassKey",
            overpassRemark = null,
            succeeded = false,
            nowMs = fakeNowMs + 500L
        )
        val diskLogText = OsmCameraSyncLogger.readLogContent(context)
        val exportedFile = OsmCameraSyncLogger.exportLogFile(context, nowMs = fakeNowMs + 600L)
        val exportedText = exportedFile.readText(Charsets.UTF_8)
        for (corpus in listOf(diskLogText, exportedText)) {
            assertFalse(corpus.contains(secretOverpassKey))
            assertFalse(corpus.contains("bob"))
            assertFalse(corpus.contains("topsecret"))
            assertFalse(corpus.contains("%5BREDACTED%5D"))
            assertTrue(corpus.contains("[REDACTED]"))
        }
        assertTrue(diskLogText.contains("FAILOVER from=Primary to=Fallback 1"))
        assertTrue(diskLogText.contains("FAILOVER from=Fallback 1 to=Fallback 2"))
        assertTrue(diskLogText.contains("SUCCESS:"))

        // 1e. Sync failure preserves existing Room cache losslessly
        val allFailClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("down".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()
        val failingRepo = TrafficCameraRepository(
            dao = dao,
            mirrors = OverpassCameraClient.OVERPASS_MIRRORS,
            httpClient = allFailClient,
            customEndpointProvider = { null },
            apiKeyProvider = { null },
            appContext = context
        )
        val failOutcome = failingRepo.refreshRegionalCamerasNow(
            location = makeGpsLocation(baseLat, baseLng),
            radiusMiles = 25,
            nowMs = fakeNowMs + 1_000L
        )
        assertFalse(failOutcome.success)
        assertEquals(1, failOutcome.counts.totalCameraCount)
        assertEquals(1, dao.countAll())

        // 1f. Isolated clearLog() deletes ONLY the rolling log file, preserving Room camera cache
        assertTrue(OsmCameraSyncLogger.getLogFile(context).exists())
        val clearedStats = OsmCameraSyncLogger.clearLog(context)
        assertEquals(0, clearedStats.entryCount)
        assertEquals(0L, clearedStats.sizeBytes)
        assertFalse(clearedStats.exists)
        assertFalse(OsmCameraSyncLogger.getLogFile(context).exists())
        assertEquals(1, dao.countAll())
    }

    // =========================================================================
    // 2 & 3. 75 m RLC-to-Traffic-Light corroboration + userLocked / userDeleted (25 m)
    //        + Lossless MIGRATION_6_7
    // =========================================================================

    @Test
    fun rlc75mCorroboration_pass1Promotion_userLocked_and_userDeleted25mTombstone() = runBlocking {
        val engine = RoadControlLearningEngine(context, repository)
        val rlcLat = offsetLatNorthMeters(baseLat, 60.0) // within 75 m of stop at baseLat
        val rlcLng = baseLng

        // Verify mergedCachedAndLiveCameras merges cached OSM + live WzSabre RLC alerts cleanly
        val liveSabreRlc = RoadAlert(
            id = "waze_rlc_1",
            type = SabreAlertType.CAMERA,
            label = "Red Light Camera",
            description = "Red light enforcement ahead",
            lat = rlcLat,
            lng = rlcLng,
            timestampSec = fakeNowMs / 1_000L,
            roadName = "Main St"
        )
        val cachedSpeedCam = TrafficCamera(
            id = "osm_sc_1",
            type = TrafficCameraType.SPEED_CAMERA,
            lat = offsetLatNorthMeters(baseLat, 400.0),
            lng = baseLng,
            roadName = "Main St",
            source = "OSM"
        )
        val mergedCameras = TrafficCameraRepository.mergedCachedAndLiveCameras(
            cachedCameras = listOf(cachedSpeedCam),
            liveSabreAlerts = listOf(liveSabreRlc),
            nowMs = fakeNowMs
        )
        assertEquals(2, mergedCameras.size)
        assertTrue(mergedCameras.any { it.type == TrafficCameraType.RED_LIGHT_CAMERA && it.source == "SABRE" })

        // Verify 75 m boundary: 74 m matches, 90 m does not
        assertNotNull(RoadControlLearningEngine.findCorroboratingRlcCamera(baseLat, baseLng, mergedCameras))
        val farLat = offsetLatNorthMeters(baseLat, -30.0) // 90 m away from rlcLat
        assertNull(RoadControlLearningEngine.findCorroboratingRlcCamera(farLat, baseLng, mergedCameras))

        // Clean cut (11.20A): passive processLocationTick no longer creates or promotes road controls
        val stopStartLoc = makeGpsLocation(baseLat, baseLng, bearingDeg = 0f, speedMph = 1.0)
        val resumeLoc = makeGpsLocation(offsetLatNorthMeters(baseLat, 10.0), baseLng, bearingDeg = 0f, speedMph = 18.0)
        engine.processLocationTick(
            location = stopStartLoc,
            speedMph = 1.0,
            tripSessionId = "trip_pass1",
            settings = RadarHudSettings(roadControlLearningEnabled = true, showRoadControlsEnabled = true),
            roadName = "Main St",
            roadUseTags = emptyList(),
            speedLimitMph = 35,
            favorites = emptyList(),
            gpsLossZones = emptyList(),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            nowMs = fakeNowMs,
            trafficCameras = mergedCameras
        )
        engine.processLocationTick(
            location = resumeLoc,
            speedMph = 18.0,
            tripSessionId = "trip_pass1",
            settings = RadarHudSettings(roadControlLearningEnabled = true, showRoadControlsEnabled = true),
            roadName = "Main St",
            roadUseTags = emptyList(),
            speedLimitMph = 35,
            favorites = emptyList(),
            gpsLossZones = emptyList(),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            nowMs = fakeNowMs + 3_000L,
            trafficCameras = mergedCameras
        )
        assertTrue(repository.getLearnedRoadControlsSnapshot().isEmpty())

        // Seed confirmed TRAFFIC_LIGHT row (e.g. from prior manual/confirmed record) to verify userLocked & tombstone flows
        val promoted = LearnedRoadControlEntity(
            id = "seeded_tl_rlc_1",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = baseLat,
            longitude = baseLng,
            roadName = "Main St",
            stopCount = 0,
            passThroughCount = 0,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            createdAtMs = fakeNowMs,
            lastSeenAtMs = fakeNowMs,
            userLocked = false,
            userDeleted = false
        )
        repository.upsertLearnedRoadControl(promoted)

        // User switches it to STOP_SIGN -> sets userLocked = true at locked coordinates
        repository.switchRoadControlTypeAndLock(
            id = promoted.id,
            targetControlType = LearnedRoadControlEntity.TYPE_STOP_SIGN
        )
        val lockedEntity = repository.getLearnedRoadControlsSnapshot().first()
        assertEquals(LearnedRoadControlEntity.TYPE_STOP_SIGN, lockedEntity.controlType)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, lockedEntity.status)
        assertTrue(lockedEntity.userLocked)
        engine.updateCachedLearnedControls(listOf(lockedEntity))

        // Subsequent stop + > 12 mph green pass-through within 75 m of RLC MUST NOT overwrite userLocked type or coords
        val offsetStopLat = offsetLatNorthMeters(lockedEntity.latitude, 6.0)
        engine.processLocationTick(
            location = makeGpsLocation(offsetStopLat, lockedEntity.longitude, bearingDeg = 0f, speedMph = 0.5),
            speedMph = 0.5,
            tripSessionId = "trip_pass2",
            settings = RadarHudSettings(roadControlLearningEnabled = true, showRoadControlsEnabled = true),
            roadName = "Main St",
            roadUseTags = emptyList(),
            speedLimitMph = 35,
            favorites = emptyList(),
            gpsLossZones = emptyList(),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            nowMs = fakeNowMs + 10_000L,
            trafficCameras = mergedCameras
        )
        engine.processLocationTick(
            location = makeGpsLocation(lockedEntity.latitude, lockedEntity.longitude, bearingDeg = 0f, speedMph = 25.0),
            speedMph = 25.0,
            tripSessionId = "trip_pass2",
            settings = RadarHudSettings(roadControlLearningEnabled = true, showRoadControlsEnabled = true),
            roadName = "Main St",
            roadUseTags = emptyList(),
            speedLimitMph = 35,
            favorites = emptyList(),
            gpsLossZones = emptyList(),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            nowMs = fakeNowMs + 25_000L,
            trafficCameras = mergedCameras
        )
        val afterPass2 = repository.getLearnedRoadControlsSnapshot().first()
        assertEquals(LearnedRoadControlEntity.TYPE_STOP_SIGN, afterPass2.controlType)
        assertEquals(lockedEntity.latitude, afterPass2.latitude, 1e-7)
        assertEquals(lockedEntity.longitude, afterPass2.longitude, 1e-7)
        assertTrue(afterPass2.userLocked)

        // Verify evaluateUpcomingRoadControls respects userLocked even with RLC within 75 m
        engine.updateCachedLearnedControls(listOf(afterPass2))
        val lookaheadLocked = engine.evaluateUpcomingRoadControls(
            location = makeGpsLocation(offsetLatNorthMeters(baseLat, -120.0), baseLng, bearingDeg = 0f, speedMph = 30.0),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            trafficCameras = mergedCameras
        )
        assertEquals(1, lookaheadLocked.size)
        assertEquals(RoadControlType.STOP_SIGN, lookaheadLocked.first().controlType)
        assertEquals(RoadControlSource.USER_LOCKED, lookaheadLocked.first().source)

        // User deletes & tombstones pin -> marks userDeleted = true and suppresses re-learning + OSM markers within 25 m
        repository.tombstoneRoadControl(id = afterPass2.id)
        val tombstonedList = repository.getLearnedRoadControlsSnapshot()
        assertTrue(tombstonedList.first().userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_DISMISSED, tombstonedList.first().status)
        engine.updateCachedLearnedControls(tombstonedList)

        // Inject a nearby OSM road control node inside the 25 m tombstone radius AND a distant control node outside 25 m
        val distantOsmLat = offsetLatNorthMeters(afterPass2.latitude, 350.0)
        RadarAppState.updateCachedOsmRoadControls(
            listOf(
                CachedOsmRoadControl(
                    id = "osm_rc_tombstone_test",
                    controlType = RoadControlType.TRAFFIC_LIGHT,
                    latitude = offsetLatNorthMeters(afterPass2.latitude, 12.0),
                    longitude = afterPass2.longitude,
                    roadName = "Main St"
                ),
                CachedOsmRoadControl(
                    id = "osm_rc_distant_visible",
                    controlType = RoadControlType.STOP_SIGN,
                    latitude = distantOsmLat,
                    longitude = afterPass2.longitude,
                    roadName = "Oak Ave"
                )
            )
        )

        // Feed another stop inside the 25 m tombstone zone -> must NOT recreate or learn a new pin
        val relearnLat = offsetLatNorthMeters(afterPass2.latitude, 10.0)
        engine.processLocationTick(
            location = makeGpsLocation(relearnLat, afterPass2.longitude, bearingDeg = 0f, speedMph = 0.0),
            speedMph = 0.0,
            tripSessionId = "trip_pass3",
            settings = RadarHudSettings(roadControlLearningEnabled = true, showRoadControlsEnabled = true),
            roadName = "Main St",
            roadUseTags = emptyList(),
            speedLimitMph = 35,
            favorites = emptyList(),
            gpsLossZones = emptyList(),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            nowMs = fakeNowMs + 60_000L,
            trafficCameras = mergedCameras
        )
        engine.processLocationTick(
            location = makeGpsLocation(offsetLatNorthMeters(relearnLat, 15.0), afterPass2.longitude, bearingDeg = 0f, speedMph = 22.0),
            speedMph = 22.0,
            tripSessionId = "trip_pass3",
            settings = RadarHudSettings(roadControlLearningEnabled = true, showRoadControlsEnabled = true),
            roadName = "Main St",
            roadUseTags = emptyList(),
            speedLimitMph = 35,
            favorites = emptyList(),
            gpsLossZones = emptyList(),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            nowMs = fakeNowMs + 75_000L,
            trafficCameras = mergedCameras
        )
        assertEquals(1, repository.getLearnedRoadControlsSnapshot().size)
        assertTrue(repository.getLearnedRoadControlsSnapshot().first().userDeleted)

        // Verify HeatmapViewModelDelegate hides tombstoned pin AND nearby OSM node (25 m suppression)
        // while still emitting the un-tombstoned distant OSM node
        val delegateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val delegate = HeatmapViewModelDelegate(
                scope = delegateScope,
                alertDbRepository = repository,
                settings = MutableStateFlow(RadarHudSettings()),
                saveSettings = {}
            )
            val emittedPins = withTimeout(5_000L) {
                delegate.heatmapRoadControlPins.first { pins ->
                    pins.any { it.id == "osm_rc_distant_visible" }
                }
            }
            assertEquals(listOf("osm_rc_distant_visible"), emittedPins.map { it.id })
            assertFalse(emittedPins.any { it.id == afterPass2.id })
            assertFalse(emittedPins.any { it.id == "osm_rc_tombstone_test" })
        } finally {
            delegateScope.cancel()
        }
    }

    @Test
    fun migration6To7_preservesExistingLearnedRoadControlsLosslesslyWithSafeDefaults() {
        val dbFile = File(context.cacheDir, "migration_6_7_test.db").apply { delete() }
        val openHelper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `learned_road_controls` (
                                `id` TEXT NOT NULL PRIMARY KEY,
                                `controlType` TEXT NOT NULL,
                                `latitude` REAL NOT NULL,
                                `longitude` REAL NOT NULL,
                                `headingDeg` REAL,
                                `roadName` TEXT,
                                `stopCount` INTEGER NOT NULL,
                                `passThroughCount` INTEGER NOT NULL,
                                `avgStopDurationMs` INTEGER NOT NULL,
                                `distinctTripIdsCsv` TEXT NOT NULL,
                                `status` TEXT NOT NULL,
                                `createdAtMs` INTEGER NOT NULL,
                                `lastSeenAtMs` INTEGER NOT NULL
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val v6Db = openHelper.writableDatabase
            v6Db.execSQL(
                """
                INSERT INTO learned_road_controls
                (id, controlType, latitude, longitude, headingDeg, roadName, stopCount, passThroughCount, avgStopDurationMs, distinctTripIdsCsv, status, createdAtMs, lastSeenAtMs)
                VALUES ('lrc_existing', 'TRAFFIC_LIGHT', 40.9420, -73.8350, 90.0, 'Main St', 4, 2, 18000, 't1,t2,t3', 'CONFIRMED', 1000, 2000)
                """.trimIndent()
            )
            RadarAlertDatabase.MIGRATION_6_7.migrate(v6Db)

            v6Db.query("SELECT id, controlType, status, userLocked, userDeleted FROM learned_road_controls WHERE id = 'lrc_existing'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("lrc_existing", cursor.getString(0))
                assertEquals("TRAFFIC_LIGHT", cursor.getString(1))
                assertEquals("CONFIRMED", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertEquals(0, cursor.getInt(4))
            }
        } finally {
            openHelper.close()
            dbFile.delete()
        }
    }

    // =========================================================================
    // 4. Linked RLC + MRCD Lockout Toggle, Orphan Cleanup & Ka/Laser/POP Protection
    // =========================================================================

    @Test
    fun linkedRlcMrcdLockout_toggleOnOff_switchToStopSign_tombstoneCleanup_andProtectedBands() = runBlocking {
        val camLat = offsetLatNorthMeters(baseLat, 45.0)
        val camLng = baseLng
        val rlcCamera = TrafficCamera(
            id = "osm_rlc_77",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = camLat,
            lng = camLng,
            bearingDeg = 90.0,
            speedLimitMph = 35,
            roadName = "White Plains Rd",
            source = "OSM",
            updatedAtMs = fakeNowMs
        )
        RadarAppState.updateTrafficCameras(listOf(rlcCamera))

        val tlEntity = LearnedRoadControlEntity(
            id = "lrc_tl_77",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = baseLat,
            longitude = baseLng,
            headingDeg = 85.0,
            roadName = "White Plains Rd",
            stopCount = 3,
            passThroughCount = 1,
            avgStopDurationMs = 15_000L,
            distinctTripIdsCsv = "t1,t2,t3",
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            createdAtMs = fakeNowMs,
            lastSeenAtMs = fakeNowMs
        )
        repository.upsertLearnedRoadControl(tlEntity)

        val tlPin = HeatmapRoadControlPin(
            id = tlEntity.id,
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = tlEntity.latitude,
            longitude = tlEntity.longitude,
            roadName = tlEntity.roadName.orEmpty(),
            source = RoadControlSource.LEARNED,
            status = RoadControlStatus.CONFIRMED,
            stopCount = tlEntity.stopCount,
            passThroughCount = tlEntity.passThroughCount,
            distinctTripCount = 3,
            userLocked = false,
            headingDeg = 85.0,
            coLocatedCameraId = rlcCamera.id,
            coLocatedCameraType = rlcCamera.type,
            isRlcMrcdMuted = false
        )
        assertTrue(tlPin.hasCoLocatedRlcCamera)

        // 4a. Toggle ON -> creates heading-aligned MRCD + RLC lockout with suppressCameraCallout = true & mrcdConfirmed = true
        val createdRule = repository.setTrafficLightRlcMrcdLockout(
            pin = tlPin,
            camera = rlcCamera,
            enabled = true,
            approachHeadingDeg = 85.0,
            nowMs = fakeNowMs
        )
        assertNotNull(createdRule)
        assertEquals(RadarBand.MRCD, createdRule!!.band)
        assertTrue(createdRule.suppressCameraCallout)
        assertTrue(createdRule.mrcdConfirmed)
        assertEquals(rlcCamera.id, createdRule.linkedCameraId)
        assertTrue(createdRule.matchHeading)
        assertEquals(90.0, createdRule.bearingDeg!!, 0.01)

        // Audio suppressed along approaching Eastbound heading (90°), NOT suppressed on cross-street (180°),
        // while visual camera lookahead & road control markers remain visible!
        val settings = RadarHudSettings(
            speedCameraAlertsEnabled = true,
            redLightCameraAlertsEnabled = true,
            autoLockoutsEnabled = true,
            showRoadControlsEnabled = true,
            lowSpeedQuietMph = 0,
            muteAllAlertsUnderSpeedLimit = false,
            speedThresholdSuppressionEnabled = false
        )
        // Approach from West heading East (90°) toward camera at camLat, camLng (~150 m West)
        val approachEastLoc = makeGpsLocation(camLat, camLng - 0.0015, bearingDeg = 90f, speedMph = 35.0)
        val crossSouthLoc = makeGpsLocation(camLat + 0.0012, camLng, bearingDeg = 180f, speedMph = 35.0)
        assertTrue(
            AlertAudioManager.shouldSuppressCameraCallout(
                camera = rlcCamera,
                lockouts = listOf(createdRule),
                location = approachEastLoc,
                speedMph = 35.0,
                speedLimitMph = 35,
                settings = settings,
                lastValidHeadingDeg = 90.0
            )
        )
        assertFalse(
            AlertAudioManager.shouldSuppressCameraCallout(
                camera = rlcCamera,
                lockouts = listOf(createdRule),
                location = crossSouthLoc,
                speedMph = 35.0,
                speedLimitMph = 35,
                settings = settings,
                lastValidHeadingDeg = 180.0
            )
        )
        // Quiet visual HUD camera alert stays active even when RLC audio is suppressed
        val aheadCam = TrafficCameraAlertEngine.findNearestAheadCamera(approachEastLoc, listOf(rlcCamera), settings)
        assertNotNull(aheadCam)

        // Road control marker stays visible even when RLC audio is suppressed
        val learningEngine = RoadControlLearningEngine(context, repository).apply {
            updateCachedLearnedControls(listOf(tlEntity))
        }
        val upcomingMarkers = learningEngine.evaluateUpcomingRoadControls(
            location = makeGpsLocation(baseLat, baseLng - 0.0020, bearingDeg = 90f, speedMph = 35.0),
            routePoints = emptyList(),
            corridorWidthMeters = 50.0,
            trafficCameras = listOf(rlcCamera)
        )
        assertEquals(1, upcomingMarkers.size)
        assertEquals(RoadControlType.TRAFFIC_LIGHT, upcomingMarkers.first().controlType)

        // 4b. Toggle OFF -> removes linked MRCD + RLC lockout
        val offResult = repository.setTrafficLightRlcMrcdLockout(
            pin = tlPin,
            camera = rlcCamera,
            enabled = false,
            approachHeadingDeg = 85.0,
            nowMs = fakeNowMs + 100L
        )
        assertNull(offResult)
        assertTrue(repository.getAllZonesSnapshot().isEmpty())

        // 4c. Toggle ON -> switch Traffic Light to STOP_SIGN via HeatmapViewModelDelegate -> cleans up orphaned RLC/MRCD lockout
        val reEnabledRule = repository.setTrafficLightRlcMrcdLockout(
            pin = tlPin,
            camera = rlcCamera,
            enabled = true,
            approachHeadingDeg = 85.0,
            nowMs = fakeNowMs + 200L
        )
        assertNotNull(reEnabledRule)
        assertEquals(1, repository.getAllZonesSnapshot().size)

        val delegateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val delegate = HeatmapViewModelDelegate(
                scope = delegateScope,
                alertDbRepository = repository,
                settings = MutableStateFlow(settings),
                saveSettings = {}
            )
            delegate.switchHeatmapRoadControlType(tlPin, serviceRunning = false)
            withTimeout(5_000L) {
                while (repository.getAllZonesSnapshot().isNotEmpty()) {
                    delay(25L)
                }
            }
            val switchedEntity = repository.getLearnedRoadControlsSnapshot().first { it.id == tlEntity.id }
            assertEquals(LearnedRoadControlEntity.TYPE_STOP_SIGN, switchedEntity.controlType)
            assertTrue(switchedEntity.userLocked)
            assertTrue(repository.getAllZonesSnapshot().isEmpty())

            // 4d. Switch back to TRAFFIC_LIGHT, re-enable RLC+MRCD lockout, then tombstone/delete -> cleans up orphaned lockout
            repository.switchRoadControlTypeAndLock(tlEntity.id, LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT)
            assertNotNull(
                repository.setTrafficLightRlcMrcdLockout(
                    pin = tlPin,
                    camera = rlcCamera,
                    enabled = true,
                    approachHeadingDeg = 85.0,
                    nowMs = fakeNowMs + 300L
                )
            )
            assertEquals(1, repository.getAllZonesSnapshot().size)

            delegate.deleteAndIgnoreHeatmapRoadControl(tlPin, serviceRunning = false)
            withTimeout(5_000L) {
                while (repository.getAllZonesSnapshot().isNotEmpty()) {
                    delay(25L)
                }
            }
            val deletedEntity = repository.getLearnedRoadControlsSnapshot().first { it.id == tlEntity.id }
            assertTrue(deletedEntity.userDeleted)
            assertTrue(repository.getAllZonesSnapshot().isEmpty())
        } finally {
            delegateScope.cancel()
        }

        // 4e. Strict Protection of Ka, Laser, and POP
        for (protectedBand in listOf(RadarBand.KA, RadarBand.LASER, RadarBand.POP)) {
            assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(protectedBand))
            assertFalse(LockoutEngine.isEligibleForAutoLockout(protectedBand))
            assertNull(
                LockoutEngine.createCameraLinkedLockoutRule(
                    camera = rlcCamera,
                    band = protectedBand
                )
            )
            val encounter = AlertEncounter(
                id = "enc_${protectedBand.name}",
                lat = camLat,
                lng = camLng,
                band = protectedBand,
                frequencyGhz = if (protectedBand == RadarBand.KA) 34.700 else null,
                peakBars = 6,
                startedAtMs = fakeNowMs,
                endedAtMs = fakeNowMs
            )
            val forcedZone = AutoMuteZoneEntity(
                id = "forced_${protectedBand.name}",
                source = "RADAR",
                lat = camLat,
                lng = camLng,
                radiusMeters = 200.0,
                radarBand = protectedBand.name,
                enabled = true,
                suppressCameraCallout = true,
                linkedCameraId = rlcCamera.id,
                mrcdConfirmed = true
            )
            assertNull(AutoMuteIntelligenceEngine.findMatchingRadarEncounterMuteZone(encounter, listOf(forcedZone)))
            assertEquals(1, AutoMuteIntelligenceEngine.filterUnmutedRadarEncounters(listOf(encounter), listOf(forcedZone)).size)
            assertNull(LockoutEngine.findActiveLinkedRlcMrcdLockout(rlcCamera, listOfNotNull(forcedZone.toGeoLockoutRule())))
        }
    }
}
