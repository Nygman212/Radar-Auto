package com.example

import com.example.auto.CarHardwareSnoopLogger
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.CascadingTurnPreviewEvaluator
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RadarNavHudBinder
import com.example.auto.RadarNavSurfaceController
import com.example.auto.TurnManeuverHudView
import com.example.service.AddressDisplayFormatter
import com.example.service.DiagnosticBundleExporter
import com.example.service.DiagnosticExportMode
import com.example.service.ExternalRoadControlNode
import com.example.service.GpsSignalLossMonitor
import com.example.service.NavigatorHolder
import com.example.service.OverpassEndpointCircuitBreaker
import com.example.service.RadarForegroundService
import com.example.service.RoadControlLearningEngine
import com.example.service.RouteBadgeKind
import com.example.service.TbtStepWatchdog
import com.example.service.TbtWatchdogAction
import com.example.service.UniversalRoadFormatter
import com.example.service.VehicleProfileMonitor
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RoadControlSource
import com.example.state.RoadControlType
import com.example.state.RouteDestination
import com.example.state.TrafficCamera
import com.example.state.TrafficCameraType
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleProfile
import com.example.uniden.BlePacketLogger
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.cos
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite (zero Robolectric) for Phase 11.21.2
 * (Build 112 / `112.11.21.2`), exercising the exact helpers landed across
 * Carbon Slice A (`111.11.21.2a-1`), Carbon Slice B (`111.11.21.2a-2`), and
 * Surgical Post-Audit Slice (`111.11.21.2a-3`).
 */
class Step11212VerificationTest {

    @Before
    fun setUp() {
        OverpassEndpointCircuitBreaker.clearAllForTesting()
        RadarAppState.clearDiagnosticActivityLog()
        RadarAppState.resetTelemetryStats()
    }

    @After
    fun tearDown() {
        OverpassEndpointCircuitBreaker.clearAllForTesting()
        RadarAppState.clearDiagnosticActivityLog()
        RadarAppState.resetTelemetryStats()
    }

    // -------------------------------------------------------------------------
    // Issue #1 (+ P2 US_HIGHWAY Street-First)
    // -------------------------------------------------------------------------

