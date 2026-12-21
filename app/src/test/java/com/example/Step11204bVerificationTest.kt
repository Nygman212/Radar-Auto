package com.example

import com.example.db.AlertDatabaseRepository
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.RejectedSuggestionEntity
import com.example.db.TrafficCameraEntity
import com.example.heatmap.ImportedIntelPackRecord
import com.example.heatmap.ImportedIntelSuggestionRecord
import com.example.heatmap.IntelConflictRule
import com.example.heatmap.IntelImportMode
import com.example.heatmap.IntelLockoutDto
import com.example.heatmap.IntelLockoutTrust
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackDocument
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelPackImportOptions
import com.example.heatmap.IntelSharePrefs
import com.example.heatmap.IntelTileCountSummary
import com.example.heatmap.IntelTilePayload
import com.example.lockout.LockoutEngine
import com.example.phone.HeatmapViewModelDelegate
import com.example.phone.ShareIntelTileTapDecision
import com.example.phone.buildIntelPackExportFilename
import com.example.phone.computeSelectedIntelExportTotals
import com.example.phone.deriveDefaultIntelRegionTags
import com.example.phone.evaluateShareIntelTileTap
import com.example.phone.filterGroundTruthLockoutZonesForShareIntel
import com.example.phone.filterGroundTruthRoadControlPinsForShareIntel
import com.example.phone.sanitizeIntelRegionTagInput
import com.example.state.HeatmapRoadControlPin
import com.example.state.RadarBand
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.TrafficCameraType
import java.nio.file.Files
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM verification suite for Phase 11.20.4b (`104.11.20.4b-1` & `104.11.20.4b-2`):
 * Share Intel Mode fixed `0.25° × 0.25°` tile grid, privacy & ground-truth scrubbing,
 * permanent Ka / Laser / POP lockout protection, import merge/overwrite/trust/conflict planning,
 * atomic sidecar manifest & suggestion persistence, and UI selection/export helpers.
 */
class Step11204bVerificationTest {

    private val nyLat = 40.80
    private val nyLon = -73.90
    private val nyTileId = IntelPackCodec.tileKeyFor(nyLat, nyLon).tileId

    private val outsideLat = 42.35
    private val outsideLon = -71.05
    private val outsideTileId = IntelPackCodec.tileKeyFor(outsideLat, outsideLon).tileId

    private val dec2026Ms = Instant.parse("2026-12-15T18:45:30Z").toEpochMilli()

    @Test
    fun tileGridMathCapEnforcementAndTapEvaluator() {
        val key = IntelPackCodec.tileKeyFor(nyLat, nyLon)
        assertEquals("T_163_-296", key.tileId)
        assertEquals(key, IntelPackCodec.parseTileId(key.tileId))
        assertTrue(key.bounds().contains(nyLat, nyLon))
        assertFalse(key.bounds().contains(outsideLat, outsideLon))

        // Normalize enforces 20-tile cap and drops malformed IDs
        val twentyFiveTiles = (0 until 25).map { idx -> "T_${160 + idx}_-296" } + "invalid_tile"
        val normalized = IntelPackCodec.normalizeSelectedTileIds(twentyFiveTiles)
        assertEquals(IntelPackCodec.MAX_SELECTED_TILES, normalized.size)
        assertFalse("invalid_tile" in normalized)

        // Toggle helper respects 20-tile cap and allows deselection when full
        var selected = (0 until 20).map { idx -> "T_${160 + idx}_-296" }.toSet()
        val blockedAdd = HeatmapViewModelDelegate.toggleIntelExportTileInSet(selected, "T_199_-296")
        assertEquals(20, blockedAdd.size)
        assertFalse("T_199_-296" in blockedAdd)
        selected = HeatmapViewModelDelegate.toggleIntelExportTileInSet(selected, "T_160_-296")
        assertEquals(19, selected.size)
        assertFalse("T_160_-296" in selected)

        // Map tap evaluator: empty tile rejected, populated tile toggles, 21st rejected, selected deselects
        val tileSummary = IntelTileCountSummary(
            tileId = nyTileId,
            bounds = key.bounds(),
            hotspotCount = 2,
            lockoutCount = 1
        )
        val counts = mapOf(nyTileId to tileSummary)

        assertEquals(
            ShareIntelTileTapDecision.EmptyTile(outsideTileId),
            evaluateShareIntelTileTap(outsideLat, outsideLon, counts, emptySet())
        )
        assertEquals(
            ShareIntelTileTapDecision.ToggleTile(nyTileId, willSelect = true),
            evaluateShareIntelTileTap(nyLat, nyLon, counts, emptySet())
        )
        assertEquals(
            ShareIntelTileTapDecision.ToggleTile(nyTileId, willSelect = false),
            evaluateShareIntelTileTap(nyLat, nyLon, counts, setOf(nyTileId))
        )
        val fullSet = (0 until 20).map { idx -> "T_${100 + idx}_-296" }.toSet()
        assertEquals(
            ShareIntelTileTapDecision.MaxTilesReached(nyTileId, IntelPackCodec.MAX_SELECTED_TILES),
            evaluateShareIntelTileTap(nyLat, nyLon, counts, fullSet)
        )
        assertEquals(
            ShareIntelTileTapDecision.InvalidCoordinate,
            evaluateShareIntelTileTap(Double.NaN, nyLon, counts, emptySet())
        )
    }

