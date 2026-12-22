package com.example.service

import com.example.state.GpsLossMuteState
import com.example.state.LatLngPoint
import com.example.state.ManeuverDirection
import com.example.state.OpenRouteStep
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.state.SpeedLimitJumpDebouncer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM JUnit 4 tests for Build 108 Slice 4:
 * - Bug D (Service-Side): Active-Nav garage exit recovery, circular cross-check break, and
 *   `SpeedLimitJumpDebouncer` reset on `GPS:LOST -> GPS:LOCK`.
 * - Bug F: ±35° cross-street intersection flash guard, zero-lag turn/maneuver/enrichment bypasses,
 *   and lossless route/shield display preservation (Build 109 extension hook).
 * - Bug A: `isDetectorGpsLost` garage-window helper and `handleGpsLossStateTransition` retention.
 */
class ActiveNavAndCrossStreetGuardTest {

    // -------------------------------------------------------------------------
    // Bug D — Active-Nav Garage Exit Recovery & Debouncer Reset
    // -------------------------------------------------------------------------

    @Test
    fun staleGarageStreet_evictsDuringActiveNav_andReseedsDistinctActiveStepRoad() {
        val result = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "14 Guernsey Ave",
            isActiveNav = true,
            activeRouteStepRoadName = "I-95 S",
            knownCity = "White Plains"
        )

