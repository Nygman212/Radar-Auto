package com.example

import android.content.ContextWrapper
import com.example.db.AlertDatabaseRepository
import com.example.phone.DiagnosticsHealthItem
import com.example.phone.DiagnosticsSystemSnapshot
import com.example.phone.buildRoadControlCacheHealthItem
import com.example.service.AddressDisplayFormatter
import com.example.service.BackgroundPollingCoordinator
import com.example.service.ExternalRoadControlNode
import com.example.service.IgnoredStopSignEntry
import com.example.service.LOCAL_CORE_ROAD_CONTROL_RADIUS_MI
import com.example.service.NavigatorHolder
import com.example.service.OsmRefreshThrottleSnapshot
import com.example.service.OverpassRoadControlProvider
import com.example.service.RadarForegroundService
import com.example.service.ResolvedRoadControl
import com.example.service.RoadControlFetchRequest
import com.example.service.RoadControlFetchResult
import com.example.service.RoadControlLearningEngine
import com.example.service.RoadControlSourceProvider
import com.example.service.SpeedLimitProvider
import com.example.service.sanitizeRoadControlRadiusMi
import com.example.state.LatLngPoint
import com.example.state.LearnedRoadControl
import com.example.state.ManeuverDirection
import com.example.state.OpenRouteStep
import com.example.state.RadarAppState
import com.example.state.RoadControlCacheSyncState
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-JVM JUnit 4 verification suite for Step 120.11.21.10 Final (Build 120 Road-Test Hotfixes).
 *
 * Strictly zero Robolectric and zero unmocked Android framework static initializers
 * (`Overlay.<clinit>`, `android.graphics.Rect`, `Paint`, `Bitmap`).
 */
class Step112110VerificationTest {

    private fun destPoint(origin: LatLngPoint, bearingDeg: Double, distanceMeters: Double): LatLngPoint {
        val earthRadiusMeters = 6_371_000.0
        val angularDist = distanceMeters / earthRadiusMeters
        val brng = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(origin.lat)
        val lon1 = Math.toRadians(origin.lng)
        val lat2 = asin(
            sin(lat1) * cos(angularDist) +
                cos(lat1) * sin(angularDist) * cos(brng)
        )
        val lon2 = lon1 + atan2(
            sin(brng) * sin(angularDist) * cos(lat1),
            cos(angularDist) - sin(lat1) * sin(lat2)
        )
        return LatLngPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateMethod.invoke(unsafe, clazz) as T
    }

    // =========================================================================
    // Vectors 1A-1C ([AUD-120-01]): Two-Tier 7 mi Local-Core Overpass Fetch,
    // 15 min Upgrade Cooldown & Zero-Stop-Sign Partial-Response Guard
    // =========================================================================