    @Test
    fun exportScrubbingPrivacyCoarseningAndProtectedBandHardBlock() {
        val alerts = listOf(
            // Eligible Ka hotspot (hotspots allow Ka; only lockouts block Ka/Laser/POP)
            AlertHistoryEntity(
                id = "a_ka_1",
                source = AlertSource.RADAR.name,
                lat = nyLat,
                lng = nyLon,
                roadName = "Private Home Driveway",
                occurredAtMs = dec2026Ms,
                startedAtMs = dec2026Ms,
                endedAtMs = dec2026Ms,
                radarBand = RadarBand.KA.name,
                frequencyGhz = 34.712,
                peakBars = 7,
                peakStrengthTen = 8,
                mrcdConfirmed = true,
                linkedCameraId = "cam_confirmed_1"
            ),
            // SABRE alert MUST be excluded from ground-truth hotspots
            AlertHistoryEntity(
                id = "a_sabre_1",
                source = AlertSource.SABRE.name,
                lat = nyLat,
                lng = nyLon,
                roadName = "I-95",
                occurredAtMs = dec2026Ms,
                startedAtMs = dec2026Ms,
                endedAtMs = dec2026Ms,
                radarBand = null
            ),
            // Out-of-tile alert MUST be excluded
            AlertHistoryEntity(
                id = "a_outside",
                source = AlertSource.RADAR.name,
                lat = outsideLat,
                lng = outsideLon,
                roadName = "Mass Pike",
                occurredAtMs = dec2026Ms,
                startedAtMs = dec2026Ms,
                endedAtMs = dec2026Ms,
                radarBand = RadarBand.K.name,
                frequencyGhz = 24.150
            )
        )

        val zones = listOf(
            // Eligible K lockout
            AutoMuteZoneEntity(
                id = "z_k",
                source = AlertSource.RADAR.name,
                lat = nyLat,
                lng = nyLon,
                radiusMeters = 180.0,
                radarBand = RadarBand.K.name,
                frequencyGhz = 24.150,
                bearingDeg = 90.0,
                matchHeading = true,
                roadName = "Main St",
                origin = AutoMuteOrigin.MANUAL_HEATMAP.name,
                enabled = true,
                createdAtMs = dec2026Ms
            ),
            // Protected Ka, Laser, POP lockouts MUST be hard-stripped
            AutoMuteZoneEntity(
                id = "z_ka",
                source = AlertSource.RADAR.name,
                lat = nyLat,
                lng = nyLon,
                radarBand = RadarBand.KA.name,
                frequencyGhz = 34.700,
                enabled = true,
                createdAtMs = dec2026Ms
            ),
            AutoMuteZoneEntity(
                id = "z_laser",
                source = AlertSource.RADAR.name,
                lat = nyLat,
                lng = nyLon,
                radarBand = RadarBand.LASER.name,
                enabled = true,
                createdAtMs = dec2026Ms
            ),
            AutoMuteZoneEntity(
                id = "z_pop",
                source = AlertSource.RADAR.name,
                lat = nyLat,
                lng = nyLon,
                radarBand = RadarBand.POP.name,
                enabled = true,
                createdAtMs = dec2026Ms
            )
        )

        val roadControls = listOf(
            // Eligible manual override
            LearnedRoadControlEntity(
                id = "rc_manual",
                controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
                latitude = nyLat,
                longitude = nyLon,
                roadName = "Broadway",
                status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                createdAtMs = dec2026Ms,
                lastSeenAtMs = dec2026Ms,
                userLocked = true,
                userDeleted = false
            ),
            // Passive candidate MUST be excluded
            LearnedRoadControlEntity(
                id = "rc_candidate",
                controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
                latitude = nyLat,
                longitude = nyLon,
                roadName = "Side St",
                status = LearnedRoadControlEntity.STATUS_CANDIDATE,
                createdAtMs = dec2026Ms,
                lastSeenAtMs = dec2026Ms,
                userLocked = false,
                userDeleted = false
            ),
            // Tombstone MUST be excluded
            LearnedRoadControlEntity(
                id = "rc_tombstone",
                controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
                latitude = nyLat,
                longitude = nyLon,
                roadName = "Deleted St",
                status = LearnedRoadControlEntity.STATUS_DISMISSED,
                createdAtMs = dec2026Ms,
                lastSeenAtMs = dec2026Ms,
                userLocked = true,
                userDeleted = true
            )
        )

        val cameras = listOf(
            // MRCD-confirmed camera MUST export
            TrafficCameraEntity(
                id = "cam_confirmed_1",
                cameraType = "RED_LIGHT_CAMERA",
                lat = nyLat,
                lng = nyLon,
                roadName = "Broadway & 79th",
                updatedAtMs = dec2026Ms
            ),
            // Raw unconfirmed OSM camera MUST NOT export
            TrafficCameraEntity(
                id = "cam_unconfirmed_osm",
                cameraType = "SPEED_CAMERA",
                lat = nyLat,
                lng = nyLon,
                roadName = "Raw OSM Cam",
                updatedAtMs = dec2026Ms
            )
        )

        val tileSummaries = AlertDatabaseRepository.computeIntelTileCountSummaries(
            alertHistory = alerts,
            autoMuteZones = zones,
            roadControls = roadControls,
            trafficCameras = cameras
        )
        val nySummary = tileSummaries.firstOrNull { it.tileId == nyTileId }
        assertNotNull(nySummary)
        assertEquals(1, nySummary!!.hotspotCount)
        assertEquals(1, nySummary.lockoutCount)
        assertEquals(1, nySummary.roadControlCount)
        assertEquals(1, nySummary.cameraCount)
        assertEquals(4, nySummary.totalCount)

        // Export anonymously -> handle is "Anonymous", timestamps are strictly YYYY-MM
        val doc = IntelPackCodec.buildPackDocument(
            options = IntelPackExportOptions(
                selectedTileIds = setOf(nyTileId),
                contributorHandle = "Scout-9999",
                exportAnonymously = true,
                regionTags = listOf("US-NY", "us-ny"),
                createdAtMs = dec2026Ms,
                packId = "pack_test_1"
            ),
            alertHistory = alerts,
            autoMuteZones = zones,
            roadControls = roadControls,
            trafficCameras = cameras
        )
        assertEquals(IntelPackCodec.ANONYMOUS_CONTRIBUTOR_HANDLE, doc.contributorHandle)
        assertEquals("2026-12", doc.createdMonth)
        assertEquals(listOf("US-NY"), doc.regionTags)
        assertEquals(3, doc.strippedProtectedLockoutCount)
        assertEquals(setOf(nyTileId), doc.tiles.keys)

        val rawJson = IntelPackCodec.encodePackJson(doc)
        assertFalse(rawJson.contains("2026-12-15"))
        assertFalse(rawJson.contains("Private Home Driveway"))
        assertFalse(rawJson.contains("Raw OSM Cam"))
        assertFalse(rawJson.contains("Deleted St"))
        assertFalse(rawJson.contains("breadcrumbs"))
        assertFalse(rawJson.contains("gps_loss"))
        assertFalse(rawJson.contains("apiKey"))

        val decoded = IntelPackCodec.decodePackJson(rawJson).getOrThrow()
        val summary = IntelPackCodec.summarizePack(decoded)
        assertEquals("pack_test_1", summary.packId)
        assertEquals("Anonymous", summary.contributorHandle)
        assertEquals("2026-12", summary.createdMonth)
        assertEquals(1, summary.tileCount)
        assertEquals(1, summary.hotspotCount)
        assertEquals(1, summary.lockoutCount)
        assertEquals(1, summary.roadControlCount)
        assertEquals(1, summary.cameraCount)

        // Tampered JSON containing Ka/Laser/POP lockouts MUST hard-strip them on decode
        val tamperedJson = """
            {
              "schemaVersion": 1,
              "packId": "tampered_pack",
              "createdMonth": "2026-12",
              "contributorHandle": "BadActor",
              "regionTags": ["US-NY"],
              "tiles": {
                "$nyTileId": {
                  "hotspots": [],
                  "lockouts": [
                    {"band": "KA", "frequencyMhz": 34700, "lat": $nyLat, "lon": $nyLon, "radiusMeters": 180, "month": "2026-12"},
                    {"band": "LASER", "lat": $nyLat, "lon": $nyLon, "radiusMeters": 180, "month": "2026-12"},
                    {"band": "POP", "lat": $nyLat, "lon": $nyLon, "radiusMeters": 180, "month": "2026-12"},
                    {"band": "MRCD", "frequencyMhz": 24100, "lat": $nyLat, "lon": $nyLon, "radiusMeters": 180, "bearingDeg": 180, "matchHeading": true, "month": "2026-12"}
                  ],
                  "roadControls": [],
                  "cameras": []
                }
              }
            }
        """.trimIndent()
        val decodedTampered = IntelPackCodec.decodePackJson(tamperedJson).getOrThrow()
        assertEquals(3, decodedTampered.strippedProtectedLockoutCount)
        val tamperedSummary = IntelPackCodec.summarizePack(decodedTampered)
        assertEquals(1, tamperedSummary.lockoutCount)
        assertEquals(3, tamperedSummary.blockedProtectedLockoutCount)
        assertEquals(RadarBand.MRCD, decodedTampered.tiles[nyTileId]!!.lockouts.single().band)
    }

