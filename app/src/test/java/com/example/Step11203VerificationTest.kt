package com.example

import com.example.audio.AlertAudioManager
import com.example.auto.ArrivalDebriefMapController
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.DestinationSearchScreen
import com.example.auto.RadarNavStateObserver
import com.example.auto.RadarNavSurfaceController
import com.example.auto.StartupDestinationChipSelector
import com.example.db.AutoMuteZoneEntity
import com.example.db.RouteBreadcrumbEntity
import com.example.phone.canReusePhoneVectorLabelOverlay
import com.example.sabre.SabreClient
import com.example.service.GpsSignalLossMonitor
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.service.RoadControlLearningEngine
import com.example.service.RouteBreadcrumbRepository
import com.example.service.TunnelDeadReckoningEngine
import com.example.service.UnidenTelemetryCoordinator
import com.example.service.VehicleProfileMonitor
import com.example.state.ActiveThreatCategory
import com.example.state.ActiveThreatItem
import com.example.state.ActiveThreatSource
import com.example.state.ActiveThreatUiState
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.HeatMapCluster
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRouteStep
import com.example.state.ParkedVehiclePin
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.UpcomingHotspotAlert
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleIdentity
import com.example.state.VehicleProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM verification suite for Phase 11.20.3 Final (`104.11.20.3`),
 * covering Slices 1–6 (`103.11.20.3a-1` through `103.11.20.3d-2`) and the
 * `AUD-08` Part 1 omnidirectional AA lockout ring delegation.
 */
class Step11203VerificationTest {

    // ── Slice 1: Routing, Along-Route Arrived, Split-Junction & Road-Control Clustering ──

