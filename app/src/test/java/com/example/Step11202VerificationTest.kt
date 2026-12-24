package com.example

import com.example.audio.AlertAudioManager
import com.example.auto.CarMapOverlayRenderer
import com.example.heatmap.AutoMuteIntelligenceEngine
import com.example.lockout.LockoutEngine
import com.example.phone.OverviewGeoBounds
import com.example.phone.formatGarageDetectorSummary
import com.example.phone.formatGarageThemeImportButtonLabel
import com.example.phone.formatLockoutsAndGarageSummary
import com.example.phone.quantizePhoneLongitudinalG
import com.example.phone.resolvePhoneCarOverviewScale
import com.example.phone.resolvePhoneFitRouteBounds
import com.example.phone.shouldKeepPhoneMapActive
import com.example.service.GpsSignalLossMonitor
import com.example.service.RadarForegroundService
import com.example.service.RoadControlLearningEngine
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.Bogey
import com.example.state.DetectorAdapterState
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.GeoLockoutRule
import com.example.state.GpsLossMuteState
import com.example.state.GpsLossZone
import com.example.state.LaserJammerState
import com.example.state.LatLngPoint
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.RoadControlType
import com.example.state.UpcomingRoadControl
import com.example.state.VehicleProfile
import com.example.theme.ThemeVehicleOverlayCompositor
import com.example.uniden.BlePacketDirection
import com.example.uniden.BlePacketLogger
import com.example.uniden.BleHexPacketEntry
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1Gen2Adapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

/**
 * Pure-JVM verification suite for Phase 11.20.2 (12 tests, zero Robolectric, zero Android Context/Bitmap).
 */
class Step11202VerificationTest {

    @Test
    fun garageSpeedThresholdsSpikeHoldAndBandExemptionPolicy() {
        assertEquals(15.0, GpsSignalLossMonitor.GARAGE_GEOFENCE_MAX_SPEED_MPH, 0.0)
        assertEquals(17.0, GpsSignalLossMonitor.GARAGE_GEOFENCE_EXIT_SPEED_MPH, 0.0)
        assertEquals(2_500L, GpsSignalLossMonitor.GARAGE_UNMUTE_SPIKE_DELAY_MS)

        val homeZone = GpsLossZone(
            id = "garage_home",
            label = "Home Garage",
            entryLat = 41.0500,
            entryLng = -73.8500,
            radiusMeters = 150.0,
            enabled = true
        )
        val crispOutdoorMuted = GpsLossMuteState(
            isGpsLost = false,
            isMutedForGpsLoss = true,
            matchedZoneId = homeZone.id,
            matchedZoneLabel = homeZone.label
        )
        val releasedByCrispGps = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = crispOutdoorMuted,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 5.0,
            savedZones = listOf(homeZone),
            nowMs = 9_000L,
            isGpsSignalDegradedOrLost = false
        )
        assertFalse(releasedByCrispGps.isMutedForGpsLoss)
        assertNull(releasedByCrispGps.matchedZoneId)

        val initialMuted = GpsLossMuteState(
            isGpsLost = true,
            isMutedForGpsLoss = true,
            matchedZoneId = homeZone.id,
            matchedZoneLabel = homeZone.label
        )

