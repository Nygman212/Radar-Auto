package com.example

import android.content.Context
import android.location.Location
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.audio.AlertAudioManager
import com.example.audio.AlertToneSynthesizer
import com.example.db.AlertDatabaseRepository
import com.example.db.AlertSource
import com.example.db.AutoMuteOrigin
import com.example.db.AutoMuteZoneEntity
import com.example.db.RadarAlertDatabase
import com.example.phone.DiagnosticsAiRuntimeModelsCard
import com.example.phone.DiagnosticsContent
import com.example.phone.DiagnosticsCrashRingBufferCard
import com.example.phone.DiagnosticsHealthItem
import com.example.phone.DiagnosticsPermissionsPowerCard
import com.example.phone.DiagnosticsRollupSeverity
import com.example.phone.IntersectionThumbnailRenderer
import com.example.phone.buildDiagnosticsSystemSnapshot
import com.example.service.ClusterPacketMirrorBus
import com.example.service.CrashRingBuffer
import com.example.service.CrashRingEntry
import com.example.service.LoopActionType
import com.example.service.LoopDetectorProfile
import com.example.service.LoopScriptCodec
import com.example.service.LoopScriptSchema
import com.example.service.SelfModeCorridorFixtures
import com.example.service.SelfModeDriveReplayEngine
import com.example.service.SelfModeLoopScheduler
import com.example.service.UnidenTelemetryCoordinator
import com.example.state.AiModelOverrides
import com.example.state.AlertEncounter
import com.example.state.Bogey
import com.example.state.DetectorCapabilities
import com.example.state.DetectorCommand
import com.example.state.DriverMode
import com.example.state.DriverModeSilo
import com.example.state.EnforcementRiskState
import com.example.state.GpsLossMuteState
import com.example.state.LaserJammerState
import com.example.state.PollingModeState
import com.example.state.RadarAppState
import com.example.state.RadarBand
import com.example.state.RadarCommand
import com.example.state.RadarDirection
import com.example.state.RadarHudSettings
import com.example.state.RadarMuteReason
import com.example.state.RiskTier
import com.example.state.RoadAlert
import com.example.state.SabreAlertType
import com.example.state.TelemetryStats
import com.example.state.TripSummary
import com.example.state.UnidenConnectionState
import com.example.state.UnidenDetectorModel
import com.example.state.VehicleAvatarModel
import com.example.state.VehiclePaintColor
import com.example.state.VehicleProfile
import com.example.trip.TripSessionTracker
import com.example.trip.TripSummaryStore
import com.example.ui.theme.RadarHudTheme
import com.example.uniden.RadarAdapterCoordinator
import com.example.uniden.UnidenAdapter
import com.example.uniden.UnidenPacketParser
import com.example.uniden.UnidenR8BleManager
import com.example.uniden.V1EspPacketCodec
import com.example.uniden.V1Gen2Adapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class Step11151VerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        IntersectionThumbnailRenderer.resetForTesting(Dispatchers.Unconfined)
        resetSharedState()
    }

    @After
    fun tearDown() {
        resetSharedState()
        IntersectionThumbnailRenderer.resetForTesting(Dispatchers.Default)
    }

    private fun resetSharedState() {
        SelfModeDriveReplayEngine.resetOnProcessStart()
        SelfModeDriveReplayEngine.resetLoopScriptToDefault()
        RadarAppState.clearTransientLaserJammerState()
        RadarAppState.updateActiveNormalizedBogeys(emptyList())
        RadarAppState.updateActiveRadarAlert(null)
        RadarAppState.setR8Muted(false, dispatchHardwareCommand = false)
        RadarAdapterCoordinator.resetMuteLatchForTest()
        RadarAppState.updateGpsLossMuteState(GpsLossMuteState())
        RadarAppState.updateDriverMode(DriverMode.STANDARD)
        RadarAppState.updateSettings(RadarHudSettings())
        RadarAppState.applyActiveVehicleProfile(VehicleProfile.presetMachE())
        RadarAppState.updateActiveDetectorCapabilities(DetectorCapabilities.UNIDEN_R8)
        RadarAppState.clearRoutingFallbackNotice()
        RadarAppState.dismissCompletedTripSummary()
        ClusterPacketMirrorBus.resetToIdle()
        IntersectionThumbnailRenderer.clearAndRecycle()
    }

    // -------------------------------------------------------------------------
    // 1. LoopScriptCodec Schema Validation, <= 256 KB Cap, Partial Skip & Fallback
    // -------------------------------------------------------------------------

    @Test
    fun loopScriptCodec_enforcesSchema256KbCapPartialSkipAndDefaultFallback() {
        val defaultScript = LoopScriptSchema.defaultFullCoverageScript()
        assertEquals(1, defaultScript.schemaVersion)
        assertEquals(195, defaultScript.loopDurationSec)
        assertEquals(150, LoopScriptSchema.DEFAULT_NAV_DURATION_SEC)
        assertEquals(20, LoopScriptSchema.DEFAULT_ARRIVAL_MAX_HOLD_SEC)
        assertEquals(45, LoopScriptSchema.DEFAULT_FREE_DRIVE_DURATION_SEC)
        assertEquals("R8W", defaultScript.defaultDetectorProfile)
        assertTrue(defaultScript.actions.all { it.enabled })
        assertTrue(
            "Built-in script must cover all 13 LoopActionType scenarios",
            defaultScript.actions.map { it.actionType }.toSet().containsAll(LoopActionType.entries)
        )

        // Round-trip serialization of built-in full-coverage script must succeed cleanly
        val roundTripJson = LoopScriptCodec.toJson(defaultScript)
        val roundTripOutcome = LoopScriptCodec.parseAndValidate(roundTripJson)
        assertTrue(roundTripOutcome.isSuccess)
        assertFalse(roundTripOutcome.usedFallback)
        assertEquals(0, roundTripOutcome.skippedActionCount)
        assertEquals(195, roundTripOutcome.script.loopDurationSec)
        assertEquals("R8W", roundTripOutcome.script.defaultDetectorProfile)

        // Blank, malformed, wrong schemaVersion, and missing actions -> fallback to defaultFullCoverageScript()
        listOf(
            "",
            "   \n ",
            "{not valid json",
            """{"schemaVersion": 2, "actions": []}""",
            """{"schemaVersion": 1}""",
            """{"schemaVersion": 1, "actions": [{"actionType": "UNKNOWN_BEAT", "trigger": {"elapsedSec": 5}}]}"""
        ).forEach { invalidPayload ->
            val outcome = LoopScriptCodec.parseAndValidate(invalidPayload)
            assertFalse("Payload should fail validation: $invalidPayload", outcome.isSuccess)
            assertTrue(outcome.usedFallback)
            assertNotNull(outcome.fatalError)
            assertEquals(195, outcome.script.loopDurationSec)
            assertEquals("R8W", outcome.script.defaultDetectorProfile)
        }

        // > 256 KB (262,144 bytes) limit enforcement -> fallback with explicit 256 KB error
        val padding = "x".repeat(LoopScriptSchema.MAX_SCRIPT_BYTES + 128)
        val oversizedJson = """{"schemaVersion":1,"title":"$padding","actions":[{"actionType":"MULTI_BOGEY_STACK","trigger":{"elapsedSec":10}}]}"""
        assertTrue(oversizedJson.toByteArray(StandardCharsets.UTF_8).size > LoopScriptSchema.MAX_SCRIPT_BYTES)
        val oversizedOutcome = LoopScriptCodec.parseAndValidate(oversizedJson)
        assertTrue(oversizedOutcome.usedFallback)
        assertTrue(oversizedOutcome.fatalError?.contains("256 KB") == true)
        assertEquals(195, oversizedOutcome.script.loopDurationSec)

        // Non-fatal partial validity: invalid/unknown beats skipped with warnings, protected bands lose lockout code 3
        val mixedValidityJson = """
            {
              "schemaVersion": 1,
              "scriptId": "partial_valid_test",
              "title": "Partial Valid Script",
              "defaultDetectorProfile": "R9W",
              "loopDurationSec": 195,
              "actions": [
                "not_an_object",
                {
                  "id": "bad_action_type",
                  "actionType": "FAKE_FUTURE_ACTION",
                  "trigger": { "elapsedSec": 4 }
                },
                {
                  "id": "missing_trigger_coords",
                  "actionType": "WAZE_HAZARD",
                  "trigger": { "lat": 40.78 }
                },
                {
                  "id": "ka_protected_lockout_attempt",
                  "label": "Ka Protection Check",
                  "actionType": "LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE",
                  "trigger": { "segmentSec": 12.0 },
                  "band": "KA",
                  "frequencyMhz": 34712.0,
                  "hardwareMuteCode": 3,
                  "durationSec": 4.0
                },
                {
                  "id": "waypoint_laser_r9",
                  "label": "Waypoint Laser",
                  "actionType": "LASER_JAMMER_SEQUENCE",
                  "trigger": { "lat": 40.7836, "lon": -73.9704, "radiusMeters": 45.0 },
                  "band": "LASER",
                  "direction": "FRONT",
                  "laserJammerConnected": true,
                  "laserJammerState": "JAMMING",
                  "laserGunId": "DragonEye Compact"
                }
              ]
            }
        """.trimIndent()
        val partialOutcome = LoopScriptCodec.parseAndValidate(mixedValidityJson)
        assertTrue(partialOutcome.isSuccess)
        assertFalse(partialOutcome.usedFallback)
        assertEquals(3, partialOutcome.skippedActionCount)
        assertEquals(2, partialOutcome.script.actions.size)
        assertEquals("R9W", partialOutcome.script.defaultDetectorProfile)
        assertTrue(partialOutcome.warnings.any { it.contains("FAKE_FUTURE_ACTION") })
        assertTrue(partialOutcome.warnings.any { it.contains("hardwareMuteCode 3") })

        val kaSanitizedAction = partialOutcome.script.actions[0]
        assertEquals("KA", kaSanitizedAction.band)
        assertNull(
            "Ka must never accept hardwareMuteCode = 3 lockout",
            kaSanitizedAction.hardwareMuteCode
        )
        assertEquals(12.0, kaSanitizedAction.trigger.segmentSec!!, 0.001)

        val wpAction = partialOutcome.script.actions[1]
        assertTrue(wpAction.trigger.isLocationTriggered)
        assertEquals(45.0, wpAction.trigger.radiusMeters, 0.001)
    }

    // -------------------------------------------------------------------------
    // 2. Time + Haversine Waypoint Triggers, Action Toggles & skipToNextBeat()
    // -------------------------------------------------------------------------

    @Test
    fun scheduler_evaluatesTimeAndHaversineTriggersActionTogglesAndSkipToNextBeat() = runBlocking {
        // Launch pose (t=0s) is NY-9A start at (40.7642, -73.9964).
        // Place one waypoint-only beat AT launch coordinate (within 50m -> triggers immediately)
        // and one waypoint-only beat far away (40.7100, -74.0100, radius 20m -> stays inactive at launch).
        val triggerScriptJson = """
            {
              "schemaVersion": 1,
              "scriptId": "trigger_eval_test",
              "title": "Trigger Eval Loop",
              "defaultDetectorProfile": "R8W",
              "loopDurationSec": 195,
              "actions": [
                {
                  "id": "wp_launch_match",
                  "label": "Waypoint Launch Waze",
                  "category": "Hazard",
                  "enabled": true,
                  "trigger": { "lat": 40.7642, "lon": -73.9964, "radiusMeters": 60.0 },
                  "actionType": "WAZE_HAZARD",
                  "lat": 40.7642,
                  "lon": -73.9964,
                  "durationSec": 8.0
                },
                {
                  "id": "wp_far_unmatched",
                  "label": "Far Unmatched Waypoint",
                  "category": "Radar",
                  "enabled": true,
                  "trigger": { "lat": 40.7100, "lon": -74.0100, "radiusMeters": 20.0 },
                  "actionType": "MULTI_BOGEY_STACK",
                  "band": "KA",
                  "frequencyMhz": 34712.0,
                  "durationSec": 6.0
                },
                {
                  "id": "time_laser_beat",
                  "label": "Timed Laser Beat",
                  "category": "LaserJammer",
                  "enabled": true,
                  "trigger": { "segmentSec": 45.0 },
                  "actionType": "LASER_JAMMER_SEQUENCE",
                  "band": "LASER",
                  "direction": "FRONT",
                  "laserJammerConnected": true,
                  "laserJammerState": "JAMMING",
                  "laserGunId": "DragonEye Compact",
                  "durationSec": 8.0
                },
                {
                  "id": "disabled_road_control",
                  "label": "Disabled Road Control",
                  "category": "RoadControls",
                  "enabled": false,
                  "trigger": { "elapsedSec": 60.0 },
                  "actionType": "ROAD_CONTROL_CAMERA",
                  "band": "MRCD",
                  "durationSec": 8.0
                },
                {
                  "id": "arrival_beat",
                  "label": "Gated Arrival Debrief",
                  "category": "Navigation",
                  "enabled": true,
                  "trigger": { "elapsedSec": 150.0 },
                  "actionType": "GATED_ARRIVAL_DEBRIEF",
                  "durationSec": 5.0
                },
                {
                  "id": "free_drive_beat",
                  "label": "Moving Free Drive",
                  "category": "FreeDrive",
                  "enabled": true,
                  "trigger": { "elapsedSec": 150.0, "segmentSec": 0.0 },
                  "actionType": "MOVING_FREE_DRIVE",
                  "durationSec": 45.0
                }
              ]
            }
        """.trimIndent()

        val outcome = SelfModeDriveReplayEngine.importLoopScriptJson(triggerScriptJson)
        assertTrue(outcome.isSuccess)

        SelfModeDriveReplayEngine.startOpenHeadunitLoop()
        assertTrue(RadarAppState.isSimulationLoopActive.value)
        assertTrue(SelfModeDriveReplayEngine.state.value.isSimulationLoopActive)

        // At t=0: waypoint-only wp_launch_match fires immediately via Haversine proximity, while far waypoint does not
        assertEquals("wp_launch_match", SelfModeDriveReplayEngine.state.value.activeBeatId)
        assertTrue(RadarAppState.filteredSabreAlerts.value.any { it.id == "loop_waze_wp_launch_match" })

        // Disabling active beat clears transient overlay cleanly and excludes it from enabledActions
        SelfModeDriveReplayEngine.setLoopActionEnabled("wp_launch_match", false)
        assertFalse(
            SelfModeDriveReplayEngine.state.value.activeScript.actions.first { it.id == "wp_launch_match" }.enabled
        )
        assertNull(SelfModeDriveReplayEngine.state.value.activeBeatId)
        assertTrue(RadarAppState.filteredSabreAlerts.value.isEmpty())

        // Re-enable for skipToNextBeat traversal verification
        SelfModeDriveReplayEngine.setLoopActionEnabled("time_laser_beat", true)

        // Skip forward until time_laser_beat becomes active (skipping wp_far_unmatched, never hitting disabled_road_control)
        var reachedLaser = false
        for (attempt in 0 until 4) {
            SelfModeDriveReplayEngine.skipToNextBeat()
            val hit = waitUntil {
                SelfModeDriveReplayEngine.state.value.activeBeatId == "time_laser_beat"
            }
            if (hit) {
                reachedLaser = true
                break
            }
        }
        assertTrue("skipToNextBeat() should advance to enabled time_laser_beat", reachedLaser)
        assertNotNull(RadarAppState.activeRadarAlert.value)
        assertEquals(RadarBand.LASER, RadarAppState.activeRadarAlert.value?.band)

        // Disabled beat "disabled_road_control" must be skipped; next skip advances straight to Gated Arrival
        SelfModeDriveReplayEngine.skipToNextBeat()
        val arrived = waitUntil {
            SelfModeDriveReplayEngine.state.value.activeBeatId == "arrival_beat" &&
                RadarAppState.completedTripSummary.value != null
        }
        assertTrue("skipToNextBeat() should skip disabled beat and enter Gated Arrival", arrived)

        // Next skip dismisses Arrival debrief and enters Free-Drive
        SelfModeDriveReplayEngine.skipToNextBeat()
        val enteredFreeDrive = waitUntil {
            SelfModeDriveReplayEngine.state.value.isFreeDrive &&
                SelfModeDriveReplayEngine.state.value.activeBeatId == "free_drive_beat"
        }
        assertTrue("skipToNextBeat() from Arrival should dismiss debrief and start Free-Drive", enteredFreeDrive)
        assertNull(RadarAppState.completedTripSummary.value)

        // Final skip from Free-Drive wraps cleanly back to Segment 1 NAV
        SelfModeDriveReplayEngine.skipToNextBeat()
        val wrappedToNav = waitUntil {
            !SelfModeDriveReplayEngine.state.value.isFreeDrive &&
                SelfModeDriveReplayEngine.state.value.loopPhaseLabel.startsWith("NAV ")
        }
        assertTrue("skipToNextBeat() from Free-Drive should wrap cleanly to Segment 1", wrappedToNav)
    }

    // -------------------------------------------------------------------------
    // 3. Raw 11.15 Frame Synthesis (R9W, R4W, LASER 02/01, 1->3 Lockout, Quiet-Ride 6, V1 ESP)
    // -------------------------------------------------------------------------

    @Test
    fun raw1115FrameSynthesis_exercisesR9wDedupeTrailing9thR4wOmniLaserLockoutQuietRideAndV1Esp() {
        // 3a. R9W 8-slot <= 3 MHz front/rear dedupe + trailing empty 9th field guard
        val r9MultiBytes = SelfModeCorridorFixtures.buildUnidenMultiBogeyPacket(
            profile = LoopDetectorProfile.R9W,
            primaryFreqMhz = 34_712,
            primaryBars = 7,
            isMuted = false
        )
        val r9MultiText = r9MultiBytes.toString(StandardCharsets.US_ASCII)
        assertEquals(8, r9MultiText.split("&").size)
        val r9Bogeys = SelfModeLoopScheduler.feedEphemeralUnidenRawPacket(LoopDetectorProfile.R9W, r9MultiBytes)
        assertEquals(
            "R9W 4 active antenna slots with <= 3 MHz duplicate must collapse to 3 unique bogeys",
            3,
            r9Bogeys.size
        )
        assertEquals(34_712, r9Bogeys[0].frequencyMhz)
        assertEquals(RadarDirection.FRONT, r9Bogeys[0].direction)
        assertTrue(r9Bogeys.none { it.laserJammerConnected })

        // R9W single radar with trailing 9th empty field & rear duplicate
        val r9SingleBytes = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
            profile = LoopDetectorProfile.R9W,
            band = RadarBand.K,
            frequencyMhz = 24_150,
            signalBars = 5,
            direction = RadarDirection.FRONT,
            field7MuteCode = 3,
            includeR9wRearDuplicate = true
        )
        val r9SingleBogeys = SelfModeLoopScheduler.feedEphemeralUnidenRawPacket(LoopDetectorProfile.R9W, r9SingleBytes)
        assertEquals(1, r9SingleBogeys.size)
        assertEquals(3, r9SingleBogeys[0].hardwareMuteCode)
        assertFalse(r9SingleBogeys[0].laserJammerConnected)

        // 3b. R4W omni (supportsArrows == false) + 9-field LASER 02 / 01 & Gun IDs
        val r4LaserJamming = SelfModeCorridorFixtures.buildUnidenLaserJammerNineFieldPacket(
            profile = LoopDetectorProfile.R4W,
            jammerState = LaserJammerState.JAMMING,
            gunIdToken = "DragonEye Compact",
            direction = RadarDirection.FRONT
        )
        val r4Bogeys = SelfModeLoopScheduler.feedEphemeralUnidenRawPacket(LoopDetectorProfile.R4W, r4LaserJamming)
        assertFalse(LoopDetectorProfile.R4W.supportsDirectionalArrows)
        assertEquals(1, r4Bogeys.size)
        assertEquals(RadarDirection.UNKNOWN, r4Bogeys[0].direction)
        assertTrue(r4Bogeys[0].laserJammerConnected)
        assertEquals(LaserJammerState.JAMMING, r4Bogeys[0].laserJammerState)
        assertEquals("DragonEye", r4Bogeys[0].laserGunName)

        val r9LaserDisarmed = SelfModeCorridorFixtures.buildUnidenLaserJammerNineFieldPacket(
            profile = LoopDetectorProfile.R9W,
            jammerState = LaserJammerState.DISARMED,
            gunIdToken = "14",
            direction = RadarDirection.REAR
        )
        val r9DisarmedBogeys = SelfModeLoopScheduler.feedEphemeralUnidenRawPacket(LoopDetectorProfile.R9W, r9LaserDisarmed)
        assertEquals(1, r9DisarmedBogeys.size)
        assertEquals(RadarDirection.REAR, r9DisarmedBogeys[0].direction)
        assertTrue(r9DisarmedBogeys[0].laserJammerConnected)
        assertEquals(LaserJammerState.DISARMED, r9DisarmedBogeys[0].laserJammerState)
        assertEquals("LIDAR #14", r9DisarmedBogeys[0].laserGunName)

        // 3c. Returning-lockout (1 -> 3) anti-flash cache from synthesized raw packets
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val audioManager = AlertAudioManager(context)
        val bleManager = UnidenR8BleManager(context, scope, onAlertReceived = {}, onMuteStateUpdated = {})
        val txCommands = mutableListOf<DetectorCommand>()
        val coordinator = UnidenTelemetryCoordinator(
            context = context,
            scope = scope,
            bleManager = bleManager,
            audioManager = audioManager,
            tripTracker = TripSessionTracker(),
            sendActiveAdapterCommand = { cmd ->
                txCommands.add(cmd)
                true
            }
        )
        AlertToneSynthesizer.playbackRunnerForTest = { _, _, onDone -> onDone() }
        try {
            RadarAppState.updateSettings(RadarHudSettings(autoLockoutsEnabled = true, bsmFilterEnabled = false, lowSpeedQuietMph = 0))
            val kLockedFrame = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                profile = LoopDetectorProfile.R9W,
                band = RadarBand.K,
                frequencyMhz = 24_150,
                signalBars = 4,
                direction = RadarDirection.FRONT,
                field7MuteCode = 3
            )
            val kLockedBogeys = SelfModeLoopScheduler.feedEphemeralUnidenRawPacket(LoopDetectorProfile.R9W, kLockedFrame)
            coordinator.handleBogeyFrame(kLockedBogeys, emptyList(), emptyList(), DetectorCapabilities.UNIDEN_R9, 10_000L) {}
            coordinator.handleBogeyFrame(kLockedBogeys, emptyList(), emptyList(), DetectorCapabilities.UNIDEN_R9, 11_700L) {}
            assertEquals(3, RadarAppState.activeRadarAlert.value?.hardwareMuteCode)

            // Drop briefly then return as code 1 (+2 MHz) within 1,250 ms -> held locked out (code 3)
            coordinator.handleBogeyFrame(emptyList(), emptyList(), emptyList(), DetectorCapabilities.UNIDEN_R9, 12_000L) {}
            val kReturnFrame = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                profile = LoopDetectorProfile.R9W,
                band = RadarBand.K,
                frequencyMhz = 24_152,
                signalBars = 4,
                direction = RadarDirection.FRONT,
                field7MuteCode = 1
            )
            val kReturnBogeys = SelfModeLoopScheduler.feedEphemeralUnidenRawPacket(LoopDetectorProfile.R9W, kReturnFrame)
            coordinator.handleBogeyFrame(kReturnBogeys, emptyList(), emptyList(), DetectorCapabilities.UNIDEN_R9, 12_500L) {}
            assertEquals(3, RadarAppState.activeRadarAlert.value?.hardwareMuteCode)
            assertTrue(RadarAppState.activeRadarAlert.value?.isMuted == true)

            // Quiet-Ride field[7] == 6 mute guard blocks outbound BLE mute TX
            val quietRideFrame = SelfModeCorridorFixtures.buildUnidenSingleRadarPacket(
                profile = LoopDetectorProfile.R9W,
                band = RadarBand.K,
                frequencyMhz = 24_125,
                signalBars = 3,
                direction = RadarDirection.FRONT,
                field7MuteCode = 6
            )
            val qrAdapterTx = mutableListOf<String>()
            val qrAdapter = UnidenAdapter(
                initialModel = UnidenDetectorModel.R9,
                bleCommandTransport = { frames, _ ->
                    frames.forEach { qrAdapterTx.add(it.toString(StandardCharsets.UTF_8)) }
                    true
                }
            )
            qrAdapter.feedRawPacketForTest(quietRideFrame)
            assertEquals(6, qrAdapter.activeBogeys.single().hardwareMuteCode)
            assertFalse("Quiet-Ride field[7]==6 must suppress outbound BTreqMUTE:1 TX", qrAdapter.sendCommand(DetectorCommand.Mute))
            assertTrue(qrAdapterTx.isEmpty())
            qrAdapter.disconnect()
        } finally {
            coordinator.cancelJobs()
            audioManager.shutdown()
            scope.cancel()
        }

        // 3d. V1 Gen2 ESP frames (multi-bogey + aux0 bit 6 K-verifier junked)
        val v1EspPayload = SelfModeCorridorFixtures.buildV1MultiBogeyEspPayload(
            primaryFreqMhz = 34_712,
            primaryBars = 7,
            isMuted = false,
            includeJunkK = true
        )
        val v1Bogeys = SelfModeLoopScheduler.feedEphemeralV1EspPayload(v1EspPayload)
        assertEquals(4, v1Bogeys.size)
        val priorityKa = v1Bogeys.first { it.isPriority }
        assertEquals(RadarBand.KA, priorityKa.band)
        assertEquals(34_712, priorityKa.frequencyMhz)
        assertEquals(RadarDirection.FRONT, priorityKa.direction)
        assertEquals(1, v1Bogeys.count { it.isJunked && it.band == RadarBand.K })
    }

    // -------------------------------------------------------------------------
    // 4. Interactive DISARM / Mute Loopback, One-Way Safety & Ephemeral Isolation
    // -------------------------------------------------------------------------

    @Test
    fun interactiveLoopbackOneWaySafetyAndEphemeralIsolationWithGarageSettings_workTogether() = runBlocking {
        // Apply custom Garage profile & Enthusiast settings BEFORE starting simulation
        val customVehicle = VehicleProfile(
            id = "test_gt_custom",
            displayName = "Test Track Coupe",
            avatarModel = VehicleAvatarModel.MUSTANG,
            paintColor = VehiclePaintColor.RAPID_RED,
            mapIconScale = 1.3f
        )
        val customSettings = RadarHudSettings(
            ioKaGhostTailDurationSec = 10,
            useMetricUnits = true,
            autoLockoutsEnabled = true
        )
        RadarAppState.applyActiveVehicleProfile(customVehicle)
        RadarAppState.updateDriverMode(DriverMode.ENTHUSIAST)
        RadarAppState.updateSettings(customSettings)

        // Verify Enthusiast 10s IO Ka ghost tail setting takes effect dynamically
        assertEquals(10, DriverModeSilo.effectiveIoKaGhostTailDurationSec(RadarAppState.driverMode.value, RadarAppState.settings.value))

        // Prepare in-memory Room DB + TripSummaryStore to verify ZERO persistence writes while loop runs
        val testDb = RadarAlertDatabase.createInMemoryForTest(context)
        val alertRepo = AlertDatabaseRepository(testDb, context)
        val tripStore = TripSummaryStore(context)
        val baselineAlertCount = alertRepo.getAllAlertsSnapshot().size
        val baselineZoneCount = alertRepo.getAllZonesSnapshot().size
        val baselineTripCount = tripStore.tripHistoryFlow.first().size

        try {
            val loopbackScriptJson = """
                {
                  "schemaVersion": 1,
                  "scriptId": "loopback_isolation_test",
                  "title": "Loopback & Isolation Test",
                  "defaultDetectorProfile": "R9W",
                  "loopDurationSec": 195,
                  "actions": [
                    {
                      "id": "jammer_live",
                      "label": "Laser Jamming",
                      "trigger": { "elapsedSec": 0.0 },
                      "actionType": "LASER_JAMMER_SEQUENCE",
                      "band": "LASER",
                      "direction": "FRONT",
                      "laserJammerConnected": true,
                      "laserJammerState": "JAMMING",
                      "laserGunId": "DragonEye Compact",
                      "durationSec": 20.0
                    },
                    {
                      "id": "quiet_ride_slot",
                      "label": "Quiet Ride K",
                      "trigger": { "elapsedSec": 30.0 },
                      "actionType": "LOCKOUT_ANTI_FLASH_AND_QUIET_RIDE",
                      "band": "K",
                      "frequencyMhz": 24125.0,
                      "hardwareMuteCode": 6,
                      "durationSec": 10.0
                    }
                  ]
                }
            """.trimIndent()
            assertTrue(SelfModeDriveReplayEngine.importLoopScriptJson(loopbackScriptJson).isSuccess)
            SelfModeDriveReplayEngine.startOpenHeadunitLoop()

            // Garage vehicle & metric setting remain active during simulation loop
            assertEquals("test_gt_custom", RadarAppState.activeVehicleProfile.value.id)
            assertTrue(RadarAppState.settings.value.useMetricUnits)
            assertEquals(DriverMode.ENTHUSIAST, RadarAppState.driverMode.value)

            // Active laser jammer is JAMMING at t=0
            assertEquals(LaserJammerState.JAMMING, RadarAppState.laserJammerState.value)

            // Interactive DISARM (BTreqMUTE:4 -> RX BTdnGDEND:4=1 + LASER 01 RECEIVE_ONLY)
            assertTrue(SelfModeDriveReplayEngine.handleSimulatedDetectorCommand(DetectorCommand.DisarmLaserJammer))
            assertEquals(LaserJammerState.RECEIVE_ONLY, RadarAppState.laserJammerState.value)
            assertEquals(LaserJammerState.RECEIVE_ONLY, RadarAppState.activeRadarAlert.value?.laserJammerState)
            val loopbackDisarm = SelfModeDriveReplayEngine.state.value.lastLoopbackEvent.orEmpty()
            assertTrue(loopbackDisarm.contains("BTdnGDEND:4=1"))
            assertTrue(loopbackDisarm.contains("LASER 01"))

            // Interactive MUTE & UNMUTE loopback
            assertTrue(SelfModeDriveReplayEngine.handleSimulatedDetectorCommand(DetectorCommand.Mute))
            assertTrue(RadarAppState.r8Muted.value)
            assertTrue(SelfModeDriveReplayEngine.state.value.lastLoopbackEvent?.contains("BTdnGDEND:1=1") == true)

            assertTrue(SelfModeDriveReplayEngine.handleSimulatedDetectorCommand(DetectorCommand.Unmute))
            assertFalse(RadarAppState.r8Muted.value)
            assertTrue(SelfModeDriveReplayEngine.state.value.lastLoopbackEvent?.contains("BTdnGDEND:0=1") == true)

            // Advance to Quiet-Ride beat (field[7] == 6) -> MUTE yields BTdnGDEND:1=0 refusal
            SelfModeDriveReplayEngine.skipToNextBeat()
            val onQuietRide = waitUntil {
                SelfModeDriveReplayEngine.state.value.activeBeatId == "quiet_ride_slot"
            }
            assertTrue("Should advance to quiet_ride_slot beat", onQuietRide)
            assertTrue(SelfModeDriveReplayEngine.handleSimulatedDetectorCommand(DetectorCommand.Mute))
            assertTrue(
                "Quiet-Ride active beat must emit 1=0 refusal instead of flipping mute",
                SelfModeDriveReplayEngine.state.value.lastLoopbackEvent?.contains("BTdnGDEND:1=0") == true
            )

            // Attempt persistence writes while loop is active -> strictly blocked
            alertRepo.recordRadarEncounter(
                AlertEncounter(
                    id = "sim_should_not_persist",
                    startedAtMs = System.currentTimeMillis(),
                    endedAtMs = System.currentTimeMillis(),
                    band = RadarBand.KA,
                    frequencyGhz = 34.712,
                    frequencyMhz = 34_712,
                    initialBars = 7,
                    peakBars = 7,
                    direction = RadarDirection.FRONT,
                    lat = 40.7642,
                    lng = -73.9964,
                    speedMph = 45.0,
                    roadName = "NY-9A"
                )
            )
            alertRepo.recordSabreAlerts(
                listOf(
                    RoadAlert(
                        id = "sim_waze_should_not_persist",
                        type = SabreAlertType.POLICE,
                        label = "Police",
                        description = "Sim",
                        lat = 40.7642,
                        lng = -73.9964,
                        timestampSec = System.currentTimeMillis() / 1000L
                    )
                )
            )
            alertRepo.saveAutoMuteZone(
                AutoMuteZoneEntity(
                    id = "sim_zone_should_not_persist",
                    source = AlertSource.RADAR.name,
                    lat = 40.7642,
                    lng = -73.9964,
                    radarBand = RadarBand.K.name,
                    frequencyGhz = 24.150,
                    origin = AutoMuteOrigin.LIVE_LOCKOUT.name
                )
            )
            tripStore.saveTrip(
                TripSummary(
                    id = "sim_trip_should_not_persist",
                    startedAtMs = System.currentTimeMillis() - 60_000L,
                    endedAtMs = System.currentTimeMillis(),
                    distanceMiles = 1.2,
                    averageSpeedMph = 24.0,
                    maxSpeedMph = 35.0,
                    radarAlertsCount = 1,
                    hazardAlertsCount = 1,
                    speedTrapsCount = 1
                )
            )
            assertEquals(baselineAlertCount, alertRepo.getAllAlertsSnapshot().size)
            assertEquals(baselineZoneCount, alertRepo.getAllZonesSnapshot().size)
            assertEquals(baselineTripCount, tripStore.tripHistoryFlow.first().size)

            // ClusterPacketMirrorBus honors metric units from active settings during replay
            SelfModeDriveReplayEngine.emitBenchClusterPacketPreview(
                destination = SelfModeCorridorFixtures.ny9aDestination,
                step = SelfModeCorridorFixtures.buildRapidCompoundPreview(),
                currentRoad = "W 79th St",
                speedMps = 12.0,
                activePlan = SelfModeCorridorFixtures.corridorRoutePlan,
                nowMs = System.currentTimeMillis()
            )
            val mirrorSnap = ClusterPacketMirrorBus.latestPacket.value
            assertTrue(
                "Metric unit setting should format cluster distance in m/km: ${mirrorSnap.remainingStepDistance}",
                mirrorSnap.remainingStepDistance.endsWith("m") || mirrorSnap.remainingStepDistance.endsWith("km")
            )

            // One-way disarm safety: LoopActionType contains no outbound Re-Arm, and main source has zero BTreqMUTE:3
            assertTrue(LoopActionType.entries.none { it.name.contains("OUTBOUND_REARM", ignoreCase = true) })
            val mainDir = locateMainSourceDir()
            assertNotNull(mainDir)
            val btreqMute3Found = mainDir!!.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
                .any { Regex("""BTreqMUTE\s*:\s*3""").containsMatchIn(it.readText()) }
            assertFalse("One-way disarm safety: BTreqMUTE:3 must never exist in app/src/main", btreqMute3Found)
        } finally {
            SelfModeDriveReplayEngine.stopOpenHeadunitLoop()
            testDb.close()
        }
    }

    // -------------------------------------------------------------------------
    // 5. DiagnosticsRollupSeverity Roll-Up State Logic (0/3 vs 1..3/3, DEFAULTS vs CUSTOM, [OK] vs [WARN])
    // -------------------------------------------------------------------------

    @Test
    fun diagnosticsRollupSeverity_rendersCorrectBadgesForOkWarnDefaultsCustomAndCrashSlots() {
        assertEquals("[OK]", DiagnosticsRollupSeverity.OK.defaultBadgeText)
        assertEquals("[WARN]", DiagnosticsRollupSeverity.WARN.defaultBadgeText)
        assertEquals("[ERR]", DiagnosticsRollupSeverity.ERROR.defaultBadgeText)

        // 5a. Crash Ring Buffer 0/3 (OK) -> 2/3 (WARN) -> 3/3 (WARN),
        // Permissions [OK] -> [WARN 1], WzSabre DEFAULTS <-> CUSTOM, Intelligence [OK] <-> [WARN], AI Models DEFAULTS <-> CUSTOM
        var crashEntries by mutableStateOf<List<CrashRingEntry>>(emptyList())
        var sabreCustom by mutableStateOf(false)
        var riskScore by mutableIntStateOf(18)
        var copilotModel by mutableStateOf(AiModelOverrides.DEFAULT_AI_COPILOT_MODEL_ID)
        var useOkSnapshot by mutableStateOf(true)
        var showFullScreen by mutableStateOf(false)

        val okSnapshot = buildSnapshotForRollupTest(allOk = true)
        val warnSnapshot = buildSnapshotForRollupTest(allOk = false)

        composeRule.setContent {
            RadarHudTheme {
                val activeSnapshot = if (useOkSnapshot) okSnapshot else warnSnapshot
                if (!showFullScreen) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        DiagnosticsCrashRingBufferCard(
                            entries = crashEntries,
                            copiedNotice = false,
                            onCopyCrashLog = {},
                            onClearCrashLog = {}
                        )
                        DiagnosticsPermissionsPowerCard(snapshot = activeSnapshot)
                        DiagnosticsAiRuntimeModelsCard(
                            aiCopilotModelId = copilotModel,
                            aiTaggingModelId = AiModelOverrides.DEFAULT_AI_TAGGING_MODEL_ID,
                            onSelectCopilotModel = {},
                            onSelectTaggingModel = {},
                            onResetToDefaults = {}
                        )
                    }
                } else {
                    DiagnosticsContent(
                        entries = emptyList(),
                        totalCaptured = 0L,
                        isPaused = false,
                        unidenState = UnidenConnectionState.Disconnected,
                        telemetryStats = TelemetryStats(),
                        isScanningBle = false,
                        r8Muted = false,
                        onNavigateBack = {},
                        onTogglePause = {},
                        onClear = {},
                        onExportText = { "" },
                        onSendMuteTx = {},
                        onSendMarkTx = {},
                        onToggleScanBle = {},
                        systemSnapshot = activeSnapshot,
                        pollingMode = PollingModeState(),
                        enforcementRisk = EnforcementRiskState(
                            score = riskScore,
                            tier = if (riskScore >= 70) RiskTier.CRITICAL else RiskTier.LOW
                        ),
                        sabreCustomOverridesActive = sabreCustom,
                        crashRingEntries = crashEntries
                    )
                }
            }
        }

        // State 1: 0/3 OK, [OK], DEFAULTS
        assertBadgeText("diagnostics_crash_ring_buffer_card_badge", "0/3")
        assertBadgeText("diagnostics_permissions_power_card_badge", "[OK]")
        assertBadgeText("diagnostics_ai_models_card_badge", "DEFAULTS")

        // State 2: 2/3 crashes (WARN), 1 permission warning ([WARN 1]), custom Gemini model (CUSTOM)
        composeRule.runOnIdle {
            crashEntries = listOf(sampleCrashEntry(1L), sampleCrashEntry(2L))
            copilotModel = "gemini-4-hydrogen"
            useOkSnapshot = false
        }
        composeRule.waitForIdle()
        assertBadgeText("diagnostics_crash_ring_buffer_card_badge", "2/3")
        assertBadgeText("diagnostics_permissions_power_card_badge", "[WARN 1]")
        assertBadgeText("diagnostics_ai_models_card_badge", "CUSTOM")

        // State 3: Full DiagnosticsContent roll-up badges: WzSabre CUSTOM, Intelligence [WARN], Crash 3/3
        composeRule.runOnIdle {
            crashEntries = listOf(sampleCrashEntry(1L), sampleCrashEntry(2L), sampleCrashEntry(3L))
            sabreCustom = true
            riskScore = 82
            useOkSnapshot = true
            showFullScreen = true
        }
        composeRule.waitForIdle()

        val listNode = composeRule.onNode(hasTestTag("diagnostics_hex_stream_list"))
        listNode.performScrollToNode(hasTestTag("diagnostics_crash_ring_buffer_card"))
        assertBadgeText("diagnostics_crash_ring_buffer_card_badge", "3/3")

        listNode.performScrollToNode(hasTestTag("diagnostics_intelligence_card"))
        assertBadgeText("diagnostics_intelligence_card_badge", "[WARN]")

        listNode.performScrollToNode(hasTestTag("diagnostics_sabre_ipc_card"))
        assertBadgeText("diagnostics_sabre_ipc_card_badge", "CUSTOM")

        // State 4: Flip WzSabre back to DEFAULTS & Intelligence back to [OK]
        composeRule.runOnIdle {
            crashEntries = emptyList()
            sabreCustom = false
            riskScore = 18
        }
        composeRule.waitForIdle()

        listNode.performScrollToNode(hasTestTag("diagnostics_intelligence_card"))
        assertBadgeText("diagnostics_intelligence_card_badge", "[OK]")

        listNode.performScrollToNode(hasTestTag("diagnostics_sabre_ipc_card"))
        assertBadgeText("diagnostics_sabre_ipc_card_badge", "DEFAULTS")
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun assertBadgeText(badgeTag: String, expectedText: String) {
        composeRule.onNode(hasTestTag(badgeTag), useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNode(
            hasAnyAncestor(hasTestTag(badgeTag)) and hasText(expectedText),
            useUnmergedTree = true
        ).assertIsDisplayed()
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_500L, predicate: () -> Boolean): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (predicate()) return true
            delay(25L)
        }
        return predicate()
    }

    private fun sampleCrashEntry(idTs: Long): CrashRingEntry = CrashRingEntry(
        timestampMs = 1_700_000_000_000L + idTs,
        source = "TEST_BOUNDARY",
        threadName = "main",
        activeRouteStepIndex = 1,
        activeRouteStepCount = 4,
        lastHudState = "NAV",
        exceptionSummary = "SampleException #$idTs",
        stackTrace = "java.lang.IllegalStateException: Sample #$idTs"
    )

    private fun buildSnapshotForRollupTest(allOk: Boolean) = buildDiagnosticsSystemSnapshot(
        context = context,
        nowMs = 1_700_000_000_000L
    ).copy(
        locationModeItem = DiagnosticsHealthItem("Location", "High Accuracy", true),
        bluetoothPermItem = DiagnosticsHealthItem("Bluetooth", "Granted", true),
        notificationsPermItem = DiagnosticsHealthItem("Notifications", "Granted", true),
        microphonePermItem = DiagnosticsHealthItem("Microphone", if (allOk) "Granted" else "Denied", allOk),
        radarHudBatteryItem = DiagnosticsHealthItem("Battery", "Unrestricted", true),
        wzSabreBatteryItem = DiagnosticsHealthItem("WzSabre Battery", "Unrestricted", true)
    )

    private fun locateMainSourceDir(): File? {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.firstOrNull { it.exists() && it.isDirectory }
    }
}
