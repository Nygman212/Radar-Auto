package com.example.service

import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LatLngPoint
import com.example.state.ParkedVehiclePin
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarHudSettings
import com.example.uniden.RadarAdapterCoordinator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Pure-JVM JUnit 4 verification suite (zero Robolectric) for Build 108 Slice 2 (Bug A Core):
 * 1. Saved-Garage `isDetectorGpsLost` ramp-speed latch (`<= 15.0 mph` entry / `<= 17.0 mph` hold
 *    + `2,500 ms` spike delay) with indoor Android FLP Wi-Fi immunity (`< 25 m` / `<= 85 m`).
 * 2. Cold-start fallback coordinate seeding (`lastGoodLat == null` / `lastGoodFixAtMs == 0L`).
 * 3. Outside-zone guard & permanent `Ka`/`Laser`/`POP` protection during unplanned road `GPS:LOST`.
 * 4. Crisp outdoor GNSS (`isDetectorGpsLost = false`) never activates Garage Mode.
 * 5. `UnidenTelemetryCoordinator` BLE `field[7] == 1` retry (`1,500 ms` cooldown) and HUD
 *    `effectiveAlert.isMuted` gating on confirmed `field[7] in 2..6` or active post-TX holdover.
 */
class GarageModeAndBleMuteSyncTest {

    private val garageLat = 41.0500
    private val garageLng = -73.8500
    private val outsideLat = 41.1200
    private val outsideLng = -73.9200

