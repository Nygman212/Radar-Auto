package com.example

import com.example.auto.RadarNavHudBinder
import com.example.auto.TopRightAlertHudView
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertHistoryEntity
import com.example.db.AlertSource
import com.example.db.AutoMuteZoneEntity
import com.example.db.LearnedRoadControlEntity
import com.example.db.TrafficCameraEntity
import com.example.heatmap.IntelPackCodec
import com.example.heatmap.IntelPackExportOptions
import com.example.heatmap.IntelRoadFilter
import com.example.phone.HeatmapViewModelDelegate
import com.example.phone.buildRoadControlBadgeCacheKey
import com.example.phone.formatHomeWorkWarningLabel
import com.example.sabre.AheadFilter
import com.example.service.ExternalRoadControlNode
import com.example.service.GpsSignalLossMonitor
import com.example.service.NavigatorHolder
import com.example.service.ResolvedRoadControl
import com.example.service.RoadControlLearningEngine
import com.example.service.TomTomRoutingClient
import com.example.service.TrafficCameraAlertEngine
import com.example.service.TrafficCameraRepository
import com.example.service.RadarForegroundService
import com.example.state.ActiveCameraAlert
import com.example.state.AlertClassTag
import com.example.state.AlertEncounter
import com.example.state.DemotedRlcPromotionEntry
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossZone
import com.example.state.HeatmapRoadControlPin
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRoutePlan
import com.example.state.OpenRouteStep
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.cos

/**
 * Pure-JVM JUnit 4 Final Gate verification suite for Build 113 (`113.11.21.3`).
 * Zero Robolectric and zero Android `org.json` dependencies.
 */
class Step11213VerificationTest {

    private fun offsetPoint(origin: LatLngPoint, northMeters: Double, eastMeters: Double): LatLngPoint {
        val dLat = northMeters / 111_320.0
        val cosLat = cos(Math.toRadians(origin.lat)).coerceAtLeast(0.1)
        val dLng = eastMeters / (111_320.0 * cosLat)
        return LatLngPoint(origin.lat + dLat, origin.lng + dLng)
    }

    @Test
    fun preSlice0AndDriveHotfixes_garageSolidLockPostLoss_parallelRerouteReset_slightRightBridgeContinuation_nextLegStopGate_andActiveNavFavoriteStreetGuard() {
        val garageCenter = LatLngPoint(41.03300, -73.76290)
        val garageZone = GpsLossZone(
            id = "garage_home",
            label = "Home Garage",
            entryLat = garageCenter.lat,
            entryLng = garageCenter.lng,
            radiusMeters = 60.0,
            enabled = true
        )

        // 1. Pre-loss solid-lock timestamps must be rejected once minPostLossSinceMs is enforced
        val preLossStreak = GpsSignalLossMonitor.SolidLockSourceStreak(
            solidSinceMs = 1_000L,
            lastSolidTickMs = 5_000L,
            consecutiveTicks = 5
        )
        assertFalse(
            GpsSignalLossMonitor.isSolidLockStreakQualified(
                streak = preLossStreak,
                nowMs = 5_500L,
                minPostLossSinceMs = 6_000L
            )
        )
        assertFalse(
            GpsSignalLossMonitor.isSourceSolidLockHeld(
                lockSinceMs = 1_000L,
                lastConfirmedAtMs = 5_000L,
                nowMs = 5_500L,
                minPostLossSinceMs = 6_000L
            )
        )
        // Post-loss streak held for >= 2s qualifies
        val postLossStreak = GpsSignalLossMonitor.SolidLockSourceStreak(
            solidSinceMs = 6_000L,
            lastSolidTickMs = 8_200L,
            consecutiveTicks = 3
        )
        assertTrue(
            GpsSignalLossMonitor.isSolidLockStreakQualified(
                streak = postLossStreak,
                nowMs = 8_500L,
                minPostLossSinceMs = 6_000L
            )
        )
        assertTrue(
            GpsSignalLossMonitor.isSourceSolidLockHeld(
                lockSinceMs = 6_000L,
                lastConfirmedAtMs = 8_200L,
                nowMs = 8_500L,
                minPostLossSinceMs = 6_000L
            )
        )

        // 2. Indoor saved garage footprint blocks false release even if phone/car streak looks solid
        assertTrue(
            GpsSignalLossMonitor.isPointInsideMatchingZoneAtMaxSpeed(
                lat = garageCenter.lat,
                lng = garageCenter.lng,
                speedMph = 5.0,
                savedZones = listOf(garageZone),
                activeZoneId = garageZone.id
            )
        )
        assertFalse(
            GpsSignalLossMonitor.shouldHonorPerSourceSolidLockRelease(
                hasPerSourceSolidLockRelease = true,
                isDetectorGpsLost = true,
                isInMatchingSavedGarageZoneAtGarageSpeed = true
            )
        )
        assertFalse(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = postLossStreak,
                carLoc = postLossStreak,
                detectorGps = GpsSignalLossMonitor.SolidLockSourceStreak(),
                nowMs = 8_500L,
                isDetectorGpsLostInSavedGarageZone = false,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = true,
                minPostLossSinceMs = 6_000L
            )
        )
        assertFalse(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnTwoSecondSolidLock(
                isGarageMuteActive = true,
                nowMs = 8_500L,
                phoneGnssLockSinceMs = 6_000L,
                phoneGnssLastFixAtMs = 8_200L,
                carLocLockSinceMs = 6_000L,
                carLocLastFixAtMs = 8_200L,
                isDetectorGpsLostInSavedGarageZone = false,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = true,
                minPostLossSinceMs = 6_000L
            )
        )
        // Outdoor exit: outside zone or above max exit speed releases GARAGE MUTE on 2s solid lock
        assertFalse(
            GpsSignalLossMonitor.isPointInsideMatchingZoneAtMaxSpeed(
                lat = garageCenter.lat,
                lng = garageCenter.lng,
                speedMph = 24.0,
                savedZones = listOf(garageZone),
                activeZoneId = garageZone.id
            )
        )
        assertTrue(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnTwoSecondSolidLock(
                isGarageMuteActive = true,
                nowMs = 8_500L,
                phoneGnssLockSinceMs = 6_000L,
                phoneGnssLastFixAtMs = 8_200L,
                isDetectorGpsLostInSavedGarageZone = false,
                isIndoorPhoneGnssSatelliteLossInSavedGarageZone = false,
                minPostLossSinceMs = 6_000L
            )
        )

