package com.example

import androidx.compose.ui.unit.em
import com.example.auto.CarMapOverlayRenderer
import com.example.auto.RadarNavHudBinder
import com.example.auto.RadarNavSurfaceController
import com.example.phone.DEFAULT_TELEMETRY_EXPORT_SCOPE
import com.example.phone.DiagnosticsRollupSeverity
import com.example.phone.formatSavedTripCompactTimestamp
import com.example.phone.formatSavedTripDetailTimestamp
import com.example.phone.parseCoordinatePairInput
import com.example.phone.resolveLinearAccelDiagnosticsDisplay
import com.example.service.GpsSignalLossMonitor
import com.example.service.NavigatorHolder
import com.example.service.RadarForegroundService
import com.example.service.TelemetryExportScope
import com.example.service.TelemetryGaugeTracker
import com.example.service.TelemetryLogExporter
import com.example.service.TelemetryLogSample
import com.example.service.TelemetryTripPeakMetadata
import com.example.service.TunnelDeadReckoningEngine
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.HomeGarageParkingOrientation
import com.example.state.LatLngPoint
import com.example.service.LinearAccelHealthState
import com.example.state.ParkedVehiclePin
import com.example.state.RouteDestination
import com.example.state.TelemetryGaugeBucket
import com.example.state.TelemetryGaugeState
import com.example.state.TelemetrySlotMode
import com.example.state.TelemetryTripMode
import com.example.state.TimeDisplayFormatter
import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

class Step11194VerificationTest {

    @Test
    fun zeroAccuracyCarLocAndWatchdogRetainGeofenceGarageMute() {
        assertEquals(12f, TunnelDeadReckoningEngine.normalizeCarLocAccuracyMeters(false, null), 0f)
        assertEquals(12f, TunnelDeadReckoningEngine.normalizeCarLocAccuracyMeters(true, 0f), 0f)
        assertEquals(12f, RadarForegroundService.normalizeCarLocAccuracyMeters(true, -1f), 0f)
        assertEquals(8.5f, RadarForegroundService.normalizeCarLocAccuracyMeters(true, 8.5f), 0f)
        assertTrue(
            RadarForegroundService.shouldSuppressPhoneGnssForActiveCarLoc(
                lastHealthyCarLocAtMs = 10_000L,
                nowMs = 11_000L,
                carLocAccuracyMeters = 0f,
                carLocHasAccuracy = true
            )
        )

        val homeZone = GpsLossZone(
            id = "fav_garage_home",
            label = "Home Garage Mute",
            entryLat = 41.0500,
            entryLng = -73.8500,
            radiusMeters = GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS,
            enabled = true
        )
        val zones = listOf(homeZone)
        val monitor = GpsSignalLossMonitor()
        val normalizedCarAcc = RadarForegroundService.normalizeCarLocAccuracyMeters(true, 0f)

        // Crisp normalized CAR_LOC outdoor fix inside saved zone stays unmuted under GPS-loss-only Garage Mode
        val (crispEntered, crispTriggered) = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = normalizedCarAcc,
            roadName = "Vermont Ave",
            savedZones = zones,
            nowMs = 10_000L,
            speedMph = 10.0,
            carHardwareSpeedMph = 10.0
        )
        assertFalse(crispEntered.isMutedForGpsLoss)
        assertFalse(crispEntered.isGpsLost)
        assertNull(crispEntered.matchedZoneId)
        assertNull(crispTriggered)

        // Degraded indoor GPS (> 85 m) at low speed activates Saved Garage Mute
        val degradedAcc = GpsSignalLossMonitor.DEGRADED_ACCURACY_METERS + 35f
        val (entered, triggered) = monitor.onCoordinatesUpdate(
            lat = 41.0502,
            lng = -73.8500,
            accuracyMeters = degradedAcc,
            roadName = "Vermont Ave",
            savedZones = zones,
            nowMs = 10_500L,
            speedMph = 3.0,
            carHardwareSpeedMph = 3.0
        )
        assertTrue(entered.isMutedForGpsLoss)
        assertTrue(entered.isGpsLost)
        assertEquals("fav_garage_home", entered.matchedZoneId)
        assertEquals("fav_garage_home", triggered?.id)