    @Test
    fun importPlanningModesTrustConflictRulesAndProtectedBandDefenseInDepth() {
        // Construct a document directly containing an illegal KA lockout to verify defense-in-depth
        val doc = IntelPackDocument(
            packId = "pack_plan_1",
            createdMonth = "2026-12",
            contributorHandle = "Scout-4242",
            regionTags = listOf("US-NY"),
            tiles = mapOf(
                nyTileId to IntelTilePayload(
                    lockouts = listOf(
                        IntelLockoutDto(
                            band = RadarBand.K,
                            frequencyMhz = 24150,
                            lat = nyLat,
                            lon = nyLon,
                            radiusMeters = 180.0,
                            bearingDeg = 90.0,
                            matchHeading = true,
                            roadName = "Imported K Spot",
                            month = "2026-12"
                        ),
                        IntelLockoutDto(
                            band = RadarBand.KA,
                            frequencyMhz = 34700,
                            lat = nyLat,
                            lon = nyLon,
                            radiusMeters = 180.0,
                            roadName = "Illegal Ka",
                            month = "2026-12"
                        )
                    )
                )
            )
        )

        val localZoneInTile = AutoMuteZoneEntity(
            id = "local_k_1",
            source = AlertSource.RADAR.name,
            lat = nyLat,
            lng = nyLon,
            radiusMeters = 180.0,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.150,
            bearingDeg = 90.0,
            matchHeading = true,
            roadName = "My Local K Spot",
            enabled = true,
            createdAtMs = dec2026Ms
        )
        val localZoneOutsideTile = localZoneInTile.copy(
            id = "local_outside",
            lat = outsideLat,
            lng = outsideLon,
            roadName = "Boston K Spot"
        )

        // 1. Default MERGE + SEND_TO_SUGGESTIONS + KEEP_MINE keeps local overlapping zone and blocks KA
        val defaultPlan = AlertDatabaseRepository.planIntelPackImport(
            document = doc,
            options = IntelPackImportOptions(),
            existingZones = listOf(localZoneInTile, localZoneOutsideTile),
            nowMs = dec2026Ms
        )
        assertTrue(defaultPlan.zonesToUpsert.isEmpty())
        assertTrue(defaultPlan.suggestionsToPersist.isEmpty())
        assertEquals(1, defaultPlan.skippedConflicts)
        assertEquals(1, defaultPlan.blockedProtectedLockouts)

        // 2. MERGE + SEND_TO_SUGGESTIONS with no local conflict queues suggestion (NOT active zone)
        val suggestionPlan = AlertDatabaseRepository.planIntelPackImport(
            document = doc,
            options = IntelPackImportOptions(
                importMode = IntelImportMode.MERGE,
                lockoutTrust = IntelLockoutTrust.SEND_TO_SUGGESTIONS,
                conflictRule = IntelConflictRule.KEEP_MINE
            ),
            existingZones = listOf(localZoneOutsideTile),
            nowMs = dec2026Ms
        )
        assertTrue(suggestionPlan.zonesToUpsert.isEmpty())
        assertEquals(1, suggestionPlan.suggestionsToPersist.size)
        assertEquals(RadarBand.K, suggestionPlan.suggestionsToPersist.single().band)
        assertEquals(1, suggestionPlan.blockedProtectedLockouts)

        // 3. OVERWRITE_TILES + ADD_AS_ACTIVE replaces in-tile zone while preserving out-of-tile zone and blocking KA
        val overwritePlan = AlertDatabaseRepository.planIntelPackImport(
            document = doc,
            options = IntelPackImportOptions(
                importMode = IntelImportMode.OVERWRITE_TILES,
                lockoutTrust = IntelLockoutTrust.ADD_AS_ACTIVE,
                conflictRule = IntelConflictRule.PREFER_IMPORTED
            ),
            existingZones = listOf(localZoneInTile, localZoneOutsideTile),
            nowMs = dec2026Ms
        )
        assertEquals(listOf("local_k_1"), overwritePlan.zoneIdsToDelete)
        assertFalse("local_outside" in overwritePlan.zoneIdsToDelete)
        assertEquals(1, overwritePlan.zonesToUpsert.size)
        assertEquals(RadarBand.K, overwritePlan.zonesToUpsert.single().resolvedRadarBand())
        assertEquals(1, overwritePlan.blockedProtectedLockouts)
        assertTrue(LockoutEngine.isIntelPackLockoutBandAllowed(RadarBand.K))
        assertFalse(LockoutEngine.isIntelPackLockoutBandAllowed(RadarBand.KA))
        assertFalse(LockoutEngine.isIntelPackLockoutBandAllowed(RadarBand.LASER))
        assertFalse(LockoutEngine.isIntelPackLockoutBandAllowed(RadarBand.POP))
    }

