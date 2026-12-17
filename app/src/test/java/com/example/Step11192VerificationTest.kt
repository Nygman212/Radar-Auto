package com.example

import com.example.auto.AutoTelemetryPodTier
import com.example.auto.AutoTelemetrySlotLayoutPolicy
import com.example.auto.AutoViewportMetrics
import com.example.auto.DrivingSessionPanelView
import com.example.auto.RadarNavHudBinder
import com.example.auto.TopRightAlertHudView
import com.example.phone.resolvePhoneAlertCardTokens
import com.example.service.RadarForegroundService
import com.example.state.AdapterType
import com.example.state.BogeyTelemetryStatus
import com.example.state.DetectorCapabilities
import com.example.state.DriverMode
import com.example.state.DriverModeProfilesState
import com.example.state.DriverModeSilo
import com.example.state.LaserJammerState
import com.example.state.PhoneAlertCardSize
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SpeedLimitEvaluator
import com.example.state.TelemetrySlotMode
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.UnidenSensitivityMode
import com.example.state.V1AnalyzerModeOption
import com.example.uniden.Bogey
import com.example.uniden.DetectorAdapterState
import com.example.uniden.DetectorBleUuidRegistry
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1Gen2Adapter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.StandardCharsets

class Step11192VerificationTest {

    private fun ascii(text: String): ByteArray = text.toByteArray(StandardCharsets.US_ASCII)

    @Before
    fun setUp() {
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.resetMuteLatchForTest()
    }

    @After
    fun tearDown() {
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.resetSessionLifecycleForTest()
    }

    @Test
    fun unidenR8AndR8wLaserJammerAndPulseOffReplay() {
        val r8wCaps = DetectorCapabilities.UNIDEN_R8.copy(modelName = "Uniden R8w", shortName = "R8w")
        val r9wCaps = DetectorCapabilities.UNIDEN_R9.copy(modelName = "Uniden R9w", shortName = "R9w")
        val r8EightField = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,02,LASER,8,127,1,0,1&0&0&0"),
            capabilities = DetectorCapabilities.UNIDEN_R8
        ).single()
        assertEquals(LaserJammerState.JAMMING, r8EightField.laserJammerState)
        assertEquals("LTI 20/20", r8EightField.laserGunName)
        assertEquals("DISARM", TopRightAlertHudView.resolveLaserJammerActionLabel(true, r8EightField.laserJammerState))

