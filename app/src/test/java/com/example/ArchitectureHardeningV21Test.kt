package com.example

import android.content.Context
import android.content.Intent
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.auto.TopRightAlertHudView
import com.example.db.RouteBreadcrumbEntity
import com.example.heatmap.EnforcementRiskEngine
import com.example.overlays.MachEHeadlightController
import com.example.phone.shouldPausePhoneMap
import com.example.sabre.SabreClient
import com.example.service.AdaptivePollingPolicy
import com.example.service.GeospatialExportFormat
import com.example.service.SessionGeospatialExporter
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.AlertEncounter
import com.example.state.CrowdVoteType
import com.example.state.FilterMode
import com.example.state.LatLngPoint
import com.example.state.MachEHeadlightMode
import com.example.state.PollingTier
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.ThreatBanner
import com.example.state.UnidenAlert
import com.example.trip.TripSessionTracker
import com.example.uniden.RadarSignalIntelligence
import com.example.uniden.UnidenR8BleManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArchitectureHardeningV21Test {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.setR8Muted(false)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateActiveRadarAlert(null)
    }

    @After
    fun tearDown() {
        AlertToneSynthesizer.playbackRunnerForTest = null
        AlertToneSynthesizer.stopActiveTone()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.setR8Muted(false)
        RadarAppState.updateSabreAlerts(emptyList(), emptyList(), FilterMode.CRUISE_CONE)
        RadarAppState.updateActiveRadarAlert(null)
    }

    // ── 1. Typed Command Bus on RadarAppState ────────────────────────────────────────────

    @Test
    fun `1 - RadarAppState eliminates mutable callback lambdas and dispatches typed RadarCommands cleanly`() {
        val legacyCallbackFields = RadarAppState::class.java.declaredFields
            .map { it.name }
            .filter { name ->
                name.startsWith("on") &&
                    (name.endsWith("Requested") || name.endsWith("WithResult"))
            }
        assertTrue(
            "RadarAppState must have ZERO legacy mutable callback lambda fields, found: $legacyCallbackFields",
            legacyCallbackFields.isEmpty()
        )

        RadarAppState.setServiceRunning(true)
        RadarAppState.setCommandCollectorAttached(true)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val received = mutableListOf<RadarCommand>()
        val job = scope.launch {
            RadarAppState.commands.collect { received.add(it) }
        }
        try {
            val dest = RouteDestination("dest_bus_1", "JFK Airport", "Queens, NY", 40.6413, -73.7781)
            RadarAppState.dispatch(RadarCommand.MuteR8(targetMuted = true))
            RadarAppState.dispatch(RadarCommand.UserMarkR8)
            RadarAppState.dispatch(RadarCommand.NavigateToDestination(dest))
            RadarAppState.dispatch(RadarCommand.SelectRouteAlternative(1))
            RadarAppState.dispatch(RadarCommand.DetourRoute)
            RadarAppState.dispatch(RadarCommand.ReportTrap(SabreAlertType.POLICE))
            RadarAppState.dispatch(RadarCommand.CrowdVote("alert_9", CrowdVoteType.CONFIRM))
            RadarAppState.dispatch(RadarCommand.FinishCarApp)

            assertEquals(8, received.size)
            assertTrue(received[0] is RadarCommand.MuteR8)
            assertTrue(received[1] is RadarCommand.UserMarkR8)
            assertEquals(dest, (received[2] as RadarCommand.NavigateToDestination).destination)
            assertEquals(1, (received[3] as RadarCommand.SelectRouteAlternative).index)
            assertTrue(received[4] is RadarCommand.DetourRoute)
            assertEquals(SabreAlertType.POLICE, (received[5] as RadarCommand.ReportTrap).alertType)
            assertEquals("alert_9", (received[6] as RadarCommand.CrowdVote).alertId)
            assertTrue(received[7] is RadarCommand.FinishCarApp)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    // ── 2A. Hardened SABRE Multi-Batch Reassembly ────────────────────────────────────────

    @Test
    fun `2a - SabreBatchAssembler keys by request_id, deduplicates batch retries, isolates requests, and evicts stale incomplete assemblies after 30s`() {
        var nowMs = 100_000L
        val assembler = SabreClient.SabreBatchAssembler(
            ttlMs = SabreClient.BATCH_ASSEMBLY_TTL_MS,
            clock = { nowMs }
        )

        val alertA0 = RoadAlert("a0", SabreAlertType.POLICE, "Police", "Median", 40.75, -73.98, timestampSec = 1000L)
        val alertA1 = RoadAlert("a1", SabreAlertType.SPEED_TRAP, "Speed Trap", "Overpass", 40.76, -73.98, timestampSec = 1001L)
        val alertB0 = RoadAlert("b0", SabreAlertType.HAZARD, "Hazard", "Debris", 40.77, -73.98, timestampSec = 1002L)

        // Out-of-order multi-batch arrival for req-A plus interleaved req-B
        val outA1 = assembler.acceptBatch(requestId = "req-A", batchId = 1, expectedBatches = 2, alerts = listOf(alertA1))
        assertTrue(outA1.accepted)
        assertFalse(outA1.isDuplicateBatch)
        assertFalse(outA1.isComplete)

        val outB0 = assembler.acceptBatch(requestId = "req-B", batchId = 0, expectedBatches = 2, alerts = listOf(alertB0))
        assertTrue(outB0.accepted)
        assertFalse(outB0.isComplete)

        // Duplicate retry of req-A batch 1 must overwrite without double-counting
        val dupA1 = assembler.acceptBatch(requestId = "req-A", batchId = 1, expectedBatches = 2, alerts = listOf(alertA1))
        assertTrue(dupA1.isDuplicateBatch)
        assertEquals(1, dupA1.receivedCount)
        assertFalse(dupA1.isComplete)

        // Final batch 0 completes req-A cleanly with exactly 2 unique alerts (isolated from req-B)
        val outA0 = assembler.acceptBatch(requestId = "req-A", batchId = 0, expectedBatches = 2, alerts = listOf(alertA0))
        assertTrue(outA0.isComplete)
        val snapA = assembler.getSnapshot("req-A")
        assertNotNull(snapA)
        assertEquals(2, snapA!!.alerts.size)
        assertEquals(listOf("a0", "a1"), snapA.alerts.map { it.id })

        // Advance clock past 30s TTL: incomplete req-B is automatically evicted
        assertTrue(assembler.hasAssembly("req-B"))
        nowMs += SabreClient.BATCH_ASSEMBLY_TTL_MS + 1_000L
        val evictedCount = assembler.evictExpired(nowMs)
        assertEquals(1, evictedCount)
        assertFalse("Incomplete assembly older than 30s must be evicted", assembler.hasAssembly("req-B"))
    }

    // ── 2B. Cold-Boot Solar Headlight Fallback & Null Island Rejection ───────────────────

    @Test
    fun `2b - MachEHeadlightController rejects Null Island and coarse accuracy, defaults to headlights ON on cold boot, and uses persisted coordinates`() {
        val zone = ZoneId.of("America/Detroit")
        val solarNoon = ZonedDateTime.of(2026, 6, 21, 13, 0, 0, 0, zone)

        // Null Island (0.0, 0.0) and coarse accuracy (>= 500m) must be rejected
        val nullIslandLoc = Location("gps").apply { latitude = 0.0; longitude = 0.0; accuracy = 10f }
        val coarseLoc = Location("gps").apply { latitude = 42.3223; longitude = -83.1763; accuracy = 650f }
        val preciseLoc = Location("gps").apply { latitude = 42.3223; longitude = -83.1763; accuracy = 15f }

        assertFalse(MachEHeadlightController.isValidGpsCoordinates(0.0, 0.0))
        assertFalse(MachEHeadlightController.isValidGpsFix(nullIslandLoc))
        assertFalse(MachEHeadlightController.isValidGpsFix(coarseLoc))
        assertTrue(MachEHeadlightController.isValidGpsFix(preciseLoc))

        // Cold boot with (0.0, 0.0) and no persisted fix at solar noon -> MUST stay headlights ON (nighttime safe fallback)
        assertTrue(
            "Cold boot with Null Island and no persisted fix must default to headlights ON",
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                location = nullIslandLoc,
                carIsDarkMode = false,
                now = solarNoon,
                persistedLatitude = null,
                persistedLongitude = null
            )
        )

        // Coarse GPS fix (650m >= 500m) with no persisted fix -> MUST default to headlights ON
        assertTrue(
            "Coarse GPS fix >= 500m without persisted fix must default to headlights ON",
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                location = coarseLoc,
                carIsDarkMode = false,
                now = solarNoon,
                persistedLatitude = null,
                persistedLongitude = null
            )
        )

        // Coarse/missing live GPS fix WITH persisted Dearborn coordinate at solar noon -> computes daytime (headlights OFF)
        assertFalse(
            "Persisted valid coordinate should compute daytime solar window cleanly",
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                location = coarseLoc,
                carIsDarkMode = true,
                now = solarNoon,
                persistedLatitude = 42.3223,
                persistedLongitude = -83.1763
            )
        )

        // Valid live fix (accuracy = 15m) at solar noon -> computes daytime (headlights OFF)
        assertFalse(
            MachEHeadlightController.shouldEnableHeadlights(
                mode = MachEHeadlightMode.SUNRISE_SUNSET,
                offsetMinutes = 60,
                location = preciseLoc,
                carIsDarkMode = true,
                now = solarNoon,
                persistedLatitude = null,
                persistedLongitude = null
            )
        )
    }

    // ── 3. Pause Phone MapView When Android Auto Session Is Active ───────────────────────

    @Test
    fun `3 - shouldPausePhoneMap pauses only when carSessionActive is true and phone Map screen is inactive`() {
        assertTrue(shouldPausePhoneMap(carSessionActive = true, isMapScreenActive = false))
        assertFalse(shouldPausePhoneMap(carSessionActive = true, isMapScreenActive = true))
        assertFalse(shouldPausePhoneMap(carSessionActive = false, isMapScreenActive = false))
        assertFalse(shouldPausePhoneMap(carSessionActive = false, isMapScreenActive = true))
    }

    // ── 4. Live Uniden R8 + WzSabre Cross-Correlated Confidence Boost ────────────────────

    @Test
    fun `4 - Live R8 hit correlating with forward WzSabre police alert boosts risk by 25, bypasses soft mute, respects manual mute, and shows CONFIRMED THREAT badge`() {
        val carLoc = Location("gps").apply {
            latitude = 40.7000
            longitude = -73.9000
            bearing = 0f // Heading due North
            speed = 25f // ~55.9 mph
            accuracy = 8f
        }
        // Police alert ~0.35 mi (~560m) directly ahead (North, bearing 0 deg)
        val aheadPolice = RoadAlert(
            id = "sabre_pol_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Right shoulder",
            lat = 40.7050,
            lng = -73.9000,
            timestampSec = 1_750_000_000L,
            distanceMiles = 0.35,
            lateralMeters = 0.0
        )
        // Police alert ~0.8 mi ahead (> 0.5 mi threshold)
        val farPolice = aheadPolice.copy(id = "sabre_pol_far", lat = 40.7120)
        // Police alert ~0.35 mi directly East (90 deg off heading > 30 deg)
        val sidePolice = aheadPolice.copy(id = "sabre_pol_side", lat = 40.7000, lng = -73.8935)

        val weakKa = UnidenAlert(
            id = "r8_weak_ka",
            band = RadarBand.KA,
            frequencyGhz = 34.712,
            signalBars = 1,
            direction = RadarDirection.FRONT,
            isMuted = false
        )
        val weakK = UnidenAlert(
            id = "r8_weak_k",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            signalBars = 1,
            direction = RadarDirection.FRONT,
            isMuted = false
        )

        // Direct correlation geometry assertions
        val kaMatch = RadarSignalIntelligence.correlateWithSabrePolice(
            alert = weakKa,
            isLikelyBsm = false,
            carLocation = carLoc,
            aheadSabreAlerts = listOf(aheadPolice)
        )
        assertTrue("Weak 1-bar Ka hit within 0.5mi & +-30 deg must correlate", kaMatch.isCorrelated)
        assertEquals("sabre_pol_1", kaMatch.matchedAlert?.id)

        val weakKRejected = RadarSignalIntelligence.correlateWithSabrePolice(
            alert = weakK,
            isLikelyBsm = false,
            carLocation = carLoc,
            aheadSabreAlerts = listOf(aheadPolice)
        )
        assertFalse(
            "Weak 1-bar K hit must NOT correlate (< MIN_K_BAND_CORROBORATION_BARS)",
            weakKRejected.isCorrelated
        )

        val strongK = weakK.copy(
            id = "r8_strong_k",
            signalBars = RadarSignalIntelligence.MIN_K_BAND_CORROBORATION_BARS
        )
        val kNonBsmMatch = RadarSignalIntelligence.correlateWithSabrePolice(
            alert = strongK,
            isLikelyBsm = false,
            carLocation = carLoc,
            aheadSabreAlerts = listOf(aheadPolice)
        )
        assertTrue("Non-BSM >=3-bar K hit within 0.5mi & +-30 deg must correlate", kNonBsmMatch.isCorrelated)

        val kBsmRejected = RadarSignalIntelligence.correlateWithSabrePolice(
            alert = strongK,
            isLikelyBsm = true,
            carLocation = carLoc,
            aheadSabreAlerts = listOf(aheadPolice)
        )
        assertFalse("BSM-flagged K hit must NOT correlate", kBsmRejected.isCorrelated)

        assertFalse(
            "Alert > 0.5 mi away must NOT correlate",
            RadarSignalIntelligence.correlateWithSabrePolice(
                alert = weakKa,
                isLikelyBsm = false,
                carLocation = carLoc,
                aheadSabreAlerts = listOf(farPolice)
            ).isCorrelated
        )
        assertFalse(
            "Alert > 30 deg off-heading must NOT correlate",
            RadarSignalIntelligence.correlateWithSabrePolice(
                alert = weakKa,
                isLikelyBsm = false,
                carLocation = carLoc,
                aheadSabreAlerts = listOf(sidePolice)
            ).isCorrelated
        )

        // EnforcementRiskEngine applies +25 boost (capped at 100) and labels CONFIRMED THREAT
        val carPt = LatLngPoint(carLoc.latitude, carLoc.longitude)
        val baseRisk = EnforcementRiskEngine.computeRiskState(
            carPoint = carPt,
            clusters = emptyList(),
            aheadAlerts = listOf(aheadPolice),
            activeRadar = weakKa.copy(isCorrelatedThreat = false),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            nowMs = 1_750_000_000_000L
        )
        val correlatedRisk = EnforcementRiskEngine.computeRiskState(
            carPoint = carPt,
            clusters = emptyList(),
            aheadAlerts = listOf(aheadPolice),
            activeRadar = weakKa.copy(isCorrelatedThreat = true),
            recentR8Telemetry = emptyList(),
            aircraftTargets = emptyList(),
            nowMs = 1_750_000_000_000L
        )
        assertEquals(25, correlatedRisk.correlatedThreatBoost)
        assertEquals((baseRisk.score + 25).coerceAtMost(100), correlatedRisk.score)
        assertTrue(correlatedRisk.factors.any { it.contains("CONFIRMED THREAT") })

        // UnidenTelemetryCoordinator flags isCorrelatedThreat, bypasses soft silentLowLevelAlerts, and honors manual mute
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val coordinator = UnidenTelemetryCoordinator(context, scope, bleManager, audioManager, TripSessionTracker())
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        try {
            RadarAppState.updateLocation(carLoc)
            RadarAppState.updateSabreAlerts(listOf(aheadPolice), listOf(aheadPolice), FilterMode.CRUISE_CONE)
            RadarAppState.updateSettings(
                RadarHudSettings(
                    silentLowLevelAlerts = true, // Would normally suppress 1-bar alerts!
                    lowSpeedQuietMph = 0,
                    bsmFilterEnabled = false,
                    autoAiR8ThreatSummary = false
                )
            )
            RadarAppState.setR8Muted(false)

            coordinator.handleAlert(weakKa, emptyList(), emptyList(), nowMs = 30_000_000L) {}
            val activeAlert = RadarAppState.activeRadarAlert.value
            val banner = RadarAppState.activeThreatEvent.value
            assertNotNull(activeAlert)
            assertTrue("Active radar alert must be flagged isCorrelatedThreat", activeAlert!!.isCorrelatedThreat)
            assertNotNull(banner)
            assertTrue("Threat banner must be flagged isCorrelatedThreat", banner!!.isCorrelatedThreat)
            assertFalse("Correlated threat must bypass soft silentLowLevelAlerts suppression", banner.isSilent)

            // Explicit global user mute must STILL keep the correlated alert silent
            RadarAppState.setR8Muted(true)
            coordinator.handleAlert(weakKa.copy(id = "r8_weak_ka_2"), emptyList(), emptyList(), nowMs = 30_002_000L) {}
            val mutedBanner = RadarAppState.activeThreatEvent.value
            assertNotNull(mutedBanner)
            assertTrue(mutedBanner!!.isCorrelatedThreat)
            assertTrue("Explicit global user mute must still silence correlated threat audio", mutedBanner.isSilent)

            // TopRightAlertHudView renders high-contrast crimson CONFIRMED THREAT badge
            val hudView = TopRightAlertHudView(context)
            hudView.updateBanner(banner, isNight = true)
            assertTrue(hudView.isShowingConfirmedThreat)
            assertEquals("CONFIRMED", hudView.confirmedThreatBadgeText)

            val normalBanner = banner.copy(isCorrelatedThreat = false)
            hudView.updateBanner(normalBanner, isNight = true)
            assertFalse(hudView.isShowingConfirmedThreat)
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }
    }

    // ── 5. Speed-Adaptive WzSabre FETCH Polling Cadence ──────────────────────────────────

    @Test
    fun `5 - AdaptivePollingPolicy enforces 45s 75s 120s paused cadence with 5 mph resume hysteresis and respects toggle`() {
        val policy = AdaptivePollingPolicy()
        val enabled = RadarHudSettings(sabrePollingIntervalSec = 20, adaptivePollingEnabled = true)

        // > 55 mph -> HIGHWAY (45s)
        val hwy = policy.onSpeedSample(speedMph = 65.0, settings = enabled, nowMs = 1_000L)
        assertEquals(PollingTier.HIGHWAY, hwy.tier)
        assertEquals(45, hwy.sabreIntervalSec)
        assertFalse(hwy.isSabrePaused)

        // 20-55 mph -> SUBURBAN (75s)
        val sub = policy.onSpeedSample(speedMph = 38.0, settings = enabled, nowMs = 5_000L)
        assertEquals(PollingTier.SUBURBAN, sub.tier)
        assertEquals(75, sub.sabreIntervalSec)
        assertFalse(sub.isSabrePaused)

        // 3-19 mph -> CONGESTED (120s)
        val slow = policy.onSpeedSample(speedMph = 12.0, settings = enabled, nowMs = 10_000L)
        assertEquals(PollingTier.CONGESTED, slow.tier)
        assertEquals(120, slow.sabreIntervalSec)
        assertFalse(slow.isSabrePaused)

        // < 3 mph for <= 2 min stays CONGESTED; after > 2 min enters STATIONARY_PAUSED (0s)
        val stopStart = policy.onSpeedSample(speedMph = 1.0, settings = enabled, nowMs = 20_000L)
        assertEquals(PollingTier.CONGESTED, stopStart.tier)
        assertFalse(stopStart.isSabrePaused)

        val stillWaiting = policy.onSpeedSample(speedMph = 0.5, settings = enabled, nowMs = 139_000L)
        assertEquals(PollingTier.CONGESTED, stillWaiting.tier)
        assertFalse(stillWaiting.isSabrePaused)

        val paused = policy.onSpeedSample(speedMph = 0.0, settings = enabled, nowMs = 141_000L)
        assertEquals(PollingTier.STATIONARY_PAUSED, paused.tier)
        assertEquals(0, paused.sabreIntervalSec)
        assertTrue(paused.isSabrePaused)

        // Hysteresis: 4 mph stays paused; > 5 mph (6 mph) resumes polling immediately
        val crawl = policy.onSpeedSample(speedMph = 4.0, settings = enabled, nowMs = 150_000L)
        assertEquals(PollingTier.STATIONARY_PAUSED, crawl.tier)
        assertTrue(crawl.isSabrePaused)

        val resumed = policy.onSpeedSample(speedMph = 6.0, settings = enabled, nowMs = 155_000L)
        assertEquals(PollingTier.CONGESTED, resumed.tier)
        assertEquals(120, resumed.sabreIntervalSec)
        assertFalse(resumed.isSabrePaused)

        // Toggle OFF: uses user's fixed sabrePollingIntervalSec and never pauses
        val disabled = RadarHudSettings(sabrePollingIntervalSec = 25, adaptivePollingEnabled = false)
        val fixed = policy.onSpeedSample(speedMph = 0.0, settings = disabled, nowMs = 400_000L)
        assertEquals(25, fixed.sabreIntervalSec)
        assertFalse(fixed.isSabrePaused)
    }

    // ── 6. One-Tap GPX 1.1 & GeoJSON Session Export ──────────────────────────────────────

    @Test
    fun `6 - SessionGeospatialExporter builds valid GPX 1_1 XML, GeoJSON FeatureCollection, cache file, and FileProvider share intent`() {
        val nowMs = 1_750_000_000_000L
        val breadcrumbs = listOf(
            RouteBreadcrumbEntity(
                startLat = 40.7000,
                startLng = -73.9000,
                endLat = 40.7050,
                endLng = -73.9010,
                corridorKey = "i495_east",
                recordedAtMs = nowMs - 60_000L,
                tripSessionId = "trip_export_1"
            ),
            RouteBreadcrumbEntity(
                startLat = 40.7050,
                startLng = -73.9010,
                endLat = 40.7100,
                endLng = -73.9020,
                corridorKey = "i495_east",
                recordedAtMs = nowMs - 30_000L,
                tripSessionId = "trip_export_1"
            )
        )
        val encounters = listOf(
            AlertEncounter(
                id = "enc_1",
                band = RadarBand.KA,
                frequencyGhz = 34.712,
                peakBars = 7,
                maxBars = 8,
                direction = RadarDirection.FRONT,
                endDirection = RadarDirection.REAR,
                lat = 40.7060,
                lng = -73.9012,
                bearingDeg = 355.0,
                speedMph = 60.0,
                speedLimitMph = 55,
                roadName = "I-495 E",
                sabreCorroborated = true,
                startedAtMs = nowMs - 45_000L,
                endedAtMs = nowMs - 38_000L
            )
        )
        val sabreAlerts = listOf(
            RoadAlert(
                id = "sabre_exp_1",
                type = SabreAlertType.POLICE,
                label = "Police",
                description = "Center median",
                lat = 40.7070,
                lng = -73.9015,
                timestampSec = nowMs / 1_000L,
                roadName = "I-495 E"
            )
        )

        // GPX 1.1 verification
        val gpx = SessionGeospatialExporter.buildGpx11Xml(breadcrumbs, encounters, sabreAlerts, generatedAtMs = nowMs)
        assertTrue(gpx.contains("<gpx version=\"1.1\""))
        assertTrue(gpx.contains("<trkpt lat=\"40.700000\" lon=\"-73.900000\">"))
        assertTrue(gpx.contains("<wpt lat=\"40.706000\" lon=\"-73.901200\">"))
        assertTrue(gpx.contains("uniden_r8_encounter"))
        assertTrue(gpx.contains("wzsabre_police"))
        assertTrue(gpx.contains("34.712 GHz"))

        // GeoJSON FeatureCollection verification
        val geoJsonStr = SessionGeospatialExporter.buildGeoJsonFeatureCollection(
            breadcrumbs,
            encounters,
            sabreAlerts,
            generatedAtMs = nowMs
        )
        val root = JSONObject(geoJsonStr)
        assertEquals("FeatureCollection", root.getString("type"))
        val features = root.getJSONArray("features")
        assertEquals(3, features.length()) // 1 LineString + 1 R8 encounter Point + 1 WzSabre Point
        assertEquals("LineString", features.getJSONObject(0).getJSONObject("geometry").getString("type"))
        assertEquals("Point", features.getJSONObject(1).getJSONObject("geometry").getString("type"))
        assertEquals("uniden_r8_encounter", features.getJSONObject(1).getJSONObject("properties").getString("feature_type"))
        assertEquals("wzsabre_alert", features.getJSONObject(2).getJSONObject("properties").getString("feature_type"))

        // File write under cacheDir/exports/ + FileProvider ACTION_SEND chooser intent
        val gpxFile = SessionGeospatialExporter.writeExportFile(context, GeospatialExportFormat.GPX, gpx, nowMs = nowMs)
        assertTrue(gpxFile.exists())
        assertTrue(gpxFile.absolutePath.contains("/exports/"))
        assertTrue(gpxFile.name.endsWith("_gpx.txt"))

        val shareIntent = SessionGeospatialExporter.buildShareIntent(context, gpxFile, GeospatialExportFormat.GPX)
        assertEquals(Intent.ACTION_CHOOSER, shareIntent.action)
        assertTrue((shareIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        @Suppress("DEPRECATION")
        val targetIntent = shareIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(targetIntent)
        assertEquals(Intent.ACTION_SEND, targetIntent!!.action)
        assertEquals("text/plain", targetIntent.type)
        gpxFile.delete()
    }
}