    @Test
    fun issue1_roadFormatterShieldOrder_preservesRouteNumbers_andKeepsCurrentAndSecondaryRoadVisible() {
        // P2: ONLY INTERSTATE is shield-first; US_HIGHWAY, STATE_ROUTE, COUNTY_ROUTE are street-first
        assertTrue(UniversalRoadFormatter.isShieldFirstBadgeKind(RouteBadgeKind.INTERSTATE))
        assertFalse(UniversalRoadFormatter.isShieldFirstBadgeKind(RouteBadgeKind.US_HIGHWAY))
        assertFalse(UniversalRoadFormatter.isShieldFirstBadgeKind(RouteBadgeKind.STATE_ROUTE))
        assertFalse(UniversalRoadFormatter.isShieldFirstBadgeKind(RouteBadgeKind.COUNTY_ROUTE))
        RouteBadgeKind.entries.forEach { kind ->
            assertEquals(
                "Unexpected isShieldFirstBadgeKind for $kind",
                kind == RouteBadgeKind.INTERSTATE,
                UniversalRoadFormatter.isShieldFirstBadgeKind(kind)
            )
        }

        // Street-first formatting for state, county, and US highway paired with named streets
        val ny119 = UniversalRoadFormatter.formatRoad("NY-119 • Westchester Ave", supportsRouteShields = true)
        assertTrue("Expected street-first for NY-119, got '${ny119.plainText}'", ny119.plainText.startsWith("Westchester Ave"))
        assertTrue("Expected NY-119 preserved, got '${ny119.plainText}'", ny119.plainText.contains("119"))
        assertEquals(RouteBadgeKind.STATE_ROUTE, ny119.badges.single().kind)

        val ny119Slash = UniversalRoadFormatter.formatRoad("New York 119 / Westchester Avenue", supportsRouteShields = true)
        assertTrue("Expected street-first for 'New York 119 / Westchester Avenue', got '${ny119Slash.plainText}'", ny119Slash.plainText.startsWith("Westchester Ave"))
        assertTrue("Expected 119 preserved, got '${ny119Slash.plainText}'", ny119Slash.plainText.contains("119"))

        val ch153 = UniversalRoadFormatter.formatRoad("CH-153 • Bryant Ave", supportsRouteShields = true)
        assertTrue("Expected street-first for CH-153, got '${ch153.plainText}'", ch153.plainText.startsWith("Bryant Ave"))
        assertTrue("Expected 153 preserved, got '${ch153.plainText}'", ch153.plainText.contains("153"))
        assertEquals(RouteBadgeKind.COUNTY_ROUTE, ch153.badges.single().kind)

        val us1 = UniversalRoadFormatter.formatRoad("US-1 N • Boston Post Rd", supportsRouteShields = true)
        assertEquals("Boston Post Rd • US-1 N", us1.plainText)
        assertEquals(RouteBadgeKind.US_HIGHWAY, us1.badges.single().kind)

        // Interstates stay shield-first
        val i287 = UniversalRoadFormatter.formatRoad("I-287 E • Cross Westchester Expy", supportsRouteShields = true)
        assertEquals("I-287 E • Cross Westchester Expy", i287.plainText)
        assertEquals(RouteBadgeKind.INTERSTATE, i287.badges.single().kind)

        // AddressDisplayFormatter preserves route numbers on "New York 119", "119 E", and "CH 153"
        val strippedNy119 = AddressDisplayFormatter.stripHouseNumber("New York 119")
        assertTrue("Expected 119 preserved in '$strippedNy119'", strippedNy119.contains("119"))
        val stripped119E = AddressDisplayFormatter.stripHouseNumber("119 E")
        assertTrue("Expected 119 preserved in '$stripped119E'", stripped119E.contains("119"))
        val strippedCh153 = AddressDisplayFormatter.stripHouseNumber("CH 153")
        assertTrue("Expected 153 preserved in '$strippedCh153'", strippedCh153.contains("153"))

        // hasNamedStreetSegment distinguishes shield-only vs named street segments
        assertFalse(UniversalRoadFormatter.hasNamedStreetSegment("NY-119"))
        assertFalse(UniversalRoadFormatter.hasNamedStreetSegment("CH-153"))
        assertTrue(UniversalRoadFormatter.hasNamedStreetSegment("NY-119 • Westchester Ave"))
        assertTrue(UniversalRoadFormatter.hasNamedStreetSegment("Westchester Ave"))

        // Persistent current road display remains non-blank even with shield extraction / overlap
        val currentRoad = TurnManeuverHudView.resolvePersistentCurrentRoadDisplay(
            currentRoadName = "NY-119 • Westchester Ave",
            fallbackRoadName = "Westchester Ave",
            alwaysShowBelowProgressBar = true,
            supportsRouteShields = true
        )
        assertNotNull(currentRoad)
        assertTrue(currentRoad!!.plainText.startsWith("Westchester Ave"))
        assertTrue(currentRoad.plainText.contains("119"))

        // CascadingTurnPreviewEvaluator preserves street + shield in NEXT/THEN
        assertEquals(
            "Westchester Ave",
            CascadingTurnPreviewEvaluator.extractTargetRoadFromInstruction("Turn right onto Westchester Ave")
        )
        val combined = CascadingTurnPreviewEvaluator.resolveCombinedStepRoadText(
            roadName = "NY-119",
            instruction = "Turn right onto Westchester Ave"
        )
        assertEquals("NY-119 • Westchester Ave", combined)
        val secondaryDisplay = CascadingTurnPreviewEvaluator.formatSecondaryTargetDisplay(
            roadName = "NY-119",
            instruction = "Turn right onto Westchester Ave",
            exitNumber = null,
            maneuverDirection = ManeuverDirection.RIGHT,
            supportsRouteShields = true
        )
        assertTrue("Expected Westchester Ave first in NEXT/THEN, got '${secondaryDisplay.plainText}'", secondaryDisplay.plainText.startsWith("Westchester Ave"))
        assertTrue("Expected NY-119 preserved in NEXT/THEN, got '${secondaryDisplay.plainText}'", secondaryDisplay.plainText.contains("NY-119"))
    }

    // -------------------------------------------------------------------------
    // Issue #2 (Indoor R8w GPS:LOST Garage Mode, Defaults & Free Drive Badge)
    // -------------------------------------------------------------------------

