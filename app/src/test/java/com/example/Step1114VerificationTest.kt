package com.example

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.auto.AutoViewportMetrics
import com.example.auto.TopRightAlertHudView
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.GpsLossMuteZoneEntity
import com.example.db.ImportedTrafficCameraEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.TrafficCameraEntity
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.heatmap.BackupExportMode
import com.example.heatmap.HeatmapBackupCodec
import com.example.lockout.LockoutEngine
import com.example.phone.HELP_GUIDE_TOPICS
import com.example.phone.MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE
import com.example.phone.MAX_ROAD_CONTROL_MARKER_POOL_SIZE
import com.example.phone.MAX_SABRE_DRAWABLE_CACHE_SIZE
import com.example.phone.MAX_SABRE_MARKER_POOL_SIZE
import com.example.phone.PAYPAL_DONATE_URL
import com.example.phone.PhoneNavigateMapAlertFilter
import com.example.phone.PooledRoadControlLayerState
import com.example.phone.PooledSabreLayerState
import com.example.phone.RoadControlDrawableCacheKey
import com.example.phone.SUPPORT_EMAIL
import com.example.phone.SabreDrawableCacheKey
import com.example.phone.shouldKeepPhoneMapActive
import com.example.phone.shouldPausePhoneMap
import com.example.service.NavigatorHolder
import com.example.service.TomTomRoutingClient
import com.example.state.DetectorCapabilities
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.LatLngPoint
import com.example.state.OpenRoutePlan
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RoadAlert
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.RoutingFallbackNotice
import com.example.state.SabreAlertType
import com.example.state.UnidenAlert
import com.example.uniden.RadarSessionState
import com.example.uniden.SessionManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.views.MapView
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1114VerificationTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.clearRoutingFallbackNotice()
    }

    @After
    fun tearDown() {
        RadarAppState.clearRoutingFallbackNotice()
    }

    // -------------------------------------------------------------------------
    // 11.14a-1 (F-10): Phone Map Auto-Pause / Active Gating
    // -------------------------------------------------------------------------

    @Test
    fun phoneMapPauseAndActiveGate_followLifecycleTabAndCarSession() {
        assertTrue(shouldPausePhoneMap(carSessionActive = true, isMapScreenActive = false))
        assertFalse(shouldPausePhoneMap(carSessionActive = true, isMapScreenActive = true))
        assertFalse(shouldPausePhoneMap(carSessionActive = false, isMapScreenActive = false))

        assertTrue(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = false
            )
        )
        assertFalse(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true
            )
        )
        assertFalse(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = false,
                isMapTabActive = true,
                carSessionActive = false
            )
        )
        assertFalse(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = false,
                carSessionActive = false
            )
        )
    }

    // -------------------------------------------------------------------------
    // 11.14a-2 & 11.14e: Honor-System Support & Spoiler-Free Help Guide
    // -------------------------------------------------------------------------

    @Test
    fun supportResourcesAndHelpGuide_matchEmailAndStaySpoilerFree() {
        assertEquals("radarhud@gmail.com", SUPPORT_EMAIL)
        assertTrue(PAYPAL_DONATE_URL.contains("radarhud%40gmail.com"))

        val freeNote = context.getString(R.string.first_install_free_note)
        val wizardSupportNote = context.getString(R.string.first_install_support_note, SUPPORT_EMAIL)
        val aboutSupportBody = context.getString(R.string.about_support_body)
        assertTrue(freeNote.contains("free", ignoreCase = true))
        assertTrue(wizardSupportNote.contains(SUPPORT_EMAIL))
        assertTrue(aboutSupportBody.contains("100% free", ignoreCase = true))

        val forbiddenSpoilers = listOf(
            "7-tap",
            "seven tap",
            "easter egg",
            "diagnostics",
            "debug menu",
            "secret tap"
        )
        HELP_GUIDE_TOPICS.forEach { topic ->
            val title = context.getString(topic.titleRes)
            val subtitle = context.getString(topic.subtitleRes)
            val combined = buildString {
                append(title).append('\n').append(subtitle).append('\n')
                topic.bullets.forEach { (h, b) -> append(h).append('\n').append(b).append('\n') }
            }.lowercase()
            forbiddenSpoilers.forEach { spoiler ->
                assertFalse(
                    "Spoiler token '$spoiler' leaked into Help topic ${topic.key}",
                    combined.contains(spoiler)
                )
            }
        }

        val helpStrings = listOf(
            R.string.about_help_byok_summary,
            R.string.about_help_byok_b1,
            R.string.about_help_byok_b2,
            R.string.about_help_byok_b3,
            R.string.about_help_map_road_controls_summary,
            R.string.about_help_map_road_controls_b1,
            R.string.about_help_map_road_controls_b2,
            R.string.about_help_map_road_controls_b3,
            R.string.first_install_free_note,
            R.string.first_install_support_note
        )
        helpStrings.forEach { resId ->
            val text = context.getString(resId, SUPPORT_EMAIL).lowercase()
            forbiddenSpoilers.forEach { spoiler ->
                assertFalse("Spoiler token '$spoiler' found in string resource $resId", text.contains(spoiler))
            }
        }
    }

    // -------------------------------------------------------------------------
    // 11.14a-3 (F-11): Marker & Drawable Pooling + Active Route Map Filter
    // -------------------------------------------------------------------------

    @Test
    fun roadControlAndSabreLayerPools_reuseMarkersEnforceLruCapsAndDisposeCleanly() {
        val mapView = MapView(context)
        val rcPool = PooledRoadControlLayerState()
        val m0 = rcPool.acquireMarker(0, mapView)
        val m0Again = rcPool.acquireMarker(0, mapView)
        assertSame(m0, m0Again)

        var rcCreations = 0
        for (i in 0 until (MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE + 6)) {
            val key = RoadControlDrawableCacheKey(
                controlType = RoadControlType.TRAFFIC_LIGHT,
                useDarkMap = i % 2 == 0,
                isUserLocked = false,
                isLearned = true,
                sizePx = 32 + i
            )
            val d1 = rcPool.getOrCreateDrawable(key) {
                rcCreations++
                ColorDrawable(Color.CYAN)
            }
            val d2 = rcPool.getOrCreateDrawable(key) {
                rcCreations++
                ColorDrawable(Color.MAGENTA)
            }
            assertSame(d1, d2)
        }
        assertEquals(MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE, rcPool.drawableCache.size)
        assertEquals(MAX_ROAD_CONTROL_DRAWABLE_CACHE_SIZE + 6, rcCreations)
        assertEquals(32, MAX_ROAD_CONTROL_MARKER_POOL_SIZE)

        rcPool.dispose(mapView)
        assertTrue(rcPool.pool.isEmpty())
        assertTrue(rcPool.drawableCache.isEmpty())

        val sabrePool = PooledSabreLayerState()
        val s0 = sabrePool.acquireMarker(0, mapView)
        val s0Again = sabrePool.acquireMarker(0, mapView)
        assertSame(s0, s0Again)

        for (i in 0 until (MAX_SABRE_DRAWABLE_CACHE_SIZE + 5)) {
            val key = SabreDrawableCacheKey(
                alertType = SabreAlertType.POLICE,
                subtypeBucket = "POLICE_$i",
                useDarkMap = true,
                dismissed = false,
                sizePx = 40
            )
            sabrePool.getOrCreateDrawable(key) { ColorDrawable(Color.RED) }
        }
        assertEquals(MAX_SABRE_DRAWABLE_CACHE_SIZE, sabrePool.drawableCache.size)
        assertEquals(64, MAX_SABRE_MARKER_POOL_SIZE)

        sabrePool.dispose(mapView)
        assertTrue(sabrePool.pool.isEmpty())
        assertTrue(sabrePool.drawableCache.isEmpty())
    }

    @Test
    fun phoneNavigateMapAlertFilter_stripsIdleStaleHeatmapAndUnderCarAlerts() {
        val nowMs = 1_750_000_000_000L
        val freshTsSec = (nowMs / 1_000L) - 60L
        val staleTsSec = (nowMs / 1_000L) - (PhoneNavigateMapAlertFilter.MAX_ALERT_AGE_SECONDS + 120L)
        val carPoint = LatLngPoint(34.0500, -118.2500)

        val aheadFresh = RoadAlert(
            id = "live-ahead",
            type = SabreAlertType.POLICE,
            label = "Police",
            description = "Police ahead",
            lat = 34.0530, // ~330m north
            lng = -118.2500,
            timestampSec = freshTsSec
        )
        val underCar = aheadFresh.copy(id = "under-car", lat = 34.0501)
        val staleAlert = aheadFresh.copy(id = "stale", timestampSec = staleTsSec)
        val heatmapAlert = aheadFresh.copy(id = "HEATMAP_1", source = "HEATMAP")

        assertTrue(
            PhoneNavigateMapAlertFilter.filterActiveRouteAlerts(
                isRouteInProgress = false,
                alerts = listOf(aheadFresh),
                carPoint = carPoint,
                carHeadingDeg = 0.0,
                routePoints = emptyList(),
                nowEpochMs = nowMs
            ).isEmpty()
        )

        val filtered = PhoneNavigateMapAlertFilter.filterActiveRouteAlerts(
            isRouteInProgress = true,
            alerts = listOf(aheadFresh, underCar, staleAlert, heatmapAlert),
            carPoint = carPoint,
            carHeadingDeg = 0.0,
            routePoints = emptyList(),
            nowEpochMs = nowMs
        )
        assertEquals(listOf("live-ahead"), filtered.map { it.id })
    }

    // -------------------------------------------------------------------------
    // 11.14b-1 & 11.14b-2 (F-12): Room v7 Curated vs Full Backup & Merge Precedence
    // -------------------------------------------------------------------------

    @Test
    fun heatmapBackupCodec_curatedVsFullAndThreeTierMergePrecedenceWorkSafely() {
        val now = 1_750_000_100_000L
        val kZone = AutoMuteZoneEntity(
            id = "zone-k",
            source = AlertSource.RADAR.name,
            lat = 34.0100,
            lng = -118.4100,
            radarBand = RadarBand.K.name,
            frequencyGhz = 24.150,
            origin = AutoMuteOrigin.MANUAL_HEATMAP.name
        )
        val kaZoneIllegal = AutoMuteZoneEntity(
            id = "zone-ka",
            source = AlertSource.RADAR.name,
            lat = 34.0200,
            lng = -118.4200,
            radarBand = RadarBand.KA.name,
            frequencyGhz = 34.700
        )
        val bsmAlert = AlertHistoryEntity(
            id = "bsm-1",
            source = AlertSource.RADAR.name,
            lat = 34.0300,
            lng = -118.4300,
            occurredAtMs = now,
            startedAtMs = now,
            endedAtMs = now,
            radarBand = RadarBand.K.name,
            isBsmFlagged = true
        )
        val gpsLossZone = GpsLossMuteZoneEntity(
            id = "gps-garage",
            label = "Downtown Garage",
            entryLat = 34.0400,
            entryLng = -118.4400,
            radiusMeters = 120.0
        )
        val lockedRoadControl = LearnedRoadControlEntity(
            id = "rc-locked",
            controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
            latitude = 34.0500,
            longitude = -118.4500,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true,
            lastSeenAtMs = now
        )
        val passiveRoadControl = LearnedRoadControlEntity(
            id = "rc-passive",
            controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
            latitude = 34.0600,
            longitude = -118.4600,
            status = LearnedRoadControlEntity.STATUS_CANDIDATE,
            userLocked = false,
            userDeleted = false,
            lastSeenAtMs = now
        )
        val osmCam = TrafficCameraEntity(
            id = "osm-1",
            cameraType = "SPEED_CAMERA",
            lat = 34.0700,
            lng = -118.4700,
            source = "OSM"
        )
        val sabreCam = TrafficCameraEntity(
            id = "sabre-1",
            cameraType = "RED_LIGHT_CAMERA",
            lat = 34.0800,
            lng = -118.4800,
            source = "SABRE"
        )
        val importedCam = ImportedTrafficCameraEntity(
            id = "imp-1",
            cameraType = ImportedTrafficCameraEntity.TYPE_COMBINED,
            latitude = 34.0900,
            longitude = -118.4900,
            sourceLabel = "CustomCSV"
        )

        // Curated export excludes passive road controls & OSM Overpass cameras, keeps explicit & non-OSM
        val curatedJson = HeatmapBackupCodec.encodeBackup(
            alerts = emptyList(),
            zones = listOf(kZone),
            rejected = emptyList(),
            exportedAtMs = now,
            gpsLossMuteZones = listOf(gpsLossZone),
            learnedRoadControls = listOf(lockedRoadControl, passiveRoadControl),
            trafficCameras = listOf(osmCam, sabreCam),
            importedTrafficCameras = listOf(importedCam),
            includeAutoLearnedAndCachedOsm = false
        )
        assertFalse(curatedJson.contains("tomTomApiKey"))
        assertFalse(curatedJson.contains("geminiApiKey"))
        assertFalse(curatedJson.contains("ApiKeyVault"))

        val curatedPayload = HeatmapBackupCodec.decodeBackup(curatedJson).getOrThrow()
        assertEquals(BackupExportMode.CURATED.wireValue, curatedPayload.exportMode)
        assertFalse(curatedPayload.includeAutoLearnedAndCachedOsm)
        assertEquals(1, curatedPayload.gpsLossMuteZones.size)
        assertEquals(listOf("rc-locked"), curatedPayload.learnedRoadControls.map { it.id })
        assertEquals(setOf("sabre-1", "imp-1"), curatedPayload.trafficCameras.map { it.id }.toSet())

        // Full export preserves passive road controls & OSM Overpass cameras too
        val fullJson = HeatmapBackupCodec.encodeBackup(
            alerts = listOf(bsmAlert),
            zones = listOf(kZone, kaZoneIllegal),
            rejected = emptyList(),
            exportedAtMs = now,
            gpsLossMuteZones = listOf(gpsLossZone),
            learnedRoadControls = listOf(lockedRoadControl, passiveRoadControl),
            trafficCameras = listOf(osmCam, sabreCam),
            importedTrafficCameras = listOf(importedCam),
            includeAutoLearnedAndCachedOsm = true
        )
        val fullPayload = HeatmapBackupCodec.decodeBackup(fullJson).getOrThrow()
        assertEquals(BackupExportMode.FULL.wireValue, fullPayload.exportMode)
        assertTrue(fullPayload.includeAutoLearnedAndCachedOsm)
        assertEquals(2, fullPayload.learnedRoadControls.size)
        assertEquals(3, fullPayload.trafficCameras.size)

        // Merge safety: rejects Ka mute zones and BSM alerts; routes trafficCameras vs importedTrafficCameras
        val freshImportPlan = HeatmapBackupCodec.planMergeAndDeduplicate(
            existingAlerts = emptyList(),
            existingZones = emptyList(),
            existingRejected = emptyList(),
            payload = fullPayload
        )
        assertEquals(listOf("zone-k"), freshImportPlan.newZones.map { it.id })
        assertTrue(freshImportPlan.newAlerts.isEmpty())
        assertEquals(listOf("osm-1", "sabre-1"), freshImportPlan.newTrafficCameras.map { it.id })
        assertEquals(listOf("imp-1"), freshImportPlan.newImportedTrafficCameras.map { it.id })
        assertEquals(1, freshImportPlan.newGpsLossZones.size)

        // 3-tier road control precedence:
        // 1) Local userLocked beats incoming passive at same coord
        // 2) Equal timestamp tie: incoming userDeleted beats local userLocked
        // 3) Passive CANDIDATE upgrades cleanly to incoming passive CONFIRMED + trip union
        val localLockedForTie = lockedRoadControl.copy(id = "rc-tie", latitude = 35.0, longitude = -119.0)
        val incomingDeletedAtSameTs = localLockedForTie.copy(
            id = "rc-tie-incoming",
            status = LearnedRoadControlEntity.STATUS_DISMISSED,
            userLocked = false,
            userDeleted = true,
            lastSeenAtMs = localLockedForTie.lastSeenAtMs
        )
        val localPassiveCandidate = passiveRoadControl.copy(
            id = "rc-pass",
            latitude = 35.1,
            longitude = -119.1,
            stopCount = 1,
            distinctTripIdsCsv = "t1",
            status = LearnedRoadControlEntity.STATUS_CANDIDATE,
            lastSeenAtMs = now - 10_000L
        )
        val incomingPassiveConfirmed = localPassiveCandidate.copy(
            id = "rc-pass-in",
            stopCount = 3,
            distinctTripIdsCsv = "t2",
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            lastSeenAtMs = now
        )

        val conflictJson = HeatmapBackupCodec.encodeBackup(
            alerts = emptyList(),
            zones = emptyList(),
            rejected = emptyList(),
            learnedRoadControls = listOf(
                passiveRoadControl.copy(id = "rc-passive-override", latitude = 34.0500, longitude = -118.4500),
                incomingDeletedAtSameTs,
                incomingPassiveConfirmed
            ),
            includeAutoLearnedAndCachedOsm = true
        )
        val conflictPayload = HeatmapBackupCodec.decodeBackup(conflictJson).getOrThrow()
        val conflictPlan = HeatmapBackupCodec.planMergeAndDeduplicate(
            existingAlerts = emptyList(),
            existingZones = emptyList(),
            existingRejected = emptyList(),
            payload = conflictPayload,
            existingRoadControls = listOf(lockedRoadControl, localLockedForTie, localPassiveCandidate)
        )
        val tieResolved = conflictPlan.roadControlsToUpsert.firstOrNull { it.id == "rc-tie" }
        assertNotNull(tieResolved)
        assertTrue(tieResolved!!.userDeleted)
        assertEquals(LearnedRoadControlEntity.STATUS_DISMISSED, tieResolved.status)

        val passiveUpgraded = conflictPlan.roadControlsToUpsert.firstOrNull { it.id == "rc-pass" }
        assertNotNull(passiveUpgraded)
        assertEquals(LearnedRoadControlEntity.STATUS_CONFIRMED, passiveUpgraded!!.status)
        assertEquals(3, passiveUpgraded.stopCount)
        assertEquals(setOf("t1", "t2"), passiveUpgraded.distinctTripIds())
        assertTrue(conflictPlan.roadControlsToUpsert.none { it.id == "rc-locked" })
    }

    // -------------------------------------------------------------------------
    // 11.14c-1 & 11.14c-2 (F-13): OSRM Warning-Only Fallback Notice
    // -------------------------------------------------------------------------

    @Test
    fun osrmFallbackNotice_flagsUnmetAvoidancesAndProducesMonotonicEventIds() {
        val osrmPlan = OpenRoutePlan(
            destination = RouteDestination("p1", "Work", "123 Main St", 34.05, -118.25),
            points = emptyList(),
            steps = emptyList(),
            totalDistanceMeters = 1_200,
            totalDurationSeconds = 120,
            routingProvider = TomTomRoutingClient.OSRM_FALLBACK_PROVIDER_LABEL
        )
        val tomtomPlan = osrmPlan.copy(routingProvider = "TomTom Traffic")

        assertTrue(NavigatorHolder.isOsrmFallbackPlan(osrmPlan))
        assertFalse(NavigatorHolder.isOsrmFallbackPlan(tomtomPlan))
        assertTrue(NavigatorHolder.isOsrmFallbackPlan(tomtomPlan, usedOsrmFallback = true))

        RadarAppState.updateRoutingFallbackNotice(
            isZeroKeyOsrmFallback = true,
            avoidTolls = true,
            avoidHighways = false,
            fallbackReason = RoutingFallbackNotice.REASON_NO_TOMTOM_KEY
        )
        val first = RadarAppState.routingFallbackNotice.value
        assertTrue(first.isZeroKeyOsrmFallback)
        assertTrue(first.avoidTollsUnmet)
        assertFalse(first.avoidHighwaysUnmet)
        assertTrue(first.hasUnmetAvoidance)
        assertFalse(first.hasLiveTraffic)
        assertTrue(first.routeEventId > 0L)

        // Updating without new event emits a fresh eventId when requested automatically
        RadarAppState.updateRoutingFallbackNotice(
            isZeroKeyOsrmFallback = true,
            avoidTolls = true,
            avoidHighways = true,
            fallbackReason = RoutingFallbackNotice.REASON_TOMTOM_QUOTA_OR_AUTH
        )
        val second = RadarAppState.routingFallbackNotice.value
        assertTrue(second.routeEventId > first.routeEventId)
        assertTrue(second.avoidHighwaysUnmet)

        RadarAppState.clearRoutingFallbackNotice()
        assertEquals(RoutingFallbackNotice.INACTIVE, RadarAppState.routingFallbackNotice.value)
    }

    // -------------------------------------------------------------------------
    // 11.14d-1 & 11.14d-2: Option A Radius / Heading Cone / IO Ka Ghost Tail & Badges
    // -------------------------------------------------------------------------

    @Test
    fun optionALockoutSizingAndIoGhostTail_respectModeIsolationClampAndHudBadges() {
        val customEnthusiast = RadarHudSettings(
            defaultLockoutRadiusMeters = 500, // clamps to 300
            defaultLockoutHeadingConeDeg = 10, // clamps to 20
            ioKaGhostTailDurationSec = 20 // clamps to 10
        )
        assertEquals(
            DriverModeSilo.STANDARD_DEFAULT_LOCKOUT_RADIUS_METERS,
            DriverModeSilo.effectiveDefaultLockoutRadiusMeters(DriverMode.STANDARD, customEnthusiast)
        )
        assertEquals(
            DriverModeSilo.STANDARD_DEFAULT_LOCKOUT_HEADING_CONE_DEG,
            DriverModeSilo.effectiveDefaultLockoutHeadingConeDeg(DriverMode.STANDARD, customEnthusiast)
        )
        assertEquals(
            DriverModeSilo.STANDARD_IO_KA_GHOST_TAIL_DURATION_SEC,
            DriverModeSilo.effectiveIoKaGhostTailDurationSec(DriverMode.STANDARD, customEnthusiast)
        )

        assertEquals(
            300,
            DriverModeSilo.effectiveDefaultLockoutRadiusMeters(DriverMode.ENTHUSIAST, customEnthusiast)
        )
        assertEquals(
            20,
            DriverModeSilo.effectiveDefaultLockoutHeadingConeDeg(DriverMode.ENTHUSIAST, customEnthusiast)
        )
        assertEquals(
            10,
            DriverModeSilo.effectiveIoKaGhostTailDurationSec(DriverMode.ENTHUSIAST, customEnthusiast)
        )

        val validCustom = RadarHudSettings(
            defaultLockoutRadiusMeters = 250,
            defaultLockoutHeadingConeDeg = 25,
            ioKaGhostTailDurationSec = 0
        )
        val encoded = DriverModeSilo.encodeProfileSnapshot(validCustom)
        val decoded = DriverModeSilo.decodeProfileSnapshot(encoded, RadarHudSettings())
        assertEquals(250, decoded.defaultLockoutRadiusMeters)
        assertEquals(25, decoded.defaultLockoutHeadingConeDeg)
        assertEquals(0, decoded.ioKaGhostTailDurationSec)

        // LockoutEngine honors custom radius & heading cone on directional detector, omni on R4
        val candidates = mutableListOf<LockoutEngine.LockoutCandidate>()
        var learned: com.example.state.GeoLockoutRule? = null
        val t0 = 1_750_000_000_000L
        repeat(3) { idx ->
            learned = LockoutEngine.recordCandidatePass(
                candidates = candidates,
                lat = 34.1000,
                lng = -118.3000,
                band = RadarBand.K,
                frequencyGhz = 24.150,
                bearingDeg = 90.0,
                roadName = "Test Blvd",
                sabreCorroborated = false,
                existingRules = emptyList(),
                requiredPassCount = 3,
                nowMs = t0 + idx * 150_000L,
                capabilities = DetectorCapabilities.UNIDEN_R8,
                defaultRadiusMeters = 250.0,
                headingToleranceDeg = 25.0
            )
        }
        assertNotNull(learned)
        assertEquals(250.0, learned!!.radiusMeters, 0.01)
        assertEquals(25.0, learned!!.headingToleranceDeg, 0.01)

        val r4Candidates = mutableListOf<LockoutEngine.LockoutCandidate>()
        var r4Learned: com.example.state.GeoLockoutRule? = null
        repeat(3) { idx ->
            r4Learned = LockoutEngine.recordCandidatePass(
                candidates = r4Candidates,
                lat = 34.2000,
                lng = -118.3000,
                band = RadarBand.K,
                frequencyGhz = 24.150,
                bearingDeg = 180.0,
                roadName = "Omni Rd",
                sabreCorroborated = false,
                existingRules = emptyList(),
                requiredPassCount = 3,
                nowMs = t0 + idx * 150_000L,
                capabilities = DetectorCapabilities.UNIDEN_R4,
                defaultRadiusMeters = 200.0,
                headingToleranceDeg = 30.0
            )
        }
        assertNotNull(r4Learned)
        assertFalse(r4Learned!!.matchHeading)

        // SessionManager honors 0s Off vs 10s Ghost Tail hold
        val sessionManager = SessionManager()
        val ioKaHit = UnidenAlert(
            id = "ka-1",
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            signalBars = 6,
            direction = RadarDirection.FRONT,
            isMuted = false,
            timestampMs = 1_000L
        )
        sessionManager.setGhostTailDurationMs(0L)
        val activeWithOff = sessionManager.onPacket(ioKaHit, nowMs = 1_000L)
        assertEquals(RadarSessionState.ACTIVE, activeWithOff.state)
        val afterDropOff = sessionManager.onPacket(null, nowMs = 1_800L)
        assertEquals(RadarSessionState.IDLE, afterDropOff.state)

        sessionManager.reset()
        sessionManager.setGhostTailDurationMs(10_000L)
        sessionManager.onPacket(ioKaHit.copy(timestampMs = 10_000L), nowMs = 10_000L)
        val enterGhost = sessionManager.onPacket(null, nowMs = 10_800L)
        assertEquals(RadarSessionState.GHOST_TAIL, enterGhost.state)
        assertTrue(enterGhost.ghostTailRemainingSec in 9..10)
        val atNineSec = sessionManager.tick(nowMs = 19_800L)
        assertEquals(RadarSessionState.GHOST_TAIL, atNineSec.state)
        assertEquals(1, atNineSec.ghostTailRemainingSec)
        val expiredAtTen = sessionManager.tick(nowMs = 20_801L)
        assertEquals(RadarSessionState.IDLE, expiredAtTen.state)

        // HUD IO HIT • Xs / IO • Xs badge parity and 0s Off suppression
        assertEquals("IO HIT • 8s", TopRightAlertHudView.formatIoGhostTailFullLabel(8, 10))
        assertEquals("IO • 10s", TopRightAlertHudView.formatIoGhostTailCompactLabel(10, 10))
        assertEquals("", TopRightAlertHudView.formatIoGhostTailFullLabel(5, 0))
        assertEquals("", TopRightAlertHudView.formatIoGhostTailCompactLabel(0, 6))
    }

    // -------------------------------------------------------------------------
    // Core Guardrails Sanity Assertions
    // -------------------------------------------------------------------------

    @Test
    fun strictGuardrails_applicationIdKaLaserPopProtectionAndAaClearancesHold() {
        assertEquals("com.aistudio.radarhud.v8k2m", BuildConfig.APPLICATION_ID)
        assertEquals(Build.VERSION_CODES.BAKLAVA, 36)

        assertFalse(AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(RadarBand.KA))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(RadarBand.LASER))
        assertFalse(AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(RadarBand.POP))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(RadarBand.K))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(RadarBand.X))
        assertTrue(AutoMuteIntelligenceEngine.isRadarBandEligibleForGeofenceMute(RadarBand.MRCD))

        // 68dp ActionStrip clearance (56dp button + 12dp gap) and >= 8dp right-rail gap
        val topLeftActionStripDp =
            AutoViewportMetrics.TOP_LEFT_LAYERS_BUTTON_WIDTH_DP +
                AutoViewportMetrics.TOP_LEFT_LAYERS_BUTTON_GAP_DP
        assertEquals(68f, topLeftActionStripDp, 0.01f)
        assertTrue(AutoViewportMetrics.RIGHT_ALERT_RAIL_GAP_DP >= 8f)

        val metrics = AutoViewportMetrics.compute(
            surfaceWidthPx = 1280,
            surfaceHeightPx = 720,
            surfaceDpi = 160,
            visibleArea = Rect(68, 8, 1212, 712),
            stableArea = Rect(0, 0, 1280, 720)
        )
        val railClearedMargin = metrics.computeRightAlertRightMarginPx(
            actionRailLeftPx = 1200,
            actionRailWidthPx = 60,
            isRailVisible = true
        )
        assertTrue(railClearedMargin >= 78)
    }
}
