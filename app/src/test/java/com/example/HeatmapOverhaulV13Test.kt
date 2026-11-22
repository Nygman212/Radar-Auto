package com.example

import android.app.Application
import android.location.Location
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RadarAlertDatabase
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.HeatmapBackupCodec
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.phone.ClusterSignatureSheetContent
import com.example.state.AlertEncounter
import com.example.state.HeatmapBandQuickFilter
import com.example.state.HeatmapTimeWindow
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.UnidenAlert
import com.example.ui.theme.RadarHudTheme
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeatmapOverhaulV13Test {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application
    private lateinit var db: RadarAlertDatabase
    private lateinit var repository: AlertDatabaseRepository

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = RadarAlertDatabase.createInMemoryForTest(app)
        repository = AlertDatabaseRepository(db, appContext = null)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeLocation(lat: Double, lng: Double, bearing: Float? = null, speedMps: Float = 20f): Location {
        return Location("test").apply {
            latitude = lat
            longitude = lng
            speed = speedMps
            if (bearing != null) {
                this.bearing = bearing
            }
        }
    }

    @Test
    fun `history retained indefinitely and filtered accurately across 7d 30d 90d and All windows`() = runBlocking {
        val now = 1_800_000_000_000L
        val e5d = AlertEncounter(
            id = "enc_5d",
            lat = 34.0500,
            lng = -118.2500,
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            peakBars = 6,
            maxBars = 8,
            startedAtMs = now - TimeUnit.DAYS.toMillis(5),
            endedAtMs = now - TimeUnit.DAYS.toMillis(5)
        )
        val e45d = AlertEncounter(
            id = "enc_45d",
            lat = 34.0600,
            lng = -118.2500,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 5,
            maxBars = 8,
            startedAtMs = now - TimeUnit.DAYS.toMillis(45),
            endedAtMs = now - TimeUnit.DAYS.toMillis(45)
        )
        val e120d = AlertEncounter(
            id = "enc_120d",
            lat = 34.0700,
            lng = -118.2500,
            band = RadarBand.MRCD,
            frequencyGhz = 24.100,
            peakBars = 5,
            maxBars = 8,
            startedAtMs = now - TimeUnit.DAYS.toMillis(120),
            endedAtMs = now - TimeUnit.DAYS.toMillis(120)
        )

        repository.recordRadarEncounter(e5d, nowMs = now)
        repository.recordRadarEncounter(e45d, nowMs = now)
        repository.recordRadarEncounter(e120d, nowMs = now)

        val stored = repository.allRadarEncountersFlow.first()
        assertEquals("Full history must be retained indefinitely without auto-pruning", 3, stored.size)

        val w7 = AutoMuteIntelligenceEngine.filterHeatmapDisplayEncounters(
            stored, emptyList(), HeatmapBandQuickFilter.ALL.bands, HeatmapTimeWindow.DAYS_7, 2, true, now
        )
        val w90 = AutoMuteIntelligenceEngine.filterHeatmapDisplayEncounters(
            stored, emptyList(), HeatmapBandQuickFilter.ALL.bands, HeatmapTimeWindow.DAYS_90, 2, true, now
        )
        val wAll = AutoMuteIntelligenceEngine.filterHeatmapDisplayEncounters(
            stored, emptyList(), HeatmapBandQuickFilter.ALL.bands, HeatmapTimeWindow.ALL, 2, true, now
        )
        assertEquals(listOf("enc_5d"), w7.map { it.id })
        assertEquals(setOf("enc_5d", "enc_45d"), w90.map { it.id }.toSet())
        assertEquals(3, wAll.size)

        // Delete event permanently without creating any mute zone
        repository.deleteAlertById("enc_45d")
        val afterDelete = repository.allRadarEncountersFlow.first()
        assertEquals(2, afterDelete.size)
        assertTrue(repository.autoMuteZonesFlow.first().isEmpty())
    }

    @Test
    fun `MRCD geofence mute respects directional heading by default and toggles cleanly to any direction`() {
        val mrcdZone = AutoMuteZoneEntity(
            id = "mrcd_zone_1",
            source = AlertSource.RADAR.name,
            lat = 34.0522,
            lng = -118.2437,
            radiusMeters = 200.0,
            radarBand = RadarBand.MRCD.name,
            frequencyGhz = 24.100,
            frequencyToleranceGhz = 0.015,
            bearingDeg = 90.0,
            headingToleranceDeg = 45.0,
            matchHeading = true,
            roadName = "Sunset Blvd",
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            enabled = true
        )
        val alert = UnidenAlert(
            id = "live_mrcd",
            band = RadarBand.MRCD,
            frequencyGhz = 24.105,
            signalBars = 5,
            direction = RadarDirection.FRONT,
            isMuted = false
        )

        // Within ±45° of East (90°): 120° -> muted
        val matchedEast = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
            alert = alert,
            location = makeLocation(34.0522, -118.2437, bearing = 120f),
            zones = listOf(mrcdZone)
        )
        assertNotNull("MRCD within ±45° heading tolerance must match geofence", matchedEast)

        // Opposite direction West (270°): 180° delta -> NOT muted
        val rejectedWest = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
            alert = alert,
            location = makeLocation(34.0522, -118.2437, bearing = 270f),
            zones = listOf(mrcdZone)
        )
        assertNull("MRCD in opposite heading must NOT be muted by directional zone", rejectedWest)

        // Unknown bearing -> conservatively NOT muted
        val rejectedUnknownBearing = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
            alert = alert,
            location = makeLocation(34.0522, -118.2437, bearing = null),
            zones = listOf(mrcdZone)
        )
        assertNull("Directional MRCD zone must not mute when heading is unavailable", rejectedUnknownBearing)

        // Toggle to Any Direction -> matches West (270°) too
        val omniMrcdZone = mrcdZone.copy(matchHeading = false)
        val matchedOmni = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
            alert = alert,
            location = makeLocation(34.0522, -118.2437, bearing = 270f),
            zones = listOf(omniMrcdZone)
        )
        assertNotNull("Any-direction MRCD geofence must match regardless of heading", matchedOmni)

        // Outside geofence radius -> MRCD remains globally active (NOT muted)
        val outsideGeofence = AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
            alert = alert,
            location = makeLocation(34.0800, -118.2437, bearing = 90f),
            zones = listOf(omniMrcdZone)
        )
        assertNull("MRCD outside geofence must stay active globally", outsideGeofence)

        // Ka and Laser are NEVER muted even if a malicious zone targets them
        val rogueKaZone = mrcdZone.copy(id = "rogue_ka", radarBand = RadarBand.KA.name, frequencyGhz = 34.700, matchHeading = false)
        val kaAlert = alert.copy(id = "live_ka", band = RadarBand.KA, frequencyGhz = 34.700)
        assertNull(
            "Ka-band must strictly never be muted",
            AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(kaAlert, makeLocation(34.0522, -118.2437, 90f), listOf(rogueKaZone))
        )
    }

    @Test
    fun `BSM flagged alerts and moving K-band co-travel sources are excluded from heatmap persistence`() = runBlocking {
        // Tier 1: Explicit BSM flag immediately discards in-flight K session so nothing flushes
        val bsmTracker = AlertEncounterTracker()
        val kAlert = UnidenAlert("k1", RadarBand.K, 24.125, 3, 8, RadarDirection.SIDE, false)
        bsmTracker.onAlertPacket(kAlert, makeLocation(34.0500, -118.2500, 0f), 45.0, 45, "I-10", emptyList(), nowMs = 1_000L)
        bsmTracker.markActiveSessionAsBsm(RadarBand.K)
        val completedBsm = bsmTracker.onAlertPacket(null, makeLocation(34.0510, -118.2500, 0f), 45.0, 45, "I-10", emptyList(), nowMs = 6_000L)
        assertNull("BSM-flagged K session must be immediately discarded and never emitted", completedBsm)

        // Repository must also refuse to persist any explicitly BSM-flagged AlertEncounter
        val directBsm = AlertEncounter(
            id = "direct_bsm", lat = 34.0500, lng = -118.2500, band = RadarBand.K,
            frequencyGhz = 24.125, peakBars = 4, maxBars = 8, isBsmFlagged = true
        )
        repository.recordRadarEncounter(directBsm)
        assertTrue("BSM-flagged encounters must never be stored in heatmap DB", repository.allRadarEncountersFlow.first().isEmpty())

        // Tier 2: Unflagged moving K-band traveling 700m alongside vehicle with flat bars
        val movingTracker = AlertEncounterTracker()
        val steps = 8
        for (i in 0 until steps) {
            val lat = 34.0500 + i * 0.0010 // ~111m per step -> ~777m total
            movingTracker.onAlertPacket(
                alert = UnidenAlert("mov_$i", RadarBand.K, 24.160, 4, 8, RadarDirection.FRONT, false),
                location = makeLocation(lat, -118.2500, 0f, speedMps = 25f),
                speedMph = 55.0,
                speedLimitMph = 55,
                roadName = "US-101",
                sabreAlerts = emptyList(),
                nowMs = 10_000L + i * 4_000L
            )
        }
        val completedMoving = movingTracker.onAlertPacket(
            alert = null,
            location = makeLocation(34.0580, -118.2500, 0f, speedMps = 25f),
            speedMph = 55.0,
            speedLimitMph = 55,
            roadName = "US-101",
            sabreAlerts = emptyList(),
            nowMs = 50_000L
        )
        assertNotNull(completedMoving)
        assertTrue("Long co-traveling K-band source must be flagged isMovingFollowSource", completedMoving!!.isMovingFollowSource)
        repository.recordRadarEncounter(completedMoving)
        assertTrue("Moving co-travel BSM source must never be stored in heatmap DB", repository.allRadarEncountersFlow.first().isEmpty())

        // Contrast: Stationary K-band pass-by (Front -> Rear within 140m) IS preserved
        val staticTracker = AlertEncounterTracker()
        staticTracker.onAlertPacket(
            UnidenAlert("st1", RadarBand.K, 24.150, 2, 8, RadarDirection.FRONT, false),
            makeLocation(34.0500, -118.2500, 0f), 40.0, 40, "Main St", emptyList(), nowMs = 100_000L
        )
        staticTracker.onAlertPacket(
            UnidenAlert("st2", RadarBand.K, 24.150, 6, 8, RadarDirection.SIDE, false),
            makeLocation(34.0506, -118.2500, 0f), 40.0, 40, "Main St", emptyList(), nowMs = 103_000L
        )
        staticTracker.onAlertPacket(
            UnidenAlert("st3", RadarBand.K, 24.150, 2, 8, RadarDirection.REAR, false),
            makeLocation(34.0512, -118.2500, 0f), 40.0, 40, "Main St", emptyList(), nowMs = 106_000L
        )
        val completedStatic = staticTracker.onAlertPacket(
            null, makeLocation(34.0514, -118.2500, 0f), 40.0, 40, "Main St", emptyList(), nowMs = 112_000L
        )
        assertNotNull(completedStatic)
        assertFalse(completedStatic!!.isMovingFollowSource)
        assertFalse(completedStatic.isBsmFlagged)
        // Peak coordinate must be pinned to st2 (peakBars = 6 -> peakStrengthTen = 8)
        assertEquals(34.0506, completedStatic.lat, 0.0001)
        assertEquals(8, completedStatic.peakStrengthTen)
        repository.recordRadarEncounter(completedStatic)
        assertEquals(1, repository.allRadarEncountersFlow.first().size)
    }

    @Test
    fun `weak signal filter excludes peak less or equal threshold and routes repeat multi-trip K and X to suggestions while exempting Ka Laser MRCD`() {
        val now = 1_800_000_000_000L
        val weakK1 = AlertEncounter(
            id = "wk1", lat = 34.0522, lng = -118.2437, roadName = "Market St",
            band = RadarBand.K, frequencyGhz = 24.150, peakBars = 1, maxBars = 8,
            peakStrengthTen = 1, excludedWeakSignal = true, tripSessionId = "trip_A",
            startedAtMs = now - 7_200_000L, endedAtMs = now - 7_195_000L
        )
        val weakKSameTrip = weakK1.copy(
            id = "wk1_same", startedAtMs = now - 7_000_000L, endedAtMs = now - 6_995_000L,
            tripSessionId = "trip_A"
        )
        val weakKTrip2 = weakK1.copy(
            id = "wk2", startedAtMs = now - 1_000_000L, endedAtMs = now - 995_000L,
            tripSessionId = "trip_B"
        )
        val weakKa1 = weakK1.copy(id = "wka1", band = RadarBand.KA, frequencyGhz = 34.700, tripSessionId = "trip_A")
        val weakKa2 = weakKa1.copy(id = "wka2", tripSessionId = "trip_B", startedAtMs = now - 1_000_000L, endedAtMs = now - 995_000L)
        val weakLaser1 = weakK1.copy(id = "wlas1", band = RadarBand.LASER, frequencyGhz = null, tripSessionId = "trip_A")
        val weakLaser2 = weakLaser1.copy(id = "wlas2", tripSessionId = "trip_B", startedAtMs = now - 1_000_000L, endedAtMs = now - 995_000L)
        val weakMrcd1 = weakK1.copy(id = "wmrcd1", band = RadarBand.MRCD, frequencyGhz = 24.100, tripSessionId = "trip_A")
        val weakMrcd2 = weakMrcd1.copy(id = "wmrcd2", tripSessionId = "trip_B", startedAtMs = now - 1_000_000L, endedAtMs = now - 995_000L)

        // Heatmap display excludes all alerts with peakStrengthTen <= 2
        val displayAt2 = AutoMuteIntelligenceEngine.filterHeatmapDisplayEncounters(
            encounters = listOf(weakK1, weakKa1),
            zones = emptyList(),
            visibleBands = HeatmapBandQuickFilter.ALL.bands,
            timeWindow = HeatmapTimeWindow.ALL,
            weakSignalThresholdTen = 2,
            showMuted = true,
            nowMs = now
        )
        assertTrue("Alerts peaking <= 2/10 must be excluded from heatmap display", displayAt2.isEmpty())

        // Same-trip repeats alone do NOT qualify for Auto-Mute Suggestion
        val sameTripSuggestions = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = listOf(weakK1, weakKSameTrip),
            activeZones = emptyList(),
            rejectedSuggestions = emptyList(),
            nowMs = now,
            weakSignalThresholdTen = 2
        )
        assertTrue("2 weak K hits on the SAME trip must not trigger suggestion", sameTripSuggestions.isEmpty())

        // Separate trips DO trigger suggestion for K, while Ka/Laser/MRCD are strictly exempt
        val multiTripSuggestions = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = listOf(weakK1, weakKTrip2, weakKa1, weakKa2, weakLaser1, weakLaser2, weakMrcd1, weakMrcd2),
            activeZones = emptyList(),
            rejectedSuggestions = emptyList(),
            nowMs = now,
            weakSignalThresholdTen = 2
        )
        assertEquals("Only weak K across separate trips should generate a suggestion", 1, multiTripSuggestions.size)
        assertEquals(RadarBand.K, multiTripSuggestions.first().band)
        assertEquals(2, multiTripSuggestions.first().distinctPasses)
    }

    @Test
    fun `heatmap weighting aggregates unique alert sessions independently of dwell duration or telemetry ticks`() {
        val redLightDwell = AlertEncounter(
            id = "sess_dwell",
            lat = 34.0522,
            lng = -118.2437,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 4,
            maxBars = 8,
            peakStrengthTen = 5,
            durationMs = 180_000L, // 3-minute dwell at red light
            telemetryTickCount = 360
        )
        val quickDriveBy = AlertEncounter(
            id = "sess_driveby",
            lat = 34.0522,
            lng = -118.2437,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 4,
            maxBars = 8,
            peakStrengthTen = 5,
            durationMs = 2_000L, // 2-second pass
            telemetryTickCount = 2
        )
        val bsmSession = quickDriveBy.copy(id = "sess_bsm", isBsmFlagged = true)

        val wDwell = RadarHeatmapTileProvider.sessionWeightFor(redLightDwell)
        val wDriveBy = RadarHeatmapTileProvider.sessionWeightFor(quickDriveBy)
        assertEquals("Dwell time and telemetry ticks must not inflate session weight", wDriveBy, wDwell, 0.0001f)
        assertEquals("BSM-flagged session must carry zero heatmap weight", 0f, RadarHeatmapTileProvider.sessionWeightFor(bsmSession), 0.0001f)
    }

    @Test
    fun `spatial cluster separates distinct Band and Frequency signatures without blind cluster-wide muting`() {
        val now = 1_800_000_000_000L
        val kEnc = AlertEncounter(
            id = "c_k", lat = 34.0522, lng = -118.2437, roadName = "Wilshire Blvd",
            band = RadarBand.K, frequencyGhz = 24.150, peakBars = 4, maxBars = 8,
            bearingDeg = 90.0, startedAtMs = now - 5_000L, endedAtMs = now - 1_000L
        )
        val kaEnc = AlertEncounter(
            id = "c_ka", lat = 34.0523, lng = -118.2438, roadName = "Wilshire Blvd",
            band = RadarBand.KA, frequencyGhz = 34.700, peakBars = 6, maxBars = 8,
            bearingDeg = 90.0, startedAtMs = now - 4_000L, endedAtMs = now - 2_000L
        )
        val mrcdEnc = AlertEncounter(
            id = "c_mrcd", lat = 34.0521, lng = -118.2436, roadName = "Wilshire Blvd",
            band = RadarBand.MRCD, frequencyGhz = 24.100, peakBars = 5, maxBars = 8,
            bearingDeg = 270.0, startedAtMs = now - 3_000L, endedAtMs = now - 1_500L
        )

        val clusters = AutoMuteIntelligenceEngine.buildSpatialClusters(listOf(kEnc, kaEnc, mrcdEnc), emptyList())
        assertEquals(1, clusters.size)
        val cluster = clusters.first()
        assertEquals(3, cluster.signatures.size)

        // Mute only the K signature
        val kSig = cluster.signatures.first { it.band == RadarBand.K }
        val kZone = AutoMuteIntelligenceEngine.createZoneFromSignature(cluster, kSig, radiusMeters = 250.0)
        assertNotNull(kZone)

        // Rebuild with K muted -> K is muted, Ka & MRCD stay active!
        val updatedCluster = AutoMuteIntelligenceEngine.buildSpatialClusters(listOf(kEnc, kaEnc, mrcdEnc), listOf(kZone!!)).first()
        assertTrue(updatedCluster.signatures.first { it.band == RadarBand.K }.isMuted)
        assertFalse(updatedCluster.signatures.first { it.band == RadarBand.KA }.isMuted)
        assertFalse(updatedCluster.signatures.first { it.band == RadarBand.MRCD }.isMuted)
        assertEquals(2, updatedCluster.activeSessionCount)
        assertEquals(1, updatedCluster.mutedSessionCount)

        // Hide Muted filter hides only K while keeping Ka & MRCD visible
        val hiddenMuted = AutoMuteIntelligenceEngine.filterHeatmapDisplayEncounters(
            encounters = listOf(kEnc, kaEnc, mrcdEnc),
            zones = listOf(kZone),
            visibleBands = HeatmapBandQuickFilter.ALL.bands,
            timeWindow = HeatmapTimeWindow.ALL,
            weakSignalThresholdTen = 2,
            showMuted = false,
            nowMs = now
        )
        assertEquals(setOf("c_ka", "c_mrcd"), hiddenMuted.map { it.id }.toSet())
    }

    @Test
    fun `JSON export and import merges and deduplicates while enforcing BSM and Ka safety invariants`() = runBlocking {
        val now = 1_800_000_000_000L
        val localAlert = AlertEncounter(
            id = "local_1", lat = 34.0522, lng = -118.2437, roadName = "Main St",
            band = RadarBand.K, frequencyGhz = 24.150, peakBars = 4, maxBars = 8,
            startedAtMs = now - 10_000L, endedAtMs = now - 5_000L
        )
        val localZone = AutoMuteZoneEntity(
            id = "zone_local", source = AlertSource.RADAR.name, lat = 34.0522, lng = -118.2437,
            radiusMeters = 200.0, radarBand = RadarBand.K.name, frequencyGhz = 24.150,
            roadName = "Main St", origin = AutoMuteOrigin.MANUAL_HEATMAP.name, enabled = true, createdAtMs = now
        )
        repository.recordRadarEncounter(localAlert)
        repository.saveAutoMuteZone(localZone)

        // Build export JSON containing: local duplicate + 1 new valid alert + 1 BSM alert + 1 valid MRCD zone + 1 forbidden Ka zone
        val newValidAlert = localAlert.copy(id = "import_new_1", lat = 34.1000, lng = -118.3000, band = RadarBand.KA, frequencyGhz = 34.700)
        val bsmAlert = localAlert.copy(id = "import_bsm", lat = 34.1100, lng = -118.3100, isBsmFlagged = true)
        val newMrcdZone = AutoMuteZoneEntity(
            id = "zone_mrcd_import", source = AlertSource.RADAR.name, lat = 34.1200, lng = -118.3200,
            radiusMeters = 250.0, radarBand = RadarBand.MRCD.name, frequencyGhz = 24.100,
            bearingDeg = 180.0, headingToleranceDeg = 45.0, matchHeading = true,
            roadName = "Ventura Blvd", origin = AutoMuteOrigin.MANUAL_HEATMAP.name, enabled = true, createdAtMs = now
        )
        val forbiddenKaZone = newMrcdZone.copy(id = "zone_ka_bad", radarBand = RadarBand.KA.name, frequencyGhz = 34.700)

        val encoded = HeatmapBackupCodec.encodeBackup(
            alerts = listOf(
                com.example.db.AlertHistoryEntity.fromAlertEncounter(localAlert),
                com.example.db.AlertHistoryEntity.fromAlertEncounter(newValidAlert),
                com.example.db.AlertHistoryEntity.fromAlertEncounter(bsmAlert)
            ),
            zones = listOf(localZone, newMrcdZone, forbiddenKaZone),
            rejected = emptyList()
        )

        val decoded = HeatmapBackupCodec.decodeBackup(encoded).getOrThrow()
        val plan = HeatmapBackupCodec.planMergeAndDeduplicate(
            existingAlerts = repository.getAllAlertsSnapshot(),
            existingZones = repository.getAllZonesSnapshot(),
            existingRejected = repository.getAllRejectedSnapshot(),
            payload = decoded
        )

        assertEquals("Only the single new non-BSM alert should be imported", 1, plan.newAlerts.size)
        assertEquals("import_new_1", plan.newAlerts.first().id)
        assertEquals("Duplicate local alert + BSM alert should be skipped", 2, plan.skippedAlerts)
        assertEquals("Only the new directional MRCD zone should be imported", 1, plan.newZones.size)
        assertEquals("zone_mrcd_import", plan.newZones.first().id)
        assertTrue(plan.newZones.first().matchHeading)
        assertEquals("Duplicate local zone + forbidden Ka zone should be skipped", 2, plan.skippedZones)

        repository.upsertImportedRecords(plan.newAlerts, plan.newZones, plan.newRejected)
        assertEquals(2, repository.getAllAlertsSnapshot().size)
        assertEquals(2, repository.getAllZonesSnapshot().size)
    }

    @Test
    fun `ClusterSignatureSheetContent displays individual band controls MRCD heading toggle and separate delete actions`() {
        val now = 1_800_000_000_000L
        val kEnc = AlertEncounter(
            id = "ui_k", lat = 34.0522, lng = -118.2437, roadName = "Sunset Blvd",
            band = RadarBand.K, frequencyGhz = 24.150, peakBars = 4, maxBars = 8,
            bearingDeg = 90.0, startedAtMs = now - 5_000L, endedAtMs = now - 1_000L
        )
        val kaEnc = AlertEncounter(
            id = "ui_ka", lat = 34.0522, lng = -118.2437, roadName = "Sunset Blvd",
            band = RadarBand.KA, frequencyGhz = 34.700, peakBars = 6, maxBars = 8,
            bearingDeg = 90.0, startedAtMs = now - 4_000L, endedAtMs = now - 1_000L
        )
        val mrcdEnc = AlertEncounter(
            id = "ui_mrcd", lat = 34.0522, lng = -118.2437, roadName = "Sunset Blvd",
            band = RadarBand.MRCD, frequencyGhz = 24.100, peakBars = 5, maxBars = 8,
            bearingDeg = 180.0, startedAtMs = now - 3_000L, endedAtMs = now - 1_000L
        )
        val cluster = AutoMuteIntelligenceEngine.buildSpatialClusters(listOf(kEnc, kaEnc, mrcdEnc), emptyList()).first()

        var mutedBand: RadarBand? = null
        var mutedMatchHeading: Boolean? = null
        var deletedClusterIds: List<String>? = null

        composeRule.setContent {
            RadarHudTheme {
                ClusterSignatureSheetContent(
                    cluster = cluster,
                    onMuteSignature = { sig, _, matchHeading ->
                        mutedBand = sig.band
                        mutedMatchHeading = matchHeading
                    },
                    onUnmuteSignature = {},
                    onUpdateZoneHeading = { _, _ -> },
                    onUpdateZoneRadius = { _, _ -> },
                    onDeleteEvent = {},
                    onDeleteCluster = { c -> deletedClusterIds = c.allEncounterIds },
                    onDismiss = {}
                )
            }
        }

        // Ka is strictly protected (lock icon shown, no mute switch)
        composeRule.onNodeWithTag("signature_protected_lock_ka").assertIsDisplayed()
        composeRule.onNodeWithTag("signature_mute_switch_ka").assertDoesNotExist()

        // MRCD defaults to directional heading -> toggling switches to Any Direction, then muting passes matchHeading=false
        val mrcdSigKey = cluster.signatures.first { it.band == RadarBand.MRCD }.id
        composeRule.onNodeWithTag("cluster_signature_list").performScrollToKey(mrcdSigKey)
        composeRule.onNodeWithTag("signature_heading_toggle_mrcd").performClick()
        composeRule.onNodeWithTag("signature_mute_switch_mrcd").performClick()
        assertEquals(RadarBand.MRCD, mutedBand)
        assertEquals(false, mutedMatchHeading)

        // Delete Cluster is a separate two-step action (never triggers mute)
        composeRule.onNodeWithTag("cluster_signature_list").performScrollToKey("delete_cluster_footer")
        composeRule.onNodeWithTag("delete_cluster_button").performClick()
        composeRule.onNodeWithTag("confirm_delete_cluster_button").performScrollTo().performClick()
        assertEquals(3, deletedClusterIds?.size)
    }
}