        // Hysteresis retains active Garage Mute between 15.0 and 17.0 mph and across watchdog ticks
        val (hysteresisState, _) = monitor.onCoordinatesUpdate(
            lat = 41.0503,
            lng = -73.8500,
            accuracyMeters = degradedAcc,
            roadName = "Vermont Ave",
            savedZones = zones,
            nowMs = 12_000L,
            speedMph = 16.0,
            carHardwareSpeedMph = 16.0
        )
        assertTrue(hysteresisState.isMutedForGpsLoss)
        assertEquals("fav_garage_home", hysteresisState.matchedZoneId)

        val (watchdogRetained, _) = monitor.onWatchdogTick(
            savedZones = zones,
            nowMs = 20_000L,
            carHardwareSpeedMph = 16.5
        )
        assertTrue(watchdogRetained.isMutedForGpsLoss)
        assertTrue(watchdogRetained.isGpsLost)

        assertTrue(
            GpsSignalLossMonitor.shouldRetainGeofenceGarageMute(
                state = GpsLossMuteState(
                    isGpsLost = true,
                    isMutedForGpsLoss = true,
                    matchedZoneId = "fav_garage_home"
                ),
                lat = 41.0503,
                lng = -73.8500,
                speedMph = 16.5,
                savedZones = zones
            )
        )

