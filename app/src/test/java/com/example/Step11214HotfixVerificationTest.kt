package com.example

import com.example.ai.RadarAiRepository
import com.example.auto.RadarNavHudBinder
import com.example.auto.stripLeadingExitPrefixForPrimaryRoad
import com.example.db.LearnedRoadControlEntity
import com.example.heatmap.HeatmapColorScheme
import com.example.heatmap.RadarHeatmapTileProvider
import com.example.overlays.WzSabreMarkerDrawables
import com.example.phone.DIAGNOSTICS_AI_TAGGING_MODEL_OPTIONS
import com.example.phone.geminiApiKeyTierTestTag
import com.example.phone.shouldKeepPhoneMapActive
import com.example.sabre.AheadFilter
import com.example.sabre.RouteProjectionCache
import com.example.service.AddressDisplayFormatter
import com.example.service.BackgroundPollingCoordinator
import com.example.service.ConfirmedMrcdHotspotAnchor
import com.example.service.ExternalRoadControlNode
import com.example.service.NavigatorHolder
import com.example.service.OverpassRoadControlProvider
import com.example.service.RadarForegroundService
import com.example.service.ResolvedRoadControl
import com.example.service.RoadControlLearningEngine
import com.example.service.RouteBadgeKind
import com.example.service.RouteBadgeToken
import com.example.service.TomTomRoutingClient
import com.example.service.UnidenThreatSummaryService
import com.example.service.UniversalRoadFormatter
import com.example.state.ActiveCameraAlert
import com.example.state.ActiveNavigationState
import com.example.state.AiKeyTier
import com.example.state.AiModelOverrides
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SabreAlertType
import com.example.state.SabreHistoricalAlert
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite (zero Robolectric) for Step 114.11.21.4 Final
 * across Slices `113.11.21.4a..i`.
 */
class Step11214HotfixVerificationTest {

    private fun offsetPoint(
        origin: LatLngPoint,
        northMeters: Double,
        eastMeters: Double
    ): LatLngPoint {
        val dLat = northMeters / 111_320.0
        val cosLat = cos(Math.toRadians(origin.lat)).coerceAtLeast(0.05)
        val dLng = eastMeters / (111_320.0 * cosLat)
        return LatLngPoint(origin.lat + dLat, origin.lng + dLng)
    }

    private fun legacyOrderPreservingDedupe(
        items: List<ResolvedRoadControl>,
        dedupeRadiusMeters: Double
    ): List<ResolvedRoadControl> {
        val result = ArrayList<ResolvedRoadControl>()
        for (item in items) {
            val pt = LatLngPoint(item.latitude, item.longitude)
            val dup = result.any { existing ->
                existing.controlType == item.controlType &&
                    AheadFilter.haversineMeters(
                        pt,
                        LatLngPoint(existing.latitude, existing.longitude)
                    ) <= dedupeRadiusMeters
            }
            if (!dup) result.add(item)
        }
        return result
    }

