package com.example

import android.location.Location
import com.example.ai.RadarAiRepository
import com.example.heatmap.AlertEncounterStore
import com.example.heatmap.AlertEncounterTracker
import com.example.heatmap.HeatmapClusterEngine
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.lockout.LockoutEngine
import com.example.overlays.MapOverlaysRepository
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.GeoLockoutRule
import com.example.state.HeatmapFilterMode
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.uniden.RadarSignalIntelligence
import com.example.voice.VoiceCommandParser
import com.example.voice.VoiceIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HeatmapLockoutAndParityTest {

    private fun makeLocation(
        lat: Double,
        lng: Double,
        bearing: Float = 0f,
        speedMph: Double = 65.0
    ): Location {
        return Location("gps").apply {
            latitude = lat
            longitude = lng
            this.bearing = bearing
            speed = (speedMph / 2.23693629).toFloat()
        }
    }

    @Test
    fun `AlertEncounterTracker aggregates burst with Instant-On and roundtrips via JSON`() {
        val tracker = AlertEncounterTracker()
        val locStart = makeLocation(34.0500, -118.2500, speedMph = 72.0)
        val locPeak = makeLocation(34.0515, -118.2500, speedMph = 70.0)
        val sabrePolice = RoadAlert(
            id = "sabre_1",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "State Trooper",
            lat = 34.0520,
            lng = -118.2500,
            timestampSec = 1_000L
        )

        val t0 = 1_000_000L
        assertNull(
            tracker.onAlertPacket(
                alert = UnidenAlert("a1", RadarBand.KA, 34.702, 1, 8, RadarDirection.FRONT, false, t0),
                location = locStart,
                speedMph = 72.0,
                speedLimitMph = 65,
                roadName = "I-5 North",
                sabreAlerts = listOf(sabrePolice),
                nowMs = t0
            )
        )
        assertNull(
            tracker.onAlertPacket(
                alert = UnidenAlert("a2", RadarBand.KA, 34.703, 7, 8, RadarDirection.FRONT, false, t0 + 800L),
                location = locPeak,
                speedMph = 70.0,
                speedLimitMph = 65,
                roadName = "I-5 North",
                sabreAlerts = listOf(sabrePolice),
                nowMs = t0 + 800L
            )
        )

        val completed = tracker.onAlertPacket(
            alert = null,
            location = locPeak,
            speedMph = 70.0,
            speedLimitMph = 65,
            roadName = "I-5 North",
            sabreAlerts = listOf(sabrePolice),
            nowMs = t0 + 2_500L
        )
        assertNotNull(completed)
        completed!!
        assertEquals(RadarBand.KA, completed.band)
        assertEquals(7, completed.peakBars)
        assertTrue(completed.isInstantOn)
        assertTrue(completed.sabreCorroborated)
        assertEquals(34.0515, completed.lat, 0.0001)
        assertTrue(completed.tags.contains(AlertClassTag.LEO_KA_STALKER_347))
        assertTrue(completed.tags.contains(AlertClassTag.INSTANT_ON_TRAP))

        val encoded = AlertEncounterStore.serializeEncounters(listOf(completed))
        val decoded = AlertEncounterStore.deserializeEncounters(encoded)
        assertEquals(1, decoded.size)
        assertEquals(completed.id, decoded.first().id)
        assertEquals(completed.tags, decoded.first().tags)
        assertEquals(completed.isInstantOn, decoded.first().isInstantOn)
    }

    @Test
    fun `HeatmapClusterEngine clusters nearby hits, filters by mode, and finds upcoming route hotspots`() {
        val e1 = AlertEncounter(
            id = "e1",
            lat = 34.0500,
            lng = -118.2500,
            roadName = "I-10 East",
            band = RadarBand.KA,
            frequencyGhz = 34.705,
            peakBars = 7,
            isInstantOn = true,
            tags = listOf(AlertClassTag.LEO_KA_STALKER_347, AlertClassTag.INSTANT_ON_TRAP),
            aiExplanation = "Recurring 34.7 GHz Stalker DSR trap at overpass."
        )
        val e2 = AlertEncounter(
            id = "e2",
            lat = 34.0508,
            lng = -118.2505,
            roadName = "I-10 East",
            band = RadarBand.KA,
            frequencyGhz = 34.704,
            peakBars = 6,
            tags = listOf(AlertClassTag.LEO_KA_STALKER_347)
        )
        val eFalse = AlertEncounter(
            id = "e3",
            lat = 34.2000,
            lng = -118.4000,
            roadName = "Sepulveda Blvd",
            band = RadarBand.K,
            frequencyGhz = 24.150,
            peakBars = 2,
            tags = listOf(AlertClassTag.BSM_FALSE_POSITIVE)
        )

        val all = listOf(e1, e2, eFalse)
        assertEquals(2, HeatmapClusterEngine.filterEncounters(all, HeatmapFilterMode.KA_LEO).size)
        assertEquals(1, HeatmapClusterEngine.filterEncounters(all, HeatmapFilterMode.FALSE_BSM).size)
        assertEquals(2, HeatmapClusterEngine.filterEncounters(all, HeatmapFilterMode.THREATS_ONLY).size)

        val clusters = HeatmapClusterEngine.buildClusters(all)
        assertEquals(2, clusters.size)
        assertEquals(2, clusters.first().encounterCount)
        assertEquals(RadarBand.KA, clusters.first().dominantBand)
        assertEquals(AlertClassTag.LEO_KA_STALKER_347, clusters.first().dominantTags.first())

        val routePoints = listOf(
            LatLngPoint(34.0400, -118.2500),
            LatLngPoint(34.0600, -118.2500)
        )
        val upcoming = HeatmapClusterEngine.findUpcomingThreatClusters(
            carLocation = LatLngPoint(34.0400, -118.2500),
            routePoints = routePoints,
            clusters = clusters,
            lookaheadMiles = 2.0
        )
        assertEquals(1, upcoming.size)
        assertEquals(clusters.first().id, upcoming.first().first.id)
    }

    @Test
    fun `RadarHeatmapTileProvider generates valid PNG tile bytes for populated tile coordinates`() {
        val provider = RadarHeatmapTileProvider()
        assertEquals(RadarHeatmapTileProvider.NO_TILE, provider.getTile(0, 0, 10))

        val lat = 34.0500
        val lng = -118.2500
        provider.updateEncounters(
            listOf(
                AlertEncounter(
                    id = "tile_1",
                    lat = lat,
                    lng = lng,
                    band = RadarBand.KA,
                    frequencyGhz = 34.70,
                    peakBars = 7
                )
            )
        )
        val zoom = 12
        val n = 1 shl zoom
        val (wx, wy) = RadarHeatmapTileProvider.latLngToWorldFraction(lat, lng)
        val tileX = (wx * n).toInt()
        val tileY = (wy * n).toInt()

        val tile = provider.getTile(tileX, tileY, zoom)
        assertNotNull(tile)
        tile!!
        assertEquals(256, tile.width)
        assertEquals(256, tile.height)
        assertTrue(tile.data.size > 50)
    }

    @Test
    fun `LockoutEngine enforces Ka Laser safety invariant, 3-pass auto-learning, and quiet ride`() {
        val candidates = mutableListOf<LockoutEngine.LockoutCandidate>()
        val now = 10_000_000L

        // Safety invariant: Ka band must never auto-learn or lock out
        assertFalse(LockoutEngine.isEligibleForAutoLockout(RadarBand.KA))
        assertFalse(LockoutEngine.isEligibleForAutoLockout(RadarBand.LASER))
        assertNull(
            LockoutEngine.recordCandidatePass(
                candidates = candidates,
                lat = 34.05,
                lng = -118.25,
                band = RadarBand.KA,
                frequencyGhz = 34.700,
                bearingDeg = 0.0,
                roadName = "I-10",
                sabreCorroborated = false,
                existingRules = emptyList(),
                nowMs = now
            )
        )

        // K-band door opener should learn only after 3 spaced passes (>2 minutes apart)
        assertNull(
            LockoutEngine.recordCandidatePass(
                candidates, 34.0500, -118.2500, RadarBand.K, 24.150, 90.0, "Main St", false, emptyList(), nowMs = now
            )
        )
        assertNull(
            LockoutEngine.recordCandidatePass(
                candidates, 34.0501, -118.2501, RadarBand.K, 24.151, 90.0, "Main St", false, emptyList(), nowMs = now + 180_000L
            )
        )
        val learnedRule = LockoutEngine.recordCandidatePass(
            candidates, 34.0502, -118.2500, RadarBand.K, 24.149, 90.0, "Main St", false, emptyList(), nowMs = now + 360_000L
        )
        assertNotNull(learnedRule)
        assertTrue(learnedRule!!.isAutoLearned)
        assertEquals(3, learnedRule.passCount)

        val settings = RadarHudSettings(
            autoLockoutsEnabled = true,
            lowSpeedQuietMph = 25,
            quietBelowSpeedLimit = true
        )
        val carLoc = makeLocation(34.0501, -118.2500, bearing = 90f, speedMph = 45.0)
        val kAlert = UnidenAlert("k1", RadarBand.K, 24.150, 4, 8, RadarDirection.FRONT, false)
        val kaAlert = UnidenAlert("ka1", RadarBand.KA, 34.700, 3, 8, RadarDirection.FRONT, false)

        // Matching lockout mutes K alert
        val lockDecision = LockoutEngine.evaluateSuppression(
            alert = kAlert,
            location = carLoc,
            speedMph = 45.0,
            speedLimitMph = 45,
            settings = settings,
            lockouts = listOf(learnedRule)
        )
        assertTrue(lockDecision.shouldMuteAudio)

        // Ka alert is never suppressed even below speed limit or in lockout zone
        val kaDecision = LockoutEngine.evaluateSuppression(
            alert = kaAlert,
            location = carLoc,
            speedMph = 15.0,
            speedLimitMph = 45,
            settings = settings,
            lockouts = listOf(learnedRule)
        )
        assertFalse(kaDecision.shouldMuteAudio)

        // Low-speed quiet suppresses K alert below 25 mph without lockout rule
        val lowSpeedDecision = LockoutEngine.evaluateSuppression(
            alert = kAlert,
            location = makeLocation(35.0, -119.0, speedMph = 18.0),
            speedMph = 18.0,
            speedLimitMph = 45,
            settings = settings,
            lockouts = emptyList()
        )
        assertTrue(lowSpeedDecision.shouldMuteAudio)
    }

    @Test
    fun `RadarSignalIntelligence identifies Ka gun families and counts distinct active bogeys`() {
        assertEquals("MPH Bee III", RadarSignalIntelligence.identifyGunFamilyHint(RadarBand.KA, 33.802))
        assertEquals("Stalker DSR", RadarSignalIntelligence.identifyGunFamilyHint(RadarBand.KA, 34.705))
        assertEquals("Kustom Eagle", RadarSignalIntelligence.identifyGunFamilyHint(RadarBand.KA, 35.501))
        assertTrue(RadarSignalIntelligence.isInstantOnJump(previousBars = 0, newBars = 6, elapsedMs = 400L))

        val now = 5_000_000L
        val alerts = listOf(
            UnidenAlert("1", RadarBand.KA, 34.70, 5, 8, RadarDirection.FRONT, false, now - 1_000L),
            UnidenAlert("2", RadarBand.KA, 34.702, 6, 8, RadarDirection.FRONT, false, now - 500L),
            UnidenAlert("3", RadarBand.K, 24.15, 2, 8, RadarDirection.SIDE, false, now - 800L),
            UnidenAlert("old", RadarBand.KA, 33.80, 4, 8, RadarDirection.REAR, false, now - 12_000L)
        )
        assertEquals(2, RadarSignalIntelligence.countActiveBogeys(alerts, nowMs = now, windowMs = 6_000L))
    }

    @Test
    fun `VoiceCommandParser maps crowd feedback and lockout intents cleanly`() {
        assertEquals(VoiceIntent.LockoutAlert, VoiceCommandParser.parse("Lock out alert"))
        assertEquals(VoiceIntent.ConfirmAlert, VoiceCommandParser.parse("Police still there"))
        assertEquals(VoiceIntent.DismissAlert, VoiceCommandParser.parse("Not there anymore"))
        assertEquals(VoiceIntent.ReportPoliceTrap, VoiceCommandParser.parse("Report police trap"))
    }

    @Test
    fun `MapOverlaysRepository parses OpenSky ADS-B states and flags low-altitude orbits`() {
        val sampleJson = """
            {
              "time": 1700000000,
              "states": [
                ["a1b2c3", "N123CHP ", "United States", 1, 1, -118.25, 34.05, 800.0, false, 40.0, 180.0],
                ["d4e5f6", "UAL412  ", "United States", 1, 1, -118.28, 34.08, 9500.0, false, 230.0, 90.0],
                ["g7h8i9", "GND001  ", "United States", 1, 1, -118.30, 34.01, 50.0, true, 5.0, 0.0]
              ]
            }
        """.trimIndent()

        val targets = MapOverlaysRepository.parseOpenSkyStates(sampleJson)
        assertEquals(2, targets.size)
        assertEquals("N123CHP", targets[0].callsign)
        assertTrue(targets[0].isLikelyLawEnforcementOrbit)
        assertEquals("UAL412", targets[1].callsign)
        assertFalse(targets[1].isLikelyLawEnforcementOrbit)
    }

    @Test
    fun `RadarAiRepository parses structured Gemini heat map encounter classification JSON`() {
        val rawJson = """
            {
              "classifications": [
                {
                  "encounterId": "enc_42",
                  "tags": ["LEO_KA_STALKER_347", "INSTANT_ON_TRAP"],
                  "confidence": 0.93,
                  "explanation": "Sudden 7-bar 34.7 GHz Ka spike corroborated by SABRE police alert."
                }
              ]
            }
        """.trimIndent()

        val parsed = RadarAiRepository.parseEncounterTagsJson(rawJson)
        assertEquals(1, parsed.size)
        assertEquals("enc_42", parsed.first().encounterId)
        assertEquals(
            listOf(AlertClassTag.LEO_KA_STALKER_347, AlertClassTag.INSTANT_ON_TRAP),
            parsed.first().tags
        )
        assertEquals(0.93, parsed.first().confidence, 0.001)
    }

    @Test
    fun `AlertEncounterTracker forceFlush emits active encounter on shutdown without idle wait`() {
        val tracker = AlertEncounterTracker()
        assertNull(tracker.forceFlush())

        val loc = makeLocation(34.0550, -118.2400, speedMph = 60.0)
        assertNull(
            tracker.onAlertPacket(
                alert = UnidenAlert("flush_1", RadarBand.KA, 35.500, 4, 8, RadarDirection.FRONT, false, 100_000L),
                location = loc,
                speedMph = 60.0,
                speedLimitMph = 55,
                roadName = "US-101",
                sabreAlerts = emptyList(),
                nowMs = 100_000L
            )
        )

        val flushed = tracker.forceFlush()
        assertNotNull(flushed)
        assertEquals(RadarBand.KA, flushed!!.band)
        assertEquals("US-101", flushed.roadName)
        assertNull(tracker.forceFlush())
    }

    @Test
    fun `RadarHeatmapTileProvider returns NO_TILE for tiles outside populated point radius`() {
        val provider = RadarHeatmapTileProvider()
        provider.updateEncounters(
            listOf(
                AlertEncounter(
                    id = "away_1",
                    lat = 34.0500,
                    lng = -118.2500,
                    band = RadarBand.KA,
                    frequencyGhz = 34.70,
                    peakBars = 6
                )
            )
        )
        // Coordinate (0, 0) at zoom 12 is far in the North Atlantic, zero overlap
        assertEquals(RadarHeatmapTileProvider.NO_TILE, provider.getTile(0, 0, 12))
    }

    @Test
    fun `RadarHeatmapTileProvider scales density for frequent trap clusters and skips redundant updates`() {
        val provider = RadarHeatmapTileProvider()
        val lat = 34.0500
        val lng = -118.2500
        val singleK = listOf(
            AlertEncounter(
                id = "k_1",
                lat = lat,
                lng = lng,
                band = RadarBand.K,
                peakBars = 2,
                tags = listOf(AlertClassTag.BSM_FALSE_POSITIVE)
            )
        )
        assertTrue(provider.updateEncounters(singleK))
        assertFalse(provider.updateEncounters(singleK))

        val stackedTraps = (1..5).map { idx ->
            AlertEncounter(
                id = "trap_$idx",
                lat = lat + idx * 0.00005,
                lng = lng,
                band = RadarBand.KA,
                frequencyGhz = 34.705,
                peakBars = 7,
                isInstantOn = true,
                sabreCorroborated = true
            )
        }
        assertTrue(provider.updateEncounters(stackedTraps))

        // Density curve differentiates single mild K hit from 5-hit Ka trap zone
        assertTrue(RadarHeatmapTileProvider.normalizeDensity(0.35f) < 0.45f)
        assertTrue(RadarHeatmapTileProvider.normalizeDensity(4.5f) > 0.90f)

        val zoom = 14
        val n = 1 shl zoom
        val (wx, wy) = RadarHeatmapTileProvider.latLngToWorldFraction(lat, lng)
        val tile = provider.getTile((wx * n).toInt(), (wy * n).toInt(), zoom)
        assertNotNull(tile)
        val bytes = tile!!.data
        assertTrue(bytes.size > 8)
        // PNG magic header check
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals(0x50.toByte(), bytes[1])
        assertEquals(0x4E.toByte(), bytes[2])
        assertEquals(0x47.toByte(), bytes[3])
    }

    @Test
    fun `RadarHeatmapTileProvider handles concurrent tile requests, antimeridian wrap, and invalid coordinates safely`() {
        val encounters = buildList {
            add(
                AlertEncounter(
                    id = "nan_guard",
                    lat = Double.NaN,
                    lng = -118.25,
                    band = RadarBand.KA
                )
            )
            repeat(400) { idx ->
                add(
                    AlertEncounter(
                        id = "enc_$idx",
                        lat = 33.8 + (idx % 20) * 0.025,
                        lng = -118.5 + (idx / 20) * 0.025,
                        band = if (idx % 3 == 0) RadarBand.KA else RadarBand.K,
                        frequencyGhz = if (idx % 3 == 0) 34.702 else 24.150,
                        peakBars = 3 + (idx % 6),
                        roadName = "Corridor ${idx % 10}"
                    )
                )
            }
        }

        val provider = RadarHeatmapTileProvider(encounters)
        assertEquals(RadarHeatmapTileProvider.NO_TILE, provider.getTile(0, 0, 2))
        assertEquals(RadarHeatmapTileProvider.NO_TILE, provider.getTile(0, 0, 21))
        assertEquals(RadarHeatmapTileProvider.NO_TILE, provider.getTile(0, -1, 10))

        // Antimeridian wrap check for x coordinate (-1 wraps to n-1)
        val wrappedCheck = provider.getTile(-1, 512, 10)
        assertEquals(RadarHeatmapTileProvider.NO_TILE, wrappedCheck)

        // Multi-threaded concurrent stress across 8 threads
        val zoom = 12
        val n = 1 shl zoom
        val (wx, wy) = RadarHeatmapTileProvider.latLngToWorldFraction(34.0, -118.25)
        val baseX = (wx * n).toInt()
        val baseY = (wy * n).toInt()

        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val renderedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val threads = (0 until 8).map { tIdx ->
            Thread {
                try {
                    for (step in 0 until 10) {
                        val tx = baseX + (tIdx % 3) - 1
                        val ty = baseY + (step % 3) - 1
                        val tile = provider.getTile(tx, ty, zoom)
                        if (tile != null) {
                            val data = tile.data
                            if (data[0] != 0x89.toByte() || data[1] != 0x50.toByte()) {
                                throw AssertionError("Invalid PNG header from thread $tIdx")
                            }
                            renderedCount.incrementAndGet()
                        }
                        // Verify dirty-buffer reset leaves remote tiles clean as NO_TILE
                        val remote = provider.getTile(0, 0, zoom)
                        if (remote !== RadarHeatmapTileProvider.NO_TILE) {
                            throw AssertionError("Expected NO_TILE for remote tile on thread $tIdx")
                        }
                    }
                } catch (t: Throwable) {
                    errors.add(t)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertTrue("Unexpected worker errors: $errors", errors.isEmpty())
        assertTrue(renderedCount.get() > 0)

        // Verify 400-point clustering executes accurately with bounding-degree prefilter
        val clusters = HeatmapClusterEngine.buildClusters(encounters.drop(1))
        assertTrue(clusters.isNotEmpty())
        assertEquals(400, clusters.sumOf { it.encounterCount })
    }

    @Test
    fun `RadarHeatmapTileProvider bleeds 2_0x padded kernel across tile boundaries and balances zoom curve`() {
        assertEquals(22, RadarHeatmapTileProvider.resolveKernelRadiusPx(13))
        assertEquals(24, RadarHeatmapTileProvider.resolveKernelRadiusPx(14))
        assertEquals(26, RadarHeatmapTileProvider.resolveKernelRadiusPx(15))
        assertEquals(34, RadarHeatmapTileProvider.resolveKernelRadiusPx(17))
        assertEquals(38, RadarHeatmapTileProvider.resolveKernelRadiusPx(18))
        assertTrue(RadarHeatmapTileProvider.resolveKernelRadiusPx(0) > 0)
        assertTrue(RadarHeatmapTileProvider.resolveKernelRadiusPx(22) > 0)

        val zoom = 14
        val n = 1 shl zoom
        val tileSize = 256.0
        val targetTx = 2810
        val targetTy = 6540
        // Position encounter 8px west of targetTx's strict left edge (strictly inside neighbor tile targetTx - 1,
        // well within the 2.0x max kernel margin radius).
        val wxOutsideLeft = (targetTx * tileSize - 8.0) / (n * tileSize)
        val wyMid = (targetTy * tileSize + 128.0) / (n * tileSize)
        val lngOutsideLeft = (wxOutsideLeft - 0.5) * 360.0
        val latRad = kotlin.math.atan(kotlin.math.sinh(kotlin.math.PI * (1.0 - 2.0 * wyMid)))
        val latMid = Math.toDegrees(latRad)

        val provider = RadarHeatmapTileProvider(
            listOf(
                AlertEncounter(
                    id = "boundary_bleed_1",
                    lat = latMid,
                    lng = lngOutsideLeft,
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    peakBars = 7
                )
            )
        )

        val edgeTileBitmap = provider.getTileBitmap(targetTx, targetTy, zoom)
        assertNotNull("Encounter within 2.0x neighbor margin must bleed into adjacent tile", edgeTileBitmap)
        edgeTileBitmap!!
        var maxEdgeAlpha = 0
        for (px in 0 until 24) {
            val a = android.graphics.Color.alpha(edgeTileBitmap.getPixel(px, 128))
            if (a > maxEdgeAlpha) maxEdgeAlpha = a
        }
        assertTrue("Expected non-zero bleed alpha near adjacent tile edge, got $maxEdgeAlpha", maxEdgeAlpha > 0)
        edgeTileBitmap.recycle()
    }

    @Test
    fun `AlertEncounterTracker holds unclosed alert out of heatmap until close and updateEncounters bumps cache generation`() {
        val tracker = AlertEncounterTracker()
        val provider = RadarHeatmapTileProvider()
        val overlay = com.example.heatmap.HeatmapOsmdroidOverlay(provider)
        val initialGen = provider.cacheGeneration

        val locStart = makeLocation(40.7810, -73.9770, speedMph = 24.0)
        val locPeak = makeLocation(40.7821, -73.9766, speedMph = 24.0)
        val locTail = makeLocation(40.7830, -73.9755, speedMph = 24.0)
        val t0 = 2_000_000L

        assertNull(
            tracker.onAlertPacket(
                alert = UnidenAlert("live_1", RadarBand.KA, 34.712, 3, 8, RadarDirection.FRONT, false, t0),
                location = locStart,
                speedMph = 24.0,
                speedLimitMph = 25,
                roadName = "W 79th St Transverse",
                sabreAlerts = emptyList(),
                nowMs = t0
            )
        )
        assertNull(
            tracker.onAlertPacket(
                alert = UnidenAlert("live_2", RadarBand.KA, 34.712, 8, 8, RadarDirection.FRONT, false, t0 + 1_000L),
                location = locPeak,
                speedMph = 24.0,
                speedLimitMph = 25,
                roadName = "W 79th St Transverse",
                sabreAlerts = emptyList(),
                nowMs = t0 + 1_000L
            )
        )
        assertNull(
            tracker.onAlertPacket(
                alert = UnidenAlert("live_3", RadarBand.KA, 34.712, 4, 8, RadarDirection.REAR, false, t0 + 2_000L),
                location = locTail,
                speedMph = 24.0,
                speedLimitMph = 25,
                roadName = "W 79th St Transverse",
                sabreAlerts = emptyList(),
                nowMs = t0 + 2_000L
            )
        )

        // While active, alert must stay out of committed heatmap dataset
        assertTrue(tracker.hasActiveSession())
        assertFalse(provider.hasData())
        assertEquals(0, provider.pointCount)
        assertEquals(initialGen, provider.cacheGeneration)

        // Close session -> emits encounter pinned at peak-signal GPS coordinate
        val closed = tracker.onAlertPacket(
            alert = null,
            location = locTail,
            speedMph = 24.0,
            speedLimitMph = 25,
            roadName = "W 79th St Transverse",
            sabreAlerts = emptyList(),
            nowMs = t0 + 3_600L
        )
        assertNotNull(closed)
        closed!!
        assertFalse(tracker.hasActiveSession())
        assertEquals(40.7821, closed.lat, 0.0001)
        assertEquals(-73.9766, closed.lng, 0.0001)

        assertTrue(provider.updateEncounters(listOf(closed)))
        assertEquals(1, provider.pointCount)
        assertTrue(provider.cacheGeneration > initialGen)
        assertTrue(
            "Overlay must detect cacheGeneration bump and flush visible + neighboring tiles",
            overlay.syncProviderGenerationIfChanged(null)
        )
        assertFalse(overlay.syncProviderGenerationIfChanged(null))
    }
}