        // 3. Pre-vertex incoming approach bearing & parallel corridor reroute detection
        val routeStart = LatLngPoint(41.03000, -73.76000)
        val turnVertex = offsetPoint(routeStart, northMeters = 100.0, eastMeters = 0.0)
        val afterTurn = offsetPoint(turnVertex, northMeters = 0.0, eastMeters = 100.0)
        val lRoute = listOf(routeStart, turnVertex, afterTurn)
        val approachBearing = NavigatorHolder.computePreVertexIncomingApproachBearingDeg(
            routePoints = lRoute,
            maneuverPoint = turnVertex,
            previousManeuverPoint = routeStart
        )
        assertNotNull(approachBearing)
        assertEquals(0.0, approachBearing!!, 2.0)

        val dest = RouteDestination(
            placeId = "place_test_dest",
            name = "Test Dest",
            address = "Test Addr",
            lat = afterTurn.lat,
            lng = afterTurn.lng
        )
        val planA = OpenRoutePlan(
            destination = dest,
            points = listOf(
                routeStart,
                offsetPoint(routeStart, northMeters = 200.0, eastMeters = 0.0),
                offsetPoint(routeStart, northMeters = 400.0, eastMeters = 0.0)
            ),
            steps = listOf(
                OpenRouteStep(
                    instruction = "Continue north",
                    roadName = "Bryant Ave",
                    maneuverLat = routeStart.lat,
                    maneuverLng = routeStart.lng,
                    distanceMeters = 400,
                    durationSeconds = 40,
                    maneuverDirection = ManeuverDirection.STRAIGHT
                )
            ),
            totalDistanceMeters = 400,
            totalDurationSeconds = 40,
            routeSummary = "Bryant Ave"
        )
        val planBParallel = planA.copy(
            points = listOf(
                offsetPoint(routeStart, northMeters = 0.0, eastMeters = 55.0),
                offsetPoint(routeStart, northMeters = 200.0, eastMeters = 55.0),
                offsetPoint(routeStart, northMeters = 400.0, eastMeters = 55.0)
            ),
            routeSummary = "Bryant Ave"
        )
        assertTrue(
            NavigatorHolder.isParallelCorridorReroute(
                previousPlan = planA,
                candidatePlan = planBParallel
            )
        )
        assertFalse(
            NavigatorHolder.isParallelCorridorReroute(
                previousPlan = planA,
                candidatePlan = planA.copy()
            )
        )

        // 4. Same-road slight-right bridge/interchange continuation ("Bryant Ave" -> "Bryant Ave")
        assertTrue(
            TomTomRoutingClient.isSameRoadContinuationTarget("Bryant Ave", "Bryant Ave")
        )
        assertTrue(
            TomTomRoutingClient.isSameRoadSlightRightInterchangeContinuation(
                incomingRoadName = "Bryant Ave",
                candidateRoadName = "Bryant Ave",
                maneuverRaw = "SLIGHT_RIGHT",
                mappedDirection = ManeuverDirection.SLIGHT_RIGHT,
                turnAngleDeg = 18.0
            )
        )
        assertFalse(
            TomTomRoutingClient.isSameRoadSlightRightInterchangeContinuation(
                incomingRoadName = "Bryant Ave",
                candidateRoadName = "Westchester Ave",
                maneuverRaw = "SLIGHT_RIGHT",
                mappedDirection = ManeuverDirection.SLIGHT_RIGHT,
                turnAngleDeg = 18.0
            )
        )

        // 5. Next-leg stop-sign gate before sharp turn (Prospect St -> Vermont Ave)
        val prospectStart = LatLngPoint(41.02800, -73.76500)
        val prospectVermontCorner = offsetPoint(prospectStart, northMeters = 180.0, eastMeters = 0.0)
        val vermontEnd = offsetPoint(prospectVermontCorner, northMeters = 0.0, eastMeters = 180.0)
        val nextLegRoute = listOf(prospectStart, prospectVermontCorner, vermontEnd)
        val carFarOnProspect = offsetPoint(prospectStart, northMeters = 20.0, eastMeters = 0.0)
        val stopOnVermontAfterTurn = offsetPoint(prospectVermontCorner, northMeters = 0.0, eastMeters = 35.0)
        val stopOnProspectBeforeTurn = offsetPoint(prospectStart, northMeters = 120.0, eastMeters = 0.0)
        assertFalse(
            RoadControlLearningEngine.isStopSignOnCurrentApproachBeforeSharpTurn(
                carPt = carFarOnProspect,
                stopPt = stopOnVermontAfterTurn,
                carHeadingDeg = 0.0,
                routePoints = nextLegRoute
            )
        )
        assertTrue(
            RoadControlLearningEngine.isStopSignOnCurrentApproachBeforeSharpTurn(
                carPt = carFarOnProspect,
                stopPt = stopOnProspectBeforeTurn,
                carHeadingDeg = 0.0,
                routePoints = nextLegRoute
            )
        )

