package com.example

import com.example.auto.AutoViewportMetrics
import com.example.auto.CameraFocalOffsetPx
import com.example.auto.RadarNavHudBinder
import com.example.auto.RadarNavSurfaceController
import com.example.auto.TurnManeuverHudView
import com.example.auto.TurnSubPillBinder
import com.example.phone.resolvePhoneMapVerticalOffsetYPx
import com.example.service.AddressDisplayFormatter
import com.example.service.ApiKeyVault
import com.example.service.AppActivityLogger
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.service.MasterBackupCodec
import com.example.service.NavigatorHolder
import com.example.service.OverpassCameraClient
import com.example.service.OverpassEndpointCircuitBreaker
import com.example.service.OverpassRoadControlProvider
import com.example.service.RadarForegroundService
import com.example.service.ResolvedRoadControl
import com.example.service.RoadControlLearningEngine
import com.example.service.RouteBadgeKind
import com.example.service.SpeedLimitProvider
import com.example.service.TelemetryGaugeTracker
import com.example.service.TomTomRoutingClient
import com.example.service.UniversalRoadFormatter
import com.example.state.AaDisplayShapeClass
import com.example.state.AaDisplayShapeOverride
import com.example.state.AaRightControlsLayout
import com.example.state.AaSessionBarMode
import com.example.state.AaVehicleDisplayConfig
import com.example.state.AaViewportDiagnosticsSnapshot
import com.example.state.ActiveNavigationState
import com.example.state.GarageBackupCodec
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRouteStep
import com.example.state.RoadControlSource
import com.example.state.RoadControlStatus
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.state.VehicleProfileJsonCodec
import com.example.state.ViewportBoundsPx
import com.example.voice.VoiceCommandCoordinator
import com.example.voice.VoiceCommandParser
import com.example.voice.VoiceIntent
import com.example.voice.VoiceListeningState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Pure-JVM JUnit 4 verification suite for Step 119.11.21.9 Final (Build 119).
 *
 * Strictly zero Robolectric and zero unmocked Android framework static initializers
 * (`Overlay.<clinit>`, `android.graphics.Rect`, `Paint`, `Bitmap`).
 */
class Step11219VerificationTest {

    // =========================================================================
    // Workstream A: Active-Nav Road Unsticking, >75m Geocode Origin Invalidation
    //               & Route-Corridor Stop Signs
    // =========================================================================

    @Test
    fun workstreamA_activeNavRoadUnstick_triggersOnTurnLimitJumpAndStepAdvance_andPromotesEnteredLegRoad() {
        // 1. >= 45 deg turn delta during Active Navigation: "Maple Ave" -> "Prospect St"
        assertTrue(
            SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                isActiveNavigation = true,
                hasLockedStreet = false,
                previousLimitMph = 30,
                candidateLimitMph = 30,
                vehicleHeadingDeg = 92.0,
                committedRoadHeadingDeg = 40.0,
                previousRoadName = "Maple Ave",
                candidateRoadName = "Prospect St",
                currentSpeedMph = 18.0
            )
        )
        val turnUnstick = RadarForegroundService.evaluateActiveNavRoadUnstick(
            isActiveNavigation = true,
            activeStepIndex = 1,
            previousTrackedStepIndex = 1,
            hasLockedStreet = false,
            previousLimitMph = 30,
            candidateLimitMph = 30,
            vehicleHeadingDeg = 92.0,
            committedRoadHeadingDeg = 40.0,
            previousRoadName = "Maple Ave",
            enteredLegRoadName = "Prospect St",
            candidateRoadName = "Prospect St",
            currentSpeedMph = 18.0
        )
        assertTrue(turnUnstick.shouldUnstick)
        assertTrue(turnUnstick.regimeUnstickTriggered)
        assertFalse(turnUnstick.stepTransitioned)
        assertEquals("Prospect St", turnUnstick.promotedRoadName)

