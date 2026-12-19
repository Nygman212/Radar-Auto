package com.example

import com.example.db.AlertDatabaseRepository
import com.example.db.LearnedRoadControlEntity
import com.example.db.ManualRoadControlAction
import com.example.heatmap.HeatmapBackupCodec
import com.example.phone.COMPACT_SLAB_WIDTH_DP
import com.example.phone.HEATMAP_LONG_PRESS_MIN_ZOOM
import com.example.phone.HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS
import com.example.phone.HeatmapLongPressGateResult
import com.example.phone.HeatmapViewModelDelegate
import com.example.phone.PHONE_BREADCRUMB_PRIMARY_COLOR_ARGB
import com.example.phone.evaluateHeatmapLongPressGate
import com.example.phone.formatCamerasWzSabreAccordionSummary
import com.example.phone.formatOsmCacheLastUpdated
import com.example.phone.formatRoadControlsAccordionSummary
import com.example.phone.isCompactSlabCoverWidth
import com.example.phone.isPointWithinPhoneHomeSuppressRadius
import com.example.phone.shouldSuppressPhoneHomeParkedPinUi
import com.example.service.DEFAULT_ROAD_CONTROL_RADIUS_MI
import com.example.service.ExternalRoadControlNode
import com.example.service.OverpassRoadControlProvider
import com.example.service.ROAD_CONTROL_RADIUS_OPTIONS_MI
import com.example.service.RoadControlLearningEngine
import com.example.service.sanitizeRoadControlRadiusMi
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.HeatmapRoadControlPin
import com.example.state.LatLngPoint
import com.example.state.RadarHudSettings
import com.example.state.RoadControlCacheSyncState
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.shouldRunWeeklyRoadControlRefresh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/**
 * Lean pure-JVM verification suite for Phase 11.20A (zero Robolectric, zero org.json).
 */
class Step1120AVerificationTest {

    private fun offsetLatNorthMeters(lat: Double, meters: Double): Double =
        lat + (meters / 111_132.0)

    private fun offsetLonEastMeters(lat: Double, lon: Double, meters: Double): Double =
        lon + (meters / (111_320.0 * cos(Math.toRadians(lat))))

    @Test
    fun overpassProvider_radiusSanitizer_endpoints_queryBuilder_andJsonParser() {
        assertEquals(listOf(10, 15, 25), ROAD_CONTROL_RADIUS_OPTIONS_MI)
        assertEquals(15, DEFAULT_ROAD_CONTROL_RADIUS_MI)
        assertEquals(15, sanitizeRoadControlRadiusMi(0))
        assertEquals(15, sanitizeRoadControlRadiusMi(-5))
        assertEquals(10, sanitizeRoadControlRadiusMi(8))
        assertEquals(10, sanitizeRoadControlRadiusMi(12))
        assertEquals(15, sanitizeRoadControlRadiusMi(15))
        assertEquals(15, sanitizeRoadControlRadiusMi(19))
        assertEquals(25, sanitizeRoadControlRadiusMi(20))
        assertEquals(25, sanitizeRoadControlRadiusMi(100))

        val defaultMirrors = OverpassRoadControlProvider.resolveEndpoints()
        assertEquals(3, defaultMirrors.size)
        assertTrue(defaultMirrors[0].contains("overpass.private.coffee"))
        assertTrue(defaultMirrors[1].contains("overpass-api.de"))
        assertTrue(defaultMirrors[2].contains("overpass.kumi.systems"))

        val customResolved = OverpassRoadControlProvider.resolveEndpoints("https://custom.overpass.example/api/interpreter")
        assertEquals(listOf("https://custom.overpass.example/api/interpreter"), customResolved)

        val query = OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = 40.75,
            centerLon = -73.98,
            radiusMiles = 10,
            timeoutSec = 20
        )
        assertTrue(query.contains("[out:json][timeout:20];"))
        assertTrue(query.contains("node[\"highway\"=\"traffic_signals\"]("))
        assertTrue(query.contains("node[\"highway\"=\"stop\"]("))
        assertTrue(query.contains("node[\"traffic_sign\"=\"stop\"]("))
        assertFalse(query.contains("way["))
        assertFalse(query.contains("relation["))