    @Test
    fun routingGuardsAlongRouteArrivalAndRoadControlClustering() {
        // Straight-line close with an upcoming turn MUST NOT declare arrival
        assertFalse(
            NavigatorHolder.shouldDeclareRouteArrival(
                straightLineDistToDestMeters = 18.0,
                alongRouteRemainingMeters = 180.0,
                remainingTurnManeuvers = 1,
                speedMph = 8.0,
                horizontalAccuracyMeters = 8f
            )
        )
        // Final leg with zero remaining turns and short along-route remaining DOES arrive
        assertTrue(
            NavigatorHolder.shouldDeclareRouteArrival(
                straightLineDistToDestMeters = 18.0,
                alongRouteRemainingMeters = 25.0,
                remainingTurnManeuvers = 0,
                speedMph = 5.0,
                horizontalAccuracyMeters = 8f
            )
        )

        // Final-approach house-number promotion requires 0 remaining turns and <= 483 m
        assertFalse(
            NavigatorHolder.shouldActivateFinalApproachHouseNumber(
                alongRouteRemainingMeters = 120.0,
                remainingTurnManeuvers = 1
            )
        )
        assertTrue(
            NavigatorHolder.shouldActivateFinalApproachHouseNumber(
                alongRouteRemainingMeters = 400.0,
                remainingTurnManeuvers = 0
            )
        )
        assertFalse(
            NavigatorHolder.shouldActivateFinalApproachHouseNumber(
                alongRouteRemainingMeters = 600.0,
                remainingTurnManeuvers = 0
            )
        )

        // Split-junction maneuver advance check
        val advancePastAnchor = NavigatorHolder.shouldAdvanceActiveManeuverStep(
            maneuverDirection = ManeuverDirection.SLIGHT_RIGHT,
            distanceToManeuverMeters = 5.0,
            projectedProgressMeters = 110.0,
            stepTargetOffsetMeters = 100.0,
            vehicleBearingDeg = 30.0,
            approachLegBearingDeg = 0.0,
            nextLegBearingDeg = 32.0
        )
        assertTrue(advancePastAnchor)
        val holdBeforeAnchor = NavigatorHolder.shouldAdvanceActiveManeuverStep(
            maneuverDirection = ManeuverDirection.SLIGHT_RIGHT,
            distanceToManeuverMeters = 12.0,
            projectedProgressMeters = 92.0,
            stepTargetOffsetMeters = 100.0,
            vehicleBearingDeg = 2.0,
            approachLegBearingDeg = 0.0,
            nextLegBearingDeg = 32.0
        )
        assertFalse(holdBeforeAnchor)

        // Remaining turn maneuvers & along-route remaining distance
        val steps = listOf(
            OpenRouteStep("Head north", "Main St", 41.05, -73.85, 200, 20, ManeuverDirection.STRAIGHT),
            OpenRouteStep("Turn right", "Oak Ave", 41.052, -73.85, 100, 15, ManeuverDirection.RIGHT)
        )
        assertEquals(1, NavigatorHolder.countRemainingTurnManeuvers(steps, activeStepIndex = 0))
        // 0.002° latitude ≈ 222.39 m total polyline - 100.0 m progress ≈ 122.39 m remaining
        assertEquals(
            122.4,
            NavigatorHolder.computeAlongRouteRemainingMeters(
                routePoints = listOf(LatLngPoint(41.050, -73.850), LatLngPoint(41.052, -73.850)),
                projectedProgressMeters = 100.0,
                planTotalDistanceMeters = 220
            )!!,
            1.0
        )

        // > 12.0 mph entrance-pin origin-snap ceiling
        assertTrue(NavigatorHolder.isEligibleForEntrancePinOriginSnap(speedMph = 12.0, isGarageMuteActive = true))
        assertFalse(NavigatorHolder.isEligibleForEntrancePinOriginSnap(speedMph = 12.5, isGarageMuteActive = true))
        assertTrue(NavigatorHolder.isEligibleForEntrancePinOriginSnap(speedMph = 6.0, isGarageMuteActive = false))
        assertFalse(NavigatorHolder.isEligibleForEntrancePinOriginSnap(speedMph = Double.NaN, isGarageMuteActive = false))
        assertTrue(NavigatorHolder.isEligibleForEntrancePinOriginSnap(speedMph = Double.NaN, isGarageMuteActive = true))

        // Sequence token fencing & traversed-tail overlap deduplication
        assertTrue(NavigatorHolder.isRouteGenerationCurrent(expectedRouteToken = 42L, currentRouteToken = 42L))
        assertFalse(NavigatorHolder.isRouteGenerationCurrent(expectedRouteToken = 41L, currentRouteToken = 42L))
        val tail = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0505, -73.8500)
        )
        val incoming = listOf(
            LatLngPoint(41.0505, -73.8500),
            LatLngPoint(41.0510, -73.8500)
        )
        assertTrue(NavigatorHolder.computeTraversedTailAppendStartIndex(tail, incoming) >= 1)

        // ~50 m active-route TRAFFIC_LIGHT clustering vs. ~22 m STOP_SIGN clustering
        val controls = listOf(
            UpcomingRoadControl("tl_1", RoadControlType.TRAFFIC_LIGHT, 41.05000, -73.85000, 100, source = RoadControlSource.OSM, status = RoadControlStatus.CONFIRMED),
            UpcomingRoadControl("tl_2", RoadControlType.TRAFFIC_LIGHT, 41.05030, -73.85000, 133, source = RoadControlSource.OSM, status = RoadControlStatus.CONFIRMED), // ~33 m -> clusters
            UpcomingRoadControl("ss_1", RoadControlType.STOP_SIGN, 41.05100, -73.85000, 210, source = RoadControlSource.OSM, status = RoadControlStatus.CONFIRMED),
            UpcomingRoadControl("ss_2", RoadControlType.STOP_SIGN, 41.05130, -73.85000, 243, source = RoadControlSource.OSM, status = RoadControlStatus.CONFIRMED) // ~33 m -> distinct (> 22 m)
        )
        val clustered = RoadControlLearningEngine.clusterActiveRouteUpcomingRoadControls(controls)
        assertEquals(1, clustered.count { it.controlType == RoadControlType.TRAFFIC_LIGHT })
        assertEquals(2, clustered.count { it.controlType == RoadControlType.STOP_SIGN })
    }

    // ── Slice 2: AA Favorites, Entrance Pin Geofence/Dedup & Hotspot Dismissals ──

    @Test
    fun aaFavoritesEntrancePinMatchingAndHotspotDismissal() {
        val rooftop = RouteDestination("place_home", "Home", "100 Main St", 41.0500, -73.8500)
        val favorite = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = rooftop,
            entranceLat = 41.0510,
            entranceLon = -73.8510
        )

        val routed = DestinationSearchScreen.resolveFavoriteRoutingDestination(favorite)
        assertEquals(41.0510, routed.lat, 1e-6)
        assertEquals(-73.8510, routed.lng, 1e-6)

        assertTrue(DestinationSearchScreen.matchesFavoriteDestination(rooftop, favorite))
        assertTrue(DestinationSearchScreen.matchesFavoriteDestination(routed, favorite))
        assertTrue(StartupDestinationChipSelector.isSameFavorite(favorite, favorite.copy(id = "fav_home_2")))

        // Geofence suppresses near rooftop AND near entrance pin, not far away
        assertTrue(DestinationSearchScreen.isAtFavoriteDestination(41.0500, -73.8500, favorite))
        assertTrue(DestinationSearchScreen.isAtFavoriteDestination(41.0510, -73.8510, favorite))
        assertFalse(StartupDestinationChipSelector.isWithinFavoriteGeofence(41.0700, -73.8700, favorite))

        val alert = UpcomingHotspotAlert(
            cluster = HeatMapCluster(
                id = "c_42",
                centerLat = 41.05,
                centerLng = -73.85,
                roadName = "I-95",
                encounterCount = 5,
                threatScore = 0.8,
                dominantBand = RadarBand.KA,
                dominantFrequencyGhz = 34.7,
                dominantTags = emptyList(),
                peakHoursSummary = "8am",
                latestAiExplanation = null,
                encounters = emptyList()
            ),
            distanceMeters = 250.0
        )
        assertTrue(RadarNavStateObserver.isHotspotAlertDismissed(alert, setOf("hotspot_c_42")))
        assertTrue(RadarNavStateObserver.isHotspotAlertDismissed(alert, setOf("c_42")))
        assertFalse(RadarNavStateObserver.isHotspotAlertDismissed(alert, setOf("hotspot_other")))
    }

    // ── Slice 3a/3b: GPS-Loss-Only Garage Mode, Timed Mute Expiry, BLE TX & State Helpers ──

    @Test
    fun gpsLossOnlyGarageModeAndCoreStateHelpers() {
        val zone = GpsLossZone(
            id = "garage_1",
            label = "Home Garage",
            entryLat = 41.0500,
            entryLng = -73.8500,
            radiusMeters = 150.0,
            enabled = true
        )
        val monitor = GpsSignalLossMonitor()

        // 1. Crisp outdoor GPS inside saved zone stays unmuted
        val (crispState, crispZone) = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = 8f,
            roadName = "Main St",
            savedZones = listOf(zone),
            nowMs = 1_000L,
            speedMph = 5.0
        )
        assertFalse(crispState.isMutedForGpsLoss)
        assertNull(crispZone)

        // 2. Degraded indoor GPS activates Garage Mute and honors 15.0/17.0 mph + 2,500 ms spike hold
        val (degradedState, triggered) = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = 120f,
            roadName = "Main St",
            savedZones = listOf(zone),
            nowMs = 2_000L,
            speedMph = 2.0
        )
        assertTrue(degradedState.isMutedForGpsLoss)
        assertTrue(degradedState.isGpsLost)
        assertEquals(zone.id, triggered?.id)

        val held = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = 120f,
            roadName = "Main St",
            savedZones = listOf(zone),
            nowMs = 3_000L,
            speedMph = 18.5
        ).first
        assertTrue(held.isMutedForGpsLoss)
        val heldMid = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = 120f,
            roadName = "Main St",
            savedZones = listOf(zone),
            nowMs = 4_500L,
            speedMph = 18.8
        ).first
        assertTrue(heldMid.isMutedForGpsLoss)
        val releasedAfterSpike = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = 120f,
            roadName = "Main St",
            savedZones = listOf(zone),
            nowMs = 5_600L,
            speedMph = 19.0
        ).first
        assertFalse(releasedAfterSpike.isMutedForGpsLoss)

        // 3. Re-enter and confirm >= 2 consecutive crisp outdoor fixes (<= 25.0 m) auto-release
        monitor.onCoordinatesUpdate(41.0502, -73.8500, 120f, "Main St", listOf(zone), 6_000L, 2.0)
        val firstCrisp = monitor.onCoordinatesUpdate(41.0502, -73.8500, 10f, "Main St", listOf(zone), 7_000L, 2.0).first
        assertTrue(firstCrisp.isMutedForGpsLoss)
        assertEquals(1, monitor.consecutiveCrispOutdoorFixCount())
        val secondCrisp = monitor.onCoordinatesUpdate(41.0502, -73.8500, 10f, "Main St", listOf(zone), 8_000L, 2.0).first
        assertFalse(secondCrisp.isMutedForGpsLoss)
        assertTrue(GpsSignalLossMonitor.shouldAutoReleaseGarageMuteForCrispLock(degradedState, consecutiveCrispFixes = 2))

        // Timed mute expiry dispatch action & release handoff
        assertEquals(
            RadarAppState.TimedMuteExpiryDispatchAction.SUPPRESSED_BY_CALLER,
            RadarAppState.resolveTimedMuteExpiryDispatchAction(
                anyTimedMuteExpired = true,
                hasLiveNonGhostAlert = true,
                stillIndividuallyMuted = false,
                dispatchFallbackUnmute = false,
                serviceCollectorAttached = true
            )
        )
        assertEquals(
            RadarAppState.TimedMuteExpiryDispatchAction.DISPATCH_COORDINATOR_EVALUATION,
            RadarAppState.resolveTimedMuteExpiryDispatchAction(
                anyTimedMuteExpired = true,
                hasLiveNonGhostAlert = true,
                stillIndividuallyMuted = false,
                dispatchFallbackUnmute = true,
                serviceCollectorAttached = true
            )
        )
        assertEquals(
            RadarAppState.TimedMuteExpiryDispatchAction.FALLBACK_DIRECT_UNMUTE,
            RadarAppState.resolveTimedMuteExpiryDispatchAction(
                anyTimedMuteExpired = true,
                hasLiveNonGhostAlert = true,
                stillIndividuallyMuted = false,
                dispatchFallbackUnmute = true,
                serviceCollectorAttached = false
            )
        )

        val defaultSettings = RadarHudSettings()
        assertFalse(
            UnidenTelemetryCoordinator.shouldReleaseTimedMuteToUnmute(
                band = RadarBand.K,
                gpsLossState = degradedState,
                settings = defaultSettings,
                dispatchFallbackUnmute = true
            )
        )
        assertTrue(
            UnidenTelemetryCoordinator.shouldReleaseTimedMuteToUnmute(
                band = RadarBand.KA,
                gpsLossState = degradedState,
                settings = defaultSettings.copy(garageMuteAllowKa = false),
                dispatchFallbackUnmute = true
            )
        )
        assertFalse(
            UnidenTelemetryCoordinator.shouldReleaseTimedMuteToUnmute(
                band = RadarBand.KA,
                gpsLossState = degradedState,
                settings = defaultSettings.copy(garageMuteAllowKa = true),
                dispatchFallbackUnmute = true
            )
        )
        assertFalse(
            UnidenTelemetryCoordinator.shouldReleaseTimedMuteToUnmute(
                band = RadarBand.K,
                gpsLossState = GpsLossMuteState(),
                settings = defaultSettings,
                dispatchFallbackUnmute = false
            )
        )

        // BLE TX guard & cold-start pin guard
        assertTrue(
            RadarForegroundService.shouldAllowGarageMuteBleTxForState(
                state = degradedState,
                activeBand = RadarBand.K,
                settings = defaultSettings,
                lastTxMs = 0L,
                lastZoneId = null,
                nextZoneId = zone.id,
                nowMs = 20_000L
            )
        )
        assertFalse(
            RadarForegroundService.shouldAllowGarageMuteBleTxForState(
                state = crispState,
                activeBand = RadarBand.K,
                settings = defaultSettings,
                lastTxMs = 0L,
                lastZoneId = null,
                nextZoneId = zone.id,
                nowMs = 20_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldApplyHydratedColdStartPin(
                requestedVehicleId = "veh_1",
                activeVehicleId = "veh_1",
                activeVehicleSessionOpen = true,
                sessionHadSolidGpsLock = false
            )
        )
        assertFalse(
            RadarForegroundService.shouldApplyHydratedColdStartPin(
                requestedVehicleId = "veh_other",
                activeVehicleId = "veh_1",
                activeVehicleSessionOpen = true,
                sessionHadSolidGpsLock = false
            )
        )

        // Band dashboard meter resolution (MRCD/GATSO -> K; POP by frequency)
        assertEquals(RadarBand.K, RadarAppState.resolveBandDashboardMeterBand(RadarBand.MRCD))
        assertEquals(RadarBand.K, RadarAppState.resolveBandDashboardMeterBand(RadarBand.GATSO))
        assertEquals(RadarBand.KA, RadarAppState.resolveBandDashboardMeterBand(RadarBand.POP, frequencyMhz = 33800))
        assertEquals(RadarBand.K, RadarAppState.resolveBandDashboardMeterBand(RadarBand.POP, frequencyMhz = 24150))

        // Trip-end clears _dismissedHotspotIds
        RadarAppState.resetSessionLifecycleForTest()
        val hotspotThreat = ActiveThreatItem(
            id = "hotspot_c_99",
            category = ActiveThreatCategory.HOTSPOT,
            badgeLabel = "HOTSPOT",
            shortLabel = "HOTSPOT",
            primaryHeader = "Ka Hotspot",
            contextSubtitle = "I-95",
            source = ActiveThreatSource.HEATMAP,
            isHotspot = true
        )
        RadarAppState.updateActiveThreatUiState(
            ActiveThreatUiState(primaryThreat = hotspotThreat, rankedThreats = listOf(hotspotThreat))
        )
        RadarAppState.dismissPrimaryThreatOnTap(item = hotspotThreat, nowMs = 10_000L)
        assertTrue("hotspot_c_99" in RadarAppState.dismissedHotspotIds.value)
        RadarAppState.resetSessionLifecycleForTest()
        assertTrue(RadarAppState.dismissedHotspotIds.value.isEmpty())

        // DriverModeSilo preserves global showWazeHeatmapEnabled across mode switches
        val merged = DriverModeSilo.mergeProfileOntoGlobalState(
            profileSnapshot = RadarHudSettings(showWazeHeatmapEnabled = false),
            currentGlobal = RadarHudSettings(showWazeHeatmapEnabled = true)
        )
        assertTrue(merged.showWazeHeatmapEnabled)
    }

    // ── Slice 4 & 5: Sabre Cancellation, BT/CarInfo Strip, Guest Pins, Audio Cues & Tunnel DR ──

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sabreCancellationIdentityPinPruningAudioAndTunnelDr() = runBlocking {
        // Real cancelled-scope CancellationException rethrow
        val deferred = CompletableDeferred<String?>()
        var rethrown = false
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                SabreClient.awaitCoalescedHandshakeReply(deferred)
            } catch (e: CancellationException) {
                rethrown = true
                throw e
            }
        }
        job.cancel()
        job.join()
        assertTrue(rethrown)
        deferred.complete("ok")

        // Unwhitelisted BT stripped when CarInfo is present
        val profile = VehicleProfile(
            id = "veh_mache",
            displayName = "Mach-E",
            bluetoothAddress = "AA:BB:CC:DD:EE:01",
            carMake = "Ford",
            carModel = "Mustang Mach-E"
        )
        val effective = VehicleProfileMonitor.resolveEffectiveConnectedIdentity(
            identity = VehicleIdentity(
                bluetoothAddress = "11:22:33:44:55:99",
                bluetoothName = "Loaner Sync",
                carMake = "Ford",
                carModel = "Mustang Mach-E"
            ),
            profiles = mapOf(profile.id to profile)
        )
        assertNotNull(effective)
        assertNull(effective?.bluetoothAddress)
        assertEquals("Ford", effective?.carMake)

        // Guest parked pin pruning
        val pinA = ParkedVehiclePin("veh_keep", 41.05, -73.85, 90f, 1000L, isAtHomeGarage = false)
        val pinB = ParkedVehiclePin("veh_guest_1", 41.06, -73.86, 180f, 2000L, isAtHomeGarage = false)
        val prunedPartial = SettingsStore.pruneParkedPinsForRemovedIds(
            existingPins = mapOf(pinA.vehicleId to pinA, pinB.vehicleId to pinB),
            removedVehicleIds = setOf("veh_guest_1")
        )
        assertEquals(setOf("veh_keep"), prunedPartial.keys)
        val prunedAll = SettingsStore.pruneParkedPinsForRemovedIds(
            existingPins = prunedPartial,
            removedVehicleIds = setOf("veh_keep")
        )
        assertTrue(prunedAll.isEmpty())

        // Audio cue exemptions & utterance cancel dispatch
        assertFalse(
            AlertAudioManager.isStandaloneLockoutZoneMuted(
                band = RadarBand.K,
                hasActiveStandaloneLockoutCue = true,
                exemptFromStandaloneCue = true
            )
        )
        assertTrue(
            AlertAudioManager.isStandaloneLockoutZoneMuted(
                band = RadarBand.K,
                hasActiveStandaloneLockoutCue = true,
                exemptFromStandaloneCue = false
            )
        )
        assertTrue(AlertAudioManager.shouldDispatchUtteranceOnCancel(interrupted = false, ttsDispatchFailed = true))
        assertTrue(AlertAudioManager.shouldDispatchUtteranceOnCancel(interrupted = false, ttsErrorCallback = true))
        assertFalse(AlertAudioManager.shouldDispatchUtteranceOnCancel(interrupted = false))

        // Tunnel DR cross-source synthetic bearing suppression
        val crossSourceBearing = TunnelDeadReckoningEngine.resolveColdStartCandidateHeadingDeg(
            bearingDeg = null,
            effectiveSpeedMph = 25.0,
            stepMetersFromPrev = 20.0,
            prevLat = 41.0500,
            prevLng = -73.8500,
            currLat = 41.0502,
            currLng = -73.8500,
            prevIsCarHardwareLoc = true,
            currIsCarHardwareLoc = false
        )
        assertNull(crossSourceBearing)
        val sameSourceBearing = TunnelDeadReckoningEngine.resolveColdStartCandidateHeadingDeg(
            bearingDeg = null,
            effectiveSpeedMph = 25.0,
            stepMetersFromPrev = 20.0,
            prevLat = 41.0500,
            prevLng = -73.8500,
            currLat = 41.0502,
            currLng = -73.8500,
            prevIsCarHardwareLoc = true,
            currIsCarHardwareLoc = true
        )
        assertNotNull(sameSourceBearing)
    }

    // ── Slice 6a/6b: Breadcrumbs, Surface Hygiene, Debrief Cache, Road Control Bounds & AUD-08 ──

    @Test
    fun breadcrumbsSurfaceDebriefCacheRoadControlsAndAud08LockoutRings() {
        // Turn-aware breadcrumb capture spacing
        val slightTurnSpacing = RouteBreadcrumbRepository.computeRequiredSegmentSpacingMeters(
            speedMph = 30.0,
            previousHeadingDeg = 0.0,
            currentHeadingDeg = 14.0
        )
        val sharpTurnSpacing = RouteBreadcrumbRepository.computeRequiredSegmentSpacingMeters(
            speedMph = 30.0,
            previousHeadingDeg = 0.0,
            currentHeadingDeg = 30.0
        )
        assertTrue(slightTurnSpacing <= 8.0)
        assertTrue(sharpTurnSpacing <= 6.0)

        // Gap/jump segment split & zero diagonal chords
        assertTrue(
            RouteBreadcrumbRepository.shouldSplitPolylineSegment(
                previousTripSessionId = "s1",
                currentTripSessionId = "s1",
                elapsedMs = 5_000L,
                distanceMeters = 400.0
            )
        )
        val nowMs = 1_000_000L
        val aggregated = RouteBreadcrumbRepository.aggregateSegments(
            entities = listOf(
                RouteBreadcrumbEntity(1L, 41.0500, -73.8500, 41.0501, -73.8500, "c1", nowMs - 2_000L, "s1"),
                RouteBreadcrumbEntity(2L, 41.0501, -73.8500, 41.0502, -73.8500, "c1", nowMs - 1_000L, "s1")
            ),
            nowMs = nowMs,
            activeTripSessionId = "s1"
        )
        assertTrue(aggregated.isNotEmpty())

        val jumpedPoints = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0504, -73.8500),
            LatLngPoint(41.0600, -73.8600), // > 250 m jump -> split
            LatLngPoint(41.0604, -73.8600)
        )
        val splitParts = CarMapOverlayRenderer.splitPolylineOnGaps(jumpedPoints, maxGapMeters = 250.0)
        assertEquals(2, splitParts.size)
        val smoothedParts = CarMapOverlayRenderer.smoothBreadcrumbSubSegments(jumpedPoints, maxGapMeters = 250.0)
        assertEquals(2, smoothedParts.size)

        // 150 m / 120 s live-tail anchor bridge guard
        assertTrue(
            CarMapOverlayRenderer.isLiveTailAnchorBridgeValid(
                anchorLat = 41.0500,
                anchorLng = -73.8500,
                avatarLat = 41.0505,
                avatarLng = -73.8500,
                elapsedMs = 10_000L
            )
        )
        assertFalse(
            CarMapOverlayRenderer.isLiveTailAnchorBridgeValid(
                anchorLat = 41.0500,
                anchorLng = -73.8500,
                avatarLat = 41.0550,
                avatarLng = -73.8500,
                elapsedMs = 10_000L
            )
        )
        assertFalse(
            CarMapOverlayRenderer.isLiveTailAnchorBridgeValid(
                anchorLat = 41.0500,
                anchorLng = -73.8500,
                avatarLat = 41.0502,
                avatarLng = -73.8500,
                elapsedMs = RouteBreadcrumbRepository.MAX_GAP_DURATION_MS + 1L
            )
        )

        // Slice 6a surface & debrief pure-JVM helpers
        assertFalse(RadarNavSurfaceController.shouldMutateGpsLossMuteStateFromSurface(serviceRunning = true))
        assertTrue(RadarNavSurfaceController.shouldMutateGpsLossMuteStateFromSurface(serviceRunning = false))
        assertFalse(RadarNavSurfaceController.shouldRearmParkFollowResume(1_000L, 100_000L, 0.5))
        assertTrue(RadarNavSurfaceController.shouldRearmParkFollowResume(1_000L, 151_000L, 0.5))
        assertTrue(
            RadarNavSurfaceController.shouldAutoRecenterPannedMap(
                isMapPanned = true,
                isInPanMode = false,
                lastPanInteractionAtMs = 1_000L,
                nowMs = 21_500L,
                effectiveSpeedMph = 25.0,
                isRouteOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )
        assertTrue(RadarNavSurfaceController.canReuseVectorLabelOverlay(true, true, "k", "k", 2.0f, 2.0f))
        assertFalse(RadarNavSurfaceController.canReuseVectorLabelOverlay(true, true, "k1", "k2", 2.0f, 2.0f))
        assertTrue(canReusePhoneVectorLabelOverlay(true, true, "k", "k", 2.0f, 2.0f))
        assertFalse(canReusePhoneVectorLabelOverlay(true, true, "k", "k", 2.0f, 3.0f))
        assertEquals(
            RadarNavSurfaceController.Companion.LiveTailAnchorDecision.RESET_GAP_SEGMENT,
            RadarNavSurfaceController.evaluateLiveTailAnchorProgression(
                previousSamplePoint = LatLngPoint(41.0500, -73.8500),
                previousSampleAtMs = 1_000L,
                currentPoint = LatLngPoint(41.0600, -73.8600),
                nowMs = 5_000L
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldClearLiveTailHistoryOnStateChange(
                showBreadcrumbs7Day = true,
                hasCompletedTripSummary = false,
                previousSessionStartedAtMs = 100L,
                currentSessionStartedAtMs = 200L
            )
        )

        // Arrival debrief & overlay planned-route clean caches
        var debriefCleanCalls = 0
        val debriefController = ArrivalDebriefMapController()
        val rawRoute = listOf(
            LatLngPoint(41.050, -73.850),
            LatLngPoint(41.051, -73.850),
            LatLngPoint(41.052, -73.850),
            LatLngPoint(41.053, -73.850)
        )
        debriefController.getOrCleanCompletedRouteGeometry(rawRoute) { debriefCleanCalls++; it }
        debriefController.getOrCleanCompletedRouteGeometry(rawRoute) { debriefCleanCalls++; it }
        assertEquals(1, debriefCleanCalls)

        var overlayCleanCalls = 0
        val cleanCache = CarMapOverlayRenderer.PlannedRouteGeometryCleanCache(maxEntries = 16)
        cleanCache.getOrClean(rawRoute) { overlayCleanCalls++; it }
        cleanCache.getOrClean(rawRoute) { overlayCleanCalls++; it }
        assertEquals(1, overlayCleanCalls)

        // ~70% centered inner glyph bounds for 42 dp AA road-control markers
        val bounds = CarMapOverlayRenderer.computeAaRoadControlInnerBoundsPx(totalSizePx = 100)
        assertEquals(70, bounds[2] - bounds[0])
        assertEquals(70, bounds[3] - bounds[1])
        assertEquals(15, bounds[0])
        assertEquals(15, bounds[1])

        // AUD-08 Part 1: zone.matchHeading == false renders 360° from any approach heading
        val omniZone = AutoMuteZoneEntity(
            id = "omni_1",
            source = "RADAR",
            lat = 41.0500,
            lng = -73.8500,
            radiusMeters = 180.0,
            bearingDeg = 90.0,
            matchHeading = false,
            enabled = true
        )
        assertNull(CarMapOverlayRenderer.resolveEffectiveLockoutRingBearingDeg(omniZone))
        val visibleFromOppositeHeading = CarMapOverlayRenderer.filterVisibleLockoutZoneRings(
            zones = listOf(omniZone),
            carLat = 41.0502,
            carLng = -73.8500,
            vehicleHeadingDeg = 270.0
        )
        assertEquals(listOf(omniZone), visibleFromOppositeHeading)
        val directionalZone = omniZone.copy(id = "dir_1", matchHeading = true)
        assertEquals(90.0, CarMapOverlayRenderer.resolveEffectiveLockoutRingBearingDeg(directionalZone)!!, 0.01)
        assertTrue(
            CarMapOverlayRenderer.filterVisibleLockoutZoneRings(
                zones = listOf(directionalZone),
                carLat = 41.0502,
                carLng = -73.8500,
                vehicleHeadingDeg = 270.0
            ).isEmpty()
        )
    }
}