    @Test
    fun issue2_indoorR8wGpsLostArmsGarageMode_defaultsAllowProtectedInSavedGarage_holdsRelease_andShowsBadge() {
        val t0 = 50_000L

        // Sustained R8w GPS:LOST requires >= 2_000 ms to arm inside a saved garage zone at <= 15 mph
        assertFalse(
            GpsSignalLossMonitor.isDetectorGpsLostSustainedForGarageArm(
                isDetectorGpsLostRaw = true,
                detectorGpsLostSinceMs = t0,
                nowMs = t0 + 1_500L
            )
        )
        assertTrue(
            GpsSignalLossMonitor.isDetectorGpsLostSustainedForGarageArm(
                isDetectorGpsLostRaw = true,
                detectorGpsLostSinceMs = t0,
                nowMs = t0 + GpsSignalLossMonitor.DETECTOR_GPS_LOST_GARAGE_ARM_MIN_DURATION_MS
            )
        )
        assertTrue(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 12.0,
                isAlreadyLatched = false,
                detectorGpsLostDurationMs = 2_200L
            )
        )
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 12.0,
                isAlreadyLatched = false,
                detectorGpsLostDurationMs = 1_000L
            )
        )
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 18.0,
                isAlreadyLatched = false,
                detectorGpsLostDurationMs = 5_000L
            )
        )

        // Indoor CAR_LOC (10 Hz, acc=10m) and Wi-Fi (±15m, no sky lock) cannot qualify as outdoor solid lock
        assertFalse(
            GpsSignalLossMonitor.canQualifyOutdoorSolidLockTick(
                source = GpsSignalLossMonitor.Companion.SolidLockSource.CAR_LOC,
                rawIsSolid = true,
                isDetectorGpsLostInSavedGarageZone = true
            )
        )
        assertFalse(
            GpsSignalLossMonitor.canQualifyOutdoorSolidLockTick(
                source = GpsSignalLossMonitor.Companion.SolidLockSource.PHONE_GNSS,
                rawIsSolid = true,
                isDetectorGpsLostInSavedGarageZone = true,
                hasRealPhoneSatelliteSkyLock = false
            )
        )

        // 2-second outdoor solid-lock release holds while indoor R8w GPS:LOST persists
        val qualifiedStreak = GpsSignalLossMonitor.updateSolidLockSourceStreak(
            GpsSignalLossMonitor.updateSolidLockSourceStreak(
                GpsSignalLossMonitor.updateSolidLockSourceStreak(
                    GpsSignalLossMonitor.SolidLockSourceStreak(),
                    isSolidNow = true,
                    nowMs = t0
                ),
                isSolidNow = true,
                nowMs = t0 + 1_000L
            ),
            isSolidNow = true,
            nowMs = t0 + 2_000L
        )
        assertFalse(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = qualifiedStreak,
                carLoc = qualifiedStreak,
                detectorGps = GpsSignalLossMonitor.SolidLockSourceStreak(),
                nowMs = t0 + 2_000L,
                isDetectorGpsLostInSavedGarageZone = true
            )
        )
        assertTrue(
            GpsSignalLossMonitor.shouldReleaseGarageMuteOnPerSourceSolidLock(
                phoneGnss = qualifiedStreak,
                carLoc = GpsSignalLossMonitor.SolidLockSourceStreak(),
                detectorGps = GpsSignalLossMonitor.SolidLockSourceStreak(),
                nowMs = t0 + 2_000L,
                isDetectorGpsLostInSavedGarageZone = false
            )
        )

        // Transition guard holds Garage Mute even when CAR_LOC / live phone fix is present
        val heldTransition = RadarForegroundService.resolveEffectiveGpsLossTransitionState(
            nextState = GpsLossMuteState(isGpsLost = true, isMutedForGpsLoss = true, matchedZoneId = "zone_work"),
            isNextGeofenceGarage = true,
            isNextSavedGarage = true,
            retainNextSavedZoneMute = true,
            isSimulationIsolationActive = false,
            hasLivePhoneGnssFix = true,
            movingFalseGarageGuarded = false,
            isDetectorGpsLost = true,
            isDetectorGpsLostInMatchingGarageZone = true,
            hasPerSourceSolidLockRelease = false
        )
        assertTrue(heldTransition.isMutedForGpsLoss)

        // Saved garage defaults mute Ka/Laser/POP; unplanned road GPS loss (matchedZoneId == null) does NOT
        val defaultSettings = RadarHudSettings()
        assertTrue(defaultSettings.garageMuteAllowKa)
        assertTrue(defaultSettings.garageMuteAllowLaser)
        assertTrue(defaultSettings.garageMuteAllowPop)

        val savedGarageState = GpsLossMuteState(isGpsLost = true, isMutedForGpsLoss = true, matchedZoneId = "zone_work", matchedZoneLabel = "Stamford Garage")
        val unplannedLossState = GpsLossMuteState(isGpsLost = true, isMutedForGpsLoss = true, matchedZoneId = null)

        assertTrue(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(savedGarageState, RadarBand.KA, defaultSettings))
        assertTrue(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(savedGarageState, RadarBand.LASER, defaultSettings))
        assertTrue(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(savedGarageState, RadarBand.POP, defaultSettings))
        assertFalse(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedLossState, RadarBand.KA, defaultSettings))
        assertFalse(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedLossState, RadarBand.LASER, defaultSettings))
        assertFalse(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedLossState, RadarBand.POP, defaultSettings))
        assertTrue(GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedLossState, RadarBand.K, defaultSettings))

        // Free Drive Garage Mode badge rendering
        assertEquals("GARAGE MUTE • Stamford", DrivingSessionPanelView.formatConciseGarageMuteBanner("Stamford Garage"))
        val footerText = RadarNavHudBinder.formatGaugeFooterStatus(
            themeShort = "CITY",
            riskScore = 0,
            riskScoreEnabled = false,
            isMapPanned = false,
            isInPanMode = false,
            isAutoZoomPaused = false,
            speedAutoZoomEnabled = false,
            nearestAlertLabel = null,
            nearestAlertDistanceMiles = null,
            gpsLossMuteState = savedGarageState
        )
        assertTrue("Expected GARAGE MUTE badge in footer, got '$footerText'", footerText.contains("GARAGE MUTE"))
    }

    // -------------------------------------------------------------------------
    // Issue #3 (+ P1 150m Saved-Garage Latch & Home Driveway Creep Hold)
    // -------------------------------------------------------------------------

    @Test
    fun issue3_savedGarage150mFootprintLatch_blocksPerimeterEviction_evictsOutdoor_andHoldsHomeDriveway() {
        val garageLat = 41.045000
        val garageLng = -73.541000
        val metersPerDegLat = 111_320.0
        val garageZone = GpsLossZone(
            id = "stamford_garage",
            label = "677 Washington Blvd Garage",
            entryLat = garageLat,
            entryLng = garageLng,
            radiusMeters = 150.0,
            enabled = true
        )
        val workFav = FavoriteDestination(
            id = "fav_work",
            slotType = FavoriteSlotType.WORK,
            label = "Work",
            destination = RouteDestination(
                placeId = "work_place",
                name = "Work",
                address = "677 Washington Blvd, Stamford, CT 06901",
                lat = garageLat,
                lng = garageLng
            )
        )

        // Position 100 m north of pin (inside 150 m zone, outside 60 m favorite pin radius)
        val inside100mLat = garageLat + (100.0 / metersPerDegLat)
        val insideFootprint = RadarForegroundService.isPointInActiveSavedGarageFootprint(
            lat = inside100mLat,
            lng = garageLng,
            speedMph = 12.0,
            savedGarageZones = listOf(garageZone),
            isGarageMuteActive = true,
            hasExistingLock = true
        )
        assertTrue(insideFootprint)

        val favResolution = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = inside100mLat,
            lng = garageLng,
            candidateStreet = "117 S State St",
            speedMph = 12.0,
            favorites = listOf(workFav),
            nowMs = 10_000L,
            previousState = RadarForegroundService.Companion.FavoriteStreetLockState(
                lockedFavoriteId = workFav.id,
                lockedStreet = "677 Washington Blvd"
            ),
            isGarageMuteActive = true,
            savedGarageZones = listOf(garageZone)
        )
        assertTrue("Expected locked inside 150m garage at 100m / 12 mph", favResolution.isLocked)
        assertEquals("677 Washington Blvd", favResolution.resolvedStreet)

        // Eviction guard refuses eviction on perimeter candidates inside 150m garage at <= 15 mph
        assertFalse(
            RadarForegroundService.shouldEvictLatchedGarageOrFavoriteStreet(
                previousLockedStreet = "677 Washington Blvd",
                favResolutionIsLocked = favResolution.isLocked,
                speedMph = 12.0,
                distanceFromAnchorMeters = 100.0,
                candidateStreet = "117 S State St",
                isInSavedGarageFootprintAtGarageSpeed = true,
                isGarageMuteActive = true
            )
        )
        assertFalse(
            RadarForegroundService.shouldEvictLatchedGarageOrFavoriteStreet(
                previousLockedStreet = "677 Washington Blvd",
                favResolutionIsLocked = false,
                speedMph = 14.0,
                distanceFromAnchorMeters = 115.0,
                candidateStreet = "707 Washington Blvd",
                isInSavedGarageFootprintAtGarageSpeed = true,
                isGarageMuteActive = false
            )
        )

        // Outdoor departure (> 15-17 mph outside zone) cleanly evicts the latched street
        val outside220mLat = garageLat + (220.0 / metersPerDegLat)
        assertFalse(
            RadarForegroundService.isPointInActiveSavedGarageFootprint(
                lat = outside220mLat,
                lng = garageLng,
                speedMph = 19.0,
                savedGarageZones = listOf(garageZone),
                isGarageMuteActive = false,
                hasExistingLock = true
            )
        )
        assertTrue(
            RadarForegroundService.shouldEvictLatchedGarageOrFavoriteStreet(
                previousLockedStreet = "677 Washington Blvd",
                favResolutionIsLocked = false,
                speedMph = 19.0,
                distanceFromAnchorMeters = 220.0,
                candidateStreet = "Tresser Blvd",
                isInSavedGarageFootprintAtGarageSpeed = false,
                isGarageMuteActive = false
            )
        )

        // Home driveway <= 5 mph pin-hold blocks early Prospect St snap
        assertTrue(
            RadarForegroundService.shouldHoldColdStartPinDuringDrivewayCreep(
                speedMph = 2.5,
                distanceFromPinMeters = 20.0,
                isNoGpsGarageExitDr = false
            )
        )
        assertFalse(
            RadarForegroundService.shouldHoldColdStartPinDuringDrivewayCreep(
                speedMph = 6.5,
                distanceFromPinMeters = 20.0,
                isNoGpsGarageExitDr = false
            )
        )
    }

    // -------------------------------------------------------------------------
    // Issues #4 & #5 (Overpass Policy/Circuit-Breaker, 20 mph Stop-Sign Gate, RLC Filter)
    // -------------------------------------------------------------------------

    @Test
    fun issues4And5_overpassPolicy_stopSign20MphGate_andRenderedOnlyRlcTrafficLightSuppression() {
        // Non-spoofed RadarHUD User-Agent & relaxed Accept header
        val ua = OverpassEndpointCircuitBreaker.buildUserAgent("112.11.21.2")
        assertTrue("Expected RadarHUD UA, got '$ua'", ua.startsWith("RadarHUD/112.11.21.2"))
        assertFalse(ua.contains("Mozilla", ignoreCase = true))
        assertEquals("application/json, */*;q=0.8", OverpassEndpointCircuitBreaker.OVERPASS_ACCEPT_HEADER)

        // Sequential 429 and 406 cooldowns + expiry + manual 406 reset
        val url429 = "https://overpass-api.de/api/interpreter"
        val url406 = "https://overpass.kumi.systems/api/interpreter"
        val nowMs = 1_000_000L
        val backoff429 = OverpassEndpointCircuitBreaker.recordHttp429(url429, "45", nowMs)
        assertEquals(45_000L, backoff429)
        assertEquals(429, OverpassEndpointCircuitBreaker.activeCooldownStatusCode(url429, nowMs + 10_000L))
        assertNull(OverpassEndpointCircuitBreaker.activeCooldownStatusCode(url429, nowMs + 46_000L))

        OverpassEndpointCircuitBreaker.recordHttp406(url406, nowMs)
        assertEquals(406, OverpassEndpointCircuitBreaker.activeCooldownStatusCode(url406, nowMs + 60_000L))
        OverpassEndpointCircuitBreaker.clearClientRejectionCooldownsForManualRetry()
        assertNull(OverpassEndpointCircuitBreaker.activeCooldownStatusCode(url406, nowMs + 60_000L))

        // Non-JSON diagnostic snippet
        val diag = OverpassEndpointCircuitBreaker.formatNonJsonPayloadDiagnostic(
            httpStatusCode = 200,
            contentType = "text/html",
            rawBody = "<html><body>Rate limit exceeded</body></html>"
        )
        assertTrue(diag.contains("HTTP 200"))
        assertTrue(diag.contains("text/html"))
        assertTrue(diag.contains("Rate limit exceeded"))

        // Stop-sign rolling-pass auto-ignore requires >= 20.0 mph
        assertEquals(20.0, RoadControlLearningEngine.AUTO_IGNORE_MIN_SPEED_MPH, 1e-6)
        val route = listOf(LatLngPoint(41.0000, -73.5000), LatLngPoint(41.0100, -73.5000))
        val stopNode = ExternalRoadControlNode(
            id = "osm_stop_20mph",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 41.0020,
            longitude = -73.5000,
            roadName = "Main St"
        )
        val belowThreshold = RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries = emptyList(),
            externalNodes = listOf(stopNode),
            localOverrides = emptyList(),
            carPt = LatLngPoint(41.0020, -73.5000),
            carHeadingDeg = 0.0,
            speedMph = 19.5,
            routePoints = route,
            nowMs = nowMs
        )
        assertFalse(belowThreshold.changed)
        val atThreshold = RoadControlLearningEngine.recordStopSignPassAndEvaluateAutoIgnore(
            existingEntries = emptyList(),
            externalNodes = listOf(stopNode),
            localOverrides = emptyList(),
            carPt = LatLngPoint(41.0020, -73.5000),
            carHeadingDeg = 0.0,
            speedMph = 20.5,
            routePoints = route,
            nowMs = nowMs
        )
        assertTrue(atThreshold.changed)
        assertEquals(1, atThreshold.updatedEntries.size)

        // CarMapOverlayRenderer suppresses TRAFFIC_LIGHT ONLY for rendered RLC / COMBINED
        val tl = UpcomingRoadControl(
            id = "tl_1",
            controlType = RoadControlType.TRAFFIC_LIGHT,
            latitude = 41.0020,
            longitude = -73.5000,
            distanceMeters = 100,
            roadName = "Main St",
            source = RoadControlSource.OSM
        )
        val rlc = TrafficCamera(id = "rlc_1", type = TrafficCameraType.RED_LIGHT_CAMERA, lat = 41.0021, lng = -73.5000)
        val combined = TrafficCamera(id = "comb_1", type = TrafficCameraType.COMBINED, lat = 41.0021, lng = -73.5000)
        val speedOnly = TrafficCamera(id = "spd_1", type = TrafficCameraType.SPEED_CAMERA, lat = 41.0021, lng = -73.5000)
        assertTrue(CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(tl, listOf(rlc), redLightCamEnabled = true))
        assertTrue(CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(tl, listOf(combined), redLightCamEnabled = true))
        assertFalse(CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(tl, listOf(speedOnly), redLightCamEnabled = true))
        assertFalse(CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(tl, emptyList(), redLightCamEnabled = true))
        assertFalse(CarMapOverlayRenderer.shouldSuppressTrafficLightForColocatedRlc(tl, listOf(rlc), redLightCamEnabled = false))
    }

    // -------------------------------------------------------------------------
    // Issue #6 (+ P1 Pre-Vertex Approach Bearing & Directional Turn Gate)
    // -------------------------------------------------------------------------

    @Test
    fun issue6_preVertexApproachBearing_andDirectionalTurnHeadingGate_holdUntilRotatedOr95Ft() {
        val baseLat = 41.0500
        val baseLng = -73.5400
        val metersPerDegLat = 111_320.0
        val metersPerDegLng = metersPerDegLat * cos(Math.toRadians(baseLat))

        // L-shaped 90° right turn: heading North (0°) for 60m into corner, then East (90°) for 60m
        val pStart = LatLngPoint(baseLat, baseLng)
        val pPre = LatLngPoint(baseLat + 30.0 / metersPerDegLat, baseLng)
        val pCorner = LatLngPoint(baseLat + 60.0 / metersPerDegLat, baseLng)
        val pExitMid = LatLngPoint(pCorner.lat, pCorner.lng + 30.0 / metersPerDegLng)
        val pExitEnd = LatLngPoint(pCorner.lat, pCorner.lng + 60.0 / metersPerDegLng)
        val routePoints = listOf(pStart, pPre, pCorner, pExitMid, pExitEnd)

        val approachBearing = NavigatorHolder.resolveIncomingApproachLegBearingDeg(
            routePoints = routePoints,
            maneuverPoint = pCorner,
            matchedHintIndex = 3, // snapped onto outgoing leg should NOT collapse approach bearing
            lookbackMeters = 25.0
        )
        assertNotNull(approachBearing)
        assertTrue("Expected ~0° north approach bearing, got $approachBearing", approachBearing!! < 5.0 || approachBearing > 355.0)
        val turnAngle = abs(90.0 - approachBearing)
        assertTrue("Expected turn angle >= 35°, got $turnAngle", turnAngle >= 35.0)

        // Directional turn heading gate active for 90° RIGHT turn
        assertTrue(
            NavigatorHolder.requiresDirectionalTurnHeadingGate(
                maneuverDirection = ManeuverDirection.RIGHT,
                approachLegBearingDeg = approachBearing,
                nextLegBearingDeg = 90.0
            )
        )

        // NavigatorHolder holds unaligned turn at +17m past anchor (~56 ft), then advances when aligned or >= 30m (~98 ft)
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

        // TbtStepWatchdog holds 90° turn at 19-20 ft min / +55-58 ft receding without heading rotation
        val watchdog = TbtStepWatchdog()
        assertEquals(
            TbtWatchdogAction.None,
            watchdog.evaluateStep(
                stepIndex = 0,
                totalSteps = 4,
                distanceToManeuverMeters = 6.0, // ~20 ft min
                distanceToNextManeuverMeters = 200.0,
                speedMph = 18.0,
                vehicleBearingDeg = 4.0,
                nextLegBearingDeg = 90.0,
                currentLegBearingDeg = 0.0,
                nowMs = 1_000L,
                projectedProgressMeters = 54.0,
                stepCumulativeOffsetMeters = 60.0,
                maneuverDirection = ManeuverDirection.RIGHT
            )
        )
        assertEquals(
            TbtWatchdogAction.None,
            watchdog.evaluateStep(
                stepIndex = 0,
                totalSteps = 4,
                distanceToManeuverMeters = 23.5, // +17.5m (~57 ft receding)
                distanceToNextManeuverMeters = 185.0,
                speedMph = 18.0,
                vehicleBearingDeg = 4.0,
                nextLegBearingDeg = 90.0,
                currentLegBearingDeg = 0.0,
                nowMs = 2_000L,
                projectedProgressMeters = 77.5,
                stepCumulativeOffsetMeters = 60.0,
                maneuverDirection = ManeuverDirection.RIGHT
            )
        )
        // Once heading rotates onto nextLegBearingDeg (88°), watchdog advances cleanly
        val alignedAction = watchdog.evaluateStep(
            stepIndex = 0,
            totalSteps = 4,
            distanceToManeuverMeters = 24.0,
            distanceToNextManeuverMeters = 180.0,
            speedMph = 18.0,
            vehicleBearingDeg = 88.0,
            nextLegBearingDeg = 90.0,
            currentLegBearingDeg = 0.0,
            nowMs = 3_000L,
            projectedProgressMeters = 80.0,
            stepCumulativeOffsetMeters = 60.0,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        assertTrue("Expected ForceAdvanceNextStep on heading alignment, got $alignedAction", alignedAction is TbtWatchdogAction.ForceAdvanceNextStep)

        // Or without rotation, sustained >= ~95 ft receding progression with 2+ shrinking ticks advances
        val unalignedWatchdog = TbtStepWatchdog()
        unalignedWatchdog.evaluateStep(
            stepIndex = 0,
            totalSteps = 4,
            distanceToManeuverMeters = 6.0,
            distanceToNextManeuverMeters = 220.0,
            speedMph = 22.0,
            vehicleBearingDeg = 45.0,
            nextLegBearingDeg = 90.0,
            currentLegBearingDeg = 0.0,
            nowMs = 1_000L,
            projectedProgressMeters = 54.0,
            stepCumulativeOffsetMeters = 60.0,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        unalignedWatchdog.evaluateStep(
            stepIndex = 0,
            totalSteps = 4,
            distanceToManeuverMeters = 36.0, // +30 m (~98 ft receding)
            distanceToNextManeuverMeters = 190.0,
            speedMph = 22.0,
            vehicleBearingDeg = 45.0,
            nextLegBearingDeg = 90.0,
            currentLegBearingDeg = 0.0,
            nowMs = 2_000L,
            projectedProgressMeters = 91.0,
            stepCumulativeOffsetMeters = 60.0,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        val sustainedAction = unalignedWatchdog.evaluateStep(
            stepIndex = 0,
            totalSteps = 4,
            distanceToManeuverMeters = 38.0,
            distanceToNextManeuverMeters = 185.0,
            speedMph = 22.0,
            vehicleBearingDeg = 45.0,
            nextLegBearingDeg = 90.0,
            currentLegBearingDeg = 0.0,
            nowMs = 3_000L,
            projectedProgressMeters = 93.0,
            stepCumulativeOffsetMeters = 60.0,
            maneuverDirection = ManeuverDirection.RIGHT
        )
        assertTrue("Expected ForceAdvanceNextStep after >=95ft sustained progression, got $sustainedAction", sustainedAction is TbtWatchdogAction.ForceAdvanceNextStep)
    }

    // -------------------------------------------------------------------------
    // Issues #7, #8, #9 (+ P2 Async Snoop Flush)
    // -------------------------------------------------------------------------

    @Test
    fun issues7To9_diagnosticBundleCurrentSessionLog_1500Ring_snoopDefaults_idempotency_andBleDisconnectRetention() {
        // 15005991 heartbeat compaction
        val rawSessionLines = listOf(
            "[2026-12-23 12:00:00.000] RX 15005991 | AABBCC | POI",
            "[2026-12-23 12:00:05.000] RX 15005991 | AABBCC | POI",
            "[2026-12-23 12:00:10.000] RX 6EB675AB | 312C312C4B41 | KA",
            "[2026-12-23 12:00:15.000] RX 15005991 | AABBCC | POI",
            "[2026-12-23 12:01:10.000] RX 15005991 | AABBCC | POI"
        )
        val (compacted, suppressed) = BlePacketLogger.compactSessionPoiHeartbeats(rawSessionLines)
        assertEquals(2, suppressed)
        assertTrue(compacted.any { it.contains("6EB675AB") })
        assertTrue(compacted.any { it.contains("identical 15005991 heartbeats suppressed") })

        // DiagnosticBundleExporter writes ble_current_session.log alongside ble_packet_rolling.log
        val zipOut = ByteArrayOutputStream()
        val summary = DiagnosticBundleExporter.writeBundleZip(
            output = zipOut,
            mode = DiagnosticExportMode.SANITIZED,
            manifestJson = "",
            systemSnapshotText = "sys",
            settingsSnapshotJson = "{}",
            appActivityLogText = "log",
            bleLogText = "rolling ble",
            bleCurrentSessionLogText = compacted.joinToString("\n"),
            osmCameraSyncLogText = "osm",
            crashRingReportText = "crash",
            nowMs = 1_766_435_486_000L,
            versionName = "112.11.21.2",
            versionCode = 112
        )
        assertEquals(9, summary.entryCount)
        val entries = unzipEntries(zipOut.toByteArray())
        assertTrue(entries.containsKey(DiagnosticBundleExporter.ENTRY_BLE_PACKET_LOG))
        assertTrue(entries.containsKey(DiagnosticBundleExporter.ENTRY_BLE_CURRENT_SESSION_LOG))
        assertTrue(entries.getValue(DiagnosticBundleExporter.ENTRY_BLE_CURRENT_SESSION_LOG).contains("6EB675AB"))

        // Activity log ring holds 1,500 entries and preserves newest milestone tags
        assertEquals(1500, RadarAppState.DIAGNOSTIC_ACTIVITY_RING_MAX_ENTRIES)
        repeat(1505) { idx ->
            val tag = when (idx) {
                1502 -> "R8 ALERT"
                1503 -> "R8 GPS"
                1504 -> "GARAGE MUTE"
                else -> "TEST"
            }
            RadarAppState.appendLog(tag, "entry $idx")
        }
        val ring = RadarAppState.snapshotDiagnosticActivityLog()
        assertEquals(1500, ring.size)
        assertEquals("entry 5", ring.first().message)
        assertTrue(ring.any { it.tag == "R8 ALERT" })
        assertTrue(ring.any { it.tag == "R8 GPS" })
        assertTrue(ring.any { it.tag == "GARAGE MUTE" })

        // CarHardwareSnoopLogger defaults ON when Diagnostics unlocked, honors explicit OFF, and setEnabled(false) flushes async
        assertTrue(CarHardwareSnoopLogger.resolveEffectiveSnoopEnabled(explicitUserChoice = null, diagnosticsUnlocked = true))
        assertFalse(CarHardwareSnoopLogger.resolveEffectiveSnoopEnabled(explicitUserChoice = null, diagnosticsUnlocked = false))
        assertFalse(CarHardwareSnoopLogger.resolveEffectiveSnoopEnabled(explicitUserChoice = false, diagnosticsUnlocked = true))
        CarHardwareSnoopLogger.setEnabled(false)
        assertFalse(CarHardwareSnoopLogger.isEnabled())

        // Profile/theme log idempotency
        val profile = VehicleProfile.presetMachE()
        assertFalse(
            VehicleProfileMonitor.hasMeaningfulProfileActivationChange(
                previous = profile.copy(lastConnectedAtMs = 1_000L),
                resolved = profile.copy(lastConnectedAtMs = 2_000L)
            )
        )
        assertTrue(
            VehicleProfileMonitor.hasMeaningfulProfileActivationChange(
                previous = profile,
                resolved = profile.copy(displayName = "Track Car")
            )
        )
        assertFalse(RadarNavSurfaceController.shouldLogMapThemeTransition("DARK (indoor)", "DARK (indoor)"))
        assertTrue(RadarNavSurfaceController.shouldLogMapThemeTransition("DARK (indoor)", "DAY (outdoor)"))

        // lastSessionAlertsParsed & lastSessionPacketsReceived survive clean BLE disconnect
        repeat(420) { idx ->
            RadarAppState.recordTelemetryPacket(isAlert = idx < 7)
        }
        RadarAppState.updateTelemetryRssi(-68)
        RadarAppState.preserveLastSessionAndResetLiveTelemetryStats()
        val afterDisconnect = RadarAppState.telemetryStats.value
        assertEquals(0L, afterDisconnect.packetsReceived)
        assertEquals(0L, afterDisconnect.alertsParsed)
        assertNull(afterDisconnect.rssiDbm)
        assertEquals(7L, afterDisconnect.lastSessionAlertsParsed)
        assertEquals(420L, afterDisconnect.lastSessionPacketsReceived)
    }

    private fun unzipEntries(zipBytes: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result[entry.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }
}
