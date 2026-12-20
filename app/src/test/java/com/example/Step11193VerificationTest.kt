package com.example

import com.example.auto.HotspotCountdownAlertView
import com.example.auto.PoseInterpolator
import com.example.auto.RadarNavSurfaceController
import com.example.auto.TurnManeuverHudView
import com.example.auto.VehiclePose
import com.example.sabre.AheadFilter
import com.example.service.AddressDisplayFormatter
import com.example.service.GpsSignalLossMonitor
import com.example.service.RadarForegroundService
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.FavoriteDestination
import com.example.state.FavoriteSlotType
import com.example.state.GpsLossZone
import com.example.state.HighwayFollowZoomMode
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.RouteDestination
import com.example.state.SettingsStore
import com.example.state.TimeDisplayFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class Step11193VerificationTest {

    @Test
    fun muteReasonPriorityLadderAndHysteresisLatch() {
        assertEquals(1_500L, UnidenTelemetryCoordinator.MUTE_REASON_HYSTERESIS_MS)
        assertTrue(
            UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.MANUAL) >
                UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.GPS_LOSS)
        )
        assertTrue(
            UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.GPS_LOSS) >
                UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.LOCKOUT)
        )
        assertTrue(
            UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.LOCKOUT) >
                UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.UNDER_SPEED_LIMIT)
        )
        assertTrue(
            UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.UNDER_SPEED_LIMIT) >
                UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.LOW_SPEED)
        )
        assertTrue(
            UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.LOW_SPEED) >
                UnidenTelemetryCoordinator.muteReasonPriority(RadarMuteReason.DETECTOR_MUTED)
        )

        val winner = UnidenTelemetryCoordinator.resolveHighestPriorityMuteReason(
            userTapLabel = "Manual Mute",
            garageOrGpsLossLabel = "Garage Mute",
            lockoutLabel = "GPS Lockout",
            underSpeedLimitLabel = "Quiet <= Speed Limit (45 mph)",
            quietRideLabel = "Low-Speed Quiet (<25 mph)",
            r8HardwareMuteLabel = "Detector Muted"
        )
        assertNotNull(winner)
        assertEquals(RadarMuteReason.MANUAL, winner!!.reason)

        val latch = UnidenTelemetryCoordinator.MuteReasonPriorityLatch()
        // Immediate promotion from lower priority to higher priority (0 ms delay)
        val initial = latch.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.LOW_SPEED, "Quiet Ride"),
            1_000L
        )
        assertEquals(RadarMuteReason.LOW_SPEED, initial.reason)
        assertFalse(initial.wasHeldByHysteresis)

        val promoted = latch.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.LOCKOUT, "Lockout"),
            1_050L
        )
        assertEquals(RadarMuteReason.LOCKOUT, promoted.reason)
        assertFalse(promoted.wasHeldByHysteresis)

        // Downgrade held continuously for 1,500 ms before committing
        val downgradeStart = latch.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.DETECTOR_MUTED, "R8 Muted"),
            2_000L
        )
        assertEquals(RadarMuteReason.LOCKOUT, downgradeStart.reason)
        assertTrue(downgradeStart.wasHeldByHysteresis)

        val stillHeld = latch.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.DETECTOR_MUTED, "R8 Muted"),
            3_499L
        )
        assertEquals(RadarMuteReason.LOCKOUT, stillHeld.reason)
        assertTrue(stillHeld.wasHeldByHysteresis)

        val committed = latch.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.DETECTOR_MUTED, "R8 Muted"),
            3_500L
        )
        assertEquals(RadarMuteReason.DETECTOR_MUTED, committed.reason)
        assertFalse(committed.wasHeldByHysteresis)

        // Immediate clear on unmute
        val cleared = latch.evaluate(null, 3_600L)
        assertNull(cleared.reason)
        assertNull(latch.currentReason())
    }

    @Test
    fun geofenceGarageMuteAndStatePrefixStripping() {
        assertEquals(15.0, GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH, 0.0)
        assertEquals(17.0, GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH, 0.0)
        assertEquals(2_500L, GpsSignalLossMonitor.GARAGE_UNMUTE_SPIKE_DELAY_MS)
        assertEquals(15.0, GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_HYSTERESIS_METERS, 0.0)

        val homeZone = GpsLossZone(
            id = "fav_garage_home",
            label = "Home Garage Mute",
            entryLat = 41.0500,
            entryLng = -73.8500,
            radiusMeters = GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS,
            enabled = true
        )
        val monitor = GpsSignalLossMonitor()

        // Crisp outdoor GPS (8 m accuracy) inside 150 m at <= 15 mph NEVER activates Garage Mute
        val (crispInsideState, crispTriggeredZone) = monitor.onCoordinatesUpdate(
            lat = 41.0505,
            lng = -73.8500,
            accuracyMeters = 8f,
            roadName = "Vermont Ave",
            savedZones = listOf(homeZone),
            nowMs = 10_000L,
            speedMph = 14.0
        )
        assertFalse(crispInsideState.isMutedForGpsLoss)
        assertFalse(crispInsideState.isGpsLost)
        assertNull(crispInsideState.matchedZoneId)
        assertNull(crispTriggeredZone)

        // Indoor degraded GPS (> 85 m accuracy) at <= 4 mph activates Garage Mute
        val degradedAccuracy = GpsSignalLossMonitor.DEGRADED_ACCURACY_METERS + 35f
        val (insideState, triggeredZone) = monitor.onCoordinatesUpdate(
            lat = 41.0505,
            lng = -73.8500,
            accuracyMeters = degradedAccuracy,
            roadName = "Vermont Ave",
            savedZones = listOf(homeZone),
            nowMs = 10_500L,
            speedMph = 3.0
        )
        assertTrue(insideState.isMutedForGpsLoss)
        assertTrue(insideState.isGpsLost)
        assertEquals("fav_garage_home", insideState.matchedZoneId)
        assertEquals("fav_garage_home", triggeredZone?.id)

        // Single non-crisp/mid fix inside 150 m + 15 m exit hysteresis (~155.7 m) at <= 15 mph -> retained
        val hysteresisDist = AheadFilter.haversineMeters(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0514, -73.8500)
        )
        assertTrue(hysteresisDist in 150.0..165.0)
        val (hysteresisState, _) = monitor.onCoordinatesUpdate(
            lat = 41.0514,
            lng = -73.8500,
            accuracyMeters = 45f,
            roadName = "Vermont Ave",
            savedZones = listOf(homeZone),
            nowMs = 11_000L,
            speedMph = 14.5
        )
        assertTrue(hysteresisState.isMutedForGpsLoss)
        assertEquals("fav_garage_home", hysteresisState.matchedZoneId)

        // Brief spike > 17.0 mph holds mute until 2,500 ms continuous travel above exit speed
        val (spikeHeldState, _) = monitor.onCoordinatesUpdate(
            lat = 41.0505,
            lng = -73.8500,
            accuracyMeters = degradedAccuracy,
            roadName = "Vermont Ave",
            savedZones = listOf(homeZone),
            nowMs = 12_000L,
            speedMph = 18.0
        )
        assertTrue(spikeHeldState.isMutedForGpsLoss)
        monitor.onCoordinatesUpdate(41.0505, -73.8500, degradedAccuracy, "Vermont Ave", listOf(homeZone), 13_500L, 18.5)
        val (fastState, _) = monitor.onCoordinatesUpdate(
            lat = 41.0505,
            lng = -73.8500,
            accuracyMeters = degradedAccuracy,
            roadName = "Vermont Ave",
            savedZones = listOf(homeZone),
            nowMs = 14_600L,
            speedMph = 19.0
        )
        assertFalse(fastState.isMutedForGpsLoss)

        // Re-enter on degraded indoor GPS at low speed then clear beyond 165 m -> releases
        monitor.onCoordinatesUpdate(41.0505, -73.8500, degradedAccuracy, "Vermont Ave", listOf(homeZone), 15_000L, 3.0)
        val (exitedState, _) = monitor.onCoordinatesUpdate(
            lat = 41.0517,
            lng = -73.8500,
            accuracyMeters = 45f,
            roadName = "Vermont Ave",
            savedZones = listOf(homeZone),
            nowMs = 16_000L,
            speedMph = 9.0
        )
        assertFalse(exitedState.isMutedForGpsLoss)

        // Bare state-prefix stripping + street/route/locality guards
        assertEquals("I-95 S", AddressDisplayFormatter.stripLeadingBareStatePrefix("New York • I-95 S"))
        assertEquals("377 North State St", AddressDisplayFormatter.stripLeadingBareStatePrefix("Connecticut • 377 North State St"))
        assertEquals("New York Ave", AddressDisplayFormatter.stripLeadingBareStatePrefix("New York Ave"))
        assertEquals("Connecticut Ave", AddressDisplayFormatter.stripLeadingBareStatePrefix("Connecticut Ave"))
        assertEquals("New York State Thruway", AddressDisplayFormatter.stripLeadingBareStatePrefix("New York State Thruway"))
        assertEquals("NY-120", AddressDisplayFormatter.stripLeadingBareStatePrefix("NY-120"))
        assertEquals("New York, NY 10001", AddressDisplayFormatter.stripLeadingBareStatePrefix("New York, NY 10001"))
        assertEquals("Washington, DC", AddressDisplayFormatter.stripLeadingBareStatePrefix("Washington, DC"))
    }

    @Test
    fun favoriteZoneStreetLockHoldAndCrossStreetRelease() {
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

        // Inside 60 m at low speed: pins formatted favorite street despite cross-street bleed
        val heldLowSpeed = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0502,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 4.0,
            favorites = favorites,
            nowMs = 1_000L
        )
        assertTrue(heldLowSpeed.isLocked)
        assertEquals("18 Vermont Ave", heldLowSpeed.resolvedStreet)

        // Speed > 8.0 mph on cross-street starts 2,500 ms dwell (still locked at t = 2,000 and 4,499)
        val dwellStart = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0502,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 12.0,
            favorites = favorites,
            nowMs = 2_000L,
            previousState = heldLowSpeed.nextState,
            bearingDeg = 90.0
        )
        assertTrue(dwellStart.isLocked)
        assertEquals("18 Vermont Ave", dwellStart.resolvedStreet)

        val preRelease = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0502,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 14.0,
            favorites = favorites,
            nowMs = 4_499L,
            previousState = dwellStart.nextState,
            bearingDeg = 95.0
        )
        assertTrue(preRelease.isLocked)
        assertEquals("18 Vermont Ave", preRelease.resolvedStreet)

        // At >= 2,500 ms continuous > 8 mph cross-street travel -> releases cleanly
        val releasedByDwell = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0502,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 15.0,
            favorites = favorites,
            nowMs = 4_500L,
            previousState = preRelease.nextState,
            bearingDeg = 92.0
        )
        assertFalse(releasedByDwell.isLocked)
        assertEquals("Cross Orchard St", releasedByDwell.resolvedStreet)

        // Clearing 60 m radius also releases immediately
        val clearedRadius = RadarForegroundService.resolveFavoriteZoneStreetOverride(
            lat = 41.0507,
            lng = -73.8500,
            candidateStreet = "Cross Orchard St",
            speedMph = 5.0,
            favorites = favorites,
            nowMs = 5_000L,
            previousState = heldLowSpeed.nextState
        )
        assertFalse(clearedRadius.isLocked)
        assertEquals("Cross Orchard St", clearedRadius.resolvedStreet)
    }

    @Test
    fun timeDisplayFormatter12hAnd24hAndTightMigration() {
        val morningNowMs = LocalDateTime.of(2026, 6, 15, 6, 39, 0)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
        val morningArrivalMs = TimeDisplayFormatter.resolveArrivalEpochMillis(900L, morningNowMs)
        assertEquals("6:54a", TimeDisplayFormatter.formatClockTimePlain(morningArrivalMs, use24HourTime = false, ZoneOffset.UTC))
        assertEquals("06:54", TimeDisplayFormatter.formatClockTimePlain(morningArrivalMs, use24HourTime = true, ZoneOffset.UTC))
        assertEquals(
            "15m • 6:54a",
            TimeDisplayFormatter.formatEtaDurationAndClockPlain(900L, morningArrivalMs, use24HourTime = false, ZoneOffset.UTC)
        )
        assertEquals(
            "15m • 06:54",
            TimeDisplayFormatter.formatEtaDurationAndClockPlain(900L, morningArrivalMs, use24HourTime = true, ZoneOffset.UTC)
        )

        assertEquals(
            "15m • 6:54a",
            TurnManeuverHudView.formatActiveTripEtaLine1Plain(
                remainingSeconds = 900,
                remainingMeters = 10_000,
                use24HourTime = false,
                nowEpochMillis = morningNowMs,
                zoneId = ZoneOffset.UTC
            )
        )
        assertEquals(
            "15m • 06:54",
            TurnManeuverHudView.formatActiveTripEtaLine1Plain(
                remainingSeconds = 900,
                remainingMeters = 10_000,
                use24HourTime = true,
                nowEpochMillis = morningNowMs,
                zoneId = ZoneOffset.UTC
            )
        )
        assertEquals(
            "Avg 3.6 • Ins 3.7 mi/kWh",
            TurnManeuverHudView.normalizeTitleCaseEvEfficiencyLabel("AVG: 3.6 • INS 3.7 mi/kWh")
        )

        // Global use24HourTime preserved across DriverModeSilo mode switches
        val enthusiastLive = RadarHudSettings(use24HourTime = true)
        val initialProfiles = DriverModeProfilesState(
            activeMode = DriverMode.ENTHUSIAST,
            enthusiastProfile = enthusiastLive,
            standardProfile = DriverModeSilo.createDefaultStandardProfile(enthusiastLive)
        )
        val (switchedState, switchedSettings) = DriverModeSilo.applyModeSwitch(
            currentState = initialProfiles,
            currentLiveSettings = enthusiastLive,
            targetMode = DriverMode.STANDARD
        )
        assertEquals(DriverMode.STANDARD, switchedState.activeMode)
        assertTrue(switchedSettings.use24HourTime)
        assertTrue(switchedState.standardProfile.use24HourTime)

        // One-time v98 TIGHT migration migrates once and never clobbers later WIDE choice
        assertEquals("highway_zoom_default_tight_migrated_v98", SettingsStore.HIGHWAY_ZOOM_DEFAULT_TIGHT_MIGRATED_V98_KEY_NAME)
        val firstRun = SettingsStore.resolveHighwayZoomDefaultTightMigration(
            alreadyMigrated = false,
            storedModeRaw = HighwayFollowZoomMode.WIDE.name,
            enthusiastProfileJson = """{"highwayFollowZoomMode":"WIDE"}""",
            standardProfileJson = """{"highwayFollowZoomMode":"WIDE"}"""
        )
        assertTrue(firstRun.didMigrate)
        assertTrue(firstRun.markMigratedFlag)
        assertEquals(HighwayFollowZoomMode.TIGHT, firstRun.resolvedMode)
        assertTrue(firstRun.migratedEnthusiastProfileJson!!.contains(""""highwayFollowZoomMode":"TIGHT""""))
        assertTrue(firstRun.migratedStandardProfileJson!!.contains(""""highwayFollowZoomMode":"TIGHT""""))

        val subsequentUserWide = SettingsStore.resolveHighwayZoomDefaultTightMigration(
            alreadyMigrated = true,
            storedModeRaw = HighwayFollowZoomMode.WIDE.name,
            enthusiastProfileJson = """{"highwayFollowZoomMode":"WIDE"}"""
        )
        assertFalse(subsequentUserWide.didMigrate)
        assertEquals(HighwayFollowZoomMode.WIDE, subsequentUserWide.resolvedMode)
        assertEquals("""{"highwayFollowZoomMode":"WIDE"}""", subsequentUserWide.migratedEnthusiastProfileJson)
    }

    @Test
    fun hotspotCountBadgeCapsAtTwentyPlus() {
        assertEquals("1×", HotspotCountdownAlertView.formatHotspotCountBadge(0))
        assertEquals("7×", HotspotCountdownAlertView.formatHotspotCountBadge(7))
        assertEquals("20×", HotspotCountdownAlertView.formatHotspotCountBadge(20))
        assertEquals("20+", HotspotCountdownAlertView.formatHotspotCountBadge(21))
        assertEquals("20+", HotspotCountdownAlertView.formatHotspotCountBadge(142))

        assertEquals(
            "Ka 35.074 GHz • 20+",
            HotspotCountdownAlertView.formatCompactHotspotSubtitle(RadarBand.KA, 35.074, 25)
        )
        assertEquals(
            "MRCD 24.119 GHz • 7×",
            HotspotCountdownAlertView.formatCompactHotspotSubtitle(RadarBand.MRCD, 24.119, 7)
        )
        assertEquals(
            "Laser • 4×",
            HotspotCountdownAlertView.formatCompactHotspotSubtitle(RadarBand.LASER, null, 4)
        )
    }

    @Test
    fun poseInterpolatorShortestArcAndAdaptiveDuration() {
        // Adaptive duration clamped 250..1100 ms with 1.15f multiplier
        assertEquals(250L, PoseInterpolator.computeAdaptiveDurationMs(0L))
        assertEquals(250L, PoseInterpolator.computeAdaptiveDurationMs(150L))
        assertEquals(575L, PoseInterpolator.computeAdaptiveDurationMs(500L))
        assertEquals(1_100L, PoseInterpolator.computeAdaptiveDurationMs(1_000L))
        assertEquals(1_100L, PoseInterpolator.computeAdaptiveDurationMs(2_500L))

        // Heading normalization, shortest-arc wrap across 350 -> 10 (+20) and 0.15 deg deadband
        assertEquals(350f, PoseInterpolator.normalizeHeadingDeg(-10f), 0.001f)
        assertEquals(20f, PoseInterpolator.shortestArcDeltaDeg(350f, 10f), 0.001f)
        assertEquals(-20f, PoseInterpolator.shortestArcDeltaDeg(10f, 350f), 0.001f)
        assertEquals(0.15f, PoseInterpolator.HEADING_JITTER_DEADBAND_DEG, 0.0001f)
        assertEquals(3.0, PoseInterpolator.STOP_LOCK_SPEED_MPH, 0.0)
        assertEquals(250.0, PoseInterpolator.TELEPORT_SNAP_METERS, 0.0)

        val interpolator = PoseInterpolator()
        val p0 = interpolator.updateTarget(
            target = VehiclePose(41.0500, -73.8500, 350f),
            nowMs = 1_000L,
            speedMph = 35.0
        )
        assertTrue(interpolator.isSnappedLastUpdate)
        assertEquals(350f, p0.headingDeg, 0.001f)

        // Sub-deadband heading jitter <= 0.15 deg is ignored; moving across 350 -> 10 interpolates via 0 deg
        interpolator.updateTarget(
            target = VehiclePose(41.0502, -73.8500, 350.10f),
            nowMs = 1_500L,
            speedMph = 35.0
        )
        assertFalse(interpolator.isSnappedLastUpdate)
        val afterDeadband = interpolator.sample(2_075L)!!
        assertEquals(350f, afterDeadband.headingDeg, 0.001f)

        interpolator.updateTarget(
            target = VehiclePose(41.0504, -73.8500, 10f),
            nowMs = 2_500L,
            speedMph = 35.0
        )
        // Interval = 1000 -> adaptive duration = 1100; at +550ms (50%), heading = 350 + 20*0.5 = 0 deg
        val midpoint = interpolator.sample(3_050L)!!
        assertEquals(0f, midpoint.headingDeg, 0.2f)
        assertEquals(41.0503, midpoint.lat, 0.00005)

        // Stop-lock < 3.0 mph freezes heading despite target bearing drift
        interpolator.updateTarget(
            target = VehiclePose(41.05041, -73.8500, 95f),
            nowMs = 3_700L,
            speedMph = 1.5
        )
        val stopped = interpolator.sample(4_500L)!!
        assertEquals(10f, stopped.headingDeg, 0.2f)

        // Teleport > 250 m snaps immediately
        interpolator.updateTarget(
            target = VehiclePose(41.0540, -73.8500, 45f),
            nowMs = 5_000L,
            speedMph = 45.0
        )
        assertTrue(interpolator.isSnappedLastUpdate)

        // Overlay rebuild throttle gate: 1,000 ms / 20.0 m / dataOrStyleChanged
        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_000L,
                lastRebuildAtMs = 0L,
                currentLat = 41.0500,
                currentLon = -73.8500,
                lastRebuildLat = null,
                lastRebuildLon = null
            )
        )
        assertFalse(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_500L,
                lastRebuildAtMs = 1_000L,
                currentLat = 41.05005,
                currentLon = -73.8500,
                lastRebuildLat = 41.0500,
                lastRebuildLon = -73.8500,
                dataOrStyleChanged = false
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 2_000L,
                lastRebuildAtMs = 1_000L,
                currentLat = 41.05005,
                currentLon = -73.8500,
                lastRebuildLat = 41.0500,
                lastRebuildLon = -73.8500
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_200L,
                lastRebuildAtMs = 1_000L,
                currentLat = 41.0503,
                currentLon = -73.8500,
                lastRebuildLat = 41.0500,
                lastRebuildLon = -73.8500
            )
        )
        assertTrue(
            RadarNavSurfaceController.shouldRebuildLocationOverlays(
                nowMs = 1_200L,
                lastRebuildAtMs = 1_000L,
                currentLat = 41.05005,
                currentLon = -73.8500,
                lastRebuildLat = 41.0500,
                lastRebuildLon = -73.8500,
                dataOrStyleChanged = true
            )
        )

        // Single-source CAR_LOC arbitration (2,000 ms freshness, <= 25 m accuracy)
        assertEquals(2_000L, RadarForegroundService.CAR_LOC_EXCLUSIVE_FRESHNESS_MS)
        assertTrue(RadarForegroundService.isCarLocValidAccuracy(hasAccuracy = true, accuracyMeters = 12f))
        assertTrue(RadarForegroundService.isCarLocValidAccuracy(hasAccuracy = false, accuracyMeters = 999f))
        assertFalse(RadarForegroundService.isCarLocValidAccuracy(hasAccuracy = true, accuracyMeters = 30f))
        assertTrue(
            RadarForegroundService.shouldSuppressPhoneGnssForActiveCarLoc(
                lastHealthyCarLocAtMs = 10_000L,
                nowMs = 11_999L,
                carLocAccuracyMeters = 10f
            )
        )
        assertFalse(
            RadarForegroundService.shouldSuppressPhoneGnssForActiveCarLoc(
                lastHealthyCarLocAtMs = 10_000L,
                nowMs = 12_001L,
                carLocAccuracyMeters = 10f
            )
        )
        assertFalse(
            RadarForegroundService.shouldSuppressPhoneGnssForActiveCarLoc(
                lastHealthyCarLocAtMs = 10_000L,
                nowMs = 10_500L,
                carLocAccuracyMeters = 30f
            )
        )
    }
}