        // 2. >= 15 mph speed-limit jump during Active Navigation:
        //    "Dana Pl" (30 mph) -> "Palisades Interstate Pkwy N" (50 mph)
        assertTrue(
            SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                isActiveNavigation = true,
                hasLockedStreet = false,
                previousLimitMph = 30,
                candidateLimitMph = 50,
                vehicleHeadingDeg = 12.0,
                committedRoadHeadingDeg = 10.0,
                previousRoadName = "Dana Pl",
                candidateRoadName = "Palisades Interstate Pkwy N",
                currentSpeedMph = 46.0
            )
        )
        val limitJumpUnstick = RadarForegroundService.evaluateActiveNavRoadUnstick(
            isActiveNavigation = true,
            activeStepIndex = 2,
            previousTrackedStepIndex = 2,
            hasLockedStreet = false,
            previousLimitMph = 30,
            candidateLimitMph = 50,
            vehicleHeadingDeg = 12.0,
            committedRoadHeadingDeg = 10.0,
            previousRoadName = "Dana Pl",
            enteredLegRoadName = "Palisades Interstate Pkwy N",
            candidateRoadName = "Palisades Interstate Pkwy N",
            currentSpeedMph = 46.0,
            isExplicitHighway = true
        )
        assertTrue(limitJumpUnstick.shouldUnstick)
        assertTrue(limitJumpUnstick.regimeUnstickTriggered)
        assertEquals("Palisades Interstate Pkwy N", limitJumpUnstick.promotedRoadName)

        // 3. Maneuver step index advance (1 -> 2) promotes enteredLegRoadName immediately
        val stepAdvanceUnstick = RadarForegroundService.evaluateActiveNavRoadUnstick(
            isActiveNavigation = true,
            activeStepIndex = 2,
            previousTrackedStepIndex = 1,
            hasLockedStreet = false,
            previousLimitMph = 30,
            candidateLimitMph = 30,
            vehicleHeadingDeg = 15.0,
            committedRoadHeadingDeg = 12.0,
            previousRoadName = "Maple Ave",
            enteredLegRoadName = "Prospect St",
            activeNavCurrentRoad = "Maple Ave",
            currentSpeedMph = 22.0
        )
        assertTrue(stepAdvanceUnstick.shouldUnstick)
        assertTrue(stepAdvanceUnstick.stepTransitioned)
        assertEquals("Prospect St", stepAdvanceUnstick.promotedRoadName)
        assertEquals(2, stepAdvanceUnstick.nextTrackedStepIndex)

        // Locked Favorites/Garages never unstick
        assertFalse(
            SpeedLimitProvider.shouldClearStaleStreetHoldOnRegimeUnstick(
                isActiveNavigation = true,
                hasLockedStreet = true,
                previousLimitMph = 25,
                candidateLimitMph = 55,
                vehicleHeadingDeg = 180.0,
                committedRoadHeadingDeg = 0.0,
                previousRoadName = "18 Vermont Ave",
                candidateRoadName = "Tarrytown Rd"
            )
        )

        // 4. NavigatorHolder.resolveCurrentRoadForNavState promotes enteredLegRoadName once
        //    passedManeuverVertex or regimeUnstickTriggered is true, while keeping house-number enrichment
        assertEquals(
            "Prospect St",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Maple Ave",
                activeStepRoadName = "Tarrytown Rd",
                isHighway = false,
                passedManeuverVertex = true,
                enteredLegRoadName = "Prospect St",
                regimeUnstickTriggered = false
            )
        )
        assertEquals(
            "Palisades Interstate Pkwy N",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Dana Pl",
                activeStepRoadName = "Exit 9W",
                isHighway = true,
                passedManeuverVertex = false,
                enteredLegRoadName = "Palisades Interstate Pkwy N",
                regimeUnstickTriggered = true
            )
        )
        assertEquals(
            "18 Vermont Ave",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "18 Vermont Ave",
                activeStepRoadName = "Vermont Ave",
                isHighway = false,
                passedManeuverVertex = true,
                enteredLegRoadName = "Vermont Ave",
                regimeUnstickTriggered = false
            )
        )
    }

    @Test
    fun workstreamA_freeDriveOriginAnchoredGeocode_holdsWithin75m_invalidatesBeyond75m_andPreservesLockedAndArrivalHolds() {
        val originLat = 41.03400
        val originLon = -73.76300
        val tracker = AddressDisplayFormatter.FreeDriveReverseGeocodeAnchorTracker()
        val recorded = tracker.recordAnchor(
            address = "33 Prospect St",
            originLat = originLat,
            originLon = originLon,
            nowMs = 1_000L
        )
        assertNotNull(recorded)
        assertEquals("33 Prospect St", recorded?.address)

        // Within <= 75.0 m (~33.4 m north): holds "33 Prospect St"
        val within75mLat = originLat + 0.00030
        val holdWithin = RadarForegroundService.evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = tracker,
            lastKnownStreet = "33 Prospect St",
            currentRoadName = "33 Prospect St",
            currentLat = within75mLat,
            currentLon = originLon,
            speedMph = 4.0,
            isActiveNavigation = false,
            isLockedFavoriteOrGarage = false,
            isNearDestinationArrivalHold = false
        )
        assertFalse(holdWithin.isOriginInvalidated)
        assertFalse(holdWithin.shouldForceFreshLookupOnStop)
        assertEquals("33 Prospect St", holdWithin.updatedLastKnownStreet)
        assertEquals("33 Prospect St", holdWithin.updatedCurrentRoadName)

        // Locked Favorite/Garage beyond > 75.0 m (~133 m north): preserved intact
        val beyond75mLat = originLat + 0.00120
        val lockedHold = RadarForegroundService.evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = tracker,
            lastKnownStreet = "33 Prospect St",
            currentRoadName = "33 Prospect St",
            currentLat = beyond75mLat,
            currentLon = originLon,
            speedMph = 18.0,
            isActiveNavigation = false,
            isLockedFavoriteOrGarage = true,
            isNearDestinationArrivalHold = false
        )
        assertFalse(lockedHold.isOriginInvalidated)
        assertEquals("33 Prospect St", lockedHold.updatedLastKnownStreet)

        // <= 75 m Destination Arrival Hold ("18 Vermont Ave"): preserved intact
        val arrivalHold = RadarForegroundService.evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = tracker,
            lastKnownStreet = "18 Vermont Ave",
            currentRoadName = "18 Vermont Ave",
            currentLat = beyond75mLat,
            currentLon = originLon,
            speedMph = 6.0,
            isActiveNavigation = false,
            isLockedFavoriteOrGarage = false,
            isNearDestinationArrivalHold = true
        )
        assertFalse(arrivalHold.isOriginInvalidated)
        assertEquals("18 Vermont Ave", arrivalHold.updatedLastKnownStreet)
        assertEquals("18 Vermont Ave", arrivalHold.updatedCurrentRoadName)

        // Free Drive moving > 75.0 m from anchored origin: invalidates house number -> "Prospect St"
        val invalidatedMoving = RadarForegroundService.evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = tracker,
            lastKnownStreet = "33 Prospect St",
            currentRoadName = "33 Prospect St",
            currentLat = beyond75mLat,
            currentLon = originLon,
            speedMph = 24.0,
            isActiveNavigation = false,
            isLockedFavoriteOrGarage = false,
            isNearDestinationArrivalHold = false
        )
        assertTrue(invalidatedMoving.isOriginInvalidated)
        assertFalse(invalidatedMoving.shouldForceFreshLookupOnStop)
        assertEquals("Prospect St", invalidatedMoving.updatedLastKnownStreet)
        assertEquals("Prospect St", invalidatedMoving.updatedCurrentRoadName)

        // Subsequent stop after > 75.0 m invalidation clears stale street hold and forces fresh lookup
        val invalidatedStopped = RadarForegroundService.evaluateFreeDriveOriginAnchoredRoadHold(
            tracker = tracker,
            lastKnownStreet = invalidatedMoving.updatedLastKnownStreet,
            currentRoadName = invalidatedMoving.updatedCurrentRoadName,
            currentLat = beyond75mLat,
            currentLon = originLon,
            speedMph = 0.0,
            isActiveNavigation = false,
            isLockedFavoriteOrGarage = false,
            isNearDestinationArrivalHold = false
        )
        assertTrue(invalidatedStopped.isOriginInvalidated)
        assertTrue(invalidatedStopped.shouldForceFreshLookupOnStop)
        assertTrue(invalidatedStopped.shouldResetStreetHoldState)
        assertEquals("", invalidatedStopped.updatedLastKnownStreet)
        assertNull(invalidatedStopped.updatedCurrentRoadName)
    }

    @Test
    fun workstreamA_roadControlCorridor_retainsHeadingAlignedStopSignVia30mFallback_andPreserves28mSignalSubordination() {
        // Due-north active route corridor ending in a right-hand turn onto a cross street
        val routePoints = listOf(
            LatLngPoint(41.00000, -73.80000),
            LatLngPoint(41.00180, -73.80000),
            LatLngPoint(41.00180, -73.79850)
        )
        val carPt = LatLngPoint(41.00040, -73.80000)

        // 1. 30.0 m Active-Nav route-corridor bearing fallback resolves ~0 deg (due north) when <= 30.0 m,
        //    and null when off-corridor (> 30.0 m)
        val pointAt18mEast = LatLngPoint(41.00100, -73.79979) // ~17.6 m east of centerline
        val pointAt42mEast = LatLngPoint(41.00100, -73.79950) // ~42.0 m east of centerline
        val fallbackBearingOnCorridor = RoadControlLearningEngine.resolveActiveNavRouteCorridorBearingFallbackDeg(
            point = pointAt18mEast,
            carHeadingDeg = null,
            routePoints = routePoints
        )
        assertNotNull(fallbackBearingOnCorridor)
        assertTrue(fallbackBearingOnCorridor!! <= 2.0 || fallbackBearingOnCorridor >= 358.0)
        assertNull(
            RoadControlLearningEngine.resolveActiveNavRouteCorridorBearingFallbackDeg(
                point = pointAt42mEast,
                carHeadingDeg = null,
                routePoints = routePoints
            )
        )

        // 2. Unnamed OSM ramp/connector STOP_SIGN aligned with route tangent within 30.0 m fallback
        //    (and on-corridor ramp approach when activeRouteRoadName differs from unnamed OSM connector)
        assertTrue(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.STOP_SIGN,
                controlHeadingDeg = 0.0,
                carPt = carPt,
                targetPt = pointAt18mEast,
                routePoints = routePoints,
                requestedCorridorMeters = 18.0,
                isExternalOsm = true,
                controlRoadName = "",
                activeRouteRoadName = "I-287 E to Tarrytown Rd",
                carHeadingDeg = 0.0
            )
        )
        val rampTurnStopPt = LatLngPoint(41.00165, -73.79996) // ~3.4 m lateral, ~16.7 m upstream of 90 deg turn
        assertTrue(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.STOP_SIGN,
                controlHeadingDeg = 2.0,
                carPt = carPt,
                targetPt = rampTurnStopPt,
                routePoints = routePoints,
                requestedCorridorMeters = 18.0,
                isExternalOsm = true,
                controlRoadName = "Connector Ramp",
                activeRouteRoadName = "I-287 E to NY-119",
                carHeadingDeg = 0.0
            )
        )
        // Perpendicular cross-street stop sign (90 deg heading vs 0 deg route) is still rejected
        assertFalse(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.STOP_SIGN,
                controlHeadingDeg = 90.0,
                carPt = carPt,
                targetPt = pointAt18mEast,
                routePoints = routePoints,
                requestedCorridorMeters = 18.0,
                isExternalOsm = true,
                controlRoadName = "",
                activeRouteRoadName = "I-287 E to Tarrytown Rd",
                carHeadingDeg = 0.0
            )
        )

        // 3. Preserve 28.0 m Active-Nav Traffic Light > Stop Sign junction subordination
        val signalPt = LatLngPoint(41.00110, -73.80000)
        val subordinateStopWithin28m = LatLngPoint(41.00122, -73.80000) // ~13.3 m from signal (<= 28.0 m)
        val independentStopBeyond28m = LatLngPoint(41.00165, -73.80000) // ~61.1 m from signal (> 28.0 m)

        val candidates = listOf(
            UpcomingRoadControl(
                id = "sig_1",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = signalPt.lat,
                longitude = signalPt.lng,
                distanceMeters = 78,
                source = RoadControlSource.OSM
            ),
            UpcomingRoadControl(
                id = "stop_subordinate",
                controlType = RoadControlType.STOP_SIGN,
                latitude = subordinateStopWithin28m.lat,
                longitude = subordinateStopWithin28m.lng,
                distanceMeters = 91,
                headingDeg = 0.0,
                source = RoadControlSource.OSM
            ),
            UpcomingRoadControl(
                id = "stop_independent",
                controlType = RoadControlType.STOP_SIGN,
                latitude = independentStopBeyond28m.lat,
                longitude = independentStopBeyond28m.lng,
                distanceMeters = 139,
                headingDeg = 0.0,
                source = RoadControlSource.OSM
            )
        )
        val resolvedControls = listOf(
            ResolvedRoadControl(
                id = "sig_1",
                controlType = RoadControlType.TRAFFIC_LIGHT,
                latitude = signalPt.lat,
                longitude = signalPt.lng,
                source = RoadControlSource.OSM,
                status = RoadControlStatus.CONFIRMED
            ),
            ResolvedRoadControl(
                id = "stop_subordinate",
                controlType = RoadControlType.STOP_SIGN,
                latitude = subordinateStopWithin28m.lat,
                longitude = subordinateStopWithin28m.lng,
                headingDeg = 0.0,
                source = RoadControlSource.OSM
            ),
            ResolvedRoadControl(
                id = "stop_independent",
                controlType = RoadControlType.STOP_SIGN,
                latitude = independentStopBeyond28m.lat,
                longitude = independentStopBeyond28m.lng,
                headingDeg = 0.0,
                source = RoadControlSource.OSM
            )
        )
        val filtered = RoadControlLearningEngine.filterSubordinateCrossStreetStopSigns(
            candidates = candidates,
            resolvedControls = resolvedControls,
            trafficCameras = emptyList(),
            carPt = carPt,
            carHeadingDeg = 0.0,
            routePoints = routePoints,
            corridorWidthMeters = 18.0
        )
        assertEquals(listOf("sig_1", "stop_independent"), filtered.map { it.id })
    }

    // =========================================================================
    // Workstream B: Fork Prefix, Leaked Signage/Co-Routes & Final-Arrival THEN Dedupe
    // =========================================================================

    @Test
    fun workstreamB_forkPrefixLeakedSignageTappanZeeAndFinalArrivalThenDedupe() {
        // 1. Clipped lowercase "the right onto" fork fragments eliminated
        assertEquals("Keep Right", UniversalRoadFormatter.sanitizeForkAndManeuverPhrase("the right onto"))
        assertEquals("I-287 E", UniversalRoadFormatter.sanitizeForkAndManeuverPhrase("the right onto I-287 E"))
        assertEquals(
            "Keep right onto I-287 E",
            TomTomRoutingClient.normalizeRoutingInstructionText(
                rawMessage = "the right onto I-287 E",
                direction = ManeuverDirection.FORK_RIGHT
            )
        )
        assertEquals(
            "Keep right onto Tarrytown Rd • NY-119",
            TomTomRoutingClient.normalizeRoutingInstructionText(
                rawMessage = "the right onto",
                direction = ManeuverDirection.FORK_RIGHT,
                roadLabel = "(885) Tarrytown Rd"
            )
        )
        assertFalse(
            TomTomRoutingClient.normalizeRoutingInstructionText("Keep the right onto I-87 N")
                .contains("the right onto", ignoreCase = true)
        )

        // 2. Leaked "(885) Tarrytown Rd • 100" co-route cleanup + Cuomo/MCB -> Tappan Zee Bridge / TZB
        val cleanedSignage = UniversalRoadFormatter.cleanLeakedParenthesizedSignageAndCoSignedRoutes(
            "(885) Tarrytown Rd • 100"
        )
        assertFalse(cleanedSignage.contains("885"))
        assertEquals("Tarrytown Rd • 100 • NY-119", cleanedSignage)

        val formattedTarrytown = UniversalRoadFormatter.formatRoad(
            raw = "(885) Tarrytown Rd • 100",
            supportsRouteShields = true
        )
        assertEquals("Tarrytown Rd • SR 100 • NY-119", formattedTarrytown.plainText)
        assertFalse(formattedTarrytown.plainText.contains("885"))
        assertEquals(2, formattedTarrytown.badges.size)
        assertEquals(listOf("100", "119"), formattedTarrytown.badges.map { it.routeNumber })

        assertEquals(
            "Tappan Zee Bridge",
            UniversalRoadFormatter.rewriteTappanZeeAliases("Governor Mario M. Cuomo Bridge")
        )
        assertEquals(
            "I-87 N • Tappan Zee Bridge",
            UniversalRoadFormatter.rewriteTappanZeeAliases("I-87 N • MCB")
        )
        val formattedTzb = UniversalRoadFormatter.formatRoad(
            raw = "Governor Mario Cuomo Bridge • I-87 N",
            supportsRouteShields = true
        )
        assertEquals("Tappan Zee Bridge • I-87 N", formattedTzb.plainText)
        assertEquals(RouteBadgeKind.BRIDGE_CROSSING, formattedTzb.badges.first().kind)
        assertTrue(
            formattedTzb.tokens.any { token ->
                token is com.example.service.RoadRenderToken.Text && token.text.contains("TZB")
            }
        )

        // 3. Final-arrival <= 500 ft THEN street echo suppression + house-number arrival hold preservation
        assertTrue(
            TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                nextRoadOrExitText = "Vermont Ave",
                thenRoadName = "Vermont Ave",
                thenInstruction = "Arrive at 18 Vermont Ave",
                thenManeuverDirection = ManeuverDirection.ARRIVE,
                thenDistanceMeters = 110, // ~361 ft <= 500 ft
                isFinalStep = true
            )
        )
        assertTrue(
            TurnManeuverHudView.isFinalArrivalThenSameStreetEcho(
                nextRoadOrExitText = "Tarrytown Rd • NY-119",
                thenRoadName = "Tarrytown Rd",
                thenManeuverDirection = ManeuverDirection.ARRIVE,
                thenDistanceMeters = 140, // ~459 ft <= 500 ft
                isFinalStep = true
            )
        )
        assertFalse(
            TurnSubPillBinder.isFinalArrivalThenSameStreetEcho(
                nextRoadOrExitText = "Vermont Ave",
                thenRoadName = "Vermont Ave",
                thenManeuverDirection = ManeuverDirection.ARRIVE,
                thenDistanceMeters = 200, // ~656 ft > 500 ft
                isFinalStep = true
            )
        )
        assertEquals(
            "Destination",
            TurnManeuverHudView.formatFinalArrivalThenDestinationLabel(
                nextRoadOrExitText = "Vermont Ave",
                thenRoadName = "Vermont Ave",
                destinationName = "18 Vermont Ave"
            )
        )
        assertEquals(
            "Home",
            TurnSubPillBinder.resolveFinalArrivalThenLabel(
                nextRoadOrExitText = "Vermont Ave",
                thenRoadName = "Vermont Ave",
                destinationName = "Home"
            )
        )

        // Preserve house-number arrival hold ("18 Vermont Ave")
        val finalArriveStep = OpenRouteStep(
            instruction = "Arrive at 18 Vermont Ave",
            roadName = "18 Vermont Ave",
            maneuverLat = 41.0350,
            maneuverLng = -73.7640,
            distanceMeters = 45,
            durationSeconds = 8,
            maneuverDirection = ManeuverDirection.ARRIVE
        )
        val arrivalNavState = ActiveNavigationState(
            isActive = true,
            destination = RouteDestination(
                placeId = "dest_18_vermont",
                name = "18 Vermont Ave",
                address = "18 Vermont Ave, White Plains, NY",
                lat = 41.0350,
                lng = -73.7640
            ),
            steps = listOf(finalArriveStep),
            activeStepIndex = 0,
            activeStep = finalArriveStep,
            destinationRemainingMeters = 45,
            currentRoad = "18 Vermont Ave"
        )
        assertEquals(
            "18 Vermont Ave",
            TurnManeuverHudView.resolveArrivalAwareCurrentRoadRaw(
                navCurrentRoad = "18 Vermont Ave",
                fallbackCurrentRoadName = "Vermont Ave",
                navState = arrivalNavState
            )
        )
        assertEquals(
            "18 Vermont Ave",
            UniversalRoadFormatter.formatRoad(
                raw = "18 Vermont Ave",
                supportsRouteShields = false,
                preserveHouseNumber = true
            ).plainText
        )
    }

    // =========================================================================
    // Workstream C: Per-Car carVerticalAnchorPct Codecs & Safe-Corridor Offset Math
    // =========================================================================

    @Test
    fun workstreamC_carVerticalAnchorPctCodecs_roundTripClamp50To80AndFallbackTo68() {
        // 1. AaVehicleDisplayConfig defaults & 50..80 clamping
        assertEquals(68, AaVehicleDisplayConfig().carVerticalAnchorPct)
        assertEquals(50, AaVehicleDisplayConfig(carVerticalAnchorPct = 20).normalized().carVerticalAnchorPct)
        assertEquals(80, AaVehicleDisplayConfig(carVerticalAnchorPct = 95).normalized().carVerticalAnchorPct)
        assertEquals(74, AaVehicleDisplayConfig(carVerticalAnchorPct = 74).normalized().carVerticalAnchorPct)

        // 2. PresetJsonCodec lossless round-trip + legacy 68 fallback
        val customCfg = AaVehicleDisplayConfig(
            shapeOverride = AaDisplayShapeOverride.RIGHT_WING_TEARDROP,
            sessionBarMode = AaSessionBarMode.COMPACT_LEFT_TUCK,
            rightControlsLayout = AaRightControlsLayout.HORIZONTAL_ABOVE_POD,
            bottomTrimDp = 12,
            carVerticalAnchorPct = 74
        )
        val encodedPreset = AaVehicleDisplayConfig.PresetJsonCodec.encode(customCfg, modelHint = "Lucid Air")
        val decodedPreset = AaVehicleDisplayConfig.PresetJsonCodec.decode(encodedPreset)
        assertTrue(decodedPreset is AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Success)
        val presetSuccess = decodedPreset as AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Success
        assertEquals(74, presetSuccess.config.carVerticalAnchorPct)
        assertEquals("Lucid Air", presetSuccess.modelHint)

        val legacyPresetJson = """{"schema": "radarhud_aa_trim_preset_v1", "schemaVersion": 1, "shapeOverride": "AUTO", "bottomTrimDp": 4}"""
        val decodedLegacyPreset = AaVehicleDisplayConfig.PresetJsonCodec.decode(legacyPresetJson)
            as AaVehicleDisplayConfig.PresetJsonCodec.DecodeResult.Success
        assertEquals(68, decodedLegacyPreset.config.carVerticalAnchorPct)

        // 3. AaViewportDiagnosticsSnapshot geometryKey / hasSameGeometryAs / JsonCodec
        val snap68 = AaViewportDiagnosticsSnapshot(
            capturedAtMs = 1_000L,
            isLiveSession = true,
            surfaceWidthPx = 1920,
            surfaceHeightPx = 1080,
            surfaceDpi = 240,
            visibleBounds = ViewportBoundsPx(0, 0, 1920, 775),
            stableBounds = ViewportBoundsPx(0, 0, 1920, 775),
            detectedShape = AaDisplayShapeClass.STANDARD_RECT,
            effectiveShape = AaDisplayShapeClass.STANDARD_RECT,
            activeDisplayConfig = AaVehicleDisplayConfig(carVerticalAnchorPct = 68)
        )
        val snap68Later = snap68.copy(capturedAtMs = 9_999L, isLiveSession = false)
        val snap74 = snap68.copy(activeDisplayConfig = AaVehicleDisplayConfig(carVerticalAnchorPct = 74))
        assertTrue(snap68.geometryKey.endsWith("/68"))
        assertTrue(snap74.geometryKey.endsWith("/74"))
        assertTrue(snap68.hasSameGeometryAs(snap68Later))
        assertFalse(snap68.hasSameGeometryAs(snap74))

        val encodedSnap74 = AaViewportDiagnosticsSnapshot.JsonCodec.encode(snap74)
        assertEquals(74, AaViewportDiagnosticsSnapshot.JsonCodec.decode(encodedSnap74)?.activeDisplayConfig?.carVerticalAnchorPct)

        // 4. VehicleProfile + GarageBackupCodec + MasterBackupCodec lossless round-trip & legacy 68 fallback
        val lucidProfile = VehicleProfile(
            id = "lucid_gt",
            displayName = "Lucid Air GT",
            avatarModel = VehicleAvatarModel.LUCID_AIR,
            paintColor = VehiclePaintColor.VELOCITY_BLUE,
            aaCarVerticalAnchorPct = 76
        )
        assertEquals(76, lucidProfile.toAaDisplayConfig().carVerticalAnchorPct)

        val (garageExportJson, exportedCount) = GarageBackupCodec.exportToJson(
            profiles = mapOf(lucidProfile.id to lucidProfile),
            activeVehicleId = lucidProfile.id,
            exportedAtMs = 1_700_000_000_000L
        )
        assertEquals(1, exportedCount)
        val garageImported = GarageBackupCodec.importAndMergeFromJson(
            rawJson = garageExportJson,
            existingProfiles = emptyMap()
        )
        assertTrue(garageImported is GarageBackupCodec.ImportResult.Success)
        val mergedLucid = (garageImported as GarageBackupCodec.ImportResult.Success).mergedProfiles["lucid_gt"]
        assertNotNull(mergedLucid)
        assertEquals(76, mergedLucid!!.aaCarVerticalAnchorPct)

        val masterProfilesJson = MasterBackupCodec.encodeVehicleProfiles(mapOf(lucidProfile.id to lucidProfile))
        val masterDecoded = MasterBackupCodec.decodeVehicleProfiles(masterProfilesJson)
        assertEquals(76, masterDecoded["lucid_gt"]?.aaCarVerticalAnchorPct)

        // Legacy backup payload omitting aaCarVerticalAnchorPct & carVerticalAnchorPct defaults cleanly to 68
        val legacyVehiclesJson = """[{"id":"legacy_mache","displayName":"Mach-E","avatarModel":"MACH_E"}]"""
        assertEquals(68, VehicleProfileJsonCodec.decode(legacyVehiclesJson)["legacy_mache"]?.aaCarVerticalAnchorPct)
        assertEquals(68, MasterBackupCodec.decodeVehicleProfiles(legacyVehiclesJson)["legacy_mache"]?.aaCarVerticalAnchorPct)

        val legacyViewportWithoutAnchor = encodedSnap74.replace(
            Regex(""",\s*"carVerticalAnchorPct"\s*:\s*74"""),
            ""
        )
        val normalizedLegacyStores = MasterBackupCodec.decodeNamedStoreMap(
            MasterBackupCodec.encodeNamedStoreMap(
                mapOf(
                    "settings" to listOfNotNull(
                        MasterBackupCodec.toTypedPrefEntry("vehicle_profiles_json", legacyVehiclesJson),
                        MasterBackupCodec.toTypedPrefEntry("last_seen_aa_viewport_json", legacyViewportWithoutAnchor)
                    )
                )
            )
        )
        val restoredProfilesJson = normalizedLegacyStores["settings"]!!
            .first { it.key == "vehicle_profiles_json" }.stringValue
        val restoredViewportJson = normalizedLegacyStores["settings"]!!
            .first { it.key == "last_seen_aa_viewport_json" }.stringValue
        assertEquals(68, MasterBackupCodec.decodeVehicleProfiles(restoredProfilesJson)["legacy_mache"]?.aaCarVerticalAnchorPct)
        assertEquals(68, AaViewportDiagnosticsSnapshot.JsonCodec.decode(restoredViewportJson)?.activeDisplayConfig?.carVerticalAnchorPct)
    }

    @Test
    fun workstreamC_safeCorridorVerticalOffsetMath_midPointZeroClamps50To80AndClearsLucid305PxBezel() {
        // 1. Zero-inset canvas: 50% -> 0 px, 68% -> +180 px, 80% -> +300 px; clamps <50 and >80
        assertEquals(
            0,
            AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
                canvasHeightPx = 1000,
                aaCarVerticalAnchorPct = 50,
                safeTopInsetPx = 0,
                safeBottomInsetPx = 0
            )
        )
        assertEquals(
            0,
            AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
                canvasHeightPx = 1000,
                aaCarVerticalAnchorPct = 15, // clamped to 50
                safeTopInsetPx = 0,
                safeBottomInsetPx = 0
            )
        )
        assertEquals(
            180,
            AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
                canvasHeightPx = 1000,
                aaCarVerticalAnchorPct = 68,
                safeTopInsetPx = 0,
                safeBottomInsetPx = 0
            )
        )
        assertEquals(
            300,
            AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
                canvasHeightPx = 1000,
                aaCarVerticalAnchorPct = 95, // clamped to 80
                safeTopInsetPx = 0,
                safeBottomInsetPx = 0
            )
        )

        // 2. Lucid 305 px lower bezel + avatar halo floor geometry (e.g., 1080 px tall canvas,
        //    96 px top HUD occupied, 305 px lower bezel/halo safe floor -> corridor [96, 775])
        val lucidCanvasH = 1080
        val lucidTopSafePx = 96
        val lucidBottomBezelAndHaloFloorPx = 305
        val corridorBottomY = lucidCanvasH - lucidBottomBezelAndHaloFloorPx // 775 px

        val lucidOffset50 = AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = lucidCanvasH,
            aaCarVerticalAnchorPct = 50,
            safeTopInsetPx = lucidTopSafePx,
            safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
        )
        val lucidOffset68 = AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = lucidCanvasH,
            aaCarVerticalAnchorPct = 68,
            safeTopInsetPx = lucidTopSafePx,
            safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
        )
        val lucidOffset80Clamped = AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = lucidCanvasH,
            aaCarVerticalAnchorPct = 99, // clamped to 80
            safeTopInsetPx = lucidTopSafePx,
            safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
        )
        // True center is 540 px; anchor Y = 540 + offsetYPx must stay strictly above 775 px floor
        assertEquals(-104, lucidOffset50) // (96 + 775) / 2 = 435.5 -> -104 px
        assertEquals(18, lucidOffset68)   // 96 + 679 * 0.68 = 557.72 -> +18 px
        assertEquals(99, lucidOffset80Clamped) // 96 + 679 * 0.80 = 639.2 -> +99 px
        assertTrue((lucidCanvasH / 2 + lucidOffset80Clamped) < corridorBottomY)

        // 3. AA & Phone resolvers reset immediately to 0 when North-Up, panned, or in overview
        assertEquals(
            lucidOffset68,
            RadarNavSurfaceController.resolveHeadingUpFollowOffsetYPx(
                mapHeadingUp = true,
                isFollowLocked = true,
                isOverviewMode = false,
                canvasHeightPx = lucidCanvasH,
                aaCarVerticalAnchorPct = 68,
                safeTopInsetPx = lucidTopSafePx,
                safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
            )
        )
        assertEquals(
            0,
            RadarNavSurfaceController.resolveHeadingUpFollowOffsetYPx(
                mapHeadingUp = false,
                isFollowLocked = true,
                isOverviewMode = false,
                canvasHeightPx = lucidCanvasH,
                aaCarVerticalAnchorPct = 68,
                safeTopInsetPx = lucidTopSafePx,
                safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
            )
        )
        assertEquals(
            0,
            RadarNavSurfaceController.resolveHeadingUpFollowOffsetYPx(
                mapHeadingUp = true,
                isFollowLocked = false,
                isOverviewMode = false,
                canvasHeightPx = lucidCanvasH,
                aaCarVerticalAnchorPct = 68,
                safeTopInsetPx = lucidTopSafePx,
                safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
            )
        )
        assertEquals(
            0,
            resolvePhoneMapVerticalOffsetYPx(
                mapHeadingUp = true,
                isFollowLocked = true,
                isOverviewMode = true,
                canvasHeightPx = lucidCanvasH,
                aaCarVerticalAnchorPct = 68,
                safeTopInsetPx = lucidTopSafePx,
                safeBottomInsetPx = lucidBottomBezelAndHaloFloorPx
            )
        )
    }

    // =========================================================================
    // Workstream D: Overpass Track C Mirrors, Exact `=` Tags & XML/406 Guards
    // =========================================================================

    @Test
    fun workstreamD_overpassTrackCMirrorsExactTagSelectorsAcceptHeadersAndXmlHtmlPreDetection() {
        val expectedNaOrder = listOf(
            "https://ovp.dresel.systems/api-na/interpreter",
            "https://overpass.private.coffee/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
        )
        val expectedNonNaOrder = listOf(
            "https://overpass.private.coffee/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
        )

        // 1. North America (White Plains, NY: 41.0340, -73.7629) prioritizes dresel first
        val naCameraMirrors = OverpassCameraClient.resolveEffectiveMirrors(
            customEndpointUrl = null,
            lat = 41.0340,
            lng = -73.7629
        )
        val naRoadControlMirrors = OverpassRoadControlProvider.resolveEndpoints(
            customEndpointUrl = null,
            centerLat = 41.0340,
            centerLon = -73.7629
        )
        assertEquals(expectedNaOrder, naCameraMirrors)
        assertEquals(expectedNaOrder, naRoadControlMirrors)

        // 2. Outside North America (London, UK: 51.5074, -0.1278) uses 3-mirror non-NA list
        val ukCameraMirrors = OverpassCameraClient.resolveEffectiveMirrors(
            customEndpointUrl = null,
            lat = 51.5074,
            lng = -0.1278
        )
        val ukRoadControlMirrors = OverpassRoadControlProvider.resolveEndpoints(
            customEndpointUrl = null,
            centerLat = 51.5074,
            centerLon = -0.1278
        )
        assertEquals(expectedNonNaOrder, ukCameraMirrors)
        assertEquals(expectedNonNaOrder, ukRoadControlMirrors)

        // Zero overpass.kumi.systems anywhere in mirror pools
        assertTrue(naCameraMirrors.none { it.contains("kumi.systems", ignoreCase = true) })
        assertTrue(naRoadControlMirrors.none { it.contains("kumi.systems", ignoreCase = true) })

        // 3. Exact `=` Overpass QL tag selectors (zero `~` regex operators)
        val cameraQuery = OverpassCameraClient.buildOverpassQuery(lat = 41.0340, lng = -73.7629, radiusMiles = 15)
        val roadControlQuery = OverpassRoadControlProvider.buildOverpassRoadControlsQuery(
            centerLat = 41.0340,
            centerLon = -73.7629,
            radiusMiles = 15
        )
        assertFalse(cameraQuery.contains("~"))
        assertFalse(roadControlQuery.contains("~"))
        assertTrue(cameraQuery.contains("\"highway\"=\"speed_camera\""))
        assertTrue(cameraQuery.contains("\"highway\"=\"red_light_camera\""))
        assertTrue(roadControlQuery.contains("\"highway\"=\"traffic_signals\""))
        assertTrue(roadControlQuery.contains("\"highway\"=\"stop\""))
        assertTrue(roadControlQuery.contains("\"traffic_sign\"=\"stop\""))

        // 4. POST requests include explicit Accept: application/json, */* header
        val camReq = OverpassCameraClient.buildOverpassPostRequest(
            endpointUrl = expectedNaOrder.first(),
            query = cameraQuery
        )
        val rcReq = OverpassRoadControlProvider.buildOverpassPostRequest(
            endpointUrl = expectedNaOrder.first(),
            query = roadControlQuery
        )
        assertEquals("POST", camReq.method)
        assertEquals("POST", rcReq.method)
        val camAccept = camReq.header("Accept").orEmpty()
        val rcAccept = rcReq.header("Accept").orEmpty()
        assertTrue(camAccept.startsWith("application/json, */*"))
        assertTrue(rcAccept.startsWith("application/json, */*"))

        // 5. Leading <?xml / <html error body pre-detection
        val xmlError = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
            rawBody = "\uFEFF  <?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<osm><remark>runtime error: Query timed out</remark></osm>",
            httpStatusCode = 200
        )
        assertNotNull(xmlError)
        assertEquals("XML", xmlError!!.format.shortLabel)
        assertEquals("runtime error: Query timed out", xmlError.extractedRemark)

        val html406Error = OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
            rawBody = "<!DOCTYPE html><html><head><title>406 Not Acceptable</title></head><body>406</body></html>",
            httpStatusCode = 406
        )
        assertNotNull(html406Error)
        assertEquals("HTML", html406Error!!.format.shortLabel)
        assertTrue(html406Error.structuredStatus.contains("406"))

        assertNull(
            OverpassEndpointCircuitBreaker.preDetectLeadingXmlOrHtmlErrorBody(
                rawBody = """{"version": 0.6, "elements": []}""",
                httpStatusCode = 200
            )
        )
    }

    // =========================================================================
    // Workstream E: Parked/Tilt G-Force Peak Gate & 512 KB AppActivityLogger Ring
    // =========================================================================

    @Test
    fun workstreamE_parkedAndTiltPeakGForceGate_and512KbAppActivityLoggerRolloverAndScrubbing() {
        // 1. Gravity tilt delta & Peak G-Force Gate
        val zeroTilt = TelemetryGaugeTracker.computeGravityTiltDeltaDeg(
            prevGxMps2 = 0.0,
            prevGyMps2 = 0.0,
            prevGzMps2 = 9.81,
            nextGxMps2 = 0.0,
            nextGyMps2 = 0.0,
            nextGzMps2 = 9.81
        )
        assertEquals(0.0, zeroTilt, 0.01)

        val ninetyDegTilt = TelemetryGaugeTracker.computeGravityTiltDeltaDeg(
            prevGxMps2 = 0.0,
            prevGyMps2 = 0.0,
            prevGzMps2 = 9.81,
            nextGxMps2 = 0.0,
            nextGyMps2 = 9.81,
            nextGzMps2 = 0.0
        )
        assertEquals(90.0, ninetyDegTilt, 0.1)

        // Gated when stationary (< 2.5 mph) and unprojected (no AA, no active vehicle BT)
        assertTrue(
            TelemetryGaugeTracker.shouldGatePeakGForceUpdate(
                speedMph = 0.0,
                isAaProjected = false,
                hasActiveVehicleBtLink = false,
                gravityTiltDeltaDeg = 1.0
            )
        )
        assertTrue(
            TelemetryGaugeTracker.shouldGatePeakGForceUpdate(
                speedMph = 2.4,
                isAaProjected = false,
                hasActiveVehicleBtLink = false,
                gravityTiltDeltaDeg = 0.5
            )
        )
        // Gated during large gravity-tilt swings (>= 18.0 deg) even when moving or projected
        assertTrue(
            TelemetryGaugeTracker.shouldGatePeakGForceUpdate(
                speedMph = 35.0,
                isAaProjected = true,
                hasActiveVehicleBtLink = true,
                gravityTiltDeltaDeg = 24.0
            )
        )
        // Permitted at 0.0 mph for real launch/braking peaks when AA projected OR vehicle BT linked
        assertFalse(
            TelemetryGaugeTracker.shouldGatePeakGForceUpdate(
                speedMph = 0.0,
                isAaProjected = true,
                hasActiveVehicleBtLink = false,
                gravityTiltDeltaDeg = 2.0
            )
        )
        assertFalse(
            TelemetryGaugeTracker.shouldGatePeakGForceUpdate(
                speedMph = 0.0,
                isAaProjected = false,
                hasActiveVehicleBtLink = true,
                gravityTiltDeltaDeg = 2.0
            )
        )

        // 2. AppActivityLogger 256 KB + 256 KB = 512 KB rollover, Bandit CH 19 exclusion & exporter merge/scrub
        val tempDir: File = Files.createTempDirectory("step11219_activity_ring").toFile()
        try {
            AppActivityLogger.clearForTest(tempDir)

            // Bandit CH 19 quips are strictly excluded from persistence
            assertFalse(
                AppActivityLogger.appendLineSyncForTest(
                    line = "12:00:00.000 [BANDIT CH 19] Smokey bear in the bushes",
                    logDir = tempDir
                )
            )
            assertTrue(AppActivityLogger.readPersistedLines(tempDir).isEmpty())

            // Write ~620 KB (> 512 KB) to force .1 rollover and verify 256 KB + 256 KB cap + chronological order
            val totalLines = 5_200
            val padding = "X".repeat(88)
            for (idx in 1..totalLines) {
                val paddedSeq = idx.toString().padStart(5, '0')
                val ok = AppActivityLogger.appendLineSyncForTest(
                    line = "12:01:02.345 [NAV] seq=$paddedSeq route_tick $padding",
                    logDir = tempDir
                )
                assertTrue(ok)
            }

            val activeFile = File(tempDir, AppActivityLogger.ACTIVE_LOG_FILE_NAME)
            val rotatedFile = File(tempDir, AppActivityLogger.ROLLOVER_LOG_FILE_NAME)
            assertTrue(activeFile.isFile)
            assertTrue(rotatedFile.isFile)
            assertTrue(activeFile.length() <= AppActivityLogger.MAX_SEGMENT_BYTES.toLong())
            assertTrue(rotatedFile.length() <= AppActivityLogger.MAX_SEGMENT_BYTES.toLong())
            assertTrue(AppActivityLogger.totalPersistedBytes(tempDir) <= AppActivityLogger.MAX_TOTAL_BYTES.toLong())

            val persistedReadback = AppActivityLogger.readPersistedLines(tempDir)
            assertTrue(persistedReadback.isNotEmpty())
            val extractedSeqs = persistedReadback.map { line ->
                line.substringAfter("seq=").substring(0, 5).toInt()
            }
            // Chronological order (.1 older + active newer): contiguous increasing tail ending at totalLines
            assertEquals(totalLines, extractedSeqs.last())
            for (i in 1 until extractedSeqs.size) {
                assertEquals(extractedSeqs[i - 1] + 1, extractedSeqs[i])
            }

            // DiagnosticBundleExporter deduplicates overlapping tail lines & scrubs secrets + Bandit quips
            val diskLines = listOf(
                "08:00:01.000 [BLE] Connected R8",
                "08:00:02.000 [NAV] Routing https://api.tomtom.com/routing/1?key=SUPER_SECRET_TOMTOM_KEY_12345",
                "08:00:03.000 [LIMIT] Speed limit 55 mph"
            )
            val memoryLines = listOf(
                "08:00:02.000 [NAV] Routing https://api.tomtom.com/routing/1?key=SUPER_SECRET_TOMTOM_KEY_12345",
                "08:00:03.000 [LIMIT] Speed limit 55 mph",
                "08:00:03.500 [BANDIT CH 19] Eastbound and down",
                "08:00:04.000 [GARAGE MUTE] Armed home zone"
            )
            val merged = DiagnosticBundleExporter.mergeActivityLogLines(
                persistedLines = diskLines,
                inMemoryLines = memoryLines
            )
            assertEquals(4, merged.size)
            assertTrue(merged.none { it.contains("BANDIT CH 19", ignoreCase = true) })
            assertTrue(merged.none { it.contains("SUPER_SECRET_TOMTOM_KEY_12345") })

            val exportedText = DiagnosticBundleExporter.buildAppActivityLogText(
                persistedLines = diskLines,
                inMemoryLines = memoryLines,
                mode = DiagnosticExportMode.SANITIZED
            )
            assertFalse(exportedText.contains("SUPER_SECRET_TOMTOM_KEY_12345"))
            assertFalse(exportedText.contains("BANDIT CH 19", ignoreCase = true))
            assertFalse(ApiKeyVault.redactSecrets("?key=SUPER_SECRET_TOMTOM_KEY_12345").contains("SUPER_SECRET_TOMTOM_KEY_12345"))
            assertTrue(exportedText.contains("[BLE] Connected R8"))
            assertTrue(exportedText.contains("[GARAGE MUTE] Armed home zone"))
        } finally {
            AppActivityLogger.clearForTest(tempDir)
            AppActivityLogger.unbindForTest()
            tempDir.deleteRecursively()
        }
    }

    // =========================================================================
    // Workstream F: Direct Voice Navigation Prefixes & 4,000 ms HUD Auto-Dismiss
    // =========================================================================

    @Test
    fun workstreamF_directVoiceNavigationPrefixes_nearestOverride_markdownSanitizationAnd4000msAutoDismiss() {
        // 1. Direct voice navigation prefixes -> NavigateToDestination & bypass Copilot fallback
        val whitePlains = VoiceCommandParser.parse("Navigate to White Plains Library")
        assertEquals(VoiceIntent.NavigateToDestination("White Plains Library"), whitePlains)
        assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(whitePlains))

        val warpGreenwich = VoiceCommandParser.parse("Engage warp drive to Greenwich")
        assertEquals(VoiceIntent.NavigateToDestination("Greenwich"), warpGreenwich)
        assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(warpGreenwich))

        val beamVermont = VoiceCommandParser.parse("Beam me to 18 Vermont Ave")
        assertEquals(VoiceIntent.NavigateToDestination("18 Vermont Ave"), beamVermont)
        assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(beamVermont))

        // 2. "Navigate to the nearest Starbucks" stays mapped to VoiceIntent.FindNearest
        val nearestStarbucks = VoiceCommandParser.parse("Navigate to the nearest Starbucks")
        assertEquals(VoiceIntent.FindNearest("Starbucks"), nearestStarbucks)
        assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(nearestStarbucks))

        // 3. Markdown "**" stripping via RadarNavHudBinder.sanitizeVoiceStatusText
        assertEquals(
            "Navigating to White Plains Library",
            RadarNavHudBinder.sanitizeVoiceStatusText("Navigating to **White Plains Library**")
        )

        // 4. 4,000 ms deterministic HUD auto-dismiss via VoiceStatusHudController
        var scheduledRunnable: Runnable? = null
        var scheduledDelayMs: Long = -1L
        var removedCount = 0
        var latestText: String? = null
        var latestVisible = false

        val controller = RadarNavHudBinder.VoiceStatusHudController(
            removeCallbacks = { runnable ->
                if (scheduledRunnable === runnable) {
                    scheduledRunnable = null
                }
                removedCount++
            },
            postDelayed = { runnable, delayMs ->
                scheduledRunnable = runnable
                scheduledDelayMs = delayMs
            },
            onApplyPresentation = { text, visible ->
                latestText = text
                latestVisible = visible
            }
        )

        controller.onVoiceStateObserved(
            VoiceListeningState.Executed(
                transcript = "Navigate to White Plains Library",
                feedback = "Navigating to **White Plains Library**"
            )
        )
        assertTrue(latestVisible)
        assertEquals("VOICE: Navigating to White Plains Library", latestText)
        assertFalse(latestText!!.contains("**"))
        assertEquals(4000L, RadarNavHudBinder.VOICE_STATUS_AUTO_DISMISS_DELAY_MS)
        assertEquals(4000L, scheduledDelayMs)
        assertNotNull(scheduledRunnable)

        // Firing the scheduled callback at 4,000 ms auto-dismisses cleanly
        scheduledRunnable!!.run()
        assertFalse(latestVisible)
        assertNull(latestText)
        assertTrue(removedCount >= 1)
    }

    @Test
    fun workstreamF_postAudit_all14NavigationPrefixes_nearestClosestCurlyApostrophes_and1To10HzVoiceTimerLock() {
        // 1. Full 14-prefix matrix for direct destination, "the nearest", "the closest", and "closest"
        val prefixes = VoiceCommandParser.NAVIGATION_PREFIXES
        assertEquals(14, prefixes.size)

        for (prefix in prefixes) {
            val directTranscript = "$prefix White Plains Public Library"
            val directIntent = VoiceCommandParser.parse(directTranscript)
            assertEquals(
                "Expected NavigateToDestination for prefix='$prefix'",
                VoiceIntent.NavigateToDestination("White Plains Public Library"),
                directIntent
            )
            assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(directIntent))

            val nearestTranscript = "$prefix the nearest Starbucks"
            val nearestIntent = VoiceCommandParser.parse(nearestTranscript)
            assertEquals(
                "Expected FindNearest(Starbucks) for '$nearestTranscript'",
                VoiceIntent.FindNearest("Starbucks"),
                nearestIntent
            )
            assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(nearestIntent))

            val theClosestTranscript = "$prefix the closest Starbucks"
            val theClosestIntent = VoiceCommandParser.parse(theClosestTranscript)
            assertEquals(
                "Expected FindNearest(Starbucks) for '$theClosestTranscript'",
                VoiceIntent.FindNearest("Starbucks"),
                theClosestIntent
            )
            assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(theClosestIntent))

            val closestGasTranscript = "$prefix closest gas station"
            val closestGasIntent = VoiceCommandParser.parse(closestGasTranscript)
            assertEquals(
                "Expected FindNearest(gas station) for '$closestGasTranscript'",
                VoiceIntent.FindNearest("gas station"),
                closestGasIntent
            )
            assertTrue(VoiceCommandCoordinator.shouldBypassCopilotFallback(closestGasIntent))
        }

        // 2. Typographic curly apostrophes (U+2019 / U+2018) normalize cleanly in both direct & nearest/closest paths
        assertEquals(
            "Let's cruise to",
            VoiceCommandParser.normalizeTypographicApostrophes("Let\u2019s cruise to")
        )
        assertEquals(
            "Let's cruise to",
            VoiceCommandParser.normalizeTypographicApostrophes("Let\u2018s cruise to")
        )
        assertEquals(
            VoiceIntent.NavigateToDestination("White Plains Public Library"),
            VoiceCommandParser.parse("Let\u2019s cruise to White Plains Public Library")
        )
        assertEquals(
            VoiceIntent.FindNearest("diner"),
            VoiceCommandParser.parse("Let\u2019s cruise to the closest diner")
        )

        // 3. 1-10 Hz repeated state ticks & view release lifecycle on VoiceStatusHudController
        var activeScheduledRunnable: Runnable? = null
        var postDelayedCount = 0
        var removeCallbacksCount = 0
        var presentationApplyCount = 0
        var currentText: String? = null
        var currentVisible = false

        val controller = RadarNavHudBinder.VoiceStatusHudController(
            removeCallbacks = { runnable ->
                if (activeScheduledRunnable === runnable) {
                    activeScheduledRunnable = null
                }
                removeCallbacksCount++
            },
            postDelayed = { runnable, delayMs ->
                assertEquals(4000L, delayMs)
                activeScheduledRunnable = runnable
                postDelayedCount++
            },
            onApplyPresentation = { text, visible ->
                currentText = text
                currentVisible = visible
                presentationApplyCount++
            }
        )

        val executedState = VoiceListeningState.Executed(
            transcript = "Let\u2019s cruise to White Plains Public Library",
            feedback = "Navigating to **White Plains Public Library**"
        )
        controller.onVoiceStateObserved(executedState)
        assertTrue(currentVisible)
        assertEquals("VOICE: Navigating to White Plains Public Library", currentText)
        assertEquals(1, postDelayedCount)
        assertEquals(1, presentationApplyCount)
        assertNotNull(activeScheduledRunnable)
        val removeCountAfterInitialShow = removeCallbacksCount

        // Repeated 1-10 Hz HUD refresh ticks BEFORE 4,000 ms runnable fires must NOT reschedule/reset timer
        repeat(10) {
            controller.onVoiceStateObserved(
                VoiceListeningState.Executed(
                    transcript = "Let\u2019s cruise to White Plains Public Library",
                    feedback = "Navigating to **White Plains Public Library**"
                )
            )
        }
        assertEquals(1, postDelayedCount)
        assertEquals(removeCountAfterInitialShow, removeCallbacksCount)
        assertEquals(1, presentationApplyCount)
        assertTrue(currentVisible)
        assertNotNull(activeScheduledRunnable)

        // Fire 4,000 ms auto-dismiss runnable
        activeScheduledRunnable!!.run()
        assertFalse(currentVisible)
        assertNull(currentText)
        assertEquals(2, presentationApplyCount)

        // Repeated 1-10 Hz HUD refresh ticks AFTER 4,000 ms runnable fires must NOT re-show dismissed banner
        repeat(10) {
            controller.onVoiceStateObserved(
                VoiceListeningState.Executed(
                    transcript = "Let\u2019s cruise to White Plains Public Library",
                    feedback = "Navigating to **White Plains Public Library**"
                )
            )
        }
        assertFalse(currentVisible)
        assertNull(currentText)
        assertEquals(1, postDelayedCount)
        assertEquals(2, presentationApplyCount)

        // Next Executed state followed by onViewReleased() cancels pending callbacks cleanly
        val secondExecutedState = VoiceListeningState.Executed(
            transcript = "Let\u2019s cruise to the closest diner",
            feedback = "Searching nearest diner"
        )
        controller.onVoiceStateObserved(secondExecutedState)
        assertTrue(currentVisible)
        assertEquals("VOICE: Searching nearest diner", currentText)
        assertEquals(2, postDelayedCount)
        assertNotNull(activeScheduledRunnable)

        val removeCountBeforeRelease = removeCallbacksCount
        controller.onViewReleased()
        assertTrue(removeCallbacksCount > removeCountBeforeRelease)
        assertNull(activeScheduledRunnable)
    }

    @Test
    fun workstreamA_postAudit_unnamedEnteredLegReturnsNull_andPreservesCurrentRoadAgainstUpcomingTurnLeakage() {
        // 1. Unnamed parking-lot DEPART (steps[0].roadName = "") approaching "Tarrytown Rd" at steps[1]
        val parkingLotDepartureSteps = listOf(
            OpenRouteStep(
                instruction = "Head east",
                roadName = "",
                maneuverLat = 41.0310,
                maneuverLng = -73.7650,
                distanceMeters = 90,
                durationSeconds = 18,
                maneuverDirection = ManeuverDirection.DEPART
            ),
            OpenRouteStep(
                instruction = "Turn right onto Tarrytown Rd",
                roadName = "Tarrytown Rd",
                maneuverLat = 41.0315,
                maneuverLng = -73.7640,
                distanceMeters = 600,
                durationSeconds = 55,
                maneuverDirection = ManeuverDirection.RIGHT
            ),
            OpenRouteStep(
                instruction = "Take ramp onto I-287 E",
                roadName = "I-287 E",
                maneuverLat = 41.0360,
                maneuverLng = -73.7700,
                distanceMeters = 2400,
                durationSeconds = 110,
                maneuverDirection = ManeuverDirection.MERGE
            )
        )
        assertNull(
            NavigatorHolder.resolveEnteredRouteLegRoadName(
                steps = parkingLotDepartureSteps,
                activeStepIndex = 1,
                clearedPassedFinalStep = false
            )
        )

        // Populated steps[activeStepIndex - 1].roadName resolves sanitized entered leg road name
        assertEquals(
            "Tarrytown Rd",
            NavigatorHolder.resolveEnteredRouteLegRoadName(
                steps = parkingLotDepartureSteps,
                activeStepIndex = 2,
                clearedPassedFinalStep = false
            )
        )

        // 2. Unnamed connector/ramp at steps[1] approaching "I-287 E" at steps[2] returns null (never leaks "I-287 E")
        val unnamedRampSteps = listOf(
            OpenRouteStep(
                instruction = "Depart on Martine Ave",
                roadName = "  Martine Ave  ",
                maneuverLat = 41.0310,
                maneuverLng = -73.7650,
                distanceMeters = 250,
                durationSeconds = 30,
                maneuverDirection = ManeuverDirection.DEPART
            ),
            OpenRouteStep(
                instruction = "Keep right onto ramp",
                roadName = "   ",
                maneuverLat = 41.0325,
                maneuverLng = -73.7660,
                distanceMeters = 180,
                durationSeconds = 16,
                maneuverDirection = ManeuverDirection.FORK_RIGHT
            ),
            OpenRouteStep(
                instruction = "Merge onto I-287 E",
                roadName = "I-287 E",
                maneuverLat = 41.0340,
                maneuverLng = -73.7680,
                distanceMeters = 3200,
                durationSeconds = 135,
                maneuverDirection = ManeuverDirection.MERGE
            )
        )
        assertEquals(
            "Martine Ave",
            NavigatorHolder.resolveEnteredRouteLegRoadName(
                steps = unnamedRampSteps,
                activeStepIndex = 1,
                clearedPassedFinalStep = false
            )
        )
        assertNull(
            NavigatorHolder.resolveEnteredRouteLegRoadName(
                steps = unnamedRampSteps,
                activeStepIndex = 2,
                clearedPassedFinalStep = false
            )
        )

        // 3. resolveCurrentRoadForNavState preserves "Martine Ave" when enteredLegRoadName is null
        //    even when passedManeuverVertex = true and regimeUnstickTriggered = true
        assertEquals(
            "Martine Ave",
            NavigatorHolder.resolveCurrentRoadForNavState(
                currentRoadName = "Martine Ave",
                activeStepRoadName = "I-287 E",
                isHighway = false,
                passedManeuverVertex = true,
                enteredLegRoadName = null,
                regimeUnstickTriggered = true
            )
        )
    }

    @Test
    fun workstreamC_postAudit_stationaryFocalVsMovingVerticalAnchorParity_andNonFollowZeroReset() {
        val canvasW = 1280
        val canvasH = 720
        val asymmetricStableBounds = ViewportBoundsPx(
            left = 100,
            top = 0,
            right = 1260,
            bottom = 700
        )
        val topOccupiedPx = 180
        val bottomOccupiedPx = 80
        val leftOccupiedPx = 120
        val rightOccupiedPx = 40

        // 1. Stationary Heading-Up follow (liveSpeedMph = 0.0): exact 1:1 parity & matches
        //    AutoViewportMetrics.computeCameraFocalOffset(..., isStationary = true) safe-box centering
        val stationarySurfaceFocal = RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            isOverviewMode = false,
            hasCompletedTripSummary = false,
            canvasWidthPx = canvasW,
            canvasHeightPx = canvasH,
            liveSpeedMph = 0.0,
            isCompactLowDpi = false,
            aaCarVerticalAnchorPct = 72,
            stableBoundsPx = asymmetricStableBounds,
            visibleTopInsetPx = 24,
            topContainerTopMarginPx = 32,
            visibleBottomInsetPx = 20,
            safeBottomInsetPx = 20,
            bottomSafeMarginPx = 36,
            measuredTopOccupiedPx = topOccupiedPx,
            measuredBottomOccupiedPx = bottomOccupiedPx,
            measuredLeftOccupiedPx = leftOccupiedPx,
            measuredRightOccupiedPx = rightOccupiedPx
        )
        val stationaryHudFocal = RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
            mapHeadingUp = true,
            isMapPanned = false,
            isInPanMode = false,
            isRouteOverviewMode = false,
            hasCompletedTripSummary = false,
            canvasWidthPx = canvasW,
            canvasHeightPx = canvasH,
            liveSpeedMph = 0.0,
            isCompactLowDpi = false,
            aaCarVerticalAnchorPct = 72,
            stableBoundsPx = asymmetricStableBounds,
            visibleTopInsetPx = 24,
            topContainerTopMarginPx = 32,
            visibleBottomInsetPx = 20,
            safeBottomInsetPx = 20,
            bottomSafeMarginPx = 36,
            measuredTopOccupiedPx = topOccupiedPx,
            measuredBottomOccupiedPx = bottomOccupiedPx,
            measuredLeftOccupiedPx = leftOccupiedPx,
            measuredRightOccupiedPx = rightOccupiedPx
        )
        // Expected stationary safe-box center from AutoViewportMetrics.computeCameraFocalOffset(isStationary = true):
        // effLeft = max(100, 120) = 120, effRight = max(1280 - 1260, 40) = 40 -> centerX = (120 + 1240)/2 = 680 -> +40
        // stableTop = max(0, 180) = 180, stableBottom = min(700, 720 - 80) = 640 -> centerY = (180 + 640)/2 = 410 -> +50
        val expectedStationaryFocal = CameraFocalOffsetPx(offsetX = 40, offsetY = 50)
        assertEquals(expectedStationaryFocal, stationarySurfaceFocal)
        assertEquals(stationarySurfaceFocal, stationaryHudFocal)
        assertTrue(stationarySurfaceFocal.offsetX != 0)
        assertTrue(stationarySurfaceFocal.offsetY != 0)

        // 2. Moving Heading-Up follow (liveSpeedMph = 35.0, aaCarVerticalAnchorPct = 72):
        //    returns (0, anchorOffsetYPx) with offsetX == 0 and offsetY > 0
        val movingSurfaceFocal = RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
            mapHeadingUp = true,
            isFollowLocked = true,
            isOverviewMode = false,
            hasCompletedTripSummary = false,
            canvasWidthPx = canvasW,
            canvasHeightPx = canvasH,
            liveSpeedMph = 35.0,
            isCompactLowDpi = false,
            aaCarVerticalAnchorPct = 72,
            stableBoundsPx = asymmetricStableBounds,
            visibleTopInsetPx = 24,
            topContainerTopMarginPx = 32,
            visibleBottomInsetPx = 20,
            safeBottomInsetPx = 20,
            bottomSafeMarginPx = 36,
            measuredTopOccupiedPx = topOccupiedPx,
            measuredBottomOccupiedPx = bottomOccupiedPx,
            measuredLeftOccupiedPx = leftOccupiedPx,
            measuredRightOccupiedPx = rightOccupiedPx
        )
        val movingHudFocal = RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
            mapHeadingUp = true,
            isMapPanned = false,
            isInPanMode = false,
            isRouteOverviewMode = false,
            hasCompletedTripSummary = false,
            canvasWidthPx = canvasW,
            canvasHeightPx = canvasH,
            liveSpeedMph = 35.0,
            isCompactLowDpi = false,
            aaCarVerticalAnchorPct = 72,
            stableBoundsPx = asymmetricStableBounds,
            visibleTopInsetPx = 24,
            topContainerTopMarginPx = 32,
            visibleBottomInsetPx = 20,
            safeBottomInsetPx = 20,
            bottomSafeMarginPx = 36,
            measuredTopOccupiedPx = topOccupiedPx,
            measuredBottomOccupiedPx = bottomOccupiedPx,
            measuredLeftOccupiedPx = leftOccupiedPx,
            measuredRightOccupiedPx = rightOccupiedPx
        )
        val expectedMovingOffsetY = AutoViewportMetrics.computeCarVerticalAnchorOffsetYPx(
            canvasHeightPx = canvasH,
            aaCarVerticalAnchorPct = 72,
            safeTopInsetPx = topOccupiedPx,
            safeBottomInsetPx = bottomOccupiedPx
        )
        assertEquals(movingSurfaceFocal, movingHudFocal)
        assertEquals(0, movingSurfaceFocal.offsetX)
        assertTrue(movingSurfaceFocal.offsetY > 0)
        assertEquals(expectedMovingOffsetY, movingSurfaceFocal.offsetY)

        // 3. North-Up, Panned / Pan Mode, Route Overview, and Arrival Debrief -> CameraFocalOffsetPx(0, 0)
        val zeroFocal = CameraFocalOffsetPx(0, 0)
        for (testSpeedMph in listOf(0.0, 35.0)) {
            // North-Up (mapHeadingUp = false)
            assertEquals(
                zeroFocal,
                RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
                    mapHeadingUp = false,
                    isFollowLocked = true,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )
            assertEquals(
                zeroFocal,
                RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
                    mapHeadingUp = false,
                    isMapPanned = false,
                    isInPanMode = false,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )

            // Panned / Pan Mode
            assertEquals(
                zeroFocal,
                RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
                    mapHeadingUp = true,
                    isFollowLocked = false,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )
            assertEquals(
                zeroFocal,
                RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
                    mapHeadingUp = true,
                    isMapPanned = true,
                    isInPanMode = false,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )
            assertEquals(
                zeroFocal,
                RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
                    mapHeadingUp = true,
                    isMapPanned = false,
                    isInPanMode = true,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )

            // Route Overview
            assertEquals(
                zeroFocal,
                RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
                    mapHeadingUp = true,
                    isFollowLocked = true,
                    isOverviewMode = true,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )
            assertEquals(
                zeroFocal,
                RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
                    mapHeadingUp = true,
                    isMapPanned = false,
                    isInPanMode = false,
                    isRouteOverviewMode = true,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )

            // Arrival Debrief (hasCompletedTripSummary = true)
            assertEquals(
                zeroFocal,
                RadarNavSurfaceController.resolveAuthoritativeMapCenterOffsetPx(
                    mapHeadingUp = true,
                    isFollowLocked = true,
                    hasCompletedTripSummary = true,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )
            assertEquals(
                zeroFocal,
                RadarNavHudBinder.resolveHudSafeZoneCameraFocalOffsetPx(
                    mapHeadingUp = true,
                    isMapPanned = false,
                    isInPanMode = false,
                    hasCompletedTripSummary = true,
                    canvasWidthPx = canvasW,
                    canvasHeightPx = canvasH,
                    liveSpeedMph = testSpeedMph,
                    aaCarVerticalAnchorPct = 72,
                    stableBoundsPx = asymmetricStableBounds,
                    measuredTopOccupiedPx = topOccupiedPx,
                    measuredBottomOccupiedPx = bottomOccupiedPx
                )
            )
        }
    }
}