        // 6. Active nav favorite street guard: never hijack "Vermont Ave" (> 60m remaining) with "110 Prospect St" outdoors
        val favHome = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "place_home",
                name = "Home",
                address = "110 Prospect St",
                lat = prospectStart.lat,
                lng = prospectStart.lng
            ),
            pinZoneStreetOverride = "110 Prospect St"
        )
        val navStreetRes = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = prospectStart.lat,
            lng = prospectStart.lng,
            candidateStreet = "Vermont Ave",
            speedMph = 12.0,
            favorites = listOf(favHome),
            nowMs = 10_000L,
            isGarageMuteActive = false,
            activeNavStepStreet = "Vermont Ave",
            activeNavRemainingMeters = 140
        )
        assertFalse(navStreetRes.isLocked)
        assertEquals("Vermont Ave", navStreetRes.resolvedStreet)
    }

    @Test
    fun track1_bryantAndStreet102_suppressesCrossStreetStopNearSignalOrRlc_preservesUserLocked_andResolvesActiveRouteRoadName() {
        val origin = LatLngPoint(41.03500, -73.76000)
        val route = listOf(
            origin,
            offsetPoint(origin, northMeters = 250.0, eastMeters = 0.0)
        )
        val signalPt = offsetPoint(origin, northMeters = 100.0, eastMeters = 0.0)
        val crossStopNearSignalPt = offsetPoint(origin, northMeters = 100.0, eastMeters = 18.0) // <= 28 m
        val lockedStopNearSignalPt = offsetPoint(origin, northMeters = 100.0, eastMeters = 12.0) // USER_LOCKED
        val downstreamStopPt = offsetPoint(origin, northMeters = 160.0, eastMeters = 0.0) // > 30 m past signal

        val activeSignal = ResolvedRoadControl(
            id = "osm_sig_bryant",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = signalPt.lat,
            longitude = signalPt.lng,
            headingDeg = 0.0,
            roadName = "Bryant Ave",
            source = RoadControlSource.OSM,
            userLocked = false
        )
        val lockedStop = ResolvedRoadControl(
            id = "user_stop_102",
            controlType = RoadControlType.STOP_SIGN,
            latitude = lockedStopNearSignalPt.lat,
            longitude = lockedStopNearSignalPt.lng,
            headingDeg = 0.0,
            roadName = "Bryant Ave",
            source = RoadControlSource.USER_LOCKED,
            userLocked = true
        )
        val candidates = listOf(
            UpcomingRoadControl(
                id = "osm_stop_cross",
                controlType = RoadControlType.STOP_SIGN,
                latitude = crossStopNearSignalPt.lat,
                longitude = crossStopNearSignalPt.lng,
                distanceMeters = 102,
                headingDeg = 90.0, // cross-street mismatch
                roadName = "102 St",
                source = RoadControlSource.OSM
            ),
            UpcomingRoadControl(
                id = "osm_stop_untagged",
                controlType = RoadControlType.STOP_SIGN,
                latitude = crossStopNearSignalPt.lat,
                longitude = crossStopNearSignalPt.lng,
                distanceMeters = 102,
                headingDeg = null,
                roadName = "",
                source = RoadControlSource.OSM
            ),
            UpcomingRoadControl(
                id = "user_stop_102",
                controlType = RoadControlType.STOP_SIGN,
                latitude = lockedStopNearSignalPt.lat,
                longitude = lockedStopNearSignalPt.lng,
                distanceMeters = 101,
                headingDeg = 0.0,
                roadName = "Bryant Ave",
                source = RoadControlSource.USER_LOCKED
            ),
            UpcomingRoadControl(
                id = "osm_stop_downstream",
                controlType = RoadControlType.STOP_SIGN,
                latitude = downstreamStopPt.lat,
                longitude = downstreamStopPt.lng,
                distanceMeters = 160,
                headingDeg = 0.0,
                roadName = "Bryant Ave",
                source = RoadControlSource.OSM
            )
        )

        val filtered = RoadControlLearningEngine.filterSubordinateCrossStreetStopSigns(
            candidates = candidates,
            resolvedControls = listOf(activeSignal, lockedStop),
            trafficCameras = emptyList(),
            carPt = origin,
            carHeadingDeg = 0.0,
            routePoints = route,
            corridorWidthMeters = 35.0,
            activeRouteRoadName = "Bryant Ave"
        )
        val remainingIds = filtered.map { it.id }.toSet()
        assertFalse("Cross-street OSM stop must be suppressed", "osm_stop_cross" in remainingIds)
        assertFalse("Untagged OSM stop near signal must be suppressed", "osm_stop_untagged" in remainingIds)
        assertTrue("USER_LOCKED stop must stay immune", "user_stop_102" in remainingIds)
        assertTrue("Downstream >30m stop must remain intact", "osm_stop_downstream" in remainingIds)

        // Also suppress cross-street OSM stop within 28m of an active RLC camera (without signal node)
        val rlcCam = TrafficCamera(
            id = "rlc_bryant_1",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = signalPt.lat,
            lng = signalPt.lng,
            bearingDeg = 0.0,
            roadName = "Bryant Ave",
            source = "OSM"
        )
        val filteredByRlc = RoadControlLearningEngine.filterSubordinateCrossStreetStopSigns(
            candidates = candidates.filter { it.id == "osm_stop_cross" || it.id == "osm_stop_downstream" },
            resolvedControls = emptyList(),
            trafficCameras = listOf(rlcCam),
            carPt = origin,
            carHeadingDeg = 0.0,
            routePoints = route,
            corridorWidthMeters = 35.0,
            activeRouteRoadName = "Bryant Ave"
        )
        assertEquals(listOf("osm_stop_downstream"), filteredByRlc.map { it.id })

        // Active route road-name resolver prefers navStepRoadName when active polyline exists
        assertEquals(
            "Bryant Ave",
            RadarForegroundService.resolveActiveRouteRoadNameForControlEval(
                routePoints = route,
                navStepRoadName = "Bryant Ave",
                currentRoadName = "102 St"
            )
        )
        assertEquals(
            "102 St",
            RadarForegroundService.resolveActiveRouteRoadNameForControlEval(
                routePoints = emptyList(),
                navStepRoadName = "Bryant Ave",
                currentRoadName = "102 St"
            )
        )
    }

    @Test
    fun track1_idea01Promotion_enforces2PassVsUserLocked1Pass_40mHeadingAnd25mFallback_45mOverpassMerge_sidecarDemote_andAutoRevert() {
        val basePt = LatLngPoint(41.03600, -73.76100)
        val offset12m = offsetPoint(basePt, northMeters = 12.0, eastMeters = 0.0)
        val offset32m = offsetPoint(basePt, northMeters = 32.0, eastMeters = 0.0)

        // 1. Clustering strictly accepts MRCD/GATSO, ignores KA, uses peak-RSSI anchor when strictly dominant
        val encPass1 = AlertEncounter(
            id = "mrcd_1",
            lat = basePt.lat,
            lng = basePt.lng,
            bearingDeg = 350.0,
            roadName = "Main St",
            band = RadarBand.MRCD,
            frequencyGhz = 24.100,
            peakBars = 4,
            maxBars = 8,
            startedAtMs = 1_000_000L,
            endedAtMs = 1_005_000L,
            tripSessionId = "trip_A"
        )
        val encPass2Peak = AlertEncounter(
            id = "mrcd_2",
            lat = offset12m.lat,
            lng = offset12m.lng,
            bearingDeg = 10.0,
            roadName = "Main St",
            band = RadarBand.MRCD,
            frequencyGhz = 24.100,
            peakBars = 7,
            maxBars = 8,
            startedAtMs = 2_000_000L,
            endedAtMs = 2_005_000L,
            tripSessionId = "trip_B"
        )
        val encKaIgnored = AlertEncounter(
            id = "ka_1",
            lat = basePt.lat,
            lng = basePt.lng,
            bearingDeg = 0.0,
            band = RadarBand.KA,
            frequencyGhz = 34.700,
            peakBars = 8,
            maxBars = 8,
            startedAtMs = 3_000_000L,
            endedAtMs = 3_005_000L,
            tripSessionId = "trip_C"
        )
        val clusters = RoadControlLearningEngine.clusterConfirmedMrcdHotspots(
            encounters = listOf(encPass1, encPass2Peak, encKaIgnored)
        )
        assertEquals(1, clusters.size)
        val hotspot = clusters.single()
        assertTrue(hotspot.usedPeakRssiAnchor)
        assertEquals(offset12m.lat, hotspot.anchorLat, 1e-6)
        assertEquals(2, hotspot.distinctPassCount)
        // Circular mean of 350° and 10° should be 0°
        val meanDiff = AheadFilter.shortestCircularAngleDiffDeg(hotspot.bearingDeg!!, 0.0)
        assertTrue("Expected circular mean near 0°, got ${hotspot.bearingDeg}", meanDiff < 1.0)

        // Uniform peak tie falls back to arithmetic centroid
        val tiedClusters = RoadControlLearningEngine.clusterConfirmedMrcdHotspots(
            encounters = listOf(
                encPass1.copy(peakBars = 5, peakStrengthTen = 6, tripSessionId = "", startedAtMs = 10_000L, endedAtMs = 11_000L),
                encPass2Peak.copy(peakBars = 5, peakStrengthTen = 6, tripSessionId = "", startedAtMs = 10_000L + 20 * 60_000L, endedAtMs = 11_000L + 20 * 60_000L)
            )
        )
        assertEquals(1, tiedClusters.size)
        assertFalse(tiedClusters.single().usedPeakRssiAnchor)
        assertEquals(2, tiedClusters.single().distinctPassCount) // 15-min blank-session split

        // 2. Promotion thresholds: OSM signal needs >= 2 passes, USER_LOCKED needs >= 1 pass
        val osmSignal = ResolvedRoadControl(
            id = "osm_sig_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = basePt.lat,
            longitude = basePt.lng,
            headingDeg = 0.0,
            roadName = "Main St",
            source = RoadControlSource.OSM,
            userLocked = false
        )
        val userLockedSignal = ResolvedRoadControl(
            id = "user_sig_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = offset32m.lat,
            longitude = offset32m.lng,
            headingDeg = 5.0,
            roadName = "Main St",
            source = RoadControlSource.USER_LOCKED,
            userLocked = true
        )
        val singlePassHotspot = hotspot.copy(distinctPassCount = 1)
        val promoted1Pass = RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
            resolvedControls = listOf(osmSignal, userLockedSignal),
            mrcdHotspots = listOf(singlePassHotspot)
        )
        assertEquals(listOf("idea01_rlc_user_sig_1"), promoted1Pass.map { it.id })

        val promoted2Pass = RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
            resolvedControls = listOf(osmSignal, userLockedSignal),
            mrcdHotspots = listOf(hotspot)
        )
        assertEquals(2, promoted2Pass.size)
        assertTrue(promoted2Pass.all { it.mrcdVerified })

        // Heading delta > 40° rejects even within 25m
        val wrongHeadingSignal = osmSignal.copy(id = "osm_sig_wrong_hdg", headingDeg = 90.0)
        assertTrue(
            RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
                resolvedControls = listOf(wrongHeadingSignal),
                mrcdHotspots = listOf(hotspot)
            ).isEmpty()
        )
        // Headingless fallback accepts <= 25m and rejects > 25m
        val headinglessNear = osmSignal.copy(id = "osm_sig_hl_near", headingDeg = null, latitude = offset12m.lat, longitude = offset12m.lng)
        val headinglessFar = osmSignal.copy(id = "osm_sig_hl_far", headingDeg = null, latitude = offsetPoint(offset12m, northMeters = 32.0, eastMeters = 0.0).lat, longitude = offset12m.lng)
        val hlPromoted = RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
            resolvedControls = listOf(headinglessNear, headinglessFar),
            mrcdHotspots = listOf(hotspot)
        )
        assertEquals(listOf("idea01_rlc_osm_sig_hl_near"), hlPromoted.map { it.id })

        // 3. 45m Overpass merge upgrades single marker in place to mrcdVerified = true
        val existingOverpassRlc = TrafficCamera(
            id = "overpass_rlc_1",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = offsetPoint(basePt, northMeters = 20.0, eastMeters = 0.0).lat,
            lng = basePt.lng,
            source = "OSM",
            mrcdVerified = false
        )
        val merged = TrafficCameraRepository.mergePromotedMrcdRlcCameras(
            baseCameras = listOf(existingOverpassRlc),
            promotedRlcCameras = promoted2Pass.take(1)
        )
        assertEquals(1, merged.size)
        assertTrue(merged.single().mrcdVerified)

        // 4. Sidecar atomic save/load round-trip + demote suppression + cache key differentiation
        val tmpDir = Files.createTempDirectory("step11213_demote").toFile()
        try {
            val sidecar = File(tmpDir, "demoted_rlc_promotions.json")
            val entry = DemotedRlcPromotionEntry(
                nodeId = osmSignal.id,
                latitude = osmSignal.latitude,
                longitude = osmSignal.longitude,
                demotedAtMs = 42_000L
            )
            assertTrue(RoadControlLearningEngine.saveDemotedRlcPromotions(sidecar, listOf(entry)))
            val loaded = RoadControlLearningEngine.loadDemotedRlcPromotions(sidecar)
            assertEquals(listOf(entry), loaded)
            assertTrue(
                RoadControlLearningEngine.isDemotedRlcPromotion(
                    nodeId = osmSignal.id,
                    lat = osmSignal.latitude,
                    lon = osmSignal.longitude,
                    demotedEntries = loaded
                )
            )
            assertTrue(
                RoadControlLearningEngine.resolveIdea01PromotedRlcCameras(
                    resolvedControls = listOf(osmSignal),
                    mrcdHotspots = listOf(hotspot),
                    demotedEntries = loaded
                ).isEmpty()
            )
        } finally {
            tmpDir.deleteRecursively()
        }

        val plainPin = HeatmapRoadControlPin(
            id = osmSignal.id,
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = osmSignal.latitude,
            longitude = osmSignal.longitude,
            source = RoadControlSource.OSM
        )
        val promotedPin = HeatmapViewModelDelegate.applyRlcPromotionProjection(
            pin = plainPin,
            promotedRlcCameras = promoted2Pass.take(1),
            demotedEntries = emptyList(),
            mrcdHotspots = listOf(hotspot)
        )
        assertTrue(promotedPin.isMrcdPromotedRlc)
        assertNotEquals(
            buildRoadControlBadgeCacheKey(plainPin, false),
            buildRoadControlBadgeCacheKey(promotedPin, false)
        )

        // 5. Auto-revert when hotspot is deleted, muted by AutoMuteZoneEntity, or tagged FALSE
        val extNode = ExternalRoadControlNode(
            id = osmSignal.id,
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = osmSignal.latitude,
            longitude = osmSignal.longitude,
            roadName = "Main St"
        )
        // Deleted hotspot -> empty
        assertTrue(
            RadarForegroundService.computeIdea01PromotedRlcCamerasSnapshot(
                externalNodes = listOf(extNode),
                learnedControls = emptyList(),
                encounters = emptyList(),
                autoMuteZones = emptyList(),
                demotedEntries = emptyList()
            ).isEmpty()
        )
        // Muted by AutoMuteZoneEntity -> empty
        val muteZone = AutoMuteZoneEntity(
            id = "mute_mrcd_1",
            source = AlertSource.RADAR.name,
            lat = basePt.lat,
            lng = basePt.lng,
            radiusMeters = 120.0,
            radarBand = RadarBand.MRCD.name,
            frequencyGhz = 24.100,
            enabled = true
        )
        assertTrue(
            RadarForegroundService.computeIdea01PromotedRlcCamerasSnapshot(
                externalNodes = listOf(extNode),
                learnedControls = emptyList(),
                encounters = listOf(encPass1, encPass2Peak),
                autoMuteZones = listOf(muteZone),
                demotedEntries = emptyList()
            ).isEmpty()
        )
        // Tagged non-threat (false positive) -> empty
        assertTrue(
            RadarForegroundService.computeIdea01PromotedRlcCamerasSnapshot(
                externalNodes = listOf(extNode),
                learnedControls = emptyList(),
                encounters = listOf(
                    encPass1.copy(tags = listOf(AlertClassTag.BSM_FALSE_POSITIVE)),
                    encPass2Peak.copy(tags = listOf(AlertClassTag.BSM_FALSE_POSITIVE))
                ),
                autoMuteZones = emptyList(),
                demotedEntries = emptyList()
            ).isEmpty()
        )
    }

    @Test
    fun track1_rfWinsRlcAlertDedup_suppressesWithin15sAnd150m_fires650mStaticWhenSilent_andFitsRlcPill() {
        val carPt = LatLngPoint(41.04000, -73.76000)
        val rlcCam = TrafficCamera(
            id = "rlc_rf_1",
            type = TrafficCameraType.RED_LIGHT_CAMERA,
            lat = offsetPoint(carPt, northMeters = 450.0, eastMeters = 0.0).lat,
            lng = carPt.lng,
            bearingDeg = 0.0,
            roadName = "NY-119",
            mrcdVerified = true
        )
        val cameraAlert = ActiveCameraAlert(camera = rlcCam, distanceMeters = 650)

        // 1. Silent detector -> static 650m camera callout fires normally
        val silentDecision = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = cameraAlert,
            hasLiveMrcdOrGatsoBogeyNow = false,
            lastLiveMrcdRfSeenAtMs = 0L,
            lastLiveMrcdRfPoint = null,
            carPoint = carPt,
            nowMs = 100_000L
        )
        assertFalse(silentDecision.rfWinsSuppressStaticCameraCallout)
        assertFalse(silentDecision.attachRlcPillToActiveMrcdBanner)
        assertTrue(
            RadarNavHudBinder.shouldRenderStaticCameraBanner(
                activeCameraAlert = cameraAlert.copy(suppressedByLiveMrcdRf = false),
                settings = RadarHudSettings(redLightCameraAlertsEnabled = true)
            )
        )

        // 2. Live MRCD bogey on approach -> suppresses static banner & attaches RLC pill
        val liveDecision = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = cameraAlert,
            hasLiveMrcdOrGatsoBogeyNow = true,
            lastLiveMrcdRfSeenAtMs = 100_000L,
            lastLiveMrcdRfPoint = carPt,
            carPoint = carPt,
            nowMs = 100_000L
        )
        assertTrue(liveDecision.rfWinsSuppressStaticCameraCallout)
        assertTrue(liveDecision.attachRlcPillToActiveMrcdBanner)
        assertEquals(rlcCam.id, liveDecision.corroboratedCameraId)

        val suppressedAlert = cameraAlert.copy(suppressedByLiveMrcdRf = true)
        assertTrue(RadarNavHudBinder.shouldSuppressStaticCameraBannerForLiveMrcdRf(suppressedAlert))
        assertFalse(
            RadarNavHudBinder.shouldRenderStaticCameraBanner(
                activeCameraAlert = suppressedAlert,
                settings = RadarHudSettings(redLightCameraAlertsEnabled = true)
            )
        )

        // 3. Within 15s and 150m after live RF -> stays suppressed (without live pill)
        val withinWindowPt = offsetPoint(carPt, northMeters = 100.0, eastMeters = 0.0)
        val recentDecision = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = cameraAlert,
            hasLiveMrcdOrGatsoBogeyNow = false,
            lastLiveMrcdRfSeenAtMs = 100_000L,
            lastLiveMrcdRfPoint = carPt,
            carPoint = withinWindowPt,
            nowMs = 114_000L
        )
        assertTrue(recentDecision.rfWinsSuppressStaticCameraCallout)
        assertFalse(recentDecision.attachRlcPillToActiveMrcdBanner)

        // 4. Expired time (>15s) or distance (>150m) -> resumes normal static callout
        val expiredTimeDecision = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = cameraAlert,
            hasLiveMrcdOrGatsoBogeyNow = false,
            lastLiveMrcdRfSeenAtMs = 100_000L,
            lastLiveMrcdRfPoint = carPt,
            carPoint = withinWindowPt,
            nowMs = 116_000L
        )
        assertFalse(expiredTimeDecision.rfWinsSuppressStaticCameraCallout)
        val expiredDistDecision = TrafficCameraAlertEngine.evaluateRfWinsRlcAlertDedup(
            aheadCameraAlert = cameraAlert,
            hasLiveMrcdOrGatsoBogeyNow = false,
            lastLiveMrcdRfSeenAtMs = 100_000L,
            lastLiveMrcdRfPoint = carPt,
            carPoint = offsetPoint(carPt, northMeters = 180.0, eastMeters = 0.0),
            nowMs = 105_000L
        )
        assertFalse(expiredDistDecision.rfWinsSuppressStaticCameraCallout)

        // 5. Compact header formatting & RLC pill gating
        assertEquals("RLC", TopRightAlertHudView.RLC_CORROBORATED_BADGE_LABEL)
        assertTrue(TopRightAlertHudView.shouldShowCorroboratedRlcBadge(RadarBand.MRCD, true))
        assertTrue(TopRightAlertHudView.shouldShowCorroboratedRlcBadge(RadarBand.GATSO, true))
        assertFalse(TopRightAlertHudView.shouldShowCorroboratedRlcBadge(RadarBand.KA, true))
        assertFalse(TopRightAlertHudView.shouldShowCorroboratedRlcBadge(RadarBand.MRCD, false))
        assertEquals(
            "MRCD 24.100",
            TopRightAlertHudView.formatPrimaryHeaderTitle(
                band = RadarBand.MRCD,
                frequencyGhz = 24.100,
                omitGhzUnit = true
            )
        )
    }

    @Test
    fun track2_shareIntelScrubber_rounds4And5Decimals_clusters60m_bucketsHitCount_filters3WayRoads_exportsCorroboratedCameras_andRotatesHandle() {
        // 1. Rounding & hit-count bucketing & road scrubbing
        assertEquals(41.0334, IntelPackCodec.roundCoordinate4(41.033449), 1e-9)
        assertEquals(41.03345, IntelPackCodec.roundCoordinate5(41.033449), 1e-9)
        assertEquals(1, IntelPackCodec.bucketExportHitCount(1))
        assertEquals(1, IntelPackCodec.bucketExportHitCount(2))
        assertEquals(2, IntelPackCodec.bucketExportHitCount(3))
        assertEquals(2, IntelPackCodec.bucketExportHitCount(9))
        assertEquals(3, IntelPackCodec.bucketExportHitCount(10))
        assertEquals(3, IntelPackCodec.bucketExportHitCount(42))

        assertEquals("I-95 S", IntelPackCodec.scrubExportRoadName("I-95 S"))
        assertEquals("NY-119", IntelPackCodec.scrubExportRoadName("NY-119 • 120 Local St"))
        assertEquals("", IntelPackCodec.scrubExportRoadName("14 Guernsey Ave"))
        assertEquals("", IntelPackCodec.scrubExportRoadName("Main St"))

        // 2. Build fixture spanning highway & surface roads, protected Ka/Laser/POP lockouts, USER_LOCKED control, promoted RLC
        val base = LatLngPoint(41.10000, -73.80000)
        val nearby = offsetPoint(base, northMeters = 25.0, eastMeters = 0.0) // <= 60m cluster
        val surfacePt = offsetPoint(base, northMeters = 400.0, eastMeters = 0.0)
        val tileId = IntelPackCodec.tileKeyFor(base.lat, base.lng).tileId

        val alertHistory = listOf(
            AlertHistoryEntity(
                id = "hwy_1",
                source = AlertSource.RADAR.name,
                lat = base.lat,
                lng = base.lng,
                roadName = "I-95 S",
                occurredAtMs = 1_700_000_000_000L,
                startedAtMs = 1_700_000_000_000L,
                endedAtMs = 1_700_000_001_000L,
                radarBand = RadarBand.MRCD.name,
                frequencyGhz = 24.100,
                mrcdConfirmed = true
            ),
            AlertHistoryEntity(
                id = "hwy_2",
                source = AlertSource.RADAR.name,
                lat = nearby.lat,
                lng = nearby.lng,
                roadName = "I-95 S",
                occurredAtMs = 1_700_000_010_000L,
                startedAtMs = 1_700_000_010_000L,
                endedAtMs = 1_700_000_011_000L,
                radarBand = RadarBand.MRCD.name,
                frequencyGhz = 24.100,
                mrcdConfirmed = true
            ),
            AlertHistoryEntity(
                id = "surf_1",
                source = AlertSource.RADAR.name,
                lat = surfacePt.lat,
                lng = surfacePt.lng,
                roadName = "14 Guernsey Ave",
                occurredAtMs = 1_700_000_020_000L,
                startedAtMs = 1_700_000_020_000L,
                endedAtMs = 1_700_000_021_000L,
                radarBand = RadarBand.K.name,
                frequencyGhz = 24.150
            )
        )
        val lockouts = listOf(
            AutoMuteZoneEntity(
                id = "lock_k",
                source = AlertSource.RADAR.name,
                lat = base.lat,
                lng = base.lng,
                radarBand = RadarBand.K.name,
                frequencyGhz = 24.150,
                roadName = "I-95 S",
                hitCount = 3,
                enabled = true
            ),
            AutoMuteZoneEntity(
                id = "lock_ka_blocked",
                source = AlertSource.RADAR.name,
                lat = base.lat,
                lng = base.lng,
                radarBand = RadarBand.KA.name,
                frequencyGhz = 34.700,
                enabled = true
            ),
            AutoMuteZoneEntity(
                id = "lock_laser_blocked",
                source = AlertSource.RADAR.name,
                lat = base.lat,
                lng = base.lng,
                radarBand = RadarBand.LASER.name,
                enabled = true
            ),
            AutoMuteZoneEntity(
                id = "lock_pop_blocked",
                source = AlertSource.RADAR.name,
                lat = base.lat,
                lng = base.lng,
                radarBand = RadarBand.POP.name,
                enabled = true
            )
        )
        val roadControls = listOf(
            LearnedRoadControlEntity(
                id = "rc_locked_1",
                controlType = LearnedRoadControlEntity.TYPE_TRAFFIC_LIGHT,
                latitude = 41.1012345,
                longitude = -73.8012345,
                roadName = "Main St",
                status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                userLocked = true
            ),
            LearnedRoadControlEntity(
                id = "rc_unlocked_excluded",
                controlType = LearnedRoadControlEntity.TYPE_STOP_SIGN,
                latitude = 41.102,
                longitude = -73.802,
                roadName = "Main St",
                status = LearnedRoadControlEntity.STATUS_CONFIRMED,
                userLocked = false
            )
        )
        val promotedRlc = listOf(
            TrafficCamera(
                id = "idea01_rlc_rc_locked_1",
                type = TrafficCameraType.RED_LIGHT_CAMERA,
                lat = 41.1012345,
                lng = -73.8012345,
                bearingDeg = 180.0,
                roadName = "NY-119",
                source = "MRCD Verified",
                mrcdVerified = true,
                promotedFromRoadControlId = "rc_locked_1"
            )
        )
        val trafficCameras = emptyList<TrafficCameraEntity>()

        // 3. 1:1 count parity across ALL_ROADS, THIN_SURFACE_STREETS, HIGHWAYS_ONLY
        for (filter in IntelRoadFilter.entries) {
            val summaries = AlertDatabaseRepository.computeIntelTileCountSummaries(
                alertHistory = alertHistory,
                autoMuteZones = lockouts,
                roadControls = roadControls,
                trafficCameras = trafficCameras,
                roadFilter = filter,
                promotedRlcCameras = promotedRlc
            )
            val doc = IntelPackCodec.buildPackDocument(
                options = IntelPackExportOptions(
                    selectedTileIds = setOf(tileId),
                    contributorHandle = "DriverOne",
                    roadFilter = filter,
                    rotateHandleForExport = true
                ),
                alertHistory = alertHistory,
                autoMuteZones = lockouts,
                roadControls = roadControls,
                trafficCameras = trafficCameras,
                promotedRlcCameras = promotedRlc
            )
            val summary = summaries.single { it.tileId == tileId }
            val payload = doc.tiles[tileId]!!
            assertEquals("Hotspot parity ($filter)", summary.hotspotCount, payload.hotspots.size)
            assertEquals("Lockout parity ($filter)", summary.lockoutCount, payload.lockouts.size)
            assertEquals("RoadControl parity ($filter)", summary.roadControlCount, payload.roadControls.size)
            assertEquals("Camera parity ($filter)", summary.cameraCount, payload.cameras.size)
            assertEquals("Ka/Laser/POP lockouts must be stripped", 3, doc.strippedProtectedLockoutCount)
            assertNotEquals("Rotated handle must replace configured handle", "DriverOne", doc.contributorHandle)
            assertTrue(doc.contributorHandle.startsWith("Scout-"))
        }

        // Verify ALL_ROADS clustering, rounding, scrubbing, and corroboratedTrafficLight round-trip
        val allDoc = IntelPackCodec.buildPackDocument(
            options = IntelPackExportOptions(
                selectedTileIds = setOf(tileId),
                contributorHandle = "DriverOne",
                roadFilter = IntelRoadFilter.ALL_ROADS
            ),
            alertHistory = alertHistory,
            autoMuteZones = lockouts,
            roadControls = roadControls,
            trafficCameras = trafficCameras,
            promotedRlcCameras = promotedRlc
        )
        val payload = allDoc.tiles[tileId]!!
        // hwy_1 + hwy_2 merged into 1 hotspot (raw count 2 -> bucket 1); surf_1 stays separate
        assertEquals(2, payload.hotspots.size)
        assertTrue(payload.hotspots.all { it.hitCount == 1 })
        assertEquals(1, payload.lockouts.size)
        assertEquals(RadarBand.K, payload.lockouts.single().band)
        assertEquals(1, payload.roadControls.size)
        assertEquals(41.10123, payload.roadControls.single().lat, 1e-9)
        assertEquals("", payload.roadControls.single().roadName)
        assertEquals(1, payload.cameras.size)
        assertTrue(payload.cameras.single().corroboratedTrafficLight)
        assertEquals(41.1012, payload.cameras.single().lat, 1e-9)

        val encoded = IntelPackCodec.encodePackJson(allDoc)
        assertFalse(encoded.contains("Guernsey"))
        val decoded = IntelPackCodec.decodePackJson(encoded).getOrThrow()
        assertTrue(decoded.tiles[tileId]!!.cameras.single().corroboratedTrafficLight)

        // HIGHWAYS_ONLY strips surface road hotspot & surface road control
        val hwyDoc = IntelPackCodec.buildPackDocument(
            options = IntelPackExportOptions(
                selectedTileIds = setOf(tileId),
                contributorHandle = "DriverOne",
                roadFilter = IntelRoadFilter.HIGHWAYS_ONLY
            ),
            alertHistory = alertHistory,
            autoMuteZones = lockouts,
            roadControls = roadControls,
            trafficCameras = trafficCameras,
            promotedRlcCameras = promotedRlc
        )
        assertEquals(1, hwyDoc.tiles[tileId]!!.hotspots.size)
        assertEquals(0, hwyDoc.tiles[tileId]!!.roadControls.size)
        assertEquals(1, hwyDoc.tiles[tileId]!!.cameras.size)
    }

    @Test
    fun track2_homeWorkTileGuard_detectsDestinationAndEntrancePinStraddlingTiles_andDropsCleanly() {
        // 0.25° tile boundary sits at lat = 41.0000
        val homeRooftopLat = 40.9990 // south tile
        val homeEntranceLat = 41.0010 // north tile (straddles boundary!)
        val workLat = 41.3000
        val workLon = -73.6000
        val safeLat = 41.8000
        val safeLon = -73.2000

        val homeRooftopTile = IntelPackCodec.tileKeyFor(homeRooftopLat, -73.7500).tileId
        val homeEntranceTile = IntelPackCodec.tileKeyFor(homeEntranceLat, -73.7500).tileId
        val workTile = IntelPackCodec.tileKeyFor(workLat, workLon).tileId
        val safeTile = IntelPackCodec.tileKeyFor(safeLat, safeLon).tileId
        val zeroTile = IntelPackCodec.tileKeyFor(0.0, 0.0).tileId

        assertNotEquals(homeRooftopTile, homeEntranceTile)

        val favorites = listOf(
            FavoriteDestination(
                id = "fav_home",
                slotType = FavoriteSlotType.HOME,
                label = "Secret Home Label",
                destination = RouteDestination("place_home", "Home", "123 Secret St", homeRooftopLat, -73.7500),
                entranceLat = homeEntranceLat,
                entranceLon = -73.7500
            ),
            FavoriteDestination(
                id = "fav_work",
                slotType = FavoriteSlotType.WORK,
                label = "Secret Work HQ",
                destination = RouteDestination("place_work", "Work", "456 Corp Blvd", workLat, workLon)
            ),
            FavoriteDestination(
                id = "fav_custom_ignored",
                slotType = FavoriteSlotType.CUSTOM,
                label = "Coffee Shop",
                destination = RouteDestination("place_custom", "Coffee", "Main", safeLat, safeLon)
            ),
            FavoriteDestination(
                id = "fav_zero_ignored",
                slotType = FavoriteSlotType.HOME,
                label = "Unset Zero",
                destination = RouteDestination("place_zero", "Zero", "0", 0.0, 0.0)
            )
        )

        val selected = listOf(homeRooftopTile, homeEntranceTile, workTile, safeTile, zeroTile)
        val intersection = IntelPackCodec.computeHomeWorkTileIntersection(selected, favorites)
        assertTrue(intersection.hasIntersection)
        assertEquals(
            setOf(homeRooftopTile, homeEntranceTile, workTile),
            intersection.intersectingTileIds
        )
        assertFalse(safeTile in intersection.intersectingTileIds)
        assertFalse(zeroTile in intersection.intersectingTileIds)
        assertEquals("Selection overlaps Home & Work (3 tiles)", formatHomeWorkWarningLabel(intersection))

        // Confirm zero Home/Work metadata appears in encoded JSON
        val doc = IntelPackCodec.buildPackDocument(
            options = IntelPackExportOptions(
                selectedTileIds = (selected - intersection.intersectingTileIds).toSet(),
                contributorHandle = "CleanDriver"
            )
        )
        val json = IntelPackCodec.encodePackJson(doc)
        assertFalse(json.contains("Secret Home Label"))
        assertFalse(json.contains("Secret Work HQ"))
        assertFalse(json.contains("123 Secret St"))
        assertFalse(json.contains("456 Corp Blvd"))

        // 1-tap tile-set drop leaves non-Home/Work tiles intact
        val afterDrop = selected.filterNot { it in intersection.intersectingTileIds }
        assertEquals(listOf(safeTile, zeroTile), afterDrop)
        assertFalse(IntelPackCodec.computeHomeWorkTileIntersection(afterDrop, favorites).hasIntersection)
    }
}