    @Test
    fun sidecarPersistenceSuggestionMergeAndUiHelpers() {
        val tempDir = Files.createTempDirectory("intel_pack_test").toFile()
        try {
            // Prefs round-trip
            val prefsFile = IntelPackCodec.intelSharePrefsFile(tempDir)
            val prefs = IntelSharePrefs(contributorHandle = "Scout-7788", exportAnonymously = true)
            assertTrue(IntelPackCodec.saveIntelSharePrefs(prefsFile, prefs))
            assertEquals(prefs, IntelPackCodec.loadIntelSharePrefs(prefsFile))

            // Manifest & 1-tap removal leaves other packs intact
            val manifestFile = IntelPackCodec.importedPacksFile(tempDir)
            val packA = ImportedIntelPackRecord(
                packId = "pack_a",
                contributorHandle = "Scout-1111",
                createdMonth = "2026-11",
                regionTags = listOf("US-NY"),
                importedAtMs = dec2026Ms,
                tileIds = listOf(nyTileId),
                importedHotspotIds = listOf("hs_a1")
            )
            val packB = ImportedIntelPackRecord(
                packId = "pack_b",
                contributorHandle = "Scout-2222",
                createdMonth = "2026-12",
                regionTags = listOf("US-MA"),
                importedAtMs = dec2026Ms + 1000L,
                tileIds = listOf(outsideTileId),
                importedSuggestedLockoutIds = listOf("sug_b1")
            )
            IntelPackCodec.upsertImportedPackRecord(manifestFile, packA)
            IntelPackCodec.upsertImportedPackRecord(manifestFile, packB)
            assertEquals(2, IntelPackCodec.loadImportedPackManifest(manifestFile).size)

            val (removed, remaining) = IntelPackCodec.removeImportedPackRecord(manifestFile, "pack_a")
            assertEquals("pack_a", removed?.packId)
            assertEquals(listOf("pack_b"), remaining.map { it.packId })

            // Suggestions sidecar + merge filtering (drops KA, rejected fingerprints, and active overlaps)
            val suggestionsFile = IntelPackCodec.importedSuggestionsFile(tempDir)
            val validSug = ImportedIntelSuggestionRecord(
                suggestionId = "sug_k_1",
                packId = "pack_b",
                contributorHandle = "Scout-2222",
                band = RadarBand.K,
                frequencyMhz = 24150,
                lat = nyLat,
                lon = nyLon,
                radiusMeters = 180.0,
                roadName = "Main St",
                month = "2026-12",
                importedAtMs = dec2026Ms
            )
            val illegalKaSug = validSug.copy(suggestionId = "sug_ka_bad", band = RadarBand.KA, frequencyMhz = 34700)
            IntelPackCodec.upsertImportedIntelSuggestions(
                file = suggestionsFile,
                newRecords = listOf(validSug, illegalKaSug),
                replacePackId = "pack_b"
            )
            val loadedSugs = IntelPackCodec.loadImportedIntelSuggestions(suggestionsFile)
            assertEquals(1, loadedSugs.size)
            assertEquals("sug_k_1", loadedSugs.single().suggestionId)

            val mergedOk = HeatmapViewModelDelegate.mergeImportedIntelSuggestions(
                localSuggestions = emptyList(),
                importedRecords = listOf(validSug, illegalKaSug),
                activeZones = emptyList(),
                rejectedSuggestions = emptyList()
            )
            assertEquals(1, mergedOk.size)
            assertEquals("sug_k_1", mergedOk.single().id)

            val mergedRejected = HeatmapViewModelDelegate.mergeImportedIntelSuggestions(
                localSuggestions = emptyList(),
                importedRecords = listOf(validSug),
                activeZones = emptyList(),
                rejectedSuggestions = listOf(
                    RejectedSuggestionEntity(
                        fingerprintKey = validSug.fingerprintKey,
                        radarBand = RadarBand.K.name,
                        lat = nyLat,
                        lng = nyLon,
                        rejectedAtMs = dec2026Ms
                    )
                )
            )
            assertTrue(mergedRejected.isEmpty())

            // Ground-truth map overlay filters
            val manualPin = HeatmapRoadControlPin(
                id = "rc1",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = nyLat,
                longitude = nyLon,
                roadName = "Broadway",
                source = RoadControlSource.USER_LOCKED,
                status = RoadControlStatus.CONFIRMED,
                stopCount = 0,
                passThroughCount = 0,
                distinctTripCount = 1,
                userLocked = true
            )
            val osmPin = manualPin.copy(id = "rc_osm", source = RoadControlSource.OSM, userLocked = false)
            assertEquals(listOf(manualPin), filterGroundTruthRoadControlPinsForShareIntel(listOf(manualPin, osmPin)))

            val kZone = AutoMuteZoneEntity(
                id = "zk",
                source = AlertSource.RADAR.name,
                lat = nyLat,
                lng = nyLon,
                radarBand = RadarBand.K.name,
                enabled = true
            )
            val kaZone = kZone.copy(id = "zka", radarBand = RadarBand.KA.name)
            assertEquals(listOf(kZone), filterGroundTruthLockoutZonesForShareIntel(listOf(kZone, kaZone)))

            // UI export totals, region tag helpers, and SAF filename builder
            val totals = computeSelectedIntelExportTotals(
                selectedTileIds = setOf(nyTileId),
                tileCounts = mapOf(
                    nyTileId to IntelTileCountSummary(
                        tileId = nyTileId,
                        bounds = IntelPackCodec.tileKeyFor(nyLat, nyLon).bounds(),
                        hotspotCount = 3,
                        lockoutCount = 2,
                        roadControlCount = 1,
                        cameraCount = 4
                    )
                )
            )
            assertEquals(10, totals.totalItemCount)
            assertEquals(
                6,
                totals.enabledItemCount(
                    includeHotspots = false,
                    includeLockouts = true,
                    includeRoadControls = false,
                    includeCameras = true
                )
            )
            assertEquals("US-NY", sanitizeIntelRegionTagInput("  us ny!! "))
            assertEquals(listOf("US-NY"), deriveDefaultIntelRegionTags(setOf(nyTileId)))
            assertEquals(
                "intel_pack_US-NY_2026-12.json",
                buildIntelPackExportFilename(listOf("us-ny"), createdAtMs = dec2026Ms)
            )
            assertEquals(
                "intel_pack_GLOBAL_2026-12.json",
                buildIntelPackExportFilename(emptyList(), createdAtMs = dec2026Ms)
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
