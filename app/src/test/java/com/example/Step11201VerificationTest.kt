package com.example

import com.example.db.AlertDatabaseRepository
import com.example.db.LearnedRoadControlEntity
import com.example.db.ManualRoadControlAction
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.phone.HEATMAP_PAN_SETTLE_DEBOUNCE_MS
import com.example.phone.HeatmapViewModelDelegate
import com.example.phone.SOLAR_TICKER_INTERVAL_MS
import com.example.phone.isDrawableBitmapUsable
import com.example.phone.quantizeSolarCoordinates
import com.example.service.ExternalRoadControlNode
import com.example.service.OsmRefreshThrottleSnapshot
import com.example.service.OverpassRoadControlProvider
import com.example.service.RoadControlLearningEngine
import com.example.state.CachedOsmRoadControl
import com.example.state.HeatmapRoadControlPin
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RoadControlCacheSyncState
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.buildRoadControlSyncStateFromResult
import com.example.state.shouldRunWeeklyRoadControlRefresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.cos

/**
 * Lean pure-JVM verification suite for Phase 11.20.1 (10 tests, zero Robolectric, zero org.json).
 */
class Step11201VerificationTest {

    private fun offsetLatNorthMeters(lat: Double, meters: Double): Double =
        lat + (meters / 111_194.9266)

    private fun offsetLonEastMeters(lat: Double, lon: Double, meters: Double): Double =
        lon + (meters / (111_194.9266 * cos(Math.toRadians(lat))))

    @Test
    fun overpassRetryDelayErrorRemarkAndEmptyElementsFailClosed() {
        assertEquals(5, OverpassRoadControlProvider.MAX_FETCH_ATTEMPTS)
        assertEquals(0L, OverpassRoadControlProvider.computeRoadControlRetryDelayMs(0, 500L))
        assertEquals(1_700L, OverpassRoadControlProvider.computeRoadControlRetryDelayMs(1, 200L))
        assertEquals(3_500L, OverpassRoadControlProvider.computeRoadControlRetryDelayMs(2, 2_000L))
        assertEquals(6_000L, OverpassRoadControlProvider.computeRoadControlRetryDelayMs(3, -50L))
        assertEquals(10_000L, OverpassRoadControlProvider.computeRoadControlRetryDelayMs(4, 0L))
        assertEquals(10_500L, OverpassRoadControlProvider.computeRoadControlRetryDelayMs(9, 500L))

        assertNotNull(OverpassRoadControlProvider.inspectOverpassPayloadForErrors(""))
        assertNotNull(OverpassRoadControlProvider.inspectOverpassPayloadForErrors("{bad"))
        assertNotNull(OverpassRoadControlProvider.inspectOverpassPayloadForErrors("""{"version":0.6}"""))
        assertNotNull(OverpassRoadControlProvider.inspectOverpassPayloadForErrors("""{"elements":[]}"""))

        val remarkWithPartialJson = """
            {
              "remark": "runtime error: Query timed out in \"query\" at line 1.",
              "elements": [
                {"type":"node","id":1,"lat":40.75,"lon":-73.98,"tags":{"highway":"traffic_signals"}}
              ]
            }
        """.trimIndent()
        assertNotNull(OverpassRoadControlProvider.inspectOverpassPayloadForErrors(remarkWithPartialJson))
        val parsedRemarkErr = OverpassRoadControlProvider.parseAndValidateOverpassResponse(remarkWithPartialJson)
        assertFalse(parsedRemarkErr.isValid)
        assertNotNull(parsedRemarkErr.errorRemark)
        assertTrue(parsedRemarkErr.nodes.isEmpty())

        val emptyResp = OverpassRoadControlProvider.parseAndValidateOverpassResponse("""{"elements":[]}""")
        assertFalse(emptyResp.isValid)

        val nonControlOnly = """
            {
              "elements": [
                {"type":"node","id":10,"lat":40.75,"lon":-73.98,"tags":{"highway":"bus_stop"}}
              ]
            }
        """.trimIndent()
        assertFalse(OverpassRoadControlProvider.parseAndValidateOverpassResponse(nonControlOnly).isValid)

        val validJson = """
            {
              "remark": "OSM data",
              "elements": [
                {"type":"node","id":101,"lat":40.7500,"lon":-73.9800,"tags":{"highway":"traffic_signals","name":"Main"}},
                {"type":"node","id":102,"lat":40.7510,"lon":-73.9800,"tags":{"highway":"stop"}}
              ]
            }
        """.trimIndent()
        assertNull(OverpassRoadControlProvider.inspectOverpassPayloadForErrors(validJson))
        val validParsed = OverpassRoadControlProvider.parseAndValidateOverpassResponse(validJson)
        assertTrue(validParsed.isValid)
        assertEquals(2, validParsed.nodes.size)
        assertEquals("osm_rc_101", validParsed.nodes[0].id)
        assertEquals(RoadControlType.TRAFFIC_LIGHT, validParsed.nodes[0].controlType)
        assertEquals("osm_rc_102", validParsed.nodes[1].id)
        assertEquals(RoadControlType.STOP_SIGN, validParsed.nodes[1].controlType)
    }