    @Test
    fun aud120_01_twoTier7MiLocalCoreOverpassFetch_15MinUpgradeCooldown_andZeroStopSignPartialResponseGuard() {
        // Vector 1A: Two-tier fetch radius planner
        assertEquals(7, LOCAL_CORE_ROAD_CONTROL_RADIUS_MI)
        assertEquals(15 * 60_000L, RoadControlLearningEngine.LOCAL_CORE_REFRESH_UPGRADE_RETRY_COOLDOWN_MS)
        assertEquals(
            listOf(7, 25),
            RoadControlLearningEngine.resolveTwoTierRoadControlFetchRadiiMi(
                requestedRadiusMi = 25,
                isManualRetry = false,
                cachedStopSignCount = 0,
                consecutiveFailures = 0
            )
        )
        assertEquals(
            listOf(10),
            RoadControlLearningEngine.resolveTwoTierRoadControlFetchRadiiMi(
                requestedRadiusMi = 10,
                isManualRetry = false,
                cachedStopSignCount = 0,
                consecutiveFailures = 0
            )
        )

        // Vector 1B: 7 mi (14x14 mi) local-core bbox when allowLocalCoreRadius = true vs 10 mi snap when false
        assertEquals(10, sanitizeRoadControlRadiusMi(8))
        val centerLat = 41.01729
        val centerLon = -73.77394
        val localCoreQuery = OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = centerLat,
            centerLon = centerLon,
            radiusMiles = 7,
            timeoutSec = 15,
            allowLocalCoreRadius = true
        )
        val disallowedCoreQuery8 = OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = centerLat,
            centerLon = centerLon,
            radiusMiles = 8,
            timeoutSec = 15,
            allowLocalCoreRadius = false
        )
        val regional10Query = OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = centerLat,
            centerLon = centerLon,
            radiusMiles = 10,
            timeoutSec = 15,
            allowLocalCoreRadius = false
        )
        assertEquals(regional10Query, disallowedCoreQuery8)
        assertFalse(localCoreQuery == regional10Query)

        val coreBbox = localCoreQuery.substringAfter("node[\"highway\"=\"traffic_signals\"](").substringBefore(");")
        val coreCoords = coreBbox.split(",").map { it.toDouble() }
        assertEquals(4, coreCoords.size)
        // 7 mi radius => latDelta = (7 * 1.609344) / 111.132 = 0.10137 deg => 14 mi span ~0.20274 deg
        val latSpanDeg = coreCoords[2] - coreCoords[0]
        assertEquals(2.0 * (7.0 * 1.609344 / 111.132), latSpanDeg, 0.0002)

        // Vector 1C: preserveExistingStopSignsOnZeroIncoming + Tier 1 (7 mi) rescue on Tier 2 (25 mi) failure + 15 min upgrade cooldown
        val stopProspect = ExternalRoadControlNode(
            id = "osm_stop_prospect",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 41.02310,
            longitude = -73.77090,
            roadName = "Prospect St"
        )
        val lightLexington = ExternalRoadControlNode(
            id = "osm_light_lexington",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = 41.02450,
            longitude = -73.76950,
            roadName = "S Lexington Ave"
        )
        val lightMapleOnly = ExternalRoadControlNode(
            id = "osm_light_maple",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = 41.02820,
            longitude = -73.76310,
            roadName = "Maple Ave"
        )

        val mergedPreservingStops = RoadControlLearningEngine.mergeExternalRoadControlNodes(
            existing = listOf(stopProspect, lightLexington),
            incoming = listOf(lightMapleOnly),
            replaceExisting = true,
            preserveExistingStopSignsOnZeroIncoming = true
        )
        assertEquals(1, mergedPreservingStops.count { it.controlType == RoadControlType.STOP_SIGN })
        assertEquals(setOf("osm_stop_prospect", "osm_light_maple"), mergedPreservingStops.map { it.id }.toSet())

        val previousPublishedControls = RadarAppState.cachedOsmRoadControls.value
        val previousDiagSnapshot = RoadControlLearningEngine.latestCacheDiagnosticsSnapshot
        try {
            val recordedRequests = ArrayList<RoadControlFetchRequest>()
            val fakeProvider = object : RoadControlSourceProvider {
                override val providerId: String = "fake_overpass"
                override val displayName: String = "Fake Overpass"
                override val requiresApiKey: Boolean = false

                override suspend fun fetchRoadControls(request: RoadControlFetchRequest): RoadControlFetchResult {
                    recordedRequests.add(request)
                    return if (request.radiusMiles == 7 && request.allowLocalCoreRadius) {
                        RoadControlFetchResult(
                            success = true,
                            nodes = listOf(stopProspect, lightLexington),
                            providerId = providerId,
                            endpointUsed = "https://ovp.dresel.systems/api-na/interpreter",
                            fetchedAtMs = 1_000_000L
                        )
                    } else {
                        RoadControlFetchResult(
                            success = false,
                            nodes = emptyList(),
                            providerId = providerId,
                            errorMessage = "HTTP 504 Gateway Timeout on 25 mi tier",
                            fetchedAtMs = 1_000_000L
                        )
                    }
                }
            }

            val dummyContext = allocateWithoutConstructor(ContextWrapper::class.java)
            val dummyRepo = allocateWithoutConstructor(AlertDatabaseRepository::class.java)
            val engine = RoadControlLearningEngine(
                context = dummyContext,
                repository = dummyRepo,
                sourceProvider = fakeProvider
            )

            val syncNowMs = 1_000_000L
            val syncResult = runBlocking {
                engine.refreshRoadControls(
                    centerLat = centerLat,
                    centerLon = centerLon,
                    radiusMiles = 25,
                    nowMs = syncNowMs,
                    replaceExisting = false,
                    isManualRetry = false
                )
            }
            assertTrue(syncResult.success)
            assertEquals(
                listOf(7 to true, 25 to false),
                recordedRequests.map { it.radiusMiles to it.allowLocalCoreRadius }
            )
            assertEquals(
                setOf("osm_stop_prospect", "osm_light_lexington"),
                engine.currentCachedExternalNodes().map { it.id }.toSet()
            )
            assertEquals(
                setOf("osm_stop_prospect", "osm_light_lexington"),
                RadarAppState.cachedOsmRoadControls.value.map { it.id }.toSet()
            )

            // Opportunistic 7 mi -> 25 mi upgrade retries are throttled inside 15 min cooldown
            val anchorPt = LatLngPoint(centerLat, centerLon)
            val tier1SuccessSnapshot = OsmRefreshThrottleSnapshot(
                anchor = anchorPt,
                refreshedAtMs = syncNowMs,
                radiusMi = 7
            )
            assertFalse(
                RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                    currentPoint = anchorPt,
                    sanitizedRadiusMi = 25,
                    nowMs = syncNowMs + (14 * 60_000L),
                    lastSuccess = tier1SuccessSnapshot,
                    lastFailureAtMs = 0L,
                    consecutiveFailures = 0
                )
            )
            assertTrue(
                RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                    currentPoint = anchorPt,
                    sanitizedRadiusMi = 25,
                    nowMs = syncNowMs + RoadControlLearningEngine.LOCAL_CORE_REFRESH_UPGRADE_RETRY_COOLDOWN_MS,
                    lastSuccess = tier1SuccessSnapshot,
                    lastFailureAtMs = 0L,
                    consecutiveFailures = 0
                )
            )
        } finally {
            RadarAppState.updateCachedOsmRoadControls(previousPublishedControls)
            RoadControlLearningEngine.latestCacheDiagnosticsSnapshot = previousDiagSnapshot
        }
    }

    // =========================================================================
    // Vectors 2A-2B ([AUD-120-02]): 12.5 m Turn/Ramp Forward-Ray Stop-Sign
    // Rescue vs 7.5 m Mid-Block Side-Street Cap
    // =========================================================================

    @Test
    fun aud120_02_turnApproach12_5mForwardRayStopSignRescue_vs7_5mMidBlockSideStreetCap() {
        assertEquals(12.5, RoadControlLearningEngine.EXTERNAL_OSM_TURN_OR_RAMP_RAY_MAX_LATERAL_METERS, 1e-6)
        assertEquals(
            12.5,
            RoadControlLearningEngine.resolveActiveNavStopSignRayMaxLateralMeters(
                baseMaxLateralMeters = 7.5,
                isExternalOsmStopSign = true,
                isTurnApproachOrRampCorridor = true
            ),
            1e-6
        )
        assertEquals(
            7.5,
            RoadControlLearningEngine.resolveActiveNavStopSignRayMaxLateralMeters(
                baseMaxLateralMeters = 7.5,
                isExternalOsmStopSign = true,
                isTurnApproachOrRampCorridor = false
            ),
            1e-6
        )

        // Vector 2A: 3-point Prospect St (50 deg NE) -> S Lexington Ave (320 deg NW, 90 deg left turn)
        val turnVertex = LatLngPoint(41.02310, -73.77090)
        val routeStart = destPoint(turnVertex, 230.0, 120.0)
        val routeAfterLeftTurn = destPoint(turnVertex, 320.0, 120.0)
        val turnRoutePoints = listOf(routeStart, turnVertex, routeAfterLeftTurn)

        val carOnProspect = destPoint(turnVertex, 230.0, 55.0)
        val chord18mUpstream = destPoint(turnVertex, 230.0, 18.0)
        val beveledCornerStopPt = destPoint(chord18mUpstream, 140.0, 10.2) // 10.2 m lateral, 18 m upstream of vertex

        val prospectTurnStop = ResolvedRoadControl(
            id = "osm_stop_prospect_corner",
            controlType = RoadControlType.STOP_SIGN,
            latitude = beveledCornerStopPt.lat,
            longitude = beveledCornerStopPt.lng,
            headingDeg = null,
            roadName = "Prospect St",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        assertTrue(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = prospectTurnStop,
                carPt = carOnProspect,
                routePoints = turnRoutePoints,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Vermont Ave", // even with stale previous street name
                carHeadingDeg = 50.0
            )
        )

        // Vector 2B: Straight mid-block 2-point corridor with no upcoming turn within 35 m -> 9.0 m lateral rejected
        val straightStart = LatLngPoint(41.02200, -73.77200)
        val straightEnd = destPoint(straightStart, 50.0, 260.0)
        val straightRoutePoints = listOf(straightStart, straightEnd)
        val midBlockCarPt = destPoint(straightStart, 50.0, 40.0)
        val midBlockChordPt = destPoint(straightStart, 50.0, 85.0)
        val sideStreetStop9mPt = destPoint(midBlockChordPt, 140.0, 9.0)

        val midBlockSideStreetStop = ResolvedRoadControl(
            id = "osm_stop_midblock_9m",
            controlType = RoadControlType.STOP_SIGN,
            latitude = sideStreetStop9mPt.lat,
            longitude = sideStreetStop9mPt.lng,
            headingDeg = null,
            roadName = "Prospect St",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )
        assertFalse(
            RoadControlLearningEngine.shouldDisplayRoadControlOnActiveRoute(
                control = midBlockSideStreetStop,
                carPt = midBlockCarPt,
                routePoints = straightRoutePoints,
                requestedCorridorMeters = 25.0,
                activeRouteRoadName = "Prospect St",
                carHeadingDeg = 50.0
            )
        )
    }

    // =========================================================================
    // Vectors 3A-3B ([AUD-120-03]): 2-Strike Block-3 7.5 m Gate, Schema v2
    // Quarantine & <= 2.5 mph Full-Stop Redemption
    // =========================================================================

    @Test
    fun aud120_03_twoStrikeBlock3_7_5mAndSignalGate_schemaV2Quarantine_andFullStopRedemption() {
        assertEquals(7.5, RoadControlLearningEngine.TWO_STOP_SIGN_VALID_STOP_MAX_SPEED_MPH, 1e-6)
        assertEquals(2.5, RoadControlLearningEngine.TWO_STOP_SIGN_FULL_STOP_REDEEM_MAX_SPEED_MPH, 1e-6)
        assertEquals(2, RoadControlLearningEngine.IGNORED_STOP_SIGNS_SCHEMA_VERSION)

        // Vector 3A: Un-surfaced side-street STOP_SIGN at 11.0 m cross-track OR <= 28.0 m of TRAFFIC_LIGHT
        //            arms 0 observations and records 0 strikes at speedMph = 21.0
        val corridorStart = LatLngPoint(41.02400, -73.77000)
        val corridorEnd = destPoint(corridorStart, 0.0, 300.0)
        val routePoints = listOf(corridorStart, corridorEnd)
        val carPt = destPoint(corridorStart, 0.0, 60.0)

        val sideStop11mPt = destPoint(destPoint(corridorStart, 0.0, 100.0), 90.0, 11.0)
        val onCorridorSignalPt = destPoint(corridorStart, 0.0, 110.0)
        val stopNearSignalPt = destPoint(corridorStart, 0.0, 122.0) // 12 m from signal (<= 28.0 m)

        val externalNodes = listOf(
            ExternalRoadControlNode(
                id = "side_stop_11m",
                controlType = RoadControlType.STOP_SIGN,
                latitude = sideStop11mPt.lat,
                longitude = sideStop11mPt.lng,
                roadName = "Oakwood Ave"
            ),
            ExternalRoadControlNode(
                id = "junction_signal",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = onCorridorSignalPt.lat,
                longitude = onCorridorSignalPt.lng,
                roadName = "S Lexington Ave"
            ),
            ExternalRoadControlNode(
                id = "subordinate_stop_near_signal",
                controlType = RoadControlType.STOP_SIGN,
                latitude = stopNearSignalPt.lat,
                longitude = stopNearSignalPt.lng,
                roadName = "S Lexington Ave"
            )
        )

        val (evalApproach, obsApproach) = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = emptyList(),
            activeObservations = emptyMap(),
            surfacedUpcomingControls = emptyList(),
            externalNodes = externalNodes,
            localOverrides = emptyList(),
            carPt = carPt,
            carHeadingDeg = 0.0,
            speedMph = 21.0,
            routePoints = routePoints,
            nowMs = 50_000L,
            activeRouteRoadName = "S Lexington Ave"
        )
        assertTrue(obsApproach.isEmpty())
        assertTrue(evalApproach.updatedEntries.isEmpty())
        assertFalse(evalApproach.changed)

        val carPastPt = destPoint(corridorStart, 0.0, 145.0)
        val (evalPast, obsPast) = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = evalApproach.updatedEntries,
            activeObservations = obsApproach,
            surfacedUpcomingControls = emptyList(),
            externalNodes = externalNodes,
            localOverrides = emptyList(),
            carPt = carPastPt,
            carHeadingDeg = 0.0,
            speedMph = 21.0,
            routePoints = routePoints,
            nowMs = 54_000L,
            activeRouteRoadName = "S Lexington Ave"
        )
        assertTrue(obsPast.isEmpty())
        assertTrue(evalPast.updatedEntries.isEmpty())
        assertFalse(evalPast.changed)

        // Vector 3B: Pre-120 schema v1 quarantine, schema v2 round-trip, and <= 2.5 mph full-stop redemption
        val tempDir = Files.createTempDirectory("step112110_ignored_stops").toFile()
        try {
            val sidecarFile = File(tempDir, RoadControlLearningEngine.IGNORED_STOP_SIGNS_FILENAME)
            val pre120V1Json = """
                {"version":1,"entries":[{"nodeId":"legacy_stop_1","lat":41.0231,"lon":-73.7709,"headingDeg":50.0,"passCount":2,"firstPassAtMs":1000,"lastPassAtMs":2000,"ignored":true}]}
            """.trimIndent()
            sidecarFile.writeText(pre120V1Json, StandardCharsets.UTF_8)
            assertTrue(RoadControlLearningEngine.loadIgnoredStopSigns(sidecarFile).isEmpty())

            val redeemedStopPt = destPoint(corridorStart, 0.0, 180.0)
            val confirmedV2Entry = IgnoredStopSignEntry(
                nodeId = "confirmed_v2_stop",
                latitude = redeemedStopPt.lat,
                longitude = redeemedStopPt.lng,
                headingDeg = 0.0,
                passCount = 2,
                firstPassAtMs = 10_000L,
                lastPassAtMs = 45_000L,
                ignored = true
            )
            assertTrue(RoadControlLearningEngine.saveIgnoredStopSigns(sidecarFile, listOf(confirmedV2Entry)))
            val loadedV2 = RoadControlLearningEngine.loadIgnoredStopSigns(sidecarFile)
            assertEquals(1, loadedV2.size)
            assertEquals("confirmed_v2_stop", loadedV2.first().nodeId)
            assertTrue(loadedV2.first().isConfirmedIgnored)

            // Stopping at speedMph = 0.0 (<= 2.5 mph) within 12.0 m along matching heading redeems the entry
            val stoppedCar12mBefore = destPoint(redeemedStopPt, 180.0, 12.0)
            val (redeemEval, _) = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
                existingEntries = loadedV2,
                activeObservations = emptyMap(),
                surfacedUpcomingControls = emptyList(),
                externalNodes = emptyList(),
                localOverrides = emptyList(),
                carPt = stoppedCar12mBefore,
                carHeadingDeg = 2.0,
                speedMph = 0.0,
                routePoints = routePoints,
                nowMs = 90_000L
            )
            assertTrue(redeemEval.changed)
            assertTrue(redeemEval.updatedEntries.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // =========================================================================
    // Vector 4A ([AUD-120-04]): system_snapshot.txt OSM Road Control Cache Health Line
    // =========================================================================

    @Test
    fun aud120_04_systemSnapshotFormatsOsmRoadControlCacheHealthLine() {
        val syncState = RoadControlCacheSyncState(
            isSyncing = false,
            cachedTrafficLightCount = 42,
            cachedStopSignCount = 118,
            lastSyncEpochMs = 1_767_200_000_000L,
            lastProviderName = "OpenStreetMap Overpass",
            lastError = null
        )
        val lockedLearnedPin = LearnedRoadControl(
            id = "locked_pin_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 41.0231,
            longitude = -73.7709,
            headingDeg = 50.0,
            roadName = "Prospect St",
            stopCount = 1,
            passThroughCount = 0,
            avgStopDurationMs = 3_000L,
            distinctTripCount = 1,
            status = RoadControlStatus.CONFIRMED,
            createdAtMs = 1_767_100_000_000L,
            lastSeenAtMs = 1_767_150_000_000L,
            userLocked = true,
            userDeleted = false
        )
        val roadControlItem = buildRoadControlCacheHealthItem(
            syncState = syncState,
            cachedOsmControls = emptyList(),
            learnedControls = listOf(lockedLearnedPin),
            ignoredConfirmedCount = 2,
            ignoredPendingCount = 1,
            rawCachedTrafficLightCount = 42,
            rawCachedStopSignCount = 118,
            radiusMiles = 25,
            weeklyWifiEnabled = true,
            showRoadControlsEnabled = true,
            nowMs = 1_767_200_060_000L
        )
        val okStub = DiagnosticsHealthItem(label = "Stub", value = "OK", isOk = true)
        val snapshot = DiagnosticsSystemSnapshot(
            capturedAtMs = 1_767_200_060_000L,
            versionName = "120.11.21.10",
            versionCode = 120,
            applicationId = "com.aistudio.radarhud.v8k2n",
            locationModeItem = okStub,
            bluetoothPermItem = okStub,
            notificationsPermItem = okStub,
            microphonePermItem = okStub,
            radarHudBatteryItem = okStub,
            wzSabreBatteryItem = okStub,
            aaSessionItem = okStub,
            aaSurfaceSync3GateItem = okStub,
            activeVehicleItem = okStub,
            clusterTbtModeItem = okStub,
            lastTripUpdateItem = okStub,
            gpsAccuracyFixItem = okStub,
            coldStartAltGateItem = okStub,
            barometerSensorItem = okStub,
            linearAccelCalibItem = okStub,
            fifoBufferUsageItem = okStub,
            tomTomApiItem = okStub,
            firebaseAppCheckItem = okStub,
            tileCacheSummaryItem = okStub,
            tileCacheTtlSavingsItem = okStub,
            trafficCameraCacheItem = okStub,
            bleSummaryLine = "Disconnected",
            sabreSummaryLine = "Idle",
            aiCopilotModelId = "gemini-2.5-flash",
            aiTaggingModelId = "gemini-2.5-flash-lite",
            roadControlCacheItem = roadControlItem
        )
        val report = snapshot.formatFullSystemSnapshotReport()
        assertTrue(
            report.contains(
                "- OSM Road Control Cache: [OK] TL 42 • STOP 118 • Total 160 • Ignored 2 (Pending 1) • Learned 1 (Locked 1) • Radius 25 mi"
            )
        )
    }

    // =========================================================================
    // Vectors 5A-5B ([AUD-120-05]): Mid-Drive [REROUTE] Current-Street Authority
    // & Non-DEPART steps[0] Non-Leakage
    // =========================================================================

    @Test
    fun aud120_05_midDriveRerouteCurrentStreetAuthority_andNonDepartStep0NonLeakage() {
        // Vector 5A: On-corridor entered leg "S Lexington Ave" overrides stale "Prospect St",
        //            and mid-drive reroute overrides route-start hold
        assertEquals(
            "S Lexington Ave",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Prospect St",
                activeStepRoadName = "Maple Ave",
                isHighway = false,
                passedManeuverVertex = false,
                enteredLegRoadName = "S Lexington Ave",
                onActiveRouteCorridor = true,
                hasLockedOrArrivalHold = false
            )
        )
        val rerouteCorridor = listOf(
            LatLngPoint(41.02310, -73.77090),
            LatLngPoint(41.02650, -73.76850)
        )
        assertEquals(
            "S Lexington Ave",
            RadarForegroundService.resolveUnstuckLiveLegRoadNameForControlEval(
                routePoints = rerouteCorridor,
                isActiveNavigation = true,
                enteredLegRoadName = "S Lexington Ave",
                activeNavCurrentRoad = "S Lexington Ave",
                navStepRoadName = "Maple Ave",
                currentRoadName = "Prospect St",
                lastKnownStreet = "Prospect St",
                hasLockedOrRouteStartHold = true,
                isMidDriveReroute = true
            )
        )

        // Vector 5B: Non-DEPART steps[0] (routeOffsetMeters = 420, RIGHT onto Maple Ave) returns null
        //            at activeStepIndex = 0; Build 119 fix1 Martine Ave preservation stays intact
        val nonDepartFirstStep = OpenRouteStep(
            instruction = "Turn right onto Maple Ave",
            roadName = "Maple Ave",
            maneuverLat = 41.0265,
            maneuverLng = -73.7685,
            distanceMeters = 420,
            durationSeconds = 45,
            maneuverDirection = ManeuverDirection.RIGHT,
            routeOffsetMeters = 420
        )
        assertNull(
            NavigatorHolder.resolveEnteredRouteLegRoadName(
                steps = listOf(nonDepartFirstStep),
                activeStepIndex = 0
            )
        )
        assertEquals(
            "Martine Ave",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Martine Ave",
                activeStepRoadName = "I-287 E",
                isHighway = false,
                passedManeuverVertex = true,
                enteredLegRoadName = null,
                regimeUnstickTriggered = true,
                onActiveRouteCorridor = true
            )
        )
    }

    // =========================================================================
    // Vectors 6A-6B ([AUD-120-06]): < 5 mph "3 Oakwood Avenue" Active-Corridor
    // Side-Street Hijack Guard
    // =========================================================================

    @Test
    fun aud120_06_lowSpeed3OakwoodAvenueActiveCorridorSideStreetHijackGuard() {
        // Vector 6A: Rejects "3 Oakwood Avenue" at 3.2 mph on active route corridor both with
        //            activeNavStepRoadName = "S Lexington Ave" and with activeNavStepRoadName = null (DEPART-less reroute leg)
        assertFalse(
            SpeedLimitProvider.shouldAcceptMovingStreetCandidate(
                candidateRoadName = "3 Oakwood Avenue",
                currentCommittedRoadName = "S Lexington Ave",
                currentSpeedMph = 3.2,
                vehicleHeadingDeg = 334.0,
                committedRoadHeadingDeg = 334.0,
                activeNavStepRoadName = "S Lexington Ave",
                isOnActiveRouteCorridor = true
            )
        )
        assertFalse(
            SpeedLimitProvider.shouldAcceptMovingStreetCandidate(
                candidateRoadName = "3 Oakwood Avenue",
                currentCommittedRoadName = "S Lexington Ave",
                currentSpeedMph = 3.2,
                vehicleHeadingDeg = 334.0,
                committedRoadHeadingDeg = 334.0,
                activeNavStepRoadName = null,
                isOnActiveRouteCorridor = true
            )
        )

        // Vector 6B: Single-candidate TomTom reverse-geocode "3 Oakwood Avenue" (25 MPH) during
        //            Active Nav on "S Lexington Ave" (3.2 mph, 334 deg) preserves limitMph = 25
        //            while rejecting street hijack (source == "REJECTED_PARALLEL_STREET", roadName == null)
        val singleOakwoodJson = """
            {
              "addresses": [
                {
                  "address": {
                    "streetNumber": "3",
                    "streetName": "Oakwood Avenue",
                    "streetNameAndNumber": "3 Oakwood Avenue",
                    "municipality": "White Plains",
                    "countrySubdivisionCode": "NY",
                    "speedLimit": "25 MPH"
                  }
                }
              ]
            }
        """.trimIndent()
        val provider = SpeedLimitProvider()
        val resolved = provider.parseTomTomReverseGeocodeJson(
            rawJson = singleOakwoodJson,
            currentSpeedMph = 3.2,
            isHighwayContext = false,
            currentCommittedRoadName = "S Lexington Ave",
            expectedRouteRoadName = "S Lexington Ave",
            vehicleHeadingDeg = 334.0,
            committedRoadHeadingDeg = 334.0,
            previousLimitMph = 25,
            isActiveNavigation = true,
            isOnActiveRouteCorridor = true,
            distanceToDestinationMeters = 950.0
        )
        assertEquals(25, resolved.limitMph)
        assertEquals("REJECTED_PARALLEL_STREET", resolved.source)
        assertNull(resolved.roadName)

        // Also holds on DEPART-less reroute leg where expectedRouteRoadName is null but currentCommittedRoadName is "S Lexington Ave"
        val resolvedDepartless = provider.parseTomTomReverseGeocodeJson(
            rawJson = singleOakwoodJson,
            currentSpeedMph = 3.2,
            isHighwayContext = false,
            currentCommittedRoadName = "S Lexington Ave",
            expectedRouteRoadName = null,
            vehicleHeadingDeg = 334.0,
            committedRoadHeadingDeg = 334.0,
            previousLimitMph = 25,
            isActiveNavigation = true,
            isOnActiveRouteCorridor = true,
            distanceToDestinationMeters = 950.0
        )
        assertEquals(25, resolvedDepartless.limitMph)
        assertEquals("REJECTED_PARALLEL_STREET", resolvedDepartless.source)
        assertNull(resolvedDepartless.roadName)
    }

    // =========================================================================
    // Vector 7A ([AUD-120-07]): 1-Frame Perpendicular "S Broadway" Cross-Street Flash Guard
    // =========================================================================

    @Test
    fun aud120_07_oneFramePerpendicularSBroadwayCrossStreetFlashGuard() {
        assertFalse(
            BackgroundPollingCoordinator.shouldAllowPolledRoadNameOverwrite(
                currentRoadName = "Maple Ave",
                candidateRoadName = "S Broadway",
                speedMph = 18.0,
                isActiveNav = true,
                handledByServiceDebounce = true
            )
        )
        assertFalse(
            BackgroundPollingCoordinator.shouldAllowPolledRoadNameOverwrite(
                currentRoadName = "Maple Ave",
                candidateRoadName = "S Broadway",
                speedMph = 18.0,
                isActiveNav = true,
                resolvedSource = "REJECTED_PARALLEL_STREET",
                handledByServiceDebounce = false
            )
        )

        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        val evaluated = debouncer.evaluate(
            currentStreet = "Maple Ave",
            candidateStreet = "S Broadway",
            speedMph = 18.0,
            lat = 41.0282,
            lng = -73.7631,
            bearingDeg = 92.0,
            nowMs = 10_000L,
            activeRouteLegBearingDeg = 90.0,
            committedStreetBearingDeg = 90.0,
            isActiveNav = true
        )
        assertEquals("Maple Ave", evaluated)
    }

    // =========================================================================
    // Vectors 8A-8B ([AUD-120-08]): Mode-Agnostic > 75.0 m House-Number Origin
    // Expiry & 980 m END TRIP Cleanup
    // =========================================================================

    @Test
    fun aud120_08_modeAgnosticBeyond75mHouseNumberExpiry_and980mEndTripCleanup() {
        // Vector 8A: Record "3 Oakwood Avenue" at (41.02520, -73.76810) during Active Nav
        val oakwoodOriginLat = 41.02520
        val oakwoodOriginLon = -73.76810
        val midDriveLat = 41.02900
        val midDriveLon = -73.76217
        val westchesterLat = 41.03150
        val westchesterLon = -73.75950

        val tracker = AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker()
        tracker.recordAnchor(
            address = "3 Oakwood Avenue",
            originLat = oakwoodOriginLat,
            originLon = oakwoodOriginLon,
            nowMs = 1_000L
        )
        assertTrue(tracker.isCurrentAnchorInvalidatedAt(midDriveLat, midDriveLon))
        assertTrue(tracker.isCurrentAnchorInvalidatedAt(westchesterLat, westchesterLon))

        assertEquals(
            "Oakwood Avenue",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "3 Oakwood Avenue",
                speedMph = 19.0,
                isActiveNavigation = true,
                originLat = oakwoodOriginLat,
                originLon = oakwoodOriginLon,
                currentLat = midDriveLat,
                currentLon = midDriveLon
            )
        )
        assertFalse(
            RadarForegroundService.shouldPreserveNumberedRoadOverUnnumberedSnap(
                currentRoadName = "3 Oakwood Ave",
                candidateRoadName = "Oakwood Ave",
                speedMph = 4.0,
                isActiveNavigation = true,
                isOriginInvalidated = true
            )
        )

        // END TRIP at The Westchester (980 m from origin, speedMph = 0.0) clears stale numbered street
        val endTripCleanup = RadarForegroundService.evaluatePostStopGuidanceRoadCleanup(
            tracker = tracker,
            lastKnownStreet = "3 Oakwood Avenue",
            currentRoadName = "3 Oakwood Avenue",
            currentLat = westchesterLat,
            currentLon = westchesterLon,
            speedMph = 0.0,
            isLockedFavoriteOrGarage = false,
            isNearDestinationArrivalHold = false
        )
        assertTrue(endTripCleanup.isOriginInvalidated)
        assertTrue(endTripCleanup.shouldForceFreshLookupOnStop)
        assertEquals("", endTripCleanup.updatedLastKnownStreet)
        assertNull(endTripCleanup.updatedCurrentRoadName)

        // Vector 8B: <= 75 m destination arrival hold ("18 Vermont Ave") and Favorite/Garage locks stay preserved
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "18 Vermont Ave",
                speedMph = 14.0,
                isActiveNavigation = true,
                originLat = oakwoodOriginLat,
                originLon = oakwoodOriginLon,
                currentLat = westchesterLat,
                currentLon = westchesterLon,
                isNearDestinationArrivalHold = true
            )
        )
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.sanitizeFreeDriveRoadForSpeed(
                rawRoad = "18 Vermont Ave",
                speedMph = 18.0,
                isActiveNavigation = false,
                isLockedFavoriteOrGarage = true,
                originLat = oakwoodOriginLat,
                originLon = oakwoodOriginLon,
                currentLat = westchesterLat,
                currentLon = westchesterLon,
                isNearDestinationArrivalHold = false
            )
        )

        val arrivalCleanup = RadarForegroundService.evaluatePostStopGuidanceRoadCleanup(
            tracker = tracker,
            lastKnownStreet = "18 Vermont Ave",
            currentRoadName = "18 Vermont Ave",
            currentLat = westchesterLat,
            currentLon = westchesterLon,
            speedMph = 0.0,
            isLockedFavoriteOrGarage = false,
            isNearDestinationArrivalHold = true
        )
        assertFalse(arrivalCleanup.isOriginInvalidated)
        assertEquals("18 Vermont Ave", arrivalCleanup.updatedLastKnownStreet)
        assertEquals("18 Vermont Ave", arrivalCleanup.updatedCurrentRoadName)

        val lockedCleanup = RadarForegroundService.evaluatePostStopGuidanceRoadCleanup(
            tracker = tracker,
            lastKnownStreet = "18 Vermont Ave",
            currentRoadName = "18 Vermont Ave",
            currentLat = westchesterLat,
            currentLon = westchesterLon,
            speedMph = 0.0,
            isLockedFavoriteOrGarage = true,
            isNearDestinationArrivalHold = false
        )
        assertFalse(lockedCleanup.isOriginInvalidated)
        assertEquals("18 Vermont Ave", lockedCleanup.updatedLastKnownStreet)
        assertEquals("18 Vermont Ave", lockedCleanup.updatedCurrentRoadName)
    }
}