        // Exceeding 17.0 mph exit ceiling holds during < 2,500 ms spike, then releases cleanly
        assertEquals(17.0, GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH, 0.0)
        assertEquals(2_500L, GpsSignalLossMonitor.GARAGE_UNMUTE_SPIKE_DELAY_MS)
        val (watchdogSpikeHeld, _) = monitor.onWatchdogTick(
            savedZones = zones,
            nowMs = 22_000L,
            carHardwareSpeedMph = 18.0
        )
        assertTrue(watchdogSpikeHeld.isMutedForGpsLoss)
        monitor.onWatchdogTick(
            savedZones = zones,
            nowMs = 23_500L,
            carHardwareSpeedMph = 18.5
        )
        val (watchdogExited, _) = monitor.onWatchdogTick(
            savedZones = zones,
            nowMs = 24_600L,
            carHardwareSpeedMph = 19.0
        )
        assertFalse(watchdogExited.isMutedForGpsLoss)
        assertNull(watchdogExited.matchedZoneId)
    }

    @Test
    fun garageMuteBleTxCooldownBlocksRapidRepeatSpam() {
        assertEquals(8_000L, RadarForegroundService.GARAGE_MUTE_BLE_TX_COOLDOWN_MS)
        assertTrue(
            RadarForegroundService.shouldEmitGarageMuteBleTx(
                lastTxMs = 0L,
                lastZoneId = null,
                nextZoneId = "fav_garage_home",
                nowMs = 1_000L
            )
        )
        assertFalse(
            RadarForegroundService.shouldEmitGarageMuteBleTx(
                lastTxMs = 1_000L,
                lastZoneId = "fav_garage_home",
                nextZoneId = "fav_garage_home",
                nowMs = 5_000L
            )
        )
        assertFalse(
            RadarForegroundService.shouldEmitGarageMuteBleTx(
                lastTxMs = 1_000L,
                lastZoneId = "fav_garage_home",
                nextZoneId = "fav_garage_home",
                nowMs = 8_999L
            )
        )
        assertTrue(
            RadarForegroundService.shouldEmitGarageMuteBleTx(
                lastTxMs = 1_000L,
                lastZoneId = "fav_garage_home",
                nextZoneId = "fav_garage_home",
                nowMs = 9_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldEmitGarageMuteBleTx(
                lastTxMs = 1_000L,
                lastZoneId = "fav_garage_home",
                nextZoneId = "fav_garage_work",
                nowMs = 2_000L
            )
        )
    }

    @Test
    fun garageExitReleasesPinHoldAutoResumesCameraAndClearsStaleStreetLock() {
        val t0 = 100_000L
        val pin = ParkedVehiclePin(
            vehicleId = "veh_1",
            lat = 41.0500,
            lon = -73.8500,
            entryBearingDeg = 90f,
            savedAtMs = t0 - 1_000L,
            isAtHomeGarage = true
        )
        val engine = TunnelDeadReckoningEngine()
        val coldStart = engine.enterColdStartParkedPinPure(pin, HomeGarageParkingOrientation.NOSE_IN_FORWARD, t0)!!
        assertTrue(coldStart.isColdStartActive)
        assertEquals(TunnelDeadReckoningEngine.ColdStartParkedPinBranch.PIN_HOLD, coldStart.branch)

        // Zero-accuracy CAR_LOC at low speed inside pin stays in PIN_HOLD without failing accuracy gate
        val stillParked = engine.evaluateColdStartSolidLockPure(
            lat = 41.05005,
            lng = -73.8500,
            accuracyMeters = 0f,
            speedMps = 1.0,
            bearingDeg = 90.0,
            nowMs = t0 + 1_000L,
            isCarHardwareLoc = true
        )
        assertTrue(stillParked.isColdStartActive)
        assertFalse(stillParked.solidLockPassed)

        // Unconditional PIN_HOLD escape > 60.0 m or > 8.0 mph
        assertTrue(
            TunnelDeadReckoningEngine.shouldForceExitColdStartParkedPin(
                pinLat = 41.0500,
                pinLng = -73.8500,
                fixLat = 41.0507, // ~78 m north
                fixLng = -73.8500,
                effectiveSpeedMph = 4.0,
                accuracyMeters = 12f
            )
        )
        assertFalse(
            TunnelDeadReckoningEngine.shouldForceExitColdStartParkedPin(
                pinLat = 41.0500,
                pinLng = -73.8500,
                fixLat = 41.0501,
                fixLng = -73.8500,
                effectiveSpeedMph = 6.0,
                accuracyMeters = 12f
            )
        )
        val escaped = engine.evaluateColdStartSolidLockPure(
            lat = 41.0501,
            lng = -73.8500,
            accuracyMeters = 0f,
            speedMps = 4.5, // ~10.1 mph > 8.0 mph
            bearingDeg = 90.0,
            nowMs = t0 + 2_000L,
            isCarHardwareLoc = true
        )
        assertFalse(escaped.isColdStartActive)
        assertTrue(escaped.solidLockPassed)
        assertFalse(escaped.suppressedFix)

        // AA follow-camera auto-resumes on garage exit / first live moving pose, never mid-drive pan
        assertTrue(
            RadarNavSurfaceController.shouldAutoResumeFollowCameraOnGarageExit(
                wasInPinHoldOrGarageMute = true,
                isNowInPinHoldOrGarageMute = false,
                hasReceivedLiveMovingPose = true,
                isDeadReckonedFix = false,
                effectiveSpeedMph = 12.0,
                isRouteOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldAutoResumeFollowCameraOnGarageExit(
                wasInPinHoldOrGarageMute = false,
                isNowInPinHoldOrGarageMute = false,
                hasReceivedLiveMovingPose = false,
                isDeadReckonedFix = false,
                effectiveSpeedMph = 9.0,
                isRouteOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )
        assertFalse(
            RadarNavSurfaceController.shouldAutoResumeFollowCameraOnGarageExit(
                wasInPinHoldOrGarageMute = false,
                isNowInPinHoldOrGarageMute = false,
                hasReceivedLiveMovingPose = true,
                isDeadReckonedFix = false,
                effectiveSpeedMph = 35.0,
                isRouteOverviewMode = false,
                hasCompletedTripSummary = false
            )
        )

        // Stale street lock clears on departure (> 60 m or > 8 mph onto different cross-street)
        assertTrue(
            RadarForegroundService.shouldClearStaleGarageStreetLock(
                previousLockedStreet = "18 Vermont Ave",
                nextIsLocked = true,
                speedMph = 6.0,
                distanceFromAnchorMeters = 65.0,
                candidateStreet = "18 Vermont Ave"
            )
        )
        assertTrue(
            RadarForegroundService.shouldClearStaleGarageStreetLock(
                previousLockedStreet = "18 Vermont Ave",
                nextIsLocked = true,
                speedMph = 10.0,
                distanceFromAnchorMeters = 25.0,
                candidateStreet = "Orchard St"
            )
        )
        assertFalse(
            RadarForegroundService.shouldClearStaleGarageStreetLock(
                previousLockedStreet = "18 Vermont Ave",
                nextIsLocked = true,
                speedMph = 5.0,
                distanceFromAnchorMeters = 20.0,
                candidateStreet = "Orchard St"
            )
        )
    }

    @Test
    fun favoriteStreetLockReengagesAtLowSpeedAndFallsBackToGarageZone() {
        val homeFavorite = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination(
                placeId = "home_place",
                name = "Home",
                address = "New York • 18 Vermont Avenue, White Plains, NY",
                lat = 41.0500,
                lng = -73.8500
            )
        )
        val favorites = listOf(homeFavorite)

        val locked = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0501,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 4.0,
            favorites = favorites,
            nowMs = 1_000L
        )
        assertTrue(locked.isLocked)

        val dwellStart = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0501,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 12.0,
            favorites = favorites,
            nowMs = 2_000L,
            previousState = locked.nextState,
            bearingDeg = 90.0
        )
        val released = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0501,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 14.0,
            favorites = favorites,
            nowMs = 4_600L,
            previousState = dwellStart.nextState,
            bearingDeg = 92.0
        )
        assertFalse(released.isLocked)
        assertEquals("fav_home", released.nextState.releasedFavoriteId)

        // Remains released while driving > 8.0 mph on cross-street, then re-engages <= 8.0 mph
        val stillMovingFast = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0501,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 11.0,
            favorites = favorites,
            nowMs = 5_000L,
            previousState = released.nextState
        )
        assertFalse(stillMovingFast.isLocked)

        val reengagedOnArrival = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0501,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 6.0,
            favorites = favorites,
            nowMs = 6_000L,
            previousState = stillMovingFast.nextState
        )
        assertTrue(reengagedOnArrival.isLocked)
        assertEquals("18 Vermont Ave", reengagedOnArrival.resolvedStreet)
        assertNull(reengagedOnArrival.nextState.releasedFavoriteId)

        // Active Garage Mute Zone fallback when no Favorite is within 60 m
        assertEquals(
            "42 Maplewood Ave",
            RadarForegroundService.extractFormattedGarageZoneStreet("New York • 42 Maplewood Avenue Garage / Dead Zone")
        )
        assertNull(RadarForegroundService.extractFormattedGarageZoneStreet("Parking Garage Dead Zone"))

        val garageFallback = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0600,
            lng = -73.8600,
            candidateStreet = "Side Alley",
            speedMph = 6.0,
            favorites = favorites,
            nowMs = 7_000L,
            activeGarageMuteZoneLabel = "42 Maplewood Avenue Garage / Dead Zone",
            isGarageMuteActive = true
        )
        assertTrue(garageFallback.isLocked)
        assertEquals("42 Maplewood Ave", garageFallback.resolvedStreet)

        val garageFallbackReleased = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0600,
            lng = -73.8600,
            candidateStreet = "Oak St",
            speedMph = 10.0,
            favorites = favorites,
            nowMs = 8_000L,
            previousState = garageFallback.nextState,
            activeGarageMuteZoneLabel = "42 Maplewood Avenue Garage / Dead Zone",
            isGarageMuteActive = true
        )
        assertFalse(garageFallbackReleased.isLocked)
        assertEquals("Oak St", garageFallbackReleased.resolvedStreet)
    }

    @Test
    fun entrancePinOriginSnapAtLowSpeedVsNoOpWhileDriving() {
        val homeWithEntrance = FavoriteDestination(
            id = "fav_home",
            slotType = FavoriteSlotType.HOME,
            label = "Home",
            destination = RouteDestination("home", "Home", "18 Vermont Ave", 41.0500, -73.8500),
            entranceLat = 41.0506,
            entranceLon = -73.8495
        )
        val favorites = listOf(homeWithEntrance)
        val parkedOrigin = LatLngPoint(41.0501, -73.8500)

        // Low speed (<= 12 mph) inside 120 m snaps to Entrance Pin
        val snappedLowSpeed = NavigatorHolder.resolveOriginWithFavoriteEntrancePin(
            rawOrigin = parkedOrigin,
            speedMph = 4.0,
            isGarageMuteActive = false,
            favorites = favorites
        )
        assertEquals(41.0506, snappedLowSpeed.lat, 1e-6)
        assertEquals(-73.8495, snappedLowSpeed.lng, 1e-6)

        // Active Garage Mute snaps at <= 12.0 mph, while > 12.0 mph (AUD-02 ceiling) stays strictly live GNSS
        val snappedGarageMuteAtCeiling = NavigatorHolder.resolveOriginWithFavoriteEntrancePin(
            rawOrigin = parkedOrigin,
            speedMph = 12.0,
            isGarageMuteActive = true,
            favorites = favorites
        )
        assertEquals(41.0506, snappedGarageMuteAtCeiling.lat, 1e-6)
        assertEquals(-73.8495, snappedGarageMuteAtCeiling.lng, 1e-6)

        val blockedGarageMuteAboveCeiling = NavigatorHolder.resolveOriginWithFavoriteEntrancePin(
            rawOrigin = parkedOrigin,
            speedMph = 13.5,
            isGarageMuteActive = true,
            favorites = favorites
        )
        assertEquals(parkedOrigin, blockedGarageMuteAboveCeiling)

        // Active driving (> 12 mph, no Garage Mute) stays strictly live GNSS
        val drivingOrigin = NavigatorHolder.resolveOriginWithFavoriteEntrancePin(
            rawOrigin = parkedOrigin,
            speedMph = 38.0,
            isGarageMuteActive = false,
            favorites = favorites
        )
        assertEquals(parkedOrigin, drivingOrigin)

        // Outside 120 m match radius never snaps back to Home/Favorites even when stopped
        val farOrigin = LatLngPoint(41.0525, -73.8500)
        val farResult = NavigatorHolder.resolveOriginWithFavoriteEntrancePin(
            rawOrigin = farOrigin,
            speedMph = 0.0,
            isGarageMuteActive = true,
            favorites = favorites
        )
        assertEquals(farOrigin, farResult)
    }

    @Test
    fun smartCoordinatePairParserHandlesValidAndInvalidPairs() {
        val p1 = parseCoordinatePairInput("41.01694, -73.77447")
        assertNotNull(p1)
        assertEquals(41.01694, p1!!.first, 1e-6)
        assertEquals(-73.77447, p1.second, 1e-6)

        val p2 = parseCoordinatePairInput("41.01694,-73.77447")
        assertEquals(41.01694, p2!!.first, 1e-6)
        assertEquals(-73.77447, p2.second, 1e-6)

        val p3 = parseCoordinatePairInput("(41.01694, -73.77447)")
        assertEquals(41.01694, p3!!.first, 1e-6)

        val p4 = parseCoordinatePairInput("[41.01694; -73.77447]")
        assertEquals(-73.77447, p4!!.second, 1e-6)

        val p5 = parseCoordinatePairInput("41.01694   -73.77447")
        assertEquals(41.01694, p5!!.first, 1e-6)

        assertNull(parseCoordinatePairInput(""))
        assertNull(parseCoordinatePairInput("0.0, 0.0"))
        assertNull(parseCoordinatePairInput("95.0, -73.77447"))
        assertNull(parseCoordinatePairInput("41.01694, -185.0"))
        assertNull(parseCoordinatePairInput("41.01694"))
        assertNull(parseCoordinatePairInput("not, a_coord"))
    }

    @Test
    fun clockFormattingAndAaRoadControlsHonorUse24HourToggleAndAmPmScale() {
        assertEquals(0.85f, TimeDisplayFormatter.MERIDIEM_RELATIVE_SIZE, 0.0001f)
        val morningMs = LocalDateTime.of(2026, 6, 15, 6, 54, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val eveningMs = LocalDateTime.of(2026, 6, 15, 18, 54, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        assertEquals("6:54a", TimeDisplayFormatter.formatClockTimePlain(morningMs, use24HourTime = false, ZoneOffset.UTC))
        assertEquals("6:54p", TimeDisplayFormatter.formatClockTimePlain(eveningMs, use24HourTime = false, ZoneOffset.UTC))
        assertEquals("06:54", TimeDisplayFormatter.formatClockTimePlain(morningMs, use24HourTime = true, ZoneOffset.UTC))
        assertEquals("18:54", TimeDisplayFormatter.formatClockTimePlain(eveningMs, use24HourTime = true, ZoneOffset.UTC))

        val annotated12h = TimeDisplayFormatter.formatClockTimeAnnotated(eveningMs, use24HourTime = false, ZoneOffset.UTC)
        assertEquals("6:54p", annotated12h.text)
        assertEquals(1, annotated12h.spanStyles.size)
        assertEquals(0.85.em, annotated12h.spanStyles.first().item.fontSize)
        assertEquals(4, annotated12h.spanStyles.first().start)
        assertEquals(5, annotated12h.spanStyles.first().end)

        assertEquals(
            "6:54p",
            RadarNavHudBinder.formatAaArrivalClockPlain(eveningMs, use24HourTime = false, zoneId = ZoneOffset.UTC)
        )
        assertEquals(
            "18:54",
            RadarNavHudBinder.formatAaArrivalClockPlain(eveningMs, use24HourTime = true, zoneId = ZoneOffset.UTC)
        )
        assertEquals(
            "15m • 6:54p",
            RadarNavHudBinder.formatAaEtaDurationAndArrivalPlain(900L, nowEpochMillis = eveningMs - 900_000L, use24HourTime = false, zoneId = ZoneOffset.UTC)
        )
        assertEquals(
            "Jun 15, 6:54p",
            formatSavedTripCompactTimestamp(eveningMs, use24HourTime = false, zoneId = ZoneOffset.UTC, locale = Locale.US)
        )
        assertEquals(
            "Jun 15, 2026 • 18:54",
            formatSavedTripDetailTimestamp(eveningMs, use24HourTime = true, zoneId = ZoneOffset.UTC, locale = Locale.US)
        )

        assertEquals(42f, CarMapOverlayRenderer.AA_ROAD_CONTROL_TARGET_SIZE_DP, 0.01f)
        assertEquals(0xCC0F172A.toInt(), CarMapOverlayRenderer.AA_ROAD_CONTROL_HALO_COLOR_ARGB)
        assertEquals(0f, CarMapOverlayRenderer.AA_ROAD_CONTROL_ICON_ROTATE_DEG, 0.0f)

        val etaAnnotated12h = TimeDisplayFormatter.formatEtaDurationAndClockAnnotated(
            durationSeconds = 900L,
            arrivalEpochMillis = eveningMs,
            use24HourTime = false,
            zoneId = ZoneOffset.UTC
        )
        assertEquals("15m • 6:54p", etaAnnotated12h.text)
        assertEquals(0.85.em, etaAnnotated12h.spanStyles.single().item.fontSize)
    }

    @Test
    fun telemetryExportLast24hFilterAndNewestFirstOrdering() {
        assertEquals(TelemetryExportScope.LAST_24H, DEFAULT_TELEMETRY_EXPORT_SCOPE)
        val nowMs = 1_750_000_000_000L
        val dayMs = 86_400_000L

        val staleSample = TelemetryLogSample(
            timestamp = nowMs - dayMs - 1_000L,
            avgLongitudinalG = 0.05,
            peakLongitudinalG = 0.12,
            avgLateralG = 0.02,
            peakLateralG = 0.08,
            altitude = 90.0,
            tripSlot = TelemetryTripMode.TRIP_1
        )
        val olderValidSample = TelemetryLogSample(
            timestamp = nowMs - 3_600_000L,
            avgLongitudinalG = 0.10,
            peakLongitudinalG = 0.25,
            avgLateralG = 0.05,
            peakLateralG = 0.18,
            altitude = 100.0,
            tripSlot = TelemetryTripMode.TRIP_1
        )
        val newestValidSample = TelemetryLogSample(
            timestamp = nowMs - 60_000L,
            avgLongitudinalG = 0.15,
            peakLongitudinalG = 0.40,
            avgLateralG = -0.10,
            peakLateralG = -0.30,
            altitude = 105.0,
            tripSlot = TelemetryTripMode.TRIP_1
        )

        val prepared = TelemetryLogExporter.prepareSamplesForExport(
            samples = listOf(olderValidSample, staleSample, newestValidSample),
            scope = TelemetryExportScope.LAST_24H,
            nowMs = nowMs
        )
        assertEquals(2, prepared.size)
        assertEquals(newestValidSample.timestamp, prepared[0].timestamp)
        assertEquals(olderValidSample.timestamp, prepared[1].timestamp)

        val csv = TelemetryLogExporter.buildCsv(
            samples = listOf(olderValidSample, staleSample, newestValidSample),
            trip1Meta = TelemetryTripPeakMetadata(tripSlot = TelemetryTripMode.TRIP_1),
            trip2Meta = TelemetryTripPeakMetadata(tripSlot = TelemetryTripMode.TRIP_2),
            scope = TelemetryExportScope.LAST_24H,
            generatedAtMs = nowMs
        )
        assertTrue(csv.contains("scope=LAST_24H"))
        assertFalse(csv.contains("${staleSample.timestamp},"))
        assertTrue(csv.contains("totalClimbM=5.0"))
        val newestIdx = csv.indexOf("${newestValidSample.timestamp},")
        val olderIdx = csv.indexOf("${olderValidSample.timestamp},")
        assertTrue(newestIdx in 1 until olderIdx)
    }

    @Test
    fun telemetryClimbTrip1PeakMergeAndDiagnosticsLinearAccelDisplay() {
        val (subDeadbandDelta, subDeadbandAnchor) = TelemetryGaugeTracker.accumulateHysteresisAltitudeDelta(
            anchorAltitudeMeters = 100.0,
            currentAltitudeMeters = 100.9
        )
        assertEquals(0.0, subDeadbandDelta, 0.0)
        assertEquals(100.0, subDeadbandAnchor!!, 0.0)

        val (climbDelta, climbAnchor) = TelemetryGaugeTracker.accumulateHysteresisAltitudeDelta(
            anchorAltitudeMeters = subDeadbandAnchor,
            currentAltitudeMeters = 102.0
        )
        assertEquals(2.0, climbDelta, 0.001)
        assertEquals(102.0, climbAnchor!!, 0.001)

        val (descentDelta, descentAnchor) = TelemetryGaugeTracker.accumulateHysteresisAltitudeDelta(
            anchorAltitudeMeters = climbAnchor,
            currentAltitudeMeters = 100.2
        )
        assertEquals(-1.8, descentDelta, 0.001)
        assertEquals(100.2, descentAnchor!!, 0.001)

        // Non-destructive bucket + sidecar metadata merge preserves max peaks and climb
        val dsBucket = TelemetryGaugeBucket(
            peakCombinedG = 0.42,
            peakAccelG = 0.35,
            totalClimbMeters = 18.0,
            totalDescentMeters = 4.0,
            lastUpdatedMs = 50_000L
        )
        val sidecarMeta = TelemetryTripPeakMetadata(
            tripSlot = TelemetryTripMode.TRIP_1,
            peakCombinedG = 0.58,
            peakBrakeG = 0.51,
            peakLeftG = 0.48,
            totalClimbMeters = 12.0,
            totalDescentMeters = 9.5,
            lastUpdatedMs = 49_000L,
            tripStartMs = 10_000L
        )
        val merged = TelemetryGaugeTracker.mergePersistedBucketWithMetadata(dsBucket, sidecarMeta)
        assertEquals(0.58, merged.peakCombinedG, 0.001)
        assertEquals(0.35, merged.peakAccelG, 0.001)
        assertEquals(0.51, merged.peakBrakeG, 0.001)
        assertEquals(0.48, merged.peakLeftG, 0.001)
        assertEquals(18.0, merged.totalClimbMeters, 0.001)
        assertEquals(9.5, merged.totalDescentMeters, 0.001)

        // Diagnostics Linear Accel display states + TelemetryGaugeState.linearAccelHealth
        val okSnapshot = TelemetryGaugeTracker.evaluateLinearAccelHealth(
            hardwareProbed = true,
            hasLinearAccelHardware = true,
            hasFallbackAccelHardware = true,
            isLinearAccelRegistered = true,
            isFallbackAccelRegistered = false,
            slotMode = TelemetrySlotMode.BOTH,
            isSessionIdle = false,
            lastLinearAccelSampleMs = 50_000L,
            nowMs = 51_000L
        )
        val okDisplay = resolveLinearAccelDiagnosticsDisplay(okSnapshot)
        assertEquals("[OK]", okDisplay.badgeText)
        assertEquals(DiagnosticsRollupSeverity.OK, okDisplay.severity)

        val fallbackSnapshot = TelemetryGaugeTracker.evaluateLinearAccelHealth(
            hardwareProbed = true,
            hasLinearAccelHardware = false,
            hasFallbackAccelHardware = true,
            isLinearAccelRegistered = false,
            isFallbackAccelRegistered = true,
            slotMode = TelemetrySlotMode.BOTH,
            isSessionIdle = false
        )
        val fallbackDisplay = resolveLinearAccelDiagnosticsDisplay(fallbackSnapshot)
        assertEquals("[FALLBACK]", fallbackDisplay.badgeText)
        assertTrue(fallbackDisplay.isOk)

        val idleSnapshot = TelemetryGaugeTracker.evaluateLinearAccelHealth(
            hardwareProbed = true,
            hasLinearAccelHardware = true,
            hasFallbackAccelHardware = true,
            isLinearAccelRegistered = false,
            isFallbackAccelRegistered = false,
            slotMode = TelemetrySlotMode.BOTH,
            isSessionIdle = true
        )
        val idleDisplay = resolveLinearAccelDiagnosticsDisplay(idleSnapshot, slotMode = TelemetrySlotMode.BOTH)
        assertEquals("[IDLE]", idleDisplay.badgeText)
        assertTrue(idleDisplay.isOk)

        val warnSnapshot = TelemetryGaugeTracker.evaluateLinearAccelHealth(
            hardwareProbed = true,
            hasLinearAccelHardware = false,
            hasFallbackAccelHardware = false,
            isLinearAccelRegistered = false,
            isFallbackAccelRegistered = false,
            slotMode = TelemetrySlotMode.BOTH,
            isSessionIdle = false
        )
        val warnDisplay = resolveLinearAccelDiagnosticsDisplay(warnSnapshot)
        assertEquals("[WARN]", warnDisplay.badgeText)
        assertEquals(DiagnosticsRollupSeverity.WARN, warnDisplay.severity)
        assertFalse(warnDisplay.isOk)

        val gaugeState = TelemetryGaugeState(linearAccelHealth = okSnapshot)
        assertEquals(LinearAccelHealthState.ACTIVE_STREAMING, gaugeState.linearAccelHealth?.state)
    }

    @Test
    fun blePacketLoggerPrunesRoutineHeartbeatsWhenVerboseOffAndKeepsAlertsAndVerboseOn() {
        val state = BlePacketLogger.BleHeartbeatPruningState()
        val poiA = byteArrayOf(0x01, 0x02, 0x03)
        val poiB = byteArrayOf(0x01, 0x02, 0x04)

        // 15005991 deduplicates identical payloads within 30_000 ms
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicLabel = "15005991",
                payloadBytes = poiA,
                timestampMs = 1_000L,
                verboseRaw = false,
                state = state
            )
        )
        assertFalse(
            BlePacketLogger.shouldPersistBleFrame(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicLabel = "15005991",
                payloadBytes = poiA,
                timestampMs = 10_000L,
                verboseRaw = false,
                state = state
            )
        )
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicLabel = "15005991",
                payloadBytes = poiB,
                timestampMs = 11_000L,
                verboseRaw = false,
                state = state
            )
        )
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                direction = BlePacketDirection.RX_NOTIFY,
                characteristicLabel = "15005991",
                payloadBytes = poiB,
                timestampMs = 41_000L,
                verboseRaw = false,
                state = state
            )
        )

        // 6C290D2E throttles routine frames within 10_000 ms unless GPS lock or >=10 mph speed shifts
        val hbLocked42 = "12.7&0&NE,42,150,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII)
        val hbLocked44 = "12.7&0&NE,44,150,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII)
        val hbLost0 = "12.7&0&0,0,0,D&0&1&N&D".toByteArray(StandardCharsets.US_ASCII)
        val hbLocked55 = "12.7&0&NE,55,150,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII)

        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "6C290D2E", hbLocked42, 1_000L, verboseRaw = false, state = state
            )
        )
        assertFalse(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "6C290D2E", hbLocked44, 5_000L, verboseRaw = false, state = state
            )
        )
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "6C290D2E", hbLost0, 6_000L, verboseRaw = false, state = state
            )
        )
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "6C290D2E", hbLocked55, 7_000L, verboseRaw = false, state = state
            )
        )
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "6C290D2E", hbLocked55, 17_000L, verboseRaw = false, state = state
            )
        )

        // Alert/command/ACK UUIDs + EVT always persist
        for (uuid in listOf("6EB675AB", "2C86686A", "5987B4EF", "2D86686A")) {
            assertTrue(
                BlePacketLogger.shouldPersistBleFrame(
                    BlePacketDirection.RX_NOTIFY, uuid, poiA, 17_010L, verboseRaw = false, state = state
                )
            )
            assertTrue(
                BlePacketLogger.shouldPersistBleFrame(
                    BlePacketDirection.RX_NOTIFY, uuid, poiA, 17_020L, verboseRaw = false, state = state
                )
            )
        }
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.GATT_EVENT, "GATT", ByteArray(0), 17_030L, verboseRaw = false, state = state
            )
        )

        // verboseRaw == true passes 100% of frames through
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "15005991", poiB, 41_010L, verboseRaw = true, state = state
            )
        )
        assertTrue(
            BlePacketLogger.shouldPersistBleFrame(
                BlePacketDirection.RX_NOTIFY, "6C290D2E", hbLocked55, 17_050L, verboseRaw = true, state = state
            )
        )
    }
}