        assertTrue(result.shouldEvictCurrentRoad)
        assertEquals("I-95 S", result.replacementRoadName)
    }

    @Test
    fun staleGarageStreet_evictsToNullDuringActiveNav_whenRouteStepStillMatchesOrIsBlank() {
        val sameStep = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "Guernsey Ave",
            isActiveNav = true,
            activeRouteStepRoadName = "Guernsey Ave",
            knownCity = "White Plains"
        )
        assertTrue(sameStep.shouldEvictCurrentRoad)
        assertNull(sameStep.replacementRoadName)

        val bareCityStep = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "Guernsey Ave",
            isActiveNav = true,
            activeRouteStepRoadName = "White Plains",
            knownCity = "White Plains"
        )
        assertTrue(bareCityStep.shouldEvictCurrentRoad)
        assertNull(bareCityStep.replacementRoadName)

        val noStep = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "Guernsey Ave",
            isActiveNav = true,
            activeRouteStepRoadName = null,
            knownCity = "White Plains"
        )
        assertTrue(noStep.shouldEvictCurrentRoad)
        assertNull(noStep.replacementRoadName)
    }

    @Test
    fun staleGarageStreet_preservesDistinctCurrentRoad_whenNotMatchingStaleGarage() {
        val result = RadarForegroundService.resolveStaleGarageStreetEviction(
            staleLockedStreet = "Guernsey Ave",
            currentRoadName = "Bryant Ave",
            isActiveNav = true,
            activeRouteStepRoadName = "I-95 S",
            knownCity = "White Plains"
        )

        assertFalse(result.shouldEvictCurrentRoad)
        assertEquals("Bryant Ave", result.replacementRoadName)
    }

    @Test
    fun activeRouteCrossCheckRoad_usesStepOrPreview_neverSelfLoopsAndRejectsBareCity() {
        assertEquals(
            "Bryant Ave",
            RadarForegroundService.resolveActiveRouteCrossCheckRoad(
                routeStartLegStreet = "Bryant Ave",
                isActiveNav = true,
                navStepPreviewRoadName = "I-95 S",
                activeStepRoadName = "Mamaroneck Ave",
                knownCity = "White Plains"
            )
        )

        assertEquals(
            "I-95 S",
            RadarForegroundService.resolveActiveRouteCrossCheckRoad(
                routeStartLegStreet = null,
                isActiveNav = true,
                navStepPreviewRoadName = "I-95 S",
                activeStepRoadName = "Mamaroneck Ave",
                knownCity = "White Plains"
            )
        )

        assertEquals(
            "NY-153",
            RadarForegroundService.resolveActiveRouteCrossCheckRoad(
                routeStartLegStreet = null,
                isActiveNav = true,
                navStepPreviewRoadName = "White Plains",
                activeStepRoadName = "NY-153",
                knownCity = "White Plains"
            )
        )

        assertNull(
            RadarForegroundService.resolveActiveRouteCrossCheckRoad(
                routeStartLegStreet = null,
                isActiveNav = false,
                navStepPreviewRoadName = "I-95 S",
                activeStepRoadName = "NY-153",
                knownCity = "White Plains"
            )
        )
    }

    @Test
    fun gpsRecovery_resetsSpeedLimitJumpDebouncer_soHighwayLimitCommitsOnFirstTick() {
        assertTrue(
            RadarForegroundService.shouldResetSpeedLimitJumpDebouncerOnGpsTransition(
                previousGpsLost = true,
                nextGpsLost = false
            )
        )
        assertTrue(
            RadarForegroundService.shouldResetSpeedLimitJumpDebouncerOnGpsTransition(
                previousGpsLost = false,
                nextGpsLost = false,
                previousDetectorGpsLocked = false,
                nextDetectorGpsLocked = true
            )
        )
        assertFalse(
            RadarForegroundService.shouldResetSpeedLimitJumpDebouncerOnGpsTransition(
                previousGpsLost = true,
                nextGpsLost = true,
                previousDetectorGpsLocked = false,
                nextDetectorGpsLocked = false
            )
        )

        val provider = SpeedLimitProvider()
        val debouncerField = SpeedLimitProvider::class.java.getDeclaredField("jumpDebouncer").apply {
            isAccessible = true
        }
        val debouncer = debouncerField.get(provider) as SpeedLimitJumpDebouncer

        // Seed stale indoor 25 mph limit on unknown/same key, confirm 55 mph would otherwise debounce
        val seeded = debouncer.evaluate(candidateLimitMph = 25, normalizedRoadKey = "i95", nowMs = 1_000L)
        assertEquals(25, seeded.effectiveLimitMph)
        val beforeReset = debouncer.evaluate(candidateLimitMph = 55, normalizedRoadKey = "i95", nowMs = 2_000L)
        assertTrue(beforeReset.wasDebounced)
        assertEquals(25, beforeReset.effectiveLimitMph)

        // Reset on GPS:LOST -> GPS:LOCK recovery; first 55 mph reading must commit immediately
        assertTrue(RadarForegroundService.resetSpeedLimitJumpDebouncerForProvider(provider))
        val afterReset = debouncer.evaluate(candidateLimitMph = 55, normalizedRoadKey = "i95", nowMs = 3_000L)
        assertFalse(afterReset.wasDebounced)
        assertEquals(55, afterReset.effectiveLimitMph)
    }

    // -------------------------------------------------------------------------
    // Bug F — ±35° Cross-Street Flash Guard & Zero-Lag Bypasses
    // -------------------------------------------------------------------------

    @Test
    fun straightThroughCrossing_rejectsOneTickCrossStreetFlash_andCommitsAfterTwoTicksAnd2500Ms() {
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()

        // Tick 1 (0 ms): straight through intersection (delta = 10 deg <= 35 deg) -> reject flash
        val tick1 = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 32.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 100.0,
            nowMs = 10_000L,
            activeRouteLegBearingDeg = 90.0,
            committedStreetBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 2
        )
        assertEquals("Bryant Ave", tick1)

        // Tick 2 (+1,200 ms < 2,500 ms): still holds current street
        val tick2 = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 32.0,
            lat = 41.0260,
            lng = -73.7595,
            bearingDeg = 95.0,
            nowMs = 11_200L,
            activeRouteLegBearingDeg = 90.0,
            committedStreetBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 2
        )
        assertEquals("Bryant Ave", tick2)

        // Tick 3 (+2,500 ms, >= 2 consecutive ticks): commits cross-street
        val tick3 = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 32.0,
            lat = 41.0260,
            lng = -73.7588,
            bearingDeg = 92.0,
            nowMs = 12_500L,
            activeRouteLegBearingDeg = 90.0,
            committedStreetBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 2
        )
        assertEquals("Mamaroneck Ave", tick3)
    }

    @Test
    fun straightThroughCrossing_freeDriveAtOrAbove5Mph_rejectsTransientFlash_andResetsWhenReturning() {
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()

        // Flash tick 1 at 25 mph, heading within 15 deg of committed bearing (180 deg)
        val flash1 = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 25.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 195.0,
            nowMs = 20_000L,
            committedStreetBearingDeg = 180.0,
            isActiveNav = false
        )
        assertEquals("Bryant Ave", flash1)

        // Return to Bryant Ave clears pending cross-street confirmation
        val backToBryant = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Bryant Ave",
            speedMph = 25.0,
            lat = 41.0258,
            lng = -73.7600,
            bearingDeg = 182.0,
            nowMs = 21_000L,
            committedStreetBearingDeg = 180.0,
            isActiveNav = false
        )
        assertEquals("Bryant Ave", backToBryant)

        // Another 1-tick flash > 2,500 ms later must still be rejected as tick 1
        val flash2 = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 25.0,
            lat = 41.0255,
            lng = -73.7600,
            bearingDeg = 185.0,
            nowMs = 24_000L,
            committedStreetBearingDeg = 180.0,
            isActiveNav = false
        )
        assertEquals("Bryant Ave", flash2)

        // Second consecutive tick >= 2,500 ms after flash2 commits
        val confirmed = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 25.0,
            lat = 41.0250,
            lng = -73.7600,
            bearingDeg = 185.0,
            nowMs = 26_500L,
            committedStreetBearingDeg = 180.0,
            isActiveNav = false
        )
        assertEquals("Mamaroneck Ave", confirmed)
    }

    @Test
    fun turnGreaterThan45Deg_commitsImmediatelyOnTick1() {
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()

        val turned = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 22.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 85.0, // 85 deg delta from 0 deg committed bearing (> 45 deg)
            nowMs = 30_000L,
            committedStreetBearingDeg = 0.0,
            isActiveNav = false
        )
        assertEquals("Mamaroneck Ave", turned)
    }

    @Test
    fun activeNavStepAdvance_andTurnManeuverWithin35m_commitImmediatelyOnTick1() {
        // (1) Step advance bypass (0 ms, tick 1) even with small heading delta
        val stepAdvanceDebouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        val afterStepAdvance = stepAdvanceDebouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 28.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 95.0,
            nowMs = 40_000L,
            activeRouteLegBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 3,
            activeStepIndexAdvanced = true
        )
        assertEquals("Mamaroneck Ave", afterStepAdvance)

        // (2) <= 35 m non-straight turn maneuver onto matching nextStepRoadName commits on tick 1
        val turnZoneDebouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        val within35m = turnZoneDebouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 20.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 95.0,
            nowMs = 45_000L,
            activeRouteLegBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 2,
            remainingManeuverDistanceMeters = 35,
            isNonStraightTurnManeuver = RadarForegroundService.isNonStraightTurnManeuverDirection(ManeuverDirection.RIGHT),
            nextStepRoadName = "Mamaroneck Ave"
        )
        assertEquals("Mamaroneck Ave", within35m)

        // (3) > 35 m away from turn still holds against 1-tick flash
        val farDebouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        val beyond35m = farDebouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "Mamaroneck Ave",
            speedMph = 20.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 95.0,
            nowMs = 46_000L,
            activeRouteLegBearingDeg = 90.0,
            isActiveNav = true,
            activeStepIndex = 2,
            remainingManeuverDistanceMeters = 45,
            isNonStraightTurnManeuver = RadarForegroundService.isNonStraightTurnManeuverDirection(ManeuverDirection.RIGHT),
            nextStepRoadName = "Mamaroneck Ave"
        )
        assertEquals("Bryant Ave", beyond35m)
        assertFalse(RadarForegroundService.isNonStraightTurnManeuverDirection(ManeuverDirection.STRAIGHT))
        assertFalse(RadarForegroundService.isNonStraightTurnManeuverDirection(ManeuverDirection.DEPART))
        assertFalse(RadarForegroundService.isNonStraightTurnManeuverDirection(ManeuverDirection.ARRIVE))
    }

    @Test
    fun sameStreetHouseNumberEnrichment_andBlankCurrentStreet_commitOnTick1() {
        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()

        val initial = debouncer.evaluate(
            currentStreet = "",
            candidateStreet = "Bryant Ave",
            speedMph = 25.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 90.0,
            nowMs = 50_000L,
            committedStreetBearingDeg = 90.0,
            isActiveNav = false
        )
        assertEquals("Bryant Ave", initial)

        val enriched = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "120 Bryant Ave",
            speedMph = 25.0,
            lat = 41.0260,
            lng = -73.7598,
            bearingDeg = 92.0,
            nowMs = 50_500L,
            committedStreetBearingDeg = 90.0,
            isActiveNav = false
        )
        assertEquals("120 Bryant Ave", enriched)
    }

    @Test
    fun losslessShieldPreservation_keepsRouteShieldTokensIntactOnCommittedStrings() {
        assertTrue(RadarForegroundService.looksLikeStreetOrAddress("I-95 S"))
        assertTrue(RadarForegroundService.looksLikeStreetOrAddress("NY-153"))
        assertTrue(RadarForegroundService.looksLikeStreetOrAddress("NY-153 • 120 Bryant Ave"))

        val highwayResolved = ResolvedRoadLimit(
            limitMph = 55,
            roadName = "I-95 S",
            formattedAddress = "New England Thruway, White Plains, NY"
        )
        assertEquals(
            "I-95 S",
            RadarForegroundService.resolvePreferredTomTomStreet(highwayResolved, isExplicitHighway = true)
        )

        val stateRouteResolved = ResolvedRoadLimit(
            limitMph = 40,
            roadName = "NY-153 • 120 Bryant Ave",
            formattedAddress = "120 Bryant Ave"
        )
        assertEquals(
            "NY-153 • 120 Bryant Ave",
            RadarForegroundService.resolvePreferredTomTomStreet(stateRouteResolved, isExplicitHighway = false)
        )

        val debouncer = AddressDisplayFormatter.LowSpeedStreetSwitchDebouncer()
        val committedInterstate = debouncer.evaluate(
            currentStreet = "",
            candidateStreet = "I-95 S",
            speedMph = 60.0,
            lat = 40.9800,
            lng = -73.6800,
            bearingDeg = 210.0,
            nowMs = 60_000L
        )
        assertEquals("I-95 S", committedInterstate)

        val committedStateRoute = debouncer.evaluate(
            currentStreet = "Bryant Ave",
            candidateStreet = "NY-153 • 120 Bryant Ave",
            speedMph = 30.0,
            lat = 41.0260,
            lng = -73.7600,
            bearingDeg = 90.0,
            nowMs = 61_000L,
            committedStreetBearingDeg = 90.0
        )
        assertEquals("NY-153 • 120 Bryant Ave", committedStateRoute)
    }

    @Test
    fun activeRouteLegBearing_resolvesForwardEastwardPolylineBearing() {
        val route = listOf(
            LatLngPoint(41.0260, -73.7600),
            LatLngPoint(41.0260, -73.7550)
        )
        val bearing = RadarForegroundService.resolveActiveRouteLegBearingDeg(
            lat = 41.0260,
            lng = -73.7600,
            routePoints = route,
            activeStep = OpenRouteStep(
                instruction = "Continue on Bryant Ave",
                roadName = "Bryant Ave",
                maneuverLat = 41.0260,
                maneuverLng = -73.7550,
                distanceMeters = 420,
                durationSeconds = 35
            )
        )
        assertTrue("Expected eastward bearing near 90 deg, got $bearing", bearing != null && bearing in 85.0..95.0)
    }

    // -------------------------------------------------------------------------
    // Bug A — `isDetectorGpsLost` Helper & Transition Retention
    // -------------------------------------------------------------------------

    @Test
    fun isDetectorGpsLostForGarageMode_enforcesConnectionCapabilityGpsAndSpeedWindow() {
        // Connected GPS-capable detector reporting GPS:LOST at 9.0 mph (<= 15.0 mph) -> true
        assertTrue(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 9.0,
                isAlreadyLatched = false
            )
        )

        // Indoor cold start (null speed) -> true
        assertTrue(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = null,
                isAlreadyLatched = false
            )
        )

        // 16.0 mph: false before latch (> 15.0 mph), true while already latched (<= 17.0 mph)
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 16.0,
                isAlreadyLatched = false
            )
        )
        assertTrue(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 16.0,
                isAlreadyLatched = true
            )
        )

        // > 17.0 mph -> false even while latched
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 17.1,
                isAlreadyLatched = true
            )
        )

        // Disconnected, non-GPS detector, GPS locked, or unknown lock state -> false
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = false,
                supportsDetectorGps = true,
                detectorGpsLocked = false,
                vehicleSpeedMph = 5.0
            )
        )
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = false,
                detectorGpsLocked = false,
                vehicleSpeedMph = 5.0
            )
        )
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = true,
                vehicleSpeedMph = 5.0
            )
        )
        assertFalse(
            RadarForegroundService.isDetectorGpsLostForGarageMode(
                isDetectorConnected = true,
                supportsDetectorGps = true,
                detectorGpsLocked = null,
                vehicleSpeedMph = 5.0
            )
        )
    }

    @Test
    fun gpsLossTransitionGuard_preventsLivePhoneGnssFromClearingGarageMode_whileDetectorGpsLostInSavedZone() {
        val garageState = GpsLossMuteState(
            isGpsLost = false,
            isMutedForGpsLoss = true,
            entryLat = 41.0260,
            entryLng = -73.7600,
            entryRoadName = "14 Guernsey Ave",
            matchedZoneId = "zone_home_garage",
            matchedZoneLabel = "Home Garage",
            lostSinceMs = 1_000L
        )

        val retained = RadarForegroundService.resolveEffectiveGpsLossTransitionState(
            nextState = garageState,
            isNextGeofenceGarage = true,
            isNextSavedGarage = true,
            retainNextSavedZoneMute = false,
            isSimulationIsolationActive = false,
            hasLivePhoneGnssFix = true,
            movingFalseGarageGuarded = false,
            isDetectorGpsLost = true,
            isDetectorGpsLostInMatchingGarageZone = true
        )
        assertTrue(retained.isMutedForGpsLoss)
        assertEquals("zone_home_garage", retained.matchedZoneId)

        // Once detector GPS recovers (isDetectorGpsLost = false), live phone GNSS clears Garage Mode
        val cleared = RadarForegroundService.resolveEffectiveGpsLossTransitionState(
            nextState = garageState,
            isNextGeofenceGarage = true,
            isNextSavedGarage = true,
            retainNextSavedZoneMute = false,
            isSimulationIsolationActive = false,
            hasLivePhoneGnssFix = true,
            movingFalseGarageGuarded = false,
            isDetectorGpsLost = false,
            isDetectorGpsLostInMatchingGarageZone = false
        )
        assertFalse(cleared.isMutedForGpsLoss)
        assertNull(cleared.matchedZoneId)
    }

    @Test
    fun garageMuteBleTxGate_allowsDetectorGpsLostOverride_andPreservesDefaultFalseBehavior() {
        val settings = RadarHudSettings()
        val phoneLockedButGarageMuted = GpsLossMuteState(
            isGpsLost = false,
            isMutedForGpsLoss = true,
            matchedZoneId = "zone_home_garage",
            matchedZoneLabel = "Home Garage"
        )

        // Default isDetectorGpsLost = false stays blocked (Build 107 regression guard)
        assertFalse(
            RadarForegroundService.shouldAllowGarageMuteBleTxForState(
                state = phoneLockedButGarageMuted,
                activeBand = RadarBand.K,
                settings = settings,
                lastTxMs = 0L,
                lastZoneId = null,
                nextZoneId = "zone_home_garage",
                nowMs = 10_000L
            )
        )

        // With isDetectorGpsLost = true, Garage Mute BLE TX is allowed
        assertTrue(
            RadarForegroundService.shouldAllowGarageMuteBleTxForState(
                state = phoneLockedButGarageMuted,
                activeBand = RadarBand.K,
                settings = settings,
                lastTxMs = 0L,
                lastZoneId = null,
                nextZoneId = "zone_home_garage",
                nowMs = 10_000L,
                isDetectorGpsLost = true
            )
        )
    }
}