        val sampleJson = """
            {
              "elements": [
                {"type":"node","id":101,"lat":40.75000,"lon":-73.98000,"tags":{"highway":"traffic_signals","name":"5th Ave"}},
                {"type":"node","id":102,"lat":40.75004,"lon":-73.98000,"tags":{"highway":"traffic_signals","name":"Ignored Dup"}},
                {"type":"node","id":103,"lat":40.75100,"lon":-73.98000,"tags":{"highway":"stop"}},
                {"type":"node","id":104,"lat":40.75200,"lon":-73.98000,"tags":{"traffic_sign":"US:R1-1; stop","ref":"Oak St"}},
                {"type":"way","id":105,"lat":40.75300,"lon":-73.98000,"tags":{"highway":"stop"}},
                {"type":"node","id":106,"lat":99.0,"lon":-73.98000,"tags":{"highway":"stop"}}
              ]
            }
        """.trimIndent()
        val parsed = OverpassRoadControlProvider.parseOverpassRoadControlsJson(sampleJson)
        assertEquals(3, parsed.size)
        assertEquals(RoadControlType.TRAFFIC_LIGHT, parsed[0].controlType)
        assertEquals("5th Ave", parsed[0].roadName)
        assertEquals(RoadControlType.STOP_SIGN, parsed[1].controlType)
        assertEquals("highway=stop", parsed[1].sourceTag)
        assertEquals(RoadControlType.STOP_SIGN, parsed[2].controlType)
        assertEquals("Oak St", parsed[2].roadName)

