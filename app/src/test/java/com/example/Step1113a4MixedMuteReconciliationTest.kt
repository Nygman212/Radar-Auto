package com.example

import android.content.Context
import android.location.Location
import androidx.lifecycle.Observer
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.service.SpeedSourceArbitrator
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.GeoLockoutRule
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.SettingsStore
import com.example.state.UnidenAlert
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.trip.TripSessionTracker
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step1113a4MixedMuteReconciliationTest {

    private lateinit var context: Context
    private val baseNowMs: Long = 1_880_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        RadarAppState.resetSessionLifecycleForTest()
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateSettings(
            RadarHudSettings(
                lowSpeedQuietMph = 0,
                muteAllAlertsUnderSpeedLimit = false,
                speedThresholdSuppressionEnabled = false,
                autoLockoutsEnabled = true,
                xBandMinAlertBars = 1
            )
        )
        RadarAppState.updateLocation(
            Location("gps").apply {
                latitude = 40.9420
                longitude = -73.8350
                speed = (45.0 / 2.23693629).toFloat()
                bearing = 90f
                accuracy = 5f
                time = baseNowMs
            }
        )
        RadarAppState.updateSpeedLimitMph(35)
        RadarAppState.updateUnidenConnectionState(
            UnidenConnectionState.Connected(
                deviceName = "R8w",
                deviceAddress = "AA:BB:CC:DD:EE:FF",
                isMuted = false
            )
        )
    }

    @After
    fun tearDown() {
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.resetSessionLifecycleForTest()
    }

    private fun createCoordinator(
        scope: CoroutineScope,
        lockoutRulesProvider: () -> List<GeoLockoutRule> = { emptyList() }
    ): RadarAdapterCoordinator {
        return RadarAdapterCoordinator(
            context = context,
            scope = scope,
            settingsStore = SettingsStore(context),
            audioManager = AlertAudioManager(context),
            tripTracker = TripSessionTracker(),
            speedSourceArbitrator = SpeedSourceArbitrator(),
            isSimulationIsolationActive = { false },
            cachedAutoMuteZonesProvider = { emptyList() },
            cachedLockoutRulesProvider = lockoutRulesProvider,
            onCompletedEncounter = {},
            onActiveRadarVisualChanged = {},
            onEvaluateStandaloneLockoutCue = {},
            onR8SpeedTelemetry = { _, _ -> },
            onR8AltitudeTelemetry = {}
        )
    }

    @Test
    fun `slot-0 muted K alongside unmuted Ka Laser or POP never flips r8Muted or dispatches mute side effects`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val r8MutedTransitions = CopyOnWriteArrayList<Boolean>()
        val dispatchedCommands = CopyOnWriteArrayList<RadarCommand>()
        val r8MutedObserver = Observer<Boolean> { muted -> r8MutedTransitions.add(muted) }
        val commandJob = scope.launch {
            RadarAppState.commands.collect { cmd -> dispatchedCommands.add(cmd) }
        }
        RadarAppState.r8MutedLiveData.observeForever(r8MutedObserver)

        val coordinator = createCoordinator(scope)
        try {
            coordinator.bleManager.unidenAdapter.setGattProfileLabel("Uniden R8w Native (6EB675AB)")

            val mixedFrames = listOf(
                Triple(
                    "Mixed K(muted field7=2) + Ka(unmuted)",
                    "1,00,K,5,78,24.1150,R,2&1,00,KA,4,65,34.7120,F,1&0&0",
                    RadarBand.KA
                ),
                Triple(
                    "Mixed K(lockout field7=3) + Ka(unmuted)",
                    "1,00,K,6,82,24.1500,R,3&1,00,KA,5,75,34.7120,F,1&0&0",
                    RadarBand.KA
                ),
                Triple(
                    "Mixed K(auto-mute field7=4) + Laser(unmuted)",
                    "1,00,K,4,60,24.1150,R,4&1,00,LA,8,99,,F,1&0&0",
                    RadarBand.LASER
                ),
                Triple(
                    "Mixed K(low-speed field7=6) + POP(unmuted)",
                    "1,00,K,4,60,24.1150,R,6&1,00,POP,5,76,33.8000,F,1&0&0",
                    RadarBand.POP
                )
            )

            mixedFrames.forEachIndexed { idx, (label, payload, expectedBand) ->
                r8MutedTransitions.clear()
                dispatchedCommands.clear()
                val frameTimeMs = baseNowMs + (idx * 5_000L)

                coordinator.bleManager.unidenAdapter.onBleNotification(
                    characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                    bytes = payload.toByteArray(StandardCharsets.US_ASCII),
                    nowMs = frameTimeMs
                )

                assertFalse(
                    "$label must NEVER transiently flip r8Muted=true (observed=$r8MutedTransitions)",
                    r8MutedTransitions.any { it }
                )
                assertFalse("$label must keep r8Muted=false", RadarAppState.r8Muted.value)
                assertFalse(
                    "$label must not mark hardware detector muted",
                    RadarAdapterCoordinator.isHardwareDetectorMuted()
                )
                assertTrue(
                    "$label must NOT dispatch SilenceAudio or MuteR8 (observed=$dispatchedCommands)",
                    dispatchedCommands.none { cmd ->
                        cmd is RadarCommand.SilenceAudio ||
                            (cmd is RadarCommand.MuteR8 && cmd.targetMuted != false) ||
                            (cmd is RadarCommand.SendDetectorCommand && cmd.command is DetectorCommand.Mute)
                    }
                )
                assertFalse(
                    "$label must keep UnidenAdapter.isMuted=false",
                    coordinator.bleManager.unidenAdapter.isMuted
                )
                assertNull(
                    "$label must clear hardware mute reason",
                    coordinator.bleManager.unidenAdapter.lastHardwareMuteReason
                )
                assertNull(
                    "$label must clear RadarAppState detectorHardwareMuteReason",
                    RadarAppState.detectorHardwareMuteReason.value
                )

                val activeAlert = RadarAppState.activeRadarAlert.value
                assertNotNull("$label must promote higher-priority threat", activeAlert)
                assertEquals("$label must promote $expectedBand over muted K", expectedBand, activeAlert!!.band)
                assertFalse("$label promoted alert must be unmuted", activeAlert.isMuted)

                val banner = RadarAppState.activeThreatEvent.value
                assertNotNull("$label must post threat banner", banner)
                assertEquals(expectedBand, banner!!.radarBand)
                assertFalse("$label threat banner must remain audible (isSilent=false)", banner.isSilent)
                assertNull(
                    "$label must not attach Detector Muted suppression reason",
                    RadarAppState.activeAlertSuppressionReason.value
                )

                val bogeys = RadarAppState.activeNormalizedBogeys.value
                assertEquals("$label must keep both bogeys normalized", 2, bogeys.size)
                val promotedBogey = bogeys.firstOrNull { it.isPriority }
                assertNotNull("$label must mark priority bogey", promotedBogey)
                assertEquals(expectedBand, promotedBogey!!.band)
                assertFalse(promotedBogey.isMuted)
                val kBogey = bogeys.first { it.band == RadarBand.K }
                assertFalse("$label slot-0 muted K must not hold isPriority", kBogey.isPriority)
                assertTrue(kBogey.isMuted)
            }

            // A concurrent 6C290D2E telemetry heartbeat reporting mute=1 during an active mixed
            // [K(muted), POP/Ka(unmuted)] frame must also not flip r8Muted or silence audio.
            r8MutedTransitions.clear()
            dispatchedCommands.clear()
            val telemetryCharUuid = UUID.fromString("6c290d2e-0000-1000-8000-00805f9b34fb")
            coordinator.bleManager.unidenAdapter.onBleNotification(
                characteristicUuid = telemetryCharUuid,
                bytes = "12.7&1&NE,45,150,C&0&4&N&D".toByteArray(StandardCharsets.US_ASCII),
                nowMs = baseNowMs + 25_000L
            )
            assertFalse(
                "Telemetry heartbeat mute=1 during mixed unmuted priority frame must not flip r8Muted",
                r8MutedTransitions.any { it } || RadarAppState.r8Muted.value
            )
            assertTrue(
                "Telemetry heartbeat mute=1 during mixed unmuted priority frame must not dispatch SilenceAudio",
                dispatchedCommands.none { it is RadarCommand.SilenceAudio }
            )
        } finally {
            RadarAppState.r8MutedLiveData.removeObserver(r8MutedObserver)
            commandJob.cancel()
            coordinator.teardown()
            scope.cancel()
        }
    }

    @Test
    fun `direct telemetry handleBogeyFrame and standalone UnidenAdapter prevent slot-0 muted K pre-reconciliation mute flip`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val r8MutedTransitions = CopyOnWriteArrayList<Boolean>()
        val dispatchedCommands = CopyOnWriteArrayList<RadarCommand>()
        val r8MutedObserver = Observer<Boolean> { muted -> r8MutedTransitions.add(muted) }
        val commandJob = scope.launch {
            RadarAppState.commands.collect { cmd -> dispatchedCommands.add(cmd) }
        }
        RadarAppState.r8MutedLiveData.observeForever(r8MutedObserver)

        // Include a K-band GPS lockout rule at the current location to confirm muted K lockout
        // does not hijack the frame or flip r8Muted before Ka/Laser/POP priority promotion.
        val kLockoutRule = GeoLockoutRule(
            id = "lockout_k_24115",
            band = RadarBand.K,
            frequencyGhz = 24.115,
            lat = 40.9420,
            lng = -73.8350,
            radiusMeters = 200.0,
            roadName = "Main St"
        )
        val coordinator = createCoordinator(scope) { listOf(kLockoutRule) }
        try {
            val highPriorityTargets = listOf(
                Bogey(
                    id = "r8_KA_34712_FRONT",
                    band = RadarBand.KA,
                    frequencyMhz = 34_712,
                    signalStrength = 4,
                    direction = RadarDirection.FRONT,
                    isPriority = false,
                    isMuted = false
                ),
                Bogey(
                    id = "r8_LASER_any_FRONT",
                    band = RadarBand.LASER,
                    frequencyMhz = null,
                    signalStrength = 8,
                    direction = RadarDirection.FRONT,
                    isPriority = false,
                    isMuted = false
                ),
                Bogey(
                    id = "r8_POP_33800_FRONT",
                    band = RadarBand.POP,
                    frequencyMhz = 33_800,
                    signalStrength = 5,
                    direction = RadarDirection.FRONT,
                    isPriority = false,
                    isMuted = false
                )
            )

            highPriorityTargets.forEachIndexed { idx, unmutedThreat ->
                r8MutedTransitions.clear()
                dispatchedCommands.clear()
                val t = baseNowMs + (idx * 5_000L)
                // Deliberately pass slot-0 muted K with isPriority=true and higher threat with isPriority=false
                val rawMixedBogeys = listOf(
                    Bogey(
                        id = "r8_K_24115_REAR",
                        band = RadarBand.K,
                        frequencyMhz = 24_115,
                        signalStrength = 6,
                        direction = RadarDirection.REAR,
                        isPriority = true,
                        isMuted = true
                    ),
                    unmutedThreat
                )

                coordinator.telemetryCoordinator.handleBogeyFrame(
                    bogeys = rawMixedBogeys,
                    cachedAutoMuteZones = emptyList(),
                    cachedLockoutRules = listOf(kLockoutRule),
                    capabilities = DetectorCapabilities.UNIDEN_R8,
                    nowMs = t,
                    onCompletedEncounter = {}
                )

                // Even if an out-of-order hardware mute sync or transition fires right after,
                // it must be suppressed while the mixed unmuted higher-priority threat is live.
                RadarAdapterCoordinator.syncHardwareMuteState(true, nowMs = t + 50L)
                coordinator.telemetryCoordinator.handleHardwareMuteTransition(true, nowMs = t + 50L)

                assertFalse(
                    "Direct handleBogeyFrame for ${unmutedThreat.band} must never flip r8Muted=true",
                    r8MutedTransitions.any { it } || RadarAppState.r8Muted.value
                )
                assertFalse(RadarAdapterCoordinator.isHardwareDetectorMuted())
                assertTrue(
                    "Direct handleBogeyFrame for ${unmutedThreat.band} must not dispatch SilenceAudio or Mute",
                    dispatchedCommands.none { cmd ->
                        cmd is RadarCommand.SilenceAudio ||
                            (cmd is RadarCommand.MuteR8 && cmd.targetMuted != false) ||
                            (cmd is RadarCommand.SendDetectorCommand && cmd.command is DetectorCommand.Mute)
                    }
                )
                assertEquals(unmutedThreat.band, RadarAppState.activeRadarAlert.value?.band)
                assertFalse(RadarAppState.activeRadarAlert.value!!.isMuted)
                assertFalse(RadarAppState.activeThreatEvent.value!!.isSilent)
                assertNull(RadarAppState.activeAlertSuppressionReason.value)
            }

            // Standalone UnidenAdapter verification: must never invoke onMuteStateUpdated(true)
            // and must deliver the unmuted Ka threat via onLegacyAlertReceived.
            val muteCallbacks = CopyOnWriteArrayList<Boolean>()
            val legacyAlerts = CopyOnWriteArrayList<UnidenAlert?>()
            val standaloneAdapter = UnidenAdapter(
                context = context,
                scope = scope,
                initialModel = UnidenDetectorModel.R8,
                initialAdvertisedName = "R8w",
                activeProfileLabel = "Uniden R8w Native (6EB675AB)",
                onLegacyAlertReceived = { legacyAlerts.add(it) },
                onMuteStateUpdated = { muteCallbacks.add(it) }
            )
            standaloneAdapter.onBleNotification(
                characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                bytes = "1,00,K,5,78,24.1150,R,2&1,00,KA,4,65,34.7120,F,1&0&0".toByteArray(StandardCharsets.US_ASCII),
                nowMs = baseNowMs + 30_000L
            )
            assertFalse("Standalone UnidenAdapter must not emit onMuteStateUpdated(true)", muteCallbacks.any { it })
            assertFalse(standaloneAdapter.isMuted)
            assertEquals(RadarBand.KA, legacyAlerts.lastOrNull()?.band)
            assertFalse(legacyAlerts.lastOrNull()!!.isMuted)
            standaloneAdapter.clearListeners()
        } finally {
            RadarAppState.r8MutedLiveData.removeObserver(r8MutedObserver)
            commandJob.cancel()
            coordinator.teardown()
            scope.cancel()
        }
    }

    @Test
    fun `stale non-manual K mute clears before mixed Ka promotion while explicit manual mute latch stays preserved`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val dispatchedCommands = CopyOnWriteArrayList<RadarCommand>()
        val commandJob = scope.launch {
            RadarAppState.commands.collect { cmd -> dispatchedCommands.add(cmd) }
        }
        val coordinator = createCoordinator(scope)
        try {
            coordinator.bleManager.unidenAdapter.setGattProfileLabel("Uniden R8w Native (6EB675AB)")

            // 1. Single-slot hardware-muted K legitimately sets non-manual hardware mute.
            coordinator.bleManager.unidenAdapter.onBleNotification(
                characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                bytes = "1,00,K,5,78,24.1150,R,2&0&0&0".toByteArray(StandardCharsets.US_ASCII),
                nowMs = baseNowMs
            )
            assertTrue("Single-slot muted K should sync r8Muted=true", RadarAppState.r8Muted.value)

            // 2. Unmuted Ka arrives in slot 1 alongside slot-0 muted K -> clears stale hardware mute
            //    BEFORE promoting Ka, with zero SilenceAudio dispatched on the mixed frame.
            dispatchedCommands.clear()
            coordinator.bleManager.unidenAdapter.onBleNotification(
                characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                bytes = "1,00,K,5,78,24.1150,R,2&1,00,KA,5,78,34.7120,F,1&0&0".toByteArray(StandardCharsets.US_ASCII),
                nowMs = baseNowMs + 2_000L
            )
            assertFalse("Unmuted Ka in mixed frame must clear stale non-manual K mute", RadarAppState.r8Muted.value)
            assertEquals(RadarBand.KA, RadarAppState.activeRadarAlert.value?.band)
            assertFalse(RadarAppState.activeRadarAlert.value!!.isMuted)
            assertFalse(RadarAppState.activeThreatEvent.value!!.isSilent)
            assertTrue(dispatchedCommands.none { it is RadarCommand.SilenceAudio })

            // 3. Explicit user manual mute latch must still be honored even on mixed K+Ka frames.
            RadarAdapterCoordinator.sendR8Mute(nowMs = baseNowMs + 3_000L)
            assertTrue(RadarAppState.r8Muted.value)
            coordinator.bleManager.unidenAdapter.onBleNotification(
                characteristicUuid = UnidenPacketParser.R8W_ALERTS_CHAR_UUID,
                bytes = "1,00,K,5,78,24.1150,R,2&1,00,KA,5,78,34.7120,F,1&0&0".toByteArray(StandardCharsets.US_ASCII),
                nowMs = baseNowMs + 3_500L
            )
            assertTrue("Explicit manual mute must remain active across mixed K/Ka frames", RadarAppState.r8Muted.value)
            assertEquals(RadarBand.KA, RadarAppState.activeRadarAlert.value?.band)
        } finally {
            commandJob.cancel()
            coordinator.teardown()
            scope.cancel()
        }
    }
}