    @Test
    fun spatialGridDedupePreservesMinIndexAndScalesByCosLat() {
        val highLat = 60.0
        val baseLon = -122.0

        val n0 = ExternalRoadControlNode(
            id = "n0",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = highLat,
            longitude = baseLon,
            roadName = ""
        )
        // 6.0 m east at 60 deg N -> within 8.0 m tolerance; must collapse into n0 and upgrade blank name
        val n1DupEast = ExternalRoadControlNode(
            id = "n1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = highLat,
            longitude = offsetLonEastMeters(highLat, baseLon, 6.0),
            roadName = "Alaskan Way"
        )
        // 10.5 m east at 60 deg N -> outside 8.0 m tolerance (even though small in raw degrees at high lat)
        val n2DistinctEast = ExternalRoadControlNode(
            id = "n2",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = highLat,
            longitude = offsetLonEastMeters(highLat, baseLon, 10.5),
            roadName = "First Ave"
        )
        // Different controlType at exact same coords must be retained
        val n3StopSameSpot = ExternalRoadControlNode(
            id = "n3",
            controlType = RoadControlType.STOP_SIGN,
            latitude = highLat,
            longitude = baseLon,
            roadName = "Cross St"
        )

        val deduped = OverpassRoadControlProvider.dedupeExternalRoadControlNodes(
            nodes = listOf(n0, n1DupEast, n2DistinctEast, n3StopSameSpot),
            toleranceMeters = 8.0
        )
        assertEquals(listOf("n0", "n2", "n3"), deduped.map { it.id })
        assertEquals(baseLon, deduped[0].longitude, 0.0)
        assertEquals("Alaskan Way", deduped[0].roadName)

        // Min-index tie-breaking when a candidate is within tolerance of both index 0 and index 1
        val tieA = ExternalRoadControlNode("tie_0", RoadControlType.STOP_SIGN, 40.7500, -73.9800, "")
        val tieB = ExternalRoadControlNode("tie_1", RoadControlType.STOP_SIGN, 40.7500, offsetLonEastMeters(40.7500, -73.9800, 9.0), "B")
        val tieMid = ExternalRoadControlNode("tie_2", RoadControlType.STOP_SIGN, 40.7500, offsetLonEastMeters(40.7500, -73.9800, 4.5), "MinWinner")
        val tieResult = OverpassRoadControlProvider.dedupeExternalRoadControlNodes(listOf(tieA, tieB, tieMid), toleranceMeters = 8.0)
        assertEquals(listOf("tie_0", "tie_1"), tieResult.map { it.id })
        assertEquals("MinWinner", tieResult[0].roadName)
        assertEquals("B", tieResult[1].roadName)
    }

