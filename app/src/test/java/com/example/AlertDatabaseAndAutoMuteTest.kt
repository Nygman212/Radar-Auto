package com.example

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RadarAlertDatabase
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.state.AlertEncounter
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AlertDatabaseAndAutoMuteTest {

    private lateinit var db: RadarAlertDatabase
    private lateinit var repo: AlertDatabaseRepository
    private var fakeNowMs: Long = 1_800_000_000_000L

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = RadarAlertDatabase.createInMemoryForTest(ctx)
        repo = AlertDatabaseRepository(database = db, appContext = null, clock = { fakeNowMs })
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun rolling30DayDatabase_prunesExpiredRadarAndSabreAlerts_butPreservesPermanentZones() = runTest {
        val dayMs = TimeUnit.DAYS.toMillis(1)
        val recentRadar = AlertEncounter(
            id = "r_recent",
            lat = 34.0522,
            lng = -118.2437,
            roadName = "Main St",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 2,
            startedAtMs = fakeNowMs - 5 * dayMs,
            endedAtMs = fakeNowMs - 5 * dayMs
        )
        val expiredRadar = recentRadar.copy(
            id = "r_old",
            startedAtMs = fakeNowMs - 32 * dayMs,
            endedAtMs = fakeNowMs - 32 * dayMs
        )

        val recentSabre = RoadAlert(
            id = "s_recent",
            type = SabreAlertType.HAZARD,
            label = "Road Hazard",
            description = "Debris",
            lat = 34.0530,
            lng = -118.2440,
            timestampSec = (fakeNowMs - 2 * dayMs) / 1_000L,
            roadName = "Main St"
        )
        val expiredSabre = recentSabre.copy(
            id = "s_old",
            lat = 34.0600,
            lng = -118.2500,
            timestampSec = (fakeNowMs - 35 * dayMs) / 1_000L
        )

        val oldPermanentZone = AutoMuteZoneEntity(
            id = "zone_perm",
            source = AlertSource.RADAR.name,
            lat = 34.0522,
            lng = -118.2437,
            radiusMeters = 200.0,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.150,
            roadName = "Grocery Store Door",
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            enabled = true,
            createdAtMs = fakeNowMs - 90 * dayMs
        )

        repo.recordRadarEncounter(recentRadar, nowMs = fakeNowMs)
        repo.recordRadarEncounter(expiredRadar, nowMs = fakeNowMs)
        repo.recordSabreAlerts(listOf(recentSabre), nowMs = fakeNowMs - 2 * dayMs)
        repo.recordSabreAlerts(listOf(expiredSabre), nowMs = fakeNowMs - 35 * dayMs)
        repo.saveAutoMuteZone(oldPermanentZone)

        val pruned = repo.pruneExpiredAlerts(nowMs = fakeNowMs, force = true)
        assertTrue("Expected expired rows to be deleted from SQLite", pruned >= 2)

        val remainingRadar = repo.rollingRadarEncountersFlow.first()
        val remainingSabre = repo.rollingSabreHistoryFlow.first()
        val remainingZones = repo.autoMuteZonesFlow.first()

        assertEquals(listOf("r_recent"), remainingRadar.map { it.id })
        assertEquals(1, remainingSabre.size)
        assertEquals("sh_s_recent", remainingSabre.first().id)
        assertEquals(1, remainingZones.size)
        assertEquals("zone_perm", remainingZones.first().id)
    }

    @Test
    fun unifiedHeatmapGrouping_andZoneCreation_ignoresMutedAlerts_andProtectsKaAndLaser() {
        val k1 = AlertEncounter(
            id = "k1",
            lat = 34.0522,
            lng = -118.2437,
            roadName = "Oak Ave",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 2,
            startedAtMs = fakeNowMs - 100_000L,
            endedAtMs = fakeNowMs - 95_000L
        )
        val k2 = k1.copy(id = "k2", lat = 34.0524, lng = -118.2438, endedAtMs = fakeNowMs - 10_000L)
        val ka1 = k1.copy(
            id = "ka1",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            peakBars = 6
        )
        val laser1 = k1.copy(id = "las1", band = RadarBand.LASER, frequencyGhz = null, peakBars = 8)

        val initialGroups = AutoMuteIntelligenceEngine.buildUnifiedHeatmapGroups(
            radarEncounters = listOf(k1, k2, ka1, laser1),
            sabreAlerts = emptyList(),
            zones = emptyList()
        )
        val kGroup = initialGroups.first { it.radarBand == RadarBand.K }
        val kaGroup = initialGroups.first { it.radarBand == RadarBand.KA }
        val laserGroup = initialGroups.first { it.radarBand == RadarBand.LASER }

        assertEquals(2, kGroup.hitCount)
        assertTrue(kGroup.canAutoMute)
        assertFalse(kGroup.isProtectedKaOrLaser)

        assertTrue(kaGroup.isProtectedKaOrLaser)
        assertFalse(kaGroup.canAutoMute)
        assertNull(AutoMuteIntelligenceEngine.createZoneFromGroup(kaGroup, 250.0))

        assertTrue(laserGroup.isProtectedKaOrLaser)
        assertFalse(laserGroup.canAutoMute)
        assertNull(AutoMuteIntelligenceEngine.createZoneFromGroup(laserGroup, 250.0))

        val kZone = AutoMuteIntelligenceEngine.createZoneFromGroup(kGroup, 250.0, nowMs = fakeNowMs)
        assertNotNull(kZone)

        // After muting the K-band zone, K alerts are ignored from active heatmap groups while Ka/Laser remain active
        val afterMuteGroups = AutoMuteIntelligenceEngine.buildUnifiedHeatmapGroups(
            radarEncounters = listOf(k1, k2, ka1, laser1),
            sabreAlerts = emptyList(),
            zones = listOf(kZone!!)
        )
        assertTrue(afterMuteGroups.none { it.radarBand == RadarBand.K })
        assertTrue(afterMuteGroups.any { it.radarBand == RadarBand.KA })
        assertTrue(afterMuteGroups.any { it.radarBand == RadarBand.LASER })

        // Live suppression check: K-band at spot matches zone; Ka & Laser at exact same spot NEVER match
        val loc = Location("test").apply {
            latitude = 34.0523
            longitude = -118.2437
        }
        val liveK = UnidenAlert("lk", RadarBand.K, 24.150, 2, 8, RadarDirection.FRONT, isMuted = false)
        val liveKa = UnidenAlert("lka", RadarBand.KA, 34.700, 5, 8, RadarDirection.FRONT, isMuted = false)
        val liveLaser = UnidenAlert("llas", RadarBand.LASER, null, 8, 8, RadarDirection.FRONT, isMuted = false)

        assertNotNull(AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(liveK, loc, listOf(kZone)))
        assertNull(AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(liveKa, loc, listOf(kZone)))
        assertNull(AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(liveLaser, loc, listOf(kZone)))
    }

    @Test
    fun staticLowValueKxSuggestions_acceptAndRejectFlow_persistsInRoom() = runTest {
        val hourMs = TimeUnit.HOURS.toMillis(1)
        val staticK = listOf(
            AlertEncounter(
                id = "sk1",
                lat = 34.1000,
                lng = -118.3000,
                roadName = "Market Blvd",
                band = RadarBand.K,
                frequencyGhz = 24.152,
                peakBars = 2,
                startedAtMs = fakeNowMs - 48 * hourMs,
                endedAtMs = fakeNowMs - 48 * hourMs + 5_000L
            ),
            AlertEncounter(
                id = "sk2",
                lat = 34.1001,
                lng = -118.3001,
                roadName = "Market Blvd",
                band = RadarBand.K,
                frequencyGhz = 24.150,
                peakBars = 2,
                startedAtMs = fakeNowMs - 24 * hourMs,
                endedAtMs = fakeNowMs - 24 * hourMs + 5_000L
            ),
            AlertEncounter(
                id = "sk3",
                lat = 34.1000,
                lng = -118.3002,
                roadName = "Market Blvd",
                band = RadarBand.K,
                frequencyGhz = 24.151,
                peakBars = 1,
                startedAtMs = fakeNowMs - 2 * hourMs,
                endedAtMs = fakeNowMs - 2 * hourMs + 5_000L
            )
        )
        // High-signal K and Ka must NOT be suggested
        val strongK = listOf(
            AlertEncounter(
                id = "strong1",
                lat = 34.2000,
                lng = -118.4000,
                roadName = "Highway 101",
                band = RadarBand.K,
                frequencyGhz = 24.125,
                peakBars = 7,
                startedAtMs = fakeNowMs - 10 * hourMs,
                endedAtMs = fakeNowMs - 10 * hourMs + 4_000L
            ),
            AlertEncounter(
                id = "strong2",
                lat = 34.2001,
                lng = -118.4001,
                roadName = "Highway 101",
                band = RadarBand.K,
                frequencyGhz = 24.125,
                peakBars = 6,
                startedAtMs = fakeNowMs - 5 * hourMs,
                endedAtMs = fakeNowMs - 5 * hourMs + 4_000L
            )
        )
        val staticX = listOf(
            AlertEncounter(
                id = "sx1",
                lat = 34.3000,
                lng = -118.5000,
                roadName = "Plaza Way",
                band = RadarBand.X,
                frequencyGhz = 10.525,
                peakBars = 2,
                startedAtMs = fakeNowMs - 30 * hourMs,
                endedAtMs = fakeNowMs - 30 * hourMs + 3_000L
            ),
            AlertEncounter(
                id = "sx2",
                lat = 34.3001,
                lng = -118.5001,
                roadName = "Plaza Way",
                band = RadarBand.X,
                frequencyGhz = 10.524,
                peakBars = 1,
                startedAtMs = fakeNowMs - 3 * hourMs,
                endedAtMs = fakeNowMs - 3 * hourMs + 3_000L
            )
        )

        val allEncounters = staticK + strongK + staticX
        val suggestions = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = allEncounters,
            activeZones = emptyList(),
            rejectedSuggestions = emptyList(),
            nowMs = fakeNowMs
        )

        assertEquals(2, suggestions.size)
        val kSuggestion = suggestions.first { it.band == RadarBand.K }
        val xSuggestion = suggestions.first { it.band == RadarBand.X }
        assertEquals("Market Blvd", kSuggestion.roadName)
        assertEquals(3, kSuggestion.distinctPasses)
        assertEquals("Plaza Way", xSuggestion.roadName)

        // Reject X suggestion and persist in Room -> X suggestion disappears
        repo.rejectSuggestion(AutoMuteIntelligenceEngine.createRejectedFromSuggestion(xSuggestion, fakeNowMs))
        val rejectedNow = repo.rejectedSuggestionsFlow.first()
        val afterReject = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = allEncounters,
            activeZones = emptyList(),
            rejectedSuggestions = rejectedNow,
            nowMs = fakeNowMs
        )
        assertEquals(1, afterReject.size)
        assertEquals(RadarBand.K, afterReject.first().band)

        // Accept K suggestion and persist zone in Room -> K suggestion disappears and zone is active
        val acceptedZone = AutoMuteIntelligenceEngine.createZoneFromSuggestion(kSuggestion, fakeNowMs)
        repo.saveAutoMuteZone(acceptedZone)
        val zonesNow = repo.autoMuteZonesFlow.first()
        val afterAccept = AutoMuteIntelligenceEngine.generateStaticLowValueSuggestions(
            radarEncounters = allEncounters,
            activeZones = zonesNow,
            rejectedSuggestions = rejectedNow,
            nowMs = fakeNowMs
        )
        assertTrue("Expected zero pending suggestions after accept & reject", afterAccept.isEmpty())
    }

    @Test
    fun sabreAutoMuteZone_completelyIgnoresMatchingRoadAlerts() {
        val sabreZone = AutoMuteZoneEntity(
            id = "sabre_z1",
            source = AlertSource.SABRE.name,
            lat = 34.0522,
            lng = -118.2437,
            radiusMeters = 250.0,
            sabreType = SabreAlertType.CONSTRUCTION.name,
            roadName = "I-10 West",
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
            enabled = true
        )
        val matchingConstruction = RoadAlert(
            id = "a1",
            type = SabreAlertType.CONSTRUCTION,
            label = "Construction",
            description = "Lane closure",
            lat = 34.0525,
            lng = -118.2439,
            timestampSec = fakeNowMs / 1_000L,
            roadName = "I-10 West"
        )
        val policeSameSpot = matchingConstruction.copy(
            id = "a2",
            type = SabreAlertType.POLICE,
            label = "Police"
        )

        val remaining = AutoMuteIntelligenceEngine.filterUnmutedSabreAlerts(
            alerts = listOf(matchingConstruction, policeSameSpot),
            zones = listOf(sabreZone)
        )
        assertEquals(listOf("a2"), remaining.map { it.id })
    }
}