    private fun resolveProjectRootDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        if (File(cwd, "app/src/main/java").isDirectory) return cwd
        val parent = cwd.parentFile
        if (parent != null && File(parent, "app/src/main/java").isDirectory) return parent
        return cwd
    }

    // 1
    @Test
    fun p0_phoneMapPausesDuringCarSessionUnlessOptedInOrRecentlyTouched() {
        val t0 = 100_000L
        assertFalse(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true
            )
        )
        assertTrue(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true,
                allowPhoneMapDuringCarSession = true
            )
        )
        assertTrue(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true,
                allowPhoneMapDuringCarSession = false,
                lastPhoneMapInteractionAtMs = t0,
                nowMs = t0 + 30_000L
            )
        )
        assertFalse(
            shouldKeepPhoneMapActive(
                isLifecycleResumed = true,
                isMapTabActive = true,
                carSessionActive = true,
                allowPhoneMapDuringCarSession = false,
                lastPhoneMapInteractionAtMs = t0,
                nowMs = t0 + 61_000L
            )
        )
    }

    // 2
    @Test
    fun opus01_routeProjectionCache_isBitEquivalentAndProjectsEachEventOnce() {
        val origin = LatLngPoint(41.0300, -73.7600)
        val route = ArrayList<LatLngPoint>(2_500)
        for (i in 0 until 2_500) {
            route.add(offsetPoint(origin, northMeters = i * 2.0, eastMeters = if (i % 10 < 5) 0.0 else 0.5))
        }
        val cache = RouteProjectionCache(route)

        val alerts = (0 until 139).map { idx ->
            val key = "sabre_evt_$idx"
            val pt = offsetPoint(origin, northMeters = idx * 30.0 + 10.0, eastMeters = 2.0)
            key to pt
        }

        // Uncached baseline vs cached first pass
        val baselineResults = alerts.map { (_, pt) ->
            cache.projectUncached(pt)
        }
        val freshCache = RouteProjectionCache(route)
        val carPt = offsetPoint(origin, northMeters = 500.0, eastMeters = 0.0)

        for (i in alerts.indices) {
            val (key, pt) = alerts[i]
            val cached = freshCache.projectEventCached(key, pt)
            val base = baselineResults[i]
            assertNotNull(cached)
            assertNotNull(base)
            assertEquals(base!!.first.toRawBits(), cached!!.first.toRawBits())
            assertEquals(base.second.toRawBits(), cached.second.toRawBits())

            val opUncached = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = pt.lat,
                eventLng = pt.lng,
                carPoint = carPt,
                carHeadingDeg = 0.0,
                routePoints = route
            )
            val opCached = WzSabreMarkerDrawables.computePassedEventOpacity(
                eventLat = pt.lat,
                eventLng = pt.lng,
                carPoint = carPt,
                carHeadingDeg = 0.0,
                routePoints = route,
                routeProjection = freshCache,
                eventKey = key
            )
            assertEquals(opUncached.toRawBits(), opCached.toRawBits())

            val culledUncached = WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = pt.lat,
                eventLng = pt.lng,
                carPoint = carPt,
                carHeadingDeg = 0.0,
                routePoints = route
            )
            val culledCached = WzSabreMarkerDrawables.isEventCulledAfterPassing(
                eventLat = pt.lat,
                eventLng = pt.lng,
                carPoint = carPt,
                carHeadingDeg = 0.0,
                routePoints = route,
                routeProjection = freshCache,
                eventKey = key
            )
            assertEquals(culledUncached, culledCached)
        }

        val countAfterFirstPass = freshCache.projectionCount
        // Re-project every static event once more — must be memo hits (no new projections)
        for ((key, pt) in alerts) {
            freshCache.projectEventCached(key, pt)
        }
        assertEquals(countAfterFirstPass, freshCache.projectionCount)

        // Isolate static event projection count directly
        val isolated = RouteProjectionCache(route)
        for (round in 0 until 3) {
            for ((key, pt) in alerts) {
                isolated.projectEventCached(key, pt)
            }
        }
        assertEquals(139, isolated.projectionCount)
    }

    // 3
    @Test
    fun p0_liveSabreTimestampJitterDoesNotRefreshHeatmap() {
        val base = SabreHistoricalAlert(
            id = "sabre_live_1",
            lat = 41.03500,
            lng = -73.76000,
            type = SabreAlertType.POLICE,
            roadName = "I-287 E",
            hitCount = 1,
            firstSeenMs = 1_000L,
            lastSeenMs = 10_000L
        )
        val jittered = base.copy(lastSeenMs = 15_000L)
        assertFalse(
            RadarHeatmapTileProvider.shouldRefreshLiveSabreHeatmapEntry(
                previous = base,
                candidate = jittered
            )
        )

        val movedPt = offsetPoint(LatLngPoint(base.lat, base.lng), northMeters = 20.0, eastMeters = 0.0)
        val moved = base.copy(lat = movedPt.lat, lng = movedPt.lng, lastSeenMs = 20_000L)
        assertTrue(
            RadarHeatmapTileProvider.shouldRefreshLiveSabreHeatmapEntry(
                previous = base,
                candidate = moved
            )
        )

        val retyped = base.copy(type = SabreAlertType.SPEED_TRAP, lastSeenMs = 20_000L)
        assertTrue(
            RadarHeatmapTileProvider.shouldRefreshLiveSabreHeatmapEntry(
                previous = base,
                candidate = retyped
            )
        )

        val provider = RadarHeatmapTileProvider(colorScheme = HeatmapColorScheme.SABRE_TRAP)
        assertTrue(provider.appendLiveSabreAlerts(listOf(base)))
        val genAfterInsert = provider.cacheGeneration

        assertFalse(provider.appendLiveSabreAlerts(listOf(jittered)))
        assertEquals(genAfterInsert, provider.cacheGeneration)

        assertTrue(provider.appendLiveSabreAlerts(listOf(moved)))
        assertTrue(provider.cacheGeneration > genAfterInsert)
    }

    // 4
    @Test
    fun p0_idea01Prefilter_keepsOnlyNearbyTrafficLights_andGridDedupeEqualsLegacy() {
        val anchor = LatLngPoint(41.0400, -73.7650)
        val hotspot = ConfirmedMrcdHotspotAnchor(
            id = "mrcd_hs_1",
            anchorLat = anchor.lat,
            anchorLon = anchor.lng,
            centroidLat = anchor.lat,
            centroidLon = anchor.lng,
            usedPeakRssiAnchor = true,
            bearingDeg = 0.0,
            distinctPassCount = 3,
            totalHitCount = 6,
            peakStrengthTen = 8
        )
        val nearLightPt = offsetPoint(anchor, northMeters = 20.0, eastMeters = 10.0)
        val nearStopPt = offsetPoint(anchor, northMeters = 10.0, eastMeters = 5.0)
        val farLightPt = offsetPoint(anchor, northMeters = 2_000.0, eastMeters = 0.0)
        val externalNodes = listOf(
            ExternalRoadControlNode("tl_near", RoadControlType.TRAFFIC_LIGHT, nearLightPt.lat, nearLightPt.lng),
            ExternalRoadControlNode("st_near", RoadControlType.STOP_SIGN, nearStopPt.lat, nearStopPt.lng),
            ExternalRoadControlNode("tl_far", RoadControlType.TRAFFIC_LIGHT, farLightPt.lat, farLightPt.lng)
        )
        val prefiltered = RoadControlLearningEngine.prefilterTrafficLightNodesNearMrcdHotspots(
            externalNodes = externalNodes,
            hotspots = listOf(hotspot)
        )
        assertEquals(listOf("tl_near"), prefiltered.map { it.id })

        // Order-preserving O(N) grid dedupe equals legacy O(N^2) ID order & USER_LOCKED survives
        val sampleOrigin = LatLngPoint(41.0500, -73.7500)
        val lockedPt = offsetPoint(sampleOrigin, northMeters = 0.0, eastMeters = 0.0)
        val locked = LearnedRoadControlEntity(
            id = "user_lock_1",
            controlType = RoadControlType.STOP_SIGN.name,
            latitude = lockedPt.lat,
            longitude = lockedPt.lng,
            roadName = "Main St",
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true
        )
        val osmNodes = (0 until 120).map { i ->
            val pt = offsetPoint(sampleOrigin, northMeters = (i % 15) * 10.0, eastMeters = (i / 15) * 10.0)
            ExternalRoadControlNode(
                id = "osm_$i",
                controlType = if (i % 3 == 0) RoadControlType.TRAFFIC_LIGHT else RoadControlType.STOP_SIGN,
                latitude = pt.lat,
                longitude = pt.lng
            )
        }

        val resolved = RoadControlLearningEngine.resolveEffectiveRoadControls(
            externalNodes = osmNodes,
            localOverrides = listOf(locked),
            dedupeRadiusMeters = 18.0
        )
        assertTrue(resolved.any { it.id == "user_lock_1" && it.source == RoadControlSource.USER_LOCKED })

        val lockedResolved = ResolvedRoadControl(
            id = locked.id,
            controlType = RoadControlType.STOP_SIGN,
            latitude = locked.latitude,
            longitude = locked.longitude,
            headingDeg = null,
            roadName = locked.roadName.orEmpty(),
            source = RoadControlSource.USER_LOCKED,
            status = RoadControlStatus.CONFIRMED,
            userLocked = true
        )
        val preDedupe = buildList {
            add(lockedResolved)
            for (ext in osmNodes) {
                if (AheadFilter.haversineMeters(LatLngPoint(ext.latitude, ext.longitude), lockedPt) <= 25.0) continue
                add(
                    ResolvedRoadControl(
                        id = ext.id,
                        controlType = ext.controlType,
                        latitude = ext.latitude,
                        longitude = ext.longitude,
                        headingDeg = null,
                        roadName = "",
                        source = RoadControlSource.OSM,
                        status = RoadControlStatus.CONFIRMED,
                        userLocked = false
                    )
                )
            }
        }
        val legacy = legacyOrderPreservingDedupe(preDedupe, dedupeRadiusMeters = 18.0)
        assertEquals(legacy.map { it.id }, resolved.map { it.id })

        // 30k-node resolve performance < 1,000 ms
        val bigNodes = (0 until 30_000).map { i ->
            val row = i / 200
            val col = i % 200
            ExternalRoadControlNode(
                id = "big_$i",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = 41.0 + row * 0.0005,
                longitude = -74.0 + col * 0.0005
            )
        }
        val startNs = System.nanoTime()
        val bigResolved = RoadControlLearningEngine.resolveEffectiveRoadControls(
            externalNodes = bigNodes,
            localOverrides = emptyList(),
            dedupeRadiusMeters = 18.0
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected non-empty resolved list", bigResolved.isNotEmpty())
        assertTrue("Expected 30k-node resolve < 1000ms, got ${elapsedMs}ms", elapsedMs < 1_000L)
    }

    // 5
    @Test
    fun opus03_dedupeIsCancellable_andRecomputeCoalesces() {
        val nodes = (0 until 5_000).map { i ->
            ExternalRoadControlNode(
                id = "c_$i",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = 41.0 + (i / 100) * 0.0004,
                longitude = -73.8 + (i % 100) * 0.0004
            )
        }
        var checks = 0
        val aborted = RoadControlLearningEngine.resolveEffectiveRoadControls(
            externalNodes = nodes,
            localOverrides = emptyList(),
            isCancelled = {
                checks++
                checks >= 2
            }
        )
        assertTrue("Expected early abort returning empty list", aborted.isEmpty())

        assertFalse(
            RadarForegroundService.shouldStartIdea01Recompute(
                lastStartedAtMs = 10_000L,
                nowMs = 15_000L,
                inFlight = true
            )
        )
        assertFalse(
            RadarForegroundService.shouldStartIdea01Recompute(
                lastStartedAtMs = 10_000L,
                nowMs = 11_500L,
                inFlight = false,
                minIntervalMs = 2_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldStartIdea01Recompute(
                lastStartedAtMs = 10_000L,
                nowMs = 12_000L,
                inFlight = false,
                minIntervalMs = 2_000L
            )
        )
    }

    // 6
    @Test
    fun p1_overpassBackoffAndPassExclusion() {
        assertEquals(120_000L, RoadControlLearningEngine.computeOsmFailureBackoffMs(1))
        assertEquals(300_000L, RoadControlLearningEngine.computeOsmFailureBackoffMs(2))
        assertEquals(900_000L, RoadControlLearningEngine.computeOsmFailureBackoffMs(3))
        assertEquals(1_800_000L, RoadControlLearningEngine.computeOsmFailureBackoffMs(4))
        assertEquals(1_800_000L, RoadControlLearningEngine.computeOsmFailureBackoffMs(9))

        assertTrue(
            OverpassRoadControlProvider.shouldExcludeEndpointForPass(
                httpCode = 504,
                isTimeout = false,
                isOverpassRemark = false,
                isManualRetry = false
            )
        )
        assertFalse(
            OverpassRoadControlProvider.shouldExcludeEndpointForPass(
                httpCode = 504,
                isTimeout = false,
                isOverpassRemark = false,
                isManualRetry = true
            )
        )

        val pt = LatLngPoint(41.03, -73.76)
        assertFalse(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = pt,
                sanitizedRadiusMi = 10,
                nowMs = 60_000L,
                lastSuccess = null,
                lastFailureAtMs = 1_000L,
                forceRefresh = false,
                consecutiveFailures = 1
            )
        )
        assertTrue(
            RoadControlLearningEngine.shouldRefreshOsmRoadControls(
                currentPoint = pt,
                sanitizedRadiusMi = 10,
                nowMs = 60_000L,
                lastSuccess = null,
                lastFailureAtMs = 1_000L,
                forceRefresh = true,
                consecutiveFailures = 4
            )
        )
    }

    // 7
    @Test
    fun opus02_staticCameraAnnounceIsIdempotentWithinCooldown() {
        val t0 = 50_000L
        assertTrue(
            RadarForegroundService.shouldAnnounceStaticCamera(
                lastAnnouncedId = null,
                lastAnnouncedAtMs = 0L,
                cameraId = "cam_1",
                nowMs = t0
            )
        )
        assertFalse(
            RadarForegroundService.shouldAnnounceStaticCamera(
                lastAnnouncedId = "cam_1",
                lastAnnouncedAtMs = t0,
                cameraId = "cam_1",
                nowMs = t0 + 34_999L,
                cooldownMs = 35_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldAnnounceStaticCamera(
                lastAnnouncedId = "cam_1",
                lastAnnouncedAtMs = t0,
                cameraId = "cam_1",
                nowMs = t0 + 35_000L,
                cooldownMs = 35_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldAnnounceStaticCamera(
                lastAnnouncedId = "cam_1",
                lastAnnouncedAtMs = t0,
                cameraId = "cam_2",
                nowMs = t0 + 5_000L,
                cooldownMs = 35_000L
            )
        )
    }

    // 8
    @Test
    fun bug02_activeNavRoadPublish_respectsStaleGarageGuard() {
        assertTrue(
            RadarForegroundService.shouldPublishCurrentRoadNameUpdate(
                currentPublishedRoad = "Main St",
                candidateRoad = "Bank St",
                isActiveNav = true,
                isActiveNavHighwayStep = false,
                staleGarageStreet = "110 Prospect St"
            )
        )
        assertFalse(
            RadarForegroundService.shouldPublishCurrentRoadNameUpdate(
                currentPublishedRoad = "Bank St",
                candidateRoad = "110 Prospect St",
                isActiveNav = true,
                isActiveNavHighwayStep = false,
                staleGarageStreet = "110 Prospect St"
            )
        )
        assertFalse(
            RadarForegroundService.shouldPublishCurrentRoadNameUpdate(
                currentPublishedRoad = "I-287 E",
                candidateRoad = "Westchester Ave",
                isActiveNav = true,
                isActiveNavHighwayStep = true,
                staleGarageStreet = null
            )
        )
    }

    // 9
    @Test
    fun bug02_garageMuteLogDedupe_suppressesFlappingKeys() {
        val t0 = 10_000L
        assertTrue(
            RadarForegroundService.shouldEmitGarageMuteDiagnosticLog(
                previousKey = "KEY_A",
                previousLoggedAtMs = t0,
                nextKey = "KEY_B",
                nowMs = t0 + 2_000L,
                minRepeatIntervalMs = 15_000L,
                perKeyLastEmitAtMs = mapOf("KEY_A" to t0)
            )
        )
        assertFalse(
            RadarForegroundService.shouldEmitGarageMuteDiagnosticLog(
                previousKey = "KEY_A",
                previousLoggedAtMs = t0,
                nextKey = "KEY_A",
                nowMs = t0 + 5_000L,
                minRepeatIntervalMs = 15_000L,
                perKeyLastEmitAtMs = mapOf("KEY_A" to t0)
            )
        )
        // A -> B -> A flapping within 15s suppressed via perKeyLastEmitAtMs
        assertFalse(
            RadarForegroundService.shouldEmitGarageMuteDiagnosticLog(
                previousKey = "KEY_B",
                previousLoggedAtMs = t0 + 2_000L,
                nextKey = "KEY_A",
                nowMs = t0 + 6_000L,
                minRepeatIntervalMs = 15_000L,
                perKeyLastEmitAtMs = mapOf("KEY_A" to t0, "KEY_B" to t0 + 2_000L)
            )
        )
        assertTrue(
            RadarForegroundService.shouldEmitGarageMuteDiagnosticLog(
                previousKey = "KEY_B",
                previousLoggedAtMs = t0 + 10_000L,
                nextKey = "KEY_A",
                nowMs = t0 + 15_000L,
                minRepeatIntervalMs = 15_000L,
                perKeyLastEmitAtMs = mapOf("KEY_A" to t0, "KEY_B" to t0 + 10_000L)
            )
        )
    }

    // 10
    @Test
    fun bug03_alignedTurnAdvancesOnlyWithLateralProof() {
        // Aligned 86 deg, 14m shy, lateral 4.0m -> true
        assertTrue(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 14.0,
                projectedProgressMeters = 46.0,
                stepTargetOffsetMeters = 60.0,
                vehicleBearingDeg = 86.0,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0,
                lateralToNextLegMeters = 4.0
            )
        )
        // Lateral null -> false
        assertFalse(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 14.0,
                projectedProgressMeters = 46.0,
                stepTargetOffsetMeters = 60.0,
                vehicleBearingDeg = 86.0,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0,
                lateralToNextLegMeters = null
            )
        )
        // Unaligned 2 deg -> false
        assertFalse(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 14.0,
                projectedProgressMeters = 46.0,
                stepTargetOffsetMeters = 60.0,
                vehicleBearingDeg = 2.0,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0,
                lateralToNextLegMeters = 4.0
            )
        )

        // Step11212 triplet intact
        assertFalse(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 17.0,
                projectedProgressMeters = 77.0,
                stepTargetOffsetMeters = 60.0,
                vehicleBearingDeg = 5.0,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0
            )
        )
        assertTrue(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 17.0,
                projectedProgressMeters = 77.0,
                stepTargetOffsetMeters = 60.0,
                vehicleBearingDeg = 82.0,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0
            )
        )
        assertTrue(
            NavigatorHolder.shouldAdvanceActiveManeuverStep(
                maneuverDirection = ManeuverDirection.RIGHT,
                distanceToManeuverMeters = 32.0,
                projectedProgressMeters = 92.0,
                stepTargetOffsetMeters = 60.0,
                vehicleBearingDeg = 40.0,
                approachLegBearingDeg = 0.0,
                nextLegBearingDeg = 90.0
            )
        )
    }

    // 11
    @Test
    fun bug04_favoriteLatch_onlyWhileLockHeld() {
        assertEquals(
            "18 Vermont Ave",
            RadarForegroundService.resolveLatchedFavoritePinnedStreet(
                favoriteStreet = "Vermont Avenue",
                cleanedCandidate = "Vermont Avenue",
                previousLockedStreet = "18 Vermont Ave",
                inSavedGarageFootprint = false,
                lockStillHeld = true
            )
        )
        assertTrue(
            RadarForegroundService.shouldPreserveNumberedRoadOverUnnumberedSnap(
                currentRoadName = "18 Vermont Ave",
                candidateRoadName = "Vermont Avenue",
                speedMph = 10.0,
                lockedFavoriteId = "fav_home"
            )
        )
        assertFalse(
            BackgroundPollingCoordinator.shouldAllowPolledRoadNameOverwrite(
                currentRoadName = "18 Vermont Ave",
                candidateRoadName = "Vermont Avenue",
                speedMph = 10.0,
                lockedFavoriteId = "fav_home"
            )
        )
        assertEquals(
            "18 Vermont Ave",
            AddressDisplayFormatter.formatCurrentRoadForDisplay(
                currentRoadRaw = "18 Vermont Ave",
                activeNavState = ActiveNavigationState(),
                isWithinLockedFavoriteOrArrivalZone = true
            )
        )

        // Step11213 unlocked 140m case stays isLocked == false
        val prospectStart = LatLngPoint(41.03200, -73.76500)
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

    // 12
    @Test
    fun bug05_coSignedDedupe_isSuffixGated() {
        val us9wGeneric = UniversalRoadFormatter.formatRoad("US-9W N • Route 9W", supportsRouteShields = true)
        assertEquals(1, us9wGeneric.badges.size)
        assertEquals(RouteBadgeKind.US_HIGHWAY, us9wGeneric.badges.single().kind)

        val us9wNy9w = UniversalRoadFormatter.formatRoad("US-9W N • NY-9W N", supportsRouteShields = true)
        assertEquals(1, us9wNy9w.badges.size)
        assertEquals(RouteBadgeKind.US_HIGHWAY, us9wNy9w.badges.single().kind)

        val us9Token = RouteBadgeToken("US_HIGHWAY", RouteBadgeKind.US_HIGHWAY, "US", "9W", "N", "US-9W N")
        val ny9Token = RouteBadgeToken("STATE_ROUTE", RouteBadgeKind.STATE_ROUTE, "NY", "9W", "N", "NY-9W N")
        assertTrue(UniversalRoadFormatter.areCoSignedEquivalentRouteBadges(us9Token, ny9Token))

        val ny119 = UniversalRoadFormatter.formatRoad("NY-119 • Westchester Ave", supportsRouteShields = true)
        assertEquals(1, ny119.badges.size)
        assertEquals(RouteBadgeKind.STATE_ROUTE, ny119.badges.single().kind)

        val i287Us1 = UniversalRoadFormatter.formatRoad("I-287 E • US-1 N", supportsRouteShields = true)
        assertEquals(2, i287Us1.badges.size)

        val cr505 = UniversalRoadFormatter.formatRoad("NJ-CR-505 • E Palisade Ave", supportsRouteShields = true)
        assertEquals("E Palisade Ave • CH 505", cr505.plainText)
        assertEquals(RouteBadgeKind.COUNTY_ROUTE, cr505.badges.single().kind)
    }

    // 13
    @Test
    fun bug05_displayExitNumber_doesNotLeakIntoHighwayClassification() {
        assertNull(
            TomTomRoutingClient.extractExitNumber(
                explicitExitNumber = null,
                signpostExitNumber = null,
                maneuverRaw = "BEAR_RIGHT",
                message = "Take exit 1"
            )
        )
        assertEquals(
            "1",
            TomTomRoutingClient.resolveDisplayExitNumber(
                strictExitNumber = null,
                maneuverRaw = "BEAR_RIGHT",
                message = "Take exit 1"
            )
        )
        assertNull(
            TomTomRoutingClient.resolveDisplayExitNumber(
                strictExitNumber = null,
                maneuverRaw = "ROUNDABOUT_RIGHT",
                message = "Take exit 1"
            )
        )
        assertEquals(
            "I-287 E",
            stripLeadingExitPrefixForPrimaryRoad("Take exit 1 onto I-287 E")
        )
        assertEquals(
            "NY-119",
            stripLeadingExitPrefixForPrimaryRoad("Exit 9A: NY-119")
        )
    }

    // 14
    @Test
    fun bug05_cardinalAlignment_andContinuationReconcile() {
        assertEquals(
            "I-287 E",
            AddressDisplayFormatter.formatCurrentRoadForDisplay("I-287 E", ActiveNavigationState())
        )
        assertEquals(
            "US-9W S",
            AddressDisplayFormatter.formatCurrentRoadForDisplay(
                currentRoadRaw = "US-9W N",
                activeNavState = ActiveNavigationState(),
                bearingDeg = 185.0
            )
        )
        assertEquals(
            "US-9W N",
            AddressDisplayFormatter.reconcileContinuationStepRoadCardinal(
                stepRoadRaw = "US-9W S",
                maneuverDirection = ManeuverDirection.SLIGHT_LEFT,
                outgoingBearingDeg = 5.0
            )
        )
    }

    // 15
    @Test
    fun bug06_twoStopSignRule() {
        val stopPt = LatLngPoint(41.03500, -73.76000)
        val extStop = ExternalRoadControlNode("stop_1", RoadControlType.STOP_SIGN, stopPt.lat, stopPt.lng, "Oak St")
        val surfacedStop = UpcomingRoadControl(
            id = "stop_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = stopPt.lat,
            longitude = stopPt.lng,
            distanceMeters = 50,
            headingDeg = 0.0,
            roadName = "Oak St",
            source = RoadControlSource.OSM,
            status = RoadControlStatus.CONFIRMED
        )

        // Pass 1: roll-through (< 20 mph) -> Strike 1
        var (res, obs) = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = emptyList(),
            activeObservations = emptyMap(),
            surfacedUpcomingControls = listOf(surfacedStop),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -50.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 15.0,
            nowMs = 1_000L
        )
        val mid1 = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = res.updatedEntries,
            activeObservations = obs,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -5.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 15.0,
            nowMs = 3_000L
        )
        val after1 = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = mid1.first.updatedEntries,
            activeObservations = mid1.second,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = 15.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 16.0,
            nowMs = 6_000L
        )
        assertEquals(1, after1.first.updatedEntries.single().passCount)
        assertFalse(after1.first.updatedEntries.single().isConfirmedIgnored)

        // Valid stop (<= 5.5 mph) resets Strike 1 to 0
        val stopResetArm = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = after1.first.updatedEntries,
            activeObservations = emptyMap(),
            surfacedUpcomingControls = listOf(surfacedStop),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -45.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 14.0,
            nowMs = 50_000L
        )
        val stopResetValid = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = stopResetArm.first.updatedEntries,
            activeObservations = stopResetArm.second,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -3.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 4.0,
            nowMs = 54_000L
        )
        assertTrue(stopResetValid.first.updatedEntries.isEmpty())

        // Two consecutive roll-throughs (< 20 mph) confirm ignore
        val r1a = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = emptyList(),
            activeObservations = emptyMap(),
            surfacedUpcomingControls = listOf(surfacedStop),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -45.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 15.0,
            nowMs = 100_000L
        )
        val r1b = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = r1a.first.updatedEntries,
            activeObservations = r1a.second,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -2.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 15.0,
            nowMs = 103_000L
        )
        val r1c = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = r1b.first.updatedEntries,
            activeObservations = r1b.second,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = 15.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 15.0,
            nowMs = 106_000L
        )
        assertEquals(1, r1c.first.updatedEntries.single().passCount)

        val r2a = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = r1c.first.updatedEntries,
            activeObservations = emptyMap(),
            surfacedUpcomingControls = listOf(surfacedStop),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -45.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 16.0,
            nowMs = 150_000L
        )
        val r2b = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = r2a.first.updatedEntries,
            activeObservations = r2a.second,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -2.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 16.0,
            nowMs = 153_000L
        )
        val r2c = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = r2b.first.updatedEntries,
            activeObservations = r2b.second,
            surfacedUpcomingControls = emptyList(),
            externalNodes = listOf(extStop),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = 15.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 16.0,
            nowMs = 156_000L
        )
        assertTrue(r2c.first.updatedEntries.single().isConfirmedIgnored)

        // TRAFFIC_LIGHT immune
        val lightNode = ExternalRoadControlNode("tl_1", RoadControlType.TRAFFIC_LIGHT, stopPt.lat, stopPt.lng)
        val lightAlert = surfacedStop.copy(id = "tl_1", controlType = RoadControlType.TRAFFIC_LIGHT)
        val lightEval = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = emptyList(),
            activeObservations = emptyMap(),
            surfacedUpcomingControls = listOf(lightAlert),
            externalNodes = listOf(lightNode),
            localOverrides = emptyList(),
            carPt = offsetPoint(stopPt, northMeters = -40.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 18.0,
            nowMs = 200_000L
        )
        assertTrue(lightEval.second.isEmpty())

        // USER_LOCKED within 25m immune
        val lockedPt = offsetPoint(stopPt, northMeters = 10.0, eastMeters = 0.0)
        val lockedOverride = LearnedRoadControlEntity(
            id = "locked_stop",
            controlType = RoadControlType.STOP_SIGN.name,
            latitude = lockedPt.lat,
            longitude = lockedPt.lng,
            status = LearnedRoadControlEntity.STATUS_CONFIRMED,
            userLocked = true
        )
        val lockedEval = RoadControlLearningEngine.evaluateTwoStopSignRuleTick(
            existingEntries = emptyList(),
            activeObservations = emptyMap(),
            surfacedUpcomingControls = listOf(surfacedStop),
            externalNodes = listOf(extStop),
            localOverrides = listOf(lockedOverride),
            carPt = offsetPoint(stopPt, northMeters = -40.0, eastMeters = 0.0),
            carHeadingDeg = 0.0,
            speedMph = 18.0,
            nowMs = 210_000L
        )
        assertTrue(lockedEval.second.isEmpty())
    }

    // 16
    @Test
    fun bug07_aiTierDefaultsMigrationTimeoutsAndFallbacks() {
        assertEquals("gemini-4-helium", AiModelOverrides.defaultCopilotModelForTier(AiKeyTier.AUTO))
        assertEquals("gemini-4-hydrogen", AiModelOverrides.defaultTaggingModelForTier(AiKeyTier.AUTO))
        assertEquals("gemini-4-helium", AiModelOverrides.defaultCopilotModelForTier(AiKeyTier.PAID))
        assertEquals("gemini-4-hydrogen", AiModelOverrides.defaultTaggingModelForTier(AiKeyTier.PAID))
        assertEquals("gemini-3.8-flash", AiModelOverrides.defaultCopilotModelForTier(AiKeyTier.FREE))
        assertEquals("gemini-3.5-flash-lite", AiModelOverrides.defaultTaggingModelForTier(AiKeyTier.FREE))

        assertEquals(
            "gemini-4-helium",
            AiModelOverrides.normalizeCopilotModelId("gemini-4-argon")
        )
        assertFalse(AiModelOverrides.TAGGING_ALLOWED_MODEL_IDS.contains("gemini-4-neon"))
        assertFalse(AiModelOverrides.TAGGING_ALLOWED_MODEL_IDS.contains("gemini-4-carbon"))
        assertFalse(AiModelOverrides.TAGGING_ALLOWED_MODEL_IDS.contains("gemini-4-argon"))

        val optionIds = DIAGNOSTICS_AI_TAGGING_MODEL_OPTIONS.map { it.modelId }
        assertFalse(optionIds.contains("gemini-4-neon"))
        assertFalse(optionIds.contains("gemini-4-carbon"))
        assertFalse(optionIds.contains("gemini-4-argon"))

        assertEquals(
            "gemini-3.8-flash-preview-custom",
            AiModelOverrides.normalizeCopilotModelId("gemini-3.8-flash-preview-custom")
        )
        assertEquals(
            "gemini-3.8-flash-preview-custom",
            AiModelOverrides.effectiveCopilotModelIdForTier("gemini-3.8-flash-preview-custom", AiKeyTier.FREE)
        )

        val freePolicy = RadarAiRepository.resolveAiTierExecutionPolicy(
            configuredTier = AiKeyTier.FREE,
            modelId = AiModelOverrides.MODEL_GEMINI_3_8_FLASH,
            isBackgroundTagging = true
        )
        assertTrue(freePolicy.readTimeoutSec >= 20L)

        val neonPolicy = RadarAiRepository.resolveAiTierExecutionPolicy(
            configuredTier = AiKeyTier.PAID,
            modelId = AiModelOverrides.MODEL_GEMINI_4_NEON
        )
        assertTrue(neonPolicy.readTimeoutSec >= 60L)

        val carbonPolicy = RadarAiRepository.resolveAiTierExecutionPolicy(
            configuredTier = AiKeyTier.PAID,
            modelId = AiModelOverrides.MODEL_GEMINI_4_CARBON
        )
        assertTrue(carbonPolicy.readTimeoutSec >= 85L)

        assertTrue(
            UnidenThreatSummaryService.formatThreatSummaryTimeoutMessage(30_000L).contains("30 seconds")
        )

        val fallbackChain = RadarAiRepository.resolveSessionFallbackModelChain(
            requestedModelId = AiModelOverrides.MODEL_GEMINI_4_HELIUM,
            tier = AiKeyTier.AUTO,
            sessionPinnedFallbacks = mapOf(
                AiModelOverrides.MODEL_GEMINI_4_HELIUM to AiModelOverrides.MODEL_GEMINI_3_8_FLASH
            )
        )
        assertEquals(AiModelOverrides.MODEL_GEMINI_3_8_FLASH, fallbackChain.first())

        assertEquals("gemini_api_key_tier_auto", geminiApiKeyTierTestTag(AiKeyTier.AUTO))
        assertEquals("gemini_api_key_tier_paid", geminiApiKeyTierTestTag(AiKeyTier.PAID))
        assertEquals("gemini_api_key_tier_free", geminiApiKeyTierTestTag(AiKeyTier.FREE))
    }

    // 17
    @Test
    fun bug07_cameraBadgeLabelAndCompactHeader() {
        assertEquals("RED LIGHT", RadarNavHudBinder.formatCameraTypeBadgeLabel(TrafficCameraType.RED_LIGHT_CAMERA))
        assertEquals("R8 GPS", RadarNavHudBinder.formatCameraSourceBadgeLabel("DETECTOR_GPS", "R8"))
        assertEquals("Detector GPS", RadarNavHudBinder.formatCameraSourceBadgeLabel("DETECTOR_GPS"))

        val alert = ActiveCameraAlert(
            camera = TrafficCamera(
                id = "cam_r8_1",
                type = TrafficCameraType.RED_LIGHT_CAMERA,
                lat = 41.035,
                lng = -73.760,
                roadName = "Main St",
                source = "DETECTOR_GPS"
            ),
            distanceMeters = 200
        )
        val threat = RadarNavHudBinder.buildStaticCameraThreatItem(alert, detectorShortName = "R8")
        assertFalse(threat.primaryHeader.contains("DETECTOR_GPS"))
        assertFalse(threat.contextSubtitle.contains("DETECTOR_GPS"))
        assertFalse(threat.badgeLabel.contains("DETECTOR_GPS"))
        assertEquals("RED LIGHT", threat.badgeLabel)
        assertTrue(threat.contextSubtitle.contains("R8 GPS"))
    }

    // 18
    @Test
    fun invariants_sourceScan() {
        val rootDir = resolveProjectRootDir()
        val mainJavaDir = File(rootDir, "app/src/main/java")
        assertTrue("Missing $mainJavaDir", mainJavaDir.isDirectory)

        val btMuteViolations = ArrayList<String>()
        val iconNullViolations = ArrayList<String>()
        val kotlinFiles = mainJavaDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val iconNullRegex = Regex("""marker\.icon\s*=\s*null|setIcon\(\s*null\s*\)""")

        for (file in kotlinFiles) {
            val content = file.readText()
            if (content.contains("\"BTreqMUTE:3\"")) {
                btMuteViolations.add(file.path)
            }
            if (iconNullRegex.containsMatchIn(content)) {
                iconNullViolations.add(file.path)
            }
        }
        assertTrue("Forbidden BTreqMUTE:3 literal found: $btMuteViolations", btMuteViolations.isEmpty())
        assertTrue("Forbidden marker.icon=null / setIcon(null) found: $iconNullViolations", iconNullViolations.isEmpty())

        val dbFile = File(mainJavaDir, "com/example/db/RadarAlertDatabase.kt")
        assertTrue("Missing RadarAlertDatabase.kt", dbFile.isFile)
        assertTrue(
            "Expected Room version = 7",
            Regex("""version\s*=\s*7\b""").containsMatchIn(dbFile.readText())
        )

        val phoneDir = File(mainJavaDir, "com/example/phone")
        val settingsFiles = phoneDir.listFiles { f ->
            f.isFile && f.name.startsWith("Settings") && f.name.endsWith(".kt")
        }.orEmpty()
        assertTrue("Expected Settings*.kt files", settingsFiles.isNotEmpty())
        val tagRegex = Regex("""testTag\("([^"]+)"\)""")
        val uniqueTags = LinkedHashSet<String>()
        for (file in settingsFiles) {
            for (m in tagRegex.findAll(file.readText())) {
                uniqueTags.add(m.groupValues[1])
            }
        }
        assertTrue("Expected >= 187 unique Settings testTags, got ${uniqueTags.size}", uniqueTags.size >= 187)
    }
}