        // Malformed / blank inputs never throw
        assertTrue(OverpassRoadControlProvider.parseOverpassRoadControlsJson("").isEmpty())
        assertTrue(OverpassRoadControlProvider.parseOverpassRoadControlsJson("{broken").isEmpty())
        assertTrue(OverpassRoadControlProvider.parseOverpassRoadControlsJson("""{"elements":"bad"}""").isEmpty())
    }

    @Test
    fun learningEngine_tombstoneSuppression_overridePrecedence_candidateExclusion_andRlcCorroboration() {
        val baseLat = 40.7500
        val baseLon = -73.9800
        val now = 1_700_000_000_000L

        val tombstone = LearnedRoadControlEntity(
            id = "tomb_1",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = baseLat,
            longitude = baseLon,
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = true,
            userDeleted = true,
            lastSeenAtMs = now
        )
        val staleCandidate = LearnedRoadControlEntity(
            id = "cand_1",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = offsetLatNorthMeters(baseLat, 100.0),
            longitude = baseLon,
            status = LearnedRoadControlEntity.STATUS_CANDIDATE,
            userLocked = false,
            userDeleted = false,
            lastSeenAtMs = now
        )
        val lockedStopOverride = LearnedRoadControlEntity(
            id = "lock_stop",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = offsetLatNorthMeters(baseLat, 200.0),
            longitude = baseLon,
            roadName = "User Stop",
            stopCount = 0,
            passThroughCount = 0,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true,
            userDeleted = false,
            lastSeenAtMs = now
        )
        val unlockedStopNearRlc = ExternalRoadControlNode(
            id = "ext_rlc_promote",
            controlType = RoadControlType.STOP_SIGN,
            latitude = offsetLatNorthMeters(baseLat, 350.0),
            longitude = baseLon,
            roadName = "Elm & Main"
        )
        val externalSuppressed = ExternalRoadControlNode(
            id = "ext_suppressed",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(baseLat, 15.0),
            longitude = baseLon
        )
        val externalReplacedByOverride = ExternalRoadControlNode(
            id = "ext_replaced",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(baseLat, 212.0),
            longitude = baseLon
        )
        val rlcNearLockedStop = TrafficCamera(
            id = "rlc_1",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = offsetLatNorthMeters(baseLat, 240.0), // 40 m from lockedStopOverride
            lng = baseLon,
            roadName = "Main St"
        )
        val rlcNearUnlockedExt = TrafficCamera(
            id = "rlc_2",
            type = TrafficCameraType.COMBINED,
            lat = offsetLatNorthMeters(baseLat, 410.0), // 60 m from unlockedStopNearRlc
            lng = baseLon,
            roadName = "Elm & Main"
        )

        assertTrue(RoadControlLearningEngine.isTombstoneEntity(tombstone))
        assertFalse(RoadControlLearningEngine.isActiveLocalOverride(tombstone))
        assertFalse(RoadControlLearningEngine.isActiveLocalOverride(staleCandidate))
        assertTrue(RoadControlLearningEngine.isActiveLocalOverride(lockedStopOverride))
        assertTrue(
            RoadControlLearningEngine.isSuppressedByTombstone(
                latitude = offsetLatNorthMeters(baseLat, 20.0),
                longitude = baseLon,
                localOverrides = listOf(tombstone)
            )
        )
        assertFalse(
            RoadControlLearningEngine.isSuppressedByTombstone(
                latitude = offsetLatNorthMeters(baseLat, 40.0),
                longitude = baseLon,
                localOverrides = listOf(tombstone)
            )
        )

        val resolved = RoadControlLearningEngine.resolveEffectiveRoadControls(
            externalNodes = listOf(externalSuppressed, externalReplacedByOverride, unlockedStopNearRlc),
            localOverrides = listOf(tombstone, staleCandidate, lockedStopOverride),
            trafficCameras = listOf(rlcNearLockedStop, rlcNearUnlockedExt)
        )
        assertEquals(2, resolved.size)
        val resolvedLocked = resolved.first { it.id == "lock_stop" }
        assertEquals(RoadControlType.STOP_SIGN, resolvedLocked.controlType) // userLocked protected from RLC overwrite
        assertEquals(RoadControlSource.USER_LOCKED, resolvedLocked.source)
        assertFalse(resolvedLocked.isRlcCorroborated)

        val resolvedPromoted = resolved.first { it.id == "ext_rlc_promote" }
        assertEquals(RoadControlType.TRAFFIC_LIGHT, resolvedPromoted.controlType) // <= 75 m RLC promotion
        assertTrue(resolvedPromoted.isRlcCorroborated)
        assertEquals("rlc_2", resolvedPromoted.corroboratingRlcCameraId)
    }

    @Test
    fun manualInsertResolver_matchesActive_resurrectsTombstone_andCreatesZeroPassPin() {
        val baseLat = 40.7600
        val baseLon = -73.9700
        val now = 1_700_000_500_000L

        assertEquals("Manual Stop Sign", AlertDatabaseRepository.sanitizeManualRoadLabel("  ", RoadControlType.STOP_SIGN))
        assertEquals("Oak & 2nd", AlertDatabaseRepository.sanitizeManualRoadLabel(" Oak & 2nd ", RoadControlType.TRAFFIC_LIGHT))

        val activeExisting = LearnedRoadControlEntity(
            id = "active_1",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = baseLat,
            longitude = baseLon,
            roadName = "Maple Ave",
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true,
            userDeleted = false,
            lastSeenAtMs = now - 5_000L
        )
        val staleCandidate = LearnedRoadControlEntity(
            id = "stale_cand",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = offsetLatNorthMeters(baseLat, 100.0),
            longitude = baseLon,
            status = LearnedRoadControlEntity.STATUS_CANDIDATE,
            userLocked = false,
            userDeleted = false,
            lastSeenAtMs = now - 10_000L
        )
        val tombstone = LearnedRoadControlEntity(
            id = "tomb_old",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = offsetLatNorthMeters(baseLat, 200.0),
            longitude = baseLon,
            roadName = "Pine St",
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = true,
            userDeleted = true,
            lastSeenAtMs = now - 20_000L
        )

        val matched = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(activeExisting, staleCandidate, tombstone),
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(baseLat, 12.0),
            longitude = baseLon,
            nowMs = now
        )
        assertEquals(ManualRoadControlAction.MATCHED_EXISTING_ACTIVE, matched.action)
        assertEquals("active_1", matched.entity.id)

        assertEquals(8.0, AlertDatabaseRepository.TOMBSTONE_RESURRECT_RADIUS_METERS, 0.0)

        // Probe within <= 8.0 m (6.0 m away) resurrects in place while keeping original tombstone coordinates
        val resurrected = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(activeExisting, staleCandidate, tombstone),
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(baseLat, 206.0),
            longitude = baseLon,
            roadName = null,
            nowMs = now
        )
        assertEquals(ManualRoadControlAction.RESURRECTED_TOMBSTONE, resurrected.action)
        assertEquals("tomb_old", resurrected.entity.id)
        assertEquals(tombstone.latitude, resurrected.entity.latitude, 0.0)
        assertEquals(tombstone.longitude, resurrected.entity.longitude, 0.0)
        assertEquals(LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT, resurrected.entity.controlType)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, resurrected.entity.status)
        assertTrue(resurrected.entity.userLocked)
        assertFalse(resurrected.entity.userDeleted)
        assertEquals("Pine St", resurrected.entity.roadName)
        assertEquals(now, resurrected.entity.lastSeenAtMs)

        // Probe between > 8.0 m and <= 25.0 m (10.0 m away) creates a new pin at tapped coordinates
        val nearTombstoneLat = offsetLatNorthMeters(baseLat, 210.0)
        val createdNearTombstone = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(activeExisting, staleCandidate, tombstone),
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = nearTombstoneLat,
            longitude = baseLon,
            roadName = "Near Pine",
            nowMs = now,
            newIdProvider = { "manual_near_tomb_id" }
        )
        assertEquals(ManualRoadControlAction.CREATED_NEW, createdNearTombstone.action)
        assertEquals("manual_near_tomb_id", createdNearTombstone.entity.id)
        assertEquals(nearTombstoneLat, createdNearTombstone.entity.latitude, 0.0)
        assertEquals(baseLon, createdNearTombstone.entity.longitude, 0.0)
        assertEquals(0, createdNearTombstone.entity.stopCount)
        assertEquals(0, createdNearTombstone.entity.passThroughCount)
        assertTrue(createdNearTombstone.entity.userLocked)
        assertFalse(createdNearTombstone.entity.userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, createdNearTombstone.entity.status)
        assertEquals("Near Pine", createdNearTombstone.entity.roadName)

        // Stale candidate within 25 m must NOT block a new 0-pass manual pin
        val created = AlertDatabaseRepository.resolveManualRoadControlInsert(
            existing = listOf(activeExisting, staleCandidate, tombstone),
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offsetLatNorthMeters(baseLat, 105.0),
            longitude = baseLon,
            roadName = "",
            nowMs = now,
            newIdProvider = { "manual_fixed_id" }
        )
        assertEquals(ManualRoadControlAction.CREATED_NEW, created.action)
        assertEquals("manual_fixed_id", created.entity.id)
        assertEquals(0, created.entity.stopCount)
        assertEquals(0, created.entity.passThroughCount)
        assertTrue(created.entity.userLocked)
        assertFalse(created.entity.userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, created.entity.status)
        assertEquals("Manual Traffic Light", created.entity.roadName)
    }

    @Test
    fun backupCodec_zeroPassRoundTrip_candidateExclusion_andResurrectionMergePrecedence() {
        val t0 = 1_700_000_000_000L
        val zeroPassManual = LearnedRoadControlEntity(
            id = "manual_0",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = 40.7500,
            longitude = -73.9800,
            roadName = "Broadway",
            stopCount = 0,
            passThroughCount = 0,
            avgStopDurationMs = 0L,
            distinctTripIdsCsv = "",
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            createdAtMs = t0,
            lastSeenAtMs = t0 + 10_000L,
            userLocked = true,
            userDeleted = false
        )
        val staleCandidate = LearnedRoadControlEntity(
            id = "cand_old",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = 40.7550,
            longitude = -73.9800,
            status = LearnedRoadControlEntity.STATUS_CANDIDATE,
            userLocked = false,
            userDeleted = false,
            lastSeenAtMs = t0
        )
        val olderTombstone = zeroPassManual.copy(
            id = "tomb_old",
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = true,
            userDeleted = true,
            lastSeenAtMs = t0 + 2_000L
        )

        assertTrue(HeatmapBackupCodec.isLegacyPassiveRoadControlCandidate(staleCandidate))
        assertFalse(HeatmapBackupCodec.isLegacyPassiveRoadControlCandidate(zeroPassManual))

        val curatedExport = HeatmapBackupCodec.filterRoadControlsForBackupExport(
            learnedRoadControls = listOf(zeroPassManual, staleCandidate, olderTombstone),
            includeAutoLearnedAndCachedOsm = false
        )
        assertEquals(listOf("manual_0", "tomb_old"), curatedExport.map { it.id })

        val fullExport = HeatmapBackupCodec.filterRoadControlsForBackupExport(
            learnedRoadControls = listOf(zeroPassManual, staleCandidate, olderTombstone),
            includeAutoLearnedAndCachedOsm = true
        )
        assertEquals(listOf("manual_0", "tomb_old"), fullExport.map { it.id })

        val roundTripped = HeatmapBackupCodec.roundTripRoadControlDto(zeroPassManual)
        assertEquals(0, roundTripped.stopCount)
        assertEquals(0, roundTripped.passThroughCount)
        assertTrue(roundTripped.userLocked)
        assertFalse(roundTripped.userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, roundTripped.status)
        assertEquals("Broadway", roundTripped.roadName)

        // Newer resurrection beats older tombstone at the same coordinate
        val mergeResurrectionWins = HeatmapBackupCodec.mergeRoadControlsForBackup(
            existingControls = listOf(olderTombstone),
            incomingControls = listOf(zeroPassManual, staleCandidate)
        )
        assertEquals(1, mergeResurrectionWins.controlsToUpsert.size)
        val winner = mergeResurrectionWins.controlsToUpsert.first()
        assertEquals("tomb_old", winner.id)
        assertTrue(winner.userLocked)
        assertFalse(winner.userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, winner.status)

        // Timestamp tie: tombstone beats userLocked
        val tiedTombstone = olderTombstone.copy(id = "tomb_tie", lastSeenAtMs = zeroPassManual.lastSeenAtMs)
        val mergeTie = HeatmapBackupCodec.mergeRoadControlsForBackup(
            existingControls = listOf(zeroPassManual),
            incomingControls = listOf(tiedTombstone)
        )
        assertEquals(1, mergeTie.controlsToUpsert.size)
        assertTrue(mergeTie.controlsToUpsert.first().userDeleted)
    }

    @Test
    fun weeklyRefreshGate_heatmapPinFilters_andLongPressZoomGate() {
        val weekMs = RoadControlCacheSyncState.DEFAULT_WEEKLY_REFRESH_INTERVAL_MS
        val t0 = 1_700_000_000_000L

        assertFalse(shouldRunWeeklyRoadControlRefresh(0L, t0, true, true, showRoadControlsEnabled = false))
        assertFalse(shouldRunWeeklyRoadControlRefresh(0L, t0, false, true, showRoadControlsEnabled = true))
        assertFalse(shouldRunWeeklyRoadControlRefresh(0L, t0, true, false, showRoadControlsEnabled = true))
        assertTrue(shouldRunWeeklyRoadControlRefresh(0L, t0, true, true, showRoadControlsEnabled = true))
        assertFalse(shouldRunWeeklyRoadControlRefresh(t0, t0 + weekMs - 1L, true, true, true))
        assertTrue(shouldRunWeeklyRoadControlRefresh(t0, t0 + weekMs, true, true, true))

        val osmPin = HeatmapRoadControlPin(
            id = "osm_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = 40.7500,
            longitude = -73.9800,
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        val manualPin = HeatmapRoadControlPin(
            id = "man_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 40.7500,
            longitude = -73.9800,
            source = RoadControlSource.USER_LOCKED,
            status = RoadControlStatus.CONFIRMED,
            userLocked = true
        )
        val candidatePin = HeatmapRoadControlPin(
            id = "cand_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 40.7501,
            longitude = -73.9800,
            source = RoadControlSource.LEARNED,
            status = RoadControlStatus.CANDIDATE
        )
        val verified = HeatmapViewModelDelegate.filterVerifiedManualRoadControlPins(
            listOf(osmPin, manualPin, candidatePin)
        )
        assertEquals(listOf("man_1"), verified.map { it.id })

        val found = HeatmapViewModelDelegate.findActiveHeatmapPinWithinRadius(
            pins = listOf(osmPin, manualPin, candidatePin),
            lat = 40.7500,
            lon = -73.9800
        )
        assertNotNull(found)
        assertEquals("man_1", found!!.id) // Local override wins near-tie over OSM node

        assertNull(
            HeatmapViewModelDelegate.findActiveHeatmapPinWithinRadius(
                pins = listOf(candidatePin),
                lat = 40.7501,
                lon = -73.9800
            )
        )

        assertEquals(16.5, HEATMAP_LONG_PRESS_MIN_ZOOM, 0.0)
        assertEquals(HeatmapLongPressGateResult.ZOOMED_OUT, evaluateHeatmapLongPressGate(true, 16.49))
        assertEquals(HeatmapLongPressGateResult.ZOOMED_OUT, evaluateHeatmapLongPressGate(false, Double.NaN))
        assertEquals(HeatmapLongPressGateResult.AUTO_ENABLE_AND_PROCEED, evaluateHeatmapLongPressGate(false, 16.5))
        assertEquals(HeatmapLongPressGateResult.PROCEED, evaluateHeatmapLongPressGate(true, 17.0))
    }

    @Test
    fun driverModeSilo_preservesRoadControlCacheSettings_andSettingsAccordionSummaries() {
        val enthusiast = RadarHudSettings(
            roadControlDownloadRadiusMi = 25,
            roadControlWeeklyWifiAutoRefreshEnabled = false,
            showRoadControlsEnabled = true
        )
        val standardBase = DriverModeSilo.createDefaultStandardProfile()
        val merged = DriverModeSilo.mergeProfileOntoGlobalState(
            profileSnapshot = standardBase,
            currentGlobal = enthusiast
        )
        assertEquals(25, merged.clampedRoadControlDownloadRadiusMi)
        assertFalse(merged.roadControlWeeklyWifiAutoRefreshEnabled)

        val initialProfiles = DriverModeProfilesState(
            activeMode = DriverMode.ENTHUSIAST,
            enthusiastProfile = enthusiast,
            standardProfile = standardBase
        )
        val (stdState, stdSettings) = DriverModeSilo.applyModeSwitch(initialProfiles, enthusiast, DriverMode.STANDARD)
        assertEquals(25, stdSettings.roadControlDownloadRadiusMi)
        assertFalse(stdSettings.roadControlWeeklyWifiAutoRefreshEnabled)

        val (_, backToEnth) = DriverModeSilo.applyModeSwitch(
            stdState,
            stdSettings.copy(roadControlDownloadRadiusMi = 10, roadControlWeeklyWifiAutoRefreshEnabled = true),
            DriverMode.ENTHUSIAST
        )
        assertEquals(10, backToEnth.roadControlDownloadRadiusMi)
        assertTrue(backToEnth.roadControlWeeklyWifiAutoRefreshEnabled)

        val now = 1_700_000_000_000L
        assertEquals("Never synced", formatOsmCacheLastUpdated(0L, now))
        assertEquals("Just now", formatOsmCacheLastUpdated(now - 20_000L, now))
        assertEquals("5m ago", formatOsmCacheLastUpdated(now - 5 * 60_000L, now))
        assertEquals("3h ago", formatOsmCacheLastUpdated(now - 3 * 3_600_000L, now))
        assertEquals("2d ago", formatOsmCacheLastUpdated(now - 2 * 86_400_000L, now))

        assertEquals(
            "WzSabre OK • 12 SC / 4 RLC • 5/7 Waze",
            formatCamerasWzSabreAccordionSummary(12, 4, 5, 7, sabreHandshakeConfirmed = true, sabreHasError = false)
        )
        assertEquals(
            "WzSabre Err • 0 SC / 0 RLC • 0/7 Waze",
            formatCamerasWzSabreAccordionSummary(0, 0, 0, 7, sabreHandshakeConfirmed = true, sabreHasError = true)
        )
        assertEquals(
            "Pins On • 20 Lights • 8 Stops",
            formatRoadControlsAccordionSummary(
                showRoadControlsEnabled = true,
                syncState = RoadControlCacheSyncState(cachedTrafficLightCount = 20, cachedStopSignCount = 8)
            )
        )
        assertEquals(
            "Off • Syncing OSM…",
            formatRoadControlsAccordionSummary(
                showRoadControlsEnabled = false,
                syncState = RoadControlCacheSyncState(isSyncing = true)
            )
        )
        assertEquals(
            "Off • No OSM Cache",
            formatRoadControlsAccordionSummary(
                showRoadControlsEnabled = false,
                syncState = RoadControlCacheSyncState()
            )
        )
    }

    @Test
    fun homeParkedPinSuppression_120ftRule_breadcrumbColor_andCompactSlabBreakpoint() {
        assertEquals(36.6, HOME_PARKED_PIN_UI_SUPPRESS_RADIUS_METERS, 0.0)
        assertEquals(0xD122D3EE.toInt(), PHONE_BREADCRUMB_PRIMARY_COLOR_ARGB)
        assertEquals(400, COMPACT_SLAB_WIDTH_DP)

        assertTrue(shouldSuppressPhoneHomeParkedPinUi(0.0))
        assertTrue(shouldSuppressPhoneHomeParkedPinUi(36.6))
        assertFalse(shouldSuppressPhoneHomeParkedPinUi(36.7))
        assertFalse(shouldSuppressPhoneHomeParkedPinUi(null))
        assertFalse(shouldSuppressPhoneHomeParkedPinUi(Double.NaN))

        val homeLat = 40.7500
        val homeLon = -73.9800
        val homePt = LatLngPoint(homeLat, homeLon)
        val entrancePt = LatLngPoint(offsetLatNorthMeters(homeLat, 60.0), homeLon)

        assertTrue(shouldSuppressPhoneHomeParkedPinUi(offsetLatNorthMeters(homeLat, 30.0), homeLon, homeLat, homeLon))
        assertFalse(shouldSuppressPhoneHomeParkedPinUi(offsetLatNorthMeters(homeLat, 45.0), homeLon, homeLat, homeLon))
        assertFalse(shouldSuppressPhoneHomeParkedPinUi(homeLat, homeLon, null, null))

        // Near home entrance coordinate also suppresses UI
        assertTrue(isPointWithinPhoneHomeSuppressRadius(offsetLatNorthMeters(homeLat, 80.0), homeLon, homePt, entrancePt))
        // Well away from both Home and entrance stays visible
        assertFalse(isPointWithinPhoneHomeSuppressRadius(offsetLatNorthMeters(homeLat, 150.0), offsetLonEastMeters(homeLat, homeLon, 50.0), homePt, entrancePt))

        assertTrue(isCompactSlabCoverWidth(360))
        assertTrue(isCompactSlabCoverWidth(399))
        assertFalse(isCompactSlabCoverWidth(400))
        assertFalse(isCompactSlabCoverWidth(600))
    }
}