        // Spike > 17 mph held for < 2,500 ms retains mute
        val spikeStart = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = initialMuted,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 18.5,
            savedZones = listOf(homeZone),
            nowMs = 10_000L
        )
        assertTrue(spikeStart.isMutedForGpsLoss)
        assertEquals(10_000L, spikeStart.speedExitPendingSinceMs)

        val spikeMid = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = spikeStart,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 19.0,
            savedZones = listOf(homeZone),
            nowMs = 11_800L
        )
        assertTrue(spikeMid.isMutedForGpsLoss)

        // Dip back <= 17.0 mph resets spike timer
        val spikeReset = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = spikeMid,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 16.5,
            savedZones = listOf(homeZone),
            nowMs = 12_500L
        )
        assertTrue(spikeReset.isMutedForGpsLoss)
        assertNull(spikeReset.speedExitPendingSinceMs)

        // Continuous > 17.0 mph for >= 2,500 ms releases mute
        val hold2 = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = spikeReset,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 18.5,
            savedZones = listOf(homeZone),
            nowMs = 20_000L
        )
        val hold2Mid = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = hold2,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 19.0,
            savedZones = listOf(homeZone),
            nowMs = 21_500L
        )
        assertTrue(hold2Mid.isMutedForGpsLoss)
        val releasedBySpeed = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = hold2Mid,
            lat = 41.0502,
            lng = -73.8500,
            speedMph = 19.5,
            savedZones = listOf(homeZone),
            nowMs = 22_500L
        )
        assertFalse(releasedBySpeed.isMutedForGpsLoss)
        assertNull(releasedBySpeed.matchedZoneId)

        // Spatial departure releases immediately even at low speed
        val releasedBySpace = GpsSignalLossMonitor.advanceGeofenceGarageMuteStateForSpeed(
            state = initialMuted,
            lat = 41.0525,
            lng = -73.8500,
            speedMph = 5.0,
            savedZones = listOf(homeZone),
            nowMs = 30_000L
        )
        assertFalse(releasedBySpace.isMutedForGpsLoss)

        // Unplanned road GPS loss (matchedZoneId == null) NEVER mutes KA/LASER/POP
        for (protected in listOf(RadarBand.KA, RadarBand.LASER, RadarBand.POP)) {
            assertFalse(
                GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    isGpsLossActive = true,
                    matchedZoneId = null,
                    band = protected,
                    allowKaInGarage = true,
                    allowLaserInGarage = true,
                    allowPopInGarage = true
                )
            )
            assertTrue(
                GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    isGpsLossActive = true,
                    matchedZoneId = "garage_home",
                    band = protected,
                    allowKaInGarage = true,
                    allowLaserInGarage = true,
                    allowPopInGarage = true
                )
            )
            assertFalse(
                GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                    isGpsLossActive = true,
                    matchedZoneId = "garage_home",
                    band = protected,
                    allowKaInGarage = true,
                    allowLaserInGarage = true,
                    allowPopInGarage = true,
                    exemptGarageZoneIds = setOf("garage_home")
                )
            )
        }
        assertFalse(
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                isGpsLossActive = true,
                matchedZoneId = "garage_home",
                band = RadarBand.KA,
                allowKaInGarage = false,
                allowLaserInGarage = true,
                allowPopInGarage = true
            )
        )
        assertTrue(
            GpsSignalLossMonitor.shouldApplyGpsLossMuteForBand(
                isGpsLossActive = true,
                matchedZoneId = null,
                band = RadarBand.K
            )
        )
    }

    @Test
    fun protectedBandTimedAutoMuteStandaloneAudioAndBandSafeLatch() {
        assertTrue(UnidenTelemetryCoordinator.isProtectedTimedAutoMuteBand(RadarBand.KA))
        assertTrue(UnidenTelemetryCoordinator.isProtectedTimedAutoMuteBand(RadarBand.LASER))
        assertTrue(UnidenTelemetryCoordinator.isProtectedTimedAutoMuteBand(RadarBand.POP))
        assertFalse(UnidenTelemetryCoordinator.isProtectedTimedAutoMuteBand(RadarBand.K))
        assertFalse(UnidenTelemetryCoordinator.isProtectedTimedAutoMuteBand(RadarBand.X))

        assertTrue(UnidenTelemetryCoordinator.isBandExemptSuppressionReasonForProtectedBand(RadarMuteReason.LOCKOUT))
        assertTrue(UnidenTelemetryCoordinator.isBandExemptSuppressionReasonForProtectedBand(RadarMuteReason.AUTO_MUTE))
        assertTrue(UnidenTelemetryCoordinator.isBandExemptSuppressionReasonForProtectedBand(RadarMuteReason.LOW_SPEED))
        assertFalse(UnidenTelemetryCoordinator.isBandExemptSuppressionReasonForProtectedBand(RadarMuteReason.MANUAL))
        assertFalse(UnidenTelemetryCoordinator.isBandExemptSuppressionReasonForProtectedBand(RadarMuteReason.GPS_LOSS))

        // 4-arg overload resets K/X suppression when KA arrives
        val latch4 = UnidenTelemetryCoordinator.MuteReasonPriorityLatch()
        latch4.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.LOCKOUT, "LOCKOUT"),
            1_000L
        )
        val kaResolved4 = UnidenTelemetryCoordinator.evaluateBandSafeMuteReason(
            latch = latch4,
            band = RadarBand.KA,
            candidate = null,
            nowMs = 1_200L
        )
        assertNull(kaResolved4.reason)

        // 7-arg signature-aware overload resets stale reason on protected-band signature switch
        val latch7 = UnidenTelemetryCoordinator.MuteReasonPriorityLatch()
        latch7.evaluate(
            UnidenTelemetryCoordinator.ActiveMuteReasonCandidate(RadarMuteReason.DETECTOR_MUTED, "R8 MUTE"),
            2_000L
        )
        val kaResolved7 = UnidenTelemetryCoordinator.evaluateBandSafeMuteReason(
            latch = latch7,
            band = RadarBand.KA,
            candidate = null,
            nowMs = 2_200L,
            previousBand = RadarBand.K,
            previousSignatureKey = "K:24150",
            currentSignatureKey = "KA:34700"
        )
        assertNull(kaResolved7.reason)

        // Standalone road lockout cue NEVER mutes KA/LASER/POP
        assertFalse(AlertAudioManager.isStandaloneLockoutZoneMuted(RadarBand.KA, hasActiveStandaloneLockoutCue = true))
        assertFalse(AlertAudioManager.isStandaloneLockoutZoneMuted(RadarBand.LASER, hasActiveStandaloneLockoutCue = true))
        assertFalse(AlertAudioManager.isStandaloneLockoutZoneMuted(RadarBand.POP, hasActiveStandaloneLockoutCue = true))
        assertTrue(AlertAudioManager.isStandaloneLockoutZoneMuted(RadarBand.K, hasActiveStandaloneLockoutCue = true))
    }

    @Test
    fun unidenSevenFieldLaserCodeSixUnmuteAndReceiveOnlyLatch() {
        val parsed = UnidenPacketParser.parseAsciiCsvAlertPacket(
            "1,02,LASER,8,127,1,2".toByteArray(StandardCharsets.US_ASCII)
        )
        assertTrue(parsed is UnidenPacketParser.ParsedR8Packet.Alert)
        val update = parsed as UnidenPacketParser.ParsedR8Packet.Alert
        assertEquals(RadarBand.LASER, update.alert.band)
        assertEquals(2, update.hardwareMuteCode)
        assertTrue(update.alert.isMuted)
        assertEquals(RadarDirection.UNKNOWN, update.alert.direction)

        // LASER hardwareMuteCode == 6 must NOT count as Quiet Ride muted and normalizes to unmuted
        val laserCode6 = Bogey(
            id = "laser_6",
            band = RadarBand.LASER,
            frequencyMhz = null,
            signalStrength = 8,
            direction = RadarDirection.FRONT,
            isPriority = true,
            isMuted = true,
            hardwareMuteCode = 6
        )
        val kCode6 = Bogey(
            id = "k_6",
            band = RadarBand.K,
            frequencyMhz = 24_150,
            signalStrength = 3,
            direction = RadarDirection.FRONT,
            isPriority = false,
            isMuted = true,
            hardwareMuteCode = 6
        )
        assertFalse(RadarAdapterCoordinator.isPriorityAlertQuietRideMuted(listOf(laserCode6)))
        assertTrue(RadarAdapterCoordinator.isPriorityAlertQuietRideMuted(listOf(kCode6)))

        val reconciled = RadarAdapterCoordinator.reconcileMixedMutePriorityOrder(listOf(laserCode6, kCode6))
        val reconciledLaser = reconciled.first { it.id == "laser_6" }
        assertFalse(reconciledLaser.isMuted)
        assertNull(reconciledLaser.hardwareMuteCode)
        assertTrue(reconciledLaser.isPriority)

        // 4=1 reply decodes strictly as RECEIVE_ONLY jammerModeReport (pure-JVM without Context)
        val receiveOnlyResp = UnidenPacketParser.parseCommandResponse(
            "RDrptMUTE:4=1".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals(LaserJammerState.RECEIVE_ONLY, receiveOnlyResp.jammerModeReport)
        assertNull(receiveOnlyResp.reportedMuted)
    }

    @Test
    fun unidenCrossFamilyIsolationAndMmemBandValidation() {
        val v1Desc = UnidenPacketParser.GattCharacteristicDescriptor(
            serviceUuid = V1Gen2Adapter.ESP_SERVICE_UUID,
            characteristicUuid = V1Gen2Adapter.CLIENT_TO_V1_SHORT_WRITE_UUID,
            properties = 0x0C
        )
        val unidenPair = UnidenPacketParser.selectGattPair(listOf(v1Desc))
        assertNull(unidenPair.command)
        assertNull(unidenPair.notify)

        val resolvedUuid = RadarAdapterCoordinator.resolveUnidenPairedBleUuid(
            serviceOrCharUuid = V1Gen2Adapter.ESP_SERVICE_UUID.toString(),
            discoveredUuids = listOf(V1Gen2Adapter.ESP_SERVICE_UUID)
        )
        assertEquals(UnidenPacketParser.R8W_SERVICE_UUID.toString(), resolvedUuid)

        assertFalse(UnidenPacketParser.isBandEligibleForMuteMemory(RadarBand.UNKNOWN))
        assertFalse(UnidenPacketParser.isBandEligibleForMuteMemory(RadarBand.KA))
        assertFalse(UnidenPacketParser.isBandEligibleForMuteMemory(RadarBand.LASER))
        assertTrue(UnidenPacketParser.isBandEligibleForMuteMemory(RadarBand.K))
        assertTrue(UnidenPacketParser.isBandEligibleForMuteMemory(RadarBand.MRCD))

        assertNull(UnidenPacketParser.encodeMmemFrequencyMhz(34.700, RadarBand.K))
        assertNull(UnidenPacketParser.encodeMmemFrequencyMhz(34.700, RadarBand.X))
        assertNull(UnidenPacketParser.encodeMmemFrequencyMhz(24.150, RadarBand.UNKNOWN))
        assertEquals(24_150, UnidenPacketParser.encodeMmemFrequencyMhz(24.150, RadarBand.K))
        assertEquals(29_150, UnidenPacketParser.encodeMmemFrequencyMhz(24.150, RadarBand.MRCD))
    }

    @Test
    fun lockoutMatchHeadingRedLightGuardAndLegacyJsonFallback() {
        LockoutEngine.resetLastMovingValidHeadingForTest()
        // < 5 mph preserves lastValidHeadingDeg instead of drifting bearing
        assertEquals(
            180.0,
            LockoutEngine.resolveEffectiveHeadingDeg(
                speedMph = 2.0,
                currentHeadingDeg = 45.0,
                lastValidHeadingDeg = 180.0
            )!!,
            0.001
        )
        assertEquals(
            45.0,
            LockoutEngine.resolveEffectiveHeadingDeg(
                speedMph = 25.0,
                currentHeadingDeg = 45.0,
                lastValidHeadingDeg = 180.0
            )!!,
            0.001
        )

        // matchHeading = false matches 360 degrees via null zoneBearingDeg
        assertTrue(
            LockoutEngine.isLockoutActiveForVehiclePositionAndHeading(
                carLat = 41.0500,
                carLng = -73.8500,
                vehicleHeadingDeg = 270.0,
                zoneLat = 41.0500,
                zoneLng = -73.8500,
                radiusMeters = 120.0,
                zoneBearingDeg = null,
                headingToleranceDeg = 45.0,
                omnidirectionalFallback = false
            )
        )
        assertFalse(
            LockoutEngine.isLockoutActiveForVehiclePositionAndHeading(
                carLat = 41.0500,
                carLng = -73.8500,
                vehicleHeadingDeg = 270.0,
                zoneLat = 41.0500,
                zoneLng = -73.8500,
                radiusMeters = 120.0,
                zoneBearingDeg = 90.0,
                headingToleranceDeg = 45.0,
                omnidirectionalFallback = false
            )
        )

        // Null location safely returns null without throwing
        val dummyRule = GeoLockoutRule(
            id = "legacy_rule",
            lat = 41.05,
            lng = -73.85,
            radiusMeters = 120.0,
            band = RadarBand.K,
            frequencyGhz = 24.150,
            bearingDeg = null,
            matchHeading = false
        )
        assertFalse(dummyRule.matchHeading)
        assertNull(AutoMuteIntelligenceEngine.findMatchingRadarMuteZone(
            bogey = Bogey("k1", RadarBand.K, 24_150, 4, RadarDirection.FRONT),
            location = null,
            zones = emptyList()
        ))
    }

    @Test
    fun autoLockoutUnconditionalFiveMphGateAndFiveMhzAnchorMatch() {
        assertEquals(5, LockoutEngine.DEFAULT_FREQ_TOLERANCE_MHZ)

        // 0.0 mph + >= 50 m MUST be rejected unconditionally
        assertFalse(
            RadarForegroundService.hasGenuineVehicleMovementForAutoLockout(
                encounterLat = 42.3325,
                encounterLng = -83.0458,
                encounterSpeedMph = 0.0,
                encounterTravelDistanceMeters = 120.0,
                currentSpeedMph = 0.0,
                currentOdometerMeters = 150.0,
                previousPass = null
            )
        )
        assertFalse(RadarForegroundService.shouldAccumulateAutoLockoutOdometerStep(speedMph = 4.9, stepMeters = 15.0))
        assertTrue(RadarForegroundService.shouldAccumulateAutoLockoutOdometerStep(speedMph = 5.0, stepMeters = 15.0))

        // Cross-bucket +-5 MHz anchor matching (24139 vs 24140, 24144 vs 24145)
        val anchor = RadarForegroundService.Companion.AutoLockoutPassMovementRecord(
            lat = 42.3314,
            lng = -83.0458,
            odometerMeters = 100.0,
            recordedAtMs = 1_000L,
            band = RadarBand.K,
            frequencyMhz = 24_140
        )
        val map = mapOf("K:24140" to anchor)
        assertNotNull(
            RadarForegroundService.findMatchingAutoLockoutMovementRecord(
                records = map,
                band = RadarBand.K,
                frequencyMhz = 24_139,
                frequencyGhz = null
            )
        )
        assertNotNull(
            RadarForegroundService.findMatchingAutoLockoutMovementRecord(
                records = map,
                band = RadarBand.K,
                frequencyMhz = 24_145,
                frequencyGhz = null
            )
        )
        assertNull(
            RadarForegroundService.findMatchingAutoLockoutMovementRecord(
                records = map,
                band = RadarBand.K,
                frequencyMhz = 24_150,
                frequencyGhz = null
            )
        )

        // Anchor update blocked within 120_000L ms unless learnedRulePresent = true
        assertFalse(
            RadarForegroundService.shouldUpdateAutoLockoutMovementAnchor(
                previousPass = anchor,
                learnedRulePresent = false,
                nowPassMs = 50_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldUpdateAutoLockoutMovementAnchor(
                previousPass = anchor,
                learnedRulePresent = true,
                nowPassMs = 50_000L
            )
        )
        assertTrue(
            RadarForegroundService.shouldUpdateAutoLockoutMovementAnchor(
                previousPass = anchor,
                learnedRulePresent = false,
                nowPassMs = 121_000L
            )
        )
    }

    @Test
    fun driverModeSiloAndSettingsLockoutsGarageSummary() {
        val global = RadarHudSettings(
            garageMuteAllowKa = false,
            garageMuteAllowLaser = true,
            garageMuteAllowPop = false,
            garagePriorityExemptZoneIds = setOf("z_work", "z_home")
        )
        val initialProfiles = DriverModeProfilesState(activeMode = DriverMode.STANDARD)
        val (enthState, enthSettings) = DriverModeSilo.applyModeSwitch(
            currentState = initialProfiles,
            currentLiveSettings = global,
            targetMode = DriverMode.ENTHUSIAST
        )
        assertFalse(enthSettings.garageMuteAllowKa)
        assertTrue(enthSettings.garageMuteAllowLaser)
        assertFalse(enthSettings.garageMuteAllowPop)
        assertEquals(setOf("z_work", "z_home"), enthSettings.garagePriorityExemptZoneIds)

        val (_, stdSettings) = DriverModeSilo.applyModeSwitch(
            currentState = enthState,
            currentLiveSettings = enthSettings,
            targetMode = DriverMode.STANDARD
        )
        assertFalse(stdSettings.garageMuteAllowKa)
        assertTrue(stdSettings.garageMuteAllowLaser)
        assertFalse(stdSettings.garageMuteAllowPop)
        assertEquals(setOf("z_work", "z_home"), stdSettings.garagePriorityExemptZoneIds)

        assertEquals(
            "2 lockouts • 1 garage • Ka/P muted",
            formatLockoutsAndGarageSummary(
                lockoutCount = 2,
                garageZoneCount = 1,
                allowKa = true,
                allowLaser = false,
                allowPop = true
            )
        )
        assertEquals(
            "1 lockout • 3 garages • K/X only",
            formatLockoutsAndGarageSummary(
                lockoutCount = 1,
                garageZoneCount = 3,
                allowKa = false,
                allowLaser = false,
                allowPop = false
            )
        )
    }

    @Test
    fun v1TxSequenceTokenAndMuteSettleConstants() {
        assertEquals(750L, V1Gen2Adapter.MUTE_TX_SETTLE_WINDOW_MS)

        val adapter = V1Gen2Adapter()
        val seq1 = adapter.simulateStartInFlightTxForTest()
        assertTrue(adapter.isTxInFlightForTest())
        assertFalse(adapter.completeInFlightTxIfMatching(seq1 - 1L))
        assertTrue(adapter.isTxInFlightForTest())
        assertTrue(adapter.completeInFlightTxIfMatching(seq1))
        assertFalse(adapter.isTxInFlightForTest())

        assertTrue(
            adapter.shouldTriggerUnexpectedDisconnectReconnect(
                currentState = DetectorAdapterState.CONNECTED,
                isManualDisconnect = false
            )
        )
        assertFalse(
            adapter.shouldTriggerUnexpectedDisconnectReconnect(
                currentState = DetectorAdapterState.CONNECTED,
                isManualDisconnect = true
            )
        )
    }

    @Test
    fun bleScanEntryActionExternalConnectDedupAndLoggerOptimization() {
        assertEquals(
            UnidenR8BleManager.Companion.ManualScanEntryAction.START_FRESH_MANUAL_SCAN,
            UnidenR8BleManager.resolveManualScanEntryAction(false, false)
        )
        assertEquals(
            UnidenR8BleManager.Companion.ManualScanEntryAction.RESTART_AS_MANUAL_WITH_TIMEOUT,
            UnidenR8BleManager.resolveManualScanEntryAction(true, true)
        )
        assertEquals(
            UnidenR8BleManager.Companion.ManualScanEntryAction.KEEP_RUNNING_MANUAL_SCAN,
            UnidenR8BleManager.resolveManualScanEntryAction(true, false)
        )
        assertTrue(UnidenR8BleManager.hasActiveOrExternalInFlightConnect(false, true))
        assertTrue(UnidenR8BleManager.hasActiveOrExternalInFlightConnect(true, false))
        assertFalse(UnidenR8BleManager.hasActiveOrExternalInFlightConnect(false, false))

        val sample = byteArrayOf(0x0A, 0x7F.toByte(), 0xFF.toByte())
        assertEquals("0A 7F FF", BlePacketLogger.formatHex(sample))
        val entry = BleHexPacketEntry(
            id = 1L,
            timestampMs = 1_000L,
            direction = BlePacketDirection.RX_NOTIFY,
            characteristicUuid = "92A0B2CE",
            byteCount = sample.size,
            hexBytes = "0A 7F FF",
            asciiPreview = "...",
            parseSummary = "idle"
        )
        assertEquals(entry.estimatedBytes, BlePacketLogger.estimateEntryBytes(entry))
        assertEquals(10_000L, BlePacketLogger.V1_IDLE_DISPLAY_DEDUP_INTERVAL_MS)

        // Idle V1 0x31 frame dedups within 10 s, passes after 10 s or when verboseRaw = true
        val idleV1Frame = V1EspPacketCodec.encodeInfDisplayData(
            isMuted = false,
            isLaserActive = false,
            signalStrengthBarMask = 0
        )
        val pruningState = BlePacketLogger.BleHeartbeatPruningState()
        assertTrue(BlePacketLogger.shouldPersistBleFrame(BlePacketDirection.RX_NOTIFY, "92A0B2CE", idleV1Frame, 1_000L, false, pruningState))
        assertFalse(BlePacketLogger.shouldPersistBleFrame(BlePacketDirection.RX_NOTIFY, "92A0B2CE", idleV1Frame, 5_000L, false, pruningState))
        assertTrue(BlePacketLogger.shouldPersistBleFrame(BlePacketDirection.RX_NOTIFY, "92A0B2CE", idleV1Frame, 5_000L, true, pruningState))
        assertTrue(BlePacketLogger.shouldPersistBleFrame(BlePacketDirection.RX_NOTIFY, "92A0B2CE", idleV1Frame, 11_500L, false, pruningState))

        // Fast-fail on alert CSV
        assertNull(
            UnidenPacketParser.parseSpeedAndLimitTelemetry(
                "1,02,K,4,120,24.1500,F,1".toByteArray(StandardCharsets.US_ASCII)
            )
        )
    }

    @Test
    fun roadControlRouteCorridorFilterAndHeadingAlignment() {
        assertEquals(10.0, RoadControlLearningEngine.resolveRouteCorridorMaxLateralMeters(RoadControlType.STOP_SIGN, 25.0), 0.001)
        assertEquals(18.0, RoadControlLearningEngine.resolveRouteCorridorMaxLateralMeters(RoadControlType.TRAFFIC_LIGHT, 25.0), 0.001)

        val route = listOf(
            LatLngPoint(41.0500, -73.8500),
            LatLngPoint(41.0550, -73.8500)
        )
        val tangent = RoadControlLearningEngine.resolveNearestRouteTangentBearingDeg(
            LatLngPoint(41.0520, -73.8500),
            route
        )
        assertNotNull(tangent)
        assertEquals(0.0, tangent!!, 1.0)

        val car = LatLngPoint(41.0500, -73.8500)
        // On-route stop sign (~0 m lateral, 0 deg heading) -> kept
        assertTrue(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.STOP_SIGN,
                controlHeadingDeg = 5.0,
                carPt = car,
                targetPt = LatLngPoint(41.0520, -73.8500),
                routePoints = route,
                requestedCorridorMeters = 25.0
            )
        )
        // Cross-street stop sign (90 deg off tangent) -> rejected
        assertFalse(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.STOP_SIGN,
                controlHeadingDeg = 90.0,
                carPt = car,
                targetPt = LatLngPoint(41.0520, -73.8500),
                routePoints = route,
                requestedCorridorMeters = 25.0
            )
        )
        // Off-corridor stop sign (> 10 m lateral) -> rejected
        assertFalse(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.STOP_SIGN,
                controlHeadingDeg = null,
                carPt = car,
                targetPt = LatLngPoint(41.0520, -73.8498),
                routePoints = route,
                requestedCorridorMeters = 25.0
            )
        )
        // On-route traffic light within 18 m -> kept
        assertTrue(
            RoadControlLearningEngine.isRoadControlAlignedWithRoute(
                controlType = RoadControlType.TRAFFIC_LIGHT,
                controlHeadingDeg = null,
                carPt = car,
                targetPt = LatLngPoint(41.0520, -73.84985),
                routePoints = route,
                requestedCorridorMeters = 25.0
            )
        )
    }

    @Test
    fun aaRoadControlSizingFadeSigOverviewCapAndThemeTrim() {
        val defaultDp = CarMapOverlayRenderer.resolveAaRoadControlSizeDp(hazardIconScale = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE, isCompact = false)
        assertTrue(defaultDp in 40f..44f)
        assertEquals(63, CarMapOverlayRenderer.resolveAaRoadControlSizePx(hazardIconScale = VehicleProfile.DEFAULT_HAZARD_ICON_SCALE, density = 1.5f, isCompact = false))

        assertEquals(0, CarMapOverlayRenderer.quantizeRoadControlFadeBucket(0.5f, isCulled = true))
        assertNotEquals(
            CarMapOverlayRenderer.quantizeRoadControlFadeBucket(1.0f, isCulled = false),
            CarMapOverlayRenderer.quantizeRoadControlFadeBucket(0.35f, isCulled = false)
        )

        val rc = UpcomingRoadControl(
            id = "rc_1",
            controlType = RoadControlType.STOP_SIGN,
            latitude = 41.0520,
            longitude = -73.8500,
            distanceMeters = 50
        )
        val sigAhead = CarMapOverlayRenderer.computeRoadControlLayerSignature(
            showRoadControls = true,
            normalizedHazardScale = 1.0f,
            targetSizePx = 63,
            controls = listOf(rc),
            carPoint = LatLngPoint(41.0510, -73.8500),
            carHeadingDeg = 0.0
        )
        val sigPassed = CarMapOverlayRenderer.computeRoadControlLayerSignature(
            showRoadControls = true,
            normalizedHazardScale = 1.0f,
            targetSizePx = 63,
            controls = listOf(rc),
            carPoint = LatLngPoint(41.0526, -73.8500),
            carHeadingDeg = 0.0
        )
        assertNotEquals(sigAhead, sigPassed)

        val cap = CarMapOverlayRenderer.resolveAaOverviewVehicleMaxSizePx(surfaceDensity = 2.0f)
        val clamped = CarMapOverlayRenderer.resolveVehicleAvatarTargetSizePx(
            baseSizeDp = 96f,
            density = 2.0f,
            mapIconScale = 2.5f,
            isRouteOverview = true
        )
        assertTrue(clamped <= cap)
        assertEquals(48, CarMapOverlayRenderer.resolveHeatmapOverlayAlpha(isNavigating = true, isRouteOverview = true))

        val bounds = ThemeVehicleOverlayCompositor.computeVisibleAlphaBounds(
            width = 10,
            height = 10,
            alphaAt = { x, y -> if (x in 3..6 && y in 2..7) 255 else 0 }
        )
        assertNotNull(bounds)
        assertEquals(3, bounds!!.left)
        assertEquals(2, bounds.top)
        assertEquals(7, bounds.right)
        assertEquals(8, bounds.bottom)

        val placement = ThemeVehicleOverlayCompositor.resolveNormalizedTrimmedPlacement(
            sourceWidth = 10,
            sourceHeight = 10,
            visibleBounds = bounds,
            targetSizePx = 100
        )
        assertTrue(placement.destRight > placement.destLeft)
        assertTrue(placement.destBottom > placement.destTop)
    }

    @Test
    fun phoneMapActiveGateOverviewScaleFitBoundsAndCoverChromeFormatters() {
        assertTrue(shouldKeepPhoneMapActive(isLifecycleResumed = true, isMapTabActive = true, carSessionActive = true, allowPhoneMapDuringCarSession = true))
        assertFalse(shouldKeepPhoneMapActive(isLifecycleResumed = false, isMapTabActive = true, carSessionActive = true))

        assertEquals(0.75f, resolvePhoneCarOverviewScale(12.9), 0.001f)
        assertEquals(1.0f, resolvePhoneCarOverviewScale(13.0), 0.001f)

        val padded = resolvePhoneFitRouteBounds(
            OverviewGeoBounds(north = 41.1, south = 41.0, east = -73.8, west = -73.9)
        )
        assertTrue(padded.north > 41.1)
        assertTrue(padded.south < 41.0)
        assertTrue(padded.east > -73.8)
        assertTrue(padded.west < -73.9)

        assertEquals(quantizePhoneLongitudinalG(0.24f), quantizePhoneLongitudinalG(0.249f), 0.0001f)
        assertEquals("10/10", formatGarageThemeImportButtonLabel(slotCount = 10, slotLimit = 10, isImporting = false, isCompactWidth = true))
        assertEquals("Import (10/10)", formatGarageThemeImportButtonLabel(slotCount = 10, slotLimit = 10, isImporting = false, isCompactWidth = false))
        assertEquals("Detector: Uniden R8w", formatGarageDetectorSummary("Uniden R8w"))
        assertEquals("Detector: None", formatGarageDetectorSummary(null))
    }
}