    private val savedGarageZone = GpsLossZone(
        id = "garage_work_1",
        label = "Work Parking Garage",
        entryLat = garageLat,
        entryLng = garageLng,
        radiusMeters = GpsSignalLossMonitor.DEFAULT_ZONE_RADIUS_METERS,
        enabled = true
    )

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
    }

    @After
    fun tearDown() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.clearPostMuteTxSilenceHoldover()
    }

    @Test
    fun savedGarageDetectorGpsLost_latchesAtRampSpeedAndResistsIndoorFlpCrispFixes() {
        val monitor = GpsSignalLossMonitor()
        val zones = listOf(savedGarageZone)

        // Entry inside Saved Garage Zone with detector GPS:LOST, indoor Wi-Fi FLP accuracy (18 m),
        // and ramp speed 9.0 mph (<= 15.0 mph): must latch immediately without counting crisp fixes.
        val (latched, matchedZone) = monitor.onCoordinatesUpdate(
            lat = garageLat + 0.0002,
            lng = garageLng,
            accuracyMeters = 18f,
            roadName = "Garage Ramp",
            savedZones = zones,
            nowMs = 10_000L,
            speedMph = 9.0,
            carHardwareSpeedMph = 9.0,
            isDetectorGpsLost = true
        )
        assertTrue("Expected Saved Garage Mute to latch on detector GPS:LOST", latched.isMutedForGpsLoss)
        assertTrue("Expected isGpsLost = true while latched", latched.isGpsLost)
        assertEquals(savedGarageZone.id, latched.matchedZoneId)
        assertEquals(savedGarageZone.id, matchedZone?.id)
        assertEquals(0, monitor.consecutiveCrispOutdoorFixCount())

        // Repeated indoor FLP fixes (< 25 m) while detector GPS:LOST remains true inside the zone
        // must NOT increment consecutiveCrispOutdoorFixes or prematurely clear Garage Mode.
        for (i in 1..4) {
            val (retained, _) = monitor.onCoordinatesUpdate(
                lat = garageLat + 0.0002,
                lng = garageLng,
                accuracyMeters = 18f,
                roadName = "Garage Ramp",
                savedZones = zones,
                nowMs = 10_000L + i * 1_000L,
                speedMph = 9.0,
                carHardwareSpeedMph = 9.0,
                isDetectorGpsLost = true
            )
            assertTrue("Garage Mode must stay latched on indoor FLP fix #$i", retained.isMutedForGpsLoss)
            assertEquals(savedGarageZone.id, retained.matchedZoneId)
            assertEquals(0, monitor.consecutiveCrispOutdoorFixCount())
        }

        // Direct pure-JVM geofence helper agrees for isDetectorGpsLost = true at ramp speed 9.0 mph
        val eval = GpsSignalLossMonitor.evaluateGeofenceGarageZone(
            lat = garageLat + 0.0002,
            lng = garageLng,
            speedMph = 9.0,
            savedZones = zones,
            isGpsSignalDegradedOrLost = false,
            isDetectorGpsLost = true
        )
        assertTrue(eval.isGeofenceGarageMuteActive)
        assertEquals(savedGarageZone.id, eval.matchedZone?.id)
    }

    @Test
    fun savedGarageDetectorGpsLost_alreadyLatchedStaysLatchedAt16MphWithinExitCeiling() {
        val monitor = GpsSignalLossMonitor()
        val zones = listOf(savedGarageZone)

        val (latched, _) = monitor.onCoordinatesUpdate(
            lat = garageLat + 0.0002,
            lng = garageLng,
            accuracyMeters = 18f,
            roadName = "Garage Ramp",
            savedZones = zones,
            nowMs = 20_000L,
            speedMph = 9.0,
            carHardwareSpeedMph = 9.0,
            isDetectorGpsLost = true
        )
        assertTrue(latched.isMutedForGpsLoss)

        // Already latched at 16.0 mph (<= 17.0 mph GARAGE_GEOFENCE_EXIT_SPEED_MPH) -> stays latched
        val (retainedAt16, _) = monitor.onCoordinatesUpdate(
            lat = garageLat + 0.0003,
            lng = garageLng,
            accuracyMeters = 18f,
            roadName = "Garage Ramp",
            savedZones = zones,
            nowMs = 21_500L,
            speedMph = 16.0,
            carHardwareSpeedMph = 16.0,
            isDetectorGpsLost = true
        )
        assertTrue("Latched garage mute must remain active at 16.0 mph (<= 17.0 mph)", retainedAt16.isMutedForGpsLoss)
        assertEquals(savedGarageZone.id, retainedAt16.matchedZoneId)
        assertEquals(0, monitor.consecutiveCrispOutdoorFixCount())

        // Watchdog tick at 16.0 mph also retains the latch
        val (watchdogRetained, _) = monitor.onWatchdogTick(
            savedZones = zones,
            nowMs = 23_000L,
            liveGnssSpeedMph = 16.0,
            carHardwareSpeedMph = 16.0,
            isDetectorGpsLost = true
        )
        assertTrue(watchdogRetained.isMutedForGpsLoss)
        assertEquals(savedGarageZone.id, watchdogRetained.matchedZoneId)

        // Pure-JVM geofence helper retains at 16.0 mph when activeZoneId is set
        val evalRetained = GpsSignalLossMonitor.evaluateGeofenceGarageZone(
            lat = garageLat + 0.0003,
            lng = garageLng,
            speedMph = 16.0,
            savedZones = zones,
            activeZoneId = savedGarageZone.id,
            isGpsSignalDegradedOrLost = false,
            isDetectorGpsLost = true
        )
        assertTrue(evalRetained.isGeofenceGarageMuteActive)
        assertEquals(savedGarageZone.id, evalRetained.matchedZone?.id)
    }

    @Test
    fun outsideSavedGarageZone_detectorGpsLostNeverActivatesGarageModeAndProtectsPriorityBands() {
        val monitor = GpsSignalLossMonitor()
        val zones = listOf(savedGarageZone)

        // Confirm point is outside any saved zone
        assertNull(monitor.findMatchingZone(LatLngPoint(outsideLat, outsideLng), zones))

        // Crisp outdoor/road fix outside saved zones with detector GPS:LOST must NOT activate Garage Mode
        val (roadState, matched) = monitor.onCoordinatesUpdate(
            lat = outsideLat,
            lng = outsideLng,
            accuracyMeters = 18f,
            roadName = "Interstate 95",
            savedZones = zones,
            nowMs = 30_000L,
            speedMph = 9.0,
            carHardwareSpeedMph = 9.0,
            isDetectorGpsLost = true
        )
        assertFalse(roadState.isMutedForGpsLoss)
        assertNull(roadState.matchedZoneId)
        assertNull(matched)

        // Geofence helper also returns inactive outside all saved zones
        val outsideEval = GpsSignalLossMonitor.evaluateGeofenceGarageZone(
            lat = outsideLat,
            lng = outsideLng,
            speedMph = 9.0,
            savedZones = zones,
            isGpsSignalDegradedOrLost = false,
            isDetectorGpsLost = true
        )
        assertFalse(outsideEval.isGeofenceGarageMuteActive)
        assertNull(outsideEval.matchedZone)

        // Even during unplanned road GPS loss (matchedZoneId == null), Ka / Laser / POP remain unmuted
        val unplannedRoadGpsLoss = GpsLossMuteState(
            isGpsLost = true,
            isMutedForGpsLoss = true,
            matchedZoneId = null,
            matchedZoneLabel = null
        )
        val allowAllGarageSettings = RadarHudSettings(
            garageMuteAllowKa = true,
            garageMuteAllowLaser = true,
            garageMuteAllowPop = true
        )
        assertFalse(
            "Ka must stay unmuted on unplanned road GPS:LOST",
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedRoadGpsLoss, RadarBand.KA, allowAllGarageSettings)
        )
        assertFalse(
            "Laser must stay unmuted on unplanned road GPS:LOST",
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedRoadGpsLoss, RadarBand.LASER, allowAllGarageSettings)
        )
        assertFalse(
            "POP must stay unmuted on unplanned road GPS:LOST",
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedRoadGpsLoss, RadarBand.POP, allowAllGarageSettings)
        )
        assertTrue(
            "K remains suppressible during GPS loss",
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(unplannedRoadGpsLoss, RadarBand.K, allowAllGarageSettings)
        )
    }

    @Test
    fun coldStartWithNullLastGoodLat_seedsFallbackCoordinatesAndLatchesSavedGarage() {
        val zones = listOf(savedGarageZone)

        // Case 1: Cold start where first incoming fix is severely degraded (> 85 m) with isDetectorGpsLost = true
        val degradedColdMonitor = GpsSignalLossMonitor()
        val (coldDegradedState, coldDegradedZone) = degradedColdMonitor.onCoordinatesUpdate(
            lat = garageLat + 0.0001,
            lng = garageLng,
            accuracyMeters = 140f,
            roadName = "Basement Level 2",
            savedZones = zones,
            nowMs = 40_000L,
            speedMph = 0.0,
            carHardwareSpeedMph = 0.0,
            isDetectorGpsLost = true
        )
        assertTrue("Cold start degraded fix should seed coords and latch Saved Garage", coldDegradedState.isMutedForGpsLoss)
        assertTrue(coldDegradedState.isGpsLost)
        assertEquals(savedGarageZone.id, coldDegradedState.matchedZoneId)
        assertEquals(savedGarageZone.id, coldDegradedZone?.id)
        assertNotNull(coldDegradedState.entryLat)
        assertNotNull(coldDegradedState.entryLng)

        // Case 2: Pure watchdog cold start with zero prior fixes, seeded from RadarAppState.parkedVehiclePin
        val activeVehicleId = RadarAppState.activeVehicleProfile.value.id
        RadarAppState.hydrateParkedVehiclePins(
            mapOf(
                activeVehicleId to ParkedVehiclePin(
                    vehicleId = activeVehicleId,
                    lat = garageLat,
                    lon = garageLng,
                    entryBearingDeg = 90f,
                    savedAtMs = 39_000L,
                    isAtHomeGarage = true
                )
            )
        )
        val watchdogColdMonitor = GpsSignalLossMonitor()
        val (watchdogColdState, watchdogColdZone) = watchdogColdMonitor.onWatchdogTick(
            savedZones = zones,
            nowMs = 41_000L,
            liveGnssSpeedMph = 0.0,
            carHardwareSpeedMph = 0.0,
            isDetectorGpsLost = true
        )
        assertTrue("Watchdog cold start should seed from parkedVehiclePin and latch Saved Garage", watchdogColdState.isMutedForGpsLoss)
        assertTrue(watchdogColdState.isGpsLost)
        assertEquals(savedGarageZone.id, watchdogColdState.matchedZoneId)
        assertEquals(savedGarageZone.id, watchdogColdZone?.id)
    }

    @Test
    fun crispOutdoorGnssWithDetectorGpsLostFalse_neverActivatesGarageMode() {
        val monitor = GpsSignalLossMonitor()
        val zones = listOf(savedGarageZone)

        // Crisp outdoor fix inside saved garage radius with isDetectorGpsLost = false (default)
        val (outdoorState, outdoorZone) = monitor.onCoordinatesUpdate(
            lat = garageLat + 0.0001,
            lng = garageLng,
            accuracyMeters = 10f,
            roadName = "Main St",
            savedZones = zones,
            nowMs = 50_000L,
            speedMph = 8.0,
            carHardwareSpeedMph = 8.0,
            isDetectorGpsLost = false
        )
        assertFalse(outdoorState.isMutedForGpsLoss)
        assertFalse(outdoorState.isGpsLost)
        assertNull(outdoorState.matchedZoneId)
        assertNull(outdoorZone)
        assertEquals(1, monitor.consecutiveCrispOutdoorFixCount())

        // Geofence helper with both flags false must always stay inactive
        val eval = GpsSignalLossMonitor.evaluateGeofenceGarageZone(
            lat = garageLat + 0.0001,
            lng = garageLng,
            speedMph = 8.0,
            savedZones = zones,
            isGpsSignalDegradedOrLost = false,
            isDetectorGpsLost = false
        )
        assertFalse(eval.isGeofenceGarageMuteActive)
        assertNull(eval.matchedZone)
    }

    @Test
    fun unidenBleField7MuteSync_retriesOnAudibleField7WithCooldownAndGatesHudIsMuted() {
        val t0 = 100_000L
        assertEquals(1_500L, UnidenTelemetryCoordinator.AUTO_BLE_MUTE_COOLDOWN_MS)

        // 1. Non-protected bands (K, X, MRCD) with field[7] == 1 and inactive holdover trigger retry
        for (band in listOf(RadarBand.K, RadarBand.X, RadarBand.MRCD)) {
            assertTrue(
                "Expected BTreqMUTE:1 retry for audible $band (field[7]==1) after cooldown",
                UnidenTelemetryCoordinator.shouldRetryAppSuppressionBleMute(
                    band = band,
                    hardwareMuteCode = 1,
                    isUnidenAdapter = true,
                    supportsRemoteMute = true,
                    isPostMuteHoldoverActive = false,
                    nowMs = t0 + 1_500L,
                    lastAutoBleMuteTxAtMs = t0,
                    isAllowedByGarageRule = false
                )
            )
            // Blocked while within AUTO_BLE_MUTE_COOLDOWN_MS (1,500 ms)
            assertFalse(
                "Expected 1,500 ms cooldown gate to block early retry for $band",
                UnidenTelemetryCoordinator.shouldRetryAppSuppressionBleMute(
                    band = band,
                    hardwareMuteCode = 1,
                    isUnidenAdapter = true,
                    supportsRemoteMute = true,
                    isPostMuteHoldoverActive = false,
                    nowMs = t0 + 1_499L,
                    lastAutoBleMuteTxAtMs = t0,
                    isAllowedByGarageRule = false
                )
            )
            // Blocked while post-TX holdover is active
            assertFalse(
                "Expected active post-TX holdover to suppress duplicate retry for $band",
                UnidenTelemetryCoordinator.shouldRetryAppSuppressionBleMute(
                    band = band,
                    hardwareMuteCode = 1,
                    isUnidenAdapter = true,
                    supportsRemoteMute = true,
                    isPostMuteHoldoverActive = true,
                    nowMs = t0 + 2_000L,
                    lastAutoBleMuteTxAtMs = t0,
                    isAllowedByGarageRule = false
                )
            )
            // Blocked once hardware confirms muted (field[7] in 2..6)
            for (mutedCode in 2..6) {
                assertFalse(
                    "Confirmed field[7]==$mutedCode must not trigger retry for $band",
                    UnidenTelemetryCoordinator.shouldRetryAppSuppressionBleMute(
                        band = band,
                        hardwareMuteCode = mutedCode,
                        isUnidenAdapter = true,
                        supportsRemoteMute = true,
                        isPostMuteHoldoverActive = false,
                        nowMs = t0 + 2_000L,
                        lastAutoBleMuteTxAtMs = t0,
                        isAllowedByGarageRule = false
                    )
                )
            }
        }

        // 2. Protected bands (Ka, Laser, POP) are blocked when not explicitly allowed by a Saved Garage rule
        for (protectedBand in listOf(RadarBand.KA, RadarBand.LASER, RadarBand.POP)) {
            assertFalse(
                "$protectedBand must never auto-retry mute outside allowed garage rules",
                UnidenTelemetryCoordinator.shouldRetryAppSuppressionBleMute(
                    band = protectedBand,
                    hardwareMuteCode = 1,
                    isUnidenAdapter = true,
                    supportsRemoteMute = true,
                    isPostMuteHoldoverActive = false,
                    nowMs = t0 + 2_000L,
                    lastAutoBleMuteTxAtMs = t0,
                    isAllowedByGarageRule = false
                )
            )
        }

        // 3. HUD effectiveAlert.isMuted gating:
        //    Do NOT optimistically paint isMuted = true while field[7] == 1 and holdover has expired.
        assertFalse(
            "HUD must NOT paint muted when field[7]==1 and holdover is inactive",
            UnidenTelemetryCoordinator.resolveEffectiveLockoutHudMuted(
                band = RadarBand.K,
                hardwareMuteCode = 1,
                isAlertAlreadyMuted = false,
                isUnidenAdapter = true,
                isPostMuteHoldoverActive = false,
                postMuteHoldoverExpectedMuted = null
            )
        )
        //    Paint muted while post-TX mute holdover is actively expecting mute
        assertTrue(
            "HUD may paint muted while post-TX mute holdover is active",
            UnidenTelemetryCoordinator.resolveEffectiveLockoutHudMuted(
                band = RadarBand.K,
                hardwareMuteCode = 1,
                isAlertAlreadyMuted = false,
                isUnidenAdapter = true,
                isPostMuteHoldoverActive = true,
                postMuteHoldoverExpectedMuted = true
            )
        )
        //    Paint muted once detector confirms field[7] in 2..6
        for (mutedCode in 2..6) {
            assertTrue(
                "HUD must paint muted when field[7]==$mutedCode confirms hardware mute",
                UnidenTelemetryCoordinator.resolveEffectiveLockoutHudMuted(
                    band = RadarBand.K,
                    hardwareMuteCode = mutedCode,
                    isAlertAlreadyMuted = false,
                    isUnidenAdapter = true,
                    isPostMuteHoldoverActive = false,
                    postMuteHoldoverExpectedMuted = null
                )
            )
        }
        //    Legacy / non-field[7] alert (hardwareMuteCode == null) preserves existing lockout behavior
        assertTrue(
            UnidenTelemetryCoordinator.resolveEffectiveLockoutHudMuted(
                band = RadarBand.MRCD,
                hardwareMuteCode = null,
                isAlertAlreadyMuted = false,
                isUnidenAdapter = true,
                isPostMuteHoldoverActive = false,
                postMuteHoldoverExpectedMuted = null
            )
        )
    }
}