        val r8wEightField = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,02,LASER,8,127,1,1&0&0&0"),
            capabilities = r8wCaps
        ).single()
        assertEquals(LaserJammerState.JAMMING, r8wEightField.laserJammerState)
        assertEquals("LTI 20/20", r8wEightField.laserGunName)

        val pulseOffPhase9Field = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,01,LASER,5,127,1,F,1,0&0&0&0"),
            capabilities = r9wCaps
        ).single()
        assertEquals(LaserJammerState.NONE, pulseOffPhase9Field.laserJammerState)
        assertTrue(pulseOffPhase9Field.laserJammerConnected)

        val receiveOnly9Field = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,01,LASER,5,127,1,F,1,-1&0&0&0"),
            capabilities = r9wCaps
        ).single()
        assertEquals(LaserJammerState.RECEIVE_ONLY, receiveOnly9Field.laserJammerState)

        val pulseNoJammer = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,01,LASER,8,127,1,0,1&0&0&0"),
            capabilities = DetectorCapabilities.UNIDEN_R8
        ).single()
        assertEquals(LaserJammerState.NONE, pulseNoJammer.laserJammerState)
        assertFalse(pulseNoJammer.laserJammerConnected)
    }

    @Test
    fun unidenDirectionZeroR9wLaserField1AndSetcParity() {
        val r8wCaps = DetectorCapabilities.UNIDEN_R8.copy(modelName = "Uniden R8w", shortName = "R8w")
        val r9wCaps = DetectorCapabilities.UNIDEN_R9.copy(modelName = "Uniden R9w", shortName = "R9w")
        val dirZero = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,00,K,5,90,24.1500,0,1&0&0&0"),
            capabilities = r8wCaps
        ).single()
        assertEquals(RadarDirection.UNKNOWN, dirZero.direction)

        val r9FrontLaser = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,01,LASER,8,127,1,F,1,1&0&0&0"),
            capabilities = r9wCaps
        ).single()
        assertEquals(RadarDirection.FRONT, r9FrontLaser.direction)

        val r9RearLaser = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,01,LASER,8,127,1,R,1,1&0&0&0"),
            capabilities = r9wCaps
        ).single()
        assertEquals(RadarDirection.REAR, r9RearLaser.direction)

        val activeField1NotMute = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,00,K,4,80,24.1500,1,1&0&0&0"),
            capabilities = r8wCaps
        ).single()
        assertFalse(activeField1NotMute.isMuted)

        val r9wOneMutedOneUnmuted = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,00,K,4,80,24.1500,1,1&0&0&0&0&0,K,6,110,24.1510,2,2&0&0&0"),
            capabilities = r9wCaps
        )
        assertEquals(1, r9wOneMutedOneUnmuted.size)
        assertFalse(r9wOneMutedOneUnmuted[0].isMuted)

        val r9wBothMuted = UnidenPacketParser.parseNormalizedBogeyFrame(
            ascii("1,00,K,4,80,24.1500,1,2&0&0&0&0&0,K,6,110,24.1510,2,2&0&0&0"),
            capabilities = r9wCaps
        )
        assertEquals(1, r9wBothMuted.size)
        assertTrue(r9wBothMuted[0].isMuted)

        assertEquals(
            "BTreqSETC:1=2",
            String(UnidenPacketParser.buildR8wModeCommand(UnidenSensitivityMode.AUTO), StandardCharsets.UTF_8)
        )
        assertEquals(
            "BTreqSETC:1=0",
            String(UnidenPacketParser.buildR8wModeCommand(UnidenSensitivityMode.HIGHWAY), StandardCharsets.UTF_8)
        )
    }

    @Test
    fun unmutedPriorityRankingAndLaserAutoMuteExclusion() {
        var promotedLegacy: UnidenAlert? = null
        val adapter = UnidenAdapter(
            context = null,
            initialModel = UnidenDetectorModel.R8,
            onLegacyAlertReceived = { promotedLegacy = it }
        )
        adapter.feedRawPacketForTest(ascii("1,00,KA,6,120,34.7000,1,2&1,00,K,3,70,24.1500,1,1&0&0"))
        assertNotNull(promotedLegacy)
        assertEquals(RadarBand.K, promotedLegacy!!.band)
        assertFalse(promotedLegacy!!.isMuted)

        val rawBogeys = listOf(
            Bogey("ka_m", RadarBand.KA, 34_700, 6, RadarDirection.FRONT, isPriority = true, isMuted = true),
            Bogey("k_live", RadarBand.K, 24_150, 3, RadarDirection.FRONT, isPriority = false, isMuted = false)
        )
        assertEquals("k_live", RadarAdapterCoordinator.selectHighestPriorityBogey(rawBogeys)?.id)
        val reconciled = RadarAdapterCoordinator.reconcileMixedMutePriorityOrder(rawBogeys)
        assertEquals("k_live", reconciled.first { it.isPriority }.id)
        assertFalse(reconciled.first { it.id == "ka_m" }.isPriority)

        val settings = RadarHudSettings(
            xKAutoMuteDelaySec = 10,
            kaMrcdOtherAutoMuteDelaySec = 10
        )
        assertEquals(0, settings.autoMuteDelaySecondsForBand(RadarBand.LASER))
        assertEquals(10, settings.autoMuteDelaySecondsForBand(RadarBand.KA))
        assertTrue(
            TopRightAlertHudView.shouldSuppressUnidenLaserMeterAndArrows(
                DetectorCapabilities.UNIDEN_R8.copy(modelName = "Uniden R8w", shortName = "R8w"),
                RadarBand.LASER
            )
        )
    }

    @Test
    fun v1CodecBarCalibrationDualMuteBitAndGen1Detection() {
        assertEquals(0, V1EspPacketCodec.normalizeRawStrengthToBars(0))
        assertEquals(5, V1EspPacketCodec.normalizeRawStrengthToBars(130))
        assertEquals(5, V1EspPacketCodec.normalizeRawStrengthToBars(164))
        assertEquals(6, V1EspPacketCodec.normalizeRawStrengthToBars(165))
        assertEquals(6, V1EspPacketCodec.normalizeRawStrengthToBars(182))
        assertEquals(8, V1EspPacketCodec.normalizeRawStrengthToBars(255))

        val aux0Muted = V1EspPacketCodec.parseInfDisplayData(
            byteArrayOf(0x77, 0x77, 0x00, 0x22, 0x22, V1EspPacketCodec.DISPLAY_AUX0_SOFT_MUTE_BIT.toByte(), 0x00, 0x00)
        )!!
        assertTrue(aux0Muted.isMuted)

        val bandArrowBit4Muted = V1EspPacketCodec.parseInfDisplayData(
            byteArrayOf(0x77, 0x77, 0x00, V1EspPacketCodec.DISPLAY_BAND_ARROW_MUTE_BIT.toByte(), 0x00, 0x00, 0x00, 0x00)
        )!!
        assertTrue(bandArrowBit4Muted.isMuted)

        val unmutedDisplay = V1EspPacketCodec.parseInfDisplayData(
            byteArrayOf(0x77, 0x77, 0x00, 0x22, 0x22, 0x04, 0x00, 0x00)
        )!!
        assertFalse(unmutedDisplay.isMuted)

        assertEquals("Valentine One V1 Gen1", V1Gen2Adapter.detectV1GenerationModelName("V3.8952"))
        assertEquals("Valentine One V1 Gen2", V1Gen2Adapter.detectV1GenerationModelName("V4.1028"))

        val v1Adapter = V1Gen2Adapter(context = null)
        assertTrue(v1Adapter.shouldTriggerUnexpectedDisconnectReconnect(DetectorAdapterState.CONNECTED, isManualDisconnect = false))
        assertTrue(v1Adapter.shouldTriggerUnexpectedDisconnectReconnect(DetectorAdapterState.STALE, isManualDisconnect = false))
        assertTrue(v1Adapter.shouldTriggerUnexpectedDisconnectReconnect(DetectorAdapterState.RECONNECTING, isManualDisconnect = false))
        assertFalse(v1Adapter.shouldTriggerUnexpectedDisconnectReconnect(DetectorAdapterState.CONNECTED, isManualDisconnect = true))

        v1Adapter.completeHandshakeForTest()
        val initialTxCount = v1Adapter.transmittedFramesHistory.size
        val busyFrame = V1EspPacketCodec.buildChecksummedEspFrame(
            packetId = V1EspPacketCodec.PACKET_INF_V1_BUSY,
            payload = byteArrayOf(V1EspPacketCodec.PACKET_REQ_START_ALERT_DATA),
            destId = V1EspPacketCodec.DEST_GENERAL_BROADCAST,
            origId = V1EspPacketCodec.ORIG_V1_CHECKSUM
        )
        repeat(10) { v1Adapter.feedRawPacketForTest(busyFrame) }
        val extraStartRequests = v1Adapter.transmittedFramesHistory
            .drop(initialTxCount)
            .count { V1EspPacketCodec.parseFrame(it)?.packetId == V1EspPacketCodec.PACKET_REQ_START_ALERT_DATA }
        assertEquals(8, extraStartRequests)

        val coordinatorFeedback = RadarAdapterCoordinator.sendR8Mute()
        assertFalse(coordinatorFeedback.deliveredToHardware)
    }

    @Test
    fun bleScanCode1RetryGuardPreferredMacAndAdapterIsolation() {
        assertTrue(
            DetectorBleUuidRegistry.matchesAdapterType(
                AdapterType.UNIDEN,
                "R8W@71",
                listOf(UnidenPacketParser.R8W_SERVICE_UUID)
            )
        )
        assertFalse(
            DetectorBleUuidRegistry.matchesAdapterType(
                AdapterType.UNIDEN,
                "V1G2-9012",
                listOf(V1Gen2Adapter.ESP_SERVICE_UUID)
            )
        )
        assertTrue(
            DetectorBleUuidRegistry.matchesAdapterType(
                AdapterType.V1_GEN2,
                "V1G2-9012",
                emptyList()
            )
        )
        assertFalse(
            DetectorBleUuidRegistry.matchesAdapterType(
                AdapterType.V1_GEN2,
                "R8W@71",
                listOf(UnidenPacketParser.R8W_SERVICE_UUID)
            )
        )

        assertTrue(V1Gen2Adapter.matchesConnectableAdvertisement("V1G2-9012", emptyList(), isConnectable = true))
        assertTrue(V1Gen2Adapter.matchesConnectableAdvertisement(null, listOf(V1Gen2Adapter.ESP_SERVICE_UUID), isConnectable = true))
        assertFalse(V1Gen2Adapter.matchesConnectableAdvertisement("V1G2-9012", emptyList(), isConnectable = false))

        assertTrue(UnidenR8BleManager.isLikelyUnidenName("R8W@71"))
        assertFalse(UnidenR8BleManager.isLikelyUnidenName("V1G2-9012"))
        assertTrue(UnidenR8BleManager.matchesUnidenModelForBondedFallback("R8W@71", UnidenDetectorModel.R8))
        assertFalse(UnidenR8BleManager.matchesUnidenModelForBondedFallback("R4W@58", UnidenDetectorModel.R8))
        assertTrue(
            UnidenR8BleManager.resolveScanFiltersForMode(
                isPassive = true,
                isScreenInteractive = true,
                preferredAddress = "AA:BB:CC:DD:EE:01"
            ).isEmpty()
        )

        val merged = DriverModeSilo.mergeProfileOntoGlobalState(
            profileSnapshot = RadarHudSettings(preferredR8Address = "00:00:00:00:00:01"),
            currentGlobal = RadarHudSettings(preferredR8Address = "11:22:33:44:55:66")
        )
        assertEquals("11:22:33:44:55:66", merged.preferredR8Address)
    }

    @Test
    fun liveAndDisconnectedStatusFormatterParity() {
        val r8wCaps = DetectorCapabilities.UNIDEN_R8.copy(modelName = "Uniden R8w", shortName = "R8w")
        val r4wCaps = DetectorCapabilities.UNIDEN_R4.copy(modelName = "Uniden R4w", shortName = "R4w")
        assertEquals(
            "V1 LIVE",
            SpeedLimitEvaluator.formatConnectedDetectorStatus(
                AdapterType.V1_GEN2,
                DetectorCapabilities.VALENTINE_V1_GEN2,
                UnidenDetectorModel.R8
            )
        )
        assertEquals(
            "R8W LIVE",
            SpeedLimitEvaluator.formatConnectedDetectorStatus(
                AdapterType.UNIDEN,
                r8wCaps,
                UnidenDetectorModel.R8
            )
        )
        assertEquals(
            "R4W LIVE",
            SpeedLimitEvaluator.formatConnectedDetectorStatus(
                AdapterType.UNIDEN,
                r4wCaps,
                UnidenDetectorModel.R4
            )
        )

        assertEquals(
            "NO V1",
            SpeedLimitEvaluator.formatDisconnectedDetectorStatus(
                AdapterType.V1_GEN2,
                DetectorCapabilities.VALENTINE_V1_GEN2,
                preferredAddress = "",
                selectedUnidenModel = UnidenDetectorModel.R8
            )
        )
        assertEquals(
            "NO R8",
            SpeedLimitEvaluator.formatDisconnectedDetectorStatus(
                AdapterType.UNIDEN,
                DetectorCapabilities.UNIDEN_R8,
                preferredAddress = "",
                selectedUnidenModel = UnidenDetectorModel.R8
            )
        )
        assertEquals(
            "NO DETECTOR",
            SpeedLimitEvaluator.formatDisconnectedDetectorStatus(
                AdapterType.AUTO,
                DetectorCapabilities.UNIDEN_R8,
                preferredAddress = "",
                selectedUnidenModel = UnidenDetectorModel.R8
            )
        )

        val snapshot = SpeedLimitEvaluator.computeGaugeSnapshot(
            speedMph = 65.0,
            speedLimitMph = 65,
            activeRadar = null,
            unidenState = UnidenConnectionState.Connected("R8w", "AA:BB:CC:DD:EE:FF", isMuted = false),
            isMuted = false,
            adapterType = AdapterType.UNIDEN,
            capabilities = r8wCaps,
            preferredAddress = "AA:BB:CC:DD:EE:FF",
            selectedUnidenModel = UnidenDetectorModel.R8
        )
        assertEquals("R8W LIVE", snapshot.radarSubtitle)
    }

    @Test
    fun compactHeightViewportSingleRowSessionAndSixSecondCushion() {
        assertEquals(480f, AutoViewportMetrics.COMPACT_HEIGHT_VIEWPORT_MAX_DP)
        assertEquals(6_000L, RadarNavHudBinder.SESSION_ALERT_HIDE_CUSHION_MS)
        assertEquals(
            "12:34 • AVG 64 • MAX 81",
            DrivingSessionPanelView.formatUltraCompactSingleRowSummary(
                elapsedMs = 754_000L,
                avgSpeedMph = 63.6,
                maxSpeedMph = 81.4
            )
        )

        val collapsedTier = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 960,
            bottomLeftWidthPx = 180,
            speedLimitWidthPx = 96,
            availableVisibleHeightPx = 390,
            density = 1f,
            isCompactHeightViewport = true
        )
        assertEquals(AutoTelemetryPodTier.TIER_3_HIDDEN, collapsedTier)

        val tallTier = AutoTelemetrySlotLayoutPolicy.resolvePodTier(
            slotMode = TelemetrySlotMode.BOTH,
            showOnAndroidAuto = true,
            isCompactLowDpi = false,
            availableBottomRowWidthPx = 960,
            bottomLeftWidthPx = 180,
            speedLimitWidthPx = 96,
            availableVisibleHeightPx = 560,
            density = 1f,
            isCompactHeightViewport = false
        )
        assertEquals(AutoTelemetryPodTier.TIER_1_DUAL, tallTier)
    }

    @Test
    fun mutedBadgeProgressiveStepDownNeverEllipsizes() {
        val cases = listOf(
            TopRightAlertHudView.resolveExplicitMuteBadgeLabel(0, "Under Limit <= 55", BogeyTelemetryStatus.MUTED),
            TopRightAlertHudView.resolveExplicitMuteBadgeLabel(0, "GPS Lockout", BogeyTelemetryStatus.LOCKED_OUT),
            TopRightAlertHudView.resolveExplicitMuteBadgeLabel(0, "Low Speed < 25", BogeyTelemetryStatus.MUTED),
            TopRightAlertHudView.resolveExplicitMuteBadgeLabel(0, "GPS Loss Mute", BogeyTelemetryStatus.MUTED),
            TopRightAlertHudView.resolveExplicitMuteBadgeLabel(24, null, BogeyTelemetryStatus.MUTED),
            "MUTED"
        )

        for (label in cases) {
            val candidates = TopRightAlertHudView.resolveMuteBadgeStepDownCandidates(label)
            assertTrue("Expected step-down candidates for $label", candidates.size >= 2)
            assertEquals("🔇", candidates.last())
            assertTrue(candidates.none { it.contains("...") || it.contains("MUTE...") })
        }
        assertEquals(
            listOf("MUTED · <= LIM", "MUTED · LIM", "MUTED", "MUTE", "🔇"),
            TopRightAlertHudView.resolveMuteBadgeStepDownCandidates("MUTED · <= LIM")
        )
    }

    @Test
    fun phoneAlertCardSizeGlobalAndDiscreteTokens() {
        assertEquals(PhoneAlertCardSize.STANDARD, PhoneAlertCardSize.fromStorageKey("unknown"))
        assertEquals(PhoneAlertCardSize.LARGE, PhoneAlertCardSize.fromStorageKey("LARGE"))
        assertEquals(PhoneAlertCardSize.XL, PhoneAlertCardSize.fromStorageKey("XL"))

        val standard = resolvePhoneAlertCardTokens(PhoneAlertCardSize.STANDARD)
        val large = resolvePhoneAlertCardTokens(PhoneAlertCardSize.LARGE)
        val xl = resolvePhoneAlertCardTokens(PhoneAlertCardSize.XL)

        assertTrue(standard.frequencyFontSize.value < large.frequencyFontSize.value)
        assertTrue(large.frequencyFontSize.value < xl.frequencyFontSize.value)
        assertTrue(standard.bandLabelFontSize.value < large.bandLabelFontSize.value)
        assertTrue(large.bandLabelFontSize.value < xl.bandLabelFontSize.value)
        assertTrue(standard.signalMeterHeight.value < large.signalMeterHeight.value)
        assertTrue(large.signalMeterHeight.value < xl.signalMeterHeight.value)
        assertEquals(48f, standard.actionMinHeight.value)
        assertEquals(48f, xl.actionMinHeight.value)

        val initial = DriverModeProfilesState(
            activeMode = DriverMode.ENTHUSIAST,
            enthusiastProfile = RadarHudSettings(phoneAlertCardSize = PhoneAlertCardSize.XL),
            standardProfile = RadarHudSettings(phoneAlertCardSize = PhoneAlertCardSize.STANDARD)
        )
        val (afterSwitch, switchedSettings) = DriverModeSilo.applyModeSwitch(
            currentState = initial,
            currentLiveSettings = initial.enthusiastProfile,
            targetMode = DriverMode.STANDARD
        )
        assertEquals(PhoneAlertCardSize.XL, switchedSettings.phoneAlertCardSize)
        assertEquals(PhoneAlertCardSize.XL, afterSwitch.standardProfile.phoneAlertCardSize)
    }

    @Test
    fun stationaryAutoLockoutGuardBlocksZeroMphPasses() {
        val signature = RadarForegroundService.autoLockoutMovementSignatureKey(RadarBand.K, 24_150, null)
        assertEquals("K:24140", signature)

        assertFalse(
            RadarForegroundService.hasGenuineVehicleMovementForAutoLockout(
                encounterLat = 42.3314,
                encounterLng = -83.0458,
                encounterSpeedMph = 0.0,
                encounterTravelDistanceMeters = 0.0,
                currentSpeedMph = 0.0,
                currentOdometerMeters = 0.0,
                previousPass = null
            )
        )
        assertFalse(
            RadarForegroundService.hasGenuineVehicleMovementForAutoLockout(
                encounterLat = 42.3314,
                encounterLng = -83.0458,
                encounterSpeedMph = 3.5,
                encounterTravelDistanceMeters = 12.0,
                currentSpeedMph = 4.0,
                currentOdometerMeters = 12.0,
                previousPass = null
            )
        )
        assertTrue(
            RadarForegroundService.hasGenuineVehicleMovementForAutoLockout(
                encounterLat = 42.3314,
                encounterLng = -83.0458,
                encounterSpeedMph = 35.0,
                encounterTravelDistanceMeters = 0.0,
                currentSpeedMph = 35.0,
                currentOdometerMeters = 100.0,
                previousPass = null
            )
        )

        val firstPass = RadarForegroundService.Companion.AutoLockoutPassMovementRecord(
            lat = 42.3314,
            lng = -83.0458,
            odometerMeters = 100.0,
            recordedAtMs = 1_000L
        )
        assertFalse(
            RadarForegroundService.hasGenuineVehicleMovementForAutoLockout(
                encounterLat = 42.33145,
                encounterLng = -83.0458,
                encounterSpeedMph = 25.0,
                encounterTravelDistanceMeters = 10.0,
                currentSpeedMph = 25.0,
                currentOdometerMeters = 120.0,
                previousPass = firstPass
            )
        )
        assertTrue(
            RadarForegroundService.hasGenuineVehicleMovementForAutoLockout(
                encounterLat = 42.3321,
                encounterLng = -83.0458,
                encounterSpeedMph = 30.0,
                encounterTravelDistanceMeters = 75.0,
                currentSpeedMph = 30.0,
                currentOdometerMeters = 180.0,
                previousPass = firstPass
            )
        )
    }
}