    @Test
    fun atomicDiskCacheRoundTripCorruptRecoveryAndClear() {
        assertEquals("osm_road_controls_cache.json", RoadControlLearningEngine.OSM_ROAD_CONTROLS_CACHE_FILENAME)
        val tempDir = Files.createTempDirectory("step11201_cache_").toFile()
        try {
            val cacheFile = File(tempDir, RoadControlLearningEngine.OSM_ROAD_CONTROLS_CACHE_FILENAME)
            val tmpFile = File(tempDir, "${cacheFile.name}.tmp")
            val nodes = listOf(
                ExternalRoadControlNode(
                    id = "osm_rc_1",
                    controlType = RoadControlType.TRAFFIC_LIGHT,
                    latitude = 40.751234,
                    longitude = -73.981234,
                    roadName = "5th \"Main\" / St",
                    providerId = "osm_overpass",
                    sourceTag = "highway=traffic_signals"
                ),
                ExternalRoadControlNode(
                    id = "osm_rc_2",
                    controlType = RoadControlType.STOP_SIGN,
                    latitude = 40.752345,
                    longitude = -73.982345,
                    roadName = "Oak Ave",
                    providerId = "osm_overpass",
                    sourceTag = "highway=stop"
                ),
                ExternalRoadControlNode(
                    id = "bad_nan",
                    controlType = RoadControlType.STOP_SIGN,
                    latitude = Double.NaN,
                    longitude = -73.98
                )
            )
            assertTrue(RoadControlLearningEngine.savePersistedExternalNodes(cacheFile, nodes))
            assertTrue(cacheFile.exists())
            assertFalse(tmpFile.exists())

            val loaded = RoadControlLearningEngine.loadPersistedExternalNodes(cacheFile)
            assertEquals(2, loaded.size)
            assertEquals(nodes[0], loaded[0])
            assertEquals(nodes[1], loaded[1])

            // Corrupt cache recovers cleanly without throwing
            cacheFile.writeText("{corrupt json", Charsets.UTF_8)
            assertTrue(RoadControlLearningEngine.loadPersistedExternalNodes(cacheFile).isEmpty())

            // Clear removes both cache file and stray .tmp sibling
            tmpFile.writeText("partial", Charsets.UTF_8)
            assertTrue(RoadControlLearningEngine.clearPersistedExternalNodes(cacheFile))
            assertFalse(cacheFile.exists())
            assertFalse(tmpFile.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mergeExternalNodesFailClosedAddOnlyAndReplaceModes() {
        val baseLat = 40.7500
        val baseLon = -73.9800
        val existingA = ExternalRoadControlNode("a", RoadControlType.TRAFFIC_LIGHT, baseLat, baseLon, "")
        val existingB = ExternalRoadControlNode("b", RoadControlType.STOP_SIGN, offsetLatNorthMeters(baseLat, 100.0), baseLon, "Old Stop")
        val existing = listOf(existingA, existingB)

        // Fail-closed: empty incoming never wipes existing in either mode
        assertEquals(existing, RoadControlLearningEngine.mergeExternalRoadControlNodes(existing, emptyList(), replaceExisting = false))
        assertEquals(existing, RoadControlLearningEngine.mergeExternalRoadControlNodes(existing, emptyList(), replaceExisting = true))

        val incomingANameUpgrade = ExternalRoadControlNode("a", RoadControlType.TRAFFIC_LIGHT, offsetLatNorthMeters(baseLat, 2.0), baseLon, "Main & 1st")
        val incomingC = ExternalRoadControlNode("c", RoadControlType.TRAFFIC_LIGHT, offsetLatNorthMeters(baseLat, 250.0), baseLon, "New Light")

        val addOnly = RoadControlLearningEngine.mergeExternalRoadControlNodes(
            existing = existing,
            incoming = listOf(incomingANameUpgrade, incomingC),
            replaceExisting = false
        )
        assertEquals(listOf("a", "b", "c"), addOnly.map { it.id })
        assertEquals(baseLat, addOnly[0].latitude, 0.0)
        assertEquals("Main & 1st", addOnly[0].roadName)

        val replaced = RoadControlLearningEngine.mergeExternalRoadControlNodes(
            existing = existing,
            incoming = listOf(incomingC),
            replaceExisting = true
        )
        assertEquals(listOf("c"), replaced.map { it.id })
    }

    @Test
    fun lookaheadWindowPreFilterAndThrottleFailureBackoffAndRadiusUpgrade() {
        val centerLat = 40.7500
        val centerLon = -73.9800
        val center = LatLngPoint(centerLat, centerLon)
        val nearNode = ExternalRoadControlNode("near", RoadControlType.STOP_SIGN, offsetLatNorthMeters(centerLat, 500.0), centerLon)
        val farNode = ExternalRoadControlNode("far", RoadControlType.TRAFFIC_LIGHT, offsetLatNorthMeters(centerLat, 2_000.0), centerLon)
        val nanNode = ExternalRoadControlNode("nan", RoadControlType.STOP_SIGN, Double.NaN, centerLon)

        val filtered = RoadControlLearningEngine.filterExternalNodesWithinBoundingWindow(
            externalNodes = listOf(nearNode, farNode, nanNode),
            centerLat = centerLat,
            centerLon = centerLon
        )
        assertEquals(listOf("near"), filtered.map { it.id })

        val t0 = 1_700_000_000_000L
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = center,
                sanitizedRadiusMi = 15,
                nowMs = t0,
                lastSuccess = null,
                lastFailureAtMs = 0L
            )
        )
        // 30 s failure backoff blocks immediate retry
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = center,
                sanitizedRadiusMi = 25,
                nowMs = t0 + 10_000L,
                lastSuccess = null,
                lastFailureAtMs = t0
            )
        )
        // After 30 s backoff expires, retry is allowed
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = center,
                sanitizedRadiusMi = 15,
                nowMs = t0 + RoadControlLearningEngine.OSM_REFRESH_FAILURE_BACKOFF_MS,
                lastSuccess = null,
                lastFailureAtMs = t0
            )
        )

        val snapshot = OsmRefreshThrottleSnapshot(anchor = center, refreshedAtMs = t0, radiusMi = 15)
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = LatLngPoint(offsetLatNorthMeters(centerLat, 500.0), centerLon),
                sanitizedRadiusMi = 15,
                nowMs = t0 + 60_000L,
                lastSuccess = snapshot,
                lastFailureAtMs = 0L
            )
        )
        // Radius upgrade 15 -> 25 triggers refresh immediately
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = center,
                sanitizedRadiusMi = 25,
                nowMs = t0 + 60_000L,
                lastSuccess = snapshot,
                lastFailureAtMs = 0L
            )
        )
        // TTL elapsed triggers refresh
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = center,
                sanitizedRadiusMi = 15,
                nowMs = t0 + RoadControlLearningEngine.OSM_REFRESH_TTL_MS,
                lastSuccess = snapshot,
                lastFailureAtMs = 0L
            )
        )
        // Displacement >= 4,000 m triggers refresh
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = LatLngPoint(offsetLatNorthMeters(centerLat, 4_100.0), centerLon),
                sanitizedRadiusMi = 15,
                nowMs = t0 + 60_000L,
                lastSuccess = snapshot,
                lastFailureAtMs = 0L
            )
        )
    }

    @Test
    fun weeklyRefreshCooldownEmptyCacheBypassAndSyncStateBuilder() {
        assertEquals(1_200_000L, RoadControlCacheSyncState.DEFAULT_WEEKLY_RETRY_COOLDOWN_MS)
        val t0 = 1_700_000_000_000L
        val cooldown = RoadControlCacheSyncState.DEFAULT_WEEKLY_RETRY_COOLDOWN_MS

        // Recent attempt cooldown blocks retry even if cache is empty
        assertFalse(
            shouldRunWeeklyRoadControlRefresh(
                lastSyncEpochMs = t0,
                nowMs = t0 + cooldown - 1L,
                weeklyWifiEnabled = true,
                isWifiConnected = true,
                showRoadControlsEnabled = true,
                cachedNodeCount = 0,
                lastAttemptEpochMs = t0
            )
        )
        // Once cooldown expires, empty cache bypasses the 7-day interval
        assertTrue(
            shouldRunWeeklyRoadControlRefresh(
                lastSyncEpochMs = t0,
                nowMs = t0 + cooldown,
                weeklyWifiEnabled = true,
                isWifiConnected = true,
                showRoadControlsEnabled = true,
                cachedNodeCount = 0,
                lastAttemptEpochMs = t0
            )
        )

        val nodes = listOf(
            ExternalRoadControlNode("l1", RoadControlType.TRAFFIC_LIGHT, 40.75, -73.98),
            ExternalRoadControlNode("l2", RoadControlType.TRAFFIC_LIGHT, 40.76, -73.98),
            ExternalRoadControlNode("s1", RoadControlType.STOP_SIGN, 40.77, -73.98)
        )
        val successState = buildRoadControlSyncStateFromResult(
            previous = RoadControlCacheSyncState(isSyncing = true, lastError = "old error"),
            success = true,
            providerName = "Private.Coffee",
            errorMessage = null,
            effectiveNodes = nodes,
            nowMs = t0 + 100L
        )
        assertFalse(successState.isSyncing)
        assertEquals(2, successState.cachedTrafficLightCount)
        assertEquals(1, successState.cachedStopSignCount)
        assertEquals(t0 + 100L, successState.lastSyncEpochMs)
        assertEquals("Private.Coffee", successState.lastProviderName)
        assertNull(successState.lastError)

        // Failure / empty result preserves prior counts & lastSyncEpochMs and redacts error text
        val failState = buildRoadControlSyncStateFromResult(
            previous = successState.copy(isSyncing = true),
            success = false,
            providerName = "Overpass",
            errorMessage = "token=SECRET123 failed",
            effectiveNodes = emptyList(),
            nowMs = t0 + 500L,
            redactSecrets = { it.replace("SECRET123", "[REDACTED]") }
        )
        assertFalse(failState.isSyncing)
        assertEquals(2, failState.cachedTrafficLightCount)
        assertEquals(1, failState.cachedStopSignCount)
        assertEquals(t0 + 100L, failState.lastSyncEpochMs)
        assertEquals("token=[REDACTED] failed", failState.lastError)
    }

    @Test
    fun heatmapNearestFirstCapAndFullCacheResolverAcrossTombstones() {
        assertEquals(250, HeatmapViewModelDelegate.MAX_DISPLAY_OSM_ROAD_CONTROL_PINS)
        assertEquals(750L, HEATMAP_PAN_SETTLE_DEBOUNCE_MS)
        assertFalse(isDrawableBitmapUsable(null))

        val anchorLat = 40.7500
        val anchorLon = -73.9800
        val anchor = LatLngPoint(anchorLat, anchorLon)
        val osmNodes = (0 until 300).map { i ->
            CachedOsmRoadControl(
                id = "osm_$i",
                controlType = if (i % 2 == 0) RoadControlType.TRAFFIC_LIGHT else RoadControlType.STOP_SIGN,
                latitude = offsetLatNorthMeters(anchorLat, i * 35.0),
                longitude = anchorLon,
                roadName = "St $i"
            )
        }.reversed()

        val capped = HeatmapViewModelDelegate.capOsmRoadControlsNearestFirst(
            osmNodes = osmNodes,
            anchor = anchor
        )
        assertEquals(250, capped.size)
        assertEquals("osm_0", capped.first().id)
        assertEquals("osm_249", capped.last().id)

        // Full-cache resolver still finds unrendered node #280 within 25 m
        val farUnrendered = osmNodes.first { it.id == "osm_280" }
        val resolvedFar = HeatmapViewModelDelegate.findActiveRoadControlAcrossFullCache(
            localOverrides = emptyList(),
            osmNodes = osmNodes,
            tombstones = emptyList(),
            lat = farUnrendered.latitude,
            lon = farUnrendered.longitude
        )
        assertNotNull(resolvedFar)
        assertEquals("osm_280", resolvedFar!!.id)

        // Tombstone within 25 m suppresses OSM node in full-cache resolver
        val tomb = LearnedRoadControlEntity(
            id = "tomb_280",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(farUnrendered.latitude, 10.0),
            longitude = farUnrendered.longitude,
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = true,
            userDeleted = true,
            lastSeenAtMs = 1_700_000_000_000L
        )
        assertNull(
            HeatmapViewModelDelegate.findActiveRoadControlAcrossFullCache(
                localOverrides = emptyList(),
                osmNodes = osmNodes,
                tombstones = listOf(tomb),
                lat = farUnrendered.latitude,
                lon = farUnrendered.longitude
            )
        )

        // Local override wins near-tie over OSM node
        val localPin = HeatmapRoadControlPin(
            id = "local_override_0",
            controlType = RoadControlType.STOP_SIGN,
            latitude = anchorLat,
            longitude = anchorLon,
            source = RoadControlSource.USER_LOCKED,
            status = RoadControlStatus.CONFIRMED,
            userLocked = true
        )
        val tieResolved = HeatmapViewModelDelegate.findActiveRoadControlAcrossFullCache(
            localOverrides = listOf(localPin),
            osmNodes = osmNodes,
            tombstones = emptyList(),
            lat = anchorLat,
            lon = anchorLon
        )
        assertNotNull(tieResolved)
        assertEquals("local_override_0", tieResolved!!.id)
    }

    @Test
    fun tombstoneResurrectWithin8mKeepsCoordsWhile8To25mCreatesNew() {
        assertEquals(8.0, AlertDatabaseRepository.TOMBSTONE_RESURRECT_RADIUS_METERS, 0.0)
        val baseLat = 40.7600
        val baseLon = -73.9700
        val now = 1_700_000_500_000L
        val tomb = LearnedRoadControlEntity(
            id = "tomb_1",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = baseLat,
            longitude = baseLon,
            roadName = "Maple Ave",
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = true,
            userDeleted = true,
            lastSeenAtMs = now - 10_000L
        )

        val resurrect = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(tomb),
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(baseLat, 7.5),
            longitude = baseLon,
            roadName = null,
            nowMs = now
        )
        assertEquals(ManualRoadControlAction.RESURRECTED_TOMBSTONE, resurrect.action)
        assertEquals("tomb_1", resurrect.entity.id)
        assertEquals(baseLat, resurrect.entity.latitude, 0.0)
        assertEquals(baseLon, resurrect.entity.longitude, 0.0)
        assertEquals("Maple Ave", resurrect.entity.roadName)
        assertTrue(resurrect.entity.userLocked)
        assertFalse(resurrect.entity.userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, resurrect.entity.status)

        val probe85mLat = offsetLatNorthMeters(baseLat, 8.5)
        val created85m = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(tomb),
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = probe85mLat,
            longitude = baseLon,
            roadName = "8.5m Pin",
            nowMs = now,
            newIdProvider = { "new_8_5m" }
        )
        assertEquals(ManualRoadControlAction.CREATED_NEW, created85m.action)
        assertEquals("new_8_5m", created85m.entity.id)
        assertEquals(probe85mLat, created85m.entity.latitude, 0.0)
        assertEquals(0, created85m.entity.stopCount)
        assertEquals(0, created85m.entity.passThroughCount)

        val probe245mLat = offsetLatNorthMeters(baseLat, 24.5)
        val created245m = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(tomb),
            controlType = RoadControlType.STOP_SIGN,
            latitude = probe245mLat,
            longitude = baseLon,
            roadName = "24.5m Pin",
            nowMs = now,
            newIdProvider = { "new_24_5m" }
        )
        assertEquals(ManualRoadControlAction.CREATED_NEW, created245m.action)
        assertEquals("new_24_5m", created245m.entity.id)
        assertEquals(probe245mLat, created245m.entity.latitude, 0.0)
    }

    @Test
    fun orphanRlcCleanupTargetsForResetAndBackupImportProtectKaLaserPop() {
        val baseLat = 40.7500
        val baseLon = -73.9800
        val lightOrphanPt = LatLngPoint(baseLat, baseLon)
        val lightBackedPt = LatLngPoint(offsetLatNorthMeters(baseLat, 500.0), baseLon)

        val orphanLocalLight = LearnedRoadControlEntity(
            id = "local_orphan",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = lightOrphanPt.lat,
            longitude = lightOrphanPt.lng,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true,
            userDeleted = false
        )
        val backedLocalLight = LearnedRoadControlEntity(
            id = "local_backed",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = lightBackedPt.lat,
            longitude = lightBackedPt.lng,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true,
            userDeleted = false
        )
        // 40 m from lightBackedPt: outside 25 m manual override-replace radius, inside 75 m RLC link radius
        val osmBackingLight = CachedOsmRoadControl(
            id = "osm_backing",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(lightBackedPt.lat, 40.0),
            longitude = lightBackedPt.lng
        )
        val rlcAtOrphan = TrafficCamera(
            id = "rlc_orphan",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = offsetLatNorthMeters(lightOrphanPt.lat, 15.0),
            lng = lightOrphanPt.lng
        )
        val rlcAtBacked = TrafficCamera(
            id = "rlc_backed",
            type = TrafficCameraType.COMBINED,
            lat = offsetLatNorthMeters(lightBackedPt.lat, 15.0),
            lng = lightBackedPt.lng
        )

        val resetTargets = AlertDatabaseRepository.selectOrphanedRlcCleanupTargetsForReset(
            localControlsBeingCleared = listOf(orphanLocalLight, backedLocalLight),
            remainingOsmTrafficLights = listOf(osmBackingLight),
            mergedCameras = listOf(rlcAtOrphan, rlcAtBacked)
        )
        assertEquals(1, resetTargets.size)
        assertEquals(lightOrphanPt.lat, resetTargets[0].lat, 1e-6)

        val importedTomb = orphanLocalLight.copy(
            id = "imp_tomb",
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userDeleted = true
        )
        val importedStopBacked = backedLocalLight.copy(
            id = "imp_stop_backed",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN
        )
        val importTargets = HeatmapViewModelDelegate.selectOrphanedRlcCleanupTargetsAfterImport(
            importedRoadControls = listOf(importedTomb, importedStopBacked),
            allLocalRoadControls = listOf(importedTomb, importedStopBacked),
            cachedOsmRoadControls = listOf(osmBackingLight),
            mergedCameras = listOf(rlcAtOrphan, rlcAtBacked)
        )
        assertEquals(1, importTargets.size)
        assertEquals(lightOrphanPt.lat, importTargets[0].lat, 1e-6)

        // Ka, Laser, and POP remain strictly protected from mute/lockout writes or deletions
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.KA))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.LASER))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.POP))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.X))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.K))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandProtected(RadarBand.MRCD))
    }

    @Test
    fun overridePartitionFiltersLegacyPassiveAndSolarCoordQuantizerAndRadarOnlyDefault() {
        val activeLocked = LearnedRoadControlEntity(
            id = "locked_1",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = 40.75,
            longitude = -73.98,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true,
            userDeleted = false
        )
        val tombstone = LearnedRoadControlEntity(
            id = "tomb_1",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = 40.76,
            longitude = -73.98,
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = true,
            userDeleted = true
        )
        val legacyPassive = LearnedRoadControlEntity(
            id = "cand_1",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = 40.77,
            longitude = -73.98,
            status = LearnedRoadControlEntity.STATUS_CANDIDATE,
            userLocked = false,
            userDeleted = false
        )
        val nanRow = activeLocked.copy(id = "nan_1", latitude = Double.NaN)

        val partition = RoadControlLearningEngine.partitionManualRoadControlOverrides(
            listOf(activeLocked, tombstone, legacyPassive, nanRow)
        )
        assertEquals(listOf("locked_1"), partition.activeOverrides.map { it.id })
        assertEquals(listOf("tomb_1"), partition.tombstones.map { it.id })

        assertEquals(120_000L, SOLAR_TICKER_INTERVAL_MS)
        assertEquals(40.75 to -73.98, quantizeSolarCoordinates(40.754, -73.984))
        assertEquals(40.76 to -73.99, quantizeSolarCoordinates(40.756, -73.986))
        assertNull(quantizeSolarCoordinates(null, -73.98))
        assertNull(quantizeSolarCoordinates(40.75, Double.NaN))
        assertNull(quantizeSolarCoordinates(0.0, 0.0))

        // Radar-Only default
        assertFalse(RadarHudSettings().showWazeHeatmapEnabled)
    }
}
